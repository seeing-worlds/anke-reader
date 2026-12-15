package com.anke.reader

/**
 * NGA 原始楼内容（BBCode + 少量 HTML）→ 可安全插入阅读器的 HTML。
 * 与原 Node 实现（server/lib/format.mjs，已退役，见 git 历史）逐条对齐；配色走 CSS 变量（--nc），跟随阅读器主题。
 */
object Format {

    private val COLORS = mapOf(
        "red" to "#ff0000", "skyblue" to "#87ceeb", "royalblue" to "#4169e1", "blue" to "#0000ff",
        "darkblue" to "#00008b", "orange" to "#ffa500", "orangered" to "#ff4500", "crimson" to "#dc143c",
        "firebrick" to "#b22222", "darkred" to "#8b0000", "green" to "#008000", "limegreen" to "#32cd32",
        "seagreen" to "#2e8b57", "teal" to "#008080", "deeppink" to "#ff1493", "tomato" to "#ff6347",
        "coral" to "#ff7f50", "purple" to "#800080", "indigo" to "#4b0082", "burlywood" to "#deb887",
        "sandybrown" to "#f4a460", "chocolate" to "#d2691e", "sienna" to "#a0522d", "silver" to "#c0c0c0",
        "gray" to "#808080", "gold" to "#ffd700", "brown" to "#a52a2a", "azure" to "#007fff",
    )

    private val RE_THUMB = Regex("\\.(thumb|medium)\\.(?:jpg|jpeg|png|gif|webp)$", RegexOption.IGNORE_CASE)

    /**
     * 我们自己的播放条。
     * 原生 <audio controls> 用的是系统配色，四套主题下都是那条白药丸，跟不了主题；
     * 这里只留一个隐藏的 <audio> 管播放，按钮/进度条都走主题变量。
     */
    private fun player(src: String): String =
        "<div class=\"nga-player\">" +
            "<button class=\"np-btn\" type=\"button\" aria-label=\"播放\">▶</button>" +
            "<span class=\"np-cur\">0:00</span>" +
            "<span class=\"np-track\"><i class=\"np-fill\"></i></span>" +
            "<span class=\"np-dur\">--:--</span>" +
            "<audio class=\"nga-audio\" preload=\"none\" src=\"$src\"></audio>" +
            "</div>"

    /** NGA 内嵌 <audio> 的属性串 → 我们自己的播放器（src 走图片代理，带 Referer 和缓存）。 */
    private fun naudio(attrs: String, imgSrc: (String) -> String): String {
        val src = Regex("\\bsrc\\s*=\\s*[\"']([^\"']+)[\"']", RegexOption.IGNORE_CASE)
            .find(attrs)?.groupValues?.get(1) ?: return ""
        val clean = src.replace("&amp;", "&")
        return player(escapeHtml(imgSrc(clean)))
    }

    /** 旧版本在正文里写过内嵌播放器（网易云/B 站），现在不要了，读取时清掉。 */
    private val RE_MEDIA_EMBED = Regex(
        "<iframe class=\"nga-media[^\"]*\"[^>]*>\\s*</iframe>",
        RegexOption.IGNORE_CASE,
    )

    fun stripMediaEmbeds(html: String): String =
        if (html.contains("nga-media")) RE_MEDIA_EMBED.replace(html, "") else html

    /** 链接指向这些后缀时当场渲染成播放器，省得点出去。 */
    private val AUDIO_EXT = Regex("\\.(mp3|m4a|aac|ogg|oga|opus|wav|flac|wma)$", RegexOption.IGNORE_CASE)

    fun escapeHtml(s: String): String = buildString(s.length + 16) {
        for (c in s) {
            when (c) {
                '&' -> append("&amp;")
                '<' -> append("&lt;")
                '>' -> append("&gt;")
                '"' -> append("&quot;")
                '\'' -> append("&#x27;")
                else -> append(c)
            }
        }
    }

    fun normalizeImageUrl(url: String): String {
        var out = url.trim().replace(RE_THUMB, "")
        if (out.startsWith("./")) out = "https://img.nga.178.com/attachments/" + out.substring(2)
        else if (out.startsWith("//")) out = "https:" + out
        return out
    }

    fun anony(id: String): String {
        var i = 6
        val res = StringBuilder()
        for (j in 0 until 6) {
            if (j == 0 || j == 3) {
                val ch = id.getOrNull(i + 1) ?: '0'
                val n = ch.digitToIntOrNull(16) ?: 0
                if (n < Smile.ANONY_1.length) res.append(Smile.ANONY_1[n])
            } else {
                val hex = id.substring(i, minOf(i + 2, id.length))
                val n = hex.toIntOrNull(16) ?: 0
                if (n < Smile.ANONY_2.length) res.append(Smile.ANONY_2[n])
            }
            i += 2
        }
        return res.toString() + "?"
    }

