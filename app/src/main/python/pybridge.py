"""宿主桥接（v1.0.61，本 App 原创实现）。

Kotlin 侧经 Chaquopy 调这些函数；Python 侧只用标准库 + 宿主传进来的
Java 对象（net / local），不 import 任何 Java 类（import 留在方法内按
需做），所以本文件能在构建机系统 Python 上直接跑冒烟测试。

设计说明（与 FongMi/TV 的 chaquo 模块同款分工、实现自己写）：
- load：执行下载来的 .py 源码，找出其中的蜘蛛类并实例化。
  v1.0.62 鸭子类型（市面 py 蜘蛛大量是裸 `class Spider:`，不继承
  任何基类——py 蜘蛛协议本来就是按方法名鸭子调用的）：优先顺序是
  (a) 继承 base.spider.Spider 的子类；(b) 字面名 Spider 的类，
  不管它继承什么；(c) 定义顺序里第一个带蜘蛛方法（homeContent
  或 categoryContent）的类。三种都找不到才报 TypeError。
  v1.0.72：多文件蜘蛛已支持（_PyModuleRuntime，见该节注释）——入口经
  importlib 走模块运行时加载，getDependence 在 init_spider 里预下载，
  兄弟文件按源 URL/目录相对解析；旧的“非空依赖即抛”分支已取消。
  v1.0.63：实例化后把基类里蜘蛛会调的 helper 方法（getProxyUrl、
  proxyUrl 等）缺失的补挂到实例上——裸类没有继承关系，靠这个才拿得到
  基类方法；蜘蛛自带同名方法的不动它自己的。
- bind_net：把 Java Net / Local / Js 包成 Python 适配器绑到蜘蛛实例上。
  适配器的方法名与 CatVod 协议一致（req/json/download/sleep 等）；
  v1.0.66 起 ws/connect/batch/map/cached/refresh/openStream/stream
  也接上了（按 FongMi net.py 的分工自己写，见 PyNetAdapter）。
  v1.0.72 起 bind_net 还接 js（JsAdapter）、UA 提供方与 streams 桥；
  dialog 接 DialogAdapter（PY-2，见 base/spider.py 的注释）。
  v1.0.61 没做的调了会报明确的 NotImplementedError，不静默假装成功。
- v1.0.66：自动过年龄确认门——表驱动的确认 Cookie（_CONFIRM_COOKIES，
  本版只有 RedTube 一条，实测验证过才进表）；蜘蛛自己的 requests 会话
  每次发请求前按表补 Cookie，诊断摘要里注明是否已带。
- v1.0.67：验证页检出 + 万能同步 Cookie——is_challenge 与 Java 侧
  ChallengeDetector 同一份特征词（见 _CHALLENGE_MARKERS）；会话请求
  撞上验证页时抛 ChallengeError（Kotlin 侧认它走 WebView 验证 +
  同步 Cookie + 自动重试）；每次发请求前先读 VerifiedCookieStore /
  CookieManager 里验证后存下的 Cookie 与 WebView UA（jclass 按需
  import，拿不到就跳过，绝不因补 Cookie 让请求失败）。
- v1.0.63：适配器记下最近一次网络失败（Java 侧异常或 HTTP >= 400），
  Kotlin 侧诊断失败时一并带上——蜘蛛自己吞掉异常时也能看到原因。
- v1.0.68：lxml 输入归一化垫片（_install_lxml_encoding_shim，load()
  里在 exec 蜘蛛源码之前安装）：手机 Chaquopy 内置 lxml 的 libxml2
  较老，拒收 UCS-4LE/UTF-32 输入（报 encoding not supported USC4
  little endian），垫片把 bytes/str 输入先归一化成干净的 utf-8 str
  再交给 lxml，对所有蜘蛛生效，不改任何蜘蛛文件。
- v1.0.68：0 字节诊断区分（recorded_get）：_get 静默返空串时，若本次
  调用里会话层为同一 URL 记了更有信息的记录（异常 / HTTP 状态，含
  空 200），保留那条记录并注明“_get 返回空串”，不再让光秃秃的
  0 字节记录把它覆盖掉；会话层什么都没记时才写空体记录。
- v1.0.68：验证门钩子全覆盖（_wrap_fetch_recording /
  _patched_session_request / _invoke_guarded，见该节注释）：蜘蛛实例上
  所有 requests.Session 都包上（不认属性名），蜘蛛方法调用期间再按类级
  包住 requests.Session.request（方法内新建的会话与模块级 requests.get
  同样覆盖）；检测到验证页时先记蜘蛛级标记再抛 ChallengeError，蜘蛛
  自写 fetch 把异常吞掉时由 invoke_* 出口补抛；同步来的 WebView UA 在
  kwargs 层强制（蜘蛛自带 headers 盖不掉）。三项都是共享层通用机制，
  对所有 py 蜘蛛生效，不改任何蜘蛛文件、不认站名/域名。
- v1.0.71 S6：socket.getaddrinfo → AppDns（见该节注释）——蜘蛛自有
  requests 会话的解析收敛到宿主 DNS（只换解析，不动建连/TLS/HTTP）。
- v1.0.72 PY-3/PY-4：多文件蜘蛛（_PyModuleRuntime，见该节注释）——
  getDependence 预下载、兄弟文件按源 URL/目录相对解析、sys.meta_path
  finder、包与相对 import、循环加载；loadSpider/loadModule 接真实实现
  并共享 net/local/js/dialog；load() 取消“非空依赖即抛”的分支；每站
  唯一命名空间 _ayu_py_<uuid> 隔离；兄弟文件绝不覆盖已装模块（base 等
  系统模块名优先走正常 import）。self.runtime 随之提供（PY-4）。
- v1.0.72 PY-1：self.js（JsAdapter，见该节注释）——把 Java Js.eval 包成
  eval(source, options=None) 返回解析后 JSON；bind_net 增加 js 入参。
- v1.0.72 PY-5/PY-6：net.cachedText（返回原始文本，cached 改为包它一层
  json.loads）；stream(url) 返回 dict {code, headers, contentType,
  stream}（stream 键仍是 _StreamChunks，兼容现行迭代器形态，另补 read）；
  StreamAdapter.read 读到末尾返回 None（与 FongMi 一致）；字节可迭代体
  走 Java 侧 _streams 桥（_StreamBody，Kotlin 侧见 PySpider.PyStreams）。
- v1.0.72 PY-7/PY-8：net.getUserAgent 不再硬编码空串，Kotlin 侧传入真实
  WebView UA 提供方（无提供方时回 ""，与 FongMi 同款）；base/spider.py
  的 getActivity 返回真实 Activity，拿不到时报明确错（见基类注释）。
- v1.0.72 PY-2：self.dialog 已接 DialogAdapter（base/spider.py）——
  经 Chaquopy 调 Java com.github.catvod.utils.Dialog.show；裸类蜘蛛
  在 bind_net 里同样挂上（蜘蛛自带可调用的 dialog 时不动它）。
- invoke_*：按返回类型分三种（JSON / bool / str），Kotlin 侧拿到的
  都是确定类型；Python 异常原样抛给 Kotlin，由 Kotlin 侧包进诊断链。
"""

import builtins
import hashlib
import importlib
import ipaddress
import json
import os
import re
import socket
import sys
import threading
import types
import uuid
from importlib.machinery import ModuleSpec
from threading import Lock
from urllib.parse import urljoin, urlparse, urlsplit

from base.spider import DialogAdapter, Spider as BaseSpider

# 基类里蜘蛛会调的 helper：裸类实例化后缺失的补挂上去（见
# _attach_base_helpers）。内容方法缺失时也挂基类默认实现（协议默认
# 行为：返回空分类/空列表），不报 AttributeError。
_BASE_HELPERS = (
    "getProxyUrl", "proxyUrl", "danmakuUrl", "log", "getActivity",
    "getDependence", "loadSpider", "loadModule", "init", "destroy",
    "homeContent", "homeVideoContent", "categoryContent", "detailContent",
    "searchContent", "playerContent", "liveContent", "proxy",
    "isVideoFormat", "manualVideoCheck", "action", "danmaku",
)
# @staticmethod 的两个：直接挂函数本身，不要绑 self。
_BASE_STATICS = ("link", "page")

# 最近一次网络失败（按蜘蛛实例 id 记）：PyNetAdapter 在 req/json/
# download 的 Java 调用抛错、或 req 返回 HTTP >= 400 时写；蜘蛛自己
# 把异常吞掉时，Kotlin 侧仍可经 last_net_error 看到原因。只记最新一条。
_NET_ERRORS: dict = {}

# v1.0.72 PY-6：Java 侧 streams 桥（Kotlin PyStreams），按蜘蛛实例 id 记
# （bind_net 里登记，destroy_spider 里关掉）。
_PY_STREAMS: dict = {}


def _record_net_error(spider_id, text):
    _NET_ERRORS[spider_id] = text


# v1.0.66：最近一次取数记录（按蜘蛛实例 id 记，只记最新一条）。
# 蜘蛛自己的 requests 会话 / _get 失败时静默返空串，Kotlin 侧完全看不
# 见拿回了什么——包一层只读记录器记下来（方法、URL、HTTP 状态、字节数、
# 是否含 age_disclaimer；不记响应片段，避免把页面内容/令牌写进诊断），
# 不改任何请求行为。
_FETCH_INFO: dict = {}
# v1.0.68：取数记录的写入序号（按蜘蛛实例 id 记，每次 _record_fetch
# +1）。recorded_get 靠它判断“本次 _get 调用里会话层是否新写了记录”
# ——只比文本会误判（两次相同的失败记出来的文本一模一样）。
_FETCH_SEQ: dict = {}


def _record_fetch(spider_id, text):
    _FETCH_INFO[spider_id] = text
    _FETCH_SEQ[spider_id] = _FETCH_SEQ.get(spider_id, 0) + 1


# ---------------------------------------------------------------------------
# v1.0.68：lxml 输入归一化垫片（共享层通用机制，对所有 py 蜘蛛生效）
#
# 背景：某 py 站在 homeContent 报 XMLSyntaxError: encoding not supported
# USC4 little endian。libxml2 把 UTF-32LE 叫作“USC4 little endian”，输入
# 字节 sniff 成 UCS-4LE（FF FE 00 00 BOM 或 3C 00 00 00 形态）时报
# encoding not supported；手机 Chaquopy 内置 lxml 的 libxml2 较老、拒收
# UCS-4LE，而构建机 lxml 5.3.0 解析 UTF-32LE/UTF-16 是正常的——手机侧
# 的失败在构建机上复现不了（见冒烟脚本 /tmp/pybridge_smoke68.py 的
# 复现段）。本站内已有同类防御的旁证（只读参考，未改蜘蛛文件）：
# huangguo.py 的 _ensure_str 剥 UTF-32/UTF-16 BOM 再解成 str，
# xigua51.py 的 _doc 注明 Chaquopy 老版内置 lxml 走 Unicode 路径会
# mishandle、须转 bytes 显式 utf-8。
#
# 做法：在 load() 里 exec 蜘蛛源码之前，把 lxml.etree.HTML / fromstring /
# XML 与 lxml.html.fromstring / document_fromstring /
# fragment_fromstring 六个入口包一层：先把文档归一化成干净的 utf-8 str
# 再调原函数。etree.parse / lxml.html.parse 不包（第一参数可能是文件
# 路径字符串，按文档解会 corrupt）。
#
# 覆盖前提：所有蜘蛛都用模块属性查找（from lxml import etree 后
# etree.HTML(...)），垫片改的是模块属性，调用时才查，蜘蛛拿到的是包装
# 后的入口；垫片在 load() 内、蜘蛛 import 之前安装，所以蜘蛛代码里
# from lxml.etree import HTML 这类在模块顶层绑定的写法同样拿到包装后
# 的函数。唯一的例外是某处在 load() 之前就缓存了原函数引用——蜘蛛代码
# 只在 load() 的 exec 里执行，不可能发生；宿主自己的其他代码若在
# load() 之前抓过引用，那一处不在覆盖内。
# ---------------------------------------------------------------------------

_LXML_SHIM_INSTALLED = False


def _normalize_lxml_doc(doc):
    """把 lxml 的文档输入归一化成干净的 str（只动第一个参数）。
    bytes/bytearray：先剥 UTF-32/UTF-16 BOM 按 BOM 解码；无 BOM 时
    sniff UTF-32LE/UTF-16LE 形态（3C 00 00 00 / 3C 00，即 libxml2
    判 UCS-4LE 的那两种形态），再试 utf-8、失败回退 gbk
    （errors="ignore"）；解完去掉残留的 \x00（UTF-32LE/UTF-16LE
    字节被误当 utf-8 解会得到夹 \x00 的串，去 \x00 能恢复 ASCII 文本）
    与开头的 \ufeff。str 输入同样去 \x00 与开头 \ufeff，并去掉 XML
    声明里的 encoding 属性（str 带 encoding 声明时 lxml 会直接报
    "Unicode strings with encoding declaration are not supported"，
    归一化本身不能把原来能过的输入搞坏）。其他类型（文件对象等）
    原样放过。"""
    if isinstance(doc, (bytes, bytearray)):
        data = bytes(doc)
        if data.startswith(b"\xff\xfe\x00\x00"):
            text = data[4:].decode("utf-32-le", "replace")
        elif data.startswith(b"\x00\x00\xfe\xff"):
            text = data[4:].decode("utf-32-be", "replace")
        elif data.startswith(b"\xff\xfe"):
            text = data[2:].decode("utf-16-le", "replace")
        elif data.startswith(b"\xfe\xff"):
            text = data[2:].decode("utf-16-be", "replace")
        elif data.startswith(b"<\x00\x00\x00"):
            text = data.decode("utf-32-le", "replace")
        elif data.startswith(b"<\x00"):
            text = data.decode("utf-16-le", "replace")
        else:
            try:
                text = data.decode("utf-8")
            except UnicodeDecodeError:
                text = data.decode("gbk", "ignore")
        return _strip_lxml_encoding_decl(text.replace("\x00", "").lstrip("\ufeff"))
    if isinstance(doc, str):
        return _strip_lxml_encoding_decl(doc.replace("\x00", "").lstrip("\ufeff"))
    return doc


