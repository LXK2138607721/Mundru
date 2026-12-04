package com.lumina.cleaner.ui.onboarding

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.VerifiedUser
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lumina.cleaner.R
import com.lumina.cleaner.core.util.HapticFeedback
import com.lumina.cleaner.ui.glass.MundruBottomSheet
import com.lumina.cleaner.ui.settings.SettingsGlassButton
import com.lumina.cleaner.ui.settings.SettingsIconBadge

/**
 * 后台防窥隐私遮罩层（白天纯白 / 黑夜纯黑，与系统多任务背景色统一）。
 */
@Composable
internal fun PrivacyProtectionCurtain(
    isDark: Boolean,
    modifier: Modifier = Modifier
) {
    val curtainBg = if (isDark) Color(0xFF0C0D10) else Color.White
    val curtainFg = if (isDark) Color(0xFFF4F4F6) else Color(0xFF141518)
    val curtainSub = if (isDark) Color(0xFF8E909A) else Color(0xFF6B6D75)
    Surface(
        modifier = modifier.fillMaxSize(),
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

/**
 * 首次启动一次性「媒体管理」权限引导浮层（仅弹出一次，往后重开或升级均不再打扰）。
 */
@Composable
internal fun ManageMediaPermissionSheet(
    isDark: Boolean,
    onDismiss: () -> Unit,
    onGrant: () -> Unit
) {
    val context = LocalContext.current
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
                textAlign = TextAlign.Center
            )
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = "在系统设置中授予 Mundru「媒体管理」后，彻底删除照片不再弹出系统白色确认框；仅需开启一次，后续重开或升级应用均无需再次授权。",
                fontSize = 13.sp,
                lineHeight = 19.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center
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
                        HapticFeedback.tick(context)
                        dismissSmoothly(null)
                    },
                    modifier = Modifier.weight(1f)
                )
                SettingsGlassButton(
                    text = "前往开启",
                    isPrimary = true,
                    isDark = isDark,
                    onClick = {
                        HapticFeedback.click(context)
                        dismissSmoothly { onGrant() }
                    },
                    modifier = Modifier.weight(1f)
                )
            }
            Spacer(modifier = Modifier.height(14.dp))
        }
    }
}

/**
 * 本地相册权限引导占位屏。
 */
@Composable
internal fun PermissionScreen(
    isDark: Boolean,
    onRequest: () -> Unit
) {
    val context = LocalContext.current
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
                textAlign = TextAlign.Center
            )
            Spacer(modifier = Modifier.height(28.dp))
            SettingsGlassButton(
                text = "授予相册权限",
                isPrimary = true,
                isDark = isDark,
                height = 52.dp,
                cornerRadius = 18.dp,
                onClick = {
                    HapticFeedback.click(context)
                    onRequest()
                },
                modifier = Modifier.fillMaxWidth()
            )
        }
    }
}
