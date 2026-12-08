package com.anke.reader

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** GitHub release JSON -> 前端结果，离线回归（网络被本机 hosts 劫持，只能这样测）。 */
class UpdateParseTest {

    private fun payload(tag: String, body: String = "- 修复了什么") =
        """{"tag_name":"$tag","name":"Release $tag","body":"$body","html_url":"https://github.com/seeing-worlds/anke-reader/releases/tag/$tag","published_at":"2026-12-01T00:00:00Z"}"""

    @Test
    fun newerReleaseIsReportedAsUpdate() {
        val r = JSONObject(UpdateChecker.parseRelease(payload("v1.0.2"), "1.0.1"))
        assertTrue(r.optBoolean("ok"))
        assertEquals("1.0.2", r.optString("latest"))
        assertEquals("1.0.1", r.optString("current"))
        assertTrue("有新版", r.optBoolean("hasUpdate"))
        assertTrue(r.optString("url").endsWith("/tag/v1.0.2"))
    }

    @Test
    fun sameOrOlderReleaseMeansUpToDate() {
        assertFalse(JSONObject(UpdateChecker.parseRelease(payload("v1.0.1"), "1.0.1")).optBoolean("hasUpdate"))
        assertFalse(JSONObject(UpdateChecker.parseRelease(payload("v1.0.0"), "1.0.1")).optBoolean("hasUpdate"))
    }

    @Test
    fun betaBuildIsNotToldToUpdateToItsOwnRelease() {
        val r = JSONObject(UpdateChecker.parseRelease(payload("v1.0.1"), "1.0.1-beta"))
        assertFalse("1.0.1-beta 用户不该被提示升级 1.0.1", r.optBoolean("hasUpdate"))
        assertTrue(r.optBoolean("isBeta"))
    }

    @Test
    fun notesAndUrlSurvive() {
        val r = JSONObject(UpdateChecker.parseRelease(payload("v1.2.0", "- 新增关于页 / 修 bug"), "1.0.1"))
        assertTrue(r.optString("notes").contains("新增关于页"))
        assertTrue(r.optString("url").startsWith("https://github.com/"))
    }

    @Test
    fun brokenJsonReturnsErrorNotCrash() {
        val r = JSONObject(UpdateChecker.parseRelease("<html>not json</html>", "1.0.1"))
        assertFalse(r.optBoolean("ok"))
        assertTrue(r.optString("error").contains("解析"))
    }
}