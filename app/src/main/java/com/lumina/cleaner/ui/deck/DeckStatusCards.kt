package com.lumina.cleaner.ui.deck

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.History
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lumina.cleaner.core.util.formatFileSize
import com.lumina.cleaner.ui.settings.SettingsGlassButton
import com.lumina.cleaner.ui.settings.SettingsGlassCard

/**
 * 批次完成液态玻璃暗房结算卡片 (DeckBatchCompleteCard)
 *
 * 彻底替代旧版 Material 礼花筒卡片与直角原生 Button：
 * - 复用五段斜角液态玻璃大卡 + 52dp 微光徽章底座；
 * - 等宽数字 (tnum) 呈现本批保留、回收站待清与预计释放空间；
 * - 底部采用物理弹簧微压玻璃按钮。
 */
@Composable
internal fun DeckBatchCompleteCard(
    reviewedBatchCount: Int,
    trashedInBatchCount: Int,
    totalTrashCount: Int,
    totalTrashBytes: Long,
    isDark: Boolean,
    onStartNextBatch: () -> Unit,
    onEmptyTrash: () -> Unit,
    modifier: Modifier = Modifier,
    horizontalPadding: androidx.compose.ui.unit.Dp = 24.dp,
    contentModifier: Modifier = Modifier
) {
    val keptInBatch = (reviewedBatchCount - trashedInBatchCount).coerceAtLeast(0)
    val trashAccent = MaterialTheme.colorScheme.error
    val neutralInk = MaterialTheme.colorScheme.onSurface
    val dividerColor = if (isDark) Color.White.copy(alpha = 0.08f) else Color.Black.copy(alpha = 0.07f)

    SettingsGlassCard(
        isDark = isDark,
        cornerRadius = 26.dp,
        contentModifier = contentModifier,
        modifier = modifier.padding(horizontal = horizontalPadding)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 24.dp, vertical = 26.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            DeckStatusHeroBadge(
                icon = Icons.Rounded.AutoAwesome,
                tint = neutralInk,
                isDark = isDark
            )

            Spacer(modifier = Modifier.height(16.dp))

            Text(
                text = "这一批已整理完毕",
                fontSize = 19.sp,
                fontWeight = FontWeight.SemiBold,
                letterSpacing = (-0.2).sp,
                color = neutralInk
            )

            Spacer(modifier = Modifier.height(6.dp))

            Text(
                text = if (totalTrashCount > 0) {
                    "回收站暂存 $totalTrashCount 张，可释放 ${formatFileSize(totalTrashBytes)}"
                } else {
                    "本批照片均已妥善保留，相册更清爽了"
                },
                fontSize = 13.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center
            )

            Spacer(modifier = Modifier.height(20.dp))

            // 瑞士等宽数字概览条
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .drawWithCache {
                        val r = 16.dp.toPx()
                        val corner = CornerRadius(r, r)
                        val bg = if (isDark) Color.White.copy(alpha = 0.045f) else Color.Black.copy(alpha = 0.032f)
                        val border = if (isDark) Color.White.copy(alpha = 0.08f) else Color.Black.copy(alpha = 0.055f)
                        val stroke = Stroke(width = 0.7.dp.toPx())
                        onDrawBehind {
                            drawRoundRect(color = bg, cornerRadius = corner)
                            drawRoundRect(color = border, cornerRadius = corner, style = stroke)
                        }
                    }
                    .padding(vertical = 13.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                BatchStatCell(
                    value = "$reviewedBatchCount",
                    label = "本批整理",
                    valueColor = neutralInk,
                    modifier = Modifier.weight(1f)
                )
                Box(modifier = Modifier.width(0.6.dp).height(26.dp).background(dividerColor))
                BatchStatCell(
                    value = "$keptInBatch",
                    label = "已保留",
                    valueColor = neutralInk,
                    modifier = Modifier.weight(1f)
                )
                Box(modifier = Modifier.width(0.6.dp).height(26.dp).background(dividerColor))
                BatchStatCell(
                    value = "$totalTrashCount",
                    label = "待清理",
                    valueColor = if (totalTrashCount > 0) trashAccent else neutralInk,
                    modifier = Modifier.weight(1f)
                )
            }

            Spacer(modifier = Modifier.height(22.dp))

            if (totalTrashCount > 0) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    SettingsGlassButton(
                        text = "清空回收站",
                        isPrimary = false,
                        isDanger = true,
                        isDark = isDark,
                        onClick = onEmptyTrash,
                        modifier = Modifier.weight(1f)
                    )
                    SettingsGlassButton(
                        text = "开启新批次",
                        isPrimary = true,
                        isDark = isDark,
                        onClick = onStartNextBatch,
                        modifier = Modifier.weight(1f)
                    )
                }
            } else {
                SettingsGlassButton(
                    text = "开启新批次",
                    isPrimary = true,
                    isDark = isDark,
                    onClick = onStartNextBatch,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }
    }
}

