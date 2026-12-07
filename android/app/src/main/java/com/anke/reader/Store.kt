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

    private val memoLock = Any()
    private var memoId: String? = null
    private var memoBook: Book? = null
    private var memoAt = 0L

    private const val MEMO_TTL_MS = 60_000L

    private fun forgetMemo(id: String? = null) {
        synchronized(memoLock) {
            if (id == null || id == memoId) {
                memoId = null
                memoBook = null
                memoAt = 0L
            }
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
        java.io.BufferedWriter(
            java.io.OutputStreamWriter(java.io.FileOutputStream(tmp), Charsets.UTF_8),
            1 shl 16,
        ).use { w ->
            book.floors.forEach { f ->
                w.write(f.toJson().toString())
                w.write("\n")
            }
        }
        if (!tmp.renameTo(target)) {
            target.delete()
            tmp.renameTo(target)
        }
        forgetMemo(id)
        atomicWrite(metaFile(id), book.metaWithChapters().toString())
        // 老格式的大 json 已经没用了，留着只是白占空间
        bookFile(id).delete()
    }

    /** 读一本：元数据一次读完，楼层一行一行解析。 */
    fun loadBook(id: String): Book? {
        // 阅读时每翻一章都会走这里，整本重新解析太浪费；留一份短期缓存（60 秒没访问就丢）
        synchronized(memoLock) {
            val hit = memoBook
            if (hit != null && memoId == id && System.currentTimeMillis() - memoAt < MEMO_TTL_MS) {
                memoAt = System.currentTimeMillis()
                return hit
            }
        }
        val book = loadBookFromDisk(id) ?: return null
        synchronized(memoLock) {
            memoId = id
            memoBook = book
            memoAt = System.currentTimeMillis()
        }
        return book
    }

    private fun loadBookFromDisk(id: String): Book? {
        val metaF = metaFile(id)
        val fl = floorsFile(id)
        if (metaF.isFile && fl.isFile) {
            return try {
                val meta = JSONObject(metaF.readText(Charsets.UTF_8))
                val floors = ArrayList<Floor>(Json.optInt(meta, "floorCount", 256).coerceIn(16, 1 shl 20))
                fl.bufferedReader(Charsets.UTF_8).useLines { lines ->
                    for (line in lines) {
                        if (line.isNotBlank()) floors.add(Floor.from(JSONObject(line)))
                    }
                }
                val book = Book.fromParts(meta, floors)
                // 1.0.0 之前的 meta 没存 authorId，读回来是 0；后果是更新时新楼层全被当成「不是楼主」，
                // 楼主新发的内容被塞进评论、章节也不再增长。这里反推 authorId 并按 uid 重判每层是不是楼主。
                if (book.authorId <= 0L) {
                    // 优先用现成的 isOp 标记；如果全丢了，退回「0 楼作者」这个经验值（0 楼通常是楼主）
                    book.authorId = floors.firstOrNull { it.isOp }?.uid
                        ?: floors.firstOrNull { it.lou == 0 }?.uid
                        ?: 0L
                }
                if (book.authorId > 0L) {
                    var flagChanged = false
                    for (f in floors) {
                        val op = f.uid == book.authorId
                        if (f.isOp != op) {
                            f.isOp = op
                            flagChanged = true
                        }
                    }
                    if (flagChanged) {
                        val cfg = loadConfig()
                        book.chapters = Books.buildChapters(floors, cfg.mergeShortFloors, cfg.minChapterChars).toMutableList()
                        // 只回写章节表到 meta；楼层文件下次保存时带上修正后的标记
                        runCatching { atomicWrite(metaFile(id), book.metaWithChapters().toString()) }
                    }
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

    fun writeBook(bookJson: String, meta: JSONObject) {
        val id = meta.optString("id")
        atomicWrite(bookFile(id), bookJson)
        atomicWrite(metaFile(id), meta.toString(2))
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
        forgetMemo(id)
        bookFile(id).delete()
        metaFile(id).delete()
        floorsFile(id).delete()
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
        val h = android.util.Base64.encodeToString(
            url.toByteArray(Charsets.UTF_8),
            android.util.Base64.URL_SAFE or android.util.Base64.NO_WRAP or android.util.Base64.NO_PADDING,
        ).take(120)
        return File(imgDir, h)
    }
}
