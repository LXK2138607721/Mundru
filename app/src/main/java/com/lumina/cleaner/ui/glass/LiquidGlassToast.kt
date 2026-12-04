package com.lumina.cleaner.ui.glass

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.PriorityHigh
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay

internal enum class LiquidToastTone {
    NEUTRAL,
    SUCCESS,
    WARNING
}

internal data class LiquidToastMessage(
    val id: Long,
    val text: String,
    val tone: LiquidToastTone = LiquidToastTone.NEUTRAL,
    val durationMs: Long = DEFAULT_DURATION_MS
) {
    companion object {
        const val DEFAULT_DURATION_MS = 2_200L
        const val LONG_DURATION_MS = 3_000L
    }
}

/**
 * 应用内液态玻璃轻提示状态控制器 (LiquidToastController)
 *
 * 彻底替代系统原生灰底 Toast.makeText：
 * 1. 新消息自动生成递增 id 并立即覆盖旧消息、重计驻留时长；
 * 2. 驻留结束或用户轻点胶囊后自动清空，AnimatedVisibility 退场完毕即卸载，静置严格保持 0 帧刷新。
 */
@Stable
internal class LiquidToastController {
    private var nextId: Long = 0L
    var current by mutableStateOf<LiquidToastMessage?>(null)
        private set

    fun show(
        text: String,
        tone: LiquidToastTone = inferTone(text),
        durationMs: Long = if (text.length > 18) LiquidToastMessage.LONG_DURATION_MS else LiquidToastMessage.DEFAULT_DURATION_MS
    ) {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return
        nextId += 1L
        current = LiquidToastMessage(
            id = nextId,
            text = trimmed,
            tone = tone,
            durationMs = durationMs
        )
    }

    fun dismiss(expectedId: Long? = null) {
        val active = current ?: return
        if (expectedId == null || active.id == expectedId) {
            current = null
        }
    }

    companion object {
        fun inferTone(message: String): LiquidToastTone = when {
            message.contains("已从设备删除") || message.contains("已清理") -> LiquidToastTone.SUCCESS
            message.contains("无法") || message.contains("未完成") || message.contains("未开放") ||
                message.contains("重试") || message.contains("权限") || message.contains("未纳入") -> LiquidToastTone.WARNING
            else -> LiquidToastTone.NEUTRAL
        }
    }
}

private val ToastEnterEasing = CubicBezierEasing(0.20f, 0.96f, 0.30f, 1f)
private val ToastExitEasing = CubicBezierEasing(0.40f, 0f, 1f, 1f)
private val ToastDangerColor = Color(0xFFEA4335)

/**
 * 悬浮液态玻璃灵动提示胶囊宿主 (LiquidGlassToastHost)
 *
 * 采用与全站统一的瑞士黑白曜石 / 磨砂宣瓷五段斜角亮边工艺，支持点击轻触提前收起。
 */
@Composable
internal fun LiquidGlassToastHost(
    controller: LiquidToastController,
    isDark: Boolean,
    modifier: Modifier = Modifier
) {
    val activeMessage = controller.current
    var renderedMessage by remember { mutableStateOf<LiquidToastMessage?>(null) }
    if (activeMessage != null) {
        SideEffect { renderedMessage = activeMessage }
    }

    LaunchedEffect(activeMessage?.id) {
        val msg = activeMessage ?: return@LaunchedEffect
        delay(msg.durationMs)
        controller.dismiss(expectedId = msg.id)
    }

    Box(
        modifier = modifier,
        contentAlignment = Alignment.TopCenter
    ) {
        AnimatedVisibility(
            visible = activeMessage != null,
            enter = fadeIn(tween(180, easing = ToastEnterEasing)) +
                slideInVertically(tween(220, easing = ToastEnterEasing)) { -it / 2 } +
                scaleIn(tween(220, easing = ToastEnterEasing), initialScale = 0.94f),
            exit = fadeOut(tween(160, easing = ToastExitEasing)) +
                slideOutVertically(tween(170, easing = ToastExitEasing)) { -it / 3 } +
                scaleOut(tween(170, easing = ToastExitEasing), targetScale = 0.96f)
        ) {
            val msg = renderedMessage ?: return@AnimatedVisibility
            LiquidGlassToastPill(
                message = msg,
                isDark = isDark,
                onDismiss = { controller.dismiss(msg.id) }
            )
        }
    }
}

