package me.rerere.rikkahub.ui.components.agent

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch
import me.rerere.rikkahub.agentcontrol.AgentControlHub
import me.rerere.rikkahub.data.datastore.AgentPowerSetting
import me.rerere.rikkahub.virtualscreen.VirtualDisplayManager
import me.rerere.rikkahub.virtualscreen.VirtualDisplayPhase

/**
 * Home-page entry for the new Agent surfaces (items 1/9/10/18/19/23):
 * - always-available buttons: virtual screen, voice call, video call, Agent Lab;
 * - a live strip when the virtual screen is running in the background;
 * - live subagent counters (running / background) in the chat header (see AgentTopBarStatus).
 */
@Composable
fun AgentHomePanel(
    onOpenVirtualScreen: () -> Unit,
    onStartVoiceCall: () -> Unit,
    onStartVideoCall: () -> Unit,
    onOpenAgentLab: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val hub by AgentControlHub.state.collectAsStateWithLifecycle()
    val vd by VirtualDisplayManager.state.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    Column(modifier = modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 2.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            HomeChip("虚拟屏", onOpenVirtualScreen)
            HomeChip("语音通话", onStartVoiceCall)
            HomeChip("视频通话", onStartVideoCall)
            Spacer(Modifier.weight(1f))
            FlowTextButton("实验室", onOpenAgentLab)
        }
        if (vd.phase == VirtualDisplayPhase.RUNNING) {
            Surface(shape = RoundedCornerShape(14.dp), color = MaterialTheme.colorScheme.secondaryContainer, modifier = Modifier.fillMaxWidth()) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(start = 12.dp, end = 4.dp, top = 2.dp, bottom = 2.dp)) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("虚拟屏运行中：${vd.appLabel ?: vd.packageName ?: "应用"}", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Medium)
                        Text("主屏不受影响 · 可随时查看或直接触摸", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSecondaryContainer.copy(alpha = 0.75f))
                    }
                    TextButton(onClick = onOpenVirtualScreen) { Text("查看") }
                    TextButton(onClick = { scope.launch { VirtualDisplayManager.stop() } }) { Text("停止") }
                }
            }
        } else if (vd.phase == VirtualDisplayPhase.ERROR && !vd.error.isNullOrBlank()) {
            Text("虚拟屏：${vd.error}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error)
        }
        if (hub.activeSubagents > 0 || hub.backgroundSubagents > 0) {
            Surface(shape = RoundedCornerShape(999.dp), color = MaterialTheme.colorScheme.tertiaryContainer, modifier = Modifier.fillMaxWidth()) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp)) {
                    Text(
                        "子智能体 ${hub.activeSubagents} 个运行中" + if (hub.backgroundSubagents > 0) " · ${hub.backgroundSubagents} 个后台" else "",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onTertiaryContainer,
                    )
                }
            }
        }
    }
}

@Composable
private fun HomeChip(text: String, onClick: () -> Unit) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(999.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
    ) {
        Text(text, style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(horizontal = 11.dp, vertical = 7.dp))
    }
}

@Composable
private fun FlowTextButton(text: String, onClick: () -> Unit) {
    TextButton(onClick = onClick) { Text(text, style = MaterialTheme.typography.labelMedium) }
}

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
 * Applies the opt-in "keep screen on" behavior from Settings -> Agent Lab (items 21/22).
 * Leaving both switches off (the defaults) never touches the system's auto screen-off policy.
 * Background continuation itself is handled by ChatGenerationForegroundService and the
 * optional partial wake lock held by AgentControlService.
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
