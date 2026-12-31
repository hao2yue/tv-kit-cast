# 开发历程记录

记录 **KitCast 轻享投屏** 从开源调研、初版开发、Android 4.4.2 模拟器实测排障到 `v1.0.1` 发布的完整过程。

## 阶段 1：调研与方案选型（2026-12-30）

- 分析参考文章中的 5 个开源投屏项目（`LiteCast`、`MiracastReceiver`、`CastBay`、`dlna-screen-cast`、`PlayBridge`），确认现有 Android TV 接收端普遍要求 Android 5.0+。
- 确定采用 **纯 Kotlin + 传统 XML + ExoPlayer 2.19.1 + OkHttp 3.12.13 LTS** 从零构建，聚焦核心需求：DLNA 投屏、开机自启后台常驻、U 盘安装友好与无 ADB 状态诊断页。
- 检查本机环境：确认已具备 JDK 17/21、Android SDK（API 34）、Gradle 8.5 缓存。

## 阶段 2：核心工程与首版实现（2026-12-30，`8a82d49`）

- 搭建 Gradle 工程（AGP `8.2.2`、Kotlin `1.9.22`、`minSdk = 19`、`targetSdk = 34`、MultiDex + Desugaring），生成本地签名密钥（`.gitignore` 排除）及全套 PNG 图标（`ic_launcher`、`tv_banner`、`ic_stat_cast`）。
- 完成核心模块：
  - `KitCastApp` / `AppPrefs` / `DiagLog`（崩溃捕获、解码器探测、日志导出）
  - `NetworkUtils`（兼容 `eth0`/`wlan0`）/ `Tls12Compat`（TLS 1.2 + 过期证书兼容）
  - `DlnaModels` / `UpnpXml` / `SsdpServer` / `DlnaHttpServer` / `DlnaController`
  - `DlnaService`（前台常驻、`MulticastLock`/`WifiLock`、网络变化重连）/ `BootReceiver`
  - `OkHttp3DataSource` / `PlayerActivity`（ExoPlayer + 原生 `MediaPlayer` 双内核）
  - `MainActivity` / `SettingsActivity` / `DiagnosticsActivity` 与 4 组 JVM 单元测试。

## 阶段 3：首次编译与排障（2026-12-30）

- **问题 1**：直连 `dl.google.com` 下载依赖出现 TLS 握手中断（`EOFException`）。
  - **解决**：在 `settings.gradle.kts` 中优先配置阿里云 Maven 镜像（保留官方源兜底）。
- **问题 2**：`DlnaHttpServerTest` 中 `var snapshot` 与 `override fun getSnapshot()` JVM 签名冲突。
  - **解决**：将测试类字段重命名为 `currentSnapshot`。
- **结果**：`testDebugUnitTest`（10/10）与 `assembleDebug`/`assembleRelease` 全部通过；`aapt2` 确认 `sdkVersion:'19'`，`apksigner` 确认 V1 + V2 双签名通过，Release APK 约 5.52 MB。

## 阶段 4：Android 4.4.2 (API 19) 官方模拟器搭建与端到端实测（2026-12-30）

- 通过本机 `sdkmanager` 下载官方 `emulator` 与 `system-images;android-19;default;x86`，创建 `1280×720` 横屏 `tv_api19` AVD（WHPX 硬件加速），独立端口 `5560` 启动以避免与本机 MuMu 模拟器冲突。
- **实测验证**：V1 签名安装成功，全部 3 个 Activity 正常启动，`DlnaService` 自动识别 `eth0`；TLS 1.2 成功完成 HTTPS 握手。
- **捕获并修复 2 个真实问题**：
  1. `SetAVTransportURI` 与 `Play` 间隔 30ms 到达时触发了两次 `startPlayback` → 在 `DlnaController.onPlay` 中对相同 `pendingMedia` 且处于 `TRANSITIONING` 状态的请求做去重。
  2. 原内置 `commondatastorage.googleapis.com` 测试视频返回 HTTP 403 → 替换为实测 HTTP 200 的 `vjs.zencdn.net/v/oceans.mp4`（HTTP/HTTPS）及 `test-streams.mux.dev/x36xhzz/x36xhzz.m3u8`（HLS）。
