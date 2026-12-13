package com.ayu.video

import java.nio.charset.Charset

/**
 * v1.0.15 阶段 3：外挂字幕解析（SRT / VTT / ASS），纯 JVM、无 Android 依赖，
 * 可单元测试。解析失败一律返回空列表、不抛异常（播放器只显示“字幕解析失败”）。
 *
 * 约定：
 * - 时间格式：SRT 用逗号（00:01:02,500），VTT/ASS 用点（00:01:02.500）；
 *   也接受 MM:SS.mmm（无小时）。非法时间行整条 cue 丢弃，不中断整文件。
 * - 文本里的 HTML 标签（<i> 等）与 ASS 覆盖标签（{\pos…} 等）剥掉；
 *   ASS 的 \N 换行、VTT/SRT 的多行文本保留为 \n。
 * - cue 按开始时间排序；cueAt 用二分找 pos 所在的 cue（重叠时取开始最晚的）。
 * - v1.0.47 P1-5：编码约定——解析器只接已解码的 String；调用方负责
 *   先按 UTF-8/GBK 解码（decodeSubtitleBytes：先判 UTF-8 BOM，再严格
 *   试 UTF-8，失败回退 GBK），不要把字节流直接按 UTF-8 读进来——
 *   GBK/GB2312 中文字幕会全文乱码。
 */
data class SubtitleCue(val startMs: Long, val endMs: Long, val text: String)

/**
 * v1.0.47 P1-5：字幕字节按 UTF-8/GBK 解码（纯函数，可单测）——先判
 * UTF-8 BOM；再用严格 CharsetDecoder 试 UTF-8（非法字节即失败，不静默
 * 替换）；失败回退 GBK（中文站、老压制组出的字幕常见 GBK）。空输入返回 ""。
 */
fun decodeSubtitleBytes(bytes: ByteArray): String {
    if (bytes.isEmpty()) return ""
    // UTF-8 BOM：EF BB BF。
    if (bytes.size >= 3 && bytes[0] == 0xEF.toByte() && bytes[1] == 0xBB.toByte() && bytes[2] == 0xBF.toByte()) {
        return String(bytes, 3, bytes.size - 3, Charsets.UTF_8)
    }
    // v1052 part5 P2-14：UTF-16 BOM——FF FE → UTF-16LE，FE FF → UTF-16BE。
    // 以前不认，UTF-16 字幕（Windows 记事本默认另存为的编码之一）永远解析不出。
    if (bytes.size >= 2 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xFE.toByte()) {
        return String(bytes, 2, bytes.size - 2, Charsets.UTF_16LE)
    }
    if (bytes.size >= 2 && bytes[0] == 0xFE.toByte() && bytes[1] == 0xFF.toByte()) {
        return String(bytes, 2, bytes.size - 2, Charsets.UTF_16BE)
    }
    // v1052 part5 P2-14：无 BOM 但 NUL 字节成行——UTF-16LE 的 ASCII
    // 文本是 `30 00 3A 00 …`，NUL 是合法 UTF-8，严格解码会“成功”
    // 出乱码；某一位上 NUL 占绝对多数时按对应 UTF-16 试解，解出无
    // NUL 的可读文本才采信，否则走正常流程。
    decodeUtf16ByNulHeuristic(bytes)?.let { return it }
    val utf8 = runCatching {
        Charsets.UTF_8.newDecoder()
            .onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
            .onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPORT)
            .decode(java.nio.ByteBuffer.wrap(bytes)).toString()
    }.getOrNull()
    if (utf8 != null) {
        // v1052 part5 P2-19：严格 UTF-8“成功”不等于解对——GBK 双字节
        // 与 UTF-8 三字节取值有交集，个别 GBK 文件会误判成 UTF-8 解出
        // 错乱的汉字。可疑（NUL/控制字符/罕见区汉字）时再试 GBK，取
        // 常用字占比更高者；不然直接采信 UTF-8。
        if (!looksSuspiciousUtf8(utf8)) return utf8
        val gbk = String(bytes, Charset.forName("GBK"))
        return if (plausibilityScore(gbk) > plausibilityScore(utf8)) gbk else utf8
    }
    return String(bytes, Charset.forName("GBK"))
}

/** v1052 part5 P2-14：NUL 奇偶启发式——UTF-16LE 的 ASCII 文本 NUL 全在
 * 奇数位，BE 全在偶数位；某一侧 NUL 占 80% 以上才认（混杂 NUL 不认，
 * 防误伤），解出含 NUL 的不采信。 */
