package me.rerere.rikkahub.agentcontrol

import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * A process-wide, UI-agnostic view of what Air-Ko's agent is doing right now.
 *
 * It feeds the system Live Update notification (ColorOS 流体云 / Android 16+), the top-bar
 * status, and the single place the "force stop" button calls into. It intentionally holds no
 * Context and no active coroutine: ChatService / the virtual-screen manager feed it, while
 * AgentControlService just observes and renders the notification (plus the main-screen pointer).
 */
object AgentControlHub {
    data class State(
        val activeConversationId: String? = null,
        val activeRunLabel: String? = null,
        /** true while an assistant turn (including tool loop) is running. */
        val runActive: Boolean = false,
        /** true while the current turn is waiting for the user's tool approval. */
        val waitingApproval: Boolean = false,
        /** Number of child agents currently executing (foreground + background). */
        val activeSubagents: Int = 0,
        /** Number of child agents that were detached and are still working in background. */
        val backgroundSubagents: Int = 0,
        /** Other background model calls (title/suggestion/compaction/memory/proactive). */
        val backgroundTasks: Int = 0,
        val virtualScreenActive: Boolean = false,
        val cameraActive: Boolean = false,
        val microphoneActive: Boolean = false,
        val deviceControlActive: Boolean = false,
        val proposalPending: Boolean = false,
        /** 由 ChatNotificationManager 从流式消息提取的胶囊短文本（工具 / 思考中 / 写回复 等）。 */
        val progressChip: String? = null,
        /** 通知 subText / 胶囊展开卡的状态行，如 "正在运行工具：eval_javascript"。 */
        val progressTitle: String? = null,
        /** 通知正文的实时摘要（工具入参 / 思考尾部 / 回复尾部）。 */
        val progressDetail: String? = null,
        val updatedAt: Long = 0L,
    ) {
        val sensitiveCapabilities: Set<String>
            get() = buildSet {
                if (virtualScreenActive) add("虚拟屏")
                if (cameraActive) add("摄像头")
                if (microphoneActive) add("麦克风")
                if (deviceControlActive) add("屏幕控制")
            }
    }

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()

    /** Emitted when the user taps "强制打断" in the notification/island. ChatService collects it. */
    private val _stopRequests = MutableSharedFlow<Unit>(extraBufferCapacity = 4)
    val stopRequests: SharedFlow<Unit> = _stopRequests.asSharedFlow()

    /**
     * Set once by the application graph. Calling requestStop() always emits on stopRequests as
     * well, so a late collector still gets the intent.
     */
    @Volatile
    var stopAllHandler: (() -> Unit)? = null

    fun update(transform: (State) -> State) {
        _state.update { transform(it).copy(updatedAt = System.currentTimeMillis()) }
    }

    fun setRunActive(conversationId: String?, label: String?, active: Boolean) {
        update {
            if (active) it.copy(
                activeConversationId = conversationId,
                activeRunLabel = label,
                runActive = true,
                waitingApproval = false,
                progressChip = null,
                progressTitle = null,
                progressDetail = null,
            ) else it.copy(
                runActive = false,
                waitingApproval = false,
                activeRunLabel = null,
                activeConversationId = if (it.activeConversationId == conversationId) null else it.activeConversationId,
                progressChip = null,
                progressTitle = null,
                progressDetail = null,
            )
        }
    }

    fun setWaitingApproval(waiting: Boolean) = update { it.copy(waitingApproval = waiting) }

    /** 流式阶段摘要，只用于 Live Update 卡片；AgentControlService 以约 1s 节流后的值渲染。 */
    fun setRunProgress(chip: String?, title: String?, detail: String?) = update {
        it.copy(progressChip = chip, progressTitle = title, progressDetail = detail)
    }

    fun setSubagentCounts(active: Int, background: Int) = update {
        it.copy(activeSubagents = active.coerceAtLeast(0), backgroundSubagents = background.coerceAtLeast(0))
    }

    fun setBackgroundTasks(count: Int) = update { it.copy(backgroundTasks = count.coerceAtLeast(0)) }

    fun setProposalPending(pending: Boolean) = update { it.copy(proposalPending = pending) }

    fun setVirtualScreenActive(active: Boolean) = update { it.copy(virtualScreenActive = active) }
    fun setCameraActive(active: Boolean) = update { it.copy(cameraActive = active) }
    fun setMicrophoneActive(active: Boolean) = update { it.copy(microphoneActive = active) }
    fun setDeviceControlActive(active: Boolean) = update { it.copy(deviceControlActive = active) }

    /** Request a forced stop of the current agent run; safe to call from any thread. */
    fun requestStop() {
        _stopRequests.tryEmit(Unit)
        stopAllHandler?.invoke()
    }

    /** Clear transient counters when the app graph is torn down (tests / process reset). */
    fun reset() {
        _state.value = State()
    }
}
