package me.rerere.rikkahub.data.ai.tools.local

import android.content.Context
import kotlin.uuid.Uuid
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import me.rerere.ai.core.InputSchema
import me.rerere.ai.core.Tool
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.data.ai.mcp.serverUrl
import me.rerere.rikkahub.data.datastore.SettingsStore
import me.rerere.rikkahub.data.plugin.DshCompat
import me.rerere.rikkahub.data.plugin.ExtensionAuthoring
import me.rerere.rikkahub.data.plugin.ExtensionEnablement
import me.rerere.rikkahub.data.plugin.PluginManager
import me.rerere.rikkahub.data.plugin.PluginManifest
import me.rerere.rikkahub.data.repository.ConversationRepository
import me.rerere.rikkahub.data.skills.SkillManager
import me.rerere.rikkahub.utils.JsonInstant

/**
 * 聊天里的「扩展作者」工具：让模型在对话中把用户要的工作流/提示词/MCP 连接真正落盘安装。
 *
 * 安全模型：
 * - 三个工具都 **强制需要用户审批**（`needsApproval = { true }`，不受 localToolsAutoApprove 影响）；
 *   子智能体没有审批入口，需要审批的调用会被 GenerationLoop 直接标成 Denied，因此不能借道绕过。
 * - 技能名强制 kebab-case、路径由 [SkillManager.saveSkill] 的原子写入约束；插件 id 由后端生成，
 *   绝不接受任意文件名；MCP 只允许 http(s)，不允许 stdio/本地命令。
 * - 工具返回结构化 JSON，包含实际写入位置与「下一轮生效」的说明，模型不能凭空宣称已生效。
 */
