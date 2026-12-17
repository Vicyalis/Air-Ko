package me.rerere.rikkahub.ui.pages.setting

import android.Manifest
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.os.Process
import android.provider.Settings
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.LargeFlexibleTopAppBar
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.BatteryFull
import me.rerere.hugeicons.stroke.Calendar03
import me.rerere.hugeicons.stroke.Camera01
import me.rerere.hugeicons.stroke.Clock01
import me.rerere.hugeicons.stroke.CursorPointer01
import me.rerere.hugeicons.stroke.Download01
import me.rerere.hugeicons.stroke.Internet
import me.rerere.hugeicons.stroke.Mic01
import me.rerere.hugeicons.stroke.Notification01
import me.rerere.hugeicons.stroke.Notification02
import me.rerere.hugeicons.stroke.ServerStack01
import me.rerere.hugeicons.stroke.Shield01
import me.rerere.hugeicons.stroke.ShieldKey
import me.rerere.hugeicons.stroke.SmartPhone01
import me.rerere.hugeicons.stroke.Zap
import kotlinx.coroutines.launch
import me.rerere.rikkahub.data.datastore.AgentPowerSetting
import me.rerere.rikkahub.data.datastore.SettingsStore
import me.rerere.rikkahub.data.security.GlobalApprovalMode
import me.rerere.rikkahub.data.security.GlobalApprovalPolicy
import me.rerere.rikkahub.device.DeviceControlLevel
import me.rerere.rikkahub.device.DeviceControlState
import me.rerere.rikkahub.device.DeviceControlWatchdog
import me.rerere.rikkahub.device.DeviceDownloader
import me.rerere.rikkahub.device.ShizukuState
import me.rerere.rikkahub.device.ShizukuSupport
import me.rerere.rikkahub.proactive.ProactiveSettingsCheck
import me.rerere.rikkahub.ui.components.nav.BackButton
import me.rerere.rikkahub.ui.components.ui.CardGroup
import me.rerere.rikkahub.ui.components.ui.CardGroupIcon
import me.rerere.rikkahub.ui.components.ui.CardGroupScope
import me.rerere.rikkahub.ui.components.ui.switchItem
import me.rerere.rikkahub.ui.components.ui.ConnectedChoiceButtons
import me.rerere.rikkahub.ui.components.ui.ConnectedChoiceLabel
import me.rerere.rikkahub.ui.context.LocalToaster
import me.rerere.rikkahub.ui.theme.CustomColors
import me.rerere.rikkahub.utils.hasUsageStatsPermission
import me.rerere.rikkahub.utils.openUrl
import me.rerere.rikkahub.utils.writeClipboardText
import org.koin.compose.koinInject
import me.rerere.ui.toast.ToastType
import rikka.shizuku.Shizuku

/**
 * 权限与审查：集中展示所有系统权限 / 特殊访问的状态，点一条直达对应系统设置；
 * 顶部是全局工具审批策略（全部审查 / 跟随单项 / 全部放行）。
 *
 * 口径：页面只做「状态 + 一键跳转」，长解释不放这里；设备控制运行配置与审计仍在设备控制页。
 */
