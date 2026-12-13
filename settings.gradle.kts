pluginManagement {
    repositories {
        google()
        // 只用 Maven Central 官方 Google 镜像，不加源站：
        // CI 出口共用 IP 被 repo.maven.apache.org 429 时，插件标记等
        // 镜像里没有的元数据查询落到源站会直接 429 失败（不是 404 跳过），
        // 镜像优先也救不了。全部依赖已核镜像有（junit/org.json/
        // quickjs/jsoup/coil/okhttp/gson/chaquopy/kotlin 插件均 200）。
        maven { url = uri("https://maven-central.storage-download.googleapis.com/maven2") }
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        // 同上：只走镜像，不加源站，防 CI 429。
        maven { url = uri("https://maven-central.storage-download.googleapis.com/maven2") }
        // v1.0.108 磁力 BT 引擎 jlibtorrent（FrostWire 官方 Maven）
        maven {
            url = uri("https://dl.frostwire.com/maven")
            content { includeGroup("com.frostwire") }
        }
    }
}

rootProject.name = "QuanNengYingShi"
include(":app")
