package com.anke.reader

import android.content.Context
import org.json.JSONObject
import java.io.File

/** 应用私有目录里的数据：配置、书缓存、图片缓存。 */
object Store {

    private var root: File? = null

    val rootDir: File get() = root!!
    val booksDir: File get() = File(rootDir, "books").apply { mkdirs() }
    val imgDir: File get() = File(rootDir, "img").apply { mkdirs() }
    val configFile: File get() = File(rootDir, "config.json")

    fun init(context: Context) {
        if (root == null) initRoot(File(context.filesDir, "anke"))
    }

    /** 指定数据根目录（单测用，绕开 Context）。 */
    fun initRoot(dir: File) {
        root = dir.apply { mkdirs() }
        File(rootDir, "books").mkdirs()
        File(rootDir, "img").mkdirs()
    }

    // ---------------------------------------------------------------- 配置

    data class Config(
        val uid: String = "",
        val cid: String = "",
        val ua: String = "",
        val base: String = "https://bbs.nga.cn",
        val commentsOpen: Boolean = false,
        val mergeShortFloors: Boolean = true,
        val minChapterChars: Int = 400,
    ) {
        val configured: Boolean get() = uid.isNotBlank() && cid.isNotBlank()
    }

    fun loadConfig(): Config {
        val f = configFile
        if (!f.isFile) return Config()
        return try {
            val o = JSONObject(f.readText(Charsets.UTF_8))
            Config(
                uid = Json.optString(o, "uid"),
                cid = Json.optString(o, "cid"),
                ua = Json.optString(o, "ua"),
                base = Json.optString(o, "base", "https://bbs.nga.cn"),
                commentsOpen = Json.optBool(o, "commentsOpen"),
                mergeShortFloors = Json.optBool(o, "mergeShortFloors", true),
                minChapterChars = Json.optInt(o, "minChapterChars", 400),
            )
        } catch (e: Exception) {
            Config()
        }
    }

    fun saveConfig(c: Config) {
        val o = JSONObject()
            .put("uid", c.uid)
            .put("cid", c.cid)
            .put("ua", c.ua)
            .put("base", c.base)
            .put("commentsOpen", c.commentsOpen)
            .put("mergeShortFloors", c.mergeShortFloors)
            .put("minChapterChars", c.minChapterChars)
        atomicWrite(configFile, o.toString(2))
    }

    /** 从整段 Cookie 里抠出 uid / cid。 */
    fun parseCookie(text: String): Pair<String, String> {
        val uid = Regex("ngaPassportUid\\s*=\\s*(\\d+)", RegexOption.IGNORE_CASE)
            .find(text)?.groupValues?.get(1) ?: ""
        val cid = Regex("ngaPassportCid\\s*=\\s*([^;\\s]+)", RegexOption.IGNORE_CASE)
            .find(text)?.groupValues?.get(1) ?: ""
        return uid to cid
    }

    // ---------------------------------------------------------------- 书

    /** 每次写书/删书都加一：Api 用它判断书架缓存是否过期。 */
    @Volatile var generation = 0
        private set

    private val memoLock = Any()

    private class Memo(val book: Book, var at: Long)

    private const val MEMO_TTL_MS = 60_000L

