package com.ayu.video

import org.json.JSONArray
import org.json.JSONObject
import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import java.net.URL
import java.net.URLEncoder

/**
 * v1.0.15 阶段 4：drpy 规则的纯 JVM 部分（无 Android 依赖，可单元测试）。
 * JS 引擎本身在 JsEngine.kt（QuickJS），这里只放不依赖 JS 运行时的东西：
 * 规则解析、地址模板、jsoup 宿主函数、JSONPath、UA 占位符。
 *
 * 规则格式依据（公开资料，见 NOTES.md §8）：
 * - hjdhnx/drpy3《drpy3 源写作指南》：rule 字段全集、地址模板占位符、
 *   一级/推荐/搜索的 json:/选择器五段式/js: 三种形态、二级对象形态与 '*'。
 * - 真实 drpy2 规则样例（gitcode/jihulab 上的规则提交与 pastebin 样例）：
 *   class_name/class_url 用 & 分隔；double=true 时五段式是 6 段（容器+条目）；
 *   js: 片段里 pdfh=jsp.pdfh、VODS/TABS/LISTS 全局变量、lazy 回写 input。
 * 只实现上面这份子集（NOTES.md §8 有逐项清单）；不在子集里的写法，
 * JsEngine 会报明确原因，不假装支持。
 */

/** drpy rule 对象（var rule = {...} 经 QuickJS 求值后 JSON.stringify 得到）。 */
data class DrpyRule(
    val title: String = "",
    val host: String = "",
    val homeUrl: String = "",
    val url: String = "",
    val searchUrl: String = "",
    val detailUrl: String = "",
    val className: String = "",
    val classUrl: String = "",
    val classParse: String = "",
    val headers: Map<String, String> = emptyMap(),
    val timeout: Int = 5000,
    val searchable: Int = 0,
    val quickSearch: Int = 0,
    val filterable: Int = 0,
    val playParse: Boolean = false,
    val lazy: String = "",
    val limit: Int = 0,
    val double: Boolean = false,
    /** 推荐 / 一级 / 搜索：五段式 / json: / js: 原文（'*' 表示复用一级）。 */
    val recommend: String = "",
    val level1: String = "",
    val search: String = "",
    /** 二级：原文（对象形态时是 JSON 字符串，'*' 表示直连嗅探）。 */
    val level2: String = "",
    val level2Obj: JSONObject? = null,
    /** v1.0.23 drpy3：筛选字段原文（filter/筛选，TVBox 形态 JSON 字符串）。 */
    val filtersJson: String = "",
    /** v1.0.23 drpy3：rule 里是函数的字段名（init 时在 JS 里探测到，
     *  如 一级/二级/推荐/搜索/预处理/lazy；JSON.stringify 丢函数，
     *  所以不能从 parseDrpyRule 的 JSON 里读）。 */
    val functionFields: List<String> = emptyList(),
) {
    /** 静态分类：class_name & class_url 一一对应；class_url 缺省时 id 取名。 */
    fun staticCategories(): List<SpiderJson.SpiderCategory> {
        if (className.isBlank()) return emptyList()
        val names = className.split("&").map { it.trim() }.filter { it.isNotEmpty() }
        val ids = classUrl.split("&").map { it.trim() }
        return names.mapIndexed { i, n ->
            SpiderJson.SpiderCategory(ids.getOrNull(i).orEmpty().ifEmpty { n }, n)
        }
    }

    /** 首页基准地址（homeUrl 缺省时取 host）。 */
    fun homeBase(): String = homeUrl.ifEmpty { host }
}

/** JSONObject → DrpyRule（字段缺失走缺省值；类型不对时按字符串读）。 */
fun parseDrpyRule(json: String, functionFields: List<String> = emptyList()): DrpyRule {
    val root = try {
        JSONObject(json)
    } catch (_: Exception) {
        return DrpyRule()
    }
    fun s(key: String): String = when (val v = root.opt(key)) {
        null, JSONObject.NULL -> ""
        is String -> v
        is JSONObject, is JSONArray -> v.toString()
        else -> v.toString()
    }
    fun i(key: String): Int = root.optInt(key, 0)
    // v1052 part2 P2-17：数字 1/0 与布尔 true/false 都认——org.json 的
    // optInt 对 Boolean 返回缺省 0，optBoolean 对 Number 返回缺省 false，
    // 野外规则两种写法都有（searchable: true / play_parse: 1）。
    fun numOrBool(key: String): Int = when (val v = root.opt(key)) {
        is Boolean -> if (v) 1 else 0
        is Number -> v.toInt()
        is String -> if (v.equals("true", ignoreCase = true)) 1 else v.toIntOrNull() ?: 0
        else -> 0
    }
    fun boolOrNum(key: String): Boolean = when (val v = root.opt(key)) {
        is Boolean -> v
        is Number -> v.toInt() != 0
        is String -> v.equals("true", ignoreCase = true) || v == "1"
        else -> false
    }
    // v1052 part2 P2-17：searchable 缺省时按 searchUrl 是否非空推断——只配了
    // searchUrl、没写 searchable 字段的站以前被一刀切禁搜。
    val searchUrlVal = s("searchUrl")
    val searchableVal = if (root.has("searchable")) numOrBool("searchable") else if (searchUrlVal.isNotEmpty()) 1 else 0
    val headers = HashMap<String, String>()
    root.optJSONObject("headers")?.let { h ->
        val keys = h.keys()
        while (keys.hasNext()) {
            val k = keys.next()
            headers[k] = h.optString(k, "")
        }
    }
    val level2Raw = root.opt("二级")
    val level2Obj = level2Raw as? JSONObject
    // v1.0.23 drpy3：筛选字段（filter 或 筛选）原样存 JSON 字符串；
    // 函数字段 JSON.stringify 时已丢掉，由 JsEngine.init 在 JS 里探测后传进来。
    val filterRaw = root.opt("filter") ?: root.opt("筛选")
    val filtersJson = when (filterRaw) {
        null, JSONObject.NULL -> ""
        is String -> filterRaw.trim()
        else -> filterRaw.toString()
    }
    return DrpyRule(
        title = s("title").ifEmpty { s("标题") },
        host = s("host").trim().trimEnd('/'),
        homeUrl = s("homeUrl"),
        url = s("url"),
        searchUrl = s("searchUrl"),
        detailUrl = s("detailUrl"),
        className = s("class_name"),
        classUrl = s("class_url"),
        classParse = s("class_parse"),
        headers = headers,
        timeout = i("timeout").let { if (it > 0) it else 5000 },
        searchable = searchableVal,
        quickSearch = numOrBool("quickSearch"),
        filterable = numOrBool("filterable"),
        playParse = boolOrNum("play_parse"),
        lazy = s("lazy"),
        limit = i("limit"),
        double = boolOrNum("double"),
        recommend = s("推荐"),
        level1 = s("一级"),
        search = s("搜索"),
        level2 = when (level2Raw) {
            null, JSONObject.NULL -> ""
            is JSONObject -> level2Raw.toString()
            else -> level2Raw.toString()
        },
        level2Obj = level2Obj,
        filtersJson = filtersJson,
        functionFields = functionFields,
    )
}

// ===================== drpy3：筛选 filters =====================

/** 一组筛选：key 是 extend 键（拼进地址模板的 fy<key>），name 是显示名，
 *  values 是 (显示名 n, 值 v) 对。 */
data class DrpyFilterGroup(
    val key: String,
    val name: String,
    val values: List<Pair<String, String>>,
)

/**
 * v1.0.80：筛选组显示名（纯函数，可测）——只改显示标签，不改底层筛选键
 * （key 仍拼进 extend，见 pickSpiderFilter）。
 * 源站给了真中文名就用源站的；没给名（parse 时回退到 key）或名本身就是
 * 英文键时，按已知键映射成中文；不在映射表里的原样显示。
 * （用户 2026-12-11：首页筛选行 class/lang/area/year/extend_sort
 * 全是英文前缀，看不懂。）
 */
fun filterGroupDisplayName(key: String, name: String): String {
    val token = name.trim().ifEmpty { key.trim() }
    return when (token.lowercase()) {
        "class", "type", "cate", "category" -> "类型"
        "lang", "language" -> "语言"
        "area", "region" -> "地区"
        "year" -> "年份"
        "extend_sort", "sort" -> "排序"
        else -> token
    }
}

/**
 * v1.0.23 drpy3：解析筛选字段（TVBox 形态）：
 * {tid: [{key, name, value: [{n, v}]}]}，tid 是分类 id，'*' 通配全部类。
 * 形态不对（不是对象、组缺 key、value 不是数组）时跳过该组，不让整个站
 * 因为筛选写错了就打不开；全部读不到返回空 map。纯函数，可测。
 */
