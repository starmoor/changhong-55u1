#!/bin/bash
# 「简桌面」(com.natexu.simplelauncher, :8765) 的电脑端客户端（局域网直连，免令牌）。
# 需在简桌面「更多设置」保持「调试模式（探针与日志）」开启（默认开启）。
# 用法:
#   tv.sh info | probe                         # probe = 重跑提权链拉起 adbd
#   tv.sh cmd 'getprop ro.build.type'          # 命令也可从 stdin 读；RUNNER=root 走 csu(root sh)
#   tv.sh install <apk>                        # 静默安装（简桌面以 root 跑 pm install -r）
#   tv.sh run <程序> [参数...]                 # 任意 argv（STDIN=<文件> 喂 stdin，否则读自身 stdin）
#   tv.sh put <本地文件> <电视上的绝对路径>
#   tv.sh get <电视上的绝对路径> <本地文件>
# 环境变量: TV_IP(默认按 .env 或 MAC 找到的电视 IP，见 tv-ip.sh)
#           RUNNER=auto|sh|root                 TIMEOUT=秒(默认 60)
set -euo pipefail
# shellcheck source=_common.sh
source "$(cd "$(dirname "$0")" && pwd)/_common.sh"

usage() { sed -n '2,12p' "$0" | sed 's/^# \{0,1\}//'; }

CMD="${1:-}"
case "$CMD" in
  -h|--help) usage; exit 0 ;;
  "") usage >&2; exit 1 ;;
  info|probe|cmd|run|install|put|get) ;;
  *) usage >&2; exit 1 ;;
esac

IP="$(resolve_tv_ip)"
BASE="http://$IP:8765"
TIMEOUT="${TIMEOUT:-60}"
CURL_TIMEOUT=$(( TIMEOUT + 15 ))

case "$CMD" in
  info)
    curl -fsS -m 10 "$BASE/info" ;;
  probe)
    curl -fsS -m 150 "$BASE/probe" ;;
  cmd)
    shift
    if [ $# -gt 0 ]; then
      printf '%s ' "$@" | curl -fsS -m "$CURL_TIMEOUT" -X POST \
        -H "X-Runner: ${RUNNER:-auto}" -H "X-Timeout: $TIMEOUT" --data-binary @- "$BASE/cmd"
    else
      curl -fsS -m "$CURL_TIMEOUT" -X POST \
        -H "X-Runner: ${RUNNER:-auto}" -H "X-Timeout: $TIMEOUT" --data-binary @- "$BASE/cmd"
    fi ;;
  run)
    shift
    [ $# -gt 0 ] || die "run 需要至少一个程序路径参数"
    enc="$(python3 -I -c 'import sys, urllib.parse; print(urllib.parse.quote("\x01".join(sys.argv[1:]), safe=""))' "$@")"
    if [ -n "${STDIN:-}" ]; then
      curl -fsS -m "$CURL_TIMEOUT" -X POST -H "X-Timeout: $TIMEOUT" --data-binary @"$STDIN" "$BASE/run?argv=$enc"
    else
      curl -fsS -m "$CURL_TIMEOUT" -X POST -H "X-Timeout: $TIMEOUT" --data-binary @- "$BASE/run?argv=$enc"
    fi ;;
  install)
    shift
    [ -f "${1:-}" ] || die "请指定存在的 APK 文件"
    curl -fsS -m 660 -X POST --data-binary @"$1" "$BASE/install?name=$(urlencode "$(basename "$1")")" ;;
  put)
    shift
    [ -f "${1:-}" ] && [ -n "${2:-}" ] || die "用法: tv.sh put <本地文件> <电视绝对路径>"
    curl -fsS -m 300 -X POST --data-binary @"$1" "$BASE/put?path=$(urlencode "$2")" ;;
  get)
    shift
    [ -n "${1:-}" ] && [ -n "${2:-}" ] || die "用法: tv.sh get <电视绝对路径> <本地文件>"
    curl -fsS -m 300 -o "$2" "$BASE/raw?path=$(urlencode "$1")" && ls -la "$2" ;;
esac
