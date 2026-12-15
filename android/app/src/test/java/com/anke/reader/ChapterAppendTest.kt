package com.anke.reader

import org.junit.Assert.assertEquals
import org.junit.Test

/** 增量重建章节表必须和全量重建结果一致（mergeShortFloors 关闭时）。 */
class ChapterAppendTest {

    private fun floor(lou: Int, op: Boolean): Floor = Floor(
        pid = 1000L + lou, lou = lou, uid = if (op) 1L else 2L, name = if (op) "楼主" else "读者",
        ts = 1_700_000_000L + lou, likes = 0, raw = if (op) "第 $lou 楼正文\n第二行" else "评论 $lou",
        isOp = op, subs = emptyList(),
    )

    @Test
    fun appendMatchesFullRebuild() {
        val all = mutableListOf<Floor>()
        for (i in 0 until 30) all.add(floor(i, i % 3 == 0))
        val old = all.subList(0, 20).toList()
        val oldChapters = Books.buildChapters(old, false, 0)
        val full = Books.buildChapters(all, false, 0)
        val inc = Books.appendChapters(oldChapters, all, false, 0)
        assertEquals(full.size, inc.size)
        for (i in full.indices) {
            assertEquals("第 $i 章标题", full[i].title, inc[i].title)
            assertEquals("第 $i 章字数", full[i].chars, inc[i].chars)
            assertEquals("第 $i 章评论数", full[i].commentCount, inc[i].commentCount)
            assertEquals("第 $i 章楼层", full[i].ops, inc[i].ops)
        }
    }

    @Test
    fun appendWithShortFloorMergeMatchesFullRebuild() {
        val all = mutableListOf<Floor>()
        for (i in 0 until 30) all.add(floor(i, i % 3 == 0))
        val old = all.subList(0, 20).toList()
        val oldChapters = Books.buildChapters(old, true, 400)
        val full = Books.buildChapters(all, true, 400)
        val inc = Books.appendChapters(oldChapters, all, true, 400)
        assertEquals(full.size, inc.size)
        for (i in full.indices) {
            assertEquals("第 $i 章标题", full[i].title, inc[i].title)
            assertEquals("第 $i 章字数", full[i].chars, inc[i].chars)
            assertEquals("第 $i 章楼层", full[i].ops, inc[i].ops)
        }
    }

    @Test
    fun appendWithNoOpFloorsKeepsTheFallbackChapter() {
        val all = mutableListOf<Floor>()
        for (i in 0 until 4) all.add(floor(i, false))
        val old = all.subList(0, 2).toList()
        val oldChapters = Books.buildChapters(old, false, 0)
        assertEquals(1, oldChapters.size)
        val inc = Books.appendChapters(oldChapters, all, false, 0)
        assertEquals(Books.buildChapters(all, false, 0).size, inc.size)
        assertEquals(1, inc.size)
    }
}
