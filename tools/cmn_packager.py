#!/usr/bin/env python3
"""PinyinStar audio-cmn 音节包校验与打包工具（仅依赖 Python3 标准库）。

用法：
    python3 tools/cmn_packager.py --check
    python3 tools/cmn_packager.py --pack
    python3 tools/cmn_packager.py --pack --cmn-base-url https://example.com/audio/cmn/

--check : 校验 pinyin_seed.json 与 cmn_index.json 的 audioId 一一对应、路径/时长/许可一致、
          所有引用闭合、calloutHanzi 与代理字一致，并可选检查实际音频文件是否齐全。
--pack  : 在校验通过后生成 app/src/main/assets/audio/cmn/manifest.json 与 tools/download_urls.json，
          并输出 audio-cmn 的 CC BY-SA 署名声明。

音频素材署名（CC BY-SA 4.0）：
    audio-cmn 真人普通话音节包 — PinyinStar / audio-cmn contributors，CC BY-SA 4.0。
    再分发或改编须保留本署名并以相同许可共享；Kokoro-82M 模型另按 Apache-2.0 署名。
"""

from __future__ import annotations

import argparse
import json
import sys
from pathlib import Path
from typing import Any

DEFAULT_ROOT = Path(__file__).resolve().parent.parent
ASSETS = Path("app/src/main/assets")
SEED_FILE = ASSETS / "pinyin_seed.json"
INDEX_FILE = ASSETS / "cmn_index.json"
MANIFEST_OUT = ASSETS / "audio/cmn/manifest.json"
DOWNLOAD_URLS_OUT = Path("tools/download_urls.json")

ATTRIBUTION = (
    "audio-cmn 真人普通话音节包：Copyright (c) PinyinStar / audio-cmn contributors，"
    "采用 Creative Commons Attribution-ShareAlike 4.0 International (CC BY-SA 4.0) 许可。"
    "再分发或改编须保留本署名、注明修改并以相同许可共享；"
    "Kokoro-82M 语音合成模型采用 Apache-2.0 许可，须保留其原始 LICENSE 与 NOTICE。"
)

DEFAULT_CMN_BASE_URL = (
    "https://huggingface.co/datasets/PinyinStar/audio-cmn/resolve/main/audio/cmn/"
)

SCHEMA_VERSION = 1
EXPECTED_AUDIO_DIR = "audio/cmn/"
ALLOWED_EXTENSIONS = {".mp3", ".wav", ".ogg", ".m4a", ".flac"}

DEFAULT_MODEL_SPECS = [
    {
        "id": "kokoro_gpu",
        "displayName": "Kokoro-82M GPU 语音合成模型 (295MB)",
        "urls": [
            "https://huggingface.co/litert-community/Kokoro-82M/resolve/main/kokoro_int8_gpu_fp16.litertlm"
        ],
        "relativePath": "models/kokoro_int8_gpu_fp16.litertlm",
        "expectedBytes": 295 * 1024 * 1024,
        "sha256": "",
        "license": "Apache-2.0",
        "archiveType": "NONE",
    },
    {
        "id": "kokoro_cpu",
        "displayName": "Kokoro-82M CPU 降级模型 (295MB)",
        "urls": [
            "https://huggingface.co/litert-community/Kokoro-82M/resolve/main/kokoro_int8_fp16.litertlm"
        ],
        "relativePath": "models/kokoro_int8_fp16.litertlm",
        "expectedBytes": 295 * 1024 * 1024,
        "sha256": "",
        "license": "Apache-2.0",
        "archiveType": "NONE",
    },
    {
        "id": "qwen3_0_6b",
        "displayName": "Qwen3-0.6B-Q4_K_M 端侧出题模型 (~380MB)",
        "urls": [
            "https://huggingface.co/Qwen/Qwen3-0.6B-GGUF/resolve/main/Qwen3-0.6B-Q4_K_M.gguf"
        ],
        "relativePath": "models/Qwen3-0.6B-Q4_K_M.gguf",
        "expectedBytes": 380 * 1024 * 1024,
        "sha256": "",
        "license": "Apache-2.0",
        "archiveType": "NONE",
    },
    {
        "id": "sherpa_onnx_asr_zh_int8",
        "displayName": "sherpa-onnx 中文 ASR INT8 模型包 (~80MB, ZIP)",
        "urls": [
            "https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/sherpa-onnx-paraformer-zh-int8.zip"
        ],
        "relativePath": "models/sherpa-onnx-asr-zh-int8.zip",
        "expectedBytes": 80 * 1024 * 1024,
        "sha256": "",
        "license": "Apache-2.0",
        "archiveType": "ZIP",
        "extractTo": "models/sherpa-onnx-asr-zh-int8",
    },
    {
        "id": "audio_cmn_pack",
        "displayName": "audio-cmn 真人音节包 (ZIP)",
        "urls": ["https://huggingface.co/datasets/PinyinStar/audio-cmn/resolve/main/audio-cmn.zip"],
        "relativePath": "audio/cmn/audio-cmn.zip",
        "expectedBytes": 0,
        "sha256": "",
        "license": "CC BY-SA 4.0",
        "archiveType": "ZIP",
        "extractTo": "audio/cmn",
    },
]


