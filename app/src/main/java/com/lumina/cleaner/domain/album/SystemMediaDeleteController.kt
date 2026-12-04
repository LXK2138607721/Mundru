package com.lumina.cleaner.domain.album

import android.Manifest
import android.app.Activity
import android.app.RecoverableSecurityException
import android.content.IntentSender
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.provider.MediaStore
import androidx.activity.ComponentActivity
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.app.ActivityOptionsCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import com.lumina.cleaner.core.database.PhotoDao
import com.lumina.cleaner.core.database.PhotoWriteQueue
import com.lumina.cleaner.core.database.ReviewWriteCoalescer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger

private const val PENDING_DELETE_KEY = "mundru_pending_delete_key"
private const val DELETE_RESULT_GRACE_MS = 1500L
private const val PENDING_DELETE_URIS = "mundru_pending_delete_uris"
private const val PRE_DELETED_URIS = "mundru_pre_deleted_uris"
private const val MAX_DELETE_REQUEST = 2000

internal data class SystemDeleteRequest(
    val key: String,
    val uris: List<String>,
    val preDeleted: List<String>,
    val onCompleted: ((Set<String>) -> Unit)? = null
)

internal data class MediaPermissionSnapshot(
    val hasPermission: Boolean,
    val isPartialAccess: Boolean,
    val canManageMedia: Boolean
)

/**
 * 系统物理删除与 Scoped Storage 批量授权恢复控制器：
 * - 严格绑定到 [ComponentActivity] 生命周期与 ActivityResultRegistry，支撑进程重建恢复与焦点超时核对；
 * - 持有 [suppressPrivacyCurtainForModal] 与 [hasPendingSystemDelete]，豁免透明系统删除弹窗期间触发防窥遮罩；
 * - 与主界面、仓库层共享同一个 [photoMutationEpoch] 与 [libraryDeletionGeneration]，保证写顺序与缓存一致。
 */