@Composable
fun PermissionsPage() {
    val context = LocalContext.current
    val toaster = LocalToaster.current
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    val deviceStatus by DeviceControlState.status.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val settingsStore: SettingsStore = koinInject()
    val settings by settingsStore.settingsFlow.collectAsStateWithLifecycle()
    val power = settings.agentPower
    fun updatePower(block: (AgentPowerSetting) -> AgentPowerSetting) {
        scope.launch { settingsStore.update { it.copy(agentPower = block(it.agentPower)) } }
    }

    var refreshTick by remember { mutableIntStateOf(0) }
    var approvalMode by remember { mutableStateOf(GlobalApprovalPolicy.mode(context)) }

    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        // 从系统设置返回后刷新所有状态（无障碍连接态也在这里重算）
        DeviceControlState.refresh(context)
        approvalMode = GlobalApprovalPolicy.mode(context)
        refreshTick++
    }

    DisposableEffect(Unit) {
        val listener = Shizuku.OnRequestPermissionResultListener { _, _ -> refreshTick++ }
        ShizukuSupport.addPermissionListener(listener)
        onDispose { ShizukuSupport.removePermissionListener(listener) }
    }

    val notificationsGranted = remember(refreshTick) {
        NotificationManagerCompat.from(context).areNotificationsEnabled()
    }
    val overlayGranted = remember(refreshTick) { Settings.canDrawOverlays(context) }
    val notificationListenerGranted = remember(refreshTick) {
        ProactiveSettingsCheck.canUseNotificationListener(context)
    }
    val shizukuInfo = remember(refreshTick) { ShizukuSupport.info() }
    val cameraGranted = remember(refreshTick) {
        isRuntimePermissionGranted(context, Manifest.permission.CAMERA) &&
            isAppOpAllowed(context, android.app.AppOpsManager.OPSTR_CAMERA)
    }
    val microphoneGranted = remember(refreshTick) {
        isRuntimePermissionGranted(context, Manifest.permission.RECORD_AUDIO) &&
            isAppOpAllowed(context, android.app.AppOpsManager.OPSTR_RECORD_AUDIO)
    }
    val liveUpdateSupported = remember { Build.VERSION.SDK_INT >= 36 }
    val liveUpdateGranted = remember(refreshTick) { canPostLiveUpdates(context) }
    val batteryExempt = remember(refreshTick) { isIgnoringBatteryOptimizations(context) }
    val calendarReadGranted = remember(refreshTick) {
        isRuntimePermissionGranted(context, Manifest.permission.READ_CALENDAR)
    }
    val calendarWriteGranted = remember(refreshTick) {
        isRuntimePermissionGranted(context, Manifest.permission.WRITE_CALENDAR)
    }
    val usageAccessGranted = remember(refreshTick) { context.hasUsageStatsPermission() }
    val localNetworkSupported = remember { Build.VERSION.SDK_INT >= 37 }
    val localNetworkGranted = remember(refreshTick) {
        isRuntimePermissionGranted(context, Manifest.permission.ACCESS_LOCAL_NETWORK)
    }
    val allFilesGranted = remember(refreshTick) { DeviceDownloader.hasAllFilesAccess(context) }
    val secureSettingsGranted = remember(refreshTick) {
        DeviceControlWatchdog.canWriteSecureSettings(context)
    }

    fun openSystem(action: () -> Boolean) {
        if (!action()) {
            toaster.show(message = "打不开系统设置", type = ToastType.Warning)
        }
    }

    val containerColor = MaterialTheme.colorScheme.secondaryContainer
    val contentColor = MaterialTheme.colorScheme.onSecondaryContainer

    Scaffold(
        topBar = {
            LargeFlexibleTopAppBar(
                title = { Text("权限与审查") },
                navigationIcon = { BackButton() },
                scrollBehavior = scrollBehavior,
                colors = CustomColors.topBarColors,
            )
        },
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        containerColor = CustomColors.topBarColors.containerColor,
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(
                top = innerPadding.calculateTopPadding(),
                bottom = innerPadding.calculateBottomPadding() + 32.dp,
                start = 16.dp,
                end = 16.dp,
            ),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            item("approvalPolicy") {
                CardGroup(title = { Text("审批策略") }) {
                    formItem(
                        headlineContent = { Text("执行前询问") },
                        supportingContent = { Text(approvalMode.description) },
                        leadingContent = {
                            CardGroupIcon(
                                HugeIcons.Shield01,
                                containerColor = containerColor,
                                contentColor = contentColor,
                            )
                        },
                    ) {
                        ConnectedChoiceButtons(
                            options = GlobalApprovalMode.entries,
                            selected = approvalMode,
                            onSelect = { mode ->
                                GlobalApprovalPolicy.setMode(context, mode)
                                approvalMode = mode
                            },
                        ) { mode, selected ->
                            ConnectedChoiceLabel(text = mode.label, selected = selected)
                        }
                    }
                }
            }

            item("notifications") {
                CardGroup(title = { Text("通知与提醒") }) {
                    permissionRow(
                        icon = HugeIcons.Notification01,
                        title = "通知权限",
                        status = if (notificationsGranted) "已允许" else "未允许",
                        granted = notificationsGranted,
                        containerColor = containerColor,
                        contentColor = contentColor,
                        onClick = { openSystem { context.openAppNotificationSettings() } },
                    )
                    permissionRow(
                        icon = HugeIcons.Zap,
                        title = "实时活动（流体云）",
                        status = when {
                            !liveUpdateSupported -> "系统不支持"
                            liveUpdateGranted -> "已允许"
                            else -> "未允许"
                        },
                        granted = liveUpdateGranted,
                        containerColor = containerColor,
                        contentColor = contentColor,
                        actionLabel = if (liveUpdateSupported) "去设置" else null,
                        onClick = if (liveUpdateSupported) {
                            { openSystem { context.openLiveUpdateSettings() } }
                        } else null,
                    )
                    permissionRow(
                        icon = HugeIcons.Notification02,
                        title = "通知使用权",
                        status = if (notificationListenerGranted) "已授权" else "未授权",
                        granted = notificationListenerGranted,
                        containerColor = containerColor,
                        contentColor = contentColor,
                        onClick = { openSystem { context.openNotificationListenerSettings() } },
                    )
                }
            }

            item("deviceControl") {
                CardGroup(title = { Text("设备控制") }) {
                    permissionRow(
                        icon = HugeIcons.SmartPhone01,
                        title = "无障碍服务",
                        status = when (deviceStatus.level) {
                            DeviceControlLevel.Ready -> "已连接"
                            DeviceControlLevel.Stale -> "已授权未连接"
                            DeviceControlLevel.Disabled -> "未开启"
                        },
                        granted = deviceStatus.level == DeviceControlLevel.Ready,
                        containerColor = containerColor,
                        contentColor = contentColor,
                        onClick = { openSystem { context.openAccessibilityServiceSettings() } },
                    )
                    permissionRow(
                        icon = HugeIcons.CursorPointer01,
                        title = "悬浮窗（鼠标指针）",
                        status = if (overlayGranted) "已允许" else "未允许",
                        granted = overlayGranted,
                        containerColor = containerColor,
                        contentColor = contentColor,
                        onClick = { openSystem { context.openOverlaySettings() } },
                    )
                    permissionRow(
                        icon = HugeIcons.ServerStack01,
                        title = "Shizuku（高级能力）",
                        status = when (shizukuInfo.state) {
                            ShizukuState.Ready -> "已就绪 · " + if (shizukuInfo.isRoot) "root" else "shell"
                            ShizukuState.PermissionNeeded -> "未授权"
                            ShizukuState.NotRunning -> "未运行"
                            ShizukuState.Unsupported -> "版本过旧"
                        },
                        granted = shizukuInfo.state == ShizukuState.Ready,
                        containerColor = containerColor,
                        contentColor = contentColor,
                        actionLabel = when (shizukuInfo.state) {
                            ShizukuState.PermissionNeeded -> "授权"
                            ShizukuState.NotRunning, ShizukuState.Unsupported -> "打开"
                            ShizukuState.Ready -> null
                        },
                        onClick = when (shizukuInfo.state) {
                            ShizukuState.PermissionNeeded -> {
                                { ShizukuSupport.requestPermission() }
                            }
                            ShizukuState.NotRunning, ShizukuState.Unsupported -> {
                                {
                                    if (!openShizukuApp(context)) {
                                        toaster.show(message = "未安装 Shizuku", type = ToastType.Warning)
                                    }
                                }
                            }
                            ShizukuState.Ready -> null
                        },
                    )
                    permissionRow(
                        icon = HugeIcons.ShieldKey,
                        title = "写入安全设置",
                        status = if (secureSettingsGranted) "已授权" else "未授权 · 可 ADB 授予",
                        granted = secureSettingsGranted,
                        containerColor = containerColor,
                        contentColor = contentColor,
                        actionLabel = if (secureSettingsGranted) null else "复制命令",
                        onClick = if (secureSettingsGranted) {
                            null
                        } else {
                            {
                                context.writeClipboardText(
                                    "adb shell pm grant ${context.packageName} " +
                                        "android.permission.WRITE_SECURE_SETTINGS"
                                )
                                toaster.show(message = "已复制 ADB 命令", type = ToastType.Success)
                            }
                        },
                    )
                    permissionRow(
                        icon = HugeIcons.Download01,
                        title = "所有文件访问",
                        status = if (allFilesGranted) "已授权" else "未授权",
                        granted = allFilesGranted,
                        containerColor = containerColor,
                        contentColor = contentColor,
                        onClick = { openSystem { context.openAllFilesAccessSettings() } },
                    )
                }
            }

            item("mediaAndData") {
                CardGroup(title = { Text("影像与数据") }) {
                    permissionRow(
                        icon = HugeIcons.Camera01,
                        title = "相机",
                        status = if (cameraGranted) "已允许" else "未允许",
                        granted = cameraGranted,
                        containerColor = containerColor,
                        contentColor = contentColor,
                        onClick = { openSystem { context.openAppDetailsSettings() } },
                    )
                    permissionRow(
                        icon = HugeIcons.Mic01,
                        title = "麦克风",
                        status = if (microphoneGranted) "已允许" else "未允许",
                        granted = microphoneGranted,
                        containerColor = containerColor,
                        contentColor = contentColor,
                        onClick = { openSystem { context.openAppDetailsSettings() } },
                    )
                    permissionRow(
                        icon = HugeIcons.Calendar03,
                        title = "日历",
                        status = when {
                            calendarReadGranted && calendarWriteGranted -> "已允许"
                            calendarReadGranted || calendarWriteGranted -> "部分允许"
                            else -> "未允许"
                        },
                        granted = calendarReadGranted && calendarWriteGranted,
                        containerColor = containerColor,
                        contentColor = contentColor,
                        onClick = { openSystem { context.openAppDetailsSettings() } },
                    )
                    permissionRow(
                        icon = HugeIcons.Clock01,
                        title = "使用情况访问",
                        status = if (usageAccessGranted) "已授权" else "未授权",
                        granted = usageAccessGranted,
                        containerColor = containerColor,
                        contentColor = contentColor,
                        onClick = { openSystem { context.openUsageAccessSettings() } },
                    )
                    if (localNetworkSupported) {
                        permissionRow(
                            icon = HugeIcons.Internet,
                            title = "本地网络",
                            status = if (localNetworkGranted) "已允许" else "未允许",
                            granted = localNetworkGranted,
                            containerColor = containerColor,
                            contentColor = contentColor,
                            onClick = { openSystem { context.openAppDetailsSettings() } },
                        )
                    }
                }
            }

            item("background") {
                CardGroup(title = { Text("后台运行") }) {
                    permissionRow(
                        icon = HugeIcons.BatteryFull,
                        title = "忽略电池优化",
                        status = if (batteryExempt) "已忽略（不受限）" else "未忽略（可能被限制）",
                        granted = batteryExempt,
                        containerColor = containerColor,
                        contentColor = contentColor,
                        onClick = { openSystem { context.openBatteryOptimizationSettings() } },
                    )
                }
            }

            item("agentPower") {
                CardGroup(title = { Text("Agent 运行与熄屏") }) {
                    switchItem(
                        checked = power.allowAutoScreenOffWhenIdle,
                        onCheckedChange = { v -> updatePower { it.copy(allowAutoScreenOffWhenIdle = v) } },
                        headlineContent = { Text("空闲时允许自动熄屏") },
                    )
                    switchItem(
                        checked = power.keepScreenOnWhileRunning,
                        onCheckedChange = { v -> updatePower { it.copy(keepScreenOnWhileRunning = v) } },
                        headlineContent = { Text("运行时保持亮屏") },
                    )
                    switchItem(
                        checked = power.allowBackgroundRunAfterScreenOff,
                        onCheckedChange = { v -> updatePower { it.copy(allowBackgroundRunAfterScreenOff = v) } },
                        headlineContent = { Text("熄屏/切后台后继续运行") },
                    )
                    switchItem(
                        checked = power.holdWakeLockWhileRunning,
                        onCheckedChange = { v -> updatePower { it.copy(holdWakeLockWhileRunning = v) } },
                        headlineContent = { Text("运行时持有唤醒锁") },
                    )
                }
            }
        }
    }
}

