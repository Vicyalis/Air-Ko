package me.rerere.rikkahub.ui.pages.setting

import android.content.Intent
import android.provider.Settings
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.Button
import androidx.compose.material3.LargeFlexibleTopAppBar
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch
import me.rerere.ai.provider.ProviderManager
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.AiChat01
import me.rerere.hugeicons.stroke.Notification01
import me.rerere.hugeicons.stroke.Notification02
import me.rerere.hugeicons.stroke.Refresh01
import me.rerere.rikkahub.data.datastore.ProactiveSetting
import me.rerere.rikkahub.data.datastore.SettingsStore
import me.rerere.rikkahub.data.repository.ConversationRepository
import me.rerere.rikkahub.proactive.ProactiveCheckResult
import me.rerere.rikkahub.proactive.ProactiveEngine
import me.rerere.rikkahub.proactive.ProactiveService
import me.rerere.rikkahub.proactive.ProactiveSettingsCheck
import me.rerere.rikkahub.service.ChatService
import me.rerere.rikkahub.ui.components.nav.BackButton
import me.rerere.rikkahub.ui.components.ui.CardGroup
import me.rerere.rikkahub.ui.components.ui.CardGroupIcon
import me.rerere.rikkahub.ui.components.ui.switchItem
import me.rerere.rikkahub.ui.pages.setting.components.NumberStepper
import me.rerere.rikkahub.ui.theme.CustomColors
import me.rerere.rikkahub.utils.plus
import org.koin.compose.koinInject

/**
 * 主动助手：原「Agent 实验室」里的全部主动提问 / 提醒设置，入口在「设置 → 通知偏好 → 主动助手」。
 *
 * 新行为（2026-12-17）：每次主动提醒都会新建一个对话并写入助手消息，不再追加到最近对话；
 * `ProactiveSetting.appendToConversation` 字段仅为兼容保留，此页不再提供该开关。
 */
