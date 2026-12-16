package me.rerere.rikkahub.ui.pages.call

import android.content.Context
import android.os.SystemClock
import android.util.Base64
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import me.rerere.ai.core.MessageRole
import me.rerere.ai.ui.UIMessagePart
import me.rerere.asr.ASRController
import me.rerere.asr.ASRProviderSetting
import me.rerere.asr.ASRStatus
import me.rerere.rikkahub.agentcontrol.AgentControlHub
import me.rerere.rikkahub.agentcontrol.AgentControlService
import me.rerere.rikkahub.data.datastore.SettingsStore
import me.rerere.rikkahub.data.datastore.getSelectedASRProvider
import me.rerere.rikkahub.data.datastore.getSelectedTTSProvider
import me.rerere.rikkahub.data.model.getAssistantOf
import me.rerere.rikkahub.data.model.getChatModelOf
import me.rerere.rikkahub.service.ChatError
import me.rerere.rikkahub.service.ChatService
import me.rerere.tts.controller.TtsController
import me.rerere.tts.provider.TTSManager
import okhttp3.OkHttpClient
import kotlin.uuid.Uuid

private const val CONNECT_TIMEOUT_MS = 15_000L
private const val MAX_LISTENING_MS = 180_000L
private const val FINAL_TRANSCRIPT_TIMEOUT_MS = 15_000L
private const val USER_MESSAGE_TIMEOUT_MS = 20_000L
private const val REPLY_TIMEOUT_MS = 180_000L
private const val TTS_START_WAIT_MS = 800L
private const val TTS_MAX_WAIT_MS = 180_000L
private const val ECHO_TAIL_MS = 300L
private const val FRAME_WAIT_MS = 2_000L

private class RealtimeCallException(message: String) : Exception(message)

private enum class SendWait { WAITING, SENT, PAUSED, DROPPED }

private data class ReplyProgress(
    val replyText: String,
    val jobFinished: Boolean,
    val queuePaused: Boolean,
    val pendingTools: Boolean,
)

private data class CallConfig(
    val asrProvider: ASRProviderSetting,
    val onlyQuoted: Boolean,
    val onlyOutsideBrackets: Boolean,
)

/**
 * Drives one realtime call until the user hangs up or an unrecoverable turn error happens.
 *
 * Loop (half duplex, echo-safe): stream ASR -> final transcript -> optional camera snapshot ->
 * send as a normal user message through [ChatService] -> stream the assistant reply into the UI
 * and sentence-level TTS -> wait for playback to finish -> listen again.
 *
 * The microphone is never open while TTS is playing, so the reply cannot be fed back into ASR.
 * This also means there is no true barge-in: tapping mute (or hanging up) is the way to interrupt.
 */
