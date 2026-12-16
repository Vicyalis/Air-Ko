package me.rerere.rikkahub.agentcontrol

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.provider.Settings
import android.util.Log
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import me.rerere.rikkahub.R
import me.rerere.rikkahub.RouteActivity
import me.rerere.rikkahub.agentcontrol.AgentControlHub.State
import me.rerere.rikkahub.data.datastore.SettingsStore
import kotlin.math.max

/**
 * One persistent control surface for everything the agent is doing:
 * - an ongoing notification with "virtual screen" + "force stop" actions;
 * - a system-wide capsule at the top of the screen (SYSTEM_ALERT_WINDOW) that expands into a
 *   control panel when tapped;
 * - a non-interactive mouse-pointer overlay for the physical screen (agent pointer).
 *
 * The actual virtual-screen preview is [me.rerere.rikkahub.ui.pages.virtualscreen.VirtualScreenPage];
 * opening it is just an Intent to RouteActivity, so the notification can open it from anywhere.
 * Starting the service is idempotent; it stops itself a few seconds after all activity ends.
 */
class AgentControlService : Service() {
    companion object {
        const val ACTION_OPEN_VIRTUAL_SCREEN = "me.rerere.rikkahub.action.OPEN_VIRTUAL_SCREEN"
        private const val ACTION_FORCE_STOP = "me.rerere.rikkahub.action.FORCE_STOP_AGENT"
        private const val ACTION_SERVICE_START = "me.rerere.rikkahub.action.AGENT_CONTROL_SERVICE_START"
        const val CHANNEL_ID = "agent_control"
        const val NOTIFICATION_ID = 2011

        fun start(context: Context) {
            val app = context.applicationContext
            runCatching {
                ContextCompat.startForegroundService(app, Intent(app, AgentControlService::class.java).setAction(ACTION_SERVICE_START))
            }
        }

        fun stop(context: Context) {
            runCatching { context.applicationContext.stopService(Intent(context.applicationContext, AgentControlService::class.java)) }
        }

        fun openVirtualScreen(context: Context) {
            val intent = Intent(context, RouteActivity::class.java).apply {
                action = ACTION_OPEN_VIRTUAL_SCREEN
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            }
            runCatching { context.startActivity(intent) }
        }

        fun openApp(context: Context) {
            val launch = context.packageManager.getLaunchIntentForPackage(context.packageName)
            if (launch != null) {
                launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                runCatching { context.startActivity(launch) }
            } else {
                runCatching {
                    context.startActivity(Intent(context, RouteActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP))
                }
            }
        }

        private fun pendingOpenVirtual(context: Context): PendingIntent = PendingIntent.getActivity(
            context,
            2011,
            Intent(context, RouteActivity::class.java).apply {
                action = ACTION_OPEN_VIRTUAL_SCREEN
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        private fun pendingForceStop(context: Context): PendingIntent = PendingIntent.getService(
            context,
            2012,
            Intent(context, AgentControlService::class.java).setAction(ACTION_FORCE_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        private fun pendingOpenApp(context: Context): PendingIntent {
            val launch = context.packageManager.getLaunchIntentForPackage(context.packageName)
                ?: Intent(context, RouteActivity::class.java)
            launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            return PendingIntent.getActivity(context, 2013, launch, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var windowManager: WindowManager
    private var islandView: AgentIslandView? = null
    private var pointerOverlay: PointerOverlayView? = null
    private var wasActive = false
    private var stopScheduled = false
    private var wakeLock: PowerManager.WakeLock? = null
    private var screenReceiverRegistered = false
    private val screenOffReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action != Intent.ACTION_SCREEN_OFF) return
            val power = runCatching {
                org.koin.core.context.GlobalContext.get().get<SettingsStore>().settingsFlow.value.agentPower
            }.getOrNull() ?: return
            // 用户明确关闭"熄屏/切后台后继续运行"时，熄屏即强制停止当前 Agent；
            // 开启时由前台服务 + 可选 partial wake lock 继续执行。
            if (!power.allowBackgroundRunAfterScreenOff && AgentControlHub.state.value.runActive) {
                AgentControlHub.requestStop()
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        windowManager = getSystemService(WindowManager::class.java)
        runCatching {
            val filter = IntentFilter(Intent.ACTION_SCREEN_OFF)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                registerReceiver(screenOffReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
            } else {
                @Suppress("DEPRECATION")
                registerReceiver(screenOffReceiver, filter)
            }
            screenReceiverRegistered = true
        }.onFailure { Log.w("AirKoAgent", "register screen receiver failed", it) }
        ensureChannel()
        startForegroundCompat(buildNotification(AgentControlHub.state.value))
        scope.launch {
            AgentControlHub.state.collect { state ->
                updateNotification(state)
                updateSurfaces(state)
                updateWakeLock(state)
            }
        }
        scope.launch {
            AgentPointer.state.collect { pointer -> updatePointer(pointer) }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_FORCE_STOP) {
            AgentControlHub.requestStop()
            updateNotification(AgentControlHub.state.value.copy(waitingApproval = false))
        }
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        scope.cancel()
        if (screenReceiverRegistered) {
            runCatching { unregisterReceiver(screenOffReceiver) }
            screenReceiverRegistered = false
        }
        removeViews()
        releaseWakeLock()
        stopForeground(STOP_FOREGROUND_REMOVE)
        super.onDestroy()
    }

    private fun ensureChannel() {
        val nm = getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CHANNEL_ID) == null) {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "Air-Ko 实时控制", NotificationManager.IMPORTANCE_LOW).apply {
                    description = "显示 Air-Ko 的 Agent 运行状态、虚拟屏与敏感权限提醒，可随时强制打断"
                    setShowBadge(false)
                    lockscreenVisibility = Notification.VISIBILITY_PUBLIC
                }
            )
        }
    }

    private fun startForegroundCompat(notification: Notification) {
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
        } else 0
        ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, type)
    }