fun parseDrpyFilters(filtersJson: String): Map<String, List<DrpyFilterGroup>> {
    val t = filtersJson.trim()
    if (t.isEmpty() || !t.startsWith("{")) return emptyMap()
    val out = LinkedHashMap<String, List<DrpyFilterGroup>>()
    try {
        val root = JSONObject(t)
        val tids = root.keys()
        while (tids.hasNext()) {
            val tid = tids.next()
            val groups = ArrayList<DrpyFilterGroup>()
            // v1.0.84：对照 TVBoxOS sortJson 的 filters 口径——每 tid 的值
            // 可以是一个对象，也可以是数组；以前只认数组，单对象形态的站
            // 整组筛选直接丢了（分类解析不完整的一种）。
            val single = root.optJSONObject(tid)
            if (single != null) {
                parseDrpyFilterGroup(single)?.let { groups.add(it) }
            } else {
                val groupsArr = root.optJSONArray(tid) ?: continue
                for (i in 0 until groupsArr.length()) {
                    val g = groupsArr.optJSONObject(i) ?: continue
                    parseDrpyFilterGroup(g)?.let { groups.add(it) }
                }
            }
            if (groups.isNotEmpty()) out[tid] = groups
        }
    } catch (_: Exception) {
        return emptyMap()
    }
    return out
}

/** v1.0.84：单个筛选组 {key, name, value: [{n, v}]} → DrpyFilterGroup。 */
private fun parseDrpyFilterGroup(g: JSONObject): DrpyFilterGroup? {
    val key = g.optString("key", "").trim()
    if (key.isEmpty()) return null
    val name = g.optString("name", "").trim().ifEmpty { key }
    val valuesArr = g.optJSONArray("value") ?: return null
    val values = ArrayList<Pair<String, String>>()
    for (j in 0 until valuesArr.length()) {
        val v = valuesArr.optJSONObject(j) ?: continue
        val n = v.optString("n", "")
        val value = v.optString("v", "")
        if (n.isEmpty() && value.isEmpty()) continue
        values.add(n to value)
    }
    return DrpyFilterGroup(key, name, values)
}

// ===================== drpy3：脚本预处理 =====================

/**
 * v1.0.23 drpy3：脚本预处理（纯函数，可测；JsEngine.init 求值之前跑）。
 *
 * - `export default {...}` → `var rule = {...}`（QuickJS 不是模块环境，
 *   export 语法求值直接报错）；`export const rule =` → `var rule =`；
 *   `module.exports =` → `var rule =`。
 * - `async`/`await` 改写成同步：宿主 req/pdfh 等本来就是同步的，Cash
 *   QuickJS 0.9.2 的 evaluate 又不泵 Promise 任务（探针已证实：async
 *   函数里 await 同步调用后 Promise 永远不 resolve），所以 `async
 *   function`/`async (...) =>`/`async 方法()` 去掉 async，`await`
 *   去掉；改写后函数返回普通值，走同步调用路径。
 * - 扫描器跳过字符串/模板字面量/注释：里面的 async/await/import 字样
 *   是数据不是代码，不动；模板字面量里的 ${} 表达式按代码处理。
 * - `import`/`require` 跨文件引用直接抛错（本 App 只支持单文件规则，
 *   不静默失败）；`import.meta` 是普通标识符，放过。
 */
fun preprocessDrpyScript(script: String): String {
    val out = StringBuilder(script.length)
    val n = script.length
    var i = 0
    // 模板字面量 ${} 表达式里的大括号深度栈（表达式里的 { } 要配对，
    // 深度归零才回到模板字面量状态）。
    val templateExprStack = ArrayDeque<Int>()
    var state = ScanState.NORMAL
    // v1052 part2 P1-03：正则字面量里的字符类 [...] 状态（类里的 / 不闭合正则）。
    var inRegexClass = false

    fun isIdentChar(c: Char) = c.isLetterOrDigit() || c == '_' || c == '$'
    fun isIdentStart(c: Char) = c.isLetter() || c == '_' || c == '$'
    fun skipWs(from: Int): Int {
        var k = from
        while (k < n && script[k].isWhitespace()) k++
        return k
    }
    // i 之前最近的非空白字符（判断 await 前面是不是 . 属性访问用）。
    fun prevNonWs(from: Int): Char? {
        var k = from - 1
        while (k >= 0 && script[k].isWhitespace()) k--
        return script.getOrNull(k)
    }
    // v1052 part2 P1-03：当前位置的 / 是不是正则字面量的开头（启发式）——
    // 前面是表达式起始位置（运算符/分隔符/return 等关键字）时是正则，
    // 前面是标识符/数字/)/] 时是除法。没有这道判断，/https?:\/\// 这类
    // 规则里的 // 会被当成行注释吞掉行尾，正则没闭合、整站加载失败。
    fun isRegexStart(from: Int): Boolean {
        val prev = prevNonWs(from) ?: return true
        if (prev in "=(:,[!&|?{};,+-*%^~<>") return true
        var k = from - 1
        while (k >= 0 && script[k].isWhitespace()) k--
        var start = k
        while (start >= 0 && isIdentChar(script[start])) start--
        val word = script.substring(start + 1, k + 1)
        return word in setOf("return", "case", "typeof", "in", "of", "new", "delete", "void", "throw", "else", "do")
    }

    while (i < n) {
        val c = script[i]
        when (state) {
            ScanState.NORMAL -> {
                when {
                    // v1052 part2 P1-03：正则字面量开头（// 与 /* 仍优先判注释，
                    // /= 是除法赋值，都不进正则分支）。
                    c == '/' && i + 1 < n && script[i + 1] != '/' && script[i + 1] != '*' &&
                        script[i + 1] != '=' && isRegexStart(i) -> {
                        state = ScanState.REGEX; inRegexClass = false; out.append(c); i++
                    }
                    c == '/' && i + 1 < n && script[i + 1] == '/' -> {
                        state = ScanState.LINE_COMMENT; out.append("//"); i += 2
                    }
                    c == '/' && i + 1 < n && script[i + 1] == '*' -> {
                        state = ScanState.BLOCK_COMMENT; out.append("/*"); i += 2
                    }
                    c == '\'' -> { state = ScanState.SQ; out.append(c); i++ }
                    c == '"' -> { state = ScanState.DQ; out.append(c); i++ }
                    c == '`' -> { state = ScanState.TEMPLATE; out.append(c); i++ }
                    c == '}' && templateExprStack.isNotEmpty() -> {
                        val d = templateExprStack.removeLast() - 1
                        if (d > 0) templateExprStack.addLast(d) else state = ScanState.TEMPLATE
                        out.append(c); i++
                    }
                    c == '{' && templateExprStack.isNotEmpty() -> {
                        templateExprStack[templateExprStack.size - 1] = templateExprStack.last() + 1
                        out.append(c); i++
                    }
                    isIdentStart(c) -> {
                        var j = i
                        while (j < n && isIdentChar(script[j])) j++
                        val word = script.substring(i, j)
                        when (word) {
                            "import" -> {
                                val k = skipWs(j)
                                if (k < n && script[k] == '.') {
                                    out.append(word); i = j // import.meta，放过
                                } else {
                                    throw IllegalArgumentException(
                                        "drpy 脚本用了 import 跨文件引用，本 App 只支持单文件规则",
                                    )
                                }
                            }
                            "require" -> {
                                val k = skipWs(j)
                                if (k < n && script[k] == '(') {
                                    throw IllegalArgumentException(
                                        "drpy 脚本用了 require 跨文件引用，本 App 只支持单文件规则",
                                    )
                                }
                                out.append(word); i = j
                            }
                            "export" -> {
                                val k = skipWs(j)
                                when {
                                    script.startsWith("default", k) -> {
                                        out.append("var rule ="); i = k + "default".length
                                    }
                                    // v1052 part2 P2-31：export const/let/var rule 都改写成
                                    // var rule（QuickJS 不是模块环境，留 export 即语法错）。
                                    script.startsWith("const", k) || script.startsWith("let", k) || script.startsWith("var", k) -> {
                                        val kw = if (script.startsWith("const", k)) "const" else if (script.startsWith("let", k)) "let" else "var"
                                        val k2 = skipWs(k + kw.length)
                                        if (script.startsWith("rule", k2) &&
                                            !isIdentChar(script.getOrNull(k2 + 4) ?: ' ')
                                        ) {
                                            out.append("var rule"); i = k2 + 4
                                        } else {
                                            out.append(word); i = j
                                        }
                                    }
                                    else -> { out.append(word); i = j }
                                }
                            }
                            "module" -> {
                                val k = skipWs(j)
                                if (script.startsWith(".exports", k)) {
                                    val k2 = skipWs(k + ".exports".length)
                                    if (k2 < n && script[k2] == '=') {
                                        out.append("var rule "); i = k2 // 保留 = 号
                                    } else {
                                        out.append(word); i = j
                                    }
                                } else {
                                    out.append(word); i = j
                                }
                            }
                            "async" -> {
                                // async function / async (...) => / async 方法( / async 标识 =>
                                val k = skipWs(j)
                                val drop = when {
                                    script.startsWith("function", k) -> true
                                    k < n && script[k] == '(' -> true
                                    k < n && isIdentStart(script[k]) -> {
                                        var m = k
                                        while (m < n && isIdentChar(script[m])) m++
                                        val k2 = skipWs(m)
                                        (k2 < n && script[k2] == '(') ||
                                            (k2 + 1 < n && script[k2] == '=' && script[k2 + 1] == '>')
                                    }
                                    else -> false
                                }
                                // 去掉 async 后顺带吃掉后面一个空白符，不留双空格
                                //（"async function" → "function"，不是 " function"）。
                                if (drop) {
                                    i = j
                                    if (i < n && script[i].isWhitespace()) i++
                                } else {
                                    out.append(word); i = j
                                }
                            }
                            "await" -> {
                                // 前面是 . 的是属性访问（obj.await），不动；其余去掉，
                                // 同样顺带吃掉后面一个空白符（"await req" → "req"）。
                                if (prevNonWs(i) == '.') {
                                    out.append(word); i = j
                                } else {
                                    i = j
                                    if (i < n && script[i].isWhitespace()) i++
                                }
                            }
                            else -> { out.append(word); i = j }
                        }
                    }
                    else -> { out.append(c); i++ }
                }
            }
            ScanState.LINE_COMMENT -> {
                out.append(c); i++
                if (c == '\n') state = ScanState.NORMAL
            }
            // v1052 part2 P1-03：正则字面量状态——\/ 是转义不闭合，[...] 里的 /
            // 不闭合，未转义的 / 闭合；换行没闭合时按行结束兜底回 NORMAL。
            ScanState.REGEX -> {
                out.append(c); i++
                when {
                    c == '\\' && i < n -> { out.append(script[i]); i++ }
                    c == '[' && !inRegexClass -> inRegexClass = true
                    c == ']' && inRegexClass -> inRegexClass = false
                    c == '/' && !inRegexClass -> state = ScanState.NORMAL
                    c == '\n' -> state = ScanState.NORMAL
                }
            }
            ScanState.BLOCK_COMMENT -> {
                out.append(c); i++
                if (c == '*' && i < n && script[i] == '/') { out.append('/'); i++; state = ScanState.NORMAL }
            }
            ScanState.SQ -> {
                out.append(c); i++
                if (c == '\\' && i < n) { out.append(script[i]); i++ } else if (c == '\'') state = ScanState.NORMAL
            }
            ScanState.DQ -> {
                out.append(c); i++
                if (c == '\\' && i < n) { out.append(script[i]); i++ } else if (c == '"') state = ScanState.NORMAL
            }
            ScanState.TEMPLATE -> {
                out.append(c); i++
                if (c == '\\' && i < n) {
                    out.append(script[i]); i++
                } else if (c == '`') {
                    state = ScanState.NORMAL
                } else if (c == '$' && i < n && script[i] == '{') {
                    out.append('{'); i++
                    templateExprStack.addLast(1)
                    state = ScanState.NORMAL
                }
            }
        }
    }
    return out.toString()
}

