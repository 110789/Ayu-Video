package com.ayu.video

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * v1.0.70 单测（纯函数 + Repo 历史内存态；Compose 界面与真机链路只静态改、待真机验）。
 *
 * - (1) 猜你喜欢两排 + 个性化：rankSimilarVideos 打分排序、HistoryEntry
 *   type/genre 字段 JSON 往返与老记录缺字段默认、saveHistory/backfillHistoryMeta
 *   的 type/genre 记录与保留旧值。
 * - (2) 搜索页只显示有结果的组：纯界面改动（删两处失败清单、空态文案改
 *   “没有搜到相关影片”），shownSearchGroups/errorSearchGroups 纯函数本身
 *   不动（见 SearchHistoryTest）；失败信息仍留在 SearchGroup.error 里。
 * - (3) 分类加载文案隐藏：纯界面改动（删 Screens.kt 末尾 else 分支），
 *   无新纯函数；同区两条状态提示不动。
 * - (4) 直播/点播播放器图标统一：界面改动 + 共享组件，纯函数部分（如有）
 *   在实现文件旁测；播放器真机链路待真机验。
 */
class Fix70Test {

    // ---------- 版号钉（只留最新版一处；旧版钉见 Fix62Test/Fix63Test/Fix64Test/Fix65Test/Fix66Test/Fix67Test/Fix68Test/Fix69Test 的注） ----------

    // v1.0.86 审查：版本号钉子随升版更新（1.0.85/vc86 → 1.0.86/vc87）。
    @Test
    fun version_1_0_81() {
        val gradle = listOf(File("build.gradle.kts"), File("app/build.gradle.kts"))
            .firstOrNull { it.exists() }?.readText()
            ?: throw IllegalStateException("找不到 build.gradle.kts")
        assertTrue(gradle.contains("versionCode = 120"))
        assertTrue(gradle.contains("versionName = \"1.0.119\""))
    }

    // ---------- (1) rankSimilarVideos ----------

    private fun vid(id: String, title: String, type: String, genre: String = "") =
        Video(id, title, "", type, 2026, "", genre, 0f, "", "", 1, "", 0, 0L, 0L)

    private fun hist(
        id: String,
        title: String,
        type: String,
        genre: String = "",
        watchedAtMs: Long = 0L,
    ) = HistoryEntry(id, 1000L, 5000L, 1, title, "", watchedAtMs, type, genre)

    private val now = 1_800_000_000_000L
    private val day = 24L * 60 * 60 * 1000

    @Test
    fun rank_emptyHistory_fallsBackToSameTypeOriginalOrder() {
        val cur = vid("c1", "本片", "电影", "恐怖")
        val cands = listOf(
            vid("a1", "甲片", "电影"),
            vid("b1", "乙剧", "剧集"),
            vid("a2", "丙片", "电影"),
            vid("b2", "丁剧", "剧集"),
        )
        assertEquals(listOf("a1", "a2"), Repo.rankSimilarVideos(cur, cands, emptyList(), now).map { it.id })
    }

    @Test
    fun rank_oldRecordsWithoutType_fallsBack() {
        val cur = vid("c1", "本片", "电影")
        val cands = listOf(vid("a1", "甲片", "电影"), vid("b1", "乙剧", "剧集"))
        val history = listOf(hist("h1", "老片", "", watchedAtMs = now - day))
        assertEquals(listOf("a1"), Repo.rankSimilarVideos(cur, cands, history, now).map { it.id })
    }

    @Test
    fun rank_habitAffinity_canOutrankSameType() {
        // 本片是电影；历史里 4 条 7 天内的剧集（每条 1+2=3 分，共 12 分）盖过同 type +10。
        val cur = vid("c1", "本片", "电影", "恐怖")
        val cands = listOf(vid("m1", "甲片", "电影", "动作"), vid("s1", "乙剧", "剧集", "悬疑"))
        val history = (1..4).map { hist("h$it", "剧$it", "剧集", watchedAtMs = now - day) }
        assertEquals(listOf("s1", "m1"), Repo.rankSimilarVideos(cur, cands, history, now).map { it.id })
    }

