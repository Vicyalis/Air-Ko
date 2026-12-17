package me.rerere.rikkahub.data.plugin

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import me.rerere.rikkahub.data.recommend.extractDshBundles
import me.rerere.rikkahub.data.skills.SkillFrontmatterParser
import org.yaml.snakeyaml.LoaderOptions
import org.yaml.snakeyaml.Yaml
import org.yaml.snakeyaml.constructor.SafeConstructor

/**
 * DSH 插件包（npm tarball / GitHub zip / 本地目录）的可声明部分。
 *
 * 解析是纯 JVM 逻辑（不依赖 Android），便于单测；安装动作在 [DshBundleInstaller]。
 *
 * 对照真实 DSH 0.3.0-rc.2 格式：
 * - `package.json`：`dsh.bundle.patch` 指向 `cordis.patch.yml`；`dsh.client` 表示 Client 插件；
 *   `engines.dsh` 声明兼容版本；`exports`/`files`/`icon`。
 * - `cordis.patch.yml`：`- insert: [{ id, name, config }]`；MCP 配置由
 *   `name: '@deepseek-ai/dsh-mcp-client'` 的 `config: { serverName, transport, url, headers | command, args, env, cwd }` 声明。
 * - `locale/<lang>.json`：`meta.title` / `meta.description` / `meta.detail`（详情文档）。
 * - `SKILL.md`、`commands/<name>.md`、`prompts/<name>.md`、`INSTRUCTIONS.md` / `FOR-AI.md`。
 *
 * **不解析/不执行的**：Host `index.js`（Cordis ESM）、Client `client.js`（React slots）、
 * 任何 `ctx.tools.register` / `ctx.commands.register` 运行时逻辑。它们只作为
 * [DshBundle.hasHostCode] / [DshBundle.hasClientCode] 的兼容性标记与提示。
 */
data class DshSkillSpec(
    val name: String,
    val description: String,
    val whenToUse: String? = null,
    val body: String = "",
    /** 技能目录内的全部文件（含 SKILL.md），键为相对技能目录的路径。 */
    val files: Map<String, ByteArray> = emptyMap(),
    val sourcePath: String = "SKILL.md",
    val nameIsDshCompliant: Boolean = true,
)

data class DshTextSection(
    val name: String,
    val description: String,
    val body: String,
    val sourcePath: String,
)

enum class DshMcpTransport(val wire: String, val displayName: String) {
    STREAMABLE_HTTP("streamable-http", "Streamable HTTP"),
    SSE("sse", "SSE（旧版）"),
    STDIO("stdio", "stdio（本机进程）"),
    UNKNOWN("unknown", "未知传输"),
    ;

    /** Air-Ko 的 MCP 客户端支持 Streamable HTTP 与 SSE；DSH 的 stdio 需要 Node/本机进程。 */
    val supportedOnAndroid: Boolean get() = this == STREAMABLE_HTTP || this == SSE

    companion object {
        fun parse(raw: String?): DshMcpTransport = when (raw?.trim()?.lowercase()) {
            "streamable-http", "streamable_http", "streamablehttp", "http" -> STREAMABLE_HTTP
            "sse" -> SSE
            "stdio" -> STDIO
            else -> UNKNOWN
        }
    }
}

data class DshMcpSpec(
    val serverName: String,
    val transport: DshMcpTransport,
    val url: String = "",
    val headers: List<Pair<String, String>> = emptyList(),
    val command: String = "",
    val args: List<String> = emptyList(),
    val env: List<Pair<String, String>> = emptyList(),
    val cwd: String = "",
    val rowId: String = "",
    val sourcePath: String = "",
) {
    val supportedOnAndroid: Boolean
        get() = transport.supportedOnAndroid && (url.startsWith("http://") || url.startsWith("https://"))
}

