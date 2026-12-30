#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""从 PinyinStar Android 工程的 pinyin_seed.json 生成微信小程序版资源：

1. 裁剪数据并写出 PinyinStarMiniapp/data/pinyin.js（module.exports 形式，供小程序 require）
2. 用 macOS 自带中文语音（Tingting）合成示范音，经 ffmpeg 压成 16kHz 单声道小体积 mp3，
   写入 PinyinStarMiniapp/audio/*.mp3，并输出 audio_keys.js 供运行期判断是否可播。
3. 输出 data/tone_marks.js：按小节标注声调的合成表（可选，当前逻辑在前端实现）。

用法：python3 tools/build_miniapp_assets.py [--skip-audio] [--currency N]
"""
import argparse
import json
import os
import subprocess
import sys
import tempfile
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent          # PinyinStar
SEED = ROOT / "app" / "src" / "main" / "assets" / "pinyin_seed.json"
MINI = ROOT.parent / "PinyinStarMiniapp"
DATA_DIR = MINI / "data"
AUDIO_DIR = MINI / "audio"
VOICE = "Tingting"
RATE = 165  # 稍慢，适合儿童


def load_seed():
    return json.loads(SEED.read_text(encoding="utf-8"))


def collect(seed):
    phonemes = seed["phonemes"]
    syllables = seed["syllables"]
    hanzi = seed["hanzi"]
    words = seed["words"]
    lessons = seed["lessons"]
    items = seed["lesson_items"]

    ph_by_id = {x["id"]: x for x in phonemes}
    sy_by_id = {x["id"]: x for x in syllables}
    hz_by_id = {x["id"]: x for x in hanzi}
    wd_by_id = {x["id"]: x for x in words}

    need_sy, need_hz, need_wd = set(), set(), set()
    for it in items:
        t, i = it["itemType"], it["itemId"]
        if i in sy_by_id:
            need_sy.add(i)
            plain = sy_by_id[i]["plain"]
            for x in syllables:                       # 四声练习 / 拼读题需要同音节不同声调的干扰项
                if x["plain"] == plain:
                    need_sy.add(x["id"])
        if i in hz_by_id:
            need_hz.add(i)
            need_sy.add(hz_by_id[i]["syllableId"])
        if i in wd_by_id:
            need_wd.add(i)
    for s in list(need_sy):
        ex = sy_by_id[s].get("exampleHanziId")
        if ex and ex in hz_by_id:
            need_hz.add(ex)

    # 精简字段，减小小程序包体
    ph_out = [
        {k: p.get(k) for k in ("id", "type", "code", "display", "calloutHanzi", "groupId", "mnemonic")}
        for p in phonemes
    ]
    sy_out = [
        {k: sy_by_id[i].get(k) for k in ("id", "plain", "toneMark", "tone", "initialId", "finalId", "splitPattern", "isCommon", "exampleHanziId")}
        for i in sorted(need_sy)
    ]
    hz_out = [
        {k: hz_by_id[i].get(k) for k in ("id", "char", "syllableId", "level", "strokes", "strokeOrderJson")}
        for i in sorted(need_hz)
    ]
    wd_out = [
        {k: wd_by_id[i].get(k) for k in ("id", "text", "pinyinJson", "hanziIdsJson", "audioText")}
        for i in sorted(need_wd)
    ]
    lessons_out = [
        {k: l.get(k) for k in ("id", "unit", "title", "prerequisiteIds", "modes", "starThresholds")}
        for l in lessons
    ]
    items_out = [
        {k: it.get(k) for k in ("id", "lessonId", "itemType", "itemId", "order")}
        for it in items
    ]
    data = {
        "phonemes": ph_out,
        "syllables": sy_out,
        "hanzi": hz_out,
        "words": wd_out,
        "lessons": lessons_out,
        "lessonItems": items_out,
    }
    return data, ph_by_id, sy_by_id, hz_by_id, wd_by_id, need_sy, need_hz, need_wd


def audio_jobs(ph_by_id, sy_by_id, hz_by_id, wd_by_id, need_sy, need_hz, need_wd):
    jobs = []
    for pid, p in ph_by_id.items():
        jobs.append((f"p_{pid}", p["calloutHanzi"], 1.0))
    for sid in sorted(need_sy):
        s = sy_by_id[sid]
        ex = s.get("exampleHanziId")
        text = hz_by_id[ex]["char"] if ex in hz_by_id else s["toneMark"]
        jobs.append((f"s_{sid}", text, 1.0))
    for hid in sorted(need_hz):
        jobs.append((f"h_{hid}", hz_by_id[hid]["char"], 1.0))
    for wid in sorted(need_wd):
        jobs.append((f"w_{wid}", wd_by_id[wid].get("audioText") or wd_by_id[wid]["text"], 1.0))
    return jobs


def synth(job):
    key, text, _rate_scale = job
    out = AUDIO_DIR / f"{key}.mp3"
    if out.exists() and out.stat().st_size > 500:
        return key, True
    with tempfile.TemporaryDirectory() as td:
        aiff = Path(td) / "raw.aiff"
        cmd = [
            "say", "-v", VOICE, "-r", str(RATE), "-o", str(aiff), text,
        ]
        try:
            subprocess.run(cmd, check=True, capture_output=True, timeout=30)
            # 16k 单声道 24kbps，并裁掉首尾静音
            ff = [
                "ffmpeg", "-y", "-loglevel", "error", "-i", str(aiff),
                "-af", "silenceremove=start_periods=1:start_threshold=-45dB:stop_periods=1:stop_duration=0.05,areverse,silenceremove=start_periods=1:start_threshold=-45dB:stop_periods=1:stop_duration=0.05,areverse",
                "-ar", "16000", "-ac", "1", "-codec:a", "libmp3lame", "-b:a", "24k",
                str(out),
            ]
            subprocess.run(ff, check=True, capture_output=True, timeout=60)
            return key, out.exists() and out.stat().st_size > 300
        except Exception as ex:  # noqa: BLE001
            print(f"[warn] synthesize {key} ({text}) failed: {ex}", file=sys.stderr)
            if out.exists():
                out.unlink(missing_ok=True)
            return key, False


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--skip-audio", action="store_true")
    ap.add_argument("--workers", type=int, default=6)
    args = ap.parse_args()

    seed = load_seed()
    data, ph_by_id, sy_by_id, hz_by_id, wd_by_id, need_sy, need_hz, need_wd = collect(seed)

    DATA_DIR.mkdir(parents=True, exist_ok=True)
    AUDIO_DIR.mkdir(parents=True, exist_ok=True)

    (DATA_DIR / "pinyin.js").write_text(
        "module.exports = " + json.dumps(data, ensure_ascii=False, separators=(",", ":")) + ";\n",
        encoding="utf-8",
    )

    jobs = audio_jobs(ph_by_id, sy_by_id, hz_by_id, wd_by_id, need_sy, need_hz, need_wd)
    ok_keys = []
    if not args.skip_audio:
        with ThreadPoolExecutor(max_workers=args.workers) as pool:
            for key, ok in pool.map(synth, jobs):
                if ok:
                    ok_keys.append(key)
    else:
        ok_keys = [k for k, _, _ in jobs if (AUDIO_DIR / f"{k}.mp3").exists()]

    ok_keys.sort()
    (DATA_DIR / "audio_keys.js").write_text(
        "module.exports = " + json.dumps(ok_keys, ensure_ascii=False, separators=(",", ":")) + ";\n",
        encoding="utf-8",
    )

    total = sum((AUDIO_DIR / f"{k}.mp3").stat().st_size for k in ok_keys)
    print(json.dumps({
        "phonemes": len(data["phonemes"]),
        "syllables": len(data["syllables"]),
        "hanzi": len(data["hanzi"]),
        "words": len(data["words"]),
        "lessons": len(data["lessons"]),
        "lessonItems": len(data["lessonItems"]),
        "dataJsKB": round((DATA_DIR / "pinyin.js").stat().st_size / 1024, 1),
        "audioJobCount": len(jobs),
        "audioOkCount": len(ok_keys),
        "audioTotalKB": round(total / 1024, 1),
        "audioAvgKB": round(total / 1024 / max(1, len(ok_keys)), 2),
    }, ensure_ascii=False, indent=2))


if __name__ == "__main__":
    main()