private fun decodeUtf16ByNulHeuristic(bytes: ByteArray): String? {
    if (bytes.size < 4) return null
    var nulEven = 0
    var nulOdd = 0
    for (i in bytes.indices) {
        if (bytes[i] == 0.toByte()) {
            if (i % 2 == 0) nulEven++ else nulOdd++
        }
    }
    val total = nulEven + nulOdd
    if (total < 4) return null
    val charset = when {
        nulOdd * 5 >= total * 4 -> Charsets.UTF_16LE
        nulEven * 5 >= total * 4 -> Charsets.UTF_16BE
        else -> return null
    }
    val text = runCatching { String(bytes, charset) }.getOrNull() ?: return null
    if (text.contains('\u0000')) return null
    return text
}

/** v1052 part5 P2-19：严格 UTF-8 解码成功后的可疑信号——NUL/控制字符、
 * 罕见区汉字（CJK 扩展 A、U+9FA6–U+9FFF）；代理对（emoji、扩展 B）
 * 与韩文音节不在此列，不误伤。 */
private fun looksSuspiciousUtf8(text: String): Boolean {
    for (c in text) {
        if (c == '\u0000') return true
        if (c < ' ' && c != '\n' && c != '\r' && c != '\t') return true
        if (c in '\u3400'..'\u4DBF' || c in '\u9FA6'..'\u9FFF') return true
    }
    return false
}

/** v1052 part5 P2-19：解码合理性分——可打印 ASCII / 常用汉字 /
 * 常见标点 / 空白占比越高越可信；GBK 误判成 UTF-8 时解出的是罕见区
 * 汉字散布，得分低于正确解码的常用字文本。 */
private fun plausibilityScore(text: String): Double {
    if (text.isEmpty()) return 0.0
    var good = 0
    for (c in text) {
        if (c in ' '..'~' || c == '\n' || c == '\r' || c == '\t') good++
        else if (c in '\u4E00'..'\u9FA5') good++
        else if (c in '\u3000'..'\u303F' || c in '\uFF01'..'\uFF5E') good++
    }
    return good.toDouble() / text.length
}

/**
 * v1.0.47 P1-5：限长读字幕字节（纯函数，可单测）——读满上限 +1 字节
 * 即停并抛错，不先把整个文件读进内存；与 decodeSubtitleBytes（同文件）
 * 的字符层解码配套，字节层先拦一道（SIZE 拿不到/不准时用）。
 * v1052 part7：旧文案引用的 readCappedText（PlayerScreen）已被删，改引同文件的 decodeSubtitleBytes。
 */
fun readSubtitleBytes(input: java.io.InputStream, maxBytes: Int): ByteArray {
    val out = java.io.ByteArrayOutputStream()
    val buf = ByteArray(8192)
    var total = 0
    while (true) {
        val n = input.read(buf, 0, minOf(buf.size, maxBytes + 1 - total))
        if (n < 0) break
        total += n
        // v1052 part5 P2-18：超限文案按 maxBytes 拼，不再写死“超过 2MB”——
        // 别的调用方传别的上限时旧文案即撒谎。
        if (total > maxBytes) throw IllegalStateException(
            "字幕文件太大（超过 ${if (maxBytes >= 1_000_000) "${maxBytes / 1_000_000}MB" else "${maxBytes / 1_000}KB"}）",
        )
        out.write(buf, 0, n)
    }
    return out.toByteArray()
}

/** "HH:MM:SS,mmm" / "HH:MM:SS.mmm" / "MM:SS.mmm" → 毫秒；非法返回 null。 */
fun parseSubtitleTime(raw: String): Long? {
    val s = raw.trim()
    if (s.isEmpty()) return null
    val parts = s.split(":")
    if (parts.size !in 2..3) return null
    return try {
        val secPart = parts.last()
        val secSplit = secPart.split(",", ".")
        if (secSplit.size != 2) return null
        val sec = secSplit[0].toLong()
        val msText = secSplit[1]
        if (msText.length !in 1..3 || !msText.all { it.isDigit() }) return null
        val ms = msText.padEnd(3, '0').toLong()
        val min = parts[parts.size - 2].toLong()
        val hour = if (parts.size == 3) parts[0].toLong() else 0L
        if (min !in 0..59 || sec !in 0..59 || hour < 0) return null
        ((hour * 60 + min) * 60 + sec) * 1000 + ms
    } catch (_: NumberFormatException) {
        null
    }
}

