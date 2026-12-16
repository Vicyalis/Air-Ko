package me.rerere.rikkahub.data.plugin

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.security.MessageDigest

/**
 * DSH (DeepSeek Harness) compatibility: an experimental, deliberately small bridge.
 *
 * What is implemented here:
 *  - T0: import a DSH-style SKILL.md / prompt-pack JSON and convert it to Air-Ko's prompt
 *    plugin format (which is also what Air-Ko plugins are: prompt-only JSON, no code).
 *  - T1: MCP servers remain the supported route for declarative tools; this importer does not
 *    execute any Host/Cordis JavaScript.
 *
 * What is NOT implemented: loading arbitrary Cordis Host plugins (needs Node/DSH sidecar in
 * the Ubuntu workspace and an MCP/stdin bridge), or DSH client UI slots. The compatibility
 * page explains this instead of pretending that renamed JSON is a full DSH runtime.
 */
object DshCompat {
    data class SkillPack(
        val name: String,
        val description: String,
        val prompt: String,
        val source: String,
    )

    fun parseSkillMarkdown(text: String, fileName: String = "SKILL.md"): Result<SkillPack> = runCatching {
        val normalized = text.removePrefix("\uFEFF").replace("\r\n", "\n")
        var name = fileName.substringBeforeLast('.').ifBlank { "DSH Skill" }
        var description = ""
        var body = normalized
        if (normalized.startsWith("---")) {
            val end = normalized.indexOf("\n---", 3)
            if (end > 0) {
                val front = normalized.substring(3, end).trim()
                body = normalized.substring(end + 4).trim()
                front.lineSequence().forEach { line ->
                    val idx = line.indexOf(':')
                    if (idx <= 0) return@forEach
                    val k = line.substring(0, idx).trim().lowercase()
                    val v = line.substring(idx + 1).trim().trim('"', '\'')
                    when (k) {
                        "name" -> if (v.isNotBlank()) name = v
                        "description" -> description = v
                    }
                }
            }
        }
        if (body.isBlank()) error("empty SKILL.md body")
        SkillPack(name = name.trim(), description = description.trim().ifBlank { "Imported from DSH SKILL.md" }, prompt = body.trim(), source = fileName)
    }

    fun parsePromptPackJson(text: String, fileName: String = "plugin.json"): Result<SkillPack> = runCatching {
        val obj = Json.parseToJsonElement(text.removePrefix("\uFEFF")).jsonObject
        val name = (obj.string("name") ?: obj.string("title") ?: obj.string("id") ?: fileName.substringBeforeLast('.')).trim().ifBlank { "DSH Plugin" }
        val description = obj.string("description") ?: obj.string("summary") ?: ""
        val prompt = obj.string("prompt")
            ?: obj.string("instructions")
            ?: obj.string("systemPrompt")
            ?: obj.string("system_prompt")
            ?: obj.string("content")
            ?: extractFromManifest(obj)
            ?: error("no prompt/instructions field found; a DSH Host plugin cannot be imported as prompt-only code")
        if (prompt.isBlank()) error("empty prompt")
        SkillPack(name = name, description = description, prompt = prompt.trim(), source = fileName)
    }.mapCatching { pack ->
        // If the prompt pack includes a list of strings (some DSH manifests do), concatenate.
        pack
    }

    /** Some skill-pack JSONs carry { "skills": [{ name, prompt }] }; flatten conservatively. */
    private fun extractFromManifest(obj: JsonObject): String? {
        val skills = obj["skills"] ?: obj["prompts"] ?: return null
        val arr = runCatching { skills.jsonArray }.getOrNull() ?: return null
        val text = arr.joinToString("\n\n") { el ->
            val o = runCatching { el.jsonObject }.getOrNull() ?: return@joinToString ""
            listOfNotNull(o.string("name")?.let { "## $it" }, o.string("prompt") ?: o.string("instructions") ?: o.string("content")).joinToString("\n")
        }.trim()
        return text.ifBlank { null }
    }

    private fun JsonObject.string(key: String): String? =
        runCatching { this[key]?.let { if (it is JsonPrimitive) it.contentOrNull else null } }.getOrNull()
            ?: runCatching { this[key]?.jsonPrimitive?.contentOrNull }.getOrNull()

    /** Convert a parsed pack into an Air-Ko prompt-plugin manifest JSON (prompt-only). */
    fun toAirKoPluginJson(pack: SkillPack, idOverride: String? = null): String {
        val id = idOverride?.takeIf { Regex("^[A-Za-z0-9_-]{1,64}$").matches(it) } ?: stableId(pack)
        val prompt = buildString {
            appendLine("## ${pack.name}（来自 DSH 兼容导入：${pack.source}）")
            if (pack.description.isNotBlank()) appendLine(pack.description)
            appendLine()
            append(pack.prompt)
        }
        return buildJsonObject {
            put("id", id)
            put("name", pack.name.take(120))
            put("version", "1.0.0-dsh")
            put("description", pack.description.take(1000))
            put("author", "DSH import")
            put("prompt", prompt)
        }.toString()
    }

    fun stableId(pack: SkillPack): String {
        val slug = pack.name.lowercase().replace(Regex("[^a-z0-9_-]+"), "-").trim('-').take(32).ifBlank { "skill" }
        val hash = MessageDigest.getInstance("SHA-256").digest(pack.source.toByteArray()).take(3).joinToString("") { "%02x".format(it) }
        return "dsh-$slug-$hash".take(64)
    }

    fun guessKind(fileName: String, text: String): String {
        val lower = fileName.lowercase()
        if (lower.endsWith(".md") || lower.endsWith(".markdown")) return "markdown"
        val trimmed = text.trimStart().removePrefix("\uFEFF")
        if (trimmed.startsWith("---")) return "markdown"
        return "json"
    }
}