    fun displayName(name: String): String =
        if (name.startsWith("#anony_") && name.length > 7) anony(name) else name

    // ------------------------------------------------------------ 折叠块

    private val RE_SPAN_TAG = Regex("</?span[\\s>]")
    private val RE_FOLDBOX = Regex(
        "<div class=\"foldBox no\"><div class=\"collapse_btn\"><a href=\"javascript:;\" " +
            "onclick=\"collapse\\(this\\);\">\\+</a>(.+?) \\.\\.\\.</div>" +
            "<span class=\"collapse_content\" id=\"foldCnt\">",
        RegexOption.DOT_MATCHES_ALL,
    )

    /** span 深度归零处的 </span></div> 才是折叠尾；返回 [内容结束, 折叠结束]。 */
    private fun collapseBounds(c: String, start: Int): IntArray? {
        var depth = 1
        var i = start
        while (true) {
            val m = RE_SPAN_TAG.find(c, i) ?: return null
            if (m.value.startsWith("</")) {
                depth--
                if (depth == 0) {
                    val after = m.range.last + 1
                    if (!c.startsWith("</div>", after)) return null
                    return intArrayOf(m.range.first, after + 6)
                }
            } else {
                depth++
            }
            i = m.range.last + 1
        }
    }

    private fun convertFoldBoxes(input: String): String {
        var s = input
        repeat(100) {
            val matches = RE_FOLDBOX.findAll(s).toList()
            if (matches.isEmpty()) return s
            var converted = false
            for (m in matches.asReversed()) {
                val start = m.range.last + 1
                val b = collapseBounds(s, start) ?: continue
                val content = s.substring(start, b[0])
                s = s.substring(0, m.range.first) +
                    "<details class=\"nga-fold\"><summary>" + m.groupValues[1] + "</summary><div>" +
                    content + "</div></details>" +
                    s.substring(b[1])
                converted = true
                break
            }
            if (!converted) return s
        }
        return s
    }

    private val RE_COLLAPSE_OPEN = Regex("\\[collapse(=[^\\]]*)?\\]", RegexOption.IGNORE_CASE)

    private fun convertCollapseTags(input: String): String {
        var s = input
        repeat(200) {
            val open = s.lastIndexOf("[collapse")
            if (open < 0) return s
            val close = s.indexOf("[/collapse]", open)
            if (close < 0) return s.replace(Regex("\\[collapse(=[^\\]]*)?\\]", RegexOption.IGNORE_CASE), "")
            val headEnd = s.indexOf(']', open)
            val head = s.substring(open, headEnd + 1)
            val title = if (head.contains('=')) head.substring(head.indexOf('=') + 1, head.length - 1) else "展开"
            val inner = s.substring(headEnd + 1, close)
            s = s.substring(0, open) +
                "<details class=\"nga-fold\"><summary>" + title + "</summary><div>" + inner + "</div></details>" +
                s.substring(close + "[/collapse]".length)
        }
        return s
    }

    // ------------------------------------------------------------ 代码块

    private val RE_CODE_BLOCK = Regex(
        "\\[code(?:\\]([\\s\\S]*?)\\[/code\\]|=[^\\]]*\\]([\\s\\S]*?)\\[/code\\])",
        RegexOption.IGNORE_CASE,
    )

    private fun protectCode(input: String, store: MutableList<String>): String =
        RE_CODE_BLOCK.replace(input) { m ->
            val body = if (m.groupValues[1].isNotEmpty()) m.groupValues[1] else m.groupValues[2]
            val token = "\u0000CODE${store.size}\u0000"
            store.add("<pre class=\"nga-code\"><code>${escapeHtml(body)}</code></pre>")
            token
        }

    // ------------------------------------------------------------ 主流程

