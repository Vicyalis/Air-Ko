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
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.os.PowerManager
import android.provider.Settings
import android.util.Log
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.core.graphics.drawable.IconCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import me.rerere.rikkahub.R
import me.rerere.rikkahub.RouteActivity
import me.rerere.rikkahub.agentcontrol.AgentControlHub.State
import me.rerere.rikkahub.data.datastore.SettingsStore

/**
 * One persistent control surface for everything the agent is doing:
 * - an ongoing **Android 16 Live Update** notification (progress style + shortCriticalText +
 *   requestPromotedOngoing). ColorOS 16/17 promotes it into the real system "流体云" capsule/card;
 *   on other systems it is a normal ongoing notification with the same actions;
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
        const val CHANNEL_ID = "agent_live_updates_v2"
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

        private fun pendingOpenActive(context: Context, conversationId: String?): PendingIntent {
            val intent = Intent(context, RouteActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                if (!conversationId.isNullOrBlank()) putExtra("conversationId", conversationId)
            }
            return PendingIntent.getActivity(
                context,
                2014,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
        }

        private fun pendingOpenApp(context: Context): PendingIntent {
            val launch = context.packageManager.getLaunchIntentForPackage(context.packageName)
                ?: Intent(context, RouteActivity::class.java)
            launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            return PendingIntent.getActivity(context, 2013, launch, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var windowManager: WindowManager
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
        // 旧实验渠道（low importance / 旧 id）清掉，避免用户仍看到旧通知或旧排名。
        listOf("agent_control", "agent_live_updates").forEach { old ->
            runCatching { if (nm.getNotificationChannel(old) != null) nm.deleteNotificationChannel(old) }
        }
        if (nm.getNotificationChannel(CHANNEL_ID) == null) {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "Air-Ko 实时任务（流体云）", NotificationManager.IMPORTANCE_DEFAULT).apply {
                    description = "以 Android 16 Live Update 显示 Air-Ko 的运行状态/虚拟屏/通话，可在系统胶囊与通知卡片中查看、打开虚拟屏或强制打断"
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
        val running = state.runActive || state.activeSubagents > 0 || state.waitingApproval
        val assistantName = state.activeRunLabel?.takeIf { it.isNotBlank() }
        val statusParts = buildList {
            if (running) {
                state.progressTitle?.takeIf { it.isNotBlank() }?.let { add(it) }
                if (state.waitingApproval) add("等待你的确认")
                if (state.activeSubagents > 0) {
                    add("子智能体 ${state.activeSubagents} 个" + (if (state.backgroundSubagents > 0) "（后台 ${state.backgroundSubagents}）" else ""))
                }
            }
            if (state.virtualScreenActive) add("虚拟屏运行中")
            if (state.microphoneActive) add("麦克风使用中")
            if (state.cameraActive) add("摄像头使用中")
            if (state.deviceControlActive) add("屏幕控制中")
            if (state.backgroundTasks > 0) add("后台任务 ${state.backgroundTasks}")
        }.distinct()
        val statusLine = statusParts.joinToString(" · ")
        val title = if (running) {
            // 沿用原 ChatNotificationManager 的卡片形态：标题是助手名，subText 是阶段/工具。
            assistantName ?: "Air-Ko 正在工作"
        } else {
            when {
                state.virtualScreenActive -> "虚拟屏运行中"
                state.microphoneActive || state.cameraActive -> "Air-Ko 正在通话"
                caps.isNotEmpty() -> "Air-Ko 正在使用敏感能力：${caps.joinToString(" · ")}"
                state.proposalPending -> "Air-Ko 想和你聊聊"
                else -> "Air-Ko 实时控制"
            }
        }
        val detail = state.progressDetail?.takeIf { it.isNotBlank() && running }?.take(220)
        val text = if (running) {
            detail ?: statusLine.ifEmpty { "正在工作" }
        } else if (state.virtualScreenActive) {
            "虚拟屏正在后台运行，主屏不受影响"
        } else if (state.microphoneActive || state.cameraActive) {
            "麦克风/摄像头使用中"
        } else {
            "点击查看控制与敏感权限状态"
        }
        // ColorOS 16/17 通过 Android 16 Live Updates 把符合条件的 ongoing 通知提升为系统「流体云」
        // 胶囊/卡片；状态栏胶囊文本单独由 shortCriticalText 提供（ColorOS 只认这个字段）。
        val chipText = when {
            state.waitingApproval -> "待确认"
            state.microphoneActive || state.cameraActive -> "通话中"
            running -> state.progressChip?.takeIf { it.isNotBlank() }?.take(7) ?: "处理中"
            state.virtualScreenActive -> "虚拟屏"
            state.activeSubagents > 0 -> "子智能体"
            caps.isNotEmpty() -> "使用中"
            else -> "Air-Ko"
        }
        val accent = 0xFF4F7CFF.toInt()
        val progressStyle = NotificationCompat.ProgressStyle()
            .setProgressTrackerIcon(IconCompat.createWithResource(this, R.drawable.ic_stat_airko))
            .setProgressIndeterminate(true)
            .addProgressSegment(NotificationCompat.ProgressStyle.Segment(1000).setColor(accent))
        // 尊重原有「生成消息后启用通知 / 实时更新通知」两个开关：聊天进度上岛必须两者都开。
        // 虚拟屏/通话/屏幕控制等敏感状态不属于消息生成，始终上岛以便用户随时看到并可打断。
        val chatLiveEnabled = runCatching {
            val ds = org.koin.core.context.GlobalContext.get().get<SettingsStore>().settingsFlow.value.displaySetting
            ds.enableNotificationOnMessageGeneration && ds.enableLiveUpdateNotification
        }.getOrDefault(true)
        val promote = state.microphoneActive || state.cameraActive || state.virtualScreenActive || !running || chatLiveEnabled
        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_airko)
            .setContentTitle(title)
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setColorized(false)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .setContentIntent(pendingOpenActive(this, state.activeConversationId?.takeIf { running }))
            .addAction(0, "虚拟屏", pendingOpenVirtual(this))
            .addAction(0, if (running) "强制打断" else "打开 Air-Ko", if (running) pendingForceStop(this) else pendingOpenApp(this))
        if (running && statusLine.isNotBlank() && statusLine != text) {
            builder.setSubText(statusLine)
        }
        if (promote) {
            builder.setStyle(progressStyle)
                .setShortCriticalText(chipText)
                .setRequestPromotedOngoing(true)
            // Android 16 QPR1+/17 新模型需要显式 android.colorized=false；旧 ColorOS 16 用 colorized=true。
            // 这里按 Android 17 设备显式写 extras，并保留 androidx 的 request 位；系统不认可时静默退回普通通知。
            builder.addExtras(Bundle().apply {
                putBoolean("android.colorized", false)
                putBoolean("android.requestPromotedOngoing", true)
            })
        } else {
            builder.setStyle(NotificationCompat.BigTextStyle().bigText(text))
        }
        return builder.build()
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
        } else {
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
