package com.anke.reader

import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap

/** 后台任务的进度（对应原 Node 版的 tasks Map）。 */
class Task(val id: String, val label: String) {
    @Volatile var stage: String = "准备中"
    @Volatile var current: Int = 0
    @Volatile var total: Int = 0
    @Volatile var detail: String = ""
    @Volatile var done: Boolean = false
    @Volatile var error: String = ""
    @Volatile var result: JSONObject? = null

    fun toJson(): JSONObject {
        val o = JSONObject()
            .put("id", id).put("label", label).put("stage", stage)
            .put("current", current).put("total", total).put("detail", detail)
            .put("done", done).put("error", error)
        if (result != null) o.put("result", result)
        return o
    }
}

object Tasks {
    private val map = ConcurrentHashMap<String, Task>()
    private var seq = 0

    @Synchronized
    fun create(label: String): Task {
        val t = Task("t${++seq}", label)
        map[t.id] = t
        return t
    }

    /** 同一本书同一种操作只允许一个任务在跑：重复点「更新/重下」不会叠出一堆重复记录。 */
    private val running = java.util.concurrent.ConcurrentHashMap<String, Task>()

    /** 返回 (任务, 是否新建)；已有的任务还在跑时直接复用。 */
    fun startOrGet(key: String, label: String): Pair<Task, Boolean> {
        var isNew = false
        // get -> 判 done -> put 不是原子的：两个同时到达的 POST 都会看到空/旧任务并各起一个线程。
        // ConcurrentHashMap.compute 对同一个 key 是原子的，单飞保证才真正成立。
        val t = running.compute(key) { _, cur ->
            if (cur != null && !cur.done) cur
            else { isNew = true; create(label) }
        }!!
        return t to isNew
    }

    fun get(id: String?): Task? = if (id == null) null else map[id]

    /** 同一本书的 update / reload / fixnames 共用一个 book:<id> 运行槽。 */
    fun isBookBusy(id: String): Boolean = running["book:$id"]?.let { !it.done } == true

    /** 已经落盘过的任务 id：同一个任务只写一次历史。 */
    private val persisted = java.util.Collections.synchronizedSet(HashSet<String>())

    /** 把已完成但还没落盘的任务写进历史（幂等）。 */
    fun persistFinished() {
        for (t in map.values) {
            if (t.done && persisted.add(t.id)) {
                runCatching { Store.appendDownloadHistory(t.toJson().toString()) }
            }
        }
    }

    /** 所有任务的最新状态（含历史里已完成的），下载页用。 */
    fun allJson(): String {
        persistFinished()
        val arr = org.json.JSONArray()
        val liveIds = HashSet<String>()
        for (t in map.values) {
            val o = t.toJson()
            arr.put(o)
            liveIds.add(t.id)
        }
        // 历史里跳过本轮任务（同一个 id 会出现两次）
        for (h in Store.readDownloadHistory()) {
            if (!liveIds.contains(Json.optString(h, "id"))) arr.put(h)
        }
        return org.json.JSONObject().put("count", arr.length()).put("tasks", arr).toString()
    }
}

object Api {

    /** 并发拉页数：ngapost2md 默认 2 路 + 330ms 间隔，这里提到 6 路 + 80ms，靠重试兜限流。 */

    /** 每次请求前的间隔（越小越快，但太狠会被 NGA 限流）。 */

    /** 渲染线程数：抓取和渲染分开跑，抓取吞吐不被 BBCode 渲染拖慢。 */

    fun handle(path: String, q: Query, method: String, body: String): String {
        val bodyJson = try {
            if (body.isBlank()) null else JSONObject(body)
        } catch (e: Exception) {
            null
        }
        val seg = path.trim('/').split('/')

        return when {
            path == "/api/state" -> state()
            path == "/api/config" -> saveConfig(bodyJson)
            path == "/api/config/test" -> testConfig(bodyJson)
            path == "/api/config/check" -> checkLogin()
            path == "/api/import" -> Ingest.startImport(bodyJson)
            path == "/api/task" -> taskJson(q["id"])
            path == "/api/tasks" -> Tasks.allJson()
            path == "/api/demo" -> rebuildDemo()
            path == "/api/books" -> booksJson()
            path == "/api/tests" -> testsRoute(method)
            path == "/api/update/check" -> UpdateChecker.check()

            seg.size >= 2 && seg[0] == "api" && seg[1] == "books" -> booksRoute(seg, q, bodyJson, method)

            else -> "{\"error\":\"未知接口\"}"
        }
    }

