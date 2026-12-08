package com.anke.reader

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File

/** 存取层：楼层走 jsonl 流式写读，旧格式（整本一个 json）要能读进来并迁移。 */
class StoreTest {

    @Before
    fun setUp() {
        val dir = File(System.getProperty("java.io.tmpdir"), "anke-store-" + System.nanoTime())
        dir.deleteRecursively()
        Store.initRoot(dir)
    }

    private fun sampleBook(id: String, floors: Int): Book {
        val list = ArrayList<Floor>(floors)
        for (i in 0 until floors) {
            list.add(
                Floor(
                    pid = 1000L + i, lou = i, uid = if (i % 3 == 0) 7L else 9L,
                    name = "用户$i", ts = 1_700_000_000L + i, likes = i,
                    raw = "<p>第 $i 楼的内容</p>", isOp = i % 3 == 0,
                    subs = listOf(Sub(2000L + i, 9L, "点评者", 1_700_000_500L, "<p>附言</p>")),
                ),
            )
        }
        val chapters = Books.buildChapters(list, mergeShortFloors = false, minCharsRaw = 0)
        return Book(
            id = id, tid = id.toLongOrNull() ?: 1L, title = "测试书", author = "楼主",
            authorId = 7L, forum = "安科", source = "nga", pages = 1,
            createdAt = "2026-01-01", updatedAt = "2026-01-02",
            floors = list, chapters = chapters.toMutableList(),
        )
    }

    @Test
    fun savesAsJsonlAndMetaThenLoadsBack() {
        val book = sampleBook("111", 120)
        Store.saveBook(book)

        assertTrue("要有 floors.jsonl", Store.floorsFile("111").isFile)
        assertTrue("要有 meta.json", Store.metaFile("111").isFile)
        assertTrue("旧的大 json 应该被删掉", !Store.bookFile("111").isFile)

        val lines = Store.floorsFile("111").readLines().filter { it.isNotBlank() }
        assertEquals(120, lines.size)

        val back = Store.loadBook("111")
        assertNotNull(back)
        assertEquals(120, back!!.floors.size)
        assertEquals(book.chapters.size, back.chapters.size)
        assertEquals(book.title, back.title)
        assertEquals(book.floors[7].raw, back.floors[7].raw)
        assertEquals(1, back.floors[7].subs.size)
        assertEquals(book.floors[3].isOp, back.floors[3].isOp)
    }

    @Test
    fun legacyJsonBookIsReadableAndMigrated() {
        val book = sampleBook("222", 30)
        // 造一份旧格式：整本一个 json
        // 直接写文件模拟旧格式（生产代码里已经没有 writeBook 了）
        Store.atomicWrite(Store.bookFile("222"), book.toJson().toString())
        Store.atomicWrite(Store.metaFile("222"), book.metaJson().toString())
        assertTrue(Store.bookFile("222").isFile)

        val back = Store.loadBook("222")
        assertNotNull(back)
        assertEquals(30, back!!.floors.size)

        // 读完之后应该已经转存成新格式
        assertTrue("迁移后要有 floors.jsonl", Store.floorsFile("222").isFile)
        assertTrue("迁移后旧 json 应删除", !Store.bookFile("222").isFile)
    }

    @Test
    fun chapterPayloadStillWorksAfterReload() {
        val book = sampleBook("333", 60)
        Store.saveBook(book)
        val back = Store.loadBook("333")!!
        val p = Books.chapterPayload(back, 0)
        assertNotNull(p)
        assertTrue(p!!.getString("body").isNotEmpty())
        assertEquals(0, p.getInt("i"))
    }
}
