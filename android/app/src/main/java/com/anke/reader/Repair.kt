package com.anke.reader

import org.json.JSONObject

object Repair {
    internal fun rawDiag(book: Book, chIdx: Int): String {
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
        val page = (ch.lou.coerceAtLeast(0) / 20) + 1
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
    internal fun rebuild(id: String, book: Book): String {
        val cfg = Store.loadConfig()
        book.chapters = Books.buildChapters(book.floors, cfg.mergeShortFloors, cfg.minChapterChars).toMutableList()
        Store.saveBook(book)
        return JSONObject().put("ok", true).put("chapters", book.chapters.size).toString()
    }
    /**
     * 纯判定：给定扫到的楼层（最后几页），算出 hasNew / hasOpNew。
     * hasNew = 有任何新楼（含评论，用来触发补下）；hasOpNew = 楼主发了新楼（用来亮标签）。
     * 抽出来是为了能离线单测——这两个布尔是「有更新」逻辑的全部。
     */
    internal fun verdict(book: Book, scanned: List<NgaRawFloor>): Pair<Boolean, Boolean> =
        verdict(book, scanned, book.floors.lastOrNull()?.pid ?: 0L, lastOpPid(book))

    /** 同 verdict，但 known pid 由调用方一次算好——不要在扫描循环里反复遍历整本懒加载楼层。 */
    internal fun verdict(
        book: Book,
        scanned: List<NgaRawFloor>,
        knownPid: Long,
        knownOpPid: Long,
    ): Pair<Boolean, Boolean> {
        val opNew = book.authorId > 0L && scanned.any { it.uid == book.authorId && it.pid > knownOpPid }
        // 只看楼主的书不会保存评论；新评论不能触发 hasNew，否则每次检查都会排一个「新增 0 楼」的空更新。
        val anyNew = if (book.onlyOp) opNew else scanned.any { it.pid > knownPid }
        return anyNew to opNew
    }

    private fun lastOpPid(book: Book): Long {
        // 从后往前找，通常一两次 get 就命中；不要再 filter 整本（LazyFloors 会把全书逐楼读一遍）。
        var i = book.floors.size - 1
        while (i >= 0) {
            val f = book.floors[i]
            if (f.isOp) return f.pid
            i--
        }
        return 0L
    }

    internal data class UpdateScan(val hasNew: Boolean, val hasOpNew: Boolean, val totalPage: Int)

    /**
     * 查更新。最常见的「没有更新」只发 1 次请求：先拉上次的最后一页，
     * 它的 totalPage 没长、页内最大 pid 也没新，就直接结束。
     * 同时避免对整本 LazyFloors 做 maxOf/filter（那是 O(全书楼层) 的随机读）。
     */
    internal fun scanUpdates(book: Book, fetchPage: (Int) -> NgaPage): UpdateScan {
        val knownPid = book.floors.lastOrNull()?.pid ?: 0L
        val knownOpPid = lastOpPid(book)
        val knownPages = book.pages.coerceAtLeast(1)
        fun check(pg: NgaPage): Pair<Boolean, Boolean> =
            verdict(book, pg.floors, knownPid, knownOpPid)

        val probe = fetchPage(knownPages)
        var total = probe.totalPage
        // 老接口有时只在 page=1 带 totalPage；parsePage 缺省会当 1。
        // 对多页书出现 total=1 视为可能缺失，回首页拿一次真实总数。
        if (knownPages > 1 && total <= 1) total = fetchPage(1).totalPage
        var scanned = check(probe)
        if (total <= knownPages) {
            // 页数没变，新楼只会追加在原来的最后一页（短帖）里。
            if (total < knownPages) {
                val tail = fetchPage(total)
                total = tail.totalPage
                scanned = check(tail)
            }
            return UpdateScan(scanned.first, scanned.second, total)
        }

        // totalPage 增加本身已经证明有新楼（只看楼主时还要看新增页里有没有楼主）。
        val clearlyNew = !book.onlyOp
        var opNew = scanned.second
        // 最多补扫最新 3 页；新楼在旧最后一页的尾巴时 probe 已经扫过。
        val stop = maxOf(knownPages + 1, total - 2)
        var p = total
        while (!opNew && p >= stop) {
            if (p != knownPages) {
                val pg = fetchPage(p)
                opNew = opNew || check(pg).second
            }
            p--
        }
        val anyNew = if (book.onlyOp) opNew else clearlyNew || scanned.first
        return UpdateScan(anyNew, opNew, total)
    }

    internal fun checkUpdates(book: Book): String {
        if (book.demo) return JSONObject().put("ok", true).put("hasNew", false).toString()
        if (!NgaClient(Store.loadConfig()).configured) {
            return JSONObject().put("ok", false).put("error", "未配置 Cookie").toString()
        }
        return try {
            val client = NgaClient()
            var calls = 0
            val scan = scanUpdates(book) { p ->
                if (calls++ > 0) Thread.sleep(PAGE_DELAY_MS)
                client.fetchPage(book.tid, p)
            }
            Diag.event("check", "id" to book.id, "total" to scan.totalPage, "hasNew" to scan.hasNew,
                "hasOpNew" to scan.hasOpNew, "knownPid" to (book.floors.lastOrNull()?.pid ?: 0L),
                "knownOpPid" to lastOpPid(book), "author" to book.authorId, "pages" to book.pages,
                "requests" to calls)
            JSONObject()
                .put("ok", true)
                .put("hasNew", scan.hasNew)
                .put("hasOpNew", scan.hasOpNew)
                .put("totalPage", scan.totalPage)
                .put("newPages", (scan.totalPage - book.pages).coerceAtLeast(0))
                .toString()
        } catch (e: Exception) {
            JSONObject().put("ok", false).put("error", e.message ?: "检查失败").toString()
        }
    }
    internal fun startFixNames(book: Book): String {
        if (book.demo) return JSONObject().put("error", "演示书不需要修复").toString()
        // 与 update / reload 用同一把按书互斥的 key：修复在后台逐页抓，不能拿旧 Book 快照
        // 和同时进行的更新/重下互写同一本书。
        val (task, isNew) = Tasks.startOrGet("book:${book.id}", "修复名字 ${book.title}")
        if (!isNew) return JSONObject().put("taskId", task.id).toString()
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
        Diag.event("fixnames", "id" to book.id, "pages" to pages.size, "fixed" to fixed)
        if (fixed > 0) Store.saveBook(book)
        task.stage = "完成"
        task.detail = "修复 $fixed 楼的名字/头像"
        task.result = JSONObject().put("fixed", fixed)
        task.done = true
    }
}
