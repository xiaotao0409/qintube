#!/usr/bin/env python3
"""QinTube 解析中转 (自建, Snaptube 架构的平替版).

手机解析被 YouTube 按 IP/指纹拦截时, 改由这台服务器解析:
  手机 --URL--> 本服务 (yt-dlp 解析) --流地址--> 手机 (直接从 googlevideo 下, 分段并行)

只依赖 Python 标准库 + yt-dlp, 不装别的框架。启动:
  RELAY_TOKEN=自定义口令 python3 relay.py        # 监听 0.0.0.0:8765
接口:
  GET  /health                       -> {"ok": true, "yt-dlp": "版本"}
  POST /resolve  {"url": ..., "max_height": 1080}
                                     -> {"title","duration","thumbnail",
                                         "formats":[{url,height,width,fps,bitrate,codec,ext,filesize}],
                                         "audio_formats":[{url,bitrate,codec,ext,filesize}]}
请求头须带 X-Relay-Token (与服务端 RELAY_TOKEN 一致), 否则 403。
"""
import json
import os
import re
import threading
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

try:
    import yt_dlp
except ImportError:
    raise SystemExit("缺少 yt-dlp, 先装: pip install -U yt-dlp")

TOKEN = os.environ.get("RELAY_TOKEN", "")
PORT = int(os.environ.get("RELAY_PORT", "8765"))
HOST = os.environ.get("RELAY_HOST", "0.0.0.0")
CODEC_RE = re.compile(r'codecs="([^"]+)"')


def _format_chain(max_height):
    # 分层兜底的格式选择器, 按顺序退: 首选 max_height 内分离视频+音频,
    # 其次任意高度分离流, 再退 max_height 内合并文件, 最后任意合并文件。
    # 原来的单条 "bestvideo[height<=H]+bestaudio/best" 在 YouTube 只回半残
    # 清单时 (如只有 SABR 流/故事板) 会直接报 Requested format is not
    # available, extract_info 没机会返回 _pick 能用的流; 分层后只要清单
    # 里还有能用的流就不会死在这一步。
    return ("bestvideo[height<=%d]+bestaudio/"
            "bestvideo+bestaudio/"
            "best[height<=%d]/best" % (max_height, max_height))


RELAY_BUILD = "2026-12-18g"
# PO token 生成器 (bgutil) 地址: 同 compose 网络里用容器名;
# 没部署时插件会自动跳过, 不影响其他路线
POT_PROVIDER_URL = os.environ.get("POT_PROVIDER_URL", "http://bgutil-provider:4416")


def _extract_once(url, fmt, cookie_path, clients=None):
    opts = {
        "quiet": True,
        "no_warnings": True,
        "noplaylist": True,
        "skip_download": True,
        "format": fmt,
        # 出口被标记时 yt-dlp 默认重试会磨几十秒, 手机那边等不起, 收紧
        "socket_timeout": 12,
        "retries": 1,
        "extractor_retries": 1,
    }
    if cookie_path:
        opts["cookiefile"] = cookie_path
    ea = {"youtubepot-bgutilhttp": {"base_url": [POT_PROVIDER_URL]}}
    if clients:
        ea["youtube"] = {"player_client": clients}
    opts["extractor_args"] = ea
    with yt_dlp.YoutubeDL(opts) as ydl:
        return ydl.extract_info(url, download=False)


def _short_err(e):
    s = str(e).replace("\n", " ")
    for key, zh in (("Sign in to confirm", "机器人墙"),
                    ("Requested format is not available", "无可用格式"),
                    ("LOGIN_REQUIRED", "需登录"),
                    ("HTTP Error 403", "403"),
                    ("HTTP Error 429", "429限流"),
                    ("timed out", "超时"),
                    ("Video unavailable", "视频不可用")):
        if key in s:
            return zh
    return s[:40]


def _resolve(url, max_height, cookie_path):
    """解析一次 URL, 返回 (info, videos, audios, error)。

    出口被 YouTube 标记时, 不同播放器客户端回的清单完全不同:
    带 Cookie 的 web 客户端常只回 SABR/故事板 (报 Requested format
    is not available), android_vr 匿名能回完整清单但可能撞机器人墙,
    tv 带 Cookie 有时能回完整分离流。所以按组合轮换试, 拿到高清
    立刻停; 只拿到低清先存着继续试; 全败把每种组合的死因拼进
    报错, 手机截图就能看出卡在哪。
    """
    # format=all: 不让 yt-dlp 的选择器先死, 拿全清单自己挑 (日志能看到清单构成)
    fmt = "all"
    attempts = []
    if cookie_path:
        attempts.append(("Cookie移动", cookie_path, ["mweb"]))
        attempts.append(("Cookie网页", cookie_path, ["web"]))
    attempts.append(("匿名网页", None, ["web"]))
    attempts.append(("匿名移动", None, ["mweb"]))

    # 四种组合并行跑, 不串行磨时间: 谁先拿到高清用谁,
    # 全回完或 18 秒到顶就收尾 (手机那边还在等)
    import concurrent.futures as cf

    def run(att):
        label, ck, clients = att
        try:
            info = _extract_once(url, fmt, ck, clients)
        except Exception as e:
            print(f"[relay] {label} 失败: {str(e)[:300]}", flush=True)
            return label, None, [], [], _short_err(e)
        videos, audios = _pick(info, max_height)
        fmts = info.get("formats") or []
        print(f"[relay] {label} 成功: formats={len(fmts)} "
              f"protocols={sorted({f.get('protocol') for f in fmts})} "
              f"picked v={len(videos)} a={len(audios)} "
              f"top={max((v['height'] for v in videos), default=0)}p", flush=True)
        if not videos and not audios:
            return label, None, [], [], "无可用流"
        return label, info, videos, audios, ""

    best = None
    errs = []
    with cf.ThreadPoolExecutor(max_workers=len(attempts)) as pool:
        futs = [pool.submit(run, a) for a in attempts]
        try:
            for fut in cf.as_completed(futs, timeout=18):
                label, info, videos, audios, err = fut.result()
                if err:
                    errs.append("%s:%s" % (label, err))
                    continue
                top = max((v["height"] for v in videos), default=0)
                if top > 360:
                    return info, videos, audios, ""
                if best is None:
                    best = (info, videos, audios)
                errs.append("%s:只有%dp" % (label, top))
        except cf.TimeoutError:
            errs.append("其余路线超时")
    if best is not None:
        return best[0], best[1], best[2], ""
    return None, [], [], "中转全败(" + ";".join(errs) + ")"


