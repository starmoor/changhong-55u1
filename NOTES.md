# 长虹 55U1(LM7T) · 逆向笔记与实测记录

只记从代码里看不出来、又容易让人卡住的东西：设备事实、厂商改动、踩过的坑。安装和使用见 [README](README.md)。

## 设备身份（实测）

- **硬件**：`55U1_LM7T_5203` = 长虹 55U1(LM7T)，ZLS73Gi 机芯 / MStar MSD648（平台 `mooney`，4×Cortex-A53，**32 位 ARMv7 内核**）
- **系统**：阿里 YunOS `3.0.2-R-20170726.1229`，底子 Android 4.4.4 (API 19)，user 版（`ro.debuggable=0` `ro.secure=1`），内核 `3.10.86`（2017-05-09），固件 `V1.00020-ZLS73Gi`
- **安全与挂载**：SELinux 关闭（`SECURITY=OFF`，`getenforce` 为 Disabled）；`/system` ext4 ro，`/data` rw,nosuid,nodev（可执行），`/tvcustomer` `/tvdatabase` `/hwcfg` 可写
- **内置 `su`/`csu`**：`/system/xbin/su` 与 `/system/xbin/csu` 内容相同（`-rwsr-sr-x`，md5 `a6abe41d…`），AOSP 工程版静态 su，只允许 uid 0/2000，App 调用报 `not allowed to su`
- **`adbd`**：位于 ramdisk `/sbin/adbd`（不可改），监听 5555（`service.adb.tcp.port=5555`），**免 RSA 认证**（`ro.adb.secure` 为空）；`init.rc` 监听 `persist.service.adb.enable=1` 拉起
- **命令环境**：busybox 1.19.2 在 `/system/bin/busybox`（`/system/xbin` 下无）；无 `printf`/`head`/`tail`/`wc`/`tr`/`env`/`strace`
- **工程菜单（未实测）**：HDMI1 → 菜单 → 情景模式 → 标准模式，快按「上、右、右」→ 虚拟键盘 `0816`（备选 `0917`）

## 提权链（不落盘，重启即失，脚本和简桌面会自动重跑）

1. **adb shell 密码门**：厂商魔改 `/system/bin/sh`（mksh），`uid == 2000` 时先读一行 9 字节密码 `smart_ch\n`，否则 `Access denied`
2. **DirtyCOW 覆写 `csu`**：内核 3.10.86 未修 DirtyCOW，将 `/system/xbin/csu` 页缓存换为 `exploit/bin/payload`（读 stdin 的 root sh）。**仅 App 自提权必需**；adb 侧 uid 2000 本就可直接用 `/system/xbin/su` 拿 uid 0
3. **补满能力集**：上面拿到的 uid 0 缺乏能力（adb 链 `CapBnd` 仅 `SETUID/SETGID`，App 链全 0），过不了 DAC，且 `kill -9` 他人进程静默无效。3.10 写 `/proc/sys/kernel/modprobe` 不查能力，exec 未知魔数触发 `request_module`，借内核以 init 满能力执行脚本（`adbroot.sh fullroot` 与 `tvfull.sh` 已封装）
4. **拉起 adbd**：root 下 `setprop persist.service.adb.enable 1`。简桌面把整套流程封装在 `Boot.java`；排查看 `logcat -d -s SimpleLauncherBoot` 和应用私有目录下的 `chain-history.log`（保留最近 32KB；两者都只在调试模式下写）

## 持久化限制与只读分区

