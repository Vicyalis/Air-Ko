package me.rerere.rikkahub.data.ai.tools

import android.content.Context
import android.util.Log
import kotlinx.serialization.json.jsonObject
import me.rerere.ai.core.Tool
import me.rerere.ai.provider.BuiltInTools
import me.rerere.ai.provider.Model
import me.rerere.rikkahub.data.ai.mcp.McpManager
import me.rerere.rikkahub.data.ai.subagent.SubagentTools
import me.rerere.rikkahub.data.ai.mcp.isValidMcpServerName
import me.rerere.rikkahub.data.ai.tools.local.LocalTools
import me.rerere.rikkahub.data.datastore.Settings
import me.rerere.rikkahub.data.skills.SkillManager
import me.rerere.rikkahub.data.model.Assistant
import me.rerere.rikkahub.data.security.GlobalApprovalPolicy
import me.rerere.rikkahub.data.repository.ConversationRepository
import me.rerere.rikkahub.data.repository.MemoryRepository
import me.rerere.rikkahub.data.repository.WorkspaceRepository
import me.rerere.rikkahub.data.repository.memoryId
import me.rerere.workspace.WorkspaceShellStatus

private const val TAG = "ChatToolFactory"

internal fun shouldUseExternalWebSearch(assistant: Assistant, model: Model): Boolean {
    return assistant.enableWebSearch && BuiltInTools.Search !in model.tools
}

class InvalidMcpServerNamesException(val names: List<String>) :
    IllegalStateException("Invalid MCP server names: ${names.joinToString(", ")}")

/** Creates the complete tool set for one generation run, including approval resumption. */
class ChatToolFactory(
    private val context: Context,
    private val memoryRepository: MemoryRepository,
    private val conversationRepository: ConversationRepository,
    private val localTools: LocalTools,
    private val mcpManager: McpManager,
    private val skillManager: SkillManager,
    private val workspaceRepository: WorkspaceRepository,
) {
    suspend fun createTools(
        settings: Settings,
        assistant: Assistant,
        model: Model,
        workspaceCwd: String? = null,
        conversationId: String? = null,
    ): List<Tool> {
        // 最终工具列表统一套用「权限与审查」全局策略（全部审查 / 跟随单项 / 全部放行）。
        // 覆盖设备、虚拟屏、本地工具、MCP、技能与扩展创作工具；子智能体复用同一列表。
        return GlobalApprovalPolicy.apply(tools = assembleTools(settings, assistant, model, workspaceCwd, conversationId), context = context)
    }

    private suspend fun assembleTools(
        settings: Settings,
        assistant: Assistant,
        model: Model,
        workspaceCwd: String?,
        conversationId: String?,
    ): List<Tool> = buildList {
        val workspace = assistant.workspaceId?.toString()?.let { workspaceRepository.getById(it) }
        if (assistant.enableMemory) {
            addAll(buildMemoryTools(memoryRepository, assistant.memoryId))
        }
        if (shouldUseExternalWebSearch(assistant, model)) {
            addAll(createSearchTools(settings))
        }
        addAll(
            localTools.getTools(
                options = assistant.localTools,
                autoApprove = assistant.localToolsAutoApprove,
                conversationId = conversationId,
                assistantId = assistant.id,
            )
        )
        if (assistant.enableRecentChatsReference) {
            addAll(createConversationTools(conversationRepository, assistant.id))
        }
        addAll(
            createWorkspaceToolsIfReady(
                workspace = workspace,
                cwd = workspaceCwd,
                autoApprove = assistant.localToolsAutoApprove,
            )
        )
        if (assistant.enabledSkills.isNotEmpty()) {
            addAll(
                createSkillTools(
                    enabledSkills = assistant.enabledSkills,
                    allSkills = skillManager.listSkills(),
                )
            )
        }

        // 子智能体由 GenerationLoop 按本次 model/assistant/tools 重新绑定执行体；
        // 这里只负责把四个工具定义放进本轮工具集。默认深度 1 / 并发 8（可调）。
        addAll(SubagentTools.getTools())

        val mcpTools = mcpManager.getAllAvailableTools(assistant)
        val invalidNames = mcpTools
            .map { it.second }
            .distinct()
            .filter { name -> !isValidMcpServerName(name) }
        if (invalidNames.isNotEmpty()) {
            throw InvalidMcpServerNamesException(invalidNames)
        }
        mcpTools.forEach { (serverId, serverName, tool) ->
            add(
                Tool(
                    name = "mcp__${serverName}__${tool.name}",
                    description = tool.description ?: "",
                    parameters = { tool.inputSchema },
                    needsApproval = { tool.needsApproval },
                    execute = { mcpManager.callTool(serverId, tool.name, it.jsonObject) },
                )
            )
        }
    }

    private suspend fun createWorkspaceToolsIfReady(
        workspace: me.rerere.rikkahub.data.db.entity.WorkspaceEntity?,
        cwd: String?,
        autoApprove: Boolean,
    ): List<Tool> {
        if (workspace == null) return emptyList()
        if (workspace.shellStatus != WorkspaceShellStatus.READY.name) {
            Log.d(
                TAG,
                "createWorkspaceToolsIfReady: skip workspace tools, workspace=${workspace.id}, status=${workspace.shellStatus}"
            )
            return emptyList()
        }
        return createWorkspaceTools(
            workspaceId = workspace.id,
            workspaceRepository = workspaceRepository,
            cwd = cwd,
            autoApprove = autoApprove,
            allowAll = workspace.allowAllTools,
        )
    }
}
