package me.rerere.ai.util

import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter

/** 带 HTTP 状态码的供应商错误：用于区分「可重试的限流/服务端错误」和普通失败。 */
class HttpStatusException(
    val code: Int,
    message: String,
    /** 供应商要求的最早重试时间（毫秒，来自 Retry-After），没有则为 null */
    val retryAfterMillis: Long? = null,
) : RuntimeException(message) {
    companion object {
        fun from(response: okhttp3.Response, message: String): HttpStatusException =
            HttpStatusException(
                code = response.code,
                message = message,
                retryAfterMillis = parseRetryAfterMillis(response.header("Retry-After")),
            )
    }
}

/**
 * Retry-After 支持两种格式：秒数（delta-seconds）与 HTTP-date（RFC 1123）。
 * 解析失败或为负/过大时返回 null，让调用方退化为指数退避。
 */
fun parseRetryAfterMillis(value: String?): Long? {
    val raw = value?.trim().orEmpty()
    if (raw.isEmpty()) return null
    raw.toLongOrNull()?.let { seconds ->
        if (seconds < 0) return null
        return (seconds * 1000L).coerceAtMost(MAX_RETRY_AFTER_MS)
    }
    return runCatching {
        val target = ZonedDateTime.parse(raw, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant()
        val millis = target.toEpochMilli() - System.currentTimeMillis()
        millis.coerceIn(0L, MAX_RETRY_AFTER_MS)
    }.getOrNull()
}

const val MAX_RETRY_AFTER_MS = 60_000L
