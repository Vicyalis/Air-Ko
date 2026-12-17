package me.rerere.ai.provider.providers.openai

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import me.rerere.ai.provider.Model
import me.rerere.ai.provider.ModelAbility
import me.rerere.ai.provider.ModelType
import me.rerere.ai.provider.OpenAIAuthMode
import me.rerere.ai.provider.ProviderSetting
import okhttp3.Headers
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.SecureRandom
import java.util.Base64
import kotlin.uuid.Uuid

/**
 * OpenAI ChatGPT/Codex 账号 OAuth 的纯函数单测。
 *
 * 覆盖：PKCE、state、授权 URL/回调地址、授权码表单、refresh JSON、JWT claim、token 响应解析、
 * 到期判断、OAuth 错误映射、Codex 请求体/请求头整形、模型预设合并、ProviderSetting 兼容性。
 * 未覆盖：真实登录/换 token/refresh 网络链路、Android Keystore 加解密（需设备）、实际 Codex 后端响应。
 */
class OpenAICodexOAuthTest {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        explicitNulls = false
    }

    // ------------------------------------------------------------------
    // helpers
    // ------------------------------------------------------------------

    private fun b64Url(bytes: ByteArray): String =
        Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)

    private fun jwt(payload: JsonObject): String {
        val header = b64Url("""{"alg":"RS256","typ":"JWT"}""".toByteArray())
        val body = b64Url(payload.toString().toByteArray())
        return "$header.$body.c2lnbmF0dXJl"
    }

    private fun claimsJwt(
        accountId: String? = "acct-123",
        plan: String? = "plus",
        email: String? = "user@example.com",
        userId: String? = "user-456",
        exp: Long? = 1_900_000_000L,
        topLevelEmail: Boolean = false,
    ): String = jwt(buildJsonObject {
        if (email != null && topLevelEmail) put("email", email)
        if (exp != null) put("exp", exp)
        putJsonObject("https://api.openai.com/auth") {
            accountId?.let { put("chatgpt_account_id", it) }
            plan?.let { put("chatgpt_plan_type", it) }
            userId?.let { put("chatgpt_user_id", it) }
        }
        if (email != null && !topLevelEmail) {
            putJsonObject("https://api.openai.com/profile") { put("email", email) }
        }
    })

    // ------------------------------------------------------------------
    // PKCE / state / URL
    // ------------------------------------------------------------------

    @Test
    fun `pkce verifier is 64 random bytes base64url and challenge is S256`() {
        val pkce = OpenAICodexOAuth.generatePkce(SecureRandom())
        assertEquals(86, pkce.verifier.length)
        assertEquals(43, pkce.challenge.length)
        assertTrue(pkce.verifier.matches(Regex("[A-Za-z0-9_-]+")))
        assertTrue(pkce.challenge.matches(Regex("[A-Za-z0-9_-]+")))
        assertEquals(OpenAICodexOAuth.pkceChallengeForVerifier(pkce.verifier), pkce.challenge)
        // 每次生成都不同
        val other = OpenAICodexOAuth.generatePkce(SecureRandom())
        assertNotEquals(pkce.verifier, other.verifier)
    }

    @Test
    fun `pkce S256 matches RFC 7636 appendix B vector`() {
        // RFC 7636 Appendix B 的官方测试向量
        assertEquals(
            "E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM",
            OpenAICodexOAuth.pkceChallengeForVerifier("dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk"),
        )
    }

    @Test
    fun `state is 32 random bytes base64url and unique`() {
        val state = OpenAICodexOAuth.generateState()
        assertEquals(43, state.length)
        assertTrue(state.matches(Regex("[A-Za-z0-9_-]+")))
        assertNotEquals(state, OpenAICodexOAuth.generateState())
    }

    @Test
    fun `redirect uri and callback ports match registered Codex CLI allow-list`() {
        assertEquals("http://localhost:1455/auth/callback", OpenAICodexOAuth.redirectUri(1455))
        assertEquals("http://localhost:1457/auth/callback", OpenAICodexOAuth.redirectUri(1457))
        assertEquals(listOf(1455, 1457), OpenAICodexOAuth.callbackPorts)
        assertEquals("/auth/callback", OpenAICodexOAuth.CALLBACK_PATH)
        assertEquals("app_EMoamEEZ73f0CkXaXp7hrann", OpenAICodexOAuth.CLIENT_ID)
        assertEquals("https://auth.openai.com/oauth/authorize", OpenAICodexOAuth.AUTHORIZE_ENDPOINT)
        assertEquals("https://auth.openai.com/oauth/token", OpenAICodexOAuth.TOKEN_ENDPOINT)
        assertEquals("https://chatgpt.com/backend-api/codex", OpenAICodexOAuth.CODEX_BASE_URL)
        assertEquals("https://chatgpt.com/backend-api/codex/responses", OpenAICodexOAuth.CODEX_RESPONSES_URL)
    }

    @Test
    fun `authorize url carries all Codex CLI PKCE parameters`() {
        val pkce = OpenAICodexOAuth.Pkce(
            verifier = "verifier-value",
            challenge = "challenge-value",
        )
        val url = OpenAICodexOAuth.buildAuthorizeUrl(
            redirectUri = "http://localhost:1455/auth/callback",
            pkce = pkce,
            state = "state-value",
        )
        val parsed = url.toHttpUrl()
        assertEquals("https", parsed.scheme)
        assertEquals("auth.openai.com", parsed.host)
        assertEquals("/oauth/authorize", parsed.encodedPath)
        assertEquals(
            listOf(
                "response_type",
                "client_id",
                "redirect_uri",
                "code_challenge",
                "code_challenge_method",
                "state",
                "scope",
                "id_token_add_organizations",
                "codex_cli_simplified_flow",
                "originator",
            ),
            parsed.queryParameterNames.toList(),
        )
        assertEquals("code", parsed.queryParameter("response_type"))
        assertEquals("app_EMoamEEZ73f0CkXaXp7hrann", parsed.queryParameter("client_id"))
        assertEquals("http://localhost:1455/auth/callback", parsed.queryParameter("redirect_uri"))
        assertEquals("challenge-value", parsed.queryParameter("code_challenge"))
        assertEquals("S256", parsed.queryParameter("code_challenge_method"))
        assertEquals("state-value", parsed.queryParameter("state"))
        assertEquals(
            "openid profile email offline_access api.connectors.read api.connectors.invoke",
            parsed.queryParameter("scope"),
        )
        assertEquals("true", parsed.queryParameter("id_token_add_organizations"))
        assertEquals("true", parsed.queryParameter("codex_cli_simplified_flow"))
        assertEquals("codex_cli_rs", parsed.queryParameter("originator"))
        // public client：没有 client_secret
        assertNull(parsed.queryParameter("client_secret"))
        // 不应出现旧式的 issuer/audience/resource 等参数
        assertNull(parsed.queryParameter("resource"))
        assertNull(parsed.queryParameter("audience"))
    }

    @Test
    fun `callback redirect uri with special characters is encoded`() {
        val url = OpenAICodexOAuth.buildAuthorizeUrl(
            redirectUri = "http://localhost:1455/auth/callback?x=1&y=2",
            pkce = OpenAICodexOAuth.Pkce("v", "c"),
            state = "s",
        )
        val parsed = url.toHttpUrl()
        assertEquals("http://localhost:1455/auth/callback?x=1&y=2", parsed.queryParameter("redirect_uri"))
    }

    // ------------------------------------------------------------------
    // token endpoint requests
    // ------------------------------------------------------------------

    @Test
    fun `authorization code exchange uses form parameters without client secret`() {
        val params = OpenAICodexOAuth.codeExchangeParameters(
            code = "auth-code",
            redirectUri = "http://localhost:1455/auth/callback",
            codeVerifier = "verifier",
        )
        assertEquals(
            listOf("grant_type", "client_id", "code", "redirect_uri", "code_verifier"),
            params.keys.toList(),
        )
        assertEquals("authorization_code", params["grant_type"])
        assertEquals("app_EMoamEEZ73f0CkXaXp7hrann", params["client_id"])
        assertEquals("auth-code", params["code"])
        assertEquals("http://localhost:1455/auth/callback", params["redirect_uri"])
        assertEquals("verifier", params["code_verifier"])
        assertFalse(params.containsKey("client_secret"))
    }

    @Test
    fun `refresh body follows current Codex JSON token encoding`() {
        val body = OpenAICodexOAuth.buildRefreshBody(
            refreshToken = "refresh-token",
            reason = OpenAICodexOAuth.RefreshReason.UNAUTHORIZED_RECOVERY,
        )
        val obj = json.parseToJsonElement(body).jsonObject
        assertEquals("refresh_token", obj["grant_type"]?.jsonPrimitive?.contentOrNull)
        assertEquals("app_EMoamEEZ73f0CkXaXp7hrann", obj["client_id"]?.jsonPrimitive?.contentOrNull)
        assertEquals("refresh-token", obj["refresh_token"]?.jsonPrimitive?.contentOrNull)
        assertEquals("unauthorized_recovery", obj["refresh_reason"]?.jsonPrimitive?.contentOrNull)
        // 不能是表单编码
        assertFalse(body.startsWith("grant_type="))
    }

    @Test
    fun `revoke body carries refresh token hint and client id`() {
        val obj = json.parseToJsonElement(OpenAICodexOAuth.buildRevokeBody("refresh-token")).jsonObject
        assertEquals("refresh-token", obj["token"]?.jsonPrimitive?.contentOrNull)
        assertEquals("refresh_token", obj["token_type_hint"]?.jsonPrimitive?.contentOrNull)
        assertEquals("app_EMoamEEZ73f0CkXaXp7hrann", obj["client_id"]?.jsonPrimitive?.contentOrNull)
    }

    // ------------------------------------------------------------------
    // JWT / token response parsing
    // ------------------------------------------------------------------

    @Test
    fun `jwt claims parse account plan user email and expiry`() {
        val token = claimsJwt()
        val claims = OpenAICodexOAuth.parseJwtClaims(token)
        assertNotNull(claims)
        assertEquals("acct-123", claims!!.accountId)
        assertEquals("plus", claims.planType)
        assertEquals("user-456", claims.userId)
        assertEquals("user@example.com", claims.email)
        assertEquals(1_900_000_000L, claims.expiresAt)
    }

    @Test
    fun `jwt claims accept top-level email and tolerate missing or malformed tokens`() {
        val claims = OpenAICodexOAuth.parseJwtClaims(claimsJwt(topLevelEmail = true))
        assertEquals("user@example.com", claims?.email)
        assertNull(OpenAICodexOAuth.parseJwtClaims(""))
        assertNull(OpenAICodexOAuth.parseJwtClaims("not-a-jwt"))
        assertNull(OpenAICodexOAuth.parseJwtClaims("a.b"))
        assertNull(OpenAICodexOAuth.parseJwtClaims("a.!!!.c"))
    }

    @Test
    fun `parse authorization code token response`() {
        val now = 1_800_000_000L
        val idToken = claimsJwt(accountId = "acct-abc", plan = "pro", email = "pro@example.com")
        val accessToken = claimsJwt(accountId = "acct-abc", plan = "pro", exp = now + 7200)
        val body = buildJsonObject {
            put("access_token", accessToken)
            put("refresh_token", "refresh-abc")
            put("id_token", idToken)
            put("token_type", "Bearer")
            put("expires_in", 3600)
            put("scope", "openid profile email offline_access")
        }.toString()

        val tokens = OpenAICodexOAuth.parseTokenResponse(body, nowSeconds = now)
        assertEquals(accessToken, tokens.accessToken)
        assertEquals("refresh-abc", tokens.refreshToken)
        assertEquals(idToken, tokens.idToken)
        assertEquals("acct-abc", tokens.accountId)
        assertEquals("pro@example.com", tokens.email)
        assertEquals("pro", tokens.planType)
        assertEquals(now + 3600, tokens.expiresAt)
        assertEquals(now, tokens.lastRefreshAt)
        val session = tokens.toSessionInfo()
        assertEquals("ChatGPT Pro", session.planDisplayName)
        assertTrue(session.hasRefreshToken)
    }

    @Test
    fun `refresh response without refresh or id token preserves previous identity`() {
        val old = OpenAICodexOAuth.Tokens(
            accessToken = "old-access",
            refreshToken = "old-refresh",
            idToken = claimsJwt(accountId = "acct-old", plan = "plus", email = "old@example.com"),
            accountId = "acct-old",
            email = "old@example.com",
            planType = "plus",
            expiresAt = 1_000L,
        )
        val now = 2_000_000L
        // 刷新响应只有新的 access_token（JWT exp 2M + 1800），没有 refresh_token/id_token
        val body = buildJsonObject {
            put("access_token", claimsJwt(accountId = "acct-old", plan = "plus", exp = now + 1800))
        }.toString()
        val tokens = OpenAICodexOAuth.parseTokenResponse(body, nowSeconds = now, previous = old)
        assertEquals("old-refresh", tokens.refreshToken)
        assertEquals(old.idToken, tokens.idToken)
        assertEquals("acct-old", tokens.accountId)
        assertEquals("old@example.com", tokens.email)
        assertEquals("plus", tokens.planType)
        assertEquals(now + 1800, tokens.expiresAt)
    }

    @Test
    fun `token response without expires_in falls back to jwt exp then one hour`() {
        val now = 2_000_000L
        val withExp = buildJsonObject {
            put("access_token", claimsJwt(exp = now + 1234))
        }.toString()
        assertEquals(now + 1234, OpenAICodexOAuth.parseTokenResponse(withExp, now).expiresAt)

        val opaque = buildJsonObject { put("access_token", "opaque-access-token") }.toString()
        assertEquals(now + 3600, OpenAICodexOAuth.parseTokenResponse(opaque, now).expiresAt)
    }

    @Test
    fun `token response rejects missing access token wrong token type and zero expiry`() {
        assertThrows(OpenAICodexOAuth.AuthException::class.java) {
            OpenAICodexOAuth.parseTokenResponse("""{"refresh_token":"r","token_type":"Bearer"}""", 1L)
        }
        assertThrows(OpenAICodexOAuth.AuthException::class.java) {
            OpenAICodexOAuth.parseTokenResponse(
                """{"access_token":"a","refresh_token":"r","token_type":"mac"}""",
                1L,
            )
        }
        assertThrows(OpenAICodexOAuth.AuthException::class.java) {
            OpenAICodexOAuth.parseTokenResponse(
                """{"access_token":"a","token_type":"Bearer","expires_in":0}""",
                1L,
            )
        }
        assertThrows(OpenAICodexOAuth.AuthException::class.java) {
            OpenAICodexOAuth.parseTokenResponse("<html>gateway error</html>", 1L)
        }
    }

    @Test
    fun `token response token type is case insensitive and defaults to bearer`() {
        val lower = OpenAICodexOAuth.parseTokenResponse(
            """{"access_token":"a","token_type":"bearer"}""",
            0L,
        )
        assertEquals("a", lower.accessToken)
        val missingType = OpenAICodexOAuth.parseTokenResponse("""{"access_token":"b"}""", 0L)
        assertEquals("b", missingType.accessToken)
    }

    @Test
    fun `account id falls back from id token to access token`() {
        val now = 10L
        val body = buildJsonObject {
            put("access_token", claimsJwt(accountId = "acct-from-access", plan = "team", email = null))
            put("refresh_token", "r")
        }.toString()
        val tokens = OpenAICodexOAuth.parseTokenResponse(body, now)
        assertEquals("acct-from-access", tokens.accountId)
        assertEquals("team", tokens.planType)
    }

    @Test
    fun `token expiry logic refreshes five minutes before expiry`() {
        val now = 10_000L
        val fresh = OpenAICodexOAuth.Tokens(accessToken = "a", expiresAt = now + 301)
        val expiring = OpenAICodexOAuth.Tokens(accessToken = "a", expiresAt = now + 300)
        val expired = OpenAICodexOAuth.Tokens(accessToken = "a", expiresAt = now - 1)
        val unknown = OpenAICodexOAuth.Tokens(accessToken = "a", expiresAt = 0)
        assertFalse(fresh.isExpiring(now))
        assertTrue(expiring.isExpiring(now))
        assertTrue(expired.isExpiring(now))
        assertTrue(unknown.isExpiring(now))
        assertEquals(300L, OpenAICodexOAuth.REFRESH_SKEW_SECONDS)
    }

    // ------------------------------------------------------------------
    // error mapping
    // ------------------------------------------------------------------

    @Test
    fun `invalid_grant during refresh requires relogin and explains`() {
        val e = OpenAICodexOAuth.oauthErrorFromResponse(
            status = 400,
            body = """{"error":"invalid_grant","error_description":"refresh token expired"}""",
            requestId = "req-1",
            duringRefresh = true,
        )
        assertTrue(e.reloginRequired)
        assertEquals(400, e.status)
        assertEquals("invalid_grant", e.errorCode)
        assertTrue(e.message!!.contains("刷新 ChatGPT 账号令牌失败"))
        assertTrue(e.message!!.contains("invalid_grant"))
        assertTrue(e.message!!.contains("重新登录"))
        assertTrue(e.message!!.contains("req-1"))
    }

    @Test
    fun `nested error envelope and refresh token codes require relogin`() {
        for (code in listOf("refresh_token_expired", "refresh_token_reused", "refresh_token_invalidated")) {
            val e = OpenAICodexOAuth.oauthErrorFromResponse(
                status = 400,
                body = """{"error":{"code":"$code","message":"nope"}}""",
                duringRefresh = true,
            )
            assertTrue("$code should require relogin", e.reloginRequired)
            assertEquals(code, e.errorCode)
            assertTrue(e.message!!.contains(code))
            assertFalse("should not echo anything secret: ${e.message}", e.message!!.contains("refresh-token-secret"))
        }
    }

    @Test
    fun `authorization code errors are not treated as refresh failures`() {
        val e = OpenAICodexOAuth.oauthErrorFromResponse(
            status = 400,
            body = """{"error":"invalid_grant","error_description":"code expired"}""",
            duringRefresh = false,
        )
        assertTrue(e.message!!.contains("授权码无效或已过期"))
        // 登录流程里的 invalid_grant 同样需要用户重新发起登录
        assertTrue(e.reloginRequired)
    }

    @Test
    fun `transient errors are not relogin errors and get useful messages`() {
        val rateLimited = OpenAICodexOAuth.oauthErrorFromResponse(
            status = 429,
            body = """{"error":"rate_limited","error_description":"too many requests"}""",
            duringRefresh = true,
        )
        assertFalse(rateLimited.reloginRequired)
        assertTrue(rateLimited.message!!.contains("频繁"))
        assertTrue(rateLimited.message!!.contains("HTTP 429"))

        val serverError = OpenAICodexOAuth.oauthErrorFromResponse(
            status = 503,
            body = "upstream unavailable",
            duringRefresh = true,
        )
        assertFalse(serverError.reloginRequired)
        assertTrue(serverError.message!!.contains("暂时不可用"))

        val forbidden = OpenAICodexOAuth.oauthErrorFromResponse(
            status = 403,
            body = """{"error":"access_denied","error_description":"region blocked"}""",
            duringRefresh = true,
        )
        assertFalse(forbidden.reloginRequired)
        assertTrue(forbidden.message!!.contains("403"))
    }

    @Test
    fun `region and callback errors are mapped`() {
        val region = OpenAICodexOAuth.oauthErrorFromResponse(
            status = 403,
            body = """{"error":"unsupported_country_region_territory","error_description":"Country, region, or territory not supported"}""",
            duringRefresh = false,
        )
        assertTrue(region.message!!.contains("地区不可用"))

        val denied = OpenAICodexOAuth.authorizationCallbackError("access_denied", "User denied")
        assertFalse(denied.reloginRequired)
        assertTrue(denied.message!!.contains("access_denied"))
        assertTrue(denied.message!!.contains("取消授权"))

        val unknown = OpenAICodexOAuth.authorizationCallbackError("server_error", null)
        assertTrue(unknown.message!!.contains("server_error"))
        assertTrue(unknown.message!!.contains("拒绝了登录"))
    }

    @Test
    fun `plan display names cover known and unknown plans`() {
        assertEquals("ChatGPT Plus", OpenAICodexOAuth.planDisplayName("plus"))
        assertEquals("ChatGPT Pro", OpenAICodexOAuth.planDisplayName("pro"))
        assertEquals("ChatGPT Business", OpenAICodexOAuth.planDisplayName("business"))
        assertEquals("ChatGPT Enterprise", OpenAICodexOAuth.planDisplayName("enterprise"))
        assertEquals("ChatGPT Edu", OpenAICodexOAuth.planDisplayName("edu"))
        assertEquals("ChatGPT Free", OpenAICodexOAuth.planDisplayName("free"))
        assertEquals("ChatGPT 账号", OpenAICodexOAuth.planDisplayName(""))
        assertEquals("ChatGPT Custom", OpenAICodexOAuth.planDisplayName("custom"))
    }

    // ------------------------------------------------------------------
    // Codex request shaping / headers
    // ------------------------------------------------------------------

    @Test
    fun `shape codex request body removes unsupported params and enforces streaming stateless fields`() {
        val base = buildJsonObject {
            put("model", "gpt-6.3-astra")
            put("stream", false)
            put("store", true)
            put("temperature", 0.7)
            put("top_p", 0.9)
            put("max_output_tokens", 4096)
            put("instructions", "You are helpful")
            put("input", buildJsonArray { add(JsonPrimitive("hello")) })
            put("reasoning", buildJsonObject { put("effort", "high") })
        }
        val shaped = OpenAICodexOAuth.shapeCodexRequestBody(
            baseBody = base,
            sessionId = "session-123",
            hasFunctionTools = false,
        )
        assertEquals("gpt-6.3-astra", shaped["model"]?.jsonPrimitive?.contentOrNull)
        assertEquals(true, shaped["stream"]?.jsonPrimitive?.contentOrNull?.toBoolean())
        assertEquals(false, shaped["store"]?.jsonPrimitive?.contentOrNull?.toBoolean())
        assertNull(shaped["temperature"])
        assertNull(shaped["top_p"])
        assertNull(shaped["max_output_tokens"])
        assertEquals("You are helpful", shaped["instructions"]?.jsonPrimitive?.contentOrNull)
        assertEquals("session-123", shaped["prompt_cache_key"]?.jsonPrimitive?.contentOrNull)
        assertEquals(
            listOf("reasoning.encrypted_content"),
            shaped["include"]?.jsonArray?.map { it.jsonPrimitive.content },
        )
        assertNull(shaped["tool_choice"])
        assertNull(shaped["parallel_tool_calls"])
        assertEquals("high", shaped["reasoning"]?.jsonObject?.get("effort")?.jsonPrimitive?.contentOrNull)
        // 不修改入参
        assertEquals(true, base["store"]?.jsonPrimitive?.contentOrNull?.toBoolean())
    }

    @Test
    fun `shape codex request body keeps existing include entries and adds tool fields`() {
        val baseWithChoice = buildJsonObject {
            put("include", buildJsonArray { add(JsonPrimitive("output.encrypted_content")) })
            put("tool_choice", JsonPrimitive("required"))
            put("tools", buildJsonArray { add(buildJsonObject { put("type", "function") }) })
        }
        val shaped = OpenAICodexOAuth.shapeCodexRequestBody(
            baseBody = baseWithChoice,
            sessionId = "  ",
            hasFunctionTools = true,
        )
        assertEquals(
            listOf("output.encrypted_content", "reasoning.encrypted_content"),
            shaped["include"]?.jsonArray?.map { it.jsonPrimitive.content },
        )
        // 已有的 tool_choice 不覆盖
        assertEquals("required", shaped["tool_choice"]?.jsonPrimitive?.contentOrNull)
        assertEquals(true, shaped["parallel_tool_calls"]?.jsonPrimitive?.contentOrNull?.toBoolean())
        assertNull(shaped["prompt_cache_key"])

        val baseWithoutChoice = buildJsonObject {
            put("include", buildJsonArray { add(JsonPrimitive("output.encrypted_content")) })
            put("tools", buildJsonArray { add(buildJsonObject { put("type", "function") }) })
        }
        val auto = OpenAICodexOAuth.shapeCodexRequestBody(baseWithoutChoice, null, hasFunctionTools = true)
        assertEquals("auto", auto["tool_choice"]?.jsonPrimitive?.contentOrNull)
    }

    @Test
    fun `shape codex request body gives explicit custom body final say`() {
        val base = buildJsonObject { put("model", "gpt-6.3-astra") }
        val custom = buildJsonObject {
            put("max_output_tokens", 2048)
            put("include", buildJsonArray { add(JsonPrimitive("custom.include")) })
            put("custom_key", "custom_value")
        }
        val shaped = OpenAICodexOAuth.shapeCodexRequestBody(
            baseBody = base,
            sessionId = "session-1",
            hasFunctionTools = false,
            customBody = custom,
        )
        assertEquals(2048, shaped["max_output_tokens"]?.jsonPrimitive?.intOrNull)
        assertEquals(
            listOf("custom.include"),
            shaped["include"]?.jsonArray?.map { it.jsonPrimitive.content },
        )
        assertEquals("custom_value", shaped["custom_key"]?.jsonPrimitive?.contentOrNull)
        assertEquals("session-1", shaped["prompt_cache_key"]?.jsonPrimitive?.contentOrNull)
    }

    @Test
    fun `codex request headers include oauth identity and cannot be spoofed by custom headers`() {
        val custom = Headers.Builder()
            .add("Authorization", "Bearer user-supplied")
            .add("chatgpt-account-id", "evil-account")
            .add("originator", "evil-origin")
            .add("User-Agent", "evil-agent")
            .add("session-id", "evil-session")
            .add("X-Custom", "keep-me")
            .build()
        val headers = OpenAICodexOAuth.buildCodexRequestHeaders(
            accessToken = "real-access-token",
            accountId = "acct-real",
            sessionId = "conv-1",
            userAgent = "codex_cli_rs/0.178.0 (Android; arm64-v8a) Air-Ko",
            customHeaders = custom,
        )
        assertEquals("Bearer real-access-token", headers["Authorization"])
        assertEquals("acct-real", headers["chatgpt-account-id"])
        assertEquals("codex_cli_rs", headers["originator"])
        assertEquals("codex_cli_rs/0.178.0 (Android; arm64-v8a) Air-Ko", headers["User-Agent"])
        assertEquals("0.178.0", headers["version"])
        assertEquals("application/json", headers["Content-Type"])
        assertEquals("text/event-stream", headers["Accept"])
        assertEquals("conv-1", headers["session-id"])
        assertEquals("conv-1", headers["thread-id"])
        assertEquals("keep-me", headers["X-Custom"])
        // 旧版 OpenAI-Beta 头不再发送（只有 WebSocket 才带 OpenAI-Beta）
        assertNull(headers["OpenAI-Beta"])
    }

    @Test
    fun `codex request headers omit account id when absent and drop spoofed custom one`() {
        val custom = Headers.Builder().add("chatgpt-account-id", "evil").add("x-extra", "1").build()
        val headers = OpenAICodexOAuth.buildCodexRequestHeaders(
            accessToken = "token",
            accountId = "",
            sessionId = null,
            userAgent = "ua",
            customHeaders = custom,
        )
        assertNull(headers["chatgpt-account-id"])
        assertNull(headers["session-id"])
        assertNull(headers["thread-id"])
        assertEquals("1", headers["x-extra"])
        assertEquals("Bearer token", headers["Authorization"])
    }

    @Test
    fun `codex user agent keeps official client prefix and version`() {
        val ua = OpenAICodexOAuth.codexUserAgent()
        assertTrue(ua.startsWith("codex_cli_rs/0.178.0 (Android; unknown)"))
        assertTrue(ua.contains("Air-Ko"))
        assertTrue(
            OpenAICodexOAuth.codexUserAgent(platform = "Android 16", architecture = "arm64-v8a")
                .startsWith("codex_cli_rs/0.178.0 (Android 16; arm64-v8a)"),
        )
    }

    // ------------------------------------------------------------------
    // ProviderSetting compatibility / models
    // ------------------------------------------------------------------

    @Test
    fun `provider setting auth mode defaults to api key and round trips`() {
        val apiKeyProvider = ProviderSetting.OpenAI(apiKey = "sk-test")
        assertEquals(OpenAIAuthMode.API_KEY, apiKeyProvider.authMode)
        val encoded = json.encodeToString<ProviderSetting>(apiKeyProvider)
        val decoded = json.decodeFromString<ProviderSetting>(encoded) as ProviderSetting.OpenAI
        assertEquals(OpenAIAuthMode.API_KEY, decoded.authMode)
        assertEquals("sk-test", decoded.apiKey)

        val account = ProviderSetting.OpenAI(apiKey = "", authMode = OpenAIAuthMode.ACCOUNT)
        val accountJson = json.encodeToString<ProviderSetting>(account)
        assertTrue(accountJson.contains("\"authMode\":\"account\""))
        val accountDecoded = json.decodeFromString<ProviderSetting>(accountJson) as ProviderSetting.OpenAI
        assertEquals(OpenAIAuthMode.ACCOUNT, accountDecoded.authMode)
    }

    @Test
    fun `legacy provider json without authMode decodes as api key`() {
        val legacy = """
            {"type":"openai","id":"1eeea727-9ee5-4cae-93e6-6fb01a4d051e","enabled":true,"name":"OpenAI",
             "models":[],"balanceOption":{"enabled":false,"apiPath":"/credits","resultPath":"data.total_usage"},
             "customHeaders":[],"apiKey":"sk-legacy","baseUrl":"https://api.openai.com/v1",
             "chatCompletionsPath":"/chat/completions","useResponseApi":false,
             "includeHistoryReasoning":true,"responsesPath":"/responses"}
        """.trimIndent()
        val decoded = json.decodeFromString<ProviderSetting>(legacy) as ProviderSetting.OpenAI
        assertEquals("sk-legacy", decoded.apiKey)
        assertEquals(OpenAIAuthMode.API_KEY, decoded.authMode)
        assertEquals(Uuid.parse("1eeea727-9ee5-4cae-93e6-6fb01a4d051e"), decoded.id)
    }

    @Test
    fun `isOfficialOpenAIBaseUrl only accepts api openai host`() {
        assertTrue(OpenAICodexOAuth.isOfficialOpenAIBaseUrl("https://api.openai.com/v1"))
        assertTrue(OpenAICodexOAuth.isOfficialOpenAIBaseUrl("https://api.openai.com"))
        assertFalse(OpenAICodexOAuth.isOfficialOpenAIBaseUrl("https://api.deepseek.com/v1"))
        assertFalse(OpenAICodexOAuth.isOfficialOpenAIBaseUrl("https://api.openai.com.evil.example/v1"))
        assertFalse(OpenAICodexOAuth.isOfficialOpenAIBaseUrl("https://chatgpt.com/backend-api/codex"))
        assertFalse(OpenAICodexOAuth.isOfficialOpenAIBaseUrl("not a url"))
    }

    @Test
    fun `codex model presets are unique codex-catalog models with tool and reasoning abilities`() {
        val presets = OpenAICodexModels.presetModels()
        assertEquals(OpenAICodexModels.presets.size, presets.size)
        assertTrue(presets.size >= 10)
        assertEquals(presets.size, presets.map { it.modelId }.toSet().size)
        assertTrue(presets.any { it.modelId == "gpt-6.3-astra" })
        assertTrue(presets.all { it.type == ModelType.CHAT })
        assertTrue(presets.all { ModelAbility.TOOL in it.abilities && ModelAbility.REASONING in it.abilities })
        assertTrue(presets.all { it.contextLength >= 272_000 })
        // 每次返回新的 Model id，避免跨 provider 冲突
        assertNotEquals(presets.first().id, OpenAICodexModels.presetModels().first().id)
    }

    @Test
    fun `mergeInto appends missing codex presets and preserves existing models`() {
        val custom = Model(
            modelId = "my-custom-model",
            displayName = "Custom",
            id = Uuid.parse("11111111-1111-1111-1111-111111111111"),
            abilities = listOf(ModelAbility.TOOL),
        )
        val existingGpt = Model(
            modelId = "gpt-6.3-astra",
            displayName = "My Astra",
            id = Uuid.parse("22222222-2222-2222-2222-222222222222"),
            abilities = emptyList(),
        )
        val merged = OpenAICodexModels.mergeInto(listOf(custom, existingGpt))
        assertEquals(2 + OpenAICodexModels.presets.size - 1, merged.size)
        assertEquals(listOf(custom, existingGpt), merged.take(2))
        assertEquals(1, merged.count { it.modelId == "gpt-6.3-astra" })
        // 已有模型（含用户编辑）不被覆盖
        assertEquals("My Astra", merged.first { it.modelId == "gpt-6.3-astra" }.displayName)
        // 幂等
        assertEquals(merged.size, OpenAICodexModels.mergeInto(merged).size)
    }
}
