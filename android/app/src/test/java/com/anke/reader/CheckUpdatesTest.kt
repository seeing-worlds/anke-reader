package com.anke.reader

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 「有更新」判定的纯逻辑：hasNew 触发补下，hasOpNew 才亮标签。 */
class CheckUpdatesTest {

    private fun raw(pid: Long, uid: Long) = NgaRawFloor(
        pid = pid, lou = 1, uid = uid, name = "n$uid", ts = 1700000000L,
        likes = 0, raw = "<p>x</p>", subs = emptyList(), avatar = "",
    )

    private fun floor(pid: Long, uid: Long, isOp: Boolean) = Floor(
        pid = pid, lou = 1, uid = uid, name = "n$uid", ts = 1700000000L, likes = 0,
        raw = "<p>x</p>", isOp = isOp, subs = emptyList(), avatar = "",
    )

    private fun book(floors: List<Floor>, authorId: Long, pages: Int = 1, onlyOp: Boolean = false): Book = Book(
        id = "1", tid = 1L, title = "t", author = "a", authorId = authorId,
        forum = "f", source = "nga", pages = pages,
        createdAt = "", updatedAt = "", floors = floors.toMutableList(), chapters = mutableListOf(),
        onlyOp = onlyOp,
    )

    @Test
    fun noNewFloorsMeansNoBadge() {
        val b = book(listOf(floor(100, 42, true), floor(101, 7, false)), authorId = 42)
        val (hasNew, hasOpNew) = Repair.verdict(b, listOf(raw(100, 42), raw(101, 7)))
        assertFalse(hasNew)
        assertFalse(hasOpNew)
    }

    @Test
    fun commentOnlyTriggersDownloadButNoBadge() {
        val b = book(listOf(floor(100, 42, true)), authorId = 42)
        val (hasNew, hasOpNew) = Repair.verdict(b, listOf(raw(100, 42), raw(102, 7)))
        assertTrue("有新评论 → 要补下", hasNew)
        assertFalse("评论不该亮「有更新」", hasOpNew)
    }

    @Test
    fun opPostLightsBadge() {
        val b = book(listOf(floor(100, 42, true)), authorId = 42)
        val (hasNew, hasOpNew) = Repair.verdict(b, listOf(raw(103, 42), raw(104, 7)))
        assertTrue(hasNew)
        assertTrue("楼主发帖 → 亮标签", hasOpNew)
    }

    @Test
    fun unknownAuthorNeverLightsBadge() {
        val b = book(listOf(floor(100, 42, true)), authorId = 0L)
        val (hasNew, hasOpNew) = Repair.verdict(b, listOf(raw(103, 42)))
        assertTrue(hasNew)
        assertFalse("authorId 未知时无法判定楼主，宁可不亮", hasOpNew)
    }

    @Test
    fun oldOpFloorAlreadyKnownDoesNotCount() {
        val b = book(listOf(floor(500, 42, true)), authorId = 42)
        // 扫到的楼主楼 pid 比已知的小：不算新
        val (hasNew, hasOpNew) = Repair.verdict(b, listOf(raw(400, 42), raw(501, 7)))
        assertTrue(hasNew)
        assertFalse(hasOpNew)
    }

    @Test
    fun onlyOpBookIgnoresCommentOnlyUpdates() {
        val b = book(listOf(floor(100, 42, true)), 42, pages = 2, onlyOp = true)
        val (hasNew, hasOpNew) = Repair.verdict(b, listOf(raw(102, 7)))
        assertFalse("只看楼主：新评论不会下载，也不算有更新", hasNew)
        assertFalse(hasOpNew)
    }

    private fun page(total: Int, vararg floors: NgaRawFloor) = NgaPage(
        code = 0, msg = "", title = "t", author = "a", authorId = 42, forum = "f",
        totalPage = total, floors = floors.toList(),
    )

    @Test
    fun noNewCheckOnlyFetchesKnownLastPageOnce() {
        val b = book(listOf(floor(100, 42, true), floor(101, 7, false)), 42, pages = 2)
        val calls = mutableListOf<Int>()
        val r = Repair.scanUpdates(b) { p ->
            calls.add(p)
            assertEquals(2, p)
            page(2, raw(100, 42), raw(101, 7))
        }
        assertFalse(r.hasNew)
        assertFalse(r.hasOpNew)
        assertEquals(listOf(2), calls)
    }

    @Test
    fun newTailOnSameLastPageIsDetectedWithOneRequest() {
        val b = book(listOf(floor(100, 42, true), floor(101, 7, false)), 42, pages = 2)
        val calls = mutableListOf<Int>()
        val r = Repair.scanUpdates(b) { p ->
            calls.add(p)
            page(2, raw(100, 42), raw(101, 7), raw(102, 7))
        }
        assertTrue(r.hasNew)
        assertFalse(r.hasOpNew)
        assertEquals(listOf(2), calls)
    }

    @Test
    fun newPageScansItAndFindsOpNew() {
        val b = book(listOf(floor(100, 42, true), floor(101, 7, false)), 42, pages = 2)
        val calls = mutableListOf<Int>()
        val r = Repair.scanUpdates(b) { p ->
            calls.add(p)
            if (p == 2) page(3, raw(100, 42), raw(101, 7)) else page(3, raw(103, 42), raw(104, 7))
        }
        assertTrue(r.hasNew)
        assertTrue(r.hasOpNew)
        assertEquals(listOf(2, 3), calls)
    }

    @Test
    fun onlyOpNewPageWithOnlyCommentsIsNotNew() {
        val b = book(listOf(floor(100, 42, true), floor(101, 7, false)), 42, pages = 2, onlyOp = true)
        val r = Repair.scanUpdates(b) { p ->
            if (p == 2) page(3, raw(100, 42), raw(101, 7)) else page(3, raw(102, 7))
        }
        assertFalse(r.hasNew)
        assertFalse(r.hasOpNew)
    }
}
