package com.anke.reader

import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class Sub(
    val pid: Long,
    val uid: Long,
    var name: String,
    val ts: Long,
    val html: String,
    var avatar: String = "",
) {
    fun toJson(): JSONObject = JSONObject()
        .put("pid", pid).put("uid", uid).put("name", name)
        .put("ts", ts).put("html", html).put("avatar", avatar)

    companion object {
        fun from(o: JSONObject) = Sub(
            pid = Json.optLong(o, "pid"),
            uid = Json.optLong(o, "uid"),
            name = Json.optString(o, "name"),
            ts = Json.optLong(o, "ts"),
            html = Json.optString(o, "html"),
            avatar = Json.optString(o, "avatar"),
        )
    }
}

class Floor(
    val pid: Long,
    var lou: Int,
    val uid: Long,
    var name: String,
    val ts: Long,
    val likes: Int,
    var html: String,
    var isOp: Boolean,
    val subs: List<Sub>,
    var avatar: String = "",
) {
    fun toJson(): JSONObject {
        val subsArr = JSONArray()
        subs.forEach { subsArr.put(it.toJson()) }
        return JSONObject()
            .put("pid", pid).put("lou", lou).put("uid", uid).put("name", name)
            .put("ts", ts).put("likes", likes).put("html", html)
            .put("isOp", isOp).put("subs", subsArr).put("avatar", avatar)
    }

    companion object {
        fun from(o: JSONObject): Floor {
            val arr = o.optJSONArray("subs") ?: JSONArray()
            val subs = ArrayList<Sub>(arr.length())
            for (i in 0 until arr.length()) arr.optJSONObject(i)?.let { subs.add(Sub.from(it)) }
            return Floor(
                pid = Json.optLong(o, "pid"),
                lou = Json.optInt(o, "lou", -1),
                uid = Json.optLong(o, "uid"),
                name = Json.optString(o, "name"),
                ts = Json.optLong(o, "ts"),
                likes = Json.optInt(o, "likes"),
                html = Json.optString(o, "html"),
                isOp = Json.optBool(o, "isOp"),
                subs = subs,
                avatar = Json.optString(o, "avatar"),
            )
        }
    }
}

class ChapterMeta(
    val i: Int,
    val title: String,
    val ops: List<Int>,
    val comments: List<Int>,
    val chars: Int,
    val commentCount: Int,
    val preview: String,
    val lou: Int,
    val lastLou: Int,
    val ts: Long,
    val titleAuto: Boolean,
) {
    fun toJson(): JSONObject {
        val o = JSONObject()
            .put("i", i).put("title", title).put("chars", chars)
            .put("commentCount", commentCount).put("preview", preview)
            .put("lou", lou).put("lastLou", lastLou).put("ts", ts)
            .put("titleAuto", titleAuto)
        o.put("ops", JSONArray(ops))
        o.put("comments", JSONArray(comments))
        return o
    }

    companion object {
        fun from(o: JSONObject): ChapterMeta {
            fun ints(key: String): List<Int> {
                val arr = o.optJSONArray(key) ?: JSONArray()
                return (0 until arr.length()).map { arr.optInt(it) }
            }
            return ChapterMeta(
                i = Json.optInt(o, "i"),
                title = Json.optString(o, "title"),
                ops = ints("ops"),
                comments = ints("comments"),
                chars = Json.optInt(o, "chars"),
                commentCount = Json.optInt(o, "commentCount"),
                preview = Json.optString(o, "preview"),
                lou = Json.optInt(o, "lou"),
                lastLou = Json.optInt(o, "lastLou"),
                ts = Json.optLong(o, "ts"),
                titleAuto = Json.optBool(o, "titleAuto", true),
            )
        }
    }
}

