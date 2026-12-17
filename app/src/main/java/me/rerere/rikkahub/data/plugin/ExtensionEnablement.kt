package me.rerere.rikkahub.data.plugin

import kotlin.uuid.Uuid
import kotlinx.coroutines.flow.first
import me.rerere.rikkahub.data.datastore.SettingsStore
import me.rerere.rikkahub.data.model.Conversation
import me.rerere.rikkahub.data.model.ConversationConfig
import me.rerere.rikkahub.data.repository.ConversationRepository
import me.rerere.rikkahub.data.skills.SkillManager

/**
 * 统一扩展开关语义的落点。
 *
 * 技能/MCP 在 Air-Ko 里天然是「每个助手一份启用列表」，而会话落库后又会把
 * `enabledSkills` / `mcpServers` 固化进 `Conversation.config`。所以：
 * - 统一页面里的开关 = 「对全部助手 + 全部已有会话生效」；
 * - 聊天里 AI 刚创建的技能/MCP = 「当前助手 + 当前会话」立即生效（同时写入助手默认值），
 *   下一轮生成（工具列表/技能目录每轮重建）即可用。
 */
object ExtensionEnablement {
    suspend fun setSkillEnabledForAll(
        settingsStore: SettingsStore,
        conversationRepository: ConversationRepository,
        skillName: String,
        enabled: Boolean,
    ) {
        val conversations = allConversations(settingsStore, conversationRepository)
        settingsStore.update { settings ->
            var changed = false
            val assistants = settings.assistants.map { assistant ->
                val skills = if (enabled) assistant.enabledSkills + skillName else assistant.enabledSkills - skillName
                if (skills == assistant.enabledSkills) assistant else {
                    changed = true
                    assistant.copy(enabledSkills = skills)
                }
            }
            if (changed) settings.copy(assistants = assistants) else settings
        }
        updateConversations(conversationRepository, conversations) { config ->
            config.copy(
                enabledSkills = if (enabled) config.enabledSkills + skillName else config.enabledSkills - skillName
            )
        }
    }

    suspend fun setMcpEnabledForAll(
        settingsStore: SettingsStore,
        conversationRepository: ConversationRepository,
        serverId: Uuid,
        enabled: Boolean,
    ) {
        val conversations = allConversations(settingsStore, conversationRepository)
        settingsStore.update { settings ->
            var changed = false
            val servers = settings.mcpServers.map { server ->
                if (server.id != serverId || server.commonOptions.enable == enabled) server else {
                    changed = true
                    server.clone(commonOptions = server.commonOptions.copy(enable = enabled))
                }
            }
            val assistants = if (enabled) {
                settings.assistants.map { assistant ->
                    if (serverId in assistant.mcpServers) assistant else {
                        changed = true
                        assistant.copy(mcpServers = assistant.mcpServers + serverId)
                    }
                }
            } else {
                settings.assistants
            }
            if (changed) settings.copy(mcpServers = servers, assistants = assistants) else settings
        }
        if (enabled) {
            updateConversations(conversationRepository, conversations) { config ->
                config.copy(mcpServers = config.mcpServers + serverId)
            }
        }
    }

    /** AI 创建技能后：仅当前助手 + 当前会话立即启用（其它助手不受影响）。 */
    suspend fun enableSkillForAssistant(
        settingsStore: SettingsStore,
        conversationRepository: ConversationRepository,
        skillName: String,
        assistantId: Uuid?,
        conversationId: Uuid?,
    ) {
        settingsStore.update { settings ->
            var changed = false
            val assistants = settings.assistants.map { assistant ->
                val target = assistantId == null || assistant.id == assistantId
                if (!target || skillName in assistant.enabledSkills) assistant else {
                    changed = true
                    assistant.copy(enabledSkills = assistant.enabledSkills + skillName)
                }
            }
            if (changed) settings.copy(assistants = assistants) else settings
        }
        updateSingleConversation(conversationRepository, conversationId) { config ->
            config.copy(enabledSkills = config.enabledSkills + skillName)
        }
    }

    /** AI 创建 MCP 后：server 全局启用，并加入当前助手 + 当前会话。 */
    suspend fun enableMcpForAssistant(
        settingsStore: SettingsStore,
        conversationRepository: ConversationRepository,
        serverId: Uuid,
        assistantId: Uuid?,
        conversationId: Uuid?,
    ) {
        settingsStore.update { settings ->
            val assistants = settings.assistants.map { assistant ->
                val target = assistantId == null || assistant.id == assistantId
                if (!target || serverId in assistant.mcpServers) assistant
                else assistant.copy(mcpServers = assistant.mcpServers + serverId)
            }
            if (assistants == settings.assistants) settings else settings.copy(assistants = assistants)
        }
        updateSingleConversation(conversationRepository, conversationId) { config ->
            config.copy(mcpServers = config.mcpServers + serverId)
        }
    }

    /** 统一目录里删除技能：清助手/会话引用，再删技能目录。 */
    suspend fun deleteSkillEverywhere(
        settingsStore: SettingsStore,
        conversationRepository: ConversationRepository,
        skillManager: SkillManager,
        skillName: String,
    ): Boolean {
        val conversations = allConversations(settingsStore, conversationRepository)
        val deleted = skillManager.deleteSkill(skillName)
        updateConversations(conversationRepository, conversations) { config ->
            config.copy(enabledSkills = config.enabledSkills - skillName)
        }
        return deleted
    }

    /** 统一目录里删除 MCP：清配置、助手与会话引用。 */
    suspend fun deleteMcpEverywhere(
        settingsStore: SettingsStore,
        conversationRepository: ConversationRepository,
        serverId: Uuid,
    ) {
        val conversations = allConversations(settingsStore, conversationRepository)
        settingsStore.update { settings ->
            settings.copy(
                mcpServers = settings.mcpServers.filterNot { it.id == serverId },
                assistants = settings.assistants.map { assistant ->
                    if (serverId in assistant.mcpServers) assistant.copy(mcpServers = assistant.mcpServers - serverId) else assistant
                },
            )
        }
        updateConversations(conversationRepository, conversations) { config ->
            config.copy(mcpServers = config.mcpServers - serverId)
        }
    }

    private suspend fun allConversations(
        settingsStore: SettingsStore,
        conversationRepository: ConversationRepository,
    ): List<Conversation> {
        val assistantIds = settingsStore.settingsFlow.value.assistants.map { it.id }.distinct()
        return assistantIds.flatMap { assistantId ->
            runCatching { conversationRepository.getConversationsOfAssistant(assistantId).first() }
                .getOrDefault(emptyList())
        }
    }

    private suspend fun updateConversations(
        conversationRepository: ConversationRepository,
        conversations: List<Conversation>,
        transform: (ConversationConfig) -> ConversationConfig,
    ) {
        conversations.forEach { conversation ->
            val config = conversation.config ?: return@forEach
            val updated = transform(config)
            if (updated != config) {
                runCatching {
                    conversationRepository.updateConversationConfig(conversation.copy(config = updated))
                }
            }
        }
    }

    private suspend fun updateSingleConversation(
        conversationRepository: ConversationRepository,
        conversationId: Uuid?,
        transform: (ConversationConfig) -> ConversationConfig,
    ) {
        val id = conversationId ?: return
        val conversation = runCatching { conversationRepository.getConversationById(id) }.getOrNull() ?: return
        val config = conversation.config ?: return
        val updated = transform(config)
        if (updated != config) {
            runCatching {
                conversationRepository.updateConversationConfig(conversation.copy(config = updated))
            }
        }
    }
}