/** 权限列表的统一一行：图标 + 名称 + 状态 + 右侧动作按钮（整行同动作）。 */
private fun CardGroupScope.permissionRow(
    icon: ImageVector,
    title: String,
    status: String,
    granted: Boolean,
    containerColor: Color,
    contentColor: Color,
    actionLabel: String? = "去设置",
    onClick: (() -> Unit)? = null,
) {
    val clickable = onClick != null && actionLabel != null
    item(
        onClick = if (clickable) onClick else null,
        leadingContent = {
            CardGroupIcon(icon, containerColor = containerColor, contentColor = contentColor)
        },
        headlineContent = { Text(title) },
        supportingContent = {
            Text(
                text = status,
                color = if (granted) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
            )
        },
        trailingContent = if (clickable) {
            { TextButton(onClick = { onClick?.invoke() }) { Text(actionLabel.orEmpty()) } }
        } else null,
    )
}

// ---------------------------------------------------------------------------------------------
// 状态判断
// ---------------------------------------------------------------------------------------------

private fun isRuntimePermissionGranted(context: Context, permission: String): Boolean =
    ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED

/** 运行时权限已给还不够：系统「隐私」里单独关掉相机/麦克风时 AppOps 会变成 ignored。 */
private fun isAppOpAllowed(context: Context, op: String): Boolean {
    val appOps = context.getSystemService(Context.APP_OPS_SERVICE) as android.app.AppOpsManager
    val mode = runCatching {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            appOps.unsafeCheckOpNoThrow(op, Process.myUid(), context.packageName)
        } else {
            @Suppress("DEPRECATION")
            appOps.checkOpNoThrow(op, Process.myUid(), context.packageName)
        }
    }.getOrDefault(android.app.AppOpsManager.MODE_DEFAULT)
    return mode == android.app.AppOpsManager.MODE_ALLOWED ||
        mode == android.app.AppOpsManager.MODE_DEFAULT ||
        mode == android.app.AppOpsManager.MODE_FOREGROUND
}

