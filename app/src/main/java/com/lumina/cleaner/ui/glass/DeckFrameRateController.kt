package com.lumina.cleaner.ui.glass

import android.os.Build
import android.view.View
import androidx.annotation.RequiresApi
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.platform.LocalView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

internal class DeckFrameRateController(
    private val scope: CoroutineScope,
    private val setHighRefreshRate: (Boolean) -> Unit
) {
    private val reasons = HashMap<Any, Int>()
    private var pendingReset: Job? = null
    private var high = false
    private var requestsEnabled = true

    @Synchronized
    fun setRequestsEnabled(enabled: Boolean) {
        if (requestsEnabled == enabled) return
        requestsEnabled = enabled
        if (!enabled) {
            pendingReset?.cancel()
            pendingReset = null
            if (high) {
                high = false
                setHighRefreshRate(false)
            }
        } else if (reasons.isNotEmpty() && !high) {
            high = true
            setHighRefreshRate(true)
        }
    }

    @Synchronized
    fun acquireHighRefreshRate(reasonToken: Any) {
        pendingReset?.cancel()
        pendingReset = null
        reasons[reasonToken] = (reasons[reasonToken] ?: 0) + 1
        if (requestsEnabled && !high) {
            high = true
            setHighRefreshRate(true)
        }
    }

    @Synchronized
    fun releaseHighRefreshRate(reasonToken: Any) {
        val count = reasons[reasonToken] ?: return
        if (count == 1) reasons.remove(reasonToken) else reasons[reasonToken] = count - 1
        if (reasons.isEmpty() && requestsEnabled && high) {
            pendingReset = scope.launch {
                delay(120)
                synchronized(this@DeckFrameRateController) {
                    ensureActive()
                    if (reasons.isEmpty() && high) {
                        high = false
                        setHighRefreshRate(false)
                    }
                }
            }
        }
    }

    fun track(job: Job) {
        acquireHighRefreshRate(job)
        job.invokeOnCompletion { releaseHighRefreshRate(job) }
    }

    @Synchronized
    fun close() {
        pendingReset?.cancel()
        pendingReset = null
        reasons.clear()
        if (high) {
            high = false
            setHighRefreshRate(false)
        }
    }
}

internal inline fun <T> DeckFrameRateController?.withHighRefreshRate(block: () -> T): T {
    if (this == null) return block()
    val token = Any()
    acquireHighRefreshRate(token)
    return try {
        block()
    } finally {
        releaseHighRefreshRate(token)
    }
}

internal val LocalDeckFrameRateController = staticCompositionLocalOf<DeckFrameRateController?> { null }

@Composable
internal fun ProvideDeckFrameRateController(content: @Composable () -> Unit) {
    val view = LocalView.current
    val scope = rememberCoroutineScope()
    val controller = remember(view, scope) {
        if (Build.VERSION.SDK_INT >= 35) {
            DeckFrameRateController(scope) { high -> setRequestedFrameRate(view, high) }
        } else null
    }
    val allowHighRefresh = LocalDeckRenderPolicy.current.highRefresh
    LaunchedEffect(controller, allowHighRefresh) {
        controller?.setRequestsEnabled(allowHighRefresh)
    }
    DisposableEffect(controller) {
        onDispose { controller?.close() }
    }
    CompositionLocalProvider(LocalDeckFrameRateController provides controller, content = content)
}

@RequiresApi(35)
private fun setRequestedFrameRate(view: View, high: Boolean) {
    view.setRequestedFrameRate(if (high) 120f else View.REQUESTED_FRAME_RATE_CATEGORY_DEFAULT)
}
