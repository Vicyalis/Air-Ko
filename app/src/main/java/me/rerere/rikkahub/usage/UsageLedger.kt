package me.rerere.rikkahub.usage

import android.content.Context
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import me.rerere.ai.core.TokenUsage
import me.rerere.ai.provider.Model
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.uuid.Uuid

/**
 * Per-request usage ledger, modelled on DSH's token accounting:
 * - record raw provider-reported usage for every request/attempt (chat steps, retries, and
 *   background calls such as title/suggestion/compaction/memory/proactive/subagents);
 * - missing counters stay missing (null), never fabricated as 0;
 * - this is accounting, not a bill: no price estimate / balance is mixed in here.
 *
 * The ledger is append-only JSONL in filesDir; it is intentionally independent of Room so it
 * also survives a schema reset and can be inspected/exported from a settings page.
 */
@Serializable
data class UsageRecord(
    val id: String,
    val at: Long,
    val kind: String,
    val modelId: String? = null,
    val modelName: String? = null,
    val provider: String? = null,
    /** DSH-style names: input = prompt, output = completion, cacheRead = cached input. */
    val inputTokens: Int? = null,
    val outputTokens: Int? = null,
    val cacheReadTokens: Int? = null,
    val cacheWriteTokens: Int? = null,
    val reasoningTokens: Int? = null,
    val totalTokens: Int? = null,
    val conversationId: String? = null,
    val messageId: String? = null,
    val step: Int? = null,
    val attempt: Int? = null,
    val note: String? = null,
)

@Serializable
data class UsageKindSummary(
    val kind: String,
    val requests: Int,
    val inputTokens: Long,
    val outputTokens: Long,
    val cacheReadTokens: Long,
    val totalTokens: Long,
)

@Serializable
data class UsageSummary(
    val requests: Int = 0,
    val inputTokens: Long = 0,
    val outputTokens: Long = 0,
    val cacheReadTokens: Long = 0,
    val cacheWriteTokens: Long = 0,
    val totalTokens: Long = 0,
    val byKind: List<UsageKindSummary> = emptyList(),
    val recent: List<UsageRecord> = emptyList(),
    val updatedAt: Long = 0L,
)

