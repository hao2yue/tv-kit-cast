# KitCast 轻享投屏（Android 4.4+ 老电视通用）

专为 **Android 4.4 (API 19 / KitKat)** 老电视打造的轻量、无广告、免登录、纯 Kotlin DLNA 投屏接收端。

## 项目背景

参考了以下开源投屏项目后，发现主流 TV 接收端普遍要求 Android 5.0+ 甚至 6.0+：

| 参考项目 | 协议与定位 | 最低系统 | 无法直接用于 Android 4.4 的原因 |
| :--- | :--- | :--- | :--- |
| [LiteCast](https://github.com/Jaqennn/LiteCast) | TV 接收端（AirPlay + DLNA） | Android 5.0 | Jetpack Compose + Media3 + NDK 27（已移除 API 19） |
| [MiracastReceiver](https://github.com/weekdayjast/MiracastReceiver) | TV 接收端（AirPlay + DLNA + Miracast） | Android 5.0 | 依赖 Media3、OkHttp 4.x 等 API 21+ 组件 |
| [CastBay](https://github.com/weenas/castbay) | TV/车机接收端（AirPlay + MiPlay + DLNA） | Android 6.0 | Jetpack Compose + NDK 27 |
| [dlna-screen-cast](https://github.com/liyafe1997/dlna-screen-cast) | Windows 桌面/窗口推流发送端 | Windows | **无需装在电视上**，可直接向 KitCast 投送电脑画面 |

因此 **KitCast** 从零按 Android 4.4 (API 19) 的底层限制独立设计，无 NDK、无 Compose，安装包仅 **~5.5 MB**。

## 核心功能

- **完整 DLNA / UPnP AV 协议栈**
  - SSDP 组播发现（`239.255.255.250:1900`），响应 `M-SEARCH`、定期发送 `ssdp:alive`，支持首页一键重新广播。
  - 实现 `AVTransport:1`、`RenderingControl:1`、`ConnectionManager:1` SOAP 控制与 `SUBSCRIBE`/`UNSUBSCRIBE` + GENA `NOTIFY` 事件推送。
  - 兼容国内视频 App 常见的双重转义 DIDL-Lite 元数据与中文标题解析。
- **无缝自动连播与单集循环**
  - 支持标准 **`SetNextAVTransportURI`** 预加载无缝切集（Emby、Jellyfin、BubbleUPnP 等）。
  - 针对 B站/爱奇艺/优酷/腾讯等播完由手机推下一集的 App：播完瞬间锁定 `STOPPED` 状态与片尾进度（`RelTime = TrackDuration`），避免 500ms 进度定时器误刷为暂停；并在播放器页面保留 **6 秒无缝过渡倒计时**，期间收到下一集直接续播、不闪回主页。
  - 播放控制栏与「设置」页均提供 **单集循环播放** 开关，开启后播完自动从头重播。
- **双解码引擎 + Android 4.4 HTTPS / TLS 1.2 补丁**
  - 默认采用 **ExoPlayer 2.19.1**（最后一个支持 API 16+ 的稳定版本），支持 HLS (`.m3u8`)、DASH (`.mpd`)、MP4、TS、MKV 等格式。
  - 内置 **系统原生 `MediaPlayer`** 兜底内核，遇老电视硬解不兼容时可在出错页或控制栏一键切换。
  - 自研 `OkHttp3DataSource`（基于 API 19 LTS 的 **OkHttp 3.12.13**），默认启用 **TLS 1.2** 与老系统过期根证书兼容模式，解决 B站等现代 HTTPS 视频流在 4.4 上握手失败的问题。
- **开机自启与多网卡自适应**
  - 前台常驻服务 + `MulticastLock` / `WifiLock`，监听 `BOOT_COMPLETED` / `QUICKBOOT_POWERON` / `MY_PACKAGE_REPLACED` 自动启动。
  - 自动枚举活动 IPv4 网卡（同时支持有线 `eth0` 与 `wlan0`），IP 变更后自动重启服务并重新广播 SSDP。
- **遥控器友好界面与无 ADB 诊断**
  - 深色高对比度 TV 卡片界面，全页面支持 D-Pad 方向键/确认键/返回键导航。
  - 内置 **本机解码测试**（HTTP MP4 / HTTPS MP4 / HTTPS HLS / 自定义 URL）。
  - 内置 **状态诊断与实时日志页**，可直接在电视查看网卡 IP、SSDP/HTTP 计数、H.264/HEVC 解码器列表、上次未捕获崩溃堆栈，并支持一键导出日志到存储。

## Android 4.4 (API 19) 适配要点

| 关键点 | 实现方案 |
| :--- | :--- |
| APK 安装签名 | 显式开启 **V1 (JAR) + V2** 双签名，避免 4.4 提示「解析软件包时出现问题」 |
| Dalvik 64K 限制与 Java 8 API | 启用 `multiDexEnabled = true`（`MultiDexApplication`）与 `desugar_jdk_libs:2.0.4` |
| 避免 API 21+ 依赖崩溃 | 不引入 Compose / Media3 / OkHttp 4 / `extension-okhttp`；使用 `AppCompat 1.6.1` + `ExoPlayer 2.19.1` + `OkHttp 3.12.13` |
| 启动器与通知栏图标 | 应用图标、TV 横幅、通知小图标全部使用原生 **PNG** 资源，避免 4.4 解析 Vector Drawable 崩溃 |
| 硬解渲染稳定性 | ExoPlayer 强制使用 `surface_view` 而非 `texture_view` |
| HTTPS 兼容 | `Tls12SocketFactory` 强制启用 `TLSv1.2` / `TLSv1.1` + 可关闭的兼容信任策略 |

## 项目结构

```text
app/src/
├── main/
│   ├── AndroidManifest.xml
│   ├── java/com/kitcast/tv/
│   │   ├── KitCastApp.kt                 # MultiDex 初始化与崩溃堆栈捕获
│   │   ├── config/AppPrefs.kt            # 设备名、UDN、自启、内核、TLS 兼容、单集循环配置
│   │   ├── diag/DiagLog.kt               # 内存环形日志、解码器探测、日志导出
│   │   ├── dlna/
│   │   │   ├── DlnaModels.kt             # 状态枚举与 DIDL-Lite 纯 Kotlin 解析器
│   │   │   ├── UpnpXml.kt                # 设备描述、SCPD、SOAP、GENA LastChange 模板
│   │   │   ├── SsdpServer.kt             # 组播 M-SEARCH 监听与 alive/byebye 广播
│   │   │   ├── DlnaHttpServer.kt         # 轻量 HTTP/1.1 + SOAP + GENA 订阅服务器
│   │   │   └── DlnaController.kt         # 播放控制、音量/静音与预加载连播协调器
│   │   ├── net/
│   │   │   ├── NetworkUtils.kt           # 有线/Wi-Fi IPv4 网卡枚举
│   │   │   └── Tls12Compat.kt            # Android 4.4 TLS 1.2 SocketFactory 与 OkHttp 客户端
│   │   ├── player/
│   │   │   ├── OkHttp3DataSource.kt      # 兼容 API 19 的 ExoPlayer 数据源
│   │   │   └── PlayerActivity.kt         # 双内核全屏播放器、OSD、6 秒连播倒计时与循环控制
│   │   ├── service/
│   │   │   ├── DlnaService.kt            # 前台常驻服务、MulticastLock 与网络变化重连
│   │   │   └── BootReceiver.kt           # 开机/升级自启广播接收器
│   │   └── ui/
│   │       ├── MainActivity.kt           # TV 首页与本机解码测试对话框
│   │       ├── SettingsActivity.kt       # 遥控器设置页
│   │       └── DiagnosticsActivity.kt    # 无 ADB 状态诊断与实时日志页
│   └── res/                              # XML 布局、D-Pad 焦点样式与 PNG 图标资源
└── test/java/com/kitcast/tv/dlna/        # UPnP XML、DIDL 解析、SSDP、HTTP/SOAP 单元测试
```

## 本地编译与签名

### 环境要求
- JDK 17
- Android SDK（`compileSdk 34`、`build-tools 34.0.0`）
- Gradle 8.5（仓库已包含 Gradle Wrapper）

### 准备本地配置（不纳入 Git 管理）
1. 在项目根目录创建 `local.properties`：
   ```properties
   sdk.dir=D\:\\.sdk\\android-sdk
   ```
2. （可选）生成正式签名密钥 `keystore/kitcast.jks`（若不存在，Release 构建会自动回退使用 Debug 签名且同样开启 V1+V2）：
   ```powershell
   keytool -genkeypair -v -keystore keystore\kitcast.jks -storepass kitcast123 -alias kitcast -keypass kitcast123 -keyalg RSA -keysize 2048 -validity 10000 -dname "CN=KitCast, OU=TV, O=KitCast, L=Shanghai, S=SH, C=CN"
   ```
   也支持通过环境变量 `KITCAST_STORE_PASSWORD` / `KITCAST_KEY_ALIAS` / `KITCAST_KEY_PASSWORD` 覆盖密码与别名。

### 构建与校验命令
```powershell
$env:JAVA_HOME = "D:\.sdk\jdks\temurin-17.0.20"
.\gradlew.bat testDebugUnitTest assembleDebug assembleRelease
```

编译产物位于：
- `app\build\outputs\apk\release\app-release.apk`（正式版，推荐 U 盘安装）
- `app\build\outputs\apk\debug\app-debug.apk`（调试版）

校验 Android 4.4 兼容性与 V1+V2 签名：
```powershell
& "D:\.sdk\android-sdk\build-tools\34.0.0\aapt2.exe" dump badging app\build\outputs\apk\release\app-release.apk | Select-String "sdkVersion:|targetSdkVersion:"
& "D:\.sdk\android-sdk\build-tools\34.0.0\apksigner.bat" verify --verbose app\build\outputs\apk\release\app-release.apk | Select-String "Verifies|Verified using v1|Verified using v2"
```

## Android 4.4.2 官方模拟器验证

若需在无真机环境下复测 API 19 兼容性，可直接使用官方 SDK 镜像：

```powershell
$env:JAVA_HOME = "D:\.sdk\jdks\temurin-17.0.20"
$sdk = "D:\.sdk\android-sdk"
& "$sdk\cmdline-tools\latest\bin\sdkmanager.bat" --sdk_root="$sdk" "emulator" "system-images;android-19;default;x86"
echo "no" | & "$sdk\cmdline-tools\latest\bin\avdmanager.bat" create avd -n "tv_api19" -k "system-images;android-19;default;x86"
& "$sdk\emulator\emulator.exe" -avd tv_api19 -port 5560
```

本项目已在 **Android 4.4.2 (API 19, x86, 1280×720)** 官方模拟器完成以下实测验证：
- V1 签名安装、MultiDex 启动与全部界面切换（零崩溃）
- `eth0` 自动识别、HTTP `49152` 端点与 SSDP 组播监听
- HTTPS MP4 与 HTTPS HLS (`.m3u8`) 在 TLS 1.2 下正常握手与播放
- 播完锁定 `STOPPED` + 6 秒过渡窗口续播，以及 `SetNextAVTransportURI` 预加载自动切集

## 安卓电视 U 盘安装步骤

1. 将 `app-release.apk` 复制到 **FAT32 格式** U 盘根目录。
2. 在电视设置 → 安全/隐私中开启 **「允许安装未知来源应用」**。
3. 插入 U 盘，用电视自带文件管理器点击 `app-release.apk` 安装。
4. 首次打开 **KitCast 轻享投屏**，看到右上角绿色 **「DLNA 投屏已就绪」** 和电视局域网 IP 即可。
5. 之后每次电视开机，服务会自动在后台启动（可在「设置」中关闭）。

## 使用与遥控器操作

- **手机端（B站 / 爱奇艺 / 优酷 / 腾讯视频 / Emby / 本地视频）**：
  确保手机与电视处于同一局域网（非访客 Wi-Fi），点击 **TV 投屏**，选择电视上显示的投屏名称（如 **「客厅电视 (KitCast)」**）。
- **Windows 桌面投屏**：
  电脑运行 [`dlna-screen-cast`](https://github.com/liyafe1997/dlna-screen-cast)，在设备列表选择电视上显示的投屏名称（如 **「客厅电视 (KitCast)」**）。
- **播放时遥控器按键**：
  - `OK` / `确认`：播放 / 暂停
  - `左` / `右`：快退 / 快进 15 秒
  - `上` / `下` / `菜单`：呼出控制栏（暂停、切换解码引擎、画面比例、循环开关、退出）
  - `返回`：隐藏控制栏 / 退出播放（连播倒计时期间按返回可立即回到主页）

## 常见问题排查（无需 ADB）

打开首页 **「状态诊断与日志」**：
1. **手机搜不到电视**：
   - 检查「当前网卡」和「所有活动 IPv4」是否与手机在同一网段。
   - 点击 **「重新广播 SSDP」**，观察 `SSDP M-SEARCH 收到` 是否增长；若始终为 0，排查路由器是否开启了 **AP 隔离 / 组播过滤**。
2. **能搜到但播放失败**：
   - 用首页 **「本机解码测试」** 分别验证 HTTP MP4、HTTPS MP4 与 HTTPS HLS。
   - 在出错页点击 **「切换原生播放器重试」**，或在「设置」确认 **「Android 4.4 HTTPS 兼容模式 (TLS 1.2)」** 已开启。
   - 可点击诊断页 **「导出日志到存储」** 获取完整设备信息、解码器列表和日志排查。
3. **升级安装失败**：
   - 后续升级覆盖安装请使用同一个 `keystore/kitcast.jks` 签名文件；若更换了签名，需先卸载旧版再安装。

## 开发文档

- [docs/README.md](docs/README.md)：文档目录与修改记录模板
- [docs/architecture.md](docs/architecture.md)：系统架构图、开源参考对比与 Android 4.4 约束
- [docs/development-log.md](docs/development-log.md)：从调研到 `v1.0.1` 的完整开发历程
- [docs/changelog.md](docs/changelog.md)：需求与 Bug 修改记录
- [AGENTS.md](AGENTS.md)：项目协作规则（**修改需求或修 Bug 前先更新文档留痕**）
