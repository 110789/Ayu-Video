package com.ayu.video

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * v1.0.72 Python 侧固定回归测试（纯 JVM 源码断言；行为由构建机系统
 * Python 冒烟 /tmp/pybridge_smoke72.py 覆盖，46 项全过）：
 * ① PY-3 多文件蜘蛛（_PyModuleRuntime：getDependence 预下载、兄弟文件
 *    按源 URL/目录相对解析、sys.meta_path finder、包与相对 import、
 *    循环加载；loadSpider/loadModule 接真实实现并共享 net/local/js/
 *    dialog；load() 取消“非空依赖即抛”分支；每站唯一命名空间隔离；
 *    兄弟文件不覆盖 base 等系统模块名）；② PY-1 self.js（JsAdapter）；
 * ③ PY-5 net.cachedText；④ PY-6 net.stream 形态 + read 末尾 None +
 *    字节可迭代体走 _streams 桥；⑤ PY-7 getUserAgent 接真实 WebView UA；
 * ⑥ PY-8 getActivity 返回真实 Activity、拿不到报明确错。
 * ⑦ PY-2 self.dialog（DialogAdapter，经 Chaquopy 调 Java
 * com.github.catvod.utils.Dialog.show；结果字典原样回、取消回 None、
 * 非法 options 与超时等 Java 异常原样透传、callback 事件/patch 往返；
 * 行为由构建机系统 Python 冒烟 /tmp/pybridge_smoke72_dialog.py 覆盖，
 * 28 项全过；真 Java 路径待真机验）。
 *
 * 注意（不在本文件修的范围，报给编包人）：
 * - Fix62Test.pybridge_load_multiFileSpiderRejected 断言的是旧行为
 *   （getDependence 非空即抛），本版已由该文件内新断言改为“多文件已支持”。
 * - 本文件不断言 versionCode/versionName（1.0.72/vc73 的升版不在
 *   Python 侧任务内，由编包人统一改）。
 */
class Fix72PyTest {

    private fun readFile(vararg candidates: String): String {
        val f = candidates.map { File(it) }.firstOrNull { it.exists() }
            ?: throw IllegalStateException("找不到文件（工作目录=${File(".").absolutePath}）：${candidates.joinToString()}")
        return f.readText()
    }

    private fun bridge(): String =
        readFile("src/main/python/pybridge.py", "app/src/main/python/pybridge.py")

    private fun baseSpider(): String =
        readFile("src/main/python/base/spider.py", "app/src/main/python/base/spider.py")

    private fun pySpiderKt(): String =
        readFile("src/main/java/com/ayu/video/PySpider.kt", "app/src/main/java/com/ayu/video/PySpider.kt")

    // ---------- PY-3 多文件蜘蛛 ----------

    @Test
    fun multiFile_runtimeExistsAndLoadUsesIt() {
        val b = bridge()
        assertTrue("应有模块运行时类", b.contains("class _PyModuleRuntime"))
        assertTrue("load() 应经 importlib 走运行时执行入口", b.contains("importlib.import_module(runtime.namespace"))
        assertTrue("入口源码应先登记进 runtime", b.contains("runtime._files[runtime.entry] = payload"))
        assertTrue("load() 应绑 runtime", b.contains("runtime.bind(spider)"))
        assertFalse("旧的“非空依赖即抛”分支应已取消", b.contains("多文件蜘蛛暂不支持"))
    }

    @Test
    fun multiFile_preparePreDownloadsDependence() {
        val b = bridge()
        assertTrue("应有 prepare 预下载", b.contains("def prepare(self, spider):"))
        assertTrue("prepare 应调 getDependence", b.contains("get_dependence = getattr(spider, \"getDependence\", None)"))
        assertTrue("init_spider 应在 init() 之前 prepare", b.contains("runtime.prepare(spider)"))
        // prepare 在 init_spider 里先于 init 调用（源码顺序）。
        val initSpider = b.substring(b.indexOf("def init_spider"))
        assertTrue(
            "prepare 应在 init 之前",
            initSpider.indexOf("runtime.prepare(spider)") < initSpider.indexOf("init(extend)"),
        )
    }

    @Test
    fun multiFile_namespaceIsolationAndMetaPath() {
        val b = bridge()
        assertTrue("每站唯一命名空间", b.contains("\"_ayu_py_\" + uuid.uuid4().hex"))
        assertTrue("finder 应挂 sys.meta_path", b.contains("sys.meta_path.insert(0, self)"))
        assertTrue("find_spec 只认自己命名空间", b.contains("fullname.startswith(self.namespace + \".\")"))
        assertTrue("close 应摘掉 finder", b.contains("sys.meta_path.remove(self)"))
        assertTrue("close 应清命名空间模块", b.contains("n.startswith(prefix)"))
    }

