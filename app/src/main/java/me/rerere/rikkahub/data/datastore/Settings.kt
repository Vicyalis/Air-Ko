package me.rerere.rikkahub.data.datastore

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient
import me.rerere.ai.core.ReasoningLevel
import me.rerere.ai.provider.ProviderSetting
import me.rerere.asr.ASRProviderSetting
import me.rerere.mediagen.provider.MediaGenerationProviderSetting
import me.rerere.rikkahub.data.ai.mcp.McpServerConfig
import me.rerere.rikkahub.data.ai.prompts.DEFAULT_COMPRESS_PROMPT
import me.rerere.rikkahub.data.ai.prompts.DEFAULT_OCR_PROMPT
import me.rerere.rikkahub.data.ai.prompts.DEFAULT_SUGGESTION_PROMPT
import me.rerere.rikkahub.data.ai.prompts.DEFAULT_TITLE_PROMPT
import me.rerere.rikkahub.data.ai.prompts.DEFAULT_TRANSLATION_PROMPT
import me.rerere.rikkahub.data.model.Assistant
import me.rerere.rikkahub.data.model.Avatar
import me.rerere.rikkahub.data.model.Lorebook
import me.rerere.rikkahub.data.model.PriceOverride
import me.rerere.rikkahub.data.model.PromptInjection
import me.rerere.rikkahub.data.model.Tag
import me.rerere.rikkahub.data.sync.s3.S3Config
import me.rerere.rikkahub.ui.theme.CustomTheme
import me.rerere.rikkahub.ui.theme.PresetThemes
import me.rerere.search.SearchCommonOptions
import me.rerere.search.SearchServiceOptions
import me.rerere.tts.provider.TTSProviderSetting
import kotlin.uuid.Uuid

