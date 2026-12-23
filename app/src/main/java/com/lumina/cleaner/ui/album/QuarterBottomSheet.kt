package com.lumina.cleaner.ui.album

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CalendarMonth
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lumina.cleaner.core.model.QuarterBucket
import com.lumina.cleaner.core.util.HapticFeedback
import com.lumina.cleaner.ui.glass.MundruBottomSheet

private val QuarterRowShape = RoundedCornerShape(16.dp)
private val QuarterIconShape = RoundedCornerShape(11.dp)

/**
 * Mundru 季度专清选择抽屉 (QuarterBottomSheet)
 * - 基于零窗口 IPC 的 120fps 页内 MundruBottomSheet；
 * - 选中季度先平滑收拢抽屉，再无缝衔接主舞台漩涡换批。
 */
@Composable
fun QuarterBottomSheet(
    quarters: List<QuarterBucket>,
    selectedQuarter: QuarterBucket? = null,
    onSelectQuarter: (QuarterBucket) -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val isDark = MaterialTheme.colorScheme.background.luminance() < 0.5f
    val onSurface = MaterialTheme.colorScheme.onSurface

    val rowBaseBg = if (isDark) Color.White.copy(alpha = 0.055f) else Color.Black.copy(alpha = 0.032f)
    val rowSelectedBg = if (isDark) Color.White.copy(alpha = 0.12f) else Color.Black.copy(alpha = 0.075f)
    val rowBorderBrush = remember(isDark) {
        Brush.linearGradient(
            colors = if (isDark) {
                listOf(Color.White.copy(alpha = 0.14f), Color.White.copy(alpha = 0.04f))
            } else {
                listOf(Color.White.copy(alpha = 0.90f), Color.Black.copy(alpha = 0.06f))
            }
        )
    }
    val selectedRowBorderBrush = remember(isDark, onSurface) {
        Brush.linearGradient(
            listOf(
                onSurface.copy(alpha = if (isDark) 0.34f else 0.22f),
                onSurface.copy(alpha = if (isDark) 0.14f else 0.10f)
            )
        )
    }

    MundruBottomSheet(onDismiss = onDismiss) { dismissSmoothly ->
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 20.dp)
                .padding(bottom = 18.dp)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 4.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "选择季度",
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = "${quarters.size} 个季度",
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            Spacer(modifier = Modifier.height(14.dp))

            if (quarters.isEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(160.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = "暂无可选季度",
                        fontSize = 14.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            } else {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 400.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    contentPadding = PaddingValues(bottom = 4.dp)
                ) {
                    items(quarters, key = { it.year * 10 + it.quarter }) { quarterBucket ->
                        val isSelected = selectedQuarter != null &&
                            selectedQuarter.year == quarterBucket.year &&
                            selectedQuarter.quarter == quarterBucket.quarter
                        val rowDescription = buildString {
                            append(quarterBucket.displayName)
                            append("，共 ")
                            append(quarterBucket.count)
                            append(" 张照片")
                            if (isSelected) append("，当前已选择")
                        }

                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(QuarterRowShape)
                                .background(if (isSelected) rowSelectedBg else rowBaseBg)
                                .border(
                                    width = if (isSelected) 0.85.dp else 0.6.dp,
                                    brush = if (isSelected) selectedRowBorderBrush else rowBorderBrush,
                                    shape = QuarterRowShape
                                )
                                .semantics(mergeDescendants = true) {
                                    contentDescription = rowDescription
                                }
                                .clickable {
                                    HapticFeedback.click(context)
                                    dismissSmoothly { onSelectQuarter(quarterBucket) }
                                }
                                .padding(horizontal = 13.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Surface(
                                shape = QuarterIconShape,
                                color = if (isDark) Color.White.copy(alpha = 0.08f) else Color.Black.copy(alpha = 0.05f),
                                modifier = Modifier.size(40.dp)
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Icon(
                                        Icons.Rounded.CalendarMonth,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.onSurface,
                                        modifier = Modifier.size(20.dp)
                                    )
                                }
                            }

                            Spacer(modifier = Modifier.width(13.dp))

                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = quarterBucket.displayName,
                                    fontSize = 15.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                                Spacer(modifier = Modifier.height(1.dp))
                                Text(
                                    text = "${quarterBucket.count} 张照片",
                                    fontSize = 12.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }

                            if (isSelected) {
                                Spacer(modifier = Modifier.width(8.dp))
                                Icon(
                                    imageVector = Icons.Rounded.Check,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onSurface,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
