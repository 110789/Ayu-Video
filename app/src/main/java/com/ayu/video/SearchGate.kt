package com.ayu.video

/**
 * v1.0.25 搜索提交门（纯 Kotlin，可单测）：
 * 输入本身永远不触发搜索——每敲一字就搜是 1.0.24 的毛病（输个“至”
 * 就“正在搜全部源…”）。只有提交动作才搜：键盘搜索键、搜索按钮、
 * 点历史词条。空词不搜。
 *
 * UI 层（SearchScreen）只在提交时调 Repo.searchAll；Store 侧新查询
 * 取消旧查询（searchJob + SearchGeneration 两道）。
 */
object SearchSubmitGate {
    /** 提交时能不能搜：非空词才能搜。 */
    fun canSubmit(query: String): Boolean = query.isNotBlank()
}

/**
 * v1.0.25 搜索代号守卫（纯 Kotlin，可单测）：新搜索开始时代号 +1，
 * 旧搜索跑出的结果到 addGroup 时按代号丢弃。配合 searchJob 的取消
 * 用——取消是第一道（停掉还没跑完的协程），代号是第二道（拦住
 * 已经跑出、但提交时还没来得及取消的结果）。
 */
class SearchGeneration {
    private var current = 0

    /** 新搜索开始：代号 +1，返回新代号。 */
    fun next(): Int = ++current

    /** 该代号的结果现在还能不能进列表。 */
    fun isCurrent(gen: Int): Boolean = gen == current
}
