# KitCast 项目规则

本文件是仓库的单一规范入口，适用于所有需求变更、功能新增、缺陷修复与发布操作。

## 文档先行（修改需求或 Bug 必遵）

每次修改需求、新增功能、修复 Bug 或调整 CI/构建配置时，按以下顺序执行：

1. **先写记录**：在编辑代码前，先在 `docs/changelog.md` 顶部追加一条修改记录（日期、类型 `需求`/`缺陷`/`优化`/`CI`、问题或动机、计划方案、涉及文件、待验证项）。
2. **同步架构**：当协议流程、模块职责、依赖版本或 Android 4.4 约束发生变化时，同步更新 `docs/architecture.md`。
3. **完成实现与验证**：编写代码并执行对应测试/校验（至少运行 `./gradlew testDebugUnitTest`，涉及 UI/协议/签名时补充对应验证）。
4. **回填结果**：将实际验证结果、关键现象与提交哈希/版本号回填至 `docs/changelog.md`；里程碑或发版完成时同步追加至 `docs/development-log.md`。

**完成标准**：对应 `docs/changelog.md` 记录（以及受影响时的 `docs/architecture.md` / `docs/development-log.md`）已与代码同步更新且验证结果已如实回填，否则任务视为未完成。

## 发版与版本演进

- **版本号演进规则（`X.Y.Z` / 标签 `vX.Y.Z`）**：
  - **第一位 `X`（系统架构版本号）**：有重点架构变更时递增（递增后次位归零）。
  - **第二位 `Y`（功能版本号）**：有新增功能时递增（递增后末位归零）。
  - **第三位 `Z`（Bug 修复版本号）**：有修复 Bug 时递增。
  - 每次发版同步更新 `app/build.gradle.kts` 中的 `versionCode`（单调递增）与 `versionName`。
- **发版前归档**：打 `vX.Y.Z` 标签前，先在 `docs/changelog.md` 将 `未发布（Unreleased）` 内容归档为 `## vX.Y.Z（YYYY-MM-DD）` 章节，并在 `docs/development-log.md` 补充该版本演进里程碑。
- **随版携带文档**：`.github/workflows/release.yml` 会通过 `scripts/extract_release_notes.py` 自动提取对应版本章节作为 GitHub Release 正文，并将 `CHANGELOG.md`（源自 `docs/changelog.md`）与 `DEVELOPMENT-LOG.md`（源自 `docs/development-log.md`）连同 APK 与 `SHA256SUMS.txt` 一同上传。

## Android 4.4 (API 19) 硬性约束

- **最低版本与架构**：保持 `minSdk = 19`；保持纯 Kotlin/Java 实现（零 NDK `.so`），确保单 APK 兼容 `armeabi-v7a`、`arm64-v8a`、`x86`、`x86_64`。
- **依赖边界**：使用 `ExoPlayer 2.19.1` + `OkHttp 3.12.13 LTS` + `AppCompat 1.6.1` + `desugar_jdk_libs:2.0.4` + `MultiDex`；保持无 Compose、无 Media3、无 OkHttp 4.x、无 `extension-okhttp`。
- **资源与渲染**：应用图标、TV 横幅与通知图标使用原生 PNG；视频播放强制使用 `surface_view`。
- **签名与安装**：保持 `enableV1Signing = true` 且 `enableV2Signing = true`；保留 `keystore/*.jks` 与 `local.properties` 在 `.gitignore` 内。
- **电视小屏/高 DPI 布局**：全页面以 `360dp` 逻辑高度为底线设计（外层包裹 `ScrollView(fillViewport="true")`，弹性区域用 `wrap_content` + `weight`）。
- **文案**：保持通用 Android 4.4+ 电视表述，使用中性设备默认名。

## 异常与日志规范（禁止吞异常）

- **全量记录运行期异常**：所有业务与系统交互的 `catch` 块必须通过 `DiagLog.e(...)` 或 `DiagLog.w(..., t)` 记录异常类型、上下文与堆栈信息，禁止空的 `catch (_: Throwable) {}` 静默吞异常。
- **仅允许的极少数例外**：`DiagLog` 内部为兼容 JVM 单元测试屏蔽 `android.util.Log` 未 mock 报错，以及轮询型 `SocketTimeoutException`（正常超时唤醒，非异常）。

## 参考文档入口

- **变更记录** — 修改需求、修 Bug、发版前必读并先写：`docs/changelog.md`
- **架构与约束** — 调整协议栈、播放器、网络层、依赖或布局时查阅：`docs/architecture.md`
- **开发历程** — 复盘历史排障与里程碑或发版收尾时查阅并追加：`docs/development-log.md`
- **文档索引与模板** — 查看 `docs/` 结构与记录模板：`docs/README.md`
