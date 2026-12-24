package com.lumina.cleaner.ui.deck

import android.os.Build
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableFloatState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.GraphicsLayerScope
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.lumina.cleaner.core.model.PhotoItem
import com.lumina.cleaner.core.util.MundruPerfTrace
import com.lumina.cleaner.ui.glass.LocalDeckRenderPolicy
import com.lumina.cleaner.ui.glass.MotionStyle
import kotlin.math.abs

// 稳定对象复用（四边直角实体相片纸投影形状）
internal val CardCornerShape = RectangleShape

internal fun nextLayerMetricsFor(
    targetMotion: DeckCardMotionState,
    keepSettled: Boolean
): DeckDepthMetrics {
    if (keepSettled) {
        // 上一张已被同步打断提交但重组尚未落帧，保持第二层处于 1.0 清晰就位态，杜绝 1 帧闪回模糊
        return DeckDepthModel.interpolateSecondLayer(1f)
    }
    return targetMotion.returnStart?.let {
        DeckReturnModel.nextLayer(targetMotion.returnProgress.value, it.depth)
    } ?: DeckDepthModel.interpolateSecondLayer(targetMotion.currentDepthProgress)
}

internal fun currentDragTrashPull(
    targetMotion: DeckCardMotionState,
    verticalThreshold: Float
): Float {
    if (targetMotion.returnStart != null || targetMotion.trashArcStart != null) return 0f
    return DeckTrashArcModel.dragTrashPull(targetMotion.currentOffsetX, targetMotion.currentOffsetY, verticalThreshold)
}

internal fun GraphicsLayerScope.applyFrontMotionTransform(
    targetMotion: DeckCardMotionState,
    controller: DeckStageMotionController,
    densityPx: Float,
    verticalThreshold: Float,
    vortexBloomProgress: () -> Float,
    simpleMode: Boolean = false,
    downThresholdPx: Float = 0f,
    scatter: DeckScatterPose? = null
) {
    val returning = targetMotion.returnStart
    val trashing = targetMotion.trashArcStart
    val incomingExtraX = if (controller.incomingReturnPhotoId == targetMotion.photoId) {
        controller.incomingReturnOffsetX.value
    } else 0f
    when {
        returning != null -> {
            val frame = DeckReturnModel.currentCard(
                progress = targetMotion.returnProgress.value,
                start = returning,
                density = densityPx,
                targetScatter = if (simpleMode) null else scatter
            )
            scaleX = if (simpleMode) 1f else frame.scale
            scaleY = if (simpleMode) 1f else frame.scale
            translationX = frame.x + incomingExtraX
            translationY = if (simpleMode) 0f else frame.y
            rotationZ = if (simpleMode) 0f else frame.rotation
            rotationX = 0f
            rotationY = 0f
            alpha = 1f
        }
        trashing != null -> {
            if (simpleMode) {
                val p = targetMotion.trashArcProgress.value.coerceIn(0f, 1f)
                val slideDirY = if (trashing.launchMode == TrashLaunchMode.DOWN_SLINGSHOT) 180f else -180f
                scaleX = 1f
                scaleY = 1f
                translationX = trashing.startX * (1f - p) + incomingExtraX * (1f - p)
                translationY = trashing.startY + (slideDirY * densityPx * p)
                rotationZ = 0f
                rotationX = 0f
                rotationY = 0f
                alpha = (1f - p).coerceIn(0f, 1f)
            } else {
                val frame = DeckTrashArcModel.frameAt(targetMotion.trashArcProgress.value, trashing, densityPx)
                scaleX = frame.scaleX
                scaleY = frame.scaleY
                translationX = frame.x + incomingExtraX * (1f - targetMotion.trashArcProgress.value)
                translationY = frame.y
                cameraDistance = 14f * densityPx
                rotationZ = frame.rotationZ
                rotationX = frame.rotationX
                rotationY = frame.rotationY
                alpha = frame.alpha
            }
        }
        else -> {
            val pull = DeckTrashArcModel.dragTrashPull(
                targetMotion.currentOffsetX,
                targetMotion.currentOffsetY,
                verticalThreshold
            )
            val downPull = targetMotion.downPull.floatValue
            if (simpleMode) {
                scaleX = 1f
                scaleY = 1f
                translationX = targetMotion.currentOffsetX + incomingExtraX
                translationY = targetMotion.currentOffsetY
                rotationZ = 0f
                rotationX = 0f
                rotationY = 0f
                alpha = 1f
            } else {
                val bloom = vortexBloomProgress().coerceIn(0f, 1f)
                if (bloom < 1f) {
                    // 严格单调舒展（0.86x -> 1.000x，绝不过冲变大再回缩抖动）
                    val s = 0.86f + 0.14f * bloom
                    scaleX = s
                    scaleY = s
                    translationX = targetMotion.currentOffsetX
                    translationY = targetMotion.currentOffsetY
                    rotationZ = if (MundruPerfTrace.alignVortexCards) 0f else -4f * (1f - bloom)
                    rotationX = 0f
                    rotationY = 0f
                    alpha = (bloom / 0.28f).coerceIn(0f, 1f)
                } else {
                    scaleX = 1f
                    scaleY = 1f
                    translationX = targetMotion.currentOffsetX + incomingExtraX
                    translationY = targetMotion.currentOffsetY
                    cameraDistance = 14f * densityPx
                    rotationX = if (downPull > 0.005f) {
                        DownSlingGestureModel.downDragTiltXDegrees(downPull)
                    } else {
                        DeckTrashArcModel.dragTiltXDegrees(pull)
                    }
                    rotationY = 0f
                    rotationZ = when {
                        downPull > 0.005f -> DownSlingGestureModel.downDragRotationZDegrees(
                            rawDx = targetMotion.downRawDx,
                            threshold = downThresholdPx,
                            pull = downPull
                        )
                        pull > 0.05f -> (targetMotion.currentOffsetX * 0.02f) + pull * 4.5f
                        targetMotion.currentOffsetX < 0f -> targetMotion.currentOffsetX * 0.035f
                        else -> targetMotion.currentOffsetX * 0.012f
                    }
                    alpha = 1f
                }
            }
        }
    }
}

