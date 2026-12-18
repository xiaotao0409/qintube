#!/bin/bash
# QinTube 解析中转一键部署: 在自己的服务器上跑, 装好后给 App 一个地址就能解析。
# 用法 (服务器上执行):
#   curl -fsSL https://你的域名/relay/deploy.sh -o deploy.sh && bash deploy.sh
#   或把 relay.py + deploy.sh 传到服务器后 bash deploy.sh
set -e
DIR="$(cd "$(dirname "$0")" && pwd)"
TOKEN="${RELAY_TOKEN:-$(head -c 16 /dev/urandom | od -An -tx1 | tr -d ' \n')}"
PORT="${RELAY_PORT:-8765}"

if command -v apt-get >/dev/null; then
  sudo apt-get update -qq && sudo apt-get install -y -qq python3 python3-pip ffmpeg
elif command -v yum >/dev/null; then
  sudo yum install -y -q python3 python3-pip ffmpeg
elif command -v dnf >/dev/null; then
  sudo dnf install -y -q python3 python3-pip ffmpeg
fi
python3 -m pip install -U yt-dlp

sudo tee /etc/systemd/system/qintube-relay.service >/dev/null <<EOF
[Unit]
Description=QinTube resolve relay (yt-dlp)
After=network-online.target
Wants=network-online.target

[Service]
Type=simple
WorkingDirectory=$DIR
Environment=RELAY_TOKEN=$TOKEN
Environment=RELAY_PORT=$PORT
ExecStart=/usr/bin/python3 $DIR/relay.py
Restart=always
RestartSec=5

[Install]
WantedBy=multi-user.target
EOF
sudo systemctl daemon-reload
sudo systemctl enable --now qintube-relay
sleep 2
echo
echo "解析中转已启动: http://$(hostname -I | awk '{print $1}'):$PORT"
echo "口令 (填进 App 设置): $TOKEN"
echo "自检: curl http://127.0.0.1:$PORT/health"
