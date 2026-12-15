package com.anke.reader

import org.junit.Assert.assertEquals
import org.junit.Test

/** 头像走的是「有就显示」：解析出来的地址必须一路穿过存储和 payload，不能中途丢。 */
class AvatarTest {

    @Test
    fun floorAvatarSurvivesStorage() {
        val f = Books.toStoredFloor(
            NgaRawFloor(
                pid = 1, lou = 0, uid = 42, name = "小明", ts = 1, likes = 0, raw = "hi",
                subs = emptyList(), avatar = "https://img4.nga.178.com/avatars/a.png",
            ),
            authorId = 42,
        )
        assertEquals("https://img4.nga.178.com/avatars/a.png", f.avatar)
        assertEquals(f.avatar, Floor.from(f.toJson()).avatar)
    }

    @Test
    fun subAvatarSurvivesStorage() {
        val f = Books.toStoredFloor(
            NgaRawFloor(
                pid = 2, lou = 1, uid = 7, name = "甲", ts = 1, likes = 0, raw = "x",
                subs = listOf(
                    NgaRawSub(pid = 3, uid = 8, name = "乙", ts = 2, raw = "y", avatar = "//img.nga.cn/b.png"),
                ),
            ),
            authorId = 7,
        )
        assertEquals("//img.nga.cn/b.png", f.subs.single().avatar)
        assertEquals("//img.nga.cn/b.png", Floor.from(f.toJson()).subs.single().avatar)
    }

    @Test
    fun emptyAvatarStaysEmpty() {
        val f = Books.toStoredFloor(
            NgaRawFloor(pid = 4, lou = 2, uid = 9, name = "丙", ts = 1, likes = 0, raw = "z", subs = emptyList()),
            authorId = 9,
        )
        assertEquals("", f.avatar)
        assertEquals("", Floor.from(f.toJson()).avatar)
    }
}