/**
 * 末卡底层液态玻璃结算卡实时预显：当滑到批次最后一张 (nextPhoto == null 或抢滑预显末卡) 时，
 * 随左滑/上滑 1:1 跟手淡入、上浮推进，并仅在圆角玻璃容器内部对内容施加 TileMode.DECAL 柔焦对焦。
 */
@Composable
internal fun DeckCompletionPreviewLayer(
    activeFrontMotion: DeckCardMotionState,
    flushedPhotoId: Long?,
    currentPhotoId: Long,
    promotedRoleOffset: Int,
    trashPullState: MutableFloatState?,
    density: Density,
    vortexBloomProgress: () -> Float,
    completionCardPreview: @Composable (isTrashingLastPhoto: Boolean, contentBlurModifier: Modifier) -> Unit
) {
    val renderPolicy = LocalDeckRenderPolicy.current
    val completionBlurCache = if (renderPolicy.allowDepthBlur && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) remember {
        DeckBlurCache { px ->
            android.graphics.RenderEffect.createBlurEffect(
                px, px, android.graphics.Shader.TileMode.DECAL
            ).asComposeRenderEffect()
        }
    } else null
    val isTrashingLastPhoto by remember(activeFrontMotion, trashPullState) {
        derivedStateOf {
            activeFrontMotion.trashArcStart != null || (trashPullState?.floatValue ?: 0f) > 0.35f
        }
    }
    val contentBlurModifier = Modifier.graphicsLayer {
        if (completionBlurCache == null || activeFrontMotion.returnStart != null || vortexBloomProgress() < 0.99f) {
            renderEffect = null
            return@graphicsLayer
        }
        val p = if (flushedPhotoId == currentPhotoId && promotedRoleOffset == 0) 1f else activeFrontMotion.currentDepthProgress
        val metrics = DeckDepthModel.interpolateCompletionLayer(p)
        val blurPx = with(density) { metrics.blurDp.dp.toPx() }
        renderEffect = completionBlurCache.at(
            if (metrics.blurDp > 0.5f && blurPx > 1f) blurPx else 0f
        )
    }
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .graphicsLayer {
                if (activeFrontMotion.returnStart != null || vortexBloomProgress() < 0.99f) {
                    alpha = 0f
                    return@graphicsLayer
                }
                val p = if (flushedPhotoId == currentPhotoId && promotedRoleOffset == 0) 1f else activeFrontMotion.currentDepthProgress
                val metrics = DeckDepthModel.interpolateCompletionLayer(p)
                scaleX = metrics.scale
                scaleY = metrics.scale
                translationY = with(density) { metrics.offsetYDp.dp.toPx() }
                alpha = metrics.alpha
            },
        contentAlignment = Alignment.Center
    ) {
        completionCardPreview(isTrashingLastPhoto, contentBlurModifier)
    }
}

