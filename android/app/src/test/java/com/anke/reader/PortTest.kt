package com.anke.reader

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 移植回归：与原 Node 实现（server/lib/format.mjs、book.mjs，已退役）的行为对齐。 */
class PortTest {

    private val img: (String) -> String = { Books.imgProxy(it) }

    @Test
    fun quoteAndPostBy() {
        val html = Format.renderContent(
            "[quote][b]Post by [uid=44002211]速通型读者[/uid](2026-01-12 20:31):[/b]第一层就开坑[/quote]",
            img,
        )
        assertTrue(html.contains("<blockquote class=\"nga-quote\">"))
        assertTrue(html, html.contains("引用 速通型读者 (44002211) · 2026-01-12 20:31"))
        assertTrue(html.contains("第一层就开坑"))
        assertFalse(html.contains("[b]"))
        assertFalse(html.contains("[uid="))
    }

    @Test
    fun diceFoldsKeepProcess() {
        val html = Format.renderContent("<div class='dice'><b>ROLL : 1d100</b>=12+36=<b>48</b></div>")
        assertTrue(html.contains("<details class=\"nga-dice\">"))
        assertTrue(html.contains("ROLL : 1d100 = <b>48</b>"))
        assertTrue(html.contains("过程：12+36"))
    }

    @Test
    fun imageGoesThroughProxy() {
        assertEquals(
            "https://img.nga.178.com/attachments/mon_202401/a.jpg",
            Format.normalizeImageUrl("./mon_202401/a.jpg.thumb.jpg"),
        )
        val html = Format.renderContent("[img]./mon_202401/x.png[/img]", img)
        assertTrue(html.contains("class=\"nga-img\""))
        assertTrue(html, html.contains("src=\"/img?u=" + java.net.URLEncoder.encode(
            "https://img.nga.178.com/attachments/mon_202401/x.png", "UTF-8") + "\""))
    }

    @Test
    fun collapseCodeColor() {
        val html = Format.renderContent(
            "[collapse=设定]隐藏内容[/collapse]\n[code][b]不是粗体[/b][/code][color=red]红字[/color]",
        )
        assertTrue(html.contains("<details class=\"nga-fold\"><summary>设定</summary>"))
        assertTrue(html.contains("<pre class=\"nga-code\"><code>[b]不是粗体[/b]</code></pre>"))
        assertTrue(html.contains("<span class=\"nga-fg\" style=\"--nc:#ff0000\">红字</span>"))
    }

    @Test
    fun blankLineBecomesParagraphGap() {
        val html = Format.renderContent("第一段\n\n第二段\n第三行")
        assertEquals(1, Regex("para-break").findAll(html).count())
        assertTrue(html.contains("第二段<br>第三行"))
    }

    @Test
    fun scriptAndHandlersRemoved() {
        val html = Format.renderContent("<script>alert(1)</script><b onclick=\"x()\">安全</b>")
        assertFalse(html.contains("script"))
        assertFalse(html.contains("onclick"))
        assertTrue(html.contains("安全"))
        assertFalse(Format.sanitize("<a href=\"javascript:alert(1)\">x</a>").contains("javascript:"))
    }

    @Test
    fun anonymousIdBecomesNickname() {
        val id = "#anony_" + "0123456789abcdef0123456789abcdef"
        val name = Format.anony(id)
        assertEquals(7, name.length)
        assertTrue(name.endsWith("?"))
    }

    @Test
    fun plainTextForPreview() {
        assertEquals("甲\n乙\n丙", Format.toText("甲<span class=\"para-break\"></span>乙<br>丙"))
    }

    // ------------------------------------------------------------ 分章

    private var pid = 100L

    private fun floor(lou: Int, op: Boolean, html: String, subs: List<Sub> = emptyList(), ts: Long = 1700000000L + lou * 60): Floor =
        Floor(pid = ++pid, lou = lou, uid = if (op) 900L else 100L + lou, name = if (op) "楼主" else "读者$lou",
            ts = ts, likes = 0, raw = html, isOp = op, subs = subs)

    private fun long(n: Int) = "字".repeat(n)

    @Test
    fun opFloorsBecomeChaptersAndOthersBecomeComments() {
        val pb = "<span class=\"para-break\"></span>"
        val floors = listOf(
            floor(0, true, "【第一章】$pb${long(600)}"),
            floor(1, false, "好看"),
            floor(2, false, "催更"),
            floor(3, true, "【第二章】$pb${long(600)}"),
            floor(4, false, "沙发"),
        )
        val chapters = Books.buildChapters(floors, false, 400)
        assertEquals(2, chapters.size)
        assertEquals("第一章", chapters[0].title)
        assertEquals(2, chapters[0].comments.size)
        assertEquals("第二章", chapters[1].title)
        assertEquals(1, chapters[1].comments.size)
    }

