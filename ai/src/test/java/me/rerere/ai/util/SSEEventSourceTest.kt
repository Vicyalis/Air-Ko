package me.rerere.ai.util

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okhttp3.sse.EventSource
import okhttp3.sse.EventSourceListener
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Codex 账号后端实测返回 200 + SSE 正文但**没有 Content-Type**；okhttp-sse 会直接报
 * `Invalid content-type: null`。SSEEventSource 的 allowMissingContentType 必须只对
 * 「缺失 Content-Type」放行，显式的非 SSE 类型仍要拒绝。
 */
class SSEEventSourceTest {
    private val request = Request.Builder().url("https://example.test/responses").build()

    private class RecordingListener : EventSourceListener() {
        val events = mutableListOf<Triple<String?, String?, String>>()
        var failure: Throwable? = null
        var failedResponse: Response? = null
        var closed = false

        override fun onEvent(eventSource: EventSource, id: String?, type: String?, data: String) {
            events.add(Triple(id, type, data))
        }

        override fun onFailure(eventSource: EventSource, t: Throwable?, response: Response?) {
            failure = t
            failedResponse = response
        }

        override fun onClosed(eventSource: EventSource) {
            closed = true
        }
    }

    // 注意：SSE 以空行结束一个事件，最后一个事件后也要有空行，否则 reader 不会派发它。
    private val body = listOf(
        "event: response.created",
        "data: {\"type\":\"response.created\"}",
        "",
        "event: response.output_text.delta",
        "data: {\"type\":\"response.output_text.delta\",\"delta\":\"hi\"}",
        "",
        "",
    ).joinToString("\n")

    private fun response(contentType: String?): Response {
        val builder = Response.Builder()
            .request(request)
            .protocol(Protocol.HTTP_1_1)
            .code(200)
            .message("OK")
        if (contentType != null) builder.header("Content-Type", contentType)
        return builder.body(body.toResponseBody(contentType?.toMediaType())).build()
    }

    private fun run(contentType: String?, allowMissing: Boolean): RecordingListener {
        val listener = RecordingListener()
        SSEEventSource(request, listener, allowMissingContentType = allowMissing).processResponse(response(contentType))
        return listener
    }

    @Test
    fun missingContentTypeIsAcceptedWhenExplicitlyAllowed() {
        val listener = run(contentType = null, allowMissing = true)
        assertNull("lenient mode must not fail on missing Content-Type: ${listener.failure}", listener.failure)
        assertTrue(listener.closed)
        assertEquals(2, listener.events.size)
        assertEquals("response.created", listener.events[0].second)
        assertEquals("""{"type":"response.created"}""", listener.events[0].third)
        assertEquals("response.output_text.delta", listener.events[1].second)
        assertTrue(listener.events[1].third.contains("hi"))
    }

    @Test
    fun missingContentTypeIsRejectedByDefault() {
        val listener = run(contentType = null, allowMissing = false)
        val failure = listener.failure
        assertTrue("expected IllegalStateException, got $failure", failure is IllegalStateException)
        assertEquals("Invalid content-type: null", failure?.message)
        assertTrue(listener.events.isEmpty())
    }

    @Test
    fun explicitNonSseContentTypeIsStillRejectedInLenientMode() {
        val listener = run(contentType = "application/json", allowMissing = true)
        val failure = listener.failure
        assertTrue("expected IllegalStateException, got $failure", failure is IllegalStateException)
        assertTrue(failure?.message.orEmpty().startsWith("Invalid content-type: application/json"))
        assertTrue(listener.events.isEmpty())
    }

    @Test
    fun standardEventStreamStillWorks() {
        val listener = run(contentType = "text/event-stream; charset=utf-8", allowMissing = true)
        assertNull(listener.failure)
        assertEquals(listener.events.size, 2)
        assertTrue(listener.closed)
    }
}
