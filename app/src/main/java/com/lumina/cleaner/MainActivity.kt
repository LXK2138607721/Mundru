package com.lumina.cleaner

import android.Manifest
import android.app.Activity
import android.app.RecoverableSecurityException
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.content.IntentSender
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.graphics.drawable.ColorDrawable
import android.os.Bundle
import android.os.SystemClock
import android.provider.MediaStore
import android.provider.Settings
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.VerifiedUser
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import coil.Coil
import coil.request.CachePolicy
import coil.request.ImageRequest
import coil.compose.AsyncImage
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.app.ActivityOptionsCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.lumina.cleaner.domain.album.ActiveLibraryCountCache
import com.lumina.cleaner.domain.album.DeleteExecutionStrategy
import com.lumina.cleaner.domain.album.MediaDeletePolicy
import com.lumina.cleaner.domain.album.SettingsVisibleIdsState
import com.lumina.cleaner.domain.album.shouldReconcileLibraryAfterSwap
import com.lumina.cleaner.domain.album.visibleImageIds
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import androidx.room.withTransaction
import com.lumina.cleaner.core.database.ActivePhotoState
import com.lumina.cleaner.core.database.LocalTrashEntity
import com.lumina.cleaner.core.database.MotionHdrUpdate
import com.lumina.cleaner.core.database.MundruDatabase
import com.lumina.cleaner.core.database.PhotoEntity
import com.lumina.cleaner.core.model.MonthBucket
import com.lumina.cleaner.core.model.PhotoItem
import com.lumina.cleaner.core.model.SamplingMode
import com.lumina.cleaner.core.model.resolveDisplayDimensions
import com.lumina.cleaner.domain.album.AlbumInfo
import com.lumina.cleaner.domain.album.AlbumManager
import com.lumina.cleaner.domain.album.checkMediaPresence
import com.lumina.cleaner.domain.motion.MotionPhotoParser
import com.lumina.cleaner.domain.sampling.PerceptualHash
import com.lumina.cleaner.domain.sampling.SamplingEngine
import com.lumina.cleaner.domain.sampling.hasKnownFileSize
import com.lumina.cleaner.ui.album.AlbumBottomSheet
import com.lumina.cleaner.ui.album.MonthBottomSheet
import com.lumina.cleaner.ui.deck.CardStack
import com.lumina.cleaner.ui.deck.ColdStartLoadPolicy
import com.lumina.cleaner.ui.deck.ColdStartLoadPolicy.DecodeState
import com.lumina.cleaner.ui.deck.DeckBatchCompleteCard
import com.lumina.cleaner.ui.deck.DeckDarkroomRevealBox
import com.lumina.cleaner.ui.deck.DeckEmptyStatusCard
import com.lumina.cleaner.ui.deck.DeckGlassLoadingOverlay
import com.lumina.cleaner.ui.deck.DeckIdleWorkPolicy
import com.lumina.cleaner.ui.deck.DeckSessionState
import com.lumina.cleaner.ui.deck.DeckShaderWarmup
import com.lumina.cleaner.ui.deck.buildDeckCardImageRequest
import com.lumina.cleaner.ui.deck.deckCardAspectRatio
import com.lumina.cleaner.ui.deck.deckCardImageSpec
import com.lumina.cleaner.ui.deck.deckCardMemoryCacheKey
import com.lumina.cleaner.ui.deck.deckCardTargetWidthPx
import com.lumina.cleaner.ui.deck.hasFastThumbOnDisk
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withTimeoutOrNull
import com.lumina.cleaner.core.util.HapticFeedback
import com.lumina.cleaner.core.util.HapticIntensity
import com.lumina.cleaner.core.util.MundruPerfTrace
import com.lumina.cleaner.core.util.formatFileSize
import com.lumina.cleaner.core.util.profileImageSource
import com.lumina.cleaner.ui.deck.ModePill
import com.lumina.cleaner.ui.deck.ModeSelectionOverlay
import com.lumina.cleaner.ui.glass.LiquidGlassSurface
import com.lumina.cleaner.ui.glass.LiquidGlassToastHost
import com.lumina.cleaner.ui.glass.LiquidToastController
import com.lumina.cleaner.ui.glass.LiquidTrashPill
import com.lumina.cleaner.ui.glass.MundruBottomSheet
import com.lumina.cleaner.ui.glass.liquidBackdropSource
import com.lumina.cleaner.ui.glass.liquidVortexEffect
import com.lumina.cleaner.ui.glass.rememberLiquidBackdropState
import com.lumina.cleaner.ui.glass.rememberLiquidVortexState
import com.lumina.cleaner.ui.onboarding.OnboardingScreen
import com.lumina.cleaner.ui.settings.SettingsGlassButton
import com.lumina.cleaner.ui.settings.SettingsIconBadge
import com.lumina.cleaner.ui.settings.SettingsScreen
import com.lumina.cleaner.ui.theme.MundruTheme
import com.lumina.cleaner.ui.theme.AppThemeMode
import com.lumina.cleaner.ui.theme.stableStatusBarsPadding
import androidx.compose.ui.res.painterResource
import com.lumina.cleaner.R
import com.lumina.cleaner.ui.trash.RecycleBinScreen
import com.lumina.cleaner.ui.trash.TrashDeleteConfirmSheet
import com.lumina.cleaner.core.database.toPhotoItem
import com.lumina.cleaner.ui.viewer.PhotoViewerOverlay
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger

private const val PENDING_DELETE_KEY = "mundru_pending_delete_key"
private const val DELETE_RESULT_GRACE_MS = 1500L
private const val PENDING_DELETE_URIS = "mundru_pending_delete_uris"
private const val PRE_DELETED_URIS = "mundru_pre_deleted_uris"
private const val MAX_DELETE_REQUEST = 2000

private data class SystemDeleteRequest(
    val key: String,
    val uris: List<String>,
    val preDeleted: List<String>,
    val onCompleted: ((Set<String>) -> Unit)? = null
)

private data class LibrarySnapshot(
    val photos: List<PhotoItem>,
    val ids: Set<Long>,
    val revision: Int
) {
    fun activePhotos(states: Map<Long, ActivePhotoState>, excludedId: Long? = null): List<PhotoItem> =
        if (states.size == ids.size && excludedId == null) photos
        else photos.filter { it.id in states && it.id != excludedId }
}

private data class BatchLoadResult(
    val batch: List<PhotoItem>,
    val inCooldown: Boolean,
    val activePhotos: List<PhotoItem>,
    val dHashMap: Map<Long, Long>,
    val usedCachedFastStart: Boolean
)

private class ColdStartDeckLoad(batch: List<PhotoItem>, val usedCachedFastStart: Boolean) {
    val frontId = batch.first().id
    val prewarmingIds = batch.take(3).mapTo(mutableSetOf()) { it.id }
    var placeholderIds by mutableStateOf<Set<Long>>(prewarmingIds)
        private set
    var frontState by mutableStateOf(DecodeState.PENDING)
        private set
    var reconciliationStarted = false
    var advancedPastFront by mutableStateOf(false)
        private set

    fun recordResult(photoId: Long, succeeded: Boolean) {
        if (succeeded && photoId in placeholderIds) placeholderIds = placeholderIds - photoId
        if (photoId == frontId && frontState == DecodeState.PENDING) {
            frontState = if (succeeded) DecodeState.READY else DecodeState.FAILED
        }
    }

    fun markAdvanced(photoId: Long) {
        if (photoId == frontId) advancedPastFront = true
    }
}

enum class ActiveScreen {
    MAIN,
    SETTINGS,
    RECYCLE_BIN
}

/**
 * Mundru 核心主界面 (MainActivity)
 * 品牌释义：Mundru 源自格陵兰语（Greenlandic），意为「擦掉 / 擦除」。
 * 交互哲学：用最极简的手势与视觉，赋能相册回忆的沉淀与擦除。
 * 纯手势沉浸式相册极简整理中心（左滑保留下一张、右滑无缝回溯上一张、上滑标记丢进回收站）
 * 集成 Android 11+ Scoped Storage 系统批量物理删除、零网络纯离线隐私保护
 */
class MainActivity : ComponentActivity() {

    private val deckSession by lazy { ViewModelProvider(this)[DeckSessionViewModel::class.java] }

    private val database by lazy { MundruDatabase.getInstance(this) }
    private val photoWrites get() = (application as MundruApp).photoWrites
    private val reviewCoalescer get() = (application as MundruApp).reviewCoalescer
    private val photoMutationEpoch = AtomicInteger(0)
    private val toastController = LiquidToastController()
    private val samplingEngine = SamplingEngine()
    private val albumManager by lazy { AlbumManager(this) }

    private var hasPermission by mutableStateOf(false)
    private var isPartialAccess by mutableStateOf(false)
    private var canManageMedia by mutableStateOf(false)
    private var hasManageMediaSettingsEntry by mutableStateOf(false)
    private var isBackgroundBlurEnabled: Boolean = true
    private var appliedSecurityFlagsState: Boolean? = null
    private var suppressPrivacyCurtainForModal: Boolean = false
    private var isAppPaused by mutableStateOf(false)

    private fun canDirectDeleteMedia(): Boolean =
        MediaDeletePolicy.resolveStrategy(
            sdkInt = Build.VERSION.SDK_INT,
            canManageMedia = canManageMedia,
            isPartialAccess = isPartialAccess
        ) == DeleteExecutionStrategy.DIRECT_MANAGE_MEDIA

    private fun applySecurityFlags(enabled: Boolean) {
        if (appliedSecurityFlagsState == enabled) return
        appliedSecurityFlagsState = enabled
        if (enabled) {
            window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        } else {
            window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            setRecentsScreenshotEnabled(!enabled)
        }
    }

