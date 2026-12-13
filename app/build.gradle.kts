import java.net.URI
import java.security.MessageDigest

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    // v1.0.61：Python 蜘蛛（Chaquopy 17.2.0，MIT）。一个 App 只能在一个模块里用
    // Chaquopy 插件，这里是 app 模块。见文件末尾的 chaquopy 块（版本 / pip）。
    alias(libs.plugins.chaquo.python)
}

android {
    namespace = "com.ayu.video"
    compileSdk = 37

    defaultConfig {
        applicationId = "com.ayu.video"
        minSdk = 26
        targetSdk = 37
        versionCode = 121
        versionName = "1.0.120"
        // v1.0.31：Ijk 已整包移除（见下）；只留 arm64-v8a 一个 ABI
        // （quickjs-android 的 .so 也只留 arm64，包瘦、用户手机就是 arm64）。
        ndk {
            abiFilters += "arm64-v8a"
        }
        externalNativeBuild {
            cmake {
                // libnode.so 依赖 libc++_shared.so，必须随包带（AGP 按 STL 打包）
                arguments += "-DANDROID_STL=c++_shared"
            }
        }
    }

    signingConfigs {
        // 可移植签名：工程根目录有固定 debug.keystore 时用它（本地已发版同签名、
        // 可覆盖安装；该文件不进公开仓库，.gitignore 已排除）。
        // 没有时（如 GitHub CI）回退 Android 默认 debug 签名，release 仍开 R8，
        // 只是签名与已发版不同、覆盖安装前需备份并卸载旧版。
        // 注意：必须用 rootProject.file——file() 相对 app/ 解析，找不到根目录的 keystore。
        if (rootProject.file("debug.keystore").exists()) {
            create("pinned") {
                storeFile = rootProject.file("debug.keystore")
                storePassword = "android"
                keyAlias = "androiddebugkey"
                keyPassword = "android"
            }
        }
    }

    buildTypes {
        release {
            // v1.0.12 瘦身：开 R8（minify + shrinkResources）。1.0.11 是 debug 包、
            // isMinifyEnabled=false，28,590 个类全打进去，dex 61MB。
            // 签名：有固定 keystore 用 pinned，没有用默认 debug（见上 signingConfigs）。
            // 注意：蜘蛛运行时是 DexClassLoader 动态加载外部 jar，R8 看不见
            // 它的调用点——proguard-rules.pro 里对 com.github.catvod.**、
            // okhttp3/okio 做了 keep，不要动那些规则。
            isMinifyEnabled = true
            isShrinkResources = true
            signingConfig = signingConfigs.findByName("pinned")
                ?: signingConfigs.getByName("debug")
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
    }

    // v1.0.103 猫爪 Node：JNI 桥（app/src/main/cpp）链接 libnode.so。
    // libnode.so 不进仓库/源码包，构建时由 fetchNodeRuntime 下载锁定版
    // @comapeo/nodejs-mobile-react-native 18.20.4-2（16KB 页对齐的
    // nodejs-mobile 社区构建）并校验 SHA-256 后放进 generated jniLibs。
    ndkVersion = "27.2.12479018"
    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }
    sourceSets {
        getByName("main") {
            jniLibs.directories.add(layout.buildDirectory.dir("generated/node-jniLibs").get().asFile.absolutePath)
        }
    }
    packaging {
        jniLibs {
            // libnode.so 63MB：不压缩存储，安装时直接映射，包体积如实涨。
            useLegacyPackaging = true
        }
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.ui.graphics)
    implementation(libs.compose.material3)
    implementation(libs.compose.material.icons.core)
    // v1.0.7：只留系统播放器，另一内核依赖已删（见 Engines.kt）
    // v1.0.31：直播 FLV 改走 ExoPlayer（Media3，见 ExoEngine.kt）——
    // IjkPlayer（jdpxiaoming 0.0.26）的原生层 av_application_on_http_event+24
    // 在所有 HTTP 打开都死（直接地址也死，见 NOTES.md §23/§24），整包移除，
    // 9MB 的 libijkwdzffmpeg.so 不再进 APK。Exo 的 OkHttpDataSource 跟随
    // 302 跳转、默认 ExtractorsFactory 自带 FlvExtractor；点播与 m3u8/mp4
    // 直播仍走系统播放器，不动（用户 2026-12-06 实测 Exo 点播在他手机上没用）。
    implementation(libs.media3.exoplayer)
    implementation(libs.media3.datasource.okhttp)
    // v1.0.106：DefaultMediaSourceFactory 反射加载 HlsMediaSource$Factory，
    // 缺 media3-exoplayer-hls 时 Exo 播 HLS 直接 ClassNotFoundException。
    implementation(libs.media3.exoplayer.hls)
    implementation(libs.okhttp)
    // v1.0.72 S10：Brotli 解压（okhttp-brotli，与 OkHttp 同版本；只对
    // JSON 文本请求生效，见 AppHttp.brotliJsonInterceptor）。
    implementation(libs.okhttp.brotli)
    // 海报真加载：Coil 开源图片库（AsyncImage），不用自己画渐变块冒充海报
    implementation(libs.coil.compose)
    // v1.0.15 阶段 2：设置存 DataStore（主题 / 动态取色）
    implementation(libs.androidx.datastore.preferences)
    // v1.0.15 阶段 4：JS 引擎（Cash App QuickJS）+ drpy 宿主函数用的 jsoup
    implementation(libs.quickjs.android)
    implementation(libs.jsoup)
    // v1.0.15 阶段 5：Gson（catvod 的 Json 上游实现用它）
    implementation(libs.gson)
    // v1.0.108 磁力 BT 引擎：jlibtorrent Android AAR（libtorrent 绑定，BSD）
    implementation("com.frostwire:jlibtorrent-android:2.1.3.3@aar")
    // v1.0.12 单元测试（纯 JVM 文件：BoxConfig / LivePlaylist / SpiderJson）
    testImplementation(libs.junit)
    testImplementation(libs.org.json)
    // v1.0.15 阶段 4：单元测试里真跑 QuickJS（JVM 版，含 Linux x86_64 .so），
    // 用本地 HttpServer + 模拟 drpy 脚本验分类/搜索/详情/播放全链路
    testImplementation(libs.quickjs.jvm)
}