    @Test
    fun multiFile_siblingResolutionAndPackages() {
        val b = bridge()
        assertTrue("兄弟文件应按源 URL 相对解析", b.contains("urljoin(self.source_url, reference)"))
        assertTrue("本地源应按目录相对解析", b.contains("os.path.dirname(os.path.abspath(self.source_url))"))
        assertTrue("包应先试 __init__.py", b.contains("reference + \"/__init__.py\""))
        assertTrue("相对 import 应只在本命名空间内", b.contains("relative import outside Python spider runtime"))
        assertTrue("占位 stub 升级成真实包", b.contains("def _initialize_package(self, name, module):"))
        assertTrue("循环加载应直通半成品模块", b.contains("if name in self._loading:"))
    }

    @Test
    fun multiFile_siblingNeverShadowsSystemModule() {
        val b = bridge()
        assertTrue("绝对 import 应先走正常 import", b.contains("return builtins.__import__(name, globals, locals, fromlist, 0)"))
        assertTrue("只有顶层名不存在时才试兄弟文件", b.contains("if error.name != top:"))
    }

    @Test
    fun multiFile_loadSpiderAndLoadModuleAreReal() {
        val s = baseSpider()
        assertTrue("loadSpider 应经 runtime.spider", s.contains("spider = runtime.spider(name)"))
        assertTrue("loadSpider 应共享 net/local/js/dialog", s.contains("for attr in (\"net\", \"local\", \"js\", \"dialog\"):"))
        assertTrue("loadModule 应经 runtime.load_reference", s.contains("return runtime.load_reference(name)"))
        assertTrue("基类应有 runtime 属性", s.contains("self.runtime = None"))
        assertTrue("无 runtime 时应报明确错", s.contains("需要模块运行时"))
        assertFalse("loadSpider 不应再抛 NotImplementedError", s.contains("只支持单文件 py 蜘蛛"))
    }

    @Test
    fun multiFile_kotlinLoadAtAndDownloader() {
        val k = pySpiderKt()
        assertTrue("PyEngine 应有 loadAt 默认方法", k.contains("fun loadAt("))
        assertTrue("Chaquopy 实现应调 load 传源地址", k.contains("bridge().callAttr(\"load\", source, siteKey, proxyBaseUrl, sourceUrl, downloader)"))
        assertTrue("initOnce 应走 loadAt", k.contains("engine.loadAt(resolved.url, sourceText, siteKey, proxyBase"))
        assertTrue("应有兄弟文件下载器", k.contains("class PyModuleDownloader"))
        assertTrue("下载器 404 应返回 null", k.contains("contains(\"HTTP 404\")) null"))
        assertTrue("下载器应与主脚本同一条下载策略", k.contains("AppHttp.downloadWithMirrorFallback("))
        // v1.0.72 S10 接线：下载器与主脚本都改走可续传版 overload
        // （多参直调，不再传 lambda）；同一函数、同一超时/上限。
        assertTrue("下载器应走可续传版（与主脚本同超时/上限）", k.contains("timeoutMs = PySource.REMOTE_PY_TIMEOUT_MS"))
    }

    // ---------- PY-1 self.js ----------

    @Test
    fun jsAdapter_boundAndReturnsParsedJson() {
        val b = bridge()
        assertTrue("应有 JsAdapter", b.contains("class JsAdapter:"))
        assertTrue("eval 应调 Java Js.eval", b.contains("self._native.eval(source, settings)"))
        assertTrue("eval 应返回解析后 JSON", b.contains("return json.loads(text)"))
        assertTrue("bind_net 应接 js 入参", b.contains("def bind_net(spider, java_net, java_local, java_js=None, ua_provider=None, streams=None):"))
        assertTrue("self.js 应绑 JsAdapter 而非 None", b.contains("spider.js = JsAdapter(java_js)"))
        assertTrue("无桥时 eval 应报明确错", b.contains("raise RuntimeError(\"Script bridge is unavailable\")"))
        val k = pySpiderKt()
        assertTrue("PyEngine 应有 bindNetFull", k.contains("fun bindNetFull("))
        assertTrue("initOnce 应走 bindNetFull", k.contains("engine.bindNetFull("))
        assertTrue("bindNetFull 应把 js 传进 Python", k.contains("bridge().callAttr(\"bind_net\", handle, javaNet, javaLocal, javaJs, uaProvider, streams)"))
    }

    // ---------- PY-5 cachedText ----------

