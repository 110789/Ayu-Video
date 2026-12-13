pluginManagement {
    repositories {
        google()
        // Maven Central 官方 Google 镜像优先：CI 出口共用 IP 易被
        // repo.maven.apache.org 429 限流，镜像命中则不打源站；
        // 镜像没有的再落到 mavenCentral()。
        maven { url = uri("https://maven-central.storage-download.googleapis.com/maven2") }
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        // 同上：Maven Central 镜像优先，降低 CI 429（junit/org.json/
        // quickjs-jvm 等单测依赖都在镜像里），源站作兜底。
        maven { url = uri("https://maven-central.storage-download.googleapis.com/maven2") }
        mavenCentral()
        // v1.0.108 磁力 BT 引擎 jlibtorrent（FrostWire 官方 Maven）
        maven {
            url = uri("https://dl.frostwire.com/maven")
            content { includeGroup("com.frostwire") }
        }
    }
}

rootProject.name = "QuanNengYingShi"
include(":app")
