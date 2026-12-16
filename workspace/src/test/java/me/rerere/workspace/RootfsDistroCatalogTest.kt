package me.rerere.workspace

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RootfsDistroCatalogTest {
    @Test
    fun `catalog only offers ubuntu and debian`() {
        assertEquals(
            listOf(RootfsDistroCatalog.ID_UBUNTU, RootfsDistroCatalog.ID_DEBIAN),
            RootfsDistroCatalog.entries.map { it.id },
        )
        assertEquals("ubuntu", RootfsDistroCatalog.entries.first().id)
        assertTrue("Ubuntu 是默认推荐项", RootfsDistroCatalog.entries.first().recommended)
        assertTrue(RootfsDistroCatalog.entries.drop(1).none { it.recommended })
        assertNull(RootfsDistroCatalog.find("alpine"))
        assertNull(RootfsDistroCatalog.find("gentoo"))
    }

    @Test
    fun `debian uses lxc static rootfs and is selectable`() {
        val debian = RootfsDistroCatalog.find(RootfsDistroCatalog.ID_DEBIAN)
        assertTrue("Debian 应出现在可选发行版里", debian != null)
        assertEquals("Debian 12 (bookworm)", debian!!.name)
        val arm = RootfsDistroCatalog.urlFor(debian, RootfsMirror.OFFICIAL, "arm64-v8a")
        assertTrue("arm64 rootfs 应指向 LXC 镜像站", arm!!.contains("/debian/bookworm/arm64/default/20261118_05:24/rootfs.tar.xz"))
        val x86 = RootfsDistroCatalog.urlFor(debian, RootfsMirror.OFFICIAL, "x86_64")
        assertTrue("x86_64 rootfs 应指向 LXC 镜像站", x86!!.contains("/debian/bookworm/amd64/default/"))
        assertTrue("Debian 在 entries 中", RootfsDistroCatalog.entries.any { it.id == RootfsDistroCatalog.ID_DEBIAN })
    }

    @Test
    fun `debian does not advertise unsupported armv7`() {
        val debian = RootfsDistroCatalog.find(RootfsDistroCatalog.ID_DEBIAN)!!
        assertNull(RootfsDistroCatalog.urlFor(debian, RootfsMirror.OFFICIAL, "armeabi-v7a"))
        assertNull(RootfsDistroCatalog.preferredUrl(debian, "armeabi-v7a"))
    }

    @Test
    fun `ubuntu exposes all mirrors and arch mappings`() {
        val ubuntu = RootfsDistroCatalog.find(RootfsDistroCatalog.ID_UBUNTU)!!
        assertEquals("Ubuntu 24.04.5 Base", ubuntu.name)
        assertEquals(4, ubuntu.sources.size)
        ubuntu.sources.forEach { source ->
            val armUrl = RootfsDistroCatalog.urlFor(ubuntu, source.mirror, "arm64-v8a")
            assertNotNull("$source 应支持 arm64", armUrl)
            assertTrue(armUrl!!.contains("ubuntu-base-24.04.5-base-arm64.tar.gz"))
            assertFalsePlaceholder(armUrl)
            val x86Url = RootfsDistroCatalog.urlFor(ubuntu, source.mirror, "x86_64")
            assertNotNull(x86Url)
            assertTrue(x86Url!!.endsWith("-amd64.tar.gz"))
            assertFalsePlaceholder(x86Url)
            assertEquals(null, RootfsDistroCatalog.archFor(ubuntu, "x86"))
        }
        assertNotNull(RootfsDistroCatalog.urlFor(ubuntu, RootfsMirror.TUNA, "armeabi-v7a"))
    }

    @Test
    fun `default url is ubuntu preferred source`() {
        val ubuntu = RootfsDistroCatalog.find(RootfsDistroCatalog.ID_UBUNTU)!!
        val expected = RootfsDistroCatalog.preferredUrl(ubuntu, "arm64-v8a")!!
        assertEquals(expected, RootfsDistroCatalog.defaultUrl("arm64-v8a"))
        assertTrue(expected.contains("mirrors.tuna.tsinghua.edu.cn"))
        assertTrue(expected.contains("Ubuntu") || expected.contains("ubuntu-base"))
        assertEquals(
            RootfsDistroCatalog.preferredUrl(ubuntu, "x86_64"),
            RootfsDistroCatalog.defaultUrl("x86_64"),
        )
        // 没有对应镜像的 ABI 返回空串, 让 UI 禁用安装按钮
        assertEquals("", RootfsDistroCatalog.defaultUrl("x86"))
    }

    private fun assertFalsePlaceholder(url: String) {
        assertTrue("URL 不应残留架构占位符: $url", !url.contains("{arch}"))
    }
}
