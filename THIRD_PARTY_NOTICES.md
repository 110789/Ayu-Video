# 第三方依赖与许可证

> v1.0.15 起：依赖固定版本，见 `gradle/libs.versions.toml`。v1.0.61 起
> Python 蜘蛛按 FongMi/TV 的 chaquo 模块设计实现（见下表与 NOTES.md §54）；
> 本 App 按 GPL-3.0 分发（用户 2026-12-10 决定）。桥接代码
> （app/src/main/python/、PySpider.kt 等）是本 App 原创，未复制 FongMi
> 的源文件；参考项目 Pilipala9919/MarcoMovie（GPL-3.0）只参考思路与依赖
> 选择，未复制其代码。

| 依赖 | 版本 | 许可证 |
|---|---|---|
| Kotlin（org.jetbrains.kotlin） | 2.4.20 | Apache-2.0 |
| Android Gradle Plugin | 9.2.1 | Apache-2.0 |
| Compose BOM（androidx.compose） | 2026.09.00 | Apache-2.0 |
| androidx.core:core-ktx | 1.19.0 | Apache-2.0 |
| androidx.activity:activity-compose | 1.13.0 | Apache-2.0 |
| androidx.lifecycle:lifecycle-runtime-compose / lifecycle-viewmodel-compose | 2.11.0 | Apache-2.0 |
| androidx.datastore:datastore-preferences | 1.3.0 | Apache-2.0 |
| Coil（io.coil-kt:coil-compose） | 2.7.0 | Apache-2.0 |
| org.json:json | 20240303 | JSON License |
| QuickJS（app.cash.quickjs:quickjs-android，阶段 4 JS 引擎） | 0.9.2 | Apache-2.0 |
| QuickJS（app.cash.quickjs:quickjs-jvm，仅单元测试） | 0.9.2 | Apache-2.0 |
| jsoup（org.jsoup:jsoup，阶段 4 drpy 宿主函数） | 1.24.1 | MIT |
| CryptoJS（assets/js-host/crypto-js.js，随 App 打包的 JS 文件） | 4.2.0 | MIT |
| Gson（com.google.code.gson:gson，阶段 5 catvod 接口类 Json.java 用） | 2.11.0 | Apache-2.0 |
| Node.js 运行时（libnode.so，nodejs-mobile 社区构建 @comapeo/nodejs-mobile-react-native，v1.0.103 猫爪 Node 蜘蛛；构建时下载校验，不进源码包） | 18.20.4-2 | Node.js 许可证（MIT 式，含 V8 等第三方声明） |
| CatVodOpen / CatPawOpen 协议（v1.0.103 index.js.md5 导入与站接口协议参考，未复制源文件） | — | 见上游仓库 |
| FongMi/TV（github.com/FongMi/TV，v1.0.61 Python 蜘蛛的设计参考，chaquo 模块；v1.0.78 起 UI 版式参考；v1.0.85–v1.0.87 播放/解析逻辑参考（v1.0.87 按其 ParseJob 单任务选择、默认超级解析与 15 秒解析超时重做解析链）） | —（未复制源文件，见说明） | GPL-3.0 |
| TVBoxOS（github.com/q215613905/TVBoxOS，v1.0.77 起播放逻辑参考；v1.0.84–v1.0.87 蜘蛛线路解析语义参考（v1.0.87 按其 PlayFragment 的 parse/jx/playUrl 判定与 initParse 选择重做解析链）） | —（未复制源文件，只借逻辑并在代码/NOTES 注明来源） | AGPL-3.0 |
| Chaquopy（com.chaquo.python:chaquo，v1.0.61 Python 运行时与 Gradle 插件） | 17.2.0 | MIT |
| Chaquopy Python 3.12 运行时（标准库随 Chaquopy 全量打包，见说明） | 3.12 | PSF License |
| pip 包（v1.0.61，仅供 py 蜘蛛用：requests 2.32.3、beautifulsoup4 4.12.3、soupsieve 2.5、lxml 5.3.0、pycryptodome 3.21.0） | 见左 | Apache-2.0 / MIT / MIT / BSD / BSD |
| Material Icons（material-icons-core；AppIcons.kt 的 pathData 由此反汇编还原） | 随 Compose BOM | Apache-2.0 |
| JUnit（仅单元测试） | 4.13.2 | EPL-1.0 |
| QiyingBox v0.7（用户 2026-12-12 提供的源码包，无许可证文件；v1.0.98 只借三处逻辑思路——嗅探无后缀请求内容探测、配置相对地址补全、include/exclude 嗅探规则——未复制其代码/资源/名字，未打包其源码） | —（只借逻辑，见 NOTES §92） | 未声明 |