    // ------------------------------------------------------------ 书架

    @Volatile private var lastOpBackfilled = false

    /**
     * 老书的 meta 里没有 lastOpTs（这个字段是后加的），书架就显示不出「楼主更新 X 前」。
     * 启动后第一次请求书架时同步补一次：读书、算楼主最后一楼时间、写回 meta。之后不再扫。
     * （请求本身跑在后台线程，这里同步做不会卡界面；异步做过一版，前端可能先拿到旧数据。）
     */
    private fun backfillLastOp() {
        if (lastOpBackfilled) return
        lastOpBackfilled = true
        var fixed = 0
        var failed = 0
        runCatching {
            for (meta in Store.listMetas()) {
                if (Json.optLong(meta, "lastOpTs") > 0) continue
                val id = Json.optString(meta, "id")
                if (id.isEmpty()) { failed++; continue }
                val book = Store.loadBook(id)
                if (book == null) { failed++; continue }
                val ts = book.floors.lastOrNull { it.isOp }?.ts ?: 0L
                if (ts <= 0) { failed++; continue }
                meta.put("lastOpTs", ts)
                Store.atomicWrite(Store.metaFile(id), meta.toString())
                fixed++
            }
        }.onFailure { android.util.Log.w("AnkeDiag", "backfillLastOp: " + (it.message ?: "?")) }
        android.util.Log.d("AnkeDiag", "backfillLastOp fixed=$fixed failed=$failed")
    }

    @Volatile private var shelfGen = -1L
    @Volatile private var shelfCache: JSONArray? = null

    /**
     * 书架数组：只含摘要字段（不含 chapters），并按 Store.generation 缓存。
     * meta 里嵌着整份章节表，6 本书就是 3MB+，每次回书架都重读重发会卡一秒多。
     */
    private fun shelfArray(): JSONArray {
        val g = Store.generation.toLong()
        shelfCache?.let { if (shelfGen == g) return it }
        val arr = JSONArray()
        Store.listMetas().forEach { m ->
            m.remove("chapters")
            arr.put(m)
        }
        shelfCache = arr
        shelfGen = g
        return arr
    }

    private fun state(): String {
        // 书架刷新也顺手把「已完成但没人看过下载页」的任务落盘，避免重启后丢历史
        runCatching { Tasks.persistFinished() }
        backfillLastOp()
        val cfg = Store.loadConfig()
        val arr = shelfArray()
        val diag = StringBuilder()
        for (i in 0 until arr.length()) {
            val m = arr.optJSONObject(i) ?: continue
            if (diag.isNotEmpty()) diag.append(" | ")
            diag.append(Json.optString(m, "id"))
                .append(" f=").append(Json.optInt(m, "floorCount"))
                .append(" op=").append(Json.optInt(m, "opFloorCount"))
                .append(" ch=").append(Json.optInt(m, "chapterCount"))
                .append(" pg=").append(Json.optInt(m, "pages"))
        }
        android.util.Log.d("AnkeDiag", "shelf: $diag")
        val settings = JSONObject()
            .put("commentsOpen", cfg.commentsOpen)
            .put("mergeShortFloors", cfg.mergeShortFloors)
            .put("minChapterChars", cfg.minChapterChars)
        return JSONObject()
            .put("configured", cfg.configured)
            .put("version", BuildConfig.VERSION_NAME)
            .put("releases", "https://github.com/seeing-worlds/anke-reader/releases")
            .put("books", arr)
            .put("settings", settings)
            .put("uid", cfg.uid)
            .put("ua", cfg.ua)
            .toString()
    }

    private fun booksJson(): String {
        backfillLastOp()
        return JSONObject().put("books", shelfArray()).toString()
    }

    // ------------------------------------------------------------ 配置

