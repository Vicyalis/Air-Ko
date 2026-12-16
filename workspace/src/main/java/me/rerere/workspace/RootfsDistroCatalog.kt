package me.rerere.workspace

/**
 * rootfs 下载源(镜像站)的稳定标识; 具体文案在 app 层按语言映射, 这里不存文案。
 */
enum class RootfsMirror {
    TUNA,
    USTC,
    ALIYUN,
    OFFICIAL,
}

/**
 * 发行版资料页链接类型。
 */
enum class RootfsLinkKind {
    WEBSITE,
    DOCS,
    BROWSE,
}

data class RootfsDistroLink(
    val kind: RootfsLinkKind,
    val url: String,
)

/**
 * @param urlTemplate 以 {arch} 作为架构占位符, 由 [RootfsDistroCatalog.urlFor] 按 ABI 替换
 */
data class RootfsDistroSource(
    val mirror: RootfsMirror,
    val urlTemplate: String,
)

/**
 * @param id 稳定标识, 介绍文案在 app 层按 id 映射
 * @param sizeHintBytes arm64 下的实测体积(来自 Content-Length), null 表示未知
 * @param recommended 是否为默认推荐项(体积/速度最适合 proot)
 * @param archMap Android ABI -> 上游架构名; 未收录的 ABI 表示该发行版没有对应镜像
 */
data class RootfsDistro(
    val id: String,
    val name: String,
    val sizeHintBytes: Long?,
    val recommended: Boolean,
    val archMap: Map<String, String>,
    val sources: List<RootfsDistroSource>,
    val links: List<RootfsDistroLink>,
)

/**
 * 推荐 rootfs 目录: 只保留 Ubuntu 24.04 与 Debian 12。
 *
 * 全部地址在 2026-10 实测可用(Range 请求返回 206 且体积与上游一致), 不要凭记忆写版本号。
 * Ubuntu 镜像站都完整同步上游目录树, 因此多个国内源共用同一路径结构, 只有官方源域名不同;
 * Debian 使用 LXC 官方镜像站的静态 rootfs(官方 cloud nocloud 变体是磁盘镜像, 不能当 rootfs 用)。
 */
object RootfsDistroCatalog {
    const val ID_UBUNTU = "ubuntu"
    const val ID_DEBIAN = "debian"

    private const val UBUNTU_VERSION = "24.04.5"
    private const val UBUNTU_SERIES = "24.04"
    private const val ARCH_PLACEHOLDER = "{arch}"

    // Android 侧只可能出现这几种 ABI; 未收录时 UI 会提示"该架构无官方镜像"
    private val UBUNTU_ARCH = mapOf(
        "arm64-v8a" to "arm64",
        "armeabi-v7a" to "armhf",
        "x86_64" to "amd64",
    )
    private val DEBIAN_ARCH = mapOf(
        "arm64-v8a" to "arm64",
        "x86_64" to "amd64",
    )

    private fun ubuntuUrl(host: String) =
        "https://$host/ubuntu-cdimage/ubuntu-base/releases/$UBUNTU_SERIES/release/ubuntu-base-$UBUNTU_VERSION-base-$ARCH_PLACEHOLDER.tar.gz"

    private val ubuntu = RootfsDistro(
        id = ID_UBUNTU,
        name = "Ubuntu $UBUNTU_VERSION Base",
        sizeHintBytes = 29_936_675L,
        recommended = true,
        archMap = UBUNTU_ARCH,
        sources = listOf(
            RootfsDistroSource(RootfsMirror.TUNA, ubuntuUrl("mirrors.tuna.tsinghua.edu.cn")),
            RootfsDistroSource(RootfsMirror.USTC, ubuntuUrl("mirrors.ustc.edu.cn")),
            RootfsDistroSource(RootfsMirror.ALIYUN, ubuntuUrl("mirrors.aliyun.com")),
            RootfsDistroSource(
                RootfsMirror.OFFICIAL,
                "https://cdimage.ubuntu.com/ubuntu-base/releases/$UBUNTU_SERIES/release/" +
                    "ubuntu-base-$UBUNTU_VERSION-base-$ARCH_PLACEHOLDER.tar.gz",
            ),
        ),
        links = listOf(
            RootfsDistroLink(RootfsLinkKind.WEBSITE, "https://ubuntu.com/"),
            RootfsDistroLink(
                RootfsLinkKind.BROWSE,
                "https://mirrors.tuna.tsinghua.edu.cn/ubuntu-cdimage/ubuntu-base/releases/$UBUNTU_SERIES/release/",
            ),
        ),
    )

    // Debian 官方 cloud 的 nocloud 变体实际是含 disk.raw 的磁盘镜像 tar，不能当 rootfs 用。
    // 改用 LXC 官方镜像站的静态 rootfs（已解包好、含 /etc/os-release、约 95MB）。
    // 路径带构建时间戳；镜像站会滚动更新，过期后到 BROWSE 链接换一个日期即可。
    private val debian = RootfsDistro(
        id = ID_DEBIAN,
        name = "Debian 12 (bookworm)",
        sizeHintBytes = 95_005_828L,
        recommended = false,
        archMap = DEBIAN_ARCH,
        sources = listOf(
            RootfsDistroSource(
                RootfsMirror.OFFICIAL,
                "https://images.linuxcontainers.org/images/debian/bookworm/$ARCH_PLACEHOLDER/default/" +
                    "20261118_05:24/rootfs.tar.xz",
            ),
        ),
        links = listOf(
            RootfsDistroLink(RootfsLinkKind.WEBSITE, "https://www.debian.org/"),
            RootfsDistroLink(RootfsLinkKind.BROWSE, "https://images.linuxcontainers.org/images/debian/bookworm/"),
        ),
    )

    /**
     * 展示顺序: 推荐项在最前。
     *
     * Debian 12 使用 LXC 官方镜像站的静态 rootfs（避免 cloud nocloud 磁盘镜像问题）；
     * 镜像带构建时间戳，过期时在 BROWSE 链接里换最新日期即可。
     */
    val entries: List<RootfsDistro> = listOf(ubuntu, debian)

    fun find(id: String): RootfsDistro? = entries.firstOrNull { it.id == id }

    /** 设备 ABI 对应的上游架构名, null 表示该发行版没有这个架构的镜像 */
    fun archFor(distro: RootfsDistro, abi: String): String? = distro.archMap[abi]

    /** 按 ABI 展开某个源的下载地址 */
    fun urlFor(distro: RootfsDistro, mirror: RootfsMirror, abi: String): String? {
        val arch = archFor(distro, abi) ?: return null
        val source = distro.sources.firstOrNull { it.mirror == mirror } ?: return null
        return source.urlTemplate.replace(ARCH_PLACEHOLDER, arch)
    }

    /** 取该发行版在当前设备上的首选地址(按 sources 顺序) */
    fun preferredUrl(distro: RootfsDistro, abi: String): String? =
        distro.sources.firstNotNullOfOrNull { urlFor(distro, it.mirror, abi) }

    /**
     * 安装对话框的默认地址: 默认推荐 Ubuntu, 设备架构不受支持时返回空串
     * (UI 会禁用安装按钮, 用户仍可从推荐列表里取官方源或自行粘贴地址)。
     */
    fun defaultUrl(abi: String): String = preferredUrl(ubuntu, abi) ?: ""
}
