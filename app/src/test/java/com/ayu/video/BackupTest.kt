package com.ayu.video

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v1.0.15 阶段 7：备份与还原纯函数测试（Backup.build/parse 往返 + 校验拒绝）。
 * 不碰 SharedPreferences、不发网络。
 */
class BackupTest {
    private fun sample() = Backup.BackupData(
        sourcesJson = """[{"name":"影子","api":"https://example.com/api.php","type":"maccms","cats":[]}]""",
        parsesJson = """[{"name":"解析1","url":"https://parse.example.com/?url="}]""",
        favorites = listOf("mac:影子:1", "mac:影子:2"),
        historyJson = """{"mac:影子:1":{"pos":60000,"dur":3600000,"ep":3}}""",
        displaySourceApi = "https://example.com/api.php",
        lastWatchedId = "mac:影子:1",
    )

    @Test
    fun roundTripKeepsEverything() {
        val data = sample()
        val parsed = Backup.parse(Backup.build(data) ?: error("build 不应失败"))
        assertNotNull(parsed)
        assertEquals(1, org.json.JSONArray(parsed!!.sourcesJson).length())
        assertEquals("影子", org.json.JSONArray(parsed.sourcesJson).getJSONObject(0).getString("name"))
        assertEquals(1, org.json.JSONArray(parsed.parsesJson).length())
        assertEquals(listOf("mac:影子:1", "mac:影子:2"), parsed.favorites)
        assertEquals(3, org.json.JSONObject(parsed.historyJson).getJSONObject("mac:影子:1").getInt("ep"))
        assertEquals("https://example.com/api.php", parsed.displaySourceApi)
        assertEquals("mac:影子:1", parsed.lastWatchedId)
    }

    @Test
    fun emptyBackupRoundTrips() {
        val data = Backup.BackupData("[]", "[]", emptyList(), "{}", "")
        val parsed = Backup.parse(Backup.build(data) ?: error("build 不应失败"))
        assertNotNull(parsed)
        assertEquals("[]", parsed!!.sourcesJson)
        assertTrue(parsed.favorites.isEmpty())
    }

    @Test
    fun build_returnsNullOnIllegalJson() {
        // v1.0.43 P2-22（总负责人收尾）：build 不再让 JSONArray 的原始
        // 异常抛出去，非法 JSON 返回 null。
        assertNull(Backup.build(sample().copy(sourcesJson = "not-json")))
        assertNull(Backup.build(sample().copy(historyJson = "[1,2]")))
    }

    @Test
    fun parse_rejectsNonObjectLives_acceptsMissingLives() {
        // v1.0.43 P2-22：lives 存在但不是对象时严格拒绝；老备份没有
        // lives 项时仍按空处理。
        val built = Backup.build(sample()) ?: error("build 不应失败")
        val withBadLives = org.json.JSONObject(built).put("lives", "not-an-object").toString()
        assertNull(Backup.parse(withBadLives))
        // v1.0.43 总负责人收尾：JSONObject.remove() 返回的是被删的值，
        // 不是父对象——先 remove 再对父对象 toString()。
        val noLivesObj = org.json.JSONObject(built)
        noLivesObj.remove("lives")
        val withoutLives = noLivesObj.toString()
        assertNotNull(Backup.parse(withoutLives))
    }

    @Test
    fun malformedJsonRejected() {
        assertNull(Backup.parse("not json at all"))
        assertNull(Backup.parse("{"))
        assertNull(Backup.parse(""))
    }

    @Test
    fun wrongAppRejected() {
        assertNull(Backup.parse("""{"app":"com.other.app","sources":[],"parses":[],"favs":[],"history":{}}"""))
    }

    @Test
    fun missingSectionsRejected() {
        // 缺 sources
        assertNull(Backup.parse("""{"app":"com.ayu.video","parses":[],"favs":[],"history":{}}"""))
        // 缺 history
        assertNull(Backup.parse("""{"app":"com.ayu.video","sources":[],"parses":[],"favs":[]}"""))
    }

    @Test
    fun badElementRejected() {
        // 源缺 api
        assertNull(Backup.parse("""{"sources":[{"name":"x"}],"parses":[],"favs":[],"history":{}}"""))
        // 解析接口缺 url
        assertNull(Backup.parse("""{"sources":[],"parses":[{"name":"x"}],"favs":[],"history":{}}"""))
        // 历史值不是对象
        assertNull(Backup.parse("""{"sources":[],"parses":[],"favs":[],"history":{"a":"b"}}"""))
        // favs 不是字符串数组
        assertNull(Backup.parse("""{"sources":[],"parses":[],"favs":[1],"history":{}}"""))
    }

    @Test
    fun missingOptionalFieldsDefaultEmpty() {
        val parsed = Backup.parse("""{"sources":[],"parses":[],"favs":[],"history":{}}""")
        assertNotNull(parsed)
        assertEquals("", parsed!!.displaySourceApi)
        assertEquals("", parsed.lastWatchedId)
    }
}
