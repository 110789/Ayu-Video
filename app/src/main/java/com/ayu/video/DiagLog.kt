package com.ayu.video

/**
 * v1.0.17 D：播放失败诊断（纯 Kotlin，不依赖 Android，可 JVM 单测）。
 *
 * 失败屏只显示一句中文原因（[firstLine]，取错误文本的第一行）与按第一条
 * 真实失败分的类别标题（[classifyPlayFailure]）。
 *
 * v1.0.33：[buildLogText] 已删——它只被“导出日志”消费（播放器失败屏与
 * 关于页的导出入口），导出功能移除后不再有读者；Termux 自查建议随之删除
 * （它只写进导出的日志，不显示在画面上）。
 */
object DiagLog {

    /**
     * 失败提示默认只显示一句中文原因：取错误文本的第一行非空行。
     * 错误文本常是“标题 + 各源失败汇总”的多行，画面上只留标题行。
     */
    fun firstLine(error: String): String =
        error.lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() } ?: "播放失败"

    /**
     * v1.0.89：详情页解析失败只显示一句人话摘要（纯函数，可单测，
     * 长度封顶）——完整诊断进日志，不再整屏红字倒在详情页
     * （真机：hyyun 线路十几个接口跳过原因整屏显示）。
     */
    fun summarizeResolveFailure(reasons: List<String>): String {
        val all = reasons.joinToString("；")
        val summary = when {
            reasons.isEmpty() -> "该集播不了，请换线路或稍后再试"
            "HTTP 403" in all || "防盗链" in all ->
                "该集播不了：线路被防盗链拦截（403），请换线路或稍后再试"
            "PROTOCOL_ERROR" in all || "reset" in all.lowercase() ||
                "网络异常" in all || "超时" in all ->
                "该集播不了：网络连接不稳定，请换线路或稍后再试"
            "HTTP 404" in all || "HTTP 410" in all || "已失效" in all ->
                "该集播不了：播放地址已失效，请换线路"
            "没有播放地址" in all || "没有可播放" in all ->
                "该集播不了：没有可播放的地址，请换线路"
            else -> "该集播不了：解析失败，请换线路或稍后再试"
        }
        return summary.take(60)
    }

    /**
     * v1.0.23：播放失败分三类（纯函数，可测；按一条失败原因文本判定，
     * 调用方传第一条真实失败——switchFailures.firstOrNull()，没有时
     * 传 firstLine(playerError)）。
     *
     * v1052 part5 P2-11（v1.0.50 Item C 同款，照 v1.0.49 的调用点适配）：
     * 上面的“按文案猜分类”已降级为回退——生产方在失败产生时就定 kind
     * （见 [PlayFailure]），展示方只读 kind，文案永不再决定分类。
     * 回退仍保留：历史遗留的纯文本原因与真正拿不到 kind 的外部文本
     * （异常 message）走它；判定只认本 App 自己产出的原因写法（见
     * MacCms / Engines / PlayerScreen），顺序是 ③ → ② → ①（播放器
     * 标记最明确，先判）：
     * - PLAYER_ERROR：系统播放器失败 what=/extra=（Engines.kt 的
     *   onError 原样带码）、播放器初始化失败、直播流失败/结束/连接超时。
     * - DEAD_ADDRESS：地址拿到了但验活失败/已失效（“已失效”“验活失败”）、
     *   主列表通但首分片下不到（分片诊断）。
     * - NO_ADDRESS：解析没产出可播地址（“没有/没找到可播地址”“不是视频
     *   格式”“解析接口 … HTTP/超时/请求失败”“详情加载失败”“源已删除”）。
     * - UNKNOWN：认不出（标题仍用“无法播放”，原因行照旧显示原文）。
     *
     * 已知回退的误判（改 typed 后不再发生）：
     * “超时”在播放器超时文案里也被判成 NO_ADDRESS（如 45 秒看门狗的
     * “连接超时（45 秒无画面）”）；“解析异常：…”等新文案没有任何
     * 关键字，回退只能给 UNKNOWN。
     */
    enum class PlayFailureKind(val title: String) {
        NO_ADDRESS("解析没有拿到可播地址"),
        DEAD_ADDRESS("拿到的地址已失效"),
        PLAYER_ERROR("播放器报错"),
        UNKNOWN("无法播放"),
    }

    /**
     * v1052 part5 P2-11：一条带分类的失败。kind 由失败的生产方在产生时定
     * （解析链 ResolveOutcome、详情拉取、换源流程异常），reason 是照旧
     * 显示给用户的原文案；调用方只读 kind，不再拿 reason 猜分类。
     */
    data class PlayFailure(val kind: PlayFailureKind, val reason: String) {
        companion object {
            /**
             * 真拿不到 kind 的外部文本（异常 message、第三方返回的纯文案）：
             * 显式走文案回退，不要悄悄猜——调用方写 fromText 即表示“我只
             * 有文案，分类按旧规则猜”。生产方自己知道 kind 时一律直构造，
             * 不许经手这里。
             */
            fun fromText(reason: String): PlayFailure =
                PlayFailure(DiagLog.classifyPlayFailure(reason), reason)
        }
    }

    /** typed 优先：kind 已定，直接取；文案永不再参与分类。 */
    fun classifyPlayFailure(failure: PlayFailure): PlayFailureKind = failure.kind

    /**
     * 多条失败汇总时的主导分类：优先级 PLAYER_ERROR > DEAD_ADDRESS >
     * NO_ADDRESS > UNKNOWN，与旧回退在拼合文案上的关键字顺序一致——
     * 同一条汇总文案，typed 聚合与旧回退给同一分类；各条的 kind 本身
     * 是 typed 的（不是对拼合文案再猜一次）。
     */
    fun aggregateKind(failures: List<PlayFailure>): PlayFailureKind {
        if (failures.any { it.kind == PlayFailureKind.PLAYER_ERROR }) return PlayFailureKind.PLAYER_ERROR
        if (failures.any { it.kind == PlayFailureKind.DEAD_ADDRESS }) return PlayFailureKind.DEAD_ADDRESS
        if (failures.any { it.kind == PlayFailureKind.NO_ADDRESS }) return PlayFailureKind.NO_ADDRESS
        return PlayFailureKind.UNKNOWN
    }

    /**
     * 文案回退（v1052 part5 P2-11 起）：只给拿不到 typed 的历史/外部纯文本
     * 原因用。规则本身与 v1.0.23 一致，一个字没动；typed 的 kind 永远
     * 优先于它（见 [classifyPlayFailure] 的 PlayFailure 重载）。
     */
    fun classifyPlayFailure(reason: String): PlayFailureKind {
        val r = reason
        if (r.contains("系统播放器失败 what=") ||
            r.contains("播放器初始化失败") ||
            r.contains("直播流失败") ||
            r.contains("直播流已结束") ||
            r.contains("直播连接超时")
        ) return PlayFailureKind.PLAYER_ERROR
        if (r.contains("已失效") || r.contains("验活失败") || r.contains("首分片")) {
            return PlayFailureKind.DEAD_ADDRESS
        }
        if (r.contains("没有可播地址") ||
            r.contains("没有播放地址") ||
            r.contains("没找到可播地址") ||
            r.contains("返回里没有可播地址") ||
            r.contains("没有返回可播地址") ||
            r.contains("不是视频格式") ||
            r.contains("解析接口") ||
            r.contains("超时") ||
            r.contains("详情加载失败") ||
            r.contains("源已删除")
        ) return PlayFailureKind.NO_ADDRESS
        return PlayFailureKind.UNKNOWN
    }
}
