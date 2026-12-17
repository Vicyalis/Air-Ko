package me.rerere.rikkahub.data.ai.openai

import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import me.rerere.ai.provider.providers.openai.OpenAICodexAuthManager
import me.rerere.ai.provider.providers.openai.OpenAICodexOAuth
import me.rerere.ai.provider.providers.openai.OpenAICodexOAuth.AuthException
import me.rerere.ai.provider.providers.openai.OpenAICodexOAuth.SessionInfo
import me.rerere.oauth.CustomTabsOAuthAuthorizationLauncher
import me.rerere.oauth.OAuthAuthorizationLauncher
import me.rerere.oauth.OAuthCallback
import me.rerere.oauth.OAuthLoopbackCallbackServer
import me.rerere.oauth.OAuthLoopbackCallbackSession
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit
import kotlin.time.Duration.Companion.minutes

/**
 * app 层的 ChatGPT 账号登录编排。
 *
 * 流程（Authorization Code + PKCE）：
 * 1. 生成 PKCE verifier/challenge 与 state；
 * 2. 启动 localhost 临时回调服务器：优先 1455，占用时回退 1457（Codex CLI 注册的端口）；
 * 3. Custom Tabs 打开 `https://auth.openai.com/oauth/authorize`；
 * 4. 等待浏览器重定向到 `http://localhost:{port}/auth/callback?code=...&state=...`；
 * 5. 校验 state 后，用授权码 + verifier 调 `https://auth.openai.com/oauth/token` 换 token；
 * 6. 令牌交给 [OpenAICodexAuthManager] 用 Android Keystore 加密保存，后续自动刷新。
 *
 * 浏览器授权期间复用 `:oauth` 模块的 [OAuthLoopbackCallbackServer]（前台服务保活 + 回环回调）。
 * 未用真实 ChatGPT 账号做过端到端验证；授权码/令牌交换逻辑依赖 OpenAI 服务端实际返回。
 */
class OpenAIAuthRepository(
    context: Context,
    baseHttpClient: OkHttpClient,
    private val authorizationLauncher: OAuthAuthorizationLauncher = CustomTabsOAuthAuthorizationLauncher,
) {
    private val appContext = context.applicationContext
    private val manager = OpenAICodexAuthManager.getInstance(appContext)

    /**
     * 登录/刷新/撤销用的 HTTP 客户端：从应用共享客户端派生，但清掉日志类拦截器，避免令牌进入
     * logcat/请求日志；保留共享客户端的代理/证书配置。短超时避免 OAuth 端点异常时长时间卡住。
     */
    private val authHttpClient: OkHttpClient = baseHttpClient.newBuilder().apply {
        interceptors().clear()
        networkInterceptors().clear()
        callTimeout(60, TimeUnit.SECONDS)
        connectTimeout(20, TimeUnit.SECONDS)
        readTimeout(60, TimeUnit.SECONDS)
        writeTimeout(60, TimeUnit.SECONDS)
    }.build()

    /** 当前登录会话；null 表示未登录。刷新令牌后过期时间会随之更新。 */
    val session: StateFlow<SessionInfo?> = manager.session

    private val loginLock = Mutex()

    /**
     * 发起一次完整登录（打开浏览器并等待回调 + 换 token）。
     *
     * 登录中再次调用会直接失败；用户取消协程时通过 finally 关闭回调会话并停止前台服务。
     * 返回值是 Result：失败时 [Result.exceptionOrNull] 的 message 可直接展示。
     */
    suspend fun login(context: Context): Result<SessionInfo> {
        if (!loginLock.tryLock()) {
            return Result.failure(AuthException("正在登录 ChatGPT 账号，请稍候；如需重新开始请先取消当前登录。"))
        }
        return try {
            Result.success(loginInternal(context))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        } finally {
            loginLock.unlock()
        }
    }

    private suspend fun loginInternal(context: Context): SessionInfo = withContext(Dispatchers.IO) {
        val pkce = OpenAICodexOAuth.generatePkce()
        val state = OpenAICodexOAuth.generateState()

        var opened: OpenedLoopback? = null
        var lastOpenError: Throwable? = null
        for (port in OpenAICodexOAuth.callbackPorts) {
            val server = OAuthLoopbackCallbackServer(
                port = port,
                callbackPath = OpenAICodexOAuth.CALLBACK_PATH,
            )
            try {
                opened = OpenedLoopback(server, server.openSession(context, state))
                break
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                lastOpenError = e
            }
        }
        val loopback = opened ?: throw AuthException(
            "无法启动本地 OAuth 回调服务（端口 ${OpenAICodexOAuth.callbackPorts.joinToString("/")} 不可用：" +
                "${lastOpenError?.message ?: lastOpenError?.javaClass?.simpleName ?: "未知错误"}）。" +
                "请检查是否有其他应用占用这些端口，或通知权限/后台限制阻止了前台服务后重试。",
            reloginRequired = false,
        )
        val callbackSession = loopback.session

        try {
            val redirectUri = callbackSession.redirectUri
            if (!redirectUri.startsWith("http://localhost:") ||
                !redirectUri.endsWith(OpenAICodexOAuth.CALLBACK_PATH)
            ) {
                throw AuthException("OAuth 回调地址异常（$redirectUri），已中止登录。")
            }
            val authorizeUrl = OpenAICodexOAuth.buildAuthorizeUrl(
                redirectUri = redirectUri,
                pkce = pkce,
                state = state,
            )
            // Custom Tabs 必须在主线程启动。
            withContext(Dispatchers.Main) {
                authorizationLauncher.launch(context, authorizeUrl)
            }

            val callback: OAuthCallback = callbackSession.awaitCallback(LOGIN_TIMEOUT)
                ?: throw AuthException(
                    "登录超时：${LOGIN_TIMEOUT.inWholeMinutes} 分钟内没有收到 OpenAI 授权回调。" +
                        "请重新点击登录；若浏览器提示 localhost 无法连接，请确认没有其他应用占用端口 1455/1457。",
                    reloginRequired = false,
                )
            if (callback.state != state) {
                throw AuthException("OAuth state 校验失败（可能收到过期回调），请重新登录。")
            }
            callback.error?.let { error ->
                throw OpenAICodexOAuth.authorizationCallbackError(error, callback.errorDescription)
            }
            val code = callback.code?.takeIf { it.isNotBlank() }
                ?: throw AuthException("OpenAI 授权回调没有返回授权码，请重新登录。")

            manager.exchangeAuthorizationCode(
                client = authHttpClient,
                code = code,
                codeVerifier = pkce.verifier,
                redirectUri = redirectUri,
            )
        } finally {
            withContext(NonCancellable) {
                runCatching { callbackSession.close() }
            }
        }
    }

    /** 退出登录：清理本机加密令牌，并尽力撤销 refresh token。 */
    suspend fun logout() {
        try {
            manager.logout(authHttpClient)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // 本地令牌已清除；撤销失败不阻塞退出。
        }
    }

    /** 手动强制刷新令牌（正常情况下请求前会自动刷新）。 */
    suspend fun refreshNow(): Result<SessionInfo> = try {
        Result.success(manager.refreshNow(authHttpClient))
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Result.failure(e)
    }

    private data class OpenedLoopback(
        val server: OAuthLoopbackCallbackServer,
        val session: OAuthLoopbackCallbackSession,
    )

    private companion object {
        val LOGIN_TIMEOUT = 5.minutes
    }
}
