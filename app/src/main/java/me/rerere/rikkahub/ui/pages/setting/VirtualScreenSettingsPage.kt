package me.rerere.rikkahub.ui.pages.setting

import android.app.NotificationManager
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.LargeFlexibleTopAppBar
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
import androidx.core.app.NotificationManagerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.CursorPointer01
import me.rerere.hugeicons.stroke.Notification01
import me.rerere.hugeicons.stroke.PictureInPicture01
import me.rerere.hugeicons.stroke.PictureInPictureOn
import me.rerere.hugeicons.stroke.Shield01
import me.rerere.rikkahub.Screen
import me.rerere.rikkahub.agentcontrol.AgentControlService
import me.rerere.rikkahub.data.datastore.AgentPowerSetting
import me.rerere.rikkahub.data.datastore.SettingsStore
import me.rerere.rikkahub.ui.components.nav.BackButton
import me.rerere.rikkahub.ui.components.ui.CardGroup
import me.rerere.rikkahub.ui.components.ui.CardGroupIcon
import me.rerere.rikkahub.ui.components.ui.switchItem
import me.rerere.rikkahub.ui.context.LocalNavController
import me.rerere.rikkahub.ui.theme.CustomColors
import me.rerere.rikkahub.utils.plus
import me.rerere.rikkahub.virtualscreen.VirtualDisplayManager
import me.rerere.rikkahub.virtualscreen.VirtualDisplayPhase
import org.koin.compose.koinInject

/**
 * 虚拟屏与悬浮控制：原「Agent 实验室」里的虚拟屏、鼠标指针悬浮层授权、敏感权限说明，以及
 * 熄屏/后台/唤醒锁设置，入口在「设置 → 设备控制」。
 *
 * 注意口径：灵动岛 / 实时状态由系统流体云（Android 16 Live Update 通知）承担，不再依赖悬浮窗；
 * 悬浮窗权限只用于主屏鼠标指针这一不可触摸的 overlay。
 */
