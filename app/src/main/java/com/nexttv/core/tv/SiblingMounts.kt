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
 *  - 读到任何一份真清单都再 [learnPlaylist] 一遍——清单里指向本机其它目录的地址，
 *    等于这台主机自己告诉我们「它还有这个出口」（1905 的 4K 主清单就写着
 *    `/ysp-cast/cast/…`，这一条让 /ysp-cast 不再需要人工登记）；
 *  - 需要兜底时 [siblings] 用同一文件名去**这台主机的其他目录**拼候选。
 *
 * 目录里出现过的文件名是通用的：`/relay/a.m3u8` 与 `/proxy/a.m3u8` 天然互为兄弟，
 * 不需要任何配置。
 */
object SiblingMounts {

    /**
     * 兜底种子：**清单里推不出来**的同名出口才需要登记。
     *
     * 正常来源是 [learnPlaylist]——主机自己的清单里写了别的目录，我们照着学。
     * 只有当某个网关既不在订阅源里暴露第二出口、清单里也不提，才需要在这里补一行。
     * 目前留的这条是为了「新装第一次就撞上坏线路」的极端情况：1905 的
     * `/relay/` ↔ `/ysp-cast/cast/`。它只是一条候选数据，不是判断逻辑，
     * 换成别的源可以整行删掉，其余部分照样工作。
     */
    private val seeds = listOf("relay" to "ysp-cast/cast")

    /** 调试与自检用：关掉种子，验证「纯靠清单学习」能不能找到同一个出口。 */
    var seedsEnabled: Boolean = true

    /** host → 目录 → 该目录供过的文件名（不含 .m3u8）。只在内存里，随进程重建。 */
    private val mounts = HashMap<String, HashMap<String, MutableSet<String>>>()

    /** host → 清单正文里出现过、但订阅源没写过的目录（顺序即发现顺序）。 */
    private val learned = HashMap<String, LinkedHashSet<String>>()

    private val MAX_HOSTS = 64
    private val MAX_STEMS_PER_MOUNT = 512
    private val MAX_LEARNED_PER_HOST = 8

    /** 分片/容器的后缀：这些地址指向媒体文件，不是另一个清单出口。 */
    private val SEGMENT_EXTENSIONS = listOf(".ts", ".m4s", ".aac", ".mp4", ".m4a", ".cmfv", ".cmfa")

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

    /**
     * 从一份真清单里学「这台主机还有哪些出口」。
     *
     * 只看指向**同一主机**的绝对地址（`/dir/x.m3u8` 或 `http(s)://host/dir/x.m3u8`）；
     * 相对路径只说明子目录，不算新出口，避免把 `1080p/` 这类码率目录当成兄弟。
     * 纯字符串运算，不额外发请求。
     */
    fun learnPlaylist(baseUrl: String, body: String) {
        val (host, baseDir, _) = split(baseUrl) ?: return
        if (body.isBlank() || !body.contains("#EXTM3U")) return
        // 只从**主清单**里学：主清单的每一行都是「另一个清单的入口」，那才是出口的候选。
        // 媒体清单里全是分片（`/ysp-cast/media/<hash>` 这种没有后缀的），学进来只会
        // 把「切片仓」误当成出口，白白多打一次 404。
        if (!body.contains("#EXT-X-STREAM-INF")) return
        var seen = 0
        body.lineSequence().forEach { raw ->
            if (seen >= 8) return@forEach
            val line = raw.trim()
            if (line.isEmpty() || line.startsWith("#")) return@forEach
            // 分片地址（.ts/.m4s/.aac…）的目录是「切片仓」，不是出口：媒体清单里
            // 一多半的行都是它，学进来只会让兜底多打一次 404。
            val path = line.substringBefore('?').lowercase()
            if (SEGMENT_EXTENSIONS.any { path.endsWith(it) }) return@forEach
            val dir = when {
                line.startsWith("/") -> line.substringBefore('?').trimEnd('/')
                    .let { it.substring(0, it.lastIndexOf('/') + 1).trim('/') }
                line.startsWith("http://", true) || line.startsWith("https://", true) -> {
                    val (entryHost, entryDir, _) = split(line) ?: return@forEach
                    if (entryHost != host) return@forEach
                    entryDir
                }
                else -> return@forEach
            }
            if (dir.isEmpty() || dir == baseDir) return@forEach
            seen++
            synchronized(mounts) {
                if (learned.size >= MAX_HOSTS && host !in learned) return@forEach
                val set = learned.getOrPut(host) { LinkedHashSet() }
                if (set.size < MAX_LEARNED_PER_HOST) set += dir
            }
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
            // 2) 主机自己的清单里提过、但订阅源没写的目录：同一台主机的另一个出口。
            learned[host].orEmpty().forEach { other ->
                if (other != dir) out += build(scheme, authority, other, stem)
            }
            // 1) 源里其它目录也供过同一个文件名：最强的证据，几乎不可能错。
            byDir.forEach { (other, stems) ->
                if (other != dir && stem in stems) out += build(scheme, authority, other, stem)
            }
            // 3) 登记的兜底种子：形状对得上才拼。
            if (seedsEnabled) seeds.forEach { (from, to) ->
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
        synchronized(mounts) {
            mounts.clear()
            learned.clear()
        }
    }
}