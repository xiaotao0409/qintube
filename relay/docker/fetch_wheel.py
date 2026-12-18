#!/usr/bin/env python3
"""从 PyPI 下载指定版本 yt-dlp wheel 到 /tmp/imgbuild-amd64/yt.whl (离线重拼镜像用)。"""
import json, os, shutil, sys, urllib.request

VER = sys.argv[1] if len(sys.argv) > 1 else "2026.12.06"
DST = "/tmp/imgbuild-amd64/yt.whl"
UA = {"User-Agent": "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"}

meta = json.load(urllib.request.urlopen(urllib.request.Request(f"https://pypi.org/pypi/yt-dlp/{VER}/json", headers=UA), timeout=60))
wheel = next(u for u in meta["urls"] if u["packagetype"] == "bdist_wheel")
os.makedirs(os.path.dirname(DST), exist_ok=True)
if os.path.exists(DST):
    shutil.copy(DST, DST + ".bak")
urllib.request.urlretrieve(wheel["url"], DST)
print("wheel:", wheel["filename"], os.path.getsize(DST) // 1024, "KB ->", DST)
