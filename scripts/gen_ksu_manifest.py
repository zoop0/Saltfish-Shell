#!/usr/bin/env python3
"""Build docs/ksu-devices.json from the 51-entry KSU collection.

Usage: gen_ksu_manifest.py <collection_dir> <url_map.json> <out_manifest.json>
"""
import hashlib
import json
import os
import re
import sys
import time

DEVICE_CODES = {
    "oppo A2x 5g": ["PJS110"],
    "oppo Reno": ["PCAM00"],
    "oppo A96 5g": ["PFUM10"],
    "realme GT5 150W": ["RMX3823"],
    "oppo A6 5g": ["PLS120"],
    "oppo A6x 5g": ["PLT140"],
    "oppo Find X8": ["PKB110"],
    "oppo Find X8s+": ["PLB110"],
    "oppo Reno14": ["PLA110"],
    "oneplus 13": ["PJZ110"],
    "oneplus 16": ["PYB110"],
    "oneplus Turbo 6X": ["PYS110"],
    "realme GT7 Pro 竞速版": ["RMX5090"],
}

PROFILE_FILENAMES = {
    "oppo A2x 5g": "profile_pjs110_4.19.191.priv1",
    "oppo Reno": "profile_pcam00_4.9.227.priv1",
    "oppo Reno14": "profile_reno14_97935.profile",
}

BRANDS = ("oppo", "oneplus", "realme")


def sha256_bytes(data: bytes) -> str:
    return hashlib.sha256(data).hexdigest()


def norm_model(text: str) -> str:
    return re.sub(r"[\s_\-+]+", "", text.strip().lower())


def model_aliases(folder: str):
    """Human aliases; app normalizes spaces/case before comparing."""
    raw = folder.strip()
    low = raw.lower()
    brand = next((b for b in BRANDS if low.startswith(b + " ")), "")
    rest = raw[len(brand):].strip() if brand else raw
    candidates = {raw, rest}
    if brand:
        candidates.add(f"{brand.title()} {rest}" if brand != "oneplus" else f"OnePlus {rest}")
        candidates.add(f"{brand} {rest}")
    for item in list(candidates):
        m = re.match(r"^(.*?)(?:\s*5g)$", item, flags=re.I)
        if m and m.group(1).strip():
            candidates.add(m.group(1).strip())
        else:
            candidates.add(item + " 5G")
    # Common punctuation/space variants are handled by the app's normalizer;
    # keep both a spaced and compact form in the manifest for readability/debug.
    for item in list(candidates):
        if " " in item:
            candidates.add(item.replace(" ", ""))
    aliases = sorted({a.strip() for a in candidates if a.strip()}, key=lambda s: (len(s), s.lower()))
    return aliases


