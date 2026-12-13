package com.ayu.video

import java.util.Collections

/**
 * v1.0.33：搜索会话缓存（报告 §3 第 7 件的搜索侧 + 任务“同词重搜不重复
 * 跑全源”）——MacCMS 搜索本来就有 MacCms.search 的内存缓存（同 TTL），
 * 蜘蛛搜索没有，每次重搜都重跑一次 JS + 联网。这里给蜘蛛搜索补同款：
 * 按“源 api‖关键词”缓存成功结果，TTL 与 MacCms.SEARCH_TTL_MS 相同
 * （180 秒：覆盖会话内重搜，又不至于让新上架的片半天搜不到）。
 * 只缓存成功结果，失败/空结果不缓存（死源可能复活，空结果每次现算）；
 * 超 64 条时整表清空（搜索会话是短时的，不做精细 LRU）。
 * 纯 Kotlin + 同步 map，JVM 可单测（时间可注入，见 nowMs 参数）。
 */
class SearchSessionCache<T>(
    private val ttlMs: Long,
    private val maxSize: Int = 64,
    private val nowMs: () -> Long = { System.currentTimeMillis() },
) {
    private data class Entry<V>(val atMs: Long, val value: V)

    private val map = Collections.synchronizedMap(mutableMapOf<String, Entry<T>>())

    fun get(key: String): T? {
        val e = map[key] ?: return null
        if (nowMs() - e.atMs > ttlMs) {
            map.remove(key)
            return null
        }
        return e.value
    }

    fun put(key: String, value: T) {
        // v1.0.43 P2-5：size 判断 + clear + put 三步包在同一个 synchronized
        // 里，否则并发下可超限或误删刚写入的条目。
        synchronized(map) {
            if (map.size >= maxSize) map.clear()
            map[key] = Entry(nowMs(), value)
        }
    }

    fun clear() {
        map.clear()
    }

    fun size(): Int = map.size
}