def _strip_lxml_encoding_decl(text):
    """去掉 str 开头 XML 声明里的 encoding 属性（只动声明本身，其余
    原样保留）。不是 XML 声明时原样返回。"""
    if not text.startswith("<?xml"):
        return text
    end = text.find("?>")
    if end < 0:
        return text
    head, tail = text[: end + 2], text[end + 2 :]
    head = re.sub(r"\s+encoding\s*=\s*\"[^\"]*\"|\s+encoding\s*=\s*'[^']*'",
                  "", head, count=1)
    return head + tail


def _install_lxml_encoding_shim():
    """安装 lxml 输入归一化垫片（幂等：全局标记位 + 包装器上的
    _ayu_lxml_shim 标记，双重防重复包装）。lxml 未安装时静默跳过，
    不影响 load()。只包装文档解析入口，不动 parse。"""
    global _LXML_SHIM_INSTALLED
    if _LXML_SHIM_INSTALLED:
        return
    try:
        import lxml.etree as _etree
    except Exception:
        return
    try:
        import lxml.html as _lxml_html
    except Exception:
        _lxml_html = None

    def _wrap(fn):
        def wrapped(doc, *args, **kwargs):
            return fn(_normalize_lxml_doc(doc), *args, **kwargs)

        wrapped._ayu_lxml_shim = True
        return wrapped

    try:
        for name in ("HTML", "fromstring", "XML"):
            orig = getattr(_etree, name, None)
            if callable(orig) and not getattr(orig, "_ayu_lxml_shim", False):
                setattr(_etree, name, _wrap(orig))
        if _lxml_html is not None:
            for name in ("fromstring", "document_fromstring", "fragment_fromstring"):
                orig = getattr(_lxml_html, name, None)
                if callable(orig) and not getattr(orig, "_ayu_lxml_shim", False):
                    setattr(_lxml_html, name, _wrap(orig))
    except Exception:
        pass
    _LXML_SHIM_INSTALLED = True


def _session_record_for_url(record, url):
    """record 是不是会话层为同一 URL 记的、带状态/异常的记录（比光秃秃
    的 _get 空体记录更有信息）：含“→ 异常”或“HTTP <状态>”且 URL 一致
    （" <url> → " 精确匹配，防子串误认）。空 200 也算（HTTP 200，
    0 字节），与“被吞掉”（会话层无记录）区分开；_get 自己的记录
    status 为 None，从不含 "HTTP "，不会被误认。"""
    if not record or not url or url == "?":
        return False
    if (" %s → " % url) not in record:
        return False
    if " → 异常 " in record:
        return True
    return re.search(r"HTTP \d+", record) is not None


# v1.0.66：自动过年龄确认门——表驱动的确认 Cookie。只放实测验证过的条目；
# 其他站等机制验证后再加，不要猜 Cookie 名、不要按站打补丁。
# 本版只有 RedTube 一条：首页内嵌 JS 写明
# age_disclaimer.cookie_name = "showAgeDisclaimer"，点同意后种下
# showAgeDisclaimer=1（构建机 curl 首页原样页面实测钉死）。
# 键：域名后缀（含前导点）；值：(Cookie 名, Cookie 值)。
_CONFIRM_COOKIES = {
    ".redtube.com": ("showAgeDisclaimer", "1"),
}


# v1.0.67：验证页特征词（与 Java 侧 ChallengeDetector.MARKERS 同一份
# 列表，两边改动须同步；匹配时统一转小写）。
_CHALLENGE_MARKERS = (
    "challenges.cloudflare.com",
    "/cdn-cgi/challenge-platform/",
    "cf-challenge",
    "cf_turnstile",
    "turnstile",
    "verify you are human",
    "just a moment",
    "checking your browser",
    "attention required",
    "hcaptcha",
    "recaptcha",
    "captcha",
)


class ChallengeError(Exception):
    """蜘蛛请求撞上验证页的信号异常（Kotlin 侧认它走 WebView 验证 +
    同步 Cookie + 自动重试）。message 格式固定：
    CHALLENGE_REQUIRED url=<url> status=<n> markers=<m1,m2>
    只含 URL、状态码与特征词名，不含响应体、不含 Cookie 值。"""

    def __init__(self, url, status, markers):
        self.url = url or ""
        self.status = status
        self.markers = list(markers or [])
        super().__init__(
            "CHALLENGE_REQUIRED url=%s status=%s markers=%s"
            % (self.url, self.status, ",".join(self.markers))
        )


def _challenge_markers(status, headers, text):
    """命中的特征词（按 _CHALLENGE_MARKERS 顺序，最多 3 个）。"""
    found = []
    if headers is not None:
        try:
            items = headers.items() if hasattr(headers, "items") else []
            for key, value in items:
                if key is not None and str(key).lower() == "cf-mitigated":
                    vals = value if isinstance(value, (list, tuple)) else [value]
                    for v in vals:
                        if v is not None and str(v).lower() == "challenge":
                            return ["cf-mitigated: challenge"]
        except Exception:
            pass
    lower = (text or "").lower()
    for marker in _CHALLENGE_MARKERS:
        if marker in lower:
            found.append(marker)
    if not found:
        return []
    if "/cdn-cgi/challenge-platform/" in found:
        return found[:3]
    if status in (403, 503):
        return found[:3]
    return []


def is_challenge(status, headers, text):
    """该响应是不是验证页（纯函数，可单测；规则见 _challenge_markers）。"""
    return bool(_challenge_markers(status, headers, text))


def is_challenge_body_only(text):
    """仅按响应体判（_get 那路没有状态码时用）：只认挑战平台表单与
    challenges.cloudflare.com 两个确证特征。"""
    lower = (text or "").lower()
    return "/cdn-cgi/challenge-platform/" in lower or "challenges.cloudflare.com" in lower


# v1.0.67：VerifiedCookieStore / CookieManager 的 jclass 惰性缓存
# （系统 Python 冒烟时没有 java 模块，import 失败即返回 None）。
_JAVA_STORE_CLASS = None
_JAVA_STORE_TRIED = False
_JAVA_COOKIE_MGR_CLASS = None
_JAVA_COOKIE_MGR_TRIED = False


def _java_store_class():
    global _JAVA_STORE_CLASS, _JAVA_STORE_TRIED
    if not _JAVA_STORE_TRIED:
        _JAVA_STORE_TRIED = True
        try:
            from java import jclass

            _JAVA_STORE_CLASS = jclass("com.github.catvod.net.VerifiedCookieStore")
        except Exception:
            _JAVA_STORE_CLASS = None
    return _JAVA_STORE_CLASS


def _java_cookie_manager():
    global _JAVA_COOKIE_MGR_CLASS, _JAVA_COOKIE_MGR_TRIED
    if not _JAVA_COOKIE_MGR_TRIED:
        _JAVA_COOKIE_MGR_TRIED = True
        try:
            from java import jclass

            _JAVA_COOKIE_MGR_CLASS = jclass("android.webkit.CookieManager")
        except Exception:
            _JAVA_COOKIE_MGR_CLASS = None
    return _JAVA_COOKIE_MGR_CLASS


def _cookie_domain_for_url(url):
    """给同步 Cookie 用的 domain（带前导点，覆盖该域及子域）：host 有
    3 段以上时去一级子域（如 www.example.com → .example.com），
    2 段时直接加前导点。co.uk 这类双段后缀下近似处理，至多该站
    的 Cookie 不共享到兄弟子域，不会错发到别的站。"""
    try:
        host = (urlparse(url).hostname or "").lower()
    except Exception:
        return None
    if not host or "." not in host:
        return None
    parts = host.split(".")
    if len(parts) > 2:
        return "." + ".".join(parts[1:])
    return "." + host


def _synced_for_url(url):
    """验证后存下的同步 Cookie 与 WebView UA（只读，不改请求）。
    先读 VerifiedCookieStore（持久化记录），没有再读 CookieManager
    （WebView 现场值）；任一环节拿不到就返回 (None, None)，绝不抛错。
    返回 (cookie_header_or_None, ua_or_None)，值本身不进任何诊断。"""
    cookie = None
    ua = None
    try:
        cls = _java_store_class()
        if cls is not None:
            cookie = cls.cookieFor(url)
            ua = cls.userAgentFor(url)
    except Exception:
        cookie = None
        ua = None
    if cookie is None:
        try:
            mgr_cls = _java_cookie_manager()
            if mgr_cls is not None:
                mgr = mgr_cls.getInstance()
                value = mgr.getCookie(url)
                if isinstance(value, str) and value:
                    cookie = value
        except Exception:
            pass
    if cookie is not None and not isinstance(cookie, str):
        cookie = None
    if ua is not None and not isinstance(ua, str):
        ua = None
    return (cookie, ua)


def _apply_synced(session, url, synced=None):
    """发请求前把同步 Cookie 写进会话 jar、UA 写进会话头。
    synced：预读的 (cookie, ua)，不传时自己读 _synced_for_url（一次请求
    只读一次 store，见 _run_recorded_request）。
    返回 True 表示本次带上了同步 Cookie（诊断只写“已带”，不写值）；
    会话没有 cookies/headers 属性、写失败时一律吞掉返回 False。
    注意：会话头 UA 只在带上了同步 Cookie 时写（旧行为）；UA 强制本身
    走 kwargs 层（见 _force_webview_ua），不受这条限制——store 里可能
    只有 UA 没有 Cookie（noteClearance 那路只记 UA）。"""
    cookie, ua = synced if synced is not None else _synced_for_url(url)
    if cookie is None:
        return False
    applied = False
    try:
        domain = _cookie_domain_for_url(url)
        cookies = getattr(session, "cookies", None)
        setter = getattr(cookies, "set", None) if cookies is not None else None
        if callable(setter):
            for part in str(cookie).split(";"):
                piece = part.strip()
                if piece and "=" in piece:
                    name, value = piece.split("=", 1)
                    setter(name.strip(), value.strip(), domain=domain, path="/")
                    applied = True
    except Exception:
        applied = False
    if applied and ua:
        try:
            headers = getattr(session, "headers", None)
            if headers is not None:
                headers["User-Agent"] = ua
        except Exception:
            pass
    return applied


def _confirm_cookie_for_url(url):
    """目标 URL 命中的确认 Cookie 表条目，无命中返回 None。
    命中条件：host 等于去掉前导点的域名，或以带点的后缀结尾。"""
    try:
        host = (urlparse(url).hostname or "").lower()
    except Exception:
        return None
    if not host:
        return None
    for suffix, (name, value) in _CONFIRM_COOKIES.items():
        domain = suffix[1:]
        if host == domain or host.endswith(suffix):
            return (suffix, name, value)
    return None


def _apply_confirm_cookie(session, url):
    """请求前把命中的确认 Cookie 写进 session 的 cookie jar。
    返回 (名, 值, 是否已写进 jar)，无命中返回 None；session 没有
    cookies 属性、没有 set 方法、写失败时一律吞掉返回未带——绝不能
    因为补 Cookie 让请求本身失败。"""
    entry = _confirm_cookie_for_url(url)
    if entry is None:
        return None
    suffix, name, value = entry
    applied = False
    try:
        cookies = getattr(session, "cookies", None)
        setter = getattr(cookies, "set", None) if cookies is not None else None
        if callable(setter):
            setter(name, value, domain=suffix, path="/")
            applied = True
    except Exception:
        applied = False
    return (name, value, applied)


def _confirm_cookie_note(confirm):
    """确认 Cookie 的诊断片段：无命中返回 ""；命中则注明是否已带。
    只出现表里的公开常量名与值，不写其他 Cookie。"""
    if confirm is None:
        return ""
    name, value, applied = confirm
    # 诊断只记 Cookie 名，不记值（值可能是会话令牌）。
    return "；确认Cookie: %s（%s）" % (name, "已自动带" if applied else "写 jar 失败，未带")


def _body_text(resp):
    text = getattr(resp, "text", None)
    if isinstance(text, str):
        return text
    content = getattr(resp, "content", None)
    if isinstance(content, (bytes, bytearray)):
        return bytes(content).decode("utf-8", "replace")
    return ""


