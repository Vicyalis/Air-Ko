package me.rerere.rikkahub.ui.pages.call

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageFormat
import android.graphics.Matrix
import android.graphics.Rect
import android.graphics.SurfaceTexture
import android.graphics.YuvImage
import android.hardware.Camera
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.SystemClock
import android.view.Surface
import android.view.TextureView
import android.view.WindowManager
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import me.rerere.rikkahub.agentcontrol.AgentControlHub
import me.rerere.rikkahub.agentcontrol.AgentControlService
import java.io.ByteArrayOutputStream
import kotlin.math.abs

enum class RealtimeCameraLens { Front, Back }

data class RealtimeCameraState(
    val enabled: Boolean = true,
    val lens: RealtimeCameraLens = RealtimeCameraLens.Front,
    val ready: Boolean = false,
    /** false when the device only exposes one lens, so the switch control can be disabled. */
    val canSwitch: Boolean = true,
    /** Portrait aspect ratio (width / height) of the upright preview, for undistorted layout. */
    val previewAspectRatio: Float = 0.75f,
    val error: String? = null,
)

/**
 * Minimal Camera1 (android.hardware.Camera) helper for the experimental video call.
 *
 * - The front camera is preferred; [switchCamera] toggles front/back.
 * - Preview is rendered into a [TextureView] matched to the upright preview aspect ratio.
 * - The latest NV21 preview frame (throttled to a few fps) is kept as JPEG-ready data so every
 *   spoken turn can attach a fresh snapshot without a shutter sound or a blocking takePicture.
 * - Camera work runs on a dedicated HandlerThread; callbacks are posted back to the main thread.
 */
class RealtimeCallCamera(private val context: Context) {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val thread = HandlerThread("RealtimeCallCamera").apply { start() }
    private val cameraHandler = Handler(thread.looper)

    private val _state = MutableStateFlow(RealtimeCameraState())
    val state: StateFlow<RealtimeCameraState> = _state.asStateFlow()

    private var textureView: TextureView? = null
    private var surfaceTexture: SurfaceTexture? = null

    @Volatile
    private var released = false

    @Volatile
    private var displayRotation = 0

    private var camera: Camera? = null
    private var facingFront = true
    private var sensorOrientation = 90
    private var previewWidth = 0
    private var previewHeight = 0

    @Volatile
    private var captureRotationDegrees = 90

    @Volatile
    private var latestFrame: Frame? = null
    private var lastFrameAt = 0L

    private val cameraIds: Map<RealtimeCameraLens, Int> = findCameras()

    private data class Frame(val data: ByteArray, val width: Int, val height: Int)

    init {
        displayRotation = currentDisplayRotation()
        val defaultLens = when {
            cameraIds.containsKey(RealtimeCameraLens.Front) -> RealtimeCameraLens.Front
            cameraIds.containsKey(RealtimeCameraLens.Back) -> RealtimeCameraLens.Back
            else -> RealtimeCameraLens.Front
        }
        _state.value = RealtimeCameraState(
            lens = defaultLens,
            canSwitch = cameraIds.containsKey(RealtimeCameraLens.Front) && cameraIds.containsKey(RealtimeCameraLens.Back),
        )
    }

    /** Attaches the TextureView that renders the preview. Call from the main thread. */
    fun attach(view: TextureView) {
        if (released) return
        textureView = view
        view.surfaceTextureListener = object : TextureView.SurfaceTextureListener {
            override fun onSurfaceTextureAvailable(surface: SurfaceTexture, width: Int, height: Int) {
                surfaceTexture = surface
                cameraHandler.post { openCameraIfNeeded(surface) }
            }

            override fun onSurfaceTextureSizeChanged(surface: SurfaceTexture, width: Int, height: Int) = Unit

            override fun onSurfaceTextureDestroyed(surface: SurfaceTexture): Boolean {
                if (surfaceTexture === surface) surfaceTexture = null
                cameraHandler.post { closeCameraLocked() }
                return true
            }

            override fun onSurfaceTextureUpdated(surface: SurfaceTexture) = Unit
        }
        if (view.isAvailable) {
            view.surfaceTexture?.let { surface ->
                surfaceTexture = surface
                cameraHandler.post { openCameraIfNeeded(surface) }
            }
        }
    }

    /** Turns the camera (and frame attachment) on or off without leaving the call screen. */
    fun setEnabled(enabled: Boolean) {
        if (released) return
        val current = _state.value
        if (current.enabled == enabled) return
        if (!enabled) latestFrame = null
        _state.update {
            it.copy(
                enabled = enabled,
                ready = if (enabled) it.ready else false,
                error = null,
            )
        }
        cameraHandler.post {
            if (released) return@post
            if (enabled) {
                if (_state.value.enabled && camera == null) {
                    surfaceTexture?.let { openCameraLocked(it) }
                }
            } else {
                closeCameraLocked()
                mainHandler.post {
                    if (!released) AgentControlHub.setCameraActive(false)
                }
            }
        }
    }