/**
 * v1.0.72 JS-8 + JS-1：跨文件 import/require 的预解析（drpy 与函数式共用）。
 *
 * 做法：在原有 preprocessDrpyScript 之前先跑一遍“代码感知”的拼接——
 * 只认代码位置的 import/require/export/module.exports（字符串/注释/
 * 模板字面量/正则里的同名字样不动，状态机与 preprocessDrpyScript 同款），
 * 把外部文件内容拼进来；拼完再走原有预处理（async/await 剥离、export
 * default → var rule 等），原有扫描器一个字不用改，drpy 旧行为不受影响。
 * - 相对路径（./ 或 ../）按脚本地址解析（resolver 由 JsSpider 按 api 给）；
 *   内置模块名（FongMi 的 'catvod'/'catvod:host'/以 'assets://js/lib/' 开头的路径、
 *   以及函数式库内部的 './net.js'/'./dialog.js'）直接丢弃该 import 语句，
 *   名字由函数式 BOOTSTRAP 以全局变量提供。
 * - importResolver 为 null 时，import/require 照旧抛错（与 v1.0.23 行为一致）。
 * - 解析不到（resolver 返回 null）时抛明确错误，不静默跳过。
 * - 嵌套 import 最多 5 层；同一 spec 只拼一次（seen），循环 import 不死循环。
 * - 拼进来的文件内容里：`export default X` 按 default 导入名绑定
 *   （`import D from` → `var D = X`；无绑定名时记 `__jsImportedDefault`）；
 *   `module.exports`/`exports` 改写成 `__jsModuleExports`（并在拼入处先
 *   声明它），避免原有扫描器把它改写成 `var rule =` 盖掉主规则；
 *   `import {a, b as c} from` 在拼入后补 `var a = ...` 绑定行（优先取
 *   __jsModuleExports 里的值，文件里直接定义的同名全局变量仍有效）。
 * - 附带一个以前就该有的小修正：`export var/let/const/function/class`
 *   里的 `export ` 前缀直接去掉（QuickJS 不是模块环境，留着是语法错；
 *   以前只有 `export ... rule` 被改写，其他名字原样残留、整站加载失败）。
 */
enum class JsSpiderForm { DRPY, FUNCTIONAL, UNKNOWN }

/** 内置模块名（函数式蜘蛛 import 它们时丢弃语句，名字由 BOOTSTRAP 提供）。 */
val BUILTIN_JS_MODULES: Set<String> = setOf(
    "catvod",
    "catvod:host",
    "assets://js/lib/net.js",
    "assets://js/lib/dialog.js",
    "assets://js/lib/spider.js",
    "./net.js",
    "./dialog.js",
)

/**
 * 脚本形态启发式判定（只决定先走哪条预处理；判错时有回退：
 * JsEngine.init 里 DRPY 路读不到 rule 会再试函数式路）。
 * DRPY 优先（var rule / export default {对象} / module.exports = {对象}）；
 * 其次 FUNCTIONAL（export default class / class X extends Spider /
 * 顶层 function homeContent/categoryContent/detailContent）。
 * v1.0.72：先去掉字符串/模板字面量与注释再匹配——字符串里出现
 * "function homeContent" 这种字样不算（否则误判进函数式路）。
 */
fun detectJsSpiderForm(script: String): JsSpiderForm {
    val t = ppStripJsNonCode(script)
    // v1.0.72 审查 JS-1：对象字面量蜘蛛（export default { homeContent(){...} }、
    // var rule = { homeContent:... }、module.exports = { homeContent:... }）
    // 以前先被上面这条 drpy 正则截走，drpy 的 homeContent() 只回空分类、
    // 静默失败，initFunctional 的对象分支永远走不到。drpy 的函数字段只
    // 是中文钩子（预处理/推荐/二级/搜索/lazy），从不用 Spider 方法名，
    // 所以对象字面量里出现 Spider 方法属性、且无 drpy 强标记时就是函数式。
    // （url 不算强标记：函数式蜘蛛也常有 url 字段；强标记只认 host /
    // class_name / class_parse / 中文规则字段。）
    val objectLiteral = Regex("""\b(var|const|let)\s+rule\s*=\s*\{|export\s+default\s*\{|module\s*\.\s*exports\s*=\s*\{""").containsMatchIn(t)
    if (objectLiteral) {
        val hasSpiderMethods = Regex("""\b(homeContent|categoryContent|detailContent|searchContent|playerContent|homeVideoContent)\s*[:\(]""").containsMatchIn(t)
        val hasDrpyMarkers = Regex("""\b(host|class_name|class_parse|lazy)\b|一级|二级|搜索|推荐|预处理""").containsMatchIn(t)
        if (hasSpiderMethods && !hasDrpyMarkers) return JsSpiderForm.FUNCTIONAL
    }
    val drpy = Regex("""\bvar\s+rule\s*=|\bconst\s+rule\s*=|\blet\s+rule\s*=|export\s+default\s*\{|module\s*\.\s*exports\s*=\s*\{""").containsMatchIn(t)
    if (drpy) return JsSpiderForm.DRPY
    val fn = Regex("""export\s+default\s+class\b|class\s+[A-Za-z_$][\w$]*\s+extends\s+Spider\b|async\s+function\s+homeContent\b|function\s+homeContent\b|homeContent\s*=\s*(async\s*)?function\b|async\s+function\s+categoryContent\b|function\s+categoryContent\b|async\s+function\s+detailContent\b|function\s+detailContent\b""").containsMatchIn(t)
    if (fn) return JsSpiderForm.FUNCTIONAL
    return JsSpiderForm.UNKNOWN
}

/**
 * v1.0.72：形态判定用的“去字符串/注释”版脚本——只留代码位置的字符，
 * 字符串/模板字面量/注释里的字符换成空格（换行保留，行号不错位）。
 * 模板字面量整个去掉（${} 里的代码一并去掉——形态标记几乎不可能只藏
 * 在模板表达式里，判错时 init 里的回退仍兜底）。正则字面量不处理
 * （与除法分不开；里面藏形态标记的概率可忽略）。
 */
