package me.rerere.rikkahub.ui.pages.dsh

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.rerere.rikkahub.data.datastore.SettingsStore
import me.rerere.rikkahub.data.files.FileUtils
import me.rerere.rikkahub.data.plugin.DshCompat
import me.rerere.rikkahub.data.plugin.PluginManager
import me.rerere.rikkahub.ui.components.nav.BackButton
import me.rerere.rikkahub.ui.theme.CustomColors
import org.koin.compose.koinInject

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DshCompatPage() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val pluginManager: PluginManager = koinInject()
    val settingsStore: SettingsStore = koinInject()
    val installed by pluginManager.installed.collectAsStateWithLifecycle()
    var message by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            busy = true
            message = null
            runCatching {
                val name = FileUtils.getFileNameFromUri(context, uri) ?: "dsh-import.md"
                val text = withContext(Dispatchers.IO) {
                    context.contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }
                        ?: error("无法读取文件")
                }
                val pack = if (DshCompat.guessKind(name, text) == "markdown") {
                    DshCompat.parseSkillMarkdown(text, name).getOrThrow()
                } else {
                    DshCompat.parsePromptPackJson(text, name).getOrThrow()
                }
                val json = DshCompat.toAirKoPluginJson(pack)
                val result = pluginManager.installFromJson(json).getOrThrow()
                settingsStore.update { it.copy(enabledPluginIds = it.enabledPluginIds + result.manifest.id) }
                pluginManager.refresh()
                "已导入并启用：${result.manifest.name}（id=${result.manifest.id}）。它现在作为提示词插件加入系统提示；可在 设置 → 插件 查看/关闭。"
            }.onSuccess { message = it }.onFailure { message = "导入失败：${it.message}" }
            busy = false
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("DSH 插件兼容（实验）") },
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
                Surface(shape = RoundedCornerShape(18.dp), color = MaterialTheme.colorScheme.secondaryContainer, modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                        Text("已实现：T0 提示词/技能包导入", fontWeight = FontWeight.Bold)
                        Text("可导入 DSH 风格 SKILL.md（YAML frontmatter + 正文）或含 name/description/prompt/instructions/systemPrompt 的 JSON 提示词包，转换成 Air-Ko 的提示词插件并自动启用。", style = MaterialTheme.typography.bodySmall)
                        Text("未实现：任意 Cordis Host 插件的 JS 执行、DSH Client UI 插槽；T1 声明式工具仍推荐 MCP。", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                    }
                }
            }
            item {
                Surface(shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surfaceContainer, modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("兼容分层与探索结论", fontWeight = FontWeight.Bold)
                        Text("T0 提示词/技能包：✅ 本次实现（安全、无代码，直接当系统提示）。", style = MaterialTheme.typography.bodySmall)
                        Text("T1 声明式工具/MCP：Air-Ko 已有 MCP 客户端；DSH 插件若声明 MCP server，可把其 MCP 配置填到 Air-Ko 的 MCP 设置，由工具协议互通。", style = MaterialTheme.typography.bodySmall)
                        Text("T2 Host Cordis 插件（Node/ESM）：⛔ 仍为探索。需要 Ubuntu 工作区里有 Node + DSH sidecar 把 Host 工具通过 MCP 暴露给 Air-Ko；这涉及插件安装、Node 运行时、生命周期和权限边界，不能在 Compose/WebView 中假装直接执行。", style = MaterialTheme.typography.bodySmall)
                        Text("T3 Client UI 插槽：⛔ 不兼容；Air-Ko 是原生 Compose，DSH 的 React 客户端插件无法直接加载。", style = MaterialTheme.typography.bodySmall)
                        Text("因此当前是“T0 已落地 + T2 路线已厘清”，不宣称完整 DSH 插件兼容。", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                    }
                }
            }
            item {
                Button(enabled = !busy, onClick = { picker.launch(arrayOf("*/*")) }) { Text(if (busy) "导入中…" else "导入 DSH SKILL.md / 提示词 JSON") }
            }
            message?.let { item { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary) } }
            item { Text("已安装插件（${installed.size}）", fontWeight = FontWeight.Bold) }
            items(installed, key = { it.manifest.id }) { item ->
                Surface(shape = RoundedCornerShape(14.dp), color = MaterialTheme.colorScheme.surfaceContainerLow, modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(12.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(item.manifest.name, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f))
                            if (item.manifest.version.endsWith("-dsh")) Text("DSH 导入", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                        }
                        Text(item.manifest.description.ifBlank { "（无描述）" }, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
    }
}