    fun renderContent(
        raw: String?,
        imgSrc: (String) -> String = { it },
        noImages: Boolean = false,
    ): String {
        if (raw.isNullOrEmpty()) return ""
        val codes = ArrayList<String>()
        var c = raw

        c = c.replace(Regex("<script[\\s\\S]*?</script>", RegexOption.IGNORE_CASE), "")
        c = c.replace(Regex("<style[\\s\\S]*?</style>", RegexOption.IGNORE_CASE), "")
        c = c.replace(
            Regex("</?(?:iframe|object|embed|link|meta|base|form|input|button)\\b[^>]*>", RegexOption.IGNORE_CASE),
            "",
        )

        // NGA 自带的音频播放器：<span class="audio" onclick="audioClick(event)"><audio src="…"></audio></span>
        // 它没有 controls，也不带 NGA 的 CSS，原样留着等于什么都不显示，所以换成我们自己的播放器
        c = c.replace(
            Regex("<span class=\"audio\"[^>]*>\\s*<audio\\b([^>]*)>(?:\\s*</audio>)?\\s*</span>", RegexOption.IGNORE_CASE),
        ) { m -> if (m.groupValues[1].contains("nga-audio")) m.value else naudio(m.groupValues[1], imgSrc) }
        c = c.replace(
            Regex("<audio\\b([^>]*)>(?:\\s*</audio>)?", RegexOption.IGNORE_CASE),
        ) { m -> if (m.groupValues[1].contains("nga-audio")) m.value else naudio(m.groupValues[1], imgSrc) }
        // 播放器外壳残留（有些楼层只有 span 没有 audio）
        c = c.replace(Regex("<span class=\"audio\"[^>]*>", RegexOption.IGNORE_CASE), "<span class=\"nga-audio-wrap\">")

        c = protectCode(c, codes)
        c = convertFoldBoxes(c)
        c = convertCollapseTags(c)

        // 骰点
        c = c.replace(Regex("<div class=['\"]dice['\"]>([\\s\\S]*?)</div>", RegexOption.IGNORE_CASE)) { m ->
            val inner = m.groupValues[1]
            val t = Regex(
                "<b>\\s*ROLL\\s*:\\s*([\\s\\S]*?)</b>\\s*=\\s*([\\s\\S]*?)<b>([\\s\\S]*?)</b>",
                RegexOption.IGNORE_CASE,
            ).find(inner)
            if (t == null) {
                "<div class=\"nga-dice\">$inner</div>"
            } else {
                val detail = t.groupValues[2].replace(Regex("\\s*=\\s*$"), "").trim()
                "<details class=\"nga-dice\"><summary>ROLL : ${t.groupValues[1]} = <b>${t.groupValues[3]}</b></summary>" +
                    "<div class=\"nga-dice-detail\">" + (if (detail.isEmpty()) "" else "过程：$detail") + "</div></details>"
            }
        }

        // 匿名 ID
        c = c.replace(Regex("#anony_.{32}")) { m ->
            try {
                displayName(m.value)
            } catch (e: Exception) {
                m.value
            }
        }

        // 引用
        c = c.replace(Regex("\\[quote\\]([\\s\\S]*?)\\[/quote\\]", RegexOption.IGNORE_CASE)) {
            "<blockquote class=\"nga-quote\">${it.groupValues[1]}</blockquote>"
        }

        // 基础样式
        c = c.replace(Regex("\\[b\\]([\\s\\S]*?)\\[/b\\]", RegexOption.IGNORE_CASE)) { "<b>${it.groupValues[1]}</b>" }
        c = c.replace(Regex("\\[i\\]([\\s\\S]*?)\\[/i\\]", RegexOption.IGNORE_CASE)) { "<i>${it.groupValues[1]}</i>" }
        c = c.replace(Regex("\\[u\\]([\\s\\S]*?)\\[/u\\]", RegexOption.IGNORE_CASE)) { "<u>${it.groupValues[1]}</u>" }
        c = c.replace(Regex("\\[(del|s)\\]([\\s\\S]*?)\\[/\\1\\]", RegexOption.IGNORE_CASE)) {
            "<del>${it.groupValues[2]}</del>"
        }
        c = c.replace(Regex("\\[h\\]([\\s\\S]*?)\\[/h\\]", RegexOption.IGNORE_CASE)) { "<h3>${it.groupValues[1]}</h3>" }
        c = c.replace(Regex("\\[size=(\\d{1,3})%?\\]", RegexOption.IGNORE_CASE)) {
            val pct = it.groupValues[1].toIntOrNull() ?: 100
            "<span class=\"nga-size\" style=\"font-size:${(pct.coerceIn(50, 300)) / 100.0}em\">"
        }
        c = c.replace(Regex("\\[/size\\]", RegexOption.IGNORE_CASE), "</span>")
        c = c.replace(Regex("\\[align=(left|center|right)\\]", RegexOption.IGNORE_CASE)) {
            "<div style=\"text-align:${it.groupValues[1].lowercase()}\">"
        }
        c = c.replace(Regex("\\[/align\\]", RegexOption.IGNORE_CASE), "</div>")
        c = c.replace(Regex("\\[list=?\\d*\\]", RegexOption.IGNORE_CASE), "<ul class=\"nga-list\">")
        c = c.replace(Regex("\\[/list\\]", RegexOption.IGNORE_CASE), "</ul>")
        c = c.replace(Regex("\\[\\*\\]"), "<li>")
        c = c.replace(Regex("\\[table\\]", RegexOption.IGNORE_CASE), "<table class=\"nga-table\">")
        c = c.replace(Regex("\\[/table\\]", RegexOption.IGNORE_CASE), "</table>")
        c = c.replace(Regex("\\[tr\\]", RegexOption.IGNORE_CASE), "<tr>")
        c = c.replace(Regex("\\[/tr\\]", RegexOption.IGNORE_CASE), "</tr>")
        c = c.replace(Regex("\\[td\\]", RegexOption.IGNORE_CASE), "<td>")
        c = c.replace(Regex("\\[/td\\]", RegexOption.IGNORE_CASE), "</td>")

        // "Post by …" 引用作者行
        c = c.replace(Regex("(?:<b>|\\[b\\])\\s*Post by ([\\s\\S]*?)(?:</b>|\\[/b\\])", RegexOption.IGNORE_CASE)) { m ->
            val rest = m.groupValues[1]
            val uid = Regex("\\[uid=(\\d+)\\]").find(rest)?.groupValues?.get(1) ?: ""
            val ts = Regex("\\((\\d{4}[^)]*)\\)").find(rest)?.groupValues?.get(1) ?: ""
            var name = stripTags(rest)
                .replace(Regex("\\[uid=\\d+\\]"), "")
                .replace("[/uid]", "")
                .replace(Regex("\\(\\d{4}[^)]*\\)\\s*:?$"), "")
                .trim()
            name = displayName(name).replace(Regex("\\s*\\((\\d+)\\)$"), "")
            if (name.isEmpty()) name = "某楼"
            "<div class=\"quote-author\">引用 ${escapeHtml(name)}" +
                (if (uid.isNotEmpty()) " ($uid)" else "") +
                (if (ts.isNotEmpty()) " · ${escapeHtml(ts)}" else "") + "</div>"
        }

        // 引用块后紧跟的空行（<br> / para-break）一律去掉：否则引用块和正文之间会多一行
        c = c.replace(
            Regex("</blockquote>((?:\\s*<br\\s*/?>)+|(?:\\s*<span class=\"para-break\"></span>)+)", RegexOption.IGNORE_CASE),
        ) { "</blockquote>" }

        // [pid=…]Reply[/pid] → 跳转锚点（原文 label 是 "Reply"，统一成中文小标）
        c = c.replace(Regex("\\[pid=(\\d+)(?:,[^\\]]*)?\\][\\s\\S]*?\\[/pid\\]\\s*(?:<br>)?")) { m ->
            val pid = m.groupValues[1]
            "<a class=\"reply-to\" href=\"#pid$pid\" data-pid=\"$pid\">↩ 回复</a> "
        }

        // NGA 常把整个 Reply to 头包在 <b> 里：先摘掉，否则 </b><br> 会在引用块后留一行空
        c = c.replace(Regex("<b>\\s*(?=Reply to)", RegexOption.IGNORE_CASE), "")

        // "Reply to <回复> Post by 某人 (2024-09-13 20:55)" —— NGA 另一种引用写法
        c = c.replace(
            Regex(
                "Reply to\\s*(<a class=\"reply-to\"[^>]*>[^<]*</a>)?\\s*Post by ([\\s\\S]{1,80}?)\\((\\d{4}-\\d{2}-\\d{2} \\d{2}:\\d{2})\\)(?:\\s*</b>)?",
            ),
        ) { m ->
            val anchor = m.groupValues[1]
            val rest = m.groupValues[2].trim()
            val ts = m.groupValues[3]
            // NGA 的 Reply to 里作者是 [uid=…]名字[/uid]，抠出 uid 才能和正文一样显示「名字 (uid)」
            val uid = Regex("\\[uid=(\\d+)\\]").find(rest)?.groupValues?.get(1) ?: ""
            val name = displayName(
                rest.replace(Regex("\\[uid=\\d+\\]"), "").replace("[/uid]", "").trim(),
            )
            // 评论里这种写法也包一层引用块：和正文的 [quote] 长得一样（灰底 + 左竖条）
            "<blockquote class=\"nga-quote\">" + (if (anchor.isNotEmpty()) anchor else "") +
                "<div class=\"quote-author\">引用 ${escapeHtml(name)}" +
                (if (uid.isNotEmpty()) " ($uid)" else "") + " · ${escapeHtml(ts)}</div>" +
                "</blockquote>"
        }

        // 真实 app_api 里另一种常见形态：[pid=…]Reply[/pid] Post by [uid=…]名字[/uid] (时间)。
        // 与上面的 Reply to 不同，它前面没有 Reply to 文本，必须放在 Reply to 处理之后再兜底。
        c = c.replace(
            Regex("Post by ([\\s\\S]{1,140}?)\\((\\d{4}-\\d{2}-\\d{2} \\d{2}:\\d{2})\\)\\s*:?", RegexOption.IGNORE_CASE),
        ) { m ->
            val rest = m.groupValues[1].trim()
            val ts = m.groupValues[2]
            val uid = Regex("\\[uid=(\\d+)\\]").find(rest)?.groupValues?.get(1) ?: ""
            val name = displayName(
                stripTags(rest).replace(Regex("\\[uid=\\d+\\]"), "").replace("[/uid]", "").trim(),
            ).replace(Regex("\\s*\\((\\d+)\\)$"), "")
            "<div class=\"quote-author\">引用 ${escapeHtml(name.ifEmpty { "某楼" })}" +
                (if (uid.isNotEmpty()) " ($uid)" else "") + " · ${escapeHtml(ts)}</div>"
        }

        // [uid=…]name[/uid]
        c = c.replace(Regex("\\[uid=(\\d+)\\]([\\s\\S]*?)\\[/uid\\]")) { m ->
            "<span class=\"nga-uid\" data-uid=\"${m.groupValues[1]}\">${escapeHtml(displayName(m.groupValues[2]))}</span>"
        }

        // 链接
        c = c.replace(Regex("\\[url=([^\\]]+?)\\]([\\s\\S]*?)\\[/url\\]", RegexOption.IGNORE_CASE)) { m ->
            "<a class=\"nga-link\" href=\"${escapeHtml(normalizeHref(m.groupValues[1]))}\" " +
                "target=\"_blank\" rel=\"noreferrer noopener\">${m.groupValues[2]}</a>"
        }
        c = c.replace(Regex("\\[url\\]([\\s\\S]*?)\\[/url\\]", RegexOption.IGNORE_CASE)) { m ->
            val href = m.groupValues[1]
            "<a class=\"nga-link\" href=\"${escapeHtml(normalizeHref(href))}\" " +
                "target=\"_blank\" rel=\"noreferrer noopener\">${escapeHtml(href)}</a>"
        }

        // 颜色
        c = c.replace(Regex("\\[color=([^\\]]+?)\\]([\\s\\S]*?)\\[/color\\]", RegexOption.IGNORE_CASE)) { m ->
            val hex = colorToHex(m.groupValues[1].trim())
            if (hex == null) m.value else "<span class=\"nga-fg\" style=\"--nc:$hex\">${m.groupValues[2]}</span>"
        }

        // 音频：作者贴的 .mp3/.m4a 之类链接直接变成播放器
        c = c.replace(
            Regex(
                "<a class=\"nga-link\" href=\"(https?://[^\"]+?)\"[^>]*>([\\s\\S]*?)</a>",
                RegexOption.IGNORE_CASE,
            ),
        ) { m ->
            val href = m.groupValues[1].replace("&amp;", "&")
            val label = m.groupValues[2]
            if (AUDIO_EXT.containsMatchIn(href.substringBefore('?'))) {
                val src = escapeHtml(imgSrc(href))
                player(src) +
                    "<a class=\"nga-link nga-audio-link\" href=\"${escapeHtml(href)}\" " +
                    "target=\"_blank\" rel=\"noreferrer noopener\">$label</a>"
            } else {
                m.value
            }
        }

        // 表情
        c = c.replace(Regex("\\[s:[^\\]]+?:([^\\]]*?)\\]")) { m ->
            val file = Smile.MAP[m.value]
            if (file == null) m.value
            else "<img class=\"nga-smile\" alt=\":${escapeHtml(m.groupValues[1])}:\" loading=\"lazy\" decoding=\"async\" " +
                "src=\"${escapeHtml(imgSrc(Smile.BASE + file))}\">"
        }

        // 图片
        c = c.replace(Regex("\\[img\\]([\\s\\S]*?)\\[/img\\]", RegexOption.IGNORE_CASE)) { m ->
            if (noImages) {
                "<span class=\"nga-img-off\">[图片]</span>"
            } else {
                val u = normalizeImageUrl(m.groupValues[1])
                "<img class=\"nga-img\" loading=\"lazy\" decoding=\"async\" src=\"${escapeHtml(imgSrc(u))}\" " +
                    "data-origin=\"${escapeHtml(u)}\">"
            }
        }

        // 引用被 NGA 截断时会出现没有闭合的 [img]（例如 [img]./mon_202504/30/lsQv4fa-8l），
        // 解析不出来，别把原始码当正文露出来。
        // 注意必须停在 < 处：截断的地址后面可能直接跟我们生成的 </blockquote>，
        // 之前用 [^\s\[]* 会把整个 </blockquote> 和后面的正文一起吃掉。
        c = c.replace(Regex("\\[img\\]\\s*[^<\\s\\[]*", RegexOption.IGNORE_CASE), "")
        c = c.replace(Regex("\\[/img\\]", RegexOption.IGNORE_CASE), "")

        // 换行
        val hadBr = Regex("<br", RegexOption.IGNORE_CASE).containsMatchIn(c)
        c = c.replace(Regex("<br\\s*/?>", RegexOption.IGNORE_CASE), "<br>")
        // 有些楼同时混用 <br> 和裸换行（引用里尤其常见）。以前只要全文出现一个<br>，
        // 就把所有裸换行都删掉，正文两行会黏在一起。文本紧挨着文本的裸换行先保留为 <br>，
        // 标签之间作为源码缩进的换行仍按原来的规则清掉。
        c = c.replace(Regex("(?<=[^<>\\s])[ \\t]*\\r?\\n[ \\t]*(?=[^<\\s])"), "<br>")
        c = if (!hadBr) {
            c.replace(Regex("\\r?\\n"), "<br>")
        } else {
            c.replace(Regex("\\r?\\n"), "")
        }
        c = c.replace(Regex("(?:<br>\\s*){2,}", RegexOption.IGNORE_CASE), "<span class=\"para-break\"></span>")
        // 上面先把连续 <br> 压成 para-break，导致下面删「作者行后 <br><br>」的规则永远匹配不到。
        // 这里把作者行后已经变成 para-break 的空行也去掉。
        c = c.replace(
            Regex("(<div class=\"quote-author\">[^\\n]*?</div>)\\s*<span class=\"para-break\"></span>", RegexOption.IGNORE_CASE),
        ) { it.groupValues[1] }
        c = c.replace(Regex("^(?:\\s*<span class=\"para-break\"></span>)+", RegexOption.IGNORE_CASE), "")
        c = c.replace(Regex("^(?:\\s*<br>)+", RegexOption.IGNORE_CASE), "")
        // 作者行后的换行只去掉「多余的空行」（连续两个以上 <br>）；单个保留，被引正文要从新行开始
        c = c.replace(
            Regex("(<div class=\"quote-author\">[^\\n]*?</div>)(?:\\s*<br>){2,}", RegexOption.IGNORE_CASE),
        ) { it.groupValues[1] }

        // 还原代码块
        c = Regex("\u0000CODE(\\d+)\u0000").replace(c) { m ->
            codes.getOrNull(m.groupValues[1].toIntOrNull() ?: -1) ?: ""
        }

        // 原生 <img>
        c = c.replace(Regex("<img\\b([^>]*)>", RegexOption.IGNORE_CASE)) { m ->
            val attrs = m.groupValues[1]
            if (attrs.contains("class=\"nga-img\"") || attrs.contains("class=\"nga-smile\"")) {
                m.value
            } else {
                val src = Regex("\\bsrc\\s*=\\s*[\"']([^\"']+)[\"']", RegexOption.IGNORE_CASE)
                    .find(attrs)?.groupValues?.get(1)
                when {
                    src == null -> ""
                    noImages -> "<span class=\"nga-img-off\">[图片]</span>"
                    !Regex("^https?:", RegexOption.IGNORE_CASE).containsMatchIn(src) && !src.startsWith("./") -> ""
                    else -> {
                        val u = normalizeImageUrl(src)
                        "<img class=\"nga-img\" loading=\"lazy\" decoding=\"async\" " +
                            "src=\"${escapeHtml(imgSrc(u))}\" data-origin=\"${escapeHtml(u)}\">"
                    }
                }
            }
        }

        // <span class="red">
        c = c.replace(Regex("<span class=\"([a-zA-Z]+)\">")) { m ->
            val hex = COLORS[m.groupValues[1]]
            if (hex == null) m.value else "<span class=\"nga-fg\" style=\"--nc:$hex\">"
        }

        // 只剩半截的 BBCode（NGA 截断、或从别处粘来的手动标签）：标记别当正文露出来。
        // 典型是孤立的 [/quote]（配对的 [quote] 被截断时）。代码块里的内容要原样保留，所以跳过 <pre>。
        val stray = Regex("\\[/?(?:quote|b|i|u|del|size|color|align|collapse|list|url|code|table|tr|td)]", RegexOption.IGNORE_CASE)
        val codeBlocks = Regex("<pre class=\"nga-code\">[\\s\\S]*?</pre>").findAll(c).map { it.value }.toList()
        var t: String = c ?: ""
        for (i in codeBlocks.indices) t = t.replace(codeBlocks[i], "\u0001SAVE$i\u0001")
        t = stray.replace(t, "")
        for (i in codeBlocks.indices) t = t.replace("\u0001SAVE$i\u0001", codeBlocks[i])
        c = t

        // NGA 正文里常出现 &#160; 这类实体，浏览器管不了，得自己解
        // 这里解码后的结果还要交给 WebView 的 HTML parser；< > & 必须继续以实体形式存在，
        // 否则 &lt;b&gt; 会被二次解码成真正的标签。纯文本用的 bbText 才解成普通字符。
        c = decodeEntities(c, forHtml = true)

        return balanceHtml(sanitize(c))
    }

