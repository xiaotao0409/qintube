// 离线构建: 本地预取仓库优先 (见 BUILD-LOG-OFFLINE.md), 远程仓库为后备.
// 构建时加 --offline 强制只用本地仓库, Gradle(Java) 不联网.
// 注意: pluginManagement 块内读不到文件顶层的 val, 所以路径写两遍.
pluginManagement {
    repositories {
        maven { url = uri("/home/hatch/workspace/tools/offline-maven-repo") }
        google(); mavenCentral(); gradlePluginPortal()
    }
}
dependencyResolutionManagement {
    repositories {
        maven { url = uri("/home/hatch/workspace/tools/offline-maven-repo") }
        google(); mavenCentral(); maven("https://jitpack.io")
    }
}
rootProject.name = "QinTube"
include(":app")