@Composable
private fun LiquidGlassToastPill(
    message: LiquidToastMessage,
    isDark: Boolean,
    onDismiss: () -> Unit
) {
    val textColor = if (isDark) Color(0xFFF6F6F8) else Color(0xFF141518)
    val badgeBgColor = when (message.tone) {
        LiquidToastTone.WARNING -> ToastDangerColor.copy(alpha = if (isDark) 0.24f else 0.14f)
        LiquidToastTone.SUCCESS -> if (isDark) Color.White.copy(alpha = 0.16f) else Color.Black.copy(alpha = 0.09f)
        LiquidToastTone.NEUTRAL -> if (isDark) Color.White.copy(alpha = 0.12f) else Color.Black.copy(alpha = 0.07f)
    }
    val badgeIconTint = when (message.tone) {
        LiquidToastTone.WARNING -> ToastDangerColor
        LiquidToastTone.SUCCESS, LiquidToastTone.NEUTRAL -> textColor
    }
    val icon = when (message.tone) {
        LiquidToastTone.SUCCESS -> Icons.Rounded.Check
        LiquidToastTone.WARNING -> Icons.Rounded.PriorityHigh
        LiquidToastTone.NEUTRAL -> Icons.Rounded.Info
    }

    val rimColors = remember(isDark) {
        if (isDark) {
            listOf(
                Color.White.copy(alpha = 0.44f),
                Color.White.copy(alpha = 0.18f),
                Color.White.copy(alpha = 0.08f),
                Color.White.copy(alpha = 0.14f),
                Color.White.copy(alpha = 0.28f)
            )
        } else {
            listOf(
                Color.White.copy(alpha = 0.98f),
                Color.White.copy(alpha = 0.68f),
                Color.Black.copy(alpha = 0.08f),
                Color.Black.copy(alpha = 0.05f),
                Color.White.copy(alpha = 0.88f)
            )
        }
    }

    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .padding(horizontal = 24.dp)
            .widthIn(max = 340.dp)
            .shadow(
                elevation = if (isDark) 14.dp else 10.dp,
                shape = CircleShape,
                clip = false,
                ambientColor = Color.Black.copy(alpha = if (isDark) 0.36f else 0.08f),
                spotColor = Color.Black.copy(alpha = if (isDark) 0.44f else 0.14f)
            )
            .clip(CircleShape)
            .drawWithCache {
                val w = size.width.coerceAtLeast(1f)
                val h = size.height.coerceAtLeast(1f)
                val r = h * 0.5f
                val corner = CornerRadius(r, r)

                val bodyBrush = Brush.linearGradient(
                    colors = if (isDark) {
                        listOf(Color(0xEB23252E), Color(0xE8161820), Color(0xEE111218))
                    } else {
                        listOf(Color(0xF6FFFFFF), Color(0xF0F7F7F5), Color(0xECEDEDEA))
                    },
                    start = Offset.Zero,
                    end = Offset(w, h)
                )
                val sheenBrush = Brush.radialGradient(
                    colors = listOf(
                        Color.White.copy(alpha = if (isDark) 0.11f else 0.60f),
                        Color.Transparent
                    ),
                    center = Offset(w * 0.22f, 0f),
                    radius = w * 0.72f
                )
                val rimBrush = Brush.linearGradient(
                    colors = rimColors,
                    start = Offset.Zero,
                    end = Offset(w, h)
                )
                val stroke = Stroke(width = 0.9.dp.toPx())

                onDrawWithContent {
                    drawRoundRect(brush = bodyBrush, cornerRadius = corner)
                    drawRoundRect(brush = sheenBrush, cornerRadius = corner)
                    drawContent()
                    drawRoundRect(brush = rimBrush, cornerRadius = corner, style = stroke)
                }
            }
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onDismiss
            )
            .padding(start = 10.dp, end = 16.dp, top = 9.dp, bottom = 9.dp)
    ) {
        Box(
            modifier = Modifier
                .size(22.dp)
                .clip(CircleShape)
                .drawWithCache {
                    onDrawBehind {
                        drawCircle(color = badgeBgColor)
                    }
                },
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = badgeIconTint,
                modifier = Modifier.size(13.dp)
            )
        }
        Spacer(modifier = Modifier.width(9.dp))
        Text(
            text = message.text,
            fontSize = 13.sp,
            fontWeight = FontWeight.Medium,
            lineHeight = 18.sp,
            color = textColor,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
        )
    }
}