def _pick(info, max_height):
    formats = info.get("formats") or []
    videos, audios = [], []
    for f in formats:
        url = f.get("url")
        if not url:
            continue
        # 只要直链文件流: HLS 清单 (m3u8) 和 DASH 清单 (mpd) 的 url 下回来是文本清单不是视频,
        # 手机分段下载器拿它当视频文件, 合并时必然报 Invalid data — 在源头就滤掉
        if (f.get("protocol") or "") not in ("https", "http"):
            continue
        vcodec, acodec = f.get("vcodec", "none"), f.get("acodec", "none")
        item = {
            "url": url,
            "height": f.get("height") or 0,
            "width": f.get("width") or 0,
            "fps": f.get("fps") or 0,
            "bitrate": int((f.get("tbr") or 0) * 1000),
            "codec": (vcodec if vcodec != "none" else acodec or ""),
            "ext": f.get("ext") or "",
            "filesize": f.get("filesize") or f.get("filesize_approx") or 0,
            "video_only": acodec == "none",
        }
        if vcodec != "none":
            if max_height and item["height"] and item["height"] > max_height:
                continue
            videos.append(item)
        elif acodec != "none":
            audios.append(item)
    videos.sort(key=lambda x: (x["height"], x["bitrate"]), reverse=True)
    audios.sort(key=lambda x: x["bitrate"], reverse=True)
    return videos, audios


class Handler(BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"

    def log_message(self, *a):
        pass

    def _send(self, code, obj):
        body = json.dumps(obj, ensure_ascii=False).encode("utf-8")
        self.send_response(code)
        self.send_header("Content-Type", "application/json; charset=utf-8")
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)

    def _auth(self):
        if not TOKEN:
            return True
        return self.headers.get("X-Relay-Token") == TOKEN

    def do_GET(self):
        if self.path.rstrip("/") == "/health":
            pot = "未测"
            try:
                import urllib.request
                with urllib.request.urlopen(POT_PROVIDER_URL + "/ping", timeout=5) as r:
                    pot = "通 " + r.read().decode("utf-8", "ignore")[:80]
            except Exception as e:
                pot = "不通: " + str(e)[:80]
            self._send(200, {"ok": True, "yt-dlp": yt_dlp.version.__version__,
                             "relay": RELAY_BUILD, "pot": pot})
        else:
            self._send(404, {"error": "not found"})

    def do_POST(self):
        if self.path.rstrip("/") != "/resolve":
            self._send(404, {"error": "not found"})
            return
        if not self._auth():
            self._send(403, {"error": "bad token"})
            return
        try:
            body = json.loads(self.rfile.read(int(self.headers.get("Content-Length", 0))))
        except Exception:
            self._send(400, {"error": "bad json"})
            return
        url = (body.get("url") or "").strip()
        max_height = int(body.get("max_height") or 1080)
        if not url:
            self._send(400, {"error": "url required"})
            return
        # 可选: 附带登录 Cookie (cookies.txt 文本), 服务器出口也被拦时换这条杠杆
        cookie_path = None
        cookies = body.get("cookies") or ""
        if cookies:
            import tempfile
            fd, cookie_path = tempfile.mkstemp(prefix="qintube-cookies-", suffix=".txt")
            with os.fdopen(fd, "w", encoding="utf-8") as fh:
                fh.write(cookies)
        try:
            info, videos, audios, error = _resolve(url, max_height, cookie_path)
        finally:
            if cookie_path:
                try:
                    os.unlink(cookie_path)
                except OSError:
                    pass
        if error:
            self._send(502, {"error": error[:300]})
            return
        thumbs = (info or {}).get("thumbnails") or []
        self._send(200, {
            "title": (info or {}).get("title") or "video",
            "duration": (info or {}).get("duration") or 0,
            "thumbnail": (thumbs[-1].get("url") if thumbs else "") or "",
            "formats": videos,
            "audio_formats": audios,
        })


if __name__ == "__main__":
    print(f"QinTube relay on {HOST}:{PORT}  yt-dlp={yt_dlp.version.__version__}  token={'已设置' if TOKEN else '未设置 (任何人可调, 仅测试用)'}", flush=True)
    ThreadingHTTPServer((HOST, PORT), Handler).serve_forever()
