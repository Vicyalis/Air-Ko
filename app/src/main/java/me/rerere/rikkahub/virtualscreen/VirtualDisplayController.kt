package me.rerere.rikkahub.virtualscreen

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.graphics.Bitmap
import android.os.Binder
import android.os.Build
import android.os.IBinder
import android.os.SystemClock
import android.util.Log
import android.view.MotionEvent
import android.view.Surface
import android.view.WindowManager
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import me.rerere.rikkahub.BuildConfig
import me.rerere.rikkahub.agentcontrol.AgentControlService
import me.rerere.rikkahub.agentcontrol.AgentControlHub
import me.rerere.rikkahub.device.ShizukuState
import me.rerere.rikkahub.device.ShizukuSupport
import rikka.shizuku.Shizuku

enum class VirtualDisplayPrepare {
    READY,
    NO_SHIZUKU,
    PERMISSION_NEEDED,
    FAILED,
}

sealed interface StartVirtualAppResult {
    data object Ok : StartVirtualAppResult
    data object InUseOnMain : StartVirtualAppResult
    data object NotFound : StartVirtualAppResult
    data class Failed(val message: String) : StartVirtualAppResult
}

/**
 * App-process facade over the Shizuku virtual-display UserService.
 * Only one virtual screen is created at a time; the display survives leaving the preview page
 * so the agent can keep working while the user is in another app.
 */
class VirtualDisplayController(private val context: Context) {
    private var service: IShizukuVirtualDisplayService? = null
    private var connection: ServiceConnection? = null
    private var args: Shizuku.UserServiceArgs? = null
    private var clientToken: Binder? = null
    private val prepareMutex = Mutex()

    val isConnected: Boolean get() = service?.asBinder()?.isBinderAlive == true

    suspend fun prepare(): VirtualDisplayPrepare = prepareMutex.withLock {
        if (isConnected) return VirtualDisplayPrepare.READY
        val info = ShizukuSupport.info()
        when (info.state) {
            ShizukuState.NotRunning, ShizukuState.Unsupported -> return VirtualDisplayPrepare.NO_SHIZUKU
            ShizukuState.PermissionNeeded -> {
                ShizukuSupport.requestPermission()
                return VirtualDisplayPrepare.PERMISSION_NEEDED
            }
            ShizukuState.Ready -> Unit
        }
        val sock = bindService() ?: return VirtualDisplayPrepare.FAILED
        service = sock
        VirtualDisplayPrepare.READY
    }

    private suspend fun bindService(): IShizukuVirtualDisplayService? {
        val deferred = CompletableDeferred<IShizukuVirtualDisplayService?>()
        val conn = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
                val remote = binder?.let { IShizukuVirtualDisplayService.Stub.asInterface(it) }
                service = remote
                deferred.complete(remote)
            }

            override fun onServiceDisconnected(name: ComponentName?) {
                service = null
                if (!deferred.isCompleted) deferred.complete(null)
            }

            override fun onBindingDied(name: ComponentName?) {
                service = null
                if (!deferred.isCompleted) deferred.complete(null)
            }

