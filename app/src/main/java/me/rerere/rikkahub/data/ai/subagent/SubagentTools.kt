package me.rerere.rikkahub.data.ai.subagent

import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import me.rerere.ai.core.InputSchema
import me.rerere.ai.core.Tool
import me.rerere.ai.ui.UIMessagePart

/**
 * Placeholder tool definitions for child agents. GenerationLoop rebinds these execute bodies
 * with the current settings/model/toolset so a child can be reconstructed with the same
 * assistant and workspace without the tools holding a reference to ChatToolFactory.
 */
object SubagentTools {
    const val SPAWN = "subagent_spawn"
    const val RESULT = "subagent_result"
    const val CANCEL = "subagent_cancel"
    const val LIST = "subagent_list"
    val NAMES = setOf(SPAWN, RESULT, CANCEL, LIST)

    fun getTools(): List<Tool> = listOf(spawn(), result(), cancel(), list())

    private fun unavailable(name: String): suspend (kotlinx.serialization.json.JsonElement) -> List<UIMessagePart> = {
        listOf(UIMessagePart.Text("""{"error":"$name is not bound in this generation context"}"""))
    }

    private fun spawn(): Tool = Tool(
        name = SPAWN,
        description = """
            Delegate an independent, self-contained task to a child agent with the same model and
            workspace. Use it for parallel research, reviewing several files, or a long side task
            that can be described without the whole conversation (include the context the child needs).
            The child has the same tools but CANNOT perform actions that require user approval
            (it gets a denial and should report back instead). It cannot ask the user questions.
            Set background=true to keep working while the child runs, then call subagent_result
            (wait=true) before finishing your turn. Child depth defaults to 1; depth and concurrent
            child limits are configurable in Settings -> Agent harness.
        """.trimIndent().replace("\n", " "),
        parameters = {
            InputSchema.Obj(
                properties = buildJsonObject {
                    put("task", buildJsonObject {
                        put("type", "string")
                        put("description", "The complete task and all context the child needs (it does not see this conversation)")
                    })
                    put("title", buildJsonObject {
                        put("type", "string")
                        put("description", "Short 4-8 word label shown in the Agent activity indicator")
                    })
                    put("background", buildJsonObject {
                        put("type", "boolean")
                        put("description", "Run detached and retrieve with subagent_result (default false = wait now)")
                    })
                },
                required = listOf("task"),
            )
        },
        needsApproval = { false },
        execute = unavailable(SPAWN),
    )

    private fun result(): Tool = Tool(
        name = RESULT,
        description = "Fetch the result of a background subagent by id. wait=true (default) waits until it finishes; wait=false returns immediately with its current status. Use this before ending the turn if you started any background subagents.",
        parameters = {
            InputSchema.Obj(
                properties = buildJsonObject {
                    put("id", buildJsonObject { put("type", "string") })
                    put("wait", buildJsonObject { put("type", "boolean") })
                    put("timeout_ms", buildJsonObject { put("type", "integer") })
                },
                required = listOf("id"),
            )
        },
        concurrencySafe = true,
        execute = unavailable(RESULT),
    )

    private fun cancel(): Tool = Tool(
        name = CANCEL,
        description = "Cancel a running background subagent by id. Use when its task is no longer needed.",
        parameters = {
            InputSchema.Obj(
                properties = buildJsonObject { put("id", buildJsonObject { put("type", "string") }) },
                required = listOf("id"),
            )
        },
        execute = unavailable(CANCEL),
    )

    private fun list(): Tool = Tool(
        name = LIST,
        description = "List subagents started in this process with status, background flag and title.",
        parameters = { InputSchema.Obj(properties = buildJsonObject { }) },
        concurrencySafe = true,
        execute = unavailable(LIST),
    )
}
