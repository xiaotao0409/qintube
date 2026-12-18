plugins { id("com.android.application"); id("org.jetbrains.kotlin.android") version "2.0.20" }

android {
    namespace = "com.qin.downloader"
    compileSdk = 34
    defaultConfig {
        applicationId = "com.qin.downloader"
        minSdk = 26; targetSdk = 34
        versionCode = 37; versionName = "0.5.13"
        buildConfigField("boolean", "IS_BETA", "false")
    }
    buildFeatures { buildConfig = true }
    // 统一签名: 全部版本 (debug/release) 都用项目自带 keystore, 避免不同构建机/调试签名不一致导致覆盖安装失败
    signingConfigs {
        create("qintube") {
            storeFile = rootProject.file("keystore/qintube.jks")
            storePassword = "CHANGE_ME"
            keyAlias = "qintube"
            keyPassword = "CHANGE_ME"
        }
    }
    buildTypes {
        getByName("debug") { signingConfig = signingConfigs.getByName("qintube") }
        getByName("release") { signingConfig = signingConfigs.getByName("qintube") }
        // 测试版: 独立包名 (.beta) + 名字带"测试版", 与正式版共存同机安装, 试验性改动先在这里验证
        create("beta") {
            initWith(getByName("debug"))
            applicationIdSuffix = ".beta"
            versionNameSuffix = "-beta"
            buildConfigField("boolean", "IS_BETA", "true")
            signingConfig = signingConfigs.getByName("qintube")
        }
    }
    // 按架构分包: arm64 版体积约为通用版的 1/3 (ffmpeg 库按架构拆开)
    splits {
        abi {
            isEnable = true
            reset()
            include("arm64-v8a")
            isUniversalApk = true
        }
    }
    // Java 与 Kotlin 的 JVM 目标必须一致 (JDK 17), 否则报
    // "Inconsistent JVM-target compatibility detected"
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}

dependencies {
    implementation("com.github.TeamNewPipe:NewPipeExtractor:v0.27.1") // NewPipeExtractor 解析 (JitPack, 官方最新)
    implementation("com.squareup.okhttp3:okhttp:4.12.0")         // 网络 / Range 分段
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")
    implementation("com.antonkarpenko:ffmpeg-kit-full:2.3.0")   // 合并音视频: arthenica 6.0 已下架, 用社区 fork (同 API, 包名 com.antonkarpenko.ffmpegkit)
    implementation("androidx.security:security-crypto:1.1.0-alpha06") // Cookie 加密存储
    implementation("androidx.appcompat:appcompat:1.7.0")
}
