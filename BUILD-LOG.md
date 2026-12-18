# QinTube 编译记录（2026-12-05）

## 结论

- **工具链：已就绪并验证可用**（JDK / Gradle / Android SDK 都装好、能运行）。
- **APK：未编译出来。** 卡在 Gradle 下载插件/依赖这一步，原因是**本机沙箱的网络权限把 Java 进程的直连 TCP 挡住了**（不是代码问题，也不是工具链问题）：需要用户在 Muse 设置 → Permissions → Direct network protocols 里把 `other_tcp` 从 Deny 改成 Ask/Allow，之后重跑一条命令即可继续。

## 工具链（装在 ~/workspace/tools/，共约 890MB）

| 组件 | 版本 | 路径 | 验证 |
|---|---|---|---|
| Temurin JDK | 17.0.21.1+2 | `~/workspace/tools/jdk` | `java -version` 正常 |
| Gradle | 8.7 | `~/workspace/tools/gradle` | `gradle --version` 正常 |
| Android SDK platform | android-34 (ext7 r03) | `~/workspace/tools/android-sdk/platforms/android-34` | android.jar 在位 |
| Android build-tools | 34.0.0 | `~/workspace/tools/android-sdk/build-tools/34.0.0` | `aapt2 version` → 2.19-10229193 |
| commandlinetools | 11076708 | `~/workspace/tools/android-sdk/cmdline-tools/latest` | 已解压（但见下方 sdkmanager 问题） |

磁盘实际情况与预估不同：根分区 150G、可用约 148G，不缺磁盘。所有安装 zip 在装完后已删除。
项目已写 `local.properties` 指向上述 SDK。Gradle 代理配置写在 `~/.gradle/gradle.properties`（从环境变量的 egress 代理解析，含认证，未记在此日志里）。

### 安装方式说明

- sdkmanager 本身跑不通：它用 Java 的 HttpURLConnection 连 dl.google.com，CONNECT 隧道阶段抛 `java.util.NoSuchElementException (HttpURLConnection.doTunneling0)` —— 代理对 Java 进程回的不是标准 HTTP 响应（见下），Java 的隧道解析直接崩。
- 因此 platform / build-tools 改用 curl 从 dl.google.com 下官方 zip（`platform-34-ext7_r03.zip`、`build-tools_r34-linux.zip`，URL 取自官方 repository2-1.xml）后手工解压成标准 SDK 布局，并放入标准 license 文件。布局已核对无误。

## 编译尝试（assembleDebug）

环境变量：`JAVA_HOME=~/workspace/tools/jdk`、`ANDROID_HOME=ANDROID_SDK_ROOT=~/workspace/tools/android-sdk`、`GRADLE_USER_HOME=~/.gradle`，命令：

```
~/workspace/tools/gradle/bin/gradle --no-daemon assembleDebug
```

（注：Gradle daemon 模式在本机不可用——客户端与 daemon 的本地 socket 通信同样被网络策略干扰，报 `Could not receive a message from the daemon`；用 `--no-daemon` + `GRADLE_OPTS=-Xmx1g` 让构建在客户端 JVM 内跑可绕过这一点。本机内存紧：总 7.9G，构建时可用仅约 600M。）

**编译停在第一步：解析根项目插件，还没进到编译代码。**确切错误：

```
Plugin [id: 'com.android.application', version: '8.5.2', apply: false] was not found in any of the following sources:
- Plugin Repositories (could not resolve plugin artifact 'com.android.application:com.android.application.gradle.plugin:8.5.2')
  Searched in: Google, MavenRepo, Gradle Central Plugin Repository
```

`--info` 日志显示 Gradle 的 Apache HttpClient 确实走了代理，但每个请求都：

```
I/O exception (java.net.SocketException) caught when processing request to
{tls}->http://hatch-egress-proxy:3128->https://repo.maven.apache.org:443: Connection reset
（plugins.gradle.org、dl.google.com 同样 Connection reset，重试多次全失败）
```

### 根因证据

用一段最小 Java 程序以原始 Socket 向代理发 CONNECT 请求，代理直接回了一段纯文本（不是 HTTP 响应）：

