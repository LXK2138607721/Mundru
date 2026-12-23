package com.lumina.cleaner.ui.glass

import android.os.Build
import androidx.compose.runtime.compositionLocalOf

internal const val PREF_KEY_LOW_POWER_MODE = "low_power_mode"

enum class MotionStyle {
    NORMAL,
    SIMPLE
}

data class DeckRenderPolicy(
    val style: MotionStyle,
    val highRefresh: Boolean,
    val allowGlass: Boolean,
    val allowDepthBlur: Boolean,
    val allowAmbient: Boolean,
    val allowVortexShader: Boolean,
    val allowCurl: Boolean,
    val warmCardCount: Int
)

fun resolveDeckRenderPolicy(
    lowPower: Boolean,
    tier: DevicePerformanceTier,
    sdk: Int
): DeckRenderPolicy {
    if (lowPower) {
        return DeckRenderPolicy(
            style = MotionStyle.SIMPLE,
            highRefresh = false,
            allowGlass = false,
            allowDepthBlur = false,
            allowAmbient = false,
            allowVortexShader = false,
            allowCurl = false,
            warmCardCount = 2
        )
    }
    return DeckRenderPolicy(
        style = MotionStyle.NORMAL,
        highRefresh = true,
        allowGlass = true,
        allowDepthBlur = sdk >= Build.VERSION_CODES.S,
        allowAmbient = true,
        allowVortexShader = sdk >= Build.VERSION_CODES.TIRAMISU && tier != DevicePerformanceTier.LOW,
        allowCurl = true,
        warmCardCount = 3
    )
}

internal val LocalDeckRenderPolicy = compositionLocalOf {
    resolveDeckRenderPolicy(
        lowPower = false,
        tier = DevicePerformanceTier.LOW,
        sdk = Build.VERSION.SDK_INT
    )
}
