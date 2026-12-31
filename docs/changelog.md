# 变更记录（Changelog）

> **维护规则**：每次修改需求、新增功能、修复缺陷或调整 CI 前，先在本文件顶部追加记录（写明动机、方案、涉及文件与待验证项），验证完成后回填实际结果与提交哈希。详见 [AGENTS.md](../AGENTS.md)。

## 记录模板

```markdown
### YYYY-MM-DD | [需求/缺陷/优化/CI/文档] 简短标题
- **问题/动机**：说明原因或复现现象。
- **方案**：说明具体改动。
- **涉及文件**：列出主要路径。
- **验证**：待验证项 / 实际结果与提交哈希。
```

---

## 未发布（Unreleased）

---

## v1.1.1（2026-12-31）

### 2026-12-31 | [发布] 升级版本号至 1.1.1
- **问题/动机**：发布 Android 4.4 老电视/盒子开机自启失效缺陷修复版本。
- **方案**：`versionCode` 升至 `4`，`versionName` 升至 `"1.1.1"`，归档 `docs/changelog.md` 与 `docs/development-log.md`，打标 `v1.1.1` 触发 GitHub Release 自动发布。
- **涉及文件**：`app/build.gradle.kts`、`docs/changelog.md`、`docs/development-log.md`。
- **验证**：`.\gradlew.bat testDebugUnitTest assembleRelease` 与 `extract_release_notes.py v1.1.1` 全部通过；标签 `v1.1.1` 已推送至 `origin`。

### 2026-12-31 | [缺陷] 加固 Android 4.4 电视开机自启广播覆盖、防清理复检与自启诊断记录
- **问题/动机**：在 Android 4.4 老电视/盒子断电冷启动或重启后，仅监听 `BOOT_COMPLETED` / `QUICKBOOT_POWERON` 易被国产电视 ROM 自启管理拦截或延迟丢弃，且部分电视开机后 15~30 秒会执行开机内存清理杀掉刚启动的服务；同时缺少持久化自启记录，难以在诊断页确认开机广播是否到达。
- **方案**：
  - 在 `AndroidManifest.xml` 中为 `BootReceiver` 主开机过滤器增加高优先级 `android:priority="1000"`，补全 `LOCKED_BOOT_COMPLETED` / `REBOOT` / `USER_PRESENT` / `ACTION_POWER_CONNECTED` / `DREAMING_STOPPED` / `TIME_SET`，并新增 Android 4.4–6.0 开机联网/挂载存储兜底过滤器（`CONNECTIVITY_CHANGE`、`WIFI_STATE_CHANGED`、`wifi.STATE_CHANGE`、`MEDIA_MOUNTED`）。
  - 在 `BootReceiver.kt` 中抽离可测试的启动策略（按 API 版本与服务运行态去重，API 31+ 仅允许系统豁免广播后台拉起），开机拉起后通过 `AlarmManager` 安排一次延迟 35 秒的 `BOOT_WATCHDOG` 复检以对抗系统开机清理，并在 `AppPrefs` 持久化最近 5 条自启触发记录供 `DiagnosticsActivity` 展示。
  - 在 `DlnaService.kt` 中改用 `ServiceCompat.startForeground(..., FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)` 适配 Android 14+，动态监听 `ACTION_SCREEN_ON` 在待机唤醒时补发 SSDP Alive，并重写 `onTaskRemoved` 在开启自启时通过延迟闹钟自恢复。
- **涉及文件**：`app/src/main/AndroidManifest.xml`、`app/src/main/java/com/kitcast/tv/service/BootReceiver.kt`、`app/src/main/java/com/kitcast/tv/service/DlnaService.kt`、`app/src/main/java/com/kitcast/tv/config/AppPrefs.kt`、`app/src/main/java/com/kitcast/tv/diag/DiagLog.kt`、`app/src/main/java/com/kitcast/tv/ui/SettingsActivity.kt`、`app/src/test/java/com/kitcast/tv/service/BootStartupPolicyTest.kt`、`docs/architecture.md`、`docs/changelog.md`。
- **验证**：
  - `.\gradlew.bat testDebugUnitTest assembleDebug` 全部通过（含新增 `BootStartupPolicyTest` 8 项单测，覆盖 API 19/31/34 广播策略、运行态去重与复检防循环）。
  - 在官方 Android 4.4.2 (API 19) 模拟器 `tv_api19` 实测冷启动重启（`adb reboot`，全程不手动打开界面）：`USER_PRESENT`、`TIME_SET`、`BOOT_COMPLETED` 自动拉起前台 `DlnaService`（`isForeground=true`，绑定 `10.0.2.15:49152` + SSDP `239.255.255.250:1900`），直连 `/device.xml` 返回完整 `MediaRenderer` 描述，`kitcast_prefs.xml` 正常持久化 `boot_trigger_history`；模拟停止服务后触发 `BOOT_WATCHDOG` 成功自动拉回前台服务。

