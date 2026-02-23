#!/bin/bash
# tools/ 公共辅助函数库（由同目录脚本 source，不单独执行）

export no_proxy="*" NO_PROXY="*"

TOOLS_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
PROJECT_ROOT="$(cd "$TOOLS_DIR/.." && pwd)"
LAUNCHER_PKG="com.natexu.simplelauncher"
LAUNCHER_FILES="/data/data/$LAUNCHER_PKG/files"

die() {
    echo "$(basename "$0"): $*" >&2
    exit 1
}

run_timeout() {
    local sec="$1"
    shift
    perl -e 'alarm shift; exec @ARGV' "$sec" "$@"
}

resolve_tv_ip() {
    local ip
    ip="${TV_IP:-$("$TOOLS_DIR/tv-ip.sh")}" || return 1
    [ -n "$ip" ] || { echo "$(basename "$0"): 无法解析电视 IP" >&2; return 1; }
    printf '%s\n' "$ip"
}

resolve_serial() {
    if [ -n "${SERIAL:-}" ]; then
        printf '%s\n' "$SERIAL"
        return 0
    fi
    local ip
    ip="$(resolve_tv_ip)" || return 1
    printf '%s:5555\n' "$ip"
}

urlencode() {
    python3 -I -c 'import sys, urllib.parse; print(urllib.parse.quote(sys.argv[1], safe=""))' "$1"
}

load_debloat_pkgs() {
    local list_file="$TOOLS_DIR/debloat-pkgs.txt"
    [ -f "$list_file" ] || die "找不到瘦身清单: $list_file"
    DEBLOAT_PKGS=()
    local line
    while IFS= read -r line || [ -n "$line" ]; do
        line="${line%%#*}"
        line="$(printf '%s' "$line" | tr -d '[:space:]')"
        [ -n "$line" ] && DEBLOAT_PKGS+=("$line")
    done < "$list_file"
}

check_tv_connection() {
    "$TOOLS_DIR/tv.sh" info
    "$TOOLS_DIR/adbroot.sh" shell 'id' | tr -d '\r' | grep -E 'uid='
}

wait_framework_ready() {
    local i out
    for i in $(seq 1 30); do
        sleep 3
        out="$("$TOOLS_DIR/adbroot.sh" rootenv "pm path $LAUNCHER_PKG" </dev/null 2>/dev/null | tr -d '\r' || true)"
        case "$out" in
            *package:*) return 0 ;;
        esac
    done
    return 1
}
