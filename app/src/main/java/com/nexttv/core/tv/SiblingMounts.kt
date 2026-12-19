package com.nexttv.core.tv

/**
 * 兄弟挂载：同一台主机上，同一份内容常常不止一个目录挂载。
 *
 * 1905 网关是典型例子：`/relay/ysp-cctv1.m3u8` 走官方 CDN（官方 403 时回一句中文
 * 错误正文），`/ysp-cast/cast/ysp-cctv1.m3u8` 是同一路内容的转封装出口（照样出图）。
 * 官方清单只写了前者，所以「两条线都死了」经常是假象。
 *
 * 这里的规则不针对任何一台主机、任何一个频道名，只看**地址形状**：
 *  - 每次解析订阅源都 [learn] 一遍，记下「这台主机有哪些目录」以及「哪个目录供过哪个文件名」；
 *  - 需要兜底时 [siblings] 用同一文件名去**这台主机的其他目录**拼候选；
 *  - 目录从哪来：源里出现过的目录，加上 [seeds] 里登记的「同名出口」——那一行是唯一
 *    与具体网关有关的数据，不是判断逻辑，换一台网关只需加一行。
 *
 * 目录里出现过的文件名是通用的：`/relay/a.m3u8` 与 `/proxy/a.m3u8` 天然互为兄弟，
 * 不需要任何配置。
 */
object SiblingMounts {

    /**
     * 已知的「同名出口」：从某个目录出的内容，同一主机上往往还有另一个目录能出。
     *
     * 这是本对象里唯一与具体网关相关的数据。加一台新网关只需加一行；不做任何探测，
     * 因为候选只有在「这条线真的判死」时才会被请求，平时零开销。
     *
     * 目前只有一条：1905 网关的 `/relay/` ↔ `/ysp-cast/cast/`。
     */
    private val seeds = listOf("relay" to "ysp-cast/cast")

    /** host → 目录 → 该目录供过的文件名（不含 .m3u8）。只在内存里，随进程重建。 */
    private val mounts = HashMap<String, HashMap<String, MutableSet<String>>>()

    private val MAX_HOSTS = 64
    private val MAX_STEMS_PER_MOUNT = 512

    private fun split(url: String): Triple<String, String, String>? {
        val clean = url.substringBefore('?').substringBefore('#')
        val schemeEnd = clean.indexOf("://")
        if (schemeEnd <= 0) return null
        val scheme = clean.substring(0, schemeEnd).lowercase()
        if (scheme != "http" && scheme != "https") return null
        val rest = clean.substring(schemeEnd + 3)
        val slash = rest.indexOf('/')
        if (slash <= 0) return null
        val host = rest.substring(0, slash).lowercase()
        var path = rest.substring(slash + 1)
        if (path.isEmpty()) return null
        val file = path.substringAfterLast('/')
        if (file.isEmpty()) return null
        path = path.substring(0, path.length - file.length).trimEnd('/')
        // 文件名去掉扩展名：`.m3u8` 之外的扩展名（`.ts`/`.mp4`）同样按文件名对兄弟。
        val stem = file.substringBeforeLast('.', file)
        return Triple(host, path, stem)
    }

    /** 记下一条地址用到的目录。解析订阅源时逐条喂进来，纯字符串运算，不发请求。 */
    fun learn(url: String) {
        val (host, dir, stem) = split(url) ?: return
        if (stem.isEmpty()) return
        synchronized(mounts) {
            if (mounts.size >= MAX_HOSTS && host !in mounts) return
            val byDir = mounts.getOrPut(host) { HashMap() }
            val set = byDir.getOrPut(dir) { HashSet() }
            if (set.size < MAX_STEMS_PER_MOUNT) set += stem
            // 空目录（`/a.m3u8` 这种根路径）也记下来，根路径同样可能是兄弟。
            if (set.isEmpty()) byDir[dir] = set
        }
    }

    /** 这条地址所在目录不在源里出现过：说明它是兜底拼出来的兄弟地址。 */
    fun isSibling(url: String): Boolean {
        val (host, dir, _) = split(url) ?: return false
        synchronized(mounts) {
            val byDir = mounts[host] ?: return false
            return dir !in byDir
        }
    }

    /**
     * 同一份内容的兄弟候选，按「源里真的供过这个文件名」优先。
     *
     * 只返回 http(s) 地址；同一主机、同一文件名、不同目录。没有兄弟时返回空表，
     * 调用方就退回原来的单线逻辑。
     */
    fun siblings(url: String): List<String> {
        val (host, dir, stem) = split(url) ?: return emptyList()
        if (stem.isEmpty()) return emptyList()
        val out = LinkedHashSet<String>()
        val scheme = url.substringBefore("://").lowercase()
        val authority = url.substringAfter("://").substringBefore('/')
        synchronized(mounts) {
            // 没见过的主机不猜：宁可只报「线路不可用」，也不往陌生地址打请求。
            val byDir = mounts[host] ?: return emptyList()
            // 1) 源里其它目录也供过同一个文件名：最强的证据，几乎不可能错。
            byDir.forEach { (other, stems) ->
                if (other != dir && stem in stems) out += build(scheme, authority, other, stem)
            }
            // 2) 登记的「同名出口」：形状对得上才拼。
            seeds.forEach { (from, to) ->
                if (dir == from || dir.startsWith("$from/")) out += build(scheme, authority, to, stem)
            }
        }
        out.remove(url)
        return out.toList()
    }

    private fun build(scheme: String, authority: String, dir: String, stem: String): String =
        if (dir.isEmpty()) "$scheme://$authority/$stem.m3u8" else "$scheme://$authority/$dir/$stem.m3u8"

    /** 测试与订阅源切换时清空。 */
    fun reset() {
        synchronized(mounts) { mounts.clear() }
    }
}