class Book(
    val id: String,
    val tid: Long,
    val title: String,
    val author: String,
    var authorId: Long,
    val forum: String,
    val source: String,
    val pages: Int,
    val createdAt: String,
    val updatedAt: String,
    val floors: MutableList<Floor>,
    var chapters: MutableList<ChapterMeta>,
) {
    val demo: Boolean get() = source == "demo"

    fun toJson(): JSONObject {
        val arr = JSONArray()
        floors.forEach { arr.put(it.toJson()) }
        val ch = JSONArray()
        chapters.forEach { ch.put(it.toJson()) }
        return JSONObject()
            .put("id", id).put("tid", tid).put("title", title).put("author", author)
            .put("authorId", authorId).put("forum", forum).put("source", source)
            .put("pages", pages).put("createdAt", createdAt).put("updatedAt", updatedAt)
            .put("floors", arr).put("chapters", ch)
    }

    fun metaJson(): JSONObject {
        val opCount = floors.count { it.isOp }
        return JSONObject()
            .put("id", id).put("tid", tid).put("title", title).put("author", author)
            .put("authorId", authorId).put("forum", forum).put("source", source)
            .put("floorCount", floors.size)
            .put("opFloorCount", opCount)
            .put("commentCount", floors.size - opCount)
            .put("chapterCount", chapters.size)
            .put("pages", pages)
            .put("lastPid", floors.maxOfOrNull { it.pid } ?: 0L)
            // 楼主最后一次发帖的时间（秒）：书架上标「楼主更新 X 前」用
            .put("lastOpTs", floors.lastOrNull { it.isOp }?.ts ?: 0L)
            .put("updatedAt", updatedAt).put("createdAt", createdAt)
            .put("demo", demo)
    }

    /** 存盘用的元数据：书籍字段 + 章节表（楼层单独走 floors.jsonl）。 */
    fun metaWithChapters(): JSONObject {
        val arr = JSONArray()
        chapters.forEach { arr.put(it.toJson()) }
        return metaJson().put("chapters", arr)
    }

    companion object {
        /** 楼层从 floors.jsonl 流式读出来，这里只拼书籍字段和章节表。 */
        fun fromParts(o: JSONObject, floors: MutableList<Floor>): Book {
            val chArr = o.optJSONArray("chapters") ?: JSONArray()
            val chapters = ArrayList<ChapterMeta>(chArr.length())
            for (i in 0 until chArr.length()) chArr.optJSONObject(i)?.let { chapters.add(ChapterMeta.from(it)) }
            return Book(
                id = Json.optString(o, "id"),
                tid = Json.optLong(o, "tid"),
                title = Json.optString(o, "title"),
                author = Json.optString(o, "author"),
                authorId = Json.optLong(o, "authorId"),
                forum = Json.optString(o, "forum"),
                source = Json.optString(o, "source", "nga"),
                pages = Json.optInt(o, "pages"),
                createdAt = Json.optString(o, "createdAt"),
                updatedAt = Json.optString(o, "updatedAt"),
                floors = floors,
                chapters = chapters,
            )
        }

        /** 旧格式：整本一个 json（大帖会 OOM，只用于兼容老数据）。 */
        fun from(o: JSONObject): Book {
            val arr = o.optJSONArray("floors") ?: JSONArray()
            val floors = ArrayList<Floor>(arr.length())
            for (i in 0 until arr.length()) arr.optJSONObject(i)?.let { floors.add(Floor.from(it)) }
            return fromParts(o, floors)
        }
    }
}

/** 分章模型：楼主楼层 = 正文，其他楼层 = 本章评论。与原 Node 实现（server/lib/book.mjs，已退役）对齐。 */
object Books {
    const val MAX_MERGE_CHARS = 6000

    fun imgProxy(url: String): String =
        "/img?u=" + java.net.URLEncoder.encode(url, "UTF-8")

    fun toStoredFloor(raw: NgaRawFloor, authorId: Long, dropSubs: Boolean = false): Floor {
        val html = Format.renderContent(raw.raw, ::imgProxy)
        val subs = (if (dropSubs) emptyList() else raw.subs).map {
            Sub(pid = it.pid, uid = it.uid, name = Format.displayName(it.name), ts = it.ts,
                html = Format.renderContent(it.raw, ::imgProxy), avatar = it.avatar)
        }
        return Floor(
            pid = raw.pid, lou = raw.lou, uid = raw.uid, name = Format.displayName(raw.name),
            ts = raw.ts, likes = raw.likes, html = html,
            isOp = authorId > 0 && raw.uid == authorId, subs = subs, avatar = raw.avatar,
        )
    }

    private val TITLE_PATTERNS = listOf(
        Regex("^[【\\[]([^】\\]]{1,28})[】\\]]"),
        Regex("^第[0-9一二三四五六七八九十百千零两]{1,6}[章回节话][^\\n]{0,20}"),
        Regex("^#([^\\n#]{1,24})#?$"),
    )

