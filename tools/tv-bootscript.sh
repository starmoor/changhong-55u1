#!/bin/bash
# 简桌面的开机脚本管理：提权链跑通（adb 已起）后以满能力 root 跑一次 files/boot.sh，输出在 boot.sh.log。
# 用法:
#   tv-bootscript.sh set <本地脚本>   放到电视上（LF 换行；下次开机生效）
#   tv-bootscript.sh run              现在跑一遍并打印输出
#   tv-bootscript.sh log | show | rm  查看日志 / 查看脚本 / 删除脚本与日志
# 提示：脚本里不要停 adbd，也不要动 com.natexu.simplelauncher。
set -euo pipefail
# shellcheck source=_common.sh
source "$(cd "$(dirname "$0")" && pwd)/_common.sh"

usage() { sed -n '2,7p' "$0" | sed 's/^# \{0,1\}//'; }

CMD="${1:-}"
case "$CMD" in
  -h|--help) usage; exit 0 ;;
  set|run|log|show|rm) ;;
  *) usage >&2; exit 1 ;;
esac

F="$LAUNCHER_FILES/boot.sh"
LOG="$LAUNCHER_FILES/boot.sh.log"

if [ "$CMD" = "set" ]; then
  [ -f "${2:-}" ] || { usage >&2; exit 1; }
  if grep -q $'\r' "$2"; then
    die "脚本包含 CRLF 换行，请转为 LF 后再部署"
  fi
  "$TOOLS_DIR/tv.sh" put "$2" "$F"
  exit 0
fi

BASE="http://$(resolve_tv_ip):8765"
case "$CMD" in
  run)  curl -fsS -m 340 -X POST "$BASE/bootscript" ;;
  log)  curl -fsS -m 30 "$BASE/raw?path=$LOG" ;;
  show) curl -fsS -m 30 "$BASE/raw?path=$F" ;;
  rm)   curl -fsS -m 30 -X POST --data-binary "rm -f $F $LOG" "$BASE/cmd" ;;
esac
