package me.rerere.ai.provider.providers.openai

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import me.rerere.ai.provider.providers.openai.OpenAICodexOAuth.AuthException
import me.rerere.ai.provider.providers.openai.OpenAICodexOAuth.RefreshReason
import me.rerere.ai.provider.providers.openai.OpenAICodexOAuth.SessionInfo
import me.rerere.ai.provider.providers.openai.OpenAICodexOAuth.Tokens
import me.rerere.common.http.await
import okhttp3.FormBody
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * OpenAI ChatGPT / Codex 账号 OAuth 的本机令牌存储。
 *
 * 令牌（access/refresh/id token）加密后保存在应用私有的 SharedPreferences 中：
 * - 加密密钥由 Android Keystore 生成并保管，别名 `airko_openai_codex_oauth_v1`，
 *   AES-256-GCM，不可导出；应用卸载/清数据后密钥一并失效；
 * - 每次加密使用随机 IV，密文格式为 `base64(iv).base64(ciphertext)`；
 * - 明文 token 不写入 Settings/DataStore、日志或备份。
 *
 * 注意：Keystore 只能在 Android 设备/模拟器上工作，因此本类不做 JVM 单测；token 的解析、
 * 刷新、错误映射都在 [OpenAICodexOAuth] 的纯函数中测试。
 */
internal class OpenAICodexTokenStore(context: Context) {
    private val prefs = context.applicationContext
        .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        explicitNulls = false
    }

    private fun getOrCreateKey(): SecretKey {
        synchronized(KEY_LOCK) {
            val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
            (keyStore.getKey(KEY_ALIAS, null) as? SecretKey)?.let { return it }
            val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
            generator.init(
                KeyGenParameterSpec.Builder(
                    KEY_ALIAS,
                    KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
                )
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(256)
                    .build()
            )
            return generator.generateKey()
        }
    }

    fun save(tokens: Tokens): Boolean = runCatching {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
        val ciphertext = cipher.doFinal(json.encodeToString(tokens).toByteArray(Charsets.UTF_8))
        val payload = Base64.encodeToString(cipher.iv, Base64.NO_WRAP) +
            "." + Base64.encodeToString(ciphertext, Base64.NO_WRAP)
        prefs.edit().putString(KEY_PAYLOAD, payload).commit()
    }.onFailure {
        Log.w(TAG, "Unable to persist OpenAI account token: ${it.javaClass.simpleName}")
    }.getOrDefault(false)

    fun load(): Tokens? {
        val payload = prefs.getString(KEY_PAYLOAD, null) ?: return null
        val decoded = runCatching {
            val parts = payload.split('.', limit = 2)
            require(parts.size == 2)
            val iv = Base64.decode(parts[0], Base64.NO_WRAP)
            val ciphertext = Base64.decode(parts[1], Base64.NO_WRAP)
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(), GCMParameterSpec(GCM_TAG_BITS, iv))
            val plain = cipher.doFinal(ciphertext)
            json.decodeFromString<Tokens>(String(plain, Charsets.UTF_8))
        }.getOrNull()
        if (decoded == null || decoded.accessToken.isBlank()) {
            // 密钥失效（例如系统恢复备份后 Keystore 密钥不存在）或数据损坏：清理并要求重新登录。
            prefs.edit().remove(KEY_PAYLOAD).apply()
            return null
        }
        return decoded
    }

    fun clear() {
        prefs.edit().remove(KEY_PAYLOAD).apply()
    }

    private companion object {
        const val TAG = "OpenAICodexTokenStore"
        const val PREFS_NAME = "airko_openai_codex_oauth"
        const val KEY_PAYLOAD = "tokens_v1"
        const val ANDROID_KEYSTORE = "AndroidKeyStore"
        const val KEY_ALIAS = "airko_openai_codex_oauth_v1"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val GCM_TAG_BITS = 128
        val KEY_LOCK = Any()
    }
}

