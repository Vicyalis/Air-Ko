package me.rerere.workspace

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RootfsDistroCatalogTest {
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
        assertEquals(null, RootfsDistroCatalog.urlFor(debian, RootfsMirror.OFFICIAL, "armeabi-v7a"))
    }
}
