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
import android.view.InputDevice
import android.view.MotionEvent
import android.view.Surface
import android.view.WindowManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import me.rerere.rikkahub.BuildConfig
import me.rerere.rikkahub.agentcontrol.AgentControlHub
import me.rerere.rikkahub.agentcontrol.AgentControlService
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
 *
 * 一个 Shizuku UserService 实例可以创建多个虚拟屏：[create] 返回各自的 displayId，
 * [release] 只释放其中一块；[close] 才销毁整个 UserService（所有 display 一并释放）。
 * 服务端 [ShizukuVirtualDisplayService] 用 displayId -> VirtualDisplay 的 map 管理。
 */
class VirtualDisplayController(private val context: Context) {
    @Volatile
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

    /** 在同一个 UserService 内新建一块虚拟屏；失败返回 -1。 */
    suspend fun create(surface: Surface, width: Int, height: Int, dpi: Int): Int =
        withContext(Dispatchers.IO) {
            val remote = service ?: return@withContext -1
            runCatching { remote.createVirtualDisplay(surface, width, height, dpi) }
                .onFailure { Log.w(TAG, "createVirtualDisplay(${width}x$height@$dpi) failed", it) }
                .getOrDefault(-1)
        }

    suspend fun release(displayId: Int) {
        withContext(Dispatchers.IO) {
            runCatching { service?.releaseDisplay(displayId) }
                .onFailure { Log.w(TAG, "releaseDisplay($displayId) failed", it) }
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

    /** 把当前正在手指按住的这根手指的事件发到指定虚拟屏（displayId 由调用方持有）。 */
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

/**
 * 一个正在运行的虚拟屏会话。`frames` 是该会话自己的预览帧流（1280px 宽预览），
 * UI 直接收集当前 [displayId] 对应会话的 `frames`；AI 截图用 [VirtualDisplayManager.screenshotJpeg]。
 */
data class VirtualScreenSession(
    val displayId: Int,
    val appLabel: String?,
    val packageName: String?,
    val metrics: VirtualDisplayMetrics,
    val frames: StateFlow<Bitmap?>,
    /** 创建时刻，`SystemClock.uptimeMillis()` 时间基（仅用于排序/展示时长）。 */
    val createdAt: Long,
)

/**
 * 旧单屏 API 的兼容视图：`displayId`/`packageName`/`appLabel`/`metrics` 始终指向当前（最近活跃）
 * 会话；`sessions` 列出全部会话，`pendingOpens` 是正在创建、还没有 displayId 的会话数。
 * 没有任何会话时 `phase` 才会是 PREPARING/ERROR/IDLE。
 */
data class VirtualDisplayState(
    val phase: VirtualDisplayPhase = VirtualDisplayPhase.IDLE,
    val displayId: Int = -1,
    val packageName: String? = null,
    val appLabel: String? = null,
    val metrics: VirtualDisplayMetrics? = null,
    val error: String? = null,
    val sessions: List<VirtualScreenSession> = emptyList(),
    val pendingOpens: Int = 0,
    val maxSessions: Int = VirtualScreenSettings.DEFAULT_MAX_SESSIONS,
)

enum class VirtualDisplayPhase { IDLE, PREPARING, STARTING, RUNNING, ERROR }

private class OpenAbortedException : Exception("虚拟屏已停止")

/**
 * Owns the process-wide virtual display lifecycle. It is deliberately kept independent of
 * Compose: chat tools, the home banner, the notification and the overlay capsule all read
 * [state] and can call [openScreen]/[stop] without a UI being mounted.
 *
 * 多屏模型：
 * - 一个 [VirtualDisplayController]（一个 Shizuku UserService）可以创建 1..maxSessions 块虚拟屏；
 * - 每块屏是一个 [VirtualScreenSession]，拥有独立 ImageReader/预览帧流与 displayId；
 * - `activeDisplayId`（即 state.displayId）是“当前屏”：UI 标签切换、新开的屏、AI 显式指定
 *   screen_id 的操作都会把它切过去；不传 screen_id 的 AI 调用作用于当前屏；
 * - 停止当前屏后自动切到最近活跃的剩余会话；停止全部会同时取消正在创建中的会话。
 *
 * 触摸/手势的时间戳统一使用 `SystemClock.uptimeMillis()`（MotionEvent 的 uptime 时间基），
 * 不再混用 `System.nanoTime()` / `System.currentTimeMillis()`。
 */
object VirtualDisplayManager {
    private const val TAG = "AirKoVirtualDisplay"

    private class SessionRecord(
        val source: VirtualDisplayFrames,
        val packageName: String,
        val appLabel: String?,
        val metrics: VirtualDisplayMetrics,
        val createdAt: Long,
        var lastActiveAt: Long,
    ) {
        val displayId: Int get() = source.displayId
        var pulseUntil: Long = 0L
        var pulseJob: Job? = null

        fun toSession(): VirtualScreenSession = VirtualScreenSession(
            displayId = displayId,
            appLabel = appLabel,
            packageName = packageName,
            metrics = metrics,
            frames = source.frames,
            createdAt = createdAt,
        )
    }

    private val _state = MutableStateFlow(VirtualDisplayState())
    val state: StateFlow<VirtualDisplayState> = _state.asStateFlow()

    private val _frames = MutableStateFlow<Bitmap?>(null)

    /** 兼容旧单屏调用方：当前活跃会话的最新预览帧；新代码请用 [VirtualScreenSession.frames]。 */
    val frames: StateFlow<Bitmap?> = _frames.asStateFlow()

    @Volatile
    private var appContext: Context? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val lock = Any()

    private var controller: VirtualDisplayController? = null

    /** displayId -> 会话，LinkedHashMap 保持创建顺序。所有读写都在 [lock] 内。 */
    private val records = LinkedHashMap<Int, SessionRecord>()
    /** 尚未被停止请求取消的创建中会话 token。 */
    private val pendingTokens = mutableSetOf<Long>()
    private var nextOpenToken = 1L
    /** 所有未完成的 openScreen 数量（包括已被 stopAll 取消、但还在收尾的）。 */
    private var inFlightOpens = 0
    private var activeId = -1
    private var lastError: String? = null

    @Volatile
    private var previewActive = false

    @Volatile
    private var mirrorSource: VirtualDisplayFrames? = null
    private var mirrorJob: Job? = null

    fun init(context: Context) {
        appContext = context.applicationContext
        synchronized(lock) { publishLocked() }
    }

    private fun requireContext(): Context = appContext ?: error("VirtualDisplayManager.init not called")

    private fun currentMaxSessionsLocked(): Int =
        appContext?.let { VirtualScreenSettings.maxSessions(it) } ?: VirtualScreenSettings.DEFAULT_MAX_SESSIONS

    /** 重新读取独立 SharedPreferences（设置页改分辨率/并发数后调用），同步到 [state.maxSessions]。 */
    fun refreshSettings() {
        synchronized(lock) {
            if (appContext != null) publishLocked()
        }
    }

    /** 当前设备/平板屏幕的原生参数。 */
    private fun nativeScreen(context: Context): Triple<Int, Int, Int> {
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
        return Triple(width.coerceAtLeast(320), height.coerceAtLeast(320), rawDpi.coerceAtLeast(120))
    }

    /**
     * 按指定宽度档位（0 = 原生）计算虚拟屏参数：保持当前屏宽高比，DPI 同比例缩放。
     * 设置页用它预览每个档位的实际像素/DPI。
     */
    fun metricsFor(context: Context, targetWidth: Int): VirtualDisplayMetrics {
        val (w, h, dpi) = nativeScreen(context)
        return computeVirtualDisplayMetrics(w, h, dpi, targetWidth)
    }

    /** 当前计划用于“新会话”的默认参数（读独立 prefs 的分辨率档位）。 */
    fun defaultMetrics(context: Context = requireContext()): VirtualDisplayMetrics =
        metricsFor(context, VirtualScreenSettings.targetWidth(context))

    /**
     * 打开选择器时预先绑定 Shizuku UserService，把冷启动的 1s 左右等待提前到用户挑应用时；
     * 不创建虚拟屏、不启动任何应用，失败静默（openScreen 会再走完整流程并报可读错误）。
     */
    fun prewarm(context: Context) {
        val app = context.applicationContext
        appContext = app
        if (controller?.isConnected == true) return
        scope.launch {
            runCatching {
                val ctrl = synchronized(lock) {
                    controller ?: VirtualDisplayController(app).also { controller = it }
                }
                if (ctrl.isConnected) return@runCatching
                val t0 = SystemClock.uptimeMillis()
                val result = ctrl.prepare()
                Log.i(TAG, "prewarm prepare=$result in ${SystemClock.uptimeMillis() - t0}ms")
            }.onFailure { Log.w(TAG, "prewarm failed", it) }
        }
    }

    /**
     * 预览页是否在前台。前台时只给当前显示的会话升到 32ms 高帧，其余会话保持 80ms 低帧；
     * 离开预览页后全部回到低功耗低帧，不影响后台 AI 操作。
     */
    fun setPreviewActive(active: Boolean) {
        previewActive = active
        synchronized(lock) {
            records.values.forEach { refreshQualityLocked(it) }
        }
    }

    private fun refreshQualityLocked(rec: SessionRecord) {
        val high = (previewActive && rec.displayId == activeId) || SystemClock.uptimeMillis() < rec.pulseUntil
        rec.source.setHighQuality(high)
    }

    /**
     * 工具点击/截图后让目标屏短暂升到高帧率，让画面尽快刷新、AI 截图拿到最新帧；
     * 如果正在预览的正是这块屏，则保持高帧。
     */
    fun pulseHighQuality(durationMs: Long = 1600L, screenId: Int? = null) {
        val safeDuration = durationMs.coerceAtLeast(1L)
        synchronized(lock) {
            val target = resolveRecordLocked(screenId) ?: return
            target.pulseUntil = SystemClock.uptimeMillis() + safeDuration
            target.source.setHighQuality(true)
            target.pulseJob?.cancel()
            target.pulseJob = scope.launch {
                delay(safeDuration)
                synchronized(lock) {
                    if (records[target.displayId] === target) refreshQualityLocked(target)
                }
            }
        }
    }

    private fun ensureOpenToken(token: Long) {
        val alive = synchronized(lock) { token in pendingTokens }
        if (!alive) throw OpenAbortedException()
    }

    private fun resolveRecordLocked(screenId: Int?): SessionRecord? {
        if (screenId != null) return records[screenId]
        return records[activeId] ?: records.values.maxByOrNull { it.lastActiveAt }
    }

    private fun publishLocked() {
        val ordered = records.values.toList()
        val active = records[activeId] ?: ordered.lastOrNull()?.also { activeId = it.displayId }
        val pending = pendingTokens.size
        val phase = when {
            active != null -> VirtualDisplayPhase.RUNNING
            pending > 0 -> VirtualDisplayPhase.PREPARING
            lastError != null -> VirtualDisplayPhase.ERROR
            else -> VirtualDisplayPhase.IDLE
        }
        _state.value = VirtualDisplayState(
            phase = phase,
            displayId = active?.displayId ?: -1,
            packageName = active?.packageName,
            appLabel = active?.appLabel,
            metrics = active?.metrics,
            error = lastError,
            sessions = ordered.map { it.toSession() },
            pendingOpens = pending,
            maxSessions = currentMaxSessionsLocked(),
        )
        syncMirrorLocked()
        records.values.forEach { refreshQualityLocked(it) }
    }

    /** 旧单屏 `frames` 流：始终镜像当前活跃会话的预览帧。 */
    private fun syncMirrorLocked() {
        val source = records[activeId]?.source
        if (source === mirrorSource) return
        mirrorSource = source
        mirrorJob?.cancel()
        mirrorJob = null
        _frames.value = source?.latestFrame()
        if (source != null) {
            mirrorJob = scope.launch {
                source.frames.collect { frame ->
                    if (mirrorSource === source) _frames.value = frame
                }
            }
        }
    }

    private fun syncHub() {
        val anyRunning = synchronized(lock) { records.isNotEmpty() }
        AgentControlHub.setVirtualScreenActive(anyRunning)
    }

    /** 释放一块 display 及其 ImageReader；source 为空表示只可能释放 display。 */
    private suspend fun releaseSource(displayId: Int, source: VirtualDisplayFrames?, ctrl: VirtualDisplayController?) {
        withContext(Dispatchers.IO) {
            runCatching { ctrl?.release(displayId) }
                .onFailure { Log.w(TAG, "releaseDisplay($displayId) failed", it) }
        }
        if (source != null) runCatching { source.release() }
    }

    /** 释放单个会话的显示与 ImageReader；调用方负责先从 [records] 移除并更新状态。 */
    private suspend fun releaseSession(rec: SessionRecord, ctrl: VirtualDisplayController?) {
        releaseSource(rec.displayId, rec.source, ctrl)
    }

    /**
     * 打开一个虚拟屏会话。默认对同一个包名幂等：已有一块屏在跑这个应用时直接把那块屏设为当前并返回；
     * [forceNew] = true 才强制再开一块同应用的新屏（仍受 maxSessions 限制）。
     * 新会话成功后自动成为当前屏，并触发通知（AgentControlHub/2011）。
     */
    suspend fun openScreen(
        packageName: String,
        appLabel: String? = null,
        metrics: VirtualDisplayMetrics? = null,
        forceNew: Boolean = false,
    ): Result<VirtualScreenSession> {
        val context = requireContext()
        if (!forceNew) {
            val existing = synchronized(lock) { records.values.firstOrNull { it.packageName == packageName } }
            if (existing != null) {
                selectSession(existing.displayId)
                pulseHighQuality(durationMs = 2000L, screenId = existing.displayId)
                return Result.success(existing.toSession())
            }
        }
        val effectiveMetrics = metrics ?: defaultMetrics(context)
        val startedAt = SystemClock.uptimeMillis()
        val maxSessions = VirtualScreenSettings.maxSessions(context)
        var token = 0L
        var ctrlRef: VirtualDisplayController? = null
        synchronized(lock) {
            val pendingCount = pendingTokens.size
            if (records.size + pendingCount >= maxSessions) {
                val names = records.values.joinToString("、") { it.appLabel ?: it.packageName ?: "#${it.displayId}" }
                return Result.failure(
                    IllegalStateException(
                        "最多同时运行 $maxSessions 个虚拟屏（当前：${names.ifBlank { "正在创建" }}）。" +
                            "请先用 virtual_screen_list 查看并用 virtual_screen_close 关闭不需要的屏，" +
                            "或在「设置 → 虚拟屏」提高上限。"
                    )
                )
            }
            token = nextOpenToken++
            pendingTokens += token
            inFlightOpens++
            lastError = null
            ctrlRef = controller ?: VirtualDisplayController(context.applicationContext).also { controller = it }
            publishLocked()
        }
        val ctrl = ctrlRef ?: return Result.failure(IllegalStateException("虚拟屏控制器不可用"))

        var source: VirtualDisplayFrames? = null
        var session: VirtualScreenSession? = null
        try {
            ensureOpenToken(token)
            when (ctrl.prepare()) {
                VirtualDisplayPrepare.NO_SHIZUKU -> throw IllegalStateException("虚拟屏需要 Shizuku 或 Sui 正在运行并已授权")
                VirtualDisplayPrepare.PERMISSION_NEEDED -> throw IllegalStateException("需要 Shizuku 授权：请在弹窗中允许后重试")
                VirtualDisplayPrepare.FAILED -> throw IllegalStateException("无法连接 Shizuku 虚拟屏服务")
                VirtualDisplayPrepare.READY -> Unit
            }
            ensureOpenToken(token)
            val opened = VirtualDisplayFrames.open(ctrl, effectiveMetrics.width, effectiveMetrics.height, effectiveMetrics.dpi)
                ?: throw IllegalStateException("系统拒绝创建虚拟屏（可能不支持此机型或资源不足）")
            source = opened
            ensureOpenToken(token)
            when (val start = ctrl.startApp(opened.displayId, packageName)) {
                StartVirtualAppResult.Ok -> Unit
                StartVirtualAppResult.InUseOnMain -> throw IllegalStateException("该应用正显示在主屏；请先切到主屏桌面或换一个应用，虚拟屏不会把正在看的应用拉走")
                StartVirtualAppResult.NotFound -> throw IllegalStateException("找不到该应用")
                is StartVirtualAppResult.Failed -> throw IllegalStateException(start.message)
            }
            ensureOpenToken(token)
            session = synchronized(lock) {
                if (token !in pendingTokens) {
                    null
                } else {
                    pendingTokens.remove(token)
                    if (inFlightOpens > 0) inFlightOpens--
                    val now = SystemClock.uptimeMillis()
                    val rec = SessionRecord(opened, packageName, appLabel, effectiveMetrics, startedAt, now)
                    records[opened.displayId] = rec
                    activeId = opened.displayId
                    lastError = null
                    publishLocked()
                    rec.toSession()
                }
            }
        } catch (e: CancellationException) {
            withContext(NonCancellable) { abortOpen(token, source, ctrl, error = null, raw = e) }
            throw e
        } catch (e: Throwable) {
            abortOpen(token, source, ctrl, error = e.message ?: "虚拟屏启动失败", raw = e)
            return Result.failure(e)
        }

        val live = session
        if (live == null) {
            // stopAll 恰好发生在启动成功的瞬间：把刚建好的 display/ImageReader 释放掉。
            withContext(NonCancellable) { abortOpen(token, source, ctrl, error = null, raw = null) }
            return Result.failure(IllegalStateException("虚拟屏已停止"))
        }
        // 会话已注册，以下只是通知/日志，任何异常都不能再走失败回收。
        runCatching { syncHub() }
        runCatching { appContext?.let { AgentControlService.start(it) } }
        runCatching { pulseHighQuality(durationMs = 2000L, screenId = live.displayId) }
        Log.i(
            TAG,
            "openScreen ok: total=${SystemClock.uptimeMillis() - startedAt}ms " +
                "size=${effectiveMetrics.width}x${effectiveMetrics.height}@${effectiveMetrics.dpi}dpi displayId=${live.displayId}",
        )
        return Result.success(live)
    }

    /** 兼容旧单屏 API：返回 Result<Unit>，语义同 [openScreen]（默认同包名复用已有屏）。 */
    suspend fun openApp(
        packageName: String,
        appLabel: String? = null,
        metrics: VirtualDisplayMetrics? = null,
        forceNew: Boolean = false,
    ): Result<Unit> = openScreen(packageName, appLabel, metrics, forceNew).map { }

    private suspend fun abortOpen(
        token: Long,
        source: VirtualDisplayFrames?,
        ctrl: VirtualDisplayController,
        error: String?,
        raw: Throwable?,
    ) {
        var needClose: VirtualDisplayController? = null
        synchronized(lock) {
            val wasPending = pendingTokens.remove(token)
            if (inFlightOpens > 0) inFlightOpens--
            if (wasPending) lastError = error ?: "虚拟屏启动失败"
            publishLocked()
            if (records.isEmpty() && pendingTokens.isEmpty() && inFlightOpens == 0 && controller === ctrl) {
                needClose = controller
                controller = null
            }
        }
        if (source != null) {
            releaseSource(source.displayId, source, ctrl)
        }
        if (raw != null) Log.w(TAG, "openScreen failed", raw)
        syncHub()
        needClose?.let { toClose ->
            withContext(Dispatchers.IO) { runCatching { toClose.close() } }
        }
    }

    /** 停止全部虚拟屏（并取消尚未创建完成的会话）。旧单屏 `stop()` 的兼容入口。 */
    suspend fun stopAll() {
        var toRelease: List<SessionRecord> = emptyList()
        var ctrl: VirtualDisplayController? = null
        var closeAfter: VirtualDisplayController? = null
        synchronized(lock) {
            pendingTokens.clear()
            toRelease = records.values.toList()
            records.clear()
            activeId = -1
            lastError = null
            toRelease.forEach {
                it.pulseJob?.cancel()
                it.pulseJob = null
            }
            ctrl = controller
            publishLocked()
            if (inFlightOpens == 0 && controller === ctrl) {
                closeAfter = controller
                controller = null
            }
        }
        if (toRelease.isNotEmpty() || closeAfter != null) {
            withContext(Dispatchers.IO) {
                toRelease.forEach { rec ->
                    runCatching { ctrl?.release(rec.displayId) }
                        .onFailure { Log.w(TAG, "releaseDisplay(${rec.displayId}) failed", it) }
                }
                runCatching { closeAfter?.close() }
            }
        }
        toRelease.forEach { runCatching { it.source.release() } }
        syncHub()
    }

    /** 兼容旧单屏 API：停止所有会话。 */
    suspend fun stop() = stopAll()

    /** 停止指定会话，返回是否确实移除了一个会话；停止当前屏后自动切到最近活跃的剩余屏。 */
    suspend fun stopSession(displayId: Int): Boolean {
        var rec: SessionRecord? = null
        var ctrl: VirtualDisplayController? = null
        var closeAfter: VirtualDisplayController? = null
        synchronized(lock) {
            rec = records.remove(displayId) ?: return false
            rec.pulseJob?.cancel()
            rec.pulseJob = null
            if (activeId == displayId) {
                activeId = records.values.maxByOrNull { it.lastActiveAt }?.displayId ?: -1
            }
            lastError = null
            ctrl = controller
            publishLocked()
            if (records.isEmpty() && pendingTokens.isEmpty() && inFlightOpens == 0 && controller === ctrl) {
                closeAfter = controller
                controller = null
            }
        }
        val sessionRec = rec ?: return false
        releaseSession(sessionRec, ctrl)
        syncHub()
        closeAfter?.let { toClose ->
            withContext(Dispatchers.IO) { runCatching { toClose.close() } }
        }
        return true
    }

    /** 停止“当前屏”（[screenId] 为空时取 state.displayId）。 */
    suspend fun stopCurrent(): Boolean {
        val id = synchronized(lock) { records[activeId]?.displayId ?: -1 }
        return if (id > 0) stopSession(id) else false
    }

    /** 关闭指定会话；[screenId] 为空时关闭当前屏。 */
    suspend fun closeScreen(screenId: Int? = null): Boolean =
        if (screenId != null) stopSession(screenId) else stopCurrent()

    fun clearError() {
        synchronized(lock) {
            lastError = null
            publishLocked()
        }
    }

    /** 切换“当前屏”（不传 screen_id 的 AI 调用作用于它）。返回该屏是否存在。 */
    fun selectSession(displayId: Int): Boolean {
        synchronized(lock) {
            val rec = records[displayId] ?: return false
            rec.lastActiveAt = SystemClock.uptimeMillis()
            if (activeId != displayId) {
                activeId = displayId
                publishLocked()
            }
            return true
        }
    }

    /** 当前活跃会话（state.displayId 对应的那个）。 */
    fun activeSession(): VirtualScreenSession? {
        val snapshot = _state.value
        return snapshot.sessions.firstOrNull { it.displayId == snapshot.displayId }
    }

    /** 当前所有会话（创建顺序）。 */
    fun sessions(): List<VirtualScreenSession> = _state.value.sessions

    /**
     * 向指定虚拟屏注入触摸；[screenId] 为空时作用于当前/最近活跃屏。
     * 坐标必须是该虚拟屏的像素坐标；时间戳基统一为 `SystemClock.uptimeMillis()`。
     */
    fun injectTouch(
        x: Float,
        y: Float,
        action: Int,
        downTime: Long = 0L,
        eventTime: Long = SystemClock.uptimeMillis(),
        metaState: Int = 0,
        source: Int = InputDevice.SOURCE_TOUCHSCREEN,
        screenId: Int? = null,
    ): Boolean {
        val rec = synchronized(lock) { resolveRecordLocked(screenId) } ?: return false
        val ctrl = synchronized(lock) { controller } ?: return false
        val now = SystemClock.uptimeMillis()
        val down = if (downTime == 0L) now else downTime
        val eventAt = if (eventTime in 1..now) eventTime else now
        val event = MotionEvent.obtain(down, eventAt, action, x, y, metaState)
        event.source = source
        val ok = ctrl.injectTouch(rec.displayId, event)
        runCatching { event.recycle() }
        return ok
    }

    /** One-finger drag from (x1,y1) to (x2,y2) in virtual-screen pixels. */
    fun swipe(
        x1: Float,
        y1: Float,
        x2: Float,
        y2: Float,
        durationMs: Long = 300L,
        screenId: Int? = null,
    ): Boolean {
        val targetId = synchronized(lock) { resolveRecordLocked(screenId)?.displayId } ?: return false
        if (synchronized(lock) { controller } == null) return false
        val duration = durationMs.coerceIn(50L, 10_000L)
        val steps = (duration / 16).coerceIn(2, 60).toInt()
        val downTime = SystemClock.uptimeMillis()
        val startAt = downTime
        var ok = false
        for (i in 0..steps) {
            val targetAt = startAt + duration * i / steps
            val wait = targetAt - SystemClock.uptimeMillis()
            if (wait > 0) runCatching { Thread.sleep(wait) }
            if (i > 0 && synchronized(lock) { records[targetId] == null }) break
            val t = i.toFloat() / steps
            val x = x1 + (x2 - x1) * t
            val y = y1 + (y2 - y1) * t
            val action = when (i) {
                0 -> MotionEvent.ACTION_DOWN
                steps -> MotionEvent.ACTION_UP
                else -> MotionEvent.ACTION_MOVE
            }
            val sent = injectTouch(
                x = x,
                y = y,
                action = action,
                downTime = downTime,
                eventTime = SystemClock.uptimeMillis(),
                screenId = targetId,
            )
            ok = sent || ok
            if (!sent && i == 0) break
        }
        return ok
    }

    /** Latest preview frame of the target (default: active) session. Callers must not recycle it. */
    fun latestFrame(screenId: Int? = null): Bitmap? =
        synchronized(lock) { resolveRecordLocked(screenId)?.source }?.latestFrame()

    /** AI 截图：默认缩到 1200px 宽、JPEG 88 质量，保持清晰度同时控制大小。 */
    fun screenshotJpeg(maxWidth: Int = 1200, quality: Int = 88, screenId: Int? = null): ByteArray? {
        val bitmap = latestFrame(screenId) ?: return null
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
    fun mapPreviewTouch(
        bitmapWidth: Int,
        bitmapHeight: Int,
        viewWidth: Int,
        viewHeight: Int,
        x: Float,
        y: Float,
        screenId: Int? = null,
    ): Pair<Float, Float>? {
        val m = synchronized(lock) { resolveRecordLocked(screenId)?.metrics } ?: return null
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