/**
 * ChatGPT / Codex 账号认证管理器（进程内单例）。
 *
 * 职责：
 * - 管理本机加密令牌的读取/写入/清除；
 * - 登录成功后保存 token；请求前自动读取有效 access token，到期前 5 分钟自动 refresh；
 * - 401 时由调用方传入被拒 token，强制刷新并重试；
 * - 退出登录：清理本地 token，并尽力调用 `/oauth/revoke` 撤销 refresh token。
 *
 * 不负责浏览器跳转与 loopback 回调（由 app 层的 OpenAIAuthRepository 处理）。
 */
class OpenAICodexAuthManager private constructor(context: Context) {
    data class AccessToken(
        val accessToken: String,
        val accountId: String,
        val planType: String,
        val email: String,
        val expiresAt: Long,
    )

    private val appContext = context.applicationContext
    private val store = OpenAICodexTokenStore(appContext)
    private val mutex = Mutex()
    @Volatile private var tokens: Tokens? = runCatching { store.load() }.getOrNull()
    private val _session = MutableStateFlow(tokens?.toSessionInfo())
    val session: StateFlow<SessionInfo?> = _session.asStateFlow()

    fun currentSession(): SessionInfo? = _session.value

    /** 当前保存的 access token 字符串（仅用于 401 去重）；未登录返回 null。 */
    internal fun currentAccessTokenOrNull(): String? = tokens?.accessToken

    private fun updateTokens(newTokens: Tokens?) {
        tokens = newTokens
        _session.value = newTokens?.toSessionInfo()
    }

    private fun clearTokens() {
        tokens = null
        _session.value = null
        store.clear()
    }

    private fun Tokens.toAccess() = AccessToken(
        accessToken = accessToken,
        accountId = accountId,
        planType = planType,
        email = email,
        expiresAt = expiresAt,
    )

    /**
     * 取一个可用的 access token。
     *
     * @param rejectedAccessToken 上一次请求被服务端以 401 拒绝的 token；若本地 token 已变化，
     *   直接返回新 token，避免并发请求重复刷新。
     * @param forceRefresh true 时无条件刷新（UI 的“立即刷新”或 401 恢复）。
     */
    suspend fun accessToken(
        client: OkHttpClient,
        rejectedAccessToken: String? = null,
        forceRefresh: Boolean = false,
        nowSeconds: Long = currentTimeSeconds(),
    ): AccessToken = mutex.withLock {
        val current = tokens
            ?: throw AuthException(NOT_LOGGED_IN_MESSAGE, reloginRequired = true)
        if (current.accessToken.isBlank()) {
            clearTokens()
            throw AuthException(NOT_LOGGED_IN_MESSAGE, reloginRequired = true)
        }
        if (rejectedAccessToken != null && current.accessToken != rejectedAccessToken) {
            return@withLock current.toAccess()
        }
        val mustRefresh = forceRefresh || rejectedAccessToken != null || current.isExpiring(nowSeconds)
        if (!mustRefresh) return@withLock current.toAccess()

        if (current.refreshToken.isBlank()) {
            if (rejectedAccessToken == null && !current.isExpiring(nowSeconds, skewSeconds = 0L)) {
                // 还能用一会儿但没有 refresh_token：先继续使用，真正过期后由 401 报错。
                return@withLock current.toAccess()
            }
            clearTokens()
            throw AuthException(
                "ChatGPT 账号登录已失效（没有 refresh_token），请退出登录后重新登录。",
                reloginRequired = true,
            )
        }
        val reason = when {
            rejectedAccessToken != null -> RefreshReason.UNAUTHORIZED_RECOVERY
            forceRefresh -> RefreshReason.FORCED
            else -> RefreshReason.PROACTIVE_EXPIRY
        }
        try {
            refreshLocked(current, client, reason, nowSeconds)
        } catch (e: AuthException) {
            // 只有「主动提前刷新」且旧 token 仍未真正过期时才回退到旧 token；
            // 强制刷新（用户点“立即刷新”）或 401 恢复失败必须把错误暴露出来。
            val canStillUseOldToken = rejectedAccessToken == null && !forceRefresh && current.expiresAt > nowSeconds
            if (e.reloginRequired || !canStillUseOldToken) throw e
            // 主动刷新遇到网络/限流等临时错误：旧 access token 尚未真正过期，先用它继续请求。
            Log.w(TAG, "Proactive token refresh failed, fallback to current token: ${e.message}")
            current.toAccess()
        }
    }