    /** Switches between the front and back camera while keeping the call running. */
    fun switchCamera() {
        if (released) return
        val current = _state.value
        if (!current.enabled) return
        val target = if (current.lens == RealtimeCameraLens.Front) RealtimeCameraLens.Back else RealtimeCameraLens.Front
        if (!cameraIds.containsKey(target)) return
        latestFrame = null
        _state.update { it.copy(lens = target, ready = false, error = null) }
        cameraHandler.post {
            if (released) return@post
            closeCameraLocked()
            val surface = surfaceTexture ?: return@post
            if (_state.value.enabled && _state.value.lens == target) openCameraLocked(surface)
        }
    }

    /** Re-opens the camera after `retry()` if it is enabled but not currently open. */
    fun recover() {
        if (released) return
        if (!_state.value.enabled) return
        _state.update { it.copy(error = null) }
        cameraHandler.post {
            if (released || !_state.value.enabled || camera != null) return@post
            surfaceTexture?.let { openCameraLocked(it) }
        }
    }

    /** Updates the preview transform after an orientation / screen-size configuration change. */
    fun onDisplayChanged() {
        if (released) return
        displayRotation = currentDisplayRotation()
        cameraHandler.post {
            if (released || camera == null) return@post
            val displayOrientation = previewDisplayOrientation(facingFront, sensorOrientation, displayRotation)
            val aspect = previewAspect(displayOrientation, previewWidth, previewHeight)
            runCatching { camera?.setDisplayOrientation(displayOrientation) }
            captureRotationDegrees = captureRotation(facingFront, sensorOrientation, displayRotation)
            mainHandler.post {
                if (!released) _state.update { it.copy(previewAspectRatio = aspect) }
            }
        }
    }

    /**
     * Returns the latest preview frame as upright JPEG bytes, or null when the camera is off,
     * not ready yet, or no frame has been delivered. Safe to call from any thread; callers should
     * invoke it off the main thread because it encodes JPEG.
     */
    fun captureJpeg(): ByteArray? {
        if (released || !_state.value.enabled) return null
        val frame = latestFrame ?: return null
        return runCatching { frame.toJpeg(captureRotationDegrees) }.getOrNull()
    }

    /** Stops preview, releases the camera and quits the camera thread. Idempotent. */
    fun release() {
        if (released) return
        released = true
        latestFrame = null
        surfaceTexture = null
        textureView?.surfaceTextureListener = null
        textureView = null
        cameraHandler.post { closeCameraLocked() }
        thread.quitSafely()
        AgentControlHub.setCameraActive(false)
    }

    // ---- camera thread ----

    private fun openCameraIfNeeded(surface: SurfaceTexture) {
        if (released || !_state.value.enabled || camera != null) return
        openCameraLocked(surface)
    }

    private fun openCameraLocked(surface: SurfaceTexture) {
        if (released || camera != null) return
        val desired = _state.value.lens
        val lens = if (cameraIds.containsKey(desired)) desired else cameraIds.keys.firstOrNull()
        if (lens == null) {
            reportCameraError("未找到可用的摄像头。")
            return
        }
        val cameraId = cameraIds[lens] ?: return
        var opened: Camera? = null
        try {
            opened = Camera.open(cameraId)
            val info = Camera.CameraInfo()
            Camera.getCameraInfo(cameraId, info)
            facingFront = info.facing == Camera.CameraInfo.CAMERA_FACING_FRONT
            sensorOrientation = info.orientation

            val parameters = opened.parameters
            val size = choosePreviewSize(parameters.supportedPreviewSizes)
            parameters.setPreviewSize(size.width, size.height)
            parameters.setPreviewFormat(ImageFormat.NV21)
            if (parameters.supportedFocusModes?.contains(Camera.Parameters.FOCUS_MODE_CONTINUOUS_VIDEO) == true) {
                runCatching { parameters.focusMode = Camera.Parameters.FOCUS_MODE_CONTINUOUS_VIDEO }
            }
            opened.parameters = parameters

            val rotation = displayRotation
            val displayOrientation = previewDisplayOrientation(facingFront, sensorOrientation, rotation)
            opened.setDisplayOrientation(displayOrientation)
            opened.setPreviewTexture(surface)
            opened.setPreviewCallback { data, cam -> onPreviewFrame(cam, data) }
            opened.startPreview()

            camera = opened
            previewWidth = size.width
            previewHeight = size.height
            captureRotationDegrees = captureRotation(facingFront, sensorOrientation, rotation)
            latestFrame = null
            lastFrameAt = 0L
            val aspect = previewAspect(displayOrientation, size.width, size.height)
            mainHandler.post {
                if (released) return@post
                _state.update {
                    it.copy(
                        lens = lens,
                        ready = true,
                        error = null,
                        previewAspectRatio = aspect,
                    )
                }
                AgentControlHub.setCameraActive(true)
                // The call's sensitive-permission notification / island reads AgentControlHub;
                // start it only after the marker is on, it stops itself after markers clear.
                AgentControlService.start(context.applicationContext)
            }
        } catch (e: Exception) {
            runCatching { opened?.setPreviewCallback(null) }
            runCatching { opened?.stopPreview() }
            runCatching { opened?.release() }
            if (camera === opened) camera = null
            reportCameraError("无法打开摄像头：${e.message ?: "未知错误"}")
        }
    }