    private val RE_DEC = Regex("&#(\\d{1,7});")
    private val RE_HEX = Regex("&#[xX]([0-9a-fA-F]{1,6});")
    private val RE_NAMED = Regex("&(nbsp|emsp|ensp|thinsp|zwsp|shy|amp|lt|gt|quot|apos|hellip|mdash|ndash|middot|ldquo|rdquo|lsquo|rsquo);")

    fun decodeEntities(s: String, forHtml: Boolean = false): String {
        fun decoded(text: String): String = if (forHtml) escapeHtml(text) else text
        var out = s
        // NGA 在被引内容里会用连续的 &emsp; 占位（来源是空行/缩进）。
        // 不猜它是换行还是缩进——统一压成一个普通空格，视觉上不留下怪异空白。
        out = Regex("(?:&emsp;|&ensp;){2,}", RegexOption.IGNORE_CASE).replace(out) { " " }
        out = RE_DEC.replace(out) { m ->
            val n = m.groupValues[1].toIntOrNull()
            if (n == null || n <= 0 || n > 0x10FFFF) m.value else decoded(String(Character.toChars(n)))
        }
        out = RE_HEX.replace(out) { m ->
            val n = m.groupValues[1].toIntOrNull(16)
            if (n == null || n <= 0 || n > 0x10FFFF) m.value else decoded(String(Character.toChars(n)))
        }
        out = RE_NAMED.replace(out) { m ->
            decoded(when (m.groupValues[1]) {
                "nbsp" -> "\u00A0"
                "emsp" -> "\u2003"
                "ensp" -> "\u2002"
                "thinsp" -> "\u2009"
                "zwsp" -> "\u200B"
                "shy" -> "\u00AD"
                "amp" -> "&"
                "lt" -> "<"
                "gt" -> ">"
                "quot" -> "\""
                "apos" -> "'"
                "hellip" -> "…"
                "mdash" -> "—"
                "ndash" -> "–"
                "middot" -> "·"
                "ldquo", "rdquo" -> "\""
                "lsquo", "rsquo" -> "'"
                else -> m.value
            })
        }
        // 解码后残留的连续空白字符也压成一个普通空格
        out = Regex("[\u2002\u2003\u2009]{2,}").replace(out, " ")
        return out
    }