---

## v1.1.0（2026-12-31）

### 2026-12-31 | [发布] 升级版本号至 1.1.0
- **问题/动机**：发布包含投屏音轨/字幕切换（含 DIDL-Lite 外挂字幕）、断流自动重连与 GENA 状态同步、解码兼容/软解/三档画面比例、Android 4.4 纯 Java 现代 TLS 1.2/1.3 支持、全量运行期异常日志规范化及 B站实测修复的功能版本。
- **方案**：`versionCode` 升至 `3`，`versionName` 升至 `"1.1.0"`，归档 `docs/changelog.md` 与 `docs/development-log.md`，打标 `v1.1.0` 触发 GitHub Release 自动发布。
- **涉及文件**：`app/build.gradle.kts`、`docs/changelog.md`、`docs/development-log.md`、`docs/architecture.md`。
- **验证**：`.\gradlew.bat testDebugUnitTest assembleRelease` 与 `extract_release_notes.py v1.1.0` 全部通过；标签 `v1.1.0` 已推送至 `origin`。

### 2026-12-31 | [缺陷] 修复切新投屏沿用上次降级内核及原生播放器报错后循环触发 `-38`
- **问题/动机**：B站投屏实测日志显示，上一次播放切过原生播放器后，新投屏仍沿用 `MEDIAPLAYER`；且原生 `MediaPlayer` 报错后未释放实例，导致进度定时器反复触发 `error (-38, 0)` 刷屏。
- **方案**：`PlayerActivity.onPlayMedia()` 与 `onNewIntent()` 重置为 `AppPrefs.playerEngine`；`MediaPlayer.setOnErrorListener` 报错后立即调用 `releaseAllPlayers()` 避免状态 `-38` 循环报错。
- **涉及文件**：`app/src/main/java/com/kitcast/tv/player/PlayerActivity.kt`。
- **验证**：`.\gradlew.bat testDebugUnitTest` 全部通过。

### 2026-12-31 | [优化] 禁止静默吞异常，全量记录运行期错误日志
- **问题/动机**：代码库中多处 `catch (_: Throwable) {}` 在运行期静默吞掉异常，导致线上/电视实测排障困难。
- **方案**：
  - 在 `AGENTS.md` 新增「异常与日志规范（禁止吞异常）」硬性规则。
  - 为 `DiagLog.w` 增加 `tr: Throwable? = null` 参数以记录完整异常信息与堆栈。
  - 全面排查并改造 `KitCastApp`、`DiagLog`、`DlnaController`、`DlnaHttpServer`、`SsdpServer`、`UpnpXml`、`NetworkUtils`、`Tls12Compat`、`OkHttp3DataSource`、`PlayerActivity`、`DlnaService`、`DiagnosticsActivity` 中所有静默 `catch` 块，统一输出带上下文的 `DiagLog.w` / `DiagLog.e`。
- **涉及文件**：`AGENTS.md`、`docs/changelog.md` 及上述 12 个源码文件。
- **验证**：`.\gradlew.bat testDebugUnitTest` 全部通过；全局正则排查确认业务代码零 `catch (_: Throwable)` 静默吞异常。

### 2026-12-31 | [文档] 明确 `X.Y.Z` 版本号演进规则
- **问题/动机**：统一后续发版的版本号递增标准，避免架构变更、功能新增与缺陷修复的版本号口径不一致。
- **方案**：
  - 在 `AGENTS.md` 与 `docs/README.md` 固化版本号规则：第一位为系统架构版本号（重点架构变更递增）、第二位为功能版本号（新增功能递增）、第三位为 Bug 修复版本号（修复 Bug 递增），发版时同步递增 `versionCode` 与 `versionName`。
