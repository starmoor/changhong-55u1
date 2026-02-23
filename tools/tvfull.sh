#!/bin/bash
# 以满能力 root（init 上下文，经 modprobe 触发）在电视上跑一段脚本，脚本从 stdin 读。依赖简桌面 :8765 服务。
# 用法: tvfull.sh < 脚本      环境变量: TV_IP
set -euo pipefail
# shellcheck source=_common.sh
source "$(cd "$(dirname "$0")" && pwd)/_common.sh"

case "${1:-}" in
  -h|--help) sed -n '2,3p' "$0" | sed 's/^# \{0,1\}//'; exit 0 ;;
esac

CMD="$(cat)"
{
  echo "busybox rm -f /dev/nx-umh.out"
  echo "cat > /dev/nx-umh.cmd <<'__NX_UMH_EOF__'"
  echo "export PATH=/sbin:/system/sbin:/system/bin:/system/xbin"
  printf '%s\n' "$CMD"
  echo "__NX_UMH_EOF__"
  cat <<'SCRIPT'
busybox printf '#!/system/bin/sh\necho /sbin/modprobe > /proc/sys/kernel/modprobe\n/system/bin/sh /dev/nx-umh.cmd > /dev/nx-umh.out 2>&1\n' > /dev/nx-umh.sh
busybox printf '\377\377\000\000' > /dev/nx-trig.bin
chmod 755 /dev/nx-umh.sh /dev/nx-trig.bin; chmod 644 /dev/nx-umh.cmd
echo /dev/nx-umh.sh > /proc/sys/kernel/modprobe
/dev/nx-trig.bin 2>/dev/null
echo /sbin/modprobe > /proc/sys/kernel/modprobe
cat /dev/nx-umh.out
SCRIPT
} | RUNNER=root TIMEOUT=120 run_timeout 150 "$TOOLS_DIR/tv.sh" cmd