说明：

- 阶段 6–8 无新增依赖：WebView 嗅探用的是系统 WebView（Android 框架，
  不进依赖表）；LocalProxy 是纯 JDK socket 实现；EPG（XMLTV 解析）与
  备份/还原是纯 Kotlin + org.json（已在表内）。依赖版本仍以 `gradle/libs.versions.toml` 为准。
- v1.0.61 起 Python 蜘蛛新增依赖：Chaquopy（MIT）+ Python 3.12 运行时
  （PSF License）+ 5 个 pip 包（见上表）。Python 只选 3.12 一个版本，
  ABI 只留 arm64-v8a，pip 只装 py 蜘蛛真正要用的 5 个包；标准库随
  Chaquopy 全量打包（无按模块裁剪选项），体积取舍见 NOTES.md §54。
  FongMi/TV（GPL-3.0）是设计参考：本 App 的 py 蜘蛛按其 chaquo 模块的
  设计实现（Chaquopy 引擎 + Python 蜘蛛基类 + 宿主桥的同款分工），
  但未复制其源文件（直接复制那步被执行风险检查拦下，见 NOTES.md §54），
  桥接代码全部是本 App 原创；本 App 按 GPL-3.0 分发是用户 2026-12-10
  的决定。
- QuickJS 的 Android AAR 已核对：含 `jni/arm64-v8a/libquickjs.so`（854,224 B），
  另有 armeabi-v7a/x86/x86_64；最终 APK 里用 aapt2/unzip -l 再核对一次。
- quickjs-jvm 只进单元测试（testImplementation），不进 APK；它的 Linux .so
  链接 libc++.so.1 + libc++abi.so.1，沙箱里用 `apt-get install libc++1-18
  libc++abi1-18` 补齐（系统库，不进项目）；`app/build.gradle.kts` 里另有
  兜底：测试进程的 LD_LIBRARY_PATH 指到 Android SDK build-tools 自带的
  libc++.so.1（只有它，没有 libc++abi，单独不够）。
- CryptoJS 以 cdnjs 的 crypto-js 4.2.0 文件原样放进 assets（未改代码），
  node v24 实测 AES-CBC 往返、MD5、SHA256、HMAC、Base64 均通过；QuickJS
  没有 Web Crypto，JsEngine 在加载 CryptoJS 之前先求值一段垫片补
  `crypto.getRandomValues`（Math.random 版，只给站点加解密凑随机数用）。
- org.json 用的是 JSON License（MIT 风格，附加“The Software shall be used
  for Good, not Evil”条款），与 Android 内置 org.json 同 API，见
  `app/build.gradle.kts` 的 testImplementation 注释。
- 本 App 播放器：1.0.31 起直播 FLV 走 ExoPlayer（Media3），点播默认
  仍走系统 MediaPlayer。旧句“沿用系统 MediaPlayer，不用 Media3/ExoPlayer”已过期，删。
- Thunder/迅雷：闭源 SDK（libxl_thunder_sdk.so 等）无再分发授权、
  appKey 为他人凭据，本 App 不打包、不沿用；thunder:// 仅自写
  Base64 解码，磁力引擎以独立签名模块包形态接入（v1.0.106）。