- **涉及文件**：`AGENTS.md`、`docs/README.md`、`docs/changelog.md`。
- **验证**：文档规则已写入并核对一致。

### 2026-12-31 | [CI] 发布工作流自动携带版本演进文档与变更正文
- **问题/动机**：此前 GitHub Release 仅附带 APK 与 `SHA256SUMS.txt`，发布说明为写死模板，未能同步呈现该版本的演进记录与完整变更/开发文档。
- **方案**：
  - 新增 `scripts/extract_release_notes.py`，按标签提取 `docs/changelog.md` 对应 `## vX.Y.Z` 章节生成 `RELEASE_NOTES.md`（未命中时回退至 `## 未发布` 或默认提示）。
  - 更新 `.github/workflows/release.yml`，将 `docs/changelog.md` 与 `docs/development-log.md` 复制为 `CHANGELOG.md` / `DEVELOPMENT-LOG.md` 纳入 `SHA256SUMS.txt` 并随 APK 一同上传，存在既有 Release 时同步更新正文。
  - 在 `AGENTS.md`、`docs/README.md`、`docs/architecture.md` 固化发版前归档文档的规则。
- **涉及文件**：`scripts/extract_release_notes.py`、`.github/workflows/release.yml`、`AGENTS.md`、`docs/README.md`、`docs/architecture.md`、`docs/changelog.md`。
- **验证**：已通过 `python -m py_compile scripts/extract_release_notes.py`、`PyYAML` 解析校验 `.github/workflows/release.yml`（7 个步骤正常），以及 `v1.0.1`（`tag:v1.0.1`）、`v1.0.0`（`tag:v1.0.0`）、`v9.9.9`（`fallback:unreleased`）三组提取测试；待按需提交推送。

### 2026-12-31 | [优化] 检测到设备不支持视频/音频编码（如 Android 4.4 播放 H.265/HEVC）时给出明确提示
- **问题/动机**：Android 4.4 设备不含 H.265/HEVC 解码器，投屏 H.265 流且无法自动回退原生播放器时会停留在纯黑屏仅出声，用户无法得知原因。
- **方案**：在 `PlayerActivity.kt` 的 `onTracksChanged` 中识别未选中的视频/音频轨编码名称（如 `H.265/HEVC`、`VP9`、`AV1`、`杜比视界`、`AC-3`、`DTS`）；当无法继续回退时，视频不支持直接在错误浮层展示具体编码与 H.264 转码建议，音频不支持弹出长提示而不打断画面。
- **涉及文件**：`app/src/main/java/com/kitcast/tv/player/PlayerActivity.kt`、`app/src/test/java/com/kitcast/tv/player/PlayerRecoveryTest.kt`。
- **验证**：`.\gradlew.bat testDebugUnitTest assembleDebug` 全部通过，已更新安装至 Google 4.4 模拟器 `tv_api19`。

### 2026-12-31 | [缺陷] 修复 Android 4.4 播放现代 HTTPS（AES-GCM / ECDSA / TLS 1.3）片源握手失败
- **问题/动机**：在 Android 4.4（API 19）模拟器实测飞牛影视投屏 `https://nas.hao2yue.top:1314/...` 时，服务端仅接受现代 AEAD 套件（如 `ECDHE-ECDSA-AES128-GCM-SHA256`）并拒绝 CBC 套件，而 Android 4.4 系统自带 OpenSSL 1.0.1e 不支持 AES-GCM/ChaCha20，导致 `SSLHandshakeException (sslv3 alert handshake failure)` 无法播放。
- **方案**：
  - 引入纯 Java 的 BouncyCastle TLS 引擎（`bcprov-jdk15to18:1.78.1` + `bctls-jdk15to18:1.78.1`，零 `.so`，完全兼容 API 19），在 `Tls12Compat.kt` 中为 Android 4.4–5.x 实例化 `BouncyCastleJsseProvider` 的 `SSLContext`，支持 TLS 1.2/1.3 与 `AES-GCM` / `ChaCha20` / `ECDSA`。
  - 在 `PlayerActivity.kt` 中避免对 `SSLException` 反复自动重连，并在 API < 21 下避免将 `https://` 流自动切至不支持现代 TLS 的原生 `MediaPlayer`。