    // 一次只缓存一本时，A→B→A 就要重新解析几 MB 的楼层文件；留 3 本，来回翻不用重读
    private const val MEMO_MAX = 3
    private val memoBooks = object : java.util.LinkedHashMap<String, Memo>(8, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Memo>) = size > MEMO_MAX
    }

    private fun forgetMemo(id: String? = null) {
        synchronized(memoLock) {
            if (id == null) memoBooks.clear() else memoBooks.remove(id)
        }
    }

    /** 旧格式：整本一个 json（保留只为兼容老数据）。 */
    fun bookFile(id: String) = File(booksDir, "$id.json")

    /** 书籍元数据 + 章节表。 */
    fun metaFile(id: String) = File(booksDir, "$id.meta.json")

    /** 楼层：一行一楼，流式读写。 */
    fun floorsFile(id: String) = File(booksDir, "$id.floors.jsonl")

    // ---------------------------------------------------------------- 未下完的片段

    /** 分段落盘：一行一页（{"page":12,"floors":[...]}），断了下次接着用。 */
    fun partialFile(id: String) = File(booksDir, "$id.partial.jsonl")

    class Partial(val floors: MutableList<Floor>, val donePages: MutableSet<Int>)

    /** 读回上次没下完的页；文件损坏就当没有，不阻断重下。 */
    fun readPartial(id: String): Partial? {
        val f = partialFile(id)
        if (!f.isFile || f.length() == 0L) return null
        val floors = ArrayList<Floor>()
        val seen = HashSet<Long>()
        val pages = HashSet<Int>()
        return try {
            f.forEachLine { line ->
                if (line.isBlank()) return@forEachLine
                val o = JSONObject(line)
                val p = Json.optInt(o, "page", -1)
                if (p > 0) pages.add(p)
                val arr = o.optJSONArray("floors") ?: return@forEachLine
                for (i in 0 until arr.length()) {
                    val fo = arr.optJSONObject(i) ?: continue
                    val fl = Floor.from(fo)
                    if (seen.add(fl.pid)) floors.add(fl)
                }
            }
            if (pages.isEmpty()) null else Partial(floors, pages)
        } catch (e: Exception) {
            null
        }
    }

    /** 追加一页。落盘失败不中断下载（这一页下次重下就能补上）。 */
    @Synchronized
    fun appendPartialPage(id: String, page: Int, floors: List<Floor>) {
        if (floors.isEmpty()) return
        try {
            val arr = org.json.JSONArray()
            floors.forEach { arr.put(it.toJson()) }
            val line = JSONObject().put("page", page).put("floors", arr).toString()
            java.io.FileOutputStream(partialFile(id), true).use { out ->
                out.write((line + "\n").toByteArray(Charsets.UTF_8))
            }
        } catch (e: Exception) {
            // 忽略：下次重下这一页即可
        }
    }

    fun clearPartial(id: String) {
        partialFile(id).delete()
    }

    /**
     * 存一本：楼层按行流式写出，**不再把整本书序列化成一个巨大字符串**。
     * 大帖（两万多楼）那样做会直接 OutOfMemoryError。
     */
    fun saveBook(book: Book) {
        val id = book.id
        val target = floorsFile(id)
        val tmp = File(booksDir, "$id.floors.jsonl.tmp")
        val offs = IntArray(book.floors.size)
        var pos = 0L
        java.io.BufferedWriter(
            java.io.OutputStreamWriter(java.io.FileOutputStream(tmp), Charsets.UTF_8),
            1 shl 16,
        ).use { w ->
            book.floors.forEachIndexed { i, f ->
                offs[i] = pos.toInt()
                val line = f.toJson().toString() + "\n"
                pos += line.toByteArray(Charsets.UTF_8).size
                w.write(line)
            }
        }
        if (!tmp.renameTo(target)) {
            target.delete()
            tmp.renameTo(target)
        }
        // 楼层文件就位后再写偏移（带楼层字节数），避免出现「新旧偏移对错楼层」
        writeOffsets(id, offs, target.length())
        forgetMemo(id)
        atomicWrite(metaFile(id), book.metaWithChapters().toString())
        runCatching { atomicWrite(detailFile(id), Books.detailJson(book)) }
        generation++
        // 老格式的大 json 已经没用了，留着只是白占空间
        bookFile(id).delete()
    }

    /** 读一本：元数据一次读完，楼层一行一行解析。 */
    fun loadBook(id: String): Book? {
        // 阅读时每翻一章都会走这里，整本重新解析太浪费；留几本短期缓存（60 秒没访问就丢）
        synchronized(memoLock) {
            val hit = memoBooks[id]
            if (hit != null) {
                val now = System.currentTimeMillis()
                if (now - hit.at < MEMO_TTL_MS) {
                    hit.at = now
                    return hit.book
                }
                memoBooks.remove(id)
            }
        }
        val book = loadBookFromDisk(id) ?: return null
        synchronized(memoLock) { memoBooks[id] = Memo(book, System.currentTimeMillis()) }
        return book
    }

    private fun loadBookFromDisk(id: String): Book? {
        val metaF = metaFile(id)
        val fl = floorsFile(id)
        if (metaF.isFile && fl.isFile) {
            return try {
                val meta = JSONObject(metaF.readText(Charsets.UTF_8))
                val expect = Json.optInt(meta, "floorCount", 256).coerceIn(16, 1 shl 20)
                // 有偏移索引就懒加载：打开一章只解析那一章的楼；没有就整本解析（老数据）
                val offs = readOffsets(id, expect, fl.length()) ?: readOffsetsLegacy(id, expect)
                val floors: MutableList<Floor> = if (offs != null) {
                    LazyFloors(fl, offs)
                } else {
                    parseFloorsParallel(fl, expect).toMutableList()
                }
                val book = Book.fromParts(meta, floors)
                // 数据契约迁移：老 meta（schema=1，没有 authorId/onlyOp）在这里补齐并对齐楼层标记。
                // 幂等——修过一遍之后再读就是 schema=2，不会重复动。
                val oldSchema = Json.optInt(meta, "schema", 1)
                val flagsFixed = Book.migrate(book)
                // 增量保存跨 floors / offsets / meta 三个文件，中途被杀时可能留下新楼层 + 旧章节表。
                // 读到 floorCount 对不上就重建章节并回写，避免新楼「永远不进章节」。
                val floorCountMeta = Json.optInt(meta, "floorCount", -1)
                val countMismatch = floorCountMeta >= 0 && floorCountMeta != floors.size
                if (flagsFixed || countMismatch) {
                    val cfg = loadConfig()
                    book.chapters = Books.buildChapters(floors, cfg.mergeShortFloors, cfg.minChapterChars).toMutableList()
                }
                if (countMismatch) {
                    Diag.event("heal", "id" to id, "metaFloors" to floorCountMeta, "floors" to floors.size)
                    runCatching { saveBook(book) }
                    return book
                }
                if (flagsFixed || oldSchema < Book.SCHEMA) {
                    Diag.event("migrate", "id" to id, "from" to oldSchema, "to" to Book.SCHEMA,
                        "authorId" to book.authorId, "flagsFixed" to flagsFixed)
                    // 只回写 meta（章节表 + 版本号）；楼层文件下次保存时带上修正后的标记
                    runCatching { atomicWrite(metaFile(id), book.metaWithChapters().toString()) }
                }
                book
            } catch (e: OutOfMemoryError) {
                null
            } catch (e: Exception) {
                null
            }
        }

        // 老格式：整本一个 json，读完顺手转存成新格式
        if (!bookFile(id).isFile) return null
        return try {
            val book = Book.from(JSONObject(bookFile(id).readText(Charsets.UTF_8)))
            runCatching { saveBook(book) }
            book
        } catch (e: OutOfMemoryError) {
            null
        } catch (e: Exception) {
            null
        }
    }

    /**
     * 楼层文件是「一行一楼层」的 JSONL：分块并行解析。
     * 大帖（5 万楼、近 10MB）单线程 org.json 解析要 2 秒多，这是打开书最卡的一步。
     * 行顺序必须保持（楼层顺序就是阅读顺序），所以按块解析后按块序拼回去。
     */
    private fun parseFloorsParallel(file: File, expected: Int): List<Floor> {
        val lines = file.readLines(Charsets.UTF_8)
        val total = lines.size
        if (total < 400) {
            val out = ArrayList<Floor>(total)
            for (line in lines) if (line.isNotBlank()) out.add(Floor.from(JSONObject(line)))
            return out
        }
        val parts = minOf(4, maxOf(2, Runtime.getRuntime().availableProcessors() / 2))
        val chunk = (total + parts - 1) / parts
        val results = arrayOfNulls<List<Floor>>(parts)
        val pool = java.util.concurrent.Executors.newFixedThreadPool(parts)
        try {
            val futures = (0 until parts).map { p ->
                val from = p * chunk
                val to = minOf(total, from + chunk)
                pool.submit {
                    val list = ArrayList<Floor>(to - from)
                    for (k in from until to) {
                        val line = lines[k]
                        if (line.isNotBlank()) list.add(Floor.from(JSONObject(line)))
                    }
                    results[p] = list
                }
            }
            futures.forEach { it.get() }
        } finally {
            pool.shutdown()
        }
        val out = ArrayList<Floor>(expected)
        for (r in results) if (r != null) out.addAll(r)
        return out
    }

    private const val OFF_MAGIC = 0x414B4F46.toInt()

    private fun offsetsFile(id: String) = File(booksDir, "$id.offsets.bin")

    /**
     * 懒加载楼层：按需从 floors.jsonl 的字节偏移读一行并解析。
     * 打开一章只碰那几十楼，不用把整本（几 MB）都解析一遍；解析过的楼留个小 LRU。
     */
    private class LazyFloors(
        private val file: File,
        private val offs: IntArray,
    ) : AbstractMutableList<Floor>() {
        private val cache = object : java.util.LinkedHashMap<Int, Floor>(256, 0.75f, true) {
            override fun removeEldestEntry(e: MutableMap.MutableEntry<Int, Floor>) = size > 2048
        }

        override val size: Int get() = offs.size

        // 只读视图：楼层集合由下载流程整体重建，不存在原地增删
        override fun add(index: Int, element: Floor) = throw UnsupportedOperationException("read-only")
        override fun removeAt(index: Int): Floor = throw UnsupportedOperationException("read-only")
        override fun set(index: Int, element: Floor): Floor = throw UnsupportedOperationException("read-only")

        override fun get(index: Int): Floor {
            synchronized(cache) { cache[index]?.let { return it } }
            val start = offs[index]
            val end = if (index + 1 < offs.size) offs[index + 1] else file.length().toInt()
            val buf = ByteArray(end - start)
            java.io.RandomAccessFile(file, "r").use { raf ->
                raf.seek(start.toLong())
                raf.readFully(buf)
            }
            val line = String(buf, Charsets.UTF_8).trim()
            val f = Floor.from(JSONObject(line))
            synchronized(cache) { cache[index] = f }
            return f
        }
    }

    /** 写楼层时记录每行的起始字节，供上面的懒加载用。 */
    private fun writeOffsets(id: String, offs: IntArray, floorsBytes: Long): Boolean {
        val tmp = File(booksDir, "$id.offsets.bin.tmp")
        return runCatching {
            java.io.DataOutputStream(java.io.BufferedOutputStream(java.io.FileOutputStream(tmp))).use { out ->
                out.writeInt(OFF_MAGIC)
                out.writeLong(floorsBytes)
                out.writeInt(offs.size)
                offs.forEach { out.writeInt(it) }
            }
            val target = offsetsFile(id)
            if (!tmp.renameTo(target)) { target.delete(); tmp.renameTo(target) }
            true
        }.getOrDefault(false)
    }

    private fun readOffsets(id: String, expect: Int, floorsBytes: Long): IntArray? = runCatching {
        val f = offsetsFile(id)
        if (!f.isFile) return@runCatching null
        java.io.DataInputStream(java.io.BufferedInputStream(java.io.FileInputStream(f))).use { inp ->
            if (inp.readInt() != OFF_MAGIC) return@runCatching null
            // 楼层文件被替换过（字节数对不上）就作废，免得按旧偏移读到错误的行
            if (inp.readLong() != floorsBytes) return@runCatching null
            val n = inp.readInt()
            if (n != expect || n <= 0) return@runCatching null
            val arr = IntArray(n)
            for (i in 0 until n) arr[i] = inp.readInt()
            arr
        }
    }.getOrNull()

    private fun readOffsetsLegacy(id: String, expect: Int): IntArray? = runCatching {
        val f = offsetsFile(id)
        if (!f.isFile) return@runCatching null
        java.io.DataInputStream(java.io.BufferedInputStream(java.io.FileInputStream(f))).use { inp ->
            val n = inp.readInt()
            if (n != expect || n <= 0) return@runCatching null
            val arr = IntArray(n)
            for (i in 0 until n) arr[i] = inp.readInt()
            arr
        }
    }.getOrNull()

    private fun historyFile() = File(booksDir, "downloads.jsonl")

    /** 已完成的下载任务（一行一条），重启 App 后「已下载完」还能看到。 */
    fun readDownloadHistory(max: Int = 60): List<JSONObject> {
        val f = historyFile()
        if (!f.isFile) return emptyList()
        val out = ArrayList<JSONObject>()
        runCatching {
            f.forEachLine { line ->
                if (line.isBlank()) return@forEachLine
                runCatching { out.add(JSONObject(line)) }
            }
        }
        // 同一本书的同一个操作只留最近一条：反复更新/重下不该在列表里堆一串重复项
        val latest = LinkedHashMap<String, JSONObject>()
        for (o in out) {
            val key = Json.optString(o, "label")
            latest.remove(key)
            latest[key] = o
        }
        return latest.values.toList().takeLast(max)
    }

    @Synchronized
    fun appendDownloadHistory(json: String) {
        runCatching {
            val f = historyFile()
            java.io.FileOutputStream(f, true).use { out ->
                out.write((json + "\n").toByteArray(Charsets.UTF_8))
            }
            if (f.length() > 256 * 1024) {
                val keep = readDownloadHistory(60)
                atomicWrite(f, keep.joinToString("\n") { it.toString() } + "\n")
            }
        }
    }

    /**
     * 更新时只追加：新楼层都在末尾时，把行直接 append 到 floors.jsonl，重写（很小的）偏移文件，
     * 不再重写整本。返回 false 表示不适用（没有偏移文件 / 数量对不上），调用方回退全量保存。
     */
    fun appendFloors(book: Book, newFloors: List<Floor>): Boolean {
        if (newFloors.isEmpty()) return false
        // fresh 是并发抓取按「完成顺序」收集的，不能拿这个顺序当书内顺序。
        // chapters.ops/comments 的下标按 lou 排序后的 book.floors 计算，落盘必须也按 lou 排好。
        val ordered = newFloors.sortedBy { it.lou }
        val id = book.id
        val f = floorsFile(id)
        val o = offsetsFile(id)
        if (!f.isFile || !o.isFile) return false
        val oldCount = book.floors.size - ordered.size
        if (oldCount <= 0) return false
        // 防御：传入的新增楼层必须正好是 book.floors 的末尾（按同序），否则回退全量保存。
        val tailPids = (oldCount until book.floors.size).map { book.floors[it].pid }
        if (tailPids != ordered.map { it.pid }) return false
        val oldOffs = readOffsets(id, oldCount, f.length()) ?: return false
        return runCatching {
            val lines = ordered.map { it.toJson().toString() + "\n" }
            val bytes = lines.map { it.toByteArray(Charsets.UTF_8) }
            val newOffs = IntArray(bytes.size)
            var pos = f.length().toInt()
            for (i in bytes.indices) {
                newOffs[i] = pos
                pos += bytes[i].size
            }
            // 不要直接 append 活文件：写到一半被杀会留半行 JSONL，loadBook 直接返回 null。
            // 顺序复制旧字节 + 新行到 tmp，再 rename 替换；没有整本 JSON 序列化，成本仍然很低。
            val tmp = File(booksDir, "$id.floors.jsonl.tmp")
            java.io.FileInputStream(f).use { input ->
                java.io.FileOutputStream(tmp).use { out -> input.copyTo(out) }
            }
            java.io.FileOutputStream(tmp, true).use { out -> bytes.forEach { out.write(it) } }
            if (!tmp.renameTo(f)) { f.delete(); if (!tmp.renameTo(f)) return@runCatching false }
            if (!writeOffsets(id, oldOffs + newOffs, pos.toLong())) return@runCatching false
            forgetMemo(id)
            generation++
            atomicWrite(metaFile(id), book.metaWithChapters().toString())
            runCatching { atomicWrite(detailFile(id), Books.detailJson(book)) }
            true
        }.getOrDefault(false)
    }

    fun detailFile(id: String) = File(booksDir, "$id.detail.json")

    /** 打开书第一屏要的详情：保存时预生成，读取时直接返回文件内容。 */
    fun loadDetail(id: String): String? {
        // 删除书会删掉 meta / detail；单独缺 meta 时不能把孤立 detail 当成活书。
        if (!metaFile(id).isFile) return null
        val f = detailFile(id)
        if (!f.isFile) return null
        return runCatching { f.readText(Charsets.UTF_8) }.getOrNull()
    }

    /** 只读 meta（含章节表），不解析楼层——打开书的第一屏用它，省掉整本楼层的解析。 */
    fun loadMeta(id: String): JSONObject? {
        val f = metaFile(id)
        if (!f.isFile) return null
        return try { JSONObject(f.readText(Charsets.UTF_8)) } catch (e: Exception) { null }
    }

    fun listMetas(): List<JSONObject> {
        val files = booksDir.listFiles { f -> f.name.endsWith(".meta.json") } ?: return emptyList()
        return files.mapNotNull { f ->
            try {
                JSONObject(f.readText(Charsets.UTF_8))
            } catch (e: Exception) {
                null
            }
        }.sortedByDescending { Json.optString(it, "updatedAt") }
    }

    fun deleteBook(id: String) {
        generation++
        forgetMemo(id)
        bookFile(id).delete()
        metaFile(id).delete()
        floorsFile(id).delete()
        detailFile(id).delete()
        offsetsFile(id).delete()
        partialFile(id).delete()
        File(booksDir, "$id.floors.jsonl.tmp").delete()
        File(booksDir, "$id.offsets.bin.tmp").delete()
    }

    // ---------------------------------------------------------------- 工具

    fun atomicWrite(target: File, text: String) {
        target.parentFile?.mkdirs()
        val tmp = File(target.parentFile, "${target.name}.tmp")
        tmp.writeText(text, Charsets.UTF_8)
        if (!tmp.renameTo(target)) {
            target.delete()
            tmp.renameTo(target)
        }
    }

    fun imageCacheFile(url: String): File {
        // 以前用 Base64(url).take(120)：120 个 base64 字符只对应前 90 个 UTF-8 字节，
        // 长签名 URL 前 90 字节相同就永久撞缓存/串图。直接用全文 SHA-256。
        val digest = java.security.MessageDigest.getInstance("SHA-256")
            .digest(url.toByteArray(Charsets.UTF_8))
        val name = digest.joinToString("") { String.format("%02x", it.toInt() and 0xff) }
        return File(imgDir, name)
    }
}
