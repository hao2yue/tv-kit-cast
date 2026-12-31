# 架构设计与技术约束

## 1. 背景与开源参考对比

为解决旧版安卓电视（Android 4.4 / API 19 / KitKat）无法安装主流开源投屏接收端的问题，立项前调研了 5 个开源项目：

| 项目 | 定位与协议 | 最低系统 | 结论 |
| :--- | :--- | :--- | :--- |
| [LiteCast](https://github.com/Jaqennn/LiteCast) | TV 接收端：AirPlay + DLNA | Android 5.0 (API 21) | Compose + Media3 + NDK 27（已移除 API 19），参考其协议与交互设计 |
| [MiracastReceiver](https://github.com/weekdayjast/MiracastReceiver) | TV 接收端：AirPlay + DLNA + Miracast | Android 5.0 (API 21) | 依赖 Media3、OkHttp 4.x 等 API 21+ 组件，参考其 DLNA 状态机策略 |
| [CastBay](https://github.com/weenas/castbay) | TV/车机接收端：AirPlay + MiPlay + DLNA | Android 6.0 (API 23) | Compose + NDK 27，仅作功能参考 |
| [dlna-screen-cast](https://github.com/liyafe1997/dlna-screen-cast) | Windows 桌面/窗口推流发送端 | Windows | 无需装在电视上，可直接搭配本项目的 DLNA 接收端使用 |
| [PlayBridge](https://github.com/playbridgeapp/playbridge) | 跨设备发送/接收套件 | 较新系统 | 内嵌浏览器/Rust 代理，体量过重 |

最终决策：**从零构建纯 Kotlin、零 NDK、传统 XML 布局的轻量 DLNA 接收端**，优先保证 Android 4.4 稳定性、开机自启与无 ADB 可排查性。

## 2. 系统架构

```mermaid
flowchart LR
    Sender["手机 App / dlna-screen-cast"] -->|"UDP 239.255.255.250:1900"| SSDP["SsdpServer"]
    Sender -->|"HTTP / SOAP / GENA"| HTTP["DlnaHttpServer"]
    Boot["BootReceiver"] --> Svc["DlnaService"]
    Net["NetworkUtils (eth0 / wlan0)"] --> Svc
    Svc --> SSDP
    Svc --> HTTP
    HTTP --> Ctrl["DlnaController"]
    Ctrl --> Player["PlayerActivity (ExoPlayer 2.19 / MediaPlayer)"]
    Player --> DS["OkHttp3DataSource + Tls12Compat (OkHttp 3.12)"]
    UI["MainActivity / SettingsActivity / DiagnosticsActivity"] --> Svc
    UI --> Diag["DiagLog / AppPrefs"]
    Ctrl --> Diag
    Player --> Diag
```

### 模块职责

| 包 / 文件 | 职责 |
| :--- | :--- |
| `KitCastApp.kt` | `MultiDexApplication` 入口、初始化 `AppPrefs` 与全局未捕获崩溃堆栈持久化 |
| `config/AppPrefs.kt` | 持久化设备名、UDN、开机自启、默认播放内核、TLS 兼容开关、HTTP 端口、`loopSingle`、最近自启记录与上次崩溃记录 |
| `diag/DiagLog.kt` | 线程安全 300 条内存环形日志、SSDP/HTTP 计数、API 19 `MediaCodecList` 解码器探测、日志导出 |
| `net/NetworkUtils.kt` | 枚举活动 IPv4 网卡（优先有线 `eth*` 与 `wlan*`） |
| `net/Tls12Compat.kt` | `Tls12SocketFactory` + 纯 Java BouncyCastle TLS 1.2/1.3（API < 24 支持 `AES-GCM`/`ChaCha20`/`ECDSA`）+ 可选过期 CA 兼容信任策略（OkHttp 3.12.13） |
| `dlna/DlnaModels.kt` | 播放状态枚举与纯 Kotlin DIDL-Lite 元数据/外挂字幕解析器（兼容双重 XML 转义、`<sec:CaptionInfoEx>` 与字幕 `<res>`） |
| `dlna/UpnpXml.kt` | `device.xml`、SCPD 描述、SOAP 响应/错误、GENA `LastChange` 与时间格式工具 |
| `dlna/SsdpServer.kt` | 组播 `M-SEARCH` 响应、每 45 秒 `ssdp:alive` 广播与退出 `ssdp:byebye` |
| `dlna/DlnaHttpServer.kt` | 纯 Java `ServerSocket` HTTP/1.1 服务器，支持 `AVTransport`/`RenderingControl`/`ConnectionManager`、CDATA 解包与原始 Socket GENA `NOTIFY` 推送 |
| `dlna/DlnaController.kt` | 协调播放状态（含 `playbackGeneration` 防 `Stop` 竞态与状态回收）、音量/静音、去重启动 `PlayerActivity` 与 `SetNextAVTransportURI` 队列 |
| `service/DlnaService.kt` | 前台常驻服务（`ServiceCompat` 适配 API 19–34）、`MulticastLock`/`WifiLock`、网络与亮屏唤醒监听、15 秒看门狗及 `onTaskRemoved` 自恢复 |
| `service/BootReceiver.kt` | 接收高优先级开机广播及 Android 4.4 联网/存储挂载兜底广播，带运行态去重、35 秒 `AlarmManager` 防清理复检与自启日志持久化 |
| `player/OkHttp3DataSource.kt` | 实现 ExoPlayer `HttpDataSource`（支持 Range EOF 截断与空格 URL 容错），绕过会拉入 OkHttp 4.x 的 `extension-okhttp` |
| `player/PlayerActivity.kt` | 双内核全屏播放器、软解兼容回退、断流自动重连、音轨/字幕切换、三档画面比例、遥控器按键、单集循环与 6 秒自动连播过渡倒计时 |
| `ui/*` | 遥控器 D-Pad 友好的首页、本机解码测试对话框、设置页与无 ADB 诊断日志页 |

## 3. 关键设计决策与 Android 4.4 约束

1. **纯 DEX 零 `.so` 架构**：APK 不含 `lib/` 原生库，单个安装包兼容 `armeabi-v7a`、`arm64-v8a`、`x86`、`x86_64`。
2. **Dalvik 兼容性**：`minSdk = 19`、`compileSdk = 34`、`multiDexEnabled = true`、`coreLibraryDesugaringEnabled = true`（`desugar_jdk_libs:2.0.4`）。
3. **V1 + V2 双签名**：显式设置 `enableV1Signing = true`、`enableV2Signing = true`，避免 Android 4.4 安装报「解析软件包时出现问题」。
4. **现代 TLS 1.2/1.3 与过期根证书兼容**：Android 4.4 默认未开启 TLS 1.2、系统 OpenSSL 1.0.1e 缺少 `AES-GCM`/`ChaCha20` 套件且缺少现代根证书（如 ISRG Root X1）。通过纯 Java BouncyCastle（`bcprov-jdk15to18` + `bctls-jdk15to18`，零 `.so`）在 API < 24 上提供 TLS 1.2/1.3 与现代 AEAD 套件，并提供可在设置页关闭的 `httpsCompatMode`（API < 24 默认开启）。
5. **纯 PNG 资源与 `SurfaceView`**：启动器图标、TV 横幅与通知图标均为 PNG，杜绝 4.4 SystemUI/Launcher Vector 解析异常；ExoPlayer 强制 `app:surface_type="surface_view"` 确保老硬解稳定。
6. **无缝自动连播设计**：
   - `SetNextAVTransportURI`：预加载后在 `STATE_ENDED` / `onCompletion` 直接无缝切换下一集。
   - 国内 App 播完由手机端推下一集：通过 `trackEnded` 标志位锁定 `STOPPED` + `RelTime = TrackDuration`，阻止 500ms 进度刷新覆写为 `PAUSED_PLAYBACK`；同时在黑屏播放器上保留 6 秒过渡倒计时避免闪回主页。
   - `loopSingle` 开启时优先单集重播；手动 `Stop` 会清空 `nextUrl` 防止误跳旧队列。
7. **高 DPI / 矮屏布局安全**：部分老电视为 `1280×720 @ 320dpi` 或 `1920×1080 @ 480dpi`（逻辑高度仅 `360dp`）。首页与设置页统一使用 `ScrollView(fillViewport="true")`，弹性卡片使用 `layout_height="wrap_content"` + `layout_weight="1"`，保证任何密度下文字不裁切。
8. **CI 与本地双源兼容**：`settings.gradle.kts` 在 `CI=true` 时直连 Google / Maven Central，本地开发优先阿里云镜像。
9. **构建工具版本差异**：GitHub Actions `build-tools/37.0.0` 的 `aapt2 dump badging` 输出 `minSdkVersion:'19'` 而非旧版 `sdkVersion:'19'`，发布校验需同时匹配两者。
10. **随版演进文档发布**：Release 流水线通过 `scripts/extract_release_notes.py` 自动提取 `docs/changelog.md` 对应 `## vX.Y.Z` 章节作为 Release 正文，并将 `CHANGELOG.md` 与 `DEVELOPMENT-LOG.md` 作为附件纳入 `SHA256SUMS.txt` 随 APK 一同发布。
