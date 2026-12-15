package com.anke.reader

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 老书数据契约迁移：schema=1 的 meta 读进来后要能补齐 authorId / onlyOp，并修正楼层标记。 */
class MigrationTest {

    private fun floor(lou: Int, uid: Long, isOp: Boolean) = Floor(
        pid = 1000L + lou, lou = lou, uid = uid, name = if (isOp) "楼主" else "读者$lou",
        ts = 1700000000L + lou, likes = 0, raw = "<p>lou$lou</p>", isOp = isOp,
        subs = emptyList(), avatar = "",
    )

    private fun oldMeta(floors: List<Floor>, withAuthorId: Boolean = false): JSONObject {
        val o = JSONObject()
            .put("id", "123").put("tid", 123L).put("title", "t").put("author", "楼主")
            .put("forum", "f").put("source", "nga").put("pages", 2)
            .put("createdAt", "2026-01-01").put("updatedAt", "2026-01-02")
        if (withAuthorId) o.put("authorId", 42L)
        return o
    }

    private fun book(floors: List<Floor>, authorId: Long, onlyOp: Boolean = false): Book {
        val chapters = Books.buildChapters(floors.toMutableList(), false, 0).toMutableList()
        return Book(
            id = "123", tid = 123L, title = "t", author = "楼主", authorId = authorId,
            forum = "f", source = "nga", pages = 2,
            createdAt = "2026-01-01", updatedAt = "2026-01-02",
            floors = floors.toMutableList(), chapters = chapters, onlyOp = onlyOp,
        )
    }

    @Test
    fun oldMetaWithoutAuthorIdIsInferredFromOpFloors() {
        val floors = mutableListOf(floor(0, 42, true), floor(1, 7, false), floor(2, 42, true))
        val b = Book.fromParts(oldMeta(floors), floors)
        assertEquals("老 meta 没有 authorId", 0L, b.authorId)
        val dirty = Book.migrate(b)
        assertEquals("authorId 应从带 isOp 的楼层反推出来", 42L, b.authorId)
        assertFalse("标记本来就对，不该动章节", dirty)
    }

    @Test
    fun lostOpFlagsAreRepaired() {
        // authorId 已知，但楼层标记全丢（都成了 false）
        val floors = mutableListOf(floor(0, 42, false), floor(1, 7, false), floor(2, 42, false))
        val b = book(floors, authorId = 42L)
        val dirty = Book.migrate(b)
        assertTrue("应检测到标记被修正", dirty)
        assertEquals(2, b.floors.count { it.isOp })
    }

    @Test
    fun migrateIsIdempotent() {
        val floors = mutableListOf(floor(0, 42, true), floor(1, 7, false))
        val b = book(floors, authorId = 42L)
        assertFalse("已正确的书不该被改", Book.migrate(b))
        assertFalse("再跑一次还是一样", Book.migrate(b))
    }

    @Test
    fun metaCarriesSchemaAndOnlyOp() {
        val floors = mutableListOf(floor(0, 42, true), floor(1, 7, false))
        val b = book(floors, authorId = 42L, onlyOp = true)
        val meta = b.metaJson()
        assertEquals("当前 schema 版本", Book.SCHEMA, meta.optInt("schema", -1))
        assertTrue("onlyOp 要落盘", meta.optBoolean("onlyOp", false))
        assertEquals(42L, meta.optLong("authorId"))
    }
}