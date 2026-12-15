package com.anke.reader

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 引用被 NGA 截断时会出现没有闭合的 [img]，渲染出来不能是原始码。 */
class TruncatedImgTest {

    @Test
    fun unclosedImgCodeIsDropped() {
        val html = Format.renderContent("[img]./mon_202504/30/lsQv4fa-8l")
        assertFalse("不该把 [img] 原始码当正文", html.contains("[img]"))
    }

    @Test
    fun normalImageStillRenders() {
        val html = Format.renderContent("[img]https://img.nga.cn/a/b.webp[/img]")
        assertTrue("正常图片要保留", html.contains("<img"))
    }
}