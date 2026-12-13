"""py 蜘蛛的 Python 基类（v1.0.61，本 App 原创实现）。

接口（方法名、参数、返回数据的形状）遵循 CatVod 蜘蛛协议——与 Java 侧
com.github.catvod.crawler.Spider 同款，也是市面 py 蜘蛛（例如
CatVodSpider 的 Python 范例）所用的那套接口；实现是最小原创版本，
只给方法一个合乎协议的默认行为，不搬任何第三方项目的代码。

市面 py 蜘蛛的写法：`from base.spider import Spider` 后
`class Spider(Spider): ...`，重写需要的方法即可。宿主在实例化后会
把 net / local / js 绑上去（见 pybridge.bind_net）：
- self.net：PyNetAdapter（包着 Java Net），req/json/download/sleep 等；
- self.local：PyLocalAdapter（包着 Java Local），get/set/delete；
- self.js：JsAdapter（包着 Java Js），eval(source, options=None) 返回
  解析后 JSON（v1.0.72 起，不再是 None）；
- self.dialog：v1.0.72 起为 DialogAdapter（PY-2）：调 Java
  com.github.catvod.utils.Dialog.show() 弹原生对话框（常用于蜘蛛要用户
  输入验证码/账号），用法 dialog(options[, callback])。
- self.runtime：多文件模块运行时（v1.0.72 起，PY-3/PY-4），loadSpider /
  loadModule 经它实现；不是经宿主 load() 加载的蜘蛛上它是 None。
"""

import json
from urllib.parse import quote, urlencode


# ---------------------------------------------------------------------------
# v1.0.72 PY-2：self.dialog（DialogAdapter）。
#
# 调用链（与 G 的共享 dialog 通道对接，不自造通道）：
#   蜘蛛调 dialog(options[, callback])
#     → 本适配器把 options 字典转 JSON 字符串，再包成 org.json.JSONObject
#     → com.github.catvod.utils.Dialog.show(options[, callback])
#     → Runtime.dialog(optionsJson, callbackFn)
#     → DialogHost.show(optionsJson, callbackFn) 弹原生 Compose 对话框
#     → 用户选择 → 结果 JSON 回蜘蛛线程。
#
# 形态约定（DialogHost.parseDialogOptions，见 DialogHost.kt）：
# - options：字典；title/message（字符串，默认 ""）、copyable（默认
#   false）、cancelable（默认 true）、qrcode（可选字符串，App 内无二维
#   码库，以文本 + 复制按钮展示）、qrcodeSize（int ≥ 1）、image（base64
#   data:image/...;base64,... URI）、inputs[]（name 非空唯一；type 为
#   text/textarea/phone/number/password/select/multiselect 之一；select/
#   multiselect 要求非空 options[]）、buttons[]（1–3 个，每项 id 非空唯
#   一、label 非空，close 默认 true；close=false 的按钮必须带回调）。
#   无 buttons 字段时默认单个 "ok"/"确定" 按钮。
# - 返回：结果字典 {"button": id, "values": {name: value}}；用户取消
#   返回 None。
# - callback：py 函数时，收事件字典（与结果同形态）、返回 patch 字典
#   （只在 close=false 的按钮上触发；patch 字段全可选：message、qrcode、
#   image（空串表示清除）、values、inputs、buttons、errors、close）。
#   无 callback 时调单参 show(options)，不传回调。
#
# 异常：Java 侧抛出的异常（主线程调的 IllegalStateException、300 秒
# 超时 TimeoutException、未安装 setDialog 的 UnsupportedOperation-
# Exception、形态不对的 IllegalArgumentException）按原样透传，不吞成
# None——蜘蛛要看到真实原因。本适配器只在两处做 Python 侧校验：
# options 不是字典、callback 不可调用时报 TypeError（进 Dialog 之前
# 就拦下，不进 Java）；options 里含 NaN/Infinity 时 json.dumps
# （allow_nan=False）报 ValueError。
#
# 桥接方式：Dialog 是公开无参构造的 Java 类，本适配器在每次调用时经
# Chaquopy jclass 现建一个实例（与 PY-8 getActivity 经 jclass 调
# Runtime.activity() 同款路子，不用 Kotlin 侧另传对象、不改 PyEngine
# 接口）。每次调用一个新实例：show() 返回后该实例已无未完成请求，
# 不用 close()；蜘蛛销毁时也无须额外收尾（进行中的弹窗由 DialogHost
# 的 future 兜底，见 Dialog.TIMEOUT_MS）。
# 回调：Dialog.Callback 是 Java 接口，经 Chaquopy dynamic_proxy 实现
# （与 pybridge 的 NetSocket Listener 同款写法）；onAction 在蜘蛛线程
# 上跑（Dialog.show 内部用 BlockingQueue 泵回调事件），收到的
# JSONObject 先转事件字典再调 py 回调，py 回调返回的 patch 字典再包
# 成 JSONObject 回去，返回 None 时回 Java null（不关框、不改状态）。
# backend 入参：可注入的假后端，供 JVM 单测外的系统 Python 冒烟用；
# 签名 backend(options_json, callback) -> result_json|None，callback
# 收到的是事件字典、返回 patch 字典（与真路径的 py 侧形态一致）。
# 生产路径 backend 恒为 None，不走这条分支。
# ---------------------------------------------------------------------------

