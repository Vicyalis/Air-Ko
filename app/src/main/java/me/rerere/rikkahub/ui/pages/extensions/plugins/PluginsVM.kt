package me.rerere.rikkahub.ui.pages.extensions.plugins

import kotlinx.serialization.encodeToString
import android.content.Context
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlin.uuid.Uuid
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.rerere.rikkahub.data.datastore.Settings
import me.rerere.rikkahub.data.datastore.SettingsStore
import me.rerere.rikkahub.data.files.FileUtils
import me.rerere.rikkahub.data.plugin.DshBundleInstaller
import me.rerere.rikkahub.data.plugin.DshInstallReport
import me.rerere.rikkahub.data.plugin.ExtensionEnablement
import me.rerere.rikkahub.data.plugin.ExtensionItem
import me.rerere.rikkahub.data.plugin.ExtensionKind
import me.rerere.rikkahub.data.plugin.InstalledPlugin
import me.rerere.rikkahub.data.plugin.PluginErrorReason
import me.rerere.rikkahub.data.plugin.PluginException
import me.rerere.rikkahub.data.plugin.PluginLoadError
import me.rerere.rikkahub.data.plugin.PluginManager
import me.rerere.rikkahub.data.plugin.PluginManifest
import me.rerere.rikkahub.data.plugin.buildExtensionCatalog
import me.rerere.rikkahub.data.plugin.buildSkillBridgeManifest
import me.rerere.rikkahub.data.repository.ConversationRepository
import me.rerere.rikkahub.data.skills.SkillManager
import me.rerere.rikkahub.data.skills.SkillMetadata
import me.rerere.rikkahub.utils.JsonInstant

/** 安装动作的状态机，失败原因交给页面翻成本地化文案。 */
sealed interface PluginInstallState {
    data object Idle : PluginInstallState

    /** [key] 是触发安装的条目（url / sample / store id / all），页面用它显示单项进度。 */
    data class Running(val key: String? = null) : PluginInstallState

    data class Success(
        val pluginName: String,
        val count: Int = 1,
        val key: String? = null,
    ) : PluginInstallState

    data class Failed(
        val reason: PluginErrorReason?,
        val detail: String,
        val key: String? = null,
    ) : PluginInstallState
}

/**
 * 统一扩展页的 VM：插件 / 技能 / MCP 共用一个目录（[catalog]），
 * 并负责导入 DSH 包、URL/示例插件、转换技能→插件。
 */
