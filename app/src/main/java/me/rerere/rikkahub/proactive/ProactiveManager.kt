package me.rerere.rikkahub.proactive

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.provider.Settings as AndroidSettings
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import me.rerere.ai.core.MessageRole
import me.rerere.ai.provider.ProviderManager
import me.rerere.ai.provider.TextGenerationParams
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.R
import me.rerere.rikkahub.RouteActivity
import me.rerere.rikkahub.data.ai.subagent.SubagentRegistry
import me.rerere.rikkahub.data.datastore.ProactiveSetting
import me.rerere.rikkahub.data.datastore.Settings
import me.rerere.rikkahub.data.datastore.getCurrentAssistant
import me.rerere.rikkahub.data.datastore.SettingsStore
import me.rerere.rikkahub.data.datastore.findModelById
import me.rerere.rikkahub.data.datastore.findProvider
import me.rerere.rikkahub.data.model.Assistant
import me.rerere.rikkahub.data.model.Conversation
import me.rerere.rikkahub.data.model.toMessageNode
import me.rerere.rikkahub.data.repository.ConversationRepository
import me.rerere.rikkahub.device.DeviceControlState
import me.rerere.rikkahub.device.deviceSnapshotUi
import me.rerere.rikkahub.device.formatForModel
import me.rerere.rikkahub.service.ChatService
import me.rerere.rikkahub.usage.UsageLedger
import java.time.Instant
import kotlin.time.Clock
import kotlin.uuid.Uuid

/**
 * 主动助手：默认关闭。开启并授予“通知使用权”后，后台按间隔读取最近通知（以及可选的
 * 当前屏幕文字摘要），让 fast model 判断是否值得主动发一条消息；每个小时有上限，有冷却
 * 和夜间静默，最多只“建议/询问/提醒”，不会在后台替你点击或发送任何东西。
 *
 * 主动消息会：1) 发一条普通通知；2) 可选地追加到最近对话，用户可在同一会话直接回复。
 */
data class ProactiveNotificationItem(
    val packageName: String,
    val title: String,
    val text: String,
    val at: Long,
    val ongoing: Boolean = false,
)

object ProactiveStore {
    private const val MAX_ITEMS = 60
    private val lock = Any()
    private val items = ArrayDeque<ProactiveNotificationItem>()

    fun add(item: ProactiveNotificationItem) {
        synchronized(lock) {
            if (items.lastOrNull()?.let { it.packageName == item.packageName && it.title == item.title && it.text == item.text } == true) return
            items.addLast(item)
            while (items.size > MAX_ITEMS) items.removeFirst()
        }
    }

    fun snapshot(): List<ProactiveNotificationItem> = synchronized(lock) { items.toList() }
    fun clear() = synchronized(lock) { items.clear() }

    /** Screen text excerpt, only if device-control accessibility is connected and enabled. */
    fun screenExcerpt(enabled: Boolean): String? {
        if (!enabled) return null
        val service = DeviceControlState.service ?: return null
        return runCatching {
            service.deviceSnapshotUi(maxDepth = 8, maxNodes = 120)
                .filter { it.text?.isNotBlank() == true || it.description?.isNotBlank() == true }
                .take(50)
                .joinToString("\n") { it.formatForModel() }
                .take(1800)
        }.getOrNull()?.takeIf { it.isNotBlank() }
    }
}

class ProactiveNotificationListener : NotificationListenerService() {
    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        val sbn = sbn ?: return
        if (sbn.packageName == packageName) return
        runCatching {
            val extras = sbn.notification.extras
            val title = extras.getCharSequence("android.title")?.toString().orEmpty().trim()
            val text = (extras.getCharSequence("android.text")
                ?: extras.getCharSequence("android.bigText")
                ?: extras.getCharSequence("android.summaryText"))?.toString().orEmpty().trim()
            if (title.isBlank() && text.isBlank()) return
            ProactiveStore.add(
                ProactiveNotificationItem(
                    packageName = sbn.packageName,
                    title = title.take(120),
                    text = text.take(400),
                    at = sbn.postTime,
                    ongoing = sbn.isOngoing,
                )
            )
        }.onFailure { Log.w("AirKoProactive", "read notification failed", it) }
    }
}