def load_json(path: Path) -> dict[str, Any]:
    if not path.is_file():
        raise ValueError(f"缺少必需文件: {path}")
    try:
        data = json.loads(path.read_text(encoding="utf-8"))
    except (OSError, json.JSONDecodeError) as exc:
        raise ValueError(f"无法解析 JSON {path}: {exc}") from exc
    if not isinstance(data, dict):
        raise ValueError(f"JSON 根节点必须是对象: {path}")
    return data


def validate(root: Path, check_files: bool = False) -> tuple[dict[str, Any], dict[str, Any], list[str], list[str]]:
    """返回 (seed, index, errors, warnings)。"""
    seed_path = root / SEED_FILE
    index_path = root / INDEX_FILE
    seed = load_json(seed_path)
    index = load_json(index_path)
    errors: list[str] = []
    warnings: list[str] = []

    audio_assets = seed.get("audio_assets")
    if not isinstance(audio_assets, list) or not audio_assets:
        errors.append("pinyin_seed.json 缺少非空 audio_assets 数组")
        return seed, index, errors, warnings

    assets_by_id: dict[str, dict[str, Any]] = {}
    for i, item in enumerate(audio_assets):
        if not isinstance(item, dict):
            errors.append(f"audio_assets[{i}] 不是对象")
            continue
        aid = item.get("id")
        rel = item.get("relativePath")
        if not isinstance(aid, str) or not aid:
            errors.append(f"audio_assets[{i}] 缺少合法 id")
            continue
        if aid in assets_by_id:
            errors.append(f"audio_assets 存在重复 audioId: {aid}")
            continue
        assets_by_id[aid] = item
        if not isinstance(rel, str) or not rel.startswith(EXPECTED_AUDIO_DIR):
            errors.append(f"audio_assets[{aid}].relativePath 非法: {rel!r}")
        elif Path(rel).suffix.lower() not in ALLOWED_EXTENSIONS:
            errors.append(f"audio_assets[{aid}] 扩展名不受支持: {rel}")
        if not isinstance(item.get("durationMs"), int) or item["durationMs"] <= 0:
            errors.append(f"audio_assets[{aid}].durationMs 非法")
        if item.get("license") != "CC BY-SA":
            warnings.append(f"audio_assets[{aid}] 许可非 CC BY-SA: {item.get('license')!r}")

    index_ids = set(index.keys())
    asset_ids = set(assets_by_id.keys())
    for aid in sorted(index_ids - asset_ids):
        errors.append(f"cmn_index.json 多出 audioId: {aid}")
    for aid in sorted(asset_ids - index_ids):
        errors.append(f"pinyin_seed.json 多出 audioId: {aid}")

    for aid in sorted(index_ids & asset_ids):
        entry = index[aid]
        asset = assets_by_id[aid]
        if not isinstance(entry, dict):
            errors.append(f"cmn_index.json[{aid}] 不是对象")
            continue
        expected = {
            "file": asset["relativePath"],
            "durationMs": asset["durationMs"],
            "license": asset["license"],
        }
        for key, value in expected.items():
            if entry.get(key) != value:
                errors.append(
                    f"cmn_index.json[{aid}].{key}={entry.get(key)!r} 与 "
                    f"pinyin_seed.json ({value!r}) 不一致"
                )
        rel = entry.get("file")
        if isinstance(rel, str) and rel.startswith(EXPECTED_AUDIO_DIR):
            filename = Path(rel).name
            if not filename or filename != aid + Path(rel).suffix:
                warnings.append(f"audioId {aid} 与文件名 {filename} 命名不一致")

    # 所有题目/词条引用的 audioId 必须闭合
    for key in ("phonemes", "syllables", "words"):
        rows = seed.get(key, [])
        if not isinstance(rows, list):
            errors.append(f"pinyin_seed.json 缺少数组 {key}")
            continue
        for row in rows:
            if not isinstance(row, dict):
                continue
            aid = row.get("audioId")
            rid = row.get("id", "?")
            if aid not in assets_by_id:
                errors.append(f"{key}[{rid}].audioId={aid!r} 不在音频清单中")
            elif key == "phonemes" and row.get("calloutHanzi") and row["calloutHanzi"] != assets_by_id[aid].get("text"):
                errors.append(
                    f"phonemes[{rid}].calloutHanzi={row['calloutHanzi']!r} 与 "
                    f"audioId {aid} 的代理字 {assets_by_id[aid].get('text')!r} 不一致"
                )

    # 检查索引中 audioId 与文件一一对应（不允许两个 audioId 指向同一文件）
    by_file: dict[str, str] = {}
    for aid, entry in index.items():
        if isinstance(entry, dict) and isinstance(entry.get("file"), str):
            f = entry["file"]
            if f in by_file:
                errors.append(f"多个 audioId 指向同一文件 {f}: {by_file[f]}, {aid}")
            by_file[f] = aid

    if check_files:
        for aid, entry in sorted(index.items()):
            if not isinstance(entry, dict):
                continue
            f = root / "app/src/main/assets" / str(entry.get("file", ""))
            if not f.is_file():
                warnings.append(f"音频文件尚未就位: {entry.get('file')} ({aid})")
                break
        else:
            print(f"[check] 全部 {len(index)} 个音频文件已就位")

    return seed, index, errors, warnings