    @Test
    fun shortFloorsMergeUntilLongEnough() {
        val floors = listOf(
            floor(0, true, long(100)),
            floor(1, true, long(100)),
            floor(2, false, "中间评论"),
            floor(3, true, long(100)),
            floor(4, true, long(2000)),
        )
        val merged = Books.buildChapters(floors, true, 400)
        assertEquals(1, merged.size)
        assertEquals(listOf(0, 1, 3, 4), merged[0].ops)
        assertEquals(1, merged[0].comments.size)
        assertEquals(4, Books.buildChapters(floors, false, 400).size)
    }

    @Test
    fun subCommentsCountAndSortByTime() {
        val pb = "<span class=\"para-break\"></span>"
        val floors = listOf(
            floor(0, true, "【开篇】$pb${long(300)}",
                subs = listOf(Sub(1, 5, "点评者", 1700000005, "插一句"))),
            floor(1, false, "一楼", ts = 1700000001),
        )
        val chapters = Books.buildChapters(floors, false, 400)
        val payload = Books.chapterPayload(
            Book("t", 1, "x", "楼主", 900, "安科", "demo", 0, "", "", floors.toMutableList(), chapters.toMutableList()),
            0,
        )!!
        val comments = payload.getJSONArray("comments")
        assertEquals(2, comments.length())
        assertEquals("读者1", comments.getJSONObject(0).getString("name"))
        assertEquals("点评者", comments.getJSONObject(1).getString("name"))
        assertTrue(comments.getJSONObject(1).getBoolean("toFloor"))
    }

    @Test
    fun titleLineIsRemovedFromBody() {
        val pb = "<span class=\"para-break\"></span>"
        val floors = listOf(floor(0, true, "【序章】${pb}正文内容"))
        val chapters = Books.buildChapters(floors, false, 400)
        val payload = Books.chapterPayload(
            Book("t", 1, "x", "楼主", 900, "安科", "demo", 0, "", "", floors.toMutableList(), chapters.toMutableList()),
            0,
        )!!
        assertEquals("序章", chapters[0].title)
        val body = payload.getString("body")
        assertTrue(body.contains("正文内容"))
        assertFalse(body.contains("【序章】"))
    }

    @Test
    fun titleLineFollowedBySingleNewlineIsAlsoRemoved() {
        val floors = listOf(floor(0, true, "[Chapter 1]\nBody text here"))
        val chapters = Books.buildChapters(floors, false, 400)
        val payload = Books.chapterPayload(
            Book("t", 1, "x", "楼主", 900, "安科", "demo", 0, "", "", floors.toMutableList(), chapters.toMutableList()),
            0,
        )!!
        assertEquals("Chapter 1", chapters[0].title)
        val body = payload.getString("body")
        assertTrue(body, body.contains("Body text here"))
        assertFalse("自动标题不该在正文重复", body.contains("Chapter 1"))
    }
    @Test
    fun audioLinkBecomesPlayer() {
        val html = Format.renderContent("[url=https://cdn.example.com/a.mp3]点我听[/url]", img)
        assertTrue(html, html.contains("<div class=\"nga-player\">") && html.contains("<audio class=\"nga-audio\" preload=\"none\""))
        assertTrue(html, html.contains("cdn.example.com%2Fa.mp3"))
        assertTrue(html, html.contains("点我听"))
    }

    @Test
    fun normalLinkStaysLink() {
        val html = Format.renderContent("[url=https://example.com/page.raw]看这个[/url]", img)
        assertFalse(html, html.contains("<audio"))
        assertTrue(html, html.contains("<a class=\"nga-link\""))
    }
    @Test
    fun musicAndVideoLinksStayPlainLinks() {
        // 视频/音乐平台链接不做内嵌播放，保持普通链接
        val netease = Format.renderContent("[url=https://music.163.com/song?id=1234567]网易云[/url]", img)
        assertFalse(netease, netease.contains("<iframe"))
        assertTrue(netease, netease.contains("<a class=\"nga-link\""))
        val bili = Format.renderContent("[url=https://www.bilibili.com/video/BV1xx411c7mD]B站[/url]", img)
        assertFalse(bili, bili.contains("<iframe"))
        assertTrue(bili, bili.contains("<a class=\"nga-link\""))
    }

    @Test
    fun handTypedBgmStaysText() {
        // 作者手打的 BGM 行没有任何链接，必须原样保留，不能被当成媒体处理
        val html = Format.renderContent("本集的BGM：Scars————LANDMVRKS<br/>正文开始", img)
        assertTrue(html, html.contains("本集的BGM：Scars————LANDMVRKS"))
        assertFalse(html, html.contains("<audio"))
        assertFalse(html, html.contains("<iframe"))
    }
    @Test
    fun ngaUploadedAudioBecomesPlayer() {
        // NGA 作者上传的音频：<span class="audio" onclick=…><audio src="…mp3"></audio></span>
        val raw = "<span class=\"audio\" onclick=\"audioClick(event)\"> <audio src=\"https://img.nga.cn/attachments/mon_202403/17/lsQ2t-6j5aX10Za0.mp3?filename=a.mp3\" onended=\"x()\"></audio> </span>"
        val html = Format.renderContent(raw, img)
        assertTrue(html, html.contains("<div class=\"nga-player\">") && html.contains("<audio class=\"nga-audio\" preload=\"none\""))
        assertTrue(html, html.contains("lsQ2t-6j5aX10Za0.mp3"))
        assertFalse(html, html.contains("onclick"))
        assertFalse(html, html.contains("onended"))
        // 不能重复包代理
        assertEquals(1, Regex("/img\\?u=").findAll(html).count())
    }