internal fun Modifier.deckRoleLayerTransform(
    role: DeckRole,
    photo: PhotoItem,
    visualSlot: Int,
    promotedRoleOffset: Int,
    currentPhotoId: Long,
    activeFrontMotion: DeckCardMotionState,
    controller: DeckStageMotionController,
    hiddenBaseOffset: Float,
    verticalThreshold: Float,
    density: Density,
    vortexBloomProgress: () -> Float,
    flattenVortexCards: Boolean,
    latestVortexActiveProvider: () -> Boolean,
    simpleMode: Boolean = false,
    downThresholdPx: Float = 0f,
    scatter: DeckScatterPose? = null
): Modifier = graphicsLayer {
    val bloom = vortexBloomProgress().coerceIn(0f, 1f)
    when {
        visualSlot == 0 -> {
            if (role == DeckRole.FRONT && controller.flushedPhotoId == currentPhotoId && promotedRoleOffset == 0) {
                alpha = 0f
            } else {
                applyFrontMotionTransform(
                    targetMotion = activeFrontMotion,
                    controller = controller,
                    densityPx = density.density,
                    verticalThreshold = verticalThreshold,
                    vortexBloomProgress = vortexBloomProgress,
                    simpleMode = simpleMode,
                    downThresholdPx = downThresholdPx,
                    scatter = scatter
                )
            }
        }
        visualSlot < 0 -> {
            rotationX = 0f
            rotationY = 0f
            if (controller.exitingLeftPhotoId == photo.id &&
                activeFrontMotion.returnStart == null &&
                activeFrontMotion.currentOffsetX <= 0f
            ) {
                val exX = if (controller.exitingLeftSnappedRef[0]) controller.exitingLeftOffsetX.value else controller.exitingLeftFallbackXRef[0]
                scaleX = 1f
                scaleY = 1f
                translationX = exX
                translationY = 0f
                rotationZ = if (simpleMode) 0f else exX * 0.035f
                alpha = 1f
                shadowElevation = 0f
            } else if ((role == DeckRole.PREVIOUS && promotedRoleOffset == 0) ||
                (role == DeckRole.PREVIOUS_2 && promotedRoleOffset == -1)
            ) {
                val returning = activeFrontMotion.returnStart
                if (returning != null) {
                    val progress = activeFrontMotion.returnProgress.value
                    translationX = DeckReturnModel.previousX(progress, hiddenBaseOffset + returning.x, returning.vx)
                    alpha = DeckReturnModel.previousAlpha(progress, returning)
                    shadowElevation = 0f
                } else {
                    translationX = hiddenBaseOffset + activeFrontMotion.currentOffsetX
                    val isSwipingRight = activeFrontMotion.currentOffsetX > 0f
                    alpha = if (isSwipingRight) 1f else 0.001f
                    shadowElevation = 0f
                }
                shape = CardCornerShape
                clip = false
            } else if (promotedRoleOffset == 1 && role == DeckRole.FRONT && activeFrontMotion.currentOffsetX > 0f) {
                translationX = hiddenBaseOffset + activeFrontMotion.currentOffsetX
                alpha = 1f
                shadowElevation = 0f
                shape = CardCornerShape
                clip = false
            } else {
                alpha = 0f
                shadowElevation = 0f
            }
        }
        else -> {
            rotationX = 0f
            rotationY = 0f
            applyRearDepthTransform(
                visualSlot, photo.id, promotedRoleOffset, currentPhotoId, activeFrontMotion, controller, density, bloom,
                scatter = scatter,
                simpleMode = simpleMode
            )
        }
    }
    // 仅在不透明照片格式（4 边条、外投影与烘焙内图几何互不重叠）使用 ModulateAlpha，透明 PNG/WebP 保持 Auto 整层合成防叠色
    val allowModulateAlpha = !simpleMode && photo.isOpaquePaperPhoto()
    compositingStrategy = if (allowModulateAlpha && (
        (visualSlot == 3 && alpha > 0.001f && alpha < 0.999f) ||
            (visualSlot in 1..2 && (flattenVortexCards || latestVortexActiveProvider()) &&
                bloom < 1f && alpha > 0.001f && alpha < 0.999f)
        )
    ) {
        CompositingStrategy.ModulateAlpha
    } else {
        CompositingStrategy.Auto
    }
}

