package me.rerere.ai.provider.providers.openai

import android.content.Context
import android.os.Build
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.channels.onFailure
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import me.rerere.ai.core.MessageRole
import me.rerere.ai.provider.ModelAbility
import me.rerere.ai.provider.ProviderSetting
import me.rerere.ai.provider.TextGenerationParams
import me.rerere.ai.provider.TextGenerationResult
import me.rerere.ai.provider.providers.openai.OpenAICodexOAuth.AuthException
import me.rerere.ai.provider.stream.SseEvent
import me.rerere.ai.ui.StreamChunk
import me.rerere.ai.ui.StreamChunkHandler
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.util.HttpStatusException
import me.rerere.ai.util.findHttpStatusException
import me.rerere.ai.util.json
import me.rerere.ai.util.mergeCustomHeaders
import me.rerere.ai.util.SSEEventSource
import me.rerere.ai.util.resolveStreamingFailure
import me.rerere.common.http.await
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.sse.EventSource
import okhttp3.sse.EventSourceListener

private const val TAG = "CodexAccountAPI"

/**
 * ChatGPT 账号（Codex OAuth）模式下的文本生成实现。
 *
 * 与 API Key 模式的区别：
 * - 固定请求 `https://chatgpt.com/backend-api/codex/responses`（忽略 provider 的 baseUrl /
 *   responsesPath / apiKey）；
 * - 使用 OAuth access token：`Authorization: Bearer ...` + `chatgpt-account-id`（如有）；
 * - 附带 Codex CLI 身份头：`originator: codex_cli_rs`、`User-Agent: codex_cli_rs/<version> ...`、
 *   `version: <version>`；
 * - 仅支持流式 Responses（`stream=true`, `store=false`，`include=["reasoning.encrypted_content"]`），
 *   非流式 [generateText] 通过聚合 SSE 流实现；
 * - access token 到期前自动刷新；请求被 401 拒绝时强制刷新并重试一次。
 *
 * 研究依据：openai/codex main（2026-12，rust-v0.178.0）的 `codex-rs/core/src/client.rs`、
 * `codex-rs/model-provider/src/auth.rs`、`codex-rs/http-client/src/openai_headers.rs` 与
 * `codex-rs/codex-api/src/...`。未在真实 ChatGPT 账号上验证；见 README/任务报告中的边界说明。
 */