def _summarize_fetch(method, url, status, text, confirm_cookie=None):
    """confirm_cookie：_apply_confirm_cookie 的返回值
    (名, 值, 是否已写进 jar)，已带时摘要里加一行确认 Cookie。"""
    if text is None:
        text = ""
    if not isinstance(text, str):
        try:
            text = bytes(text).decode("utf-8", "replace")
        except Exception:
            text = ""
    status_part = ("HTTP %s，" % status) if status is not None else ""
    gate = "含 age_disclaimer（可能是年龄确认页）" if "age_disclaimer" in text else "不含 age_disclaimer"
    summary = "%s %s → %s%d 字节，%s" % (method, url, status_part, len(text), gate)
    summary += _confirm_cookie_note(confirm_cookie)
    return summary


# ---------------------------------------------------------------------------
# v1.0.68：验证门钩子全覆盖（共享层通用机制，对所有 py 蜘蛛生效）
#
# 背景：1.0.67 的检测只包 spider.session（属性名就叫 session）与
# spider._get；某蜘蛛用 self.sess + 自写 fetch()（try/except 返回 None）
# 时两个钩子都挂不上，验证页被静默吞掉、列表 0 条，WebView 验证弹不出来。
# 以下三项补在共享层，不改任何蜘蛛文件、不认站名/域名：
#
# ① 全 Session 包装（_wrap_fetch_recording + _patched_session_request）：
#    实例层：扫描蜘蛛实例的全部属性，找出所有 requests.Session 逐个包装
#    （不认属性名，sess/s/别的都算；幂等标记 _fetch_recorded）。
#    类级：蜘蛛方法调用期间（invoke_*，见 _invoke_guarded）按类级包住
#    requests.Session.request，调用结束恢复；方法内每次新建的 Session、
#    模块级 requests.get（内部新建 Session().request()）同样覆盖。
#    选类级而不用“只扫实例属性”的原因：实例扫描漏掉方法内新建的会话，
#    类级是唯一能覆盖所有经 requests 发出的请求的办法。
#    副作用边界：类级包装只在 invoke_* 调用期间装上（引用计数 + 锁，
#    归零即拆）；包装函数先查线程本地变量 _CALL_SPIDER——当前线程不在
#    蜘蛛方法调用里时原样调原始函数，不记录、不检测，宿主自己的其他
#    requests 调用不受影响；已包过实例的会话走实例属性（盖住类属性），
#    不会一次请求记两次。init_spider 不装类级包装（init 不在 ChallengeGate
#    路径上，且 _wrap_fetch_recording 的原函数抓取须在类级包装未激活时做，
#    见 _wrap_session_request 的解包护栏）。
#    未覆盖：直接调 Session.send(prepared_request) 的写法绕过
#    Session.request，不走这套钩子（蜘蛛极少这么写，见已知限制）。
#    实例扫描的边界：只看实例属性的直接值，嵌在 dict/list 等容器里的
#    会话扫不到——那类会话在 invoke_* 期间由类级包装兜底。
#
# ② 蜘蛛级“撞上验证”标记 + 方法出口补抛（_CHALLENGE_HIT /
#    _note_challenge_hit / _invoke_guarded）：检测点撞上验证页时，先在
#    蜘蛛级记下（URL、状态码、特征词），再按原路抛 ChallengeError；蜘蛛
#    自写 fetch 把异常吞掉时，invoke_* 出口检查标记、补抛一个同文案的
#    ChallengeError（"CHALLENGE_REQUIRED url=... status=... markers=..."，
#    与原检测点一致）。标记在每次 invoke_* 开始时清零、结束时取走，不污染
#    后续无关调用；ChallengeError 本身原样抛（标记已清）；Kotlin 侧
#    ChallengeGate 验证通过后重试整个方法，重试开始时标记已清零、带上同步
#    Cookie 的请求不再撞验证页，不会死循环。与 v1.0.66 的确认 Cookie 表
#    （_CONFIRM_COOKIES）不冲突：那是请求前注入，标记只记检测结果。
#    边界：蜘蛛在同一次调用里撞上验证后自己恢复成功（又发出成功请求并
#    返回正常结果）时，出口仍会补抛、触发一次本可避免的验证（见已知限制）。
#
# ③ kwargs 层强制 WebView UA（_force_webview_ua）：被包装的
#    Session.request 发请求时，在 kwargs 层把 User-Agent 写成同步来的
#    WebView UA（蜘蛛自带的其他 header 原样保留）；UA 来源与旧路相同，
#    即 _synced_for_url（VerifiedCookieStore.userAgentFor，验证通过时由
#    Kotlin 侧 ChallengeVerifier.saveVerified 存入；有 UA 无 Cookie 的
#    记录也能读到，见 VerifiedCookieStore.noteClearance）——pybridge 侧
#    本来就拿得到，不需要 Kotlin 侧另传 setter。无 UA 可用时不强制、不炸；
#    只强制 UA 一个头，不动其他 header、不动 Cookie（Cookie 仍走
#    _apply_synced 的 jar 注入）。
# ---------------------------------------------------------------------------

# v1.0.68：本次蜘蛛方法调用里撞上验证页的记录（按蜘蛛实例 id 记）。
# 值是 (url, status, markers 元组)，见 _note_challenge_hit。
_CHALLENGE_HIT: dict = {}

# v1.0.68：类级 Session.request 包装的原始函数与安装深度（见
# _patched_session_request）。当前正在跑的蜘蛛记在线程本地变量里。
_SESSION_REQUEST_ORIG = None
_SESSION_PATCH_DEPTH = 0
_SESSION_PATCH_LOCK = Lock()
_CALL_SPIDER = threading.local()


def _note_challenge_hit(spider, url, status, markers):
    """记下本次调用撞上验证页（检测点先记再抛；蜘蛛把异常吞掉时
    invoke_* 出口凭这条记录补抛）。"""
    try:
        _CHALLENGE_HIT[id(spider)] = (url or "", status, tuple(markers or []))
    except Exception:
        pass


def _take_challenge_hit(spider):
    """取走并清掉本次调用的验证标记（无则返回 None）。"""
    try:
        return _CHALLENGE_HIT.pop(id(spider), None)
    except Exception:
        return None


def last_challenge_hit(spider):
    """本次调用里撞上的验证页（无则返回 ""）：格式与 ChallengeError 的
    message 一致（只含 URL、状态码与特征词名），供 Kotlin 诊断用。"""
    hit = _CHALLENGE_HIT.get(id(spider))
    if hit is None:
        return ""
    url, status, markers = hit
    return "CHALLENGE_REQUIRED url=%s status=%s markers=%s" % (url, status, ",".join(markers))


def _force_webview_ua(args, kwargs, ua):
    """把 WebView UA 强制写进本次请求的 headers（kwargs 层）。
    只动 User-Agent 一个头：蜘蛛自带的其他 header 原样保留；已有的 UA
    （不论大小写）先去掉再写，避免一张请求里出现两个 UA。headers 在位置
    参数里时（Session.request 的第 5 个位置参数）同样处理；ua 为空或非
    str 时原样返回，不强制、不炸。复制一份 headers 再改，不动蜘蛛传进来
    的原 dict。返回 (args, kwargs)。"""
    if not ua or not isinstance(ua, str):
        return args, kwargs
    args = list(args)
    kwargs = dict(kwargs)
    headers = None
    headers_in_args = False
    if "headers" in kwargs:
        headers = kwargs.get("headers")
    elif len(args) >= 5:
        headers = args[4]
        headers_in_args = True
    merged = {}
    try:
        if headers is not None:
            merged.update(headers)
    except Exception:
        merged = {}
    for key in [k for k in list(merged) if isinstance(k, str) and k.lower() == "user-agent"]:
        del merged[key]
    merged["User-Agent"] = ua
    if headers_in_args:
        args[4] = merged
    else:
        kwargs["headers"] = merged
    return tuple(args), kwargs


def _run_recorded_request(session, spider, orig_fn, args, kwargs):
    """会话请求的共享记录/检测/注入逻辑（实例包装与类级包装共用；
    orig_fn 是已绑到 session 上的原始 request 调用）。
    顺序：确认 Cookie → 同步 Cookie（本次请求只读一次 store）→
    kwargs 层强制 WebView UA → 发请求 → 记取数结果 → 撞验证页先记
    蜘蛛级标记再抛 ChallengeError。注入/记录环节各自吞错，不影响请求本身。"""
    sid = id(spider)
    method = args[0] if len(args) > 0 else kwargs.get("method", "?")
    url = args[1] if len(args) > 1 else kwargs.get("url", "?")
    # requests 默认 timeout：蜘蛛没传（或传 None=无限等）时补 30 秒，
    # 不让一条挂死的连接拖住蜘蛛调用线程。timeout 是
    # Session.request 的第 9 个位置参数。
    if kwargs.get("timeout") is None and len(args) < 9:
        kwargs = dict(kwargs)
        kwargs["timeout"] = 30
    # stream=True 时绝不读 body（读 .text 会把整条流下载完，
    # 流式下载/播放地址探测全被拖死）；只记状态与响应头。
    streaming = bool(kwargs.get("stream")) or (len(args) > 12 and bool(args[12]))
    confirm = _apply_confirm_cookie(session, url)
    synced = _synced_for_url(url)
    synced_applied = _apply_synced(session, url, synced=synced)
    args, kwargs = _force_webview_ua(args, kwargs, synced[1])
    try:
        resp = orig_fn(*args, **kwargs)
    except Exception as e:
        _record_fetch(sid, "%s %s → 异常 %s: %s%s%s" % (method, url, type(e).__name__, e, _confirm_cookie_note(confirm), "；同步Cookie: 已带" if synced_applied else ""))
        raise
    status = getattr(resp, "status_code", None)
    headers = getattr(resp, "headers", None)
    if streaming:
        length = ""
        try:
            length = (headers or {}).get("Content-Length", "") or ""
        except Exception:
            length = ""
        _record_fetch(sid, "%s %s → HTTP %s，stream（未读 body%s）%s%s" % (
            method, url, status,
            ("，Content-Length " + str(length)) if length else "",
            _confirm_cookie_note(confirm),
            "；同步Cookie: 已带" if synced_applied else ""))
        # 流式响应只按状态/响应头判验证（不读 body 就没有正文特征）。
        markers = _challenge_markers(status, headers, "")
        if markers:
            _note_challenge_hit(spider, url, status, markers)
            raise ChallengeError(url, status, markers)
        return resp
    text = _body_text(resp)
    _record_fetch(sid, _summarize_fetch(method, url, status, text, confirm) + ("；同步Cookie: 已带" if synced_applied else ""))
    # v1.0.67：撞上验证页时抛 ChallengeError（Kotlin 侧认它走 WebView
    # 验证 + 同步 Cookie + 自动重试），不要把验证页当正常空列表静默返回；
    # v1.0.68：抛之前先记蜘蛛级标记——蜘蛛自写 fetch 把异常吞掉时，
    # invoke_* 出口凭标记补抛。
    markers = _challenge_markers(status, headers, text)
    if markers:
        _note_challenge_hit(spider, url, status, markers)
        raise ChallengeError(url, status, markers)
    return resp


def _is_requests_session(obj):
    """obj 是不是 requests.Session（不认属性名，只认类型；requests 未装
    时退回鸭子类型：有 request 方法、cookies.set 与 headers）。"""
    if obj is None:
        return False
    try:
        import requests

        if isinstance(obj, requests.Session):
            return True
    except Exception:
        pass
    try:
        if not callable(getattr(obj, "request", None)):
            return False
        cookies = getattr(obj, "cookies", None)
        if not callable(getattr(cookies, "set", None)):
            return False
        return getattr(obj, "headers", None) is not None
    except Exception:
        return False


def _iter_spider_sessions(spider):
    """蜘蛛实例上现有的全部 requests.Session（不认属性名：session、
    sess、s 或别的都算；去重）。vars() 拿不到时（__slots__ 等）只看
    spider.session。嵌在 dict/list 等容器里的会话扫不到，那类会话在
    invoke_* 期间由类级包装兜底。"""
    seen = set()
    found = []
    try:
        attrs = vars(spider)
    except Exception:
        attrs = {}
    candidates = list(attrs.values())
    try:
        candidates.append(getattr(spider, "session", None))
    except Exception:
        pass
    for obj in candidates:
        if obj is None or id(obj) in seen:
            continue
        if _is_requests_session(obj):
            seen.add(id(obj))
            found.append(obj)
    return found


def _wrap_session_request(session, spider):
    """给一个会话实例包上记录/检测（幂等：_fetch_recorded 标记）。
    orig 取自实例/类属性；若当前正挂着类级包装（见 _patched_session_request），
    先解到它存的原始函数再绑，避免实例包装套住类包装、一次请求记两次。"""
    if getattr(session, "_fetch_recorded", False):
        return
    request = getattr(session, "request", None)
    while callable(request) and getattr(request, "_ayu_class_patched", False):
        request = getattr(request, "_ayu_orig", None)
    if not callable(request):
        return
    if getattr(request, "__self__", None) is session:
        orig_request = request
    else:
        try:
            orig_request = types.MethodType(request, session)
        except Exception:
            return

    def recorded_request(*args, **kwargs):
        return _run_recorded_request(session, spider, orig_request, args, kwargs)

    try:
        session.request = recorded_request
        session._fetch_recorded = True
    except Exception:
        pass


def _class_request(self, *args, **kwargs):
    """类级包装的 requests.Session.request（只在 invoke_* 调用期间装上，
    见 _patched_session_request）。当前线程不在蜘蛛方法调用里时（线程本地
    变量未设）原样调原始函数，不记录、不检测。"""
    spider = getattr(_CALL_SPIDER, "spider", None)
    if spider is None:
        return _SESSION_REQUEST_ORIG(self, *args, **kwargs)
    return _run_recorded_request(
        self, spider, lambda *a, **k: _SESSION_REQUEST_ORIG(self, *a, **k), args, kwargs)