internal class SystemMediaDeleteController(
    private val activity: ComponentActivity,
    private val photoDaoProvider: () -> PhotoDao,
    private val photoWrites: PhotoWriteQueue,
    private val reviewCoalescer: ReviewWriteCoalescer,
    private val photoMutationEpoch: AtomicInteger,
    private val libraryDeletionGeneration: AtomicInteger,
    private val permissionStateProvider: () -> MediaPermissionSnapshot,
    private val onRefreshPermissionStatus: () -> Unit,
    private val onRequestLegacyWritePermission: () -> Unit,
    private val onInventoryChanged: () -> Unit,
    private val onShowMessage: (String) -> Unit
) {
    private val contentResolver get() = activity.contentResolver

    private var deletePermissionLauncher: ActivityResultLauncher<IntentSenderRequest>? = null
    private var pendingSystemDelete: SystemDeleteRequest? = null
    private var deleteRecoveryJob: Job? = null
    private var deletionBusy = false

    var suppressPrivacyCurtainForModal: Boolean = false

    val hasPendingSystemDelete: Boolean
        get() = pendingSystemDelete != null

    fun canDirectDeleteMedia(): Boolean {
        val perm = permissionStateProvider()
        return MediaDeletePolicy.resolveStrategy(
            sdkInt = Build.VERSION.SDK_INT,
            canManageMedia = perm.canManageMedia,
            isPartialAccess = perm.isPartialAccess
        ) == DeleteExecutionStrategy.DIRECT_MANAGE_MEDIA
    }

    fun restoreInstanceState(savedInstanceState: Bundle?) {
        savedInstanceState?.getStringArrayList(PENDING_DELETE_URIS)?.takeIf { it.isNotEmpty() }?.let { uris ->
            val savedKey = savedInstanceState.getString(PENDING_DELETE_KEY)
            val request = SystemDeleteRequest(
                key = savedKey ?: UUID.randomUUID().toString(),
                uris = uris,
                preDeleted = savedInstanceState.getStringArrayList(PRE_DELETED_URIS).orEmpty()
            )
            pendingSystemDelete = request
            deletionBusy = true
            if (savedKey != null) registerDeleteResult(request)
        }
    }

    fun saveInstanceState(outState: Bundle) {
        pendingSystemDelete?.let {
            outState.putString(PENDING_DELETE_KEY, it.key)
            outState.putStringArrayList(PENDING_DELETE_URIS, ArrayList(it.uris))
            outState.putStringArrayList(PRE_DELETED_URIS, ArrayList(it.preDeleted))
        }
    }

    fun onPause() {
        deleteRecoveryJob?.cancel()
        deleteRecoveryJob = null
    }

    fun onPostResume() {
        activity.window.decorView.post { scheduleDeleteRecovery() }
    }

    fun onWindowFocusChanged(hasFocus: Boolean) {
        if (hasFocus) {
            scheduleDeleteRecovery()
        } else {
            deleteRecoveryJob?.cancel()
            deleteRecoveryJob = null
        }
    }

    fun onDestroy() {
        deletePermissionLauncher?.unregister()
        deletePermissionLauncher = null
    }

    private suspend fun removeDeletedPhotoRows(uris: List<String>) {
        if (uris.isEmpty()) return
        photoMutationEpoch.incrementAndGet()
        libraryDeletionGeneration.incrementAndGet()
        reviewCoalescer.flushNow()
        var committed = false
        photoWrites.enqueue {
            photoDaoProvider().removeConfirmedDeletedPhotos(uris)
            committed = true
        }.join()
        check(committed) { "Could not update records after media deletion" }
    }

    private suspend fun finishPhysicalDelete(uris: List<String>, rowsNotYetRemoved: List<String>) {
        withContext(kotlinx.coroutines.NonCancellable) { removeDeletedPhotoRows(rowsNotYetRemoved) }
        if (uris.isNotEmpty()) onInventoryChanged()
        onShowMessage(
            if (uris.isEmpty()) "未删除照片，已保留回收站记录"
            else "已从设备删除 ${uris.size} 张照片"
        )
    }

    private fun registerDeleteResult(request: SystemDeleteRequest): ActivityResultLauncher<IntentSenderRequest> {
        // 恢复出来的请求复用同一个 Registry Key；新请求始终创建全新 Key，防止过期回调串扰批次
        val launcher = activity.activityResultRegistry.register(
            request.key,
            ActivityResultContracts.StartIntentSenderForResult()
        ) { result -> handleDeleteResult(request, result.resultCode == Activity.RESULT_OK) }
        if (pendingSystemDelete === request) {
            deletePermissionLauncher = launcher
        } else {
            launcher.unregister()
        }
        return launcher
    }

    private fun clearDeleteRequest() {
        pendingSystemDelete = null
        deleteRecoveryJob?.cancel()
        deleteRecoveryJob = null
        deletePermissionLauncher?.unregister()
        deletePermissionLauncher = null
        suppressPrivacyCurtainForModal = false
    }

    private fun confirmSystemDelete(
        uris: List<String>,
        sender: IntentSender,
        preDeleted: List<String>,
        onCompleted: ((Set<String>) -> Unit)?
    ) {
        val request = SystemDeleteRequest(UUID.randomUUID().toString(), uris, preDeleted, onCompleted)
        pendingSystemDelete = request
        suppressPrivacyCurtainForModal = true
        try {
            val options = ActivityOptionsCompat.makeCustomAnimation(activity, 0, 0)
            registerDeleteResult(request).launch(IntentSenderRequest.Builder(sender).build(), options)
            scheduleDeleteRecovery()
        } catch (e: Exception) {
            clearDeleteRequest()
            throw e
        }
    }

    private fun handleDeleteResult(request: SystemDeleteRequest, approved: Boolean) {
        if (pendingSystemDelete !== request) return
        val completedLauncher = deletePermissionLauncher
        deletePermissionLauncher = null
        clearDeleteRequest()
        // Result 分发结束后再延后注销 Registry 条目
        completedLauncher?.let { launcher -> activity.window.decorView.post { launcher.unregister() } }
        activity.lifecycleScope.launch {
            val preDeleted = request.preDeleted
            var result = preDeleted
            try {
                if (!approved) {
                    onShowMessage(
                        if (preDeleted.isEmpty()) "已取消删除"
                        else "已清理 ${preDeleted.size} 张，已取消其余照片的删除"
                    )
                } else if (Build.VERSION.SDK_INT == Build.VERSION_CODES.Q) {
                    val removed = withContext(kotlinx.coroutines.NonCancellable + Dispatchers.IO) {
                        val deleted = request.uris.filter { uri ->
                            try {
                                contentResolver.delete(Uri.parse(uri), null, null) > 0
                            } catch (_: RuntimeException) {
                                false
                            }
                        }
                        removeDeletedPhotoRows(deleted)
                        deleted
                    }
                    result = (preDeleted + removed).distinct()
                    finishPhysicalDelete(result, rowsNotYetRemoved = emptyList())
                } else {
                    val confirmed = (preDeleted + request.uris).distinct()
                    finishPhysicalDelete(confirmed, rowsNotYetRemoved = request.uris)
                    result = confirmed
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                onShowMessage("部分删除记录未能写入，请刷新回收站后重试")
            } finally {
                deletionBusy = false
            }
            request.onCompleted?.invoke(result.toSet())
        }
    }

    fun scheduleDeleteRecovery() {
        val request = pendingSystemDelete ?: return
        if (!activity.hasWindowFocus() ||
            !activity.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) ||
            deleteRecoveryJob?.isActive == true
        ) return
        deleteRecoveryJob = activity.lifecycleScope.launch {
            delay(DELETE_RESULT_GRACE_MS)
            if (pendingSystemDelete !== request ||
                !activity.hasWindowFocus() ||
                !activity.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
            ) return@launch

            // 在宽限期内始终持有前台焦点说明不会再收到系统 ActivityResult，核对实际缺席条目兜底完成
            deleteRecoveryJob = null
            clearDeleteRequest()
            var completed = request.preDeleted.toSet()
            val perm = permissionStateProvider()
            try {
                if (perm.hasPermission && !perm.isPartialAccess) {
                    val requested = request.uris.map(Uri::parse)
                    val missing = withContext(Dispatchers.IO) {
                        val presence = contentResolver.checkMediaPresence(requested)
                        requested.filter { presence[it] == false }.map(Uri::toString)
                    }
                    removeDeletedPhotoRows(missing)
                    completed = completed + missing
                }
                onShowMessage("已核对未返回结果的删除请求，可重试剩余照片")
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                onShowMessage("无法核对删除结果，请刷新回收站后重试")
            } finally {
                onInventoryChanged()
                deletionBusy = false
            }
            request.onCompleted?.invoke(completed)
        }
    }

    fun requestSystemDelete(
        uris: List<Uri>,
        deferSystemConsentMs: Long = 0L,
        onCompleted: ((Set<String>) -> Unit)? = null
    ) {
        if (uris.isEmpty() || deletionBusy) {
            onCompleted?.invoke(emptySet())
            return
        }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q &&
            ContextCompat.checkSelfPermission(activity, Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED
        ) {
            onRequestLegacyWritePermission()
            onShowMessage("授予存储写入权限后，请重新确认删除")
            onCompleted?.invoke(emptySet())
            return
        }

        deletionBusy = true
        val initialPerm = permissionStateProvider()
        val canVerifyMissing = initialPerm.hasPermission && !initialPerm.isPartialAccess
        val startedAtMs = SystemClock.elapsedRealtime()
        activity.lifecycleScope.launch {
            var confirmedDeleted = emptyList<String>()
            try {
                val targets = uris.distinct()
                val requested = targets.take(MAX_DELETE_REQUEST)
                val (available, missing) = withContext(Dispatchers.IO) {
                    val present = contentResolver.checkMediaPresence(requested)
                    val available = requested.filter { present[it] == true }
                    val missing = if (canVerifyMissing) {
                        requested.filter { present[it] == false }.map(Uri::toString)
                    } else emptyList()
                    available to missing
                }

                suspend fun awaitReflowWindowIfNeeded() {
                    if (deferSystemConsentMs > 0L) {
                        val remaining = deferSystemConsentMs - (SystemClock.elapsedRealtime() - startedAtMs)
                        if (remaining > 0L) delay(remaining)
                    }
                }

                val skipped = targets.size - available.size - missing.size
                val currentPerm = permissionStateProvider()
                val strategy = MediaDeletePolicy.resolveStrategy(
                    sdkInt = Build.VERSION.SDK_INT,
                    canManageMedia = currentPerm.canManageMedia,
                    isPartialAccess = currentPerm.isPartialAccess
                )
                if (available.isEmpty()) {
                    awaitReflowWindowIfNeeded()
                    removeDeletedPhotoRows(missing)
                    if (missing.isNotEmpty()) onInventoryChanged()
                    onShowMessage(if (skipped > 0) "部分照片无法访问，未移除其回收站记录" else "已清理失效条目")
                    onCompleted?.invoke(missing.toSet())
                } else if (strategy == DeleteExecutionStrategy.DIRECT_MANAGE_MEDIA) {
                    if (skipped > 0) onShowMessage("有 $skipped 张未纳入本次删除，已保留")
                    val (preDeleted, needsConsent) = withContext(Dispatchers.IO + kotlinx.coroutines.NonCancellable) {
                        val deleted = mutableListOf<String>()
                        val fallback = mutableListOf<Uri>()
                        for (uri in available) {
                            try {
                                if (contentResolver.delete(uri, null, null) > 0) {
                                    deleted.add(uri.toString())
                                } else {
                                    fallback.add(uri)
                                }
                            } catch (_: SecurityException) {
                                fallback.add(uri)
                            } catch (_: RuntimeException) {
                                // 保留未确认删除的记录，避免误清回收站条目
                            }
                        }
                        val confirmed = (missing + deleted).distinct()
                        removeDeletedPhotoRows(confirmed)
                        confirmed to fallback
                    }
                    confirmedDeleted = preDeleted
                    if (preDeleted.isNotEmpty()) onInventoryChanged()
                    // 等待桌面级 120fps 网格补位动效完全落定后再拉起静默系统放行，彻底杜绝中途抢占焦点与截断动画
                    awaitReflowWindowIfNeeded()
                    if (needsConsent.isEmpty()) {
                        onShowMessage(
                            if (preDeleted.isEmpty()) "未删除照片，已保留回收站记录"
                            else "已清理 ${preDeleted.size} 张照片"
                        )
                        onCompleted?.invoke(preDeleted.toSet())
                    } else {
                        val preparedSender = withContext(Dispatchers.IO) {
                            MediaStore.createDeleteRequest(contentResolver, needsConsent).intentSender
                        }
                        onRefreshPermissionStatus()
                        confirmSystemDelete(needsConsent.map(Uri::toString), preparedSender, preDeleted, onCompleted)
                    }
                } else if (strategy == DeleteExecutionStrategy.SYSTEM_CONSENT_BATCH && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    if (skipped > 0) onShowMessage("有 $skipped 张未纳入本次删除，已保留")
                    val request = withContext(Dispatchers.IO) {
                        MediaStore.createDeleteRequest(contentResolver, available)
                    }
                    removeDeletedPhotoRows(missing)
                    confirmedDeleted = missing
                    if (missing.isNotEmpty()) onInventoryChanged()
                    confirmSystemDelete(available.map(Uri::toString), request.intentSender, missing, onCompleted)
                } else {
                    val removed = mutableListOf<String>()
                    var consent: Pair<String, IntentSender>? = null
                    withContext(Dispatchers.IO + kotlinx.coroutines.NonCancellable) {
                        for (uri in available) {
                            try {
                                if (contentResolver.delete(uri, null, null) > 0) removed.add(uri.toString())
                            } catch (e: SecurityException) {
                                if (Build.VERSION.SDK_INT == Build.VERSION_CODES.Q && e is RecoverableSecurityException) {
                                    consent = uri.toString() to e.userAction.actionIntent.intentSender
                                    break
                                }
                            } catch (_: RuntimeException) {
                                // Keep the entry when the provider did not confirm deletion.
                            }
                        }
                        removeDeletedPhotoRows((missing + removed).distinct())
                    }
                    val preDeleted = (missing + removed).distinct()
                    confirmedDeleted = preDeleted
                    if (preDeleted.isNotEmpty()) onInventoryChanged()
                    if (consent != null) {
                        if (available.size - removed.size > 1) onShowMessage("此系统需逐张授权，其余照片已保留")
                        consent?.let { (uri, sender) ->
                            confirmSystemDelete(listOf(uri), sender, preDeleted, onCompleted)
                        }
                    } else {
                        awaitReflowWindowIfNeeded()
                        onShowMessage(
                            if (preDeleted.isEmpty()) "未删除照片，已保留回收站记录"
                            else "已清理 ${preDeleted.size} 张照片"
                        )
                        onCompleted?.invoke(preDeleted.toSet())
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                onShowMessage("删除未完成，请重试。未确认删除的照片仍保留在回收站。")
                onCompleted?.invoke(confirmedDeleted.toSet())
            } finally {
                if (pendingSystemDelete == null) deletionBusy = false
            }
        }
    }

    internal companion object {
        fun buildSavedBundle(request: SystemDeleteRequest): Bundle = Bundle().apply {
            putString(PENDING_DELETE_KEY, request.key)
            putStringArrayList(PENDING_DELETE_URIS, ArrayList(request.uris))
            putStringArrayList(PRE_DELETED_URIS, ArrayList(request.preDeleted))
        }

        fun extractRestoredRequest(savedInstanceState: Bundle?): SystemDeleteRequest? {
            val uris = savedInstanceState?.getStringArrayList(PENDING_DELETE_URIS)
                ?.takeIf { it.isNotEmpty() } ?: return null
            val key = savedInstanceState.getString(PENDING_DELETE_KEY) ?: UUID.randomUUID().toString()
            return SystemDeleteRequest(
                key = key,
                uris = uris,
                preDeleted = savedInstanceState.getStringArrayList(PRE_DELETED_URIS).orEmpty()
            )
        }
    }
}