```
muse: Other TCP connections is turned off for this assistant. To allow it, ask the user to
open Muse settings -> Permissions -> Direct network protocols and switch other_tcp from Deny to Ask.
```

即：**curl / python 等被放行的程序经 egress 代理上网正常（已实测 dl.google.com、repo.maven.apache.org、plugins.gradle.org、jitpack.io 全部可达），但 Java 进程的 TCP 直连被沙箱权限 `other_tcp=Deny` 拦截**。Gradle、sdkmanager 都是 Java 程序，所以下载不了任何插件/依赖。这与代码无关，改代码没用。

## 放行后怎么继续（一条命令）

用户把 `other_tcp` 改成 Ask 或 Allow 后：

```
export JAVA_HOME=~/workspace/tools/jdk ANDROID_HOME=~/workspace/tools/android-sdk GRADLE_USER_HOME=~/.gradle GRADLE_OPTS="-Xmx1g"
cd ~/workspace/qin-tube && ~/workspace/tools/gradle/bin/gradle --no-daemon assembleDebug
```

成功后 APK 在 `app/build/outputs/apk/debug/app-debug.apk`。

## 另外发现的代码问题（静态检查，未改动源码）

依赖下载通了之后，Kotlin 编译大概率还会卡一处：

- `app/src/main/java/com/qin/downloader/download/SegmentedDownloader.kt` 合并分段时用了 `pf.inputStream().use { it.copyTo(out) }`，其中 `out` 是 `RandomAccessFile`，而 Kotlin 的 `InputStream.copyTo` 只接受 `OutputStream`，类型不匹配，会报编译错误。修法是把合并写出改走 `FileOutputStream(dest)` 或 `out.channel`，属源码逻辑修改，本次按要求未动。
- `ExtractorEngine.extract()` 目前是 `throw NotImplementedError(...)` 的桩，能编译、运行到解析时会抛错，属预期的未完成状态。

## v0.5.1 (2026-12-07)
- 赛跑解析转正: 中转与本地并行解析、谁先成功用谁 (先在 0.5.0-beta 测试版验证, Qin 确认后合入正式版); 两边都失败时回落完整串行链 (含浏览器页)。
- 新增 beta 构建类型: 包名 com.qin.downloader.beta / 名称「QinTube 测试版」, 与正式版共存, 后续试验先走测试版。

## v0.5.2 (2026-12-07)
- 其他解析方法开关 (Qin 要求): 中转 + 本地 NewPipe 之外的三条兜底路线各加一个独立开关, 在设置页「其他解析方法」区: 多客户端接口 / 网页数据解析 / 浏览器解析页。默认全开 = 原行为; 关掉的路线解析时直接跳过; 三个全关时赛跑失败直接报错, 不再走完整兜底链。开关存 AppSettings (fbInnertube/fbHtml/fbWebView), 经 ExtractorEngine.init 的 fallbackProvider 注入, 每次解析实时读取。
- 打包注意: 离线环境缺 lint-gradle 缓存, assembleRelease 需加 -x lintVitalRelease -x lintVitalAnalyzeRelease -x lintVitalReportRelease 跳过 lint。