class _patched_session_request:
    """在蜘蛛方法调用期间按类级包住 requests.Session.request（上下文管理
    器，可重入：引用计数，归零才拆；当前蜘蛛记进线程本地变量，调用结束
    恢复上一值）。requests 未装时静默不装（实例包装仍在）。"""

    def __init__(self, spider):
        self._spider = spider
        self._prev = None
        self._counted = False

    def __enter__(self):
        global _SESSION_REQUEST_ORIG, _SESSION_PATCH_DEPTH
        self._prev = getattr(_CALL_SPIDER, "spider", None)
        _CALL_SPIDER.spider = self._spider
        try:
            import requests
        except Exception:
            return self
        with _SESSION_PATCH_LOCK:
            if _SESSION_PATCH_DEPTH == 0:
                try:
                    orig = requests.Session.request
                    if not getattr(orig, "_ayu_class_patched", False):
                        _SESSION_REQUEST_ORIG = orig
                        _class_request._ayu_orig = orig
                        _class_request._ayu_class_patched = True
                        requests.Session.request = _class_request
                except Exception:
                    _SESSION_REQUEST_ORIG = None
            _SESSION_PATCH_DEPTH += 1
            self._counted = True
        return self

    def __exit__(self, exc_type, exc_value, traceback):
        global _SESSION_REQUEST_ORIG, _SESSION_PATCH_DEPTH
        _CALL_SPIDER.spider = self._prev
        if not self._counted:
            return False
        with _SESSION_PATCH_LOCK:
            _SESSION_PATCH_DEPTH -= 1
            if _SESSION_PATCH_DEPTH <= 0:
                _SESSION_PATCH_DEPTH = 0
                try:
                    import requests

                    if getattr(requests.Session.request, "_ayu_class_patched", False):
                        requests.Session.request = _SESSION_REQUEST_ORIG
                except Exception:
                    pass
                _SESSION_REQUEST_ORIG = None
        return False


def _invoke_guarded(spider, fn):
    """调一次蜘蛛方法（invoke_* 共用）：开始清零蜘蛛级验证标记，调用期间
    装上类级 Session.request 包装；方法返回后（或抛别的错后）若本次调用
    里撞过验证页且 ChallengeError 被蜘蛛吞掉了，补抛一个同文案的
    ChallengeError（Kotlin 侧 ChallengeGate 认固定文案接住，走同一条
    WebView 验证 + 重试路——补抛经 Chaquopy 包进 PyException，message
    里带 CHALLENGE_REQUIRED，与直接抛出的走同一条 requiredFrom 识别链；
    调用链见 PySpider.callPy 与 Store.spiderHomeJson/spiderBrowse 等，
    它们只在 LinkageError 上改写异常，其余原样包 cause 透传）。
    ChallengeError 本身原样抛（标记已清掉，不重复记）；重试后成功的调用
    里不会再有标记（重试开始时已清零，带上同步 Cookie 的请求不再撞验证页），
    不会死循环。"""
    _CHALLENGE_HIT.pop(id(spider), None)
    with _patched_session_request(spider):
        try:
            result = fn()
        except ChallengeError:
            _CHALLENGE_HIT.pop(id(spider), None)
            raise
        except Exception:
            hit = _take_challenge_hit(spider)
            if hit is not None:
                raise ChallengeError(hit[0], hit[1], hit[2])
            raise
        hit = _take_challenge_hit(spider)
        if hit is not None:
            raise ChallengeError(hit[0], hit[1], hit[2])
        return result


def _wrap_fetch_recording(spider):
    """包住蜘蛛自己的 requests 会话与 _get，只记取数结果，不改请求。
    会话可能在 __init__ 里建、也可能在 init() 里建，load 与 init_spider
    各调一次；标记打在会话/实例对象上（init 换了新会话会重新包上）；
    包不上（属性只读、无会话）就跳过，不报错。
    v1.0.66：发请求前按确认 Cookie 表（_CONFIRM_COOKIES）把命中的
    Cookie 写进会话 jar 再发（写失败不影响请求本身）；_get 不走会话，
    带不上确认 Cookie，见已知限制。
    v1.0.67：发请求前再读 VerifiedCookieStore / CookieManager 里的
    同步 Cookie 与 WebView UA（_apply_synced，读不到就跳过）；响应
    撞上验证页时抛 ChallengeError，不把验证页当空列表静默返回。
    v1.0.68：不再只认 spider.session——扫描实例上全部 requests.Session
    逐个包装（sess/s/别的都算，见 _iter_spider_sessions）；方法内新建的
    会话与模块级 requests.get 由 invoke_* 期间的类级包装兜底（见
    _patched_session_request）；撞上验证页时先记蜘蛛级标记再抛（见
    _note_challenge_hit），蜘蛛自写 fetch 吞掉异常时由 invoke_* 出口补抛。"""
    sid = id(spider)
    for session in _iter_spider_sessions(spider):
        _wrap_session_request(session, spider)
    get = getattr(spider, "_get", None)
    if callable(get) and not getattr(spider, "_fetch_get_recorded", False):
        orig_get = get

        def recorded_get(*args, **kwargs):
            url = args[0] if len(args) > 0 else kwargs.get("url", "?")
            # v1.0.68：快照本次调用前的写入序号（见 _FETCH_SEQ 的说明）。
            prev_seq = _FETCH_SEQ.get(sid, 0)
            try:
                body = orig_get(*args, **kwargs)
            except Exception as e:
                _record_fetch(sid, "GET %s → 异常 %s: %s" % (url, type(e).__name__, e))
                raise
            text = body if isinstance(body, str) else ""
            if not text:
                # v1.0.68：_get 静默返空串时，若本次调用里会话层为同一 URL
                # 新写了更有信息的记录（异常 / HTTP 状态，含空 200），保留
                # 它并注明“_get 返回空串”，不要让光秃秃的 0 字节记录覆盖；
                # 会话层什么都没记（被蜘蛛自有请求路径吞掉了异常）时才写
                # 空体记录。三种 0 字节的区分：空 200——保留的会话记录写
                # “HTTP 200，0 字节”；异常——保留的会话记录写“→ 异常 …”；
                # 被吞掉——只有光秃秃的“GET … → 0 字节”。
                cur = _FETCH_INFO.get(sid, "")
                if _FETCH_SEQ.get(sid, 0) != prev_seq and _session_record_for_url(cur, url):
                    _record_fetch(sid, cur + "；_get 返回空串")
                    return body
            _record_fetch(sid, _summarize_fetch("GET", url, None, text))
            # v1.0.67：_get 没有状态码，只认两个确证特征（见
            # is_challenge_body_only），撞上验证页同样抛 ChallengeError；
            # v1.0.68：抛之前先记蜘蛛级标记——蜘蛛把 _get 的异常吞掉时，
            # invoke_* 出口凭标记补抛。
            if is_challenge_body_only(text):
                _note_challenge_hit(spider, url, None, ["challenges.cloudflare.com"])
                raise ChallengeError(url, None, ["challenges.cloudflare.com"])
            return body

        try:
            spider._get = recorded_get
            spider._fetch_get_recorded = True
        except Exception:
            pass


def last_fetch_info(spider):
    """该蜘蛛最近一次取数记录（无记录返回 ""，供 Kotlin 诊断用）。"""
    return _FETCH_INFO.get(id(spider), "")


def _attach_base_helpers(spider):
    """裸类补挂基类 helper：缺失的才挂，自带的同名方法不动。"""
    for name in _BASE_HELPERS:
        try:
            if callable(getattr(spider, name, None)):
                continue
            setattr(spider, name, types.MethodType(getattr(BaseSpider, name), spider))
        except Exception:
            pass
    for name in _BASE_STATICS:
        try:
            if callable(getattr(spider, name, None)):
                continue
            setattr(spider, name, getattr(BaseSpider, name))
        except Exception:
            pass


def _encode(value):
    # 宽容归一化：tuple 当 list；JSON 字符串解析后重编码；
    # None 当空对象。其余类型仍报明类型错。
    if value is None:
        value = {}
    elif isinstance(value, tuple):
        value = list(value)
    elif isinstance(value, str):
        try:
            parsed = json.loads(value)
        except Exception:
            raise TypeError("Spider data must be a dict or list")
        if not isinstance(parsed, (dict, list)):
            raise TypeError("Spider data must be a dict or list")
        value = parsed
    if not isinstance(value, (dict, list)):
        raise TypeError("Spider data must be a dict or list")
    return json.dumps(value, ensure_ascii=False, separators=(",", ":"), allow_nan=False)


# ---------------------------------------------------------------------------
# v1.0.71 S6：socket.getaddrinfo → AppDns（蜘蛛自有 requests 会话的
# 解析收敛到宿主 DNS）
#
# 前提（已核实）：Chaquopy 下 CPython 的 socket 走 Bionic 原生解析器，
# 不走 Java DNS——Java 层把 catvod 单例换成 AppDns 后，蜘蛛自用的
# requests.Session 仍绕过宿主全部网络栈（NOTES.md §61/v1.0.66 调查：
# RedTube 的 _get 用自有 Session 直连）。只在 Java 层换 DNS 对它无效。
#
# 做法（二选一里改动面最小的一种）：不在 requests 上另接 TransportAdapter
# （要重做方法/头/体/重定向/流式/Cookie 整套语义，改动大、难证明对），
# 只在 Python 层把 socket.getaddrinfo 的解析回调进 Java AppDns——
# TCP/TLS/HTTP 仍走 requests/urllib3 原路，只换“host → IP 列表”这一步，
# 与第①步“只换 DNS”同款粒度。requests/urllib3 经 socket.create_connection
# 调 getaddrinfo（动态查模块属性），补丁对它生效；直接调 Session.send
# 的写法同样经 getaddrinfo 解析，同样覆盖（与 v1.0.68 的 Session.request
# 包装不同，那条路漏 send 直调，这条不漏）。
#
# 行为边界：
# - 全解释器一次、幂等；装不上（构建机系统 Python 冒烟、Java 侧拿不到
#   AppDns）时静默不装，蜘蛛走原解析，行为与改前完全一致。
# - IP 字面量、port 服务名解不出、AppDns 回空、AppDns 报非
#   UnknownHostException 的错时，一律回退原 getaddrinfo（fail-open，
#   旧行为不变，不炸请求）；只有 AppDns 明确报 UnknownHostException
#   （系统 DNS + DoH 两路都失败）时才转 socket.gaierror——与原行为
#   同款报错，只是少付一次系统解析。
# - family 过滤：AF_INET 只要 IPv4，AF_INET6 只要 IPv6，AF_UNSPEC 两者
#   都要（AppDns 已排 IPv4 在前）。type/proto 按调用方原样带回。
# - 只补 getaddrinfo：socket.gethostbyname / gethostbyname_ex 未补
#   （urllib3 不用它；直接调它的蜘蛛极少，见已知限制）。
# - 影响面是解释器内全部 Python socket 解析（本 App 的 Python 只有
#   pybridge + 蜘蛛；Chaquopy 自身不用 Python socket 做网络）。
# ---------------------------------------------------------------------------

# v1.0.71 S6：AppDns jclass 惰性缓存（系统 Python 冒烟时没有 java 模块，
# import 失败即返回 None，与 _java_store_class 同款模式）。
_APPDNS_CLASS = None
_APPDNS_TRIED = False
# v1.0.71 S6：原 getaddrinfo 与补丁安装标记（全解释器一次，幂等）。
_ORIG_GETADDRINFO = None
_APPDNS_GETADDRINFO_INSTALLED = False


def _java_appdns_class():
    global _APPDNS_CLASS, _APPDNS_TRIED
    if not _APPDNS_TRIED:
        _APPDNS_TRIED = True
        try:
            from java import jclass

            _APPDNS_CLASS = jclass("com.ayu.video.AppDns")
        except Exception:
            _APPDNS_CLASS = None
    return _APPDNS_CLASS


def _lookup_via_appdns(host):
    """经 Java AppDns 解析 host（AppDns.lookupForSpider，静态入口）。
    返回 [(is_ipv4, ip_str), ...]（AppDns 已排 IPv4 在前）。
    Java UnknownHostException 原样上抛（调用方认它转 gaierror）；
    AppDns 不可用时抛 RuntimeError（调用方回退原 getaddrinfo）。"""
    cls = _java_appdns_class()
    if cls is None:
        raise RuntimeError("AppDns unavailable")
    addrs = cls.lookupForSpider(host)
    out = []
    for addr in addrs:
        try:
            ip = addr.getHostAddress()
        except Exception:
            continue
        if not isinstance(ip, str) or not ip:
            continue
        out.append((":" not in ip, ip))
    return out


def _is_unknown_host_error(e):
    """e 是不是 Java UnknownHostException（Chaquopy 把 Java 异常包成
    同名 Python 异常类；MRO 里找类名，另看 str(type) 兜底）。"""
    for klass in type(e).__mro__:
        if getattr(klass, "__name__", "") == "UnknownHostException":
            return True
    return "UnknownHostException" in str(type(e))