    private suspend fun refreshLocked(
        current: Tokens,
        client: OkHttpClient,
        reason: RefreshReason,
        nowSeconds: Long,
    ): AccessToken = withContext(Dispatchers.IO) {
        val body = OpenAICodexOAuth.buildRefreshBody(current.refreshToken, reason)
        val request = Request.Builder()
            .url(OpenAICodexOAuth.TOKEN_ENDPOINT)
            .header("Accept", "application/json")
            .header("Content-Type", "application/json")
            .header("originator", OpenAICodexOAuth.ORIGINATOR)
            .header("User-Agent", defaultUserAgent())
            .post(body.toRequestBody(JSON_MEDIA_TYPE))
            .build()
        val response = try {
            client.newCall(request).await()
        } catch (e: IOException) {
            throw AuthException(
                "刷新 ChatGPT 账号令牌失败：无法连接 auth.openai.com（${e.message ?: "网络错误"}），请检查网络后重试。",
                reloginRequired = false,
            )
        }
        response.use { resp ->
            val requestId = resp.header("x-request-id") ?: resp.header("cf-ray")
            val raw = resp.body.string()
            if (!resp.isSuccessful) {
                val error = OpenAICodexOAuth.oauthErrorFromResponse(
                    status = resp.code,
                    body = raw,
                    requestId = requestId,
                    duringRefresh = true,
                )
                if (error.reloginRequired) clearTokens()
                throw error
            }
            val updated = OpenAICodexOAuth.parseTokenResponse(
                body = raw,
                nowSeconds = nowSeconds,
                previous = current,
            )
            if (updated.accountId.isBlank() && current.accountId.isNotBlank()) {
                // 极少数响应既无 id_token 也无 access token 的账号 claim；保留原账号标识。
                updateTokens(updated.copy(accountId = current.accountId))
            } else {
                updateTokens(updated)
            }
            updated.toAccess()
        }
    }

    /**
     * 用授权码换 token 并持久化。由 app 层登录流程在收到 loopback 回调后调用。
     *
     * @throws AuthException 参数/协议错误或 OAuth 端点拒绝时抛出，message 可直接展示给用户。
     */
    suspend fun exchangeAuthorizationCode(
        client: OkHttpClient,
        code: String,
        codeVerifier: String,
        redirectUri: String,
        nowSeconds: Long = currentTimeSeconds(),
    ): SessionInfo = withContext(Dispatchers.IO) {
        val params = OpenAICodexOAuth.codeExchangeParameters(
            code = code,
            redirectUri = redirectUri,
            codeVerifier = codeVerifier,
        )
        val form = FormBody.Builder().apply {
            params.forEach { (key, value) -> add(key, value) }
        }.build()
        val request = Request.Builder()
            .url(OpenAICodexOAuth.TOKEN_ENDPOINT)
            .header("Accept", "application/json")
            .header("originator", OpenAICodexOAuth.ORIGINATOR)
            .header("User-Agent", defaultUserAgent())
            .post(form)
            .build()
        val response = try {
            client.newCall(request).await()
        } catch (e: IOException) {
            throw AuthException(
                "无法连接 OpenAI 登录服务（auth.openai.com）：${e.message ?: "网络错误"}，请检查网络后重试。",
                reloginRequired = false,
            )
        }
        response.use { resp ->
            val requestId = resp.header("x-request-id") ?: resp.header("cf-ray")
            val raw = resp.body.string()
            if (!resp.isSuccessful) {
                throw OpenAICodexOAuth.oauthErrorFromResponse(
                    status = resp.code,
                    body = raw,
                    requestId = requestId,
                    duringRefresh = false,
                )
            }
            val newTokens = OpenAICodexOAuth.parseTokenResponse(raw, nowSeconds)
            if (newTokens.refreshToken.isBlank()) {
                Log.w(TAG, "Token response did not include refresh_token; automatic refresh will be unavailable")
            }
            persistAndPublish(newTokens)
            _session.value ?: newTokens.toSessionInfo()
        }
    }