// v1.0.15 阶段 4：quickjs-jvm 的 Linux .so 链接 libc++.so.1，沙箱 JDK
// 不自带；Android SDK build-tools 自带一份（同 soname），JVM 测试时指
// 过去才加载得起来。只影响 JVM 测试进程，不进 APK（APK 用 AAR 里
// arm64-v8a 的 .so，链 Android 自带的 libc++）。找不到时不报错，
// 测试会以 UnsatisfiedLinkError 明确失败。
// v1.0.18：两处兜底——① 这台沙箱上 local.properties 里的 sdk.dir 不进
// project.findProperty（实测 null），直接读文件；② libquickjs.so 还要
// libc++abi.so.1（它又要 libunwind.so.1），SDK build-tools 的 lib64
// 里没有、系统里也没有；从 Ubuntu 24.04 的 libc++abi1-18 /
// libunwind-18 .deb 里抽出来放在 ~/workspace/.toolchain/lib（随
// workspace 持久化，见 NOTES.md v1.0.18），有才加进 LD_LIBRARY_PATH。
tasks.withType<Test>().configureEach {
    val sdkDir = (project.findProperty("sdk.dir") as? String)
        ?: System.getenv("ANDROID_HOME")
        ?: System.getenv("ANDROID_SDK_ROOT")
        ?: rootProject.file("local.properties").takeIf { it.exists() }
            ?.readLines()
            ?.firstOrNull { it.trimStart().startsWith("sdk.dir=") }
            ?.substringAfter("=")
            ?.trim()
    val libDir = sdkDir?.let { dir ->
        listOf("36.0.0", "34.0.0", "35.0.0").map { v -> File("$dir/build-tools/$v/lib64") }
            .firstOrNull { File(it, "libc++.so.1").exists() }
    }
    val abiDir = rootProject.file("../.toolchain/lib")
        .takeIf { File(it, "libc++abi.so.1").exists() }
    val libDirs = listOfNotNull(libDir?.absolutePath, abiDir?.absolutePath)
    if (libDirs.isNotEmpty()) {
        val old = System.getenv("LD_LIBRARY_PATH").orEmpty()
        environment("LD_LIBRARY_PATH", (libDirs + listOf(old)).filter { it.isNotEmpty() }.joinToString(":"))
    }
}

