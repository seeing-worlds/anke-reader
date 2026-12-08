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
    internal fun verdict(book: Book, scanned: List<NgaRawFloor>): Pair<Boolean, Boolean> {
        val knownPid = book.floors.maxOfOrNull { it.pid } ?: 0L
        val knownOpPid = book.floors.filter { it.isOp }.maxOfOrNull { it.pid } ?: 0L
        val anyNew = scanned.any { it.pid > knownPid }
        val opNew = book.authorId > 0L && scanned.any { it.uid == book.authorId && it.pid > knownOpPid }
        return anyNew to opNew
    }

    internal fun checkUpdates(book: Book): String {
        if (book.demo) return JSONObject().put("ok", true).put("hasNew", false).toString()
        if (!NgaClient(Store.loadConfig()).configured) {
            return JSONObject().put("ok", false).put("error", "未配置 Cookie").toString()
        }
        return try {
            val client = NgaClient()
            val first = client.fetchPage(book.tid, 1)
            val total = first.totalPage
            val author = book.authorId
            val knownPid = book.floors.maxOfOrNull { it.pid } ?: 0L
            val knownOpPid = book.floors.filter { it.isOp }.maxOfOrNull { it.pid } ?: 0L
            val scanned = ArrayList<NgaRawFloor>()
            var anyNew = false
            var opNew = false
            if (total > 0) {
                // 只看最后 3 页（60 楼）：楼主这么长的跨度都没发帖，就等于没有新章
                val fromPage = (total - 2).coerceAtLeast(1)
                var p = total
                while (p >= fromPage) {
                    if (p != total) Thread.sleep(PAGE_DELAY_MS)
                    scanned.addAll(client.fetchPage(book.tid, p).floors)
                    val v = verdict(book, scanned)
                    anyNew = v.first
                    opNew = v.second
                    if (anyNew && opNew) break
                    p--
                }
            }
            Diag.event("check", "id" to book.id, "total" to total, "hasNew" to anyNew,
                "hasOpNew" to opNew, "knownPid" to knownPid, "knownOpPid" to knownOpPid,
                "author" to author, "pages" to book.pages)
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
    internal fun startFixNames(book: Book): String {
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
        Diag.event("fixnames", "id" to book.id, "pages" to pages.size, "fixed" to fixed)
        if (fixed > 0) Store.saveBook(book)
        task.stage = "完成"
        task.detail = "修复 $fixed 楼的名字/头像"
        task.result = JSONObject().put("fixed", fixed)
        task.done = true
    }
}
