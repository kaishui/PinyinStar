#!/usr/bin/env python3
"""PinyinStar 工程完整性校验（仅依赖 Python3 标准库）。

校验项：
  1. 所有 JSON 文件可解析；
  2. AndroidManifest.xml 与 res/values/strings.xml 等所有 XML 合法；
  3. docs/schema.sql 可在 sqlite3 :memory: 中完整执行；
  4. docs/*.md 与 README.md 中引用的源码路径真实存在；
  5. 文档中 Mermaid 代码块围栏配对且图类型合法；
  6. 统计工程文件数与代码行数。

用法：
    python3 tools/verify_project.py
"""

from __future__ import annotations

import json
import re
import sqlite3
import sys
import xml.etree.ElementTree as ET
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
IGNORED_DIRS = {".gradle", "build", ".idea", ".git", ".externalNativeBuild", "captures"}
SOURCE_EXTS = {".kt", ".py", ".kts", ".sql", ".xml", ".json", ".properties"}
DOC_EXTS = {".md"}
CODE_EXTS = {".kt", ".py", ".kts", ".sql", ".xml", ".json", ".properties"}
MERMAID_TYPES = {"flowchart", "graph", "sequenceDiagram", "classDiagram", "stateDiagram-v2", "erDiagram", "pie", "gantt"}

# 匹配文档中的工程路径（不含通配符与构建产物路径）
PATH_RE = re.compile(
    r"(?:(?:app|docs|tools|gradle)/[A-Za-z0-9_./-]+|"
    r"(?:settings\.gradle\.kts|build\.gradle\.kts|gradle\.properties|\.gitignore|README\.md))"
)
FENCE_RE = re.compile(r"^```([a-zA-Z0-9_-]*)\s*$")


def iter_project_files() -> list[Path]:
    files: list[Path] = []
    for path in sorted(ROOT.rglob("*")):
        if not path.is_file():
            continue
        if any(part in IGNORED_DIRS for part in path.relative_to(ROOT).parts):
            continue
        files.append(path)
    return files


def check_json(files: list[Path]) -> tuple[int, list[str]]:
    errors: list[str] = []
    checked = 0
    for path in files:
        if path.suffix.lower() != ".json":
            continue
        checked += 1
        try:
            json.loads(path.read_text(encoding="utf-8"))
        except (OSError, UnicodeDecodeError, json.JSONDecodeError) as exc:
            errors.append(f"JSON 解析失败 {path.relative_to(ROOT)}: {exc}")
    return checked, errors


def check_xml(files: list[Path]) -> tuple[int, list[str]]:
    errors: list[str] = []
    checked = 0
    for path in files:
        if path.suffix.lower() != ".xml":
            continue
        checked += 1
        try:
            ET.parse(path)
        except (OSError, ET.ParseError) as exc:
            errors.append(f"XML 非法 {path.relative_to(ROOT)}: {exc}")
    manifest = ROOT / "app/src/main/AndroidManifest.xml"
    strings = ROOT / "app/src/main/res/values/strings.xml"
    for required in (manifest, strings):
        if not required.is_file():
            errors.append(f"缺少必需 XML: {required.relative_to(ROOT)}")
    return checked, errors


def check_schema() -> tuple[int, list[str]]:
    schema = ROOT / "docs/schema.sql"
    if not schema.is_file():
        return 0, ["缺少 docs/schema.sql"]
    errors: list[str] = []
    conn = sqlite3.connect(":memory:")
    try:
        conn.executescript(schema.read_text(encoding="utf-8"))
        rows = conn.execute(
            "SELECT name FROM sqlite_master WHERE type='table' AND name NOT LIKE 'sqlite_%' ORDER BY name"
        ).fetchall()
        count = len(rows)
        if count < 8:
            errors.append(f"docs/schema.sql 建表数量异常: {count}")
    except (OSError, sqlite3.Error) as exc:
        errors.append(f"docs/schema.sql 执行失败: {exc}")
        count = 0
    finally:
        conn.close()
    return count, errors


