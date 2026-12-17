package me.rerere.rikkahub.ui.pages.usage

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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import me.rerere.rikkahub.ui.components.nav.BackButton
import me.rerere.rikkahub.ui.theme.CustomColors
import me.rerere.rikkahub.usage.UsageKindSummary
import me.rerere.rikkahub.usage.UsageLedger
import me.rerere.rikkahub.usage.UsageRecord
import me.rerere.rikkahub.usage.UsageSummary

/**
 * 独立的用量账本路由（Screen.UsageLedger）。
 *
 * 设置入口已不再单独指向这里——账本内容已并入 StatsPage；保留此页仅为了旧路由/深链不崩。
 * 两处复用同一组 [UsageLedgerIntro] / [UsageLedgerTotals] / [UsageKindRow] / [UsageRecentRow]。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun UsageLedgerPage() {
    val context = LocalContext.current
    val summary by UsageLedger.summary.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) {
        UsageLedger.init(context)
        UsageLedger.refresh()
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("用量账本") },
                navigationIcon = { BackButton() },
                colors = CustomColors.topBarColors,
            )
        },
    ) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(padding),
            contentPadding = PaddingValues(12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            item { UsageLedgerIntro() }
            item { UsageLedgerTotals(summary) }
            item { UsageLedgerSectionTitle("按来源", Modifier.padding(top = 4.dp)) }
            if (summary.byKind.isEmpty()) {
                item { UsageLedgerEmptyHint() }
            } else {
                items(summary.byKind, key = { "kind-${it.kind}" }) { kind -> UsageKindRow(kind) }
                item {
                    Spacer(Modifier.height(4.dp))
                    UsageLedgerSectionTitle("最近请求")
                }
                items(summary.recent, key = { "recent-${it.id}" }) { record -> UsageRecentRow(record) }
            }
        }
    }
}

/** 账本口径说明：一句话 DSH 口径 + 缺失不造 0 + 不是账单。 */
@Composable
internal fun UsageLedgerIntro(modifier: Modifier = Modifier) {
    Surface(
        color = MaterialTheme.colorScheme.secondaryContainer,
        shape = RoundedCornerShape(18.dp),
        modifier = modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("按 DSH 口径记账", fontWeight = FontWeight.Bold)
            Text(
                "逐次请求记录 Provider 返回的原始用量（工具循环、重试、标题/记忆/压缩/主动提问/子智能体都计入）；缺失的计数保持缺失，不造 0；不做价格估算，也不是账单。",
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }
}

/** 账本总量卡片：请求数、输入、输出、缓存命中、总 tokens。 */
@Composable
internal fun UsageLedgerTotals(summary: UsageSummary, modifier: Modifier = Modifier) {
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
            MetricCard("请求数", summary.requests.toString(), Modifier.weight(1f))
            MetricCard("输入", UsageLedger.formatCount(summary.inputTokens), Modifier.weight(1f))
            MetricCard("输出", UsageLedger.formatCount(summary.outputTokens), Modifier.weight(1f))
        }
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
            MetricCard("缓存命中", UsageLedger.formatCount(summary.cacheReadTokens), Modifier.weight(1f))
            MetricCard("总 tokens", UsageLedger.formatCount(summary.totalTokens), Modifier.weight(1f))
        }
    }
}

@Composable
internal fun UsageLedgerSectionTitle(text: String, modifier: Modifier = Modifier) {
    Text(
        text = text,
        style = MaterialTheme.typography.titleMediumEmphasized,
        modifier = modifier,
    )
}

@Composable
internal fun UsageLedgerEmptyHint(modifier: Modifier = Modifier) {
    Text(
        text = "还没有用量记录。开始一次对话后这里会出现逐次请求。",
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = modifier,
    )
}

@Composable
internal fun UsageKindRow(kind: UsageKindSummary, modifier: Modifier = Modifier) {
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
        modifier = modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(UsageLedger.kindLabel(kind.kind), fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f))
                Text("${kind.requests} 次", style = MaterialTheme.typography.labelMedium)
            }
            Text(
                "输入 ${UsageLedger.formatCount(kind.inputTokens)} · 输出 ${UsageLedger.formatCount(kind.outputTokens)} · 缓存 ${UsageLedger.formatCount(kind.cacheReadTokens)} · 合计 ${UsageLedger.formatCount(kind.totalTokens)}",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
internal fun UsageRecentRow(record: UsageRecord, modifier: Modifier = Modifier) {
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    UsageLedger.kindLabel(record.kind),
                    style = MaterialTheme.typography.labelLarge,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    UsageLedger.formatTime(record.at),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Text(
                buildString {
                    append(record.modelName ?: record.modelId ?: "未知模型")
                    append(" · 入 ").append(record.inputTokens ?: "—")
                    append(" / 出 ").append(record.outputTokens ?: "—")
                    append(" / 缓存 ").append(record.cacheReadTokens ?: "—")
                    if (record.step != null) append(" · step ${record.step}")
                    if (record.attempt != null) append(" · attempt ${record.attempt}")
                },
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun MetricCard(label: String, value: String, modifier: Modifier = Modifier) {
    Surface(modifier = modifier, shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh) {
        Column(modifier = Modifier.padding(12.dp)) {
            Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(value, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
        }
    }
}
