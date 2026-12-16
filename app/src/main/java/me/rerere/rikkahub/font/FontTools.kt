package me.rerere.rikkahub.font

import android.content.Context
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.add
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import me.rerere.ai.core.InputSchema
import me.rerere.ai.core.Tool
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.data.datastore.ChatFontFamily
import me.rerere.rikkahub.data.datastore.CustomFontEntry
import me.rerere.rikkahub.data.datastore.CustomLanguageNote
import me.rerere.rikkahub.data.datastore.Settings
import me.rerere.rikkahub.data.datastore.SettingsStore

/**
 * AI-visible interface to the user's uploaded fonts and invented-language notes (item 15).
 * The description is injected into the system prompt too; this tool lets the model switch
 * the chat font (use_font) or re-read the notes mid-conversation (describe_fonts/language).
 */
class FontTools(
    private val context: Context,
    private val settingsStore: SettingsStore,
) {
    fun getTools(): List<Tool> = listOf(describeTool, useFontTool, resetFontTool)

    private val describeTool = Tool(
        name = "font_library",
        description = "Read the user's custom font library and invented-language/script notes so you can understand their writing and choose a font for replies. Use action=list for all entries, or action=describe with name to read one description in full.",
        parameters = {
            InputSchema.Obj(
                properties = buildJsonObject {
                    put("action", buildJsonObject {
                        put("type", "string")
                        put("enum", buildJsonArray { add("list"); add("describe") })
                    })
                    put("name", buildJsonObject { put("type", "string") })
                },
            )
        },
        concurrencySafe = true,
        execute = { args ->
            val s = settingsStore.settingsFlow.value
            val action = args.jsonObject["action"]?.jsonPrimitive?.contentOrNull ?: "list"
            val name = args.jsonObject["name"]?.jsonPrimitive?.contentOrNull
            val text = if (action == "describe") {
                val font = s.fontLibrary.firstOrNull { it.name.equals(name, true) || it.id == name }
                val note = s.languageNotes.firstOrNull { it.name.equals(name, true) || it.id == name }
                when {
                    font != null -> "字体 ${font.name}：${font.description.ifBlank { "（未填写描述）" }}"
                    note != null -> "语言/文字 ${note.name}：${note.description.ifBlank { "（未填写描述）" }}\n示例：${note.sample}"
                    else -> "找不到名为 $name 的字体或语言说明。"
                }
            } else {
                buildString {
                    appendLine("当前对话字体：${currentFontLabel(s)}")
                    if (s.fontLibrary.isEmpty()) appendLine("fonts: (none uploaded)") else {
                        appendLine("fonts:")
                        s.fontLibrary.forEach { f ->
                            appendLine("- ${f.name} (id=${f.id}) · ${f.description.ifBlank { "no description" }}")
                        }
                    }
                    if (s.languageNotes.isEmpty()) appendLine("languages: (none)") else {
                        appendLine("languages/scripts:")
                        s.languageNotes.forEach { n ->
                            appendLine("- ${n.name} (id=${n.id}) · ${n.description.ifBlank { "no description" }} · sample: ${n.sample}")
                        }
                    }
                }
            }
            listOf(UIMessagePart.Text(text))
        },
    )

    private val useFontTool = Tool(
        name = "font_use",
        description = "Switch the current chat to one of the user's uploaded fonts (by name or id) for subsequent assistant replies. Only use a font the user asked for or one whose description matches the desired style/script. If the font lacks normal text glyphs, explain that and switch back with font_reset.",
        parameters = {
            InputSchema.Obj(
                properties = buildJsonObject {
                    put("name", buildJsonObject { put("type", "string"); put("description", "Font name or id from font_library") })
                },
                required = listOf("name"),
            )
        },
        execute = { args ->
            val name = args.jsonObject["name"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            val s = settingsStore.settingsFlow.value
            val font = s.fontLibrary.firstOrNull { it.name.equals(name, true) || it.id == name }
            if (font == null) {
                listOf(UIMessagePart.Text("""{"ok":false,"error":"font not found: $name"}"""))
            } else if (!FontStorage.exists(context, font.relativePath)) {
                listOf(UIMessagePart.Text("""{"ok":false,"error":"font file is missing; ask the user to re-upload"}"""))
            } else {
                settingsStore.update {
                    it.copy(
                        displaySetting = it.displaySetting.copy(
                            chatFontFamily = ChatFontFamily.CUSTOM,
                            chatCustomFontPath = font.relativePath,
                            chatCustomFontName = font.name,
                        )
                    )
                }
                listOf(UIMessagePart.Text("""{"ok":true,"active_font":"${font.name}","description":"${font.description.replace("\"", "'")}"}"""))
            }
        },
    )

    private val resetFontTool = Tool(
        name = "font_reset",
        description = "Switch the current chat font back to the default system font.",
        parameters = { InputSchema.Obj(properties = buildJsonObject { }) },
        execute = {
            settingsStore.update {
                it.copy(
                    displaySetting = it.displaySetting.copy(
                        chatFontFamily = ChatFontFamily.DEFAULT,
                        chatCustomFontPath = "",
                        chatCustomFontName = "",
                    )
                )
            }
            listOf(UIMessagePart.Text("""{"ok":true,"active_font":"default"}"""))
        },
    )

    private fun currentFontLabel(s: Settings): String = when (s.displaySetting.chatFontFamily) {
        ChatFontFamily.CUSTOM -> s.displaySetting.chatCustomFontName.ifBlank { s.displaySetting.chatCustomFontPath }.ifBlank { "custom (unnamed)" }
        else -> s.displaySetting.chatFontFamily.name.lowercase()
    }
}

object FontStorage {
    const val DIR = "fonts"

    fun dir(context: Context) = java.io.File(context.filesDir, DIR).apply { mkdirs() }

    fun resolve(context: Context, relativePath: String): java.io.File? {
        if (relativePath.isBlank()) return null
        val base = runCatching { context.filesDir.canonicalFile }.getOrNull() ?: return null
        val file = runCatching { java.io.File(base, relativePath).canonicalFile }.getOrNull() ?: return null
        return file.takeIf { it.path.startsWith(base.path + java.io.File.separator) }
    }

    fun exists(context: Context, relativePath: String): Boolean = resolve(context, relativePath)?.isFile == true
}

/** Build the prompt section injected after the assistant's normal system prompt. */
fun buildFontLanguagePrompt(settings: Settings): String {
    if (settings.fontLibrary.isEmpty() && settings.languageNotes.isEmpty() && settings.displaySetting.chatFontFamily != ChatFontFamily.CUSTOM) return ""
    return buildString {
        appendLine("## 用户的自定义字体与语言（第 15 条）")
        appendLine("用户可上传 TTF 字体并附描述，或提供自创语言/文字的描述。以下内容由用户提供，请按其描述尽力理解；若无法确定含义，直接询问用户，不要编造。")
        val active = settings.displaySetting.chatFontFamily == ChatFontFamily.CUSTOM
        appendLine("当前对话字体：${if (active) settings.displaySetting.chatCustomFontName.ifBlank { settings.displaySetting.chatCustomFontPath } else "默认字体"}")
        if (settings.fontLibrary.isNotEmpty()) {
            appendLine("字体库（可用 font_use 按名称切换，font_reset 回到默认）：")
            settings.fontLibrary.forEach { f ->
                appendLine("- ${f.name}（id=${f.id}）：${f.description.ifBlank { "（用户未填写描述，只有字体样式可用）" }}")
            }
        }
        if (settings.languageNotes.isNotEmpty()) {
            appendLine("自创语言/文字说明：")
            settings.languageNotes.forEach { n ->
                appendLine("- ${n.name}：${n.description.ifBlank { "（无描述）" }}${if (n.sample.isNotBlank()) "。示例：${n.sample}" else ""}")
            }
        }
        appendLine("当用户用这些自创文字/语言交流时，先参考描述与示例解释；需要时用 font_library 工具重读。回复时如用户希望看到自创文字，可尝试按描述书写，同时给出普通语言对照。")
    }
}
