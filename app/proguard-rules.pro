# 全能影视 v1.0.12：R8 规则。
#
# 蜘蛛运行时是 DexClassLoader 动态加载外部 jar（TVboxOSC 做法），R8 在编译期
# 看不见 jar 里类的调用点——下面这几组 keep 是底线，删了会在真机上炸：
# - com.github.catvod.**：蜘蛛基类（Spider）及配套的 Net/Local/Js/Dialog/
#   Runtime/Proxy/Crypto/Json/Util。jar 里的蜘蛛类按完整类名 + 方法签名链接
#   它们，R8 一改名/一剪掉，加载时就 NoSuchMethodError / ClassNotFoundException。
# - okhttp3 / okio：jar 里的蜘蛛直接调 OkHttp（fty.jar 实测 53 处引用），
#   调用点在 jar 里、R8 同样看不见；整包 keep，代价约 400 个类。
# - com.google.gson：jar 里的蜘蛛直接调 Gson（Demo 的 <clinit> 第一件事
#   就是 new GsonBuilder()，fty.jar 也有多处引用）；App 自己用的 Gson 代码
#   被 R8 重写成混淆名所以 App 内部没事，但外部 jar 按原名找就找不到了。
#   v1.0.60 补：用户真机诊断链证实 Demo 加载时报
#   NoClassDefFoundError（Failed resolution of: Lcom/google/gson/GsonBuilder;），
#   查 dex 确认 v1.0.59 的 APK 里 com/google/gson 类是 0 个；与 okhttp3 /
#   okio 的 keep 同理，整包 keep。
-keep class com.google.gson.** { *; }
# - kotlinx.coroutines：jar 也可能引用（与主工程同版本），R8 默认规则会
#   保留主工程用到的部分；这里显式 keep 核心调度类，避免 jar 侧调用被剪。
# - androidx.annotation：@Keep 等注解本身。
# - coil / Coil 的 consumer 规则由 Coil 自带，这里不再重复。
# 其余代码（com.ayu.video.*、Compose、material3 等）按默认规则正常瘦身混淆。

-keep class com.github.catvod.** { *; }
# v1.0.58：com.fongmi.quickjs.WasmRuntime 是给外部蜘蛛 jar 补的最小兼容桩
# （见 WasmRuntime.java 注释），只被 jar 经 DexClassLoader 按名链接，R8
# 看不见调用点，不 keep 会被剪掉，真机加载 Demo 又炸回 NoClassDefFoundError。
-keep class com.fongmi.quickjs.** { *; }
# v1.0.61：Chaquopy（Python 蜘蛛）的 Java API（com.chaquo.python.*）由
# Python 侧按名调用，R8 看不见调用点；Chaquopy 自带 consumer 规则，这里
# 再显式 keep 一道（与 catvod / Gson 的 keep 同理）。
-keep class com.chaquo.python.** { *; }
# v1.0.32：Ijk 的 keep 已删——1.0.31 起 Ijk 整包移除（直播 FLV 改走
# ExoPlayer），tv.danmaku.ijk.media.player.* 不再存在，留着是死规则。
-keep class okhttp3.** { *; }
-keep class okio.** { *; }
# v1.0.68 sg0：Cash QuickJS 的 QuickJs.set(String, Class<T>, T) 只认接口
# （!type.isInterface() 即抛 UnsupportedOperationException）；R8 会把调用点
# 的 JsHostApi::class.java 特化成新方法里硬编码的合并类（v1.0.66 dex 里是
# sg0、v1.0.67 里是 zb0，都是 concrete final 类），导致 release 构建里所有
# drpy JS 蜘蛛 init 与 jar 蜘蛛 Js.eval 都在绑定步失败。接口本身 + 所有
# 实现类都 keep 住（实现类是 JsEngine.hostImpl() 的匿名类与 JsEval 的
# EvalHost，R8 不许合并/改名）；另见 JsEngine.bindHost() 的 Class.forName
# 动态解析（防 R8 常量传播错类）。与 v1.0.60 的 Gson keep 同类。
-keep interface com.ayu.video.JsHostApi { *; }
-keep class * implements com.ayu.video.JsHostApi { *; }
-keep class kotlinx.coroutines.CoroutineScope { *; }
-keep class kotlinx.coroutines.Dispatchers { *; }
-keep class kotlinx.coroutines.Job { *; }
-keep class kotlinx.coroutines.SupervisorJob { *; }
-keep class androidx.annotation.** { *; }

# R8 full mode 下 keep 住 Serializable 等的默认规则已在
# proguard-android-optimize.txt 里，不重复写。

# v1.0.103 猫爪 Node：JNI 桥方法名与 :node 进程 Service 类名被
# native/Manifest 按名引用，R8 不许改名/剪掉。
-keep class com.ayu.video.NodeBridge { *; }
-keep class com.ayu.video.NodeProcessService { *; }

# v1.0.106：Exo HLS 工厂反射加载，R8 必须保留
-keep class androidx.media3.exoplayer.hls.** { *; }
-keep class androidx.media3.exoplayer.source.DefaultMediaSourceFactory { *; }