// v1.0.61：Python 蜘蛛（Chaquopy 17.2.0，MIT）。
// 体积尽量小、只留正常运行所需的取舍（见 NOTES.md §54）：
// - Python 只选一个版本：3.12（本机只有 python3.12.3，buildPython 要求
//   构建机与目标主次版本一致，3.13 装不上；3.12 起只支持 64 位 ABI，
//   与本 App 只留 arm64-v8a 一致）。
// - 标准库：Chaquopy 插件整包打进，无按模块裁剪的选项——这部分省不掉，
//   如实记在这里，不谎称裁过；省体积的手段是下面两条（单 ABI + 最小 pip 集）。
// - pip 只装 py 蜘蛛真正要用的 7 个：requests（蜘蛛最常用的 HTTP 库，
//   顺带 urllib3/certifi/idna/charset-normalizer）、beautifulsoup4 +
//   soupsieve（HTML 解析）、lxml（etree，蜘蛛常用）、pycryptodome
//   （Crypto.Cipher.AES，加密源常用）、pyquery + cssselect（v1.0.68 补：
//   市面蜘蛛大量用 pyquery，FongMi 的 requirements 里也有它俩，
//   见 chaquo/runtime/requirements.txt：pyquery==2.1.0、cssselect==1.5.0）。
//   不要 numpy / cryptography / ujson / cachetools / cffi / pywasm /
//   yapf 等——“以后可能用”不装，用到再加。
// - 构建机走出口代理（build.sh 写的 gradle.properties 只管 Gradle 本身；
//   Chaquopy 的 pip 是独立 Python 进程，认环境变量里的代理，但它的 TLS
//   校验用 certifi 自带根证书、不认 JDK cacerts；出口代理做 TLS 中间人，
//   须把当时的 egress CA 路径经 --cert 告诉 pip，文件不存在时不加——
//   该路径在虚拟机替换后不变，变的只是里面的证书内容）。
chaquopy {
    defaultConfig {
        version = "3.12"
        buildPython("python3.12")
        pip {
            if (File("/etc/ssl/certs/hatch-egress-ca.pem").exists()) {
                options("--cert", "/etc/ssl/certs/hatch-egress-ca.pem")
            }
            install("requests==2.32.3")
            install("beautifulsoup4==4.12.3")
            install("soupsieve==2.5")
            install("lxml==5.3.0")
            install("pycryptodome==3.21.0")
            install("pyquery==2.1.0")
            install("cssselect==1.5.0")
        }
    }
}

// v1.0.103 猫爪 Node 运行时获取：锁定 @comapeo/nodejs-mobile-react-native
// 18.20.4-2（nodejs-mobile 社区 16KB 页对齐构建，Node 18.20.4）。
// 只抽 arm64-v8a 的 libnode.so，校验 SHA-256 后放 generated jniLibs；
// 缓存在工程 .node-runtime/（gitignore），二次构建不重下。
val fetchNodeRuntime by tasks.registering {
    val cacheDir = rootProject.file(".node-runtime")
    val outSo = layout.buildDirectory.file("generated/node-jniLibs/arm64-v8a/libnode.so")
    outputs.file(outSo)
    doLast {
        val expectedSha = "af5719d578bb26ca12f9778c5b8e2835970c86d242ed281f75434695774660ed"
        val cached = File(cacheDir, "libnode.so")
        fun sha256(f: File): String {
            val md = MessageDigest.getInstance("SHA-256")
            f.inputStream().use { input ->
                val buf = ByteArray(1 shl 20)
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    md.update(buf, 0, n)
                }
            }
            return md.digest().joinToString("") { "%02x".format(it) }
        }
        if (!cached.exists() || sha256(cached) != expectedSha) {
            cacheDir.mkdirs()
            val tgz = File(cacheDir, "nodejs-mobile-react-native-18.20.4-2.tgz")
            val url = URI(
                "https://registry.npmjs.org/@comapeo/nodejs-mobile-react-native/-/nodejs-mobile-react-native-18.20.4-2.tgz",
            ).toURL()
            println("fetchNodeRuntime: downloading $url")
            url.openStream().use { input -> tgz.outputStream().use { input.copyTo(it) } }
            // tar.gz 里只抽 arm64 libnode.so（用系统 tar，构建机为 Linux）。
            val proc = ProcessBuilder(
                "tar", "-xzf", tgz.absolutePath, "-C", cacheDir.absolutePath,
                "package/android/libnode/bin/arm64-v8a/libnode.so",
            ).redirectErrorStream(true).start()
            val out = proc.inputStream.readBytes().decodeToString()
            check(proc.waitFor() == 0) { "fetchNodeRuntime: tar 解包失败：$out" }
            val extracted = File(cacheDir, "package/android/libnode/bin/arm64-v8a/libnode.so")
            check(extracted.exists()) { "fetchNodeRuntime: tar 包里没有 arm64 libnode.so" }
            extracted.copyTo(cached, overwrite = true)
            check(sha256(cached) == expectedSha) {
                "fetchNodeRuntime: libnode.so SHA-256 不匹配（应 $expectedSha，实际 ${sha256(cached)}）"
            }
        }
        val dest = outSo.get().asFile
        dest.parentFile.mkdirs()
        cached.copyTo(dest, overwrite = true)
        println("fetchNodeRuntime: libnode.so ${dest.length()} bytes -> $dest")
    }
}
tasks.named("preBuild") { dependsOn(fetchNodeRuntime) }