    private fun buildNotification(state: State): Notification {
        val caps = state.sensitiveCapabilities
        val title = when {
            caps.isNotEmpty() -> "Air-Ko 正在使用敏感能力：${caps.joinToString(" · ")}"
            state.waitingApproval -> "Air-Ko 正在等待你的确认"
            state.runActive -> "Air-Ko 正在工作"
            state.virtualScreenActive -> "虚拟屏运行中"
            state.proposalPending -> "Air-Ko 想和你聊聊"
            else -> "Air-Ko 实时控制"
        }
        val text = buildString {
            state.activeRunLabel?.takeIf { it.isNotBlank() }?.let { append(it) }
            if (state.activeSubagents > 0) {
                if (isNotEmpty()) append(" · ")
                append("子智能体 ${state.activeSubagents} 个运行中")
                if (state.backgroundSubagents > 0) append("（后台 ${state.backgroundSubagents}）")
            }
            if (state.backgroundTasks > 0) {
                if (isNotEmpty()) append(" · ")
                append("后台任务 ${state.backgroundTasks}")
            }
            if (state.virtualScreenActive) {
                if (isNotEmpty()) append(" · ")
                append("虚拟屏运行中")
            }
            if (isEmpty()) append("点击查看控制与敏感权限状态")
        }
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_airko)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .setContentIntent(pendingOpenApp(this))
            .addAction(0, "虚拟屏", pendingOpenVirtual(this))
            .addAction(0, if (state.runActive || state.activeSubagents > 0) "强制打断" else "打开 Air-Ko", if (state.runActive || state.activeSubagents > 0) pendingForceStop(this) else pendingOpenApp(this))
            .build()
    }

    private fun updateNotification(state: State) {
        val nm = getSystemService(NotificationManager::class.java)
        nm.notify(NOTIFICATION_ID, buildNotification(state))
    }

    private fun updateSurfaces(state: State) {
        val active = state.runActive || state.activeSubagents > 0 || state.virtualScreenActive || state.sensitiveCapabilities.isNotEmpty() || state.proposalPending || state.waitingApproval
        if (active) {
            wasActive = true
            stopScheduled = false
            if (Settings.canDrawOverlays(this)) {
                if (islandView == null) addIsland()
                islandView?.render(state)
            }
        } else {
            removeIsland()
            if (wasActive && !stopScheduled) {
                stopScheduled = true
                scope.launch {
                    kotlinx.coroutines.delay(2500)
                    val current = AgentControlHub.state.value
                    if (!current.runActive && current.activeSubagents == 0 && !current.virtualScreenActive && current.sensitiveCapabilities.isEmpty() && !current.proposalPending && !current.waitingApproval) {
                        stopSelf()
                    } else {
                        stopScheduled = false
                    }
                }
            }
        }
    }

    private fun addIsland() {
        val view = AgentIslandView(
            context = this,
            onOpenVirtual = {
                openVirtualScreen(this)
                viewCollapse()
            },
            onOpenApp = {
                openApp(this)
                viewCollapse()
            },
            onStop = {
                AgentControlHub.requestStop()
                islandView?.render(AgentControlHub.state.value.copy(runActive = false, activeRunLabel = "正在停止…"))
            },
        )
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            y = dp(8)
        }
        runCatching { windowManager.addView(view, params) }
            .onSuccess { islandView = view }
            .onFailure { islandView = null }
    }

    private fun viewCollapse() {
        islandView?.collapse()
    }

    private fun removeIsland() {
        islandView?.let { runCatching { windowManager.removeView(it) } }
        islandView = null
    }

    private fun updatePointer(pointer: AgentPointer.State) {
        val show = pointer.visible && pointer.target == "main" && Settings.canDrawOverlays(this)
        if (!show) {
            pointerOverlay?.let { runCatching { windowManager.removeView(it) } }
            pointerOverlay = null
            return
        }
        if (pointerOverlay == null) {
            val view = PointerOverlayView(this)
            val params = WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                    WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT,
            ).apply { gravity = Gravity.TOP or Gravity.START }
            runCatching { windowManager.addView(view, params) }.onSuccess { pointerOverlay = view }
        }
        pointerOverlay?.render(pointer)
    }

    private fun removeViews() {
        removeIsland()
        pointerOverlay?.let { runCatching { windowManager.removeView(it) } }
        pointerOverlay = null
    }

    /**
     * Partial wake lock is opt-in per user setting (Agent power). It is only held while an
     * agent run/subagent is active and the user allows background continuation; releasing it
     * as soon as activity ends keeps idle battery use untouched.
     */
    private fun updateWakeLock(state: State) {
        val settings = runCatching {
            org.koin.core.context.GlobalContext.get().get<SettingsStore>().settingsFlow.value.agentPower
        }.getOrNull() ?: return
        val active = state.runActive || state.activeSubagents > 0
        val want = active && settings.allowBackgroundRunAfterScreenOff && settings.holdWakeLockWhileRunning
        if (want && wakeLock == null) {
            runCatching {
                val pm = getSystemService(PowerManager::class.java)
                wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "AirKo:agent-run").apply {
                    setReferenceCounted(false)
                    acquire(6 * 60 * 60 * 1000L) // safety cap: 6h, reacquire refreshed on each state change
                }
            }.onFailure { Log.w("AirKoAgent", "wake lock failed", it) }
        } else if (!want && wakeLock != null) {
            releaseWakeLock()
        }
    }

    private fun releaseWakeLock() {
        runCatching { wakeLock?.takeIf { it.isHeld }?.release() }
        wakeLock = null
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
}