def parse_entry(folder: str, path: str, url: str):
    data = open(path, "rb").read()
    file_sha = sha256_bytes(data)
    head = data[:8000]
    text = head.decode("utf-8", "ignore")
    stripped = text.lstrip()

    cve = ""
    android_text = "未知"
    min_api = 0
    max_api = 0
    if stripped.startswith("{"):
        try:
            obj = json.loads(data.decode("utf-8"))
        except Exception:
            obj = {}
        release = str(obj.get("release", "")).strip()
        cve = str(obj.get("cve", "")).strip()
        fmt = "profile_json"
        version = "Oplus-Multi-Root 3.04 · " + (cve or "profile")
    elif data.startswith(b"#!"):
        fmt = "shell"
        release = ""
        for pat in (r"4\.19\.\d+\+?", r"4\.9\.\d+(?:-perf)?\+?", r"5\.\d+\.\d+[^\s]*", r"6\.\d+\.\d+[^\s]*"):
            m = re.search(pat, text)
            if m:
                release = m.group(0)
                break
        m = re.search(r"KernelSU\s+([0-9.]+)\s*·\s*越狱\s*(v[0-9.]+)", text)
        version = f"KernelSU {m.group(1)} 越狱 {m.group(2)}" if m else "KernelSU 临时 Root 自包含脚本"
        rel = re.search(r"Android\s*(1[0-9])(?:\s*/\s*(?:Android\s*)?(1[0-9]))?", text)
        if rel:
            a = int(rel.group(1))
            b = int(rel.group(2) or rel.group(1))
            min_api, max_api = 20 + a, 20 + b
            android_text = f"Android {a}" + (f" / {b}" if b != a else "")
        # The 4.19 gl_v112 scripts are The GhostLock/4.19 chain.
        cve = "CVE-2026-43499" if release.startswith("4.") else ""
    elif stripped.startswith("#") or "release=" in stripped:
        fmt = "profile_kv"
        m = re.search(r"^release=([^\s]+)", text, flags=re.M)
        release = m.group(1) if m else ""
        cve = "CVE-2026-97935"
        version = "CVE-2026-97935 运行时 profile"
    else:
        fmt = "profile_bin"
        release = ""
        for pat in (rb"4\.19\.\d+\+?", rb"4\.9\.\d+(?:-perf)?\+?", rb"5\.\d+\.\d+[^\x00\s]*", rb"6\.\d+\.\d+[^\x00\s]*"):
            m = re.search(pat, head)
            if m:
                release = m.group(0).decode("ascii", "ignore")
                break
        cve = "CVE-2026-43499"
        version = "Oplus-Multi-Root 3.04 profile"

    major_match = re.match(r"(\d+)\.(\d+)", release)
    if not major_match:
        raise ValueError(f"cannot parse kernel release for {folder!r}: {release!r}")
    major = int(major_match.group(1))
    series = {4: "four", 5: "five", 6: "six"}.get(major, "unknown")

    canonical_model = folder.strip()
    norm_kernel = release.strip().lower()
    base_match = re.match(r"^(\d+\.\d+\.\d+)", release.strip())
    kernel_key = base_match.group(1).lower() if (fmt == "shell" and base_match) else norm_kernel.rstrip("+")
    device_fp = sha256_bytes(f"sfksu-device-v2|{kernel_key}|{canonical_model.lower()}|{fmt}".encode())
    file_fp = sha256_bytes(f"sfksu-file-v2|{file_sha}|{kernel_key}|{canonical_model.lower()}".encode())
    entry_id = "ksu-" + hashlib.sha1(canonical_model.encode()).hexdigest()[:10]

    if fmt == "shell":
        filename = "ksu"
    else:
        filename = PROFILE_FILENAMES.get(folder)
        if not filename:
            if fmt == "profile_json":
                filename = f"profile_{entry_id[4:10]}.json"
            elif fmt == "profile_kv":
                filename = f"profile_{entry_id[4:10]}.profile"
            else:
                filename = f"profile_{entry_id[4:10]}.priv1"

    return {
        "id": entry_id,
        "name": folder,
        "model": canonical_model,
        "canonicalModel": canonical_model,
        "modelAliases": model_aliases(folder),
        "deviceCodes": DEVICE_CODES.get(folder, []),
        "version": version,
        "kernelRelease": release,
        "kernelSeries": series,
        "kernelMajor": major,
        "format": fmt,
        "androidVersion": android_text,
        "androidMinApi": min_api,
        "androidMaxApi": max_api,
        "cve": cve,
        "downloadUrl": url,
        "filename": filename,
        "sha256": file_sha,
        "sizeBytes": len(data),
        "deviceFingerprint": device_fp,
        "fileFingerprint": file_fp,
        "requiresLoader": fmt != "shell",
        "loaderHint": "" if fmt == "shell" else "需要 Oplus Root 3.04 加载器导入此内核配置",
    }


def main():
    source, url_map_path, out_path = sys.argv[1:4]
    urls = json.load(open(url_map_path, encoding="utf-8"))
    folders = sorted(
        d for d in os.listdir(source)
        if os.path.isdir(os.path.join(source, d)) and os.path.isfile(os.path.join(source, d, "ksu"))
    )
    missing = [f for f in folders if f not in urls]
    if missing:
        raise SystemExit("missing URLs: " + ", ".join(missing))
    entries = []
    for folder in folders:
        entries.append(parse_entry(folder, os.path.join(source, folder, "ksu"), urls[folder]))
    # Four-series first, then five, then six; stable by model inside a generation.
    order = {"four": 0, "five": 1, "six": 2, "unknown": 3}
    entries.sort(key=lambda e: (order[e["kernelSeries"]], e["kernelMajor"], e["model"].lower()))
    stats = {
        "total": len(entries),
        "four": sum(1 for e in entries if e["kernelSeries"] == "four"),
        "five": sum(1 for e in entries if e["kernelSeries"] == "five"),
        "six": sum(1 for e in entries if e["kernelSeries"] == "six"),
        "shell": sum(1 for e in entries if e["format"] == "shell"),
        "profiles": sum(1 for e in entries if e["format"] != "shell"),
    }
    manifest = {
        "schema": 2,
        "updatedAt": time.strftime("%Y-%m-%dT%H:%M:%SZ", time.gmtime()),
        "stats": stats,
        "note": "Saltfish Shell 临时 Root 机型库。按四系(4.x)→五系(5.x)→六系(6.x)排序，严格校验机型别名 + 内核 release + 文件 SHA-256 指纹；五系/六系配置需要 Oplus Root 3.04 加载器导入。",
        "entries": entries,
    }
    with open(out_path, "w", encoding="utf-8") as f:
        json.dump(manifest, f, ensure_ascii=False, indent=2)
        f.write("\n")
    print(json.dumps(stats, ensure_ascii=False))
    for e in entries:
        if e["kernelSeries"] in ("four", "five"):
            print(f'{e["kernelSeries"]:4} {e["format"]:11} {e["kernelRelease"]:46} {e["model"]}')


if __name__ == "__main__":
    main()
