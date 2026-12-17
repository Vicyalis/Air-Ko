package me.rerere.rikkahub.ui.pages.setting

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.LargeFlexibleTopAppBar
import androidx.compose.material3.Scaffold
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
import me.rerere.rikkahub.R
import me.rerere.rikkahub.data.datastore.HarnessSetting
import me.rerere.rikkahub.ui.components.nav.BackButton
import me.rerere.rikkahub.ui.components.ui.CardGroup
import me.rerere.rikkahub.ui.components.ui.CardGroupIcon
import me.rerere.rikkahub.ui.components.ui.CardGroupScope
import me.rerere.rikkahub.ui.components.ui.switchItem
import me.rerere.rikkahub.ui.pages.setting.components.AutoNumberStepper
import me.rerere.rikkahub.ui.theme.CustomColors
import me.rerere.rikkahub.utils.plus
import org.koin.androidx.compose.koinViewModel

// 取消 Auto 时使用的数字兜底（保持各项旧默认值）。
private const val DEFAULT_STEPS = 32
private const val DEFAULT_CONTEXT_BUDGET = 32_768
private const val MIN_CONTEXT_BUDGET = 256

// 数值范围只用于步进按钮与输入校验，尽量放宽；Auto 才是“不限制/默认策略”。
private val STEPS_RANGE = 1..1_000_000
private val CONTEXT_RANGE = MIN_CONTEXT_BUDGET..100_000_000
private val TOOL_OUTPUT_RANGE = 1..1_000_000
private val RETRIES_RANGE = 0..10_000
private val DEPTH_RANGE = 0..10_000
private val ACTIVE_RANGE = 0..1_000_000

private val formatSteps: (Int) -> String = { "$it 步" }
private val formatContext: (Int) -> String = { "%,d".format(it) }
private val formatKb: (Int) -> String = { "$it KB" }
private val formatRetries: (Int) -> String = { "$it 次" }
private val formatDepth: (Int) -> String = { "$it 层" }
private val formatActive: (Int) -> String = { "$it 个" }