    private fun inferTitle(text: String): String? {
        val firstLine = text.split('\n').firstOrNull { it.isNotBlank() }?.trim() ?: return null
        if (firstLine.isEmpty() || firstLine.length > 32) return null
        for (re in TITLE_PATTERNS) {
            val m = re.find(firstLine) ?: continue
            val g = m.groupValues.getOrNull(1).orEmpty()
            return if (g.isNotEmpty()) g.trim() else firstLine
        }
        return null
    }

    private fun previewOf(text: String, title: String): String {
        var t = text.trim()
        if (title.isNotEmpty()) {
            t = t.replace(Regex("^[【\\[]?" + Regex.escape(title) + "[】\\]]?"), "").trim()
        }
        t = Regex("^[【\\[][^】\\]]{0,28}[】\\]]").replace(t, "")
        t = Regex("\\s+").replace(t, " ").trim()
        return if (t.length > 46) t.take(46) + "…" else t
    }

    fun fmtLou(lou: Int): String = if (lou == 0) "主楼" else "第 $lou 楼"

    fun fmtTime(ts: Long): String {
        if (ts <= 0) return ""
        return SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.CHINA).format(Date(ts * 1000))
    }

    private fun floorText(f: Floor): String = Format.toText(f.html)

    fun buildChapters(floors: List<Floor>, mergeShortFloors: Boolean, minCharsRaw: Int): List<ChapterMeta> {
        if (floors.isEmpty()) return emptyList()
        val minChars = minCharsRaw.coerceAtLeast(0)

        val opIdx = floors.indices.filter { floors[it].isOp }.toMutableList()
        if (opIdx.isEmpty()) opIdx.add(0)

        class Group(var start: Int, var end: Int)

        var groups = opIdx.mapIndexed { k, start ->
            Group(start, if (k + 1 < opIdx.size) opIdx[k + 1] - 1 else floors.size - 1)
        }

        if (mergeShortFloors) {
            val merged = ArrayList<Group>()
            for (g in groups) {
                val last = merged.lastOrNull()
                if (last != null) {
                    val chars = chapterChars(floors, last.start, last.end)
                    val add = chapterChars(floors, g.start, g.end)
                    if (chars < minChars && chars + add <= MAX_MERGE_CHARS) {
                        last.end = g.end
                        continue
                    }
                }
                merged.add(Group(g.start, g.end))
            }
            groups = merged
        }

        return groups.mapIndexed { i, g ->
            val ops = (g.start..g.end).filter { floors[it].isOp }.ifEmpty { listOf(g.start) }
            val opSet = ops.toSet()
            val from = if (i == 0) 0 else g.start
            val to = if (i + 1 < groups.size) groups[i + 1].start else floors.size
            val comments = (from until to).filter { !opSet.contains(it) && it < floors.size }

            val texts = ops.map { floorText(floors[it]) }
            val text = texts.joinToString("\n")
            val inferred = inferTitle(text)
            val title = inferred ?: "第 ${i + 1} 章"
            val first = floors[ops[0]]
            val lastFloor = floors[ops.last()]
            val chars = text.replace(Regex("\\s"), "").length
            val commentCount = comments.sumOf { 1 + (floors[it].subs.size) } +
                ops.sumOf { floors[it].subs.size }

            ChapterMeta(
                i = i, title = title, ops = ops, comments = comments, chars = chars,
                commentCount = commentCount, preview = previewOf(text, title),
                lou = first.lou, lastLou = lastFloor.lou, ts = first.ts,
                titleAuto = inferred != null,
            )
        }
    }

    private fun chapterChars(floors: List<Floor>, start: Int, end: Int): Int {
        var n = 0
        for (k in start..end) if (k in floors.indices && floors[k].isOp) n += floorText(floors[k]).length
        return n
    }

    private val PARA_BREAK = "<span class=\"para-break\"></span>"

    /** 正文第一个段落就是被当作标题的那行时，摘掉它。 */
    private fun stripLeadingTitle(html: String, title: String): String {
        if (html.isEmpty() || title.isEmpty()) return html
        val idx = html.indexOf(PARA_BREAK)
        val head = if (idx >= 0) html.substring(0, idx) else html.substring(0, minOf(240, html.length))
        val plain = Regex("\\s+").replace(Format.toText(head), " ").trim()
        if (plain.isEmpty()) return html
        val norm = plain.replace(Regex("^[【\\[（(“\"]+"), "").replace(Regex("[】\\]）)”\"]+$"), "").trim()
        if (norm != Regex("\\s+").replace(title, " ").trim()) return html
        return if (idx >= 0) html.substring(idx + PARA_BREAK.length) else ""
    }

    fun chapterPayload(book: Book, index: Int): JSONObject? {
        val ch = book.chapters.getOrNull(index) ?: return null
        val opFloors = ch.ops.mapNotNull { book.floors.getOrNull(it) }
        val multi = opFloors.size > 1

        val body = StringBuilder()
        opFloors.forEachIndexed { k, f ->
            var html = f.html
            if (k == 0 && ch.titleAuto) html = stripLeadingTitle(html, ch.title)
            if (multi) {
                body.append("<div class=\"floor-mark\">${fmtLou(f.lou)} · ${fmtTime(f.ts)}")
                if (f.likes > 0) body.append(" · 赞 ${f.likes}")
                body.append("</div>")
            }
            body.append("<div class=\"op-floor\" data-lou=\"${f.lou}\" id=\"pid${f.pid}\">${Format.stripMediaEmbeds(html)}</div>\n")
        }

        val opSubs = opFloors.flatMap { f ->
            f.subs.map { s ->
                JSONObject()
                    .put("pid", s.pid).put("lou", f.lou).put("name", s.name).put("uid", s.uid)
                    .put("ts", s.ts).put("likes", 0).put("html", Format.stripMediaEmbeds(s.html))
                    .put("subs", JSONArray()).put("toFloor", true)
            }
        }

        val commentObjs = ch.comments.mapNotNull { book.floors.getOrNull(it) }.map { f ->
            val subsArr = JSONArray()
            f.subs.forEach {
                subsArr.put(JSONObject().put("pid", it.pid).put("uid", it.uid)
                    .put("name", it.name).put("ts", it.ts).put("html", Format.stripMediaEmbeds(it.html)))
            }
            JSONObject()
                .put("pid", f.pid).put("lou", f.lou).put("name", f.name).put("uid", f.uid)
                .put("ts", f.ts).put("likes", f.likes).put("html", Format.stripMediaEmbeds(f.html))
                .put("subs", subsArr).put("avatar", f.avatar)
        }

        val all = (commentObjs + opSubs).sortedBy { it.optLong("ts") }
        val comments = JSONArray()
        all.forEach { comments.put(it) }

        val louText = if (ch.lou == ch.lastLou) fmtLou(ch.lou) else "${fmtLou(ch.lou)}–${ch.lastLou} 楼"

        return JSONObject()
            .put("i", index)
            .put("total", book.chapters.size)
            .put("title", ch.title)
            .put("subtitle", "$louText · ${fmtTime(ch.ts)} · ${ch.chars} 字")
            .put("body", body.toString())
            .put("chars", ch.chars)
            .put("comments", comments)
            .put("commentCount", all.size)
            .put("prev", if (index > 0) index - 1 else JSONObject.NULL)
            .put("next", if (index + 1 < book.chapters.size) index + 1 else JSONObject.NULL)
    }

    fun flowPayload(book: Book, startRaw: Int, countRaw: Int): JSONObject {
        val start = startRaw.coerceIn(0, book.floors.size)
        val count = countRaw.coerceIn(1, 60)
        val items = JSONArray()
        var i = start
        while (i < minOf(start + count, book.floors.size)) {
            val f = book.floors[i]
            val subs = JSONArray()
            f.subs.forEach {
                subs.put(JSONObject().put("pid", it.pid).put("uid", it.uid)
                    .put("name", it.name).put("ts", it.ts).put("html", Format.stripMediaEmbeds(it.html)))
            }
            items.put(
                JSONObject()
                    .put("idx", i).put("pid", f.pid).put("lou", f.lou).put("name", f.name)
                    .put("uid", f.uid).put("ts", f.ts).put("likes", f.likes).put("avatar", f.avatar)
                    .put("isOp", f.isOp).put("html", f.html).put("subs", subs),
            )
            i++
        }
        return JSONObject()
            .put("start", start)
            .put("total", book.floors.size)
            .put("hasMore", start + count < book.floors.size)
            .put("items", items)
    }
}
