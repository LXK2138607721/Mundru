package com.lumina.cleaner.ui.deck

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableFloatState
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.layout.widthIn
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import com.lumina.cleaner.core.model.QuarterBucket
import com.lumina.cleaner.core.model.SamplingMode
import com.lumina.cleaner.core.util.HapticFeedback
import com.lumina.cleaner.ui.glass.LiquidBackdropState
import com.lumina.cleaner.ui.glass.LiquidGlassSurface
import com.lumina.cleaner.ui.glass.LiquidTrashPill
import com.lumina.cleaner.ui.theme.stableStatusBarsPadding
import kotlinx.coroutines.launch

/**
 * 主舞台顶部悬浮居中微型进度胶囊与专清筛选标签（末卡滑完切结算卡时柔顺淡隐）。
 */
@Composable
internal fun DeckProgressAndFilterPills(
    isLoading: Boolean,
    selectedAlbumBucket: String?,
    selectedQuarterBucket: QuarterBucket?,
    sessionState: DeckSessionState,
    backdropState: LiquidBackdropState,
    isDarkTheme: Boolean,
    mainGlassCacheKey: Any,
    mainLiveBackdropUpdates: () -> Boolean,
    modifier: Modifier = Modifier
) {
    AnimatedVisibility(
        visible = !isLoading && (selectedAlbumBucket != null || selectedQuarterBucket != null || (sessionState.initialBatchCount > 0 && !sessionState.isBatchComplete)),
        enter = fadeIn(animationSpec = tween(180)),
        exit = fadeOut(animationSpec = tween(160)),
        modifier = modifier
            .fillMaxWidth(1f)
            .stableStatusBarsPadding()
            .padding(top = 60.dp, start = 20.dp, end = 20.dp)
    ) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth()
        ) {
            if (selectedAlbumBucket != null || selectedQuarterBucket != null) {
                val quarterLabel = selectedQuarterBucket?.compactLabel
                val quarterDesc = selectedQuarterBucket?.let { "季度筛选，${it.displayName}" }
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
                    useSharedBlurredStrip = true,
                    pressBounce = false
                ) {
                    Text(
                        text = selectedAlbumBucket?.let { "图集: $it" }
                            ?: quarterLabel.orEmpty(),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier
                            .widthIn(max = 180.dp)
                            .then(
                                if (quarterDesc != null && selectedAlbumBucket == null) {
                                    Modifier.semantics { contentDescription = quarterDesc }
                                } else Modifier
                            )
                            .padding(horizontal = 10.dp, vertical = 4.dp)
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
                    useSharedBlurredStrip = true,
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
}

/**
 * 顶部悬浮真·液态玻璃操作栏：设置圆钮 + 模式切换胶囊 + 自旋刷新圆钮 + 物理联动回收站胶囊。
 * 严格将 [trashPullState] / [trashThresholdState] 与 [mainLiveBackdropUpdates] 原样引用透传给底层，绝不在组合期读取。
 */
@Composable
internal fun DeckTopActionRow(
    currentMode: SamplingMode,
    showModeSelector: Boolean,
    trashCount: Int,
    backdropState: LiquidBackdropState,
    isDarkTheme: Boolean,
    mainGlassCacheKey: Any,
    mainLiveBackdropUpdates: () -> Boolean,
    trashPullState: MutableFloatState,
    trashThresholdState: MutableState<Boolean>,
    trashImpactTrigger: Int,
    onTrashAnchorPositioned: (TrashTargetAnchor) -> Unit,
    onOpenSettings: () -> Unit,
    onToggleModeSelector: () -> Unit,
    onManualRefreshTap: () -> Unit,
    onOpenRecycleBin: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()
    val refreshIconRotation = remember { Animatable(0f) }

    Row(
        modifier = modifier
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
            useSharedBlurredStrip = true,
            onClick = {
                HapticFeedback.click(context)
                onOpenSettings()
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
                HapticFeedback.click(context)
                onToggleModeSelector()
            },
            backdrop = backdropState,
            isDark = isDarkTheme,
            isExpanded = showModeSelector,
            staticBackdropCache = true,
            backdropCacheKey = mainGlassCacheKey,
            liveBackdropUpdates = mainLiveBackdropUpdates,
            useSharedBlurredStrip = true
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
                useSharedBlurredStrip = true,
                onClick = {
                    coroutineScope.launch {
                        refreshIconRotation.animateTo(
                            targetValue = refreshIconRotation.value + 360f,
                            animationSpec = spring(
                                dampingRatio = 0.84f,
                                stiffness = 320f
                            )
                        )
                    }
                    onManualRefreshTap()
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
                trashCount = trashCount,
                backdrop = backdropState,
                isDark = isDarkTheme,
                trashPullState = trashPullState,
                trashThresholdState = trashThresholdState,
                impactTrigger = trashImpactTrigger,
                onAnchorPositioned = onTrashAnchorPositioned,
                staticBackdropCache = true,
                backdropCacheKey = mainGlassCacheKey,
                liveBackdropUpdates = mainLiveBackdropUpdates,
                useSharedBlurredStrip = true,
                onClick = {
                    HapticFeedback.click(context)
                    onOpenRecycleBin()
                }
            )
        }
    }
}