@Composable
fun ProactiveSettingsPage() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val settingsStore: SettingsStore = koinInject()
    val providerManager: ProviderManager = koinInject()
    val chatService: ChatService = koinInject()
    val conversationRepo: ConversationRepository = koinInject()
    val settings by settingsStore.settingsFlow.collectAsStateWithLifecycle()
    var notificationAccess by remember { mutableStateOf(ProactiveSettingsCheck.canUseNotificationListener(context)) }
    var notifPermission by remember { mutableStateOf(ProactiveSettingsCheck.canPostNotifications(context)) }
    var checkMessage by remember { mutableStateOf<String?>(null) }
    var checking by remember { mutableStateOf(false) }
    var testing by remember { mutableStateOf(false) }
    val proactive = settings.proactive

    fun refreshPermissions() {
        notificationAccess = ProactiveSettingsCheck.canUseNotificationListener(context)
        notifPermission = ProactiveSettingsCheck.canPostNotifications(context)
    }

    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        refreshPermissions()
    }

    fun updateProactive(block: (ProactiveSetting) -> ProactiveSetting) {
        scope.launch {
            settingsStore.update { it.copy(proactive = block(it.proactive)) }
            val enabled = settingsStore.settingsFlow.value.proactive.enabled
            if (enabled) ProactiveService.start(context) else ProactiveService.stop(context)
        }
    }

    fun openNotificationListenerSettings() {
        runCatching {
            context.startActivity(
                Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        }
    }

    fun openAppNotificationSettings() {
        runCatching {
            context.startActivity(
                Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
                    putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
            )
        }
    }

    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    Scaffold(
        topBar = {
            LargeFlexibleTopAppBar(
                title = { Text("主动助手") },
                navigationIcon = { BackButton() },
                actions = { TextButton(onClick = { refreshPermissions() }) { Text("刷新权限") } },
                scrollBehavior = scrollBehavior,
                colors = CustomColors.topBarColors,
            )
        },
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        containerColor = CustomColors.topBarColors.containerColor,
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = innerPadding + PaddingValues(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            item("proactive") {
                CardGroup(title = { Text("主动助手") }) {
                    switchItem(
                        checked = proactive.enabled,
                        onCheckedChange = { enabled ->
                            updateProactive { it.copy(enabled = enabled) }
                            if (enabled && !ProactiveSettingsCheck.canPostNotifications(context)) {
                                openAppNotificationSettings()
                            }
                        },
                        headlineContent = { Text("开启主动助手") },
                        supportingContent = {
                            Text("后台按间隔读取最近通知（可关）与屏幕文字摘要（可关），让 fast model 判断是否值得主动提醒/询问。默认关闭。")
                        },
                        leadingContent = { CardGroupIcon(HugeIcons.Notification01) },
                    )
                    item(
                        headlineContent = { Text("通知读取权限：" + if (notificationAccess) "已授予" else "未授予") },
                        supportingContent = { Text("主动助手读取最近通知内容需要系统的通知使用权。") },
                        leadingContent = { CardGroupIcon(HugeIcons.Notification01) },
                        trailingContent = {
                            TextButton(onClick = { openNotificationListenerSettings() }) { Text("去授权") }
                        },
                    )
                    item(
                        headlineContent = { Text("系统通知权限：" + if (notifPermission) "已允许" else "未允许") },
                        supportingContent = { Text("主动提醒通知与系统流体云依赖通知权限。") },
                        leadingContent = { CardGroupIcon(HugeIcons.Notification02) },
                        trailingContent = {
                            TextButton(onClick = { openAppNotificationSettings() }) { Text("去允许") }
                        },
                    )
                    switchItem(
                        checked = proactive.readNotifications,
                        onCheckedChange = { v -> updateProactive { it.copy(readNotifications = v) } },
                        headlineContent = { Text("读取通知栏内容") },
                        supportingContent = { Text("只读最近 60 条状态栏通知，保存在内存；不上传，除非发给模型作上下文。") },
                    )
                    switchItem(
                        checked = proactive.readScreen,
                        onCheckedChange = { v -> updateProactive { it.copy(readScreen = v) } },
                        headlineContent = { Text("读取当前屏幕文字") },
                        supportingContent = { Text("需设备控制无障碍已连接；只取可见文字摘要，不点击、不截图上传。") },
                    )
                    item(
                        headlineContent = { Text("主动消息会新建一个对话") },
                        supportingContent = { Text("每次主动提醒会新建一个对话，通知点开即可在新对话里回复。") },
                        leadingContent = { CardGroupIcon(HugeIcons.AiChat01) },
                    )
                }
            }

            item("rules") {
                CardGroup(title = { Text("触发规则") }) {
                    formItem(
                        headlineContent = { Text("间隔、冷却、上限与静默时段") },
                        supportingContent = {
                            Text("间隔：两次检查的最短间隔（分钟）；冷却：两次主动消息的最短间隔（分钟）；每小时：每小时最多主动消息数（0=不限）；静默：24 小时制起止小时（起止相同表示关闭静默）。")
                        },
                    ) {
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            NumberStepper("间隔(分)", proactive.intervalMinutes, 1..240) { v ->
                                updateProactive { it.copy(intervalMinutes = v) }
                            }
                            NumberStepper("冷却(分)", proactive.cooldownMinutes, 0..720) { v ->
                                updateProactive { it.copy(cooldownMinutes = v) }
                            }
                            NumberStepper("每小时(条)", proactive.maxPerHour, 0..20) { v ->
                                updateProactive { it.copy(maxPerHour = v) }
                            }
                            NumberStepper("静默开始(时)", proactive.quietStartHour, 0..23) { v ->
                                updateProactive { it.copy(quietStartHour = v) }
                            }
                            NumberStepper("静默结束(时)", proactive.quietEndHour, 0..23) { v ->
                                updateProactive { it.copy(quietEndHour = v) }
                            }
                        }
                    }
                    formItem {
                        OutlinedTextField(
                            value = proactive.interests,
                            onValueChange = { v -> updateProactive { it.copy(interests = v) } },
                            label = { Text("长期兴趣/关注话题（供后台发现有趣的事）") },
                            modifier = Modifier.fillMaxWidth(),
                            minLines = 2,
                        )
                    }
                    formItem(
                        headlineContent = { Text("立即检查") },
                        supportingContent = {
                            Text(checkMessage ?: "用 fast model 立即判断一次；需要先开启主动助手并配置 fast model。")
                        },
                        leadingContent = { CardGroupIcon(HugeIcons.Refresh01) },
                    ) {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Button(
                                enabled = !checking,
                                onClick = {
                                    scope.launch {
                                        checking = true
                                        checkMessage = null
                                        val result = runCatching {
                                            ProactiveEngine.checkNow(
                                                context = context,
                                                settingsStore = settingsStore,
                                                providerManager = providerManager,
                                                chatService = chatService,
                                                conversationRepo = conversationRepo,
                                                force = true,
                                            )
                                        }.getOrElse { e ->
                                            checkMessage = "检查失败：${e.message}"
                                            checking = false
                                            return@launch
                                        }
                                        checkMessage = when (result) {
                                            ProactiveCheckResult.ACTION -> "已生成并发送主动提醒（见通知 / 新建的对话）。"
                                            ProactiveCheckResult.NO_ACTION -> "模型判断现在不需要打扰。"
                                            ProactiveCheckResult.NO_MODEL -> "没有可用的 fast model；请先在“模型与服务”配置。"
                                            ProactiveCheckResult.DISABLED -> "请先开启主动助手。"
                                            ProactiveCheckResult.FAILED -> "模型调用失败（查看日志）。"
                                            else -> "结果：$result"
                                        }
                                        checking = false
                                    }
                                },
                            ) {
                                Text(if (checking) "检查中…" else "立即检查一次")
                            }
                            if (proactive.enabled) {
                                TextButton(onClick = { ProactiveService.start(context) }) {
                                    Text("启动后台循环")
                                }
                            }
                            TextButton(
                                enabled = !testing,
                                onClick = {
                                    scope.launch {
                                        testing = true
                                        checkMessage = null
                                        val created = runCatching {
                                            ProactiveEngine.sendTestReminder(
                                                context = context,
                                                settingsStore = settingsStore,
                                                chatService = chatService,
                                                conversationRepo = conversationRepo,
                                            )
                                        }.getOrNull()
                                        checkMessage = if (created != null) {
                                            "已发送测试提醒：通知应显示助手头像/名字，点开进入一个全新对话。"
                                        } else {
                                            "测试提醒发送失败：请检查通知权限与日志。"
                                        }
                                        testing = false
                                    }
                                },
                            ) {
                                Text(if (testing) "发送中…" else "发送测试提醒")
                            }
                        }
                    }
                }
            }
        }
    }
}