@Serializable
data class Settings(
    @Transient
    val init: Boolean = false,
    val dynamicColor: Boolean = true,
    val themeId: String = PresetThemes[0].id,
    val customThemes: List<CustomTheme> = emptyList(),
    val developerMode: Boolean = false,
    val displaySetting: DisplaySetting = DisplaySetting(),
    val networkSetting: NetworkSetting = NetworkSetting(),
    val favoriteModels: List<Uuid> = emptyList(),
    val chatModelId: Uuid = Uuid.random(),
    val fastModelId: Uuid = Uuid.random(),
    val fastModelReasoningLevel: ReasoningLevel = ReasoningLevel.AUTO,
    val imageGenerationModelId: Uuid = Uuid.random(),
    val enableAutoTitle: Boolean = true,
    val titlePrompt: String = DEFAULT_TITLE_PROMPT,
    val translateModeId: Uuid = Uuid.random(),
    val translatePrompt: String = DEFAULT_TRANSLATION_PROMPT,
    val translateThinkingBudget: Int = 0,
    // 翻译页的目标语言，存 BCP 47 语言标签
    val translateTargetLanguage: String = "zh-CN",
    val enableSuggestion: Boolean = true,
    val suggestionPrompt: String = DEFAULT_SUGGESTION_PROMPT,
    val ocrModelId: Uuid = Uuid.random(),
    val ocrPrompt: String = DEFAULT_OCR_PROMPT,
    val compressModelId: Uuid = Uuid.random(),
    val compressPrompt: String = DEFAULT_COMPRESS_PROMPT,
    val assistantId: Uuid = DEFAULT_ASSISTANT_ID,
    val providers: List<ProviderSetting> = DEFAULT_PROVIDERS,
    val assistants: List<Assistant> = DEFAULT_ASSISTANTS,
    val assistantTags: List<Tag> = emptyList(),
    val searchServices: List<SearchServiceOptions> = listOf(SearchServiceOptions.DEFAULT),
    val searchCommonOptions: SearchCommonOptions = SearchCommonOptions(),
    val searchServiceSelected: Int = 0,
    val mcpServers: List<McpServerConfig> = emptyList(),
    val webDavConfig: WebDavConfig = WebDavConfig(),
    val s3Config: S3Config = S3Config(),
    // RemoteFileStore 上传临时素材用的桶，和备份的 s3Config 互不影响；items 字段在这里不使用
    val uploadS3Config: S3Config = S3Config(),
    val mediaGenerationProviders: List<MediaGenerationProviderSetting> = emptyList(),
    val ttsProviders: List<TTSProviderSetting> = DEFAULT_TTS_PROVIDERS,
    val selectedTTSProviderId: Uuid = DEFAULT_SYSTEM_TTS_ID,
    val defaultTTSPlaybackSpeed: Float = 1.0f,
    val asrProviders: List<ASRProviderSetting> = emptyList(),
    val selectedASRProviderId: Uuid? = null,
    val modeInjections: List<PromptInjection.ModeInjection> = DEFAULT_MODE_INJECTIONS,
    val lorebooks: List<Lorebook> = emptyList(),
    val webServerEnabled: Boolean = false,
    val webServerPort: Int = 8080,
    val webServerJwtEnabled: Boolean = false,
    val webServerAccessPassword: String = "",
    val webServerLocalhostOnly: Boolean = false,
    // 网页端口映射：只有列在这里的端口能被 /p/{port}/ 代理
    val webServerPortMappings: List<WebServerPortMapping> = emptyList(),
    val backupReminderConfig: BackupReminderConfig = BackupReminderConfig(),
    // 终端会话热池: 预热好的 proot shell 让新标签页/下一条 AI 命令免去 1~3 秒冷启动。
    // 0 表示关闭。界面属于终端设置族(WP8/4.7), 现在先靠默认值生效。
    val terminalPrewarmSessions: Int = 1,
    val terminalPrewarmIdleMinutes: Int = 5,
    // 设备控制: 打开后会改动设备的动作(点击/滑动/输入/按键/打开应用)不再逐次请求确认。
    // 默认关(安全优先), 用户可在设备控制状态卡里放开。
    val deviceAgentAutoApprove: Boolean = false,
    // 对话页顶栏是否显示设备控制三色灯。
    val deviceControlShowIndicator: Boolean = true,

    // 模型价格覆盖：用户按实际账单声明的价格，统计计价时优先于内置参考表
    val modelPriceOverrides: List<PriceOverride> = emptyList(),

    /** 启动页：home＝主页；terminal＝直接打开 Linux 终端；desktop＝直接打开工作区桌面 */
    val startupTarget: String = "home",
    /** 启动直达终端/桌面时使用的工作区 id；空串表示使用第一个工作区 */
    val startupWorkspaceId: String = "",
    /** Harness 调参（默认关闭，保持内置行为） */
    val harness: HarnessSetting = HarnessSetting(),

    /** 已启用的 Air-Ko 插件 id；插件文件在 filesDir/plugins/<id>.json */
    val enabledPluginIds: Set<String> = emptySet(),

    /** 主动提问/提醒：默认关闭，用户明确开启并授予通知读取等权限后才工作 */
    val proactive: ProactiveSetting = ProactiveSetting(),

    /** Agent 后台与熄屏行为（第 21/22 条） */
    val agentPower: AgentPowerSetting = AgentPowerSetting(),

    /** 自选字体库：上传 TTF 并附带描述，AI 可选择使用（第 15 条） */
    val fontLibrary: List<CustomFontEntry> = emptyList(),

    /** 自创语言/文字的描述，让 AI 尽可能理解其含义（第 15 条） */
    val languageNotes: List<CustomLanguageNote> = emptyList(),
) {
    companion object {
        // 构造一个用于初始化的settings, 但它不能用于保存，防止使用初始值存储
        fun dummy() = Settings(init = true)
    }
}

/**
 * Harness 调参：默认关闭。开启后使用这里的值覆盖内置常量
 * （工具循环步数、单次工具输出上限、网络重试次数）。
 */
@Serializable
data class HarnessSetting(
    val customEnabled: Boolean = false,
    val maxSteps: Int = 32,
    val toolOutputKb: Int = 32,
    val networkRetries: Int = 3,
    // 0 = 按模型 contextLength 自动推导（留 20% 余量）；>0 时作为上下文 token 预算硬上限
    val contextTokenBudget: Int = 0,
    // 子智能体：0 表示禁止再派生子智能体（当前层算一层）；默认 1 层，与 DSH 一致但可调高
    val subagentMaxDepth: Int = 1,
    // 同时存活的子智能体上限（含后台），默认 8；0 表示禁止
    val subagentMaxActive: Int = 8,
    // 向量记忆检索（实验，第 14 条）：在注入完整记忆之外，按当前用户消息检索最相关的片段
    val vectorMemoryEnabled: Boolean = false,
)