// v1.0.47 P2-15：标签正则只认字母开头的标签——以前 <[^>]*> 会把歌词里
// 的 <3、a < b 当标签剥掉。
private val HTML_TAG = Regex("</?[A-Za-z][^>]*>")
private val ASS_OVERRIDE = Regex("\\{[^}]*\\}")

private fun cleanSrtVttText(line: String): String =
    line.replace(HTML_TAG, "").replace(ASS_OVERRIDE, "").trim()

private val TIME_RANGE = Regex("""^(\d{1,3}:\d{2}:\d{2}[,.]\d{1,3}|\d{1,2}:\d{2}[,.]\d{1,3})\s*-->\s*(\d{1,3}:\d{2}:\d{2}[,.]\d{1,3}|\d{1,2}:\d{2}[,.]\d{1,3})""")

/**
 * SRT：块 = 序号行 + 时间行 + 一或多行文本，块间空行。序号行缺失也接受
 * （有些导出器不写序号）；时间行不合法的块丢弃。
 */
fun parseSrt(text: String): List<SubtitleCue> {
    val cues = mutableListOf<SubtitleCue>()
    val blocks = text.replace("\r\n", "\n").replace("\r", "\n").split("\n\n")
    for (block in blocks) {
        val lines = block.lines().map { it.trimEnd() }.filter { it.isNotBlank() }
        if (lines.isEmpty()) continue
        val timeIdx = lines.indexOfFirst { TIME_RANGE.containsMatchIn(it) }
        if (timeIdx < 0) continue
        val m = TIME_RANGE.find(lines[timeIdx]) ?: continue
        val start = parseSubtitleTime(m.groupValues[1]) ?: continue
        val end = parseSubtitleTime(m.groupValues[2]) ?: continue
        if (end <= start) continue
        val body = lines.drop(timeIdx + 1).map(::cleanSrtVttText).filter { it.isNotEmpty() }
        if (body.isEmpty()) continue
        cues.add(SubtitleCue(start, end, body.joinToString("\n")))
    }
    return cues.sortedBy { it.startMs }
}

/**
 * VTT：首行 WEBVTT（可带 - 注释头），cue 块与 SRT 同形，时间用点；
 * NOTE/STYLE/REGION 块（块内无时间行）跳过；时间行后可带样式设置（只取时间部分）。
 */
fun parseVtt(text: String): List<SubtitleCue> {
    val normalized = text.replace("\r\n", "\n").replace("\r", "\n")
    val lines = normalized.lines()
    val startIdx = lines.indexOfFirst { it.trim().startsWith("WEBVTT") }
    val body = if (startIdx >= 0) lines.drop(startIdx + 1).joinToString("\n") else normalized
    val cues = mutableListOf<SubtitleCue>()
    for (block in body.split("\n\n")) {
        val blines = block.lines().map { it.trimEnd() }.filter { it.isNotBlank() }
        if (blines.isEmpty()) continue
        // v1052 part5 P2-16：先找时间行——有时间行的块一律当 cue 解析；
        // NOTE/STYLE/REGION 块没有时间行，自然跳过；以前先看首行前缀，
        // cue ID 叫 NOTE-1 / STYLE2 的合法 cue 会被整块误杀。
        val timeIdx = blines.indexOfFirst { TIME_RANGE.containsMatchIn(it) }
        if (timeIdx < 0) continue
        val m = TIME_RANGE.find(blines[timeIdx]) ?: continue
        val start = parseSubtitleTime(m.groupValues[1]) ?: continue
        val end = parseSubtitleTime(m.groupValues[2]) ?: continue
        if (end <= start) continue
        val textLines = blines.drop(timeIdx + 1).map(::cleanSrtVttText).filter { it.isNotEmpty() }
        if (textLines.isEmpty()) continue
        cues.add(SubtitleCue(start, end, textLines.joinToString("\n")))
    }
    return cues.sortedBy { it.startMs }
}

/**
 * ASS/SSA：只读 [Events] 段的 Dialogue 行。按 Format 行定 Start/End/Text
 * 列（没 Format 行时按默认顺序 Start=1, End=2, Text=9）。Dialogue 行
 * 用逗号切——Text 列本身可含逗号，所以只切前 (textCol) 个逗号。
 * 时间是 H:MM:SS.cc（百分秒）；{\…} 覆盖标签剥掉，\N → 换行，\h → 空格。
 */
