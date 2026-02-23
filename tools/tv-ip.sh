#!/bin/bash
# 获取电视 IP。优先级：环境变量 TV_IP > .env 中的 TV_IP > 按 TV_MAC 查 ARP / 扫默认路由 /24 网段。
# 用法: tv-ip.sh [-h|--help]   成功输出 IP；找不到时写错误到 stderr 并以 1 退出
set -euo pipefail
export no_proxy='*' NO_PROXY='*'

case "${1:-}" in
  -h|--help)
    sed -n '2,3p' "$0" | sed 's/^# \{0,1\}//'
    exit 0 ;;
esac

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
if [ -f "$ROOT/.env" ]; then
  # 仅在未通过环境变量覆盖时从 .env 读取
  _env_ip="${TV_IP:-}"
  _env_mac="${TV_MAC:-}"
  # shellcheck disable=SC1091
  . "$ROOT/.env"
  [ -n "$_env_ip" ] && TV_IP="$_env_ip"
  [ -n "$_env_mac" ] && TV_MAC="$_env_mac"
fi

if [ -n "${TV_IP:-}" ]; then
  echo "$TV_IP"
  exit 0
fi

MAC="${TV_MAC:-}"
if [ -z "$MAC" ]; then
  echo "tv-ip: 请设置环境变量 TV_IP=<电视IP> 或 TV_MAC=<电视MAC>（也可写入项目根目录的 .env，参考 .env.example）" >&2
  exit 1
fi

# 归一化 MAC（小写且去掉每段前导零），兼容 macOS `arp -an` 省略前导零的格式
norm_mac() {
  printf '%s' "$1" | tr '[:upper:]' '[:lower:]' | awk -F: '{
    for (i = 1; i <= NF; i++) {
      sub(/^0+/, "", $i); if ($i == "") $i = "0";
      printf "%s%s", (i > 1 ? ":" : ""), $i
    }
  }'
}
m="$(norm_mac "$MAC")"

lookup() {
  if command -v arp >/dev/null 2>&1; then
    arp -an 2>/dev/null | awk -v m="$m" '
      function norm(s,   a, n, i, r) {
        n = split(tolower(s), a, ":"); r = ""
        for (i = 1; i <= n; i++) { sub(/^0+/, "", a[i]); if (a[i] == "") a[i] = "0"; r = (i > 1 ? r ":" : "") a[i] }
        return r
      }
      norm($4) == m { gsub(/[()]/, "", $2); print $2; exit }
    '
  elif command -v ip >/dev/null 2>&1; then
    ip neigh show 2>/dev/null | awk -v m="$m" '
      function norm(s,   a, n, i, r) {
        n = split(tolower(s), a, ":"); r = ""
        for (i = 1; i <= n; i++) { sub(/^0+/, "", a[i]); if (a[i] == "") a[i] = "0"; r = (i > 1 ? r ":" : "") a[i] }
        return r
      }
      $4 == "lladdr" && norm($5) == m { print $1; exit }
    '
  fi
}

ip="$(lookup || true)"
if [ -z "$ip" ]; then
  gw="$(route -n get default 2>/dev/null | awk '/gateway:/{print $2}' || true)"
  [ -n "$gw" ] || gw="$(ip route 2>/dev/null | awk '/^default/{print $3; exit}' || true)"
  if [ -n "$gw" ]; then
    net="$(printf '%s' "$gw" | cut -d. -f1-3)"
    # macOS ping 的 -W 单位是毫秒，Linux(iputils) 是秒
    if [ "$(uname -s)" = "Darwin" ]; then pw=300; else pw=1; fi
    for i in $(seq 1 254); do ping -c 1 -W "$pw" "$net.$i" >/dev/null 2>&1 & done
    wait
    ip="$(lookup || true)"
  fi
fi

[ -n "$ip" ] || { echo "tv-ip: 网段上没找到 MAC $MAC 的设备（电视开着吗？）" >&2; exit 1; }
echo "$ip"