internal fun GraphicsLayerScope.applyRearDepthTransform(
    visualSlot: Int,
    photoId: Long,
    promotedRoleOffset: Int,
    currentPhotoId: Long,
    activeFrontMotion: DeckCardMotionState,
    controller: DeckStageMotionController,
    density: Density,
    bloom: Float,
    scatter: DeckScatterPose? = null,
    simpleMode: Boolean = false
) {
    val activeScatter = if (simpleMode) null else scatter
    val d = density.density
    when {
        visualSlot == 1 -> {
            val keepSettled = controller.flushedPhotoId == currentPhotoId && promotedRoleOffset == 0
            val metrics = nextLayerMetricsFor(activeFrontMotion, keepSettled)
            val scatterWeight = when {
                activeScatter == null || keepSettled -> 0f
                activeFrontMotion.returnStart != null ->
                    DeckReturnModel.nextLayerScatterWeight(
                        activeFrontMotion.returnProgress.value,
                        activeFrontMotion.returnStart!!.depth
                    )
                else -> DeckDepthModel.secondLayerScatterWeight(activeFrontMotion.currentDepthProgress)
            }
            val scX = (activeScatter?.offsetXDp ?: 0f) * scatterWeight
            val scY = (activeScatter?.offsetYDp ?: 0f) * scatterWeight
            val scRot = (activeScatter?.rotationZ ?: 0f) * scatterWeight
            val settleStart = if (controller.settlingReturnPhotoId == photoId) controller.settlingReturnStart else null
            if (bloom < 1f) {
                val localP = ((bloom - 0.08f) / 0.92f).coerceIn(0f, 1f)
                val eased = 1f - (1f - localP) * (1f - localP)
                val waveScale = metrics.scale * (0.86f + 0.14f * eased)
                scaleX = waveScale
                scaleY = waveScale
                translationX = scX * eased * d
                translationY = ((metrics.offsetYDp + scY) * (0.45f + 0.55f * eased)) * d
                rotationZ = scRot * eased
                alpha = (localP / 0.35f).coerceIn(0f, 1f)
            } else if (settleStart != null) {
                val t = controller.settlingReturnProgress.value.coerceIn(0f, 1f)
                val targetX = scX * d
                val targetY = (metrics.offsetYDp + scY) * d
                val blendedScale = settleStart.scale + (metrics.scale - settleStart.scale) * t
                scaleX = blendedScale
                scaleY = blendedScale
                translationX = settleStart.x + (targetX - settleStart.x) * t
                translationY = settleStart.y + (targetY - settleStart.y) * t
                rotationZ = settleStart.rotation + (scRot - settleStart.rotation) * t
                alpha = 1f
            } else {
                scaleX = metrics.scale
                scaleY = metrics.scale
                translationX = scX * d
                translationY = (metrics.offsetYDp + scY) * d
                rotationZ = scRot
                alpha = 1f
            }
        }
        visualSlot == 2 -> {
            val p = if (controller.flushedPhotoId == currentPhotoId && promotedRoleOffset == 0) 1f else activeFrontMotion.currentDepthProgress
            val metrics = DeckDepthModel.interpolateThirdLayer(p)
            val scatterWeight = if (activeScatter == null) 0f else DeckDepthModel.thirdLayerScatterWeight(p)
            val scX = (activeScatter?.offsetXDp ?: 0f) * scatterWeight
            val scY = (activeScatter?.offsetYDp ?: 0f) * scatterWeight
            val scRot = (activeScatter?.rotationZ ?: 0f) * scatterWeight
            if (bloom < 1f) {
                val localP = ((bloom - 0.16f) / 0.84f).coerceIn(0f, 1f)
                val eased = 1f - (1f - localP) * (1f - localP)
                val waveScale = metrics.scale * (0.88f + 0.12f * eased)
                scaleX = waveScale
                scaleY = waveScale
                translationX = scX * eased * d
                translationY = ((metrics.offsetYDp + scY) * (0.45f + 0.55f * eased)) * d
                rotationZ = scRot * eased
                alpha = (localP / 0.40f).coerceIn(0f, 1f)
            } else {
                scaleX = metrics.scale
                scaleY = metrics.scale
                translationX = scX * d
                translationY = (metrics.offsetYDp + scY) * d
                rotationZ = scRot
                alpha = if (activeFrontMotion.returnStart != null) DeckReturnModel.thirdAlpha(activeFrontMotion.returnProgress.value) else 1f
            }
        }
        else -> {
            if (activeFrontMotion.returnStart != null || bloom < 0.99f || visualSlot > 3) {
                alpha = 0f
            } else {
                val p = if (controller.flushedPhotoId == currentPhotoId && promotedRoleOffset == 0) 1f else activeFrontMotion.currentDepthProgress
                val metrics = DeckDepthModel.interpolateFourthLayer(p)
                val scatterWeight = if (activeScatter == null) 0f else DeckDepthModel.fourthLayerScatterWeight(p)
                scaleX = metrics.scale
                scaleY = metrics.scale
                translationX = (activeScatter?.offsetXDp ?: 0f) * scatterWeight * d
                translationY = (metrics.offsetYDp + (activeScatter?.offsetYDp ?: 0f) * scatterWeight) * d
                rotationZ = (activeScatter?.rotationZ ?: 0f) * scatterWeight
                alpha = metrics.alpha
            }
        }
    }
}