    @Test
    fun emptyAudioShellIsHarmless() {
        val html = Format.renderContent("<span class=\"audio\" onclick=\"audioClick(event)\"> </span>", img)
        assertFalse(html, html.contains("<audio"))
    }
    @Test
    fun namedSpaceEntitiesAreDecoded() {
        // 单个 emsp 解码成一个 EM SPACE；连续两个以上按换行处理（见 repeatedEmspBecomesLineBreak）
        val html = Format.renderContent("甲&emsp;乙&ensp;丙&thinsp;丁")
        assertTrue(html, !html.contains("&emsp;"))
        assertTrue(html.contains("\u2003"))
        assertTrue(html.contains("\u2002") && html.contains("\u2009"))
    }
    @Test
    fun repeatedEmspCollapsesToSpace() {
        val html = Format.renderContent("甲&emsp;&emsp;乙&emsp;丙")
        assertTrue(html, !html.contains("&emsp;"))
        assertTrue("连续 emsp 不产生换行", !html.contains("甲<br>"))
        assertTrue("连续 emsp 压成空格", html.contains("甲 乙"))
    }

    @Test
    fun sanitizerKeepsTextThatLooksLikeAnEventHandler() {
        val code = Format.renderContent("[code]var one = 1\nlet online = true[/code]", img)
        assertTrue(code, code.contains("var one = 1"))
        assertTrue(code, code.contains("let online = true"))
        assertEquals("let online = true", Format.sanitize("let online = true"))
        val cleaned = Format.sanitize("<img src=x onerror=\"alert(1)\">")
        assertFalse(cleaned, cleaned.contains("onerror"))
    }

    @Test
    fun bbTextHandlesMissingTagsAndBrokenImagesWithoutEatingProse() {
        assertEquals("甲乙", Format.bbText("[list=1][*]甲[*]乙[/list]").trim())
        assertEquals("甲", Format.bbText("[table][tr][td]甲[/td][/tr][/table]").trim())
        assertEquals("某人说", Format.bbText("[uid=123]某人[/uid]说"))
        assertEquals("后面的正文", Format.bbText("[img]./mon_x 后面的正文").trim())
    }

    @Test
    fun escapedMarkupStaysLiteralTextNotHtml() {
        val html = Format.renderContent("Use &lt;b&gt;bold&lt;/b&gt; literally &amp;lt;tag&amp;gt;", img)
        assertFalse(html, html.contains("<b>bold</b>"))
        assertTrue(html, html.contains("&lt;b&gt;bold&lt;/b&gt;"))
        assertTrue(html, html.contains("&amp;lt;tag&amp;gt;"))
    }

    @Test
    fun rawNewlinesBetweenTextSurviveWhenPostAlsoHasBr() {
        val html = Format.renderContent("Line one\nLine two[quote]quote<br>inside[/quote]Line three\nLine four", img)
        assertTrue(html, html.contains("Line one<br>Line two"))
        assertTrue(html, html.contains("Line three<br>Line four"))
    }

    @Test
    fun quoteWithPostByAuthorLineWithoutBoldIsRecognized() {
        val raw = "[quote][pid=1001,1,1]Reply[/pid] Post by [uid=77]Reader[/uid] (2025-01-01 12:00): quoted[/quote]"
        val html = Format.renderContent(raw, img)
        assertTrue(html, html.contains("引用 Reader (77) · 2025-01-01 12:00"))
        assertFalse(html, html.contains("Post by"))
        assertTrue(html, html.contains("quoted"))
    }

    @Test
    fun quoteAuthorExtraBlankLineIsRemoved() {
        val raw = "[quote][b]Post by [uid=1]A[/uid](2025-01-01 00:00):[/b]<br><br>Body[/quote]"
        val html = Format.renderContent(raw, img)
        assertTrue(html, html.contains("quote-author"))
        assertTrue(html, html.contains("Body"))
        assertFalse(html, Regex("""quote-author[^\n]*</div>\s*<span class="para-break"></span>Body""").containsMatchIn(html))
    }

    @Test
    fun audioOnlyExcerptShowsAudioPlaceholder() {
        val html = Format.renderContent("<span class=\"audio\" onclick=\"audioClick(event)\"><audio src=\"https://cdn.example.com/a.mp3\"></audio></span>", img)
        assertEquals("[音频]", Format.excerpt(html))
    }
}