- **涉及文件**：`app/build.gradle.kts`、`app/src/main/java/com/kitcast/tv/net/Tls12Compat.kt`、`app/src/main/java/com/kitcast/tv/player/PlayerActivity.kt`。
- **验证**：`.\gradlew.bat testDebugUnitTest assembleDebug` 通过；在 Google 4.4（API 19）模拟器上实测连接 `https://nas.hao2yue.top:1314` 握手成功并完整解析出 `video/avc (1920x1080)` 媒体轨。

### 2026-12-31 | [需求] 支持投屏播放页切换音轨与字幕（含 DIDL-Lite 外挂字幕）
- **问题/动机**：多音轨/多字幕影片（如 NAS、网盘 MKV/MP4/HLS 片源）投屏后无法在电视端切换配音语言或内嵌/外挂字幕。
- **方案**：
  - 在 `DlnaModels.kt` 的 `DidlMetadataParser` 中解析 DLNA 元数据中的 `<sec:CaptionInfoEx>` / `<sec:CaptionInfo>` 及字幕 `<res>` 链接并传递至 `MediaItem`。
  - 在 `activity_player.xml` 底部 OSD 控制栏新增「音轨」「字幕」按钮，外层包裹 `HorizontalScrollView` 兼容小屏/高 DPI 电视。
  - 在 `PlayerActivity.kt` 中支持 ExoPlayer 实时枚举与切换音轨/内嵌字幕/关闭字幕、通过 `MergingMediaSource` 挂载外挂字幕、配置电视清晰字幕样式，并支持原生 `MediaPlayer` 的 `TrackInfo` 音轨/字幕切换。
- **涉及文件**：`app/src/main/java/com/kitcast/tv/dlna/DlnaModels.kt`、`app/src/main/java/com/kitcast/tv/dlna/DlnaController.kt`、`app/src/main/res/layout/activity_player.xml`、`app/src/main/java/com/kitcast/tv/player/PlayerActivity.kt`、`app/src/test/java/com/kitcast/tv/dlna/DidlMetadataParserTest.kt`、`app/src/test/java/com/kitcast/tv/player/PlayerRecoveryTest.kt`。
- **验证**：`.\gradlew.bat testDebugUnitTest` 全部 20 项单元测试通过（含 `DidlMetadataParserTest` 外挂字幕解析与 `PlayerRecoveryTest` 轨道标签格式化用例）。

### 2026-12-31 | [缺陷] 修复部分影片无法播放、黑屏有声音、有图像没声音与画面显示异常
- **问题/动机**：部分投屏影片因 Range EOF 边界误报、CDATA URL 未解包、缺少扩展名的 HLS 代理流、硬件解码器异常或不支持杜比/DTS 音频等原因，出现播不出来、黑屏有声音、有图像没声音或画面拉伸/花屏。
- **方案**：
  - `OkHttp3DataSource.kt` 按 `minOf(dataSpec.length, availableBytes)` 截断 `bytesToRead` 并兼容未编码空格 URL；`DlnaHttpServer.kt` 支持剥离 `<![CDATA[...]]>`。
  - `PlayerActivity.kt` 开启 `DefaultRenderersFactory.setEnableDecoderFallback(true)`、配置 `AudioAttributes` 音频焦点、支持容器失败自动按 HLS 重试与 `onTracksChanged` 黑屏/无声轨道自动切软解或原生播放器，并新增「ExoPlayer 硬解 / ExoPlayer 软解 / 原生 MediaPlayer」及「适应 / 裁剪 / 拉伸」三档切换。
- **涉及文件**：`app/src/main/java/com/kitcast/tv/player/OkHttp3DataSource.kt`、`app/src/main/java/com/kitcast/tv/dlna/DlnaHttpServer.kt`、`app/src/main/java/com/kitcast/tv/player/PlayerActivity.kt`、`app/src/test/java/com/kitcast/tv/dlna/DlnaHttpServerTest.kt`、`app/src/test/java/com/kitcast/tv/player/PlayerRecoveryTest.kt`。
- **验证**：`.\gradlew.bat testDebugUnitTest` 全部通过。

