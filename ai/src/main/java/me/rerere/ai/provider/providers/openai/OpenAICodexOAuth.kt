package me.rerere.ai.provider.providers.openai

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import okhttp3.Headers
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64

/**
 * OpenAI ChatGPT / Codex 账号登录（OAuth 2.0 Authorization Code + PKCE）的协议与纯函数部分。
 *
 * 协议依据（2026-12 查阅，openai/codex main，版本目录 rust-v0.178.0）：
 * - OAuth 客户端：[codex-rs/login/src/auth/manager.rs] 的 CLIENT_ID / REFRESH_TOKEN_URL；
 * - 授权 URL：`codex-rs/login/src/server.rs` 的 build_authorize_url；
 * - PKCE：`codex-rs/login/src/oauth/pkce.rs`（64 字节随机数，S256）；
 * - token endpoint：授权码用 application/x-www-form-urlencoded，refresh 用 JSON；
 * - token claims：`codex-rs/login/src/token_data.rs`（https://api.openai.com/auth）。
 *
 * 这些都是公开的第三方客户端协议常量，不包含任何账号凭据。真实账号是否可用、是否会触发
 * 风控，取决于 OpenAI 服务端；本仓库未用真实 ChatGPT 账号做端到端验证。
 */
object OpenAICodexOAuth {
    /** Codex CLI 的公开 OAuth client id（public client，无 client secret）。 */
    const val CLIENT_ID = "app_EMoamEEZ73f0CkXaXp7hrann"

    const val ISSUER = "https://auth.openai.com"
    const val AUTHORIZE_ENDPOINT = "$ISSUER/oauth/authorize"
    const val TOKEN_ENDPOINT = "$ISSUER/oauth/token"
    const val REVOKE_ENDPOINT = "$ISSUER/oauth/revoke"

    /**
     * 与 Codex CLI 2026-12 main 一致的 scope。旧版本只请求 `openid profile email offline_access`，
     * 服务端可能接受两种；这里跟随官方客户端。
     */
    const val SCOPE = "openid profile email offline_access api.connectors.read api.connectors.invoke"

    /** 官方 CLI 的 originator；服务端按 originator 识别第一方 Codex 客户端。 */
    const val ORIGINATOR = "codex_cli_rs"

    /** Codex CLI 版本，用于 User-Agent 与 version 头（后端据此放行新模型）。 */
    const val CODEX_CLIENT_VERSION = "0.178.0"

    /** ChatGPT 订阅账号可用的 Responses 后端（不是 api.openai.com）。 */
    const val CODEX_BASE_URL = "https://chatgpt.com/backend-api/codex"
    const val CODEX_RESPONSES_URL = "$CODEX_BASE_URL/responses"

    /** Codex CLI Hydra client 注册的回调地址：localhost:1455，占用时回退到 1457。 */
    const val CALLBACK_PATH = "/auth/callback"
    const val CALLBACK_PORT = 1455
    const val CALLBACK_FALLBACK_PORT = 1457

    /** access token 到期前提前 5 分钟刷新。 */
    const val REFRESH_SKEW_SECONDS = 300L

    /** 刷新令牌时上报给 Codex 认证服务的 refresh_reason 取值。 */
    enum class RefreshReason(val wireValue: String) {
        PROACTIVE_EXPIRY("proactive_expiry"),
        UNAUTHORIZED_RECOVERY("unauthorized_recovery"),
        FORCED("forced"),
    }

    data class Pkce(val verifier: String, val challenge: String)

    @Serializable
    data class Tokens(
        val accessToken: String,
        val refreshToken: String = "",
        val idToken: String = "",
        val accountId: String = "",
        val email: String = "",
        val planType: String = "",
        /** Unix 秒；0 表示未知，会触发刷新。 */
        val expiresAt: Long = 0L,
        val lastRefreshAt: Long = 0L,
    ) {
        fun isExpiring(nowSeconds: Long, skewSeconds: Long = REFRESH_SKEW_SECONDS): Boolean =
            expiresAt <= 0L || expiresAt <= nowSeconds + skewSeconds
    }

    data class JwtClaims(
        val email: String = "",
        val planType: String = "",
        val accountId: String = "",
        val userId: String = "",
        val expiresAt: Long = 0L,
    )

