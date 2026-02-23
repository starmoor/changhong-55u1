#!/bin/bash
# 把 APK 静默装到电视上：以 root 跑 pm install -r，不弹安装界面。
# 用法: tv-install.sh <apk>
# 要求：APK 的 versionCode 不小于电视上已装版本（降级会被拒）。
set -euo pipefail
# shellcheck source=_common.sh
source "$(cd "$(dirname "$0")" && pwd)/_common.sh"

usage() { sed -n '2,4p' "$0" | sed 's/^# \{0,1\}//'; }

case "${1:-}" in
  -h|--help) usage; exit 0 ;;
  "") usage >&2; exit 1 ;;
esac

APK="$1"
[ -f "$APK" ] || die "APK 文件不存在: $APK"
PKG="$("$TOOLS_DIR/nx-apk.py" meta "$APK" pkg)"
VC="$("$TOOLS_DIR/nx-apk.py" meta "$APK" vc)"
[ -n "$PKG" ] && [ -n "$VC" ] || die "无法读取 APK 元信息"

SERIAL="$(resolve_serial)"
D=/data/local/tmp/nx-install.apk

state() {
  run_timeout 120 "$TOOLS_DIR/adbroot.sh" rootenv "pm dump $PKG 2>&1 | busybox grep -E 'versionCode=|lastUpdateTime='" </dev/null 2>&1 \
    | LC_ALL=C tr -d '\r' \
    | LC_ALL=C sed -n 's/.*\(versionCode=[0-9][0-9]*\).*/\1/p; s/.*\(lastUpdateTime=[0-9][0-9: -]*\).*/\1/p' \
    | LC_ALL=C grep -aE '^(versionCode|lastUpdateTime)=' | head -2 || true
}

cur="$(state)"
curvc="$(printf '%s\n' "$cur" | sed -n 's/versionCode=//p')"
if [ -n "$curvc" ] && [ "$curvc" -gt "$VC" ]; then
  die "电视上已是 versionCode $curvc，比 APK 的 $VC 新；降级安装会被拒，已中止"
fi

cur_inline="$(printf '%s\n' "$cur" | tr '\n' ' ' | sed 's/ *$//')"
echo "[$(date +%T)] 装 $PKG versionCode $VC（电视上现在：${cur_inline:-未安装}）"
command adb -s "$SERIAL" push "$APK" "$D" >/dev/null
out="$(run_timeout 300 "$TOOLS_DIR/adbroot.sh" rootenv "pm install -r $D; busybox rm -f $D" </dev/null 2>&1 | LC_ALL=C tr -d '\r')"
if ! printf '%s\n' "$out" | LC_ALL=C grep -aq '^Success'; then
  printf '%s\n' "$out" | LC_ALL=C grep -av '^export ' >&2
  die "pm 未返回 Success"
fi

after="$(state)"
if [ "$(printf '%s\n' "$after" | sed -n 's/versionCode=//p')" != "$VC" ] || [ "$after" = "$cur" ]; then
  printf '%s\n' "$after" >&2
  die "pm 返回 Success，但安装记录未更新为 versionCode $VC"
fi
echo "[$(date +%T)] 已安装 $PKG versionCode $VC，$(printf '%s\n' "$after" | sed -n 's/lastUpdateTime=//p')"