object ProactiveSettingsCheck {
    fun canUseNotificationListener(context: Context): Boolean =
        NotificationManagerCompat.getEnabledListenerPackages(context).contains(context.packageName)

    fun canPostNotifications(context: Context): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            NotificationManagerCompat.from(context).areNotificationsEnabled()
        } else true

    fun isQuietHour(hour: Int, start: Int, end: Int): Boolean {
        val s = start.coerceIn(0, 23)
        val e = end.coerceIn(0, 23)
        if (s == e) return false
        return if (s < e) hour in s until e else hour >= s || hour < e
    }

    /** Pure decision parser for tests. Accepts a JSON object, tolerating markdown fences. */
    fun parseDecision(raw: String): ProactiveDecision? {
        val text = raw.trim().removePrefix("```json").removePrefix("```").removeSuffix("```").trim()
        val start = text.indexOf('{')
        val end = text.lastIndexOf('}')
        if (start < 0 || end <= start) return null
        val candidate = text.substring(start, end + 1)
        return runCatching {
            val obj = kotlinx.serialization.json.Json.parseToJsonElement(candidate).jsonObject
            val actElement = obj["act"] ?: return@runCatching null
            val act = actElement.jsonPrimitive.booleanOrNull ?: return@runCatching null
            val message = obj["message"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            when {
                act && message.isNotEmpty() -> ProactiveDecision(true, message)
                act -> null
                else -> ProactiveDecision(false, null)
            }
        }.getOrNull()
    }

    fun buildPrompt(
        nowText: String,
        notifications: List<ProactiveNotificationItem>,
        screen: String?,
        interests: String,
        recentProactive: List<String>,
        cooldownMinutes: Int,
    ): String = buildString {
        appendLine("You are Air-Ko's proactive assistant. You are running in the background on the user's Android phone.")
        appendLine("Your job: decide whether there is something genuinely useful, timely and non-intrusive to say to the user now.")
        appendLine("You may send: a reminder, a helpful suggestion, a question asking whether the user wants help, or an interesting finding.")
        appendLine("Do NOT send: generic chatter, things the user already knows, anything based on sensitive data that would be embarrassing, or more than one message.")
        appendLine("If you are not confident it is useful, do nothing. Be brief (one or two sentences, same language as the user's context).")
        appendLine("Reply STRICTLY with a JSON object and nothing else: {\"act\": true, \"message\": \"...\"} or {\"act\": false}.")
        appendLine()
        appendLine("Current local time: $nowText")
        appendLine("Minimum minutes since last proactive message: $cooldownMinutes")
        appendLine("Recent proactive messages (do not repeat):")
        if (recentProactive.isEmpty()) appendLine("  (none)") else recentProactive.takeLast(5).forEach { appendLine("  - $it") }
        appendLine()
        appendLine("User interests / standing topics (provided by user, may be empty): ${interests.ifBlank { "(none)" }}")
        appendLine()
        appendLine("Recent status-bar notifications (most recent last; may be noisy; ignore system/ongoing noise):")
        if (notifications.isEmpty()) appendLine("  (none accessible)") else notifications.takeLast(25).joinTo(this, "\n") {
            "  [${it.packageName}] ${it.title} — ${it.text.take(200)}${if (it.ongoing) " (ongoing)" else ""}"
        }
        appendLine()
        appendLine("Current screen text excerpt (read-only, only when accessibility is connected):")
        appendLine(screen ?: "(not available)")
        appendLine()
        appendLine("What is the user likely doing? Is there a concrete, useful, time-sensitive thing to say?")
        appendLine("Remember: if the user is busy or the finding is weak, choose act=false. Never fabricate a notification or event.")
    }
}

data class ProactiveDecision(val act: Boolean, val message: String?)