internal fun deckVisualFrontCardModifier(
    isVisualFront: Boolean,
    isFront: Boolean,
    photoId: Long,
    batchGeneration: Int,
    isVortexActive: Boolean,
    activeFrontMotion: DeckCardMotionState,
    activeFrontHasPrev: Boolean,
    horizontalThreshold: Float,
    verticalThreshold: Float,
    geometrySlot: DeckCardGeometrySlot,
    frontRestingBoundsRef: Array<DeckFrontCardBounds?>
): Modifier {
    if (!isVisualFront) return Modifier
    return Modifier
        .then(
            if (isFront) {
                Modifier.onGloballyPositioned { coords ->
                    if (!isVortexActive &&
                        activeFrontMotion.returnStart == null &&
                        activeFrontMotion.trashArcStart == null &&
                        activeFrontMotion.downPull.floatValue < 0.005f &&
                        abs(activeFrontMotion.currentOffsetX) < 0.5f &&
                        abs(activeFrontMotion.currentOffsetY) < 0.5f
                    ) {
                        val outer = coords.boundsInRoot()
                        val geom = geometrySlot.geometry
                        if (outer.width > 1f && outer.height > 1f && geom != null) {
                            val sx = outer.width / geom.outerWidthPx.toFloat().coerceAtLeast(1f)
                            val sy = outer.height / geom.outerHeightPx.toFloat().coerceAtLeast(1f)
                            val insetSide = geom.insetSidePx * sx
                            val insetTop = geom.insetTopPx * sy
                            val insetBottom = geom.insetBottomPx * sy
                            val inner = Rect(
                                left = outer.left + insetSide,
                                top = outer.top + insetTop,
                                right = (outer.right - insetSide).coerceAtLeast(outer.left + insetSide + 1f),
                                bottom = (outer.bottom - insetBottom).coerceAtLeast(outer.top + insetTop + 1f)
                            )
                            val scaledInnerRadius = geom.innerRadiusPx * minOf(sx, sy)
                            frontRestingBoundsRef[0] = DeckFrontCardBounds(
                                photoId = photoId,
                                batchGeneration = batchGeneration,
                                outerInRoot = outer,
                                innerInRoot = inner,
                                innerRadiusPx = scaledInnerRadius,
                                imageRatio = geometrySlot.imageRatio,
                                previewKey = geometrySlot.previewKey
                            )
                        }
                    }
                }
            } else Modifier
        )
        .graphicsLayer {
            val rightScale = if (activeFrontHasPrev && activeFrontMotion.returnStart == null && activeFrontMotion.trashArcStart == null) {
                DeckReturnModel.dragScale(activeFrontMotion.currentOffsetX, activeFrontMotion.currentOffsetY, horizontalThreshold)
            } else 1f
            val downPull = activeFrontMotion.downPull.floatValue
            val verticalScale = when {
                activeFrontMotion.returnStart != null || activeFrontMotion.trashArcStart != null -> 1f
                downPull > 0.005f -> DownSlingGestureModel.downDragScale(downPull)
                else -> DeckTrashArcModel.dragScale(currentDragTrashPull(activeFrontMotion, verticalThreshold))
            }
            val combined = rightScale * verticalScale
            scaleX = combined
            scaleY = combined
        }
}