## v0.5.3-beta (2026-12-07, 仅测试版)
- 微信兼容模式 (Qin 2026-12-06 晚上提的"微信问题", 实验功能, 只在测试版): 设置页新增「实验功能 (仅测试版)」区, 开关「微信兼容模式」——只下载 H.264 视频 + AAC 音频 (最高 1080p), 微信转发兼容最好; 没有 H.264 时自动按原有方式选。开关只在测试版显示 (BuildConfig.IS_BETA 判断), 正式版不显示、不生效。
- 实现: AppSettings 新增 wechatCompat (键名 "wechatCompat", 默认 false); FormatSelector.pickBest 新增 compat 参数 (默认 false, 原行为不变)——compat 为 true 时视频先只在 avc1 流里按现有规则选、音频先只在 mp4a 里选, 各自没有对应流时回退到原有选择逻辑, 保证开着开关也不会下不了; MainActivity 两处 pickBest 调用 (默认下载 / 按清晰度下载) 与 DownloadsActivity 重试处实时读 AppSettings.wechatCompat 传入。
- 限制 (已确认事实): H.264 视频在 YouTube 最高只到 1080p (1440p/2160p 只有 VP9/AV1), 所以开这个模式后 1080p 以上清晰度不可用; AAC 音频基本通用。
- 版本: 只升测试版到 0.5.3-beta / versionCode 27 (androidComponents 的 Variant API 在 beta 输出上改, beta 构建类型本身没有独立 versionCode); 正式版保持 0.5.2 / versionCode 26 不动, 本次未打包正式版。注意: beta 是独立 buildType, 任务名是 assembleBeta (不是 assembleBetaRelease); beta 为 debuggable, assemble 时不走 lintVital, 不用跳 lint。
- 构建: 一次通过 (1m 25s, 仅既有警告); APK ~/workspace/QinTube-Beta-v0.5.3.apk (arm64, 48,536,485 字节, 包名 com.qin.downloader.beta, 已用 aapt2 验证 versionCode 27 / versionName 0.5.3-beta, dex 内含 wechatCompat 与「微信兼容模式」文案)。中转未动 (中转只返回全量格式列表, 选流在 App 端做)。
- 建议 Qin 的测试方法: 测试版里打开 设置 → 实验功能 → 微信兼容模式, 下一个视频 (注意最高只有 1080p), 微信发一次看看; 同一个视频也可以关掉模式再下一份对照。之前那次失败后同一文件又能正常发出, 原因未明, 一次成功/失败都不能定论, 多试几个视频再看。

## v0.5.3 (2026-12-07)
- 微信兼容模式转正: 原测试版 v0.5.3-beta 的实验开关 (设置页「实验功能」区, 只认 H.264 视频 + AAC 音频, 最高 1080p, 无 H.264 时回退原选择) 经 Qin 拍板合入正式版。去掉 SettingsActivity 的 IS_BETA 门控, 正式版设置页设「微信兼容」区同样显示; 逻辑 (FormatSelector.pickBest 的 wechatCompat 参数) 本就全构建共用, 未改。版本号统一 0.5.3 / versionCode 27, 删除 build.gradle 里只升测试版的 androidComponents 覆盖 (beta 靠 versionNameSuffix 自动成 0.5.3-beta)。

## v0.5.4 (2026-12-07)
- 修复本地解析选流"认错编码"的根因 bug (Qin 实测: 中转下的能传微信、本地下的不能; 开了微信兼容模式也没用; NewPipe 官方 App 下的能传):
  ExtractorEngine.toOption 以前把 NewPipe 流的 format 名 (容器名 MPEG-4/WEBM/M4A) 排在真实 codec 前面当 codec 用,
  导致 FormatSelector 的编码排序 (avc1 优先/AAC 优先) 和微信兼容过滤 (只认 avc1/mp4a) 在本地 NewPipe 路线上全军覆没:
  排序退化为纯按码率挑 (常挑中 VP9), 音频甚至会优先 Opus; 中转/Innertube/网页路线用的是 mimeType/yt-dlp 的真实编码, 所以没事。
  改法: toOption 优先流自带 codec 属性 (avc1.640028/vp09../mp4a.40.2, 已查 NewPipeExtractor 0.27.1 的 VideoStream/AudioStream.getCodec 证实存在),
  format 名只作兜底; FormatSelector 的编码判断改 contains 匹配 (avc/h264、mp4a/aac、vp9/vp09、opus), 不再靠前缀。
- 效果: 不开微信模式时本地也恢复"H.264/AAC 优先"的原设计; 开了微信模式本地能真正挑中 H.264+AAC。

## v0.5.5 (2026-12-07)
- 文件名过滤补 # 和 % (DownloadService.safeName): Qin 实测+ffprobe 剖文件定案 —— 中转/0.5.4 下载的 H.264+AAC 文件
  被微信误报"请选择1秒以上的视频", 只因标题里的 "#shorts" 的 # 进了文件名, 微信按 URI 解析路径时在 # 处截断读不到元数据;
  改名即好。0.5.2 本地文件则是另一回事: H.264 + Opus 音频 (编码标注 bug 的音频半边), 改名救不了, 0.5.4 起重下即 AAC。
  YtDlpDownloader 同步修 (v0.2.9, TaskManager 两处 safeName)。