internal fun ppStripJsNonCode(script: String): String {
    val out = StringBuilder(script.length)
    var i = 0
    val n = script.length
    var state = ScanState.NORMAL
    while (i < n) {
        val c = script[i]
        when (state) {
            ScanState.NORMAL -> when {
                c == '/' && i + 1 < n && script[i + 1] == '/' -> {
                    state = ScanState.LINE_COMMENT; out.append("  "); i += 2
                }
                c == '/' && i + 1 < n && script[i + 1] == '*' -> {
                    state = ScanState.BLOCK_COMMENT; out.append("  "); i += 2
                }
                c == '\'' -> { state = ScanState.SQ; out.append(' '); i++ }
                c == '"' -> { state = ScanState.DQ; out.append(' '); i++ }
                c == '`' -> { state = ScanState.TEMPLATE; out.append(' '); i++ }
                else -> { out.append(c); i++ }
            }
            ScanState.SQ -> when {
                c == '\\' && i + 1 < n -> { out.append("  "); i += 2 }
                c == '\'' -> { state = ScanState.NORMAL; out.append(' '); i++ }
                else -> { out.append(if (c == '\n') '\n' else ' '); i++ }
            }
            ScanState.DQ -> when {
                c == '\\' && i + 1 < n -> { out.append("  "); i += 2 }
                c == '"' -> { state = ScanState.NORMAL; out.append(' '); i++ }
                else -> { out.append(if (c == '\n') '\n' else ' '); i++ }
            }
            ScanState.TEMPLATE -> when {
                c == '\\' && i + 1 < n -> { out.append("  "); i += 2 }
                c == '`' -> { state = ScanState.NORMAL; out.append(' '); i++ }
                else -> { out.append(if (c == '\n') '\n' else ' '); i++ }
            }
            ScanState.LINE_COMMENT -> if (c == '\n') {
                state = ScanState.NORMAL; out.append('\n'); i++
            } else {
                out.append(' '); i++
            }
            ScanState.BLOCK_COMMENT -> if (c == '*' && i + 1 < n && script[i + 1] == '/') {
                state = ScanState.NORMAL; out.append("  "); i += 2
            } else {
                out.append(if (c == '\n') '\n' else ' '); i++
            }
            else -> { out.append(c); i++ }
        }
    }
    return out.toString()
}

/** import 语句解析结果（end：语句结束位置的下一位；spec：模块路径）。 */
private data class ParsedImport(
    val end: Int,
    val spec: String,
    val defaultName: String?,
    /** (导出名, 本地名) 对。 */
    val named: List<Pair<String, String>>,
)

/** require('...') 调用解析结果（end：右括号的下一位）。 */
private data class ParsedRequire(val end: Int, val spec: String)

private fun ppIsIdentChar(c: Char) = c.isLetterOrDigit() || c == '_' || c == '$'
private fun ppIsIdentStart(c: Char) = c.isLetter() || c == '_' || c == '$'

/** 从 pos 起跳过空白（含换行）。 */
private fun ppSkipWs(s: String, from: Int): Int {
    var k = from
    while (k < s.length && s[k].isWhitespace()) k++
    return k
}

/** 读一个标识符（pos 须在标识符开头；读不到返回 ""）。 */
private fun ppReadIdent(s: String, from: Int): Pair<String, Int> {
    var j = from
    if (j >= s.length || !ppIsIdentStart(s[j])) return "" to from
    while (j < s.length && ppIsIdentChar(s[j])) j++
    return s.substring(from, j) to j
}

/** 读一个字符串字面量（pos 须在引号上；返回 (内容, 引号后一位)，读不到返回 null）。 */
private fun ppReadString(s: String, from: Int): Pair<String, Int>? {
    if (from >= s.length || (s[from] != '\'' && s[from] != '"')) return null
    val q = s[from]
    var j = from + 1
    val sb = StringBuilder()
    while (j < s.length) {
        val c = s[j]
        if (c == '\\' && j + 1 < s.length) {
            sb.append(s[j + 1])
            j += 2
        } else if (c == q) {
            return sb.toString() to (j + 1)
        } else if (c == '\n') {
            return null
        } else {
            sb.append(c)
            j++
        }
    }
    return null
}

/**
 * 解析 import 语句（start 在 "import" 之后）。import.meta 返回 null（调用方原样保留）。
 * 认：import 'x' / import D from 'x' / import {a, b as c} from 'x' /
 * import * as ns from 'x' / import D, {...} from 'x'。
 */
private fun ppParseImport(s: String, start: Int): ParsedImport? {
    val n = s.length
    var k = ppSkipWs(s, start)
    if (k < n && s[k] == '.') return null // import.meta
    // side-effect：import 'x'
    ppReadString(s, k)?.let { (spec, after) ->
        var end = after
        end = ppSkipWs(s, end)
        if (end < n && s[end] == ';') end++
        return ParsedImport(end, spec, null, emptyList())
    }
    var defaultName: String? = null
    val named = ArrayList<Pair<String, String>>()
    if (k < n && s[k] == '*') {
        k = ppSkipWs(s, k + 1)
        val (asWord, k2) = ppReadIdent(s, k)
        if (asWord != "as") throw IllegalArgumentException("import 写法不对（import * 后面要跟 as）：${s.substring(start, minOf(start + 40, n))}")
        k = ppSkipWs(s, k2)
        val (ns, k3) = ppReadIdent(s, k)
        if (ns.isEmpty()) throw IllegalArgumentException("import 写法不对（import * as 后面要跟名字）")
        defaultName = ns
        k = k3
    } else {
        val (name, k2) = ppReadIdent(s, k)
        if (name.isNotEmpty()) {
            defaultName = name
            k = ppSkipWs(s, k2)
            if (k < n && s[k] == ',') k = ppSkipWs(s, k + 1)
        }
        if (k < n && s[k] == '{') {
            var m = k + 1
            while (true) {
                m = ppSkipWs(s, m)
                if (m < n && s[m] == '}') {
                    m++
                    break
                }
                val (exp, m2) = ppReadIdent(s, m)
                if (exp.isEmpty()) throw IllegalArgumentException("import 写法不对（{...} 里要写名字）")
                var local = exp
                var m3 = ppSkipWs(s, m2)
                val (asWord, m4) = ppReadIdent(s, m3)
                if (asWord == "as") {
                    m3 = ppSkipWs(s, m4)
                    val (ln, m5) = ppReadIdent(s, m3)
                    if (ln.isEmpty()) throw IllegalArgumentException("import 写法不对（as 后面要跟名字）")
                    local = ln
                    m3 = m5
                }
                named.add(exp to local)
                m = ppSkipWs(s, m3)
                if (m < n && s[m] == ',') {
                    m++
                    continue
                }
                if (m < n && s[m] == '}') {
                    m++
                    break
                }
                throw IllegalArgumentException("import 写法不对（{...} 里名字之间要用逗号隔开）")
            }
            k = m
        }
    }
    k = ppSkipWs(s, k)
    val (fromWord, k2) = ppReadIdent(s, k)
    if (fromWord != "from") throw IllegalArgumentException("import 写法不对（要写 from '模块路径'）")
    k = ppSkipWs(s, k2)
    val str = ppReadString(s, k) ?: throw IllegalArgumentException("import 写法不对（from 后面要跟字符串模块路径）")
    var end = ppSkipWs(s, str.second)
    if (end < n && s[end] == ';') end++
    return ParsedImport(end, str.first, defaultName, named)
}

/** 解析 require('...') 调用（openParen 在 '(' 上；参数不是字符串时返回 null）。 */
private fun ppParseRequire(s: String, openParen: Int): ParsedRequire? {
    val n = s.length
    var k = ppSkipWs(s, openParen + 1)
    val str = ppReadString(s, k) ?: return null
    k = ppSkipWs(s, str.second)
    if (k >= n || s[k] != ')') return null
    return ParsedRequire(k + 1, str.first)
}

/**
 * 跨文件 import/require 预解析（见文件头注释）。
 *
 * @param defaultBinding 拼入内容时默认导出的绑定名（null 表示无绑定名）。
 * @param isMain 是否主脚本：主脚本的 `export default` 与 `module.exports`
 *   留给后面的 preprocessDrpyScript（→ var rule）；拼入内容里的则按
 *   defaultBinding / __jsModuleExports 改写。
 */
