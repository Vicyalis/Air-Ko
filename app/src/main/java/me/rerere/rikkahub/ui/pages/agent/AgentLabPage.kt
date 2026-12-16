package me.rerere.rikkahub.ui.pages.agent

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch
import me.rerere.ai.provider.ProviderManager
import me.rerere.rikkahub.agentcontrol.AgentControlService
import me.rerere.rikkahub.data.datastore.ProactiveSetting
import me.rerere.rikkahub.data.datastore.SettingsStore
import me.rerere.rikkahub.data.repository.ConversationRepository
import me.rerere.rikkahub.proactive.ProactiveCheckResult
import me.rerere.rikkahub.proactive.ProactiveEngine
import me.rerere.rikkahub.proactive.ProactiveService
import me.rerere.rikkahub.proactive.ProactiveSettingsCheck
import me.rerere.rikkahub.service.ChatService
import me.rerere.rikkahub.ui.components.nav.BackButton
import me.rerere.rikkahub.ui.theme.CustomColors
import me.rerere.rikkahub.usage.UsageLedger
import me.rerere.rikkahub.virtualscreen.VirtualDisplayManager
import org.koin.compose.koinInject

/**
 * "Agent 实验室": all runtime toggles for virtual screen / overlay / proactive / power /
 * subagents / usage / fonts / DSH compatibility, reachable from Settings.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AgentLabPage(
    onOpenVirtualScreen: () -> Unit = {},
    onOpenUsage: () -> Unit = {},
    onOpenFonts: () -> Unit = {},
    onOpenDshCompat: () -> Unit = {},
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val settingsStore: SettingsStore = koinInject()
    val providerManager: ProviderManager = koinInject()
    val chatService: ChatService = koinInject()
    val conversationRepo: ConversationRepository = koinInject()
    val settings by settingsStore.settingsFlow.collectAsStateWithLifecycle()
    var overlayGranted by remember { mutableStateOf(Settings.canDrawOverlays(context)) }
    var notificationAccess by remember { mutableStateOf(ProactiveSettingsCheck.canUseNotificationListener(context)) }
    var notifPermission by remember { mutableStateOf(ProactiveSettingsCheck.canPostNotifications(context)) }
    var checkMessage by remember { mutableStateOf<String?>(null) }
    var checking by remember { mutableStateOf(false) }
    val proactive = settings.proactive
    val power = settings.agentPower
    val harness = settings.harness

    LaunchedEffect(Unit) {
        UsageLedger.init(context)
        VirtualDisplayManager.init(context)
    }

    fun refreshPermissions() {
        overlayGranted = Settings.canDrawOverlays(context)
        notificationAccess = ProactiveSettingsCheck.canUseNotificationListener(context)
        notifPermission = ProactiveSettingsCheck.canPostNotifications(context)
    }

    fun updateProactive(block: (ProactiveSetting) -> ProactiveSetting) {
        scope.launch {
            settingsStore.update { it.copy(proactive = block(it.proactive)) }
            val enabled = settingsStore.settingsFlow.value.proactive.enabled
            if (enabled) ProactiveService.start(context) else ProactiveService.stop(context)
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Agent 实验室") },
                navigationIcon = { BackButton() },
                actions = { TextButton(onClick = { refreshPermissions() }) { Text("刷新权限") } },
                colors = CustomColors.topBarColors,
            )
        },
    ) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(padding),
            contentPadding = androidx.compose.foundation.layout.PaddingValues(12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            item {
                SectionTitle("虚拟屏与系统控制")
                Surface(shape = RoundedCornerShape(18.dp), color = MaterialTheme.colorScheme.surfaceContainer, modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("后台虚拟屏（Shizuku/Sui）", fontWeight = FontWeight.Bold)
                        Text("用虚拟屏运行应用，不占用主屏；AI 通过 virtual_screen_* 工具操作它。返回后仍可后台运行。", style = MaterialTheme.typography.bodySmall)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            FilledTonalButton(onClick = onOpenVirtualScreen) { Text("打开虚拟屏") }
                            FilledTonalButton(onClick = { scope.launch { VirtualDisplayManager.stop() } }) { Text("停止") }
                        }
                        Text("系统悬浮胶囊 / 鼠标指针", fontWeight = FontWeight.Bold)
                        Text(
                            if (overlayGranted) "已授予悬浮窗权限：运行中会在屏幕顶部显示胶囊，点击展开“虚拟屏/强制打断”面板；AI 点击主屏时会显示鼠标指针。"
                            else "尚未授予悬浮窗权限：目前只有通知（带虚拟屏/强制打断按钮）。建议授权以启用系统级灵动岛与鼠标指针。",
                            style = MaterialTheme.typography.bodySmall,
                        )
                        Button(onClick = {
                            runCatching {
                                context.startActivity(
                                    Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${context.packageName}")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                )
                            }
                        }) { Text(if (overlayGranted) "重新授权悬浮窗" else "授权悬浮窗（灵动岛）") }
                        TextButton(onClick = { AgentControlService.start(context) }) { Text("显示实时控制通知/胶囊") }
                    }
                }
            }
            item {
                SectionTitle("主动提问 / 提醒（第 13 条）")
                Surface(shape = RoundedCornerShape(18.dp), color = MaterialTheme.colorScheme.surfaceContainer, modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        SwitchRow(
                            title = "开启主动助手",
                            desc = "后台按间隔读取最近通知（可关）与屏幕文字摘要（可关），让 fast model 判断是否值得主动提醒/询问。默认关闭。",
                            checked = proactive.enabled,
                            onCheckedChange = { enabled ->
                                updateProactive { it.copy(enabled = enabled) }
                                if (enabled) {
                                    if (!ProactiveSettingsCheck.canPostNotifications(context)) {
                                        runCatching {
                                            context.startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
                                                putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                                                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                            })
                                        }
                                    }
                                }
                            },
                        )
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("通知读取权限：" + if (notificationAccess) "已授予" else "未授予", style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                            TextButton(onClick = {
                                runCatching {
                                    context.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                                }
                            }) { Text("去授权") }
                        }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("系统通知权限：" + if (notifPermission) "已允许" else "未允许", style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                            TextButton(onClick = {
                                runCatching {
                                    context.startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
                                        putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                    })
                                }
                            }) { Text("去允许") }
                        }
                        SwitchRow("读取通知栏内容", "只读最近 60 条状态栏通知，保存在内存；不上传，除非发给模型作上下文。", proactive.readNotifications) { v -> updateProactive { it.copy(readNotifications = v) } }
                        SwitchRow("读取当前屏幕文字", "需设备控制无障碍已连接；只取可见文字摘要，不点击、不截图上传。", proactive.readScreen) { v -> updateProactive { it.copy(readScreen = v) } }
                        SwitchRow("追加到最近对话", "主动消息显示为助手消息，可直接在对话里回复；关闭则只发通知。", proactive.appendToConversation) { v -> updateProactive { it.copy(appendToConversation = v) } }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                            NumberStepper("间隔(分)", proactive.intervalMinutes, 1..240) { v -> updateProactive { it.copy(intervalMinutes = v) } }
                            NumberStepper("冷却(分)", proactive.cooldownMinutes, 0..720) { v -> updateProactive { it.copy(cooldownMinutes = v) } }
                            NumberStepper("每小时", proactive.maxPerHour, 0..20) { v -> updateProactive { it.copy(maxPerHour = v) } }
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                            NumberStepper("静默起", proactive.quietStartHour, 0..23) { v -> updateProactive { it.copy(quietStartHour = v) } }
                            NumberStepper("静默止", proactive.quietEndHour, 0..23) { v -> updateProactive { it.copy(quietEndHour = v) } }
                        }
                        OutlinedTextField(
                            value = proactive.interests,
                            onValueChange = { v -> updateProactive { it.copy(interests = v) } },
                            label = { Text("长期兴趣/关注话题（供后台发现有趣的事）") },
                            modifier = Modifier.fillMaxWidth(),
                            minLines = 2,
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(enabled = !checking, onClick = {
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
                                    }.getOrElse { e -> checkMessage = "检查失败：${e.message}"; checking = false; return@launch }
                                    checkMessage = when (result) {
                                        ProactiveCheckResult.ACTION -> "已生成并发送主动提醒（见通知 / 最近对话）。"
                                        ProactiveCheckResult.NO_ACTION -> "模型判断现在不需要打扰。"
                                        ProactiveCheckResult.NO_MODEL -> "没有可用的 fast model；请先在“模型与服务”配置。"
                                        ProactiveCheckResult.DISABLED -> "请先开启主动助手。"
                                        ProactiveCheckResult.FAILED -> "模型调用失败（查看日志）。"
                                        else -> "结果：$result"
                                    }
                                    checking = false
                                }
                            }) { Text(if (checking) "检查中…" else "立即检查一次") }
                            if (proactive.enabled) TextButton(onClick = { ProactiveService.start(context) }) { Text("启动后台循环") }
                        }
                        checkMessage?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                    }
                }
            }
            item {
                SectionTitle("熄屏与后台（第 21/22 条）")
                Surface(shape = RoundedCornerShape(18.dp), color = MaterialTheme.colorScheme.surfaceContainer, modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        SwitchRow("空闲时允许自动熄屏", "关闭后，停在聊天页时保持屏幕常亮（由 App 的 keepScreenOn 实现）。", power.allowAutoScreenOffWhenIdle) { v -> scope.launch { settingsStore.update { it.copy(agentPower = it.agentPower.copy(allowAutoScreenOffWhenIdle = v)) } } }
                        SwitchRow("Agent 运行时保持屏幕常亮", "仍在聊天页时，Agent 任务运行中保持亮屏；即使熄屏也允许继续运行（见下一项）。", power.keepScreenOnWhileRunning) { v -> scope.launch { settingsStore.update { it.copy(agentPower = it.agentPower.copy(keepScreenOnWhileRunning = v)) } } }
                        SwitchRow("熄屏/切后台后继续运行", "使用前台服务让工具循环继续；关闭后，熄屏时不保证长任务持续。", power.allowBackgroundRunAfterScreenOff) { v -> scope.launch { settingsStore.update { it.copy(agentPower = it.agentPower.copy(allowBackgroundRunAfterScreenOff = v)) } } }
                        SwitchRow("运行时持有 CPU 唤醒锁", "额外用 partial wake lock 降低熄屏后 CPU 深睡导致的中断（更耗电）。", power.holdWakeLockWhileRunning) { v -> scope.launch { settingsStore.update { it.copy(agentPower = it.agentPower.copy(holdWakeLockWhileRunning = v)) } } }
                    }
                }
            }
            item {
                SectionTitle("子智能体（第 23 条）")
                Surface(shape = RoundedCornerShape(18.dp), color = MaterialTheme.colorScheme.surfaceContainer, modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("AI 可以用 subagent_spawn 把独立任务交给子智能体，子智能体拥有同样的工具但未经用户批准的操作只能返回拒绝；后台子智能体可用 subagent_result 取回结果。顶栏会显示运行数。", style = MaterialTheme.typography.bodySmall)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                            NumberStepper("最大深度", harness.subagentMaxDepth, 0..8) { v -> scope.launch { settingsStore.update { it.copy(harness = it.harness.copy(subagentMaxDepth = v)) } } }
                            NumberStepper("同时活跃", harness.subagentMaxActive, 0..32) { v -> scope.launch { settingsStore.update { it.copy(harness = it.harness.copy(subagentMaxActive = v)) } } }
                        }
                        Text("默认 1 层 / 8 个，与 DSH 默认一致；0 表示禁止。运行中可在对话顶栏看到“子智能体 x · 后台 y”。", style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
            item {
                SectionTitle("记账、字体、DSH 插件")
                Surface(shape = RoundedCornerShape(18.dp), color = MaterialTheme.colorScheme.surfaceContainer, modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        LabLink("DSH 式用量账本", "逐请求记账：主循环/重试/标题/记忆/压缩/主动/子智能体", onOpenUsage)
                        LabLink("字体与自创语言", "上传 TTF + 描述，让 AI 理解并使用你的字体/语言", onOpenFonts)
                        LabLink("DSH 插件兼容（实验）", "查看 DSH 插件兼容分层、导入提示词包与本地桥接状态", onOpenDshCompat)
                    }
                }
            }
            item {
                SectionTitle("向量记忆（第 14 条，实验）")
                Surface(shape = RoundedCornerShape(18.dp), color = MaterialTheme.colorScheme.surfaceContainer, modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(14.dp)) {
                        SwitchRow(
                            title = "启用本地向量记忆检索",
                            desc = "用本地特征哈希向量（非远程 embedding、非语义模型）按当前用户消息给相关记忆片段加分，并把最相关的 4 条附在完整记忆之后。实验性质，可能不准确。",
                            checked = harness.vectorMemoryEnabled,
                            onCheckedChange = { v -> scope.launch { settingsStore.update { it.copy(harness = it.harness.copy(vectorMemoryEnabled = v)) } } },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SectionTitle(text: String) {
    Text(text, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 6.dp))
}

@Composable
private fun SwitchRow(title: String, desc: String, checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.weight(1f)) {
            Text(title, fontWeight = FontWeight.Medium)
            Text(desc, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

@Composable
private fun NumberStepper(label: String, value: Int, range: IntRange, onChange: (Int) -> Unit) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = { if (value > range.first) onChange(value - 1) }, contentPadding = androidx.compose.foundation.layout.PaddingValues(4.dp)) { Text("−") }
            Text(value.toString(), fontWeight = FontWeight.Bold)
            TextButton(onClick = { if (value < range.last) onChange(value + 1) }, contentPadding = androidx.compose.foundation.layout.PaddingValues(4.dp)) { Text("+") }
        }
    }
}

@Composable
private fun LabLink(title: String, desc: String, onClick: () -> Unit) {
    Column(
        modifier = Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 14.dp, vertical = 12.dp)
    ) {
        Text(title, fontWeight = FontWeight.Medium)
        Text(desc, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
