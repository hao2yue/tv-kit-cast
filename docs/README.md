# 开发文档目录

本目录记录 **KitCast 轻享投屏** 的架构设计、完整开发历程与每次需求/缺陷修改记录。

## 文档索引

| 文档 | 内容 | 何时更新 |
| :--- | :--- | :--- |
| [architecture.md](./architecture.md) | 参考项目对比、系统架构图、Android 4.4 适配要点与关键设计决策 | 协议流程、模块边界、依赖或 4.4 约束变更时 |
| [development-log.md](./development-log.md) | 从立项调研到 `v1.0.1` 的分阶段开发与排障实录 | 完成里程碑或发布新版本时 |
| [changelog.md](./changelog.md) | 按时间倒序的结构化修改记录（含需求、缺陷、CI、发版） | **每次修改需求或修 Bug 前先写入，验证后回填结果** |

## 文档先行约定

详见仓库根目录 [AGENTS.md](../AGENTS.md)：任何需求变更或 Bug 修复均须先在 [changelog.md](./changelog.md) 追加记录，再改动代码并在验证通过后回填结果。版本号遵循 `X.Y.Z` 演进规则（第一位：系统架构版本号，重点架构变更时递增；第二位：功能版本号，新增功能时递增；第三位：Bug 修复版本号，修复 Bug 时递增）。发布新版本前将 `未发布（Unreleased）` 归档为 `## vX.Y.Z（YYYY-MM-DD）` 后，GitHub Actions 会自动提取对应章节作为 Release 说明，并随 APK 一同附带 `CHANGELOG.md` 与 `DEVELOPMENT-LOG.md`。

### `changelog.md` 记录模板

```markdown
### YYYY-MM-DD | [类型: 需求/缺陷/优化/CI/文档] 简短标题
- **问题/动机**：说明为什么需要这次修改（Bug 写清复现现象与根因）。
- **方案**：说明具体改动点。
- **涉及文件**：列出核心文件路径。
- **验证**：先写待验证项；完成后回填实际命令、结果、提交哈希或版本号。
```
