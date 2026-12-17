package me.rerere.rikkahub.ui.pages.setting

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.LargeFlexibleTopAppBar
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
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
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.ArrowRight01
import me.rerere.hugeicons.stroke.PictureInPicture01
import me.rerere.hugeicons.stroke.PictureInPictureOn
import me.rerere.rikkahub.Screen
import me.rerere.rikkahub.ui.components.nav.BackButton
import me.rerere.rikkahub.ui.components.ui.CardGroup
import me.rerere.rikkahub.ui.components.ui.CardGroupIcon
import me.rerere.rikkahub.ui.components.ui.switchItem
import me.rerere.rikkahub.ui.context.LocalNavController
import me.rerere.rikkahub.ui.theme.CustomColors
import me.rerere.rikkahub.utils.plus
import me.rerere.rikkahub.virtualscreen.VirtualDisplayManager
import me.rerere.rikkahub.virtualscreen.VirtualDisplayPhase
import me.rerere.rikkahub.virtualscreen.VirtualScreenSettings

/**
 * 虚拟屏设置：只保留虚拟屏开关、分辨率、最多同时虚拟屏数、打开/停止与刷新。
 * 权限入口统一由「权限」设置页负责（悬浮窗/通知/Shizuku 等不在此页重复）。
 * 分辨率与并发数存放在独立的 SharedPreferences（[VirtualScreenSettings]），不经过 Settings.kt。
 */
@Composable
fun VirtualScreenSettingsPage() {
    val context = LocalContext.current
    val navController = LocalNavController.current
    val scope = rememberCoroutineScope()
    val state by VirtualDisplayManager.state.collectAsStateWithLifecycle()

    var targetWidth by remember { mutableStateOf(VirtualScreenSettings.targetWidth(context)) }
    var maxSessions by remember { mutableStateOf(VirtualScreenSettings.maxSessions(context)) }
    var showResolutionDialog by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }

    fun refresh() {
        targetWidth = VirtualScreenSettings.targetWidth(context)
        maxSessions = VirtualScreenSettings.maxSessions(context)
        VirtualDisplayManager.init(context)
        VirtualDisplayManager.refreshSettings()
    }

    LaunchedEffect(Unit) { refresh() }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { refresh() }

    val running = state.sessions.isNotEmpty()
    val active = running || state.pendingOpens > 0
    val currentMetrics = remember(targetWidth) { VirtualDisplayManager.metricsFor(context, targetWidth) }
    val statusText = when {
        running -> "运行中 · ${state.sessions.size} 个" + (state.appLabel?.let { " · 当前：$it" } ?: "")
        state.pendingOpens > 0 -> "正在启动虚拟屏…"
        state.phase == VirtualDisplayPhase.ERROR -> "启动失败" + (state.error?.takeIf { it.isNotBlank() }?.let { " · $it" } ?: "")
        else -> "未运行"
    }
    val statusColor = when {
        running -> MaterialTheme.colorScheme.primary
        state.pendingOpens > 0 -> MaterialTheme.colorScheme.tertiary
        state.phase == VirtualDisplayPhase.ERROR -> MaterialTheme.colorScheme.error
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    val currentResolutionLabel = if (targetWidth == VirtualScreenSettings.AUTO_WIDTH) {
        "自动（原生）"
    } else {
        "${targetWidth} px"
    }

    fun stopAll() {
        if (busy) return
        scope.launch {
            busy = true
            try {
                VirtualDisplayManager.stopAll()
            } finally {
                busy = false
            }
        }
    }

    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    Scaffold(
        topBar = {
            LargeFlexibleTopAppBar(
                title = { Text("虚拟屏") },
                navigationIcon = { BackButton() },
                actions = { TextButton(onClick = { refresh() }) { Text("刷新") } },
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
                    switchItem(
                        checked = active,
                        onCheckedChange = { checked ->
                            if (checked) {
                                // 打开开关 = 进入虚拟屏页选择/查看应用。
                                if (!busy) navController.navigate(Screen.VirtualScreen)
                            } else {
                                stopAll()
                            }
                        },
                        leadingContent = { CardGroupIcon(HugeIcons.PictureInPicture01) },
                        headlineContent = { Text("后台虚拟屏") },
                        supportingContent = { Text("开：进入虚拟屏页；关：停止全部会话。在后台运行应用，不占用主屏。") },
                    )
                    formItem(
                        headlineContent = { Text("运行状态") },
                        supportingContent = {
                            Text(
                                text = statusText,
                                style = MaterialTheme.typography.labelLarge,
                                color = statusColor,
                            )
                        },
                    ) {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            FilledTonalButton(onClick = { navController.navigate(Screen.VirtualScreen) }) {
                                Text("打开虚拟屏")
                            }
                            FilledTonalButton(onClick = { stopAll() }, enabled = active && !busy) {
                                Text("停止全部")
                            }
                        }
                    }
                    item(
                        onClick = { showResolutionDialog = true },
                        headlineContent = { Text("虚拟屏分辨率") },
                        supportingContent = {
                            Text("当前：$currentResolutionLabel · ${currentMetrics.width}×${currentMetrics.height} · ${currentMetrics.dpi} dpi · 新会话生效")
                        },
                        leadingContent = { CardGroupIcon(HugeIcons.PictureInPictureOn) },
                        trailingContent = { Icon(HugeIcons.ArrowRight01, contentDescription = null) },
                    )
                    formItem(
                        headlineContent = { Text("最多同时虚拟屏") },
                        supportingContent = { Text("当前 $maxSessions 个 · 可选 1–4") },
                    ) {
                        SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                            (VirtualScreenSettings.MIN_SESSIONS..VirtualScreenSettings.MAX_SESSIONS).forEachIndexed { index, count ->
                                SegmentedButton(
                                    selected = maxSessions == count,
                                    onClick = {
                                        VirtualScreenSettings.setMaxSessions(context, count)
                                        maxSessions = count
                                        VirtualDisplayManager.refreshSettings()
                                    },
                                    shape = SegmentedButtonDefaults.itemShape(index = index, count = VirtualScreenSettings.MAX_SESSIONS),
                                ) {
                                    Text("$count")
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (showResolutionDialog) {
        AlertDialog(
            onDismissRequest = { showResolutionDialog = false },
            title = { Text("虚拟屏分辨率") },
            text = {
                Column(modifier = Modifier.fillMaxWidth()) {
                    Text(
                        "按当前屏幕宽高比缩放，DPI 同比例；新会话生效。Auto 为原生分辨率（最清晰、最耗资源）。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(8.dp))
                    VirtualScreenSettings.WIDTH_OPTIONS.forEach { option ->
                        val optionMetrics = VirtualDisplayManager.metricsFor(context, option)
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    VirtualScreenSettings.setTargetWidth(context, option)
                                    targetWidth = option
                                    VirtualDisplayManager.refreshSettings()
                                    showResolutionDialog = false
                                }
                                .padding(vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RadioButton(selected = targetWidth == option, onClick = null)
                            Column(modifier = Modifier.padding(start = 8.dp)) {
                                Text(
                                    text = when (option) {
                                        VirtualScreenSettings.AUTO_WIDTH -> "自动（原生）"
                                        VirtualScreenSettings.DEFAULT_WIDTH -> "宽 $option px（默认）"
                                        else -> "宽 $option px"
                                    },
                                )
                                Text(
                                    text = "${optionMetrics.width}×${optionMetrics.height} · ${optionMetrics.dpi} dpi",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showResolutionDialog = false }) { Text("关闭") }
            },
        )
    }
}