class RealtimeCallSession(
    context: Context,
    private val conversationId: Uuid,
    private val video: Boolean,
    private val chatService: ChatService,
    private val settingsStore: SettingsStore,
    private val ttsManager: TTSManager,
    private val httpClient: OkHttpClient,
    private val captureFrame: () -> ByteArray?,
    private val isCameraEnabled: () -> Boolean,
) {
    private val appContext = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val _state = MutableStateFlow(RealtimeCallState())
    val state: StateFlow<RealtimeCallState> = _state.asStateFlow()

    private var runJob: Job? = null
    private var tts: TtsController? = null
    private var referenceHeld = false
    private var micReportedActive = false
    private var disposed = false

    fun start() {
        if (disposed || runJob?.isActive == true) return
        _state.update {
            if (it.startedAtMillis == 0L) it.copy(startedAtMillis = System.currentTimeMillis()) else it
        }
        launchRun()
    }

    fun retry() {
        if (disposed) return
        if (runJob?.isActive == true) {
            // The failed run may still be unwinding its finally block; restart right after it.
            val previous = runJob
            scope.launch {
                previous?.join()
                if (!disposed && runJob?.isActive != true) {
                    resetForRetry()
                    launchRun()
                }
            }
            return
        }
        resetForRetry()
        launchRun()
    }

    private fun resetForRetry() {
        _state.update {
            it.copy(
                phase = RealtimeCallPhase.Connecting,
                error = null,
                liveTranscript = "",
                streamingReply = "",
                amplitudes = emptyList(),
            )
        }
    }

    private fun launchRun() {
        RealtimeCallRuntime.markStarted(conversationId)
        runJob = scope.launch { runCall() }
    }

    fun setMuted(muted: Boolean) {
        if (disposed) return
        _state.update { it.copy(muted = muted) }
        // Muting releases the "microphone in use" indicator immediately; unmuting re-arms it at
        // the top of the next listen cycle.
        if (muted) setMicReportedActive(false)
    }

    fun toggleMute() = setMuted(!_state.value.muted)

    /** Ends the call permanently, releasing ASR, TTS, conversation reference and hub flags. */
    fun end() {
        if (disposed) return
        disposed = true
        runJob?.cancel()
        setMicReportedActive(false)
        runCatching { tts?.stop() }
        runCatching { tts?.dispose() }
        tts = null
        releaseConversationReference()
        RealtimeCallRuntime.markEnded(conversationId)
        scope.cancel()
        _state.update {
            it.copy(
                phase = RealtimeCallPhase.Ended,
                error = null,
                liveTranscript = "",
                streamingReply = "",
                amplitudes = emptyList(),
            )
        }
    }

    // ---- main loop ----

    private suspend fun runCall() {
        try {
            val callConfig = prepareCall()
            // The call owns the microphone for its whole lifetime (except while muted); keep the
            // AgentControlHub sensitive-capability marker on so the notification / island stays up.
            setMicReportedActive(true)
            while (currentCoroutineContext().isActive) {
                awaitMicrophoneAllowed()
                setMicReportedActive(true)
                _state.update {
                    it.copy(
                        phase = RealtimeCallPhase.Connecting,
                        liveTranscript = "",
                        streamingReply = "",
                        amplitudes = emptyList(),
                    )
                }
                val utterance = listenForUtterance(callConfig) ?: continue
                val text = utterance.trim()
                if (text.isBlank()) continue
                _state.update {
                    it.copy(
                        lastUserText = text,
                        liveTranscript = "",
                        phase = RealtimeCallPhase.Transcribing,
                        amplitudes = emptyList(),
                    )
                }

                val frame = captureVideoFrame()
                val parts = buildRealtimeUserParts(
                    transcript = text,
                    video = video,
                    videoFrameDataUrl = frame?.let(::jpegDataUrl),
                )
                _state.update {
                    it.copy(
                        phase = RealtimeCallPhase.Thinking,
                        liveTranscript = "",
                        streamingReply = "",
                        amplitudes = emptyList(),
                    )
                }
                submitAndAwaitReply(parts, callConfig)
                // Leave a little room for the speaker tail to decay before opening the mic again.
                delay(ECHO_TAIL_MS)
            }
        } catch (e: CancellationException) {
            if (!currentCoroutineContext().isActive) throw e
            currentCoroutineContext().ensureActive()
            displayError(RealtimeCallException("操作超时或已取消，请重试。"))
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            displayError(e)
        } finally {
            withContext(NonCancellable) { cleanupRun() }
        }
    }

    private suspend fun prepareCall(): CallConfig {
        acquireConversationReference()
        chatService.initializeConversation(conversationId)
        val settings = settingsStore.awaitLoaded()
        val conversation = chatService.getConversationFlow(conversationId).value

        _state.update {
            it.copy(assistantName = settings.getAssistantOf(conversation).name.ifBlank { "助手" })
        }

        val activeJob = chatService.getGenerationJobStateFlow(conversationId).first()
        if (activeJob?.isActive == true) {
            throw RealtimeCallException("当前会话正在生成回复，请先在聊天页完成或停止当前回复后再发起通话。")
        }
        if (chatService.getMessageQueueFlow(conversationId).value.messages.isNotEmpty()) {
            throw RealtimeCallException("当前会话还有未发送的消息，请先在聊天页处理后再发起通话。")
        }
        if (conversation.currentMessages.any { message -> message.parts.any { it is UIMessagePart.Tool && it.isPending } }) {
            throw RealtimeCallException("当前会话有等待确认的工具调用，请先在聊天页处理后再发起通话。")
        }
        if (settings.getChatModelOf(conversation) == null) {
            throw RealtimeCallException("当前会话还没有可用的聊天模型，请先在聊天页选择模型。")
        }

        val asrProvider = settings.getSelectedASRProvider()
            ?: throw RealtimeCallException("尚未配置语音识别（ASR）。请先在设置中选择 OpenAI Realtime、DashScope 或火山引擎 ASR。")
        RealtimeAsrFactory.validate(asrProvider)?.let { throw RealtimeCallException(it) }
        val ttsProvider = settings.getSelectedTTSProvider()
            ?: throw RealtimeCallException("尚未配置语音合成（TTS）。请先在设置中选择一个 TTS 服务。")

        val controller = tts ?: TtsController(appContext, ttsManager).also { tts = it }
        controller.setProvider(ttsProvider)
        controller.setSpeed(settings.defaultTTSPlaybackSpeed)

        return CallConfig(
            asrProvider = asrProvider,
            onlyQuoted = settings.displaySetting.ttsOnlyReadQuoted,
            onlyOutsideBrackets = settings.displaySetting.ttsOnlyReadOutsideBrackets,
        )
    }

    private suspend fun awaitMicrophoneAllowed() {
        if (!_state.value.muted) return
        setMicReportedActive(false)
        _state.update {
            it.copy(
                phase = RealtimeCallPhase.Muted,
                liveTranscript = "",
                streamingReply = "",
                amplitudes = emptyList(),
            )
        }
        _state.map { it.muted }.distinctUntilChanged().first { !it }
    }

    // ---- listening ----

    /**
     * Runs one streaming ASR turn. Returns the final transcript, or null when the caller muted
     * during capture (the partial utterance is dropped) or no speech arrived before the idle
     * reconnect timeout.
     */
    private suspend fun listenForUtterance(config: CallConfig): String? = coroutineScope {
        val recorder = RealtimeAsrFactory.create(appContext, httpClient, config.asrProvider)
        val listen = async {
            try {
                captureUtterance(recorder)
            } finally {
                runCatching { recorder.dispose() }
            }
        }
        val muteWatcher = launch {
            _state.map { it.muted }.distinctUntilChanged().first { it }
            listen.cancel()
        }
        try {
            listen.await()
        } catch (e: CancellationException) {
            // Cancelled by the mute watcher -> drop the partial utterance and return to the loop,
            // where `awaitMicrophoneAllowed` parks until the user unmutes. A cancelled call has
            // an inactive parent context and rethrows here.
            if (!currentCoroutineContext().isActive) throw e
            null
        } finally {
            muteWatcher.cancel()
        }
    }

    private suspend fun captureUtterance(recorder: ASRController): String? {
        val asrState = recorder.state
        recorder.start {}
        val started = try {
            withTimeout(CONNECT_TIMEOUT_MS) {
                asrState.first { it.status != ASRStatus.Connecting }
            }
        } catch (e: TimeoutCancellationException) {
            currentCoroutineContext().ensureActive()
            throw RealtimeCallException("语音识别连接超时，请检查网络后重试。")
        }
        started.errorMessage?.let { throw RealtimeCallException("语音识别失败：$it") }
        if (started.status != ASRStatus.Listening && !started.voiceTurn.isComplete) {
            throw RealtimeCallException("语音识别连接失败，请检查 ASR 配置后重试。")
        }
        _state.update {
            it.copy(
                phase = RealtimeCallPhase.Listening,
                liveTranscript = started.transcript,
                amplitudes = started.amplitudes,
            )
        }

        val ended = withTimeoutOrNull(MAX_LISTENING_MS) {
            asrState.onEach { s ->
                s.errorMessage?.let { throw RealtimeCallException("语音识别失败：$it") }
                if (!s.voiceTurn.speechEnded) {
                    if (s.status == ASRStatus.Idle || s.status == ASRStatus.Error) {
                        throw RealtimeCallException("语音识别连接已断开，请重试。")
                    }
                    _state.update {
                        it.copy(
                            phase = RealtimeCallPhase.Listening,
                            liveTranscript = s.transcript,
                            amplitudes = s.amplitudes,
                        )
                    }
                }
            }.first { it.voiceTurn.speechEnded }
        } ?: return null

        recorder.pauseCapture()
        _state.update {
            it.copy(
                phase = RealtimeCallPhase.Transcribing,
                liveTranscript = ended.transcript,
                amplitudes = emptyList(),
            )
        }

        val completed = try {
            withTimeout(FINAL_TRANSCRIPT_TIMEOUT_MS) {
                asrState.onEach { s ->
                    s.errorMessage?.let { throw RealtimeCallException("语音识别失败：$it") }
                    if (s.status == ASRStatus.Idle && !s.voiceTurn.isComplete) {
                        throw RealtimeCallException("语音识别在返回结果前断开，请重试。")
                    }
                }.first { it.voiceTurn.isComplete }
            }
        } catch (e: TimeoutCancellationException) {
            currentCoroutineContext().ensureActive()
            throw RealtimeCallException("等待语音识别结果超时，请重试。")
        }
        return completed.voiceTurn.finalText.orEmpty()
    }

    // ---- chat turn ----

    private suspend fun submitAndAwaitReply(parts: List<UIMessagePart>, config: CallConfig): String {
        val conversationFlow = chatService.getConversationFlow(conversationId)
        val jobFlow = chatService.getGenerationJobStateFlow(conversationId)
        val queueFlow = chatService.getMessageQueueFlow(conversationId)

        val previousMessageIds = conversationFlow.value.currentMessages.map { it.id }.toSet()
        val previousQueuedIds = queueFlow.value.messages.map { it.id }.toSet()
        val previousErrorIds = chatService.errors.value.map { it.id }.toSet()

        chatService.sendMessage(conversationId, parts, answer = true)

        // 1. Wait until the queued message is taken by a generation job and lands in history.
        val sent = withTimeoutOrNull(USER_MESSAGE_TIMEOUT_MS) {
            combine(conversationFlow, jobFlow, queueFlow) { conversation, job, queue ->
                val newUserSeen = conversation.currentMessages.any { message ->
                    message.id !in previousMessageIds && message.role == MessageRole.USER
                }
                val queuedOurs = queue.messages.any { it.id !in previousQueuedIds }
                when {
                    newUserSeen -> SendWait.SENT
                    queue.paused -> SendWait.PAUSED
                    !queuedOurs && job == null -> SendWait.DROPPED
                    else -> SendWait.WAITING
                }
            }.first { it != SendWait.WAITING }
        }
        if (sent != SendWait.SENT) {
            removeNewQueuedMessages(previousQueuedIds)
            val error = latestNewError(previousErrorIds)
            throw RealtimeCallException(
                when (sent) {
                    SendWait.PAUSED -> error?.let { "消息发送失败：$it" } ?: "消息队列已暂停，请先在聊天页恢复后再重试。"
                    SendWait.DROPPED -> "消息未能发送到会话，请重试。"
                    else -> "消息发送超时，请先在聊天页检查消息队列后重试。"
                }
            )
        }

        val controller = tts ?: throw RealtimeCallException("语音合成未就绪，请重试。")
        val segmenter = SpeechSegmentBuffer()
        var rawSeen = ""
        var consumed = 0
        var ttsQueued = false

        fun queueSegments(segments: List<String>) {
            for (segment in segments) {
                // Read-aloud filters and Markdown stripping apply per sentence; skip empty results.
                val speakable = extractSpeechText(segment, config.onlyQuoted, config.onlyOutsideBrackets)
                if (speakable.isBlank()) continue
                controller.speak(speakable, flush = !ttsQueued)
                ttsQueued = true
            }
        }

        fun onStreaming(raw: String) {
            if (raw == rawSeen) return
            val prefix = rawSeen.take(consumed)
            if (raw.startsWith(prefix)) {
                if (raw.length > consumed) {
                    val delta = raw.substring(consumed)
                    rawSeen = raw
                    consumed = raw.length
                    queueSegments(segmenter.feed(delta))
                } else {
                    // Text shrank but is still consistent; never replay what was already spoken.
                    segmenter.reset()
                    rawSeen = raw
                    consumed = raw.length
                }
            } else {
                // The streamed text was revised (e.g. a transformer rewrote it). Re-speaking old
                // audio would be worse than skipping ahead, so drop the pending buffer.
                segmenter.reset()
                rawSeen = raw
                consumed = raw.length
            }
        }

        // 2. Stream the reply and start sentence-level TTS as soon as complete sentences arrive.
        val settled = withTimeoutOrNull(REPLY_TIMEOUT_MS) {
            combine(conversationFlow, jobFlow, queueFlow) { conversation, job, queue ->
                val newMessages = conversation.currentMessages.filter { it.id !in previousMessageIds }
                val replyText = newMessages
                    .filter { it.role == MessageRole.ASSISTANT }
                    .joinToString("\n") { it.toText() }
                val pendingTools = newMessages.any { message ->
                    message.parts.any { it is UIMessagePart.Tool && it.isPending }
                }
                ReplyProgress(
                    replyText = replyText,
                    jobFinished = job == null || job.isCompleted,
                    queuePaused = queue.paused,
                    pendingTools = pendingTools,
                )
            }.onEach { progress ->
                if (progress.replyText != rawSeen) {
                    onStreaming(progress.replyText)
                    _state.update {
                        it.copy(
                            streamingReply = progress.replyText,
                            phase = if (progress.replyText.isNotBlank()) RealtimeCallPhase.Speaking else it.phase,
                        )
                    }
                }
            }.first { it.jobFinished }
        }
        if (settled == null) {
            runCatching { chatService.stopGeneration(conversationId) }
            controller.stop()
            throw RealtimeCallException("等待助手回复超时，已停止本轮生成，请重试。")
        }

        // 3. Flush whatever is still pending in the segmenter, then let playback finish.
        onStreaming(settled.replyText)
        queueSegments(segmenter.feed("", final = true))

        val outcome = resolveRealtimeReply(
            replyText = settled.replyText,
            pendingTools = settled.pendingTools,
            queuePaused = settled.queuePaused,
            errorMessage = latestNewError(previousErrorIds),
        )
        return when (outcome) {
            is RealtimeReplyOutcome.Failure -> {
                controller.stop()
                throw RealtimeCallException(outcome.message)
            }

            is RealtimeReplyOutcome.Reply -> {
                _state.update {
                    it.copy(
                        lastAssistantText = outcome.text,
                        streamingReply = "",
                        phase = RealtimeCallPhase.Speaking,
                    )
                }
                if (ttsQueued) awaitTtsIdle(controller)
                outcome.text
            }
        }
    }

    private suspend fun awaitTtsIdle(controller: TtsController) {
        // The controller flips isSpeaking as soon as its worker starts; it stays true until the
        // whole queue has been synthesised and played. Wait for both edges of that lifecycle.
        if (!controller.isSpeaking.value) {
            withTimeoutOrNull(TTS_START_WAIT_MS) { controller.isSpeaking.first { it } }
        }
        if (controller.isSpeaking.value) {
            val finished = withTimeoutOrNull(TTS_MAX_WAIT_MS) { controller.isSpeaking.first { !it } }
            if (finished == null) {
                controller.stop()
                throw RealtimeCallException("语音播放超时，请重试。")
            }
        }
        controller.error.value?.takeIf { it.isNotBlank() }?.let {
            throw RealtimeCallException("语音播放失败：$it")
        }
    }

    // ---- video frame ----

    private suspend fun captureVideoFrame(): ByteArray? {
        if (!video) return null
        val deadline = SystemClock.elapsedRealtime() + FRAME_WAIT_MS
        while (true) {
            val frame = withContext(Dispatchers.Default) { captureFrame() }
            if (frame != null && frame.isNotEmpty()) return frame
            // The user explicitly turned the camera off: send the utterance without a frame.
            if (!isCameraEnabled()) return null
            if (SystemClock.elapsedRealtime() >= deadline) return null
            delay(100)
        }
    }

    private fun jpegDataUrl(bytes: ByteArray): String =
        "data:image/jpeg;base64," + Base64.encodeToString(bytes, Base64.NO_WRAP)

    // ---- helpers ----

    private fun latestNewError(previousErrorIds: Set<Uuid>): String? =
        chatService.errors.value
            .filter { error: ChatError ->
                error.id !in previousErrorIds &&
                    (error.conversationId == conversationId || error.conversationId == null)
            }
            .lastOrNull()
            ?.let { error ->
                listOfNotNull(
                    error.title?.takeIf { it.isNotBlank() },
                    error.error.message?.takeIf { it.isNotBlank() },
                ).joinToString("：").ifBlank { null }
            }

    private fun removeNewQueuedMessages(previousQueuedIds: Set<Uuid>) {
        val newIds = chatService.getMessageQueueFlow(conversationId).value.messages
            .map { it.id }
            .filter { it !in previousQueuedIds }
        newIds.forEach { id -> runCatching { chatService.removeQueuedMessage(conversationId, id) } }
    }

    private fun displayError(error: Exception) {
        val message = when {
            error is RealtimeCallException -> error.message ?: "通话出现错误，请重试。"
            error.message.isNullOrBlank() -> "通话出现错误，请重试。"
            else -> "通话出现错误：${error.message}"
        }
        runCatching { tts?.stop() }
        setMicReportedActive(false)
        _state.update {
            it.copy(
                phase = RealtimeCallPhase.Error,
                error = message,
                liveTranscript = "",
                streamingReply = "",
                amplitudes = emptyList(),
            )
        }
    }

    private fun cleanupRun() {
        setMicReportedActive(false)
        runCatching { tts?.stop() }
        releaseConversationReference()
    }

    private fun setMicReportedActive(active: Boolean) {
        if (micReportedActive == active) return
        micReportedActive = active
        AgentControlHub.setMicrophoneActive(active)
        // Start the control service only after the marker is on: its notification / island reads
        // AgentControlHub.sensitiveCapabilities. It stops itself once every marker is cleared.
        if (active) AgentControlService.start(appContext)
    }

    private fun acquireConversationReference() {
        if (referenceHeld) return
        referenceHeld = true
        chatService.addConversationReference(conversationId)
    }

    private fun releaseConversationReference() {
        if (!referenceHeld) return
        referenceHeld = false
        chatService.removeConversationReference(conversationId)
    }
}
