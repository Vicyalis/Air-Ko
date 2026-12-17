package me.rerere.rikkahub.ui.pages.extensions.plugins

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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularWavyProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LargeFlexibleTopAppBar
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SheetValue
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.Cancel01
import me.rerere.hugeicons.stroke.Download01
import me.rerere.hugeicons.stroke.FileImport
import me.rerere.hugeicons.stroke.Github
import me.rerere.hugeicons.stroke.Puzzle
import me.rerere.hugeicons.stroke.Refresh01
import me.rerere.hugeicons.stroke.Search01
import me.rerere.hugeicons.stroke.Store02
import me.rerere.rikkahub.R
import me.rerere.rikkahub.Screen
import me.rerere.rikkahub.data.plugin.DshInstallReport
import me.rerere.rikkahub.data.plugin.ExtensionItem
import me.rerere.rikkahub.data.plugin.ExtensionKind
import me.rerere.rikkahub.data.plugin.PluginErrorReason
import me.rerere.rikkahub.data.plugin.PluginLoadError
import me.rerere.rikkahub.ui.components.nav.BackButton
import me.rerere.rikkahub.ui.components.ui.CardGroup
import me.rerere.rikkahub.ui.components.ui.CardGroupIcon
import me.rerere.rikkahub.ui.components.ui.Tag
import me.rerere.rikkahub.ui.components.ui.TagType
import me.rerere.rikkahub.ui.context.LocalNavController
import me.rerere.rikkahub.ui.context.LocalToaster
import me.rerere.rikkahub.ui.theme.CustomColors
import me.rerere.rikkahub.utils.plus
import org.koin.androidx.compose.koinViewModel

