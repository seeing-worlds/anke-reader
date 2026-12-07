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

    fun get(id: String?): Task? = if (id == null) null else map[id]
}

object Api {

    /** 并发拉页数：ngapost2md 默认 2 路 + 330ms 间隔，这里提到 6 路 + 80ms，靠重试兜限流。 */
    private const val CONCURRENCY = 6

    /** 每次请求前的间隔（越小越快，但太狠会被 NGA 限流）。 */
    private const val PAGE_DELAY_MS = 80L

    /** 渲染线程数：抓取和渲染分开跑，抓取吞吐不被 BBCode 渲染拖慢。 */
    private const val RENDER_THREADS = 4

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
            path == "/api/import" -> startImport(bodyJson)
            path == "/api/task" -> taskJson(q["id"])
            path == "/api/demo" -> rebuildDemo()
            path == "/api/books" -> booksJson()
            path == "/api/tests" -> testsRoute(method)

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

    private fun state(): String {
        backfillLastOp()
        val cfg = Store.loadConfig()
        val arr = JSONArray()
        Store.listMetas().forEach { arr.put(it) }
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
            .put("books", arr)
            .put("settings", settings)
            .put("uid", cfg.uid)
            .put("ua", cfg.ua)
            .toString()
    }

    private fun booksJson(): String {
        backfillLastOp()
        val arr = JSONArray()
        Store.listMetas().forEach { arr.put(it) }
        return JSONObject().put("books", arr).toString()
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
            if (body.has("uid")) uid = body.optString("uid", "").trim()
            if (body.has("cid")) cid = body.optString("cid", "").trim()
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
        } catch (e: Exception) {
            val msg = e.message ?: "连接失败"
            if (msg.contains("未登录")) {
                JSONObject().put("ok", false).put("error", "Cookie 无效：$msg").toString()
            } else {
                JSONObject().put("ok", true)
                    .put("detail", "登录有效（探测结果：$msg）").toString()
            }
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

    private fun booksRoute(seg: List<String>, q: Query, body: JSONObject?, method: String): String {
        val id = seg.getOrNull(2) ?: return "{\"error\":\"缺少书籍 id\"}"
        val sub = seg.getOrNull(3)
        if (sub == null && method.equals("DELETE", ignoreCase = true)) {
            return deleteBook(id)
        }
        val book = Store.loadBook(id)
            ?: return "{\"error\":\"书不存在\"}"

        return when (sub) {
            null -> bookDetail(book)
            "ch" -> {
                val i = seg.getOrNull(4)?.toIntOrNull() ?: -1
                Books.chapterPayload(book, i)?.toString() ?: "{\"error\":\"章节不存在\"}"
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
            "rawdiag" -> rawDiag(book, q["ch"]?.toIntOrNull() ?: 0)
            "flow" -> Books.flowPayload(
                book,
                q["start"]?.toIntOrNull() ?: 0,
                q["count"]?.toIntOrNull() ?: 20,
            ).toString()
            "update" -> startUpdate(book)
            "check" -> checkUpdates(book)
            "fixnames" -> startFixNames(book)
            "reload" -> startReload(book)
            "rebuild" -> rebuild(id, book)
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
                .put("excerpt", Format.excerpt(f.html))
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
        val page = ((lou - 1).coerceAtLeast(0) / 20) + 1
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
    private fun rawDiag(book: Book, chIdx: Int): String {
        val ch = book.chapters.getOrNull(chIdx) ?: return "{\"error\":\"章节不存在\"}"
        // 先把自己存下来的 HTML 打出来，确认渲染器到底产出了什么
        val payload = Books.chapterPayload(book, chIdx)
        val body = payload?.optString("body").orEmpty()
        android.util.Log.i("AnkeDiag", "STORED body.hasAudio=" + body.contains("<audio") +
            " len=" + body.length + " head=" + body.take(400).replace("\n", " "))
        val comments = payload?.optJSONArray("comments")
        if (comments != null) {
            for (i in 0 until comments.length()) {
                val c = comments.optJSONObject(i) ?: continue
                val h = c.optString("html")
                if (h.contains("audio") || h.contains("nga-audio")) {
                    android.util.Log.i("AnkeDiag", "STORED comment lou=" + c.optInt("lou") +
                        " html=" + h.take(500).replace("\n", " "))
                }
            }
        }
        val page = ((ch.lou - 1).coerceAtLeast(0) / 20) + 1
        val pg = NgaClient().fetchPage(book.tid, page)
        val hit = Regex(
            "iframe|embed|object|<video|<audio|\\[flash|music\\.163|y\\.qq|kugou|bilibili|\\.mp3|\\.m4a|BGM",
            RegexOption.IGNORE_CASE,
        )
        var n = 0
        for (f in pg.floors) {
            if (f.lou < ch.lou || f.lou > ch.lastLou + 2) continue
            val raw = f.raw
            if (hit.containsMatchIn(raw)) {
                n++
                android.util.Log.i("AnkeDiag", "lou=${f.lou} len=${raw.length} RAW=" + raw.take(1600).replace("\n", "\\n"))
            }
        }
        // 没有命中也要留一份原文，看看究竟长什么样
        if (n == 0) {
            for (f in pg.floors) {
                if (f.lou < ch.lou || f.lou > ch.lastLou) continue
                android.util.Log.i("AnkeDiag", "nouhit lou=${f.lou} RAW=" + f.raw.take(1200).replace("\n", "\\n"))
            }
        }
        return JSONObject().put("ok", true).put("page", page).put("hits", n).toString()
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

    private fun rebuild(id: String, book: Book): String {
        val cfg = Store.loadConfig()
        book.chapters = Books.buildChapters(book.floors, cfg.mergeShortFloors, cfg.minChapterChars).toMutableList()
        Store.saveBook(book)
        return JSONObject().put("ok", true).put("chapters", book.chapters.size).toString()
    }

    private fun rebuildDemo(): String {
        val book = Demo.build()
        Store.saveBook(book)
        return JSONObject().put("ok", true).put("id", book.id).toString()
    }

    // ------------------------------------------------------------ 下载 / 更新

    private fun startImport(body: JSONObject?): String {
        val tid = body?.optLong("tid", 0L) ?: 0L
        if (tid <= 0) return "{\"error\":\"缺少 tid\"}"
        val onlyOp = body?.optBoolean("onlyOp", false) ?: false
        val maxPages = body?.optInt("maxPages", 0) ?: 0
        val task = Tasks.create("下载帖子 $tid")
        Thread {
            try {
                doImport(task, tid, onlyOp, maxPages)
            } catch (e: Exception) {
                task.error = e.message ?: e.toString()
                task.stage = "失败"
                task.done = true
            }
        }.start()
        return JSONObject().put("taskId", task.id).toString()
    }

    private fun doImport(task: Task, tid: Long, onlyOp: Boolean, maxPages: Int, replace: Book? = null) {
        val client = NgaClient()
        if (!client.configured) throw NgaException("请先在设置里填入 NGA Cookie（ngaPassportUid / ngaPassportCid）")

        // 分段落盘：上次没下完的页还在磁盘上，这次接着下，不从头来
        val saved = Store.readPartial(tid.toString())
        val donePages = java.util.concurrent.ConcurrentHashMap.newKeySet<Int>()
        saved?.donePages?.let { donePages.addAll(it) }
        val collected = java.util.concurrent.ConcurrentHashMap<Long, Floor>()
        saved?.floors?.forEach { collected.putIfAbsent(it.pid, it) }

        task.stage = if (saved == null) "获取第 1 页" else "接着上次下（已有 ${donePages.size} 页）"
        var pages = 1
        var authorId = 0L
        lateinit var first: NgaPage

        try {
            first = client.fetchPage(tid, 1)
            authorId = first.authorId
            pages = if (maxPages > 0) minOf(first.totalPage, maxPages) else first.totalPage
            task.total = pages
            task.current = donePages.size.coerceAtMost(pages)

            // 抓取和渲染分成两段流水线：抓取线程只管拿页（不被渲染拖慢），
            // 渲染在线程池里并行做，中间的页队列有上限，内存不会失控。
            fun stage(page: NgaPage): List<Floor> {
                val fresh = ArrayList<Floor>()
                for (f in page.floors) {
                    if (f.lou < 0) continue
                    if (onlyOp && f.uid != authorId) continue
                    val stored = Books.toStoredFloor(f, authorId, dropSubs = onlyOp)
                    if (collected.putIfAbsent(f.pid, stored) == null) fresh.add(stored)
                }
                return fresh
            }

            // 第 1 页也要落盘，否则断点永远从第 2 页起
            if (donePages.add(1)) Store.appendPartialPage(tid.toString(), 1, stage(first)) else stage(first)

            if (pages > 1) {
                val done = java.util.concurrent.atomic.AtomicInteger(donePages.size)
                val errs = java.util.Collections.synchronizedList(ArrayList<Exception>())
                // 队列里一起带页号：渲染线程落盘时要按页记
                val queue = java.util.concurrent.LinkedBlockingQueue<Pair<Int, NgaPage>>(96)
                val fetching = java.util.concurrent.atomic.AtomicBoolean(true)

                val renderPool = java.util.concurrent.Executors.newFixedThreadPool(RENDER_THREADS)
                repeat(RENDER_THREADS) {
                    renderPool.submit {
                        while (true) {
                            val item = queue.poll(200, java.util.concurrent.TimeUnit.MILLISECONDS)
                            if (item != null) {
                                val fresh = stage(item.second)
                                // 每下完一页就追加一段到磁盘：断了也不白下
                                if (donePages.add(item.first)) Store.appendPartialPage(tid.toString(), item.first, fresh)
                            } else if (!fetching.get() && queue.isEmpty()) {
                                return@submit
                            }
                        }
                    }
                }

                val pool = java.util.concurrent.Executors.newFixedThreadPool(CONCURRENCY)
                task.stage = "并发获取 2-$pages 页（$CONCURRENCY 路）"
                for (p in 2..pages) {
                    if (donePages.contains(p)) continue
                    pool.submit {
                        try {
                            Thread.sleep(PAGE_DELAY_MS)
                            val pg = client.fetchPage(tid, p)
                            queue.put(p to pg)
                            val n = done.incrementAndGet()
                            task.current = n
                            task.stage = "已获取 $n/$pages 页"
                        } catch (e: Exception) {
                            // 一页失败就算失败：记下来，并立刻停掉还在排队的页
                            errs.add(e)
                            pool.shutdownNow()
                        }
                    }
                }
                pool.shutdown()
                pool.awaitTermination(60, java.util.concurrent.TimeUnit.MINUTES)
                fetching.set(false)
                renderPool.shutdown()
                renderPool.awaitTermination(30, java.util.concurrent.TimeUnit.MINUTES)
                if (errs.isNotEmpty()) throw errs.first()
            }
        } catch (e: Exception) {
            // 一页都没存下时，把原始原因原样报出来
            if (donePages.isEmpty()) throw e
            val reason = (if (e is NgaException) e.message else e.toString()).orEmpty()
            throw NgaException(
                "下载中断：已保存 ${donePages.size}/$pages 页、${collected.size} 楼" +
                    if (reason.isBlank()) "" else "（$reason）",
            )
        }

        task.stage = "整理楼层"
        val floors = collected.values.sortedBy { it.lou }.toMutableList()
        val cfg = Store.loadConfig()
        val chapters = Books.buildChapters(floors, cfg.mergeShortFloors, cfg.minChapterChars).toMutableList()
        val now = Demo.isoNow()
        val book = Book(
            id = tid.toString(), tid = tid,
            title = first.title.ifBlank { "帖子 $tid" },
            author = first.author, authorId = authorId, forum = first.forum,
            source = "nga", pages = pages,
            // 重下时保留最初的创建时间；书 id 不变，阅读进度（按 id 存）不受影响
            createdAt = replace?.createdAt ?: now, updatedAt = now,
            floors = floors, chapters = chapters,
        )
        Store.saveBook(book)
        Store.clearPartial(tid.toString())
        task.stage = "完成"
        task.detail = "共 ${floors.size} 楼，${chapters.size} 章"
        task.result = JSONObject().put("id", book.id).put("chapterCount", chapters.size)
            .put("floorCount", floors.size)
        task.done = true
    }

    /**
     * 轻量查更新：**只看楼主有没有新楼**——读者的新回复不算「有更新」，
     * 但下载（update）本身照旧会把评论一起补齐，只是标签不亮。
     * 扫最后 6 页，找 uid == 楼主 且 pid 比本地大的楼层。
     */
    private fun checkUpdates(book: Book): String {
        if (book.demo) return JSONObject().put("ok", true).put("hasNew", false).toString()
        if (!NgaClient(Store.loadConfig()).configured) {
            return JSONObject().put("ok", false).put("error", "未配置 Cookie").toString()
        }
        return try {
            val client = NgaClient()
            val first = client.fetchPage(book.tid, 1)
            val total = first.totalPage
            val author = book.authorId
            val knownOpPid = book.floors.filter { it.isOp }.maxOfOrNull { it.pid } ?: 0L
            val knownPid = book.floors.maxOfOrNull { it.pid } ?: 0L
            var opNew = false
            var anyNew = false
            if (total > 0) {
                // 只看最后 3 页（60 楼）：楼主这么长的跨度都没发帖，就等于没有新章
                val fromPage = (total - 2).coerceAtLeast(1)
                var p = total
                while (p >= fromPage) {
                    if (p != total) Thread.sleep(PAGE_DELAY_MS)
                    val pg = client.fetchPage(book.tid, p)
                    if (pg.floors.any { it.pid > knownPid }) anyNew = true
                    if (author > 0L) {
                        val opMax = pg.floors.filter { it.uid == author }.maxOfOrNull { it.pid } ?: 0L
                        if (opMax > knownOpPid) opNew = true
                    }
                    if (anyNew && opNew) break
                    p--
                }
            }
            JSONObject()
                .put("ok", true)
                .put("hasNew", anyNew)
                .put("hasOpNew", opNew)
                .put("totalPage", total)
                .put("newPages", (total - book.pages).coerceAtLeast(0))
                .toString()
        } catch (e: Exception) {
            JSONObject().put("ok", false).put("error", e.message ?: "检查失败").toString()
        }
    }

    /**
     * 修复名字/头像：NGA 有时会把昵称降级成「UID:数字」、头像也不给。
     * 只按需要的那几页重抓作者信息，不动正文和分章。
     */
    private fun startFixNames(book: Book): String {
        if (book.demo) return JSONObject().put("error", "演示书不需要修复").toString()
        val task = Tasks.create("修复名字 ${book.title}")
        Thread {
            try {
                doFixNames(task, book)
            } catch (e: Exception) {
                task.error = e.message ?: e.toString()
                task.stage = "失败"
                task.done = true
            }
        }.start()
        return JSONObject().put("taskId", task.id).toString()
    }

    private fun doFixNames(task: Task, book: Book) {
        val client = NgaClient()
        if (!client.configured) throw NgaException("请先在设置里填入 NGA Cookie")
        val uidName = Regex("^UID[:：]\\s*\\d+$")
        val byPage = LinkedHashMap<Int, MutableList<Int>>()
        book.floors.forEachIndexed { i, f ->
            if (uidName.matches(f.name.trim()) || f.avatar.isEmpty() && uidName.matches(f.name.trim())) {
                byPage.getOrPut(f.lou / 20 + 1) { ArrayList() }.add(i)
            }
        }
        val pages = byPage.keys.sorted()
        if (pages.isEmpty()) {
            task.stage = "完成"
            task.detail = "没有需要修复的楼层"
            task.done = true
            return
        }
        task.total = pages.size
        var fixed = 0
        var done = 0
        for (p in pages) {
            task.stage = "重抓第 $p 页"
            val resp = client.fetchPage(book.tid, p)
            val byLou = resp.floors.associateBy { it.lou }
            for (i in byPage[p]!!) {
                val f = book.floors[i]
                val raw = byLou[f.lou] ?: continue
                val newName = raw.name.trim()
                if (newName.isEmpty() || uidName.matches(newName)) continue
                if (f.name != newName || f.avatar != raw.avatar) {
                    f.name = newName
                    f.avatar = raw.avatar
                    fixed++
                }
            }
            done++
            task.current = done
            Thread.sleep(PAGE_DELAY_MS)
        }
        if (fixed > 0) Store.saveBook(book)
        task.stage = "完成"
        task.detail = "修复 $fixed 楼的名字/头像"
        task.result = JSONObject().put("fixed", fixed)
        task.done = true
    }

    /** 重下：整本重抓一遍覆盖书内内容（阅读进度按书 id 存，不受影响）。 */
    private fun startReload(book: Book): String {
        if (book.demo) return "{\"error\":\"演示书不能重下\"}"
        val task = Tasks.create("重新下载 ${book.title}")
        Thread {
            try {
                doImport(task, book.tid, false, 0, book)
            } catch (e: Exception) {
                task.error = e.message ?: e.toString()
                task.stage = "下载失败"
                task.done = true
            }
        }.start()
        return JSONObject().put("taskId", task.id).toString()
    }

    private fun startUpdate(book: Book): String {
        if (book.demo) return "{\"error\":\"演示书不能更新\"}"
        val task = Tasks.create("更新 ${book.title}")
        Thread {
            try {
                doUpdate(task, book)
            } catch (e: Exception) {
                task.error = e.message ?: e.toString()
                task.stage = "失败"
                task.done = true
            }
        }.start()
        return JSONObject().put("taskId", task.id).toString()
    }

    private fun doUpdate(task: Task, book: Book) {
        val client = NgaClient()
        if (!client.configured) throw NgaException("请先在设置里填入 NGA Cookie")
        // 6 路并发都在往这个集合里加，普通 HashSet 会丢楼甚至死循环
        val known = java.util.concurrent.ConcurrentHashMap.newKeySet<Long>()
            .apply { book.floors.forEach { add(it.pid) } }
        val startPage = book.pages.coerceAtLeast(1)
        task.stage = "检查更新…"
        val first = client.fetchPage(book.tid, startPage)
        val totalPage = first.totalPage
        task.total = totalPage
        task.current = startPage

        // 同样边抓边渲染，原始 BBCode 不留
        val fresh = java.util.concurrent.ConcurrentLinkedQueue<Floor>()
        fun absorb(page: NgaPage) {
            for (f in page.floors) {
                if (f.lou < 0) continue
                if (known.add(f.pid)) fresh.add(Books.toStoredFloor(f, book.authorId))
            }
        }
        absorb(first)

        if (totalPage > startPage) {
            val done = java.util.concurrent.atomic.AtomicInteger(startPage)
            val errs = java.util.Collections.synchronizedList(ArrayList<Exception>())
            val pool = java.util.concurrent.Executors.newFixedThreadPool(CONCURRENCY)
            task.stage = "并发获取 $startPage-$totalPage 页（$CONCURRENCY 路）"
            for (p in (startPage + 1)..totalPage) {
                pool.submit {
                    try {
                        Thread.sleep(PAGE_DELAY_MS)
                        absorb(client.fetchPage(book.tid, p))
                        val n = done.incrementAndGet()
                        task.current = n
                        task.stage = "已获取 $n/$totalPage 页"
                    } catch (e: Exception) {
                        errs.add(e)
                        pool.shutdownNow()
                    }
                }
            }
            pool.shutdown()
            pool.awaitTermination(60, java.util.concurrent.TimeUnit.MINUTES)
            if (errs.isNotEmpty()) throw errs.first()
        }

        val added = fresh.size
        if (added > 0) {
            book.floors.addAll(fresh)
            book.floors.sortBy { it.lou }
            val cfg = Store.loadConfig()
            book.chapters = Books.buildChapters(book.floors, cfg.mergeShortFloors, cfg.minChapterChars).toMutableList()
            val updated = Book(
                id = book.id, tid = book.tid, title = book.title, author = book.author,
                authorId = book.authorId, forum = book.forum, source = book.source,
                pages = totalPage, createdAt = book.createdAt, updatedAt = Demo.isoNow(),
                floors = book.floors, chapters = book.chapters,
            )
            Store.saveBook(updated)
        }
        task.stage = "完成"
        task.detail = if (added > 0) "新增 $added 楼" else "已是最新"
        task.result = JSONObject().put("id", book.id).put("added", added)
        task.done = true
    }

    private fun taskJson(id: String?): String {
        val t = Tasks.get(id) ?: return "{\"error\":\"任务不存在\"}"
        return t.toJson().toString()
    }

    fun deleteBook(id: String): String {
        Store.deleteBook(id)
        return "{\"ok\":true}"
    }
}
