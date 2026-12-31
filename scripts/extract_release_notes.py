#!/usr/bin/env python3
"""Extract version evolution notes from docs/changelog.md for GitHub Releases."""

import argparse
import os
import re
import sys


def extract_section(markdown: str, heading_pattern: re.Pattern) -> str:
    lines = markdown.splitlines()
    start_idx = None
    for idx, line in enumerate(lines):
        if heading_pattern.match(line.strip()):
            start_idx = idx + 1
            break
    if start_idx is None:
        return ""

    collected = []
    for line in lines[start_idx:]:
        stripped = line.strip()
        if re.match(r"^##\s+", stripped) or re.match(r"^---+\s*$", stripped):
            break
        collected.append(line)

    return "\n".join(collected).strip()


def build_release_notes(tag: str, changelog_text: str, apk_name: str) -> tuple[str, str]:
    escaped_tag = re.escape(tag)
    tag_pattern = re.compile(rf"^##\s+{escaped_tag}(?:\b|（|\(|$)", re.IGNORECASE)
    body = extract_section(changelog_text, tag_pattern)
    source = f"tag:{tag}"

    if not body:
        unreleased_pattern = re.compile(r"^##\s+(?:未发布|Unreleased)(?:\b|（|\(|$)", re.IGNORECASE)
        body = extract_section(changelog_text, unreleased_pattern)
        source = "fallback:unreleased" if body else "fallback:default"

    if not body:
        body = (
            f"本次发布为 **{tag}**，完整版本演进与历史变更请查看随版附带的 "
            "`CHANGELOG.md` 与 `DEVELOPMENT-LOG.md`。"
        )

    notes = f"""## KitCast 轻享投屏 {tag}

专为 **Android 4.4+ (API 19 / KitKat)** 老电视打造的轻量、无广告、免登录、纯 Kotlin DLNA 投屏接收端。

### 本次版本演进

{body}

### 随版附带文件

- `{apk_name}`：Android 4.4+ 通用安装包（纯 Kotlin/Java，零 NDK `.so`，V1 + V2 双重签名）
- `CHANGELOG.md`：完整结构化变更记录（源自 `docs/changelog.md`）
- `DEVELOPMENT-LOG.md`：项目分阶段开发与排障历程（源自 `docs/development-log.md`）
- `SHA256SUMS.txt`：上述安装包与文档的 SHA-256 校验值

### Android 4.4 安装说明

1. 下载下方 `{apk_name}` 并复制到 **FAT32 格式** U 盘根目录（可用 `SHA256SUMS.txt` 校验完整性）。
2. 在电视设置中开启 **「允许安装未知来源应用」**。
3. 插入 U 盘，使用电视自带文件管理器点击 APK 安装并首次打开一次，确认右上角显示绿色 **「DLNA 投屏已就绪」**。

### 兼容性校验

- `minSdkVersion = 19`（Android 4.4 KitKat）
- 已开启 **V1 (JAR) + V2** 双重签名
- 已通过 JVM 单元测试与 Release 签名校验
"""
    return notes, source


def main() -> int:
    parser = argparse.ArgumentParser(description="Generate GitHub Release notes from docs/changelog.md")
    parser.add_argument("tag", help="Release tag, e.g. v1.0.1")
    parser.add_argument("--changelog", default="docs/changelog.md", help="Path to changelog markdown")
    parser.add_argument("--apk", default="", help="APK filename (defaults to KitCast-<tag>.apk)")
    parser.add_argument("--out", default="RELEASE_NOTES.md", help="Output markdown file path")
    args = parser.parse_args()

    apk_name = args.apk or f"KitCast-{args.tag}.apk"
    changelog_text = ""
    if os.path.exists(args.changelog):
        with open(args.changelog, "r", encoding="utf-8") as f:
            changelog_text = f.read()

    notes, source = build_release_notes(args.tag, changelog_text, apk_name)
    with open(args.out, "w", encoding="utf-8") as f:
        f.write(notes)

    print(f"Generated {args.out} for {args.tag} ({source})")
    return 0


if __name__ == "__main__":
    sys.exit(main())