    // Android 11+ Scoped Storage 系统批量彻底删除 Launcher
    private var deletePermissionLauncher: ActivityResultLauncher<IntentSenderRequest>? = null
    private var pendingSystemDelete: SystemDeleteRequest? = null
    private var deleteRecoveryJob: Job? = null
    private var deletionBusy = false
    private var inventoryRevision by mutableIntStateOf(0)
    private var permissionWarmup: Job? = null

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        permissionWarmup?.cancel()
        permissionWarmup = null
        updatePermissionStatus()
        inventoryRevision++
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        if (BuildConfig.PERFORMANCE_PROFILE) {
            MundruPerfTrace.configure(intent.getStringExtra(MundruPerfTrace.MODE_EXTRA))
        }
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)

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

        updatePermissionStatus()
        hasManageMediaSettingsEntry = resolveManageMediaIntent() != null

        val prefs = getSharedPreferences("mundru_prefs", Context.MODE_PRIVATE)
        isBackgroundBlurEnabled = prefs.getBoolean("background_blur_enabled", true)
        applySecurityFlags(isBackgroundBlurEnabled)
        val initialThemeMode = AppThemeMode.fromCode(prefs.getInt("theme_mode", AppThemeMode.FOLLOW_SYSTEM.code))
        val hasCompletedOnboardingInit = prefs.getBoolean("has_completed_onboarding", false)

        // 窗口级防闪白预着色：在首帧渲染前即刻对齐当前保存的主题背景色，根治暗色模式冷启动与转场闪白
        val isInitialDark = when (initialThemeMode) {
            AppThemeMode.FOLLOW_SYSTEM -> (resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK) == android.content.res.Configuration.UI_MODE_NIGHT_YES
            AppThemeMode.LIGHT -> false
            AppThemeMode.DARK -> true
        }
        val initialWindowBg = if (isInitialDark) 0xFF0C0D10.toInt() else 0xFFF7F7F5.toInt()
        window.setBackgroundDrawable(ColorDrawable(initialWindowBg))
        window.decorView.setBackgroundColor(initialWindowBg)

        // 首启先展示引导页，引导完成后再触发权限弹窗 (Fix G2)
        if (hasCompletedOnboardingInit && !hasPermission) {
            requestRequiredPermissions()
        }

        setContent {
            var themeMode by remember {
                mutableStateOf(initialThemeMode)
            }

            MundruTheme(themeMode = themeMode) {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(MaterialTheme.colorScheme.background)
                    ) {
                var hasCompletedOnboarding by remember {
                    mutableStateOf(prefs.getBoolean("has_completed_onboarding", false))
                }
                var showTutorial by remember { mutableStateOf(false) }
                var hasPromptedManageMedia by remember {
                    mutableStateOf(prefs.getBoolean("has_prompted_manage_media", false))
                }
                var showManageMediaPrompt by remember { mutableStateOf(false) }

                LaunchedEffect(
                    hasCompletedOnboarding,
                    hasPermission,
                    isPartialAccess,
                    canManageMedia,
                    hasPromptedManageMedia,
                    hasManageMediaSettingsEntry
                ) {
                    if (MediaDeletePolicy.shouldShowOneTimeManageMediaPrompt(
                            sdkInt = Build.VERSION.SDK_INT,
                            hasCompletedOnboarding = hasCompletedOnboarding,
                            hasFullPhotoPermission = hasPermission && !isPartialAccess,
                            canManageMedia = canManageMedia,
                            hasPromptedBefore = hasPromptedManageMedia,
                            hasSystemSettingsEntry = hasManageMediaSettingsEntry
                        )
                    ) {
                        delay(380L)
                        if (!canManageMedia && !hasPromptedManageMedia) {
                            showManageMediaPrompt = true
                        }
                    }
                }

                when {
                    !hasCompletedOnboarding -> {
                        OnboardingScreen(
                            hasPermission = hasPermission,
                            isReplayMode = false,
                            onComplete = {
                                hasCompletedOnboarding = true
                                showTutorial = false
                                prefs.edit().putBoolean("has_completed_onboarding", true).apply()
                                if (!hasPermission) {
                                    requestRequiredPermissions()
                                }
                            }
                        )
                    }
                    hasPermission -> {
                        // 重温手势指南时保持 MainContent 常驻底层，退回即可无缝回到设置页且不重载牌堆
                        MainContent(
                            currentThemeMode = themeMode,
                            onThemeModeChange = { newMode ->
                                themeMode = newMode
                                prefs.edit().putInt("theme_mode", newMode.code).apply()
                            },
                            onShowTutorial = { showTutorial = true }
                        )
                        if (showTutorial) {
                            BackHandler {
                                showTutorial = false
                            }
                            OnboardingScreen(
                                hasPermission = true,
                                isReplayMode = true,
                                onComplete = { showTutorial = false }
                            )
                        }
                    }
                    else -> {
                        PermissionScreen(onRequest = { requestRequiredPermissions() })
                    }
                }

                // 首次启动一次性「媒体管理」权限引导浮层（仅弹出一次，往后重开或升级均不再打扰）
                if (showManageMediaPrompt && hasCompletedOnboarding && hasPermission && !showTutorial) {
                    val isDarkPrompt = MaterialTheme.colorScheme.background.luminance() < 0.5f
                    val markPrompted = {
                        hasPromptedManageMedia = true
                        showManageMediaPrompt = false
                        prefs.edit().putBoolean("has_prompted_manage_media", true).apply()
                    }
                    ManageMediaPermissionSheet(
                        isDark = isDarkPrompt,
                        onDismiss = markPrompted,
                        onGrant = {
                            markPrompted()
                            openManageMediaSettings()
                        }
                    )
                }

                // 应用内悬浮液态玻璃轻提示胶囊（位于所有页面之上、隐私遮罩之下，全面替代系统灰底 Toast）
                LiquidGlassToastHost(
                    controller = toastController,
                    isDark = MaterialTheme.colorScheme.background.luminance() < 0.5f,
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .fillMaxWidth()
                        .stableStatusBarsPadding()
                        .padding(top = 62.dp)
                )

                // 后台防窥遮罩层（白天纯白 / 黑夜纯黑，与系统多任务背景色完全统一，零割裂感）
                if (isAppPaused && isBackgroundBlurEnabled) {
                    val isDarkCurtain = MaterialTheme.colorScheme.background.luminance() < 0.5f
                    val curtainBg = if (isDarkCurtain) Color(0xFF0C0D10) else Color.White
                    val curtainFg = if (isDarkCurtain) Color(0xFFF4F4F6) else Color(0xFF141518)
                    val curtainSub = if (isDarkCurtain) Color(0xFF8E909A) else Color(0xFF6B6D75)
                    Surface(
                        modifier = Modifier.fillMaxSize(),
                        color = curtainBg
                    ) {
                        Box(
                            modifier = Modifier.fillMaxSize(),
                            contentAlignment = Alignment.Center
                        ) {
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                Icon(
                                    painter = painterResource(id = R.drawable.ic_mundru_logo),
                                    contentDescription = null,
                                    tint = curtainFg,
                                    modifier = Modifier.size(56.dp)
                                )
                                Spacer(modifier = Modifier.height(14.dp))
                                Text(
                                    text = "Mundru 隐私保护中",
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.Medium,
                                    color = curtainSub
                                )
                            }
                        }
                    }
                }
                    }
                }
            }
        }
    }

    override fun onPause() {
        deleteRecoveryJob?.cancel()
        deleteRecoveryJob = null
        super.onPause()
        // 拉起系统透明媒体删图授权（如已授 MANAGE_MEDIA 时 100ms 自动放行的 PermissionActivity）仅触发 onPause，
        // 绝不瞬间覆盖全屏「Mundru 隐私保护中」白/黑遮罩导致回收站页面闪动；真正退至后台时由 onStop 兜底保护。
        if (!suppressPrivacyCurtainForModal && pendingSystemDelete == null) {
            isAppPaused = true
        }
        applySecurityFlags(isBackgroundBlurEnabled)
    }

    override fun onStop() {
        super.onStop()
        isAppPaused = true
        // 退后台前立刻将缓冲中的快速左滑审阅落入应用级写队列，保证跨进程/重建零丢失
        reviewCoalescer.flushNow()
    }

    override fun onResume() {
        super.onResume()
        val wasPartialAccess = isPartialAccess
        updatePermissionStatus()
        if (hasPermission && (wasPartialAccess || isPartialAccess)) inventoryRevision++
        suppressPrivacyCurtainForModal = false
        isAppPaused = false
        applySecurityFlags(isBackgroundBlurEnabled)
    }

    override fun onPostResume() {
        super.onPostResume()
        window.decorView.post { scheduleDeleteRecovery() }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        applySecurityFlags(isBackgroundBlurEnabled)
        if (hasFocus) {
            scheduleDeleteRecovery()
        } else {
            deleteRecoveryJob?.cancel()
            deleteRecoveryJob = null
        }
    }

    override fun onDestroy() {
        deletePermissionLauncher?.unregister()
        deletePermissionLauncher = null
        super.onDestroy()
    }

    private fun lifecycleScopeLaunch(block: suspend () -> Unit) {
        lifecycleScope.launch { block() }
    }

    private fun updatePermissionStatus() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            val full = ContextCompat.checkSelfPermission(this, Manifest.permission.READ_MEDIA_IMAGES) == PackageManager.PERMISSION_GRANTED
            val partial = ContextCompat.checkSelfPermission(this, Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED) == PackageManager.PERMISSION_GRANTED
            hasPermission = full || partial
            isPartialAccess = partial && !full
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            hasPermission = ContextCompat.checkSelfPermission(this, Manifest.permission.READ_MEDIA_IMAGES) == PackageManager.PERMISSION_GRANTED
            isPartialAccess = false
        } else {
            hasPermission = ContextCompat.checkSelfPermission(this, Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED
            isPartialAccess = false
        }
        canManageMedia = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            runCatching { MediaStore.canManageMedia(this) }.getOrDefault(false)
        } else {
            false
        }
    }

    private fun resolveManageMediaIntent(): Intent? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return null
        val scoped = Intent(Settings.ACTION_REQUEST_MANAGE_MEDIA).apply {
            data = Uri.parse("package:$packageName")
        }
        if (scoped.resolveActivity(packageManager) != null) return scoped
        val general = Intent(Settings.ACTION_REQUEST_MANAGE_MEDIA)
        if (general.resolveActivity(packageManager) != null) return general
        return null
    }

    private fun openManageMediaSettings() {
        val intent = resolveManageMediaIntent()
        if (intent == null) {
            showDeleteMessage("当前系统未开放媒体管理权限页")
            return
        }
        runCatching { startActivity(intent) }
            .onFailure { showDeleteMessage("无法打开媒体管理权限设置") }
    }

    private fun requestRequiredPermissions() {
        val perms = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            arrayOf(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED)
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            arrayOf(Manifest.permission.READ_MEDIA_IMAGES)
        } else {
            arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
        }
        val firstAccess = !hasPermission
        suppressPrivacyCurtainForModal = true
        permissionLauncher.launch(perms)
        // The system permission window is in a different process. Use that time instead of
        // competing with first-time indexing after the user grants access.
        if (firstAccess && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && permissionWarmup == null) {
            val app = applicationContext
            val density = resources.displayMetrics.density
            permissionWarmup = lifecycleScope.launch(Dispatchers.Default) {
                delay(200)
                DeckShaderWarmup.prepare(app, density) { isActive }
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        pendingSystemDelete?.let {
            outState.putString(PENDING_DELETE_KEY, it.key)
            outState.putStringArrayList(PENDING_DELETE_URIS, ArrayList(it.uris))
            outState.putStringArrayList(PRE_DELETED_URIS, ArrayList(it.preDeleted))
        }
        super.onSaveInstanceState(outState)
    }

    private fun showDeleteMessage(message: String) {
        toastController.show(message)
    }

    private suspend fun removeDeletedPhotoRows(uris: List<String>) {
        if (uris.isEmpty()) return
        photoMutationEpoch.incrementAndGet()
        (application as MundruApp).libraryDeletionGeneration.incrementAndGet()
        reviewCoalescer.flushNow()
        var committed = false
        photoWrites.enqueue {
            database.photoDao().removeConfirmedDeletedPhotos(uris)
            committed = true
        }.join()
        check(committed) { "Could not update records after media deletion" }
    }

    private suspend fun finishPhysicalDelete(uris: List<String>, rowsNotYetRemoved: List<String>) {
        withContext(kotlinx.coroutines.NonCancellable) { removeDeletedPhotoRows(rowsNotYetRemoved) }
        if (uris.isNotEmpty()) inventoryRevision++
        showDeleteMessage(
            if (uris.isEmpty()) "未删除照片，已保留回收站记录"
            else "已从设备删除 ${uris.size} 张照片"
        )
    }

    private fun registerDeleteResult(request: SystemDeleteRequest): ActivityResultLauncher<IntentSenderRequest> {
        // A restored request keeps its registry key, while a new attempt always owns a new key.
        // A result arriving after recovery cannot approve a different group of photos.
        val launcher = activityResultRegistry.register(
            request.key, ActivityResultContracts.StartIntentSenderForResult()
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
            val options = ActivityOptionsCompat.makeCustomAnimation(this, 0, 0)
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
        // The registry removes the launch entry after dispatching this callback.
        completedLauncher?.let { launcher -> window.decorView.post { launcher.unregister() } }
        lifecycleScopeLaunch {
            val preDeleted = request.preDeleted
            var result = preDeleted
            try {
                if (!approved) {
                    showDeleteMessage(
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
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Exception) {
                showDeleteMessage("部分删除记录未能写入，请刷新回收站后重试")
            } finally {
                deletionBusy = false
            }
            request.onCompleted?.invoke(result.toSet())
        }
    }

    private fun scheduleDeleteRecovery() {
        val request = pendingSystemDelete ?: return
        if (!hasWindowFocus() || !lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) ||
            deleteRecoveryJob?.isActive == true
        ) return
        deleteRecoveryJob = lifecycleScope.launch {
            delay(DELETE_RESULT_GRACE_MS)
            if (pendingSystemDelete !== request || !hasWindowFocus() ||
                !lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
            ) return@launch

            // The app has owned the foreground throughout the grace period. A normal
            // ActivityResult would already have arrived, so reconcile only confirmed absences.
            deleteRecoveryJob = null
            clearDeleteRequest()
            var completed = request.preDeleted.toSet()
            try {
                if (hasPermission && !isPartialAccess) {
                    val requested = request.uris.map(Uri::parse)
                    val missing = withContext(Dispatchers.IO) {
                        val presence = contentResolver.checkMediaPresence(requested)
                        requested.filter { presence[it] == false }.map(Uri::toString)
                    }
                    removeDeletedPhotoRows(missing)
                    completed = completed + missing
                }
                showDeleteMessage("已核对未返回结果的删除请求，可重试剩余照片")
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Exception) {
                showDeleteMessage("无法核对删除结果，请刷新回收站后重试")
            } finally {
                inventoryRevision++
                deletionBusy = false
            }
            request.onCompleted?.invoke(completed)
        }
    }

    private fun requestSystemDelete(
        uris: List<Uri>,
        deferSystemConsentMs: Long = 0L,
        onCompleted: ((Set<String>) -> Unit)? = null
    ) {
        if (uris.isEmpty() || deletionBusy) {
            onCompleted?.invoke(emptySet())
            return
        }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED
        ) {
            permissionLauncher.launch(arrayOf(Manifest.permission.WRITE_EXTERNAL_STORAGE))
            showDeleteMessage("授予存储写入权限后，请重新确认删除")
            onCompleted?.invoke(emptySet())
            return
        }

        deletionBusy = true
        val canVerifyMissing = hasPermission && !isPartialAccess
        val startedAtMs = SystemClock.elapsedRealtime()
        lifecycleScopeLaunch {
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
                val strategy = MediaDeletePolicy.resolveStrategy(
                    sdkInt = Build.VERSION.SDK_INT,
                    canManageMedia = canManageMedia,
                    isPartialAccess = isPartialAccess
                )
                if (available.isEmpty()) {
                    awaitReflowWindowIfNeeded()
                    removeDeletedPhotoRows(missing)
                    if (missing.isNotEmpty()) inventoryRevision++
                    showDeleteMessage(if (skipped > 0) "部分照片无法访问，未移除其回收站记录" else "已清理失效条目")
                    onCompleted?.invoke(missing.toSet())
                } else if (strategy == DeleteExecutionStrategy.DIRECT_MANAGE_MEDIA) {
                    if (skipped > 0) showDeleteMessage("有 $skipped 张未纳入本次删除，已保留")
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
                    if (preDeleted.isNotEmpty()) inventoryRevision++
                    // 等待桌面级 120fps 网格补位动效完全落定后再拉起静默系统放行，彻底杜绝中途抢占焦点与截断动画
                    awaitReflowWindowIfNeeded()
                    if (needsConsent.isEmpty()) {
                        showDeleteMessage(
                            if (preDeleted.isEmpty()) "未删除照片，已保留回收站记录"
                            else "已清理 ${preDeleted.size} 张照片"
                        )
                        onCompleted?.invoke(preDeleted.toSet())
                    } else {
                        val preparedSender = withContext(Dispatchers.IO) {
                            MediaStore.createDeleteRequest(contentResolver, needsConsent).intentSender
                        }
                        updatePermissionStatus()
                        confirmSystemDelete(needsConsent.map(Uri::toString), preparedSender, preDeleted, onCompleted)
                    }
                } else if (strategy == DeleteExecutionStrategy.SYSTEM_CONSENT_BATCH && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    if (skipped > 0) showDeleteMessage("有 $skipped 张未纳入本次删除，已保留")
                    val request = withContext(Dispatchers.IO) {
                        MediaStore.createDeleteRequest(contentResolver, available)
                    }
                    removeDeletedPhotoRows(missing)
                    confirmedDeleted = missing
                    if (missing.isNotEmpty()) inventoryRevision++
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
                    if (preDeleted.isNotEmpty()) inventoryRevision++
                    if (consent != null) {
                        if (available.size - removed.size > 1) showDeleteMessage("此系统需逐张授权，其余照片已保留")
                        consent?.let { (uri, sender) ->
                            confirmSystemDelete(listOf(uri), sender, preDeleted, onCompleted)
                        }
                    } else {
                        awaitReflowWindowIfNeeded()
                        showDeleteMessage(
                            if (preDeleted.isEmpty()) "未删除照片，已保留回收站记录"
                            else "已清理 ${preDeleted.size} 张照片"
                        )
                        onCompleted?.invoke(preDeleted.toSet())
                    }
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Exception) {
                showDeleteMessage("删除未完成，请重试。未确认删除的照片仍保留在回收站。")
                onCompleted?.invoke(confirmedDeleted.toSet())
            } finally {
                if (pendingSystemDelete == null) deletionBusy = false
            }
        }
    }

    @Composable
    private fun MainContent(
        currentThemeMode: AppThemeMode,
        onThemeModeChange: (AppThemeMode) -> Unit,
        onShowTutorial: () -> Unit
    ) {
        val prefs = remember { getSharedPreferences("mundru_prefs", Context.MODE_PRIVATE) }
        val coroutineScope = rememberCoroutineScope()
        val photoDatabase = remember { database }
        val photoDao = remember { photoDatabase.photoDao() }
        val deckImageWidthPx = deckCardTargetWidthPx(LocalConfiguration.current.screenWidthDp, LocalDensity.current.density)

        var currentBatchSize by remember {
            mutableIntStateOf(prefs.getInt("batch_size", 15))
        }

        var hapticIntensityLevel by remember {
            mutableIntStateOf(prefs.getInt("haptic_intensity", HapticIntensity.MEDIUM.level))
        }
        var swipeHapticsEnabled by remember {
            mutableStateOf(prefs.getBoolean("swipe_haptics_enabled", true))
        }
        var backgroundBlurEnabled by remember {
            mutableStateOf(prefs.getBoolean("background_blur_enabled", true))
        }

        LaunchedEffect(hapticIntensityLevel, swipeHapticsEnabled) {
            HapticFeedback.updateSettings(hapticIntensityLevel, swipeHapticsEnabled)
        }

        var currentMode by deckSession::mode
        var sessionState by deckSession::session
        var librarySnapshot by remember { mutableStateOf<LibrarySnapshot?>(null) }
        val currentLibrarySnapshot = librarySnapshot?.takeIf { it.revision == inventoryRevision }
        val allLibraryPhotos = currentLibrarySnapshot?.photos.orEmpty()
        var isLoading by remember { mutableStateOf(sessionState.initialBatchCount == 0) }
        var coldStartDeckLoad by remember { mutableStateOf<ColdStartDeckLoad?>(null) }

        // 专清模式目标
        var selectedAlbumBucket by deckSession::album
        var selectedMonthBucket by deckSession::month

        // 回收站与设置界面状态
        var activeScreen by deckSession::screen
        var settingsVisibleIdsState by remember { mutableStateOf(SettingsVisibleIdsState()) }
        val trashItemsFlow = remember { photoDao.getTrashItems() }.collectAsState(initial = emptyList())
        val trashItems = trashItemsFlow.value
        val trashPhotoIds = remember(trashItems) { trashItems.map { it.photoId } }
        val trashTotalBytes = remember(trashItems) { trashItems.sumOf { it.size } }

        // 图集专清弹层状态（点击「图集专清」时在后台线程聚合，不在主界面组合期同步遍历全库）
        var showAlbumSheet by remember { mutableStateOf(false) }
        var availableAlbums by remember { mutableStateOf<List<AlbumInfo>>(emptyList()) }

        // 模式选择液态玻璃弹层状态
        var showModeSelector by remember { mutableStateOf(false) }
        var pendingSheetJob by remember { mutableStateOf<Job?>(null) }
        var lastLibraryScanElapsedMs by remember { mutableLongStateOf(0L) }
        var libraryReconciliationPending by remember { mutableStateOf(false) }
        var prewarmLargePhotoIds by remember { mutableStateOf<Set<Long>>(emptySet()) }
        var prewarmLargePhotoJob by remember { mutableStateOf<Job?>(null) }
        // 顶部柔和氛围流光状态提升至主舞台级，确保刷新/切模式奇点瞬间与第一张卡片同帧切齐，绝不慢半拍
        var stableAmbientPhoto by remember { mutableStateOf<PhotoItem?>(null) }
        val lastAmbientSwitchMsRef = remember { longArrayOf(0L) }

        // 月份选择弹层状态（点击「月份专清」时在后台线程聚合，不在主界面组合期同步遍历全库）
        var showMonthSheet by remember { mutableStateOf(false) }
        var showBatchEmptySheet by remember { mutableStateOf(false) }
        var availableMonths by remember { mutableStateOf<List<MonthBucket>>(emptyList()) }

        // 统计数据状态
        var totalReviewedCount by remember { mutableLongStateOf(0L) }
        var isBatchInCooldown by remember { mutableStateOf(false) }

        // 沉浸大图共享几何源坐标与缩放焦点
        var viewingPhoto by remember { mutableStateOf<PhotoItem?>(null) }
        var viewingZoomFocus by remember { mutableStateOf<Offset?>(null) }
        var viewingSourceBounds by remember { mutableStateOf<Rect?>(null) }
        var reloadBatchJob by remember { mutableStateOf<Job?>(null) }
        var batchPrewarmJob by remember { mutableStateOf<Job?>(null) }
        var enrichBatchJob by remember { mutableStateOf<Job?>(null) }
        var dHashIndexJob by remember { mutableStateOf<Job?>(null) }
        var backgroundLibrarySyncJob by remember { mutableStateOf<Job?>(null) }
        val cachedStatesRef = remember { arrayOfNulls<Triple<Int, Set<Long>, Map<Long, ActivePhotoState>>>(1) }

        // AGSL 液态光学漩涡换批转场控制器 + 顶部刷新按钮 Q 弹自旋角度
        val vortexState = rememberLiquidVortexState()
        val refreshIconRotation = remember { Animatable(0f) }

        // 三段式上滑回收与顶部液态玻璃垃圾桶实时联动状态（Draw-Phase 零重组驱动，非状态坐标引用杜绝视差平移逐帧重组）
        val trashTargetRef = remember { arrayOfNulls<Offset>(1) }
        val trashPullState = remember { mutableFloatStateOf(0f) }
        val trashThresholdState = remember { mutableStateOf(false) }
        var trashImpactTrigger by remember { mutableIntStateOf(0) }

        // 非状态高频交互时间戳：滑卡与换批瞬间刷新，零 Compose 重组，供后台 IO 任务判断是否处于空闲窗口
        val lastDeckInteractionMsRef = remember { longArrayOf(SystemClock.elapsedRealtime()) }
        fun markDeckInteraction() {
            lastDeckInteractionMsRef[0] = SystemClock.elapsedRealtime()
        }

        fun persistPhotoAction(onFailure: () -> Unit = {}, write: suspend () -> Unit) {
            // 任何强顺序数据库动作（回收/恢复/同步/批量写入）前先刷出缓冲中的左滑审阅，严格维持 FIFO 顺序
            photoMutationEpoch.incrementAndGet()
            reviewCoalescer.flushNow()
            photoWrites.enqueue {
                try {
                    write()
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    withContext(Dispatchers.Main) {
                        showDeleteMessage("无法写入相册整理记录，请重试")
                        onFailure()
                    }
                    throw e
                }
            }
        }

        LaunchedEffect(activeScreen) {
            if (activeScreen == ActiveScreen.SETTINGS) {
                reviewCoalescer.flushNow()
                photoWrites.awaitPendingWrites()
                totalReviewedCount = withContext(Dispatchers.IO) { photoDao.getTotalReviewedCount() ?: 0L }
            }
        }

        // 系统返回拦截：设置中心、回收站全屏（大图查看由 PhotoViewerOverlay 内部平滑收拢动效接管）
        BackHandler(enabled = activeScreen != ActiveScreen.MAIN) {
            activeScreen = ActiveScreen.MAIN
        }

        // Serialize scan results with accepted review writes, including those from a previous Activity.
        suspend fun scanVisiblePhotos(): List<PhotoItem>? =
            try {
                withContext(Dispatchers.IO) { scanMediaStoreFast() }
            } catch (_: SecurityException) {
                withContext(Dispatchers.Main) {
                    val wasPartialAccess = isPartialAccess
                    updatePermissionStatus()
                    if (hasPermission && wasPartialAccess != isPartialAccess) inventoryRevision++
                }
                null
            }

        val deletionGeneration = (application as MundruApp).libraryDeletionGeneration

        suspend fun syncPhotoLibrary(photos: List<PhotoItem>, scanGeneration: Int) {
            reviewCoalescer.flushNow()
            val canPruneMissingFromCache = hasPermission && !isPartialAccess && photos.isNotEmpty()
            val synchronized = photoWrites.enqueue {
                if (deletionGeneration.get() != scanGeneration) return@enqueue
                photoDatabase.withTransaction {
                    val existingMap = photoDao.getAllPhotosSync().associateBy { it.id }
                    val liveIds = HashSet<Long>(photos.size * 2)
                    val changed = mutableListOf<PhotoEntity>()
                    for (photo in photos) {
                        liveIds.add(photo.id)
                        val existing = existingMap[photo.id]
                        val entity = PhotoEntity(
                            id = photo.id,
                            uriString = photo.uri.toString(),
                            displayName = photo.displayName,
                            dateModified = photo.dateModified,
                            dateTaken = photo.dateTaken,
                            size = photo.size,
                            width = photo.width,
                            height = photo.height,
                            bucketName = photo.bucketName,
                            relativePath = null,
                            isLivePhoto = existing?.isLivePhoto ?: false,
                            motionVideoOffset = existing?.motionVideoOffset ?: 0L,
                            motionVideoLength = existing?.motionVideoLength ?: 0L,
                            isHdr = existing?.isHdr == true || photo.isHdr,
                            viewCount = existing?.viewCount ?: 0,
                            lastViewedAt = existing?.lastViewedAt ?: 0L,
                            dHash = existing?.dHash
                        )
                        if (entity != existing) changed.add(entity)
                    }
                    if (changed.isNotEmpty()) {
                        photoDao.insertOrUpdateAll(changed)
                        photoMutationEpoch.incrementAndGet()
                    }
                    // 全量相册授权下，同步清理外部系统相册已永久删除的残留幽灵行（审阅次数自动归档不丢失），
                    // 彻底杜绝冷启快启抽中幽灵行后被裁剪导致 15 张缩水成 12/5 张。
                    if (canPruneMissingFromCache) {
                        val activeRoomIds = photoDao.getAllActivePhotosSync().mapTo(HashSet()) { it.id }
                        val staleUris = existingMap.values.mapNotNull { entity ->
                            if (entity.id !in liveIds && entity.id in activeRoomIds) entity.uriString else null
                        }
                        if (staleUris.isNotEmpty()) {
                            photoDao.removeConfirmedDeletedPhotos(staleUris)
                            photoMutationEpoch.incrementAndGet()
                        }
                    }
                }
            }
            synchronized.join()
        }

        suspend fun scanAndSyncLibrary(revision: Int): LibrarySnapshot? {
            val generation = deletionGeneration.get()
            val photos = scanVisiblePhotos() ?: return null
            currentCoroutineContext().ensureActive()
            if (photos.isNotEmpty()) syncPhotoLibrary(photos, generation)
            if (deletionGeneration.get() != generation) return null
            return withContext(Dispatchers.Default) {
                LibrarySnapshot(photos, photos.mapTo(HashSet(photos.size)) { it.id }, revision)
            }
        }

        suspend fun loadVisiblePhotoStates(visibleIds: Set<Long>): Map<Long, ActivePhotoState> {
            val epochBefore = photoMutationEpoch.get()
            val cachedStates = cachedStatesRef[0]
            if (cachedStates != null && cachedStates.first == epochBefore && cachedStates.second === visibleIds) {
                return cachedStates.third
            }
            reviewCoalescer.flushNow()
            photoWrites.awaitPendingWrites()
            val epochAfterAwait = photoMutationEpoch.get()
            val loaded = withContext(Dispatchers.IO) {
                buildMap(visibleIds.size) {
                    for (state in photoDao.getActivePhotoStates()) {
                        if (state.id in visibleIds) put(state.id, state)
                    }
                }
            }
            if (photoMutationEpoch.get() == epochAfterAwait) {
                cachedStatesRef[0] = Triple(epochAfterAwait, visibleIds, loaded)
            }
            return loaded
        }

        // 空闲门控等待器：快速连滑、漩涡转场或切出主界面时自动退让，彻底消除后台 IO/LOS 分配与滑卡争抢
        suspend fun waitForDeckIdle(requiredIdleMs: Long) {
            while (true) {
                if (vortexState.isActive || activeScreen != ActiveScreen.MAIN) {
                    delay(180L)
                    continue
                }
                val remain = DeckIdleWorkPolicy.remainingIdleDelayMs(
                    nowElapsedMs = SystemClock.elapsedRealtime(),
                    lastInteractionElapsedMs = lastDeckInteractionMsRef[0],
                    requiredIdleMs = requiredIdleMs
                )
                if (remain <= 0L) return
                delay(remain.coerceAtMost(300L))
            }
        }

        // 后台空闲门控补齐实况/HDR 角标与 dHash：
        // 1. 连滑期间零 FUSE 扫描、零 512KB LOS 分配、零单条 SQLite 事务洪峰；
        // 2. 停留在单张照片 >=450ms 时优先补齐当前顶卡；停滑 >=1.4s 后复用单块 64KB 缓冲扫描余下照片并单事务批量落库；
        // 3. 停滑 >=2.8s 后温和计算最多 8 张时间邻居 dHash 并单事务批量落库。
        fun launchBackgroundEnrichment(
            batch: List<PhotoItem>,
            activePhotos: List<PhotoItem>,
            dHashMap: Map<Long, Long>
        ) {
            enrichBatchJob?.cancel()
            enrichBatchJob = coroutineScope.launch(Dispatchers.IO) {
                val scratch = MotionPhotoParser.allocateScratchBuffer()
                val parsedIds = HashSet<Long>(batch.size * 2)

                // 阶段 A：用户停留在当前首图 >=450ms 时优先识别当前顶卡角标（兼顾快滑零开销与慢看即时出标）
                waitForDeckIdle(DeckIdleWorkPolicy.FRONT_METADATA_IDLE_MS)
                if (!isActive) return@launch
                val currentFront = withContext(Dispatchers.Main) { sessionState.currentPhoto }
                if (currentFront != null && !currentFront.isLivePhoto && currentFront.motionVideoLength == 0L) {
                    val mediaMeta = MotionPhotoParser.parse(
                        context = this@MainActivity,
                        uri = currentFront.uri,
                        displayName = currentFront.displayName,
                        scratchBuffer = scratch
                    )
                    parsedIds.add(currentFront.id)
                    val finalLength = if (mediaMeta.isMotionPhoto) mediaMeta.videoLength else -1L
                    val isHdr = mediaMeta.isHdr || currentFront.isHdr
                    val frontPatch = MotionHdrUpdate(
                        id = currentFront.id,
                        isLivePhoto = mediaMeta.isMotionPhoto,
                        offset = mediaMeta.videoOffset,
                        length = finalLength,
                        isHdr = isHdr
                    )
                    photoMutationEpoch.incrementAndGet()
                    photoWrites.enqueue { photoDao.updateMotionAndHdrBatch(listOf(frontPatch)) }
                    if (mediaMeta.isMotionPhoto || isHdr) {
                        val enriched = currentFront.copy(
                            isLivePhoto = mediaMeta.isMotionPhoto,
                            motionVideoOffset = mediaMeta.videoOffset,
                            motionVideoLength = finalLength,
                            isHdr = isHdr
                        )
                        withContext(Dispatchers.Main) {
                            sessionState = sessionState.updatePhotoMetadata(enriched)
                        }
                    }
                }

                // 阶段 B：仅在完全停止连续滑卡 >=1.4s 后，逐张温和补齐本批剩余未解析照片，单事务批量落库
                val pendingPatches = ArrayList<MotionHdrUpdate>(batch.size)
                val uiEnriched = ArrayList<PhotoItem>()
                try {
                    for (photo in batch) {
                        if (!isActive) break
                        if (photo.id in parsedIds || photo.isLivePhoto || photo.motionVideoLength != 0L) continue
                        waitForDeckIdle(DeckIdleWorkPolicy.BATCH_METADATA_IDLE_MS)
                        if (!isActive) break

                        val mediaMeta = MotionPhotoParser.parse(
                            context = this@MainActivity,
                            uri = photo.uri,
                            displayName = photo.displayName,
                            scratchBuffer = scratch
                        )
                        val finalLength = if (mediaMeta.isMotionPhoto) mediaMeta.videoLength else -1L
                        val isHdr = mediaMeta.isHdr || photo.isHdr
                        pendingPatches.add(
                            MotionHdrUpdate(
                                id = photo.id,
                                isLivePhoto = mediaMeta.isMotionPhoto,
                                offset = mediaMeta.videoOffset,
                                length = finalLength,
                                isHdr = isHdr
                            )
                        )
                        if (mediaMeta.isMotionPhoto || isHdr) {
                            uiEnriched.add(
                                photo.copy(
                                    isLivePhoto = mediaMeta.isMotionPhoto,
                                    motionVideoOffset = mediaMeta.videoOffset,
                                    motionVideoLength = finalLength,
                                    isHdr = isHdr
                                )
                            )
                        }
                    }
                } finally {
                    if (pendingPatches.isNotEmpty()) {
                        val snapshot = ArrayList(pendingPatches)
                        photoMutationEpoch.incrementAndGet()
                        photoWrites.enqueue { photoDao.updateMotionAndHdrBatch(snapshot) }
                    }
                }
                if (isActive && uiEnriched.isNotEmpty()) {
                    withContext(Dispatchers.Main) {
                        var updated = sessionState
                        for (item in uiEnriched) {
                            updated = updated.updatePhotoMetadata(item)
                        }
                        sessionState = updated
                    }
                }
            }

            dHashIndexJob?.cancel()
            dHashIndexJob = coroutineScope.launch(Dispatchers.IO) {
                waitForDeckIdle(DeckIdleWorkPolicy.DHASH_INDEX_IDLE_MS)
                if (!isActive) return@launch
                val candidates = PerceptualHash.findTimeNeighborCandidates(
                    photos = activePhotos,
                    existingDHashes = dHashMap,
                    maxCandidates = DeckIdleWorkPolicy.DHASH_MAX_PER_IDLE_BURST,
                    skipIds = if (deckSession.failedHashVersions.isEmpty()) emptySet() else {
                        activePhotos.mapNotNullTo(HashSet()) { photo ->
                            photo.id.takeIf { deckSession.failedHashVersions[it] == photo.dateModified }
                        }
                    }
                )
                if (candidates.isEmpty()) return@launch
                val computed = ArrayList<Pair<Long, Long>>(candidates.size)
                try {
                    for (candidate in candidates) {
                        if (!isActive) break
                        waitForDeckIdle(DeckIdleWorkPolicy.DHASH_INDEX_IDLE_MS)
                        if (!isActive) break
                        val hash = PerceptualHash.computeFromUri(contentResolver, candidate.uri)
                        if (hash != null) {
                            computed.add(candidate.id to hash)
                            deckSession.failedHashVersions.remove(candidate.id)
                        } else {
                            deckSession.failedHashVersions[candidate.id] = candidate.dateModified
                        }
                        delay(DeckIdleWorkPolicy.DHASH_STEP_PAUSE_MS)
                    }
                } finally {
                    if (computed.isNotEmpty()) {
                        val snapshot = ArrayList(computed)
                        photoMutationEpoch.incrementAndGet()
                        photoWrites.enqueue { photoDao.updateDHashBatch(snapshot) }
                    }
                }
            }
        }

        // 后台静默刷新 MediaStore 增量库（点刷新换批或冷启动秒起盘后零等待，同时保持相册库存实时新鲜）
        fun syncLibrarySilentlyInBackground(pruneUpcomingDeck: Boolean = false) {
            backgroundLibrarySyncJob?.cancel()
            libraryReconciliationPending = true
            val revision = inventoryRevision
            backgroundLibrarySyncJob = coroutineScope.launch(Dispatchers.IO) {
                val scanned = scanAndSyncLibrary(revision) ?: return@launch
                withContext(Dispatchers.Main) {
                    if (!hasPermission || revision != inventoryRevision) return@withContext
                    librarySnapshot = scanned
                    lastLibraryScanElapsedMs = SystemClock.elapsedRealtime()
                    libraryReconciliationPending = false
                    if (pruneUpcomingDeck) {
                        sessionState = sessionState.pruneMissingUpcoming(scanned.ids)
                    }
                }
            }
        }

        // 极速抽样核心：
        // 1. 二次冷启动默认先走 Room 活跃索引秒起盘（~10ms 读库 + 抽样 + 并发预解前 3 张），跳过阻塞式 MediaStore 全库扫描；
        //    首图就绪后立即暗房显影并后台静默同步对账；若首次安装缓存为空或首图失效则无缝回退全量扫描；
        // 2. 漩涡切批与切模式沿用零 MediaStore 阻塞路径，并发保障第 1..3 张可见卡驻留显存，杜绝黑卡到模糊的慢跳变。
        suspend fun computeNextBatchFast(
            mode: SamplingMode,
            batchSize: Int,
            albumBucket: String?,
            monthBucket: MonthBucket?,
            forceBlockingScan: Boolean,
            isVortexTransition: Boolean,
            allowCachedFastStart: Boolean = false,
            loadCardsInDeck: Boolean = false,
            excludedColdStartPhotoId: Long? = null
        ): BatchLoadResult {
            val imageLoader = Coil.imageLoader(this@MainActivity)

            fun hasModeCandidates(activePhotos: List<PhotoItem>): Boolean = when (mode) {
                SamplingMode.ALBUM_CLEANUP -> activePhotos.any { albumBucket == null || it.bucketName == albumBucket }
                SamplingMode.MONTH_CLEANUP -> monthBucket?.let { mb ->
                    activePhotos.any {
                        val t = if (it.dateTaken > 0) it.dateTaken else it.dateModified
                        t in mb.startMillis until mb.endMillis
                    }
                } ?: activePhotos.isNotEmpty()
                SamplingMode.TIME_CAPSULE -> activePhotos.any {
                    val t = if (it.dateTaken > 0) it.dateTaken else it.dateModified
                    t > 0L && (System.currentTimeMillis() - t) >= 30L * 24 * 3600 * 1000L
                }
                SamplingMode.RANDOM_WALK -> activePhotos.isNotEmpty()
                SamplingMode.LARGE_PHOTO_CLEANUP -> activePhotos.any { it.hasKnownFileSize }
            }

            // Warm transitions prepare the visible cards before handing the stage to the new batch.
            suspend fun prewarmVisibleCards(batch: List<PhotoItem>) {
                val front = batch[0]
                val second = batch.getOrNull(1)
                val third = batch.getOrNull(2)

                val prewarmJob = prewarmLargePhotoJob
                val prewarmRelevant = prewarmJob != null && prewarmJob.isActive &&
                    (front.id in prewarmLargePhotoIds || (second != null && second.id in prewarmLargePhotoIds))
                if (prewarmRelevant) {
                    withTimeoutOrNull(DeckIdleWorkPolicy.FRONT_PREWARM_TIMEOUT_MS) { prewarmJob.join() }
                } else {
                    prewarmJob?.cancel()
                }

                val frontKey = coil.memory.MemoryCache.Key(deckCardMemoryCacheKey(front, deckImageWidthPx))
                val frontAlreadyCached = imageLoader.memoryCache?.get(frontKey) != null

                val secondKey = second?.let {
                    coil.memory.MemoryCache.Key(deckCardMemoryCacheKey(it, deckImageWidthPx))
                }
                val secondAlreadyCached = secondKey != null && imageLoader.memoryCache?.get(secondKey) != null
                val secondTimeoutMs = if (second != null && !secondAlreadyCached) {
                    val hasFastThumb = withContext(Dispatchers.IO) {
                        hasFastThumbOnDisk(this@MainActivity, second, deckImageWidthPx)
                    }
                    DeckIdleWorkPolicy.secondCardPrewarmTimeoutMs(
                        mode = mode,
                        sizeBytes = second.size,
                        displayName = second.displayName,
                        hasFastThumbOnDisk = hasFastThumb,
                        isVortexTransition = isVortexTransition
                    )
                        .let { if (isVortexTransition) it else it.coerceAtMost(380L) }
                } else 0L

                val thirdKey = third?.let {
                    coil.memory.MemoryCache.Key(deckCardMemoryCacheKey(it, deckImageWidthPx))
                }
                val thirdAlreadyCached = thirdKey != null && imageLoader.memoryCache?.get(thirdKey) != null
                val thirdTimeoutMs = if (third != null && !thirdAlreadyCached) {
                    val hasFastThumb = withContext(Dispatchers.IO) {
                        hasFastThumbOnDisk(this@MainActivity, third, deckImageWidthPx)
                    }
                    DeckIdleWorkPolicy.thirdCardPrewarmTimeoutMs(
                        mode = mode,
                        sizeBytes = third.size,
                        displayName = third.displayName,
                        hasFastThumbOnDisk = hasFastThumb,
                        isVortexTransition = isVortexTransition
                    )
                        .let { if (isVortexTransition) it else it.coerceAtMost(300L) }
                } else 0L

                val frontTimeoutMs = if (isVortexTransition) {
                    DeckIdleWorkPolicy.FRONT_PREWARM_TIMEOUT_MS
                } else 520L

                // 绑定至当前批次专属的可取消 Job：本批超时放行后允许后排卡继续解完，但一旦用户连按刷新立即取消腾空 2 路解码池
                batchPrewarmJob?.cancel()
                val batchJob = SupervisorJob(coroutineScope.coroutineContext[Job])
                batchPrewarmJob = batchJob
                val prewarmScope = CoroutineScope(Dispatchers.IO + batchJob)

                val frontTask = if (!frontAlreadyCached) {
                    prewarmScope.launch {
                        imageLoader.execute(buildDeckCardImageRequest(this@MainActivity, front, deckImageWidthPx, "batch-prewarm"))
                    }
                } else null
                val secondTask = if (second != null && secondTimeoutMs > 0L) {
                    prewarmScope.launch {
                        imageLoader.execute(buildDeckCardImageRequest(this@MainActivity, second, deckImageWidthPx, "batch-prewarm"))
                    }
                } else null
                val thirdTask = if (third != null && thirdTimeoutMs > 0L) {
                    prewarmScope.launch {
                        imageLoader.execute(buildDeckCardImageRequest(this@MainActivity, third, deckImageWidthPx, "batch-prewarm"))
                    }
                } else null

                coroutineScope {
                    val waitFront = frontTask?.let { task ->
                        launch { withTimeoutOrNull(frontTimeoutMs) { task.join() } }
                    }
                    val waitSecond = secondTask?.let { task ->
                        launch { withTimeoutOrNull(secondTimeoutMs) { task.join() } }
                    }
                    val waitThird = thirdTask?.let { task ->
                        launch { withTimeoutOrNull(thirdTimeoutMs) { task.join() } }
                    }
                    waitFront?.join()
                    waitSecond?.join()
                    waitThird?.join()
                }
            }

            val revision = inventoryRevision
            val cached = librarySnapshot?.takeIf { it.revision == revision }

            // 极速冷启路径：直接复用 Room 活跃照片缓存秒起盘，彻底跳过阻塞式 MediaStore 全库扫描与写库
            if (allowCachedFastStart && cached == null && hasPermission && !isPartialAccess) {
                reviewCoalescer.flushNow()
                photoWrites.awaitPendingWrites()
                val fastLoaded = withContext(Dispatchers.IO) {
                    val activeEntities = photoDao.getAllActivePhotosSync()
                    if (!ColdStartLoadPolicy.canUseCachedFastStart(
                            allowCachedFastStart = true,
                            hasMemorySnapshot = false,
                            cachedActivePhotoCount = activeEntities.size
                        )
                    ) {
                        return@withContext null
                    }
                    val activePhotos = ArrayList<PhotoItem>(activeEntities.size)
                    val activeIds = HashSet<Long>(activeEntities.size * 2)
                    val reviewStates = HashMap<Long, PhotoEntity>(activeEntities.size * 2)
                    val hashMap = HashMap<Long, Long>(activeEntities.size / 4 + 16)
                    for (entity in activeEntities) {
                        activePhotos.add(entity.toPhotoItem())
                        activeIds.add(entity.id)
                        reviewStates[entity.id] = entity
                        entity.dHash?.let { hashMap[entity.id] = it }
                    }
                    Triple(activePhotos to activeIds, reviewStates, hashMap)
                }

                if (fastLoaded != null) {
                    val (activePhotos, activeIds) = fastLoaded.first
                    val reviewStates = fastLoaded.second
                    val dHashMap = fastLoaded.third
                    val oversampleSize = if (activePhotos.size > batchSize) {
                        (batchSize + 15).coerceAtMost(activePhotos.size)
                    } else {
                        batchSize
                    }
                    val fastBatch = withContext(Dispatchers.Default) {
                        samplingEngine.generateBatch(
                            mode = mode,
                            allPhotos = activePhotos,
                            batchSize = oversampleSize,
                            reviewStates = reviewStates,
                            targetAlbumBucket = albumBucket,
                            targetMonthBucket = monthBucket,
                            dHashMap = dHashMap
                        )
                    }
                    val (visibleFastBatch, confirmedMissingIds) = if (fastBatch.isEmpty()) {
                        emptyList<PhotoItem>() to emptySet<Long>()
                    } else withContext(Dispatchers.IO) {
                        // 单次 IN (...) 主键存在性校验（~2ms）：剔除外部已删幽灵行并从超采样池补满精确 batchSize
                        val presence = contentResolver.checkMediaPresence(fastBatch.map { it.uri })
                        val missingIds = fastBatch.mapNotNull { if (presence[it.uri] == false) it.id else null }.toSet()
                        val verified = fastBatch.filter { presence[it.uri] != false }.take(batchSize)
                        verified to missingIds
                    }
                    val fastBatchStunted = ColdStartLoadPolicy.isFastBatchStunted(
                        verifiedCount = visibleFastBatch.size,
                        requestedBatchSize = batchSize,
                        sampledCount = fastBatch.size
                    )
                    if (!fastBatchStunted && !ColdStartLoadPolicy.shouldFallbackToFullScan(visibleFastBatch.size, DecodeState.PENDING)) {
                        val snapshotPhotos = if (confirmedMissingIds.isEmpty()) {
                            activePhotos
                        } else {
                            activePhotos.filter { it.id !in confirmedMissingIds }
                        }
                        val snapshotIds = if (confirmedMissingIds.isEmpty()) {
                            activeIds
                        } else {
                            HashSet(activeIds).apply { removeAll(confirmedMissingIds) }
                        }
                        librarySnapshot = LibrarySnapshot(snapshotPhotos, snapshotIds, revision)
                        return BatchLoadResult(
                            batch = visibleFastBatch,
                            inCooldown = false,
                            activePhotos = snapshotPhotos,
                            dHashMap = dHashMap,
                            usedCachedFastStart = true
                        )
                    }
                }
            }

            val snapshot = if (forceBlockingScan || cached == null) {
                val scanned = scanAndSyncLibrary(revision)
                if (hasPermission && revision == inventoryRevision) {
                    if (scanned != null) {
                        librarySnapshot = scanned
                        lastLibraryScanElapsedMs = SystemClock.elapsedRealtime()
                        libraryReconciliationPending = false
                    }
                    scanned ?: cached
                } else null
            } else cached

            if (snapshot == null || snapshot.photos.isEmpty()) {
                return BatchLoadResult(
                    batch = emptyList(),
                    inCooldown = false,
                    activePhotos = emptyList(),
                    dHashMap = emptyMap(),
                    usedCachedFastStart = false
                )
            }

            val states = loadVisiblePhotoStates(snapshot.ids)
            val result = withContext(Dispatchers.Default) {
                val activePhotos = snapshot.activePhotos(states, excludedColdStartPhotoId)
                val dHashMap = HashMap<Long, Long>()
                for ((id, state) in states) {
                    state.dHash?.let { dHashMap[id] = it }
                }
                val batch = samplingEngine.generateBatch(
                    mode = mode,
                    allPhotos = activePhotos,
                    batchSize = batchSize,
                    reviewStates = states,
                    targetAlbumBucket = albumBucket,
                    targetMonthBucket = monthBucket,
                    dHashMap = dHashMap
                ).map { states.getValue(it.id).applyDisplayMetadata(it) }
                BatchLoadResult(
                    batch = batch,
                    inCooldown = batch.isEmpty() && hasModeCandidates(activePhotos),
                    activePhotos = activePhotos,
                    dHashMap = dHashMap,
                    usedCachedFastStart = false
                )
            }

            if (result.batch.isNotEmpty() && !loadCardsInDeck) {
                prewarmVisibleCards(result.batch)
            }

            return result
        }

        // 重新加载批次：立即取消上一批次后台 IO 任务避免争抢 CPU/锁，再启用 AGSL 液态漩涡无缝换批
        fun reloadBatch(
            mode: SamplingMode,
            refreshLibrary: Boolean = false,
            useVortex: Boolean = librarySnapshot != null && !isLoading,
            allowCachedFastStart: Boolean = false,
            excludedColdStartPhotoId: Long? = null
        ) {
            val animate = useVortex && librarySnapshot != null
            if (BuildConfig.PERFORMANCE_PROFILE) vortexState.measureRefresh(animate)
            markDeckInteraction()
            libraryReconciliationPending = shouldReconcileLibraryAfterSwap(
                refreshRequested = refreshLibrary,
                hasSuccessfulScan = lastLibraryScanElapsedMs > 0L,
                pendingReconciliation = libraryReconciliationPending
            )
            reloadBatchJob?.cancel()
            batchPrewarmJob?.cancel()
            enrichBatchJob?.cancel()
            dHashIndexJob?.cancel()
            backgroundLibrarySyncJob?.cancel()
            coldStartDeckLoad?.reconciliationStarted = true
            val batchSize = currentBatchSize
            val albumBucket = selectedAlbumBucket
            val monthBucket = selectedMonthBucket

            if (animate) {
                // 零转圈极速换批：旧舞台旋卷吸入期间并发完成 ~25ms 抽样与首图独占预解码
                reloadBatchJob = coroutineScope.launch {
                    var preparedActive: List<PhotoItem> = emptyList()
                    var preparedHashes: Map<Long, Long> = emptyMap()
                    var preparedBatch: List<PhotoItem> = emptyList()

                    vortexState.runTransition(
                        onStartHaptic = { HapticFeedback.tick(this@MainActivity) },
                        onEmergeHaptic = { HapticFeedback.click(this@MainActivity) },
                        prepareNextBatch = {
                            val result = computeNextBatchFast(
                                mode = mode,
                                batchSize = batchSize,
                                albumBucket = albumBucket,
                                monthBucket = monthBucket,
                                forceBlockingScan = false,
                                isVortexTransition = true,
                                allowCachedFastStart = false
                            )
                            preparedBatch = result.batch
                            preparedActive = result.activePhotos
                            preparedHashes = result.dHashMap
                            return@runTransition {
                                coldStartDeckLoad = null
                                isBatchInCooldown = result.inCooldown
                                sessionState = DeckSessionState.startBatch(result.batch)
                                if (BuildConfig.PERFORMANCE_PROFILE) {
                                    vortexState.measureBatch(result.batch.firstOrNull()?.id)
                                }
                                // 奇点同步切齐顶部氛围背景（此时 isAmbientAnimatingState 保持 false，零顶栏 5 枚液态玻璃 120fps 实时重绘）
                                result.batch.firstOrNull()?.let { newFront ->
                                    lastAmbientSwitchMsRef[0] = 0L
                                    stableAmbientPhoto = newFront
                                }
                                isLoading = false
                            }
                        }
                    )

                    launchBackgroundEnrichment(preparedBatch, preparedActive, preparedHashes)
                    if (libraryReconciliationPending) {
                        // 等待连按刷新停手空闲 >= 1.2s 后再静默同步 MediaStore，彻底消除连按期间向写队列灌入全表事务
                        waitForDeckIdle(1_200L)
                        if (isActive && libraryReconciliationPending) {
                            syncLibrarySilentlyInBackground(pruneUpcomingDeck = true)
                        }
                    }
                }
            } else {
                // 首次冷启动路径：优先走 Room 缓存秒起盘并后置 MediaStore 静默对账，shader 预热让位于首图解码
                coldStartDeckLoad = null
                isLoading = true
                reloadBatchJob = coroutineScope.launch {
                    val cached = librarySnapshot
                    val loadCardsInDeck = allowCachedFastStart || excludedColdStartPhotoId != null
                    val result = computeNextBatchFast(
                        mode = mode,
                        batchSize = batchSize,
                        albumBucket = albumBucket,
                        monthBucket = monthBucket,
                        forceBlockingScan = refreshLibrary || cached == null,
                        isVortexTransition = false,
                        allowCachedFastStart = allowCachedFastStart,
                        loadCardsInDeck = loadCardsInDeck,
                        excludedColdStartPhotoId = excludedColdStartPhotoId
                    )
                    val deckLoad = if (loadCardsInDeck && result.batch.isNotEmpty()) {
                        ColdStartDeckLoad(result.batch, result.usedCachedFastStart)
                    } else null
                    coldStartDeckLoad = deckLoad
                    isBatchInCooldown = result.inCooldown
                    sessionState = DeckSessionState.startBatch(result.batch)
                    if (deckLoad != null) {
                        stableAmbientPhoto = null
                        val frontState = ColdStartLoadPolicy.awaitFrontDecode(snapshotFlow { deckLoad.frontState })
                        if (result.usedCachedFastStart && ColdStartLoadPolicy.shouldFallbackToFullScan(
                                result.batch.size, frontState
                            )
                        ) return@launch
                    }
                    result.batch.firstOrNull()?.takeUnless { it.id in deckLoad?.placeholderIds.orEmpty() }?.let { newFront ->
                        lastAmbientSwitchMsRef[0] = 0L
                        stableAmbientPhoto = newFront
                    }
                    isLoading = false

                    launchBackgroundEnrichment(result.batch, result.activePhotos, result.dHashMap)
                }
            }
        }

        val startupLoad = coldStartDeckLoad
        val showingStartupFront = startupLoad != null && !startupLoad.advancedPastFront &&
            sessionState.currentPhoto?.id == startupLoad.frontId
        LaunchedEffect(startupLoad, startupLoad?.frontState, showingStartupFront, isLoading) {
            if (startupLoad == null || !startupLoad.usedCachedFastStart || startupLoad.reconciliationStarted) {
                return@LaunchedEffect
            }
            if (showingStartupFront && startupLoad.frontState == DecodeState.FAILED) {
                reloadBatch(
                    currentMode, refreshLibrary = true, useVortex = false,
                    excludedColdStartPhotoId = startupLoad.frontId
                )
            } else if (!isLoading && (!showingStartupFront || startupLoad.frontState == DecodeState.READY)) {
                withTimeoutOrNull(600L) {
                    snapshotFlow { startupLoad.placeholderIds.isEmpty() }.first { it }
                }
                waitForDeckIdle(900L)
                if (isActive && coldStartDeckLoad === startupLoad && !startupLoad.reconciliationStarted) {
                    startupLoad.reconciliationStarted = true
                    syncLibrarySilentlyInBackground(pruneUpcomingDeck = true)
                }
            }
        }

        var hasCompletedInitialLoad by remember { mutableStateOf(false) }
        LaunchedEffect(inventoryRevision) {
            prewarmLargePhotoJob?.cancel()
            if (!hasCompletedInitialLoad) {
                hasCompletedInitialLoad = true
                if (sessionState.initialBatchCount > 0) {
                    syncLibrarySilentlyInBackground(pruneUpcomingDeck = true)
                } else {
                    reloadBatch(currentMode, refreshLibrary = true, allowCachedFastStart = true)
                }
            } else if (activeScreen == ActiveScreen.RECYCLE_BIN) {
                // 在回收站彻底删除后，绝不在底层主舞台触发全屏 AGSL 漩涡或强制重组导致回收站页面闪动；
                // 等待网格补位动效丝滑落定后，静默在 IO 线程刷新图库快照即可。
                delay(460L)
                syncLibrarySilentlyInBackground(pruneUpcomingDeck = true)
            } else if (activeScreen == ActiveScreen.MAIN && sessionState.isBatchComplete) {
                syncLibrarySilentlyInBackground()
            } else {
                reloadBatch(currentMode, refreshLibrary = true, useVortex = false, allowCachedFastStart = false)
            }
        }

        // 每进程冷启首屏落地后静默预热一次景深模糊与 AGSL 漩涡着色器管线（绝不抢占冷启前 100ms 首图解码）
        LaunchedEffect(isLoading) {
            if (!isLoading) {
                val app = applicationContext
                val density = resources.displayMetrics.density
                withContext(Dispatchers.Default) {
                    delay(140L)
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                        DeckShaderWarmup.prepare(app, density) { isActive }
                    }
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        DeckShaderWarmup.prepareVortexShader(app)
                    }
                }
            }
        }

        // 展开模式菜单期间（手指正瞄准「大图专清」的 ~300-600ms 黄金窗口），静默串联预解码前 3 张最大体积未冷却照片进显存，
        // 确保冷启动切入「大图专清」时第 1 张清晰画面与第 2、3 张模糊景深卡同屏秒出、零黑卡过渡。
        LaunchedEffect(showModeSelector, currentLibrarySnapshot, currentMode, deckImageWidthPx) {
            prewarmLargePhotoJob?.cancel()
            val snapshot = currentLibrarySnapshot ?: return@LaunchedEffect
            if (!showModeSelector || currentMode == SamplingMode.LARGE_PHOTO_CLEANUP || snapshot.photos.isEmpty()) return@LaunchedEffect
            val imageLoader = Coil.imageLoader(this@MainActivity)
            prewarmLargePhotoJob = coroutineScope.launch(Dispatchers.IO) {
                val states = loadVisiblePhotoStates(snapshot.ids)
                val activePhotos = snapshot.activePhotos(states)
                val topCandidates = samplingEngine.generateBatch(
                    mode = SamplingMode.LARGE_PHOTO_CLEANUP,
                    allPhotos = activePhotos,
                    batchSize = DeckIdleWorkPolicy.MENU_LARGE_PREWARM_COUNT,
                    reviewStates = states
                )
                if (topCandidates.isEmpty()) return@launch
                val stillVisible = withContext(Dispatchers.Main) {
                    if (!hasPermission || snapshot.revision != inventoryRevision) return@withContext false
                    prewarmLargePhotoIds = topCandidates.mapTo(HashSet(topCandidates.size)) { it.id }
                    true
                }
                if (!stillVisible) return@launch
                // 先并行为第 1、2 张大卡解码（精准契合 2 路解码池），再顺手预热第 3 张
                val firstTwo = topCandidates.take(2).filter { candidate ->
                    val key = coil.memory.MemoryCache.Key(deckCardMemoryCacheKey(candidate, deckImageWidthPx))
                    candidate.id !in coldStartDeckLoad?.prewarmingIds.orEmpty() && imageLoader.memoryCache?.get(key) == null
                }
                if (firstTwo.isNotEmpty()) {
                    coroutineScope {
                        firstTwo.forEach { candidate ->
                            launch(Dispatchers.IO) {
                                imageLoader.execute(
                                    buildDeckCardImageRequest(this@MainActivity, candidate, deckImageWidthPx, "large-menu")
                                )
                            }
                        }
                    }
                }
                val third = topCandidates.getOrNull(2)
                if (isActive && third != null && third.id !in coldStartDeckLoad?.prewarmingIds.orEmpty()) {
                    val key = coil.memory.MemoryCache.Key(deckCardMemoryCacheKey(third, deckImageWidthPx))
                    if (imageLoader.memoryCache?.get(key) == null) {
                        imageLoader.execute(
                            buildDeckCardImageRequest(this@MainActivity, third, deckImageWidthPx, "large-menu")
                        )
                    }
                }
            }
        }

        // 滚动前瞻单并发预解码（按批次常驻 + snapshotFlow.conflate）：
        // 绝不因 currentIndex 前进而中途打断正在进行的 BitmapFactory.decodeStream（彻底杜绝 InterruptedIOException 与重复解码），
        // 每次顺滑解完当前前瞻图入显存后再自动取最新索引推进，覆盖整批第 2~15 张零卡顿。
        val lookaheadBatchHeadId = sessionState.visibleDeck.firstOrNull()?.id
        LaunchedEffect(lookaheadBatchHeadId, isLoading, activeScreen, deckImageWidthPx) {
            if (isLoading || activeScreen != ActiveScreen.MAIN || lookaheadBatchHeadId == null) {
                return@LaunchedEffect
            }
            val imageLoader = Coil.imageLoader(this@MainActivity)
            snapshotFlow {
                if (vortexState.isActive || sessionState.isBatchComplete) -1 else sessionState.currentIndex
            }
                .distinctUntilChanged()
                .conflate()
                .collect { idx ->
                    if (idx < 0) return@collect
                    val deck = sessionState.visibleDeck
                    val targetIndices = DeckIdleWorkPolicy.selectLookaheadIndices(
                        deckSize = deck.size,
                        currentIndex = idx,
                        isCachedAt = { i ->
                            // 仅跳过仍在占位期且正由冷启卡堆自行挂载解码的卡片，首 3 张解完后立即恢复全批前瞻预解码
                            val mountedInStartupDeck = deck[i].id in coldStartDeckLoad?.placeholderIds.orEmpty()
                            val key = coil.memory.MemoryCache.Key(
                                deckCardMemoryCacheKey(deck[i], deckImageWidthPx)
                            )
                            mountedInStartupDeck || imageLoader.memoryCache?.get(key) != null
                        }
                    )
                    if (targetIndices.isEmpty()) return@collect
                    withContext(Dispatchers.IO) {
                        for (i in targetIndices) {
                            if (!isActive) break
                            val photo = deck[i]
                            val key = coil.memory.MemoryCache.Key(
                                deckCardMemoryCacheKey(photo, deckImageWidthPx)
                            )
                            if (imageLoader.memoryCache?.get(key) == null) {
                                imageLoader.execute(
                                    buildDeckCardImageRequest(this@MainActivity, photo, deckImageWidthPx, "deck-lookahead")
                                )
                            }
                        }
                    }
                }
        }

        // 首屏静置后温和单纤程预热「大图专清」重型 PNG 进私有缩略缓存，
        // 严格受空闲门控约束：一旦用户开始快速连滑立即退让，绝不与滑卡争抢 CPU / IO。
        LaunchedEffect(allLibraryPhotos, isLoading, deckImageWidthPx) {
            if (isLoading || allLibraryPhotos.isEmpty()) return@LaunchedEffect
            delay(900L)
            val imageLoader = Coil.imageLoader(this@MainActivity)
            val fastThumbCache = (application as MundruApp).deckFastThumbCache
            withContext(Dispatchers.IO) {
                val topHeavy = allLibraryPhotos
                    .asSequence()
                    .filter { it.hasKnownFileSize && it.size >= 2_500_000L && it.displayName.endsWith(".png", ignoreCase = true) }
                    .sortedByDescending { it.size }
                    .take(15)
                    .toList()
                for (photo in topHeavy) {
                    if (!isActive) break
                    waitForDeckIdle(DeckIdleWorkPolicy.HEAVY_PNG_PREWARM_IDLE_MS)
                    if (!isActive) break
                    if (vortexState.isActive) continue
                    if (photo.id in coldStartDeckLoad?.prewarmingIds.orEmpty()) continue
                    val spec = deckCardImageSpec(photo, deckImageWidthPx)
                    if (!spec.useFastThumb || fastThumbCache.isUnencodable(spec.cacheKey) ||
                        hasFastThumbOnDisk(this@MainActivity, photo, deckImageWidthPx)
                    ) continue
                    val request = buildDeckCardImageRequest(this@MainActivity, photo, deckImageWidthPx, "png-disk")
                        .newBuilder()
                        .memoryCachePolicy(CachePolicy.DISABLED)
                        .allowHardware(false)
                        .build()
                    MundruPerfTrace.asyncSection("Mundru:png-disk-prewarm") {
                        // The disk writer can still be compressing this bitmap after execute returns.
                        imageLoader.execute(request)
                    }
                    delay(80L)
                }
            }
        }

        // Mount secondary pages for their entrance and keep them through the slide-out.
        val navEase = remember { CubicBezierEasing(0.22f, 1f, 0.36f, 1f) }
        val mainParallaxState = animateFloatAsState(
            targetValue = when (activeScreen) {
                ActiveScreen.SETTINGS -> 0.24f
                ActiveScreen.RECYCLE_BIN -> -0.24f
                ActiveScreen.MAIN -> 0f
            },
            animationSpec = tween(durationMillis = 290, easing = navEase),
            label = "main_parallax"
        )
        val settingsSlideState = animateFloatAsState(
            targetValue = if (activeScreen == ActiveScreen.SETTINGS) 1f else 0f,
            animationSpec = tween(durationMillis = 290, easing = navEase),
            label = "settings_slide"
        )
        val binSlideState = animateFloatAsState(
            targetValue = if (activeScreen == ActiveScreen.RECYCLE_BIN) 1f else 0f,
            animationSpec = tween(durationMillis = 290, easing = navEase),
            label = "bin_slide"
        )
        val settingsMounted by remember {
            derivedStateOf { activeScreen == ActiveScreen.SETTINGS || settingsSlideState.value > 0f }
        }
        val binMounted by remember {
            derivedStateOf { activeScreen == ActiveScreen.RECYCLE_BIN || binSlideState.value > 0f }
        }
        val isSettingsTransitioning by remember {
            derivedStateOf { settingsSlideState.value in 0.001f..0.999f }
        }
        val isBinTransitioning by remember {
            derivedStateOf { binSlideState.value in 0.001f..0.999f }
        }
        val isPageTransitioning by remember {
            derivedStateOf { isSettingsTransitioning || isBinTransitioning }
        }
        val isMainCovered by remember {
            derivedStateOf { settingsSlideState.value >= 0.999f || binSlideState.value >= 0.999f }
        }

        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.background)
        ) {
            // 常驻底层：主舞台（保持挂载不卸载、进出全程纯 GPU 位移零重组；被全屏覆盖时在绘制层置 alpha=0 跳过后台空绘并屏蔽读屏语义）
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        val covered = settingsSlideState.value >= 0.999f || binSlideState.value >= 0.999f
                        translationX = size.width * mainParallaxState.value
                        alpha = if (covered) 0f else 1f
                    }
                    .then(
                        if (activeScreen != ActiveScreen.MAIN) {
                            Modifier.clearAndSetSemantics { }
                        } else Modifier
                    )
            ) {
                run {
                    val isDarkTheme = when (currentThemeMode) {
                        AppThemeMode.DARK -> true
                        AppThemeMode.LIGHT -> false
                        AppThemeMode.FOLLOW_SYSTEM -> isSystemInDarkTheme()
                    }
                    val backdropState = rememberLiquidBackdropState()

                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(MaterialTheme.colorScheme.background)
                    ) {
                        // 第 1 层：液态玻璃实时采样底层舞台（实时相片氛围流光 + 三层纵深卡堆，作为玻璃兄弟底层，0 递归）
                        // 漩涡换批期间暂停全屏离屏复录，避免顶部 5~6 枚玻璃胶囊重复执行全屏 AGSL 漩涡着色器；旋展结束立刻恢复实时采样
                        val bgColor = MaterialTheme.colorScheme.background
                        val ambientCrossfadeProgress = remember { Animatable(1f) }
                        var ambientSyncNonce by remember { mutableFloatStateOf(0f) }
                        var pendingAmbientSync by remember { mutableStateOf(false) }
                        val isAmbientAnimatingState = remember { mutableStateOf(false) }
                        val horizontalOnlySwipeState = remember { mutableStateOf(false) }
                        val ambientBlurEffect = remember {
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                                android.graphics.RenderEffect.createBlurEffect(
                                    8f, 8f, android.graphics.Shader.TileMode.CLAMP
                                ).asComposeRenderEffect()
                            } else null
                        }
                        val currentPhoto = sessionState.currentPhoto
                        val startupPhotoUnavailable = currentPhoto != null && currentPhoto.id in startupLoad?.placeholderIds.orEmpty()
                        LaunchedEffect(vortexState.isActive) {
                            if (!vortexState.isActive && pendingAmbientSync) {
                                pendingAmbientSync = false
                                ambientSyncNonce += 1f
                            }
                        }
                        LaunchedEffect(currentPhoto?.id, vortexState.isActive, startupPhotoUnavailable) {
                            if (currentPhoto != null && !startupPhotoUnavailable && (!vortexState.isActive || stableAmbientPhoto == null)) {
                                if (stableAmbientPhoto?.id == currentPhoto.id) {
                                    // 漩涡奇点阶段已同步切换完氛围图；旋展收束瞬间递增 1 次信号刷新顶栏液态玻璃采样即归零静息
                                    lastAmbientSwitchMsRef[0] = SystemClock.elapsedRealtime()
                                    if (!MundruPerfTrace.optimizedVortex && !vortexState.isActive) {
                                        ambientSyncNonce += 1f
                                    }
                                    return@LaunchedEffect
                                }
                                val now = SystemClock.elapsedRealtime()
                                val prevSwitch = lastAmbientSwitchMsRef[0]
                                val elapsed = if (prevSwitch > 0L) now - prevSwitch else Long.MAX_VALUE
                                lastAmbientSwitchMsRef[0] = now
                                // 慢速浏览 0ms 瞬切流光；极速连滑 (<240ms) 自动防抖 180ms，彻底杜绝 Crossfade 叠加 3~4 层全宽模糊
                                if (stableAmbientPhoto != null && DeckIdleWorkPolicy.shouldDebounceAmbientUpdate(elapsed)) {
                                    delay(DeckIdleWorkPolicy.RAPID_AMBIENT_DEBOUNCE_MS)
                                }
                                if (stableAmbientPhoto?.id != currentPhoto.id) {
                                    stableAmbientPhoto = currentPhoto
                                    isAmbientAnimatingState.value = true
                                    try {
                                        ambientCrossfadeProgress.snapTo(0f)
                                        ambientCrossfadeProgress.animateTo(
                                            targetValue = 1f,
                                            animationSpec = tween(durationMillis = 260)
                                        )
                                    } finally {
                                        isAmbientAnimatingState.value = false
                                    }
                                }
                            }
                        }
                        val mainGlassCacheKey = remember(
                            isDarkTheme,
                            ambientSyncNonce,
                            trashImpactTrigger,
                            isLoading,
                            sessionState.isBatchComplete,
                            showModeSelector
                        ) {
                            listOf(
                                isDarkTheme,
                                ambientSyncNonce,
                                trashImpactTrigger,
                                isLoading,
                                sessionState.isBatchComplete,
                                showModeSelector
                            )
                        }
                        val mainLiveBackdropUpdates: () -> Boolean = {
                            !isPageTransitioning &&
                                !isMainCovered &&
                                !vortexState.isActive &&
                                (isAmbientAnimatingState.value || trashPullState.floatValue > 0.005f)
                        }
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .liquidBackdropSource(
                                    state = backdropState,
                                    enabled = !vortexState.isActive && !isMainCovered,
                                    pauseRecording = {
                                        isPageTransitioning || DeckIdleWorkPolicy.shouldPauseBackdropRecording(
                                            isHorizontalSwipeOnly = horizontalOnlySwipeState.value,
                                            isTrashPullActive = trashPullState.floatValue > 0.005f,
                                            isAmbientCrossfading = isAmbientAnimatingState.value,
                                            isModeMenuOpen = showModeSelector,
                                            isVortexActive = vortexState.isActive
                                        )
                                    },
                                    invalidationKey = mainGlassCacheKey
                                )
                                .background(bgColor)
                        ) {
                            // Blur the thumbnail in a small layer before scaling it into the stage.
                            val ambientPhoto = stableAmbientPhoto
                            if (ambientPhoto != null && !isLoading) {
                                Crossfade(
                                    targetState = ambientPhoto,
                                    animationSpec = tween(durationMillis = if (vortexState.isActive) 120 else 260),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(340.dp)
                                        .align(Alignment.TopCenter)
                                        .clipToBounds(),
                                    label = "ambient_glass_aura"
                                ) { photo ->
                                    BoxWithConstraints(
                                        modifier = Modifier.fillMaxSize().clipToBounds(),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        val thumbnailWidth = with(LocalDensity.current) { 128.toDp() }
                                            .coerceAtMost(maxWidth)
                                        val thumbnailHeight = thumbnailWidth * (maxHeight / maxWidth.coerceAtLeast(1.dp))
                                        val scale = maxWidth / thumbnailWidth.coerceAtLeast(1.dp) * 1.18f
                                        val auraCacheKey = photo.uri to photo.dateModified
                                        val deckCardKey = deckCardMemoryCacheKey(photo, deckImageWidthPx)
                                        val auraRequest = remember(auraCacheKey, deckCardKey) {
                                            ImageRequest.Builder(this@MainActivity)
                                                .data(photo.uri)
                                                .profileImageSource("ambient")
                                                .size(128, 128)
                                                .memoryCacheKey("ambient:${photo.uri}:${photo.dateModified}")
                                                .placeholderMemoryCacheKey(deckCardKey)
                                                .build()
                                        }
                                        AsyncImage(
                                            model = auraRequest,
                                            contentDescription = null,
                                            contentScale = ContentScale.Crop,
                                            onSuccess = { state ->
                                                (state.result.drawable as? android.graphics.drawable.Animatable)?.stop()
                                                if (!MundruPerfTrace.optimizedVortex) {
                                                    ambientSyncNonce += 1f
                                                } else if (photo.id == stableAmbientPhoto?.id) {
                                                    if (vortexState.isActive) {
                                                        pendingAmbientSync = true
                                                    } else {
                                                        pendingAmbientSync = false
                                                        ambientSyncNonce += 1f
                                                    }
                                                }
                                            },
                                            modifier = Modifier
                                                .size(thumbnailWidth, thumbnailHeight)
                                                .graphicsLayer {
                                                    scaleX = scale
                                                    scaleY = scale
                                                    alpha = if (isDarkTheme) 0.50f else 0.36f
                                                    renderEffect = ambientBlurEffect
                                                }
                                        )
                                        // 底部柔和羽化融入主背景，在 86% 处即完全衰减为纯背景色，彻底杜绝任何硬边缘
                                        Box(
                                            modifier = Modifier
                                                .fillMaxSize()
                                                .background(
                                                    Brush.verticalGradient(
                                                        colorStops = arrayOf(
                                                            0.00f to bgColor.copy(alpha = if (isDarkTheme) 0.14f else 0.16f),
                                                            0.42f to bgColor.copy(alpha = if (isDarkTheme) 0.58f else 0.60f),
                                                            0.84f to bgColor,
                                                            1.00f to bgColor
                                                        )
                                                    )
                                                )
                                        )
                                    }
                                }
                            }

                            Column(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .stableStatusBarsPadding()
                                    .navigationBarsPadding()
                            ) {
                                // 为顶部悬浮液态玻璃操作栏与微型玻璃进度胶囊留出舒展空间
                                Spacer(modifier = Modifier.height(86.dp))

                                // 部分照片权限提示条 (Android 14)
                                AnimatedVisibility(visible = isPartialAccess) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .background(MaterialTheme.colorScheme.surfaceVariant)
                                            .padding(horizontal = 16.dp, vertical = 8.dp),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text(
                                            text = "当前仅授权了部分照片访问",
                                            fontSize = 12.sp,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                        Text(
                                            text = "选择更多",
                                            fontSize = 12.sp,
                                            fontWeight = FontWeight.Bold,
                                            color = MaterialTheme.colorScheme.primary,
                                            modifier = Modifier.clickable { requestRequiredPermissions() }
                                        )
                                    }
                                }

                                // 卡片主舞台（完整保留原版三层可见模糊景深栈 + 第四层无缝显露 + AGSL 液态漩涡无转圈换批）
                                Box(
                                    modifier = Modifier
                                        .weight(1f)
                                        .fillMaxWidth(),
                                    contentAlignment = Alignment.Center
                                ) {
                                    val vortexLayer = if (MundruPerfTrace.tightenVortexLayer) {
                                        val cardHeight = sessionState.visibleDeck.take(3).maxOfOrNull { photo ->
                                            (deckImageWidthPx / deckCardAspectRatio(photo.aspectRatio)).toInt()
                                        }
                                        Modifier.liquidVortexEffect(vortexState).layout { measurable, constraints ->
                                            if (!constraints.hasBoundedWidth || !constraints.hasBoundedHeight) {
                                                val child = measurable.measure(constraints)
                                                layout(child.width, child.height) { child.place(0, 0) }
                                            } else {
                                                val child = measurable.measure(Constraints.fixed(constraints.maxWidth, constraints.maxHeight))
                                                val layerHeight = if (vortexState.isActive && cardHeight != null) {
                                                    minOf(child.height, cardHeight + 136.dp.roundToPx())
                                                } else {
                                                    child.height
                                                }
                                                if (layerHeight != child.height) {
                                                    MundruPerfTrace.section("Mundru:vortex-layer-bounds:${child.height}to$layerHeight") { }
                                                }
                                                layout(child.width, layerHeight) {
                                                    child.place(0, (layerHeight - child.height) / 2)
                                                }
                                            }
                                        }
                                    } else {
                                        Modifier.fillMaxSize().liquidVortexEffect(vortexState)
                                    }
                                    Box(
                                        modifier = vortexLayer,
                                        contentAlignment = Alignment.Center
                                    ) {
                                        DeckDarkroomRevealBox(
                                            revealed = !isLoading,
                                            modifier = Modifier.fillMaxSize()
                                        ) {
                                            if (isLoading && startupLoad == null) {
                                                // 加载态交由同层 DeckGlassLoadingOverlay 经 140ms 门控按需呈现
                                            } else if (sessionState.isBatchComplete) {
                                                LaunchedEffect(Unit) {
                                                    HapticFeedback.doublePulse(this@MainActivity)
                                                }
                                                // 批次完成液态玻璃暗房结算卡片（点击开启新批次直接通过 AGSL 液态漩涡无转圈换入下一批）
                                                DeckBatchCompleteCard(
                                                    reviewedBatchCount = sessionState.initialBatchCount,
                                                    trashedInBatchCount = sessionState.trashedInBatchCount,
                                                    totalTrashCount = trashItems.size,
                                                    totalTrashBytes = trashItems.sumOf { it.size },
                                                    isDark = isDarkTheme,
                                                    onStartNextBatch = {
                                                        reloadBatch(currentMode, refreshLibrary = false, useVortex = true)
                                                    },
                                                    onEmptyTrash = {
                                                        if (canDirectDeleteMedia()) {
                                                            HapticFeedback.tick(this@MainActivity)
                                                            showBatchEmptySheet = true
                                                        } else {
                                                            HapticFeedback.heavy(this@MainActivity)
                                                            requestSystemDelete(trashItems.map { Uri.parse(it.uriString) })
                                                        }
                                                    }
                                                )
                                            } else if (sessionState.visibleDeck.isEmpty()) {
                                                DeckEmptyStatusCard(
                                                    isBatchInCooldown = isBatchInCooldown,
                                                    isDark = isDarkTheme,
                                                    onSwitchMode = {
                                                        HapticFeedback.click(this@MainActivity)
                                                        showModeSelector = true
                                                    },
                                                    onRescan = {
                                                        reloadBatch(currentMode, refreshLibrary = true, useVortex = true)
                                                    }
                                                )
                                            } else key(startupLoad) {
                                            CardStack(
                                                photos = sessionState.visibleDeck,
                                                currentIndex = sessionState.currentIndex,
                                                gesturesEnabled = !isLoading && viewingPhoto == null && activeScreen == ActiveScreen.MAIN && !showModeSelector,
                                                startupPlaceholderIds = startupLoad?.placeholderIds.orEmpty(),
                                                onPhotoLoad = if (startupLoad != null && startupLoad.placeholderIds.isNotEmpty()) {
                                                    { photoId, succeeded ->
                                                        if (coldStartDeckLoad === startupLoad) startupLoad.recordResult(photoId, succeeded)
                                                    }
                                                } else null,
                                                onInteractiveDraw = if (BuildConfig.PERFORMANCE_PROFILE) {
                                                    remember(vortexState) { vortexState::measureInteractiveFrame }
                                                } else null,
                                                showFileSize = currentMode == SamplingMode.LARGE_PHOTO_CLEANUP,
                                                trashTargetInRootProvider = { trashTargetRef[0] },
                                                trashPullState = trashPullState,
                                                trashThresholdState = trashThresholdState,
                                                onTrashArcImpact = { trashImpactTrigger++ },
                                                backdropState = backdropState,
                                                horizontalOnlySwipeState = horizontalOnlySwipeState,
                                                ambientMotionSignal = { ambientCrossfadeProgress.value + ambientSyncNonce },
                                                vortexBloomProgress = { vortexState.bloomProgress.value },
                                                isVortexActive = vortexState.isActive,
                                                completionCardPreview = { isTrashingLastPhoto, contentBlurModifier ->
                                                    val currentLast = sessionState.currentPhoto
                                                    val extraTrashCount = if (isTrashingLastPhoto && currentLast != null) 1 else 0
                                                    val extraTrashBytes = if (isTrashingLastPhoto && currentLast != null) currentLast.size else 0L
                                                    DeckBatchCompleteCard(
                                                        reviewedBatchCount = sessionState.initialBatchCount,
                                                        trashedInBatchCount = sessionState.trashedInBatchCount + extraTrashCount,
                                                        totalTrashCount = trashItems.size + extraTrashCount,
                                                        totalTrashBytes = trashItems.sumOf { it.size } + extraTrashBytes,
                                                        isDark = isDarkTheme,
                                                        onStartNextBatch = {},
                                                        onEmptyTrash = {},
                                                        horizontalPadding = 0.dp,
                                                        contentModifier = contentBlurModifier
                                                    )
                                                },
                                                onClickPhoto = { photo, bounds ->
                                                    if (activeScreen == ActiveScreen.MAIN && !vortexState.isActive && !showModeSelector &&
                                                        photo.id !in startupLoad?.placeholderIds.orEmpty()
                                                    ) {
                                                        markDeckInteraction()
                                                        HapticFeedback.click(this@MainActivity)
                                                        viewingSourceBounds = bounds
                                                        viewingZoomFocus = null
                                                        viewingPhoto = photo
                                                    }
                                                },
                                                onDoubleClickPhoto = { photo, focus, bounds ->
                                                    if (activeScreen == ActiveScreen.MAIN && !vortexState.isActive && !showModeSelector &&
                                                        photo.id !in startupLoad?.placeholderIds.orEmpty()
                                                    ) {
                                                        markDeckInteraction()
                                                        HapticFeedback.click(this@MainActivity)
                                                        viewingSourceBounds = bounds
                                                        viewingZoomFocus = focus
                                                        viewingPhoto = photo
                                                    }
                                                },
                                                onSwipeLeft = { photo ->
                                                    if (viewingPhoto != null || activeScreen != ActiveScreen.MAIN || showModeSelector) return@CardStack
                                                    markDeckInteraction()
                                                    photoMutationEpoch.incrementAndGet()
                                                    startupLoad?.markAdvanced(photo.id)
                                                    sessionState = sessionState.keepPhoto(photo.id)
                                                    reviewCoalescer.recordReview(photo.id, System.currentTimeMillis())
                                                },
                                                onSwipeRight = {
                                                    if (viewingPhoto != null || activeScreen != ActiveScreen.MAIN || showModeSelector) return@CardStack
                                                    markDeckInteraction()
                                                    // 右滑仅返回上一张保留照片，绝不复活已进入回收站的照片
                                                    sessionState = sessionState.returnToPrevious()
                                                },
                                                onSwipeUp = { photo ->
                                                    if (viewingPhoto != null || activeScreen != ActiveScreen.MAIN || showModeSelector) return@CardStack
                                                    markDeckInteraction()
                                                    startupLoad?.markAdvanced(photo.id)
                                                    sessionState = sessionState.trashPhoto(photo)
                                                    persistPhotoAction {
                                                        photoDatabase.withTransaction {
                                                            photoDao.markViewed(photo.id, System.currentTimeMillis())
                                                            photoDao.moveToTrash(
                                                                LocalTrashEntity(
                                                                    photoId = photo.id,
                                                                    uriString = photo.uri.toString(),
                                                                    size = photo.size,
                                                                    deletedAt = System.currentTimeMillis()
                                                                )
                                                            )
                                                        }
                                                    }
                                                }
                                            )
                                        }
                                        }

                                        // 冷启动三层景深液态玻璃骨架（140ms 隐形门控；完成淡出后自动卸载，静置 0 帧）
                                        DeckGlassLoadingOverlay(
                                            isLoading = isLoading,
                                            isDarkTheme = isDarkTheme,
                                            modifier = Modifier.fillMaxSize()
                                        )
                                    }
                                }

                                // 底部微留白，释放纯净全屏手势视野
                                Spacer(modifier = Modifier.height(16.dp))
                            }
                        }

                        // 第 1.5 层：居中悬浮真·液态玻璃微型进度胶囊与专清副标签（末卡滑完切结算卡时柔顺淡隐，杜绝凭空消失）
                        AnimatedVisibility(
                            visible = !isLoading && (selectedAlbumBucket != null || selectedMonthBucket != null || (sessionState.initialBatchCount > 0 && !sessionState.isBatchComplete)),
                            enter = fadeIn(animationSpec = tween(180)),
                            exit = fadeOut(animationSpec = tween(160)),
                            modifier = Modifier
                                .align(Alignment.TopCenter)
                                .stableStatusBarsPadding()
                                .padding(top = 60.dp, start = 20.dp, end = 20.dp)
                        ) {
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                if (selectedAlbumBucket != null || selectedMonthBucket != null) {
                                    LiquidGlassSurface(
                                        backdrop = backdropState,
                                        isDark = isDarkTheme,
                                        cornerRadius = 14.dp,
                                        blurRadius = 14.dp,
                                        refractionStrengthDp = 9.dp,
                                        elevation = 4.dp,
                                        staticBackdropCache = true,
                                        backdropCacheKey = mainGlassCacheKey,
                                        liveBackdropUpdates = mainLiveBackdropUpdates,
                                        pressBounce = false
                                    ) {
                                        Text(
                                            text = selectedAlbumBucket?.let { "图集: $it" }
                                                ?: "月份: ${selectedMonthBucket?.displayName}",
                                            fontSize = 11.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            color = MaterialTheme.colorScheme.primary,
                                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                                        )
                                    }
                                }
                                AnimatedVisibility(
                                    visible = sessionState.initialBatchCount > 0 && !sessionState.isBatchComplete,
                                    enter = fadeIn(animationSpec = tween(180)),
                                    exit = fadeOut(animationSpec = tween(160))
                                ) {
                                    LiquidGlassSurface(
                                        backdrop = backdropState,
                                        isDark = isDarkTheme,
                                        cornerRadius = 14.dp,
                                        blurRadius = 14.dp,
                                        refractionStrengthDp = 9.dp,
                                        elevation = 4.dp,
                                        staticBackdropCache = true,
                                        backdropCacheKey = mainGlassCacheKey,
                                        liveBackdropUpdates = mainLiveBackdropUpdates,
                                        pressBounce = false
                                    ) {
                                        Text(
                                            text = "${(sessionState.reviewedCount + 1).coerceAtMost(sessionState.initialBatchCount)} / ${sessionState.initialBatchCount}",
                                            fontSize = 11.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            modifier = Modifier.padding(horizontal = 11.dp, vertical = 4.dp)
                                        )
                                    }
                                }
                            }
                        }

                        // 第 2 层：真·液态玻璃模式选择浮层（零黑色遮罩、零全屏模糊，静态一次预烘焙 120fps 开合）
                        ModeSelectionOverlay(
                            visible = showModeSelector,
                            currentMode = currentMode,
                            backdrop = backdropState,
                            isDark = isDarkTheme,
                            backdropCacheKey = sessionState.currentPhoto?.id,
                            onSelectMode = { newMode ->
                                showModeSelector = false
                                pendingSheetJob?.cancel()
                                when (newMode) {
                                    SamplingMode.ALBUM_CLEANUP -> {
                                        val libraryPhotos = allLibraryPhotos
                                        pendingSheetJob = coroutineScope.launch {
                                            val albums = withContext(Dispatchers.Default) {
                                                AlbumManager.buildAlbumsFromPhotos(libraryPhotos)
                                            }.ifEmpty { albumManager.getAvailableAlbums() }
                                            availableAlbums = albums
                                            // 等待顶部液态玻璃下拉菜单利落收起后再平滑升起图集抽屉，彻底消除双层遮罩碰撞与断层感
                                            delay(115L)
                                            showAlbumSheet = true
                                        }
                                    }
                                    SamplingMode.MONTH_CLEANUP -> {
                                        val libraryPhotos = allLibraryPhotos
                                        pendingSheetJob = coroutineScope.launch {
                                            val months = withContext(Dispatchers.Default) {
                                                samplingEngine.extractMonthBuckets(libraryPhotos)
                                            }
                                            availableMonths = months
                                            delay(115L)
                                            showMonthSheet = true
                                        }
                                    }
                                    else -> {
                                        currentMode = newMode
                                        selectedAlbumBucket = null
                                        selectedMonthBucket = null
                                        val isLibraryStale = SystemClock.elapsedRealtime() - lastLibraryScanElapsedMs > 60_000L
                                        reloadBatch(
                                            newMode,
                                            refreshLibrary = newMode == SamplingMode.LARGE_PHOTO_CLEANUP && isLibraryStale
                                        )
                                    }
                                }
                            },
                            onDismiss = { showModeSelector = false }
                        )

                        // 第 3 层：顶部悬浮真·液态玻璃操作栏（始终位于最前层，再次点击 ModePill 原位即可丝滑收起菜单）
                        Row(
                            modifier = Modifier
                                .align(Alignment.TopCenter)
                                .fillMaxWidth()
                                .stableStatusBarsPadding()
                                .padding(horizontal = 20.dp, vertical = 10.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            // 左侧设置液态玻璃圆钮
                            LiquidGlassSurface(
                                backdrop = backdropState,
                                isDark = isDarkTheme,
                                cornerRadius = 20.dp,
                                blurRadius = 16.dp,
                                refractionStrengthDp = 11.dp,
                                staticBackdropCache = true,
                                backdropCacheKey = mainGlassCacheKey,
                                liveBackdropUpdates = mainLiveBackdropUpdates,
                                onClick = {
                                    showModeSelector = false
                                    HapticFeedback.click(this@MainActivity)
                                    settingsVisibleIdsState = settingsVisibleIdsState.onEnterSettings()
                                    activeScreen = ActiveScreen.SETTINGS
                                },
                                modifier = Modifier.size(40.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Settings,
                                    contentDescription = "设置",
                                    tint = MaterialTheme.colorScheme.onSurface,
                                    modifier = Modifier.size(20.dp)
                                )
                            }

                            // 居中真·液态玻璃模式胶囊（原位点击切换展开/丝滑回弹收起）
                            ModePill(
                                currentMode = currentMode,
                                onClick = {
                                    HapticFeedback.click(this@MainActivity)
                                    showModeSelector = !showModeSelector
                                },
                                backdrop = backdropState,
                                isDark = isDarkTheme,
                                isExpanded = showModeSelector,
                                staticBackdropCache = true,
                                backdropCacheKey = mainGlassCacheKey,
                                liveBackdropUpdates = mainLiveBackdropUpdates
                            )

                            // 右侧刷新圆钮 + 三段式物理联动液态玻璃回收站胶囊
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                LiquidGlassSurface(
                                    backdrop = backdropState,
                                    isDark = isDarkTheme,
                                    cornerRadius = 20.dp,
                                    blurRadius = 16.dp,
                                    refractionStrengthDp = 11.dp,
                                    staticBackdropCache = true,
                                    backdropCacheKey = mainGlassCacheKey,
                                    liveBackdropUpdates = mainLiveBackdropUpdates,
                                    onClick = {
                                        showModeSelector = false
                                        coroutineScope.launch {
                                            refreshIconRotation.animateTo(
                                                targetValue = refreshIconRotation.value + 360f,
                                                animationSpec = spring(
                                                    dampingRatio = 0.84f,
                                                    stiffness = 320f
                                                )
                                            )
                                        }
                                        val shouldSyncMediaStore = DeckIdleWorkPolicy.shouldRefreshLibraryOnManualTap(
                                            nowElapsedMs = SystemClock.elapsedRealtime(),
                                            lastLibraryScanElapsedMs = lastLibraryScanElapsedMs,
                                            pendingReconciliation = libraryReconciliationPending
                                        )
                                        reloadBatch(currentMode, refreshLibrary = shouldSyncMediaStore, useVortex = true)
                                    },
                                    modifier = Modifier.size(40.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.Refresh,
                                        contentDescription = "刷新",
                                        tint = MaterialTheme.colorScheme.onSurface,
                                        modifier = Modifier
                                            .size(20.dp)
                                            .graphicsLayer { rotationZ = refreshIconRotation.value }
                                    )
                                }

                                LiquidTrashPill(
                                    trashCount = trashItems.size,
                                    backdrop = backdropState,
                                    isDark = isDarkTheme,
                                    trashPullState = trashPullState,
                                    trashThresholdState = trashThresholdState,
                                    impactTrigger = trashImpactTrigger,
                                    onCenterPositioned = { trashTargetRef[0] = it },
                                    staticBackdropCache = true,
                                    backdropCacheKey = mainGlassCacheKey,
                                    liveBackdropUpdates = mainLiveBackdropUpdates,
                                    onClick = {
                                        showModeSelector = false
                                        HapticFeedback.click(this@MainActivity)
                                        activeScreen = ActiveScreen.RECYCLE_BIN
                                    }
                                )
                            }
                        }

                        // 图集专清选择弹层
                        if (showAlbumSheet) {
                            AlbumBottomSheet(
                                albums = availableAlbums,
                                selectedAlbum = selectedAlbumBucket,
                                onSelectAlbum = { albumName ->
                                    showAlbumSheet = false
                                    currentMode = SamplingMode.ALBUM_CLEANUP
                                    selectedAlbumBucket = albumName
                                    selectedMonthBucket = null
                                    reloadBatch(SamplingMode.ALBUM_CLEANUP)
                                },
                                onDismiss = {
                                    showAlbumSheet = false
                                }
                            )
                        }

                        // 月份专清选择弹层
                        if (showMonthSheet) {
                            MonthBottomSheet(
                                months = availableMonths,
                                selectedMonth = selectedMonthBucket,
                                onSelectMonth = { monthBucket ->
                                    showMonthSheet = false
                                    currentMode = SamplingMode.MONTH_CLEANUP
                                    selectedMonthBucket = monthBucket
                                    selectedAlbumBucket = null
                                    reloadBatch(SamplingMode.MONTH_CLEANUP)
                                },
                                onDismiss = { showMonthSheet = false }
                            )
                        }

                        // 主界面批次完成卡「清空回收站」深浅双色微光玻璃确认浮层（彻底替代割裂的系统白框“拒绝/允许”）
                        if (showBatchEmptySheet) {
                            if (trashItems.isEmpty()) {
                                LaunchedEffect(Unit) { showBatchEmptySheet = false }
                            } else {
                                val batchTrashSize = remember(trashTotalBytes) { formatFileSize(trashTotalBytes) }
                                TrashDeleteConfirmSheet(
                                    title = "清空回收站全部 ${trashItems.size} 张照片？",
                                    subtitle = "永久释放 $batchTrashSize，删除后不可恢复",
                                    confirmText = "彻底删除",
                                    isDark = isDarkTheme,
                                    onDismiss = { showBatchEmptySheet = false },
                                    onConfirm = {
                                        showBatchEmptySheet = false
                                        HapticFeedback.heavy(this@MainActivity)
                                        requestSystemDelete(trashItems.map { Uri.parse(it.uriString) })
                                    }
                                )
                            }
                        }
                    }
                }
            }

            // 顶层左侧滑入：设置页（常驻离屏预热 + 隐藏期参数快照冻结 + 严格可见 ID 交集扣减 + 绘制期零重组推拉）
            if (settingsMounted) {
                val isSettingsActive = activeScreen == ActiveScreen.SETTINGS
                LaunchedEffect(isSettingsActive, settingsVisibleIdsState.visitToken) {
                    if (!isSettingsActive) {
                        settingsVisibleIdsState = settingsVisibleIdsState.onExitSettings()
                        return@LaunchedEffect
                    }
                    val token = settingsVisibleIdsState.visitToken
                    delay(360L)
                    lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                        contentResolver.visibleImageIds().collect { ids ->
                            settingsVisibleIdsState = settingsVisibleIdsState.onLiveIdsLoaded(token, ids)
                        }
                    }
                }
                val activeCountCache = remember { ActiveLibraryCountCache() }
                var reviewedSnapshot by remember { mutableLongStateOf(0L) }
                var trashBytesSnapshot by remember { mutableLongStateOf(0L) }
                var totalPhotosSnapshot by remember { mutableIntStateOf(0) }
                if (isSettingsActive) SideEffect {
                    reviewedSnapshot = totalReviewedCount
                    trashBytesSnapshot = trashTotalBytes
                    totalPhotosSnapshot = activeCountCache.getOrCompute(
                        visibleIds = settingsVisibleIdsState.effectiveVisibleIds(currentLibrarySnapshot?.ids.orEmpty()),
                        trashIds = trashPhotoIds
                    )
                }

                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer {
                            val p = settingsSlideState.value
                            translationX = -size.width * (1f - p)
                            alpha = if (p > 0.001f) 1f else 0f
                            clip = true
                        }
                        .then(
                            if (isSettingsActive) {
                                Modifier.clickable(
                                    interactionSource = remember { MutableInteractionSource() },
                                    indication = null,
                                    onClick = {}
                                )
                            } else {
                                Modifier.clearAndSetSemantics { }
                            }
                        )
                ) {
                    SettingsScreen(
                        currentBatchSize = currentBatchSize,
                        onBatchSizeChange = { newSize ->
                            currentBatchSize = newSize
                            prefs.edit().putInt("batch_size", newSize).apply()
                            reloadBatch(currentMode, useVortex = false)
                        },
                        hapticIntensityLevel = hapticIntensityLevel,
                        onHapticIntensityChange = { level ->
                            hapticIntensityLevel = level
                            prefs.edit().putInt("haptic_intensity", level).apply()
                            HapticFeedback.updateSettings(level, swipeHapticsEnabled)
                        },
                        swipeHapticsEnabled = swipeHapticsEnabled,
                        onSwipeHapticsEnabledChange = { swipeEnabled ->
                            swipeHapticsEnabled = swipeEnabled
                            prefs.edit().putBoolean("swipe_haptics_enabled", swipeEnabled).apply()
                            HapticFeedback.updateSettings(hapticIntensityLevel, swipeEnabled)
                        },
                        backgroundBlurEnabled = backgroundBlurEnabled,
                        onBackgroundBlurEnabledChange = { enabled ->
                            backgroundBlurEnabled = enabled
                            isBackgroundBlurEnabled = enabled
                            applySecurityFlags(enabled)
                            prefs.edit().putBoolean("background_blur_enabled", enabled).apply()
                        },
                        showManageMediaEntry = hasManageMediaSettingsEntry,
                        canManageMedia = canManageMedia,
                        onOpenManageMediaSettings = ::openManageMediaSettings,
                        currentThemeMode = currentThemeMode,
                        onThemeModeChange = onThemeModeChange,
                        totalReviewed = reviewedSnapshot,
                        trashBytes = trashBytesSnapshot,
                        totalPhotos = totalPhotosSnapshot,
                        onShowTutorial = {
                            onShowTutorial()
                        },
                        onBack = { activeScreen = ActiveScreen.MAIN },
                        isActive = isSettingsActive,
                        isTransitioning = isSettingsTransitioning
                    )
                }
            }

            // 顶层右侧滑入：相册回收站（常驻离屏预热 + 隐藏期列表快照冻结 + 绘制期零重组推拉）
            if (binMounted) {
                val isBinActive = activeScreen == ActiveScreen.RECYCLE_BIN
                var binTrashSnapshot by remember { mutableStateOf<List<LocalTrashEntity>>(emptyList()) }
                if (isBinActive) SideEffect { binTrashSnapshot = trashItems }
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer {
                            val p = binSlideState.value
                            translationX = size.width * (1f - p)
                            alpha = if (p > 0.001f) 1f else 0f
                            clip = true
                        }
                        .then(
                            if (isBinActive) {
                                Modifier.clickable(
                                    interactionSource = remember { MutableInteractionSource() },
                                    indication = null,
                                    onClick = {}
                                )
                            } else {
                                Modifier.clearAndSetSemantics { }
                            }
                        )
                ) {
                    RecycleBinScreen(
                        trashItems = if (isBinActive) trashItems else binTrashSnapshot,
                        onResolvePhotoItem = { photoId ->
                            withContext(Dispatchers.IO) {
                                photoDao.getPhotoById(photoId)?.toPhotoItem()
                            }
                        },
                        onRestore = { photoIds, onFailure ->
                            persistPhotoAction(onFailure = onFailure) {
                                val now = System.currentTimeMillis()
                                photoDatabase.withTransaction {
                                    photoDao.restoreFromTrashBatch(photoIds)
                                    photoDao.markViewedBatch(photoIds, now)
                                }
                            }
                        },
                        onPermanentDelete = { uris, deferMs, onCompleted ->
                            requestSystemDelete(
                                uris = uris,
                                deferSystemConsentMs = deferMs,
                                onCompleted = onCompleted
                            )
                        },
                        onBack = { activeScreen = ActiveScreen.MAIN },
                        isActive = isBinActive,
                        isTransitioning = isBinTransitioning,
                        canDirectDelete = canDirectDeleteMedia()
                    )
                }
            }
        }

        // 沉浸式系统相册级高保真原图查看器（Frame-0 直显 + 卡片共享几何弹簧展开收拢）
        viewingPhoto?.let { photo ->
            PhotoViewerOverlay(
                photo = photo,
                initialZoomFocus = viewingZoomFocus,
                sourceBounds = viewingSourceBounds,
                onDismiss = {
                    viewingPhoto = null
                    viewingSourceBounds = null
                }
            )
        }
    }

    @Composable
    private fun ManageMediaPermissionSheet(
        isDark: Boolean,
        onDismiss: () -> Unit,
        onGrant: () -> Unit
    ) {
        MundruBottomSheet(onDismiss = onDismiss) { dismissSmoothly ->
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = 24.dp, vertical = 10.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                SettingsIconBadge(
                    icon = Icons.Rounded.VerifiedUser,
                    tint = MaterialTheme.colorScheme.primary,
                    isDark = isDark,
                    modifier = Modifier.size(44.dp)
                )
                Spacer(modifier = Modifier.height(14.dp))
                Text(
                    text = "开启免弹窗彻底删除",
                    fontSize = 18.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                    textAlign = androidx.compose.ui.text.style.TextAlign.Center
                )
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = "在系统设置中授予 Mundru「媒体管理」后，彻底删除照片不再弹出系统白色确认框；仅需开启一次，后续重开或升级应用均无需再次授权。",
                    fontSize = 13.sp,
                    lineHeight = 19.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = androidx.compose.ui.text.style.TextAlign.Center
                )
                Spacer(modifier = Modifier.height(24.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    SettingsGlassButton(
                        text = "暂不开启",
                        isPrimary = false,
                        isDark = isDark,
                        onClick = {
                            HapticFeedback.tick(this@MainActivity)
                            dismissSmoothly(null)
                        },
                        modifier = Modifier.weight(1f)
                    )
                    SettingsGlassButton(
                        text = "前往开启",
                        isPrimary = true,
                        isDark = isDark,
                        onClick = {
                            HapticFeedback.click(this@MainActivity)
                            dismissSmoothly { onGrant() }
                        },
                        modifier = Modifier.weight(1f)
                    )
                }
                Spacer(modifier = Modifier.height(14.dp))
            }
        }
    }

    @Composable
    private fun PermissionScreen(onRequest: () -> Unit) {
        val isDark = MaterialTheme.colorScheme.background.luminance() < 0.5f
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.background)
                .statusBarsPadding()
                .navigationBarsPadding(),
            contentAlignment = Alignment.Center
        ) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier.padding(horizontal = 32.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(72.dp)
                        .clip(RoundedCornerShape(22.dp))
                        .background(if (isDark) Color(0xFF1A1B21) else Color.White)
                        .border(
                            width = 0.8.dp,
                            color = if (isDark) Color.White.copy(alpha = 0.14f) else Color.Black.copy(alpha = 0.08f),
                            shape = RoundedCornerShape(22.dp)
                        ),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        painter = painterResource(id = R.drawable.ic_mundru_logo),
                        contentDescription = "Mundru",
                        tint = MaterialTheme.colorScheme.onBackground,
                        modifier = Modifier.size(44.dp)
                    )
                }
                Spacer(modifier = Modifier.height(22.dp))
                Text(
                    text = "需要本地相册权限",
                    fontSize = 22.sp,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onBackground
                )
                Spacer(modifier = Modifier.height(10.dp))
                Text(
                    text = "Mundru 坚持 0 网络权限、纯本地离线运行。\n仅需本地照片读取权限即可开始整理回忆。",
                    fontSize = 13.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    lineHeight = 20.sp,
                    textAlign = androidx.compose.ui.text.style.TextAlign.Center
                )
                Spacer(modifier = Modifier.height(28.dp))
                SettingsGlassButton(
                    text = "授予相册权限",
                    isPrimary = true,
                    isDark = isDark,
                    height = 52.dp,
                    cornerRadius = 18.dp,
                    onClick = {
                        HapticFeedback.click(this@MainActivity)
                        onRequest()
                    },
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }
    }

    private fun scanMediaStoreFast(): List<PhotoItem>? {
        val list = mutableListOf<PhotoItem>()
        val projection = arrayOf(
            MediaStore.Images.Media._ID,
            MediaStore.Images.Media.DISPLAY_NAME,
            MediaStore.Images.Media.DATE_MODIFIED,
            MediaStore.Images.Media.DATE_TAKEN,
            MediaStore.Images.Media.SIZE,
            MediaStore.Images.Media.WIDTH,
            MediaStore.Images.Media.HEIGHT,
            MediaStore.Images.Media.ORIENTATION,
            MediaStore.Images.Media.BUCKET_DISPLAY_NAME
        )

        val uri = MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        val cursor = contentResolver.query(
            uri,
            projection,
            null,
            null,
            "${MediaStore.Images.Media.DATE_MODIFIED} DESC"
        ) ?: return null
        cursor.use {
            val idCol = cursor.getColumnIndexOrThrow(MediaStore.Images.Media._ID)
            val nameCol = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.DISPLAY_NAME)
            val modCol = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.DATE_MODIFIED)
            val takenCol = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.DATE_TAKEN)
            val sizeCol = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.SIZE)
            val wCol = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.WIDTH)
            val hCol = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.HEIGHT)
            val orientCol = cursor.getColumnIndex(MediaStore.Images.Media.ORIENTATION)
            val bucketCol = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.BUCKET_DISPLAY_NAME)

            while (cursor.moveToNext()) {
                val id = cursor.getLong(idCol)
                val itemUri = ContentUris.withAppendedId(uri, id)
                val rawWidth = cursor.getInt(wCol)
                val rawHeight = cursor.getInt(hCol)
                val orientation = if (orientCol >= 0 && !cursor.isNull(orientCol)) {
                    cursor.getInt(orientCol)
                } else {
                    0
                }
                val (displayWidth, displayHeight) = resolveDisplayDimensions(rawWidth, rawHeight, orientation)

                list.add(
                    PhotoItem(
                        id = id,
                        uri = itemUri,
                        displayName = cursor.getString(nameCol) ?: "IMG_$id",
                        dateModified = cursor.getLong(modCol) * 1000L,
                        dateTaken = cursor.getLong(takenCol),
                        size = cursor.getLong(sizeCol),
                        width = displayWidth,
                        height = displayHeight,
                        bucketName = cursor.getString(bucketCol)
                    )
                )
            }
        }
        return list
    }
}