    private fun saveConfig(body: JSONObject?): String {
        val cur = Store.loadConfig()
        var uid = cur.uid
        var cid = cur.cid
        var ua = cur.ua
        var commentsOpen = cur.commentsOpen
        var merge = cur.mergeShortFloors
        var minChars = cur.minChapterChars

        if (body != null) {
            val cookie = body.optString("cookie", "")
            if (cookie.isNotBlank()) {
                val (u, c) = Store.parseCookie(cookie)
                if (u.isNotEmpty()) uid = u
                if (c.isNotEmpty()) cid = c
            }
            // 前端始终会带上 uid / cid 两个键，留空表示「没有手动改这一项」。
            // 空串不能覆盖刚从整段 Cookie 解析出来的值，也不能把已保存的 cid 冲掉。
            val newUid = body.optString("uid", "").trim()
            val newCid = body.optString("cid", "").trim()
            if (newUid.isNotEmpty()) uid = newUid
            if (newCid.isNotEmpty()) cid = newCid
            if (body.has("ua")) ua = body.optString("ua", "").trim()
            if (body.has("commentsOpen")) commentsOpen = body.optBoolean("commentsOpen", commentsOpen)
            if (body.has("mergeShortFloors")) merge = body.optBoolean("mergeShortFloors", merge)
            if (body.has("minChapterChars")) minChars = body.optInt("minChapterChars", minChars).coerceAtLeast(0)
        }
        val next = Store.Config(uid, cid, ua, cur.base, commentsOpen, merge, minChars)
        Store.saveConfig(next)
        return JSONObject().put("ok", true).put("configured", next.configured).put("uid", next.uid).toString()
    }

    /**
     * 登录自检：拿一个必然不会有权限的 tid 探一下。
     * 返回「未登录」= Cookie 无效；返回「帖子不存在 / 权限不足」= Cookie 有效。
     */
    private fun checkLogin(): String {
        val cfg = Store.loadConfig()
        if (!cfg.configured) {
            return JSONObject().put("ok", false).put("error", "还没保存 Cookie").toString()
        }
        return try {
            val page = NgaClient(cfg).fetchPage(1, 1)
            JSONObject().put("ok", true)
                .put("detail", "登录有效（测试帖共 ${page.totalPage} 页）").toString()
        } catch (e: NgaException) {
            val msg = e.message ?: "连接失败"
            // 只有「帖子不存在 / 权限不足」能证明站点接受了登录态。
            // 断网、超时、限流、5xx 等都必须返回失败，不能误报「登录有效」。
            when (e.code) {
                4, 5, 46 -> JSONObject().put("ok", true)
                    .put("detail", "登录有效（探测结果：$msg）").toString()
                12 -> JSONObject().put("ok", false).put("error", "Cookie 无效：$msg").toString()
                else -> JSONObject().put("ok", false).put("error", "登录自检失败：$msg").toString()
            }
        } catch (e: Exception) {
            JSONObject().put("ok", false).put("error", "登录自检失败：${e.message ?: "连接失败"}").toString()
        }
    }

    private fun testConfig(body: JSONObject?): String {        val tid = body?.optLong("tid", 0L) ?: 0L
        if (tid <= 0) return "{\"ok\":false,\"error\":\"请填写帖子 tid\"}"
        return try {
            val page = NgaClient().fetchPage(tid, 1)
            JSONObject().put("ok", true).put("title", page.title)
                .put("author", page.author).put("totalPage", page.totalPage).toString()
        } catch (e: Exception) {
            JSONObject().put("ok", false).put("error", e.message ?: "连接失败").toString()
        }
    }

    // ------------------------------------------------------------ 测试书

    /** 「把某楼提取成测试书」产生的书：GET 数一下，DELETE 全删。 */
    private fun testsRoute(method: String): String {
        val metas = Store.listMetas().filter { Json.optString(it, "id").startsWith("test-") }
        if (!method.equals("DELETE", ignoreCase = true)) {
            return JSONObject().put("ok", true).put("count", metas.size).toString()
        }
        metas.forEach { Store.deleteBook(Json.optString(it, "id")) }
        return JSONObject().put("ok", true).put("deleted", metas.size).toString()
    }

    // ------------------------------------------------------------ 书详情

