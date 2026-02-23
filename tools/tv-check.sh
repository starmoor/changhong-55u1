#!/bin/bash
# 核对电视上应用的停用状态：配置文件、系统运行时与存活进程三者并排；有任一项未停用则以非 0 退出。
# 用法: tv-check.sh [包名...]     不给参数时核对 package-restrictions.xml 里所有 enabled=3 的包
# 只依赖 adb（满能力 root 走 adbroot.sh fullroot），不需要简桌面 :8765 服务。
set -euo pipefail
# shellcheck source=_common.sh
source "$(cd "$(dirname "$0")" && pwd)/_common.sh"

case "${1:-}" in
  -h|--help) sed -n '2,4p' "$0" | sed 's/^# \{0,1\}//'; exit 0 ;;
esac

W="$(mktemp -d "${TMPDIR:-/tmp}/nx-check.XXXXXX")"
trap 'rm -rf "$W"' EXIT
F=/data/system/users/0/package-restrictions.xml

# 文件内容和进程表一次取回：文件在前（到 </package-restrictions> 为止），进程表以 RUN 开头
run_timeout 120 "$TOOLS_DIR/adbroot.sh" fullroot \
  "cat $F; echo; for p in /proc/[0-9]*; do n=\$(busybox tr '\\\\0' ' ' < \$p/cmdline 2>/dev/null | busybox cut -c1-48); case \"\$n\" in com.*) echo \"RUN \$n\";; esac; done" \
  </dev/null 2>/dev/null | tr -d '\r' > "$W/remote.txt" || true

grep -q '</package-restrictions>' "$W/remote.txt" || die "没取到电视上的 $F（adb 通吗？csu 打过了吗？先运行 tools/adbroot.sh ensure）"
grep -q '^RUN ' "$W/remote.txt" || die "没取到进程表"
sed -n '1,/<\/package-restrictions>/p' "$W/remote.txt" > "$W/r.xml"

run_timeout 90 "$TOOLS_DIR/adbroot.sh" dumpsys package 2>/dev/null </dev/null | tr -d '\r' > "$W/dp.txt" || true
grep -q '^  Package \[' "$W/dp.txt" || die "dumpsys package 没输出（adb 通吗？）"

if [ $# -gt 0 ]; then
  printf '%s\n' "$@" > "$W/pkgs.txt"
else
  python3 -I - "$W/r.xml" > "$W/pkgs.txt" <<'EOF'
import re, sys
with open(sys.argv[1], encoding="utf-8", errors="replace") as f:
    s = f.read()
for m in re.finditer(r'<pkg name="([^"]+)"[^>]*\benabled="3"', s):
    print(m.group(1))
EOF
fi
[ -s "$W/pkgs.txt" ] || die "没有要核对的包"

python3 -I - "$W/pkgs.txt" "$W/r.xml" "$W/dp.txt" "$W/remote.txt" <<'EOF'
import re, sys

with open(sys.argv[1], encoding="utf-8") as f:
    pkgs = [line.strip() for line in f if line.strip()]
with open(sys.argv[2], encoding="utf-8", errors="replace") as f:
    r = f.read()
with open(sys.argv[3], encoding="utf-8", errors="replace") as f:
    dp = f.read()
with open(sys.argv[4], encoding="utf-8", errors="replace") as f:
    remote = f.read()

print("共核对 %d 个包" % len(pkgs))
print("%-34s %-8s %-8s %s" % ("包", "文件里", "运行时", "进程"))
bad = 0
for p in pkgs:
    m = re.search(r'<pkg name="%s"[^>]*>' % re.escape(p), r)
    file_state = (re.search(r'enabled="(\d)"', m.group(0)) or [None, "无"])[1] if m else "无记录"
    i = dp.find("Package [%s] (" % p)
    seg = dp[i:i + 8000] if i >= 0 else ""
    j = seg.find("\n  Package [", 10)
    seg = seg[:j] if j > 0 else seg
    e = re.search(r"User 0:.*?enabled=(\d+)", seg)
    rt = e.group(1) if e else "?"
    run = "在跑" if re.search(r"^RUN %s(:\S+)? " % re.escape(p), remote, re.M) else "-"
    if file_state != "3" or rt != "3":
        bad += 1
    print("%-34s %-8s %-8s %s" % (p, file_state, rt, run))
print("%s：%d 个里有 %d 个不是停用状态" % ("有问题" if bad else "全部停用", len(pkgs), bad))
sys.exit(1 if bad else 0)
EOF