fun parseAss(text: String): List<SubtitleCue> {
    val normalized = text.replace("\r\n", "\n").replace("\r", "\n")
    val lines = normalized.lines()
    var inEvents = false
    var startCol = 1
    var endCol = 2
    var textCol = 9
    val cues = mutableListOf<SubtitleCue>()
    for (raw in lines) {
        val line = raw.trim()
        if (line.startsWith("[")) {
            inEvents = line.equals("[Events]", ignoreCase = true)
            continue
        }
        if (!inEvents) continue
        when {
            line.startsWith("Format:", ignoreCase = true) -> {
                // v1.0.47 P2-15：判定是 ignoreCase，但 removePrefix 大小写
                // 敏感——小写 format: 的行进分支后 removePrefix 失效；前缀
                // 长固定，直接按长度 substring。
                val cols = line.substring("Format:".length).split(",").map { it.trim().lowercase() }
                val s = cols.indexOf("start")
                val e = cols.indexOf("end")
                val t = cols.indexOf("text")
                if (s >= 0 && e >= 0 && t >= 0) {
                    startCol = s
                    endCol = e
                    textCol = t
                }
            }
            line.startsWith("Dialogue:", ignoreCase = true) -> {
                // 没 Format 行时用默认列（Start=1, End=2, Text=9），不提前返回。
                // v1.0.47 P2-15：同 Format，前缀长固定，用 substring（见上）。
                val body = line.substring("Dialogue:".length)
                // v1052 part5 P2-17：Text 列排首位（textCol == 0）时 Text
                // 取第一个逗号前，其余列按逗号切；以前 repeat(0) 不切，
                // startCol 必然越界，整份文件 0 条 cue。其余情况只切前
                // textCol 个逗号，Text 列里的逗号要保留。
                val fields: List<String> = if (textCol == 0) {
                    body.split(",")
                } else {
                    val fs = mutableListOf<String>()
                    var rest = body
                    repeat(textCol) {
                        val idx = rest.indexOf(',')
                        if (idx < 0) return@repeat
                        fs.add(rest.substring(0, idx))
                        rest = rest.substring(idx + 1)
                    }
                    if (fs.size < textCol) continue
                    fs.add(rest)
                    fs
                }
                // P1（v1.0.25 审核）：Format 行异常（如 Text 列排在 Start
                // 之前）时 startCol/endCol/textCol 可能越界——以前直接取
                // 下标会 IndexOutOfBoundsException 崩掉解析（本文件约定
                // “解析失败一律返回空列表、不抛异常”）。越界的行丢弃。
                if (startCol >= fields.size || endCol >= fields.size || textCol >= fields.size) continue
                val start = parseSubtitleTime(fields[startCol].trim()) ?: continue
                val end = parseSubtitleTime(fields[endCol].trim()) ?: continue
                if (end <= start) continue
                val txt = fields[textCol]
                    .replace(ASS_OVERRIDE, "")
                    .replace("\\N", "\n").replace("\\n", "\n").replace("\\h", " ")
                    .trim()
                if (txt.isEmpty()) continue
                cues.add(SubtitleCue(start, end, txt))
            }
        }
    }
    return cues.sortedBy { it.startMs }
}

/** 按文件名后缀分发；无后缀或后缀不认识时依次试 SRT → VTT → ASS（都不行返回空）。
 * v1052 part5 P2-15：回退链补 ASS——以前只试 SRT → VTT，扩展名丢失/
 * 改名成 .txt 的 ASS 字幕永远解析不出。 */
fun parseSubtitle(text: String, fileName: String): List<SubtitleCue> {
    val lower = fileName.lowercase()
    return when {
        lower.endsWith(".vtt") -> parseVtt(text)
        lower.endsWith(".ass") || lower.endsWith(".ssa") -> parseAss(text)
        lower.endsWith(".srt") -> parseSrt(text)
        else -> parseSrt(text).ifEmpty { parseVtt(text) }.ifEmpty { parseAss(text) }
    }
}

/** 二分找 posMs 所在的 cue（start <= pos < end；重叠时取 start 最晚的）。 */
fun cueAt(cues: List<SubtitleCue>, posMs: Long): SubtitleCue? {
    var lo = 0
    var hi = cues.size - 1
    var found: SubtitleCue? = null
    while (lo <= hi) {
        val mid = (lo + hi) ushr 1
        val c = cues[mid]
        when {
            posMs < c.startMs -> hi = mid - 1
            posMs >= c.endMs -> lo = mid + 1
            else -> {
                found = c
                lo = mid + 1 // 继续向右找，看有没有 start 更晚的重叠 cue
            }
        }
    }
    return found
}
