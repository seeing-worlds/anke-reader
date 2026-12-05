package com.anke.reader

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File

/** 接口层冒烟：AppServer 里 api 路由与 JSON 形状（前端直接消费这些） */
class ApiTest {

    @Before
    fun setUp() {
        val dir = File(System.getProperty("java.io.tmpdir"), "anke-test-" + System.nanoTime())
        dir.deleteRecursively()
        Store.initRoot(dir)
    }

    private fun api(path: String): JSONObject {
        val q = Query(path.substringAfter('?', ""))
        val plain = path.substringBefore('?')
        return JSONObject(Api.handle(plain, q, "GET", ""))
    }

    @Test
    fun demoSeedsAndStateListsIt() {
        Demo.seedIfEmpty()
        val state = api("/api/state")
        val books = state.getJSONArray("books")
        assertEquals(1, books.length())
        assertEquals("demo", books.getJSONObject(0).getString("id"))
        assertEquals(false, state.getBoolean("configured"))
    }

    @Test
    fun bookDetailHasChapters() {
        Demo.seedIfEmpty()
        val book = api("/api/books/demo")
        assertEquals("末班地铁（演示安科）", book.getString("title"))
        assertEquals(5, book.getJSONObject("stats").getInt("chapters"))
        assertEquals(5, book.getJSONArray("chapters").length())
        assertEquals("序章 · 末班地铁", book.getJSONArray("chapters").getJSONObject(0).getString("title"))
    }

    @Test
    fun chapterPayloadCarriesBodyAndComments() {
        Demo.seedIfEmpty()
        val ch = api("/api/books/demo/ch/0")
        val body = ch.getString("body")
        assertTrue(body.contains("你在末班地铁的最后一节车厢里醒来"))
        assertTrue(body.contains("class=\"op-floor\""))
        assertTrue(body.contains("<details class=\"nga-dice\">"))
        assertTrue(ch.getJSONArray("comments").length() > 0)
        assertEquals(0, ch.getInt("i"))
        assertEquals(1, ch.getInt("next"))
    }

    @Test
    fun flowPayloadPages() {
        Demo.seedIfEmpty()
        val flow = api("/api/books/demo/flow?start=0&count=5")
        assertEquals(5, flow.getJSONArray("items").length())
        assertEquals(18, flow.getInt("total"))
        assertTrue(flow.getBoolean("hasMore"))
        assertTrue(flow.getJSONArray("items").getJSONObject(0).getBoolean("isOp"))
    }

    @Test
    fun rebuildFollowsCurrentRules() {
        Demo.seedIfEmpty()
        val r = JSONObject(Api.handle("/api/books/demo/rebuild", Query(""), "POST", ""))
        assertTrue(r.getBoolean("ok"))
        val after = api("/api/books/demo").getJSONObject("stats").getInt("chapters")
        assertEquals(r.getInt("chapters"), after)
        // 默认配置开启了「短楼合并」，演示书每章都不足 400 字，会被并成更少的章
        assertTrue(r.getInt("chapters") in 1..5)
    }

    @Test
    fun configRoundTrip() {
        val saved = JSONObject(
            Api.handle(
                "/api/config", Query(""), "POST",
                """{"cookie":"ngaPassportUid=123456; ngaPassportCid=abcdef","mergeShortFloors":false}""",
            ),
        )
        assertTrue(saved.getBoolean("configured"))
        assertEquals("123456", saved.getString("uid"))
        val cfg = Store.loadConfig()
        assertEquals("abcdef", cfg.cid)
        assertEquals(false, cfg.mergeShortFloors)
    }
}
