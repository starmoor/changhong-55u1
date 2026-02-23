#!/bin/bash
# 电视内存与 CPU 排查：按进程列出 PSS 和私有内存，附系统整体内存与 10 秒 CPU 采样。
# 用法: tv-mem.sh          前提：简桌面 :8765 调试服务已开启
set -euo pipefail
# shellcheck source=_common.sh
source "$(cd "$(dirname "$0")" && pwd)/_common.sh"

case "${1:-}" in
  -h|--help) sed -n '2,3p' "$0" | sed 's/^# \{0,1\}//'; exit 0 ;;
esac

W="$(mktemp -d "${TMPDIR:-/tmp}/nx-mem.XXXXXX")"
trap 'rm -rf "$W"' EXIT

cat > "$W/s.sh" <<'EOF'
S=$(busybox cut -d. -f1 /proc/uptime)
for p in $(busybox ls /proc | busybox grep -E '^[0-9]+$' | busybox sort -n); do
  n=$(busybox tr '\0' ' ' < /proc/$p/cmdline 2>/dev/null | busybox cut -c1-56)
  [ -z "$n" ] && n="[$(cat /proc/$p/comm 2>/dev/null)]"
  busybox awk '/^Pss:/{p+=$2} /^Private_Clean:/{c+=$2} /^Private_Dirty:/{d+=$2} END{printf "%8d %8d", p, c+d}' /proc/$p/smaps > /dev/nx-mem.tmp 2>/dev/null &
  ap=$!
  ( busybox sleep 4; kill -9 $ap 2>/dev/null ) >/dev/null 2>&1 &
  wp=$!
  wait $ap 2>/dev/null
  kill $wp 2>/dev/null
  wait $wp 2>/dev/null
  if [ -s /dev/nx-mem.tmp ]; then busybox cat /dev/nx-mem.tmp; else busybox printf '       0        0 HANG'; fi
  echo " $n"
  N=$(busybox cut -d. -f1 /proc/uptime); [ $((N - S)) -gt 70 ] && { echo "STOP 时间预算用完，后面的进程没扫" >&2; break; }
done
echo "=== MEMINFO"
busybox grep -E "^(MemTotal|MemFree|Buffers|Cached|Shmem|Slab|KernelStack|PageTables|VmallocUsed)" /proc/meminfo
echo "=== CPU 10 秒采样（单位：1/100 秒的 CPU 时间；1000 = 吃满一个核）"
snap() { for p in /proc/[0-9]*; do busybox awk '{print substr(FILENAME,7)+0, $3, $14+$15}' $p/stat 2>/dev/null; done; }
snap > /dev/nx-c0.txt; busybox sleep 10; snap > /dev/nx-c1.txt
busybox awk 'NR==FNR{t0[$1]=$3; next} {d=$3-t0[$1]; if (d>0) print d, $1}' /dev/nx-c0.txt /dev/nx-c1.txt | busybox sort -rn | busybox head -15 | while read d pid; do
  n=$(busybox tr '\0' ' ' < /proc/$pid/cmdline 2>/dev/null | busybox cut -c1-50); [ -z "$n" ] && n="[$(cat /proc/$pid/comm 2>/dev/null)]"; echo "$d $n"; done
busybox awk 'NR==FNR{t0[$1]=$3; next} {d=$3-t0[$1]; if (d>0) s+=d} END{print "TOTAL", s}' /dev/nx-c0.txt /dev/nx-c1.txt
echo "=== D 状态（不可中断）的进程数 —— 它们会被算进 loadavg，让负载看起来很高"
busybox grep -c " D " /dev/nx-c1.txt
cat /proc/loadavg
echo "=== DATE"; date
busybox rm -f /dev/nx-mem.tmp /dev/nx-c0.txt /dev/nx-c1.txt
EOF

run_timeout 170 "$TOOLS_DIR/tvfull.sh" < "$W/s.sh" 2>&1 \
  | grep -av '^\[exit' | grep -av 'Text file busy' > "$W/out.txt" || true

if ! grep -q '^=== MEMINFO' "$W/out.txt"; then
  echo "tv-mem: 没取到数据（简桌面开着吗？）" >&2
  cat "$W/out.txt" >&2
  exit 1
fi

python3 -I - "$W/out.txt" <<'EOF'
import collections, sys

mem, info = [], []
sec = mem
with open(sys.argv[1], encoding="utf-8", errors="replace") as f:
    for line in f:
        if line.startswith("=== "):
            sec = info
            sec.append(line.rstrip())
            continue
        (mem if sec is mem else info).append(line.rstrip() if sec is not mem else line)

rows = []
for line in mem:
    parts = line.split(None, 2)
    try:
        rows.append((int(parts[0]), int(parts[1]), parts[2].strip()))
    except Exception:
        pass
rows.sort(reverse=True)

def cat(name):
    if name.startswith("["):
        return "内核线程"
    if name.startswith("com.") or name.startswith("android") or name.startswith("zygote"):
        return "应用"
    return "原生"

agg = collections.defaultdict(lambda: [0, 0, 0])
for p, v, n in rows:
    a = agg[cat(n)]
    a[0] += p
    a[1] += v
    a[2] += 1

print("进程 %d 个，PSS 合计 %.0f MB，私有合计 %.0f MB" % (
    len(rows), sum(r[0] for r in rows) / 1024, sum(r[1] for r in rows) / 1024))
for k, a in sorted(agg.items(), key=lambda x: -x[1][0]):
    if a[2]:
        print("  %-6s %3d 个  PSS %6.1f MB  私有 %6.1f MB" % (k, a[2], a[0] / 1024, a[1] / 1024))
hangs = [r[2] for r in rows if "HANG" in r[2]]
if hangs:
    print("  （有 %d 个进程的 smaps 读不到，已跳过）" % len(hangs))
print()
print("%-52s %7s %7s" % ("进程（PSS ≥ 2MB）", "PSS", "私有"))
for p, v, n in rows:
    if p < 2048:
        break
    print("%-52s %7.1f %7.1f" % (n[:52], p / 1024, v / 1024))
print()
for line in info[1:]:
    print(line)
EOF