- **复测结果**：HTTPS MP4 与 HTTPS HLS 均顺利进入 `PLAYING`、时长正确、进度推进、`Pause`/`Stop` 正常且仅启动 1 次播放器。

## 阶段 5：无缝自动连播与单集循环（2026-12-30）

- 排查连播逻辑发现 2 处体验与竞态问题：播完立刻 `finish()` 会闪回主页；500ms 进度刷新可能把 `STOPPED` 误刷为 `PAUSED_PLAYBACK`。
- 改造 `PlayerActivity`、`DlnaController`、`AppPrefs`、`SettingsActivity`、`MainActivity`：
  - 新增 `trackEnded` 状态锁与 6 秒过渡倒计时（不闪回主页，按返回键可随时退出）。
  - 新增 `loopSingle` 单集循环开关（播放控制栏与设置页均可切换）。
  - 手动 `Stop` 清理 `nextUrl` 防止误跳旧队列。
- 在 **Android 4.4.2** 模拟器上实测两条路径全部通过：
  - 播完锁定 `STOPPED`（连续复查两次 `rel=00:00:46 / dur=00:00:46` 稳定不跳变），6 秒内推下一集无缝进入 `PLAYING`。
  - `SetNextAVTransportURI` 预加载在片尾自动切换至 `x36xhzz.m3u8` 并进入 `PLAYING`。

## 阶段 6：代码整理、去品牌化与 GitHub `v1.0.0` 发布（2026-12-30）

- 补充完整 `README.md`，清理未使用导入 `CipherSuite` 与未使用参数 `context`（`8a82d49`）。
- 根据需求移除全部特定电视品牌文案，改为通用 Android 4.4+ 安卓电视表述（`317ff12`）。
- 仓库地址迁移至 `git@github.com:hao2yue/tv-kit-cast.git`（因本机 22 端口被代理关闭，仅在当前仓库配置 `ssh.github.com:443`）；本地提交身份改为 `hao2yue <zsh@hao2yue.top>` 并重写历史。
- 新增 `.github/workflows/release.yml` 自动发布工作流，`settings.gradle.kts` 增加 `CI=true` 直连官方源逻辑（`11cf824`）。
- 修复 CI 两次报错并成功发布 `v1.0.0`：
  - `1597192`：runner 无 `debug.keystore` 且空 Secret 覆写默认密码 → 未配置 Secret 时 `keytool` 生成临时签名密钥，`app/build.gradle.kts` 改用 `takeIf { !it.isNullOrBlank() }`。
  - `9c543d3`：`build-tools/37.0.0` 的 `aapt2` 输出字段改为 `minSdkVersion:'19'` → 正则兼容 `(minSdkVersion|sdkVersion):'19'`。

## 阶段 7：高 DPI 电视排版裁切修复与 `v1.0.1` 发布（2026-12-30）

- **问题反馈**：实测截图显示首页中间状态卡片文字被纵向裁切一半。
- **根因**：在 `360dp` 逻辑高度的横屏电视上，固定高度的上下间距与 `108dp` 底部栏挤占了空间，导致 `layout_height="0dp" layout_weight="1"` 卡片被压扁。
- **修复与验证**（`33856ac`）：`activity_main.xml` 与 `activity_settings.xml` 外层包裹 `ScrollView(fillViewport="true")`，卡片改用 `wrap_content` + `weight` 并紧凑间距与字号。在 `tv_api19` 模拟器上通过 `uiautomator dump` 确认全部核心控件完整落在 `1280×720` 内且零崩溃。
- **发版**（`46403af`）：升级 `versionCode = 2`、`versionName = "1.0.1"`，推送 `v1.0.1` 标签触发 GitHub Release。

## 阶段 8：文档体系沉淀与项目规则固化（2026-12-31）

- 建立 `docs/` 文档目录（索引、架构设计、开发历程、变更记录）。
- 在仓库根目录新增 `AGENTS.md`，将「修改需求或修 Bug 前先更新文档并留下修改记录」固化为项目规则，并升级 `.github/workflows/release.yml` 与 `scripts/extract_release_notes.py` 随版自动提取 Release Notes 并附带 `CHANGELOG.md` / `DEVELOPMENT-LOG.md`。

## 阶段 9：稳定性加固、音轨字幕切换、现代 TLS 支持与 `v1.1.0` 发布（2026-12-31）