    /** 书详情缓存（LRU 8，按 Store.generation 失效）：同一本书反复打开不必重拼 500KB JSON。 */
    private val detailCache = object : LinkedHashMap<String, String>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>) = size > 8
    }

    /** 最近渲染过的章节 payload（LRU 8）：上一章/下一章/返回时省掉一次重渲染。 */
    private val chCache = object : LinkedHashMap<String, String>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>) = size > 8
    }

    private fun booksRoute(seg: List<String>, q: Query, body: JSONObject?, method: String): String {
        val id = seg.getOrNull(2) ?: return "{\"error\":\"缺少书籍 id\"}"
        val sub = seg.getOrNull(3)
        if (sub == null && method.equals("DELETE", ignoreCase = true)) {
            return deleteBook(id)
        }
        // 打开书的第一屏只需要章节表；楼层（可能几 MB）等真正要正文时再解析
        if (sub == null) {
            // 保存时已生成好详情 JSON：直接吐文件内容，省掉解析 meta
            Store.loadDetail(id)?.let { return it }
            val key = id + "|" + Store.generation
            synchronized(detailCache) { detailCache[key] }?.let { return it }
            val meta = Store.loadMeta(id) ?: return "{\"error\":\"书不存在\"}"
            val out = bookDetailFromMeta(meta)
            synchronized(detailCache) { detailCache[key] = out }
            // 详情返回后用户还要看一眼才点章节：后台先把楼层解析好，点进正文就是热的
            Thread { runCatching { Store.loadBook(id) } }.start()
            return out
        }
        val book = Store.loadBook(id)
            ?: return "{\"error\":\"书不存在\"}"

        return when (sub) {
            null -> bookDetail(book)
            "ch" -> {
                val i = seg.getOrNull(4)?.toIntOrNull() ?: -1
                // 同一章来回翻（上一章/下一章/返回）不必重渲染：按 书+章+Store 代次 缓存最近 8 章。
                // 不能只看 updatedAt：rebuild / 修复名字头像都会 saveBook（generation++），但不改 updatedAt。
                val key = book.id + "|" + i + "|" + Store.generation
                synchronized(chCache) { chCache[key] }?.let { return it }
                val out = Books.chapterPayload(book, i)?.toString() ?: "{\"error\":\"章节不存在\"}"
                synchronized(chCache) { chCache[key] = out }
                out
            }
            "find" -> findFloor(
                book,
                q["pid"]?.toLongOrNull() ?: 0L,
                q["lou"]?.toIntOrNull() ?: -1,
            )
            "extract" -> extractTestBook(
                book,
                q["lou"]?.toIntOrNull() ?: -1,
                q["span"]?.toIntOrNull() ?: 1,
            )
            "rawdiag" -> Repair.rawDiag(book, q["ch"]?.toIntOrNull() ?: 0)
            "flow" -> Books.flowPayload(
                book,
                q["start"]?.toIntOrNull() ?: 0,
                q["count"]?.toIntOrNull() ?: 20,
            ).toString()
            "update" -> Ingest.startUpdate(book)
            "check" -> Repair.checkUpdates(book)
            "fixnames" -> Repair.startFixNames(book)
            "reload" -> Ingest.startReload(book)
            "rebuild" -> if (Tasks.isBookBusy(id)) {
                "{\"error\":\"这本书还有更新/下载任务在运行，请等它结束再重排\"}"
            } else Repair.rebuild(id, book)
            else -> "{\"error\":\"未知接口\"}"
        }
    }

    /** 按 pid 或楼号找楼层落在哪一章（引用跨章跳转 / 跳到指定楼用）。 */
    private fun findFloor(book: Book, pid: Long, lou: Int): String {
        val idx = when {
            pid > 0 -> book.floors.indexOfFirst { it.pid == pid }
            lou >= 0 -> book.floors.indexOfFirst { it.lou == lou }
            else -> -1
        }
        if (idx >= 0) {
            val ch = book.chapters.indexOfFirst { it.ops.contains(idx) || it.comments.contains(idx) }
            val f = book.floors[idx]
            return JSONObject()
                .put("ok", ch >= 0)
                .put("ch", ch)
                .put("lou", f.lou)
                .put("pid", f.pid)
                .put("name", f.name)
                .put("ts", f.ts)
                // 正文里引用别的楼时，前端拿这段摘录补在引用条下面
                .put("excerpt", Format.excerpt(Books.renderHtml(f.raw)))
                .put("exact", true)
                .toString()
        }
        // 没这一楼（例如「只看楼主」下载的书里，这楼是别人的评论）：退一步定位到它所属的那一章
        if (lou >= 0) {
            val ch = book.chapters.indexOfLast { it.lou <= lou }
            if (ch >= 0) {
                val c = book.chapters[ch]
                return JSONObject()
                    .put("ok", true)
                    .put("ch", ch)
                    .put("lou", lou)
                    .put("exact", false)
                    .put("rangeLou", c.lou)
                    .put("rangeLastLou", c.lastLou)
                    .toString()
            }
        }
        return JSONObject().put("ok", false).toString()
    }

    /** 把某一楼（含前后几楼）重新抓取并渲染成一本独立的小书，方便反复验证排版/媒体。 */
    private fun extractTestBook(book: Book, lou: Int, spanRaw: Int): String {
        if (lou < 0) return "{\"error\":\"缺少楼号\"}"
        val span = spanRaw.coerceIn(0, 5)
        val page = (lou.coerceAtLeast(0) / 20) + 1
        val pg = NgaClient().fetchPage(book.tid, page)
        val picked = pg.floors.filter { it.lou in (lou - span)..(lou + span) }
        if (picked.isEmpty()) return "{\"error\":\"这一页没有第 $lou 楼\"}"
        val floors = picked.map { Books.toStoredFloor(it, book.authorId) }.toMutableList()
        val chapters = Books.buildChapters(floors, false, 0).toMutableList()
        val id = "test-${book.tid}-$lou"
        val now = Demo.isoNow()
        val tb = Book(
            id = id, tid = book.tid, title = "【测试】第 $lou 楼 · ${book.title.take(20)}",
            author = book.author, authorId = book.authorId, forum = book.forum,
            source = "nga", pages = 1, createdAt = now, updatedAt = now,
            floors = floors, chapters = chapters,
        )
        Store.saveBook(tb)
        return JSONObject()
            .put("ok", true).put("id", id)
            .put("chapters", chapters.size).put("floors", floors.size)
            .toString()
    }

    /**
     * 临时诊断：重新拉这一章所在的那一页 NGA 原始内容，把带媒体标记的楼层原样写进 logcat。
     * 用来确认作者贴音乐的写法（iframe / [flash] / 平台链接 / 音频直链）。
     */


    /** JSON 字符串转义（手拼详情用，省掉上千次 JSONObject 分配）。 */
    private fun jstr(s: String): String {
        val sb = StringBuilder(s.length + 2)
        sb.append('"')
        for (ch in s) {
            when (ch) {
                '"' -> sb.append("\\\"")
                '\\' -> sb.append("\\\\")
                '\n' -> sb.append("\\n")
                '\r' -> sb.append("\\r")
                '\t' -> sb.append("\\t")
                else -> if (ch < ' ') sb.append(String.format("\\u%04x", ch.code)) else sb.append(ch)
            }
        }
        sb.append('"')
        return sb.toString()
    }

    /** 用 meta（章节表 + 计数）拼书详情，不碰楼层文件。 */
    private fun bookDetailFromMeta(meta: JSONObject): String {
        val src = meta.optJSONArray("chapters") ?: JSONArray()
        var chars = 0
        // 目录只需要 i/title/preview/commentCount；chars/ts 前端用不上，别塞进 payload
        val sb = StringBuilder(src.length() * 96)
        for (i in 0 until src.length()) {
            val c = src.optJSONObject(i) ?: continue
            val ch = Json.optInt(c, "chars")
            chars += ch
            var preview = Json.optString(c, "preview")
            if (preview.length > 40) preview = preview.take(40)
            if (sb.isNotEmpty()) sb.append(',')
            sb.append("{\"i\":").append(Json.optInt(c, "i", i))
                .append(",\"title\":").append(jstr(Json.optString(c, "title")))
                .append(",\"preview\":").append(jstr(preview))
                .append(",\"commentCount\":").append(Json.optInt(c, "commentCount"))
                .append('}')
        }
        val out = StringBuilder(sb.length + 512)
        out.append("{\"id\":").append(jstr(Json.optString(meta, "id")))
            .append(",\"tid\":").append(Json.optLong(meta, "tid"))
            .append(",\"title\":").append(jstr(Json.optString(meta, "title")))
            .append(",\"author\":").append(jstr(Json.optString(meta, "author")))
            .append(",\"forum\":").append(jstr(Json.optString(meta, "forum")))
            .append(",\"source\":").append(jstr(Json.optString(meta, "source")))
            .append(",\"demo\":").append(Json.optBool(meta, "demo"))
            .append(",\"updatedAt\":").append(jstr(Json.optString(meta, "updatedAt")))
            .append(",\"stats\":{\"floors\":").append(Json.optInt(meta, "floorCount"))
            .append(",\"chapters\":").append(Json.optInt(meta, "chapterCount"))
            .append(",\"comments\":").append(Json.optInt(meta, "commentCount"))
            .append(",\"chars\":").append(chars).append('}')
            .append(",\"chapters\":[").append(sb).append("]}")
        return out.toString()
    }

    private fun bookDetail(book: Book): String {
        val chapters = JSONArray()
        book.chapters.forEach { c ->
            chapters.put(
                JSONObject().put("i", c.i).put("title", c.title).put("preview", c.preview)
                    .put("chars", c.chars).put("commentCount", c.commentCount).put("ts", c.ts),
            )
        }
        val stats = JSONObject()
            .put("floors", book.floors.size)
            .put("chapters", book.chapters.size)
            .put("comments", book.floors.count { !it.isOp })
            .put("chars", book.chapters.sumOf { it.chars })
        return JSONObject()
            .put("id", book.id).put("tid", book.tid).put("title", book.title)
            .put("author", book.author).put("forum", book.forum).put("source", book.source)
            .put("demo", book.demo).put("updatedAt", book.updatedAt)
            .put("stats", stats).put("chapters", chapters)
            .toString()
    }


    private fun rebuildDemo(): String {
        val book = Demo.build()
        Store.saveBook(book)
        return JSONObject().put("ok", true).put("id", book.id).toString()
    }

    // ------------------------------------------------------------ 下载 / 更新



    /**
     * 轻量查更新：**只看楼主有没有新楼**——读者的新回复不算「有更新」，
     * 但下载（update）本身照旧会把评论一起补齐，只是标签不亮。
     * 扫最后 6 页，找 uid == 楼主 且 pid 比本地大的楼层。
     */

    /**
     * 修复名字/头像：NGA 有时会把昵称降级成「UID:数字」、头像也不给。
     * 只按需要的那几页重抓作者信息，不动正文和分章。
     */


    /** 重下：整本重抓一遍覆盖书内内容（阅读进度按书 id 存，不受影响）。 */



    private fun taskJson(id: String?): String {
        val t = Tasks.get(id) ?: return "{\"error\":\"任务不存在\"}"
        return t.toJson().toString()
    }

    fun deleteBook(id: String): String {
        if (Tasks.isBookBusy(id)) {
            return "{\"error\":\"这本书还有更新/下载任务在运行，请等它结束再删\"}"
        }
        Store.deleteBook(id)
        return "{\"ok\":true}"
    }

    // ------------------------------------------------------------ 调试入口
    // 只被 src/debug 的调试服务调用；release 构建里 DIAG_SERVER=false，那个类根本不存在。

    internal fun debugShelfState(): String = state()

    internal fun debugBook(id: String): String {
        val book = Store.loadBook(id) ?: return "{\"error\":\"书不存在\"}"
        val head = JSONArray()
        for (i in 0 until minOf(3, book.floors.size)) head.put(floorBrief(book.floors[i]))
        val tail = JSONArray()
        for (i in maxOf(0, book.floors.size - 3) until book.floors.size) tail.put(floorBrief(book.floors[i]))
        val chHead = JSONArray()
        for (i in 0 until minOf(3, book.chapters.size)) chHead.put(chapterBrief(book, i))
        val chTail = JSONArray()
        for (i in maxOf(0, book.chapters.size - 3) until book.chapters.size) chTail.put(chapterBrief(book, i))
        return JSONObject()
            .put("id", book.id).put("tid", book.tid).put("title", book.title)
            .put("author", book.author).put("authorId", book.authorId)
            .put("forum", book.forum).put("source", book.source).put("pages", book.pages)
            .put("floors", book.floors.size)
            .put("opFloors", book.floors.count { it.isOp })
            .put("chapters", book.chapters.size)
            .put("lastPid", book.floors.maxOfOrNull { it.pid } ?: 0L)
            .put("lastOpPid", book.floors.filter { it.isOp }.maxOfOrNull { it.pid } ?: 0L)
            .put("head", head).put("tail", tail)
            .put("chapterHead", chHead).put("chapterTail", chTail)
            .toString()
    }

    private fun floorBrief(f: Floor): JSONObject = JSONObject()
        .put("lou", f.lou).put("pid", f.pid).put("uid", f.uid).put("name", f.name)
        .put("op", f.isOp).put("ts", f.ts)
        .put("avatar", f.avatar.isNotEmpty()).put("htmlLen", f.raw.length)

    private fun chapterBrief(book: Book, i: Int): JSONObject {
        val c = book.chapters[i]
        return JSONObject().put("i", i).put("lou", c.lou).put("title", c.title)
            .put("ops", c.ops.size).put("comments", c.comments.size)
            .put("chars", c.chars).put("auto", c.titleAuto)
    }

    internal fun debugFloors(id: String, from: Int, n: Int): String {
        val book = Store.loadBook(id) ?: return "{\"error\":\"书不存在\"}"
        val rows = JSONArray()
        var i = from.coerceAtLeast(0)
        val end = minOf(book.floors.size, i + n.coerceIn(1, 200))
        while (i < end) {
            rows.put(floorBrief(book.floors[i]))
            i++
        }
        return JSONObject().put("from", from).put("total", book.floors.size).put("rows", rows).toString()
    }

    internal fun debugRender(id: String, ch: Int): String {
        val book = Store.loadBook(id) ?: return "{\"error\":\"书不存在\"}"
        val payload = Books.chapterPayload(book, ch) ?: return "{\"error\":\"章节不存在\"}"
        return payload.toString()
    }

    internal fun debugAction(name: String, id: String): String {
        val book = Store.loadBook(id) ?: return "{\"error\":\"书不存在\"}"
        Diag.event("debug-action", "action" to name, "id" to id)
        return when (name) {
            "check" -> Repair.checkUpdates(book)
            "update" -> Ingest.startUpdate(book)
            "fixnames" -> Repair.startFixNames(book)
            "rebuild" -> Repair.rebuild(id, book)
            else -> "{\"error\":\"未知动作\"}"
        }
    }

    /** 一键体检：每本书的数据契约是否还成立。超 25 秒就停，别把调试服务拖死。 */
    internal fun debugSelftest(): String {
        val items = JSONArray()
        var pass = 0
        var fail = 0
        val started = System.currentTimeMillis()
        for (m in Store.listMetas()) {
            val id = Json.optString(m, "id")
            if (id.startsWith("test-")) continue
            val book = runCatching { Store.loadBook(id) }.getOrNull()
            if (book == null) {
                fail++
                items.put(JSONObject().put("id", id).put("title", Json.optString(m, "title")).put("error", "读取失败"))
                continue
            }
            val c = JSONObject()
            c.put("authorId", book.authorId > 0L)
            c.put("opFloors", book.floors.count { it.isOp } > 0)
            c.put("chapters", book.chapters.isNotEmpty())
            if (!book.demo) c.put("metaFloorsMatch", Json.optInt(m, "floorCount") == book.floors.size)
            val last = if (book.chapters.isEmpty()) null else Books.chapterPayload(book, book.chapters.size - 1)
            c.put("lastChapterBody", (last?.optString("body")?.length ?: 0) > 0)
            var ok = true
            val names = c.names()
            if (names != null) for (k in 0 until names.length()) {
                if (!c.optBoolean(names.getString(k), false)) ok = false
            }
            if (ok) pass++ else fail++
            items.put(JSONObject().put("id", id).put("title", Json.optString(m, "title")).put("ok", ok).put("checks", c))
            if (System.currentTimeMillis() - started > 25_000L) {
                items.put(JSONObject().put("id", "…").put("note", "超过 25 秒预算，剩余书跳过"))
                break
            }
        }
        return JSONObject().put("ok", fail == 0).put("pass", pass).put("fail", fail)
            .put("items", items).toString()
    }
}