- **`persist.service.adb.enable` 自启不通**（两次断电重启实测）：反汇编 `services.jar` 确认，`UsbDeviceManager$UsbHandler.<init>` 读到首字符 `1` 后置内部标志并无条件清空该属性；因本机无 `android_usb` 不会触发 `setEnabledFunctions`，Java 侧不会拉起 adbd。另**推断（未实测）**：init 侧 `load_persist_props` 若在 `start adbd` 之后触发 `persist.sys.usb.config=none → stop adbd`，也会导致 adbd 刚起即停
- **系统限制**：第三方 `BOOT_COMPLETED` 被 YunOS 拦截（仅送达 uid 1000 系统应用）；所有 `.rc` 都在 ramdisk，无可写分区开机钩子；开机桌面写死为 `com.yunos.tv.homeshell`（绕过 HOME 首选解析），**切勿停用它，否则桌面起不来**
- **`/system`（及 `/tvservice` `/tvconfig`）两层只读**（内核静态分析 + 只读 remount 验证）：
  1. **块设备只读**：用户态 `BLKROSET` 置了分区只读（`/sys/block/mmcblk0/mmcblk0p9/ro = 1`，userdata 为 `0`）。满能力 root 用 `blockdev --setrw` 能否清掉并配合 remount 变可写**未在硬件上实测**。`/tvconfig` `/tvservice` 执行 `busybox mount -o remount,rw` 返回 0 却仍为 ro，**推断（未实测）**是内核返 `-EACCES` 后 busybox 退回只读重试
  2. **内核补丁**：`do_mount`（`0xc0137918`）拦截所有 `MS_REMOUNT` 且路径以 `/system` 开头的调用（含 `remount,ro` 与 `/system/xxx`；无 sysctl/启动参数开关）：mount data 必须以 `"changhong"` 开头，否则打印 `remount system denied` 并返 `-EPERM`；且仅当 `current->comm == "mount"` 时才会清零前 9 字节再进 `do_remount`，否则 ext4 报 `-EINVAL`（`busybox mount` 会把旧选项拼在前面导致 magic 不在开头，同样被拒）。以上已用 `exploit/nxmount.c` 做只读→只读硬件验证
- **红线**：本方案对 `/system` 零改动，也不包含永久 root。**不可直接将 `/system` 挂 rw**：DirtyCOW 已使 `csu` 所在页在页缓存中变脏，若未先还原原始字节，挂 rw 后可能刷回闪存永久篡改 setuid 系统文件；裸写块设备亦会绕过已挂载 ext4 导致损坏风险

## 系统瘦身

默认停用清单在 `tools/tv-setup.sh` 的 `DEBLOAT_PKGS`（15 个：开机广告、影视推荐、淘宝/积分商城、数据上报、系统升级、游戏/音乐/教育预装包）。前 12 个经软重启与断电重启实测（`enabled=3`、无进程、原桌面和 `system_server` 稳定），后加的教育 / 虾米音乐 / 阿里游戏 3 个未单独验证。核对用 `tools/tv-check.sh`，恢复用 `tools/tv-disable.sh -r <包名>` 或 `tools/tv-restore.sh`。

最占内存的是 `com.yunos.tv.yingshi.boutique`（影视精品，~100MB RSS）。升级只停了服务 `com.changhong.dmt.upgrade`，升级界面 `com.changhong.systemupgrade` 保留，免得原桌面的入口死链。

- **只能改文件停用，禁用 `pm disable`**：调 `setApplicationEnabledSetting`（`pm disable` / `pm disable-user`）会致 `system_server` 主线程 SIGBUS（崩在 `/dev/ashmem/lemurJitCodeCache`）并触发框架软重启。另曾出现 7 分钟内框架两次重启后整机离线（本机无 dropbox / last_kmsg / pstore，**原因无法核查，不能排除连续崩溃诱发**），尽量避免触发框架崩溃
- **修改目标与方法**：改 `/data/system/users/0/package-restrictions.xml`（`system:system 660`，需满能力 root 读写），改完 `kill -9 system_server` 软重启约 1 分钟生效；**开机以该文件为准，`packages.xml` 同名字段不顶用**。工具：`tools/tv-disable.sh [-n|-r] <包名>…`
- **状态值必须写 `3` 别写 `2`**：反汇编确认 `com.yunos.tvmgr` 的 `IllegalPkgManager.enablePakcage` 在开机、装卸包及 30 分钟定时器时，会把状态 `2` 自动恢复启用，不碰 `3`
- **正常现象**：常驻应用（`tyid`、`aliyun.ic`）停用后开机仍会短暂起一个空进程（4.4 启动常驻应用不检查停用状态），无组件，随后自退
- **屏保**：厂商在 `DreamManagerService.startDream` 写死拉起 `com.android.dreams.phototable`（RSS ~124MB），计时看 `system` 表的 `ali_screensaver_time`（不是标准的 `screensaver_enabled`），在系统设置里关掉即可
- **保留与未核实项**：按「只处理常驻占内存或占存储」标准，保留语音（`alitvasr`）、投屏（`airplayserver`/`dlnaserver`/`wfd`）、手机遥控（`remotecontrolserver`）、支付（`payment`/`alitvpayservice`），常驻合计 ~34MB（APK 在只读 `/system`，省不出空间）。`appstore`、`mpanel`、`newactivity` 等**作用未核实**，未动
- **效果（`tools/tv-mem.sh` 抽样）**：可用内存（MemFree+Cached）约 409MB → 475MB；最大的单个应用是原桌面 `homeshell`（~50MB），其余都在 17MB 以下。停用应用不会清它的数据：`/data` 共 1.77GB，影视精品留下的 161MB 插件和崩溃转储残留是另外手动删的（占用 670MB → 520MB）。**`loadavg` 常年 5~6 是假象**，来自 3 个常驻 D 状态内核线程（`DBL_task`、`T_sensor_Check`、`Boost_Duration_`），不是负载高