    /** 登录成功后展示、供 UI 使用的最小会话信息（不包含任何 token）。 */
    data class SessionInfo(
        val accountId: String = "",
        val email: String = "",
        val planType: String = "",
        val expiresAt: Long = 0L,
        val hasRefreshToken: Boolean = false,
    ) {
        val planDisplayName: String get() = planDisplayName(planType)
    }

    class AuthException(
        message: String,
        /** 为 true 时本地 refresh token 已不可用，需要用户退出并重新登录。 */
        val reloginRequired: Boolean = false,
        val status: Int? = null,
        val errorCode: String? = null,
    ) : RuntimeException(message)

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        explicitNulls = false
    }

    // ---------------------------------------------------------------------
    // PKCE / state
    // ---------------------------------------------------------------------

    fun base64UrlNoPadding(bytes: ByteArray): String =
        Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)

    fun pkceChallengeForVerifier(verifier: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray(Charsets.US_ASCII))
        return base64UrlNoPadding(digest)
    }

    /**
     * 生成 PKCE：verifier 为 64 字节随机数的 base64url（86 字符，满足 RFC 7636 的 43..128），
     * challenge 为 BASE64URL(SHA256(verifier))。与 Codex CLI 的 generate_pkce 一致。
     */
    fun generatePkce(random: SecureRandom = SecureRandom()): Pkce {
        val bytes = ByteArray(64).also(random::nextBytes)
        val verifier = base64UrlNoPadding(bytes)
        return Pkce(verifier = verifier, challenge = pkceChallengeForVerifier(verifier))
    }

    /** OAuth state：32 字节随机数的 base64url（无 padding）。 */
    fun generateState(random: SecureRandom = SecureRandom()): String {
        val bytes = ByteArray(32).also(random::nextBytes)
        return base64UrlNoPadding(bytes)
    }

    fun redirectUri(port: Int): String = "http://localhost:$port$CALLBACK_PATH"

    /** 回调端口：优先 1455，被占用时回退到 Codex CLI 注册的 1457。 */
    val callbackPorts: List<Int> = listOf(CALLBACK_PORT, CALLBACK_FALLBACK_PORT)

    /**
     * 构造 auth.openai.com 授权 URL。
     *
     * 参数顺序与 Codex CLI build_authorize_url 一致：标准 OAuth 参数之后是
     * `id_token_add_organizations=true`、`codex_cli_simplified_flow=true`、`originator=codex_cli_rs`。
     */
    fun buildAuthorizeUrl(
        redirectUri: String,
        pkce: Pkce,
        state: String,
        issuer: String = ISSUER,
        originator: String = ORIGINATOR,
    ): String {
        require(redirectUri.isNotBlank()) { "redirectUri must not be blank" }
        require(pkce.verifier.isNotBlank() && pkce.challenge.isNotBlank()) { "PKCE must not be blank" }
        require(state.isNotBlank()) { "state must not be blank" }
        return "$issuer/oauth/authorize".toHttpUrl().newBuilder()
            .addQueryParameter("response_type", "code")
            .addQueryParameter("client_id", CLIENT_ID)
            .addQueryParameter("redirect_uri", redirectUri)
            .addQueryParameter("code_challenge", pkce.challenge)
            .addQueryParameter("code_challenge_method", "S256")
            .addQueryParameter("state", state)
            .addQueryParameter("scope", SCOPE)
            .addQueryParameter("id_token_add_organizations", "true")
            .addQueryParameter("codex_cli_simplified_flow", "true")
            .addQueryParameter("originator", originator)
            .build()
            .toString()
    }

    // ---------------------------------------------------------------------
    // Token endpoint 请求体
    // ---------------------------------------------------------------------

    /** 授权码换 token：表单编码（form-urlencoded），无 client_secret。 */
    fun codeExchangeParameters(
        code: String,
        redirectUri: String,
        codeVerifier: String,
        clientId: String = CLIENT_ID,
    ): Map<String, String> = linkedMapOf(
        "grant_type" to "authorization_code",
        "client_id" to clientId,
        "code" to code,
        "redirect_uri" to redirectUri,
        "code_verifier" to codeVerifier,
    )

    /**
     * 刷新 token：当前 Codex CLI 使用 JSON 请求体（TokenEncoding::Json），字段与表单版相同，
     * 并附带 refresh_reason。旧版 Codex 用表单；这里跟随 2026-12 main。
     */
    fun buildRefreshBody(
        refreshToken: String,
        reason: RefreshReason = RefreshReason.PROACTIVE_EXPIRY,
        clientId: String = CLIENT_ID,
    ): String = buildJsonObject {
        put("grant_type", "refresh_token")
        put("client_id", clientId)
        put("refresh_token", refreshToken)
        put("refresh_reason", reason.wireValue)
    }.toString()

    /** 退出登录时尽力撤销 refresh token（JSON，与 Codex revoke.rs 一致）。 */
    fun buildRevokeBody(
        refreshToken: String,
        clientId: String = CLIENT_ID,
    ): String = buildJsonObject {
        put("token", refreshToken)
        put("token_type_hint", "refresh_token")
        put("client_id", clientId)
    }.toString()

    // ---------------------------------------------------------------------
    // 响应解析
    // ---------------------------------------------------------------------

    private fun JsonElement.stringValue(): String? = when (this) {
        is JsonPrimitive -> if (isString || contentOrNull != null) contentOrNull?.takeIf { it.isNotBlank() } else null
        else -> null
    }

    private fun JsonObject.string(key: String): String? = this[key]?.stringValue()

    private fun b64UrlDecode(part: String): ByteArray {
        // JWT 用无 padding 的 base64url；补齐 padding 后交给 Android/JVM 通用解码器。
        val padded = part + "=".repeat((4 - part.length % 4) % 4)
        return Base64.getUrlDecoder().decode(padded)
    }

    /**
     * 解析 JWT 的 payload（不验证签名 —— 仅读取账号标识/过期时间用于展示与刷新调度，
     * 真正的授权由 bearer token 在服务端校验）。任何格式错误都返回 null。
     */
    fun parseJwtClaims(jwt: String): JwtClaims? {
        val parts = jwt.split('.')
        if (parts.size != 3 || parts.any { it.isEmpty() }) return null
        val payload = runCatching {
            json.parseToJsonElement(String(b64UrlDecode(parts[1]), Charsets.UTF_8)).jsonObject
        }.getOrNull() ?: return null

        val profile = payload["https://api.openai.com/profile"] as? JsonObject
        val auth = payload["https://api.openai.com/auth"] as? JsonObject
        val email = payload.string("email") ?: profile?.string("email") ?: ""
        val plan = auth?.string("chatgpt_plan_type") ?: ""
        val accountId = auth?.string("chatgpt_account_id") ?: ""
        val userId = auth?.string("chatgpt_user_id") ?: auth?.string("user_id") ?: ""
        val exp = (payload["exp"] as? JsonPrimitive)?.longOrNull ?: 0L
        return JwtClaims(
            email = email,
            planType = plan,
            accountId = accountId,
            userId = userId,
            expiresAt = exp,
        )
    }

    /**
     * 解析授权码换 token / 刷新 token 的响应，返回可安全持久化的 [Tokens]。
     *
     * - `access_token` 必填且非空；
     * - `token_type` 若存在必须是 Bearer；
     * - `expires_in` 若存在必须 > 0，否则回退到 access token JWT 的 exp，再否则 now + 1 小时；
     * - refresh/id token 缺失时（刷新响应可能不带 refresh_token / id_token）沿用旧值；
     * - 账号 ID/邮箱/套餐优先从新 id_token 的 claim 提取，其次 access token，再其次旧值。
     */
    fun parseTokenResponse(
        body: String,
        nowSeconds: Long,
        previous: Tokens? = null,
    ): Tokens {
        val obj = runCatching { json.parseToJsonElement(body).jsonObject }.getOrNull()
            ?: throw AuthException("OpenAI 登录服务返回了无法解析的响应，请稍后重试。")
        val accessToken = obj.string("access_token")
            ?: throw AuthException("OpenAI 登录服务没有返回 access_token，请重新登录。")
        val tokenType = obj.string("token_type")
        if (tokenType != null && !tokenType.equals("Bearer", ignoreCase = true)) {
            throw AuthException("OpenAI 登录服务返回了不支持的 token_type：$tokenType")
        }
        val expiresIn = (obj["expires_in"] as? JsonPrimitive)?.let {
            if (it.isString) it.contentOrNull?.toLongOrNull() else it.longOrNull
        }
        if (expiresIn != null && expiresIn <= 0L) {
            throw AuthException("OpenAI 登录服务返回了无效的令牌有效期（expires_in=$expiresIn）。")
        }
        val idToken = obj.string("id_token") ?: previous?.idToken ?: ""
        val refreshToken = obj.string("refresh_token") ?: previous?.refreshToken ?: ""
        val idClaims = parseJwtClaims(idToken)
        val accessClaims = parseJwtClaims(accessToken)
        val expiresAt = when {
            expiresIn != null -> nowSeconds + expiresIn
            accessClaims?.expiresAt?.let { it > 0L } == true -> accessClaims.expiresAt
            else -> nowSeconds + 3600L
        }
        return Tokens(
            accessToken = accessToken,
            refreshToken = refreshToken,
            idToken = idToken,
            accountId = idClaims?.accountId?.takeIf { it.isNotBlank() }
                ?: accessClaims?.accountId?.takeIf { it.isNotBlank() }
                ?: previous?.accountId.orEmpty(),
            email = idClaims?.email?.takeIf { it.isNotBlank() }
                ?: accessClaims?.email?.takeIf { it.isNotBlank() }
                ?: previous?.email.orEmpty(),
            planType = idClaims?.planType?.takeIf { it.isNotBlank() }
                ?: accessClaims?.planType?.takeIf { it.isNotBlank() }
                ?: previous?.planType.orEmpty(),
            expiresAt = expiresAt,
            lastRefreshAt = nowSeconds,
        )
    }

    // ---------------------------------------------------------------------
    // 错误解析与映射
    // ---------------------------------------------------------------------

    private data class ParsedOAuthError(
        val code: String?,
        val description: String?,
        val display: String?,
    )

    private fun parseOAuthErrorBody(body: String): ParsedOAuthError {
        val trimmed = body.trim()
        val obj = runCatching { json.parseToJsonElement(trimmed).jsonObject }.getOrNull()
        if (obj == null) {
            val text = trimmed.replace(Regex("\\s+"), " ").take(300)
            return ParsedOAuthError(code = null, description = null, display = text.takeIf { it.isNotBlank() })
        }
        val errorElement = obj["error"]
        val errorCode = when (errorElement) {
            is JsonPrimitive -> errorElement.contentOrNull
            is JsonObject -> errorElement.string("code") ?: errorElement.string("type")
            else -> null
        } ?: obj.string("error_code") ?: obj.string("code")
        val nestedMessage = (errorElement as? JsonObject)?.string("message")
        val description = obj.string("error_description")
            ?: nestedMessage
            ?: obj.string("message")
            ?: obj.string("detail")
        val display = description ?: errorCode
        return ParsedOAuthError(code = errorCode, description = description, display = display)
    }

    private val reloginCodes = setOf(
        "invalid_grant",
        "refresh_token_expired",
        "refresh_token_reused",
        "refresh_token_invalidated",
    )

    /** 是否是明确的 refresh token 失效（需重新登录），而不是网络/限流等临时错误。 */
    fun isReloginRequired(status: Int?, errorCode: String?): Boolean {
        val code = errorCode?.lowercase()
        if (code != null && code in reloginCodes) return true
        return status == 401
    }

    /**
     * 把 OAuth 端点返回的非 2xx 响应映射成面向用户的中文异常；不包含 token 或整段原始响应。
     */
    fun oauthErrorFromResponse(
        status: Int,
        body: String,
        requestId: String? = null,
        duringRefresh: Boolean = false,
    ): AuthException {
        val parsed = parseOAuthErrorBody(body)
        val code = parsed.code
        val lowerCode = code?.lowercase().orEmpty()
        val description = parsed.description?.replace(Regex("\\s+"), " ")?.take(300)
        val requestSuffix = requestId?.takeIf { it.isNotBlank() }?.let { "，request id: ${it.take(64)}" }.orEmpty()
        val detail = buildString {
            append("HTTP $status")
            if (!code.isNullOrBlank()) append("，$code")
            if (!description.isNullOrBlank()) append("：$description")
            else if (parsed.display?.isNotBlank() == true && parsed.display != code) append("：${parsed.display}")
            append(requestSuffix)
        }
        val relogin = isReloginRequired(status, code) || (duringRefresh && status == 403 && lowerCode == "invalid_grant")
        val summary = when {
            lowerCode in setOf("unsupported_country_region_territory", "region_not_supported", "unsupported_region") ||
                lowerCode.contains("country") || lowerCode.contains("region") ->
                "当前网络所在地区不可用，请检查网络环境后重试"

            lowerCode == "access_denied" || lowerCode == "access_denied_by_user" ->
                "已取消授权或账号拒绝访问"

            lowerCode == "invalid_grant" || lowerCode in reloginCodes ->
                if (duringRefresh) "ChatGPT 账号登录已失效，请退出登录后重新登录"
                else "授权码无效或已过期，请重新发起登录"

            status == 429 -> "OpenAI 请求过于频繁，请稍后再试"
            status == 401 -> "ChatGPT 账号登录已失效，请重新登录"
            status == 403 -> "OpenAI 拒绝了该请求（账号无权限、订阅不支持或触发风控）"
            status >= 500 -> "OpenAI 服务暂时不可用，请稍后重试"
            lowerCode == "invalid_request" || lowerCode == "invalid_client" || lowerCode == "unauthorized_client" ->
                "OAuth 请求参数被拒绝，可能是客户端或回调地址已变更"
            else -> "OpenAI OAuth 请求失败"
        }
        return AuthException(
            message = if (duringRefresh) "刷新 ChatGPT 账号令牌失败（$detail）：$summary。"
            else "ChatGPT 账号登录失败（$detail）：$summary。",
            reloginRequired = relogin,
            status = status,
            errorCode = code,
        )
    }

    /**
     * loopback 回调携带 `error`/`error_description` 时（用户拒绝授权、地区限制等）的异常映射。
     * 注意这不是 HTTP 错误，回调请求本身是 200/302。
     */
    fun authorizationCallbackError(error: String, description: String?): AuthException {
        val lower = error.lowercase()
        val summary = when {
            lower == "access_denied" || lower.startsWith("access_denied") -> "已取消授权或账号拒绝访问"
            lower.contains("country") || lower.contains("region") -> "当前网络所在地区不可用，请检查网络环境后重试"
            else -> "授权服务器拒绝了登录，请重试或检查账号/网络环境"
        }
        val detail = buildString {
            append(error)
            if (!description.isNullOrBlank()) {
                append("：")
                append(description.replace(Regex("\\s+"), " ").take(300))
            }
        }
        return AuthException(
            message = "ChatGPT 账号登录失败（$detail）：$summary。",
            reloginRequired = false,
            errorCode = error,
        )
    }

    fun planDisplayName(planType: String): String {
        val raw = planType.trim()
        if (raw.isEmpty()) return "ChatGPT 账号"
        return when (raw.lowercase()) {
            "plus" -> "ChatGPT Plus"
            "pro" -> "ChatGPT Pro"
            "team" -> "ChatGPT Team"
            "business" -> "ChatGPT Business"
            "enterprise" -> "ChatGPT Enterprise"
            "edu", "edu_plus", "edu_pro", "education" -> "ChatGPT Edu"
            "free", "free_workspace" -> "ChatGPT Free"
            "go" -> "ChatGPT Go"
            "prolite" -> "ChatGPT Pro Lite"
            else -> "ChatGPT ${raw.replaceFirstChar { it.uppercase() }}"
        }
    }

    /** 是否是官方 OpenAI API 地址（只有官方 OpenAI provider 才提供账号模式入口）。 */
    fun isOfficialOpenAIBaseUrl(baseUrl: String): Boolean =
        baseUrl.trim().toHttpUrlOrNull()?.host?.lowercase() == "api.openai.com"

    /** 供测试与调试使用的 Codex User-Agent；保留官方 CLI 的前缀与版本号。 */
    fun codexUserAgent(
        version: String = CODEX_CLIENT_VERSION,
        platform: String = "Android",
        architecture: String = "unknown",
    ): String = "codex_cli_rs/$version ($platform; $architecture) Air-Ko"

    /**
     * 账号模式请求头。字段依据（2026-12 openai/codex main）：
     * - `Authorization: Bearer <access_token>`（OAuth token）
     * - `chatgpt-account-id`（token claims 中的 chatgpt_account_id，见 model-provider/src/auth.rs）
     * - `originator: codex_cli_rs` 与 `User-Agent: codex_cli_rs/<version> ...`（默认 HTTP 客户端头）
     * - `version`：第三方实测后端按客户端版本放行新模型（例如 gpt-6.3-astra 需 0.177.0+）
     * - 当前 Codex HTTP 路径不再发送旧版 `OpenAI-Beta: responses=experimental`（仅 WebSocket 用
     *   `OpenAI-Beta: responses_websockets=...`），因此这里不添加；用户自定义头里若有则保留。
     *
     * 安全：自定义头先加入，随后用 set 覆盖账号/身份/内容类型等关键头，避免用户自定义头
     * 覆盖 OAuth 凭据或伪装 originator；但自定义头仍可添加其它字段或覆盖非关键字段。
     */
    fun buildCodexRequestHeaders(
        accessToken: String,
        accountId: String,
        sessionId: String?,
        userAgent: String,
        customHeaders: Headers = Headers.headersOf(),
    ): Headers {
        require(accessToken.isNotBlank()) { "accessToken must not be blank" }
        val builder = Headers.Builder()
        customHeaders.forEach { (name, value) ->
            if (name.isNotBlank()) builder.add(name, value)
        }
        builder.set("Authorization", "Bearer $accessToken")
        builder.set("Content-Type", "application/json")
        builder.set("Accept", "text/event-stream")
        builder.set("originator", ORIGINATOR)
        builder.set("User-Agent", userAgent)
        builder.set("version", CODEX_CLIENT_VERSION)
        builder.removeAll("chatgpt-account-id")
        if (accountId.isNotBlank()) builder.set("chatgpt-account-id", accountId)
        builder.removeAll("session-id")
        builder.removeAll("thread-id")
        val sid = sessionId?.trim()?.takeIf { it.isNotEmpty() }
        if (sid != null) {
            builder.set("session-id", sid)
            builder.set("thread-id", sid)
        }
        return builder.build()
    }

    // ---------------------------------------------------------------------
    // Codex Responses 请求辅助
    // ---------------------------------------------------------------------

    /**
     * 账号模式请求体：在既有 Responses 请求体基础上按 Codex 客户端的方式收紧字段。
     *
     * 与 Codex CLI 的对齐点：
     * - 始终 `stream=true`、`store=false`（Codex 只用流式；无状态，需要回传 reasoning 密文）；
     * - 不发 `temperature` / `top_p` / `max_output_tokens`（Codex 不发送，ChatGPT 后端可能拒绝）；
     * - `include` 至少包含 `reasoning.encrypted_content`；
     * - 有函数工具时发 `tool_choice=auto` 与 `parallel_tool_calls=true`；
     * - 带 `prompt_cache_key`（取对话 id）。
     *
     * 用户显式传入的 customBody 最后合并，优先级最高。
     */
    fun shapeCodexRequestBody(
        baseBody: JsonObject,
        sessionId: String?,
        hasFunctionTools: Boolean,
        customBody: JsonObject? = null,
    ): JsonObject {
        val result = LinkedHashMap<String, JsonElement>()
        baseBody.forEach { (key, value) ->
            if (key !in setOf("temperature", "top_p", "max_output_tokens")) result[key] = value
        }
        result["stream"] = JsonPrimitive(true)
        result["store"] = JsonPrimitive(false)
        val existingInclude = (baseBody["include"] as? JsonArray)?.mapNotNull { it.stringValue() }.orEmpty()
        val include = if ("reasoning.encrypted_content" in existingInclude) existingInclude
        else existingInclude + "reasoning.encrypted_content"
        result["include"] = buildJsonArray { include.forEach { add(JsonPrimitive(it)) } }
        if (hasFunctionTools) {
            if ("tool_choice" !in baseBody) result["tool_choice"] = JsonPrimitive("auto")
            if ("parallel_tool_calls" !in baseBody) result["parallel_tool_calls"] = JsonPrimitive(true)
        }
        val cacheKey = sessionId?.trim()?.takeIf { it.isNotEmpty() }
        if (cacheKey != null && "prompt_cache_key" !in baseBody) {
            result["prompt_cache_key"] = JsonPrimitive(cacheKey)
        }
        if (customBody != null) {
            customBody.forEach { (key, value) -> result[key] = value }
        }
        return JsonObject(result)
    }
}

/** 把持久化的 token 转成可展示、可观察的会话信息（不包含 token 本身）。 */
fun OpenAICodexOAuth.Tokens.toSessionInfo(): OpenAICodexOAuth.SessionInfo = OpenAICodexOAuth.SessionInfo(
    accountId = accountId,
    email = email,
    planType = planType,
    expiresAt = expiresAt,
    hasRefreshToken = refreshToken.isNotBlank(),
)
