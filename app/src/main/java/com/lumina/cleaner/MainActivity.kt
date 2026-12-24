package com.lumina.cleaner

import com.lumina.cleaner.ui.deck.CardGraphTrial
import com.lumina.cleaner.ui.glass.DeckGlassTrial
import androidx.compose.runtime.CompositionLocalProvider
import com.lumina.cleaner.ui.glass.LocalDeckRenderPolicy
import com.lumina.cleaner.ui.glass.PREF_KEY_LOW_POWER_MODE
import com.lumina.cleaner.ui.glass.ProvideDeckFrameRateController
import com.lumina.cleaner.ui.glass.rememberDevicePerformanceTier
import com.lumina.cleaner.ui.glass.resolveDeckRenderPolicy
import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.drawable.ColorDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.provider.Settings
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import com.lumina.cleaner.core.database.MundruDatabase
import com.lumina.cleaner.core.util.MundruPerfTrace
import com.lumina.cleaner.domain.album.AlbumManager
import com.lumina.cleaner.domain.album.MediaDeletePolicy
import com.lumina.cleaner.domain.album.MediaPermissionSnapshot
import com.lumina.cleaner.domain.album.SystemMediaDeleteController
import com.lumina.cleaner.domain.sampling.SamplingEngine
import com.lumina.cleaner.ui.deck.DeckShaderWarmup
import com.lumina.cleaner.ui.glass.LiquidGlassToastHost
import com.lumina.cleaner.ui.glass.LiquidToastController
import com.lumina.cleaner.ui.onboarding.ManageMediaPermissionSheet
import com.lumina.cleaner.ui.onboarding.OnboardingScreen
import com.lumina.cleaner.ui.onboarding.PermissionScreen
import com.lumina.cleaner.ui.onboarding.PrivacyProtectionCurtain
import com.lumina.cleaner.ui.settings.TutorialSlideOverlay
import com.lumina.cleaner.ui.settings.rememberTutorialSlideProgress
import com.lumina.cleaner.ui.theme.AppThemeMode
import com.lumina.cleaner.ui.theme.MundruTheme
import com.lumina.cleaner.ui.theme.stableStatusBarsPadding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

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
    private val photoMutationEpoch get() = (application as MundruApp).photoMutationEpoch
    private val toastController = LiquidToastController()
    private val samplingEngine = SamplingEngine()
    private val albumManager by lazy { AlbumManager(this) }

    private var hasPermission by mutableStateOf(false)
    private var isPartialAccess by mutableStateOf(false)
    private var canManageMedia by mutableStateOf(false)
    private var hasManageMediaSettingsEntry by mutableStateOf(false)
    private var isBackgroundBlurEnabled: Boolean = true
    private var appliedSecurityFlagsState: Boolean? = null
    private var isAppPaused by mutableStateOf(false)

    private val deleteController: SystemMediaDeleteController by lazy {
        SystemMediaDeleteController(
            activity = this,
            photoDaoProvider = { database.photoDao() },
            photoWrites = photoWrites,
            reviewCoalescer = reviewCoalescer,
            photoMutationEpoch = photoMutationEpoch,
            libraryDeletionGeneration = (application as MundruApp).libraryDeletionGeneration,
            permissionStateProvider = {
                MediaPermissionSnapshot(
                    hasPermission = hasPermission,
                    isPartialAccess = isPartialAccess,
                    canManageMedia = canManageMedia
                )
            },
            onRefreshPermissionStatus = ::updatePermissionStatus,
            onRequestLegacyWritePermission = {
                permissionLauncher.launch(arrayOf(Manifest.permission.WRITE_EXTERNAL_STORAGE))
            },
            onInventoryChanged = { inventoryRevision++ },
            onShowMessage = ::showDeleteMessage
        )
    }

    private fun canDirectDeleteMedia(): Boolean = deleteController.canDirectDeleteMedia()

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

    private var inventoryRevision by mutableIntStateOf(0)
    private var permissionWarmup: Job? = null
    private var hasCompletedInitialResume: Boolean = false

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
        if (BuildConfig.DECK_CARD_COMPARE) {
            addOnNewIntentListener { updated ->
                if (updated.hasExtra(CardGraphTrial.EXTRA)) {
                    CardGraphTrial.enabled.value = updated.getBooleanExtra(CardGraphTrial.EXTRA, false)
                }
            }
        }
        if (BuildConfig.DECK_GLASS_COMPARE) {
            addOnNewIntentListener { updated ->
                if (updated.hasExtra(DeckGlassTrial.EXTRA)) {
                    DeckGlassTrial.enabled.value = updated.getBooleanExtra(DeckGlassTrial.EXTRA, false)
                }
            }
        }

        deleteController.restoreInstanceState(savedInstanceState)

        updatePermissionStatus(includeManageMedia = false)
        lifecycleScope.launch(Dispatchers.IO) {
            val manageGranted = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                runCatching { MediaStore.canManageMedia(this@MainActivity) }.getOrDefault(false)
            } else {
                false
            }
            val manageEntryAvailable = resolveManageMediaIntent() != null
            kotlinx.coroutines.withContext(Dispatchers.Main) {
                canManageMedia = manageGranted
                hasManageMediaSettingsEntry = manageEntryAvailable
            }
        }

        val prefs = getSharedPreferences("mundru_prefs", Context.MODE_PRIVATE)
        isBackgroundBlurEnabled = prefs.getBoolean("background_blur_enabled", true)
        applySecurityFlags(isBackgroundBlurEnabled)
        val initialThemeMode = AppThemeMode.fromCode(prefs.getInt("theme_mode", AppThemeMode.FOLLOW_SYSTEM.code))
        val initialLowPowerMode = prefs.getBoolean(PREF_KEY_LOW_POWER_MODE, false)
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
            var lowPowerMode by remember {
                mutableStateOf(initialLowPowerMode)
            }
            val perfTier = rememberDevicePerformanceTier()
            val renderPolicy = remember(lowPowerMode, perfTier) {
                resolveDeckRenderPolicy(
                    lowPower = lowPowerMode,
                    tier = perfTier,
                    sdk = Build.VERSION.SDK_INT
                )
            }

            MundruTheme(themeMode = themeMode) {
                CompositionLocalProvider(LocalDeckRenderPolicy provides renderPolicy) {
                var hasCompletedOnboarding by remember {
                    mutableStateOf(prefs.getBoolean("has_completed_onboarding", false))
                }
                val themeBgArgb = if (MaterialTheme.colorScheme.background.luminance() < 0.5f) {
                    0xFF0C0D10.toInt()
                } else {
                    0xFFF7F7F5.toInt()
                }
                LaunchedEffect(hasCompletedOnboarding, hasPermission, themeBgArgb) {
                    if (hasCompletedOnboarding && hasPermission) {
                        window.decorView.post {
                            if (hasCompletedOnboarding && hasPermission) {
                                window.setBackgroundDrawable(null)
                            }
                        }
                    } else {
                        window.setBackgroundDrawable(ColorDrawable(themeBgArgb))
                    }
                }
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = if (hasCompletedOnboarding && hasPermission) {
                        androidx.compose.ui.graphics.Color.Transparent
                    } else {
                        MaterialTheme.colorScheme.background
                    }
                ) {
                    Box(modifier = Modifier.fillMaxSize()) {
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
                        ProvideDeckFrameRateController {
                            val tutorialSlideState = rememberTutorialSlideProgress(showTutorial)
                            MainScreenHost(
                                activity = this@MainActivity,
                                deckSession = deckSession,
                                database = database,
                                photoWrites = photoWrites,
                                reviewCoalescer = reviewCoalescer,
                                photoMutationEpoch = photoMutationEpoch,
                                libraryDeletionGeneration = (application as MundruApp).libraryDeletionGeneration,
                                deckFastThumbCache = (application as MundruApp).deckFastThumbCache,
                                samplingEngine = samplingEngine,
                                albumManager = albumManager,
                                hasPermission = hasPermission,
                                isPartialAccess = isPartialAccess,
                                canManageMedia = canManageMedia,
                                hasManageMediaSettingsEntry = hasManageMediaSettingsEntry,
                                inventoryRevision = inventoryRevision,
                                onPermissionSecurityException = {
                                    val wasPartialAccess = isPartialAccess
                                    updatePermissionStatus()
                                    if (hasPermission && wasPartialAccess != isPartialAccess) inventoryRevision++
                                },
                                onRequestRequiredPermissions = ::requestRequiredPermissions,
                                onOpenManageMediaSettings = ::openManageMediaSettings,
                                onCanDirectDelete = ::canDirectDeleteMedia,
                                onRequestSystemDelete = ::requestSystemDelete,
                                onShowMessage = ::showDeleteMessage,
                                onBackgroundBlurEnabledChanged = { enabled ->
                                    isBackgroundBlurEnabled = enabled
                                    applySecurityFlags(enabled)
                                },
                                currentThemeMode = themeMode,
                                onThemeModeChange = { newMode ->
                                    themeMode = newMode
                                    prefs.edit().putInt("theme_mode", newMode.code).apply()
                                },
                                lowPowerMode = lowPowerMode,
                                onLowPowerModeChange = { enabled ->
                                    lowPowerMode = enabled
                                    prefs.edit().putBoolean(PREF_KEY_LOW_POWER_MODE, enabled).apply()
                                },
                                onShowTutorial = { showTutorial = true },
                                tutorialSlideProgress = { tutorialSlideState.value }
                            )
                            TutorialSlideOverlay(
                                visible = showTutorial,
                                progressState = tutorialSlideState,
                                onDismiss = { showTutorial = false }
                            )
                        }
                    }
                    else -> {
                        val isDarkPermission = MaterialTheme.colorScheme.background.luminance() < 0.5f
                        PermissionScreen(
                            isDark = isDarkPermission,
                            onRequest = { requestRequiredPermissions() }
                        )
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
                    PrivacyProtectionCurtain(
                        isDark = MaterialTheme.colorScheme.background.luminance() < 0.5f
                    )
                }
                    }
                }
                }
            }
        }
    }

    override fun onPause() {
        deleteController.onPause()
        super.onPause()
        // 拉起系统透明媒体删图授权（如已授 MANAGE_MEDIA 时 100ms 自动放行的 PermissionActivity）仅触发 onPause，
        // 绝不瞬间覆盖全屏「Mundru 隐私保护中」白/黑遮罩导致回收站页面闪动；真正退至后台时由 onStop 兜底保护。
        if (!deleteController.suppressPrivacyCurtainForModal && !deleteController.hasPendingSystemDelete) {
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
        if (hasCompletedInitialResume) {
            val wasPartialAccess = isPartialAccess
            updatePermissionStatus(includeManageMedia = true)
            if (hasPermission && (wasPartialAccess || isPartialAccess)) inventoryRevision++
        } else {
            hasCompletedInitialResume = true
        }
        deleteController.suppressPrivacyCurtainForModal = false
        isAppPaused = false
        applySecurityFlags(isBackgroundBlurEnabled)
    }

    override fun onPostResume() {
        super.onPostResume()
        deleteController.onPostResume()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        applySecurityFlags(isBackgroundBlurEnabled)
        deleteController.onWindowFocusChanged(hasFocus)
    }

    override fun onDestroy() {
        deleteController.onDestroy()
        super.onDestroy()
    }

    private fun updatePermissionStatus(includeManageMedia: Boolean = true) {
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
        if (includeManageMedia) {
            canManageMedia = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                runCatching { MediaStore.canManageMedia(this) }.getOrDefault(false)
            } else {
                false
            }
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
        deleteController.suppressPrivacyCurtainForModal = true
        permissionLauncher.launch(perms)
        // The system permission window is in a different process. Use that time instead of
        // competing with first-time indexing after the user grants access.
        val lowPowerEnabled = getSharedPreferences("mundru_prefs", Context.MODE_PRIVATE)
            .getBoolean(PREF_KEY_LOW_POWER_MODE, false)
        if (firstAccess && !lowPowerEnabled && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && permissionWarmup == null) {
            val app = applicationContext
            val density = resources.displayMetrics.density
            permissionWarmup = lifecycleScope.launch(Dispatchers.Default) {
                delay(200)
                DeckShaderWarmup.prepare(app, density) { isActive }
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        deleteController.saveInstanceState(outState)
        super.onSaveInstanceState(outState)
    }

    private fun showDeleteMessage(message: String) {
        toastController.show(message)
    }

    private fun requestSystemDelete(
        uris: List<Uri>,
        deferSystemConsentMs: Long = 0L,
        onCompleted: ((Set<String>) -> Unit)? = null
    ) {
        deleteController.requestSystemDelete(
            uris = uris,
            deferSystemConsentMs = deferSystemConsentMs,
            onCompleted = onCompleted
        )
    }
}