    private fun normalizeHref(href: String): String {
        val h = href.trim()
        return when {
            Regex("^(https?:|mailto:)", RegexOption.IGNORE_CASE).containsMatchIn(h) -> h
            h.startsWith("//") -> "https:$h"
            h.startsWith("/") -> "https://bbs.nga.cn$h"
            else -> h
        }
    }

    private fun colorToHex(name: String): String? {
        if (name.isEmpty()) return null
        COLORS[name]?.let { return it }
        if (Regex("^#[0-9a-f]{3,8}$", RegexOption.IGNORE_CASE).matches(name)) return name
        if (Regex("^[a-z]{3,20}$", RegexOption.IGNORE_CASE).matches(name)) return name
        return null
    }

    private fun stripTags(s: String): String = Regex("<[^>]+>").replace(s, "")

    private val VOID_TAGS = setOf(
        "br", "img", "hr", "input", "meta", "link", "source", "wbr",
        "col", "area", "base", "embed", "param", "track",
    )

    private val HTML_TAG = Regex("<(/?)([a-zA-Z][a-zA-Z0-9]*)([^>]*)>")

    /**
     * 补齐标签配对。
     * NGA 帖子里常有孤立的 [/align]、[/size]、[/quote]（手打或从别处贴来的），
     * 转成 HTML 就是多余的 </div></span>：它会把上层容器提前闭合，
     * 结果评论内容跑到卡片外面、折叠评论区也收不干净。
     */
    fun balanceHtml(html: String): String {
        if (html.indexOf('<') < 0) return html
        val sb = StringBuilder(html.length + 64)
        val stack = ArrayDeque<String>()
        var last = 0
        for (m in HTML_TAG.findAll(html)) {
            sb.append(html, last, m.range.first)
            last = m.range.last + 1
            val closing = m.groupValues[1] == "/"
            val name = m.groupValues[2].lowercase()
            val tail = m.groupValues[3]
            if (name in VOID_TAGS || tail.endsWith("/")) {
                sb.append(m.value)
                continue
            }
            if (!closing) {
                stack.addLast(name)
                sb.append(m.value)
                continue
            }
            val idx = stack.indexOfLast { it == name }
            if (idx < 0) continue // 孤立的闭标签：丢掉
            while (stack.size - 1 > idx) sb.append("</").append(stack.removeLast()).append(">")
            stack.removeLast()
            sb.append(m.value)
        }
        sb.append(html, last, html.length)
        while (stack.isNotEmpty()) sb.append("</").append(stack.removeLast()).append(">")
        return sb.toString()
    }