/**
 * 统一扩展页（插件 / 技能 / MCP）：
 *
 * - 顶部三段切换同一套列表样式：每行「名称 + 摘要 + 右侧 Switch」，点行进入统一详情；
 * - 插件详情支持查看来源、版本、提示词、随包导入的技能/MCP、原始 JSON 并开关/卸载；
 *   技能/MCP 详情可直接回调原有完整编辑页；
 * - 右下角「商城」FAB → 既有的推荐商城（`Screen.RecommendList`），支持真实远程 DSH 目录与
 *   内置移植包；右上角「导入」收起了 URL JSON / 本地 DSH 包（SKILL.md、prompt JSON、zip、tgz）/ 示例安装；
 * - 保留 DSH 兼容说明入口（`Screen.DshCompat`）。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PluginsPage(vm: PluginsVM = koinViewModel()) {
    val catalog by vm.catalog.collectAsStateWithLifecycle()
    val loadErrors by vm.loadErrors.collectAsStateWithLifecycle()
    val installState by vm.installState.collectAsStateWithLifecycle()
    val importing by vm.importing.collectAsStateWithLifecycle()
    val lastReport by vm.lastReport.collectAsStateWithLifecycle()
    val message by vm.message.collectAsStateWithLifecycle()
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    val uriHandler = LocalUriHandler.current
    val navController = LocalNavController.current
    val context = LocalContext.current
    val toaster = LocalToaster.current

    var kindWire by rememberSaveable { mutableStateOf(ExtensionKind.PLUGIN.wire) }
    val kind = ExtensionKind.entries.firstOrNull { it.wire == kindWire } ?: ExtensionKind.PLUGIN
    var detailKey by rememberSaveable { mutableStateOf<String?>(null) }
    var showImport by rememberSaveable { mutableStateOf(false) }
    var search by rememberSaveable { mutableStateOf("") }
    var url by rememberSaveable { mutableStateOf("") }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            showImport = false
            vm.importFromUri(context, uri)
        }
    }

    LaunchedEffect(message) {
        message?.let {
            toaster.show(it)
            vm.consumeMessage()
        }
    }

    val items = remember(catalog, kind) { catalog.filter { it.kind == kind } }
    val filtered = remember(items, search) {
        if (search.isBlank()) items
        else items.filter { item ->
            item.name.contains(search, ignoreCase = true) ||
                item.summary.contains(search, ignoreCase = true) ||
                item.description.contains(search, ignoreCase = true) ||
                item.tags.any { it.contains(search, ignoreCase = true) }
        }
    }

    val openUrl: (String) -> Unit = { target ->
        if (target.isNotBlank()) runCatching { uriHandler.openUri(target) }
    }

    val detail = detailKey?.let { key -> catalog.firstOrNull { it.key == key } }
    if (detail != null) {
        PluginDetailPage(
            item = detail,
            onBack = { detailKey = null },
            onToggle = { enabled -> vm.setEnabled(detail, enabled) },
            onDelete = {
                vm.delete(detail)
                detailKey = null
            },
            onConvertSkill = { vm.convertSkillToPlugin(detail) },
            onOpenUrl = openUrl,
            onOpenOriginal = when (detail.kind) {
                ExtensionKind.SKILL -> ({ navController.navigate(Screen.SkillDetail(detail.id)) })
                ExtensionKind.MCP -> ({ navController.navigate(Screen.SettingMcpDetail(detail.id)) })
                else -> null
            },
        )
        return
    }

    Scaffold(
        topBar = {
            LargeFlexibleTopAppBar(
                title = { Text("插件与扩展") },
                navigationIcon = { BackButton() },
                actions = {
                    IconButton(onClick = { navController.navigate(Screen.DshCompat) }) {
                        Icon(HugeIcons.Puzzle, contentDescription = "DSH 兼容说明")
                    }
                    IconButton(onClick = { showImport = true }) {
                        Icon(HugeIcons.FileImport, contentDescription = "导入扩展")
                    }
                    IconButton(onClick = { vm.refresh() }) {
                        Icon(
                            HugeIcons.Refresh01,
                            contentDescription = stringResource(R.string.plugins_action_refresh),
                        )
                    }
                },
                scrollBehavior = scrollBehavior,
                colors = CustomColors.topBarColors,
            )
        },
        floatingActionButton = {
            ExtendedFloatingActionButton(
                text = { Text("商城") },
                icon = { Icon(HugeIcons.Store02, contentDescription = null) },
                onClick = { navController.navigate(Screen.RecommendList(kind.wire)) },
                containerColor = MaterialTheme.colorScheme.secondaryContainer,
                contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
            )
        },
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        containerColor = CustomColors.topBarColors.containerColor,
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = innerPadding + PaddingValues(start = 16.dp, top = 12.dp, end = 16.dp, bottom = 96.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            item(key = "kind_tabs") {
                SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                    ExtensionKind.entries.forEachIndexed { index, entry ->
                        SegmentedButton(
                            selected = kind == entry,
                            onClick = {
                                kindWire = entry.wire
                                search = ""
                            },
                            shape = SegmentedButtonDefaults.itemShape(index = index, count = ExtensionKind.entries.size),
                        ) {
                            Text(
                                text = "${kindLabel(entry)} ${catalog.count { it.kind == entry }}",
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }

            if (items.isNotEmpty()) {
                item(key = "search") {
                    TextField(
                        value = search,
                        onValueChange = { search = it },
                        modifier = Modifier.fillMaxWidth(),
                        placeholder = {
                            Text(
                                when (kind) {
                                    ExtensionKind.PLUGIN -> "搜索插件名称、摘要或来源"
                                    ExtensionKind.SKILL -> "搜索技能名称或描述"
                                    ExtensionKind.MCP -> "搜索 MCP 名称或地址"
                                }
                            )
                        },
                        leadingIcon = { Icon(HugeIcons.Search01, contentDescription = null) },
                        trailingIcon = {
                            if (search.isNotEmpty()) {
                                IconButton(onClick = { search = "" }) {
                                    Icon(HugeIcons.Cancel01, contentDescription = "清除")
                                }
                            }
                        },
                        singleLine = true,
                        shape = CircleShape,
                        colors = TextFieldDefaults.colors(
                            focusedContainerColor = MaterialTheme.colorScheme.surfaceBright,
                            unfocusedContainerColor = MaterialTheme.colorScheme.surfaceBright,
                            focusedIndicatorColor = Color.Transparent,
                            unfocusedIndicatorColor = Color.Transparent,
                        ),
                    )
                }
            }

            if (kind == ExtensionKind.PLUGIN && loadErrors.isNotEmpty()) {
                item(key = "load_errors") {
                    PluginLoadErrorCard(loadErrors)
                }
            }

            if (filtered.isEmpty()) {
                item(key = "empty") {
                    ExtensionEmptyHint(
                        kind = kind,
                        hasSearch = search.isNotBlank(),
                        onBrowseStore = { navController.navigate(Screen.RecommendList(kind.wire)) },
                        onImport = { showImport = true },
                    )
                }
            }

            items(filtered, key = { it.key }) { item ->
                ExtensionRow(
                    item = item,
                    onClick = { detailKey = item.key },
                    onToggle = { enabled -> vm.setEnabled(item, enabled) },
                )
            }

            // 离线兜底：随 APK 打包的 DSH 兼容移植版（提示词包，安装即启用）。
            // 远端的 DSH Open Market / dsh-plugin-catalog 才是完整商店；这里保证没网也能下载安装。
            if (kind == ExtensionKind.PLUGIN && search.isBlank()) {
                item(key = "builtin_header") {
                    Text(
                        text = "内置 DSH 兼容示例（离线可用）",
                        style = MaterialTheme.typography.titleSmallEmphasized,
                        modifier = Modifier.padding(start = 4.dp, end = 4.dp, top = 8.dp),
                    )
                }
                items(RECOMMENDED_HARNESS_PLUGINS, key = { "builtin_${it.id}" }) { entry ->
                    val installed = catalog.any { it.kind == ExtensionKind.PLUGIN && it.id == entry.id }
                    BuiltinPluginRow(
                        entry = entry,
                        installed = installed,
                        installState = installState,
                        installing = installState is PluginInstallState.Running || importing,
                        onInstall = { vm.installBundled(entry.id, entry.assetPath) },
                    )
                }
            }

            if (filtered.isNotEmpty() || (kind == ExtensionKind.PLUGIN && search.isBlank())) {
                item(key = "footer") {
                    Text(
                        text = when (kind) {
                            ExtensionKind.PLUGIN ->
                                "插件是提示词/工作流包：启用后追加到系统提示词，不执行任何 JS。DSH 的 Cordis Host / Client UI 插件无法在 Android 运行，导入器只转换其中的技能、指令与 HTTP MCP 声明。"
                            ExtensionKind.SKILL ->
                                "技能按需加载：启用后模型通过 use_skill 读取正文。这里的统一开关会对全部助手与已有会话生效；单个助手的启用可在聊天页的扩展选择器里调整。"
                            ExtensionKind.MCP ->
                                "MCP 工具会以 mcp__<server>__<tool> 暴露给模型。统一开关会启用 server 并加入全部助手/会话；连接与工具发现是异步的，OAuth 授权请在 MCP 设置页完成。"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 4.dp, vertical = 4.dp),
                    )
                }
            }
        }
    }

    if (showImport) {
        PluginImportSheet(
            url = url,
            onUrlChange = {
                url = it
                vm.dismissInstallState()
            },
            installState = installState,
            importing = importing,
            onImportFile = {
                picker.launch(
                    arrayOf(
                        "text/*",
                        "application/json",
                        "application/zip",
                        "application/x-zip-compressed",
                        "application/gzip",
                        "application/x-gzip",
                        "application/octet-stream",
                    )
                )
            },
            onInstallUrl = { vm.installFromUrl(url) },
            onInstallSample = { vm.installSample() },
            onOpenDshCompat = {
                showImport = false
                navController.navigate(Screen.DshCompat)
            },
            onDismiss = {
                if (installState !is PluginInstallState.Running && !importing) showImport = false
            },
        )
    }

    val report = lastReport
    if (report != null) {
        DshReportDialog(report = report, onDismiss = { vm.consumeReport() })
    }
}

@Composable
private fun ExtensionRow(
    item: ExtensionItem,
    onClick: () -> Unit,
    onToggle: (Boolean) -> Unit,
) {
    Surface(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        color = CustomColors.listItemColors.containerColor,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 14.dp),
            horizontalArrangement = Arrangement.spacedBy(14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = kindIcon(item.kind),
                contentDescription = null,
                modifier = Modifier.size(24.dp),
                tint = MaterialTheme.colorScheme.primary,
            )
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = item.name,
                        style = MaterialTheme.typography.titleMediumEmphasized,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    if (item.version.isNotBlank()) {
                        Tag { Text(item.version) }
                    }
                    if (item.kind == ExtensionKind.SKILL && item.origin == "内置技能") {
                        Tag(type = TagType.INFO) { Text("内置") }
                    }
                    if (item.kind == ExtensionKind.PLUGIN && item.bundledSkills.isNotEmpty()) {
                        Tag(type = TagType.INFO) { Text("+${item.bundledSkills.size} 技能") }
                    }
                    if (item.kind == ExtensionKind.PLUGIN && item.bundledMcpServers.isNotEmpty()) {
                        Tag(type = TagType.INFO) { Text("+${item.bundledMcpServers.size} MCP") }
                    }
                }
                Text(
                    text = item.summary.ifBlank { item.description }.ifBlank { "（无描述）" },
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                if (item.kind != ExtensionKind.PLUGIN && item.origin.isNotBlank()) {
                    Text(
                        text = item.origin,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            Switch(
                checked = item.enabled,
                onCheckedChange = onToggle,
            )
        }
    }
}

@Composable
private fun ExtensionEmptyHint(
    kind: ExtensionKind,
    hasSearch: Boolean,
    onBrowseStore: () -> Unit,
    onImport: () -> Unit,
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(24.dp),
        color = CustomColors.listItemColors.containerColor,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 32.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Icon(
                imageVector = kindIcon(kind),
                contentDescription = null,
                modifier = Modifier.size(40.dp),
                tint = MaterialTheme.colorScheme.primary,
            )
            Text(
                text = if (hasSearch) "没有匹配的结果" else when (kind) {
                    ExtensionKind.PLUGIN -> "还没有插件"
                    ExtensionKind.SKILL -> "还没有技能"
                    ExtensionKind.MCP -> "还没有 MCP server"
                },
                style = MaterialTheme.typography.titleMediumEmphasized,
            )
            Text(
                text = if (hasSearch) {
                    "换个关键词试试。"
                } else when (kind) {
                    ExtensionKind.PLUGIN ->
                        "去右下角「商城」下载 DSH 兼容插件，或点右上角导入 SKILL.md / 提示词 JSON / DSH 插件包（zip、tgz）。也可以在聊天里让 AI 用 create_plugin 创建。"
                    ExtensionKind.SKILL ->
                        "去商城安装技能，或导入 SKILL.md / zip；也可以在聊天里让 AI 用 create_skill 创建。"
                    ExtensionKind.MCP ->
                        "去商城添加远程 MCP（Streamable HTTP / SSE），或让 AI 在聊天里用 create_mcp_server 创建。Android 不支持 stdio MCP。"
                },
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
            if (!hasSearch) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = onBrowseStore) {
                        Icon(HugeIcons.Store02, contentDescription = null, modifier = Modifier.size(ButtonDefaults.IconSize))
                        Text("打开商城", modifier = Modifier.padding(start = ButtonDefaults.IconSpacing))
                    }
                    TextButton(onClick = onImport) { Text("导入本地文件") }
                }
            }
        }
    }
}

@Composable
private fun PluginLoadErrorCard(errors: List<PluginLoadError>) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.errorContainer,
        contentColor = MaterialTheme.colorScheme.onErrorContainer,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                text = stringResource(R.string.plugins_load_errors_title, errors.size),
                style = MaterialTheme.typography.titleSmallEmphasized,
            )
            errors.take(5).forEach { error ->
                Text(
                    text = stringResource(R.string.plugins_load_errors_item, error.fileName, error.message),
                    style = MaterialTheme.typography.labelSmall,
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PluginImportSheet(
    url: String,
    onUrlChange: (String) -> Unit,
    installState: PluginInstallState,
    importing: Boolean,
    onImportFile: () -> Unit,
    onInstallUrl: () -> Unit,
    onInstallSample: () -> Unit,
    onOpenDshCompat: () -> Unit,
    onDismiss: () -> Unit,
) {
    val installing = installState is PluginInstallState.Running || importing
    val runningKey = (installState as? PluginInstallState.Running)?.key
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberBottomSheetState(
            initialValue = SheetValue.Hidden,
            enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded),
        ),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(start = 16.dp, end = 16.dp, bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = "导入与安装",
                style = MaterialTheme.typography.headlineSmall,
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 8.dp),
            )
            CardGroup {
                item(
                    onClick = onImportFile,
                    headlineContent = { Text("导入本地文件") },
                    supportingContent = {
                        Text("DSH SKILL.md、prompt pack JSON、DSH 插件包 zip / tgz（只转换声明的技能、指令与 HTTP MCP，不执行 JS）")
                    },
                    leadingContent = { CardGroupIcon(HugeIcons.FileImport) },
                )
                item(
                    onClick = onOpenDshCompat,
                    headlineContent = { Text("DSH 兼容说明与导入") },
                    supportingContent = { Text("查看真实 DSH 格式兼容矩阵、导入结果与限制") },
                    leadingContent = { CardGroupIcon(HugeIcons.Puzzle) },
                )
            }

            Text(
                text = "从 URL 安装提示词 JSON 插件",
                style = MaterialTheme.typography.titleSmallEmphasized,
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
            )
            OutlinedTextField(
                value = url,
                onValueChange = onUrlChange,
                modifier = Modifier.fillMaxWidth(),
                placeholder = { Text("https://…/plugin.json") },
                singleLine = true,
                shape = RoundedCornerShape(16.dp),
                keyboardOptions = KeyboardOptions(
                    keyboardType = KeyboardType.Uri,
                    imeAction = ImeAction.Go,
                ),
                keyboardActions = KeyboardActions(onGo = { onInstallUrl() }),
            )
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Button(
                    onClick = onInstallUrl,
                    enabled = url.isNotBlank() && !installing,
                ) {
                    if (runningKey == "url") {
                        CircularWavyProgressIndicator(modifier = Modifier.size(ButtonDefaults.IconSize))
                    } else {
                        Icon(HugeIcons.Download01, contentDescription = null, modifier = Modifier.size(ButtonDefaults.IconSize))
                    }
                    Text(
                        text = stringResource(
                            if (runningKey == "url") R.string.plugins_install_running else R.string.plugins_install_action
                        ),
                        modifier = Modifier.padding(start = ButtonDefaults.IconSpacing),
                    )
                }
                TextButton(onClick = onInstallSample, enabled = !installing) {
                    if (runningKey == "sample") {
                        CircularWavyProgressIndicator(modifier = Modifier.size(16.dp))
                        Text(stringResource(R.string.plugins_install_running), modifier = Modifier.padding(start = 6.dp))
                    } else {
                        Text(stringResource(R.string.plugins_install_sample))
                    }
                }
            }
            when (val state = installState) {
                is PluginInstallState.Success -> if (state.key == "url" || state.key == "sample") {
                    Text(
                        text = stringResource(R.string.plugins_install_success, state.pluginName),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }

                is PluginInstallState.Failed -> if (state.key == "url" || state.key == "sample") {
                    Text(
                        text = installErrorText(state),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.error,
                    )
                }

                else -> Unit
            }
            Text(
                text = stringResource(R.string.plugins_security_note),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 4.dp),
            )
        }
    }
}

@Composable
private fun BuiltinPluginRow(
    entry: RecommendedHarnessPlugin,
    installed: Boolean,
    installState: PluginInstallState,
    installing: Boolean,
    onInstall: () -> Unit,
) {
    val running = (installState as? PluginInstallState.Running)?.key == entry.id
    val failure = (installState as? PluginInstallState.Failed)?.takeIf { it.key == entry.id }
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        color = CustomColors.listItemColors.containerColor,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 14.dp),
            horizontalArrangement = Arrangement.spacedBy(14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = HugeIcons.Github,
                contentDescription = null,
                modifier = Modifier.size(24.dp),
                tint = MaterialTheme.colorScheme.primary,
            )
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = entry.name,
                        style = MaterialTheme.typography.titleMediumEmphasized,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    Tag(type = TagType.INFO) { Text("DSH 移植") }
                }
                Text(
                    text = stringResource(entry.descriptionRes),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = "原项目 ${entry.repo} · Android 端运行提示词/工作流移植版，不执行原 Cordis/Node 代码",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                failure?.let {
                    Text(
                        text = installErrorText(it),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
            if (installed) {
                Tag(type = TagType.SUCCESS) { Text("已安装") }
            } else {
                TextButton(onClick = onInstall, enabled = !installing) {
                    if (running) {
                        CircularWavyProgressIndicator(modifier = Modifier.size(16.dp))
                    } else {
                        Icon(HugeIcons.Download01, contentDescription = null, modifier = Modifier.size(18.dp))
                    }
                    Text(
                        text = if (running) "安装中" else "安装",
                        modifier = Modifier.padding(start = 4.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun DshReportDialog(report: DshInstallReport, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (report.success) "导入完成" else "导入结果") },
        text = {
            Column(
                modifier = Modifier
                    .heightIn(max = 420.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(report.message, style = MaterialTheme.typography.bodyMedium)
                if (report.steps.isNotEmpty()) {
                    Text("执行步骤", style = MaterialTheme.typography.titleSmallEmphasized)
                    report.steps.forEach { step ->
                        Text("• $step", style = MaterialTheme.typography.bodySmall)
                    }
                }
                if (report.unsupported.isNotEmpty()) {
                    Text(
                        "未执行（Android 不支持）",
                        style = MaterialTheme.typography.titleSmallEmphasized,
                        color = MaterialTheme.colorScheme.error,
                    )
                    report.unsupported.forEach { item ->
                        Text("• $item", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                    }
                }
                if (report.warnings.isNotEmpty()) {
                    Text("提示", style = MaterialTheme.typography.titleSmallEmphasized)
                    report.warnings.forEach { warning ->
                        Text("• $warning", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.common_confirm)) }
        },
    )
}

@Composable
private fun installErrorText(state: PluginInstallState.Failed): String = when (state.reason) {
    PluginErrorReason.INVALID_URL -> stringResource(R.string.plugins_error_invalid_url)
    PluginErrorReason.NETWORK -> stringResource(R.string.plugins_error_network, state.detail)
    PluginErrorReason.HTTP_STATUS -> stringResource(R.string.plugins_error_http, state.detail)
    PluginErrorReason.TOO_LARGE -> stringResource(R.string.plugins_error_too_large)
    PluginErrorReason.INVALID_JSON -> stringResource(R.string.plugins_error_invalid_json)
    PluginErrorReason.INVALID_MANIFEST -> stringResource(R.string.plugins_error_invalid_manifest)
    PluginErrorReason.IO -> stringResource(R.string.plugins_error_io, state.detail)
    null -> stringResource(R.string.plugins_error_unknown, state.detail)
}
