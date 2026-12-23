package com.lumina.cleaner.ui.deck

import android.net.Uri
import android.os.Build
import android.os.SystemClock
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.WindowInsets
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
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableFloatState
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RenderEffect as ComposeRenderEffect
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.lumina.cleaner.ActiveScreen
import com.lumina.cleaner.BuildConfig
import com.lumina.cleaner.core.database.LocalTrashEntity
import com.lumina.cleaner.core.model.QuarterBucket
import com.lumina.cleaner.core.model.PhotoItem
import com.lumina.cleaner.core.model.SamplingMode
import com.lumina.cleaner.core.util.HapticFeedback
import com.lumina.cleaner.core.util.MundruPerfTrace
import com.lumina.cleaner.core.util.formatFileSize
import com.lumina.cleaner.core.util.profileImageSource
import com.lumina.cleaner.domain.album.AlbumInfo
import com.lumina.cleaner.domain.album.ColdStartDeckLoad
import com.lumina.cleaner.ui.album.AlbumBottomSheet
import com.lumina.cleaner.ui.album.QuarterBottomSheet
import com.lumina.cleaner.ui.glass.LiquidGlassSurface
import com.lumina.cleaner.ui.glass.LiquidVortexState
import com.lumina.cleaner.ui.glass.LocalDeckRenderPolicy
import com.lumina.cleaner.ui.glass.MotionStyle
import com.lumina.cleaner.ui.glass.liquidBackdropSource
import com.lumina.cleaner.ui.glass.liquidStaticTopBackdropSource
import com.lumina.cleaner.ui.glass.liquidVortexEffect
import com.lumina.cleaner.ui.glass.rememberLiquidBackdropState
import com.lumina.cleaner.ui.theme.stableStatusBarsPadding
import com.lumina.cleaner.ui.trash.TrashDeleteConfirmSheet
import kotlinx.coroutines.delay

/**
 * 常驻底层主舞台：包含顶部相片氛围流光、液态玻璃采样源、AGSL 液态漩涡容器、
 * `CardStack`、模式选择浮层、悬浮玻璃操作栏，以及图集/季度/清空回收站确认抽屉。
 *
 * 严格遵循铁律 3、4、5：
 * - [trashPullState]、[trashThresholdState]、[trashTargetRef]、[lastAmbientSwitchMsRef]、[vortexState] 均保持延迟/引用访问；
 * - 外部 `key(startupLoad)`、`gesturesEnabled` 与 `onSwipe*` 互斥守卫原样保留。
 */