def _getaddrinfo_port(port):
    """getaddrinfo 的 port 参数转整数端口：None → 0，int 直接用，数字串
    转 int，服务名（"https"）经 getservbyname 解；解不出抛错（调用方
    回退原 getaddrinfo）。"""
    if port is None:
        return 0
    if isinstance(port, int):
        return port
    if isinstance(port, str):
        if port.isdigit():
            return int(port)
        return socket.getservbyname(port)
    return int(port)


def _appdns_getaddrinfo(host, port, family=0, type=0, proto=0, flags=0):
    """socket.getaddrinfo 的 AppDns 版（只换解析，不动其余语义）。
    返回 [(family, type, proto, canonname, sockaddr), ...]，sockaddr
    在 IPv4 下是 (ip, port)，IPv6 下是 (ip, port, 0, 0)。"""
    orig = _ORIG_GETADDRINFO
    if orig is None:
        raise RuntimeError("AppDns getaddrinfo patch not installed")
    if host is None or not isinstance(host, (str, bytes)) or not host:
        return orig(host, port, family, type, proto, flags)
    if isinstance(host, bytes):
        try:
            host = host.decode("idna")
        except Exception:
            return orig(host, port, family, type, proto, flags)
    # IP 字面量不走 DNS（原 getaddrinfo 同样直接返回，不经解析器）。
    try:
        ipaddress.ip_address(host)
        return orig(host, port, family, type, proto, flags)
    except ValueError:
        pass
    try:
        port_num = _getaddrinfo_port(port)
    except Exception:
        return orig(host, port, family, type, proto, flags)
    try:
        resolved = _lookup_via_appdns(host)
    except Exception as e:
        if _is_unknown_host_error(e):
            raise socket.gaierror(socket.EAI_NONAME, "Name or service not known")
        return orig(host, port, family, type, proto, flags)
    if not resolved:
        return orig(host, port, family, type, proto, flags)
    socktype = type if type != 0 else socket.SOCK_STREAM
    # 注意：算出的 proto 只进返回的元组，不动入参 proto——下面回退原函数
    # 时仍传调用方原值（proto=6 会把原函数的 DGRAM/RAW 条目也滤掉）。
    out_proto = proto
    if out_proto == 0:
        out_proto = 6 if socktype == socket.SOCK_STREAM else 17 if socktype == socket.SOCK_DGRAM else 0
    out = []
    for is_v4, ip in resolved:
        if family == socket.AF_INET and not is_v4:
            continue
        if family == socket.AF_INET6 and is_v4:
            continue
        if is_v4:
            out.append((socket.AF_INET, socktype, out_proto, "", (ip, port_num)))
        else:
            out.append((socket.AF_INET6, socktype, out_proto, "", (ip, port_num, 0, 0)))
    if not out:
        # 只要了某个族但 AppDns 只回了另一族：回退原函数（它会按族再查一次）。
        return orig(host, port, family, type, proto, flags)
    return out


def _install_appdns_getaddrinfo():
    """装上 socket.getaddrinfo → AppDns 的补丁（幂等，全解释器一次）。
    AppDns 不可用（构建机系统 Python 冒烟）时静默不装：蜘蛛走原解析，
    行为与改前完全一致。返回 True 表示已装上/已装过，False 表示未装。"""
    global _ORIG_GETADDRINFO, _APPDNS_GETADDRINFO_INSTALLED
    if _APPDNS_GETADDRINFO_INSTALLED:
        return True
    if _java_appdns_class() is None:
        return False
    try:
        _ORIG_GETADDRINFO = socket.getaddrinfo
        socket.getaddrinfo = _appdns_getaddrinfo
        _APPDNS_GETADDRINFO_INSTALLED = True
        return True
    except Exception:
        return False


# ---------------------------------------------------------------------------
# v1.0.72 PY-3/PY-4：多文件 py 蜘蛛的模块运行时（自写；分工参考 FongMi
# Runtime——getDependence 预下载、兄弟文件按源 URL/目录相对解析、
# sys.meta_path finder、包与相对 import、循环加载；实现自己写，不照抄
# FongMi loader.py 的代码）。
#
# 分工：
# - _PyModuleRuntime：每站一个实例，命名空间 _ayu_py_<uuid>（与 FongMi
#   的 _tv_py_<uuid> 同款隔离思路）；只认自己命名空间下的模块名，别的站、
#   宿主自己的模块一律不碰。实例随蜘蛛 destroy 一起 close（从 sys.meta_path
#   摘掉、sys.modules 里的命名空间模块清掉），不留残留。
# - load()：入口源码先登记进 runtime 再经 importlib.import_module 执行
#   （不用裸 exec），于是入口顶层的 `import 兄弟文件`、相对 import、循环
#   import 都走同一套 import 机制；getDependence 的预下载在 init_spider
#   里做（prepare），在蜘蛛 init() 跑之前完成。
# - _import：只装进本运行时模块的 __builtins__（宿主其他 Python 代码与
#   第三方库不受影响）。绝对 import 先走正常 import——兄弟文件绝不覆盖
#   已装模块（base / json / requests 等系统模块名优先）；只有正常 import
#   报“顶层名不存在”时，才按源 URL/目录相对下载兄弟文件再加载。
# - 下载：经 Kotlin 侧传进来的 downloader.read(url)（与主脚本同一条下载
#   策略：25 秒超时 + 重试一次 + gh-proxy 镜像 fallback）；约定 read 返回
#   None 表示 404/不存在，其他失败原样抛。无 downloader（旧 load() 入口
#   或系统 Python 冒烟）时兄弟文件下载报明确错，不静默当单文件跑。
# - 兄弟文件只放内存（_files），不落盘：实例缓存（PySpiderCache）复用期间
#   只下载一次；实例销毁后下次加载重新下载（与主脚本走 Kotlin 侧缓存不同，
#   见已知限制）。
# - 包：兄弟文件 "pkg/util.py" → 模块 pkg.util；"pkg/__init__.py" → 包
#   pkg；无 __init__.py 的父包按命名空间包占位（只给 __path__，不执行代码）。
# - 循环加载：标准 import 机制兜底——模块先进 sys.modules 再执行，循环
#   import 拿到的是执行中的半成品模块（与 CPython 行为一致）；_loading
#   集合只用于 load_module 的重入直通。
# ---------------------------------------------------------------------------

class SourceNotFoundError(FileNotFoundError):
    """兄弟文件不存在（下载器返回 None / 本地文件缺失），转 ModuleNotFoundError 用。"""


def _find_spider_class(namespace):
    """load() 与 runtime.spider() 共用的蜘蛛类查找（v1.0.62 鸭子类型三档）：
    (a) 继承 base.spider.Spider 的子类；(b) 字面名 Spider，不管继承；
    (c) 定义顺序里第一个带蜘蛛方法的类。每一档都优先本模块定义的类
    （__module__ 与 namespace 的 __name__ 一致），import 进来的同名/
    子类不抢先。三种都找不到返回 None。"""
    module_name = namespace.get("__name__")
    classes = [obj for obj in namespace.values() if isinstance(obj, type) and obj is not BaseSpider]
    if module_name:
        own = [obj for obj in classes if getattr(obj, "__module__", None) == module_name]
        imported = [obj for obj in classes if getattr(obj, "__module__", None) != module_name]
        classes = own + imported
    for obj in classes:
        if issubclass(obj, BaseSpider):
            return obj
    candidate = namespace.get("Spider")
    if isinstance(candidate, type) and candidate is not BaseSpider:
        return candidate
    for obj in classes:
        if callable(getattr(obj, "homeContent", None)) or callable(
            getattr(obj, "categoryContent", None)
        ):
            return obj
    return None