data class DshBundle(
    val packageName: String,
    val title: String,
    val version: String,
    val description: String,
    val author: String,
    val homepage: String,
    val license: String,
    val enginesDsh: String,
    val iconPath: String,
    val hasHostCode: Boolean,
    val hasClientCode: Boolean,
    val skills: List<DshSkillSpec>,
    val prompt: String?,
    val promptFile: String?,
    val commands: List<DshTextSection>,
    val mcpServers: List<DshMcpSpec>,
    val hostRows: List<String>,
    val warnings: List<String>,
    val fileCount: Int,
    val rawPackageJson: String?,
    val patchPath: String?,
) {
    val displayName: String get() = title.ifBlank { packageName.substringAfterLast('/').ifBlank { packageName } }

    /** prompt 文件 + commands/prompts Markdown 拼成的提示词正文；没有则为 null。 */
    val composedPrompt: String?
        get() {
            val parts = buildList {
                prompt?.trim()?.takeIf { it.isNotEmpty() }?.let { add(it) }
                commands.forEach { command ->
                    add(
                        buildString {
                            append("### Command: ")
                            append(command.name)
                            appendLine()
                            if (command.description.isNotBlank()) {
                                appendLine(command.description)
                                appendLine()
                            }
                            append(command.body.trim())
                        }
                    )
                }
            }
            return parts.joinToString("\n\n").trim().ifBlank { null }
        }

    val installableSkills: List<DshSkillSpec> get() = skills
    val installableMcp: List<DshMcpSpec> get() = mcpServers.filter { it.supportedOnAndroid }
    val unsupportedMcp: List<DshMcpSpec> get() = mcpServers.filterNot { it.supportedOnAndroid }

    val hasInstallableContent: Boolean
        get() = skills.isNotEmpty() || composedPrompt != null || installableMcp.isNotEmpty()

    /** 记录“为什么 JS 部分跑不了”的明细，用于安装报告/详情页。 */
    val unsupportedReasons: List<String>
        get() = buildList {
            if (hasHostCode) {
                add("Cordis/Node Host 代码（index.js 等 ESM 插件）无法在 Android 上执行")
            }
            if (hasClientCode) {
                add("DSH Client UI（React/Cordis slot）无法在原生 Compose 界面中加载")
            }
            unsupportedMcp.forEach { mcp ->
                add(
                    "MCP server「${mcp.serverName}」使用 ${mcp.transport.displayName}：" +
                        if (mcp.transport == DshMcpTransport.STDIO) {
                            "需要在本机启动 Node/可执行进程，Android 客户端不支持 stdio MCP"
                        } else {
                            "缺少合法的 http(s) endpoint，未导入"
                        }
                )
            }
        }
}

/** 安装计划：从 [DshBundle] 推导出的、真正会写入 Air-Ko 的内容。纯函数，可单测。 */
data class DshInstallPlan(
    val source: String,
    val pluginId: String,
    val title: String,
    val version: String,
    val description: String,
    val author: String,
    val homepage: String,
    val license: String,
    val prompt: String?,
    val skills: List<DshSkillSpec>,
    val mcpServers: List<DshMcpSpec>,
    val skippedMcp: List<DshMcpSpec>,
    val warnings: List<String>,
    val unsupported: List<String>,
) {
    val canInstallAnything: Boolean get() = prompt != null || skills.isNotEmpty() || mcpServers.isNotEmpty()
}

object DshBundleParser {
    private val PREPROCESS_JS_TAG = Regex("""(^|[\s\[{,])!!js\s+""")
    private val NULLIFY_JS_VALUE = Regex("""(?m)^(\s*[\w-]+:\s*)!!js.*$""")

    private val PROMPT_FILE_NAMES = listOf(
        "INSTRUCTIONS.md",
        "FOR-AI.md",
        "AGENTS.md",
        "PROMPT.md",
        "prompt.md",
        "instructions.md",
    )

    private val JS_ENTRIES = listOf(
        "index.js",
        "index.mjs",
        "index.cjs",
        "lib/index.js",
        "lib/index.mjs",
        "dist/index.js",
        "src/index.ts",
    )