    private val EVENT_ATTR = Regex("\\son[a-z]+\\s*=\\s*(?:\"[^\"]*\"|'[^']*'|[^\\s>]+)", RegexOption.IGNORE_CASE)
    private val JS_ATTR = Regex("(href|src)\\s*=\\s*(\"|')\\s*javascript:[^\"']*\\2", RegexOption.IGNORE_CASE)

    fun sanitize(html: String): String {
        var s = html.replace(Regex("<script[\\s\\S]*?</script>", RegexOption.IGNORE_CASE), "")
        // 只能在标签内部找属性和事件处理器。以前在整段 HTML 上跑 \son[a-z]+=：
        // 正文/代码里的 `var one = 1`、`let online = true` 也会被当成 on* 属性删掉。
        s = Regex("<[^>]*>").replace(s) { m ->
            m.value.replace(EVENT_ATTR, "").replace(JS_ATTR, "$1=$2#$2")
        }
        return s
    }

    /**
     * 轻量 BBCode → 纯文本：只给「章节字数 / 标题 / 预览」用，**不渲染 HTML**。
     * 分章要给每个楼主楼层取文字，走完整 renderContent 的话 5000 多章要一两分钟。
     */
    fun bbText(raw: String?): String {
        if (raw.isNullOrEmpty()) return ""
        var s = raw
        // 引用块整体保留文字（去掉标记与作者行）
        s = s.replace(Regex("\\[quote\\]", RegexOption.IGNORE_CASE), "")
        s = s.replace(Regex("\\[/quote\\]", RegexOption.IGNORE_CASE), "")
        s = s.replace(Regex("\\[pid=\\d+(?:,[^\\]]*)?\\][\\s\\S]*?\\[/pid\\]", RegexOption.IGNORE_CASE), "")
        // 图片/音频/表情：没有文字价值
        s = s.replace(Regex("\\[img[^\\]]*\\][\\s\\S]*?\\[/img\\]", RegexOption.IGNORE_CASE), "")
        // 截断的 [img]./mon_x 后面可能还有正文；只吃到空白/下一个 [，不能把后文吞掉。
        s = s.replace(Regex("\\[img[^\\]]*\\]\\s*[^\\s\\[]*", RegexOption.IGNORE_CASE), "")
        s = s.replace(Regex("\\[s:[^\\]]*\\]", RegexOption.IGNORE_CASE), "")
        // 链接/颜色/字体等：留文字去标记
        s = s.replace(Regex("\\[(?:url|color|size|font|align|collapse)(?:=[^\\]]*)?\\]", RegexOption.IGNORE_CASE), "")
        s = s.replace(Regex("\\[/(?:url|color|size|font|align|collapse|b|i|u|del|s|h|uid|code|list|table|tr|td)\\]", RegexOption.IGNORE_CASE), "")
        s = s.replace(Regex("\\[(?:b|i|u|del|s|h|\\*|code|table|tr|td|uid(?:=\\d+)?|list(?:=\\d*)?)\\]", RegexOption.IGNORE_CASE), "")
        // 换行
        s = s.replace(Regex("<br\\s*/?>", RegexOption.IGNORE_CASE), "\n")
        s = s.replace("<span class=\"para-break\"></span>", "\n")
        s = s.replace(Regex("<[^>]+>"), "")
        s = decodeEntities(s)
        return s
    }

