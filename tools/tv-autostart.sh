#!/bin/bash
# 简桌面开机自启开关：以 uid 2000 读写 secure 表 enabled_notification_listeners，列表其余项原样保留。
# 用法: tv-autostart.sh status | on | off     只依赖 adb
set -euo pipefail
# shellcheck source=_common.sh
source "$(cd "$(dirname "$0")" && pwd)/_common.sh"

usage() { sed -n '2,3p' "$0" | sed 's/^# \{0,1\}//'; }

ACTION="${1:-}"
case "$ACTION" in
  -h|--help) usage; exit 0 ;;
  status|on|off) ;;
  *) usage >&2; exit 1 ;;
esac

KEY=enabled_notification_listeners
COMP="$LAUNCHER_PKG/.BootListener"

read_setting() {
  local raw
  raw="$(run_timeout 40 "$TOOLS_DIR/adbroot.sh" settings get secure "$KEY" </dev/null)" || {
    echo "tv-autostart: 没读到设置（adb 通吗？）" >&2
    return 1
  }
  printf '%s\n' "$raw" | grep -a -v '^$' || true
}

normalize_val() {
  local v="$1"
  [ "$v" = "null" ] && v=""
  printf '%s' "$v"
}

cur="$(read_setting)"
[ "$(printf '%s\n' "$cur" | grep -c . || true)" -le 1 ] || {
  echo "tv-autostart: 读到的不是单个值：" >&2
  printf '%s\n' "$cur" >&2
  exit 1
}
cur="$(normalize_val "$cur")"
others="$(printf '%s' "$cur" | tr ':' '\n' | grep -a -v -x "$COMP" | grep -a . | paste -s -d: - || true)"

case "$ACTION" in
  status)
    echo "设置: ${cur:-（空）}"
    if printf '%s' "$cur" | tr ':' '\n' | grep -a -qx "$COMP"; then
      echo "简桌面开机自启: 开"
    else
      echo "简桌面开机自启: 关"
    fi
    run_timeout 60 "$TOOLS_DIR/adbroot.sh" dumpsys notification </dev/null 2>&1 \
      | grep -a -A3 -E '^  (Listeners|Live listeners) \(' || true
    exit 0 ;;
  on)
    if [ -n "$others" ]; then new="$others:$COMP"; else new="$COMP"; fi ;;
  off)
    new="$others" ;;
esac

printf '%s' "$new" | grep -aq -E '^[A-Za-z0-9_./:]*$' || die "新值包含非法字符，放弃: $new"
if [ "$new" = "$cur" ]; then
  echo "不用改（现在就是 ${cur:-空}）"
  exit 0
fi

echo "原: ${cur:-（空）}"
echo "新: ${new:-（空）}"
if [ -n "$new" ]; then
  run_timeout 40 "$TOOLS_DIR/adbroot.sh" settings put secure "$KEY" "$new" </dev/null >/dev/null
else
  run_timeout 40 "$TOOLS_DIR/adbroot.sh" settings delete secure "$KEY" </dev/null >/dev/null
fi

after="$(read_setting)" || die "写入后读不回来，请手动核对: settings get secure $KEY"
after="$(normalize_val "$after")"
[ "$after" = "$new" ] || die "写进去的和读回来的不一样！读回: ${after:-（空）}"
echo "已写入并核对"