_DIALOG_CALLBACK_TYPE = None


def _dialog_callback_class(dynamic_proxy, jclass):
    """Dialog.Callback 的 Chaquopy dynamic_proxy 实现类（惰性建一次，
    与 pybridge._listener_class 同款模式）。onAction 收 JSONObject、
    调 py 回调、把 patch 字典包回 JSONObject；py 回调返回 None 时回
    Java null；py 回调返回非字典时报 TypeError（Dialog.invoke 会把
    它包进 future，show() 侧以原异常抛出）。"""
    global _DIALOG_CALLBACK_TYPE
    if _DIALOG_CALLBACK_TYPE is None:
        base = dynamic_proxy(jclass("com.github.catvod.utils.Dialog$Callback"))
        json_cls = jclass("org.json.JSONObject")

        class DialogCallback(base):
            def __init__(self, callback):
                super().__init__()
                self._callback = callback

            def onAction(self, event):
                patch = self._callback(json.loads(event.toString()))
                if patch is None:
                    return None
                return json_cls(json.dumps(patch, ensure_ascii=False, allow_nan=False))

        _DIALOG_CALLBACK_TYPE = DialogCallback
    return _DIALOG_CALLBACK_TYPE


def _checked_dialog_callback(callback):
    """包一层 py dialog 回调：返回非字典非 None 时报 TypeError。
    假后端路与真 Java 路共用，校验点只此一处。"""

    def checked(event):
        patch = callback(event)
        if patch is not None and not isinstance(patch, dict):
            raise TypeError("Dialog callback must return a dict or None")
        return patch

    return checked


class DialogAdapter:
    """包着 Java com.github.catvod.utils.Dialog 的最小适配器。
    可调用对象：dialog(options[, callback])，见本文件头部的 PY-2 注释。"""

    def __init__(self, backend=None):
        self._backend = backend

    def __call__(self, options, callback=None):
        if not isinstance(options, dict):
            raise TypeError("Dialog options require a dict")
        if callback is not None and not callable(callback):
            raise TypeError("Dialog callback requires a callable")
        if callback is not None:
            # 校验点只此一处：假后端路与真 Java 路共用——py 回调返回非
            # 字典非 None 时报 TypeError（真路径上 Dialog.invoke 会把它
            # 包进 future，show() 侧以原异常抛出）。
            callback = _checked_dialog_callback(callback)
        options_json = json.dumps(options, ensure_ascii=False, allow_nan=False)
        if self._backend is not None:
            result_json = self._backend(options_json, callback)
            if result_json is None:
                return None
            if not isinstance(result_json, str):
                raise TypeError("Dialog backend must return a JSON string or None")
            return json.loads(result_json)
        return self._show_native(options_json, callback)

    def _show_native(self, options_json, callback):
        try:
            from java import dynamic_proxy, jclass
        except Exception as e:
            raise RuntimeError("Dialog 需要 Android 运行时（当前环境拿不到 Java Dialog）") from e
        dialog_cls = jclass("com.github.catvod.utils.Dialog")
        json_cls = jclass("org.json.JSONObject")
        dialog = dialog_cls()
        if callback is None:
            result = dialog.show(json_cls(options_json))
        else:
            callback_cls = _dialog_callback_class(dynamic_proxy, jclass)
            result = dialog.show(json_cls(options_json), callback_cls(callback))
        if result is None:
            return None
        return json.loads(result.toString())