def build_manifest(index: dict[str, Any], assets_by_id: dict[str, dict[str, Any]]) -> dict[str, Any]:
    audio_map = {}
    for aid in sorted(index.keys()):
        entry = index[aid]
        asset = assets_by_id.get(aid, {})
        audio_map[aid] = {
            "file": entry["file"],
            "durationMs": entry["durationMs"],
            "license": entry.get("license", "CC BY-SA"),
            "text": asset.get("text", ""),
            "kind": asset.get("kind", ""),
        }
    return {
        "schemaVersion": SCHEMA_VERSION,
        "pack": "audio-cmn",
        "license": "CC BY-SA 4.0",
        "attribution": ATTRIBUTION,
        "count": len(audio_map),
        "generatedBy": "tools/cmn_packager.py",
        "audio": audio_map,
    }


def build_download_urls(
    manifest: dict[str, Any],
    cmn_base_url: str,
    model_urls: dict[str, list[str]] | None = None,
) -> dict[str, Any]:
    if not cmn_base_url.endswith("/"):
        cmn_base_url += "/"
    models = []
    for spec in DEFAULT_MODEL_SPECS:
        item = dict(spec)
        if model_urls and spec["id"] in model_urls:
            item["urls"] = list(model_urls[spec["id"]])
        models.append(item)

    files = [
        {
            "id": aid,
            "file": info["file"],
            "durationMs": info["durationMs"],
            "text": info["text"],
            "kind": info["kind"],
            "url": cmn_base_url + Path(info["file"]).name,
        }
        for aid, info in manifest["audio"].items()
    ]
    return {
        "schemaVersion": SCHEMA_VERSION,
        "generatedBy": "tools/cmn_packager.py",
        "attribution": ATTRIBUTION,
        "models": models,
        "audio_cmn": {
            "id": "audio_cmn",
            "license": "CC BY-SA 4.0",
            "attribution": ATTRIBUTION,
            "baseUrl": cmn_base_url,
            "manifestPath": "audio/cmn/manifest.json",
            "count": len(files),
            "files": files,
        },
    }


