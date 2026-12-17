package me.rerere.rikkahub.ui.components.agent

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import me.rerere.rikkahub.agentcontrol.AgentControlHub
import me.rerere.rikkahub.data.datastore.AgentPowerSetting

/**
 * Chat-header surfaces for the Agent features.
 *
 * 虚拟屏 / 语音通话 / 视频通话入口已改为 ChatPage 顶栏的三个 IconButton（位于设备控制红绿灯与终端
 * 图标之间）；输入框上方不再有文字入口或运行条。这里只保留：
 * - 顶栏子智能体运行计数（[AgentTopBarStatus]）；
 * - 熄屏 / 后台运行所需的 keepScreenOn 行为（[AgentPowerEffect]）。
 */

/** Compact top-bar marker of child agents, so they are visible while scrolled away. */
@Composable
fun AgentTopBarStatus(onClick: () -> Unit = {}) {
    val hub by AgentControlHub.state.collectAsStateWithLifecycle()
    if (hub.activeSubagents > 0) {
        Surface(onClick = onClick, shape = RoundedCornerShape(999.dp), color = MaterialTheme.colorScheme.tertiaryContainer) {
            Text(
                "子智能体 ${hub.activeSubagents}" + if (hub.backgroundSubagents > 0) " · 后台 ${hub.backgroundSubagents}" else "",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onTertiaryContainer,
                fontWeight = FontWeight.Medium,
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
            )
        }
        Spacer(Modifier.width(2.dp))
    }
}

/**
 * Applies the opt-in "keep screen on" behavior from Settings -> Device Control -> 虚拟屏与悬浮控制
 * (items 21/22). Leaving both switches off (the defaults) never touches the system's auto screen-off
 * policy. Background continuation itself is handled by AgentControlService (the same foreground
 * service that owns the system Live Update notification) and its optional partial wake lock.
 */
@Composable
fun AgentPowerEffect(power: AgentPowerSetting) {
    val view = LocalView.current
    val hub by AgentControlHub.state.collectAsStateWithLifecycle()
    val busy = hub.runActive || hub.activeSubagents > 0
    DisposableEffect(view, power.allowAutoScreenOffWhenIdle, power.keepScreenOnWhileRunning, busy) {
        val previous = view.keepScreenOn
        view.keepScreenOn = !power.allowAutoScreenOffWhenIdle || (power.keepScreenOnWhileRunning && busy)
        onDispose { view.keepScreenOn = previous }
    }
}