## 关键暗坑（实测）

### adb 与 Shell

1. **adb shell 是交互式 pty 且不传 EOF**：mksh 一次 read 64 字节会吞掉紧跟的下一行，且本地 stdin 结束不给远端发 EOF。交互脚本须：喂 `smart_ch\n` → `sleep 0.4` → `stty -echo` → 末尾显式 `exit`；输出行尾为 CRLF，本机处理先 `tr -d '\r'`
2. **Java 工具的两道密码门与环境变量**：
   - uid 2000 直接 `adb shell pm/am/settings …` 会挂住：mksh 撞一次密码门，`app_process` 启动时还会派生 `sh` 跑 `chmod` 再撞一次。uid 2000 走 `adbroot.sh pm|am|dumpsys|input|settings …`
   - root 跑 Java 工具会崩**根因是缺 `BOOTCLASSPATH`**（对照实验确认：缺它致 `libvmkid_lemur.so` 的 `vLoadGlobalClass` 空指针 SIGSEGV；缺 `PATH` 则静默 exit 0；其余单个环境变量缺失仍可运行）。`csu` 起的 sh 缺这些变量，root 跑 Java 工具用 `adbroot.sh rootenv`。uid 2000 跑 `pm install` 失败则是被 pm 自身拒为 `not system app`，root / uid 1000 无此限制。做「同一环境只换 uid」的对照用 `exploit/uidrun.c`
3. **`adbroot.sh <工具>` 串命令**：第一个词会被当成该工具参数，串其他命令需先垫一个合法调用，例如 `dumpsys 'window >/dev/null; screencap …'`
4. **待机唤醒后 adb 假死**：命令挂住无输出，先 `adb disconnect` 再 `adb connect <IP>:5555`（8765 不受影响）；开机自启期间有 1~2 分钟失明，IP 也可能变化，轮询 `/info` 即可
5. **busybox 1.19.2 与 toolbox 差异**：toolbox 的 `grep`/`sed` 选项残缺，一律用 `/system/bin/busybox`（`sed -r`、`grep`、`printf`、`ls -e` 代替 `--full-time`、`timeout -t 秒 命令`）。mksh 找不到命令时报 `Permission denied`
6. **`/system/xbin/su -c` 是 `execvp` 语义**：须写 `su -c PROG ARGS`，写整串会报 `No such file`
7. **停 init 服务与杀进程**：停 init 服务须满能力 root 跑 `stop <服务名>`（直接 `kill` 会被 init 重启）；**`pidof app_process` 包含 `zygote`**，杀进程须按完整命令行过滤（如 `busybox ps | busybox grep '/system/bin/app_process'`）

### 系统与 App 开发