class _PyModuleRuntime:
    """一站一个的多文件模块运行时（见本节头注释）。"""

    def __init__(self, source_url, site_key, downloader, proxy_base_url):
        self.source_url = source_url or ""
        self.site_key = site_key or ""
        self._proxy_base = proxy_base_url or ""
        self._downloader = downloader
        self.namespace = "_ayu_py_" + uuid.uuid4().hex
        entry = ""
        if self.source_url:
            entry = os.path.basename(urlsplit(self.source_url).path).removesuffix(".py")
        self.entry = entry if entry.isidentifier() else "spider"
        self._lock = Lock()
        self._closed = False
        # dotted 名 → 源码字节（已下载的兄弟文件；入口源码由 load() 登记）。
        self._files = {}
        # dotted 名集合：源码是包的 __init__.py（不是普通模块）。
        self._is_package = set()
        # 哈希名 → 相对路径（不合标识符的兄弟文件名，如带横杠的，只记映射）。
        self._references = {}
        # getDependence 声明过的 dotted 名（prepare 时登记）。
        self._declared = set()
        # 正在 exec 的 dotted 名（循环加载重入时直通半成品模块）。
        self._loading = set()
        self._spiders = {}
        self._spiders_by_name = {}
        self._download_locks = {}
        root = types.ModuleType(self.namespace)
        root.__package__ = self.namespace
        root.__path__ = []
        root.__spec__ = ModuleSpec(self.namespace, self, is_package=True)
        root.__dict__["__builtins__"] = {**vars(builtins), "__import__": self._import}
        sys.modules[self.namespace] = root
        sys.meta_path.insert(0, self)

    def _check_open(self):
        if self._closed:
            raise RuntimeError("Python spider runtime is closed")

    def _name(self, reference):
        """依赖声明/引用名（"helper"、"./helper.py"、"pkg/util"、"pkg.util"）
        → dotted 名。含不合标识符部分的（如带横杠）整段哈希成
        _file_<sha256> 并记映射，不让它拼进模块名里炸掉 import。"""
        reference = str(reference).removeprefix("./").removesuffix(".py")
        if not reference:
            raise ValueError("invalid Python dependency name")
        dotted = reference.replace("/", ".")
        parts = dotted.split(".")
        if all(part.isidentifier() for part in parts):
            return dotted
        hashed = "_file_" + hashlib.sha256(reference.encode()).hexdigest()
        self._references[hashed] = reference
        return hashed

    def _resolve(self, reference):
        """兄弟文件引用 → 绝对 URL 或本地路径（按源 URL/目录相对解析）。
        无源地址时报明确错，不猜。"""
        if not self.source_url:
            raise RuntimeError(
                "多文件蜘蛛需要源地址（load 时未传入 .py 地址），无法解析兄弟文件 " + reference
            )
        if urlsplit(self.source_url).scheme in ("http", "https"):
            return urljoin(self.source_url, reference)
        base = os.path.dirname(os.path.abspath(self.source_url))
        return os.path.join(base, reference)

    def _read(self, url):
        """读一个绝对 URL/本地路径：返回 bytes，404/不存在返回 None，
        其他失败原样抛。http(s) 走 Kotlin 下载器，file:// 与裸路径读磁盘。"""
        if urlsplit(url).scheme in ("http", "https"):
            if self._downloader is None:
                raise RuntimeError("多文件蜘蛛需要下载器（Kotlin 侧未传入），无法下载 " + url)
            payload = self._downloader.read(url)
            if payload is None:
                return None
            return bytes(payload)
        path = url[7:] if url.startswith("file://") else url
        try:
            with open(path, "rb") as stream:
                return stream.read()
        except FileNotFoundError:
            return None

    def _download(self, name):
        """下载一个兄弟文件（dotted 名）进 _files：先试 <ref>.py，再试
        <ref>/__init__.py（包）；两路都不存在时，若它是已声明名的前缀
        （包目录下只有子文件、无 __init__.py），登记一个空包占位；否则报
        SourceNotFoundError。已下载过的直接返回，不重复下载。"""
        with self._lock:
            self._check_open()
            if name in self._files:
                return self._files[name]
            # 每模块一把下载锁：并发下同一兄弟文件只下一次，
            # 后到者等锁后命中 _files（双检）。
            name_lock = self._download_locks.setdefault(name, Lock())
        with name_lock:
            return self._download_locked(name)

    def _download_locked(self, name):
        with self._lock:
            self._check_open()
            if name in self._files:
                return self._files[name]
        reference = self._references.get(name, name.replace(".", "/"))
        payload = None
        is_package = False
        for candidate in (reference + ".py", reference + "/__init__.py"):
            payload = self._read(self._resolve(candidate))
            if payload is not None:
                is_package = candidate.endswith("/__init__.py")
                break
        if payload is None:
            with self._lock:
                # 只有它是已声明名的前缀（包目录下只有子文件、无 __init__.py）
                # 才登记空包占位；自身就是声明的名时仍报不存在（否则缺失的
                # 依赖会被静默当成空包，prepare 的报错就丢了）。
                if any(d.startswith(name + ".") for d in self._declared):
                    self._files[name] = b""
                    self._is_package.add(name)
                    return b""
            raise SourceNotFoundError("No such Python module: " + name)
        with self._lock:
            self._check_open()
            self._files[name] = payload
            if is_package:
                self._is_package.add(name)
        return payload

    # -- sys.meta_path finder / loader（只认自己命名空间下的模块名） --

    def find_spec(self, fullname, path=None, target=None):
        if fullname != self.namespace and not fullname.startswith(self.namespace + "."):
            return None
        short = "" if fullname == self.namespace else fullname[len(self.namespace) + 1 :]
        with self._lock:
            if self._closed:
                return None
            known = set(self._files) | self._declared
            if short == "":
                return ModuleSpec(fullname, self, is_package=True)
            is_package = short in self._is_package or any(
                item.startswith(short + ".") for item in known
            )
            if short in known or is_package:
                return ModuleSpec(fullname, self, is_package=is_package)
        return None

    def create_module(self, spec):
        return None

    def exec_module(self, module):
        short = "" if module.__name__ == self.namespace else module.__name__[len(self.namespace) + 1 :]
        with self._lock:
            self._check_open()
            payload = self._files.get(short)
            is_package = short in self._is_package or short == ""
        if short == "" or payload is None or (payload == b"" and is_package):
            # 根包 / 无 __init__.py 的父包占位 / 已声明的空包：只给 __path__，
            # 不执行代码。
            module.__path__ = []
            return
        module.__file__ = self._display_path(short)
        module.__package__ = module.__name__ if is_package else module.__name__.rpartition(".")[0]
        if is_package:
            module.__path__ = []
        module.__dict__["__builtins__"] = {**vars(builtins), "__import__": self._import}
        with self._lock:
            self._loading.add(short)
        try:
            exec(compile(payload, module.__file__, "exec"), module.__dict__)
            # 真实执行过的模块记下 origin；load_module 靠它区分“占位 stub”
            # （origin 为 None）与“已执行”（见 _initialize_package）。
            try:
                module.__spec__.origin = module.__file__
            except Exception:
                pass
        finally:
            with self._lock:
                self._loading.discard(short)

    def _display_path(self, short):
        """traceback 里显示的文件名：源 URL 相对拼出真实地址，无源地址时
        用命名空间占位。"""
        reference = self._references.get(short, short.replace(".", "/")) + ".py"
        if not self.source_url:
            return "<%s:%s>" % (self.namespace, short)
        if urlsplit(self.source_url).scheme in ("http", "https"):
            return urljoin(self.source_url, reference)
        return os.path.join(os.path.dirname(os.path.abspath(self.source_url)), reference)

    # -- 对外入口：load_module / load_reference / prepare / spider / bind --

    def load_module(self, name):
        """加载一个兄弟模块（dotted 名或引用名），返回模块对象。
        不存在报 ModuleNotFoundError（不报裸 SourceNotFoundError）。
        父包先以占位 stub 建起来、之后 __init__.py 才到时，升级重执行
        一次 __init__（子模块属性保留，见 _initialize_package）。"""
        name = self._name(name).removesuffix(".__init__")
        if name in self._loading:
            module = sys.modules.get(self.namespace + "." + name)
            if module is not None:
                return module
        try:
            self._download(name)
        except SourceNotFoundError as error:
            raise ModuleNotFoundError("No module named '" + name + "'", name=name) from error
        fullname = self.namespace + "." + name
        module = sys.modules.get(fullname)
        if (
            module is not None
            and getattr(module, "__spec__", None) is not None
            and getattr(module.__spec__, "origin", None) is None
            and name in self._files
            and self._files[name] != b""
        ):
            return self._initialize_package(name, module)
        return importlib.import_module(fullname)

    def _initialize_package(self, name, module):
        """占位 stub 升级成真实包：子模块先加载时父包只有 __path__（无
        __init__.py），之后 __init__.py 下载到了，在原模块对象上重执行
        一次 __init__；失败时恢复快照（子模块属性不丢）。"""
        with self._lock:
            snapshot = module.__dict__.copy()
            module.__spec__ = ModuleSpec(module.__name__, self, is_package=True)
        try:
            self.exec_module(module)
        except BaseException:
            with self._lock:
                module.__dict__.clear()
                module.__dict__.update(snapshot)
            raise
        return module

    def load_reference(self, reference):
        return self.load_module(self._name(reference))

    def prepare(self, spider):
        """getDependence 预下载（init_spider 在蜘蛛 init() 之前调）：
        声明过的兄弟文件逐个下载进 _files；缺失的报 ModuleNotFoundError，
        不等到蜘蛛代码里 import 时才炸。"""
        get_dependence = getattr(spider, "getDependence", None)
        names = []
        if callable(get_dependence):
            # v1.0.72 审查 PY-3：返回值必须是 list/tuple——蜘蛛返回单个
            # 字符串时直接迭代会把每个字符当成模块名，下载一串无意义的
            # 模块；这里直接报明类型错，不让它往下走。
            declared = get_dependence() or []
            if isinstance(declared, str) or not isinstance(declared, (list, tuple)):
                raise TypeError("getDependence must return a list of module names")
            for item in declared:
                names.append(self._name(item))
        with self._lock:
            self._check_open()
            self._declared.update(names)
        for name in names:
            try:
                self._download(name)
            except SourceNotFoundError as error:
                raise ModuleNotFoundError("No module named '" + name + "'", name=name) from error

    def bind(self, spider):
        spider.runtime = self
        spider.siteKey = self.site_key
        spider._proxy_base = self._proxy_base
        self._spiders[id(spider)] = spider
        return spider

    def spider(self, name=None):
        """loadSpider 的实现：加载兄弟蜘蛛模块并实例化（与 load() 同款
        鸭子类型找类），绑 runtime/siteKey/_proxy_base 与基类 helper；
        net/local/js/dialog 由调用方（base.loadSpider）从当前蜘蛛复制。"""
        short = self.entry if name is None else self._name(name)
        module = self.load_module(short)
        cls = _find_spider_class(module.__dict__)
        if cls is None:
            raise TypeError("Python source must export a Spider subclass")
        spider = cls()
        # 同名旧实例先销毁（只销毁实例本身，不关共享 runtime），
        # 不留两个同名蜘蛛各绑一份状态。
        old = self._spiders_by_name.get(short)
        if old is not None and old is not spider:
            _destroy_spider_instance(old)
            self._spiders.pop(id(old), None)
        self._spiders_by_name[short] = spider
        self.bind(spider)
        _attach_base_helpers(spider)
        _FETCH_INFO[id(spider)] = ""
        _wrap_fetch_recording(spider)
        return spider

    # -- 本运行时模块的 __import__（只装进本运行时模块的 __builtins__） --

    def _import(self, name, globals=None, locals=None, fromlist=(), level=0):
        with self._lock:
            self._check_open()
        if level:
            return self._import_relative(name, globals, fromlist, level)
        if not name:
            raise ImportError("empty module name")
        top = name.split(".")[0]
        try:
            # 系统模块优先：正常 import 能过的（base/json/requests 等），
            # 兄弟文件绝不覆盖它；只有顶层名根本不存在时才试兄弟文件。
            return builtins.__import__(name, globals, locals, fromlist, 0)
        except ModuleNotFoundError as error:
            if error.name != top:
                raise
            try:
                self._download(name)
            except SourceNotFoundError:
                raise error from None
            module = self.load_module(name)
            if fromlist:
                self._import_children(module, fromlist)
                return module
            top_module = sys.modules.get(self.namespace + "." + top)
            return top_module if top_module is not None else module

    def _import_relative(self, name, globals, fromlist, level):
        """相对 import（from . / from ..）：只在本命名空间内解析，越界报
        ImportError；fromlist 里的子模块一并预加载（见 _import_children）。"""
        package = (globals or {}).get("__package__", "")
        if not package.startswith(self.namespace):
            raise ImportError("relative import outside Python spider runtime")
        rest = package[len(self.namespace) :].lstrip(".")
        parts = rest.split(".") if rest else []
        if level - 1 > len(parts):
            raise ImportError("relative import outside Python spider runtime")
        base_parts = parts if level == 1 else parts[: len(parts) - (level - 1)]
        full = base_parts + ([name] if name else [])
        local = ".".join(full)
        if not local:
            module = sys.modules[self.namespace]
        else:
            module = self.load_module(local)
        if fromlist:
            self._import_children(module, fromlist)
        return module

    def _import_children(self, module, fromlist):
        """from X import a, b：a/b 若是子模块且尚未加载，预加载一次
        （否则调用方的 getattr 拿不到子模块）；属性名不是子模块时不管，
        由调用方按正常属性缺失报错。"""
        for item in fromlist:
            if not isinstance(item, str):
                raise TypeError("Import names must be strings")
            if item == "*":
                if hasattr(module, "__all__"):
                    self._import_children(module, list(module.__all__))
                continue
            if hasattr(module, "__path__") and not hasattr(module, item):
                child = module.__name__[len(self.namespace) :].lstrip(".")
                child = ".".join(filter(None, (child, item)))
                try:
                    self.load_module(child)
                except (SourceNotFoundError, ModuleNotFoundError, ImportError):
                    pass

    def close(self):
        """摘掉 finder、清掉本命名空间的模块（幂等；destroy_spider 调）。"""
        with self._lock:
            if self._closed:
                return
            self._closed = True
            try:
                sys.meta_path.remove(self)
            except ValueError:
                pass
            prefix = self.namespace + "."
            for name in [n for n in sys.modules if n == self.namespace or n.startswith(prefix)]:
                sys.modules.pop(name, None)
            self._files.clear()
            self._is_package.clear()
            self._references.clear()
            self._declared.clear()
            self._loading.clear()
            self._spiders.clear()
            self._spiders_by_name.clear()
            self._download_locks.clear()


def load(source, site_key, proxy_base_url, source_url="", downloader=None):
    # v1.0.71 S6：先装 socket.getaddrinfo → AppDns（装不上静默跳过，
    # 蜘蛛走原解析；幂等，全解释器只装一次）。
    _install_appdns_getaddrinfo()
    # v1.0.68：再装 lxml 输入归一化垫片，再执行蜘蛛源码——蜘蛛 import
    # lxml 在 exec 之后，垫片覆盖模块属性，蜘蛛拿到的是包装后的入口。
    _install_lxml_encoding_shim()
    # v1.0.72 PY-3：入口经模块运行时加载（不用裸 exec）：入口源码先登记
    # 进 runtime，再经 importlib 走 finder/exec_module 执行——入口顶层的
    # import 兄弟文件、相对 import、循环 import 都走同一套机制。
    # source_url：入口 .py 的地址（Kotlin 侧 loadAt 传）；兄弟文件按它
    # 相对解析。downloader：兄弟文件下载器（Kotlin 侧 loadAt 传）。
    runtime = _PyModuleRuntime(source_url, site_key, downloader, proxy_base_url)
    try:
        payload = source.encode("utf-8") if isinstance(source, str) else bytes(source)
        runtime._files[runtime.entry] = payload
        module = importlib.import_module(runtime.namespace + "." + runtime.entry)
        cls = _find_spider_class(module.__dict__)
        if cls is None:
            raise TypeError("Python source must export a Spider subclass")
        spider = cls()
        runtime.bind(spider)
        # v1.0.63：裸类补挂基类 helper（getProxyUrl 等），缺失的才挂。
        _attach_base_helpers(spider)
        # v1.0.66：包住蜘蛛自己的取数路做只读记录（会话若在 init() 里才建，
        # init_spider 里再包一次；标记打在对象上，幂等）。
        _FETCH_INFO[id(spider)] = ""
        _wrap_fetch_recording(spider)
        return spider
    except BaseException:
        runtime.close()
        raise


def bind_net(spider, java_net, java_local, java_js=None, ua_provider=None, streams=None):
    _NET_ERRORS[id(spider)] = ""
    spider.net = PyNetAdapter(java_net, id(spider), ua_provider, streams)
    spider.local = PyLocalAdapter(java_local)
    # v1.0.72 PY-1：self.js 绑 JsAdapter（Java Js 对象由 Kotlin 侧传入；
    # java_js 为 None 时（系统 Python 冒烟）适配器仍在，eval 时报明确的
    # “Script bridge is unavailable”，不静默留 None。
    spider.js = JsAdapter(java_js)
    # v1.0.72 PY-2：self.dialog 接 DialogAdapter（base/spider.py，
    # 经 Chaquopy 调 Java com.github.catvod.utils.Dialog.show；见该文件
    # 头部的注释）。基类蜘蛛在 __init__ 里已自带一个；裸类蜘蛛没有
    # dialog 属性时在这里挂上；蜘蛛自带可调用的 dialog 时不动它自己的。
    if not callable(getattr(spider, "dialog", None)):
        spider.dialog = DialogAdapter()
    if streams is not None:
        _PY_STREAMS[id(spider)] = streams


def last_net_error(spider):
    """该蜘蛛最近一次网络失败（无记录返回 ""，供 Kotlin 诊断用）。"""
    return _NET_ERRORS.get(id(spider), "")


def init_spider(spider, extend):
    # v1.0.72 PY-3：先做 getDependence 预下载（prepare），再调蜘蛛 init()
    # ——声明的兄弟文件缺失时 init 之前就报 ModuleNotFoundError，不等到
    # 蜘蛛代码里 import 时才炸；无 runtime（非 load() 产物）时跳过。
    runtime = getattr(spider, "runtime", None)
    if runtime is not None:
        runtime.prepare(spider)
    # 裸类可能没有 init：方法不存在时当空操作，不报错。
    init = getattr(spider, "init", None)
    if callable(init):
        init(extend)
    # v1.0.66：init() 里新建/替换了会话时再包一次（幂等）。
    _wrap_fetch_recording(spider)


def invoke_json(spider, method, args_json):
    # v1.0.68：经 _invoke_guarded 调——类级 Session 包装 + 蜘蛛级验证
    # 标记 + 出口补抛（见 _invoke_guarded 的说明）。
    def call():
        args = json.loads(args_json)
        value = getattr(spider, method)(*args)
        if isinstance(value, bool):
            raise TypeError("Spider method " + method + " must return a dict or list")
        return _encode(value)

    return _invoke_guarded(spider, call)


