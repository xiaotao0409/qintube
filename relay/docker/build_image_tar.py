#!/usr/bin/env python3
"""手工拼一个 docker save 格式的镜像 tar (沙箱里没有 docker):
官方 python:3-alpine 层 + 一层 yt-dlp 包和 relay.py, 改好 Cmd/Env/端口。
用法: build_image_tar.py [amd64|arm64]"""
import gzip, hashlib, io, json, os, sys, tarfile, urllib.request, zipfile

ARCH = sys.argv[1] if len(sys.argv) > 1 else "amd64"
WORK = f"/tmp/imgbuild-{ARCH}"
os.makedirs(WORK, exist_ok=True)

UA = {"User-Agent": "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0 Safari/537.36"}

def get(url, headers=None, binary=False):
    h = dict(UA); h.update(headers or {})
    req = urllib.request.Request(url, headers=h)
    with urllib.request.urlopen(req, timeout=120) as r:
        return r.read() if binary else r.read().decode()

def sha256(b): return hashlib.sha256(b).hexdigest()

# 1) Docker Hub 拉 python:3-alpine 的 manifest/config/层
token = json.loads(get("https://auth.docker.io/token?service=registry.docker.io&scope=repository:library/python:pull"))["token"]
H = {"Authorization": f"Bearer {token}",
     "Accept": ", ".join(["application/vnd.docker.distribution.manifest.list.v2+json",
                          "application/vnd.docker.distribution.manifest.v2+json",
                          "application/vnd.oci.image.index.v1+json",
                          "application/vnd.oci.image.manifest.v1+json"])}
index = json.loads(get("https://registry-1.docker.io/v2/library/python/manifests/3-alpine", H))
digest = None
for m in index["manifests"]:
    p = m.get("platform", {})
    if p.get("architecture") == ARCH and p.get("os") == "linux":
        if ARCH == "arm64" and p.get("variant") not in (None, "v8"):
            continue
        digest = m["digest"]; break
assert digest, f"no manifest for {ARCH}"
man = json.loads(get(f"https://registry-1.docker.io/v2/library/python/manifests/{digest}", H))
def blob(d):
    bh = dict(UA); bh["Authorization"] = f"Bearer {token}"
    req = urllib.request.Request(f"https://registry-1.docker.io/v2/library/python/blobs/{d}", headers=bh)
    with urllib.request.urlopen(req, timeout=300) as r:
        return r.read()
config = json.loads(blob(man["config"]["digest"]))
print("python config ok, layers:", len(man["layers"]))

layer_tars, diff_ids, site_pkgs = [], [], None
for l in man["layers"]:
    raw = blob(l["digest"])
    tar_bytes = gzip.decompress(raw)
    did = sha256(tar_bytes)
    diff_ids.append(did); layer_tars.append(tar_bytes)
    with tarfile.open(fileobj=io.BytesIO(tar_bytes)) as tf:
        for name in tf.getnames():
            if name.endswith("site-packages") and "lib/python3" in name:
                site_pkgs = name
print("site-packages:", site_pkgs)
assert site_pkgs

# 2) yt-dlp wheel (纯 python, 直接解压进 site-packages)
meta = json.loads(get("https://pypi.org/pypi/yt-dlp/json"))
ver = meta["info"]["version"]
wheel_url = next(f["url"] for f in meta["urls"] if f["filename"].endswith("py3-none-any.whl"))
wheel_path = f"{WORK}/yt.whl"
if not os.path.exists(wheel_path):
    data = get(wheel_url, binary=True)
    open(wheel_path, "wb").write(data)
print("yt-dlp", ver)

# 3) 拼附加层: /relay.py + site-packages 里的 yt_dlp
extra = io.BytesIO()
with tarfile.open(fileobj=extra, mode="w") as tf:
    rp = os.path.expanduser("~/workspace/qin-tube/relay/relay.py")
    ti = tarfile.TarInfo("relay.py"); data = open(rp, "rb").read()
    ti.size = len(data); ti.mode = 0o644
    tf.addfile(ti, io.BytesIO(data))
    with zipfile.ZipFile(wheel_path) as zf:
        for name in zf.namelist():
            if name.endswith("/"):
                continue
            data = zf.read(name)
            ti = tarfile.TarInfo(f"{site_pkgs}/{name}")
            ti.size = len(data); ti.mode = 0o644
            tf.addfile(ti, io.BytesIO(data))
extra_bytes = extra.getvalue()
extra_id = sha256(extra_bytes)
layer_tars.append(extra_bytes); diff_ids.append(extra_id)

# 4) 新 config: 改 Cmd/Env/端口, 追加层
cfg = dict(config)
c = dict(cfg.get("config", {}))
env = list(c.get("Env", [])) + ["RELAY_HOST=0.0.0.0", "RELAY_PORT=8765"]
c["Env"] = env
c["Cmd"] = ["python3", "/relay.py"]
c["ExposedPorts"] = {"8765/tcp": {}}
c.pop("Entrypoint", None)  # python 镜像默认 entrypoint 是 docker-entrypoint.sh, 只跑 relay 就去掉
cfg["config"] = c
cfg["rootfs"] = {"type": "layers", "diff_ids": ["sha256:" + d for d in diff_ids]}
hist = list(cfg.get("history", []))
hist.append({"created": "2026-12-05T00:00:00Z", "created_by": "QinTube relay: yt-dlp + relay.py", "empty_layer": False})
cfg["history"] = hist
cfg_bytes = json.dumps(cfg).encode()
cfg_name = sha256(cfg_bytes) + ".json"

# 5) 打 docker save tar 再 gzip
out_raw = f"{WORK}/image.tar"
with tarfile.open(out_raw, "w") as tf:
    def add(name, data):
        ti = tarfile.TarInfo(name); ti.size = len(data); ti.mode = 0o644
        tf.addfile(ti, io.BytesIO(data))
    add(cfg_name, cfg_bytes)
    layer_paths = []
    for did, tb in zip(diff_ids, layer_tars):
        p = f"{did}/layer.tar"; layer_paths.append(p); add(p, tb)
    manifest = [{"Config": cfg_name, "RepoTags": ["qintube-relay:latest"], "Layers": layer_paths}]
    add("manifest.json", json.dumps(manifest).encode())
out_gz = os.path.expanduser(f"~/workspace/qintube-relay-image-{ARCH}.tar.gz")
with open(out_raw, "rb") as f_in, gzip.open(out_gz, "wb", compresslevel=6) as f_out:
    while True:
        chunk = f_in.read(1 << 20)
        if not chunk: break
        f_out.write(chunk)
print("DONE", out_gz, os.path.getsize(out_gz) // 1024 // 1024, "MB")
