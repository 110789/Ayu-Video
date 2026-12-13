package com.ayu.video

import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v1.0.23：直播播放列表并行拉取（纯 JVM，不碰网络）。
 * 覆盖：① 分流（直链频道 / 组名 / 播放列表任务，去重）、
 * ② 缓存新鲜度（24 小时）、③ 并行编排——慢地址不拖住快地址的回调、
 * 失败的任务只记自己的错误、不影响其他任务、全部收尾才返回。
 */
class LiveLoadTest {

    private fun group(name: String, vararg channels: BoxLiveChannel) =
        BoxLiveGroup(name, "", channels.toList())

    private fun ch(name: String, vararg urls: String) =
        BoxLiveChannel(name, "", "", "", urls.toList(), listOf("源1"))

    @Test
    fun collectLiveJobs_splitsDirectAndPlaylists() {
        val groups = listOf(
            group(
                "央视",
                // 直链频道：地址不是 .m3u/.m3u8/.txt 播放列表（.m3u8 结尾的地址
                // 按现有规则一律当播放列表拉取，不是直链）。
                ch("CCTV1", "https://example.com/cctv1.flv"),
                ch("列表", "https://example.com/list.txt"),
                ch("列表", "https://example.com/list.txt"),
                ch("空", ""),
            ),
            group(
                "卫视",
                ch("湖南", "https://example.com/hunan.flv"),
                ch("列表", "https://example.com/list.txt"),
            ),
        )
        val jobs = Repo.collectLiveJobs(groups)
        assertEquals(listOf("央视", "卫视"), jobs.groupNames)
        assertEquals(2, jobs.direct.size)
        assertEquals("CCTV1", jobs.direct[0].name)
        assertEquals("湖南", jobs.direct[1].name)
        // 同一（地址，组）只拉一次；同一地址在不同组里各拉一次
        assertEquals(2, jobs.playlists.size)
        // v1.0.25：任务里多了频道名（channelName），HLS 流分流时用它当频道名。
        assertTrue(jobs.playlists.contains(Repo.LivePlaylistJob("https://example.com/list.txt", "央视", "列表")))
        assertTrue(jobs.playlists.contains(Repo.LivePlaylistJob("https://example.com/list.txt", "卫视", "列表")))
    }

    @Test
    fun collectLiveJobs_directChannelsDeduped() {
        // v1.0.31：直链频道也按（名字，地址，组）去重——配置源文件本身
        // 会重复列出同一频道（如 CCTV17 两次），以前直链不去重，直接
        // 上屏就是两条；同名不同地址与同地址不同名都保留。
        val groups = listOf(
            group(
                "央视",
                ch("CCTV17", "https://example.com/cctv17.flv"),
                ch("CCTV17", "https://example.com/cctv17.flv"),
                ch("CCTV17", "https://example.com/cctv17-other.flv"),
                ch("CCTV18", "https://example.com/cctv17.flv"),
            ),
        )
        val jobs = Repo.collectLiveJobs(groups)
        assertEquals(3, jobs.direct.size)
        assertEquals(listOf("CCTV17", "CCTV17", "CCTV18"), jobs.direct.map { it.name })
    }

    @Test
    fun collectLiveJobs_m3uAndTxtArePlaylists() {
        // .m3u/.m3u8/.txt 地址仍走播放列表任务（分流只看后缀不变）；
        // v1.0.25：任务里多了频道名（channelName），拉回来后按文本内容
        // 分流——是 HLS 流就当直链频道（见 resolveFetchedPlaylist 测试），
        // 不再一律进 parse() 出 0 个频道静默丢弃。
        val groups = listOf(
            group("组", ch("a", "https://example.com/a.m3u"), ch("b", "https://example.com/b.m3u8?x=1")),
        )
        val jobs = Repo.collectLiveJobs(groups)
        assertEquals(0, jobs.direct.size)
        assertEquals(2, jobs.playlists.size)
        assertEquals("b", jobs.playlists.first { it.url.contains("b.m3u8") }.channelName)
    }

    @Test
    fun isLiveCacheFresh_24hBoundary() {
        val now = 1_800_000_000_000L
        assertTrue(Repo.isLiveCacheFresh(now - 23 * 3600 * 1000L, now))
        assertTrue(Repo.isLiveCacheFresh(now - (24 * 3600 * 1000L - 1000L), now))
        assertFalse(Repo.isLiveCacheFresh(now - 24 * 3600 * 1000L, now))
        assertFalse(Repo.isLiveCacheFresh(now - 25 * 3600 * 1000L, now))
        // v1.0.101：lastModified 在未来视为过期（防恒新鲜）。
        assertFalse(Repo.isLiveCacheFresh(now + 1000L, now))
    }

    @Test
    fun loadPlaylistsParallel_slowJobDoesNotBlockFastOne() = runBlocking {
        val jobs = listOf(
            Repo.LivePlaylistJob("https://example.com/slow.txt", "慢组"),
            Repo.LivePlaylistJob("https://example.com/fast.txt", "快组"),
            Repo.LivePlaylistJob("https://example.com/dead.txt", "死组"),
        )
        val doneAt = mutableMapOf<String, Long>()
        val start = System.currentTimeMillis()
        val fetch: suspend (Repo.LivePlaylistJob, Boolean) -> Result<List<LivePlaylist.LiveChannel>> =
            { job, _ ->
                when (job.groupName) {
                    "慢组" -> {
                        delay(1500)
                        Result.success(listOf(LivePlaylist.LiveChannel("慢台", "https://example.com/s.m3u8", "慢组")))
                    }
                    "死组" -> Result.failure(RuntimeException("HTTP 404"))
                    else -> Result.success(listOf(LivePlaylist.LiveChannel("快台", "https://example.com/f.m3u8", "快组")))
                }
            }
        Repo.loadPlaylistsParallel(jobs, false, fetch) { job, result ->
            doneAt[job.groupName] = System.currentTimeMillis() - start
            if (job.groupName == "死组") assertTrue(result.isFailure)
        }
        val elapsed = System.currentTimeMillis() - start
        // 快组与死组立刻回调，不等慢组 1.5 秒；全部收尾才返回
        assertTrue("fast=${doneAt["快组"]}", (doneAt["快组"] ?: Long.MAX_VALUE) < 1000)
        assertTrue("dead=${doneAt["死组"]}", (doneAt["死组"] ?: Long.MAX_VALUE) < 1000)
        assertTrue("slow=${doneAt["慢组"]}", (doneAt["慢组"] ?: 0) >= 1400)
        assertEquals(3, doneAt.size)
        assertTrue("elapsed=$elapsed", elapsed >= 1400 && elapsed < 4000)
    }
}