@Serializable
data class ProactiveSetting(
    val enabled: Boolean = false,
    /** 两次主动检查之间的最短间隔，分钟 */
    val intervalMinutes: Int = 15,
    /** 读取通知栏内容（需用户授予通知使用权） */
    val readNotifications: Boolean = true,
    /** 读取当前屏幕文字摘要（需无障碍设备控制已连接；只读，不主动操作） */
    val readScreen: Boolean = true,
    /** 两次主动消息之间的冷却，分钟；避免打扰 */
    val cooldownMinutes: Int = 30,
    /** 每小时最多主动消息数（0=不限） */
    val maxPerHour: Int = 3,
    /** 深夜静默：开始/结束小时（24 小时制，start == end 表示关闭静默） */
    val quietStartHour: Int = 23,
    val quietEndHour: Int = 7,
    /** 允许 AI 在后台查询用户长期关注的话题（写入下发给模型的“兴趣”）；直播/新闻等 */
    val interests: String = "",
    /** 主动消息也追加到最近对话（用户可直接在对话里回复） */
    val appendToConversation: Boolean = true,
)

@Serializable
data class AgentPowerSetting(
    /** 空闲（没有 Agent 任务）时是否允许系统自动熄屏；false 表示停在聊天页时保持亮屏 */
    val allowAutoScreenOffWhenIdle: Boolean = true,
    /** Agent 任务运行中是否保持屏幕常亮（true 时用 keepScreenOn；熄屏后仍可继续） */
    val keepScreenOnWhileRunning: Boolean = false,
    /** 熄屏/切后台后是否允许 Agent 继续运行（前台服务 + 可选 partial wake lock） */
    val allowBackgroundRunAfterScreenOff: Boolean = true,
    /** 额外持有 CPU partial wake lock，尽量保证熄屏后长任务不被深度休眠打断（会增加耗电） */
    val holdWakeLockWhileRunning: Boolean = true,
)

@Serializable
data class CustomFontEntry(
    val id: String,
    /** Display name; also usable by the model via the font tool. */
    val name: String,
    /** Relative path under filesDir/fonts. */
    val relativePath: String,
    /** What the font looks like, glyph coverage, and any invented-script mapping. */
    val description: String = "",
    val createdAt: Long = System.currentTimeMillis(),
)

@Serializable
data class CustomLanguageNote(
    val id: String,
    val name: String,
    /** Plain-language description or mapping of the invented language/script. */
    val description: String,
    /** Optional example text to help the model understand. */
    val sample: String = "",
    val createdAt: Long = System.currentTimeMillis(),
)

@Serializable
data class NetworkSetting(
    val userAgent: String = "",
    val proxyUrl: String = "",
    val proxyUsername: String = "",
    val proxyPassword: String = "",
    val enableAutoRetry: Boolean = true,
)

/**
 * 网页端口映射：把设备上 127.0.0.1 的某个服务（如 code-server）
 * 通过内置 WebServer 的 `/p/{port}/` 暴露出去。
 *
 * 只有列在这里的端口才允许被代理，避免 WebServer 变成任意本地端口扫描器。
 */
@Serializable
data class WebServerPortMapping(
    val name: String = "",
    val port: Int = 0,
    val enabled: Boolean = true,
)

@Serializable
enum class ChatFontFamily {
    @SerialName("default")
    DEFAULT,
    @SerialName("serif")
    SERIF,
    @SerialName("monospace")
    MONOSPACE,

    @SerialName("custom")
    CUSTOM,
}

@Serializable
enum class BackgroundEffectType {
    @SerialName("blur")
    BLUR,

    @SerialName("glass")
    GLASS,
}

@Serializable
enum class ConversationSortOrder {
    @SerialName("update_time")
    UPDATE_TIME,

    @SerialName("create_time")
    CREATE_TIME,
}

@Serializable
enum class SidebarBackgroundType {
    /** 跟随主题，不做额外绘制 */
    @SerialName("theme")
    THEME,

