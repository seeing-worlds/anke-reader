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
    val raw: String,
    var avatar: String = "",
) {
    fun toJson(): JSONObject = JSONObject()
        .put("pid", pid).put("uid", uid).put("name", name)
        .put("ts", ts).put("raw", raw).put("avatar", avatar)

    companion object {
        fun from(o: JSONObject) = Sub(
            pid = Json.optLong(o, "pid"),
            uid = Json.optLong(o, "uid"),
            name = Json.optString(o, "name"),
            ts = Json.optLong(o, "ts"),
            raw = Json.optString(o, "raw"),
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
    var raw: String,
    var isOp: Boolean,
    val subs: List<Sub>,
    var avatar: String = "",
) {
    fun toJson(): JSONObject {
        val subsArr = JSONArray()
        subs.forEach { subsArr.put(it.toJson()) }
        return JSONObject()
            .put("pid", pid).put("lou", lou).put("uid", uid).put("name", name)
            .put("ts", ts).put("likes", likes).put("raw", raw)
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
                raw = Json.optString(o, "raw"),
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
    /** 整本只下载了楼主楼层（评论没下）：更新时也要继续只收楼主，否则会把评论灌进「只看楼主」的书。 */
    var onlyOp: Boolean = false,
    /** 导入时限定的页数（0 = 全量）；限页的书不参与自动更新。 */
    var maxPages: Int = 0,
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
            .put("onlyOp", onlyOp).put("maxPages", maxPages).put("schema", SCHEMA)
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

    /**
     * 换个 pages / updatedAt，其余字段全保留。
     * 更新完重建书籍时用它——手写 Book(...) 很容易漏掉 onlyOp 这种新字段。
     */
    fun withPages(pages: Int, updatedAt: String): Book = Book(
        id = id, tid = tid, title = title, author = author, authorId = authorId,
        forum = forum, source = source, pages = pages, maxPages = maxPages,
        createdAt = createdAt, updatedAt = updatedAt,
        floors = floors, chapters = chapters, onlyOp = onlyOp,
    )

    /** 更新后重建：楼层换成一个新的可变列表（懒加载的列表是只读的，不能原地 add）。 */
    fun withFloors(newFloors: MutableList<Floor>, pages: Int, updatedAt: String): Book = Book(
        id = id, tid = tid, title = title, author = author, authorId = authorId,
        forum = forum, source = source, pages = pages, maxPages = maxPages,
        createdAt = createdAt, updatedAt = updatedAt,
        floors = newFloors, chapters = chapters, onlyOp = onlyOp,
    )

    /** 存盘用的元数据：书籍字段 + 章节表（楼层单独走 floors.jsonl）。 */
    fun metaWithChapters(): JSONObject {
        val arr = JSONArray()
        chapters.forEach { arr.put(it.toJson()) }
        return metaJson().put("chapters", arr)
    }

    companion object {
        /** 数据格式版本：1 = 1.0.0 及更早（meta 无 authorId/onlyOp）；2 = 现在（两者都有）。 */
        const val SCHEMA = 3

        /**
         * 迁移 + 自愈（幂等）：把老书的元数据补成当前格式。
         * 返回 true 表示动过楼层标记（调用方需要重建章节表并回写 meta）。
         */
        fun migrate(book: Book): Boolean {
            var chaptersDirty = false
            // 只有缺 authorId 的老书才需要重判 isOp；现在的书跳过——否则懒加载会被这一圈全量遍历打死
            if (book.authorId <= 0L) {
                book.authorId = book.floors.firstOrNull { it.isOp }?.uid
                    ?: book.floors.firstOrNull { it.lou == 0 }?.uid
                    ?: 0L
            }
            if (book.authorId > 0L) {
                // 楼层的 isOp 只在「缺 authorId」或「抽样发现不一致」时才全量重判：
                // 否则每次加载都要把几万楼过一遍，懒加载就白做了。
                val sample = minOf(book.floors.size, 64)
                var mismatch = false
                for (k in 0 until sample) {
                    val f = book.floors[k]
                    if (f.isOp != (f.uid == book.authorId)) { mismatch = true; break }
                }
                if (mismatch) {
                    for (f in book.floors) {
                        val op = f.uid == book.authorId
                        if (f.isOp != op) {
                            f.isOp = op
                            chaptersDirty = true
                        }
                    }
                }
            }
            return chaptersDirty
        }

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
                onlyOp = Json.optBool(o, "onlyOp"),
                maxPages = Json.optInt(o, "maxPages"),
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

    /** 原始 BBCode → 展示用 HTML。**只在读取时调用**，下载时不再渲染。 */
    fun renderHtml(bbcode: String): String = Format.renderContent(bbcode, ::imgProxy)

    /**
     * 楼层入库：只存原始 BBCode（raw），不存渲染结果。
     * 这样以后改渲染逻辑，已下载的书也立刻生效，不需要重下。
     */
    fun toStoredFloor(raw: NgaRawFloor, authorId: Long, dropSubs: Boolean = false): Floor {
        val subs = (if (dropSubs) emptyList() else raw.subs).map {
            Sub(pid = it.pid, uid = it.uid, name = Format.displayName(it.name), ts = it.ts,
                raw = it.raw, avatar = it.avatar)
        }
        return Floor(
            pid = raw.pid, lou = raw.lou, uid = raw.uid, name = Format.displayName(raw.name),
            ts = raw.ts, likes = raw.likes, raw = raw.raw,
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

    // 分章只要文字：用轻量 BBCode→文本，别为了取字数把每楼都渲染一遍 HTML
    private fun floorText(f: Floor): String = Format.bbText(f.raw)

    /** 手拼字符串用的 JSON 转义。 */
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

    /** 打开书第一屏的详情 JSON：保存时预生成，目录只留 i/title/preview/commentCount。 */
    fun detailJson(book: Book): String {
        val sb = StringBuilder(book.chapters.size * 96)
        var chars = 0
        book.chapters.forEachIndexed { i, c ->
            chars += c.chars
            var preview = c.preview
            if (preview.length > 40) preview = preview.take(40)
            if (sb.isNotEmpty()) sb.append(',')
            sb.append("{\"i\":").append(i)
                .append(",\"title\":").append(jstr(c.title))
                .append(",\"preview\":").append(jstr(preview))
                .append(",\"commentCount\":").append(c.commentCount)
                .append('}')
        }
        val opCount = book.floors.count { it.isOp }
        val out = StringBuilder(sb.length + 512)
        out.append("{\"id\":").append(jstr(book.id))
            .append(",\"tid\":").append(book.tid)
            .append(",\"title\":").append(jstr(book.title))
            .append(",\"author\":").append(jstr(book.author))
            .append(",\"forum\":").append(jstr(book.forum))
            .append(",\"source\":").append(jstr(book.source))
            .append(",\"demo\":").append(book.demo)
            .append(",\"updatedAt\":").append(jstr(book.updatedAt))
            .append(",\"stats\":{\"floors\":").append(book.floors.size)
            .append(",\"chapters\":").append(book.chapters.size)
            .append(",\"comments\":").append(book.floors.size - opCount)
            .append(",\"chars\":").append(chars).append('}')
            .append(",\"chapters\":[").append(sb).append("]}")
        return out.toString()
    }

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

    /**
     * 增量重建：更新时只有末尾新增楼层，前面的章节原样保留，只重算最后一章及其后的部分。
     * mergeShortFloors 打开或新增楼层插到了已读区域之前时，退回全量重建（保证正确性）。
     */
    fun appendChapters(
        oldChapters: List<ChapterMeta>,
        floors: List<Floor>,
        mergeShortFloors: Boolean,
        minCharsRaw: Int,
    ): List<ChapterMeta> {
        // 回退必须沿用调用方传入的合并设置；传 false 会把默认开启的短楼合并全关掉。
        if (mergeShortFloors || oldChapters.isEmpty()) return buildChapters(floors, mergeShortFloors, minCharsRaw)
        val last = oldChapters.last()
        val tailStart = last.ops.minOrNull() ?: return buildChapters(floors, mergeShortFloors, minCharsRaw)
        if (tailStart >= floors.size) return buildChapters(floors, mergeShortFloors, minCharsRaw)
        // 新增楼层如果插到了最后一章之前，说明顺序变了，别硬接
        if (tailStart > 0 && floors[tailStart - 1].lou > floors[tailStart].lou) return buildChapters(floors, mergeShortFloors, minCharsRaw)

        val opIdx = (tailStart until floors.size).filter { floors[it].isOp }
        // 整本书没有任何 isOp（老数据/authorId=0）时 buildChapters 有首楼兜底；
        // 增量这边没有，硬算会把唯一一章直接丢掉。这种边缘情况直接全量重建。
        if (opIdx.isEmpty()) return buildChapters(floors, mergeShortFloors, minCharsRaw)
        val groups = opIdx.mapIndexed { k, start ->
            start to (if (k + 1 < opIdx.size) opIdx[k + 1] - 1 else floors.size - 1)
        }
        val rebuilt = groups.mapIndexed { k, g ->
            val (start, end) = g
            val i = oldChapters.size - 1 + k
            val ops = (start..end).filter { floors[it].isOp }.ifEmpty { listOf(start) }
            val opSet = ops.toSet()
            // 与 buildChapters 对齐：第一章的评论范围从全书开头算起（首位也可能不是 OP）。
            val from = if (i == 0) 0 else start
            val to = if (k + 1 < groups.size) groups[k + 1].first else floors.size
            val comments = (from until to).filter { !opSet.contains(it) && it < floors.size }
            val texts = ops.map { floorText(floors[it]) }
            val text = texts.joinToString("\n")
            val inferred = inferTitle(text)
            val title = inferred ?: "第 ${i + 1} 章"
            val first = floors[ops[0]]
            val lastFloor = floors[ops.last()]
            val chars = text.replace(Regex("\\s"), "").length
            val commentCount = comments.sumOf { 1 + (floors[it].subs.size) } + ops.sumOf { floors[it].subs.size }
            ChapterMeta(
                i = i, title = title, ops = ops, comments = comments, chars = chars,
                commentCount = commentCount, preview = previewOf(text, title),
                lou = first.lou, lastLou = lastFloor.lou, ts = first.ts, titleAuto = inferred != null,
            )
        }
        return oldChapters.dropLast(1) + rebuilt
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
        val br = Regex("<br\\s*/?>", RegexOption.IGNORE_CASE).find(html)
        val head: String
        val afterTitle: Int
        if (idx >= 0 && (br == null || idx < br.range.first)) {
            head = html.substring(0, idx); afterTitle = idx + PARA_BREAK.length
        } else if (br != null) {
            // 标题后面只有一个换行（没有空行/para-break）时，原来的 240 字窗口会把标题和正文压在一起比，
            // 永远不相等，导致自动标题在正文再显示一遍。只取第一行作为 head。
            head = html.substring(0, br.range.first); afterTitle = br.range.last + 1
        } else return html
        val plain = Regex("\\s+").replace(Format.toText(head), " ").trim()
        if (plain.isEmpty()) return html
        val norm = plain.replace(Regex("^[【\\[（(“\"#]+"), "").replace(Regex("[】\\]）)”\"#]+$"), "").trim()
        if (norm != Regex("\\s+").replace(title, " ").trim()) return html
        return html.substring(afterTitle)
    }

    fun chapterPayload(book: Book, index: Int): JSONObject? {
        val ch = book.chapters.getOrNull(index) ?: return null
        val opFloors = ch.ops.mapNotNull { book.floors.getOrNull(it) }
        val multi = opFloors.size > 1

        val body = StringBuilder()
        opFloors.forEachIndexed { k, f ->
            var html = renderHtml(f.raw)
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
                    .put("ts", s.ts).put("likes", 0).put("html", Format.stripMediaEmbeds(renderHtml(s.raw)))
                    .put("subs", JSONArray()).put("toFloor", true)
            }
        }

        val commentObjs = ch.comments.mapNotNull { book.floors.getOrNull(it) }.map { f ->
            val subsArr = JSONArray()
            f.subs.forEach {
                subsArr.put(JSONObject().put("pid", it.pid).put("uid", it.uid)
                    .put("name", it.name).put("ts", it.ts).put("html", Format.stripMediaEmbeds(renderHtml(it.raw))))
            }
            JSONObject()
                .put("pid", f.pid).put("lou", f.lou).put("name", f.name).put("uid", f.uid)
                .put("ts", f.ts).put("likes", f.likes).put("html", Format.stripMediaEmbeds(renderHtml(f.raw)))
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
                    .put("name", it.name).put("ts", it.ts).put("html", Format.stripMediaEmbeds(renderHtml(it.raw))))
            }
            items.put(
                JSONObject()
                    .put("idx", i).put("pid", f.pid).put("lou", f.lou).put("name", f.name)
                    .put("uid", f.uid).put("ts", f.ts).put("likes", f.likes).put("avatar", f.avatar)
                    .put("isOp", f.isOp).put("html", renderHtml(f.raw)).put("subs", subs),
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
