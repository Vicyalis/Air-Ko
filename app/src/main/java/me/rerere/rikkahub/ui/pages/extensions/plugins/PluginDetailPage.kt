package me.rerere.rikkahub.ui.pages.extensions.plugins

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.LargeFlexibleTopAppBar
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.ArrowLeft01
import me.rerere.hugeicons.stroke.ArrowRight01
import me.rerere.hugeicons.stroke.Delete01
import me.rerere.hugeicons.stroke.Link
import me.rerere.hugeicons.stroke.McpServer
import me.rerere.hugeicons.stroke.Puzzle
import me.rerere.hugeicons.stroke.Sparkles
import me.rerere.rikkahub.R
import me.rerere.rikkahub.data.plugin.ExtensionItem
import me.rerere.rikkahub.data.plugin.ExtensionKind
import me.rerere.rikkahub.ui.components.ui.Tag
import me.rerere.rikkahub.ui.components.ui.TagType
import me.rerere.rikkahub.ui.theme.CustomColors
import me.rerere.rikkahub.utils.plus
import me.rerere.ui.components.RikkaConfirmDialog

/**
 * 统一扩展详情（插件 / 技能 / MCP）。以全屏 composable 形式由 [PluginsPage] 本地导航打开，
 * 不依赖 RouteActivity 新增路由；需要完整编辑时再跳到既有的技能详情/MCP 设置页。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PluginDetailPage(
    item: ExtensionItem,
    onBack: () -> Unit,
    onToggle: (Boolean) -> Unit,
    onDelete: () -> Unit,
    onConvertSkill: () -> Unit,
    onOpenUrl: (String) -> Unit,
    onOpenOriginal: (() -> Unit)? = null,
) {
    BackHandler(onBack = onBack)
    var confirmDelete by remember { mutableStateOf(false) }
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    val isBuiltinSkill = item.kind == ExtensionKind.SKILL && item.origin == "内置技能"

    Scaffold(
        topBar = {
            LargeFlexibleTopAppBar(
                title = { Text(item.name) },
                navigationIcon = {
                    FilledTonalIconButton(
                        onClick = onBack,
                        colors = androidx.compose.material3.IconButtonDefaults.filledTonalIconButtonColors(
                            containerColor = CustomColors.listItemColors.containerColor,
                        ),
                    ) {
                        Icon(HugeIcons.ArrowLeft01, contentDescription = stringResource(R.string.back))
                    }
                },
                scrollBehavior = scrollBehavior,
                colors = CustomColors.topBarColors,
            )
        },
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        containerColor = CustomColors.topBarColors.containerColor,
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(innerPadding + PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 32.dp)),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            // ---- 头部：类型、开关、描述、来源 ----
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(24.dp),
                color = CustomColors.listItemColors.containerColor,
            ) {
                Column(
                    modifier = Modifier.padding(20.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(
                            imageVector = kindIcon(item.kind),
                            contentDescription = null,
                            modifier = Modifier.size(22.dp),
                            tint = MaterialTheme.colorScheme.primary,
                        )
                        Text(
                            text = kindLabel(item.kind),
                            style = MaterialTheme.typography.titleSmallEmphasized,
                            color = MaterialTheme.colorScheme.primary,
                        )
                        if (item.version.isNotBlank()) {
                            Tag { Text(item.version) }
                        }
                        Spacer(Modifier.weight(1f))
                        Switch(
                            checked = item.enabled,
                            onCheckedChange = onToggle,
                        )
                    }
                    Text(
                        text = item.name,
                        style = MaterialTheme.typography.headlineSmall,
                    )
                    if (item.summary.isNotBlank()) {
                        Text(
                            text = item.summary,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Text(
                        text = enabledHint(item),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (item.capabilities.isNotEmpty()) {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            item.capabilities.take(4).forEach { capability ->
                                Tag(type = TagType.INFO) { Text(capability) }
                            }
                        }
                    }
                    DetailMetaRow("来源", item.origin.ifBlank { "—" })
                    if (item.author.isNotBlank()) DetailMetaRow("作者", item.author)
                    if (item.endpoint.isNotBlank()) DetailMetaRow("地址", item.endpoint)
                    if (item.sourceUrl.isNotBlank()) DetailMetaRow("链接", item.sourceUrl)
                }
            }

            // ---- 正文 / 配置 ----
            val contentTitle = when (item.kind) {
                ExtensionKind.PLUGIN -> "提示词（注入系统提示）"
                ExtensionKind.SKILL -> "技能正文（SKILL.md）"
                ExtensionKind.MCP -> "MCP 配置"
            }
            val contentText = when (item.kind) {
                ExtensionKind.PLUGIN -> item.prompt
                ExtensionKind.SKILL -> item.body.ifBlank { item.raw }
                ExtensionKind.MCP -> item.body
            }
            if (contentText.isNotBlank()) {
                DetailSection(title = contentTitle) {
                    CodeSurface(contentText)
                }
            }

            // ---- 随插件导入的依赖 ----
            if (item.bundledSkills.isNotEmpty() || item.bundledMcpServers.isNotEmpty() || item.bundledCommands.isNotEmpty()) {
                DetailSection(title = "随插件导入") {
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(20.dp),
                        color = CustomColors.listItemColors.containerColor,
                    ) {
                        Column(
                            modifier = Modifier.padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            if (item.bundledSkills.isNotEmpty()) {
                                Text("技能：${item.bundledSkills.joinToString("、")}", style = MaterialTheme.typography.bodyMedium)
                            }
                            if (item.bundledMcpServers.isNotEmpty()) {
                                Text("MCP：${item.bundledMcpServers.joinToString("、")}", style = MaterialTheme.typography.bodyMedium)
                            }
                            if (item.bundledCommands.isNotEmpty()) {
                                Text("指令片段：${item.bundledCommands.joinToString("、")}", style = MaterialTheme.typography.bodyMedium)
                            }
                            Text(
                                "它们已分别写入技能/MCP 设置；可在上方“技能”“MCP”标签中单独开关。",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }

            // ---- 原始文件 ----
            if (item.raw.isNotBlank() || item.files.isNotEmpty()) {
                DetailSection(title = "原始文件") {
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(20.dp),
                        color = CustomColors.listItemColors.containerColor,
                    ) {
                        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(
                                text = item.files.joinToString("\n").ifBlank { "—" },
                                style = MaterialTheme.typography.bodySmall,
                                fontFamily = FontFamily.Monospace,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            if (item.raw.isNotBlank()) {
                                CodeSurface(item.raw, maxHeight = 300)
                            }
                        }
                    }
                }
            }

            // ---- 操作 ----
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                val link = item.sourceUrl.ifBlank { item.homepage }
                if (link.isNotBlank()) {
                    TextButton(onClick = { onOpenUrl(link) }) {
                        Icon(HugeIcons.Link, contentDescription = null, modifier = Modifier.size(18.dp))
                        Text("打开来源", modifier = Modifier.padding(start = 6.dp))
                    }
                }
                if (onOpenOriginal != null) {
                    TextButton(onClick = onOpenOriginal) {
                        Icon(HugeIcons.ArrowRight01, contentDescription = null, modifier = Modifier.size(18.dp))
                        Text(
                            when (item.kind) {
                                ExtensionKind.SKILL -> "打开技能文件详情"
                                ExtensionKind.MCP -> "打开 MCP 连接设置"
                                else -> "打开完整设置"
                            },
                            modifier = Modifier.padding(start = 6.dp),
                        )
                    }
                }
                if (item.kind == ExtensionKind.SKILL) {
                    TextButton(onClick = onConvertSkill) {
                        Icon(HugeIcons.Puzzle, contentDescription = null, modifier = Modifier.size(18.dp))
                        Text("转为提示词插件", modifier = Modifier.padding(start = 6.dp))
                    }
                }
                if (!isBuiltinSkill) {
                    TextButton(onClick = { confirmDelete = true }) {
                        Icon(
                            HugeIcons.Delete01,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                            tint = MaterialTheme.colorScheme.error,
                        )
                        Text(
                            when (item.kind) {
                                ExtensionKind.PLUGIN -> "卸载插件"
                                ExtensionKind.SKILL -> "删除技能"
                                ExtensionKind.MCP -> "删除 MCP server"
                            },
                            modifier = Modifier.padding(start = 6.dp),
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                } else {
                    Text(
                        "内置技能只读；可以关闭上方开关，或“转为提示词插件”后作为插件停用。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 8.dp),
                    )
                }
            }
        }
    }

    if (confirmDelete) {
        RikkaConfirmDialog(
            show = true,
            title = when (item.kind) {
                ExtensionKind.PLUGIN -> "卸载插件"
                ExtensionKind.SKILL -> "删除技能"
                ExtensionKind.MCP -> "删除 MCP server"
            },
            confirmText = stringResource(R.string.common_delete),
            dismissText = stringResource(R.string.common_cancel),
            onConfirm = {
                confirmDelete = false
                onDelete()
            },
            onDismiss = { confirmDelete = false },
            text = {
                Text(
                    when (item.kind) {
                        ExtensionKind.PLUGIN -> "会删除插件文件并关闭其提示词注入；随它导入的技能/MCP 不会自动删除，可在对应标签页处理。"
                        ExtensionKind.SKILL -> "会删除技能目录（含附属文件），并从所有助手/会话的启用列表里移除。无法恢复。"
                        ExtensionKind.MCP -> "会从设置中删除该 server，并从所有助手/会话中移除。无法恢复。"
                    }
                )
            },
        )
    }
}

@Composable
private fun DetailMetaRow(label: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 2.dp),
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.weight(1f),
        )
    }
}

@Composable
private fun DetailSection(title: String, content: @Composable () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleSmallEmphasized,
            modifier = Modifier.padding(horizontal = 4.dp),
        )
        content()
    }
}

@Composable
private fun CodeSurface(text: String, maxHeight: Int = 320) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        SelectionContainer {
            Text(
                text = text,
                style = MaterialTheme.typography.bodySmall,
                fontFamily = FontFamily.Monospace,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = maxHeight.dp)
                    .verticalScroll(rememberScrollState())
                    .padding(16.dp),
            )
        }
    }
}

internal fun kindLabel(kind: ExtensionKind): String = when (kind) {
    ExtensionKind.PLUGIN -> "插件"
    ExtensionKind.SKILL -> "技能"
    ExtensionKind.MCP -> "MCP 服务器"
}

internal fun kindIcon(kind: ExtensionKind) = when (kind) {
    ExtensionKind.PLUGIN -> HugeIcons.Puzzle
    ExtensionKind.SKILL -> HugeIcons.Sparkles
    ExtensionKind.MCP -> HugeIcons.McpServer
}

private fun enabledHint(item: ExtensionItem): String = when (item.kind) {
    ExtensionKind.PLUGIN ->
        if (item.enabled) "已启用：提示词会追加到系统提示词（下一轮生成起生效）。"
        else "已停用：文件保留，提示词不会注入。"

    ExtensionKind.SKILL ->
        if (item.enabled) "已对至少一个助手启用。统一开关会对全部助手与已有会话生效；正文由 use_skill 按需加载。"
        else "未启用：不会出现在 use_skill 的技能目录中。"

    ExtensionKind.MCP ->
        if (item.enabled) "已启用：连接成功后工具以 mcp__<server>__<tool> 形式可用（需要助手也勾选该 server）。"
        else "已停用：不会连接该 server，也不会提供其工具。"
}