def check_doc_paths(files: list[Path]) -> tuple[int, int, list[str]]:
    errors: list[str] = []
    docs = [p for p in files if p.suffix.lower() in DOC_EXTS and p.name != "LICENSE"]
    checked = 0
    missing = 0
    seen: set[tuple[str, str]] = set()
    for doc in docs:
        text = doc.read_text(encoding="utf-8")
        for raw in PATH_RE.findall(text):
            candidate = raw.strip("./")
            if "*" in candidate or ".." in candidate:
                continue
            # 构建产物、输出 APK 等不属于源码引用
            if "/build/" in candidate or candidate.startswith("build/"):
                continue
            path = ROOT / candidate
            suffix = path.suffix.lower()
            if suffix not in SOURCE_EXTS and candidate not in {".gitignore", "README.md"}:
                continue
            key = (str(doc.relative_to(ROOT)), candidate)
            if key in seen:
                continue
            seen.add(key)
            checked += 1
            if not path.is_file():
                missing += 1
                errors.append(f"文档引用路径不存在 {doc.relative_to(ROOT)} -> {candidate}")
    return len(docs), checked, errors


def check_mermaid(files: list[Path]) -> tuple[int, list[str]]:
    errors: list[str] = []
    blocks = 0
    for doc in files:
        if doc.suffix.lower() not in DOC_EXTS:
            continue
        lines = doc.read_text(encoding="utf-8").splitlines()
        in_fence = False
        in_mermaid = False
        mermaid_lines: list[str] = []
        for lineno, line in enumerate(lines, start=1):
            match = FENCE_RE.match(line.strip())
            if match:
                lang = match.group(1)
                if not in_fence:
                    in_fence = True
                    in_mermaid = lang == "mermaid"
                    mermaid_lines = []
                else:
                    if in_mermaid:
                        blocks += 1
                        first = next((s.strip() for s in mermaid_lines if s.strip()), "")
                        if not any(first.startswith(t) for t in MERMAID_TYPES):
                            errors.append(
                                f"Mermaid 图类型不合法 {doc.relative_to(ROOT)}:{lineno}: {first!r}"
                            )
                        if "flowchart" in first or first.startswith("graph"):
                            if sum(1 for s in mermaid_lines if s.count("[") != s.count("]")) > 0:
                                errors.append(f"Mermaid 方括号不配对 {doc.relative_to(ROOT)}:{lineno}")
                    in_fence = False
                    in_mermaid = False
            elif in_mermaid:
                mermaid_lines.append(line)
        if in_fence:
            errors.append(f"Markdown 代码块未闭合: {doc.relative_to(ROOT)}")
    return blocks, errors


def main() -> int:
    files = iter_project_files()
    errors: list[str] = []

    json_count, json_errors = check_json(files)
    errors.extend(json_errors)
    xml_count, xml_errors = check_xml(files)
    errors.extend(xml_errors)
    table_count, schema_errors = check_schema()
    errors.extend(schema_errors)
    doc_count, path_refs, doc_errors = check_doc_paths(files)
    errors.extend(doc_errors)
    mermaid_blocks, mermaid_errors = check_mermaid(files)
    errors.extend(mermaid_errors)

    code_lines = 0
    for path in files:
        if path.suffix.lower() in CODE_EXTS:
            try:
                code_lines += sum(1 for line in path.read_text(encoding="utf-8").splitlines() if line.strip())
            except UnicodeDecodeError:
                errors.append(f"非 UTF-8 文本文件: {path.relative_to(ROOT)}")

    print("=" * 64)
    print("PinyinStar 工程校验报告")
    print("=" * 64)
    print(f"工程文件总数        : {len(files)}")
    print(f"代码/配置文件行数   : {code_lines}（非空行，含 .kt/.py/.kts/.sql/.xml/.json/.properties）")
    print(f"JSON 可解析         : {json_count}/{sum(1 for p in files if p.suffix.lower() == '.json')}")
    print(f"XML 合法            : {xml_count}/{sum(1 for p in files if p.suffix.lower() == '.xml')}")
    print(f"schema.sql 建表数   : {table_count}（sqlite3 :memory: 执行通过）")
    print(f"文档源码路径引用    : {path_refs} 项（来自 {doc_count} 个 .md 文档）")
    print(f"Mermaid 图块        : {mermaid_blocks} 个")
    if errors:
        print("-" * 64)
        print(f"[FAIL] 发现 {len(errors)} 个问题：")
        for err in errors:
            print(f"  - {err}")
        return 1
    print("-" * 64)
    print("[PASS] 全部校验通过")
    return 0


if __name__ == "__main__":
    sys.exit(main())