internal fun computeDeckRoleTrashGlowAlpha(
    isVisualFront: Boolean,
    activeFrontMotion: DeckCardMotionState,
    densityPx: Float,
    verticalThreshold: Float
): Float {
    if (!isVisualFront) return 0f
    val trashing = activeFrontMotion.trashArcStart
    return if (trashing != null) {
        DeckTrashArcModel.frameAt(activeFrontMotion.trashArcProgress.value, trashing, densityPx).glowAlpha
    } else {
        val upPull = currentDragTrashPull(activeFrontMotion, verticalThreshold)
        val downPull = activeFrontMotion.downPull.floatValue
        val pull = maxOf(upPull, downPull)
        val upReached = !activeFrontMotion.downWasEverArmed &&
            activeFrontMotion.currentOffsetY < -verticalThreshold &&
            abs(activeFrontMotion.currentOffsetY) >= abs(activeFrontMotion.currentOffsetX) * 0.65f
        val downReached = activeFrontMotion.downArm.value == DownArm.ARMED
        DeckTrashArcModel.dragGlowAlpha(pull, upReached || downReached)
    }
}

internal fun computeDeckRoleDepthBlurDp(
    visualSlot: Int,
    photoId: Long,
    currentPhotoId: Long,
    promotedRoleOffset: Int,
    isVortexActive: Boolean,
    activeFrontMotion: DeckCardMotionState,
    controller: DeckStageMotionController,
    vortexBloomProgress: () -> Float
): Float {
    val bloom = vortexBloomProgress().coerceIn(0f, 1f)
    return when {
        visualSlot >= 3 -> {
            if (activeFrontMotion.returnStart != null || visualSlot > 3 || isVortexActive || bloom < 0.99f) 0f
            else {
                val p = if (controller.flushedPhotoId == currentPhotoId && promotedRoleOffset == 0) 1f else activeFrontMotion.currentDepthProgress
                if (p <= 0.08f) 0f else DeckDepthModel.interpolateThirdLayer(0f).blurDp
            }
        }
        visualSlot == 2 -> {
            // 漩涡吸入与旋出全程保持 16dp 模糊（bloom <= 0.16f 时外层 alpha=0 短路不绘，显形首帧即模糊，杜绝先清后糊）
            DeckDepthModel.interpolateThirdLayer(0f).blurDp
        }
        visualSlot == 1 -> {
            // 漩涡吸入与旋出全程保持景深模糊（bloom <= 0.08f 时外层 alpha=0 短路不绘，显形首帧即模糊，杜绝先清后糊）
            val keepSettled = controller.flushedPhotoId == currentPhotoId && promotedRoleOffset == 0
            val targetBlur = nextLayerMetricsFor(activeFrontMotion, keepSettled).blurDp
            val settleStart = if (controller.settlingReturnPhotoId == photoId && bloom >= 1f) controller.settlingReturnStart else null
            if (settleStart != null) {
                val t = controller.settlingReturnProgress.value.coerceIn(0f, 1f)
                settleStart.blurDp + (targetBlur - settleStart.blurDp) * t
            } else {
                targetBlur
            }
        }
        visualSlot == 0 -> if (activeFrontMotion.returnStart == null) 0f else DeckReturnModel.blurDp(activeFrontMotion.returnProgress.value)
        else -> 0f
    }
}

