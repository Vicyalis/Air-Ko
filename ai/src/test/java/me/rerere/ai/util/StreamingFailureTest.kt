package me.rerere.ai.util

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class StreamingFailureTest {
    private fun response(code: Int, body: String, retryAfter: String? = null): Response {
        val builder = Response.Builder()
            .request(Request.Builder().url("https://example.com/v1/chat/completions").build())
            .protocol(Protocol.HTTP_1_1)
            .code(code)
            .message("test")
            .body(body.toResponseBody("application/json".toMediaType()))
        if (retryAfter != null) builder.header("Retry-After", retryAfter)
        return builder.build()
    }

    private fun httpException(code: Int, body: String, retryAfter: String? = null): HttpStatusException {
        val resolved = resolveStreamingFailure(null, response(code, body, retryAfter))
        assertTrue("expected HttpStatusException but was $resolved", resolved is HttpStatusException)
        return resolved as HttpStatusException
    }

    @Test
    fun `429 json body keeps status retry-after and vendor detail`() {
        val error = httpException(429, """{"error":{"message":"rate limit exceeded"}}""", "2")

        assertEquals(429, error.code)
        assertEquals(2_000L, error.retryAfterMillis)
        assertNotNull(error.message)
        assertTrue(error.message!!.contains("rate limit exceeded"))
        assertTrue(error.isRetryableProviderFailure())
    }

    @Test
    fun `503 json body keeps status retry-after and is retryable`() {
        val error = httpException(503, """{"error":{"message":"model overloaded"}}""", "3")

        assertEquals(503, error.code)
        assertEquals(3_000L, error.retryAfterMillis)
        assertTrue(error.message!!.contains("model overloaded"))
        assertTrue(error.isRetryableProviderFailure())
    }

    @Test
    fun `400 is not retryable`() {
        val error = httpException(400, """{"error":{"message":"bad request"}}""")

        assertEquals(400, error.code)
        assertNull(error.retryAfterMillis)
        assertTrue(error.message!!.contains("bad request"))
        assertFalse(error.isRetryableProviderFailure())
    }

    @Test
    fun `null throwable with non json error body still keeps http status`() {
        val resolved = resolveStreamingFailure(null, response(502, "<html>bad gateway</html>", "1"))

        val error = resolved as HttpStatusException
        assertEquals(502, error.code)
        assertEquals(1_000L, error.retryAfterMillis)
        assertTrue(error.message!!.contains("bad gateway"))
        assertTrue(error.isRetryableProviderFailure())
    }

    @Test
    fun `io exception with error response is reclassified as http status exception`() {
        val t = IOException("unexpected end of stream")
        val resolved = resolveStreamingFailure(t, response(429, """{"error":"slow down"}""", "2"))

        val error = resolved as HttpStatusException
        assertEquals(429, error.code)
        assertEquals(2_000L, error.retryAfterMillis)
        assertEquals("slow down", error.message)
        assertTrue(error.isRetryableProviderFailure())
    }

    @Test
    fun `existing http status exception keeps code and retry after when body is already consumed`() {
        val raw = response(429, """{"error":{"message":"rate limit"}}""", retryAfter = null)
        // 模拟 SSE 包装层已读过 body 并把带 Retry-After 的 HttpStatusException 传给 onFailure
        raw.body.string()
        val t = HttpStatusException(code = 429, message = "Failed to get response: 429 rate limit", retryAfterMillis = 1_500L)

        val error = resolveStreamingFailure(t, raw) as HttpStatusException

        assertEquals(429, error.code)
        assertEquals(1_500L, error.retryAfterMillis)
        assertTrue(error.message!!.contains("rate limit"))
        assertTrue(error.isRetryableProviderFailure())
    }

    @Test
    fun `response header retry-after takes precedence over throwable value`() {
        val t = HttpStatusException(code = 429, message = "previous", retryAfterMillis = 1_000L)
        val raw = response(429, """{"error":"rate limit"}""", retryAfter = "4")

        val error = resolveStreamingFailure(t, raw) as HttpStatusException

        assertEquals(4_000L, error.retryAfterMillis)
    }

    @Test
    fun `non-http failure keeps original throwable`() {
        val t = IOException("connection reset")

        assertSame(t, resolveStreamingFailure(t, null))
        assertSame(t, resolveStreamingFailure(t, response(200, "{}")))
    }

    @Test
    fun `missing throwable and response falls back to plain http exception`() {
        val error = resolveStreamingFailure(null, null, fallback = "Stream failed")
        assertTrue(error is HttpException)
        assertEquals("Stream failed", error.message)
        assertFalse(error.isRetryableProviderFailure())
    }

    @Test
    fun `retry classification walks the cause chain`() {
        val rateLimited = RuntimeException("wrapped", HttpStatusException(429, "rate limit", 2_000L))
        val overloaded = RuntimeException("outer", IllegalStateException("mid", HttpStatusException(503, "busy")))
        val badRequest = RuntimeException("wrapped", HttpStatusException(400, "bad request"))

        assertTrue(rateLimited.isRetryableProviderFailure())
        assertTrue(overloaded.isRetryableProviderFailure())
        assertFalse(badRequest.isRetryableProviderFailure())
        assertTrue(IOException("timeout").isRetryableProviderFailure())
        assertFalse(IllegalStateException("parse error").isRetryableProviderFailure())
    }

    @Test
    fun `retry after is read from the nearest http status exception in the cause chain`() {
        val nested = HttpStatusException(503, "busy", 5_000L)

        val outerWithValue = HttpStatusException(429, "rate limit", 1_000L).apply { initCause(nested) }
        assertEquals(1_000L, outerWithValue.retryAfterMillisFromChain())

        val outerWithoutValue = HttpStatusException(429, "rate limit").apply { initCause(nested) }
        assertEquals(5_000L, outerWithoutValue.retryAfterMillisFromChain())

        val wrapped = RuntimeException("wrapped", nested)
        assertEquals(5_000L, wrapped.retryAfterMillisFromChain())
        assertNull(IllegalStateException("no status").retryAfterMillisFromChain())
    }

    @Test
    fun `retryable status codes cover rate limit and server errors but not client errors`() {
        assertTrue(429 in RETRYABLE_HTTP_CODES)
        assertTrue(503 in RETRYABLE_HTTP_CODES)
        assertTrue(500 in RETRYABLE_HTTP_CODES)
        assertFalse(400 in RETRYABLE_HTTP_CODES)
        assertFalse(401 in RETRYABLE_HTTP_CODES)
        assertFalse(403 in RETRYABLE_HTTP_CODES)
        assertFalse(404 in RETRYABLE_HTTP_CODES)
    }
}