    @SerialName("solid")
    SOLID,

    @SerialName("gradient")
    GRADIENT,

    @SerialName("image")
    IMAGE,
}

@Serializable
data class DisplaySetting(
    val userAvatar: Avatar = Avatar.Dummy,
    val userNickname: String = "",
    val useAppIconStyleLoadingIndicator: Boolean = true,
    val showUserAvatar: Boolean = true,
    val showAssistantBubble: Boolean = false,
    val bubbleOpacity: Float = 1.0f,
    val showModelIcon: Boolean = true,
    val showModelName: Boolean = true,
    val showDateTimeInMessage: Boolean = false,
    val showTokenUsage: Boolean = true,
    val showThinkingContent: Boolean = true,
    val autoCloseThinking: Boolean = true,
    val updateCheckDisabledUntilEpochMillis: Long = 0L,
    val showMessageJumper: Boolean = true,
    val messageJumperOnLeft: Boolean = false,
    val fontSizeRatio: Float = 1.0f,
    val enableMessageGenerationHapticEffect: Boolean = false,
    val skipCropImage: Boolean = true,
    val enableNotificationOnMessageGeneration: Boolean = false,
    val enableLiveUpdateNotification: Boolean = false,
    val codeBlockAutoWrap: Boolean = false,
    val codeBlockAutoCollapse: Boolean = false,
    val showLineNumbers: Boolean = false,
    val ttsOnlyReadQuoted: Boolean = false,
    val ttsOnlyReadOutsideBrackets: Boolean = false,
    val autoPlayTTSAfterGeneration: Boolean = false,
    val pasteLongTextAsFile: Boolean = false,
    val pasteLongTextThreshold: Int = 1000,
    // W1 7：新安装默认 Enter 发送（Shift+Enter 换行）；已显式存为 false 的老用户保留 false
    val sendOnEnter: Boolean = true,
    val enableAutoScroll: Boolean = true,
    /** 大屏进入聊天页时是否自动展开悬浮侧栏；默认关闭，避免返回主页时自己弹出。 */
    val drawerOpenByDefault: Boolean = false,
    val enableLatexRendering: Boolean = true,
    val enableQuoteHighlight: Boolean = false,
    val enableBlurEffect: Boolean = false,
    val backgroundEffectType: BackgroundEffectType = BackgroundEffectType.BLUR,
    val chatFontFamily: ChatFontFamily = ChatFontFamily.DEFAULT,
    val chatCustomFontPath: String = "",
    val chatCustomFontName: String = "",
    val enableVolumeKeyScroll: Boolean = false,
    val volumeKeyScrollRatio: Float = 1.0f,
    val conversationSortOrder: ConversationSortOrder = ConversationSortOrder.UPDATE_TIME,
    // 侧边栏（抽屉）背景
    val sidebarBackgroundType: SidebarBackgroundType = SidebarBackgroundType.THEME,
    /** 纯色背景的 ARGB；0 表示用主题色 */
    val sidebarBackgroundColor: Int = 0,
    /** 背景图在工作区文件目录下的相对路径 */
    val sidebarBackgroundImagePath: String = "",
    val sidebarBackgroundImageName: String = "",
    /** 背景图不透明度；太高文字会看不清 */
    val sidebarBackgroundImageOpacity: Float = 0.35f,
    /** 工作区终端把 AI 会话固定排在第一个标签页 */
    val terminalPinAiSession: Boolean = true,
    /** 打开工作区桌面时默认进入全屏 */
    val desktopFullscreenByDefault: Boolean = true,
)

@Serializable
data class WebDavConfig(
    val url: String = "",
    val username: String = "",
    val password: String = "",
    val path: String = "airko_backups",
    val items: List<BackupItem> = listOf(
        BackupItem.DATABASE,
        BackupItem.FILES
    ),
) {
    @Serializable
    enum class BackupItem {
        DATABASE,
        FILES,

        /** 终端工作区信息与 /workspace 用户文件 (rootfs 不打包, 恢复时按发行版重新下载) */
        TERMINAL,
    }
}

@Serializable
data class BackupReminderConfig(
    val enabled: Boolean = false,
    val intervalDays: Int = 7,
    val lastBackupTime: Long = 0L,
)
