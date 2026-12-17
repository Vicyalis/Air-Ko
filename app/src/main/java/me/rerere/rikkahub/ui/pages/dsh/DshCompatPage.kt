package me.rerere.rikkahub.ui.pages.dsh

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularWavyProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.LargeFlexibleTopAppBar
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.Download01
import me.rerere.hugeicons.stroke.AlertCircle
import me.rerere.hugeicons.stroke.Store02
import me.rerere.rikkahub.Screen
import me.rerere.rikkahub.data.files.FileUtils
import me.rerere.rikkahub.data.plugin.DshBundleInstaller
import me.rerere.rikkahub.data.plugin.DshCompat
import me.rerere.rikkahub.data.plugin.DshInstallReport
import me.rerere.rikkahub.data.plugin.PluginManager
import me.rerere.rikkahub.ui.components.nav.BackButton
import me.rerere.rikkahub.ui.components.ui.Tag
import me.rerere.rikkahub.ui.components.ui.TagType
import me.rerere.rikkahub.ui.context.LocalNavController
import me.rerere.rikkahub.ui.theme.CustomColors
import me.rerere.rikkahub.utils.plus
import org.koin.compose.koinInject

/**
 * DSH 兼容说明 + 导入入口。
 *
 * 内容按真实 DSH 0.3.0-rc.2 实现核对（不是按记忆猜的格式）：
 * - SKILL.md：YAML frontmatter + 正文，DSH 本地 provider 要求 kebab-case name/description，可带附属文件；
 * - bundle：package.json `dsh.bundle.patch` → cordis.patch.yml；Host 是 Cordis ESM，Client 是 React slot；
 * - MCP：`@deepseek-ai/dsh-mcp-client` 的 `streamable-http` / `stdio` 配置。
 * Android 端能「真跑」的只有技能、提示词/指令与 HTTP MCP；JS/Node 部分明确不支持。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DshCompatPage() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val navController = LocalNavController.current
    val pluginManager: PluginManager = koinInject()
    val installer: DshBundleInstaller = koinInject()
    val installed by pluginManager.installed.collectAsStateWithLifecycle()
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()

    var report by remember { mutableStateOf<DshInstallReport?>(null) }
    var busy by remember { mutableStateOf(false) }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            busy = true
            report = null
            runCatching {
                withContext(Dispatchers.IO) {
                    val name = FileUtils.getFileNameFromUri(context, uri) ?: "dsh-import.bin"
                    val bytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
                        ?: error("无法读取文件")
                    if (bytes.size > 24 * 1024 * 1024) error("文件过大（>24 MB）")
                    val lower = name.lowercase()
                    val archive = lower.endsWith(".zip") || lower.endsWith(".tgz") ||
                        lower.endsWith(".tar.gz") || lower.endsWith(".gz") ||
                        (bytes.size >= 2 && bytes[0] == 'P'.code.toByte() && bytes[1] == 'K'.code.toByte()) ||
                        (bytes.size >= 2 && bytes[0] == 0x1f.toByte() && bytes[1] == 0x8b.toByte())
                    if (archive) {
                        installer.installArchive(bytes, name)
                    } else {
                        installer.installTextDocument(bytes.toString(Charsets.UTF_8), name)
                    }
                }
            }.onSuccess { report = it }
                .onFailure { report = DshInstallReport(false, "导入失败", it.message ?: it.javaClass.simpleName) }
            busy = false
        }
    }

    Scaffold(
        topBar = {
            LargeFlexibleTopAppBar(
                title = { Text("DSH 插件兼容") },
                navigationIcon = { BackButton() },
                scrollBehavior = scrollBehavior,
                colors = CustomColors.topBarColors,
            )
        },
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        containerColor = CustomColors.topBarColors.containerColor,
    ) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = padding + PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item(key = "intro") {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(24.dp),
                    color = CustomColors.listItemColors.containerColor,
                ) {
                    Column(
                        modifier = Modifier.padding(20.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text("实测对照 DSH 0.3.0-rc.2", style = MaterialTheme.typography.titleMediumEmphasized)
                        Text(
                            "Air-Ko 是 Android 原生客户端，没有 Node/Cordis 运行时。因此 DSH 兼容分成三层：" +
                                "能直接运行的（SKILL.md 技能、指令/提示词）、能转换导入的（DSH 包里的声明式 SKILL.md、commands/prompts、streamable-http MCP）、" +
                                "以及明确不支持的（Cordis Host JS、React Client UI、stdio MCP）。下面的矩阵逐项说明，不把“重命名 JSON”说成完整兼容。",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }

            item(key = "import") {
                Button(
                    enabled = !busy,
                    onClick = { picker.launch(arrayOf("*/*")) },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    if (busy) {
                        CircularWavyProgressIndicator(modifier = Modifier.size(ButtonDefaults.IconSize))
                    } else {
                        Icon(HugeIcons.Download01, contentDescription = null, modifier = Modifier.size(ButtonDefaults.IconSize))
                    }
                    Text(
                        text = if (busy) "正在导入…" else "导入 DSH 包 / SKILL.md / 提示词 JSON",
                        modifier = Modifier.padding(start = ButtonDefaults.IconSpacing),
                    )
                }
            }

            report?.let { result ->
                item(key = "report") {
                    DshReportCard(result)
                }
            }

            item(key = "matrix_title") {
                Text(
                    text = "兼容矩阵",
                    style = MaterialTheme.typography.titleMediumEmphasized,
                    modifier = Modifier.padding(start = 4.dp, end = 4.dp, top = 8.dp),
                )
            }

            DshCompat.compatMatrix.forEach { row ->
                item(key = "matrix_${row.id}") {
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(20.dp),
                        color = CustomColors.listItemColors.containerColor,
                    ) {
                        Column(
                            modifier = Modifier.padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Text(
                                    text = row.title,
                                    style = MaterialTheme.typography.titleSmallEmphasized,
                                    modifier = Modifier.weight(1f),
                                )
                                val tagType = when (row.level) {
                                    DshCompat.Level.SUPPORTED -> TagType.SUCCESS
                                    DshCompat.Level.CONVERTED -> TagType.INFO
                                    DshCompat.Level.UNSUPPORTED -> TagType.ERROR
                                }
                                Tag(type = tagType) {
                                    Text(
                                        when (row.level) {
                                            DshCompat.Level.SUPPORTED -> "可运行"
                                            DshCompat.Level.CONVERTED -> "转换导入"
                                            DshCompat.Level.UNSUPPORTED -> "不支持"
                                        }
                                    )
                                }
                            }
                            Text(
                                text = "DSH 格式：${row.dshFormat}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Text(
                                text = "Air-Ko：${row.airKoBehavior}",
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                    }
                }
            }

            item(key = "installed_title") {
                Text(
                    text = "已安装的 DSH 导入（${installed.count { it.manifest.kind.startsWith("dsh") || it.manifest.source.startsWith("dsh") } }）",
                    style = MaterialTheme.typography.titleMediumEmphasized,
                    modifier = Modifier.padding(start = 4.dp, end = 4.dp, top = 8.dp),
                )
            }

            val dshPlugins = installed.filter { it.manifest.kind.startsWith("dsh") || it.manifest.source.startsWith("dsh") || it.manifest.kind == "skill-bridge" }
            if (dshPlugins.isEmpty()) {
                item(key = "installed_empty") {
                    Text(
                        text = "还没有 DSH 导入的插件。导入 SKILL.md 会进入“技能”页；导入含指令或 MCP 声明的包会在这里生成提示词插件并写入 MCP 设置。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 4.dp),
                    )
                }
            } else {
                dshPlugins.forEach { plugin ->
                    item(key = "plugin_${plugin.manifest.id}") {
                        Surface(
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(16.dp),
                            color = CustomColors.listItemColors.containerColor,
                        ) {
                            Column(
                                modifier = Modifier.padding(14.dp),
                                verticalArrangement = Arrangement.spacedBy(3.dp),
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(
                                        text = plugin.manifest.name,
                                        style = MaterialTheme.typography.titleSmallEmphasized,
                                        modifier = Modifier.weight(1f),
                                    )
                                    Tag(type = if (plugin.enabled) TagType.SUCCESS else TagType.DEFAULT) {
                                        Text(if (plugin.enabled) "已启用" else "已停用")
                                    }
                                }
                                Text(
                                    text = plugin.manifest.description.ifBlank { "（无描述）" },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                if (plugin.manifest.skills.isNotEmpty() || plugin.manifest.mcpServers.isNotEmpty()) {
                                    Text(
                                        text = buildString {
                                            if (plugin.manifest.skills.isNotEmpty()) append("技能：${plugin.manifest.skills.joinToString("、")} ")
                                            if (plugin.manifest.mcpServers.isNotEmpty()) append("MCP：${plugin.manifest.mcpServers.joinToString("、")}")
                                        }.trim(),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.primary,
                                    )
                                }
                            }
                        }
                    }
                }
            }

            item(key = "sources") {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(20.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Icon(HugeIcons.AlertCircle, contentDescription = null, modifier = Modifier.size(18.dp))
                            Text("格式依据（DSH 0.3.0-rc.2 安装包）", style = MaterialTheme.typography.titleSmallEmphasized)
                        }
                        Text(
                            "• @deepseek-ai/dsh-skill-filesystem：SKILL.md frontmatter（name/description/whenToUse、disable-model-invocation、user-invocable）与本地发现\n" +
                                "• dsh-doc → host-plugin.md / plugin-development.md：package.json dsh.bundle.patch、cordis.patch.yml、dsh.client\n" +
                                "• @deepseek-ai/dsh-mcp-client：transport 仅 stdio / streamable-http；url/headers/command/args/env 配置\n" +
                                "• @deepseek-ai/dsh-plugin-market-index：format 1 商城索引（plugins[].versions[].source npm/git）",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            fontFamily = FontFamily.Monospace,
                        )
                        Text(
                            "提示：DSH 官方没有默认公共商城源；Shop 支持内置的社区 DSH 目录（dshopen.org / dsh-plugin-catalog）与自定义 format 1 index URL，安装时仍会按包内容判断能否转换。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }

            item(key = "store") {
                TextButton(onClick = { navController.navigate(Screen.RecommendList("plugin")) }) {
                    Icon(HugeIcons.Store02, contentDescription = null, modifier = Modifier.size(18.dp))
                    Text("打开 DSH 插件商城", modifier = Modifier.padding(start = 6.dp))
                }
            }
        }
    }
}

@Composable
private fun DshReportCard(report: DshInstallReport) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        color = if (report.success) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.errorContainer,
        contentColor = if (report.success) MaterialTheme.colorScheme.onSecondaryContainer else MaterialTheme.colorScheme.onErrorContainer,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 360.dp)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            Text(
                text = if (report.success) "导入完成：${report.title}" else "导入未完成：${report.title}",
                style = MaterialTheme.typography.titleSmallEmphasized,
            )
            Text(report.message, style = MaterialTheme.typography.bodySmall)
            if (report.steps.isNotEmpty()) {
                Text("步骤", style = MaterialTheme.typography.labelLarge)
                report.steps.forEach { Text("• $it", style = MaterialTheme.typography.bodySmall) }
            }
            if (report.unsupported.isNotEmpty()) {
                Text("未执行（Android 无法运行）", style = MaterialTheme.typography.labelLarge)
                report.unsupported.forEach { Text("• $it", style = MaterialTheme.typography.bodySmall) }
            }
            if (report.warnings.isNotEmpty()) {
                Text("提示", style = MaterialTheme.typography.labelLarge)
                report.warnings.forEach { Text("• $it", style = MaterialTheme.typography.bodySmall) }
            }
        }
    }
}
