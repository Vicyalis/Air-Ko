package me.rerere.rikkahub.ui.pages.usage

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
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
import me.rerere.rikkahub.usage.UsageLedger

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
            contentPadding = androidx.compose.foundation.layout.PaddingValues(12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            item {
                Surface(color = MaterialTheme.colorScheme.secondaryContainer, shape = RoundedCornerShape(18.dp), modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text("按 DSH 口径记账", fontWeight = FontWeight.Bold)
                        Text(
                            "逐次请求记录 Provider 返回的原始用量：每一步工具循环、每次重试、标题/建议/压缩/记忆/主动提问/子智能体都计入。缺失的计数保持缺失，不造 0；这里不做价格估算，也不是账单。余额仍以 Provider 账户为准。",
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }
            }
            item {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                    MetricCard("请求数", summary.requests.toString(), Modifier.weight(1f))
                    MetricCard("输入", UsageLedger.formatCount(summary.inputTokens), Modifier.weight(1f))
                    MetricCard("输出", UsageLedger.formatCount(summary.outputTokens), Modifier.weight(1f))
                }
            }
            item {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                    MetricCard("缓存命中", UsageLedger.formatCount(summary.cacheReadTokens), Modifier.weight(1f))
                    MetricCard("总 tokens", UsageLedger.formatCount(summary.totalTokens), Modifier.weight(1f))
                }
            }
            item {
                Text("按来源", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            }
            if (summary.byKind.isEmpty()) {
                item { Text("还没有用量记录。开始一次对话后这里会出现逐次请求。", style = MaterialTheme.typography.bodyMedium) }
            }
            items(summary.byKind, key = { it.kind }) { k ->
                Surface(shape = RoundedCornerShape(14.dp), color = MaterialTheme.colorScheme.surfaceContainer, modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(UsageLedger.kindLabel(k.kind), fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f))
                            Text("${k.requests} 次", style = MaterialTheme.typography.labelMedium)
                        }
                        Text(
                            "输入 ${UsageLedger.formatCount(k.inputTokens)} · 输出 ${UsageLedger.formatCount(k.outputTokens)} · 缓存 ${UsageLedger.formatCount(k.cacheReadTokens)} · 合计 ${UsageLedger.formatCount(k.totalTokens)}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
            item {
                Spacer(Modifier.height(4.dp))
                Text("最近请求", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            }
            items(summary.recent, key = { it.id }) { r ->
                Surface(shape = RoundedCornerShape(14.dp), color = MaterialTheme.colorScheme.surfaceContainerLow, modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(UsageLedger.kindLabel(r.kind), style = MaterialTheme.typography.labelLarge, modifier = Modifier.weight(1f))
                            Text(UsageLedger.formatTime(r.at), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Text(
                            buildString {
                                append(r.modelName ?: r.modelId ?: "未知模型")
                                append(" · 入 ").append(r.inputTokens ?: "—")
                                append(" / 出 ").append(r.outputTokens ?: "—")
                                append(" / 缓存 ").append(r.cacheReadTokens ?: "—")
                                if (r.step != null) append(" · step ${r.step}")
                                if (r.attempt != null) append(" · attempt ${r.attempt}")
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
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
