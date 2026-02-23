#!/bin/bash
# 长虹 55U1 (LM7T) 一键初始化脚本：
#   1. 检查简桌面控制服务(:8765) 与 ADB(:5555) 连通性
#   2. 开启开机自启（BootListener）
#   3. 部署并试跑开机脚本（停用云端采集 guardians / ras-daemon）
#   4. 停用默认清单里的系统冗余包（清单见 tools/debloat-pkgs.txt；可用 --skip-debloat 跳过，或 --dry-run 仅预演）
#   5. 核对最终状态
# 用法:
#   tools/tv-setup.sh                 # 完整初始化（含瘦身）
#   tools/tv-setup.sh --dry-run       # 瘦身仅预演，不修改系统应用状态
#   tools/tv-setup.sh --skip-debloat  # 只配自启和开机脚本，不瘦身
set -euo pipefail
# shellcheck source=_common.sh
source "$(cd "$(dirname "$0")" && pwd)/_common.sh"

DRY_RUN=0
SKIP_DEBLOAT=0
for arg in "$@"; do
    case "$arg" in
        --dry-run|-n) DRY_RUN=1 ;;
        --skip-debloat) SKIP_DEBLOAT=1 ;;
        -h|--help)
            sed -n '2,11p' "$0" | sed 's/^# \{0,1\}//'
            exit 0 ;;
        *)
            echo "未知参数: $arg（支持 --dry-run / --skip-debloat / --help）" >&2
            exit 2 ;;
    esac
done

load_debloat_pkgs

echo "== [1/5] 检查电视连接 =="
check_tv_connection

echo ""
echo "== [2/5] 开启开机自启（BootListener） =="
"$TOOLS_DIR/tv-autostart.sh" on
"$TOOLS_DIR/tv-autostart.sh" status

echo ""
echo "== [3/5] 部署并试跑开机脚本 =="
"$TOOLS_DIR/tv-bootscript.sh" set "$PROJECT_ROOT/launcher/scripts/boot.sh"
"$TOOLS_DIR/tv-bootscript.sh" run

echo ""
if [ "$SKIP_DEBLOAT" -eq 1 ]; then
    echo "== [4/5] 已跳过系统瘦身（--skip-debloat） =="
elif [ "$DRY_RUN" -eq 1 ]; then
    echo "== [4/5] 预演系统瘦身（--dry-run，不落盘） =="
    "$TOOLS_DIR/tv-disable.sh" -n "${DEBLOAT_PKGS[@]}"
else
    echo "== [4/5] 执行系统瘦身（停用 ${#DEBLOAT_PKGS[@]} 个系统冗余包，将软重启框架约 1 分钟） =="
    "$TOOLS_DIR/tv-disable.sh" "${DEBLOAT_PKGS[@]}"
    echo "等待系统框架重启就绪…"
    wait_framework_ready || echo "警告：等待框架就绪超时，继续尝试核对状态" >&2
fi

echo ""
echo "== [5/5] 核对当前停用状态 =="
"$TOOLS_DIR/tv-check.sh"

echo ""
echo "初始化完成！可断电重启电视，约 30~40 秒后将自动提权并直进简桌面（或你设定的开机 TV 应用）。"
