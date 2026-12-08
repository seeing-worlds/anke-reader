package com.anke.reader

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 版本比较：决定「有没有新版」。 */
class UpdateCompareTest {

    @Test
    fun newerPatchIsUpdate() {
        assertTrue(UpdateChecker.compare("1.0.2", "1.0.1") > 0)
        assertTrue(UpdateChecker.compare("1.1.0", "1.0.9") > 0)
        assertTrue(UpdateChecker.compare("2.0.0", "1.9.9") > 0)
    }

    @Test
    fun sameVersionIsNotUpdate() {
        assertEquals(0, UpdateChecker.compare("1.0.1", "1.0.1"))
        assertEquals(0, UpdateChecker.compare("v".replace("v", "1.0"), "1.0.0"))
    }

    @Test
    fun olderVersionIsNegative() {
        assertTrue(UpdateChecker.compare("1.0.0", "1.0.1") < 0)
        assertTrue(UpdateChecker.compare("1.9.9", "2.0.0") < 0)
    }

    @Test
    fun betaIsLowerThanItsRelease() {
        assertTrue(UpdateChecker.compare("1.0.1", "1.0.1-beta") > 0)
        assertTrue(UpdateChecker.compare("1.0.1-beta", "1.0.1") < 0)
        assertEquals(0, UpdateChecker.compare("1.0.1-beta", "1.0.1-beta"))
    }

    @Test
    fun betaOfNewerVersionStillWins() {
        // 1.0.2-beta 仍然比 1.0.1 新
        assertTrue(UpdateChecker.compare("1.0.2-beta", "1.0.1") > 0)
    }
}