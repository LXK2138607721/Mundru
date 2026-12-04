package com.lumina.cleaner.ui.settings

import android.content.ContentResolver
import android.net.Uri
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.lumina.cleaner.ActiveScreen
import com.lumina.cleaner.core.database.LocalTrashEntity
import com.lumina.cleaner.core.model.PhotoItem
import com.lumina.cleaner.domain.album.ActiveLibraryCountCache
import com.lumina.cleaner.domain.album.SettingsVisibleIdsState
import com.lumina.cleaner.domain.album.visibleImageIds
import com.lumina.cleaner.ui.theme.AppThemeMode
import com.lumina.cleaner.ui.trash.RecycleBinScreen
import kotlinx.coroutines.delay

@Stable
internal class SecondaryNavigationState(
    val mainParallaxState: State<Float>,
    val settingsSlideState: State<Float>,
    val binSlideState: State<Float>,
    settingsMountedState: State<Boolean>,
    binMountedState: State<Boolean>,
    isSettingsTransitioningState: State<Boolean>,
    isBinTransitioningState: State<Boolean>,
    isPageTransitioningState: State<Boolean>,
    isMainCoveredState: State<Boolean>
) {
    val settingsMounted by settingsMountedState
    val binMounted by binMountedState
    val isSettingsTransitioning by isSettingsTransitioningState
    val isBinTransitioning by isBinTransitioningState
    val isPageTransitioning by isPageTransitioningState
    val isMainCovered by isMainCoveredState
}

/**
 * 三屏（主舞台 / 设置页 / 回收站）常驻 GPU 视差推拉导航状态控制器：
 * 严守「永不销毁底层主舞台」与「绘制期纯 GPU 偏移、零布局重组」契约。
 */
@Composable
internal fun rememberSecondaryNavigationState(activeScreen: ActiveScreen): SecondaryNavigationState {
    val currentScreen by rememberUpdatedState(activeScreen)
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
    val settingsMountedState = remember {
        derivedStateOf { currentScreen == ActiveScreen.SETTINGS || settingsSlideState.value > 0f }
    }
    val binMountedState = remember {
        derivedStateOf { currentScreen == ActiveScreen.RECYCLE_BIN || binSlideState.value > 0f }
    }
    val isSettingsTransitioningState = remember {
        derivedStateOf { settingsSlideState.value in 0.001f..0.999f }
    }
    val isBinTransitioningState = remember {
        derivedStateOf { binSlideState.value in 0.001f..0.999f }
    }
    val isPageTransitioningState = remember {
        derivedStateOf { isSettingsTransitioningState.value || isBinTransitioningState.value }
    }
    val isMainCoveredState = remember {
        derivedStateOf { settingsSlideState.value >= 0.999f || binSlideState.value >= 0.999f }
    }
    return remember(navEase, mainParallaxState, settingsSlideState, binSlideState) {
        SecondaryNavigationState(
            mainParallaxState = mainParallaxState,
            settingsSlideState = settingsSlideState,
            binSlideState = binSlideState,
            settingsMountedState = settingsMountedState,
            binMountedState = binMountedState,
            isSettingsTransitioningState = isSettingsTransitioningState,
            isBinTransitioningState = isBinTransitioningState,
            isPageTransitioningState = isPageTransitioningState,
            isMainCoveredState = isMainCoveredState
        )
    }
}

/**
 * 顶层左侧滑入：设置页（常驻离屏预热 + 隐藏期参数快照冻结 + 严格可见 ID 交集扣减 + 绘制期零重组推拉）。
 */