private class AgentIslandView(
    context: Context,
    private val onOpenVirtual: () -> Unit,
    private val onOpenApp: () -> Unit,
    private val onStop: () -> Unit,
) : FrameLayout(context) {
    private val pill: LinearLayout
    private val pillText: TextView
    private val dot: View
    private val panel: LinearLayout
    private val status: TextView
    private val stopButton: Button
    private val openVirtualButton: Button
    private var expanded = false
    private var lastState: State? = null

    init {
        setPadding(dp(6), dp(4), dp(6), dp(4))
        val root = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL }
        addView(root)

        pill = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(14), dp(8), dp(18), dp(8))
            background = rounded(Color.parseColor("#E61B1B1F"), 999f)
            elevation = dp(6).toFloat()
            setOnClickListener { toggle() }
        }
        dot = View(context).apply {
            background = rounded(Color.parseColor("#38D39F"), 999f)
            layoutParams = LinearLayout.LayoutParams(dp(10), dp(10))
        }
        pillText = TextView(context).apply {
            setTextColor(Color.WHITE)
            textSize = 13f
            typeface = Typeface.DEFAULT_BOLD
            maxLines = 1
            setPadding(dp(9), 0, 0, 0)
        }
        pill.addView(dot)
        pill.addView(pillText)
        root.addView(pill)

        panel = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(12), dp(14), dp(12))
            background = rounded(Color.parseColor("#F21B1B1F"), 22f)
            elevation = dp(10).toFloat()
            visibility = GONE
            layoutParams = LinearLayout.LayoutParams(dp(272), LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(6)
            }
        }
        status = TextView(context).apply {
            setTextColor(Color.WHITE)
            textSize = 13f
            setPadding(0, 0, 0, dp(10))
            maxLines = 5
        }
        panel.addView(status)
        val row1 = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        openVirtualButton = button("虚拟屏", Color.parseColor("#3A3A44"), Color.WHITE) { onOpenVirtual() }
        val openAppButton = button("打开 Air-Ko", Color.parseColor("#3A3A44"), Color.WHITE) { onOpenApp() }
        row1.addView(openVirtualButton)
        row1.addView(openAppButton)
        panel.addView(row1)
        stopButton = button("强制打断 AI", Color.parseColor("#8B2E3A"), Color.WHITE) { onStop() }
        stopButton.layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        ).apply { topMargin = dp(8) }
        panel.addView(stopButton)
        root.addView(panel)
    }

    fun render(state: State) {
        lastState = state
        val caps = state.sensitiveCapabilities
        val parts = mutableListOf<String>()
        if (state.runActive) parts += if (state.waitingApproval) "等待确认" else "工作中"
        if (state.virtualScreenActive) parts += "虚拟屏"
        if (state.activeSubagents > 0) parts += "子智能体 ${state.activeSubagents}"
        if (state.backgroundSubagents > 0) parts += "后台 ${state.backgroundSubagents}"
        if (state.backgroundTasks > 0) parts += "任务 ${state.backgroundTasks}"
        if (caps.isNotEmpty()) parts += "权限: ${caps.joinToString("/")}"
        pillText.text = if (parts.isEmpty()) "Air-Ko" else parts.joinToString(" · ")
        dot.background = rounded(
            when {
                caps.isNotEmpty() -> Color.parseColor("#F0A030")
                state.waitingApproval -> Color.parseColor("#F0C030")
                else -> Color.parseColor("#38D39F")
            },
            999f,
        )
        stopButton.text = if (state.runActive || state.activeSubagents > 0) "强制打断 AI" else "关闭提示"
        if (expanded) refreshPanel()
    }

    private fun refreshPanel() {
        val state = lastState ?: return
        status.text = buildString {
            append("状态：")
            append(
                when {
                    state.waitingApproval -> "等待你的工具审批"
                    state.runActive -> "Agent 正在运行"
                    state.virtualScreenActive -> "虚拟屏在后台运行"
                    else -> "空闲"
                }
            )
            state.activeRunLabel?.takeIf { it.isNotBlank() }?.let { append("\n任务：").append(it) }
            if (state.activeSubagents > 0 || state.backgroundSubagents > 0) {
                append("\n子智能体：${state.activeSubagents} 个调用中")
                if (state.backgroundSubagents > 0) append("，${state.backgroundSubagents} 个后台运行")
            }
            if (state.backgroundTasks > 0) append("\n后台任务：${state.backgroundTasks} 个")
            if (state.sensitiveCapabilities.isNotEmpty()) append("\n敏感权限：${state.sensitiveCapabilities.joinToString("、")}")
            if (state.virtualScreenActive) append("\n虚拟屏正在后台运行，主屏不受影响")
            append("\n直接触摸虚拟屏不会打断 AI；只有“强制打断”会停止当前任务。")
        }
    }

    private fun toggle() {
        expanded = !expanded
        panel.visibility = if (expanded) VISIBLE else GONE
        if (expanded) refreshPanel()
    }

    fun collapse() {
        expanded = false
        panel.visibility = GONE
    }

    private fun button(text: String, bg: Int, fg: Int, onClick: () -> Unit): Button =
        Button(context).apply {
            this.text = text
            setTextColor(fg)
            textSize = 12f
            isAllCaps = false
            minHeight = 0
            minimumHeight = 0
            setPadding(dp(10), dp(4), dp(10), dp(4))
            background = rounded(bg, 14f)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = dp(4)
            }
            setOnClickListener { onClick() }
        }

    private fun rounded(color: Int, radiusDp: Float): GradientDrawable = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        setColor(color)
        cornerRadius = radiusDp * resources.displayMetrics.density
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()
}