fun resolveJsImports(
    script: String,
    importResolver: ((String) -> String?)?,
    builtIns: Set<String> = BUILTIN_JS_MODULES,
    depth: Int = 0,
    seen: MutableSet<String> = mutableSetOf(),
    defaultBinding: String? = null,
    isMain: Boolean = true,
): String {
    if (depth > 5) throw IllegalArgumentException("import 嵌套太深（超过 5 层），拒绝加载")
    val out = StringBuilder(script.length)
    val n = script.length
    var i = 0
    val templateExprStack = ArrayDeque<Int>()
    var state = ScanState.NORMAL
    var inRegexClass = false

    fun prevNonWs(from: Int): Char? {
        var k = from - 1
        while (k >= 0 && script[k].isWhitespace()) k--
        return script.getOrNull(k)
    }

    // 与 preprocessDrpyScript 同款启发式：当前位置的 / 是不是正则开头。
    fun isRegexStart(from: Int): Boolean {
        val prev = prevNonWs(from) ?: return true
        if (prev in "=(:,[!&|?{};,+-*%^~<>") return true
        var k = from - 1
        while (k >= 0 && script[k].isWhitespace()) k--
        var start = k
        while (start >= 0 && ppIsIdentChar(script[start])) start--
        val word = script.substring(start + 1, k + 1)
        return word in setOf("return", "case", "typeof", "in", "of", "new", "delete", "void", "throw", "else", "do")
    }

    fun noResolverError(kind: String, spec: String): IllegalArgumentException =
        if (importResolver == null) {
            IllegalArgumentException("drpy 脚本用了 $kind 跨文件引用，本 App 只支持单文件规则")
        } else {
            IllegalArgumentException("drpy 脚本 $kind 了外部文件 '$spec'，但按脚本地址解析不到该文件")
        }

    fun inlineFile(spec: String, binding: String?, kind: String): String {
        if (seen.contains(spec)) return ""
        val content = importResolver?.invoke(spec) ?: throw noResolverError(kind, spec)
        seen.add(spec)
        return resolveJsImports(content, importResolver, builtIns, depth + 1, seen, defaultBinding = binding, isMain = false)
    }

    while (i < n) {
        val c = script[i]
        when (state) {
            ScanState.NORMAL -> {
                when {
                    c == '/' && i + 1 < n && script[i + 1] != '/' && script[i + 1] != '*' &&
                        script[i + 1] != '=' && isRegexStart(i) -> {
                        state = ScanState.REGEX; inRegexClass = false; out.append(c); i++
                    }
                    c == '/' && i + 1 < n && script[i + 1] == '/' -> {
                        state = ScanState.LINE_COMMENT; out.append("//"); i += 2
                    }
                    c == '/' && i + 1 < n && script[i + 1] == '*' -> {
                        state = ScanState.BLOCK_COMMENT; out.append("/*"); i += 2
                    }
                    c == '\'' -> { state = ScanState.SQ; out.append(c); i++ }
                    c == '"' -> { state = ScanState.DQ; out.append(c); i++ }
                    c == '`' -> { state = ScanState.TEMPLATE; out.append(c); i++ }
                    c == '}' && templateExprStack.isNotEmpty() -> {
                        val d = templateExprStack.removeLast() - 1
                        if (d > 0) templateExprStack.addLast(d) else state = ScanState.TEMPLATE
                        out.append(c); i++
                    }
                    c == '{' && templateExprStack.isNotEmpty() -> {
                        templateExprStack[templateExprStack.size - 1] = templateExprStack.last() + 1
                        out.append(c); i++
                    }
                    ppIsIdentStart(c) -> {
                        var j = i
                        while (j < n && ppIsIdentChar(script[j])) j++
                        val word = script.substring(i, j)
                        when (word) {
                            "import" -> {
                                val k = ppSkipWs(script, j)
                                if (k < n && script[k] == '.') {
                                    out.append(word); i = j // import.meta，放过
                                } else {
                                    val parsed = ppParseImport(script, j)
                                        ?: throw IllegalArgumentException("import 写法不对（解析失败）")
                                    val spec = parsed.spec
                                    when {
                                        spec in builtIns -> { i = parsed.end } // 内置模块：丢弃语句
                                        spec.startsWith("./") || spec.startsWith("../") -> {
                                            out.append("var __jsModuleExports = {}; var exports = __jsModuleExports;\n")
                                            out.append(inlineFile(spec, parsed.defaultName, "import"))
                                            out.append("\n")
                                            for ((exported, local) in parsed.named) {
                                                out.append("var $local = (typeof __jsModuleExports.$exported !== 'undefined') ? __jsModuleExports.$exported : $local;\n")
                                            }
                                            i = parsed.end
                                        }
                                        else -> throw noResolverError("import", spec)
                                    }
                                }
                            }
                            "require" -> {
                                val k = ppSkipWs(script, j)
                                if (k < n && script[k] == '(' && prevNonWs(i) != '.') {
                                    val parsed = ppParseRequire(script, k)
                                        ?: throw IllegalArgumentException("require() 参数不是字符串字面量，无法解析外部文件")
                                    val spec = parsed.spec
                                    if (!spec.startsWith("./") && !spec.startsWith("../")) {
                                        throw noResolverError("require", spec)
                                    }
                                    if (seen.contains(spec)) {
                                        out.append("({})"); i = parsed.end
                                    } else {
                                        val inner = inlineFile(spec, null, "require")
                                        out.append("(function(){ var __jsModuleExports = {}; var exports = __jsModuleExports;\n")
                                        out.append(inner)
                                        out.append("\nreturn __jsModuleExports; })()")
                                        i = parsed.end
                                    }
                                } else {
                                    out.append(word); i = j
                                }
                            }
                            "export" -> {
                                val k = ppSkipWs(script, j)
                                when {
                                    script.startsWith("default", k) &&
                                        !ppIsIdentChar(script.getOrNull(k + 7) ?: ' ') -> {
                                        if (isMain) {
                                            out.append(word); i = j // 留给 preprocessDrpyScript（→ var rule）
                                        } else {
                                            out.append("var ${defaultBinding ?: "__jsImportedDefault"} =")
                                            i = k + 7
                                        }
                                    }
                                    script.startsWith("const", k) || script.startsWith("let", k) ||
                                        script.startsWith("var", k) || script.startsWith("function", k) ||
                                        script.startsWith("class", k) || script.startsWith("async", k) -> {
                                        i = j // 丢掉 `export `，声明本身留给下一轮扫描
                                    }
                                    k < n && script[k] == '{' -> {
                                        // export {a, b} [from 'x']：名字已是全局，直接丢弃；
                                        // 带 from 时按 side-effect import 处理。
                                        // 列表可能跨行：只按大括号配对找右括号，不按 ;/换行截断。
                                        var m = k
                                        var depthBrace = 0
                                        while (m < n) {
                                            if (script[m] == '{') depthBrace++
                                            if (script[m] == '}') {
                                                depthBrace--
                                                if (depthBrace == 0) {
                                                    m++
                                                    break
                                                }
                                            }
                                            m++
                                        }
                                        val after = ppSkipWs(script, m)
                                        val (fromWord, f2) = ppReadIdent(script, after)
                                        if (fromWord == "from") {
                                            val spec = ppReadString(script, ppSkipWs(script, f2))?.first
                                                ?: throw IllegalArgumentException("export ... from 后面要跟字符串模块路径")
                                            if (spec !in builtIns) {
                                                if (!spec.startsWith("./") && !spec.startsWith("../")) {
                                                    throw noResolverError("export", spec)
                                                }
                                                out.append("var __jsModuleExports = {}; var exports = __jsModuleExports;\n")
                                                out.append(inlineFile(spec, null, "export"))
                                                out.append("\n")
                                            }
                                            var end = ppSkipWs(script, ppReadString(script, ppSkipWs(script, f2))!!.second)
                                            if (end < n && script[end] == ';') end++
                                            i = end
                                        } else {
                                            i = if (m < n && script[m] == ';') m + 1 else m
                                        }
                                    }
                                    script.startsWith("*", k) -> {
                                        // export * from 'x'：按 side-effect import 处理。
                                        val afterStar = ppSkipWs(script, k + 1)
                                        val (fromWord, f2) = ppReadIdent(script, afterStar)
                                        if (fromWord != "from") throw IllegalArgumentException("export * 写法不对（要写 export * from '模块路径'）")
                                        val str = ppReadString(script, ppSkipWs(script, f2))
                                            ?: throw IllegalArgumentException("export * from 后面要跟字符串模块路径")
                                        val spec = str.first
                                        if (spec !in builtIns) {
                                            if (!spec.startsWith("./") && !spec.startsWith("../")) {
                                                throw noResolverError("export", spec)
                                            }
                                            out.append("var __jsModuleExports = {}; var exports = __jsModuleExports;\n")
                                            out.append(inlineFile(spec, null, "export"))
                                            out.append("\n")
                                        }
                                        var end = ppSkipWs(script, str.second)
                                        if (end < n && script[end] == ';') end++
                                        i = end
                                    }
                                    else -> { out.append(word); i = j }
                                }
                            }
                            "module" -> {
                                if (!isMain) {
                                    val k = ppSkipWs(script, j)
                                    if (script.startsWith(".exports", k)) {
                                        val k2 = ppSkipWs(script, k + ".exports".length)
                                        if (defaultBinding != null && k2 < n && script[k2] == '=') {
                                            out.append("var $defaultBinding "); i = k2 // 保留 = 号
                                        } else {
                                            out.append("__jsModuleExports"); i = k + ".exports".length
                                        }
                                    } else {
                                        out.append(word); i = j
                                    }
                                } else {
                                    out.append(word); i = j
                                }
                            }
                            "exports" -> {
                                if (!isMain && prevNonWs(i) != '.') {
                                    out.append("__jsModuleExports"); i = j
                                } else {
                                    out.append(word); i = j
                                }
                            }
                            else -> { out.append(word); i = j }
                        }
                    }
                    else -> { out.append(c); i++ }
                }
            }
            ScanState.LINE_COMMENT -> {
                out.append(c); i++
                if (c == '\n') state = ScanState.NORMAL
            }
            ScanState.REGEX -> {
                out.append(c); i++
                when {
                    c == '\\' && i < n -> { out.append(script[i]); i++ }
                    c == '[' && !inRegexClass -> inRegexClass = true
                    c == ']' && inRegexClass -> inRegexClass = false
                    c == '/' && !inRegexClass -> state = ScanState.NORMAL
                    c == '\n' -> state = ScanState.NORMAL
                }
            }
            ScanState.BLOCK_COMMENT -> {
                out.append(c); i++
                if (c == '*' && i < n && script[i] == '/') { out.append('/'); i++; state = ScanState.NORMAL }
            }
            ScanState.SQ -> {
                out.append(c); i++
                if (c == '\\' && i < n) { out.append(script[i]); i++ } else if (c == '\'') state = ScanState.NORMAL
            }
            ScanState.DQ -> {
                out.append(c); i++
                if (c == '\\' && i < n) { out.append(script[i]); i++ } else if (c == '"') state = ScanState.NORMAL
            }
            ScanState.TEMPLATE -> {
                out.append(c); i++
                if (c == '\\' && i < n) {
                    out.append(script[i]); i++
                } else if (c == '`') {
                    state = ScanState.NORMAL
                } else if (c == '$' && i < n && script[i] == '{') {
                    out.append('{'); i++
                    templateExprStack.addLast(1)
                    state = ScanState.NORMAL
                }
            }
        }
    }
    return out.toString()
}