@Composable
internal fun SettingsSlideContainer(
    navState: SecondaryNavigationState,
    activeScreen: ActiveScreen,
    lifecycleOwner: LifecycleOwner,
    contentResolver: ContentResolver,
    settingsVisibleIdsState: SettingsVisibleIdsState,
    onSettingsVisibleIdsStateChange: (SettingsVisibleIdsState) -> Unit,
    snapshotVisibleIds: Set<Long>,
    totalReviewedCount: Long,
    trashTotalBytes: Long,
    trashPhotoIds: List<Long>,
    currentBatchSize: Int,
    onBatchSizeChange: (Int) -> Unit,
    hapticIntensityLevel: Int,
    onHapticIntensityChange: (Int) -> Unit,
    swipeHapticsEnabled: Boolean,
    onSwipeHapticsEnabledChange: (Boolean) -> Unit,
    backgroundBlurEnabled: Boolean,
    onBackgroundBlurEnabledChange: (Boolean) -> Unit,
    showManageMediaEntry: Boolean,
    canManageMedia: Boolean,
    onOpenManageMediaSettings: () -> Unit,
    currentThemeMode: AppThemeMode,
    onThemeModeChange: (AppThemeMode) -> Unit,
    onShowTutorial: () -> Unit,
    onBack: () -> Unit
) {
    if (!navState.settingsMounted) return
    val isSettingsActive = activeScreen == ActiveScreen.SETTINGS
    LaunchedEffect(isSettingsActive, settingsVisibleIdsState.visitToken) {
        if (!isSettingsActive) {
            onSettingsVisibleIdsStateChange(settingsVisibleIdsState.onExitSettings())
            return@LaunchedEffect
        }
        val token = settingsVisibleIdsState.visitToken
        delay(360L)
        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            contentResolver.visibleImageIds().collect { ids ->
                onSettingsVisibleIdsStateChange(settingsVisibleIdsState.onLiveIdsLoaded(token, ids))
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
            visibleIds = settingsVisibleIdsState.effectiveVisibleIds(snapshotVisibleIds),
            trashIds = trashPhotoIds
        )
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .graphicsLayer {
                val p = navState.settingsSlideState.value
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
            onBatchSizeChange = onBatchSizeChange,
            hapticIntensityLevel = hapticIntensityLevel,
            onHapticIntensityChange = onHapticIntensityChange,
            swipeHapticsEnabled = swipeHapticsEnabled,
            onSwipeHapticsEnabledChange = onSwipeHapticsEnabledChange,
            backgroundBlurEnabled = backgroundBlurEnabled,
            onBackgroundBlurEnabledChange = onBackgroundBlurEnabledChange,
            showManageMediaEntry = showManageMediaEntry,
            canManageMedia = canManageMedia,
            onOpenManageMediaSettings = onOpenManageMediaSettings,
            currentThemeMode = currentThemeMode,
            onThemeModeChange = onThemeModeChange,
            totalReviewed = reviewedSnapshot,
            trashBytes = trashBytesSnapshot,
            totalPhotos = totalPhotosSnapshot,
            onShowTutorial = onShowTutorial,
            onBack = onBack,
            isActive = isSettingsActive,
            isTransitioning = navState.isSettingsTransitioning
        )
    }
}

/**
 * 顶层右侧滑入：相册回收站（常驻离屏预热 + 隐藏期列表快照冻结 + 绘制期零重组推拉）。
 */
@Composable
internal fun RecycleBinSlideContainer(
    navState: SecondaryNavigationState,
    activeScreen: ActiveScreen,
    trashItems: List<LocalTrashEntity>,
    onResolvePhotoItem: suspend (Long) -> PhotoItem?,
    onRestore: (photoIds: List<Long>, onFailure: () -> Unit) -> Unit,
    onPermanentDelete: (uris: List<Uri>, deferSystemConsentMs: Long, onCompleted: (Set<String>) -> Unit) -> Unit,
    onBack: () -> Unit,
    canDirectDelete: Boolean
) {
    if (!navState.binMounted) return
    val isBinActive = activeScreen == ActiveScreen.RECYCLE_BIN
    var binTrashSnapshot by remember { mutableStateOf<List<LocalTrashEntity>>(emptyList()) }
    if (isBinActive) SideEffect { binTrashSnapshot = trashItems }
    Box(
        modifier = Modifier
            .fillMaxSize()
            .graphicsLayer {
                val p = navState.binSlideState.value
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
            onResolvePhotoItem = onResolvePhotoItem,
            onRestore = onRestore,
            onPermanentDelete = onPermanentDelete,
            onBack = onBack,
            isActive = isBinActive,
            isTransitioning = navState.isBinTransitioning,
            canDirectDelete = canDirectDelete
        )
    }
}