    @Test
    fun cachedText_existsAndCachedWrapsIt() {
        val b = bridge()
        assertTrue("应有 cachedText", b.contains("def cachedText(self, key, options, loader):"))
        assertTrue("cachedText 应返回原始文本（不 json.loads）", b.contains("return self._native.cached(key, json.dumps(options), _loader_class()(loader))"))
        assertTrue("cached 应包 cachedText 一层 json.loads", b.contains("return json.loads(self.cachedText(key, options, loader))"))
    }

    // ---------- PY-6 stream 形态与字节体 ----------

    @Test
    fun stream_returnsDictWithStreamChunks() {
        val b = bridge()
        assertTrue("stream(url) 应返回 dict", b.contains("result[\"stream\"] = _StreamChunks(adapter)"))
        assertTrue("dict 应有 code/headers/contentType", b.contains("\"code\": adapter.code,"))
        assertTrue("_StreamChunks 应保留作 stream 键的值", b.contains("class _StreamChunks:"))
        assertTrue("_StreamChunks 应补 read()", b.contains("def read(self, size=-1):\n        return self._adapter.read(size)"))
    }

    @Test
    fun streamRead_returnsNoneAtEnd() {
        val b = bridge()
        assertTrue("read 到末尾应返回 None", b.contains("if chunk is None or len(chunk) == 0:\n            return None"))
        assertTrue("应注明 Java readChunk 流尽返回空数组", b.contains("Java StreamResult.readChunk"))
    }

    @Test
    fun streamByteBody_viaStreamsBridge() {
        val b = bridge()
        assertTrue("应有 _StreamBody", b.contains("class _StreamBody:"))
        assertTrue("字节体应走 _streams.body", b.contains("body = self._streams.body(_StreamBody(source))"))
        assertTrue("无桥时应报明确错", b.contains("raise RuntimeError(\"Stream bridge is unavailable\")"))
        assertTrue("字节入参应拒收 bytes/dict", b.contains("if isinstance(source, (bytes, bytearray, memoryview, dict)):"))
        assertTrue("_open_stream 有桥时应走 _streams.open", b.contains("native = self._streams.open(self._native, url, settings)"))
        val k = pySpiderKt()
        assertTrue("Kotlin 侧应有 PyStreams 桥", k.contains("class PyStreams"))
        assertTrue("PyStreams.body 应拉 Python pull", k.contains("py.callAttr(\"pull\", len)"))
        assertTrue("PyStreams.open 应调 Net.openStream", k.contains("net.openStream(url, options)"))
    }

    // ---------- PY-7 getUserAgent ----------

    @Test
    fun getUserAgent_usesRealProvider() {
        val b = bridge()
        assertTrue("PyNetAdapter 应存 UA 提供方", b.contains("self._user_agent = user_agent"))
        assertTrue("getUserAgent 应调提供方", b.contains("value = provider.getUserAgent()"))
        val k = pySpiderKt()
        assertTrue("Kotlin 侧应有真实 UA 提供方", k.contains("class PyUserAgentProvider"))
        assertTrue("UA 应取自 WebSettings 默认 UA", k.contains("WebSettings.getDefaultUserAgent(appContext)"))
    }

    // ---------- PY-8 getActivity ----------

    @Test
    fun getActivity_returnsRealActivityOrClearError() {
        val s = baseSpider()
        assertTrue("getActivity 应调 Runtime.activity()", s.contains("jclass(\"com.github.catvod.Runtime\").activity()"))
        assertTrue("拿不到应报明确错", s.contains("raise RuntimeError(\"getActivity 需要 Android 运行时"))
        assertTrue("Activity 为 None 应报明确错", s.contains("raise RuntimeError(\"getActivity 暂无可用 Activity"))
        val getActivity = s.substring(s.indexOf("def getActivity"))
        assertFalse("getActivity 不应再静默返回 None", getActivity.substring(0, getActivity.indexOf("def getDependence")).contains("return None"))
    }

    // ---------- PY-2 self.dialog ----------

    @Test
    fun dialog_adapterExistsAndCallsJavaShow() {
        val s = baseSpider()
        assertTrue("应有 DialogAdapter", s.contains("class DialogAdapter:"))
        assertTrue("dialog 应可调用 dialog(options[, callback])", s.contains("def __call__(self, options, callback=None):"))
        assertTrue("应经 Chaquopy 调 Java Dialog", s.contains("jclass(\"com.github.catvod.utils.Dialog\")"))
        assertTrue("options 应包成 JSONObject 再调 show", s.contains("jclass(\"org.json.JSONObject\")"))
        assertTrue("应调 show(JSONObject)", s.contains("dialog.show(json_cls(options_json))"))
        assertTrue("有 callback 应调 show(JSONObject, Callback)", s.contains("dialog.show(json_cls(options_json), callback_cls(callback))"))
        assertTrue("Callback 应经 dynamic_proxy 实现", s.contains("dynamic_proxy(jclass(\"com.github.catvod.utils.Dialog\$Callback\"))"))
        assertTrue("回调代理应实现 onAction", s.contains("def onAction(self, event):"))
    }