class ExtensionAuthoringTools(
    private val context: Context,
    private val settingsStore: SettingsStore,
    private val skillManager: SkillManager,
    private val pluginManager: PluginManager,
    private val conversationRepository: ConversationRepository,
) {
    fun getTools(
        assistantId: Uuid? = null,
        conversationId: Uuid? = null,
    ): List<Tool> = listOf(
        createSkillTool(assistantId, conversationId),
        createPluginTool(),
        createMcpServerTool(assistantId, conversationId),
    )

    private fun createSkillTool(assistantId: Uuid?, conversationId: Uuid?): Tool = Tool(
        name = "create_skill",
        description = """
            Create or update a reusable Air-Ko skill (a SKILL.md with YAML front matter and Markdown instructions) from what the user asked for. Writes it to the local skill store and enables it for this conversation immediately; the model can load it with use_skill from the next turn. Requires user approval. Use for saved, on-demand workflows — not for one-off answers. Use create_plugin for always-on prompt rules and create_mcp_server for external tools.
        """.trimIndent().replace("\n", " "),
        parameters = {
            InputSchema.Obj(
                properties = buildJsonObject {
                    put("name", buildJsonObject {
                        put("type", "string")
                        put("description", "Kebab-case skill id, lowercase letters/digits separated by '-', e.g. weekly-review. Must be unique unless overwrite=true.")
                    })
                    put("description", buildJsonObject {
                        put("type", "string")
                        put("description", "Short routing description that tells the model when to use this skill (required, max 1024 chars).")
                    })
                    put("instructions", buildJsonObject {
                        put("type", "string")
                        put("description", "Markdown body of the skill: concrete steps, constraints, tools/format to use. Max 64 KB.")
                    })
                    put("when_to_use", buildJsonObject {
                        put("type", "string")
                        put("description", "Optional extra routing guidance (DSH whenToUse).")
                    })
                    put("overwrite", buildJsonObject {
                        put("type", "boolean")
                        put("description", "Set true only when the user asked to replace an existing skill with the same name. Default false.")
                    })
                },
                required = listOf("name", "description", "instructions"),
            )
        },
        needsApproval = { true },
        execute = execute@{ args ->
            val params = args.jsonObject
            val rawName = params.str("name").orEmpty()
            val validName = ExtensionAuthoring.validateSkillName(rawName).getOrElse { return@execute err(it.message) }
            val markdown = ExtensionAuthoring.buildSkillMarkdown(
                name = validName,
                description = params.str("description").orEmpty(),
                instructions = params.str("instructions").orEmpty(),
                whenToUse = params.str("when_to_use"),
            ).getOrElse { return@execute err(it.message) }
            val existed = skillManager.findSkill(validName) != null
            if (existed && !params.bool("overwrite")) {
                return@execute err("skill '$validName' already exists; pass overwrite=true to replace it")
            }
            val saved = runCatching { skillManager.saveSkill(validName, markdown) }.getOrNull()
                ?: return@execute err("failed to write skill '$validName'")
            ExtensionEnablement.enableSkillForAssistant(
                settingsStore = settingsStore,
                conversationRepository = conversationRepository,
                skillName = saved.name,
                assistantId = assistantId,
                conversationId = conversationId,
            )
            ok(
                buildJsonObject {
                    put("ok", true)
                    put("kind", "skill")
                    put("name", saved.name)
                    put("path", "skills/${saved.name}/SKILL.md")
                    put("replaced", existed)
                    put("enabled", true)
                    put("note", "Installed and enabled for this conversation. The tool list is fixed for the current turn; use_skill can load it from the next turn.")
                }
            )
        },
    )

    private fun createPluginTool(): Tool = Tool(
        name = "create_plugin",
        description = """
            Create or update an Air-Ko prompt plugin: always-on system-prompt instructions applied to every reply in every conversation where plugins are enabled. Installed and enabled immediately and read on the next model request. Requires user approval. Use for persistent behaviour rules; use create_skill for on-demand skills and create_mcp_server for external tools. Do not put secrets in the prompt.
        """.trimIndent().replace("\n", " "),
        parameters = {
            InputSchema.Obj(
                properties = buildJsonObject {
                    put("name", buildJsonObject {
                        put("type", "string")
                        put("description", "Plugin display name (required, max 120 chars). Reusing the same name updates the same plugin.")
                    })
                    put("description", buildJsonObject {
                        put("type", "string")
                        put("description", "One or two sentences for the plugin list (max 1000 chars).")
                    })
                    put("prompt", buildJsonObject {
                        put("type", "string")
                        put("description", "The instructions injected into the system prompt. Be concrete and concise; max 32 KB.")
                    })
                    put("version", buildJsonObject {
                        put("type", "string")
                        put("description", "Optional version string, default 1.0.0.")
                    })
                    put("author", buildJsonObject {
                        put("type", "string")
                        put("description", "Optional author label, default 'Air-Ko AI'.")
                    })
                },
                required = listOf("name", "description", "prompt"),
            )
        },
        needsApproval = { true },
        execute = execute@{ args ->
            val params = args.jsonObject
            val manifest = ExtensionAuthoring.buildPluginManifest(
                name = params.str("name").orEmpty(),
                description = params.str("description").orEmpty(),
                prompt = params.str("prompt").orEmpty(),
                version = params.str("version").orEmpty(),
                author = params.str("author").orEmpty(),
            ).getOrElse { return@execute err(it.message) }
            val existed = pluginManager.installed.value.any { it.manifest.id == manifest.id }
            val json = JsonInstant.encodeToString(PluginManifest.serializer(), manifest)
            val result = pluginManager.installFromJson(json)
            result.fold(
                onSuccess = {
                    ok(
                        buildJsonObject {
                            put("ok", true)
                            put("kind", "plugin")
                            put("id", manifest.id)
                            put("name", manifest.name)
                            put("path", "plugins/${manifest.id}.json")
                            put("replaced", existed)
                            put("enabled", true)
                            put("note", "Installed and enabled. Plugin prompt is read when the next model request is built; it takes effect from the next turn.")
                        }
                    )
                },
                onFailure = { err("plugin install failed: ${it.message ?: it.javaClass.simpleName}") },
            )
        },
    )

    private fun createMcpServerTool(assistantId: Uuid?, conversationId: Uuid?): Tool = Tool(
        name = "create_mcp_server",
        description = """
            Add and enable a remote MCP server (Streamable HTTP or SSE) so its tools become callable as mcp__<server>__<tool> in chat. Requires user approval. Only http(s) endpoints are supported: Android cannot start local stdio commands, so do not use this for command-based MCP servers. The server connects asynchronously; tools appear from a later turn. Prefer the user's own endpoint and never invent credentials.
        """.trimIndent().replace("\n", " "),
        parameters = {
            InputSchema.Obj(
                properties = buildJsonObject {
                    put("name", buildJsonObject {
                        put("type", "string")
                        put("description", "Short display/namespace name; non-alphanumeric characters are stripped (tools are named mcp__<name>__<tool>).")
                    })
                    put("url", buildJsonObject {
                        put("type", "string")
                        put("description", "The MCP endpoint URL (http or https). Streamable HTTP is the default and recommended transport. Must be reachable from the phone.")
                    })
                    put("transport", buildJsonObject {
                        put("type", "string")
                        put("enum", kotlinx.serialization.json.buildJsonArray { add(JsonPrimitive("streamable_http")); add(JsonPrimitive("sse")) })
                        put("description", "Optional: streamable_http (default) or sse for legacy servers.")
                    })
                    put("headers", buildJsonObject {
                        put("type", "object")
                        put("description", "Optional HTTP headers as a flat string map, e.g. {\"Authorization\": \"Bearer ...\"}. Only include a credential if the user supplied it in this conversation.")
                        put("additionalProperties", buildJsonObject { put("type", "string") })
                    })
                },
                required = listOf("name", "url"),
            )
        },
        needsApproval = { true },
        execute = execute@{ args ->
            val params = args.jsonObject
            val headers = (params["headers"] as? JsonObject)
                ?.mapNotNull { (key, value) ->
                    (value as? JsonPrimitive)?.contentOrNull?.let { key to it }
                }
                .orEmpty()
            val config = ExtensionAuthoring.buildMcpServer(
                name = params.str("name").orEmpty(),
                url = params.str("url").orEmpty(),
                transport = params.str("transport") ?: "streamable_http",
                headers = headers,
            ).getOrElse { return@execute err(it.message) }

            val settings = settingsStore.settingsFlow.value
            val existingByUrl = settings.mcpServers.firstOrNull { it.serverUrl == config.serverUrl }
            val existingByName = settings.mcpServers.firstOrNull { it.commonOptions.name == config.commonOptions.name }
            val existing = existingByUrl ?: existingByName
            val finalConfig = if (existing != null) {
                config.clone(
                    id = existing.id,
                    commonOptions = config.commonOptions.copy(
                        name = existing.commonOptions.name,
                        tools = existing.commonOptions.tools,
                        oauth = existing.commonOptions.oauth,
                    ),
                )
            } else {
                config
            }
            settingsStore.update { latest ->
                if (existing != null) {
                    latest.copy(mcpServers = latest.mcpServers.map { if (it.id == existing.id) finalConfig else it })
                } else {
                    latest.copy(mcpServers = latest.mcpServers + finalConfig)
                }
            }
            ExtensionEnablement.enableMcpForAssistant(
                settingsStore = settingsStore,
                conversationRepository = conversationRepository,
                serverId = finalConfig.id,
                assistantId = assistantId,
                conversationId = conversationId,
            )
            ok(
                buildJsonObject {
                    put("ok", true)
                    put("kind", "mcp")
                    put("id", finalConfig.id.toString())
                    put("name", finalConfig.commonOptions.name)
                    put("url", finalConfig.serverUrl)
                    put("transport", when (finalConfig) {
                        is me.rerere.rikkahub.data.ai.mcp.McpServerConfig.SseTransportServer -> "sse"
                        is me.rerere.rikkahub.data.ai.mcp.McpServerConfig.StreamableHTTPServer -> "streamable_http"
                    })
                    put("replaced", existing != null)
                    put("enabled", true)
                    put("note", "Server written and enabled for this conversation. Connection and tool discovery happen asynchronously; tools appear from a later turn. If the server needs OAuth, ask the user to authorize it in the MCP settings page.")
                }
            )
        },
    )

    private fun ok(payload: JsonObject): List<UIMessagePart> = listOf(UIMessagePart.Text(payload.toString()))

    private fun err(message: String?): List<UIMessagePart> = ok(
        buildJsonObject {
            put("ok", false)
            put("error", message ?: "unknown error")
        }
    )

    private fun JsonObject.str(key: String): String? =
        (this[key] as? JsonPrimitive)?.contentOrNull

    private fun JsonObject.bool(key: String, default: Boolean = false): Boolean =
        when (val value = this[key]) {
            is JsonPrimitive -> value.contentOrNull?.toBooleanStrictOrNull() ?: default
            else -> default
        }
}