/**
 * v1.0.72 JS-8：drpy3 跨文件 import/require 的主入口——先拼外部文件，
 * 再走原有 preprocessDrpyScript（async/await 剥离、export default → var rule）。
 * importResolver 为 null 时 import/require 照旧抛错（旧行为）。
 */
fun preprocessDrpyScriptWithImports(script: String, importResolver: ((String) -> String?)?): String {
    return preprocessDrpyScript(resolveJsImports(script, importResolver))
}

/**
 * v1.0.72 JS-1：函数式脚本预处理——先拼外部文件（内置模块丢弃），再走
 * 原有 preprocessDrpyScript（async/await 剥离、export default class →
 * var rule = class ...），最后补顶层 `class X extends Spider` 的捕获行。
 */
fun preprocessFunctionalScript(script: String, importResolver: ((String) -> String?)?): String {
    val resolved = resolveJsImports(script, importResolver, BUILTIN_JS_MODULES)
    val rewritten = rewriteUnsupportedPromiseCalls(resolved)
    val processed = preprocessDrpyScript(rewritten)
    return appendFunctionalSpiderClassCapture(processed)
}

/**
 * v1.0.72 JS-1：真异步形态在调用时报明确错——`Promise.all/race/allSettled/any`
 * 与 `new Promise` 在同步改写加载器里没有对应的同步语义（QuickJS 也不泵
 * 微任务，调了只会静默挂起、拿不到值）。预处理把代码位置的这类调用改写
 * 成抛错的宿主桩调用（`__jsPromiseUnsupported`，见 FUNCTIONAL_BOOTSTRAP），
 * 字符串/注释/模板字面量里的同名字样不动（ppStripJsNonCode 位置对齐）。
 * 只改函数式路；drpy 路的规则函数返回 Promise 时已有 r.then 检查报根因
 * （Drpy3Test.listFunction_returnsPromise_reportsCause），不动。
 */
fun rewriteUnsupportedPromiseCalls(script: String): String {
    val stripped = ppStripJsNonCode(script)
    val re = Regex("""(?<![\w$.])(?:new\s+Promise\s*\(|Promise\s*\.\s*(?:all|race|allSettled|any)\s*\()""")
    val matches = re.findAll(stripped).toList()
    if (matches.isEmpty()) return script
    val out = StringBuilder(script.length)
    var pos = 0
    for (m in matches) {
        out.append(script, pos, m.range.first)
        out.append("__jsPromiseUnsupported(")
        pos = m.range.last + 1
    }
    out.append(script, pos, script.length)
    return out.toString()
}

/** 顶层 `class X extends Spider` → 补 `var __FunctionalSpiderClass = X;`。 */
fun appendFunctionalSpiderClassCapture(processed: String): String {
    if (processed.contains("__FunctionalSpiderClass")) return processed
    val m = Regex("""class\s+([A-Za-z_$][\w$]*)\s+extends\s+Spider\b""").find(processed) ?: return processed
    return "$processed\nvar __FunctionalSpiderClass = ${m.groupValues[1]};"
}

private enum class ScanState { NORMAL, LINE_COMMENT, BLOCK_COMMENT, SQ, DQ, TEMPLATE, REGEX }

// ===================== 地址模板 =====================

/** 网络请求描述（地址模板展开后）。 */
data class UrlRequest(val url: String, val method: String = "GET", val body: String = "")

/** PC_UA / MOBILE_UA 占位符（drpy 规则里的惯例写法）→ 真实 UA。 */
fun resolveUa(value: String): String = when (value.trim()) {
    "PC_UA" -> "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/130.0.0.0 Safari/537.36"
    "MOBILE_UA" -> MacCms.UA
    else -> value
}

/** 规则 headers 里的 UA 占位符全部展开。 */
fun resolveRuleHeaders(headers: Map<String, String>): Map<String, String> =
    headers.mapValues { (_, v) -> resolveUa(v) }

/**
 * 小算术求值器（只给地址模板里的 (fypage - 1) 这类表达式用）：
 * 整数 + - * / 与括号；fypage 先代入数字。非法返回 null。
 */
fun evalArithmetic(expr: String, fypage: Int): Long? {
    val text = expr.replace("fypage", fypage.toString()).filter { !it.isWhitespace() }
    if (text.isEmpty() || !text.all { it.isDigit() || it in "+-*/()" }) return null
    // 局部 fun 不能前向互相引用（parseExpr 调 parseTerm、parseFactor 又调
    // 回 parseExpr），所以包进一个局部类里，成员函数可以互相递归。
    class Parser(val src: String) {
        var pos = 0
        fun peek(): Char? = src.getOrNull(pos)
        fun parseExpr(): Long? {
            var v = parseTerm() ?: return null
            while (peek() == '+' || peek() == '-') {
                val op = src[pos++]
                val rhs = parseTerm() ?: return null
                // v1.0.43 P2-22：Long 加减溢出静默回绕——用 addExact/
                // subtractExact，溢出抛 ArithmeticException，外层转 null。
                v = try {
                    if (op == '+') Math.addExact(v, rhs) else Math.subtractExact(v, rhs)
                } catch (_: ArithmeticException) {
                    return null
                }
            }
            return v
        }

        fun parseTerm(): Long? {
            var v = parseFactor() ?: return null
            while (peek() == '*' || peek() == '/') {
                val op = src[pos++]
                val rhs = parseFactor() ?: return null
                if (op == '/' && rhs == 0L) return null
                // v1.0.43 P2-22：乘法溢出用 multiplyExact；除法
                // Long.MIN_VALUE / -1 在 JVM 上静默回绕，显式判掉。
                v = try {
                    if (op == '*') Math.multiplyExact(v, rhs) else {
                        if (v == Long.MIN_VALUE && rhs == -1L) return null
                        v / rhs
                    }
                } catch (_: ArithmeticException) {
                    return null
                }
            }
            return v
        }

        fun parseFactor(): Long? {
            return when (peek()) {
                '(' -> {
                    pos++
                    val v = parseExpr() ?: return null
                    if (peek() != ')') return null
                    pos++
                    v
                }
                '-', '+' -> {
                    val sign = if (src[pos++] == '-') -1L else 1L
                    val v = parseFactor() ?: return null
                    // v1.0.43 P2-22：-Long.MIN_VALUE 也会溢出，用 multiplyExact。
                    try {
                        Math.multiplyExact(sign, v)
                    } catch (_: ArithmeticException) {
                        null
                    }
                }
                else -> {
                    val start = pos
                    while (peek()?.isDigit() == true) pos++
                    if (start == pos) return null
                    src.substring(start, pos).toLongOrNull()
                }
            }
        }
    }
    val p = Parser(text)
    val v = p.parseExpr() ?: return null
    return if (p.pos == text.length) v else null
}

/**
 * 地址模板展开（url / searchUrl / detailUrl 通用）：
 * - fyclass → 分类 id；fypage → 页码；** → URL 编码后的关键词；
 *   fyid → 详情 id（detailUrl 用）。
 * - v1.0.23 drpy3：extend 值替换 URL 模板里的 fy<key> 占位符
 *   （drpy 惯例；先替换 fyclass/fypage/fyid，再替换 extend 键，
 *   extend 键与标准占位符重名时标准占位符优先）。
 * - (表达式)：括号里含 fypage 的先算术求值，如 (fypage - 1)。
 * - [..]：第 1 页取括号内地址，翻页取括号前地址。
 * - 相对地址按 host 补全；searchUrl 的 ;post / ;postjson 后缀切 POST
 *  （'#' 前是地址、'#' 后是 body）。
 */
