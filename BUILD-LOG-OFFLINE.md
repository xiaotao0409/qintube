# QinTube 离线构建记录（2026-12-05）

## 结论：成功

APK 已编出并通过 aapt2 验证：

- **APK**：`app/build/outputs/apk/debug/app-debug.apk`，**216 MB**
- `aapt2 dump badging`：`package: name='com.qin.downloader' versionCode='1' versionName='0.1.0'`
  `sdkVersion:'26'` `targetSdkVersion:'34'` `compileSdkVersion:'34'`
- 全程没有改动用户设置，`other_tcp` 仍为 Deny，Gradle（Java）全程没有联网。

216 MB 偏大的原因：ffmpeg-kit-full 包含全部 ABI（arm64-v8a + armeabi-v7a）及 FFmpeg 全套 native 库。
后续可瘦身：按 ABI 分包（`splits.abi`）或只保留 arm64-v8a，估计可压到约 60–80 MB。v1 先求能装能跑。

## 做法：curl/python 预取依赖 → 本地 Maven 仓库 → Gradle 离线构建

### 1. 依赖解析器（新写，`~/workspace/tools/offline-resolve.py`）

纯 Python + urllib（经 egress 代理上网正常），递归解析 POM：
- 从 `dl.google.com/dl/android/maven2`、`repo.maven.apache.org/maven2`、
  `plugins.gradle.org/m2`、`jitpack.io` 下载 POM，递归解析 `<dependencies>`、
  父 POM 链和 `<dependencyManagement>`；
- 建成本地 file:// Maven 仓库 `~/workspace/tools/offline-maven-repo`
  （标准 group/artifact/version 布局），最终 **769 个文件，约 355 MB**；
- 种子：两个 AGP/Kotlin 插件 marker + 8 个应用依赖；构建中每缺一个就追加种子再跑。

### 2. 解析器修的两个真 bug（否则缺一半依赖）

- **`${project.version}` 被父 pom 污染**：旧代码用 `setdefault` 填 `project.groupId/version`，
  父链里的 `oss-parent:9` 会把 `project.version` 写成 `9`，导致 netty 等解析成
  `org.sonatype.oss:netty-codec:9` 这种不存在的坐标。改为父链合并后强制用当前 artifact 的值覆盖。
- **BOM 导入没跟进**：`<dependencyManagement>` 里 `scope=import, type=pom` 的条目
  （如 `protobuf-bom:3.22.3`、`kotlin-gradle-plugins-bom:2.0.20`）原来被跳过，
  Gradle 解析父 pom 时缺这些 pom 会直接失败。改为递归下载并合并其 dependencyManagement。

### 3. 构建中逐个补上的缺失项（都是 POM 依赖里没有、构建时才现身的）

| 缺失 | 原因 | 处理 |
|---|---|---|
| `com.arthenica:ffmpeg-kit-full:6.0` | **已从 Maven Central 下架**（ffmpeg-kit 2025-04 退役，6.0 二进制已移除） | 换社区 fork `com.antonkarpenko:ffmpeg-kit-full:2.3.0`（FFmpeg 8.1.3，API 相同，包名改为 `com.antonkarpenko.ffmpegkit`）；`Merger.kt` 的 import 和 `app/build.gradle.kts` 一并改了 |
| `io.netty:netty-*:4.1.93.Final` 等 | 上述解析器 bug | 修解析器后重跑补齐 |
| `kotlin-stdlib:1.9.22`、`kotlin-reflect:1.9.22`、`bcutil-jdk18on:1.77`、`commons-io:2.13.0`、`txw2:2.3.2` 等 | 版本经 BOM/父 pom 间接而来，首轮漏网 | 直接加种子补下 |
| `androidx.lifecycle:lifecycle-common:2.6.2`、`lifecycle-livedata-core:2.6.1`、`appcompat-resources:1.7.0` | appcompat 运行时传递依赖，首轮漏网 | 直接加种子补下 |
| `com.android.tools.build:aapt2:8.5.2-11315950` | AGP 构建时直接要的带 `linux` 分类器的 jar，不在任何 POM 依赖里 | curl 从 dl.google.com 下 `aapt2-8.5.2-11315950-linux.jar` + pom 放进本地仓库 |
| `org.jetbrains.kotlin:kotlin-build-tools-impl:2.0.20` | Kotlin 插件内部构建工具链依赖 | 加种子补下 |