    @Test
    fun rank_weakHabit_keepsSameTypeFirst() {
        // 只有 1 条 100 天前的剧集记录（亲密度 1 分），盖不过同 type +10。
        val cur = vid("c1", "本片", "电影")
        val cands = listOf(vid("s1", "乙剧", "剧集"), vid("m1", "甲片", "电影"))
        val history = listOf(hist("h1", "老剧", "剧集", watchedAtMs = now - 100 * day))
        assertEquals(listOf("m1", "s1"), Repo.rankSimilarVideos(cur, cands, history, now).map { it.id })
    }

    @Test
    fun rank_genreBonus_breaksTie() {
        // 同 type、亲密度相同（各 1 分）时，与本片同 genre 的 +3 排前面。
        val cur = vid("c1", "本片", "电影", "恐怖")
        val cands = listOf(vid("m1", "甲片", "电影", "动作"), vid("m2", "乙片", "电影", "恐怖"))
        val history = listOf(hist("h1", "老片", "电影", watchedAtMs = now - 100 * day))
        assertEquals(listOf("m2", "m1"), Repo.rankSimilarVideos(cur, cands, history, now).map { it.id })
    }

    @Test
    fun rank_excludesWatchedTitlesAndCurrentId() {
        val cur = vid("c1", "本片", "电影")
        val cands = listOf(
            vid("c1", "本片别名", "电影"),
            vid("w1", "已看过", "电影"),
            vid("n1", "新片", "电影"),
        )
        val history = listOf(hist("h1", "已看过", "电影", watchedAtMs = now - day))
        assertEquals(listOf("n1"), Repo.rankSimilarVideos(cur, cands, history, now).map { it.id })
    }

    @Test
    fun rank_recencyBonus_30daysBeatsOld() {
        // 20 天前看的（1+1=2 分）排在 100 天前看的（1 分）前面。
        val cur = vid("c1", "本片", "电影")
        val cands = listOf(vid("b1", "乙片", "动漫"), vid("a1", "甲片", "剧集"))
        val history = listOf(
            hist("h1", "老漫", "动漫", watchedAtMs = now - 100 * day),
            hist("h2", "近剧", "剧集", watchedAtMs = now - 20 * day),
        )
        assertEquals(listOf("a1", "b1"), Repo.rankSimilarVideos(cur, cands, history, now).map { it.id })
    }

    @Test
    fun rank_affinityCap20_tiesKeepOriginalOrder() {
        // X 类 10 条 7 天内记录（ raw 30 分，上限 20）、Y 类 7 条（raw 21 分，上限 20）：
        // 封顶后同分，按候选原顺序（Y 在前）。
        val cur = vid("c1", "本片", "电影")
        val cands = listOf(vid("y1", "乙片", "综艺"), vid("x1", "甲片", "动漫"))
        val history = (1..10).map { hist("hx$it", "漫$it", "动漫", watchedAtMs = now - day) } +
            (1..7).map { hist("hy$it", "综$it", "综艺", watchedAtMs = now - day) }
        assertEquals(listOf("y1", "x1"), Repo.rankSimilarVideos(cur, cands, history, now).map { it.id })
    }

    @Test
    fun rank_limitSixAndDedupeById() {
        val cur = vid("c1", "本片", "电影")
        val cands = (1..8).map { vid("a$it", "片$it", "电影") } + listOf(vid("a1", "片1重名", "电影"))
        val out = Repo.rankSimilarVideos(cur, cands, emptyList(), now)
        assertEquals(6, out.size)
        assertEquals(listOf("a1", "a2", "a3", "a4", "a5", "a6"), out.map { it.id })
    }

    @Test
    fun rank_emptyCurrentType_returnsEmpty() {
        val cur = vid("c1", "本片", "")
        val cands = listOf(vid("a1", "甲片", "电影"))
        assertTrue(Repo.rankSimilarVideos(cur, cands, emptyList(), now).isEmpty())
    }

    // ---------- (1) ⑤补丁：同名去重（归一化标题 + 语言后缀剥离） ----------