            override fun onNullBinding(name: ComponentName?) {
                service = null
                if (!deferred.isCompleted) deferred.complete(null)
            }
        }
        val userServiceArgs = Shizuku.UserServiceArgs(
            ComponentName(context.packageName, ShizukuVirtualDisplayService::class.java.name),
        )
            .daemon(false)
            .processNameSuffix(PROCESS_SUFFIX)
            .debuggable(false)
            .version(BuildConfig.VERSION_CODE.toIntOrNull() ?: 1)
        val bound = withContext(Dispatchers.Main.immediate) {
            runCatching {
                Shizuku.bindUserService(userServiceArgs, conn)
                true
            }.getOrElse { e ->
                Log.w(TAG, "bindUserService failed", e)
                false
            }
        }
        if (!bound) return null
        val remote = withTimeoutOrNull(5_000L) { deferred.await() }
        if (remote == null) {
            withContext(Dispatchers.Main.immediate) {
                runCatching { Shizuku.unbindUserService(userServiceArgs, conn, true) }
            }
            return null
        }
        val token = Binder()
        runCatching { remote.registerClient(token) }
            .onFailure { Log.w(TAG, "registerClient failed", it) }
        this.connection = conn
        this.args = userServiceArgs
        this.clientToken = token
        return remote
    }

    suspend fun create(surface: Surface, width: Int, height: Int, dpi: Int): Int =
        withContext(Dispatchers.IO) {
            val remote = service ?: return@withContext -1
            runCatching { remote.createVirtualDisplay(surface, width, height, dpi) }.getOrDefault(-1)
        }

    suspend fun release(displayId: Int) {
        withContext(Dispatchers.IO) {
            runCatching { service?.releaseDisplay(displayId) }
        }
    }

    suspend fun startApp(displayId: Int, packageName: String): StartVirtualAppResult =
        withContext(Dispatchers.IO) {
            val remote = service ?: return@withContext StartVirtualAppResult.Failed("虚拟屏服务未连接")
            val code = runCatching { remote.startApp(displayId, packageName) }
                .getOrElse { return@withContext StartVirtualAppResult.Failed(it.message ?: "启动失败") }
            when (code) {
                ShizukuVirtualDisplayService.START_OK -> StartVirtualAppResult.Ok
                ShizukuVirtualDisplayService.START_IN_USE_ON_MAIN -> StartVirtualAppResult.InUseOnMain
                ShizukuVirtualDisplayService.START_NOT_FOUND -> StartVirtualAppResult.NotFound
                else -> StartVirtualAppResult.Failed("系统拒绝在虚拟屏启动这个应用")
            }
        }

    fun injectTouch(displayId: Int, event: MotionEvent): Boolean {
        val remote = service ?: return false
        return runCatching {
            remote.injectMotionEvent(displayId, event)
            true
        }.getOrDefault(false)
    }

    suspend fun close() {
        val remote = service
        service = null
        val currentArgs = args
        val currentConn = connection
        connection = null
        args = null
        clientToken = null
        if (remote != null) {
            withContext(Dispatchers.IO) {
                runCatching { remote.destroy() }
            }
        }
        if (currentArgs != null && currentConn != null) {
            withContext(Dispatchers.Main.immediate) {
                runCatching { Shizuku.unbindUserService(currentArgs, currentConn, true) }
            }
        }
    }

    companion object {
        private const val TAG = "AirKoVirtualDisplay"
        private const val PROCESS_SUFFIX = "vd_service"
    }
}

data class VirtualDisplayMetrics(val width: Int, val height: Int, val dpi: Int) {
    val isLandscape: Boolean get() = width > height
}

data class VirtualDisplayState(
    val phase: VirtualDisplayPhase = VirtualDisplayPhase.IDLE,
    val displayId: Int = -1,
    val packageName: String? = null,
    val appLabel: String? = null,
    val metrics: VirtualDisplayMetrics? = null,
    val error: String? = null,
)

enum class VirtualDisplayPhase { IDLE, PREPARING, STARTING, RUNNING, ERROR }

/**
 * Owns the process-wide virtual display lifecycle. It is deliberately kept independent of
 * Compose: chat tools, the home banner, the notification and the overlay capsule all read
 * [state] and can call [openApp]/[stop] without a UI being mounted.
 */
object VirtualDisplayManager {
    private const val TAG = "AirKoVirtualDisplay"
    // 平板 3392×2400 直接作为虚拟屏渲染代价过高（32MB/帧 copy+scale）。按同宽高比缩到宽 1600、
    // dpi 同比例缩放，dp 逻辑尺寸不变（1292dp×914dp），但帧数据量降到约 1/4，触控与预览明显更快。
    private const val MAX_VIRTUAL_WIDTH = 1600

    private val _state = MutableStateFlow(VirtualDisplayState())
    val state: StateFlow<VirtualDisplayState> = _state.asStateFlow()

    private val _frames = MutableStateFlow<Bitmap?>(null)
    val frames: StateFlow<Bitmap?> = _frames.asStateFlow()

    @Volatile
    private var appContext: Context? = null
    private var controller: VirtualDisplayController? = null
    private var frameSource: VirtualDisplayFrames? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var frameJob: Job? = null
    private var qualityJob: Job? = null
    private var previewActive: Boolean = false

    fun init(context: Context) {
        appContext = context.applicationContext
    }