def invoke_bool(spider, method, args_json):
    def call():
        args = json.loads(args_json)
        value = getattr(spider, method)(*args)
        # 宽容归一化：0/1、"true"/"false"、None 都认。
        if isinstance(value, bool):
            return value
        if value is None:
            return False
        if isinstance(value, (int, float)):
            return value != 0
        if isinstance(value, str):
            text = value.strip().lower()
            if text in ("true", "1", "yes"):
                return True
            if text in ("false", "0", "no", ""):
                return False
        raise TypeError("Spider method " + method + " must return a bool")

    return _invoke_guarded(spider, call)


def invoke_str(spider, method, args_json):
    def call():
        args = json.loads(args_json)
        value = getattr(spider, method)(*args)
        if isinstance(value, (dict, list, tuple)):
            return _encode(value)
        if value is None:
            return ""
        if isinstance(value, bool):
            return "true" if value else "false"
        if isinstance(value, (bytes, bytearray)):
            return bytes(value).decode("utf-8", "replace")
        if isinstance(value, (int, float)):
            return str(value)
        if not isinstance(value, str):
            raise TypeError("Spider method " + method + " must return a string or dict")
        return value

    return _invoke_guarded(spider, call)


def invoke_proxy(spider, params_json):
    def call():
        params = json.loads(params_json)
        value = getattr(spider, "proxy")(params)
        if not isinstance(value, (list, tuple)) or len(value) < 3:
            raise TypeError("Spider proxy must return [status, mime, body]")
        # 宽容归一化：status 转 int 并夹到合法 HTTP 范围，mime/body
        # 缺省兜底，headers 只留字符串键值。
        try:
            status = int(value[0])
        except Exception:
            status = 502
        if status < 100 or status > 599:
            status = 502
        mime = value[1] if isinstance(value[1], str) and value[1] else "text/plain"
        body = value[2]
        if body is None:
            body = ""
        elif isinstance(body, (dict, list)):
            body = _encode(body)
            if mime == "text/plain":
                mime = "application/json"
        result = [status, mime, body]
        if len(value) > 3 and isinstance(value[3], dict):
            headers = {}
            for key, item in value[3].items():
                if isinstance(key, str) and item is not None:
                    headers[key] = item if isinstance(item, str) else str(item)
            result.append(headers)
        return result

    return _invoke_guarded(spider, call)


def _clean_spider_diagnostics(spider):
    """清掉按 id 记的诊断字典：id 会被新对象复用，不清会串站。"""
    sid = id(spider)
    for store in (_NET_ERRORS, _FETCH_INFO, _FETCH_SEQ, _CHALLENGE_HIT):
        store.pop(sid, None)


def _destroy_spider_instance(spider):
    """只销毁实例本身（destroy + streams + 诊断清理），不关共享
    runtime（loadSpider 同名旧实例销毁走这条）。各段 finally 隔离，
    首个错误在全部段跑完后上抛。"""
    first_error = None
    destroy = getattr(spider, "destroy", None)
    if callable(destroy):
        try:
            destroy()
        except BaseException as error:
            first_error = error
    streams = _PY_STREAMS.pop(id(spider), None)
    if streams is not None:
        try:
            streams.close()
        except BaseException as error:
            if first_error is None:
                first_error = error
    _clean_spider_diagnostics(spider)
    if first_error is not None:
        raise first_error


def destroy_spider(spider):
    # 分段 finally：destroy 抛错不挡 streams/runtime/诊断清理，
    # 首个错误在全部收尾后上抛。
    first_error = None
    runtime = getattr(spider, "runtime", None)
    try:
        _destroy_spider_instance(spider)
    except BaseException as error:
        first_error = error
    if runtime is not None:
        # runtime 里其余蜘蛛（loadSpider 子实例）一并销毁实例，
        # 再摘模块运行时（finder + 命名空间模块）。
        for other in list(getattr(runtime, "_spiders", {}).values()):
            if other is spider:
                continue
            try:
                _destroy_spider_instance(other)
            except BaseException as error:
                if first_error is None:
                    first_error = error
        try:
            runtime.close()
        except BaseException as error:
            if first_error is None:
                first_error = error
    _clean_spider_diagnostics(spider)
    if first_error is not None:
        raise first_error


# v1.0.66：Java 回调的动态代理（分工与 FongMi net.py 同款，实现自己写；
# java 的 import 留在函数内按需做，系统 Python 冒烟时由桩提供）。
# 注意两处与 FongMi 不同的地方（以本 App 的 Java 侧为准）：
# - 本 App 没有 com.fongmi.chaquo.CacheException：loader 里抛出的
#   Python 异常直接往外抛，由 Java 侧按自己的规则处理（cached 原样
#   抛出、refresh 的后台任务吞掉），Python 侧不再拆包重抛。
# - 本 App NetSocket.Event.parts() 返回 6 元组
#   (type, content, binary, code, reason, error)，不是 FongMi 的
#   [metadata, content] 两元组，Listener 里按 6 元组拼事件 dict。
_loader_type = None
_loader_lock = Lock()
_listener_type = None
_listener_lock = Lock()
_mapper_type = None
_mapper_lock = Lock()


def _loader_class():
    global _loader_type
    with _loader_lock:
        if _loader_type is None:
            from java import dynamic_proxy
            from java.util.concurrent import Callable

            class Loader(dynamic_proxy(Callable)):
                def __init__(self, loader):
                    super().__init__()
                    self._loader = loader

                def call(self):
                    return json.dumps(self._loader(), ensure_ascii=False, separators=(",", ":"), allow_nan=False)

            _loader_type = Loader
        return _loader_type


def _listener_class():
    global _listener_type
    with _listener_lock:
        if _listener_type is None:
            from java import dynamic_proxy, jclass

            class Listener(dynamic_proxy(jclass("com.github.catvod.net.NetSocket$Listener"))):
                def __init__(self, callback):
                    super().__init__()
                    self._callback = callback

                def accept(self, socket, event):
                    type_, content, binary, code, reason, error = event.parts()
                    value = {
                        "type": type_,
                        "binary": bool(binary),
                        "code": code,
                        "reason": reason,
                        "error": error,
                    }
                    if type_ == "message":
                        value["content"] = bytes(content) if binary and content is not None else content
                    else:
                        value["content"] = content
                    self._callback(PySocketAdapter(socket), value)

            _listener_type = Listener
        return _listener_type


def _mapper_class():
    global _mapper_type
    with _mapper_lock:
        if _mapper_type is None:
            from java import dynamic_proxy, jclass

            class Mapper(dynamic_proxy(jclass("com.github.catvod.net.Net$Mapper"))):
                def __init__(self, items, mapper, results):
                    super().__init__()
                    self._items = items
                    self._mapper = mapper
                    self._results = results

                def apply(self, item, index):
                    self._results[index] = self._mapper(self._items[index], index)
                    return None

            _mapper_type = Mapper
        return _mapper_type


def _milliseconds(value, name):
    if isinstance(value, bool) or not isinstance(value, int):
        raise TypeError("%s requires integer milliseconds" % name)
    if value < 0 or value > 9223372036854775807:
        raise ValueError("%s milliseconds must be between 0 and Long.MAX_VALUE" % name)
    return value


def _cache_options(options, name):
    _milliseconds(options.get("ttl"), name)
    for flag in ("stale", "persist"):
        if flag in options and not isinstance(options[flag], bool):
            raise TypeError("%s %s requires a boolean" % (name, flag))


class PySocketAdapter:
    """包着 Java NetSocket（长连 WebSocket）的最小适配器。"""

    def __init__(self, native):
        self._native = native

    def send(self, data):
        if not isinstance(data, (str, bytes, bytearray)):
            raise TypeError("send requires text or bytes")
        return self._native.send(data)

    def close(self):
        self._native.close()

    def cancel(self):
        self._native.cancel()

    def __enter__(self):
        return self

    def __exit__(self, exc_type, exc_value, traceback):
        self.close()


# ---------------------------------------------------------------------------
# v1.0.72 PY-1：self.js（JsAdapter，与 FongMi runtime/net.py 的 JsAdapter
# 同款分工，实现自己写）。
#
# eval(source, options=None)：调 Java Js.eval(source, optionsJson)，返回
# 解析后的 JSON。JsEval 返回的是 JS 完成值字符串：对象 → JSON 文本、
# 数字/布尔 → 字面量（json.loads 能解析）、字符串 → 原串（未加引号，
# json.loads 会失败）——解析失败时返回原串本身，不报 ValueError（FongMi
# 的 QuickJsRuntime 返 JSON 文本，行为等价；这里多一档回退，只为兜住
# 字符串结果）。
#
# 同步阻塞与线程：Js.eval 内部走 JsEval 的独立单线程执行器，默认 30 秒
# 超时（options 里可传 timeout 毫秒改短），超时抛错；调用线程是蜘蛛方法
# 所在的后台线程（invoke_* 的调用线程），不占主线程，但该次蜘蛛调用会
# 被堵到求值结束/超时——死循环脚本最多堵 30 秒（JsEval 的执行器会泄漏
# 一个卡住的线程，与 JsEval 既有行为一致，不新增）。
# ---------------------------------------------------------------------------

class JsAdapter:
    """包着 Java Js（com.github.catvod.utils.Js）的最小适配器。"""

    def __init__(self, native):
        self._native = native

    def eval(self, source, options=None):
        if not isinstance(source, str) or options is not None and not isinstance(options, dict):
            raise TypeError("Script requires source and an options dict")
        if self._native is None:
            raise RuntimeError("Script bridge is unavailable")
        settings = json.dumps({} if options is None else options, ensure_ascii=False, allow_nan=False)
        text = self._native.eval(source, settings)
        if not isinstance(text, str):
            return text
        try:
            return json.loads(text)
        except (ValueError, TypeError):
            return text


class _StreamBody:
    """字节可迭代请求体的 pull 适配器（与 FongMi _StreamBody 同款分工，
    自己写）：Java 侧 PyStreams.body() 每次调 pull(size) 要一块；迭代器
    耗尽返回 None；空块跳过、只取下一块，pull 绝不返回 b""（Java 侧把
    None 认作流尽，把 b"" 也当流尽——见 PyStreamAdapter.read 的注释）。"""

    def __init__(self, source):
        self._iterator = iter(source)
        self._chunk = None

    def pull(self, size):
        # v1.0.72 审查 PY-6：空块要跳过再取下一块——以前只取一块就直接
        # 切片，迭代器吐出 b"" 时 pull 会返回 b""（Java 侧把 b"" 当流尽，
        # 流会提前断；虽然 Java 侧另有防御跳过，Python 侧也应守住约定）。
        while self._chunk is None or not self._chunk:
            try:
                value = next(self._iterator)
            except StopIteration:
                return None
            if not isinstance(value, (bytes, bytearray, memoryview)):
                raise TypeError("Stream body must yield bytes")
            self._chunk = memoryview(value).cast("B")
        result = self._chunk[:size].tobytes()
        self._chunk = self._chunk[size:]
        return result

    def close(self):
        self._chunk = None
        close = getattr(self._iterator, "close", None)
        if close is not None:
            close()


class PyStreamAdapter:
    """包着 Java StreamResult 的类文件对象（v1.0.66 新增的同步
    net.openStream(url, options) 返回它；metadata() 是元数据 JSON，
    readChunk(size) 按块读字节，到末尾返回空数组）。

    .metadata 是解析后的元数据 dict（code/headers/contentType），
    .code/.headers/.contentType 与 FongMi 的 StreamAdapter 同款；
    read(size=-1) 读到末尾，迭代按块产 bytes，末尾返回 None（v1.0.72
    PY-6：与 FongMi StreamAdapter.read 一致——按 `is None` 判停的循环
    在旧版返回 b"" 时会空转；Java StreamResult.readChunk 流尽返回的是
    空数组（不是 null），这里按空字节判 None）。"""

    def __init__(self, native):
        self._native = native
        metadata = json.loads(native.metadata())
        self.metadata = metadata
        self.code = metadata["code"]
        self.headers = metadata["headers"]
        self.contentType = metadata["contentType"]

    def read(self, size=65536):
        if isinstance(size, bool) or not isinstance(size, int):
            raise TypeError("read requires an integer size")
        if size == -1:
            chunks = []
            while True:
                chunk = self.read(65536)
                if chunk is None:
                    break
                chunks.append(chunk)
            return b"".join(chunks)
        if not 1 <= size <= 1048576:
            raise ValueError("Chunk size must be -1 or 1..1048576 bytes")
        chunk = self._native.readChunk(size)
        if chunk is None or len(chunk) == 0:
            return None
        return bytes(chunk)

    def __iter__(self):
        while True:
            chunk = self.read()
            if not chunk:
                return
            yield chunk

    def close(self):
        try:
            self._native.close()
        except Exception:
            pass

    def __enter__(self):
        return self

    def __exit__(self, exc_type, exc_value, traceback):
        self.close()


