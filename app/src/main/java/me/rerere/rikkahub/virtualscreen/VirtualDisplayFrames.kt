package me.rerere.rikkahub.virtualscreen

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Rect
import android.media.ImageReader
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.nio.Buffer
import java.nio.ByteBuffer

/**
 * Receives frames from the ImageReader surface bound to the virtual display.
 *
 * Adapted from niki914/zafiro (MIT) app/screen/VirtualDisplayFrames.kt. We only need a
 * viewable preview bitmap and the same bitmap buffer can be JPEG-compressed by the
 * virtual-screen screenshot tool; all frame handling stays in the app process.
 */
class VirtualDisplayFrames private constructor(
    val width: Int,
    val height: Int,
    private val reader: ImageReader,
    private val thread: HandlerThread,
    private val handler: Handler,
) {
    var displayId: Int = -1
        internal set

    @Volatile
    private var highQuality: Boolean = false

    @Volatile
    private var paused: Boolean = false

    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val previews = MutableStateFlow<Bitmap?>(null)
    val frames: StateFlow<Bitmap?> = previews.asStateFlow()

    private var fullFrame: Bitmap? = null
    private var lastProcessedAt = 0L
    private var pending = false

    @Volatile
    private var released = false

    fun setHighQuality(enabled: Boolean) {
        highQuality = enabled
    }

    fun setPaused(isPaused: Boolean) {
        if (released) return
        handler.post {
            if (released || paused == isPaused) return@post
            paused = isPaused
            if (!isPaused) scheduleNext()
        }
    }

    /** Latest frame without consuming the preview flow. Callers must not recycle the bitmap. */
    fun latestFrame(): Bitmap? = previews.value

    init {
        reader.setOnImageAvailableListener({ scheduleNext() }, handler)
    }

    fun release() {
        if (released) return
        released = true
        reader.setOnImageAvailableListener(null, null)
        handler.removeCallbacksAndMessages(null)
        runCatching { reader.close() }
        thread.quitSafely()
        fullFrame = null
        previews.value = null
    }

    private fun scheduleNext() {
        if (pending || released || paused) return
        pending = true
        val interval = if (highQuality) FRAME_INTERVAL_HIGH_QUALITY_MS else FRAME_INTERVAL_LOW_POWER_MS
        val wait = lastProcessedAt + interval - SystemClock.uptimeMillis()
        val task = Runnable {
            pending = false
            lastProcessedAt = SystemClock.uptimeMillis()
            drawLatest()
        }
        if (wait > 0) handler.postDelayed(task, wait) else handler.post(task)
    }

    private fun drawLatest() {
        if (released || paused) return
        val image = runCatching { reader.acquireLatestImage() }.getOrNull() ?: return
        try {
            val plane = image.planes[0]
            val strideWidth = plane.rowStride / plane.pixelStride
            var bitmap = fullFrame
            if (bitmap == null || bitmap.width != strideWidth || bitmap.height != height) {
                bitmap = Bitmap.createBitmap(strideWidth, height, Bitmap.Config.ARGB_8888)
                fullFrame = bitmap
            }
            val buffer = plane.buffer
            (buffer as Buffer).rewind()
            if (buffer.remaining() >= bitmap.byteCount) {
                bitmap.copyPixelsFromBuffer(buffer)
            } else {
                val tempBuffer = ByteBuffer.allocateDirect(bitmap.byteCount)
                tempBuffer.put(buffer)
                (tempBuffer as Buffer).rewind()
                bitmap.copyPixelsFromBuffer(tempBuffer)
            }
            // 统一输出足够清晰的预览帧（不再在低功耗模式降到 360px——那会让预览/AI 截图都糊）。
            // 真正的速度优化靠 1600px 虚拟屏 + 自适应帧间隔，而不是牺牲预览分辨率。
            val targetMaxWidth = minOf(PREVIEW_MAX_WIDTH, width)
            val previewH = maxOf(1, height * targetMaxWidth / width)
            val preview = Bitmap.createBitmap(targetMaxWidth, previewH, Bitmap.Config.ARGB_8888)
            Canvas(preview).drawBitmap(
                bitmap,
                Rect(0, 0, width, height),
                Rect(0, 0, targetMaxWidth, previewH),
                paint,
            )
            previews.value = preview
        } catch (e: Throwable) {
            Log.w(TAG, "drawLatest failed", e)
        } finally {
            image.close()
        }
    }

    companion object {
        private const val TAG = "AirKoVirtualDisplay"
        private const val FRAME_INTERVAL_LOW_POWER_MS = 80L
        // 32ms ≈ 30fps 足够触摸手感；16ms 在 1600px 帧上 copy+scale 会明显抢 CPU。
        private const val FRAME_INTERVAL_HIGH_QUALITY_MS = 32L
        private const val PREVIEW_MAX_WIDTH = 1280

        suspend fun open(
            controller: VirtualDisplayController,
            width: Int,
            height: Int,
            dpi: Int,
        ): VirtualDisplayFrames? {
            val thread = HandlerThread("airko-vd-render").apply { start() }
            val handler = Handler(thread.looper)
            val reader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 2)
            val frames = VirtualDisplayFrames(width, height, reader, thread, handler)
            val id = controller.create(reader.surface, width, height, dpi)
            if (id <= 0) {
                frames.release()
                return null
            }
            frames.displayId = id
            return frames
        }
    }
}
