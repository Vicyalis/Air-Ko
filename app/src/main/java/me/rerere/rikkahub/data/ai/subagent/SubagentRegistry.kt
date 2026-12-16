package me.rerere.rikkahub.data.ai.subagent

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import me.rerere.rikkahub.agentcontrol.AgentControlHub
import java.util.concurrent.ConcurrentHashMap

enum class SubagentStatus { RUNNING, WAITING, DONE, FAILED, CANCELLED }

data class SubagentRun(
    val id: String,
    val title: String,
    val task: String,
    val background: Boolean,
    val depth: Int,
    val status: SubagentStatus = SubagentStatus.RUNNING,
    val startedAt: Long = System.currentTimeMillis(),
    val finishedAt: Long? = null,
    val result: String? = null,
    val error: String? = null,
    val parentConversationId: String? = null,
)

/**
 * Process-wide registry for child agents. It gives the top bar / island / notification the live
 * "N subagents running, M in background" counts and keeps background results retrievable via
 * the subagent_result tool (wait=true) after the parent has moved on.
 *
 * Foreground children are awaited inside the parent tool call; background children are
 * launched in [scope] and survive the parent's turn. Depth is enforced by GenerationLoop
 * (default 1; configurable in Settings → Agent harness).
 */
object SubagentRegistry {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val runs = ConcurrentHashMap<String, SubagentRun>()
    private val jobs = ConcurrentHashMap<String, Deferred<String>>()
    private val waiters = ConcurrentHashMap<String, CompletableDeferred<String>>()
    private val _runs = MutableStateFlow<List<SubagentRun>>(emptyList())
    val allRuns: StateFlow<List<SubagentRun>> = _runs.asStateFlow()

    @Volatile
    private var foregroundCount = 0

    @Volatile
    private var backgroundCount = 0

    fun get(id: String): SubagentRun? = runs[id]

    fun snapshot(): List<SubagentRun> = runs.values.sortedByDescending { it.startedAt }

    fun register(
        id: String,
        task: String,
        title: String,
        background: Boolean,
        depth: Int,
        parentConversationId: String?,
    ): SubagentRun {
        val run = SubagentRun(
            id = id,
            title = title,
            task = task,
            background = background,
            depth = depth,
            parentConversationId = parentConversationId,
        )
        runs[id] = run
        if (background) backgroundCount++ else foregroundCount++
        publish()
        return run
    }

    /** Launch a background child; the returned Deferred completes with the result or exception. */
    fun launchBackground(id: String, block: suspend () -> String): Deferred<String> {
        val deferred = scope.async(start = CoroutineStart.DEFAULT) {
            try {
                val result = block()
                complete(id, result)
                result
            } catch (e: kotlinx.coroutines.CancellationException) {
                markCancelled(id)
                throw e
            } catch (e: Throwable) {
                fail(id, e)
                throw e
            }
        }
        jobs[id] = deferred
        waiters.getOrPut(id) { CompletableDeferred() }
        return deferred
    }

    fun complete(id: String, result: String) {
        val run = runs[id] ?: return
        if (run.status != SubagentStatus.RUNNING) return
        runs[id] = run.copy(status = SubagentStatus.DONE, result = result, finishedAt = System.currentTimeMillis())
        decrement(run)
        publish()
        waiters[id]?.complete(result)
        jobs.remove(id)
    }

    fun fail(id: String, error: Throwable) {
        val run = runs[id] ?: return
        if (run.status != SubagentStatus.RUNNING) return
        val message = error.message ?: error.javaClass.simpleName
        runs[id] = run.copy(status = SubagentStatus.FAILED, error = message, finishedAt = System.currentTimeMillis())
        decrement(run)
        publish()
        waiters[id]?.completeExceptionally(error)
        jobs.remove(id)
    }

    fun markCancelled(id: String) {
        val run = runs[id] ?: return
        if (run.status != SubagentStatus.RUNNING) return
        runs[id] = run.copy(status = SubagentStatus.CANCELLED, error = "cancelled", finishedAt = System.currentTimeMillis())
        decrement(run)
        publish()
        waiters.remove(id)?.cancel()
        jobs.remove(id)
    }

    fun cancel(id: String): Boolean {
        val job = jobs[id] ?: return false
        job.cancel()
        markCancelled(id)
        return true
    }

    suspend fun await(id: String, timeoutMs: Long? = null): String {
        val run = runs[id] ?: error("unknown subagent id: $id")
        if (run.status == SubagentStatus.DONE) return run.result.orEmpty()
        if (run.status == SubagentStatus.FAILED) error(run.error ?: "subagent failed")
        if (run.status == SubagentStatus.CANCELLED) error("subagent cancelled")
        val waiter = waiters.getOrPut(id) { CompletableDeferred() }
        if (timeoutMs == null) return waiter.await()
        return kotlinx.coroutines.withTimeout(timeoutMs) { waiter.await() }
    }

    private fun decrement(run: SubagentRun) {
        if (run.background) backgroundCount = (backgroundCount - 1).coerceAtLeast(0)
        else foregroundCount = (foregroundCount - 1).coerceAtLeast(0)
    }

    private fun publish() {
        _runs.value = snapshot()
        AgentControlHub.setSubagentCounts(
            active = foregroundCount + backgroundCount,
            background = backgroundCount,
        )
    }

    fun resetForTests() {
        runs.clear()
        jobs.clear()
        waiters.clear()
        foregroundCount = 0
        backgroundCount = 0
        _runs.value = emptyList()
        AgentControlHub.setSubagentCounts(0, 0)
    }
}
