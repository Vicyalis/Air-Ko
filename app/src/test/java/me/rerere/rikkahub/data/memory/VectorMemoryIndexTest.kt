package me.rerere.rikkahub.data.memory

import me.rerere.rikkahub.data.model.MemoryFile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class VectorMemoryIndexTest {
    private val coffee = MemoryFile(
        path = "/topics/coffee.md",
        content = "---\nname: coffee\ndescription: 手冲咖啡和器材\n---\n用户喜欢浅烘手冲咖啡，常用 V60 滤杯；不喜欢速溶。",
        updatedAt = 1L,
    )
    private val travel = MemoryFile(
        path = "/topics/travel.md",
        content = "---\nname: travel\ndescription: 旅行记录\n---\n去年去了京都看红叶，今年想去北海道看雪。",
        updatedAt = 1L,
    )
    private val profile = MemoryFile(
        path = "/profile.md",
        content = "# 用户\n住在上海，职业是软件工程师。",
        updatedAt = 1L,
    )

    @Test
    fun `tokenizer emits latin words and cjk chars plus bigrams`() {
        val tokens = VectorMemoryIndex.tokenize("I love 手冲咖啡 v60")
        assertTrue("love" in tokens)
        assertTrue("v60" in tokens)
        assertTrue("c:手" in tokens)
        assertTrue("b:咖啡" in tokens)
    }

    @Test
    fun `embedding is normalized and cosine is stable`() {
        val a = VectorMemoryIndex.embed("手冲咖啡 V60 滤杯")
        val b = VectorMemoryIndex.embed("手冲咖啡 V60 滤杯")
        val norm = kotlin.math.sqrt(a.sumOf { (it * it).toDouble() })
        assertTrue(abs(norm - 1.0) < 1e-5)
        assertEquals(1.0, VectorMemoryIndex.cosine(a, b), 1e-5)
    }

    @Test
    fun `search ranks coffee memory first for coffee query`() {
        val hits = VectorMemoryIndex.search("我想买手冲咖啡的滤杯", listOf(coffee, travel, profile), topK = 2)
        assertTrue(hits.isNotEmpty())
        assertEquals("/topics/coffee.md", hits.first().file.path)
        assertTrue(hits.first().score > 0.0)
    }

    @Test
    fun `search returns none for unrelated query with no overlap`() {
        val hits = VectorMemoryIndex.search("quantum chromodynamics lattice", listOf(coffee, travel), topK = 2, minScore = 0.2)
        assertTrue(hits.isEmpty())
    }

    @Test
    fun `buildPromptBlock contains retrieved snippet and limitation note`() {
        val block = VectorMemoryIndex.buildPromptBlock("手冲咖啡 V60", listOf(coffee, travel, profile))
        assertTrue(block.contains("向量记忆检索（实验）"))
        assertTrue(block.contains("浅烘手冲咖啡") || block.contains("手冲咖啡"))
        assertTrue(block.contains("非语义模型"))
    }
}