/**
 * 冷却期 / 当前模式无照片 液态玻璃空状态卡片 (DeckEmptyStatusCard)
 */
@Composable
internal fun DeckEmptyStatusCard(
    isBatchInCooldown: Boolean,
    isDark: Boolean,
    onSwitchMode: () -> Unit,
    onRescan: () -> Unit,
    modifier: Modifier = Modifier,
    secondaryActionText: String? = null,
    onSecondaryAction: (() -> Unit)? = null
) {
    val neutralInk = MaterialTheme.colorScheme.onSurface

    SettingsGlassCard(
        isDark = isDark,
        cornerRadius = 26.dp,
        modifier = modifier.padding(horizontal = 24.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 24.dp, vertical = 26.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            DeckStatusHeroBadge(
                icon = if (isBatchInCooldown) Icons.Rounded.History else Icons.Rounded.Check,
                tint = neutralInk,
                isDark = isDark
            )

            Spacer(modifier = Modifier.height(16.dp))

            Text(
                text = if (isBatchInCooldown) "这批照片刚刚整理过" else "相册非常整洁",
                fontSize = 19.sp,
                fontWeight = FontWeight.SemiBold,
                letterSpacing = (-0.2).sp,
                color = neutralInk
            )

            Spacer(modifier = Modifier.height(8.dp))

            Text(
                text = if (isBatchInCooldown) {
                    "已保留的照片正处于冷却期，稍后会重新出现；你可以先切换到其他模式继续整理。"
                } else {
                    "当前模式下暂无待整理的照片。"
                },
                fontSize = 13.sp,
                lineHeight = 19.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center
            )

            Spacer(modifier = Modifier.height(22.dp))

            if (isBatchInCooldown) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    SettingsGlassButton(
                        text = "重新扫描",
                        isPrimary = false,
                        isDark = isDark,
                        onClick = onRescan,
                        modifier = Modifier.weight(1f)
                    )
                    SettingsGlassButton(
                        text = secondaryActionText ?: "切换模式",
                        isPrimary = true,
                        isDark = isDark,
                        onClick = onSecondaryAction ?: onSwitchMode,
                        modifier = Modifier.weight(1f)
                    )
                }
            } else if (secondaryActionText != null && onSecondaryAction != null) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    SettingsGlassButton(
                        text = "重新扫描",
                        isPrimary = false,
                        isDark = isDark,
                        onClick = onRescan,
                        modifier = Modifier.weight(1f)
                    )
                    SettingsGlassButton(
                        text = secondaryActionText,
                        isPrimary = true,
                        isDark = isDark,
                        onClick = onSecondaryAction,
                        modifier = Modifier.weight(1f)
                    )
                }
            } else {
                SettingsGlassButton(
                    text = "重新扫描",
                    isPrimary = true,
                    isDark = isDark,
                    onClick = onRescan,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }
    }
}

@Composable
private fun BatchStatCell(
    value: String,
    label: String,
    valueColor: Color,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(
            text = value,
            style = TextStyle(fontFeatureSettings = "tnum"),
            fontSize = 18.sp,
            fontWeight = FontWeight.Bold,
            color = valueColor
        )
        Spacer(modifier = Modifier.height(2.dp))
        Text(
            text = label,
            fontSize = 11.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun DeckStatusHeroBadge(
    icon: ImageVector,
    tint: Color,
    isDark: Boolean
) {
    val rimColors = remember(isDark) {
        if (isDark) {
            listOf(
                Color.White.copy(alpha = 0.34f),
                Color.White.copy(alpha = 0.10f),
                Color.White.copy(alpha = 0.20f)
            )
        } else {
            listOf(
                Color.White.copy(alpha = 0.98f),
                Color.Black.copy(alpha = 0.08f),
                Color.White.copy(alpha = 0.78f)
            )
        }
    }

    Box(
        modifier = Modifier
            .size(52.dp)
            .drawWithCache {
                val r = 16.dp.toPx()
                val corner = CornerRadius(r, r)
                val bodyBrush = Brush.linearGradient(
                    colors = if (isDark) {
                        listOf(Color.White.copy(alpha = 0.12f), Color.White.copy(alpha = 0.04f))
                    } else {
                        listOf(Color.White.copy(alpha = 0.92f), Color.Black.copy(alpha = 0.045f))
                    },
                    start = Offset.Zero,
                    end = Offset(size.width, size.height)
                )
                val rimBrush = Brush.linearGradient(
                    colors = rimColors,
                    start = Offset.Zero,
                    end = Offset(size.width, size.height)
                )
                val stroke = Stroke(width = 0.85.dp.toPx())
                onDrawWithContent {
                    drawRoundRect(brush = bodyBrush, cornerRadius = corner)
                    drawContent()
                    drawRoundRect(brush = rimBrush, cornerRadius = corner, style = stroke)
                }
            },
        contentAlignment = Alignment.Center
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = tint,
            modifier = Modifier.size(24.dp)
        )
    }
}
