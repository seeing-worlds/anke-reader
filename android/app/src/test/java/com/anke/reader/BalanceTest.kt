package com.anke.reader

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 标签配对修复：孤立的闭合标签不能把上层容器提前关掉。 */
class BalanceTest {

    private fun balanced(html: String): Boolean =
        Regex("<div\\b").findAll(html).count() == Regex("</div>").findAll(html).count()

    @Test
    fun strayCloserIsDropped() {
        assertEquals("xy", Format.balanceHtml("x</div>y"))
    }

    @Test
    fun unclosedTagsGetClosed() {
        assertEquals("<div><span>x</span></div>", Format.balanceHtml("<div><span>x"))
    }

    @Test
    fun crossingTagsAreRepaired() {
        assertEquals("<b>a<i>b</i></b>", Format.balanceHtml("<b>a<i>b</b>"))
    }

    @Test
    fun voidAndSelfClosingUntouched() {
        assertEquals("<br><img src=\"a\"><hr/>", Format.balanceHtml("<br><img src=\"a\"><hr/>"))
    }

    @Test
    fun renderWithStrayAlignStaysBalanced() {
        val html = Format.renderContent("前文[/align]后文")
        assertTrue(html.contains("前文"))
        assertTrue(html.contains("后文"))
        assertTrue("div 没配平：$html", balanced(html))
    }

    @Test
    fun renderWithStraySizeStaysBalanced() {
        val html = Format.renderContent("字[/size]字")
        val opens = Regex("<span\\b").findAll(html).count()
        val closes = Regex("</span>").findAll(html).count()
        assertEquals("span 没配平：$html", opens, closes)
    }
}
