package com.ayu.video

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * v1.0.68 Python 侧固定回归测试（纯 JVM 源码断言；行为由构建机系统
 * Python 冒烟 /tmp/pybridge_smoke68.py 覆盖）：
 * ① pip 加 pyquery==2.1.0 + cssselect==1.5.0（钉死版本，与 FongMi
 *    chaquo/runtime/requirements.txt 一致）；② lxml 输入归一化垫片
 *    （pybridge.py，load() 里在 exec 蜘蛛源码之前安装，六个解析入口，
 *    不包 parse）；③ 0 字节诊断区分（recorded_get 快照 + 保留会话层
 *    更有信息的记录）；④ 验证门钩子全覆盖（Jable 实测钉死：只包
 *    spider.session 与 spider._get 时，self.sess + 自写 fetch() 的蜘蛛
 *    挂不上检测——实例扫描全部 Session + invoke_* 期间类级包
 *    Session.request + 蜘蛛级验证标记与出口补抛 + kwargs 层强制 WebView UA）。
 *
 * 注意（不在本文件修的范围，报给编包人）：
 * - Fix61Test.chaquopy_gradleBlock_minimal 仍断言 pyquery 在排除清单
 *   里（install("pyquery… 不应出现），本版加了 pyquery 后那一个断言
 *   会失败，须由 Kotlin 侧同事把 "pyquery" 从该排除清单里去掉。
 * - 本文件不断言 versionCode/versionName（1.0.68/vc69 的升版不在
 *   Python 侧任务内，由编包人统一改）。
 * - pip 真装成败、手机侧 lxml 行为（构建机 lxml 5.3.0 复现不了手机侧
 *   的 USC4 报错）与真机 0 字节诊断，均待构建/真机验证。
 */
class Fix68PyTest {

    private fun readFile(vararg candidates: String): String {
        val f = candidates.map { File(it) }.firstOrNull { it.exists() }
            ?: throw IllegalStateException("找不到文件（工作目录=${File(".").absolutePath}）：${candidates.joinToString()}")
        return f.readText()
    }

    private fun bridge(): String =
        readFile("src/main/python/pybridge.py", "app/src/main/python/pybridge.py")

    private fun gradle(): String =
        readFile("build.gradle.kts", "app/build.gradle.kts")

    // ---------- ① pip：pyquery + cssselect ----------

    @Test
    fun pip_pyqueryAndCssselectPinned() {
        val g = gradle()
        assertTrue("应安装 pyquery==2.1.0", g.contains("install(\"pyquery==2.1.0\")"))
        assertTrue("应安装 cssselect==1.5.0", g.contains("install(\"cssselect==1.5.0\")"))
        // 清单注释里的个数同步改成 7 个；排除清单里不再有 pyquery
        // （pyquery 在上面正文里出现多次，只截“不要 numpy … 不装”这段查）。
        assertTrue("pip 清单应写 7 个", g.contains("pip 只装 py 蜘蛛真正要用的 7 个"))
        val excl = g.substring(g.indexOf("不要 numpy"), g.indexOf("不装，用到再加"))
        assertFalse("排除清单里不应再有 pyquery", excl.contains("pyquery"))
        // 其余 5 个不动（钉死版本）。
        for (pkg in listOf(
            "install(\"requests==2.32.3\")",
            "install(\"beautifulsoup4==4.12.3\")",
            "install(\"soupsieve==2.5\")",
            "install(\"lxml==5.3.0\")",
            "install(\"pycryptodome==3.21.0\")",
        )) {
            assertTrue("应保留 $pkg", g.contains(pkg))
        }
    }

    // ---------- ② lxml 输入归一化垫片 ----------

    @Test
    fun lxmlShim_installedInLoadBeforeExec() {
        val b = bridge()
        assertTrue("应有垫片安装函数", b.contains("def _install_lxml_encoding_shim("))
        assertTrue("应有归一化函数", b.contains("def _normalize_lxml_doc("))
        // v1.0.72 审查：PY-3 把 load() 改成经 _PyModuleRuntime + importlib
        // 执行入口，不再有 namespace = {...} 紧贴垫片安装的写法；断言改
        // 成顺序：load() 内先调垫片安装、再执行入口模块（import_module）。
        val loadIdx = b.indexOf("def load(")
        assertTrue("应有 load()", loadIdx >= 0)
        val shimIdx = b.indexOf("_install_lxml_encoding_shim()", loadIdx)
        val execIdx = b.indexOf("importlib.import_module(runtime.namespace", loadIdx)
        assertTrue("load() 应在执行入口前调用垫片安装", shimIdx > loadIdx && execIdx > shimIdx)
    }

    @Test
    fun lxmlShim_wrapsSixParseEntriesNotParse() {
        val b = bridge()
        assertTrue("应包装 etree 的三个入口", b.contains("(\"HTML\", \"fromstring\", \"XML\")"))
        assertTrue(
            "应包装 lxml.html 的三个入口",
            b.contains("(\"fromstring\", \"document_fromstring\", \"fragment_fromstring\")"),
        )
        // parse 不包（第一参数可能是文件路径字符串，按文档解会 corrupt）。
        assertTrue("应注明 parse 不包的原因", b.contains("不包（第一参数可能是文件"))
        assertFalse("包装循环里不应出现 parse", b.contains("\"parse\""))
    }

    @Test
    fun lxmlShim_normalizesUtf32Utf16AndStripsNulls() {
        val b = bridge()
        assertTrue("应按 BOM 解 UTF-32LE", b.contains("utf-32-le"))
        assertTrue("应按 BOM 解 UTF-16LE", b.contains("utf-16-le"))
        assertTrue("无 BOM 时应试 utf-8、回退 gbk", b.contains("gbk"))
        assertTrue("应去掉残留的 \\x00", b.contains(".replace(\"\\x00\", \"\")"))
        assertTrue("应去掉开头的 \\ufeff", b.contains("lstrip(\"\\ufeff\")"))
    }

    @Test
    fun lxmlShim_idempotent() {
        val b = bridge()
        assertTrue("应有全局幂等标记", b.contains("_LXML_SHIM_INSTALLED"))
        assertTrue("包装器上应有防重复标记", b.contains("_ayu_lxml_shim"))
    }

    // ---------- ③ 0 字节诊断区分 ----------

    @Test
    fun zeroByteDiagnosis_snapshotAndPreserve() {
        val b = bridge()
        assertTrue("应有取数记录写入序号", b.contains("_FETCH_SEQ"))
        assertTrue("recorded_get 应快照调用前序号", b.contains("prev_seq = _FETCH_SEQ.get(sid, 0)"))
        assertTrue("应有同 URL 会话记录判定", b.contains("def _session_record_for_url("))
        assertTrue("保留时应注明 _get 返回空串", b.contains("；_get 返回空串"))
        // 保留条件：本次调用里新写了记录，且是同一 URL 的异常或 HTTP 状态。
        assertTrue("应判异常记录", b.contains("→ 异常"))
        assertTrue("应判 HTTP 状态", b.contains("HTTP \\d+"))
    }

    // ---------- ④ 验证门钩子全覆盖（Jable 实测钉死的缺口） ----------

    @Test
    fun challengeHooks_allSessionsWrappedNotOnlySession() {
        val b = bridge()
        assertTrue("应扫描实例上全部 Session", b.contains("def _iter_spider_sessions(spider)"))
        assertTrue("应有 Session 类型判定", b.contains("def _is_requests_session("))
        assertTrue("包装应走单会话包装函数", b.contains("def _wrap_session_request(session, spider)"))
        assertTrue("_wrap_fetch_recording 应扫描全部会话",
            b.contains("for session in _iter_spider_sessions(spider):"))
        // 不再只认 spider.session 一个属性。
        assertFalse("不应再有只包 spider.session 的旧写法",
            b.contains("session = getattr(spider, \"session\", None)"))
        assertTrue("实例包装应幂等", b.contains("getattr(session, \"_fetch_recorded\", False)"))
    }

    @Test
    fun challengeHooks_classLevelPatchDuringInvoke() {
        val b = bridge()
        assertTrue("应有类级包装上下文管理器", b.contains("class _patched_session_request:"))
        assertTrue("应存原始 Session.request", b.contains("_SESSION_REQUEST_ORIG"))
        assertTrue("应有安装深度引用计数", b.contains("_SESSION_PATCH_DEPTH"))
        assertTrue("应有线程本地当前蜘蛛", b.contains("_CALL_SPIDER = threading.local()"))
        assertTrue("类级包装函数应打标记", b.contains("_ayu_class_patched"))
        assertTrue("不在蜘蛛调用里时应原样放过",
            b.contains("if spider is None:\n        return _SESSION_REQUEST_ORIG(self, *args, **kwargs)"))
        assertTrue("调用结束应恢复原始函数",
            b.contains("requests.Session.request = _SESSION_REQUEST_ORIG"))
        assertTrue("invoke 应装类级包装", b.contains("with _patched_session_request(spider):"))
    }

    @Test
    fun challengeHooks_spiderLevelMarkAndRethrowAtExit() {
        val b = bridge()
        assertTrue("应有蜘蛛级验证标记", b.contains("_CHALLENGE_HIT"))
        assertTrue("应有记标记函数", b.contains("def _note_challenge_hit(spider, url, status, markers)"))
        assertTrue("应有取走标记函数", b.contains("def _take_challenge_hit(spider)"))
        assertTrue("应有 invoke 出口守卫", b.contains("def _invoke_guarded(spider, fn)"))
        assertTrue("invoke_json 应走守卫", b.contains("return _invoke_guarded(spider, call)"))
        assertTrue("出口应凭标记补抛 ChallengeError",
            b.contains("raise ChallengeError(hit[0], hit[1], hit[2])"))
        assertTrue("开始时应清零标记", b.contains("_CHALLENGE_HIT.pop(id(spider), None)"))
        assertTrue("_get 撞验证同样应记标记",
            b.contains("_note_challenge_hit(spider, url, None, [\"challenges.cloudflare.com\"])"))
        assertTrue("应有诊断用的标记读取函数", b.contains("def last_challenge_hit(spider)"))
    }

    @Test
    fun challengeHooks_userAgentForcedAtKwargsLevel() {
        val b = bridge()
        assertTrue("应有 kwargs 层强制 UA 函数", b.contains("def _force_webview_ua(args, kwargs, ua)"))
        assertTrue("共享请求逻辑应调 UA 强制",
            b.contains("_force_webview_ua(args, kwargs, synced[1])"))
        assertTrue("UA 来源应是现有的同步读取（VerifiedCookieStore.userAgentFor）",
            b.contains("ua = cls.userAgentFor(url)"))
        assertTrue("只动 User-Agent 一个头",
            b.contains("merged[\"User-Agent\"] = ua"))
        assertTrue("无 UA 时不强制", b.contains("if not ua or not isinstance(ua, str):\n        return args, kwargs"))
        // 不需要 Kotlin 侧另传 setter：UA 本来就拿得到。
        assertFalse("不应新增 UA setter", b.contains("def set_webview_ua"))
        assertTrue("共享请求逻辑应只读一次 store",
            b.contains("synced = _synced_for_url(url)"))
    }
}