fun expandUrlTemplate(
    template: String,
    host: String,
    tid: String = "",
    pg: Int = 1,
    keyword: String = "",
    vodId: String = "",
    extend: Map<String, String> = emptyMap(),
): UrlRequest {
    var t = template.trim()
    var method = "GET"
    var body = ""
    // ;post / ;postjson 后缀（先切，body 里也可能有 ** 要替换）
    val postJson = t.endsWith(";postjson")
    if (postJson || t.endsWith(";post")) {
        method = "POST"
        t = t.removeSuffix(if (postJson) ";postjson" else ";post")
        val hash = t.indexOf('#')
        if (hash >= 0) {
            body = t.substring(hash + 1)
            t = t.substring(0, hash)
        }
    }
    // [..] 首页/翻页：[X] 这一段只在第 1 页用（换成 X 再替换占位符），
    // 翻页删掉 [X] 这一段、其余部分保留（如 /vod/list[fypage].html
    // 翻页 → /vod/list.html）。
    // v1.0.43 P2-22：以前 bracket.find 只处理第一个 […]，模板里有
    // 多个 […] 时后面的原样残留——用 replace 全量处理。
    val bracket = Regex("\\[[^\\]]*\\]")
    t = bracket.replace(t) { mr ->
        if (pg <= 1) mr.value.removeSurrounding("[", "]") else ""
    }
    // (表达式)
    val paren = Regex("\\([^()]*fypage[^()]*\\)")
    t = paren.replace(t) { mr ->
        val inner = mr.value.removeSurrounding("(", ")")
        evalArithmetic(inner, pg)?.toString() ?: mr.value
    }
    t = t.replace("fyclass", tid)
        .replace("fypage", pg.toString())
        .replace("fyid", vodId)
        .replace("**", URLEncoder.encode(keyword, "UTF-8"))
    // v1.0.23 drpy3：extend 值替换 fy<key> 占位符（如 fyarea）；标准占位符
    // 已先替换，extend 键与之重名时标准占位符优先。
    // v1.0.43 P2-22：以前 t.replace("fy$k", v) 会误伤更长词里的子串
    // （如 fyarea 出现在 fyareaxxx 里），且值不做 URL 编码（与 ** 的
    // URLEncoder.encode 不一致）——改用带边界的正则（fykey 后面不能跟
    // 字母数字下划线）并对值做 URL 编码。
    extend.forEach { (k, v) ->
        if (k.isNotEmpty()) {
            val pattern = Regex("fy" + Regex.escape(k) + "(?![A-Za-z0-9_])")
            t = pattern.replace(t, URLEncoder.encode(v, "UTF-8"))
        }
    }
    // POST body 同样替换占位符（以前只换 URL，搜索 POST 的 body 里
    // **/fypage/fy<key> 原样发出去）。;post 是表单体，关键词与 extend
    // 值 URL 编码；;postjson 是 JSON 体，只做 JSON 字符串转义不编码。
    if (body.isNotEmpty()) {
        fun bodyValue(v: String): String = if (postJson) {
            v.replace("\\", "\\\\").replace("\"", "\\\"")
                .replace("\n", "\\n").replace("\r", "\\r").replace("\t", "\\t")
        } else {
            URLEncoder.encode(v, "UTF-8")
        }
        body = body.replace("fyclass", tid)
            .replace("fypage", pg.toString())
            .replace("fyid", vodId)
            .replace("**", bodyValue(keyword))
        extend.forEach { (k, v) ->
            if (k.isNotEmpty()) {
                val pattern = Regex("fy" + Regex.escape(k) + "(?![A-Za-z0-9_])")
                body = pattern.replace(body, bodyValue(v))
            }
        }
    }
    val url = when {
        t.startsWith("http://") || t.startsWith("https://") -> t
        t.startsWith("//") -> "https:$t"
        host.isEmpty() -> t
        else -> JsoupHost.joinUrl(host, t)
    }
    return UrlRequest(url, method, body)
}

/** 一级列表地址（rule.url 为空或 '*' 时返回 null，调用方报“没有配置 url”。 */
fun buildListUrl(rule: DrpyRule, tid: String, pg: Int, extend: Map<String, String> = emptyMap()): UrlRequest? {
    val u = rule.url.trim()
    if (u.isEmpty() || u == "*") return null
    return expandUrlTemplate(u, rule.host, tid = tid, pg = pg, extend = extend)
}

/** 搜索地址（searchUrl 为空或 '*' 时返回 null，调用方复用一级或报不支持）。 */
fun buildSearchUrl(rule: DrpyRule, keyword: String, pg: Int): UrlRequest? {
    val tpl = rule.searchUrl.trim()
    if (tpl.isEmpty() || tpl == "*") return null
    return expandUrlTemplate(tpl, rule.host, pg = pg, keyword = keyword)
}

/** 详情地址（detailUrl 为空时返回 null，调用方按 vodId 自行拼）。 */
fun buildDetailUrl(rule: DrpyRule, vodId: String): UrlRequest? {
    if (rule.detailUrl.isBlank()) return null
    return expandUrlTemplate(rule.detailUrl, rule.host, vodId = vodId)
}

// ===================== jsoup 宿主函数 =====================

/**
 * drpy 的 pdfh/pd/pdfa 规则语法（选择器链）：
 * - 段之间用 && 连接：前面的段是 CSS 选择器（在上一步的结果里继续选），
 *   最后一段是取值指令：Text（文本）、Html（内部 HTML）、属性名（如 href/src/title），
 *   或仍是一个选择器（取第一个匹配元素的文本）。
 * - || 是备选：按顺序试，第一个取到非空值（pdfa：第一个非空列表）的胜出。
 * - * 表示跳过（空值）。
 * - :eq(n) 是 jsoup 自带伪类，直接支持。
 */
object JsoupHost {

    /** joinUrl：相对地址按 base 补全（base 为空或 rel 已是绝对地址时原样返回）。 */
    fun joinUrl(base: String, rel: String): String {
        val r = rel.trim()
        if (r.isEmpty()) return ""
        if (r.startsWith("http://") || r.startsWith("https://") || r.startsWith("data:") || r.startsWith("javascript:")) return r
        if (r.startsWith("//")) {
            val scheme = base.substringBefore("://").ifEmpty { "https" }
            return "$scheme:$r"
        }
        if (base.isBlank()) return r
        return try {
            URL(URL(base), r).toString()
        } catch (_: Exception) {
            if (r.startsWith("/")) base.trimEnd('/') + r else base.trimEnd('/') + "/" + r
        }
    }

    private fun parseDoc(html: String) = Jsoup.parseBodyFragment(html)

    /** && 链：每段在上一步结果里选；返回最后一步的元素列表（空规则返回空）。 */
    private fun selectChain(doc: Element, rule: String): List<Element> {
        val segments = rule.split("&&").map { it.trim() }.filter { it.isNotEmpty() && it != "*" }
        if (segments.isEmpty()) return emptyList()
        var current: List<Element> = listOf(doc)
        for (seg in segments) {
            val next = ArrayList<Element>()
            for (el in current) next.addAll(el.select(seg))
            if (next.isEmpty()) return emptyList()
            current = next
        }
        return current
    }

    /** pdfh：取第一个匹配元素的文本/属性/HTML（|| 备选，取不到返回 ""）。 */
    fun pdfh(html: String, rule: String): String {
        for (alt in rule.split("||")) {
            val v = pdfhSingle(html, alt.trim())
            if (v.isNotEmpty()) return v
        }
        return ""
    }

    private fun pdfhSingle(html: String, rule: String): String {
        if (rule.isBlank() || rule == "*") return ""
        val doc = parseDoc(html)
        val segments = rule.split("&&").map { it.trim() }.filter { it.isNotEmpty() }
        if (segments.isEmpty()) return ""
        val last = segments.last()
        // 最后一段是 Text/Html 取值指令：单段时取整个片段的文本/HTML
        //（drpy 里 pdfh(条目, "Text") 就是取条目本身的文本），多段时
        // 先按前面几段定位元素再取值。
        if (last == "Text" || last == "Html") {
            if (segments.size == 1) {
                return if (last == "Text") doc.body().text() else doc.body().html()
            }
            val elements = selectChain(doc, segments.dropLast(1).joinToString("&&"))
            val el = elements.firstOrNull() ?: return ""
            return if (last == "Text") el.text() else el.html()
        }
        // 先把整条链当选择器走（"ul&&li"、"h1" 这种）；走不通时把最后一段
        // 当属性名再试一次（"a&&href"、"img&&src"、"a&&title" 这种）。
        // 不能只看最后一段长得像不像属性名——"li" 既是标签也是合法属性名。
        val elements = selectChain(doc, rule)
        val el = elements.firstOrNull()
        if (el != null) return el.text()
        if (segments.size > 1) {
            val parents = selectChain(doc, segments.dropLast(1).joinToString("&&"))
            val parent = parents.firstOrNull() ?: return ""
            return parent.attr(last)
        }
        return ""
    }

    /** pd：pdfh 的结果按 base 补全成绝对地址。 */
    fun pd(html: String, rule: String, base: String = ""): String {
        val v = pdfh(html, rule)
        if (v.isEmpty()) return ""
        return joinUrl(base, v)
    }

    /** pdfa：全部匹配元素的 outerHtml，返回 JSON 数组字符串。 */
    fun pdfa(html: String, rule: String): String {
        for (alt in rule.split("||")) {
            val list = pdfaSingle(html, alt.trim())
            if (list.isNotEmpty()) {
                val arr = JSONArray()
                list.forEach { arr.put(it) }
                return arr.toString()
            }
        }
        return "[]"
    }

    private fun pdfaSingle(html: String, rule: String): List<String> {
        if (rule.isBlank() || rule == "*") return emptyList()
        val doc = parseDoc(html)
        return selectChain(doc, rule).map { it.outerHtml() }
    }