## v0.5.6 (2026-12-08)
- 媒体库记录当场写全: GallerySaver 保存时用 MediaMetadataRetriever 从成品文件读出时长/宽/高, 在 MediaStore insert 时
  一并写入 DURATION/WIDTH/HEIGHT 列, 不再等系统扫描补。根源证据 (2026-12-07 夜 Qin 送文件逐项 ffprobe):
  中转与本地下的同一视频文件内容完全一致 (同为 H.264+AAC, 码率/时长逐项相同), SnapTube 能传的文件也是同一批 Google 流
  (仅多一张封面图); 时好时坏、改名能好、等久能好, 全指向 Downloads 集合登记的视频在媒体库里的 DURATION 未被扫描补齐,
  微信选择器读到 0 才误报"请选择1秒以上的视频"。insert 若被个别机型拒绝附加列, 自动退回基本列重试, 保证先存进去。

## v0.5.7 (2026-12-08)
- 保存后按"系统实际文件名"扫描: 同一视频反复下载时 MediaStore 会把重名文件落盘为 "名字 (1).mp4",
  旧代码按原名拼路径 scanFile, 扫中的是旧文件, 新记录一直残缺 (微信读到时长 0 报"请选择1秒以上的视频")。
  改为 insert 后回查该行的 DISPLAY_NAME/DATA, 按真实路径扫描; 并在写完后二次 update 时长/宽高。
- 背景定案: A/B 实测存 Movies (视频集合) 连下多次都可直接传微信; Download (下载集合) 刚开始行、下多了坏。
  建议日常用 Movies 存储; 本版修复让 Download 路线也尽量稳, 但 Movies 是已验证路线。

## v0.5.8-beta (2026-12-18, 测试版, 未转正)
- 背景: Qin 节点出口被 YouTube 普遍标记, 匿名解析全线 LOGIN_REQUIRED, 中转也 502 机器人墙;
  Snaptube 登录小号却能一直下。实测: QinTube 新鲜登录后一次拿到 1080p, 马上又只剩 360p 兜底;
  没登录全灭。定案: Google 会话 Cookie 会轮换, 登录那一刻存下的静态快照重放几次就失效。
- 线程 bug: 赛跑本地选手在 IO 线程调 onPhase 改界面文字, 被系统判负, 备用路线赛跑阶段根本没跑。
  修: ExtractorEngine.extract 统一把 onPhase 切回主线程。
- 登录抓取抓不全 (Qin 怀疑属实): 旧逻辑任一页面加载完、只要有任一登录 Cookie 就保存返回,
  常在 youtube 域会话 Cookie 落盘前就存了。修: 只在 youtube.com 页面加载完 + 等 2 秒轮换后再抓;
  保存时 Toast 显示条数, 设置页显示 Cookie 条数 + 保存时间 (CookieStore 记时间戳)。
- 撞墙现刷: 赛跑+完整链全线撞机器人墙时, 后台打开一次 youtube.com 刷新 Cookie (CookieRefresher,
  隐藏 WebView, 等轮换 JS 跑完再抓), 成功后整轮重试一次; 顺利时不刷, 零额外耗时。
- 中转 Cookie 转发: 过期时间原写 0, Python Cookie 加载默认会丢弃过期时间为 0 的 Cookie (沙箱实测),
  中转可能一直等于没收到 Cookie。修: 写未来一年时间戳, youtube/google 两域各一份。

## v0.5.9-beta (2026-12-18, 测试版, 未转正)
- v0.5.8-beta 实测: Cookie 抓到 22 条带时间戳, 本地赛跑能赢 (线程修复生效),
  但连续 4 条全是本地 360p 先到 (最快 3.2s), 中转连通正常却从没赢过。
- 原因: 先到先得规则下, 弱客户端 3 秒回的 360p 把中转还没跑完的高清结果取消了;
  中转到底是慢还是撞墙, 旧规则下根本看不到。
- 改质量感知赛跑: 先到的最高只有 360p 且另一边没回时先存着等 (总上限 45s),
  另一边更高就用它; 失败/超时用存着的低清, 来源标注写明另一边的失败原因。