@Composable
fun VirtualScreenSettingsPage() {
    val context = LocalContext.current
    val navController = LocalNavController.current
    val scope = rememberCoroutineScope()
    val settingsStore: SettingsStore = koinInject()
    val settings by settingsStore.settingsFlow.collectAsStateWithLifecycle()
    val virtualDisplay by VirtualDisplayManager.state.collectAsStateWithLifecycle()
    val power = settings.agentPower
    var overlayGranted by remember { mutableStateOf(Settings.canDrawOverlays(context)) }
    var notificationsEnabled by remember {
        mutableStateOf(NotificationManagerCompat.from(context).areNotificationsEnabled())
    }
    var liveUpdatesAllowed by remember {
        mutableStateOf(
            Build.VERSION.SDK_INT >= 36 &&
                runCatching {
                    context.getSystemService(NotificationManager::class.java).canPostPromotedNotifications()
                }.getOrDefault(false)
        )
    }

    LaunchedEffect(Unit) {
        VirtualDisplayManager.init(context)
    }

    fun refreshPermissions() {
        overlayGranted = Settings.canDrawOverlays(context)
        notificationsEnabled = NotificationManagerCompat.from(context).areNotificationsEnabled()
        liveUpdatesAllowed = Build.VERSION.SDK_INT >= 36 && runCatching {
            context.getSystemService(NotificationManager::class.java).canPostPromotedNotifications()
        }.getOrDefault(false)
    }

    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        refreshPermissions()
    }

    fun updatePower(block: (AgentPowerSetting) -> AgentPowerSetting) {
        scope.launch {
            settingsStore.update { it.copy(agentPower = block(it.agentPower)) }
        }
    }

    fun openPointerOverlaySettings() {
        runCatching {
            context.startActivity(
                Intent(
                    Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:${context.packageName}"),
                ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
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

    fun openLiveUpdateSettings() {
        val opened = runCatching {
            context.startActivity(
                Intent(Settings.ACTION_APP_NOTIFICATION_PROMOTION_SETTINGS).apply {
                    putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
            )
        }.isSuccess
        if (!opened) openAppNotificationSettings()
    }

    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    Scaffold(
        topBar = {
            LargeFlexibleTopAppBar(
                title = { Text("虚拟屏与悬浮控制") },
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
            item("virtualScreen") {
                CardGroup(title = { Text("后台虚拟屏") }) {
                    formItem(
                        headlineContent = { Text("后台虚拟屏（Shizuku / Sui）") },
                        supportingContent = {
                            Text("用虚拟屏运行应用，不占用主屏；AI 通过 virtual_screen_* 工具操作它。返回后仍可后台运行。需要 Shizuku / Sui 授权，可在「设备控制」页查看状态并授权。")
                        },
                        leadingContent = { CardGroupIcon(HugeIcons.PictureInPicture01) },
                    ) {
                        val statusColor = when (virtualDisplay.phase) {
                            VirtualDisplayPhase.RUNNING -> MaterialTheme.colorScheme.primary
                            VirtualDisplayPhase.ERROR -> MaterialTheme.colorScheme.error
                            VirtualDisplayPhase.PREPARING, VirtualDisplayPhase.STARTING -> MaterialTheme.colorScheme.tertiary
                            VirtualDisplayPhase.IDLE -> MaterialTheme.colorScheme.onSurfaceVariant
                        }
                        Text(
                            text = when (virtualDisplay.phase) {
                                VirtualDisplayPhase.IDLE -> "当前状态：未运行"
                                VirtualDisplayPhase.PREPARING -> "当前状态：正在准备虚拟屏…"
                                VirtualDisplayPhase.STARTING -> "当前状态：正在启动应用…"
                                VirtualDisplayPhase.RUNNING -> {
                                    val app = virtualDisplay.appLabel ?: virtualDisplay.packageName
                                    "当前状态：运行中" + (app?.takeIf { it.isNotBlank() }?.let { " · $it" } ?: "")
                                }
                                VirtualDisplayPhase.ERROR -> {
                                    val error = virtualDisplay.error?.takeIf { it.isNotBlank() }
                                    "当前状态：启动失败" + (error?.let { " · $it" } ?: "")
                                }
                            },
                            style = MaterialTheme.typography.labelLarge,
                            color = statusColor,
                        )
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            FilledTonalButton(onClick = { navController.navigate(Screen.VirtualScreen) }) {
                                Text("打开虚拟屏")
                            }
                            FilledTonalButton(
                                onClick = { scope.launch { VirtualDisplayManager.stop() } },
                                enabled = virtualDisplay.phase != VirtualDisplayPhase.IDLE,
                            ) {
                                Text("停止")
                            }
                        }
                    }
                }
            }

            item("overlay") {
                CardGroup(title = { Text("悬浮窗与实时状态") }) {
                    formItem(
                        headlineContent = { Text("鼠标指针悬浮层权限（仅用于主屏鼠标指针）") },
                        supportingContent = {
                            Text(
                                if (overlayGranted) {
                                    "已授予：AI 操作主屏时会显示鼠标指针。该悬浮层不可触摸、不拦截操作，只用于主屏鼠标指针，不承载灵动岛或控制面板。"
                                } else {
                                    "未授予：AI 操作主屏时不会显示鼠标指针。此权限仅用于主屏鼠标指针；灵动岛 / 实时状态使用系统 Live Update 通知，不需要悬浮窗。"
                                }
                            )
                        },
                        leadingContent = { CardGroupIcon(HugeIcons.CursorPointer01) },
                    ) {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Button(onClick = { openPointerOverlaySettings() }) {
                                Text(if (overlayGranted) "重新授权鼠标指针悬浮层" else "授权鼠标指针悬浮层")
                            }
                        }
                    }
                    formItem(
                        headlineContent = { Text("实时状态：系统流体云（Live Update）") },
                        supportingContent = {
                            Text("运行状态、虚拟屏、通话与敏感权限通过 Android 16 Live Update 常驻通知展示；ColorOS 16/17 会将其提升为系统流体云胶囊 / 卡片，其他系统显示为普通常驻通知（同样带「虚拟屏」按钮与「强制打断 / 打开 Air-Ko」操作）。不依赖悬浮窗。")
                        },
                        leadingContent = { CardGroupIcon(HugeIcons.Notification01) },
                    ) {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            FilledTonalButton(onClick = { AgentControlService.start(context) }) {
                                Text("显示实时控制通知（流体云）")
                            }
                            if (!notificationsEnabled) {
                                TextButton(onClick = { openAppNotificationSettings() }) { Text("去允许通知") }
                            }
                        }
                        if (!notificationsEnabled) {
                            Text(
                                text = "系统通知权限尚未允许：流体云 / Live Update 通知不会显示，请先允许通知。",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error,
                            )
                        }
                        if (Build.VERSION.SDK_INT < 36) {
                            Text(
                                text = "当前系统低于 Android 16：不支持 Live Updates，将只显示普通常驻通知。",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        } else if (liveUpdatesAllowed) {
                            Text(
                                text = "系统已允许本应用在「实时活动」上显示。回到桌面后顶部胶囊即流体云，点胶囊可出现「虚拟屏 / 强制打断」等操作。",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        } else {
                            Text(
                                text = "系统默认关闭了本应用的实时活动：不开启的话，通知只会留在通知栏，不会上岛（流体云）。请点「开启系统流体云」，打开「Show Live Updates on Live Alerts / 在实时活动上显示」后返回。",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error,
                            )
                            Button(onClick = { openLiveUpdateSettings() }) {
                                Text("开启系统流体云（实时活动）")
                            }
                        }
                    }
                }
            }

            item("sensitivePermissions") {
                CardGroup(title = { Text("敏感权限说明") }) {
                    item(
                        headlineContent = { Text("虚拟屏与屏幕控制") },
                        supportingContent = {
                            Text("虚拟屏通过 Shizuku / Sui 创建；屏幕控制经无障碍服务读取界面并执行操作。运行期间系统流体云 / 通知会显示“虚拟屏”或“屏幕控制”，这是预期提醒。")
                        },
                        leadingContent = { CardGroupIcon(HugeIcons.PictureInPictureOn) },
                    )
                    item(
                        headlineContent = { Text("悬浮窗（仅主屏鼠标指针）") },
                        supportingContent = {
                            Text("不可触摸、不拦截操作，也不承载灵动岛 / 控制面板；不需要为流体云授权悬浮窗。")
                        },
                        leadingContent = { CardGroupIcon(HugeIcons.CursorPointer01) },
                    )
                    item(
                        headlineContent = { Text("通知使用权与通知权限") },
                        supportingContent = {
                            Text("通知使用权仅用于主动助手读取最近通知（可在「通知偏好 → 主动助手」关闭）；通知权限用于系统流体云实时状态与主动提醒。")
                        },
                        leadingContent = { CardGroupIcon(HugeIcons.Notification01) },
                    )
                    item(
                        headlineContent = { Text("麦克风与摄像头") },
                        supportingContent = {
                            Text("仅在语音 / 视频通话时于通话界面内申请；通话期间系统流体云会显示“通话中”。所有敏感能力均不静默索取。")
                        },
                        leadingContent = { CardGroupIcon(HugeIcons.Shield01) },
                    )
                }
            }

            item("power") {
                CardGroup(title = { Text("熄屏与后台") }) {
                    switchItem(
                        checked = power.allowAutoScreenOffWhenIdle,
                        onCheckedChange = { v -> updatePower { it.copy(allowAutoScreenOffWhenIdle = v) } },
                        headlineContent = { Text("空闲时允许自动熄屏") },
                        supportingContent = { Text("关闭后，停在聊天页时保持屏幕常亮（由 App 的 keepScreenOn 实现）。") },
                    )
                    switchItem(
                        checked = power.keepScreenOnWhileRunning,
                        onCheckedChange = { v -> updatePower { it.copy(keepScreenOnWhileRunning = v) } },
                        headlineContent = { Text("Agent 运行时保持屏幕常亮") },
                        supportingContent = { Text("仍在聊天页时，Agent 任务运行中保持亮屏；即使熄屏也允许继续运行（见下一项）。") },
                    )
                    switchItem(
                        checked = power.allowBackgroundRunAfterScreenOff,
                        onCheckedChange = { v -> updatePower { it.copy(allowBackgroundRunAfterScreenOff = v) } },
                        headlineContent = { Text("熄屏/切后台后继续运行") },
                        supportingContent = { Text("使用前台服务让工具循环继续；关闭后，熄屏时不保证长任务持续。") },
                    )
                    switchItem(
                        checked = power.holdWakeLockWhileRunning,
                        onCheckedChange = { v -> updatePower { it.copy(holdWakeLockWhileRunning = v) } },
                        headlineContent = { Text("运行时持有 CPU 唤醒锁") },
                        supportingContent = { Text("额外用 partial wake lock 降低熄屏后 CPU 深睡导致的中断（更耗电）。") },
                    )
                }
            }
        }
    }
}
