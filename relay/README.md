# QinTube 解析中转 (自建)

Snaptube 能稳定解析, 靠的是它自己的服务器在替手机解析; 这个中转就是同款做法的自建版, 跑在 Qin 自己的服务器上。

## 部署 (服务器上, 一条命令)

```bash
bash deploy.sh
```

脚本会装 Python3 + ffmpeg + yt-dlp, 把服务注册成 systemd 开机自启, 最后打印出地址和口令。

## 接口

- `GET /health` — 自检, 返回 `{"ok": true, "yt-dlp": "版本"}`
- `POST /resolve` — 请求头带 `X-Relay-Token: 口令`, Body `{"url": "视频链接", "max_height": 1080}` (可选再加 `"cookies": "cookies.txt 全文"`), 返回标题/时长/缩略图 + 视频流和音频流列表 (带直链地址, 手机直接分段下载)。

## App 侧 (待接)

QinTube 里还没接这个中转: 下一步是在设置页加「解析中转地址 + 口令」两项, 解析链最前面先走中转 (中转失败再回落到本机多客户端/网页/浏览器路线)。等 Qin 的 v0.4.4 测试结果: 若本机多客户端路线也全军覆没, 就接这条中转。

## 注意

- yt-dlp 会定期跟进 YouTube 的风控变化, 中转装好后偶尔跑 `pip install -U yt-dlp` 并重启服务即可 (`sudo systemctl restart qintube-relay`)。
- 口令不要外泄, 否则别人能拿你的服务器当代理解析。