class _StreamChunks:
    """stream() 返回的 dict 里 stream 键的值：逐块产 bytes 的迭代器
    （v1.0.66 起的现行形态），另带 .metadata/.code/.headers/.contentType
    （与 openStream 的适配器同一份元数据）与 read()（与 FongMi
    StreamAdapter 同款读法，末尾返回 None）。"""

    def __init__(self, adapter):
        self._adapter = adapter
        self.metadata = adapter.metadata
        self.code = adapter.code
        self.headers = adapter.headers
        self.contentType = adapter.contentType

    def read(self, size=-1):
        return self._adapter.read(size)

    def __iter__(self):
        return self

    def __next__(self):
        chunk = self._adapter.read()
        if not chunk:
            raise StopIteration
        return chunk

    def close(self):
        self._adapter.close()

    def __enter__(self):
        return self

    def __exit__(self, exc_type, exc_value, traceback):
        self.close()


class PyNetAdapter:
    """包着 Java Net（com.github.catvod.net.Net）的最小适配器。

    req 返回的 dict 形状与 Java Net.Result.json() 的元数据一致再加
    content：{"code": int, "headers": {...}, "content": str|bytes|list}。
    content 的形态由 options["buffer"] 决定（与 Java 侧 parts() 同款：
    1/3=bytes、2=base64 字符串、其它=文本）。
    """

    def __init__(self, native, spider_id=0, user_agent=None, streams=None):
        self._native = native
        self._spider_id = spider_id
        # v1.0.72 PY-7：真实 WebView UA 提供方（Kotlin 侧传入，带
        # getUserAgent() 方法）；无提供方时回 ""（与 FongMi 同款）。
        self._user_agent = user_agent
        # v1.0.72 PY-6：Java 侧 streams 桥（Kotlin PyStreams，带
        # open(net, url, options)/body(python 可迭代体)）；无桥时字节
        # 可迭代体报明确错，URL 流仍走 native.openStream。
        self._streams = streams

    def session(self):
        return PyNetAdapter(self._native.session(), self._spider_id, self._user_agent, self._streams)

    def getUserAgent(self):
        provider = self._user_agent
        if provider is None:
            return ""
        try:
            value = provider.getUserAgent()
        except Exception:
            return ""
        return value if isinstance(value, str) else ""

    def sleep(self, ms):
        if isinstance(ms, bool) or not isinstance(ms, int):
            raise TypeError("sleep requires integer milliseconds")
        if ms < 0:
            raise ValueError("sleep milliseconds must be >= 0")
        self._native.sleep(ms)

    def getCookie(self, url):
        return self._native.getCookie(url)

    def setCookie(self, url, cookie):
        return self._native.setCookie(url, cookie)

    def peek(self, key):
        value = self._native.peek(key)
        return None if value is None else json.loads(value)

    def clearCache(self, key=None):
        # Java Net 有两个重载：clearCache() 清全部、clearCache(key) 清一条。
        # 无参时必须调无参重载——调 clearCache(null) 会在 ConcurrentHashMap
        # 的 remove(null) 上抛 NPE。
        if key is None:
            self._native.clearCache()
        else:
            self._native.clearCache(key)

    def json(self, url, options=None):
        try:
            text = self._native.jsonText(url, json.dumps(options or {}, ensure_ascii=False, allow_nan=False))
        except Exception as e:
            _record_net_error(self._spider_id, "net.json %s 失败：%s: %s" % (url, type(e).__name__, e))
            raise
        return json.loads(text)

    def download(self, url, path, options=None):
        from java.io import File

        settings = json.dumps(options or {}, ensure_ascii=False, allow_nan=False)
        try:
            self._native.download(url, settings, File(str(path)))
        except Exception as e:
            _record_net_error(self._spider_id, "net.download %s 失败：%s: %s" % (url, type(e).__name__, e))
            raise

    @staticmethod
    def _parts(parts, options):
        """Java Result.parts() 的 [元数据 JSON, 内容] 拆成结果 dict：
        buffer==3 时内容是 bytes，buffer==2 时是 base64 字符串，
        其他是文本（与 Java 侧 parts() 同款）。"""
        metadata, content = parts
        result = json.loads(metadata)
        if "error" not in result:
            if options.get("buffer") == 3:
                content = bytes(content)
            elif not isinstance(content, str):
                content = list(content)
        result["content"] = content
        return result

    def req(self, url, options=None):
        options = {} if options is None else options
        settings = json.dumps(options, ensure_ascii=False, separators=(",", ":"))
        try:
            parts = self._native.reqParts(url, settings)
        except Exception as e:
            # Java 侧抛错：记下来再原样抛——蜘蛛自己吞掉时诊断里还能看到。
            _record_net_error(self._spider_id, "net.req %s 失败：%s: %s" % (url, type(e).__name__, e))
            raise
        result = self._parts(parts, options)
        if "error" not in result:
            # HTTP >= 400 时 Java 侧不抛错、只回 code：蜘蛛把它当空内容
            # 吞掉，同样记下来，否则诊断里只剩蜘蛛自己的“请求失败”。
            code = result.get("code")
            if code:
                try:
                    if int(code) >= 400:
                        _record_net_error(self._spider_id, "net.req %s 返回 HTTP %s" % (url, code))
                except (TypeError, ValueError):
                    pass
        else:
            _record_net_error(self._spider_id, "net.req %s 返回错误：%s" % (url, result.get("error")))
        return result

    def ws(self, url, options=None):
        """一次性 WebSocket：连上后若 options.data 有值就发出去，收集
        对方发回的消息直到对方关闭或超时（Java Net.wsParts 同款语义）。"""
        options = {} if options is None else options
        settings = json.dumps(options, ensure_ascii=False, separators=(",", ":"))
        try:
            parts = self._native.wsParts(url, settings)
        except Exception as e:
            _record_net_error(self._spider_id, "net.ws %s 失败：%s: %s" % (url, type(e).__name__, e))
            raise
        result = self._parts(parts, options)
        if "error" in result:
            _record_net_error(self._spider_id, "net.ws %s 返回错误：%s" % (url, result.get("error")))
        return result

    def connect(self, url, options, callback):
        """长连 WebSocket：事件经 Listener 回调（socket, 事件 dict），
        事件 dict 有 type/content/binary/code/reason/error。"""
        if not callable(callback):
            raise TypeError("connect requires a callable listener")
        options = {} if options is None else options
        settings = json.dumps(options, ensure_ascii=False, separators=(",", ":"), allow_nan=False)
        try:
            socket = self._native.connect(url, settings, _listener_class()(callback))
        except Exception as e:
            _record_net_error(self._spider_id, "net.connect %s 失败：%s: %s" % (url, type(e).__name__, e))
            raise
        return PySocketAdapter(socket)

    def batch(self, requests, limit=4):
        """并行发一批请求：requests 是 [{"url":..., "options":...}]，
        返回与之一一对应的结果 dict 列表。"""
        if not isinstance(requests, list) or isinstance(limit, bool) or not isinstance(limit, int) or limit < 1:
            raise ValueError("batch requires a request list and positive limit")
        for item in requests:
            if not isinstance(item, dict) or not isinstance(item.get("url"), str) or item.get("options") is not None and not isinstance(item["options"], dict):
                raise ValueError("Invalid batch request")
        if not requests:
            return []
        try:
            values = self._native.batchParts(json.dumps(requests, ensure_ascii=False, allow_nan=False), limit)
        except Exception as e:
            _record_net_error(self._spider_id, "net.batch 失败：%s: %s" % (type(e).__name__, e))
            raise
        results = [self._parts(value, item.get("options") or {}) for value, item in zip(values, requests, strict=True)]
        for item, result in zip(requests, results):
            if "error" in result:
                _record_net_error(self._spider_id, "net.batch %s 返回错误：%s" % (item.get("url"), result.get("error")))
        return results

    def map(self, items, mapper, limit=4):
        """并行映射：对 items 逐项调 mapper(item, index)，返回结果列表。
        Java 侧拿到的只是占位列表，真正的值由 Mapper.apply 写回本侧。"""
        if not isinstance(items, list) or not callable(mapper) or type(limit) is not int or not 1 <= limit <= 2147483647:
            raise ValueError("map requires a list, callable mapper and positive limit")
        items = list(items)
        if not items:
            return []
        from java.util import Collections

        results = [None] * len(items)
        try:
            self._native.map(Collections.nCopies(len(items), None), _mapper_class()(items, mapper, results), limit)
        except Exception as e:
            _record_net_error(self._spider_id, "net.map 失败：%s: %s" % (type(e).__name__, e))
            raise
        return results

    def cached(self, key, options, loader):
        """带缓存的加载：命中直接返回缓存的 JSON 值，未命中调 loader()
        取值并写缓存；loader 的返回值按 JSON 存取（包 cachedText 一层）。"""
        return json.loads(self.cachedText(key, options, loader))

    def cachedText(self, key, options, loader):
        """与 cached 同款、返回原始文本（不做 json.loads）。Java 侧存的
        是 loader 返回值的 JSON 编码（见 _loader_class），所以 loader
        返回字符串时这里拿到的是带引号的 JSON 文本——与 FongMi 同款语义。"""
        if not isinstance(key, str) or not key:
            raise ValueError("cached requires a nonempty string key")
        if not isinstance(options, dict):
            raise TypeError("cached requires an options dict")
        _cache_options(options, "cached")
        if not callable(loader):
            raise TypeError("cached requires a callable loader")
        try:
            return self._native.cached(key, json.dumps(options), _loader_class()(loader))
        except Exception as e:
            _record_net_error(self._spider_id, "net.cachedText %s 失败：%s: %s" % (key, type(e).__name__, e))
            raise

    def refresh(self, key, options, loader):
        """后台刷新缓存：调 loader() 取新值写缓存，不阻塞调用方、不返回值。
        loader 在 Java 线程池里跑，失败由 Java 侧吞掉。"""
        if not isinstance(key, str) or not key or not isinstance(options, dict) or not callable(loader):
            raise ValueError("refresh requires a key, options and callable loader")
        _cache_options(options, "refresh")
        try:
            self._native.refresh(key, json.dumps(options), _loader_class()(loader))
        except Exception as e:
            _record_net_error(self._spider_id, "net.refresh %s 失败：%s: %s" % (key, type(e).__name__, e))
            raise

    def openStream(self, url, options=None):
        """流式读：返回 PyStreamAdapter（类文件对象，read/迭代/.metadata）。
        调 Java 侧同步的 net.openStream(url, options)。"""
        return PyStreamAdapter(self._open_stream(url, options))

    def stream(self, source, options=None):
        """v1.0.72 PY-6：URL 入参返回 dict {code, headers, contentType,
        stream}（与 FongMi 同款形态）；stream 键是 _StreamChunks（可迭代、
        可 read()，兼容 v1.0.66 起的现行迭代器形态）。字节可迭代体走
        Java 侧 _streams 桥（无桥时报明确错，不静默当 URL 处理）。"""
        if isinstance(source, str):
            adapter = PyStreamAdapter(self._open_stream(source, options))
            result = {
                "code": adapter.code,
                "headers": adapter.headers,
                "contentType": adapter.contentType,
            }
            result["stream"] = _StreamChunks(adapter)
            return result
        if options is not None and (not isinstance(options, dict) or options):
            raise TypeError("Stream body does not accept request options")
        if isinstance(source, (bytes, bytearray, memoryview, dict)):
            raise TypeError("Stream body requires an iterable of bytes chunks (bytes/bytearray/memoryview/dict are not accepted as bodies)")
        if self._streams is None:
            raise RuntimeError("Stream bridge is unavailable")
        body = self._streams.body(_StreamBody(source))
        return {
            "code": 200,
            "headers": {},
            "contentType": "application/octet-stream",
            "stream": body,
        }

    def _open_stream(self, url, options):
        if not isinstance(url, str) or options is not None and not isinstance(options, dict):
            raise TypeError("Stream requires a URL and options dict")
        settings = json.dumps({} if options is None else options, ensure_ascii=False, allow_nan=False)
        try:
            # 有 _streams 桥时走它（与 FongMi _open_stream 同款调用形）；
            # 无桥时（系统 Python 冒烟 / 旧入口）回退 native.openStream，
            # 行为与 v1.0.66 一致。
            if self._streams is not None:
                native = self._streams.open(self._native, url, settings)
            else:
                native = self._native.openStream(url, settings)
        except Exception as e:
            _record_net_error(self._spider_id, "net.openStream %s 失败：%s: %s" % (url, type(e).__name__, e))
            raise
        try:
            code = json.loads(native.metadata()).get("code")
            if code:
                try:
                    if int(code) >= 400:
                        _record_net_error(self._spider_id, "net.openStream %s 返回 HTTP %s" % (url, code))
                except (TypeError, ValueError):
                    pass
        except Exception:
            pass
        return native

    def close(self):
        self._native.close()

    def __enter__(self):
        return self

    def __exit__(self, exc_type, exc_value, traceback):
        self.close()


class PyLocalAdapter:
    """包着 Java Local（com.github.catvod.utils.Local）的最小适配器。
    值以 JSON 存取（与 CatVod 协议一致）：set 时 dumps，get 时 loads。"""

    def __init__(self, native):
        self._native = native

    def get(self, key, default=None):
        value = self._native.get(key)
        return default if value is None else json.loads(value)

    def set(self, key, value):
        value = json.dumps(value, ensure_ascii=False, separators=(",", ":"), allow_nan=False)
        self._native.set(key, value)

    def delete(self, key):
        self._native.delete(key)

    def clear(self):
        self._native.clear()