/**
 * Agent 循环（Harness）调参页。
 *
 * 不再有滑杆和“自定义 Harness”门槛：所有数字项都是同一种 Auto / 数字步进器行。
 * Auto 语义：步数不设上限、上下文预算按模型自动、工具输出不截断、重试沿用默认 3 次、
 * 子智能体默认 1 层 / 8 个同时活跃；数字则直接生效（见 [HarnessSetting] 的解析属性）。
 * 旧版 customEnabled 仅作数据兼容保留，对这些项不再有任何门槛作用。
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
                CardGroup(title = { Text("Agent 循环") }) {
                    harnessNumberRow(
                        title = "工具循环步数",
                        supporting = "Auto 不限步数；数字 = 单轮最多步数",
                        auto = harness.maxSteps <= 0,
                        numericValue = if (harness.maxSteps > 0) harness.maxSteps else DEFAULT_STEPS,
                        range = STEPS_RANGE,
                        autoSummary = "不设上限",
                        valueText = formatSteps,
                        onValueChange = { v -> update { it.copy(maxSteps = v) } },
                        onAutoChange = { auto ->
                            update { it.copy(maxSteps = if (auto) 0 else DEFAULT_STEPS) }
                        },
                    )
                    harnessNumberRow(
                        title = "上下文 Token 预算",
                        supporting = "Auto 按模型上下文自动；数字 = 直接使用的 token 预算（≥256）",
                        auto = harness.contextTokenBudget <= 0,
                        numericValue = if (harness.contextTokenBudget > 0) {
                            harness.contextTokenBudget.coerceAtLeast(MIN_CONTEXT_BUDGET)
                        } else {
                            DEFAULT_CONTEXT_BUDGET
                        },
                        range = CONTEXT_RANGE,
                        autoSummary = "按模型自动",
                        valueText = formatContext,
                        onValueChange = { v -> update { it.copy(contextTokenBudget = v) } },
                        onAutoChange = { auto ->
                            update { it.copy(contextTokenBudget = if (auto) 0 else DEFAULT_CONTEXT_BUDGET) }
                        },
                    )
                    harnessNumberRow(
                        title = "工具输出上限",
                        supporting = "Auto 不截断；数字 = 单个工具输出上限 KB",
                        auto = harness.toolOutputKb <= 0,
                        numericValue = if (harness.toolOutputKb > 0) harness.toolOutputKb else 32,
                        range = TOOL_OUTPUT_RANGE,
                        autoSummary = "不截断",
                        valueText = formatKb,
                        onValueChange = { v -> update { it.copy(toolOutputKb = v) } },
                        onAutoChange = { auto ->
                            update { it.copy(toolOutputKb = if (auto) 0 else HarnessSetting.DEFAULT_TOOL_OUTPUT_KB) }
                        },
                    )
                    harnessNumberRow(
                        title = "网络重试",
                        supporting = "Auto 沿用默认 3 次；数字 = 自定义重试次数",
                        auto = harness.networkRetries == HarnessSetting.AUTO,
                        numericValue = harness.effectiveNetworkRetries,
                        range = RETRIES_RANGE,
                        autoSummary = "默认 ${HarnessSetting.DEFAULT_NETWORK_RETRIES} 次",
                        valueText = formatRetries,
                        onValueChange = { v -> update { it.copy(networkRetries = v) } },
                        onAutoChange = { auto ->
                            update {
                                it.copy(networkRetries = if (auto) HarnessSetting.AUTO else HarnessSetting.DEFAULT_NETWORK_RETRIES)
                            }
                        },
                    )
                    harnessNumberRow(
                        title = "子智能体最大深度",
                        supporting = "0 = 禁止派生；Auto = 默认 1 层",
                        auto = harness.subagentMaxDepth == HarnessSetting.AUTO,
                        numericValue = harness.effectiveSubagentMaxDepth,
                        range = DEPTH_RANGE,
                        autoSummary = "默认 ${HarnessSetting.DEFAULT_SUBAGENT_MAX_DEPTH} 层",
                        valueText = formatDepth,
                        onValueChange = { v -> update { it.copy(subagentMaxDepth = v) } },
                        onAutoChange = { auto ->
                            update {
                                it.copy(subagentMaxDepth = if (auto) HarnessSetting.AUTO else HarnessSetting.DEFAULT_SUBAGENT_MAX_DEPTH)
                            }
                        },
                    )
                    harnessNumberRow(
                        title = "子智能体同时活跃",
                        supporting = "0 = 禁止；Auto = 默认 8 个同时活跃",
                        auto = harness.subagentMaxActive == HarnessSetting.AUTO,
                        numericValue = harness.effectiveSubagentMaxActive,
                        range = ACTIVE_RANGE,
                        autoSummary = "默认 ${HarnessSetting.DEFAULT_SUBAGENT_MAX_ACTIVE} 个",
                        valueText = formatActive,
                        onValueChange = { v -> update { it.copy(subagentMaxActive = v) } },
                        onAutoChange = { auto ->
                            update {
                                it.copy(subagentMaxActive = if (auto) HarnessSetting.AUTO else HarnessSetting.DEFAULT_SUBAGENT_MAX_ACTIVE)
                            }
                        },
                    )
                }
            }

            item {
                CardGroup(title = { Text("向量记忆（实验）") }) {
                    switchItem(
                        checked = harness.vectorMemoryEnabled,
                        onCheckedChange = { v -> update { it.copy(vectorMemoryEnabled = v) } },
                        headlineContent = { Text("启用本地向量记忆检索") },
                        supportingContent = { Text("按当前用户消息给相关记忆片段加分并附在完整记忆之后；实验性，可能不准确。") },
                        leadingContent = { CardGroupIcon(HugeIcons.Brain02) },
                    )
                }
            }
        }
    }
}

/** 同一种 Harness 数值行：标题 + 一行说明 + Auto/数字步进器。 */
private fun CardGroupScope.harnessNumberRow(
    title: String,
    supporting: String,
    auto: Boolean,
    numericValue: Int,
    range: IntRange,
    autoSummary: String,
    valueText: (Int) -> String,
    onValueChange: (Int) -> Unit,
    onAutoChange: (Boolean) -> Unit,
) {
    formItem(
        headlineContent = { Text(title) },
        supportingContent = { Text(supporting) },
    ) {
        AutoNumberStepper(
            label = title,
            auto = auto,
            value = numericValue,
            valueRange = range,
            autoSummary = autoSummary,
            valueText = valueText,
            onValueChange = onValueChange,
            onAutoChange = onAutoChange,
        )
    }
}