class CodexAccountAPI(
    /** 已去除日志拦截器的 OkHttpClient：不能把 Bearer token 写进请求日志。 */
    private val client: OkHttpClient,
    context: Context?,
) : OpenAIImpl {
    private val appContext = context?.applicationContext
    private val responseAPI = ResponseAPI(client = client)

    private val userAgent: String = OpenAICodexOAuth.codexUserAgent(
        platform = "Android ${Build.VERSION.RELEASE.orEmpty()}".trim(),
        architecture = Build.SUPPORTED_ABIS?.firstOrNull() ?: "unknown",
    )

    override suspend fun generateText(
        providerSetting: ProviderSetting.OpenAI,
        messages: List<UIMessage>,
        params: TextGenerationParams,
    ): TextGenerationResult {
        // Codex 后端只保证支持流式 Responses；非流式调用聚合同一个 SSE 流，避免发出 stream=false。
        val handler = StreamChunkHandler(params.model)
        var accumulated = listOf(
            UIMessage(role = MessageRole.ASSISTANT, parts = emptyList())
        )
        var finish: StreamChunk.Finish? = null
        streamText(providerSetting, messages, params).collect { chunk ->
            if (chunk is StreamChunk.Finish) finish = chunk
            accumulated = handler.handle(accumulated, chunk)
        }
        val message = accumulated.last()
        return TextGenerationResult(
            id = finish?.responseId.orEmpty(),
            model = finish?.model?.takeIf { it.isNotBlank() } ?: params.model.modelId,
            message = message,
            finishReason = finish?.finishReason,
            usage = message.usage,
        )
    }

    override suspend fun streamText(
        providerSetting: ProviderSetting.OpenAI,
        messages: List<UIMessage>,
        params: TextGenerationParams,
    ): Flow<StreamChunk> = flow {
        val context = appContext
            ?: throw AuthException("OpenAI 账号模式需要 Android 应用上下文，当前无法使用。", reloginRequired = true)
        val manager = OpenAICodexAuthManager.getInstance(context)
        var access = manager.accessToken(client)
        var attempt = 0
        while (true) {
            val request = buildRequest(providerSetting, messages, params, access)
            try {
                emitAll(streamOnce(request))
                return@flow
            } catch (e: Throwable) {
                val http = e.findHttpStatusException()
                if (http?.code == 401 && attempt == 0) {
                    // access token 可能刚被服务端判定失效：强制刷新（并发请求已刷新时直接复用新 token）后重试一次。
                    attempt++
                    try {
                        access = manager.accessToken(client, rejectedAccessToken = access.accessToken)
                    } catch (auth: AuthException) {
                        throw auth
                    }
                    continue
                }
                if (http != null) {
                    throw mapCodexHttpError(http) ?: e
                }
                throw e
            }
        }
    }.flowOn(Dispatchers.IO)

    private fun buildRequest(
        providerSetting: ProviderSetting.OpenAI,
        messages: List<UIMessage>,
        params: TextGenerationParams,
        access: OpenAICodexAuthManager.AccessToken,
    ): Request {
        // 账号模式固定走 Codex 后端：baseUrl / responsesPath / apiKey 均不参与。
        val codexSetting = providerSetting.copy(baseUrl = OpenAICodexOAuth.CODEX_BASE_URL)
        val sanitizedParams = params.copy(
            temperature = null,
            topP = null,
            maxTokens = null,
            customBody = emptyList(),
        )
        val baseBody = responseAPI.buildRequestBody(
            providerSetting = codexSetting,
            messages = messages,
            params = sanitizedParams,
            stream = true,
        )
        val customBody: JsonObject? = if (params.customBody.isEmpty()) null else buildJsonObject {
            params.customBody.forEach { body ->
                if (body.key.isNotBlank()) put(body.key, body.value)
            }
        }
        val hasFunctionTools = params.model.abilities.contains(ModelAbility.TOOL) && params.tools.isNotEmpty()
        val body = OpenAICodexOAuth.shapeCodexRequestBody(
            baseBody = baseBody,
            sessionId = params.sessionId,
            hasFunctionTools = hasFunctionTools,
            customBody = customBody,
        )

        val builder = Request.Builder()
            .url(OpenAICodexOAuth.CODEX_RESPONSES_URL)
            .headers(
                OpenAICodexOAuth.buildCodexRequestHeaders(
                    accessToken = access.accessToken,
                    accountId = access.accountId,
                    sessionId = params.sessionId,
                    userAgent = userAgent,
                    customHeaders = providerSetting.mergeCustomHeaders(params.customHeaders),
                )
            )
            .post(json.encodeToString(body).toRequestBody(JSON_MEDIA_TYPE))
        return builder.build()
    }

    private fun streamOnce(request: Request): Flow<StreamChunk> = callbackFlow {
        val decoder = ResponseApiStreamDecoder()

        fun sendChunks(chunks: Iterable<StreamChunk>) {
            chunks.forEach { chunk ->
                trySend(chunk).onFailure { e ->
                    Log.w(TAG, "onEvent: chunk dropped (${e?.message})")
                }
            }
        }

        val listener = object : EventSourceListener() {
            override fun onEvent(
                eventSource: EventSource,
                id: String?,
                type: String?,
                data: String,
            ) {
                try {
                    val result = decoder.accept(SseEvent(id = id, event = type, data = data))
                    sendChunks(result.chunks)
                    if (result.completed) close()
                } catch (e: Throwable) {
                    close(e)
                }
            }

            override fun onFailure(eventSource: EventSource, t: Throwable?, response: Response?) {
                // 不打印 response body/headers，避免泄露账号 token 或账号标识。
                Log.w(TAG, "Codex stream failure: ${t?.javaClass?.simpleName ?: "HTTP ${response?.code}"}")
                close(resolveStreamingFailure(t, response))
            }

            override fun onClosed(eventSource: EventSource) {
                sendChunks(decoder.onClosed())
                close()
            }
        }

        // 不用 okhttp-sse 的严格工厂：Codex 账号后端实测返回 200 + `event: ...` SSE 正文，
        // 但响应头没有 Content-Type（okhttp-sse 会直接抛 Invalid content-type: null）。
        // SSEEventSource 仅在显式允许时接受「缺少 Content-Type」，其余仍按 text/event-stream 校验。
        val eventSource = SSEEventSource.factory(client, allowMissingContentType = true)
            .newEventSource(request, listener)
        awaitClose { eventSource.cancel() }
    }.buffer(Channel.UNLIMITED)

    /**
     * 把常见的账号模式 HTTP 错误翻译成可执行的中文提示，同时保留状态码/Retry-After 供上层重试策略使用。
     * 429/5xx 原样抛出（属于可重试错误），不在这里包装。
     */
    private fun mapCodexHttpError(error: HttpStatusException): HttpStatusException? {
        val detail = error.message.orEmpty().trim().take(400)
        val hint = when (error.code) {
            401 -> "ChatGPT 账号认证失败：登录可能已失效，请在「设置 → 服务商 → OpenAI → ChatGPT 账号」重新登录"
            403 -> "OpenAI 拒绝了该账号请求：可能是套餐不支持该模型、账号无权限或触发风控"
            404 -> "模型或接口不存在：请确认模型 ID 属于 ChatGPT/Codex 后端（或账号套餐允许的模型）"
            400 -> "ChatGPT 后端拒绝了请求：请确认模型 ID 适用于账号模式，且未使用后端不支持的参数"
            else -> return null
        }
        val serviceMessage = if (detail.isNotBlank() && !detail.equals("HTTP ${error.code}", ignoreCase = true)) {
            "；服务端信息：$detail"
        } else {
            ""
        }
        return HttpStatusException(
            code = error.code,
            message = "$hint（HTTP ${error.code}）$serviceMessage",
            retryAfterMillis = error.retryAfterMillis,
        )
    }

    private companion object {
        val JSON_MEDIA_TYPE = "application/json".toMediaType()
    }
}