    /** 解析解包后的「路径 → 字节」。不会抛异常，所有不支持/损坏都落到 warnings。 */
    fun parse(files: Map<String, ByteArray>): DshBundle {
        val warnings = mutableListOf<String>()
        val root = detectRoot(files)
        val packagePath = findPackageJson(files)
        val rawPackageJson = packagePath?.let { files[it]?.toString(Charsets.UTF_8) }
        val packageJson = rawPackageJson?.let { parseJsonObject(it, warnings) }
        val dsh = packageJson?.get("dsh") as? JsonObject
        val bundleField = dsh?.get("bundle") as? JsonObject
        val declaredPatch = (bundleField?.get("patch") as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
        val patchPath = when {
            declaredPatch.isNotEmpty() -> joinPath(root, declaredPatch.removePrefix("./"))
            fileExists(files, joinPath(root, "cordis.patch.yml")) -> joinPath(root, "cordis.patch.yml")
            fileExists(files, joinPath(root, "cordis.patch.yaml")) -> joinPath(root, "cordis.patch.yaml")
            else -> null
        }

        // ---- skills (reuse the battle-tested DSH archive extractor) ----
        val extracted = extractDshBundles(files)
        // The extractor's "nothing here" note is replaced by our own, more precise one below
        // (a bundle may legitimately contain only MCP rows or commands).
        warnings += extracted.notes.filterNot { it.startsWith("包内没有 SKILL.md，也没有") }
        val skills = extracted.skills.mapNotNull { bundle ->
            val skillMd = bundle.files["SKILL.md"]?.toString(Charsets.UTF_8) ?: return@mapNotNull null
            val frontmatter = SkillFrontmatterParser.parse(skillMd)
            val whenToUse = frontmatter["whenToUse"]?.trim()?.takeIf { it.isNotBlank() }
            val body = SkillFrontmatterParser.extractBody(skillMd).trim()
            val compliant = DshCompat.isDshSkillName(bundle.name)
            if (!compliant) {
                warnings += "技能名「${bundle.name}」不符合 DSH 的 kebab-case 约束；Air-Ko 仍按原名导入"
            }
            DshSkillSpec(
                name = bundle.name,
                description = bundle.description,
                whenToUse = whenToUse,
                body = body,
                files = bundle.files,
                sourcePath = "skills/${bundle.name}/SKILL.md",
                nameIsDshCompliant = compliant,
            )
        }

        // ---- explicit instruction file (even when skills exist) ----
        val promptEntry = findPromptFile(files, root)
        val prompt = promptEntry?.second?.takeIf { it.isNotBlank() }
        val promptFile = promptEntry?.first

        // ---- commands/<name>.md & prompts/<name>.md → prompt sections ----
        val skillMdPaths = files.keys.filter { it.substringAfterLast('/').equals("SKILL.md", ignoreCase = true) }.toSet()
        val commands = files.entries
            .filter { (path, _) ->
                path !in skillMdPaths &&
                    path.substringAfterLast('/').lowercase().let { it.endsWith(".md") } &&
                    path.split('/').any { it.lowercase() in setOf("commands", "command", "prompts", "prompt") }
            }
            .mapNotNull { (path, bytes) ->
                val text = bytes.toString(Charsets.UTF_8).trim()
                if (text.isEmpty()) return@mapNotNull null
                val fm = SkillFrontmatterParser.parse(text)
                val fallback = path.substringAfterLast('/').substringBeforeLast('.')
                DshTextSection(
                    name = fm["name"]?.trim()?.takeIf { it.isNotBlank() } ?: fallback,
                    description = fm["description"]?.trim().orEmpty(),
                    body = SkillFrontmatterParser.extractBody(text).trim(),
                    sourcePath = path,
                )
            }
            .filter { it.body.isNotBlank() }
            .sortedBy { it.sourcePath }
        if (commands.isNotEmpty()) {
            warnings += "commands/prompts Markdown 已作为提示词片段导入；DSH 的 /斜杠命令由 JS 插件注册，Air-Ko 不会生成 /命令"
        }

        // ---- cordis.patch.yml → MCP rows + host rows ----
        val mcpServers = mutableListOf<DshMcpSpec>()
        val hostRows = mutableListOf<String>()
        val patchText = patchPath?.let { files[it]?.toString(Charsets.UTF_8) }
        if (patchText != null) {
            val rows = parsePatchRows(patchText, warnings)
            rows.forEach { row ->
                val name = row["name"] as? String ?: return@forEach
                if (name == DSH_MCP_CLIENT) {
                    mcpServers += parseMcpRow(row, patchPath.orEmpty(), warnings)
                } else {
                    hostRows += name
                }
            }
        } else if (declaredPatch.isNotEmpty()) {
            warnings += "package.json 声明了 dsh.bundle.patch=$declaredPatch，但包内没有这个文件"
        }

        // ---- package metadata / locale ----
        val localeMeta = readLocaleMeta(files, root)
        val title = localeMeta.first?.takeIf { it.isNotBlank() }
            ?: packageJson.str("title")
            ?: packageJson.str("displayName")
            ?: ""
        val description = localeMeta.second?.takeIf { it.isNotBlank() }
            ?: packageJson.str("description")
            ?: ""
        val packageName = packageJson.str("name").orEmpty().ifBlank { root.ifBlank { "dsh-bundle" } }
        val version = packageJson.str("version").orEmpty()
        val author = when (val a = packageJson?.get("author")) {
            is JsonPrimitive -> a.contentOrNull.orEmpty().trim()
            is JsonObject -> a.str("name").orEmpty()
            else -> ""
        }
        val license = when (val l = packageJson?.get("license")) {
            is JsonPrimitive -> l.contentOrNull.orEmpty().trim()
            is JsonObject -> l.str("type").orEmpty()
            else -> ""
        }
        val homepage = packageJson.str("homepage").orEmpty()
        val enginesDsh = ((packageJson?.get("engines") as? JsonObject)?.str("dsh")).orEmpty()
        val iconPath = packageJson.str("icon").orEmpty()

        val hasJsEntry = JS_ENTRIES.any { fileExists(files, joinPath(root, it)) } || declarationHasJsEntry(packageJson, root)
        val hasHostCode = hasJsEntry || hostRows.isNotEmpty()
        val hasClientCode = dsh?.containsKey("client") == true ||
            files.keys.any { it.endsWith("client.js") || it.endsWith("client.mjs") }

        if (hasHostCode) {
            warnings += "包内含 Cordis/Node Host 代码（${(hostRows.take(3) + listOfNotNull(if (hasJsEntry) "JS 入口" else null)).joinToString("、")}）；Android 端不会执行"
        }
        if (hasClientCode) {
            warnings += "包内含 DSH Client UI 插件（dsh.client / client.js）；Air-Ko 原生界面不会加载"
        }
        if (extracted.skills.isEmpty() && prompt == null && commands.isEmpty() && mcpServers.isEmpty()) {
            warnings += "包内没有可转换的 SKILL.md / 指令文件 / MCP 声明；它通常是纯 Cordis Host 或 Client UI 插件"
        }

        return DshBundle(
            packageName = packageName,
            title = title,
            version = version,
            description = description,
            author = author,
            homepage = homepage,
            license = license,
            enginesDsh = enginesDsh,
            iconPath = iconPath,
            hasHostCode = hasHostCode,
            hasClientCode = hasClientCode,
            skills = skills,
            prompt = prompt,
            promptFile = promptFile,
            commands = commands,
            mcpServers = mcpServers,
            hostRows = hostRows.distinct(),
            warnings = warnings.distinct(),
            fileCount = files.size,
            rawPackageJson = rawPackageJson,
            patchPath = patchPath,
        )
    }

    /** 生成可测试的安装计划。`source` 用于稳定 id 与来源标注（如文件名/URL）。 */
    fun plan(bundle: DshBundle, source: String): DshInstallPlan {
        val prompt = bundle.composedPrompt
        val supportedMcp = bundle.mcpServers.filter { it.supportedOnAndroid }
        val skippedMcp = bundle.mcpServers.filterNot { it.supportedOnAndroid }
        val warnings = bundle.warnings.toMutableList()
        skippedMcp.forEach { mcp ->
            warnings += if (mcp.transport == DshMcpTransport.STDIO) {
                "跳过 MCP server「${mcp.serverName}」：stdio 需要本机 Node/可执行进程，Android 不支持"
            } else {
                "跳过 MCP server「${mcp.serverName}」：${mcp.transport.displayName} 或 endpoint 无效（需要 http/https）"
            }
        }
        val unsupported = bundle.unsupportedReasons
        return DshInstallPlan(
            source = source,
            pluginId = DshCompat.stableBundleId(bundle.packageName, bundle.version, source),
            title = bundle.displayName.take(120).ifBlank { "DSH Bundle" },
            version = bundle.version.trim().take(32).ifBlank { "1.0.0" },
            description = bundle.description.trim().take(1000),
            author = bundle.author.trim().take(120).ifBlank { "DSH import" },
            homepage = bundle.homepage.trim().takeIf { it.startsWith("http://") || it.startsWith("https://") }.orEmpty(),
            license = bundle.license.trim().take(80),
            prompt = prompt?.takeIf { it.isNotBlank() },
            skills = bundle.skills,
            mcpServers = supportedMcp,
            skippedMcp = skippedMcp,
            warnings = warnings.distinct(),
            unsupported = unsupported,
        )
    }

    // -------------------------------------------------------------------------------------
    // internals
    // -------------------------------------------------------------------------------------

    const val DSH_MCP_CLIENT = "@deepseek-ai/dsh-mcp-client"

    private fun JsonObject?.str(key: String): String? =
        ((this?.get(key)) as? JsonPrimitive)?.contentOrNull?.trim()

    private fun parseJsonObject(text: String, warnings: MutableList<String>): JsonObject? {
        return runCatching { Json.parseToJsonElement(text.removePrefix("\uFEFF")).jsonObject }
            .getOrElse {
                warnings += "package.json 不是合法的 JSON 对象"
                null
            }
    }

    private fun detectRoot(files: Map<String, ByteArray>): String {
        val pkg = files.keys
            .filter { it == "package.json" || it.endsWith("/package.json") }
            .minByOrNull { it.count { ch -> ch == '/' } }
        if (pkg != null) return pkg.substringBeforeLast('/', "")
        val first = files.keys.firstOrNull()?.substringBefore('/', missingDelimiterValue = "") ?: return ""
        if (first.isBlank()) return ""
        return if (files.keys.all { it.startsWith("$first/") }) first else ""
    }

    private fun findPackageJson(files: Map<String, ByteArray>): String? =
        files.keys.filter { it == "package.json" || it.endsWith("/package.json") }
            .minByOrNull { it.count { ch -> ch == '/' } }

    private fun joinPath(root: String, path: String): String = when {
        root.isBlank() -> path
        path.isBlank() -> root
        else -> "$root/$path"
    }

    private fun fileExists(files: Map<String, ByteArray>, path: String): Boolean =
        files.containsKey(path) || files.keys.any { it.equals(path, ignoreCase = true) }

    private fun findPromptFile(files: Map<String, ByteArray>, root: String): Pair<String, String>? {
        PROMPT_FILE_NAMES.forEach { name ->
            val path = joinPath(root, name)
            val found = files.entries.firstOrNull { it.key.equals(path, ignoreCase = true) }
            if (found != null) {
                val text = found.value.toString(Charsets.UTF_8).trim()
                if (text.isNotEmpty()) return found.key to text
            }
        }
        return files.entries
            .filter { (path, _) ->
                val base = path.substringAfterLast('/')
                PROMPT_FILE_NAMES.any { it.equals(base, ignoreCase = true) } && !path.contains("/node_modules/")
            }
            .map { (path, bytes) -> path to bytes.toString(Charsets.UTF_8).trim() }
            .firstOrNull { (_, text) -> text.isNotEmpty() }
    }

    private fun readLocaleMeta(files: Map<String, ByteArray>, root: String): Pair<String?, String?> {
        val candidates = listOf("en", "zh", "en-US", "zh-CN").map { joinPath(root, "locale/$it.json") } +
            files.keys.filter { it.endsWith("/locale/en.json") || it == "locale/en.json" }
        for (path in candidates) {
            val text = files[path]?.toString(Charsets.UTF_8) ?: continue
            val obj = runCatching { Json.parseToJsonElement(text).jsonObject }.getOrNull() ?: continue
            val meta = obj["meta"] as? JsonObject ?: continue
            val title = (meta["title"] as? JsonPrimitive)?.contentOrNull
            val description = (meta["description"] as? JsonPrimitive)?.contentOrNull
            if (!title.isNullOrBlank() || !description.isNullOrBlank()) return title to description
        }
        return null to null
    }

    private fun declarationHasJsEntry(packageJson: JsonObject?, root: String): Boolean {
        if (packageJson == null) return false
        val main = packageJson.str("main")
        if (!main.isNullOrBlank()) return true
        val exports = packageJson["exports"] as? JsonObject ?: return false
        fun hasRuntime(value: Any?): Boolean = when (value) {
            is JsonPrimitive -> value.isString && value.contentOrNull?.endsWith(".js") == true
            is JsonObject -> value.values.any { hasRuntime(it) }
            else -> false
        }
        return hasRuntime(exports)
    }

    /**
     * 解析 cordis.patch.yml。用 SnakeYAML SafeConstructor；`!!js` 表达式无法在 JVM 求值，
     * 先把标签替换成普通标量（若仍失败则把含 !!js 的值置空），仅读取静态配置。
     */
    internal fun parsePatchRows(text: String, warnings: MutableList<String>): List<Map<String, Any?>> {
        val options = LoaderOptions().apply {
            isAllowDuplicateKeys = true
            maxAliasesForCollections = 20
            nestingDepthLimit = 40
            codePointLimit = 2_000_000
        }
        val yaml = Yaml(SafeConstructor(options))
        fun load(source: String): Any? = runCatching { yaml.load<Any?>(source) }.getOrNull()
        val cleaned = text.replace(PREPROCESS_JS_TAG, "$1")
        var root = load(cleaned)
        if (root == null) {
            val nullified = cleaned.replace(NULLIFY_JS_VALUE, "$1null")
            root = load(nullified)
        }
        if (root == null) {
            warnings += "cordis.patch.yml 解析失败（可能使用了动态 YAML 表达式），已跳过其中的 MCP/行声明"
            return emptyList()
        }
        val rows = mutableListOf<Map<String, Any?>>()
        fun visit(node: Any?) {
            when (node) {
                is Map<*, *> -> {
                    val map = LinkedHashMap<String, Any?>()
                    node.forEach { (k, v) -> if (k != null) map[k.toString()] = v }
                    val name = map["name"] as? String
                    val looksLikeRow = name != null &&
                        (map.containsKey("config") || map.containsKey("id") || map.containsKey("disabled"))
                    if (looksLikeRow) rows += map
                    // still recurse into insert/override containers, but not into config
                    node.forEach { (k, v) ->
                        if (k?.toString() != "config") visit(v)
                    }
                }

                is List<*> -> node.forEach { visit(it) }
            }
        }
        visit(root)
        return rows
    }

    private fun parseMcpRow(row: Map<String, Any?>, patchPath: String, warnings: MutableList<String>): DshMcpSpec {
        val config = (row["config"] as? Map<*, *>)?.entries?.associate { it.key.toString() to it.value } ?: emptyMap()
        fun text(key: String): String = when (val v = config[key] ?: row[key]) {
            is String -> v
            is Number, is Boolean -> v.toString()
            else -> ""
        }
        val url = text("url").trim()
        val command = text("command").trim()
        val rawTransport = text("transport").trim().ifBlank {
            when {
                url.isNotEmpty() -> "streamable-http"
                command.isNotEmpty() -> "stdio"
                else -> ""
            }
        }
        val transport = DshMcpTransport.parse(rawTransport)
        val headers = toStringMap(config["headers"])
        val env = toStringMap(config["env"])
        val args = (config["args"] as? List<*>)?.mapNotNull { it?.toString() } ?: emptyList()
        val serverName = text("serverName").ifBlank { row["id"]?.toString().orEmpty() }.ifBlank { "mcp" }
        if (config.isEmpty()) {
            warnings += "MCP 行 ${row["id"]} 没有 config；无法导入"
        }
        return DshMcpSpec(
            serverName = serverName,
            transport = transport,
            url = url,
            headers = headers,
            command = command,
            args = args,
            env = env,
            cwd = text("cwd").trim(),
            rowId = row["id"]?.toString().orEmpty(),
            sourcePath = patchPath,
        )
    }

    private fun toStringMap(value: Any?): List<Pair<String, String>> = when (value) {
        is Map<*, *> -> value.entries.mapNotNull { (k, v) ->
            if (k == null || v == null) null else k.toString() to v.toString()
        }

        else -> emptyList()
    }
}