enum class ProactiveCheckResult { DISABLED, NOT_DUE, QUIET_HOURS, NO_MODEL, NO_ACTION, ACTION, FAILED }

/**
 * Not a full-fledged daemon on its own: [ProactiveService] owns the timer and calls [checkNow].
 * Keeping the expensive logic here makes it testable/invokable from a settings "立即检查" too.
 */
object ProactiveEngine {
    private const val TAG = "AirKoProactive"
    private val mutex = Mutex()
    private var lastCheckAt = 0L
    private var lastDeliveredAt = 0L
    private val deliveredInLastHour = ArrayDeque<Long>()
    private val recentMessages = ArrayDeque<String>()

    suspend fun checkNow(
        context: Context,
        settingsStore: SettingsStore,
        providerManager: ProviderManager,
        chatService: ChatService,
        conversationRepo: ConversationRepository,
        force: Boolean = false,
    ): ProactiveCheckResult {
        val settings = settingsStore.settingsFlow.value
        val setting = settings.proactive
        if (!setting.enabled) return ProactiveCheckResult.DISABLED
        val now = System.currentTimeMillis()
        if (!force) {
            synchronized(this) {
                val intervalMs = setting.intervalMinutes.coerceIn(1, 24 * 60) * 60_000L
                if (now - lastCheckAt < intervalMs && lastCheckAt != 0L) return ProactiveCheckResult.NOT_DUE
            }
        }
        return mutex.withLock {
            if (!force) {
                val intervalMs = setting.intervalMinutes.coerceIn(1, 24 * 60) * 60_000L
                if (lastCheckAt != 0L && now - lastCheckAt < intervalMs) return@withLock ProactiveCheckResult.NOT_DUE
            }
            lastCheckAt = now
            val localHour = Clock.System.now().toLocalDateTime(TimeZone.currentSystemDefault()).hour
            if (!force && ProactiveSettingsCheck.isQuietHour(localHour, setting.quietStartHour, setting.quietEndHour)) {
                return@withLock ProactiveCheckResult.QUIET_HOURS
            }
            synchronized(this) {
                while (deliveredInLastHour.isNotEmpty() && now - deliveredInLastHour.first() > 3_600_000L) deliveredInLastHour.removeFirst()
            }
            if (!force && setting.maxPerHour > 0 && deliveredInLastHour.size >= setting.maxPerHour) return@withLock ProactiveCheckResult.NOT_DUE
            if (!force && lastDeliveredAt != 0L && now - lastDeliveredAt < setting.cooldownMinutes.coerceIn(0, 24 * 60) * 60_000L) return@withLock ProactiveCheckResult.NOT_DUE

            val model = settings.findModelById(settings.fastModelId) ?: return@withLock ProactiveCheckResult.NO_MODEL
            val provider = model.findProvider(settings.providers) ?: return@withLock ProactiveCheckResult.NO_MODEL
            val providerName = provider.name
            val recent = synchronized(this) { recentMessages.toList() }
            val notifications = if (setting.readNotifications && ProactiveSettingsCheck.canUseNotificationListener(context)) {
                ProactiveStore.snapshot()
            } else emptyList()
            val screen = if (setting.readScreen) {
                withContext(Dispatchers.Default) { ProactiveStore.screenExcerpt(true) }
            } else null
            val nowText = Clock.System.now().toLocalDateTime(TimeZone.currentSystemDefault()).let {
                "${it.year}-${it.monthNumber.toString().padStart(2, '0')}-${it.dayOfMonth.toString().padStart(2, '0')} ${it.hour.toString().padStart(2, '0')}:${it.minute.toString().padStart(2, '0')}"
            }
            val prompt = ProactiveSettingsCheck.buildPrompt(nowText, notifications, screen, setting.interests, recent, setting.cooldownMinutes)
            val result = try {
                providerManager.getProviderByType(provider).generateText(
                    providerSetting = provider,
                    messages = listOf(UIMessage.user(prompt)),
                    params = TextGenerationParams(
                        model = model,
                        temperature = 0.2f,
                        maxTokens = 600,
                        sessionId = "proactive-${now}",
                    ),
                )
            } catch (e: Throwable) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                Log.w(TAG, "proactive model call failed", e)
                return@withLock ProactiveCheckResult.FAILED
            } finally {
                // The call's projected usage is recorded below when available.
            }
            runCatching {
                UsageLedger.record(
                    kind = "proactive",
                    usage = result.usage,
                    model = model,
                    providerName = providerName,
                    note = if (force) "manual check" else "scheduled check",
                )
            }
            val raw = result.message.parts.filterIsInstance<UIMessagePart.Text>().joinToString("") { it.text }
            val decision = ProactiveSettingsCheck.parseDecision(raw) ?: return@withLock ProactiveCheckResult.NO_ACTION
            if (!decision.act || decision.message.isNullOrBlank()) return@withLock ProactiveCheckResult.NO_ACTION
            val message = decision.message.trim().take(500)
            deliver(context, settings, message, chatService, conversationRepo, force)
            synchronized(this) {
                deliveredInLastHour.addLast(now)
                lastDeliveredAt = now
                recentMessages.addLast(message)
                while (recentMessages.size > 10) recentMessages.removeFirst()
            }
            ProactiveCheckResult.ACTION
        }
    }

    /**
     * 每条主动消息都**新建一个对话**并把它作为助手消息写入，然后通知直接带这个新对话 id。
     * 不再读取/猜测 lastConversationId、不再追加旧对话——旧实现点开通知有时找不到会话正是
     * 因为 lastConversationId 可能是尚未落库的新聊天或已被删除的会话。
     */
    suspend fun deliver(
        context: Context,
        settings: Settings,
        message: String,
        chatService: ChatService,
        conversationRepo: ConversationRepository,
        force: Boolean,
    ): Uuid? {
        val assistant = runCatching { settings.getCurrentAssistant() }.getOrNull()
        if (assistant == null) {
            Log.w(TAG, "proactive deliver aborted: no current assistant")
            return null
        }
        val now = Instant.now()
        val time = java.text.SimpleDateFormat("HH:mm", java.util.Locale.getDefault()).format(java.util.Date())
        val node = UIMessage(
            role = MessageRole.ASSISTANT,
            parts = listOf(UIMessagePart.Text(message)),
        ).toMessageNode()
        val conversation = Conversation.ofId(
            id = Uuid.random(),
            assistantId = assistant.id,
            messages = listOf(node),
            newConversation = false,
        ).copy(
            title = "主动提醒 · $time",
            createAt = now,
            updateAt = now,
        )
        val saved = runCatching {
            chatService.saveConversation(conversation.id, conversation)
            true
        }.onFailure { Log.w(TAG, "create proactive conversation failed", it) }
            .getOrDefault(false)
        val savedId = if (saved) conversation.id else null
        // 先落库→再发通知；若保存失败则不带会话 id，点开只到首页，避免跳到不存在的对话。
        ProactiveNotify.post(context, assistant, message, savedId, force)
        return savedId
    }

    /** 设置页「发送测试提醒」：不调用模型，直接验证新对话 + 助手头像/名字通知 + 点开跳转。 */
    suspend fun sendTestReminder(
        context: Context,
        settingsStore: SettingsStore,
        chatService: ChatService,
        conversationRepo: ConversationRepository,
    ): Uuid? {
        val settings = settingsStore.settingsFlow.value
        return deliver(
            context = context,
            settings = settings,
            message = "这是一条测试提醒：点开通知应打开一个全新的对话，并可以直接在这里回复我。",
            chatService = chatService,
            conversationRepo = conversationRepo,
            force = true,
        )
    }

    fun resetForTests() {
        lastCheckAt = 0L
        lastDeliveredAt = 0L
        deliveredInLastHour.clear()
        recentMessages.clear()
    }
}