object UsageLedger {
    private const val TAG = "UsageLedger"
    private const val FILE_NAME = "usage_ledger.jsonl"
    private const val MAX_FILE_BYTES = 8L * 1024 * 1024
    private const val KEEP_ON_ROTATE = 4000
    private const val RECENT_LIMIT = 80

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = false
        explicitNulls = false
    }

    private val mutex = Mutex()
    private var appContext: Context? = null
    private var records: MutableList<UsageRecord> = mutableListOf()
    private var loaded = false

    private val _summary = MutableStateFlow(UsageSummary())
    val summary: StateFlow<UsageSummary> = _summary.asStateFlow()

    fun init(context: Context) {
        appContext = context.applicationContext
    }

    private fun requireFile(): File {
        val ctx = appContext ?: error("UsageLedger.init not called")
        return File(ctx.filesDir, FILE_NAME)
    }

    private suspend fun ensureLoaded() {
        if (loaded) return
        mutex.withLock {
            if (loaded) return
            val file = runCatching { requireFile() }.getOrNull()
            val loadedRecords = if (file != null && file.exists()) {
                runCatching {
                    file.readLines(Charsets.UTF_8).mapNotNull { line ->
                        if (line.isBlank()) null else runCatching { json.decodeFromString<UsageRecord>(line) }.getOrNull()
                    }.toMutableList()
                }.getOrDefault(mutableListOf())
            } else mutableListOf()
            records = loadedRecords
            loaded = true
            _summary.value = summarize(records)
        }
    }

    suspend fun refresh() {
        ensureLoaded()
    }

    /**
     * Record one model request. Pass [model] when available so display metadata is snapshotted;
     * [kind] should be one of: chat, chat_retry, title, suggestion, compaction, memory,
     * translation, ocr, proactive, subagent, media.
     */
    suspend fun record(
        kind: String,
        usage: TokenUsage?,
        model: Model? = null,
        providerName: String? = null,
        conversationId: String? = null,
        messageId: String? = null,
        step: Int? = null,
        attempt: Int? = null,
        note: String? = null,
    ): UsageRecord {
        val rec = buildRecord(kind, usage, model, providerName, conversationId, messageId, step, attempt, note)
        ensureLoaded()
        mutex.withLock {
            records.add(rec)
            runCatching { append(rec) }.onFailure { Log.w(TAG, "append usage failed", it) }
            _summary.value = summarize(records)
        }
        return rec
    }

    /** Record a raw counter triple where only the provider result object is available. */
    suspend fun recordRaw(
        kind: String,
        input: Int? = null,
        output: Int? = null,
        cacheRead: Int? = null,
        cacheWrite: Int? = null,
        reasoning: Int? = null,
        total: Int? = null,
        model: Model? = null,
        providerName: String? = null,
        conversationId: String? = null,
        messageId: String? = null,
        step: Int? = null,
        attempt: Int? = null,
        note: String? = null,
    ) {
        val rec = UsageRecord(
            id = Uuid.random().toString(),
            at = System.currentTimeMillis(),
            kind = kind,
            modelId = model?.id?.toString(),
            modelName = model?.displayName,
            provider = providerName,
            inputTokens = input?.takeIf { it > 0 } ?: null,
            outputTokens = output?.takeIf { it > 0 } ?: null,
            cacheReadTokens = cacheRead?.takeIf { it > 0 } ?: null,
            cacheWriteTokens = cacheWrite?.takeIf { it > 0 } ?: null,
            reasoningTokens = reasoning?.takeIf { it > 0 } ?: null,
            totalTokens = total?.takeIf { it > 0 } ?: ((input ?: 0) + (output ?: 0)).takeIf { it > 0 },
            conversationId = conversationId,
            messageId = messageId,
            step = step,
            attempt = attempt,
            note = note,
        )
        ensureLoaded()
        mutex.withLock {
            records.add(rec)
            runCatching { append(rec) }.onFailure { Log.w(TAG, "append usage failed", it) }
            _summary.value = summarize(records)
        }
    }

    private fun buildRecord(
        kind: String,
        usage: TokenUsage?,
        model: Model?,
        providerName: String?,
        conversationId: String?,
        messageId: String?,
        step: Int?,
        attempt: Int?,
        note: String?,
    ): UsageRecord {
        val input = usage?.promptTokens?.takeIf { it > 0 }
        val output = usage?.completionTokens?.takeIf { it > 0 }
        val cached = usage?.cachedTokens?.takeIf { it > 0 }
        val total = usage?.totalTokens?.takeIf { it > 0 } ?: ((input ?: 0) + (output ?: 0)).takeIf { it > 0 }
        return UsageRecord(
            id = Uuid.random().toString(),
            at = System.currentTimeMillis(),
            kind = kind,
            modelId = model?.id?.toString(),
            modelName = model?.displayName,
            provider = providerName,
            inputTokens = input,
            outputTokens = output,
            cacheReadTokens = cached,
            totalTokens = total,
            conversationId = conversationId,
            messageId = messageId,
            step = step,
            attempt = attempt,
            note = note,
        )
    }

    private fun append(rec: UsageRecord) {
        val file = requireFile()
        if (file.exists() && file.length() > MAX_FILE_BYTES) {
            val keep = file.readLines().takeLast(KEEP_ON_ROTATE)
            file.writeText(keep.joinToString("\n", postfix = "\n"))
        }
        file.appendText(json.encodeToString(UsageRecord.serializer(), rec) + "\n", Charsets.UTF_8)
    }

    suspend fun summarySnapshot(): UsageSummary {
        ensureLoaded()
        return summarize(records)
    }

    suspend fun recent(limit: Int = RECENT_LIMIT): List<UsageRecord> {
        ensureLoaded()
        return records.takeLast(limit).reversed()
    }

    /** Clear the in-memory ledger (not the file) for tests. */
    fun resetForTests() {
        records = mutableListOf()
        loaded = true
        _summary.value = UsageSummary()
    }

    /** Pure fold used by the UI and unit tests. Keeps missing counters out of totals. */
    fun summarize(list: List<UsageRecord>, recentLimit: Int = RECENT_LIMIT): UsageSummary {
            val byKind = linkedMapOf<String, UsageKindSummary>()
            var input = 0L
            var output = 0L
            var cacheRead = 0L
            var cacheWrite = 0L
            var total = 0L
            for (r in list) {
                val i = r.inputTokens?.toLong() ?: 0L
                val o = r.outputTokens?.toLong() ?: 0L
                val c = r.cacheReadTokens?.toLong() ?: 0L
                val cw = r.cacheWriteTokens?.toLong() ?: 0L
                val t = r.totalTokens?.toLong() ?: (i + o)
                input += i
                output += o
                cacheRead += c
                cacheWrite += cw
                total += t
                val prev = byKind[r.kind] ?: UsageKindSummary(r.kind, 0, 0, 0, 0, 0)
                byKind[r.kind] = prev.copy(
                    requests = prev.requests + 1,
                    inputTokens = prev.inputTokens + i,
                    outputTokens = prev.outputTokens + o,
                    cacheReadTokens = prev.cacheReadTokens + c,
                    totalTokens = prev.totalTokens + t,
                )
            }
            return UsageSummary(
                requests = list.size,
                inputTokens = input,
                outputTokens = output,
                cacheReadTokens = cacheRead,
                cacheWriteTokens = cacheWrite,
                totalTokens = total,
                byKind = byKind.values.sortedByDescending { it.totalTokens },
                recent = list.takeLast(recentLimit).reversed(),
                updatedAt = System.currentTimeMillis(),
            )
        }

    fun formatCount(value: Long): String {
        if (value < 1_000) return value.toString()
        if (value < 1_000_000) return String.format(Locale.US, "%.1fk", value / 1000.0)
        return String.format(Locale.US, "%.2fM", value / 1_000_000.0)
    }

    fun formatTime(at: Long): String = SimpleDateFormat("MM-dd HH:mm:ss", Locale.getDefault()).format(Date(at))

    fun kindLabel(kind: String): String = when (kind) {
            "chat" -> "对话主循环"
            "chat_retry" -> "重试"
            "title" -> "标题"
            "suggestion" -> "回复建议"
            "compaction" -> "上下文压缩"
            "memory" -> "记忆整理"
            "translation" -> "翻译"
            "ocr" -> "OCR"
            "proactive" -> "主动提问"
            "subagent" -> "子智能体"
            "media" -> "媒体生成"
            else -> kind
    }
}