def write_json(path: Path, payload: dict[str, Any]) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(
        json.dumps(payload, ensure_ascii=False, indent=2, sort_keys=False) + "\n",
        encoding="utf-8",
    )


def print_attribution() -> None:
    print("=" * 72)
    print("audio-cmn 署名声明 (CC BY-SA 4.0)")
    print(ATTRIBUTION)
    print("=" * 72)


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description="PinyinStar audio-cmn 校验 / 打包工具")
    mode = parser.add_mutually_exclusive_group(required=True)
    mode.add_argument("--check", action="store_true", help="仅校验 audioId 与文件映射")
    mode.add_argument("--pack", action="store_true", help="校验并生成 manifest.json 与 download_urls.json")
    parser.add_argument("--root", type=Path, default=DEFAULT_ROOT, help="工程根目录")
    parser.add_argument("--check-files", action="store_true", help="同时检查 assets 下实际音频文件是否存在")
    parser.add_argument("--cmn-base-url", default=DEFAULT_CMN_BASE_URL, help="audio-cmn 文件下载基地址")
    parser.add_argument(
        "--model-url",
        action="append",
        default=[],
        metavar="ID=URL",
        help="覆盖指定模型的下载 URL，可重复传入，例如 kokoro_gpu=https://...",
    )
    args = parser.parse_args(argv)

    model_urls: dict[str, list[str]] = {}
    for pair in args.model_url:
        if "=" not in pair:
            parser.error(f"--model-url 需要 ID=URL 形式: {pair}")
        mid, url = pair.split("=", 1)
        model_urls.setdefault(mid.strip(), []).append(url.strip())

    try:
        seed, index, errors, warnings = validate(args.root, check_files=args.check_files)
    except ValueError as exc:
        print(f"[ERROR] {exc}", file=sys.stderr)
        return 2

    for w in warnings:
        print(f"[WARN]  {w}")
    if errors:
        for e in errors:
            print(f"[ERROR] {e}", file=sys.stderr)
        print(f"[FAIL] 发现 {len(errors)} 个错误，共校验 {len(index)} 个 audioId")
        return 1

    assets_by_id = {a["id"]: a for a in seed["audio_assets"]}
    print(f"[OK] 校验通过：{len(index)} 个 audioId 与文件一一对应，引用全部闭合")

    if args.check:
        print_attribution()
        return 0

    manifest = build_manifest(index, assets_by_id)
    download_urls = build_download_urls(manifest, args.cmn_base_url, model_urls)
    manifest_path = args.root / MANIFEST_OUT
    urls_path = args.root / DOWNLOAD_URLS_OUT
    write_json(manifest_path, manifest)
    write_json(urls_path, download_urls)
    print(f"[PACK] 已生成 {manifest_path.relative_to(args.root)} ({manifest['count']} 条)")
    print(f"[PACK] 已生成 {urls_path.relative_to(args.root)} ({len(download_urls['models'])} 个模型 + {manifest['count']} 个音节)")
    print_attribution()
    return 0


if __name__ == "__main__":
    sys.exit(main())