- **断流自动重连与手机状态同步**：修复中途断流误判播完退出、`Stop`+`SetAVTransportURI` 主线程竞态、`PlayerActivity` 销毁未同步 `STOPPED` 以及 GENA `NOTIFY` 因 `HttpURLConnection` 拒绝 `NOTIFY` 方法静默失败的问题（改用原始 `Socket` 推送）。
- **播放兼容性增强**：修复 `OkHttp3DataSource` Range EOF 截断与 CDATA URL 解析；开启 `DefaultRenderersFactory.setEnableDecoderFallback(true)` 与 `AudioAttributes` 音频焦点；新增「ExoPlayer 硬解 / ExoPlayer 软解 / 原生 MediaPlayer」循环切换、「适应 / 裁剪 / 拉伸」三档画面比例，以及 `onTracksChanged` 黑屏/无声自动切核与不支持编码（如 Android 4.4 播放 H.265/HEVC）明确提示。
- **音轨与字幕切换**：支持 `DidlMetadataParser` 解析 DLNA `<sec:CaptionInfoEx>` 与字幕 `<res>` 外挂字幕，通过 `MergingMediaSource` 挂载；播放控制栏新增「音轨」「字幕」切换弹窗（外层 `HorizontalScrollView` 兼容矮屏高 DPI 电视），覆盖 ExoPlayer 与原生 `MediaPlayer`。
- **Android 4.4 现代 HTTPS 兼容**：通过飞牛影视双模拟器联调捕获 Android 4.4 OpenSSL 1.0.1e 缺少 `AES-GCM`/`ChaCha20` 套件导致握手失败的问题，引入纯 Java 的 BouncyCastle TLS 引擎（`bcprov-jdk15to18:1.78.1` + `bctls-jdk15to18:1.78.1`，零 `.so`），在 API 19 实测打通 `AES-GCM` / `ECDSA` 现代 HTTPS 站点。
- **禁止静默吞异常与 B 站投屏实测修复**：在 `AGENTS.md` 新增异常与日志规范；为 `DiagLog.w` 增加 `Throwable` 参数并全面清理 12 个源码文件中的静默 `catch`；修复新投屏沿用上次降级内核及原生 `MediaPlayer` 报错后循环刷 `error (-38, 0)` 的问题。
- **发版**：升级 `versionCode = 3`、`versionName = "1.1.0"`，推送 `v1.1.0` 标签触发 GitHub Release。

## 阶段 10：Android 4.4 开机自启加固与 `v1.1.1` 发布（2026-12-31）

- **问题反馈**：Android 4.4 老电视/盒子断电冷启动或重启后后台服务未自动拉起，手机无法直接搜到投屏设备，需手动点开应用。
- **加固方案**：
  - 在 `AndroidManifest.xml` 中将 `BootReceiver` 主开机过滤器提升至高优先级（`priority="1000"`），补全 `LOCKED_BOOT_COMPLETED` / `REBOOT` / `USER_PRESENT` / `ACTION_POWER_CONNECTED` / `DREAMING_STOPPED` / `TIME_SET`，并新增 Android 4.4–6.0 开机联网（`CONNECTIVITY_CHANGE`、`WIFI_STATE_CHANGED`、`wifi.STATE_CHANGE`）与存储挂载（`MEDIA_MOUNTED`）兜底广播。
  - 抽离 `BootStartupPolicy` 按系统版本与运行态去重（API 31+ 仅放行系统豁免广播），在 API < 31 上开机拉起后通过 `AlarmManager` 预约 35 秒 `BOOT_WATCHDOG` 复检以对抗电视开机清理；在 `AppPrefs` 持久化最近 5 条自启记录并在诊断页展示。
  - `DlnaService` 改用 `ServiceCompat.startForeground` 规范适配 API 19–34，动态监听 `ACTION_SCREEN_ON` 亮屏补发 SSDP Alive，并重写 `onTaskRemoved` 支持任务移除后 3 秒自恢复。
- **实测与发版**：在官方 Android 4.4.2 模拟器 `tv_api19` 实测 `adb reboot` 冷启动无 UI 自启及 `BOOT_WATCHDOG` 停服拉回全部通过；升级 `versionCode = 4`、`versionName = "1.1.1"`，推送 `v1.1.1` 标签触发 GitHub Release。