internal fun computeDeckRoleDepthScrimAlpha(
    visualSlot: Int,
    photoId: Long,
    currentPhotoId: Long,
    promotedRoleOffset: Int,
    activeFrontMotion: DeckCardMotionState,
    controller: DeckStageMotionController
): Float {
    return when {
        visualSlot == 2 || visualSlot == 3 -> {
            val keepSettled = controller.flushedPhotoId == currentPhotoId && promotedRoleOffset == 0
            val progress = if (keepSettled) 1f else activeFrontMotion.currentDepthProgress
            if (visualSlot == 2) DeckDepthModel.interpolateThirdLayer(progress).scrimAlpha
            else DeckDepthModel.interpolateFourthLayer(progress).scrimAlpha
        }
        visualSlot == 1 -> {
            val keepSettled = controller.flushedPhotoId == currentPhotoId && promotedRoleOffset == 0
            val targetScrim = nextLayerMetricsFor(activeFrontMotion, keepSettled).scrimAlpha
            val settleStart = if (controller.settlingReturnPhotoId == photoId) controller.settlingReturnStart else null
            if (settleStart != null) {
                val t = controller.settlingReturnProgress.value.coerceIn(0f, 1f)
                settleStart.scrimAlpha + (targetScrim - settleStart.scrimAlpha) * t
            } else {
                targetScrim
            }
        }
        visualSlot == 0 -> if (activeFrontMotion.returnStart == null) 0f else DeckReturnModel.scrimAlpha(activeFrontMotion.returnProgress.value)
        else -> 0f
    }
}

/**
 * 绘制期连续外投影强度系数（0f..1f）：
 * 与景深缩放、位移、压暗保持完全一致的槽位与交接曲线，彻底消除前卡无阴影与晋升/回看瞬间阴影跳变闪动。
 */
internal fun computeDeckRoleSoftShadowLevel(
    visualSlot: Int,
    photoId: Long,
    currentPhotoId: Long,
    promotedRoleOffset: Int,
    activeFrontMotion: DeckCardMotionState,
    controller: DeckStageMotionController
): Float {
    return when {
        visualSlot < 0 -> DeckDepthModel.FRONT_SOFT_SHADOW_LEVEL
        visualSlot == 0 -> if (activeFrontMotion.returnStart == null) {
            DeckDepthModel.FRONT_SOFT_SHADOW_LEVEL
        } else {
            DeckReturnModel.softShadowLevel(activeFrontMotion.returnProgress.value)
        }
        visualSlot == 1 -> {
            val keepSettled = controller.flushedPhotoId == currentPhotoId && promotedRoleOffset == 0
            val targetShadow = nextLayerMetricsFor(activeFrontMotion, keepSettled).softShadowLevel
            val settleStart = if (controller.settlingReturnPhotoId == photoId) controller.settlingReturnStart else null
            if (settleStart != null) {
                val t = controller.settlingReturnProgress.value.coerceIn(0f, 1f)
                settleStart.softShadowLevel + (targetShadow - settleStart.softShadowLevel) * t
            } else {
                targetShadow
            }
        }
        visualSlot == 2 || visualSlot == 3 -> {
            val keepSettled = controller.flushedPhotoId == currentPhotoId && promotedRoleOffset == 0
            val progress = if (keepSettled) 1f else activeFrontMotion.currentDepthProgress
            if (visualSlot == 2) DeckDepthModel.interpolateThirdLayer(progress).softShadowLevel
            else DeckDepthModel.interpolateFourthLayer(progress).softShadowLevel
        }
        else -> 0f
    }
}