private class PointerOverlayView(context: Context) : View(context) {
    private var arrowX = -1f
    private var arrowY = -1f
    private var label: String? = null
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.BLACK
        style = Paint.Style.STROKE
        strokeWidth = 2.2f * resources.displayMetrics.density
    }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = 12f * resources.displayMetrics.scaledDensity
        typeface = Typeface.DEFAULT_BOLD
        setShadowLayer(4f, 0f, 0f, Color.BLACK)
    }

    fun render(pointer: AgentPointer.State) {
        val metrics = resources.displayMetrics
        arrowX = pointer.x * metrics.widthPixels
        arrowY = pointer.y * metrics.heightPixels
        label = pointer.label
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (arrowX < 0) return
        val s = resources.displayMetrics.density
        val p = Path().apply {
            moveTo(arrowX, arrowY)
            lineTo(arrowX + 18f * s, arrowY + 13f * s)
            lineTo(arrowX + 10f * s, arrowY + 15f * s)
            lineTo(arrowX + 15f * s, arrowY + 26f * s)
            lineTo(arrowX + 10f * s, arrowY + 28f * s)
            lineTo(arrowX + 5f * s, arrowY + 17f * s)
            lineTo(arrowX, arrowY + 25f * s)
            close()
        }
        canvas.drawPath(p, fill)
        canvas.drawPath(p, stroke)
        label?.let { canvas.drawText(it, arrowX + 24f * s, arrowY + 36f * s, textPaint) }
    }

    // Keep this overlay touch-through regardless of system flags.
    override fun onTouchEvent(event: MotionEvent?): Boolean = false
}