    private fun requireContext(): Context = appContext ?: error("VirtualDisplayManager.init not called")

    /** Current device/tablet display parameters; virtual screen defaults follow them. */
    fun defaultMetrics(context: Context = requireContext()): VirtualDisplayMetrics {
        val wm = context.getSystemService(WindowManager::class.java)
        val width: Int
        val height: Int
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val bounds = wm.maximumWindowMetrics.bounds
            width = bounds.width()
            height = bounds.height()
        } else {
            @Suppress("DEPRECATION")
            val point = android.graphics.Point().also { wm.defaultDisplay.getRealSize(it) }
            width = point.x
            height = point.y
        }
        val rawDpi = context.resources.configuration.densityDpi
        val safeWidth = width.coerceAtLeast(320)
        val safeHeight = height.coerceAtLeast(320)
        return if (safeWidth > MAX_VIRTUAL_WIDTH) {
            val scale = MAX_VIRTUAL_WIDTH.toFloat() / safeWidth
            VirtualDisplayMetrics(
                width = MAX_VIRTUAL_WIDTH,
                height = (safeHeight * scale).toInt().coerceAtLeast(320),
                dpi = (rawDpi * scale).toInt().coerceAtLeast(120),
            )
        } else {
            VirtualDisplayMetrics(width = safeWidth, height = safeHeight, dpi = rawDpi)
        }
    }

    /**
     * 打开选择器时预先绑定 Shizuku UserService，把冷启动的 1s 左右等待提前到用户挑应用时；
     * 不创建虚拟屏、不启动任何应用，失败静默（openApp 会再走完整流程并报可读错误）。
     */
    fun prewarm(context: Context) {
        appContext = context.applicationContext
        if (controller?.isConnected == true) return
        scope.launch {
            runCatching {
                val t0 = SystemClock.elapsedRealtime()
                val ctrl = controller ?: VirtualDisplayController(context.applicationContext).also { controller = it }
                val result = ctrl.prepare()
                Log.i(TAG, "prewarm prepare=$result in ${SystemClock.elapsedRealtime() - t0}ms")
            }
        }
    }

    /** 预览页在前台时用 30fps；离开预览后回到低功耗 12.5fps，不影响后台 AI 操作。 */
    fun setPreviewActive(active: Boolean) {
        previewActive = active
        if (active) {
            frameSource?.setHighQuality(true)
        } else {
            qualityJob?.cancel()
            qualityJob = null
            frameSource?.setHighQuality(false)
        }
    }

    /** 工具点击/截图后短暂升到高帧率，让画面尽快刷新、AI 截图拿到最新帧。 */
    fun pulseHighQuality(durationMs: Long = 1600L) {
        frameSource?.setHighQuality(true)
        qualityJob?.cancel()
        qualityJob = scope.launch {
            delay(durationMs)
            if (!previewActive) frameSource?.setHighQuality(false)
        }
    }

    suspend fun openApp(packageName: String, appLabel: String? = null, metrics: VirtualDisplayMetrics? = null): Result<Unit> {
        val context = requireContext()
        val startedAt = SystemClock.elapsedRealtime()
        val current = _state.value
        if (current.phase == VirtualDisplayPhase.RUNNING) {
            val id = current.displayId
            if (id > 0 && packageName != current.packageName) {
                return when (val result = controller?.startApp(id, packageName)) {
                    is StartVirtualAppResult.Ok -> {
                        _state.value = current.copy(packageName = packageName, appLabel = appLabel)
                        pulseHighQuality(2000)
                        Result.success(Unit)
                    }
                    is StartVirtualAppResult.InUseOnMain -> Result.failure(IllegalStateException("该应用正显示在主屏，已取消把它拉到虚拟屏"))
                    is StartVirtualAppResult.NotFound -> Result.failure(IllegalStateException("找不到该应用"))
                    is StartVirtualAppResult.Failed -> Result.failure(IllegalStateException(result.message))
                    null -> Result.failure(IllegalStateException("虚拟屏服务未连接"))
                }
            }
            if (id > 0) return Result.success(Unit)
        }
        if (current.phase == VirtualDisplayPhase.PREPARING || current.phase == VirtualDisplayPhase.STARTING) {
            return Result.failure(IllegalStateException("虚拟屏正在启动，请稍候"))
        }
        _state.value = VirtualDisplayState(phase = VirtualDisplayPhase.PREPARING)
        val effectiveMetrics = metrics ?: defaultMetrics(context)
        val ctrl = controller ?: VirtualDisplayController(context).also { controller = it }
        return try {
            val tPrepare0 = SystemClock.elapsedRealtime()
            when (ctrl.prepare()) {
                VirtualDisplayPrepare.NO_SHIZUKU -> throw IllegalStateException("虚拟屏需要 Shizuku 或 Sui 正在运行并已授权")
                VirtualDisplayPrepare.PERMISSION_NEEDED -> throw IllegalStateException("需要 Shizuku 授权：请在弹窗中允许后重试")
                VirtualDisplayPrepare.FAILED -> throw IllegalStateException("无法连接 Shizuku 虚拟屏服务")
                VirtualDisplayPrepare.READY -> Unit
            }
            val prepareMs = SystemClock.elapsedRealtime() - tPrepare0
            val tCreate0 = SystemClock.elapsedRealtime()
            val source = VirtualDisplayFrames.open(ctrl, effectiveMetrics.width, effectiveMetrics.height, effectiveMetrics.dpi)
                ?: throw IllegalStateException("系统拒绝创建虚拟屏（可能不支持此机型或已被其他虚拟屏占用）")
            val createMs = SystemClock.elapsedRealtime() - tCreate0
            frameSource = source
            source.setHighQuality(previewActive)
            frameJob?.cancel()
            frameJob = scope.launch {
                source.frames.collect { bitmap -> _frames.value = bitmap }
            }
            _state.value = VirtualDisplayState(
                phase = VirtualDisplayPhase.STARTING,
                displayId = source.displayId,
                packageName = packageName,
                appLabel = appLabel,
                metrics = effectiveMetrics,
            )
            when (val start = ctrl.startApp(source.displayId, packageName)) {
                is StartVirtualAppResult.Ok -> {
                    Log.i(
                        TAG,
                        "openApp ok: prepare=${prepareMs}ms create=${createMs}ms total=${SystemClock.elapsedRealtime() - startedAt}ms " +
                            "size=${effectiveMetrics.width}x${effectiveMetrics.height}@${effectiveMetrics.dpi}dpi"
                    )
                    _state.value = _state.value.copy(phase = VirtualDisplayPhase.RUNNING)
                    AgentControlHub.setVirtualScreenActive(true)
                    appContext?.let { AgentControlService.start(it) }
                    pulseHighQuality(2000)
                    Result.success(Unit)
                }
                is StartVirtualAppResult.InUseOnMain -> throw IllegalStateException("该应用正显示在主屏；请先切到主屏桌面或换一个应用，虚拟屏不会把正在看的应用拉走")
                is StartVirtualAppResult.NotFound -> throw IllegalStateException("找不到该应用")
                is StartVirtualAppResult.Failed -> throw IllegalStateException(start.message)
            }
        } catch (e: Throwable) {
            Log.w(TAG, "openApp failed", e)
            failAndCleanup(e.message ?: "虚拟屏启动失败")
            Result.failure(e)
        }
    }

    private suspend fun failAndCleanup(message: String) {
        qualityJob?.cancel()
        qualityJob = null
        val ctrl = controller
        val source = frameSource
        frameSource = null
        _frames.value = null
        frameJob?.cancel()
        frameJob = null
        source?.release()
        ctrl?.let { c ->
            if (source != null) runCatching { c.release(source.displayId) }
            runCatching { c.close() }
        }
        controller = null
        _state.value = VirtualDisplayState(phase = VirtualDisplayPhase.ERROR, error = message)
        AgentControlHub.setVirtualScreenActive(false)
    }

    suspend fun stop() {
        qualityJob?.cancel()
        qualityJob = null
        val ctrl = controller
        val source = frameSource
        val id = _state.value.displayId
        frameSource = null
        _frames.value = null
        frameJob?.cancel()
        frameJob = null
        source?.release()
        ctrl?.let { c ->
            if (id > 0) runCatching { c.release(id) }
            runCatching { c.close() }
        }
        controller = null
        _state.value = VirtualDisplayState()
        AgentControlHub.setVirtualScreenActive(false)
    }

    /** Inject a touch into the virtual display. Coordinates must already be in virtual-screen pixels. */
    fun injectTouch(x: Float, y: Float, action: Int, downTime: Long = 0L, eventTime: Long = System.currentTimeMillis(), metaState: Int = 0, source: Int = android.view.InputDevice.SOURCE_TOUCHSCREEN): Boolean {
        val current = _state.value
        if (current.phase != VirtualDisplayPhase.RUNNING || current.displayId <= 0) return false
        val ctrl = controller ?: return false
        val now = System.nanoTime() / 1_000_000
        val event = MotionEvent.obtain(
            if (downTime == 0L) now else downTime,
            now,
            action,
            x,
            y,
            metaState,
        )
        event.source = source
        val ok = ctrl.injectTouch(current.displayId, event)
        runCatching { event.recycle() }
        return ok
    }

    /** One-finger drag from (x1,y1) to (x2,y2) in virtual-screen pixels. */
    fun swipe(x1: Float, y1: Float, x2: Float, y2: Float, durationMs: Long = 300L): Boolean {
        val current = _state.value
        if (current.phase != VirtualDisplayPhase.RUNNING || current.displayId <= 0) return false
        val ctrl = controller ?: return false
        val downTime = System.nanoTime() / 1_000_000
        val steps = (durationMs / 16).coerceIn(2, 60).toInt()
        var ok = false
        for (i in 0..steps) {
            val t = i.toFloat() / steps
            val x = x1 + (x2 - x1) * t
            val y = y1 + (y2 - y1) * t
            val action = when (i) {
                0 -> MotionEvent.ACTION_DOWN
                steps -> MotionEvent.ACTION_UP
                else -> MotionEvent.ACTION_MOVE
            }
            val event = MotionEvent.obtain(downTime, System.nanoTime() / 1_000_000, action, x, y, 0)
            event.source = android.view.InputDevice.SOURCE_TOUCHSCREEN
            ok = ctrl.injectTouch(current.displayId, event) || ok
            runCatching { event.recycle() }
            if (i in 1 until steps) runCatching { Thread.sleep((durationMs / steps).coerceAtLeast(1)) }
        }
        return ok
    }

    /** Latest preview frame. For AI screenshots, callers should use [screenshotJpeg] which resizes. */
    fun latestFrame(): Bitmap? = _frames.value ?: frameSource?.latestFrame()

    fun screenshotJpeg(maxWidth: Int = 1200, quality: Int = 88): ByteArray? {
        val bitmap = latestFrame() ?: return null
        val target = if (bitmap.width <= maxWidth) bitmap else Bitmap.createScaledBitmap(
            bitmap,
            maxWidth,
            (bitmap.height * maxWidth / bitmap.width).coerceAtLeast(1),
            true,
        )
        return try {
            java.io.ByteArrayOutputStream().use { out ->
                target.compress(Bitmap.CompressFormat.JPEG, quality, out)
                out.toByteArray()
            }
        } finally {
            if (target !== bitmap) target.recycle()
        }
    }

    /** Map a touch on a view displaying the preview to virtual-screen pixel coordinates. */
    fun mapPreviewTouch(bitmapWidth: Int, bitmapHeight: Int, viewWidth: Int, viewHeight: Int, x: Float, y: Float): Pair<Float, Float>? {
        val current = _state.value
        val m = current.metrics ?: return null
        if (bitmapWidth <= 0 || bitmapHeight <= 0 || viewWidth <= 0 || viewHeight <= 0) return null
        val scale = minOf(viewWidth.toFloat() / bitmapWidth, viewHeight.toFloat() / bitmapHeight)
        val shownW = bitmapWidth * scale
        val shownH = bitmapHeight * scale
        val dx = (viewWidth - shownW) / 2f
        val dy = (viewHeight - shownH) / 2f
        val px = (x - dx) / scale / bitmapWidth * m.width
        val py = (y - dy) / scale / bitmapHeight * m.height
        if (px < 0 || py < 0 || px > m.width || py > m.height) return null
        return px to py
    }
}