### 4. 代码/配置修的三处编译错误（按报错逐项修，未改逻辑）

- `OkHttpDownloader`：`Request.httpMethod()` 在 NewPipeExtractor 0.24 返回 **String** 不是枚举，
  原代码按 `RequestMethod.GET` 枚举比较，改成字符串比较。
- `ExtractorEngine`：`Stream` 没有 `contentLength`（流地址不带文件大小），`approxSize` 改填 0，
  大小由分段下载器探测；`format?.name` 改为 `format?.getName()`（MediaFormat 枚举字段与 `name()` 冲突风险）。
- `app/build.gradle.kts`：加 `compileOptions` + `kotlinOptions { jvmTarget = "17" }`，
  否则报 `Inconsistent JVM-target compatibility detected (Java 1.8 vs Kotlin 17)`。

### 5. 构建命令（最终能用的）

```bash
export JAVA_HOME=~/workspace/tools/jdk ANDROID_HOME=~/workspace/tools/android-sdk \
  ANDROID_SDK_ROOT=~/workspace/tools/android-sdk GRADLE_USER_HOME=~/.gradle-offline \
  GRADLE_OPTS="-Xmx1g"
cd ~/workspace/qin-tube
~/workspace/tools/gradle/bin/gradle --no-daemon --offline \
  --project-cache-dir ~/.gradle-offline/project-cache assembleDebug
# BUILD SUCCESSFUL in 3m 12s, 36 actionable tasks
```

`settings.gradle.kts` 已改成本地仓库优先（远程为后备），见该文件。

### 6. 构建中踩的三个环境坑

- **daemon 通信被挡**：`gradle.properties` 里一旦有 `org.gradle.jvmargs`，
  即使加 `--no-daemon` 也会另起 single-use daemon，报 `The first result from the daemon was empty`。
  解法：删掉该行，堆大小走 `GRADLE_OPTS=-Xmx1g`（文件里已留注释说明）。
  （Kotlin 编译时另有 `Failed connecting to the daemon / Daemon compilation failed` 的警告，
  但构建自动回退到进程内编译，最终仍成功。）
- **并行构建抢锁**：同一时间另有进程在同一项目跑 `assembleDebug`（在线版），
  多次报 `Timeout waiting to lock ... fileHashes` / `journal-1`。
  解法：我的构建改用独立的 `GRADLE_USER_HOME=~/.gradle-offline` 和
  `--project-cache-dir ~/.gradle-offline/project-cache`，不再共用锁。
  （中途还杀过一个 17:07 启动、无 `--offline`、注定因 Java 联网被挡而失败的旧 Gradle 进程 PID 8196。）
- **中途服务重启一次**：`/tmp` 下的构建日志被清空，`app/build` 目录也一度消失；
  之后构建日志改写到项目内的 `build-offline.log`，离线仓库与工具链未受影响。

## 还没验证的事（需要真机）

- APK 只在 aapt2 层面验证了包名/版本/权限，**未在真机安装运行**。
  首次运行最可能出问题的点：NewPipeExtractor 0.24.3 解析是否还能用（YouTube 改版频繁）、
  ffmpeg-kit fork 的 native 库加载、以及前台 Service 在目标机型上的通知权限。
- 建议 Qin 在手机上装一次，粘贴一个公开 YouTube 链接走一遍“解析 → 选 1080p → 下载 → 合并”，
  把报错或卡住的步骤发回来再修。