@Composable
internal fun MainDeckStage(
    isDarkTheme: Boolean,
    activeScreen: ActiveScreen,
    isPageTransitioning: Boolean,
    isMainCovered: Boolean,
    isLoading: Boolean,
    isPartialAccess: Boolean,
    currentMode: SamplingMode,
    sessionState: DeckSessionState,
    startupLoad: ColdStartDeckLoad?,
    coldStartRecoveryEpoch: Int = 0,
    isBatchInCooldown: Boolean,
    deckImageWidthPx: Int,
    selectedAlbumBucket: String?,
    selectedQuarterBucket: QuarterBucket?,
    showModeSelector: Boolean,
    showAlbumSheet: Boolean,
    availableAlbums: List<AlbumInfo>,
    showQuarterSheet: Boolean,
    availableQuarters: List<QuarterBucket>,
    showBatchEmptySheet: Boolean,
    trashItems: List<LocalTrashEntity>,
    trashTotalBytes: Long,
    stableAmbientPhotoState: MutableState<PhotoItem?>,
    lastAmbientSwitchMsRef: LongArray,
    vortexState: LiquidVortexState,
    trashAnchorRef: Array<TrashTargetAnchor?>,
    trashPullState: MutableFloatState,
    trashThresholdState: MutableState<Boolean>,
    trashImpactTrigger: Int,
    onTrashArcImpact: () -> Unit,
    isViewingPhoto: Boolean,
    viewingPhotoId: Long? = null,
    viewerHasSourceBounds: Boolean = false,
    viewerProgressProvider: () -> Float = { 0f },
    onOpenViewer: (photo: PhotoItem, focus: Offset?, source: DeckViewerSource?) -> Unit,
    onRequestRequiredPermissions: () -> Unit,
    onReloadBatch: (mode: SamplingMode, refreshLibrary: Boolean, useVortex: Boolean) -> Unit,
    onManualRefreshTap: () -> Unit,
    onSwipeLeft: (PhotoItem) -> Unit,
    onSwipeRight: () -> Unit,
    onSwipeUp: (PhotoItem) -> Unit,
    onCanDirectDelete: () -> Boolean,
    onShowBatchEmptySheet: (Boolean) -> Unit,
    onRequestSystemDelete: (List<Uri>) -> Unit,
    onShowModeSelector: (Boolean) -> Unit,
    onSelectMode: (SamplingMode) -> Unit,
    onSelectAlbum: (String?) -> Unit,
    onDismissAlbumSheet: () -> Unit,
    onSelectQuarter: (QuarterBucket?) -> Unit,
    onDismissQuarterSheet: () -> Unit,
    onReselectQuarter: (() -> Unit)? = null,
    onOpenSettings: () -> Unit,
    onOpenRecycleBin: () -> Unit,
    onMarkDeckInteraction: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val renderPolicy = LocalDeckRenderPolicy.current
    val allowAmbient = renderPolicy.allowAmbient
    val backdropState = rememberLiquidBackdropState(shareTopBlur = true)
    val wasMainCoveredRef = remember { booleanArrayOf(false) }
    val prevAllowGlassRef = remember { booleanArrayOf(renderPolicy.allowGlass) }
    SideEffect {
        if ((wasMainCoveredRef[0] && !isMainCovered) || (!prevAllowGlassRef[0] && renderPolicy.allowGlass)) {
            backdropState.markNeedsResumeRefresh()
        }
        wasMainCoveredRef[0] = isMainCovered
        prevAllowGlassRef[0] = renderPolicy.allowGlass
    }

    Box(
        modifier = modifier.fillMaxSize()
    ) {
        // 第 1 层：液态玻璃实时采样底层舞台（实时相片氛围流光 + 三层纵深卡堆，作为玻璃兄弟底层，0 递归）
        // 漩涡换批期间暂停全屏离屏复录，避免顶部 5~6 枚玻璃胶囊重复执行全屏 AGSL 漩涡着色器；旋展结束立刻恢复实时采样
        val bgColor = MaterialTheme.colorScheme.background
        val ambientCrossfadeProgress = remember { Animatable(1f) }
        val ambientSyncNonceState = remember { mutableFloatStateOf(0f) }
        val pendingAmbientSyncRef = remember { booleanArrayOf(false) }
        val isAmbientAnimatingState = remember { mutableStateOf(false) }
        val horizontalOnlySwipeState = remember { mutableStateOf(false) }
        val isTrashPullActiveForStaticTop = remember(trashPullState) {
            derivedStateOf { trashPullState.floatValue > 0.005f }
        }
        val ambientBlurEffect = remember(allowAmbient) {
            if (allowAmbient && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                android.graphics.RenderEffect.createBlurEffect(
                    8f, 8f, android.graphics.Shader.TileMode.CLAMP
                ).asComposeRenderEffect()
            } else null
        }
        val currentPhoto = sessionState.currentPhoto
        val startupPhotoUnavailable = currentPhoto != null && currentPhoto.id in startupLoad?.placeholderIds.orEmpty()
        LaunchedEffect(allowAmbient) {
            if (allowAmbient) {
                ambientSyncNonceState.floatValue += 1f
            } else {
                isAmbientAnimatingState.value = false
                pendingAmbientSyncRef[0] = false
            }
        }
        LaunchedEffect(vortexState.isActive, allowAmbient) {
            if (allowAmbient && !vortexState.isActive && pendingAmbientSyncRef[0]) {
                pendingAmbientSyncRef[0] = false
                ambientSyncNonceState.floatValue += 1f
            }
        }
        LaunchedEffect(currentPhoto?.id, vortexState.isActive, startupPhotoUnavailable, allowAmbient) {
            if (!allowAmbient) {
                isAmbientAnimatingState.value = false
                return@LaunchedEffect
            }
            val currentAmbient = stableAmbientPhotoState.value
            if (currentPhoto != null && !startupPhotoUnavailable && (!vortexState.isActive || currentAmbient == null)) {
                if (currentAmbient?.id == currentPhoto.id) {
                    // 漩涡奇点阶段已同步切换完氛围图；旋展收束瞬间递增 1 次信号刷新顶栏液态玻璃采样即归零静息
                    lastAmbientSwitchMsRef[0] = SystemClock.elapsedRealtime()
                    if (!MundruPerfTrace.optimizedVortex && !vortexState.isActive) {
                        ambientSyncNonceState.floatValue += 1f
                    }
                    return@LaunchedEffect
                }
                val now = SystemClock.elapsedRealtime()
                val prevSwitch = lastAmbientSwitchMsRef[0]
                val elapsed = if (prevSwitch > 0L) now - prevSwitch else Long.MAX_VALUE
                lastAmbientSwitchMsRef[0] = now
                // 慢速浏览 0ms 瞬切流光；极速连滑 (<240ms) 自动防抖 180ms，彻底杜绝 Crossfade 叠加 3~4 层全宽模糊
                if (currentAmbient != null && DeckIdleWorkPolicy.shouldDebounceAmbientUpdate(elapsed)) {
                    delay(DeckIdleWorkPolicy.RAPID_AMBIENT_DEBOUNCE_MS)
                }
                if (stableAmbientPhotoState.value?.id != currentPhoto.id) {
                    stableAmbientPhotoState.value = currentPhoto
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
        // Only the single, centered progress pill can use a narrower blur source.
        val centeredProgress = selectedAlbumBucket == null && selectedQuarterBucket == null &&
            sessionState.initialBatchCount in 1..99 && LocalDensity.current.fontScale <= 1.2f
        val mainGlassCacheKey = remember(
            centeredProgress,
            isDarkTheme,
            ambientSyncNonceState.floatValue,
            trashImpactTrigger,
            isLoading,
            sessionState.isBatchComplete,
            showModeSelector
        ) {
            listOf(
                centeredProgress,
                isDarkTheme,
                ambientSyncNonceState.floatValue,
                trashImpactTrigger,
                isLoading,
                sessionState.isBatchComplete,
                showModeSelector
            )
        }
        val mainLiveBackdropUpdates: () -> Boolean = {
            renderPolicy.allowGlass &&
                !isPageTransitioning &&
                !isMainCovered &&
                !vortexState.isActive &&
                (isAmbientAnimatingState.value || trashPullState.floatValue > 0.005f)
        }
        val preferStaticTopStrips: () -> Boolean = {
            renderPolicy.allowGlass && DeckIdleWorkPolicy.shouldPreferStaticTopStrips(
                isMainCovered = isMainCovered,
                isVortexActive = vortexState.isActive,
                isModeMenuOpen = showModeSelector,
                isPartialAccess = isPartialAccess,
                isTrashPullActive = isTrashPullActiveForStaticTop.value
            )
        }
        Box(
            modifier = Modifier
                .fillMaxSize()
                .liquidBackdropSource(
                    state = backdropState,
                    centeredProgress = centeredProgress,
                    enabled = renderPolicy.allowGlass && !vortexState.isActive && !isMainCovered,
                    pauseRecording = {
                        isPageTransitioning || DeckIdleWorkPolicy.shouldPauseBackdropRecording(
                            isHorizontalSwipeOnly = horizontalOnlySwipeState.value,
                            isTrashPullActive = trashPullState.floatValue > 0.005f,
                            isAmbientCrossfading = isAmbientAnimatingState.value,
                            isModeMenuOpen = showModeSelector,
                            isVortexActive = vortexState.isActive
                        )
                    },
                    invalidationKey = mainGlassCacheKey,
                    topStripStatusBarHeight = WindowInsets.statusBars.asPaddingValues().calculateTopPadding(),
                    preferStaticBlurStrips = preferStaticTopStrips
                )
                .background(bgColor)
        ) {
            // Blur the thumbnail in a small layer before scaling it into the stage.
            if (allowAmbient) {
                AmbientAuraLayer(
                    stableAmbientPhotoState = stableAmbientPhotoState,
                    ambientSyncNonceState = ambientSyncNonceState,
                    pendingAmbientSyncRef = pendingAmbientSyncRef,
                    backdropState = backdropState,
                    bgColor = bgColor,
                    isDarkTheme = isDarkTheme,
                    isLoading = isLoading,
                    vortexActive = vortexState.isActive,
                    isMainCovered = isMainCovered,
                    deckImageWidthPx = deckImageWidthPx,
                    ambientBlurEffect = ambientBlurEffect,
                    preferStaticTopStrips = preferStaticTopStrips,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(340.dp)
                        .align(Alignment.TopCenter)
                        .clipToBounds()
                )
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
                            modifier = Modifier.clickable { onRequestRequiredPermissions() }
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
                        val densityPx = LocalDensity.current.density
                        val paperVerticalExtraPx = ((DEFAULT_PAPER_TOP_INSET_DP + DEFAULT_PAPER_BOTTOM_INSET_DP + 20f) * densityPx).toInt()
                        val cardHeight = sessionState.visibleDeck.take(3).maxOfOrNull { photo ->
                            (deckImageWidthPx / deckCardAspectRatio(photo.aspectRatio)).toInt() + paperVerticalExtraPx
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
                                    HapticFeedback.doublePulse(context)
                                }
                                // 批次完成液态玻璃暗房结算卡片（点击开启新批次直接通过 AGSL 液态漩涡无转圈换入下一批）
                                DeckBatchCompleteCard(
                                    reviewedBatchCount = sessionState.initialBatchCount,
                                    trashedInBatchCount = sessionState.trashedInBatchCount,
                                    totalTrashCount = trashItems.size,
                                    totalTrashBytes = trashItems.sumOf { it.size },
                                    isDark = isDarkTheme,
                                    onStartNextBatch = {
                                        onReloadBatch(currentMode, false, true)
                                    },
                                    onEmptyTrash = {
                                        if (onCanDirectDelete()) {
                                            HapticFeedback.tick(context)
                                            onShowBatchEmptySheet(true)
                                        } else {
                                            HapticFeedback.heavy(context)
                                            onRequestSystemDelete(trashItems.map { Uri.parse(it.uriString) })
                                        }
                                    }
                                )
                            } else if (sessionState.visibleDeck.isEmpty()) {
                                DeckEmptyStatusCard(
                                    isBatchInCooldown = isBatchInCooldown,
                                    isDark = isDarkTheme,
                                    onSwitchMode = {
                                        HapticFeedback.click(context)
                                        onShowModeSelector(true)
                                    },
                                    onRescan = {
                                        onReloadBatch(currentMode, true, true)
                                    },
                                    secondaryActionText = if (currentMode == SamplingMode.QUARTER_CLEANUP) "重新选择季度" else null,
                                    onSecondaryAction = if (currentMode == SamplingMode.QUARTER_CLEANUP) {
                                        {
                                            HapticFeedback.click(context)
                                            onReselectQuarter?.invoke()
                                        }
                                    } else null
                                )
                            } else key(coldStartRecoveryEpoch) {
                                CardStack(
                                    photos = sessionState.visibleDeck,
                                    currentIndex = sessionState.currentIndex,
                                    gesturesEnabled = !isLoading && !isViewingPhoto && activeScreen == ActiveScreen.MAIN && !showModeSelector,
                                    startupPlaceholderIds = startupLoad?.placeholderIds.orEmpty(),
                                    onPhotoLoad = if (startupLoad != null && startupLoad.placeholderIds.isNotEmpty()) {
                                        { photoId, succeeded ->
                                            startupLoad.recordResult(photoId, succeeded)
                                        }
                                    } else null,
                                    onInteractiveDraw = if (BuildConfig.PERFORMANCE_PROFILE) {
                                        remember(vortexState) { vortexState::measureInteractiveFrame }
                                    } else null,
                                    batchGeneration = sessionState.batchGeneration,
                                    viewingPhotoId = viewingPhotoId,
                                    viewerHasSourceBounds = viewerHasSourceBounds,
                                    viewerProgressProvider = viewerProgressProvider,
                                    showFileSize = currentMode == SamplingMode.LARGE_PHOTO_CLEANUP,
                                    trashAnchorProvider = { trashAnchorRef[0] },
                                    trashPullState = trashPullState,
                                    trashThresholdState = trashThresholdState,
                                    onTrashArcImpact = onTrashArcImpact,
                                    backdropState = backdropState,
                                    horizontalOnlySwipeState = horizontalOnlySwipeState,
                                    ambientMotionSignal = { ambientCrossfadeProgress.value + ambientSyncNonceState.floatValue },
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
                                    onClickPhoto = { photo, source ->
                                        if (activeScreen == ActiveScreen.MAIN && !vortexState.isActive && !showModeSelector &&
                                            photo.id !in startupLoad?.placeholderIds.orEmpty()
                                        ) {
                                            onMarkDeckInteraction()
                                            HapticFeedback.click(context)
                                            onOpenViewer(photo, null, source)
                                        }
                                    },
                                    onDoubleClickPhoto = { photo, focus, source ->
                                        if (activeScreen == ActiveScreen.MAIN && !vortexState.isActive && !showModeSelector &&
                                            photo.id !in startupLoad?.placeholderIds.orEmpty()
                                        ) {
                                            onMarkDeckInteraction()
                                            HapticFeedback.click(context)
                                            onOpenViewer(photo, focus, source)
                                        }
                                    },
                                    onSwipeLeft = onSwipeLeft,
                                    onSwipeRight = onSwipeRight,
                                    onSwipeUp = onSwipeUp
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

        // 第 1.5 层：居中悬浮真·液态玻璃微型进度胶囊与专清副标签
        DeckProgressAndFilterPills(
            isLoading = isLoading,
            selectedAlbumBucket = selectedAlbumBucket,
            selectedQuarterBucket = selectedQuarterBucket,
            sessionState = sessionState,
            backdropState = backdropState,
            isDarkTheme = isDarkTheme,
            mainGlassCacheKey = mainGlassCacheKey,
            mainLiveBackdropUpdates = mainLiveBackdropUpdates,
            modifier = Modifier.align(Alignment.TopCenter)
        )

        // 下拉或上滑越过入桶阈值时的无障碍释放提示胶囊（低功耗纯色+1dp，正常态玻璃质感）
        val showReleaseToTrashHint by remember(
            trashThresholdState,
            activeScreen,
            isLoading,
            isViewingPhoto,
            showModeSelector
        ) {
            derivedStateOf {
                trashThresholdState.value &&
                    activeScreen == ActiveScreen.MAIN &&
                    !isLoading &&
                    !isViewingPhoto &&
                    !showModeSelector
            }
        }
        AnimatedVisibility(
            visible = showReleaseToTrashHint,
            enter = fadeIn(animationSpec = tween(120)),
            exit = fadeOut(animationSpec = tween(100)),
            modifier = Modifier
                .align(Alignment.TopCenter)
                .stableStatusBarsPadding()
                .padding(top = 92.dp)
                .semantics { liveRegion = LiveRegionMode.Polite }
        ) {
            val isSimpleMode = renderPolicy.style == MotionStyle.SIMPLE
            val capsuleShape = CircleShape
            if (isSimpleMode) {
                Box(
                    modifier = Modifier
                        .background(Color(0xFFEA4335), capsuleShape)
                        .border(1.dp, Color.White.copy(alpha = 0.25f), capsuleShape)
                        .padding(horizontal = 14.dp, vertical = 6.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = "松手移入回收站",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = Color.White,
                        maxLines = 1
                    )
                }
            } else {
                LiquidGlassSurface(
                    backdrop = backdropState,
                    isDark = true,
                    cornerRadius = 18.dp,
                    blurRadius = 14.dp,
                    refractionStrengthDp = 8.dp,
                    tintColor = Color(0xD8EA4335),
                    elevation = 6.dp,
                    staticBackdropCache = true,
                    backdropCacheKey = mainGlassCacheKey,
                    liveBackdropUpdates = mainLiveBackdropUpdates,
                    useSharedBlurredStrip = true,
                    pressBounce = false
                ) {
                    Text(
                        text = "松手移入回收站",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = Color.White,
                        maxLines = 1,
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp)
                    )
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
            onSelectMode = onSelectMode,
            onDismiss = { onShowModeSelector(false) }
        )

        // 第 3 层：顶部悬浮真·液态玻璃操作栏
        DeckTopActionRow(
            currentMode = currentMode,
            showModeSelector = showModeSelector,
            trashCount = trashItems.size,
            backdropState = backdropState,
            isDarkTheme = isDarkTheme,
            mainGlassCacheKey = mainGlassCacheKey,
            mainLiveBackdropUpdates = mainLiveBackdropUpdates,
            trashPullState = trashPullState,
            trashThresholdState = trashThresholdState,
            trashImpactTrigger = trashImpactTrigger,
            onTrashAnchorPositioned = { trashAnchorRef[0] = it },
            onOpenSettings = onOpenSettings,
            onToggleModeSelector = { onShowModeSelector(!showModeSelector) },
            onManualRefreshTap = onManualRefreshTap,
            onOpenRecycleBin = onOpenRecycleBin,
            modifier = Modifier.align(Alignment.TopCenter)
        )

        // 图集专清选择弹层
        if (showAlbumSheet) {
            AlbumBottomSheet(
                albums = availableAlbums,
                selectedAlbum = selectedAlbumBucket,
                onSelectAlbum = onSelectAlbum,
                onDismiss = onDismissAlbumSheet
            )
        }

        // 季度专清选择弹层
        if (showQuarterSheet) {
            QuarterBottomSheet(
                quarters = availableQuarters,
                selectedQuarter = selectedQuarterBucket,
                onSelectQuarter = onSelectQuarter,
                onDismiss = onDismissQuarterSheet
            )
        }

        // 主界面批次完成卡「清空回收站」深浅双色微光玻璃确认浮层
        if (showBatchEmptySheet) {
            if (trashItems.isEmpty()) {
                LaunchedEffect(Unit) { onShowBatchEmptySheet(false) }
            } else {
                val batchTrashSize = remember(trashTotalBytes) { formatFileSize(trashTotalBytes) }
                TrashDeleteConfirmSheet(
                    title = "清空回收站全部 ${trashItems.size} 张照片？",
                    subtitle = "永久释放 $batchTrashSize，删除后不可恢复",
                    confirmText = "彻底删除",
                    isDark = isDarkTheme,
                    onDismiss = { onShowBatchEmptySheet(false) },
                    onConfirm = {
                        onShowBatchEmptySheet(false)
                        HapticFeedback.heavy(context)
                        onRequestSystemDelete(trashItems.map { Uri.parse(it.uriString) })
                    }
                )
            }
        }
    }
}

@Composable
private fun AmbientAuraLayer(
    stableAmbientPhotoState: MutableState<PhotoItem?>,
    ambientSyncNonceState: MutableFloatState,
    pendingAmbientSyncRef: BooleanArray,
    backdropState: com.lumina.cleaner.ui.glass.LiquidBackdropState,
    bgColor: Color,
    isDarkTheme: Boolean,
    isLoading: Boolean,
    vortexActive: Boolean,
    isMainCovered: Boolean,
    deckImageWidthPx: Int,
    ambientBlurEffect: ComposeRenderEffect?,
    preferStaticTopStrips: () -> Boolean,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val ambientPhoto = stableAmbientPhotoState.value
    val nonce = ambientSyncNonceState.floatValue
    val staticTopKey = remember(ambientPhoto?.id, nonce, isDarkTheme, isLoading) {
        listOf(ambientPhoto?.id, nonce, isDarkTheme, isLoading)
    }
    Box(
        modifier = modifier.liquidStaticTopBackdropSource(
            state = backdropState,
            backgroundColor = bgColor,
            enabled = !vortexActive && !isMainCovered,
            shouldRecord = preferStaticTopStrips,
            invalidationKey = staticTopKey
        )
    ) {
        if (ambientPhoto != null && !isLoading) {
            BoxWithConstraints(
                modifier = Modifier.fillMaxSize().clipToBounds(),
                contentAlignment = Alignment.Center
            ) {
                val thumbnailWidth = with(LocalDensity.current) { 128.toDp() }
                    .coerceAtMost(maxWidth)
                val thumbnailHeight = thumbnailWidth * (maxHeight / maxWidth.coerceAtLeast(1.dp))
                val scale = maxWidth / thumbnailWidth.coerceAtLeast(1.dp) * 1.18f
                val fadeBrush = remember(bgColor, isDarkTheme) {
                    Brush.verticalGradient(
                        colorStops = arrayOf(
                            0.00f to bgColor.copy(alpha = if (isDarkTheme) 0.14f else 0.16f),
                            0.42f to bgColor.copy(alpha = if (isDarkTheme) 0.58f else 0.60f),
                            0.84f to bgColor,
                            1.00f to bgColor
                        )
                    )
                }
                Crossfade(
                    targetState = ambientPhoto,
                    animationSpec = tween(durationMillis = if (vortexActive) 120 else 260),
                    modifier = Modifier.fillMaxSize(),
                    label = "ambient_glass_aura"
                ) { photo ->
                    Box(
                        modifier = Modifier.fillMaxSize(),
                        contentAlignment = Alignment.Center
                    ) {
                        val auraCacheKey = photo.uri to photo.dateModified
                        val deckCardKey = deckCardMemoryCacheKey(photo, deckImageWidthPx)
                        val auraRequest = remember(auraCacheKey, deckCardKey) {
                            ImageRequest.Builder(context)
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
                                val skipStaticSync = backdropState.staticTopBlurLayer != null &&
                                    backdropState.hasRecordedStaticTop &&
                                    preferStaticTopStrips()
                                if (!MundruPerfTrace.optimizedVortex) {
                                    if (!skipStaticSync) ambientSyncNonceState.floatValue += 1f
                                } else if (photo.id == stableAmbientPhotoState.value?.id) {
                                    if (vortexActive) {
                                        pendingAmbientSyncRef[0] = true
                                    } else {
                                        pendingAmbientSyncRef[0] = false
                                        if (!skipStaticSync) ambientSyncNonceState.floatValue += 1f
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
                    }
                }
                // 底部柔和羽化融入主背景，在 84% 处即完全衰减为纯背景色，彻底杜绝任何硬边缘
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(fadeBrush)
                )
            }
        }
    }
}
