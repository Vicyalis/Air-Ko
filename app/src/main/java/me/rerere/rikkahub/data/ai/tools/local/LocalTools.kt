package me.rerere.rikkahub.data.ai.tools.local

import android.content.Context
import kotlin.uuid.Uuid
import me.rerere.ai.core.Tool
import me.rerere.rikkahub.agentcontrol.AgentControlHub
import me.rerere.rikkahub.agentcontrol.AgentControlService
import me.rerere.rikkahub.data.datastore.SettingsStore
import me.rerere.rikkahub.data.event.AppEventBus
import me.rerere.rikkahub.data.plugin.PluginManager
import me.rerere.rikkahub.data.repository.ConversationRepository
import me.rerere.rikkahub.data.skills.SkillManager
import me.rerere.rikkahub.device.DeviceControlSessionGuard
import me.rerere.rikkahub.font.FontTools
import me.rerere.rikkahub.virtualscreen.VirtualScreenTools
import me.rerere.tts.provider.TTSManager

/**
 * 总开关关闭时需要确认的本地工具：会改动设备/剪贴板、读取隐私数据或执行代码。
 * get_time_info 与 chart_display 只读或仅影响界面，不需要打断用户。
 */
private val LOCAL_TOOLS_REQUIRING_APPROVAL = setOf(
    "eval_javascript",
    "clipboard_tool",
    "text_to_speech",
    "get_screen_time",
    "calendar_query",
    "calendar_create",
)

private const val ASK_USER_TOOL_NAME = "ask_user"
private const val DEVICE_TOOL_PREFIX = "device_"

/**
 * ask_user 的「审批」界面就是提问界面，不能被总开关绕过；
 * 设备控制工具有自己的 deviceAgentAutoApprove / 单工具覆盖，也不走本地工具总开关。
 */
private fun Tool.applyLocalToolApproval(autoApprove: Boolean): Tool = when {
    name == ASK_USER_TOOL_NAME -> this
    name.startsWith(DEVICE_TOOL_PREFIX) -> this
    name in LOCAL_TOOLS_REQUIRING_APPROVAL -> copy(needsApproval = { !autoApprove })
    else -> this
}

class LocalTools(
    private val context: Context,
    private val eventBus: AppEventBus,
    private val ttsManager: TTSManager,
    private val settingsStore: SettingsStore,
    private val skillManager: SkillManager,
    private val pluginManager: PluginManager,
    private val conversationRepository: ConversationRepository,
) {
    val javascriptTool by lazy { buildJavascriptTool() }

    val timeTool by lazy { buildTimeInfoTool() }

    val clipboardTool by lazy { buildClipboardTool(context) }

    val ttsTool by lazy { buildTextToSpeechTool(eventBus, ttsManager, settingsStore) }

    val askUserTool by lazy { buildAskUserTool() }

    val screenTimeTool by lazy { buildScreenTimeTool(context, eventBus) }

    val calendarQueryTool by lazy { buildCalendarQueryTool(context) }

    val calendarCreateTool by lazy { buildCalendarCreateTool(context) }

    val chartDisplayTool by lazy { buildChartDisplayTool() }

    private val deviceControlTools by lazy { DeviceControlTools(context, settingsStore) }

    private val virtualScreenTools by lazy { VirtualScreenTools(context, settingsStore) }

    private val fontTools by lazy { FontTools(context, settingsStore) }

    /**
     * 聊天内创建 Skill / 插件 / MCP 的作者工具（始终可用，强制审批）。
     * 它们不是普通「本地工具选项」，不需要用户在 Assistant 设置里逐项开启。
     */
    private val extensionAuthoringTools by lazy {
        ExtensionAuthoringTools(
            context = context,
            settingsStore = settingsStore,
            skillManager = skillManager,
            pluginManager = pluginManager,
            conversationRepository = conversationRepository,
        )
    }

    fun getTools(
        options: List<LocalToolOption>,
        autoApprove: Boolean = false,
        conversationId: String? = null,
        assistantId: Uuid? = null,
    ): List<Tool> {
        val tools = mutableListOf<Tool>()
        if (options.contains(LocalToolOption.JavascriptEngine)) {
            tools.add(javascriptTool)
        }
        if (options.contains(LocalToolOption.TimeInfo)) {
            tools.add(timeTool)
        }
        if (options.contains(LocalToolOption.Clipboard)) {
            tools.add(clipboardTool)
        }
        if (options.contains(LocalToolOption.Tts)) {
            tools.add(ttsTool)
        }
        if (options.contains(LocalToolOption.AskUser)) {
            tools.add(askUserTool)
        }
        if (options.contains(LocalToolOption.ScreenTime)) {
            tools.add(screenTimeTool)
        }
        if (options.contains(LocalToolOption.Calendar)) {
            tools.add(calendarQueryTool)
            tools.add(calendarCreateTool)
        }
        if (options.contains(LocalToolOption.ChartDisplay)) {
            tools.add(chartDisplayTool)
        }
        if (options.contains(LocalToolOption.DeviceControl)) {
            // 设备控制工具的审批只由 DeviceControlTools.approval()（全局 deviceAgentAutoApprove
            // + 单工具覆盖）决定；工作区 allowAllTools、本地工具总开关都不再隐式放行设备控制。
            // 主屏设备工具与虚拟屏工具都会在运行期间向通知/悬浮胶囊暴露 "屏幕控制/虚拟屏" 敏感状态。
            tools.addAll(
                deviceControlTools.getTools().map { tool ->
                    Tool(
                        name = tool.name,
                        description = tool.description,
                        parameters = tool.parameters,
                        systemPrompt = tool.systemPrompt,
                        needsApproval = tool.needsApproval,
                        concurrencySafe = tool.concurrencySafe,
                        execute = { args ->
                            DeviceControlSessionGuard.ensureAllowed(
                                context,
                                conversationId ?: "unknown",
                            )
                            AgentControlHub.setDeviceControlActive(true)
                            AgentControlService.start(context)
                            try {
                                tool.execute(args)
                            } finally {
                                AgentControlHub.setDeviceControlActive(false)
                            }
                        },
                    )
                }
            )
            tools.addAll(
                virtualScreenTools.getTools().map { tool ->
                    Tool(
                        name = tool.name,
                        description = tool.description,
                        parameters = tool.parameters,
                        systemPrompt = tool.systemPrompt,
                        needsApproval = tool.needsApproval,
                        concurrencySafe = tool.concurrencySafe,
                        execute = { args ->
                            DeviceControlSessionGuard.ensureAllowed(
                                context,
                                conversationId ?: "unknown",
                            )
                            tool.execute(args)
                        },
                    )
                }
            )
        }
        // 字体/自创语言工具只在用户提供了字体库或语言说明时暴露，避免空工具占 prompt。
        if (settingsStore.settingsFlow.value.fontLibrary.isNotEmpty() || settingsStore.settingsFlow.value.languageNotes.isNotEmpty()) {
            tools.addAll(fontTools.getTools())
        }
        // 扩展作者工具：始终注入（带强制审批），让「帮我把这套流程做成技能/插件」在任意对话可用。
        // conversationId 是字符串（旧接口），转成 Uuid 以便把新技能/ MCP 立即挂到当前会话。
        val conversationUuid = conversationId?.let { id -> runCatching { Uuid.parse(id) }.getOrNull() }
        tools.addAll(extensionAuthoringTools.getTools(assistantId = assistantId, conversationId = conversationUuid))
        return tools.map { it.applyLocalToolApproval(autoApprove) }
    }
}