    @Test
    fun dialog_boundInBaseSpiderAndBindNet() {
        val s = baseSpider()
        assertTrue("基类 self.dialog 应为 DialogAdapter", s.contains("self.dialog = DialogAdapter()"))
        assertFalse("基类 self.dialog 不应再为 None", s.contains("self.dialog = None"))
        val b = bridge()
        assertTrue("bind_net 应给裸类蜘蛛挂 DialogAdapter", b.contains("spider.dialog = DialogAdapter()"))
        assertTrue("蜘蛛自带可调用 dialog 时应不动它", b.contains("if not callable(getattr(spider, \"dialog\", None)):"))
        assertFalse("bind_net 里 dialog 不应再置 None", b.contains("spider.dialog = None"))
        assertTrue("bind_net 签名不应变（Kotlin 侧不用另传 dialog）", b.contains("def bind_net(spider, java_net, java_local, java_js=None, ua_provider=None, streams=None):"))
    }

    @Test
    fun dialog_resultRoundTripAndCancelReturnsNone() {
        val s = baseSpider()
        assertTrue("options 字典应转 JSON 字符串", s.contains("options_json = json.dumps(options, ensure_ascii=False, allow_nan=False)"))
        assertTrue("结果 JSON 应解析成字典回", s.contains("return json.loads(result.toString())"))
        assertTrue("取消（Java null）应回 None", s.contains("if result is None:\n            return None"))
        assertTrue("假后端取消同样回 None", s.contains("if result_json is None:\n                return None"))
    }

    @Test
    fun dialog_callbackEventPatchRoundTrip() {
        val s = baseSpider()
        assertTrue("事件 JSONObject 应转事件字典", s.contains("json.loads(event.toString())"))
        assertTrue("patch 字典应包回 JSONObject", s.contains("return json_cls(json.dumps(patch, ensure_ascii=False, allow_nan=False))"))
        assertTrue("patch 为 None 应回 Java null", s.contains("if patch is None:\n                    return None"))
        assertTrue("patch 非字典应报 TypeError（两条路共用校验）", s.contains("raise TypeError(\"Dialog callback must return a dict or None\")"))
        assertTrue("无 callback 应调单参 show", s.contains("if callback is None:"))
    }

    @Test
    fun dialog_errorsPassThroughUnswallowed() {
        val s = baseSpider()
        assertTrue("options 非字典应报 TypeError", s.contains("raise TypeError(\"Dialog options require a dict\")"))
        assertTrue("callback 不可调用应报 TypeError", s.contains("raise TypeError(\"Dialog callback requires a callable\")"))
        // __call__ 里除类型校验外没有任何 try/except 包住 show() 调用：
        // 超时 / 非法 options / 主线程 / 未安装 setDialog 等 Java 异常
        // 按原样透传，不吞成 None。
        val call = s.substring(s.indexOf("def __call__(self, options, callback=None):"))
        val callBody = call.substring(0, call.indexOf("def _show_native"))
        assertFalse("show 调用路径上不应有吞异常的 except", callBody.contains("except"))
        assertTrue("无 Java 环境应报明确错", s.contains("raise RuntimeError(\"Dialog 需要 Android 运行时"))
    }

    @Test
    fun dialog_javaShowHasMainThreadGuardAndTimeout() {
        // 主线程守卫与 300 秒超时在 G 的 Dialog.java 里；未安装 setDialog
        // 时的 UnsupportedOperationException 在 Runtime.dialog() 里
        // （Dialog.show 调 Runtime.dialog 拿 future，未装时直接以该异常
        // 完成 future——本任务只断言调用链确实走到这两处，不重复实现守卫）。
        val d = readFile(
            "src/main/java/com/github/catvod/utils/Dialog.java",
            "app/src/main/java/com/github/catvod/utils/Dialog.java",
        )
        assertTrue("Dialog.show 主线程应抛 IllegalStateException", d.contains("throw new IllegalStateException(\"Dialog.show requires a worker thread\")"))
        assertTrue("Dialog 超时应抛 TimeoutException", d.contains("throw new TimeoutException"))
        assertTrue("Dialog 超时应为 300 秒", d.contains("TIMEOUT_MS = 300_000L"))
        val runtime = readFile(
            "src/main/java/com/github/catvod/Runtime.java",
            "app/src/main/java/com/github/catvod/Runtime.java",
        )
        assertTrue("Runtime.dialog 未安装时应以 UnsupportedOperationException 完成 future", runtime.contains("UnsupportedOperationException(\"Dialog requires a compatible App\")"))
    }
}