/** 流体云 / 实时活动：Android 16（API 36）起由系统管理，可见性看 canPostPromotedNotifications。 */
private fun canPostLiveUpdates(context: Context): Boolean =
    Build.VERSION.SDK_INT >= 36 && runCatching {
        context.getSystemService(NotificationManager::class.java).canPostPromotedNotifications()
    }.getOrDefault(false)

private fun isIgnoringBatteryOptimizations(context: Context): Boolean = runCatching {
    val power = context.getSystemService(Context.POWER_SERVICE) as PowerManager
    power.isIgnoringBatteryOptimizations(context.packageName)
}.getOrDefault(false)

// ---------------------------------------------------------------------------------------------
// 系统设置跳转（主意图打不开时回退到应用详情页）
// ---------------------------------------------------------------------------------------------

private fun Context.tryStartSettings(intent: Intent): Boolean = runCatching {
    startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
}.isSuccess

private fun Context.openAppDetailsSettings(): Boolean = tryStartSettings(
    Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName"))
)

private fun Context.openAppNotificationSettings(): Boolean =
    tryStartSettings(
        Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
            putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
        }
    ) || openAppDetailsSettings()

private fun Context.openOverlaySettings(): Boolean =
    tryStartSettings(
        Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName"))
    ) || openAppDetailsSettings()

