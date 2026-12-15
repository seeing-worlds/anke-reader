package com.anke.reader

import org.junit.Assert.assertTrue
import org.junit.Test

/** 评论里的「Reply to … Post by …」和正文的 [quote] 要长得一样：都包一层引用块。 */
class QuoteBlockTest {

    @Test
    fun replyToFormGetsQuoteBlock() {
        val html = Format.renderContent(
            "Reply to [pid=123,456,1]Reply[/pid] Post by [uid=66805012]xgfhfjfu[/uid] (2025-08-07 01:59)<br/>正文",
        )
        assertTrue(html.contains("<blockquote class=\"nga-quote\">"))
        assertTrue(html.contains("quote-author"))
        assertTrue(html.contains("正文"))
    }

    @Test
    fun strayClosingQuoteTagIsDropped() {
        val html = Format.renderContent("前面[/quote]后面")
        assertTrue(html, !html.contains("[/quote]"))
        assertTrue(html.contains("前面") && html.contains("后面"))
    }
}