class ProactiveService : Service() {
    companion object {
        private const val TAG = "AirKoProactive"
        private const val TICK_MS = 30_000L

        fun start(context: Context) {
            val app = context.applicationContext
            runCatching {
                ContextCompat.startForegroundService(app, Intent(app, ProactiveService::class.java))
            }
        }

        fun stop(context: Context) {
            runCatching { context.applicationContext.stopService(Intent(context.applicationContext, ProactiveService::class.java)) }
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private lateinit var settingsStore: SettingsStore
    private lateinit var providerManager: ProviderManager
    private lateinit var chatService: ChatService
    private lateinit var conversationRepo: ConversationRepository

    override fun onCreate() {
        super.onCreate()
        val koin = org.koin.core.context.GlobalContext.get()
        settingsStore = koin.get()
        providerManager = koin.get()
        chatService = koin.get()
        conversationRepo = koin.get()
        val assistant = runCatching { settingsStore.settingsFlow.value.getCurrentAssistant() }.getOrNull()
        // 前台服务通知也使用助手身份（名字/头像），不再显示成 "Air-Ko 主动助手运行中"。
        val initial = assistant?.let { ProactiveNotify.buildServiceNotification(this, it, null) }
            ?: buildFallbackServiceNotification()
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE else 0
        ServiceCompat.startForeground(this, ProactiveNotify.SERVICE_NOTIFICATION_ID, initial, type)
        scope.launch {
            var lastAssistantId: Uuid? = assistant?.id
            var lastLogAt = 0L
            suspend fun refreshIdentity(a: Assistant) {
                val avatar = AssistantAvatarLoader.load(this@ProactiveService, a)
                runCatching {
                    NotificationManagerCompat.from(this@ProactiveService).notify(
                        ProactiveNotify.SERVICE_NOTIFICATION_ID,
                        ProactiveNotify.buildServiceNotification(this@ProactiveService, a, avatar),
                    )
                }
            }
            if (assistant != null) {
                runCatching { refreshIdentity(assistant) }
                    .onFailure { Log.w(TAG, "refresh proactive service identity failed", it) }
            }
            while (isActive) {
                try {
                    val s = settingsStore.settingsFlow.value
                    if (!s.proactive.enabled) {
                        stopSelf()
                        break
                    }
                    val assistantNow = runCatching { s.getCurrentAssistant() }.getOrNull()
                    if (assistantNow != null && assistantNow.id != lastAssistantId) {
                        lastAssistantId = assistantNow.id
                        scope.launch {
                            runCatching { refreshIdentity(assistantNow) }
                                .onFailure { Log.w(TAG, "refresh proactive service identity failed", it) }
                        }
                    }
                    val result = ProactiveEngine.checkNow(this@ProactiveService, settingsStore, providerManager, chatService, conversationRepo)
                    if (result != ProactiveCheckResult.NOT_DUE && result != ProactiveCheckResult.DISABLED) {
                        Log.i(TAG, "proactive check: $result")
                    }
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    val now = System.currentTimeMillis()
                    if (now - lastLogAt > 60_000) {
                        Log.w(TAG, "proactive loop error", e)
                        lastLogAt = now
                    }
                }
                delay(TICK_MS)
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int = START_STICKY
    override fun onBind(intent: Intent?): IBinder? = null
    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    private fun buildFallbackServiceNotification(): android.app.Notification {
        val nm = getSystemService(NotificationManager::class.java)
        val channel = "assistant_proactive_fallback"
        if (nm.getNotificationChannel(channel) == null) {
            nm.createNotificationChannel(
                NotificationChannel(channel, "助手 · 主动提醒", NotificationManager.IMPORTANCE_LOW).apply {
                    description = "主动提醒已开启（仅在你手动开启主动提问后）"
                }
            )
        }
        return NotificationCompat.Builder(this, channel)
            .setSmallIcon(R.drawable.ic_stat_airko)
            .setContentTitle("助手")
            .setContentText("主动提醒已开启 · 只在需要时发消息")
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
    }
}