    private fun closeCameraLocked() {
        latestFrame = null
        val opened = camera ?: return
        camera = null
        runCatching { opened.setPreviewCallback(null) }
        runCatching { opened.stopPreview() }
        runCatching { opened.release() }
    }

    private fun reportCameraError(message: String) {
        mainHandler.post {
            if (released) return@post
            _state.update { it.copy(ready = false, error = message) }
            AgentControlHub.setCameraActive(false)
        }
    }

    private fun onPreviewFrame(cam: Camera, data: ByteArray) {
        if (released || cam !== camera) return
        val now = SystemClock.elapsedRealtime()
        if (now - lastFrameAt < FRAME_INTERVAL_MS) return
        val width = previewWidth
        val height = previewHeight
        val needed = width * height * 3 / 2
        if (width <= 0 || height <= 0 || data.size < needed) return
        latestFrame = Frame(data.copyOf(needed), width, height)
        lastFrameAt = now
    }

    // ---- helpers ----

    @Suppress("DEPRECATION")
    private fun currentDisplayRotation(): Int {
        val rotation = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            context.display?.rotation ?: Surface.ROTATION_0
        } else {
            (context.getSystemService(Context.WINDOW_SERVICE) as WindowManager).defaultDisplay.rotation
        }
        return when (rotation) {
            Surface.ROTATION_90 -> 90
            Surface.ROTATION_180 -> 180
            Surface.ROTATION_270 -> 270
            else -> 0
        }
    }

    private fun findCameras(): Map<RealtimeCameraLens, Int> {
        val result = mutableMapOf<RealtimeCameraLens, Int>()
        val count = runCatching { Camera.getNumberOfCameras() }.getOrDefault(0)
        for (id in 0 until count) {
            val info = Camera.CameraInfo()
            runCatching { Camera.getCameraInfo(id, info) }.onSuccess {
                val lens = if (info.facing == Camera.CameraInfo.CAMERA_FACING_FRONT) {
                    RealtimeCameraLens.Front
                } else {
                    RealtimeCameraLens.Back
                }
                if (!result.containsKey(lens)) result[lens] = id
            }
        }
        return result
    }

    private fun choosePreviewSize(sizes: List<Camera.Size>): Camera.Size {
        val targetArea = 640 * 480
        val preferred = sizes.filter { it.width * it.height <= targetArea * 2 && it.width >= 320 && it.height >= 240 }
        return preferred.minByOrNull { abs(it.width * it.height - targetArea) }
            ?: sizes.minByOrNull { abs(it.width * it.height - targetArea) }
            ?: error("摄像头没有可用的预览尺寸")
    }

    private fun Frame.toJpeg(rotationDegrees: Int): ByteArray {
        val yuv = YuvImage(data, ImageFormat.NV21, width, height, null)
        val raw = ByteArrayOutputStream().use { out ->
            yuv.compressToJpeg(Rect(0, 0, width, height), JPEG_QUALITY, out)
            out.toByteArray()
        }
        val rotation = ((rotationDegrees % 360) + 360) % 360
        if (rotation == 0) return raw
        val bitmap = BitmapFactory.decodeByteArray(raw, 0, raw.size) ?: return raw
        val rotated = runCatching {
            Bitmap.createBitmap(
                bitmap,
                0,
                0,
                bitmap.width,
                bitmap.height,
                Matrix().apply { postRotate(rotation.toFloat()) },
                true,
            )
        }.getOrNull()
        if (rotated == null) {
            bitmap.recycle()
            return raw
        }
        return try {
            ByteArrayOutputStream().use { out ->
                if (rotated.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, out)) out.toByteArray() else raw
            }
        } finally {
            if (rotated !== bitmap) rotated.recycle()
            bitmap.recycle()
        }
    }

    companion object {
        private const val FRAME_INTERVAL_MS = 250L
        private const val JPEG_QUALITY = 80
    }
}
