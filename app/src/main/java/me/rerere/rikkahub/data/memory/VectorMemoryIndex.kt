package me.rerere.rikkahub.data.memory

import me.rerere.rikkahub.data.model.MemoryFile
import kotlin.math.ln
import kotlin.math.sqrt

/**
 * Experimental local "vector" memory retrieval (item 14).
 *
 * This deliberately uses a dependency-free signed feature-hashing bag-of-words embedding,
 * not a remote embedding model:
 *  - Latin words / numbers are features; CJK runs are indexed as chars + bigrams;
 *  - each feature hashes to one of [DIM] dimensions (signed), with sublinear TF and L2 norm;
 *  - cosine similarity ranks memory files against the current user message.
 *
 * It is not a semantic embedding and has no persistence; it is a small, auditable experiment
 * that gives relevant memory snippets extra salience without changing the complete memory
 * prompt. Swap the encoder for a provider embedding API later if the experiment proves useful.
 */
object VectorMemoryIndex {
    private const val DIM = 512
    private const val HASH_SEED = 0x9E3779B9.toInt()
    private const val MAX_SNIPPET = 700
    private const val DEFAULT_TOP_K = 4
    private const val MIN_SCORE = 0.04

    data class Hit(val file: MemoryFile, val score: Double, val snippet: String)

    fun embed(text: String): FloatArray {
        val vec = FloatArray(DIM)
        val tokenCounts = HashMap<String, Int>()
        for (token in tokenize(text)) tokenCounts[token] = (tokenCounts[token] ?: 0) + 1
        for ((token, count) in tokenCounts) {
            var h = HASH_SEED
            for (ch in token) {
                h = h xor ch.code
                h *= 0x01000193
            }
            val sign = if (h and 1 == 0) 1f else -1f
            val idx = ((h ushr 1) and 0x7fffffff) % DIM
            vec[idx] += sign * (1f + ln(count.toDouble()).toFloat())
        }
        var norm = 0f
        for (v in vec) norm += v * v
        norm = sqrt(norm)
        if (norm > 0f) {
            for (i in vec.indices) vec[i] /= norm
        }
        return vec
    }

    fun cosine(a: FloatArray, b: FloatArray): Double {
        var dot = 0.0
        val n = minOf(a.size, b.size)
        for (i in 0 until n) dot += a[i] * b[i]
        return dot
    }

    /** Tokenizer: Latin/digit words of length >= 2; CJK run chars and adjacent bigrams. */
    fun tokenize(text: String): List<String> {
        val out = ArrayList<String>(64)
        val word = StringBuilder()
        val cjk = StringBuilder()
        fun flushWord() {
            if (word.length >= 2) out.add(word.toString().lowercase())
            word.setLength(0)
        }
        fun flushCjk() {
            if (cjk.isNotEmpty()) {
                for (i in cjk.indices) {
                    out.add("c:" + cjk[i])
                    if (i + 1 < cjk.length) out.add("b:" + cjk.substring(i, i + 2))
                }
                cjk.setLength(0)
            }
        }
        for (ch in text) {
            if (isCjk(ch)) {
                flushWord()
                cjk.append(ch)
            } else if (ch.isLetterOrDigit() || ch == '_') {
                flushCjk()
                word.append(ch)
            } else {
                flushWord()
                flushCjk()
            }
        }
        flushWord()
        flushCjk()
        return out
    }

    private fun isCjk(ch: Char): Boolean {
        val code = ch.code
        return (code in 0x4E00..0x9FFF) || (code in 0x3400..0x4DBF) ||
            (code in 0x3040..0x30FF) || (code in 0xAC00..0xD7AF)
    }

    fun search(query: String, files: List<MemoryFile>, topK: Int = DEFAULT_TOP_K, minScore: Double = MIN_SCORE): List<Hit> {
        if (query.isBlank() || files.isEmpty()) return emptyList()
        val q = embed(query)
        if (q.all { it == 0f }) return emptyList()
        return files.mapNotNull { file ->
            val hay = buildString {
                append(file.title).append('\n').append(file.description).append('\n').append(file.body)
            }
            val score = cosine(q, embed(hay))
            if (score < minScore) null else Hit(file, score, snippet(file.body, query))
        }.sortedByDescending { it.score }.take(topK.coerceIn(1, 20))
    }

    private fun snippet(body: String, query: String): String {
        if (body.length <= MAX_SNIPPET) return body.trim()
        val terms = tokenize(query).filter { it.length >= 2 && !it.startsWith("c:") && !it.startsWith("b:") }
        val lower = body.lowercase()
        val pos = terms.mapNotNull { lower.indexOf(it.lowercase()).takeIf { p -> p >= 0 } }.minOrNull()
        if (pos == null) return body.take(MAX_SNIPPET).trimEnd() + "…"
        val start = (pos - 120).coerceAtLeast(0)
        val end = (start + MAX_SNIPPET).coerceAtMost(body.length)
        return (if (start > 0) "…" else "") + body.substring(start, end).trim() + (if (end < body.length) "…" else "")
    }

    /**
     * Build an additive prompt block with the most relevant memory snippets for [query].
     * Full memory injection is still controlled by [me.rerere.rikkahub.data.ai.prompts.buildMemoryPrompt];
     * this only adds salience and lets the model notice relevant old notes quickly.
     */
    fun buildPromptBlock(query: String, files: List<MemoryFile>, topK: Int = DEFAULT_TOP_K): String {
        val hits = search(query, files, topK)
        if (hits.isEmpty()) return ""
        return buildString {
            appendLine()
            appendLine("## 向量记忆检索（实验）")
            appendLine("以下条目是按当前用户消息与记忆文件的本地特征向量相似度挑出的片段（非语义模型、可能不准确）；完整记忆仍在上方。仅作提示，不要编造未出现的内容。")
            hits.forEach { hit ->
                appendLine()
                appendLine("### ${hit.file.path}（score=${"%.3f".format(hit.score)}）")
                appendLine(hit.snippet)
            }
        }
    }
}