### 2026-12-31 | [缺陷] 修复投屏断流直接退出且手机端状态卡死在正在投屏
- **问题/动机**：播放中途断流触发提前 `STATE_ENDED`/`onCompletion` 时被误判为播完并 6 秒后退出；同时 GENA `NOTIFY` 因 `HttpURLConnection` 不支持 `NOTIFY` 方法静默失败、`PlayerActivity` 销毁未同步 `STOPPED` 且 `Stop`+`SetAVTransportURI` 存在竞态，导致电视已退出而手机仍显示正在投屏且进度条继续走。
- **方案**：
  - `DlnaHttpServer.kt` 改用原始 `Socket` 发送 HTTP/1.1 `NOTIFY` 事件并在 412 时清理失效订阅。
  - `DlnaController.kt` 引入 `playbackGeneration` 防 `Stop` 误杀新投屏，并在 `detachPlayer`/`getSnapshot` 兜底回收陈旧 `PLAYING` 状态。
  - `PlayerActivity.kt` 识别中途断流与可恢复网络错误并自动断点重连最多 3 次，提高分片重试次数至 6 次，重连失败停留错误页并上报 `STOPPED`。
- **涉及文件**：`app/src/main/java/com/kitcast/tv/dlna/DlnaHttpServer.kt`、`app/src/main/java/com/kitcast/tv/dlna/DlnaController.kt`、`app/src/main/java/com/kitcast/tv/player/PlayerActivity.kt`、`app/src/test/java/com/kitcast/tv/dlna/DlnaHttpServerTest.kt`、`app/src/test/java/com/kitcast/tv/player/PlayerRecoveryTest.kt`。
- **验证**：`.\gradlew.bat testDebugUnitTest` 全部通过。

### 2026-12-31 | [文档] 建立 `docs/` 开发文档与文档先行项目规则
- **问题/动机**：需要将前期开发过程与关键决策沉淀到仓库 `docs/` 目录，并在项目规则中强制要求后续修改需求或修 Bug 时先更新文档留痕。
- **方案**：
  - 新增 `AGENTS.md`，定义文档先行流程、完成标准、Android 4.4 硬性约束与文档入口指针。
  - 新增 `docs/README.md`、`docs/architecture.md`、`docs/development-log.md`、`docs/changelog.md`。
  - 在 `README.md` 补充 `开发文档` 导航段落。
- **涉及文件**：`AGENTS.md`、`docs/README.md`、`docs/architecture.md`、`docs/development-log.md`、`docs/changelog.md`、`README.md`。
- **验证**：文件已落盘并核对与 Git 历史一致；待按需提交推送。

---

## v1.0.1（2026-12-30）

### 2026-12-30 | [发布] 升级版本号至 1.0.1
- **问题/动机**：发布高 DPI 电视排版裁切修复版本。
- **方案**：`versionCode` 升至 `2`，`versionName` 升至 `"1.0.1"`，打标 `v1.0.1` 触发自动发布。
- **涉及文件**：`app/build.gradle.kts`。
- **验证**：`testDebugUnitTest` 通过；提交 `46403af`，标签 `v1.0.1` 已推送至 `origin`。

### 2026-12-30 | [缺陷] 修复高 DPI 电视屏幕下首页卡片与设置页文字裁切
- **问题/动机**：在逻辑高度约 `360dp` 的横屏电视上，固定高度的间距与 `108dp` 底部栏挤占空间，将首页中间 `0dp` + `weight=1` 状态卡片压扁，文字仅显示一半；设置页超出 `360dp` 时无滚动能力。
- **方案**：
  - `activity_main.xml` 与 `activity_settings.xml` 外层包裹 `ScrollView(fillViewport="true")`。
  - 首页中间卡片改为 `layout_height="wrap_content"` + `layout_weight="1"`，底部操作栏改为 `wrap_content` + `minHeight="76dp"`，适度紧凑边距与字号。
- **涉及文件**：`app/src/main/res/layout/activity_main.xml`、`app/src/main/res/layout/activity_settings.xml`。
- **验证**：`testDebugUnitTest assembleRelease` 通过；`tv_api19` 模拟器 `uiautomator dump` 确认 `deviceNameText`/`endpointText`/`networkTypeText`/`cardReannounce`/`metaText` 全部完整落在 `1280×720` 内且零崩溃；提交 `33856ac`。

