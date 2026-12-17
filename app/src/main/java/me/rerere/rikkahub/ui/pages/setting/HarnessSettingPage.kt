package me.rerere.rikkahub.ui.pages.setting

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.LargeFlexibleTopAppBar
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.Brain02
import me.rerere.hugeicons.stroke.UserMultiple
import me.rerere.rikkahub.R
import me.rerere.rikkahub.data.datastore.HarnessSetting
import me.rerere.rikkahub.ui.components.nav.BackButton
import me.rerere.rikkahub.ui.components.ui.CardGroup
import me.rerere.rikkahub.ui.components.ui.CardGroupIcon
import me.rerere.rikkahub.ui.components.ui.CardGroupValue
import me.rerere.rikkahub.ui.components.ui.switchItem
import me.rerere.rikkahub.ui.pages.setting.components.NumberStepper
import me.rerere.rikkahub.ui.theme.CustomColors
import me.rerere.rikkahub.utils.plus
import org.koin.androidx.compose.koinViewModel

/**
 * Harness 调参页。
 *
 * 总开关默认关闭：关闭时完全使用内置常量；开启后使用下面的自定义值。
 */
@Composable
fun HarnessSettingPage(vm: SettingVM = koinViewModel()) {
    val settings by vm.settings.collectAsStateWithLifecycle()
    val harness = settings.harness

    fun update(block: (HarnessSetting) -> HarnessSetting) {
        vm.updateSettings { it.copy(harness = block(it.harness)) }
    }

    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    Scaffold(
        topBar = {
            LargeFlexibleTopAppBar(
                title = { Text(stringResource(R.string.harness_page_title)) },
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
            contentPadding = innerPadding + PaddingValues(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            item {
                CardGroup {
                    switchItem(
                        checked = harness.customEnabled,
                        onCheckedChange = { checked ->
                            update { it.copy(customEnabled = checked) }
                        },
                        headlineContent = { Text(stringResource(R.string.harness_custom_title)) },
                        supportingContent = { Text(stringResource(R.string.harness_custom_desc)) },
                    )
                }
            }

            if (harness.customEnabled) {
                item {
                    CardGroup {
                        // W3（第 3 条）：内建步数/工具调用数硬上限已取消，循环由真实结束、用户停止、
                        // 等待审批或上下文/并发资源阀门决定。maxSteps 字段仅为旧配置兼容保留，不再生效。
                        formItem(
                            headlineContent = { Text("工具循环步数") },
                            supportingContent = { Text("已取消内建上限（DSH 式）：可一直执行到任务完成、你点击停止、等待审批或触发上下文/子智能体资源阀门；再也不会在 32 步时静默结束。") },
                            trailingContent = { CardGroupValue("无上限") },
                        ) {}
                        formItem(
                            headlineContent = { Text(stringResource(R.string.harness_context_budget)) },
                            supportingContent = { Text(stringResource(R.string.harness_context_budget_desc)) },
                            trailingContent = {
                                CardGroupValue(
                                    if (harness.contextTokenBudget == 0) "Auto"
                                    else (harness.contextTokenBudget / 1024).toString() + "K"
                                )
                            },
                        ) {
                            Slider(
                                value = harness.contextTokenBudget.toFloat(),
                                onValueChange = { value ->
                                    val snapped = if (value <= 0f) 0
                                        else (value / 4096f).toInt().coerceAtLeast(1) * 4096
                                    update { it.copy(contextTokenBudget = snapped) }
                                },
                                valueRange = 0f..262144f,
                                steps = 63,
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                        formItem(
                            headlineContent = { Text(stringResource(R.string.harness_tool_output)) },
                            supportingContent = { Text(stringResource(R.string.harness_tool_output_desc)) },
                            trailingContent = { CardGroupValue("${harness.toolOutputKb} KB") },
                        ) {
                            Slider(
                                value = harness.toolOutputKb.toFloat(),
                                onValueChange = { value ->
                                    update { it.copy(toolOutputKb = value.toInt()) }
                                },
                                valueRange = 4f..256f,
                                steps = 62,
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                        formItem(
                            headlineContent = { Text(stringResource(R.string.harness_retries)) },
                            supportingContent = { Text(stringResource(R.string.harness_retries_desc)) },
                            trailingContent = { CardGroupValue("${harness.networkRetries}") },
                        ) {
                            Slider(
                                value = harness.networkRetries.toFloat(),
                                onValueChange = { value ->
                                    update { it.copy(networkRetries = value.toInt()) }
                                },
                                valueRange = 0f..5f,
                                steps = 4,
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                    }
                }
            }

            // 子智能体与向量记忆始终可改：它们直接读 settings.harness.*，不依赖上面的自定义 Harness 开关。
            // （原「Agent 实验室」按内容分发到这里，不再有单独的实验室页面。）
            item {
                CardGroup(title = { Text("子智能体") }) {
                    formItem(
                        headlineContent = { Text("派生子智能体") },
                        supportingContent = {
                            Text("AI 可以用 subagent_spawn 把独立任务交给子智能体，子智能体拥有同样的工具，但未经用户批准的操作只能返回拒绝；后台子智能体可用 subagent_result 取回结果。顶栏会显示运行数。")
                        },
                        leadingContent = { CardGroupIcon(HugeIcons.UserMultiple) },
                    ) {
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            NumberStepper("最大深度", harness.subagentMaxDepth, 0..8) { v ->
                                update { it.copy(subagentMaxDepth = v) }
                            }
                            NumberStepper("同时活跃", harness.subagentMaxActive, 0..32) { v ->
                                update { it.copy(subagentMaxActive = v) }
                            }
                        }
                        Text(
                            text = "默认 1 层 / 8 个，与 DSH 默认一致；0 表示禁止。运行中可在对话顶栏看到“子智能体 x · 后台 y”。这两项始终生效，不依赖上方的自定义 Harness 开关。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }

            item {
                CardGroup(title = { Text("向量记忆（实验）") }) {
                    switchItem(
                        checked = harness.vectorMemoryEnabled,
                        onCheckedChange = { v -> update { it.copy(vectorMemoryEnabled = v) } },
                        headlineContent = { Text("启用本地向量记忆检索") },
                        supportingContent = {
                            Text("用本地特征哈希向量（非远程 embedding、非语义模型）按当前用户消息给相关记忆片段加分，并把最相关的 4 条附在完整记忆之后。实验性质，可能不准确。")
                        },
                        leadingContent = { CardGroupIcon(HugeIcons.Brain02) },
                    )
                }
            }
        }
    }
}
