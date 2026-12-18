#!/usr/bin/env python3
"""离线重拼镜像: 以上一版镜像 tar 为底, 只替换附加层里的 relay.py (Docker Hub 限流时用)。
官方层/config 结构原样保留, 只换最后一层的 diff_id。"""
import gzip, hashlib, io, json, os, tarfile, zipfile

SRC = os.path.expanduser("~/workspace/qintube-relay-image-amd64.tar.gz")
WORK = "/tmp/imgfix"
os.makedirs(WORK, exist_ok=True)

def sha256(b): return hashlib.sha256(b).hexdigest()

# 1) 解开旧镜像
with gzip.open(SRC, "rb") as f:
    data = f.read()
with tarfile.open(fileobj=io.BytesIO(data)) as tf:
    tf.extractall(WORK)
manifest = json.load(open(f"{WORK}/manifest.json"))[0]
cfg_name = manifest["Config"]
cfg = json.load(open(f"{WORK}/{cfg_name}"))
old_layers = manifest["Layers"]  # 前 4 层官方 + 最后 1 层附加层
official = old_layers[:-1]

# 2) 从旧附加层里探 site-packages 路径
old_extra = f"{WORK}/{old_layers[-1]}"
site_pkgs = None
with tarfile.open(old_extra) as tf:
    for name in tf.getnames():
        if "site-packages/yt_dlp/__init__.py" in name:
            site_pkgs = name.split("/yt_dlp/")[0].rstrip("/")
            break
assert site_pkgs, "site-packages not found"
print("site-packages:", site_pkgs)

# 3) 新附加层: 新 relay.py + 原 wheel 内容
import glob
wheel_paths = sorted(glob.glob("/tmp/imgbuild-amd64/*.whl"))
assert wheel_paths, "wheel missing"
extra = io.BytesIO()
with tarfile.open(fileobj=extra, mode="w") as tf:
    rp = os.path.expanduser("~/workspace/qin-tube/relay/relay.py")
    content = open(rp, "rb").read()
    ti = tarfile.TarInfo("relay.py"); ti.size = len(content); ti.mode = 0o644
    tf.addfile(ti, io.BytesIO(content))
    for wheel_path in wheel_paths:
        with zipfile.ZipFile(wheel_path) as zf:
            for name in zf.namelist():
                if name.endswith("/"):
                    continue
                d = zf.read(name)
                ti = tarfile.TarInfo(f"{site_pkgs}/{name}")
                ti.size = len(d); ti.mode = 0o644
                tf.addfile(ti, io.BytesIO(d))
extra_bytes = extra.getvalue()
extra_id = sha256(extra_bytes)

# 4) 更新 config 的最后一层 diff_id, 其余原样
cfg["rootfs"]["diff_ids"][-1] = "sha256:" + extra_id
cfg_bytes = json.dumps(cfg).encode()
new_cfg_name = sha256(cfg_bytes) + ".json"

# 5) 重新打包 (官方层文件直接从解开的目录读)
out_raw = f"{WORK}/image.tar"
with tarfile.open(out_raw, "w") as tf:
    def add_bytes(name, b):
        ti = tarfile.TarInfo(name); ti.size = len(b); ti.mode = 0o644
        tf.addfile(ti, io.BytesIO(b))
    def add_file(name, path):
        ti = tarfile.TarInfo(name); ti.size = os.path.getsize(path); ti.mode = 0o644
        with open(path, "rb") as fh:
            tf.addfile(ti, fh)
    add_bytes(new_cfg_name, cfg_bytes)
    layer_paths = []
    for p in official:
        layer_paths.append(p); add_file(p, f"{WORK}/{p}")
    ep = f"{extra_id}/layer.tar"; layer_paths.append(ep); add_bytes(ep, extra_bytes)
    add_bytes("manifest.json", json.dumps([{"Config": new_cfg_name,
                                             "RepoTags": ["qintube-relay:latest"],
                                             "Layers": layer_paths}]).encode())
with open(out_raw, "rb") as f_in, gzip.open(SRC, "wb", compresslevel=6) as f_out:
    while True:
        chunk = f_in.read(1 << 20)
        if not chunk: break
        f_out.write(chunk)
print("DONE", SRC, os.path.getsize(SRC) // 1024 // 1024, "MB")