class PluginsVM(
    private val pluginManager: PluginManager,
    private val skillManager: SkillManager,
    private val settingsStore: SettingsStore,
    private val dshInstaller: DshBundleInstaller,
    private val conversationRepository: ConversationRepository,
) : ViewModel() {
    val plugins: StateFlow<List<InstalledPlugin>> = pluginManager.installed
    val loadErrors: StateFlow<List<PluginLoadError>> = pluginManager.loadErrors

    private val _skills = MutableStateFlow<List<SkillMetadata>>(emptyList())
    private val _catalog = MutableStateFlow<List<ExtensionItem>>(emptyList())
    val catalog: StateFlow<List<ExtensionItem>> = _catalog.asStateFlow()

    private val _installState = MutableStateFlow<PluginInstallState>(PluginInstallState.Idle)
    val installState: StateFlow<PluginInstallState> = _installState.asStateFlow()

    private val _importing = MutableStateFlow(false)
    val importing: StateFlow<Boolean> = _importing.asStateFlow()

    private val _lastReport = MutableStateFlow<DshInstallReport?>(null)
    val lastReport: StateFlow<DshInstallReport?> = _lastReport.asStateFlow()

    private val _message = MutableStateFlow<String?>(null)
    val message: StateFlow<String?> = _message.asStateFlow()

    init {
        viewModelScope.launch(Dispatchers.IO) { reloadSkills() }
        viewModelScope.launch {
            combine(
                pluginManager.installed,
                settingsStore.settingsFlow,
                _skills,
            ) { plugins, settings, skills -> Triple(plugins, settings, skills) }
                .collectLatest { (plugins, settings, skills) ->
                    val items = withContext(Dispatchers.IO) {
                        runCatching { buildCatalog(plugins, settings, skills) }.getOrDefault(emptyList())
                    }
                    _catalog.value = items
                }
        }
    }

    private fun buildCatalog(
        plugins: List<InstalledPlugin>,
        settings: Settings,
        skills: List<SkillMetadata>,
    ): List<ExtensionItem> = buildExtensionCatalog(
        plugins = plugins,
        skills = skills,
        settings = settings,
        rawPlugin = { id ->
            runCatching { pluginManager.pluginFile(id).takeIf { it.isFile }?.readText() }.getOrNull()
        },
        rawSkill = { name ->
            skills.firstOrNull { it.name == name }?.let { skill ->
                runCatching { skill.skillFile.readText() }.getOrNull()
            }
        },
        skillFiles = { skill ->
            runCatching {
                skill.skillDir.walkTopDown()
                    .filter { it.isFile }
                    .map { it.relativeTo(skill.skillDir).path }
                    .sorted()
                    .toList()
            }.getOrDefault(emptyList())
        },
    )

    private suspend fun reloadSkills() {
        runCatching { skillManager.listSkills() }.onSuccess { _skills.value = it }
    }

    fun consumeMessage() {
        _message.value = null
    }

    fun consumeReport() {
        _lastReport.value = null
    }

    fun refresh() {
        pluginManager.refresh()
        viewModelScope.launch(Dispatchers.IO) { reloadSkills() }
    }

    // ---- 传统插件安装入口（保留：URL JSON / 示例） ----

    fun installFromUrl(url: String) {
        if (url.isBlank() || _installState.value is PluginInstallState.Running) return
        viewModelScope.launch {
            _installState.value = PluginInstallState.Running("url")
            _installState.value = pluginManager.installFromUrl(url).fold(
                onSuccess = { PluginInstallState.Success(it.manifest.name, key = "url") },
                onFailure = { it.toInstallFailure("url") },
            )
        }
    }

    fun installSample() {
        if (_installState.value is PluginInstallState.Running) return
        viewModelScope.launch {
            _installState.value = PluginInstallState.Running("sample")
            _installState.value = pluginManager.installFromJson(SAMPLE_PLUGIN_JSON).fold(
                onSuccess = { PluginInstallState.Success(it.manifest.name, key = "sample") },
                onFailure = { it.toInstallFailure("sample") },
            )
        }
    }

    /** 安装随 APK 打包的 DSH 兼容移植版（离线可用，资源内提示词包）。 */
    fun installBundled(key: String, assetPath: String) {
        if (_installState.value is PluginInstallState.Running) return
        viewModelScope.launch {
            _installState.value = PluginInstallState.Running(key)
            _installState.value = pluginManager.installFromAsset(assetPath).fold(
                onSuccess = { PluginInstallState.Success(it.manifest.name, key = key) },
                onFailure = { it.toInstallFailure(key) },
            )
        }
    }

    fun dismissInstallState() {
        if (_installState.value !is PluginInstallState.Running) {
            _installState.value = PluginInstallState.Idle
        }
    }

    // ---- 文件导入（DSH SKILL.md / prompt JSON / zip / tgz） ----

    fun importFromUri(context: Context, uri: Uri) {
        if (_importing.value) return
        val appContext = context.applicationContext
        viewModelScope.launch {
            _importing.value = true
            _message.value = null
            runCatching {
                withContext(Dispatchers.IO) {
                    val fileName = FileUtils.getFileNameFromUri(appContext, uri) ?: "import.bin"
                    val bytes = appContext.contentResolver.openInputStream(uri)?.use { it.readBytes() }
                        ?: error("无法读取文件")
                    if (bytes.size > 24 * 1024 * 1024) error("文件过大（>24 MB）")
                    val lower = fileName.lowercase()
                    val looksArchive = lower.endsWith(".zip") || lower.endsWith(".tgz") ||
                        lower.endsWith(".tar.gz") || lower.endsWith(".gz") ||
                        (bytes.size >= 2 && bytes[0] == 'P'.code.toByte() && bytes[1] == 'K'.code.toByte()) ||
                        (bytes.size >= 2 && bytes[0] == 0x1f.toByte() && bytes[1] == 0x8b.toByte())
                    if (looksArchive) {
                        dshInstaller.installArchive(bytes, fileName)
                    } else {
                        dshInstaller.installTextDocument(bytes.toString(Charsets.UTF_8), fileName)
                    }
                }
            }.onSuccess { report ->
                _lastReport.value = report
                if (report.success) {
                    reloadSkills()
                }
            }.onFailure { error ->
                _message.value = "导入失败：${error.message ?: error.javaClass.simpleName}"
            }
            _importing.value = false
        }
    }

    // ---- 统一开关 / 删除 / 转换 ----

    fun setEnabled(item: ExtensionItem, enabled: Boolean) {
        viewModelScope.launch {
            runCatching {
                when (item.kind) {
                    ExtensionKind.PLUGIN -> pluginManager.setEnabled(item.id, enabled)
                    ExtensionKind.SKILL -> ExtensionEnablement.setSkillEnabledForAll(
                        settingsStore, conversationRepository, item.id, enabled,
                    )

                    ExtensionKind.MCP -> Uuid.parse(item.id).let { id ->
                        ExtensionEnablement.setMcpEnabledForAll(settingsStore, conversationRepository, id, enabled)
                    }
                }
            }.onFailure { error ->
                _message.value = "操作失败：${error.message ?: error.javaClass.simpleName}"
            }
        }
    }

    fun delete(item: ExtensionItem) {
        viewModelScope.launch {
            runCatching {
                when (item.kind) {
                    ExtensionKind.PLUGIN -> pluginManager.delete(item.id)
                    ExtensionKind.SKILL -> {
                        if (item.origin == "内置技能") {
                            _message.value = "内置技能不能删除，可以关闭它的启用开关"
                            return@launch
                        }
                        ExtensionEnablement.deleteSkillEverywhere(
                            settingsStore, conversationRepository, skillManager, item.id,
                        )
                    }

                    ExtensionKind.MCP -> Uuid.parse(item.id).let { id ->
                        ExtensionEnablement.deleteMcpEverywhere(settingsStore, conversationRepository, id)
                    }
                }
            }.onSuccess {
                if (item.kind == ExtensionKind.SKILL) reloadSkills()
                _message.value = "已删除「${item.name}」"
            }.onFailure { error ->
                _message.value = "删除失败：${error.message ?: error.javaClass.simpleName}"
            }
        }
    }

    /** 把技能转为提示词插件（共享启用/列表；插件页可关闭）。 */
    fun convertSkillToPlugin(item: ExtensionItem) {
        if (item.kind != ExtensionKind.SKILL) return
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                val manifest: PluginManifest = buildSkillBridgeManifest(
                    skillName = item.id,
                    description = item.summary,
                    rawSkillMd = item.raw,
                )
                val json = JsonInstant.encodeToString(PluginManifest.serializer(), manifest)
                pluginManager.installFromJson(json).getOrThrow().manifest
            }.onSuccess { manifest ->
                _message.value = "已把技能「${item.name}」转为提示词插件并启用（${manifest.id}）"
            }.onFailure { error ->
                _message.value = "转换失败：${error.message ?: error.javaClass.simpleName}"
            }
        }
    }
}

private fun Throwable.toInstallFailure(key: String? = null): PluginInstallState.Failed = when (this) {
    is PluginException -> PluginInstallState.Failed(
        reason = reason,
        detail = message.orEmpty(),
        key = key,
    )

    else -> PluginInstallState.Failed(
        reason = null,
        detail = message ?: this::class.java.simpleName,
        key = key,
    )
}
