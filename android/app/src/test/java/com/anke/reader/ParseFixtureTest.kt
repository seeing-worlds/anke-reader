package com.anke.reader

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 用固定 fixture 回归「NGA 响应 -> NgaPage -> 楼层」这条链，不联网。 */
class ParseFixtureTest {

    private fun fixture(): String =
        javaClass.classLoader!!.getResource("nga-page.json")!!.readText(Charsets.UTF_8)

    @Test
    fun parsesHeaderFields() {
        val p = NgaClient().parsePage(fixture())
        assertEquals(0, p.code)
        assertEquals("测试帖", p.title)
        assertEquals("楼主", p.author)
        assertEquals(42L, p.authorId)
        assertEquals(3, p.totalPage)
        assertEquals(2, p.floors.size)
    }

    @Test
    fun parsesFloorsAndComments() {
        val p = NgaClient().parsePage(fixture())
        val op = p.floors[0]
        assertEquals(42L, op.uid)
        assertEquals(0, op.lou)
        assertTrue("作者头像要带出来", op.avatar.startsWith("http"))
        assertEquals(1, op.subs.size)
        assertEquals("读者", op.subs[0].name)
        val reply = p.floors[1]
        assertEquals(77L, reply.uid)
        assertEquals("读者的回复", reply.raw)
    }

    @Test
    fun nonJsonBodyThrowsFriendlyError() {
        val e = runCatching { NgaClient().parsePage("<html><title>登录</title></html>") }.exceptionOrNull()
        assertTrue("应抛 NgaException", e is NgaException)
        assertTrue("错误信息要提到登录/拦截", e!!.message!!.contains("登录"))
    }
}