8. **通知监听不回调 `onListenerConnected`**：此固件为 Android 4.3 实现（`services.jar` 无该符号），启动逻辑必须放 `onCreate`。验证“谁拉起了服务”要查 `logcat -b events` 的 `am_proc_start` 与 `SimpleLauncherBoot` 日志，勿只看 8765 端口（`START_STICKY` 会造成假象）
9. **简桌面读自启设置的两个坑**：① YunOS 禁止第三方经 `SettingsProvider` 读 secure 表（`Settings.Secure.getString` 返回 null），需退回执行 `settings get secure …`（App uid≠2000，不撞密码门）；② 存储的组件名为短格式 `com.natexu.simplelauncher/.BootListener`，需兼容 `flattenToShortString()` 与 `flattenToString()`
10. **无 U 盘时 `/sdcard` 不挂载**：`/sdcard` 只在外插 exFAT U 盘时才有，拔掉后 `/storage/sdcard0` 为 removed，属正常。中转文件与装包放简桌面私有目录 `/data/data/com.natexu.simplelauncher/files/`（目录 755、文件 644；`/put` 写不了 `/dev`，App 也读不了 `/data/system/*`，需满能力 root 复制并 `chmod 644`）
11. **YunOS Dalvik 的 `Runtime.exec(String[])` 异常**：自制 APK 调用 `Runtime.exec(String[])` / `ProcessBuilder` 时，`ProcessManager.exec:178` 报 `int[]` `ClassCastException`（无双ADB 的 dex 不受影响），故项目自带原生执行器
12. **覆盖安装简桌面自身时，安装过程会杀掉自己的进程**，8765 的应答会断，属正常，装完重新连接核对版本。8765 不可用时的手动装包：`adb push` 到 `/data/local/tmp/`（644），再 `tools/adbroot.sh am start -a android.intent.action.INSTALL_PACKAGE -d file:///data/local/tmp/x.apk -t application/vnd.android.package-archive`，在电视上点安装

### 原生提权与编译

13. **modprobe 助手脚本严禁起后台子进程**：后台进程超时/残留曾致触发 sh 永久卡在 D 状态（`wchan=call_usermodehelper_exec`，**机制未查**），随后触发报 `Text file busy`，读其 `/proc/<pid>/smaps` 也会永久卡死，只能重启清除。慢任务须前台运行并配超时预算；另外 `call_usermodehelper` 起的脚本**没有 `PATH`**，需手动 export
14. **DirtyCOW 偶发全 EFAULT（原因未查明）**：正常 1~2 万次写即 `PATCHED`（1~2 秒），曾出现过整轮全 EFAULT、0 成功（重跑即好），后续 52 轮复测（40 轮 `/data` 靶子 + 6 轮「还原→重打」真 `csu`）全成未复现；怀疑与开机初期状态有关（**未验证**）。`Boot.go` 已带失败重试，结果追加至 `chain-history.log`
15. **C / JNI / 裸 syscall 约束**：
    - ARM EABI 最多 6 参数全在 `r0`–`r5`（`_llseek` 结果 64 位，调用号与 x86 不同），改裸 syscall 后必跑 `exploit/check_syscalls.py`
    - `dirtycow.c` 勿加逐项诊断内联打印循环（曾与 `-O1` 栈布局重叠导致死循环）
    - `execve` 不查 PATH；JNI 函数名须与 Java 逐字一致；`os_exec.c` fork 后须关闭父进程 fd（否则卡死子进程会占死 8765）；`jni_glue.c`/`os_exec.c` 使用全局缓冲，并发靠 `NativeRunner.run` 类锁串行；改前跑 `exploit/selftest.sh`

### 逆向、调试与电脑端环境

16. **内核与二进制逆向**：`by-name/boot` 分区（11MB）含**未压缩** 3.10.86 内核，可直接搜字符串；满能力 root 写 `/proc/sys/kernel/kptr_restrict` 为 `0` 可从 `/proc/kallsyms` 拿真实地址（`_stext=0xc0008280`）。strip 过的 ARM 程序多为 Thumb-2，反汇编加 `--triple=thumbv7-…`；`ldr rX,[pc,#..]` 后接 `add rX,pc` 时 `PC = add 指令地址 + 4`
17. **无 `strace` 替代方案**：非 setuid 程序可用 `exploit/nxtrace.c` 做 `LD_PRELOAD` 跟踪，编译 so 须带 `--hash-style=sysv`（4.4 linker 缺 `DT_HASH` 拒载）
18. **电脑端环境**：开着代理的 TUN / fake-IP 模式（`198.18.0.x`）时，`tools/tv-ip.sh` 扫网段找电视会全是假阳性，直接在 `.env` 里写 `TV_IP`。给电视生成脚本时用 `printf`，别用 bash 的 `echo`（会吃掉 `\n`）

排查工具（`exploit/build-audit.sh` 编出 `uidrun` / `nxmount` / `libnxtrace.so`）和自测（`exploit/selftest.sh`、`exploit/check_syscalls.py`）不在安装流程里，改动原生代码或换机型排查时才用。
