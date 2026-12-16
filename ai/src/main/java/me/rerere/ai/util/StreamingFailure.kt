package me.rerere.ai.util

import kotlinx.serialization.json.Json
import okhttp3.Response
import java.io.IOException

/** 供应商可重试的 HTTP 状态码：限流、服务端错误，以及网关常见的超时/冲突。 */
val RETRYABLE_HTTP_CODES: Set<Int> = setOf(408, 409, 425, 429, 500, 502, 503, 504, 529)

/** 原始错误体（非 JSON / 解析失败）最多保留的字符数，避免把整页 HTML 塞进 UI 错误提示。 */
private const val MAX_ERROR_BODY_CHARS = 4_000

/**
 * 把 SSE 流式请求 `onFailure` 的参数统一转换为可分类的异常。
 *
 * OkHttp SSE 在非 2xx 时可能传入 `t = null`、普通 `IOException`，也可能是已经带状态码的
 * [HttpStatusException]；而错误体只能读取一次。旧实现在读到 JSON 错误体后直接
 * `parseErrorDetail()` 成普通 [HttpException]，导致 429/503 丢失状态码、Retry-After，
 * 上层无法自动重试。
 *
 * 规则：
 * - 响应存在且非成功：返回 [HttpStatusException]，保留状态码、Retry-After 与供应商 detail；
 *   若 `t` 已是 [HttpStatusException]，以它的 code 为准、Retry-After 以响应头优先，其次取它的值。
 * - 响应不存在或响应成功（解码失败/网络中断）：保留原始 `t`；`t == null` 时用 [fallback] 构造普通异常。
 *   这类失败不参与 HTTP 状态码重试分类，但仍可能作为 IOException 重试。
 */
fun resolveStreamingFailure(
    t: Throwable?,
    response: Response?,
    fallback: String = "Streaming request failed",
): Throwable {
    val tHttp = t as? HttpStatusException
    if (response != null && !response.isSuccessful) {
        val code = tHttp?.code ?: response.code
        // 错误体只读一次；已被消费/关闭时退回 t 的消息或通用 HTTP 文案
        val bodyRaw = runCatching { response.body?.string() }.getOrNull()
        val detail = bodyRaw?.takeIf { it.isNotBlank() }?.let { raw ->
            runCatching { Json.parseToJsonElement(raw).parseErrorDetail().message }
                .getOrNull()
                ?.takeIf { it.isNotBlank() }
                ?: raw.take(MAX_ERROR_BODY_CHARS)
        }
        val message = detail
            ?: tHttp?.message?.takeIf { it.isNotBlank() }
            ?: "HTTP $code"
        val retryAfterMillis = parseRetryAfterMillis(response.header("Retry-After"))
            ?: tHttp?.retryAfterMillis
        return HttpStatusException(
            code = code,
            message = message,
            retryAfterMillis = retryAfterMillis,
        )
    }
    if (t != null) return t
    return HttpException(fallback)
}

/** 沿 cause 链查找最近的 [HttpStatusException]（异常自身优先）。 */
fun Throwable.findHttpStatusException(): HttpStatusException? {
    var current: Throwable? = this
    val visited = HashSet<Throwable>()
    while (current != null && visited.add(current)) {
        if (current is HttpStatusException) return current
        current = current.cause
    }
    return null
}

/**
 * 是否属于可自动重试的供应商失败：IOException，或自身/cause 链中的 [HttpStatusException]
 * 状态码属于 [RETRYABLE_HTTP_CODES]。其它 4xx（如 400/401/403/404）不重试。
 */
fun Throwable.isRetryableProviderFailure(): Boolean {
    if (this is IOException) return true
    val http = findHttpStatusException() ?: return false
    return http.code in RETRYABLE_HTTP_CODES
}

/**
 * 取 cause 链中最近的 Retry-After（毫秒）：从异常自身开始向外找第一个带值的
 * [HttpStatusException.retryAfterMillis]。
 */
fun Throwable.retryAfterMillisFromChain(): Long? {
    var current: Throwable? = this
    val visited = HashSet<Throwable>()
    while (current != null && visited.add(current)) {
        if (current is HttpStatusException) {
            current.retryAfterMillis?.let { return it }
        }
        current = current.cause
    }
    return null
}
