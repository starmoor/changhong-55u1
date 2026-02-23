#!/bin/bash
# 长虹 55U1 (LM7T) 一键还原脚本（与 tv-setup.sh 对称，恢复原厂状态）：
#   1. 删除开机脚本（files/boot.sh 与 boot.sh.log）
#   2. 关闭简桌面开机自启（--keep-autostart 可跳过）
#   3. 恢复默认瘦身清单（tools/debloat-pkgs.txt）里的系统应用（会软重启框架约 1 分钟）
#   4. 可选：卸载简桌面（传入 --uninstall）
# 用法:
#   tools/tv-restore.sh --dry-run         # 仅预览会恢复哪些项，不动电视
#   tools/tv-restore.sh                   # 还原开机脚本 + 自启 + 系统应用（保留简桌面）
#   tools/tv-restore.sh --uninstall       # 上述全部还原，并在框架恢复后卸载简桌面
#   tools/tv-restore.sh --keep-autostart  # 只还原开机脚本与系统应用，保留自启
set -euo pipefail
# shellcheck source=_common.sh
source "$(cd "$(dirname "$0")" && pwd)/_common.sh"

DRY_RUN=0
KEEP_AUTOSTART=0
UNINSTALL=0

for arg in "$@"; do
    case "$arg" in
        --dry-run|-n) DRY_RUN=1 ;;
        --keep-autostart) KEEP_AUTOSTART=1 ;;
        --uninstall) UNINSTALL=1 ;;
        -h|--help)
            sed -n '2,11p' "$0" | sed 's/^# \{0,1\}//'
            exit 0 ;;
        *)
            echo "未知参数: $arg（支持 --dry-run / --keep-autostart / --uninstall / --help）" >&2
            exit 2 ;;
    esac
done

load_debloat_pkgs

echo "== [1/4] 检查电视连接 =="
check_tv_connection

echo ""
if [ "$DRY_RUN" -eq 1 ]; then
    echo "== [2/4] 预演：将删除开机脚本 $LAUNCHER_FILES/boot.sh =="
else
    echo "== [2/4] 删除开机脚本 =="
    "$TOOLS_DIR/tv-bootscript.sh" rm
fi

echo ""
if [ "$KEEP_AUTOSTART" -eq 1 ]; then
    echo "== [3/4] 保留开机自启（--keep-autostart） =="
elif [ "$DRY_RUN" -eq 1 ]; then
    echo "== [3/4] 预演：将关闭开机自启（当前状态如下） =="
    "$TOOLS_DIR/tv-autostart.sh" status
else
    echo "== [3/4] 关闭开机自启 =="
    "$TOOLS_DIR/tv-autostart.sh" off
fi

echo ""
if [ "$DRY_RUN" -eq 1 ]; then
    echo "== [4/4] 预演：恢复 ${#DEBLOAT_PKGS[@]} 个系统应用（不落盘） =="
    "$TOOLS_DIR/tv-disable.sh" -n -r "${DEBLOAT_PKGS[@]}"
else
    echo "== [4/4] 恢复 ${#DEBLOAT_PKGS[@]} 个系统应用（将软重启框架约 1 分钟） =="
    "$TOOLS_DIR/tv-disable.sh" -r "${DEBLOAT_PKGS[@]}"
fi

if [ "$UNINSTALL" -eq 1 ]; then
    echo ""
    if [ "$DRY_RUN" -eq 1 ]; then
        echo "== [可选] 预演：将卸载 $LAUNCHER_PKG =="
    else
        echo "== [可选] 等待系统框架恢复并卸载简桌面（$LAUNCHER_PKG） =="
        wait_framework_ready || die "等待系统框架恢复超时，请稍后手动卸载 $LAUNCHER_PKG"
        "$TOOLS_DIR/adbroot.sh" rootenv "pm uninstall $LAUNCHER_PKG" </dev/null
    fi
fi

echo ""
echo "还原流程结束！断电重启电视即可完全恢复原厂状态。"