    @Test
    fun similarDedupeKey_stripsLanguageSuffix() {
        assertEquals("香港人在北京", Repo.similarDedupeKey("香港人在北京 国语"))
        assertEquals("香港人在北京", Repo.similarDedupeKey("香港人在北京粤语版"))
        assertEquals("香港人在北京", Repo.similarDedupeKey("香港人在北京"))
        // 标题本身就是后缀词时不剥；普通不同名不受影响。
        assertEquals("国语", Repo.similarDedupeKey("国语"))
        assertEquals("甲片", Repo.similarDedupeKey("甲片"))
    }

    @Test
    fun rank_sameTitleDifferentSuffix_scoredBranch_keepsHigherScored() {
        // 计分分支：同名两条（g1 国语版、g2 普通版），g2 与本片同 genre（都市）+3，
        // 分比 g1 高；排序后去重必须留分高的 g2，不是先出现的 g1。
        val cur = vid("c1", "本片", "电影", "都市")
        val cands = listOf(
            vid("g1", "香港人在北京 国语", "剧集", "动作"),
            vid("g2", "香港人在北京", "剧集", "都市"),
            vid("m1", "甲片", "电影", "动作"),
        )
        val history = (1..4).map { hist("h$it", "剧$it", "剧集", watchedAtMs = now - day) }
        assertEquals(listOf("g2", "m1"), Repo.rankSimilarVideos(cur, cands, history, now).map { it.id })
    }

    @Test
    fun rank_sameTitleDifferentSuffix_fallbackBranch_keepsFirst() {
        // 回退分支（空历史）：同名两条按原顺序留第一条；普通不同名不受影响。
        val cur = vid("c1", "本片", "电影")
        val cands = listOf(
            vid("g1", "香港人在北京 国语", "电影"),
            vid("g2", "香港人在北京", "电影"),
            vid("m1", "甲片", "电影"),
            vid("m2", "乙片", "电影"),
        )
        assertEquals(
            listOf("g1", "m1", "m2"),
            Repo.rankSimilarVideos(cur, cands, emptyList(), now).map { it.id },
        )
    }

    // ---------- (1) HistoryEntry type/genre 字段 ----------

    @Test
    fun historyJson_typeGenre_roundTrip() {
        val e = HistoryEntry("id1", 1000L, 5000L, 2, "片名", "pic", now, "电影", "恐怖")
        val back = historyEntryFromJson("id1", historyEntryToJson(e))
        assertEquals("电影", back.type)
        assertEquals("恐怖", back.genre)
        assertEquals(1000L, back.posMs)
    }

    @Test
    fun historyJson_oldRecordWithoutTypeGenre_defaultsEmpty() {
        val o = org.json.JSONObject()
            .put("pos", 1000L).put("dur", 5000L).put("ep", 1)
            .put("title", "老片").put("pic", "").put("watchedAtMs", 0L)
        val back = historyEntryFromJson("old1", o)
        assertEquals("", back.type)
        assertEquals("", back.genre)
    }

    @Test
    fun saveHistory_recordsTypeGenre_andPreservesOnEmpty() {
        val id = "mac:fix70:1"
        try {
            Repo.saveHistory(id, 1000L, 5000L, 1, "片名", "", "电影", "恐怖")
            val e = Repo.history[id]!!
            assertEquals("电影", e.type)
            assertEquals("恐怖", e.genre)
            // 第二次保存不带 type/genre 时保留旧值（与标题/海报同款）。
            Repo.saveHistory(id, 2000L, 5000L, 1, "片名", "", "", "")
            val e2 = Repo.history[id]!!
            assertEquals("电影", e2.type)
            assertEquals("恐怖", e2.genre)
        } finally {
            Repo.history.remove(id)
        }
    }

    @Test
    fun backfillHistoryMeta_fillsTypeGenre() {
        val id = "mac:fix70:2"
        try {
            Repo.saveHistory(id, 1000L, 5000L, 1, "片名2", "", "", "")
            assertEquals("", Repo.history[id]!!.type)
            Repo.backfillHistoryMeta(id, "", "", "剧集", "悬疑")
            assertEquals("剧集", Repo.history[id]!!.type)
            assertEquals("悬疑", Repo.history[id]!!.genre)
        } finally {
            Repo.history.remove(id)
        }
    }
}
