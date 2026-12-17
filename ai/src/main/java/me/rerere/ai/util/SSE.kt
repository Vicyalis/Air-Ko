package me.rerere.ai.util

import me.rerere.ai.util.HttpStatusException

import okhttp3.Call
import okhttp3.Callback
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody
import okhttp3.internal.stripBody
import okhttp3.sse.EventSource
import okhttp3.sse.EventSourceListener
import okhttp3.sse.internal.ServerSentEventReader
import java.io.IOException

class SSEEventSource(
    private val request: Request,
    private val listener: EventSourceListener,
    /**
     * 是否允许响应缺少 Content-Type。默认 false（按 SSE 规范必须是 text/event-stream）；
     * OpenAI Codex 账号后端当前返回 200 + SSE 正文却不带 Content-Type，账号模式需要打开。
     */
    private val allowMissingContentType: Boolean = false,
) : EventSource,
    ServerSentEventReader.Callback,
    Callback {
    private var call: Call? = null

    @Volatile
    private var canceled = false

    fun connect(callFactory: Call.Factory) {
        call =
            callFactory.newCall(request).apply {
                enqueue(this@SSEEventSource)
            }
    }

    override fun onResponse(
        call: Call,
        response: Response,
    ) {
        processResponse(response)
    }

    fun processResponse(response: Response) {
        response.use {
            if (!response.isSuccessful) {
                listener.onFailure(
                    this,
                    HttpStatusException.from(
                        response,
                        "Failed to get response: ${response.code} ${response.body?.string()}",
                    ),
                    response,
                )
                return
            }

            val body = response.body

            if (!body.isEventStream(allowMissingContentType)) {
                listener.onFailure(
                    this,
                    IllegalStateException("Invalid content-type: ${body.contentType()}"),
                    response,
                )
                return
            }

            // This is a long-lived response. Cancel full-call timeouts.
            call?.timeout()?.cancel()

            // Replace the body with a stripped one so the callbacks can't see real data.
            val response = response.stripBody()

            val reader = ServerSentEventReader(body.source(), this)
            try {
                if (!canceled) {
                    listener.onOpen(this, response)
                    while (!canceled && reader.processNextEvent()) {
                    }
                }
            } catch (e: Exception) {
                val exception =
                    when {
                        canceled -> IOException("canceled", e)
                        else -> e
                    }
                listener.onFailure(this, exception, response)
                return
            }
            if (canceled) {
                listener.onFailure(this, IOException("canceled"), response)
            } else {
                listener.onClosed(this)
            }
        }
    }

    private fun ResponseBody.isEventStream(allowMissing: Boolean): Boolean {
        // 缺少 Content-Type：仅在显式允许时按 SSE 处理（Codex 账号后端实测为无头 SSE）。
        val contentType = contentType() ?: return allowMissing
        return contentType.type == "text" && contentType.subtype == "event-stream"
    }

    override fun onFailure(
        call: Call,
        e: IOException,
    ) {
        listener.onFailure(this, e, null)
    }

    override fun request(): Request = request

    override fun cancel() {
        canceled = true
        call?.cancel()
    }

    override fun onEvent(
        id: String?,
        type: String?,
        data: String,
    ) {
        listener.onEvent(this, id, type, data)
    }

    override fun onRetryChange(timeMs: Long) {
        // Ignored. We do not auto-retry.
    }

    companion object {
        fun factory(
            callFactory: Call.Factory,
            allowMissingContentType: Boolean = false,
        ) = EventSource.Factory { request, listener ->
            val actualRequest =
                if (request.header("Accept") == null) {
                    request.newBuilder().addHeader("Accept", "text/event-stream").build()
                } else {
                    request
                }

            SSEEventSource(actualRequest, listener, allowMissingContentType).apply {
                connect(callFactory)
            }
        }
    }
}
