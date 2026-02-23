#!/bin/bash
# 停用/恢复电视上的系统应用：改 /data/system/users/0/package-restrictions.xml 里的 enabled 记录，再重启 system_server 生效（约 1 分钟，adb 不断）。
# 依赖简桌面 :8765 调试服务（用于文件传输与满能力 root 通道）。
# 用法:
#   tv-disable.sh <包名>...        停用 (enabled=3)
#   tv-disable.sh -r <包名>...     恢复 (enabled=1)
#   tv-disable.sh -n <包名>...     仅预演改动，不动电视
set -euo pipefail
# shellcheck source=_common.sh
source "$(cd "$(dirname "$0")" && pwd)/_common.sh"

usage() { sed -n '2,7p' "$0" | sed 's/^# \{0,1\}//'; }

F=/data/system/users/0/package-restrictions.xml
# 中转文件放简桌面私有目录（/sdcard 冷启动后可能未挂载，而本目录满能力 root 可读）
U="$LAUNCHER_FILES/nx/restrict.new.xml"
DRY=0
VAL=3
while [ $# -gt 0 ]; do
  case "$1" in
    -h|--help) usage; exit 0 ;;
    -r) VAL=1; shift ;;
    -n) DRY=1; shift ;;
    --) shift; break ;;
    -*) die "未知选项: $1" ;;
    *) break ;;
  esac
done
[ $# -gt 0 ] || { usage >&2; exit 1; }

W="$(mktemp -d "${TMPDIR:-/tmp}/nx-disable.XXXXXX")"
trap 'rm -rf "$W"' EXIT

md5_of() {
  if command -v md5 >/dev/null 2>&1; then md5 -q "$1"
  else md5sum "$1" | awk '{print $1}'
  fi
}
full() { run_timeout 160 "$TOOLS_DIR/tvfull.sh"; }
tv()   { run_timeout 60 "$TOOLS_DIR/tv.sh" "$@"; }

# 1. 取当前文件，并记下它在电视上的 md5
full <<OUTER > "$W/step1.out"
cp $F /dev/nx-r.xml && chmod 644 /dev/nx-r.xml && busybox md5sum $F
OUTER
MD5_OLD="$(sed -n 's/^\([0-9a-f]\{32\}\).*/\1/p' "$W/step1.out" | head -1)"
tv get /dev/nx-r.xml "$W/cur.xml" >/dev/null </dev/null
if [ ! -s "$W/cur.xml" ] || [ "$(md5_of "$W/cur.xml")" != "$MD5_OLD" ]; then
  echo "tv-disable: 取不到 $F，或拷贝与电视端校验不一致：" >&2
  cat "$W/step1.out" >&2
  exit 1
fi

# 2. 本地修改 + XML 校验
python3 -I "$TOOLS_DIR/tv-restrict.py" "$W/cur.xml" "$W/new.xml" "$VAL" "$@" 2>"$W/diff.txt" || {
  cat "$W/diff.txt" >&2
  exit 1
}
cat "$W/diff.txt"
MD5_NEW="$(md5_of "$W/new.xml")"
if [ "$DRY" -eq 1 ]; then
  echo "（预演结束，没有动电视）"
  exit 0
fi

# 3. 传到电视端中转目录
bytes="$(wc -c < "$W/new.xml" | tr -d ' ')"
tv put "$W/new.xml" "$U" </dev/null | grep -q "^写入 ${bytes} 字节" || die "新文件上传失败"

# 4. 电视端逐项核对后原地覆写，校验失败时从备份还原，最后软重启 system_server
full <<OUTER
m() { busybox md5sum < "\$1" | busybox cut -c1-32; }
[ "\$(m $U)" = "$MD5_NEW" ] || { echo "电视上的新文件校验不对，放弃" >&2; exit 1; }
busybox tail -c 40 $U | busybox grep -q '</package-restrictions>' || { echo "新文件结尾不对，放弃" >&2; exit 1; }
[ "\$(m $F)" = "$MD5_OLD" ] || { echo "原文件在这期间被系统改过，放弃（重跑一次即可）" >&2; exit 1; }
cat $U > $F || exit 1
if [ "\$(m $F)" != "$MD5_NEW" ]; then
  cat /dev/nx-r.xml > $F
  echo "写入后校验不对，已还原，system_server 没有重启" >&2
  exit 1
fi
busybox rm -f $U /dev/nx-r.xml
busybox stat -c "%n %s 字节 %u:%g %a" $F
pid=\$(busybox pidof system_server)
echo "已写入，重启 system_server（原 pid=\$pid）"
kill -9 \$pid
OUTER
