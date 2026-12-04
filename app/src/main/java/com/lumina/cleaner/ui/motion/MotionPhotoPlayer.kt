package com.lumina.cleaner.ui.motion

import android.content.Context
import android.graphics.Matrix
import android.graphics.SurfaceTexture
import android.media.MediaDataSource
import android.media.MediaPlayer
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.view.Surface
import android.view.TextureView
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.key
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.IOException
import java.nio.ByteBuffer
import kotlin.math.min

/**
 * 实况照片画面缩放适配模式
 */
enum class MotionScaleType {
    /**
     * 等比居中容纳 (留黑边)，与 ContentScale.Fit 保持完全一致，绝不拉伸变形
     */
    FIT,

    /**
     * 撑满容器并居中裁切，与 ContentScale.Crop 保持完全一致
     */
    CROP
}

/**
 * Mundru 原生极轻量实况照片（Motion Photo / Live Photo）播放器
 * 品牌释义：Mundru 源自格陵兰语（Greenlandic），意为「擦掉 / 擦除」。
 * 核心引擎：100% 原生轻量实况照片播放器，动态矩阵等比渲染与单次播映。
 *
 * 100% 原生 Android SDK（MediaDataSource + MediaPlayer + TextureView），零第三方依赖，零 APK 体积增加。
 * 特性：
 * 1. 动态矩阵适配：基于真实视频宽高比执行 Matrix 缩放居中，绝不拉伸变形铺满全屏；
 * 2. 状态隔离：未激活播放时完全透明，无缝呈现底层高保真原图，播放时平滑淡入；
 * 3. 单次播放支持：isLooping 设为 false，播放完毕自动回调并复位。
 */
@Composable
fun MotionPhotoPlayer(
    imageUri: Uri,
    videoOffset: Long,
    videoLength: Long,
    modifier: Modifier = Modifier,
    isPlaying: Boolean = false,
    playAudio: Boolean = true,
    scaleType: MotionScaleType = MotionScaleType.FIT,
    photoWidth: Int = 0,
    photoHeight: Int = 0,
    onPlaybackComplete: () -> Unit = {}
) {
    // Stacked cards and an unopened LIVE photo must not allocate decoders or read media files.
    key(imageUri, videoOffset, videoLength) {
        var activated by remember { mutableStateOf(false) }
        LaunchedEffect(isPlaying) {
            if (isPlaying) {
                activated = true
            } else if (activated) {
                delay(150L)
                activated = false
            }
        }
        if (isPlaying || activated) {
            ActiveMotionPhotoPlayer(imageUri, videoOffset, videoLength, modifier, isPlaying,
                playAudio, scaleType, photoWidth, photoHeight, onPlaybackComplete)
        }
    }
}

