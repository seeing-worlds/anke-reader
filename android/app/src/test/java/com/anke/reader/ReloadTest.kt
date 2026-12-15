package com.anke.reader

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File

/** 重下：整本重抓覆盖；失败就一步到位地报「下载失败」，不重试。 */
class ReloadTest {

    @Before
    fun setUp() {
        val dir = File(System.getProperty("java.io.tmpdir"), "anke-reload-" + System.nanoTime())
        dir.deleteRecursively()
        Store.initRoot(dir)
        Store.saveConfig(Store.Config(uid = "", cid = ""))
        val now = Demo.isoNow()
        Store.saveBook(
            Book(
                id = "999999", tid = 999999, title = "假的帖子", author = "楼主", authorId = 1,
                forum = "安科", source = "nga", pages = 1,
                createdAt = now, updatedAt = now,
                floors = mutableListOf(), chapters = mutableListOf(),
            ),
        )
    }

    private fun api(path: String, q: String = "", method: String = "GET"): JSONObject =
        JSONObject(Api.handle(path, Query(q), method, ""))

    @Test
    fun reloadReturnsTask() {
        val r = api("/api/books/999999/reload", "", "POST")
        assertTrue(r.has("taskId"))
    }

    @Test
    fun reloadWithoutCookieFailsFast() {
        val taskId = api("/api/books/999999/reload", "", "POST").getString("taskId")
        var t = JSONObject()
        for (i in 0 until 100) {
            t = api("/api/task", "id=" + taskId)
            if (t.optBoolean("done")) break
            Thread.sleep(50)
        }
        assertTrue("应当报 Cookie 缺失，实际：" + t.toString(), t.optString("error").contains("Cookie"))
        assertEquals("下载失败", t.optString("stage"))
    }

    @Test
    fun demoCannotBeReloaded() {
        val now = Demo.isoNow()
        Store.saveBook(
            Book(
                id = "demo", tid = 1, title = "演示书", author = "楼主", authorId = 1,
                forum = "安科", source = "demo", pages = 1,
                createdAt = now, updatedAt = now,
                floors = mutableListOf(), chapters = mutableListOf(),
            ),
        )
        val r = api("/api/books/demo/reload", "", "POST")
        assertTrue(r.optString("error").contains("演示书"))
    }
}