private fun Context.openNotificationListenerSettings(): Boolean =
    tryStartSettings(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) ||
        openAppDetailsSettings()

private fun Context.openAccessibilityServiceSettings(): Boolean =
    tryStartSettings(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) || openAppDetailsSettings()

private fun Context.openLiveUpdateSettings(): Boolean =
    tryStartSettings(
        Intent(Settings.ACTION_APP_NOTIFICATION_PROMOTION_SETTINGS).apply {
            putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
        }
    ) || openAppNotificationSettings()

private fun Context.openBatteryOptimizationSettings(): Boolean {
    val direct = tryStartSettings(
        Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
            data = Uri.parse("package:$packageName")
        }
    )
    return direct ||
        tryStartSettings(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) ||
        openAppDetailsSettings()
}

private fun Context.openAllFilesAccessSettings(): Boolean {
    val direct = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        tryStartSettings(
            Intent(
                Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                Uri.parse("package:$packageName"),
            )
        )
    } else {
        false
    }
    return direct || openAppDetailsSettings()
}

private fun Context.openUsageAccessSettings(): Boolean =
    tryStartSettings(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS)) || openAppDetailsSettings()

/** 打开 Shizuku 应用；没装就跳下载页。 */
private fun openShizukuApp(context: Context): Boolean {
    val launchIntent = context.packageManager.getLaunchIntentForPackage("moe.shizuku.privileged.api")
    val launched = launchIntent != null && runCatching {
        context.startActivity(launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }.isSuccess
    if (launched) return true
    return runCatching { context.openUrl("https://shizuku.rikka.app/download/") }.isSuccess
}