    /**
     * 摘录用的纯文本：先剔除引用块（被引楼自己引别人的那段），
     * 否则摘出来的是「别人说过的话」，而不是这一楼自己说的。
     */
    fun excerpt(html: String?, max: Int = 200): String {
        if (html.isNullOrEmpty()) return ""
        var s: String = html
        repeat(3) {
            s = s.replace(Regex("<blockquote[^>]*>[\\s\\S]*?</blockquote>", RegexOption.IGNORE_CASE), " ")
            s = s.replace(Regex("<div class=\"quote-author\">[\\s\\S]*?</div>", RegexOption.IGNORE_CASE), " ")
        }
        // 自绘播放器里的按钮/时间文本（▶ 0:00 --:--）不是正文；先摘掉播放器再判断有没有文字。
        // 否则纯音频楼的 excerpt 会返回播放器按钮字符，[音频] 占位分支永远走不到。
        val text = toText(Regex("<div class=\"nga-player\">[\\s\\S]*?</div>", RegexOption.IGNORE_CASE).replace(s, " "))
        if (text.isNotEmpty()) return text.take(max)
        // 纯图片/纯音频的楼没有文字，给个占位，否则前端拿到空串就不显示摘录
        val imgs = Regex("<img\\b", RegexOption.IGNORE_CASE).findAll(s).count()
        val audio = Regex("<audio\\b|class=\"nga-player\"", RegexOption.IGNORE_CASE).findAll(s).count()
        val bits = ArrayList<String>(2)
        if (imgs > 0) bits.add(if (imgs > 1) "[图片 ×$imgs]" else "[图片]")
        if (audio > 0) bits.add("[音频]")
        return bits.joinToString(" ")
    }

    fun toText(html: String): String {
        var t = html
        t = t.replace("<span class=\"para-break\"></span>", "\n")
        t = t.replace(Regex("<br\\s*/?>", RegexOption.IGNORE_CASE), "\n")
        t = t.replace(Regex("</(?:p|div|li|blockquote|details|summary|tr|h\\d)>", RegexOption.IGNORE_CASE), "\n")
        t = t.replace(Regex("<[^>]+>"), "")
        t = t.replace("&nbsp;", " ").replace("&lt;", "<").replace("&gt;", ">")
            .replace("&quot;", "\"").replace("&#x27;", "'").replace("&amp;", "&")
        t = t.replace(Regex("\\n{3,}"), "\n\n")
        return t.trim()
    }
}
