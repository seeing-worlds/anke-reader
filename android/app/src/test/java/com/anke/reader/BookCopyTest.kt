package com.anke.reader

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 更新完重建书籍时必须带全字段——之前手写 Book(...) 漏了 onlyOp，评论就被灌进「只下楼主」的书。 */
class BookCopyTest {

    private fun floor(pid: Long, uid: Long, isOp: Boolean) = Floor(
        pid = pid, lou = 1, uid = uid, name = "n", ts = 1L, likes = 0,
        raw = "<p>x</p>", isOp = isOp, subs = emptyList(), avatar = "",
    )

    private fun book() = Book(
        id = "42", tid = 42L, title = "t", author = "a", authorId = 42L,
        forum = "f", source = "nga", pages = 3,
        createdAt = "2026-01-01", updatedAt = "2026-01-02",
        floors = mutableListOf(floor(1, 42, true), floor(2, 7, false)),
        chapters = mutableListOf(), onlyOp = true,
    )

    @Test
    fun withPagesKeepsOnlyOp() {
        val b = book().withPages(pages = 10, updatedAt = "2026-02-02")
        assertTrue("只下楼主标记不能在重建时丢掉", b.onlyOp)
        assertEquals(10, b.pages)
        assertEquals("2026-02-02", b.updatedAt)
    }

    @Test
    fun withPagesKeepsIdentityFields() {
        val b = book().withPages(5, "x")
        assertEquals("42", b.id)
        assertEquals(42L, b.tid)
        assertEquals(42L, b.authorId)
        assertEquals("nga", b.source)
        assertEquals("2026-01-01", b.createdAt)
        assertEquals(2, b.floors.size)
    }
}