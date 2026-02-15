#!/system/bin/sh
# 简桌面的开机脚本。电视每次开机、提权链跑通（adb 已起）之后以满能力 root 跑一次，输出在同目录的 boot.sh.log。
# 放到电视上：tools/tv-bootscript.sh set launcher/scripts/boot.sh；改完先 tools/tv-bootscript.sh run 试一遍。
# 别在这里停 adbd、别动 com.natexu.simplelauncher：那是出问题时电脑够得着电视的唯一通道。
export PATH=/sbin:/vendor/bin:/system/sbin:/system/bin:/system/xbin
echo "== boot.sh $(date) uptime=$(cut -d' ' -f1 /proc/uptime)s uid=$(id -u)"

# 停掉厂商的云端数据采集：guardians（ guardians_system，下面挂着 cloud/rasd、cloud/sentry）和 ras-daemon。
# 它们是 init 服务，在 sys.boot_completed=1 时启动，所以要等这个标志出来再停；kill 没用，init 会再拉起，得用 stop。
# 停掉后 com.yunos.tvmgr 每 10 秒左右往日志里打一条「RasdConnector: Connection refused」，不占 CPU，可忽略。
n=0
while [ "$(getprop sys.boot_completed)" != "1" ] && [ $n -lt 60 ]; do sleep 2; n=$((n+1)); done
stop guardians; stop ras-daemon
sleep 5
echo "guardians=$(getprop init.svc.guardians) ras-daemon=$(getprop init.svc.ras-daemon)"