    private suspend fun persistAndPublish(newTokens: Tokens) = mutex.withLock {
        tokens = newTokens
        val saved = store.save(newTokens)
        if (!saved) {
            // 无法落盘时仍允许本次进程内使用，但重启后需要重新登录；明确告知用户。
            Log.w(TAG, "OpenAI account token could not be persisted securely")
        }
        _session.value = newTokens.toSessionInfo()
    }

    /**
     * 退出登录：立即清理本地 token，再尽力撤销服务器端 refresh token（失败不影响本地退出）。
     */
    suspend fun logout(client: OkHttpClient? = null) {
        val snapshot = tokens
        mutex.withLock { clearTokens() }
        val refreshToken = snapshot?.refreshToken?.takeIf { it.isNotBlank() } ?: return
        if (client == null) return
        withTimeoutOrNull(REVOKE_TIMEOUT_MS) {
            withContext(Dispatchers.IO) {
                runCatching {
                    val request = Request.Builder()
                        .url(OpenAICodexOAuth.REVOKE_ENDPOINT)
                        .header("Content-Type", "application/json")
                        .header("Accept", "application/json")
                        .header("User-Agent", defaultUserAgent())
                        .post(OpenAICodexOAuth.buildRevokeBody(refreshToken).toRequestBody(JSON_MEDIA_TYPE))
                        .build()
                    client.newCall(request).await().use { resp ->
                        if (!resp.isSuccessful) {
                            Log.w(TAG, "Token revoke returned HTTP ${resp.code}")
                        }
                    }
                }.onFailure { Log.w(TAG, "Best-effort token revoke failed: ${it.javaClass.simpleName}") }
            }
        }
    }

    /** 主动刷新（UI 手动刷新 / 测试）；未登录时抛 [AuthException]。 */
    suspend fun refreshNow(client: OkHttpClient): SessionInfo {
        accessToken(client, forceRefresh = true)
        return _session.value ?: throw AuthException(NOT_LOGGED_IN_MESSAGE, reloginRequired = true)
    }

    private fun defaultUserAgent(): String = OpenAICodexOAuth.codexUserAgent(
        platform = "Android ${android.os.Build.VERSION.RELEASE.orEmpty()}".trim(),
        architecture = android.os.Build.SUPPORTED_ABIS?.firstOrNull() ?: "unknown",
    )

    companion object {
        private const val TAG = "OpenAICodexAuth"
        private const val REVOKE_TIMEOUT_MS = 8_000L
        private val JSON_MEDIA_TYPE = "application/json".toMediaType()

        const val NOT_LOGGED_IN_MESSAGE =
            "尚未登录 ChatGPT 账号。请打开「设置 → 服务商 → OpenAI → ChatGPT 账号」登录后再使用账号模式。"

        @Volatile private var instance: OpenAICodexAuthManager? = null

        fun getInstance(context: Context): OpenAICodexAuthManager {
            instance?.let { return it }
            return synchronized(this) {
                instance ?: OpenAICodexAuthManager(context.applicationContext).also { instance = it }
            }
        }

        fun currentTimeSeconds(): Long = System.currentTimeMillis() / 1000L
    }
}