---

## v1.0.0（2026-12-30）

### 2026-12-30 | [CI] 兼容新版 build-tools 中 `aapt2` 的 `minSdkVersion` 输出
- **问题/动机**：GitHub Actions 使用 `build-tools/37.0.0`，`aapt2 dump badging` 将字段由 `sdkVersion:'19'` 改为 `minSdkVersion:'19'`，导致校验步骤误报退出码 1。
- **方案**：将正则校验更新为 `(minSdkVersion|sdkVersion):'19'`。
- **涉及文件**：`.github/workflows/release.yml`。
- **验证**：提交 `9c543d3`，强推 `v1.0.0` 标签触发发布。

### 2026-12-30 | [CI] 修复未配置密钥时 Release 签名校验失败
- **问题/动机**：Actions runner 默认没有 `/home/runner/.config/.android/debug.keystore`，且空 Secret 环境变量覆盖了 Gradle 默认密码/别名，导致 `validateSigningRelease` 失败。
- **方案**：未提供 `KITCAST_KEYSTORE_BASE64` 时在 CI 中用 `keytool` 生成 `keystore/kitcast.jks`；`app/build.gradle.kts` 改用 `.takeIf { !it.isNullOrBlank() }` 安全回退默认值。
- **涉及文件**：`.github/workflows/release.yml`、`app/build.gradle.kts`。
- **验证**：本地 `testDebugUnitTest` 通过；提交 `1597192`。

### 2026-12-30 | [CI] 新增 GitHub Release 自动构建与发布工作流
- **问题/动机**：本机未安装 `gh` CLI，通过标签推送自动在 GitHub Actions 构建、校验并发布 APK 与 SHA256。
- **方案**：新增 `release.yml`，`settings.gradle.kts` 在 `CI=true` 时直连 Google / Maven Central，`gradlew` 设置可执行权限。
- **涉及文件**：`.github/workflows/release.yml`、`settings.gradle.kts`、`gradlew`。
- **验证**：本地 `testDebugUnitTest` 通过；提交 `11cf824`。

### 2026-12-30 | [优化] 移除特定电视品牌文案，改为通用安卓电视描述
- **问题/动机**：产品本身面向通用 Android 4.4+ 电视，无需限定为单一品牌专用。
- **方案**：替换 README、默认设备名逻辑、`USER_AGENT`、预设选项、布局占位文本及单元测试中的品牌字样。
- **涉及文件**：`README.md`、`AppPrefs.kt`、`PlayerActivity.kt`、`SettingsActivity.kt`、`activity_main.xml` 及 3 个测试文件。
- **验证**：全局检索确认零残留；`testDebugUnitTest assembleRelease` 通过；提交 `317ff12`。

### 2026-12-30 | [需求] 初始化 KitCast Android 4.4+ DLNA 投屏接收端（含实测修复与无缝连播）
- **问题/动机**：现有开源投屏接收端依赖 Android 5.0+，需要轻量、无广告、兼容 Android 4.4 (API 19) 与 U 盘安装的 DLNA 接收端。
- **方案**：
  - 完成 DLNA/UPnP AV 协议栈（SSDP、HTTP/SOAP/GENA、DIDL-Lite 解析）、开机自启后台服务、ExoPlayer 2.19 + 原生 `MediaPlayer` 双内核、OkHttp 3.12 TLS 1.2 适配及无 ADB 诊断页。
  - 构建阶段修复阿里云镜像回退与 `DlnaHttpServerTest` 属性命名冲突。
  - Android 4.4.2 模拟器实测阶段修复 `SetAVTransportURI`+`Play` 30ms 竞态双启动问题，替换失效（403）测试视频链接。
  - 补充 6 秒无缝自动连播过渡、播完 `STOPPED` 状态锁与单集循环开关，并清理未使用导入与参数。
- **涉及文件**：`app/src/main/**`、`app/src/test/**`、`build.gradle.kts`、`app/build.gradle.kts`、`README.md`。
- **验证**：10/10 单元测试通过；Android 4.4.2 (API 19) 模拟器实测安装、HTTPS MP4、HTTPS HLS、`STOPPED` 锁定续播与 `SetNextAVTransportURI` 预加载切集全部通过；提交 `8a82d49`。
