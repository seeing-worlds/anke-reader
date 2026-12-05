package com.anke.reader

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File

/** 分段落盘：下完的页要留在磁盘上，重下时能读回来接着下。 */
class PartialTest {

    @Before
    fun setUp() {
        val dir = File(System.getProperty("java.io.tmpdir"), "anke-partial-" + System.nanoTime())
        dir.deleteRecursively()
        Store.initRoot(dir)
    }

    private fun floor(pid: Long, lou: Int) = Floor(
        pid = pid, lou = lou, uid = 1, name = "楼主", ts = 1, likes = 0,
        html = "<p>x</p>", isOp = true, subs = emptyList(),
    )

    @Test
    fun pagesSurviveOnDisk() {
        Store.appendPartialPage("42", 1, listOf(floor(1, 0)))
        Store.appendPartialPage("42", 2, listOf(floor(2, 1), floor(3, 2)))
        val p = Store.readPartial("42")!!
        assertEquals(setOf(1, 2), p.donePages)
        assertEquals(3, p.floors.size)
    }

    @Test
    fun sameFloorIsNotDuplicated() {
        Store.appendPartialPage("42", 1, listOf(floor(1, 0)))
        Store.appendPartialPage("42", 1, listOf(floor(1, 0)))
        assertEquals(1, Store.readPartial("42")!!.floors.size)
    }

    @Test
    fun brokenFileIsIgnored() {
        val f = Store.partialFile("42")
        f.parentFile!!.mkdirs()
        f.writeText("\u0000not json\n")
        assertNull(Store.readPartial("42"))
    }

    @Test
    fun clearRemovesPartial() {
        Store.appendPartialPage("42", 1, listOf(floor(1, 0)))
        Store.clearPartial("42")
        assertNull(Store.readPartial("42"))
        assertTrue(!Store.partialFile("42").exists())
    }

    @Test
    fun noPartialMeansNull() {
        assertNull(Store.readPartial("999"))
    }
}