@Composable
private fun ActiveMotionPhotoPlayer(
    imageUri: Uri,
    videoOffset: Long,
    videoLength: Long,
    modifier: Modifier,
    isPlaying: Boolean,
    playAudio: Boolean,
    scaleType: MotionScaleType,
    photoWidth: Int,
    photoHeight: Int,
    onPlaybackComplete: () -> Unit
) {
    val context = LocalContext.current.applicationContext
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val currentOnComplete by rememberUpdatedState(onPlaybackComplete)
    var surface by remember { mutableStateOf<Surface?>(null) }
    var textureViewRef by remember { mutableStateOf<TextureView?>(null) }
    var mediaPlayer by remember { mutableStateOf<MediaPlayer?>(null) }
    var dataSource by remember { mutableStateOf<MotionPhotoDataSource?>(null) }
    var isPrepared by remember { mutableStateOf(false) }
    var playbackFinished by remember { mutableStateOf(false) }

    fun detachSurface() {
        val player = mediaPlayer
        if (isPrepared) runCatching { player?.pause() }
        runCatching { player?.setSurface(null) }
        runCatching { surface?.release() }
        surface = null
    }

    fun releasePlayer() {
        isPrepared = false
        runCatching { mediaPlayer?.release() }
        mediaPlayer = null
        dataSource?.close()
        dataSource = null
    }

    var actualVideoWidth by remember { mutableIntStateOf(if (photoWidth > 0) photoWidth else 0) }
    var actualVideoHeight by remember { mutableIntStateOf(if (photoHeight > 0) photoHeight else 0) }

    // 矩阵变换：按视频原始比例居中缩放，杜绝拉伸铺满全屏
    fun updateTextureTransform(tv: TextureView, vWidth: Int, vHeight: Int) {
        val viewWidth = tv.width
        val viewHeight = tv.height
        if (viewWidth <= 0 || viewHeight <= 0 || vWidth <= 0 || vHeight <= 0) return

        val viewRatio = viewWidth.toFloat() / viewHeight.toFloat()
        val videoRatio = vWidth.toFloat() / vHeight.toFloat()

        val sx: Float
        val sy: Float

        if (scaleType == MotionScaleType.FIT) {
            // FIT: 完整包含在视图内，居中，等比缩放
            if (viewRatio > videoRatio) {
                sx = (viewHeight * videoRatio) / viewWidth
                sy = 1.0f
            } else {
                sx = 1.0f
                sy = (viewWidth / videoRatio) / viewHeight
            }
        } else {
            // CROP: 撑满视图并居中裁剪超出部分
            if (viewRatio > videoRatio) {
                sx = 1.0f
                sy = (viewWidth / videoRatio) / viewHeight
            } else {
                sx = (viewHeight * videoRatio) / viewWidth
                sy = 1.0f
            }
        }

        val matrix = Matrix()
        matrix.setScale(sx, sy, viewWidth / 2f, viewHeight / 2f)
        tv.setTransform(matrix)
    }

    LaunchedEffect(surface, imageUri, videoOffset, videoLength) {
        val targetSurface = surface ?: return@LaunchedEffect
        if (videoOffset <= 0 || videoLength <= 0) {
            currentOnComplete()
            return@LaunchedEffect
        }

        releasePlayer()
        var openedSource: MotionPhotoDataSource? = null
        var openedPlayer: MediaPlayer? = null
        try {
            withContext(Dispatchers.IO) {
                val source = MotionPhotoDataSource(context, imageUri, videoOffset, videoLength)
                openedSource = source
                if (source.isValid) {
                    val player = MediaPlayer()
                    openedPlayer = player
                    player.setDataSource(source)
                }
            }
            if (surface !== targetSurface) return@LaunchedEffect
            val player = openedPlayer
            if (player == null || openedSource == null) {
                currentOnComplete()
                return@LaunchedEffect
            }
            mediaPlayer = player
            dataSource = openedSource
            openedPlayer = null
            openedSource = null

            player.setSurface(targetSurface)
            player.isLooping = false
            val volume = if (playAudio) 1.0f else 0f
            player.setVolume(volume, volume)
            player.setOnVideoSizeChangedListener { source, width, height ->
                if (mediaPlayer === source && width > 0 && height > 0) {
                    actualVideoWidth = width
                    actualVideoHeight = height
                    textureViewRef?.let { updateTextureTransform(it, width, height) }
                }
            }
            player.setOnCompletionListener { source ->
                if (mediaPlayer === source) {
                    playbackFinished = true
                    currentOnComplete()
                }
            }
            player.setOnPreparedListener { source ->
                if (mediaPlayer === source) {
                    isPrepared = true
                    actualVideoWidth = source.videoWidth.takeIf { it > 0 } ?: actualVideoWidth
                    actualVideoHeight = source.videoHeight.takeIf { it > 0 } ?: actualVideoHeight
                    textureViewRef?.let { updateTextureTransform(it, actualVideoWidth, actualVideoHeight) }
                }
            }
            player.setOnErrorListener { source, _, _ ->
                if (mediaPlayer === source) {
                    playbackFinished = true
                    isPrepared = false
                    currentOnComplete()
                }
                true
            }
            player.prepareAsync()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            releasePlayer()
            currentOnComplete()
        } finally {
            runCatching { openedPlayer?.release() }
            openedSource?.close()
        }
    }

    LaunchedEffect(isPlaying, isPrepared, surface) {
        if (!isPlaying) playbackFinished = false
        val player = mediaPlayer ?: return@LaunchedEffect
        if (!isPrepared || surface == null) return@LaunchedEffect
        try {
            if (isPlaying) {
                if (!lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
                    currentOnComplete()
                    return@LaunchedEffect
                }
                player.seekTo(0)
                player.start()
            } else if (player.isPlaying) {
                player.pause()
            }
        } catch (_: Exception) {
            playbackFinished = true
            currentOnComplete()
        }
    }

    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE) {
                if (isPrepared) runCatching { mediaPlayer?.pause() }
                playbackFinished = true
                currentOnComplete()
            }
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }

    DisposableEffect(Unit) {
        onDispose {
            textureViewRef?.surfaceTextureListener = null
            detachSurface()
            releasePlayer()
            textureViewRef = null
        }
    }

    // 播放激活时平滑淡入，未播放时完全透明以展现高保真原图
    val playerAlpha by animateFloatAsState(
        targetValue = if (isPlaying && isPrepared && !playbackFinished) 1f else 0f,
        animationSpec = tween(durationMillis = 150),
        label = "motion_player_alpha"
    )

    Box(modifier = modifier) {
        AndroidView(
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer { alpha = playerAlpha },
            factory = { ctx ->
                TextureView(ctx).apply {
                    isOpaque = false
                    textureViewRef = this
                    surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                        override fun onSurfaceTextureAvailable(st: SurfaceTexture, w: Int, h: Int) {
                            surface = Surface(st)
                            val vw = if (actualVideoWidth > 0) actualVideoWidth else photoWidth
                            val vh = if (actualVideoHeight > 0) actualVideoHeight else photoHeight
                            if (vw > 0 && vh > 0) {
                                updateTextureTransform(this@apply, vw, vh)
                            }
                        }

                        override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, w: Int, h: Int) {
                            val vw = if (actualVideoWidth > 0) actualVideoWidth else photoWidth
                            val vh = if (actualVideoHeight > 0) actualVideoHeight else photoHeight
                            if (vw > 0 && vh > 0) {
                                updateTextureTransform(this@apply, vw, vh)
                            }
                        }

                        override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean {
                            detachSurface()
                            releasePlayer()
                            currentOnComplete()
                            return true
                        }

                        override fun onSurfaceTextureUpdated(st: SurfaceTexture) = Unit
                    }
                }
            }
        )
    }
}

private class MotionPhotoDataSource(
    context: Context,
    uri: Uri,
    private val videoStart: Long,
    private val videoLength: Long
) : MediaDataSource() {
    private val parcelFd = try {
        context.contentResolver.openFileDescriptor(uri, "r")
    } catch (_: Exception) { null }

    private val stream = parcelFd?.let { ParcelFileDescriptor.AutoCloseInputStream(it) }
    private val channel = stream?.channel
    val isValid: Boolean = channel != null

    override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int {
        if (position < 0 || position >= videoLength || position > Long.MAX_VALUE - videoStart) return -1
        val available = min(size.toLong(), videoLength - position).toInt()
        val byteBuffer = ByteBuffer.wrap(buffer, offset, available)
        val actualPos = videoStart + position
        return try {
            channel?.read(byteBuffer, actualPos) ?: -1
        } catch (_: IOException) {
            -1
        }
    }

    override fun getSize(): Long = videoLength

    override fun close() {
        runCatching { stream?.close() }
        runCatching { parcelFd?.close() }
    }
}