    /** pdfl：匹配元素里的链接，返回 [{"title","url"}] JSON 数组字符串。 */
    fun pdfl(html: String, rule: String, base: String = ""): String {
        if (rule.isBlank() || rule == "*") return "[]"
        val doc = parseDoc(html)
        val arr = JSONArray()
        for (el in selectChain(doc, rule)) {
            val link = if (el.tagName() == "a") el else el.selectFirst("a") ?: el
            val href = link.attr("href")
            if (href.isEmpty()) continue
            arr.put(JSONObject().put("title", link.text()).put("url", joinUrl(base, href)))
        }
        return arr.toString()
    }

    /** pj：JSON 文本里按点路径取单个值，返回原始字符串（对象/数组返回 JSON）。 */
    fun pj(json: String, path: String): String {
        val v = jsonPathEvalRaw(json, path) ?: return ""
        return when (v) {
            is JSONObject, is JSONArray -> v.toString()
            JSONObject.NULL -> ""
            else -> v.toString()
        }
    }

    /** pjfa：JSON 文本里按路径取数组，返回 JSON 数组字符串（单值包成 1 元数组）。 */
    fun pjfa(json: String, path: String): String {
        val v = jsonPathEvalRaw(json, path) ?: return "[]"
        return when (v) {
            is JSONArray -> v.toString()
            is List<*> -> JSONArray(v).toString()
            else -> JSONArray().put(v).toString()
        }
    }

    /** JSONPath 求值（返回原始值；.. 与 [*] 返回 List<Any?>）。 */
    fun jsonPathEvalRaw(json: String, expr: String): Any? {
        val root: Any? = try {
            when (val t = json.trim().firstOrNull()) {
                '{' -> JSONObject(json)
                '[' -> JSONArray(json)
                else -> return null
            }
        } catch (_: Exception) {
            return null
        }
        return evalJsonPath(root, expr.trim())
    }

    /** JSONPath：返回 JSON 字符串（.. 与 [*] 返回数组；无匹配返回 "null"）。 */
    fun jsonpath(json: String, expr: String): String {
        val v = jsonPathEvalRaw(json, expr) ?: return "null"
        return when (v) {
            is JSONObject, is JSONArray -> v.toString()
            is List<*> -> JSONArray(v).toString()
            JSONObject.NULL -> "null"
            is String -> JSONObject.quote(v)
            else -> v.toString()
        }
    }
}

/** JSONPath 求值器（子集）：$ .key ['key'] [n] [*] ..key；不支持过滤器 [?(...)]。 */
fun evalJsonPath(root: Any?, expr: String): Any? {
    if (expr.isEmpty() || !expr.startsWith("$")) return null
    var current: List<Any?> = listOf(root)
    var i = 1
    val text = expr
    fun readKey(): String? {
        return when {
            text.startsWith("['", i) || text.startsWith("[\"", i) -> {
                val q = text[i + 1]
                val end = text.indexOf(q, i + 2)
                if (end < 0 || text.getOrNull(end + 1) != ']') return null
                val k = text.substring(i + 2, end)
                i = end + 2
                k
            }
            text.getOrNull(i) == '.' -> {
                i++
                val start = i
                while (i < text.length && (text[i].isLetterOrDigit() || text[i] == '_' || text[i] == '-' || text[i] == '$')) i++
                if (start == i) null else text.substring(start, i)
            }
            else -> null
        }
    }
    fun readBareKey(): String? {
        return when {
            text.startsWith("['", i) || text.startsWith("[\"", i) -> {
                val q = text[i + 1]
                val end = text.indexOf(q, i + 2)
                if (end < 0 || text.getOrNull(end + 1) != ']') return null
                val k = text.substring(i + 2, end)
                i = end + 2
                k
            }
            else -> {
                val start = i
                while (i < text.length && (text[i].isLetterOrDigit() || text[i] == '_' || text[i] == '-' || text[i] == '$')) i++
                if (start == i) null else text.substring(start, i)
            }
        }
    }
    fun childValues(values: List<Any?>, key: String): List<Any?> {
        val out = ArrayList<Any?>()
        for (v in values) {
            when (v) {
                is JSONObject -> if (v.has(key)) out.add(v.opt(key))
                is Map<*, *> -> (v[key])?.let { out.add(it) }
            }
        }
        return out
    }
    fun indexValues(values: List<Any?>, idx: Int): List<Any?> {
        val out = ArrayList<Any?>()
        for (v in values) {
            when (v) {
                is JSONArray -> if (idx in 0 until v.length()) out.add(v.opt(idx))
                is List<*> -> if (idx in v.indices) out.add(v[idx])
            }
        }
        return out
    }
    fun allValues(values: List<Any?>): List<Any?> {
        val out = ArrayList<Any?>()
        for (v in values) {
            when (v) {
                is JSONArray -> for (k in 0 until v.length()) out.add(v.opt(k))
                is List<*> -> out.addAll(v)
                is JSONObject -> {
                    val keys = v.keys()
                    while (keys.hasNext()) out.add(v.opt(keys.next()))
                }
                is Map<*, *> -> out.addAll(v.values)
            }
        }
        return out
    }
    fun descendants(values: List<Any?>): List<Any?> {
        val out = ArrayList<Any?>()
        fun walk(v: Any?) {
            when (v) {
                is JSONObject -> {
                    val keys = v.keys()
                    while (keys.hasNext()) {
                        val c = v.opt(keys.next())
                        out.add(c)
                        walk(c)
                    }
                }
                is JSONArray -> for (k in 0 until v.length()) {
                    val c = v.opt(k)
                    out.add(c)
                    walk(c)
                }
                is List<*> -> for (c in v) {
                    out.add(c)
                    walk(c)
                }
                is Map<*, *> -> for (c in v.values) {
                    out.add(c)
                    walk(c)
                }
            }
        }
        for (v in values) walk(v)
        return out
    }
    while (i < text.length) {
        when {
            text.startsWith("..", i) -> {
                i += 2
                // "$..key"：两个点后直接跟键名（没有第三个点），不能走
                // 要求前导点的 readKey()，否则 key 读不到返回 null。
                if (text.getOrNull(i) == '.') i++
                val key = readBareKey() ?: return null
                // v1052 part2 P2-16：.. 包含当前节点自身——只查子孙会漏掉
                // 当前层就有的 key（如根对象本身的 vod_name）。
                current = childValues(current + descendants(current), key)
            }
            text[i] == '.' -> {
                val key = readKey() ?: return null
                current = childValues(current, key)
            }
            text.startsWith("[*", i) || text.startsWith("[ *", i) -> {
                val end = text.indexOf(']', i)
                if (end < 0) return null
                i = end + 1
                current = allValues(current)
            }
            text[i] == '[' -> {
                val end = text.indexOf(']', i)
                if (end < 0) return null
                val inner = text.substring(i + 1, end).trim()
                when {
                    inner.startsWith("'") || inner.startsWith("\"") -> {
                        val key = inner.removeSurrounding("'").removeSurrounding("\"")
                        i = end + 1
                        current = childValues(current, key)
                    }
                    inner.toIntOrNull() != null -> {
                        val idx = inner.toInt()
                        i = end + 1
                        current = indexValues(current, idx)
                    }
                    else -> return null
                }
            }
            else -> return null
        }
        if (current.isEmpty()) return null
    }
    return if (current.size == 1) current[0] else current
}

/** 五段式解析结果（listSel/容器选择器 + 标题/图片/备注/链接/简介规则）。 */
data class FiveSegment(
    val containerSel: String,
    val itemSel: String,
    val titleRule: String,
    val imgRule: String,
    val remarkRule: String,
    val linkRule: String,
    val contentRule: String = "",
    val isJson: Boolean = false,
    val jsonPath: String = "",
)

/** "js:..." 片段（求值走 JsEngine，不走 parseListRule）。 */
fun isJsSnippet(rule: String): Boolean = rule.trim().startsWith("js:")

/**
 * 一级/推荐/搜索的规则形态：
 * - "json:路径;标题;图片;备注;id[;简介]"（json: 前缀）
 * - "js:..."（js: 前缀，调用方走 JsEngine 求值）
 * - 五段式 "条目;标题;图片;备注;链接[;简介]"；double=true 时 6 段
 *   "容器;条目;标题;图片;备注;链接"。
 * 返回 null 表示既不是这三种形态（调用方报“不支持该规则写法”）。
 */
fun parseListRule(rule: String, double: Boolean): FiveSegment? {
    val r = rule.trim()
    if (r.isEmpty() || r == "*") return null
    if (r.startsWith("js:")) return null // js: 形态不走这里
    if (r.startsWith("json:")) {
        val parts = r.removePrefix("json:").split(";")
        if (parts.size < 5) return null
        return FiveSegment("", "", parts[1], parts[2], parts[3], parts[4], parts.getOrNull(5) ?: "", true, parts[0])
    }
    val parts = r.split(";")
    return if (double) {
        if (parts.size < 6) return null
        FiveSegment(parts[0], parts[1], parts[2], parts[3], parts[4], parts[5], parts.getOrNull(6) ?: "")
    } else {
        if (parts.size < 5) return null
        FiveSegment("", parts[0], parts[1], parts[2], parts[3], parts[4], parts.getOrNull(5) ?: "")
    }
}
