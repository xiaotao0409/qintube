# QinTube

一个自用的 YouTube 安卓下载器。起因很简单：现成工具解析等待太久，于是自己写了一个，目标是**解析快、默认 1080p、音视频合并成单个文件**，下载完能直接发微信。

> 个人项目，代码以能用为准，不保证对所有网络环境都有效。YouTube 的机器人验证（bot wall）会随出口 IP 和时间变化，见文末「已知限制」。

## 功能

- 粘贴链接解析，列出各清晰度（默认 1080p 一键下载，也可手动选档）
- 音视频分离流自动合并为单个 MP4（FFmpeg `-c copy`，不重编码）
- 自写 OkHttp 16 段 Range 并行下载引擎，支持断点续传，合并前校验文件大小
- 下载队列、进度、失败原因、点按重试
- 微信模式（设置开关，默认关）：强制 H.264 + AAC、上限 1080p，避免微信拒收
- 保存到系统 Movies 目录（MediaStore），相册可见、可直发微信
- 正式版与测试版（包名加 `.beta` 后缀）可同机共存，实验功能先在测试版验证

## 解析架构

解析是这个项目最折腾的部分，采用**赛跑**模式：两条路线同时开跑，质量感知地取结果（先到的若只有 ≤360p，会等另一边的高清结果，上限 20 秒）。

1. **自建中转**（`relay/`）：跑在家里 OpenWrt 路由器 Docker 里的 yt-dlp 服务，只解析出流地址返回手机，视频字节由 googlevideo 直达手机，不经过中转。带口令鉴权。
2. **本地解析**：NewPipeExtractor → 多客户端 Innertube（轮换 VR/电视/iOS 等身份）→ 网页数据 → 可见 WebView 兜底。
3. **登录态**：App 内 WebView 登录小号抓取 Cookie（加密存储），撞机器人墙时现刷 Cookie 重试一次；Cookie 也会转发给中转使用。**请勿使用主账号。**

## 目录结构

```
app/                  安卓 App（Kotlin）
  src/main/java/com/qin/downloader/
    ui/               界面（首页 / 下载列表 / 设置 / 登录页）
    extractor/        解析层（赛跑调度、中转客户端、多客户端、网页、WebView）
    download/         16 段并行下载引擎、FFmpeg 合并、MediaStore 保存
    login/            WebView 登录与 Cookie 抓取/刷新
    potoken/          PO token 生成（移植自 NewPipe，GPLv3）
    settings/         设置与加密存储
relay/                自建解析中转
  relay.py            中转服务本体（yt-dlp 解析 + HTTP 接口）
  docker/             Dockerfile、离线镜像重拼脚本、部署说明
  docker-compose-bgutil.yml   中转 + bgutil PO token 生成器的编排
BUILD-LOG.md          构建与排障记录
```

## 构建

环境：JDK 17、Gradle 8.7、Android SDK 34（compileSdk 34，minSdk 26）。

```bash
./gradlew assembleRelease   # 正式版 com.qin.downloader
./gradlew assembleBeta      # 测试版 com.qin.downloader.beta
```

签名：`app/build.gradle.kts` 里的 keystore 路径和密码是占位符（`CHANGE_ME`），构建前换成自己的 keystore。注意覆盖安装要求签名一致，换 keystore 后需卸载重装。

主要依赖：NewPipeExtractor、OkHttp、kotlinx-coroutines、ffmpeg-kit（社区 fork）、AndroidX Security Crypto。

## 中转部署（可选）

中转不是必需的，没有中转时 App 走本地解析。部署方式见 `relay/docker/说明.md`，要点：

- Docker 运行，监听 8765，环境变量 `RELAY_TOKEN` 设口令，App 设置里填同一个
- App 里填中转地址（如 `http://192.168.1.1:8765`）和口令即可启用赛跑
- `relay/docker-compose-bgutil.yml` 是中转 + bgutil PO token 生成器的双容器编排（生成器仅内网可见）

## 已知限制（2026-12 实测）

- 某些代理节点出口会被 YouTube 标记：匿名解析全线机器人墙，yt-dlp（含中转 + PO token）只能拿到故事板/360p 半残清单。登录小号能缓解但不保证恢复高清。
- NewPipeExtractor v0.27.1 的 `setPoTokenProvider` 是空实现，`potoken/` 的生成器在当前提取器上不会被调用，保留作后续适配。
- 下载速度上限由网络节点决定；16 段并行对慢节点无能为力。
- 中转偶发局域网不可达（原因未确认，疑似手机代理劫持 LAN 流量），赛跑模式可掩盖其影响。

## 许可

个人项目。`potoken/` 部分移植自 [NewPipe](https://github.com/TeamNewPipe/NewPipe)（GPLv3），解析依赖 [NewPipeExtractor](https://github.com/TeamNewPipe/NewPipeExtractor)（GPLv3）。其余代码仅供学习参考。

请遵守 YouTube 服务条款，仅下载你有权保存的内容。