class Spider:
    # 不做单例：同一蜘蛛类被多个站复用时，单例会让 siteKey/net/local
    # 互相覆盖（后绑的站顶掉先绑的）。每站一个新实例。

    def __init__(self):
        self.extend = ""
        self.siteKey = ""
        self.net = None
        self.local = None
        self.js = None
        self.dialog = DialogAdapter()
        # v1.0.72 PY-4：多文件模块运行时（宿主 load() 时设置；不是经
        # load() 加载的蜘蛛上保持 None，loadSpider/loadModule 会报明确错）。
        self.runtime = None
        self._proxy_base = ""

    def init(self, extend=""):
        pass

    def homeContent(self, filter):
        return {"class": []}

    def homeVideoContent(self):
        return {"list": []}

    def categoryContent(self, tid, pg, filter, extend):
        return {"list": []}

    def detailContent(self, ids):
        return {"list": []}

    def searchContent(self, key, quick, pg="1"):
        return {"list": []}

    def playerContent(self, flag, id, vipFlags):
        return {}

    def liveContent(self, url):
        return ""

    def proxy(self, params):
        return [404, "text/plain", ""]

    def isVideoFormat(self, url):
        return False

    def manualVideoCheck(self):
        return False

    def action(self, action):
        return {}

    def danmaku(self, id, emit):
        raise NotImplementedError("Spider does not support live danmaku")

    def destroy(self):
        pass

    def getActivity(self):
        # v1.0.72 PY-8：返回真实 Activity（com.github.catvod.Runtime）。
        # 拿不到时报明确错，不静默返回 None 伪装成功（None 会让蜘蛛后续
        # 调 Activity 方法时报 AttributeError，根因难查）。
        try:
            from java import jclass

            activity = jclass("com.github.catvod.Runtime").activity()
        except Exception as e:
            raise RuntimeError("getActivity 需要 Android 运行时（当前环境拿不到 Activity）") from e
        if activity is None:
            raise RuntimeError("getActivity 暂无可用 Activity（App 未设置或当前 Activity 已销毁）")
        return activity

    def getDependence(self):
        return []

    def loadSpider(self, name):
        # v1.0.72 PY-3：经模块运行时加载兄弟蜘蛛并共享 net/local/js/dialog
        # （与 FongMi loadSpider 同款分工）。无 runtime 时报明确错。
        runtime = getattr(self, "runtime", None)
        if runtime is None:
            raise RuntimeError("loadSpider 需要模块运行时（蜘蛛不是经宿主 load() 加载的）")
        spider = runtime.spider(name)
        for attr in ("net", "local", "js", "dialog"):
            if hasattr(self, attr):
                setattr(spider, attr, getattr(self, attr))
        return spider

    def loadModule(self, name):
        # v1.0.72 PY-3：经模块运行时加载同目录别的 .py 模块（与 FongMi
        # loadModule 同款分工）。无 runtime 时报明确错。
        runtime = getattr(self, "runtime", None)
        if runtime is None:
            raise RuntimeError("loadModule 需要模块运行时（蜘蛛不是经宿主 load() 加载的）")
        return runtime.load_reference(name)

    def proxyUrl(self, params=None, local=True):
        params = {} if params is None else params
        if not isinstance(params, dict) or any(
            not isinstance(key, str) or not isinstance(value, str)
            for key, value in params.items()
        ):
            raise TypeError("Proxy parameters require a dict with string keys and values")
        if "do" in params or "siteKey" in params:
            raise ValueError("Reserved proxy parameter")
        if not self._proxy_base:
            raise RuntimeError("Proxy base URL is not bound")
        query = urlencode({"do": "py", "siteKey": self.siteKey, **params})
        return self._proxy_base + "?" + query

    def getProxyUrl(self, url=None, local=True):
        # 市面 py 蜘蛛的两种写法都认。FongMi 的基类没有这个方法，但很多
        # 蜘蛛在 detailContent 里调 self.getProxyUrl(...) 拼海报/媒体地址
        # （RedTube 自带同名方法，与这里同款语义）；我们基类不提供，裸类
        # 蜘蛛就调不到，直接报 AttributeError。
        # - getProxyUrl() / getProxyUrl(True|False)：返回代理根地址
        #   "<proxy_base>?do=py&siteKey=<key>"，蜘蛛自己再拼
        #   "&type=img&url=...&referer=..."（LocalProxy 按 siteKey 路由到
        #   本蜘蛛的 proxy()，其余参数原样透传；与 proxyUrl 同一条通路）。
        # - getProxyUrl("http://...")：直接返回该地址走代理的完整地址。
        if isinstance(url, bool):
            local, url = url, None
        if not isinstance(local, bool):
            raise TypeError("Proxy local flag requires a boolean")
        if not self._proxy_base:
            raise RuntimeError("Proxy base URL is not bound")
        root = self._proxy_base + "?" + urlencode({"do": "py", "siteKey": self.siteKey})
        if url is None:
            return root
        if not isinstance(url, str):
            raise TypeError("getProxyUrl requires a URL string")
        return root + "&type=media&url=" + quote(url, safe="")

    def danmakuUrl(self, id):
        if not self.siteKey or not id:
            raise ValueError("Danmaku requires a site key and ID")
        return "spider://" + self.siteKey + "/" + str(id)

    def log(self, msg):
        if isinstance(msg, (dict, list)):
            print(json.dumps(msg, ensure_ascii=False))
        else:
            print(str(msg))

    @staticmethod
    def link(name, target):
        if not isinstance(target, dict):
            raise TypeError("link requires a target dict")
        target = json.dumps(target, ensure_ascii=False, separators=(",", ":"), allow_nan=False)
        return "[a=cr:" + target + "/]" + str(name) + "[/a]"

    @staticmethod
    def page(items, pg, limit, total=None):
        pg = max(1, int(pg))
        if isinstance(limit, bool) or not isinstance(limit, int) or limit < 1:
            raise ValueError("page requires a positive limit")
        if total is None:
            total = len(items)
            items = items[(pg - 1) * limit : pg * limit]
        if isinstance(total, bool) or not isinstance(total, int) or total < 0:
            raise ValueError("page requires a nonnegative total")
        return {
            "list": items,
            "page": pg,
            "pagecount": max(1, (total + limit - 1) // limit),
            "limit": limit,
            "total": total,
        }
