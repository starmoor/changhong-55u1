# 长虹 55U1 (LM7T / YunOS 3.0.2) 免拆机 Root 与系统优化方案

面向长虹 55U1（LM7T / ZLS73Gi / MStar MSD648 / YunOS 3.0.2 / Android 4.4.4 / Linux 3.10.86）的免拆机提权、去广告及轻量桌面方案，包含 **简桌面（`com.natexu.simplelauncher`）** 与电脑端维护脚本。

> **安全边界**：本方案不挂载也不修改 `/system` 分区。提权在内存页缓存中生效（重启即还原）；应用停用通过 `/data/system/users/0/package-restrictions.xml` 实现，可随时恢复。

---

## 功能概要

1. **免拆机 Root 与自启 ADB**
   - 简桌面内置 DirtyCOW 载荷，临时覆盖 `/system/xbin/csu` 页缓存，拉起网络 ADB（`:5555`）与局域网控制服务（`:8765`）。
   - 通过 `NotificationListenerService` 绕过 YunOS 对第三方 `BOOT_COMPLETED` 的拦截，实现冷启动自动提权与自启。
   - 经 `modprobe`（`call_usermodehelper`）回到 `init` 上下文，解决 uid 0 空能力集问题。
2. **去广告与系统瘦身**
   - 默认停用 15 个系统预装包（开机广告、影视推荐、淘宝/积分商城、数据上报、系统升级及游戏/音乐/教育组件）。
   - 支持开机脚本（`launcher/scripts/boot.sh`），默认停止云端采集服务 `guardians` 与 `ras-daemon`。
3. **简桌面**
   - 支持开机直进简桌面或指定应用，可选开启**待机唤醒直进**与 **Home 键接管**（首页保留「原桌面」入口）。
   - 支持卡片排序、开机启动项设置、静默卸载应用、实时内存查看、一键清理后台，以及 Wi-Fi / 系统设置快捷入口。
4. **局域网网页管理台**
   - 内置免密网页管理台（`http://<电视IP>:8765`），电视端可直接生成二维码供手机扫码打开。
   - 支持上传 APK 静默安装、整理首页卡片、切换开机直进目标、一键清理后台及简易遥控器。
   - `:8765` 按可信家庭局域网设计，不设鉴权，同一网络内的设备都能操作电视。不需要时在「更多设置」里关闭「调试模式」和「网页管理台」，两者都关后端口不再监听。

---

## 适用环境

以下环境已实测通过（root、开机自启、Home 键接管、静默装包，含多次断电冷启动）：

- 机型：长虹 `55U1_LM7T`（ZLS73Gi 机芯 / MStar MSD648 / 平台 `mooney`，32 位 ARMv7）
- 系统：YunOS `3.0.2`（Android 4.4.4 / API 19），内核 `3.10.86`，SELinux Disabled
- 特征：存在 `/system/xbin/csu`，`/system/bin/sh` 对 uid 2000 有 `smart_ch` 密码验证

同平台（MStar MSD648 + YunOS 3.0.2 + Linux 3.10）的其他长虹机型通常适用，使用前请先核对上述特征。

---

## 快速开始

### 1. 获取 APK

直接使用仓库自带的预编译包 **`prebuilt/simplelauncher.apk`**（校验值见 `prebuilt/SHA256SUMS`），或自行编译（需 Android SDK 的 `build-tools` 与任意 `platforms/android-*`，以及 NDK；脚本自动探测常见路径，默认用 debug keystore 签名，也可通过 `KEYSTORE` / `KEYSTORE_PASS` / `KEY_ALIAS` / `KEY_PASS` 指定）：

```bash
bash exploit/build.sh
bash launcher/build.sh
# 输出：launcher/dist/simplelauncher.apk（同一份源码重复构建，产物逐字节相同）
```

> 预编译包用的是作者本机的签名钥匙。自行编译的包签名不同，不能覆盖安装，要先卸载旧版（会丢失简桌面里的设置）。

### 2. 首次安装并激活提权

1. 通过 U 盘将 `simplelauncher.apk`（预编译包或自行编译的）安装到电视。
2. 在原桌面打开一次 **简桌面**，等待约 5~10 秒，标题右侧状态胶囊变为绿色 `● adb <电视IP>:5555` 即表示提权完成。

### 3. 配置电脑端连接

```bash
cp .env.example .env
# 填入电视 IP（TV_IP=...）或 MAC（TV_MAC=...）
```

验证连接：

```bash
tools/tv.sh info
tools/adbroot.sh shell 'id'
```

### 4. 一键初始化

开启开机自启、部署开机脚本并停用 15 个系统冗余包：

```bash
# 仅预演瘦身步骤（不写入变更）
tools/tv-setup.sh --dry-run

# 执行完整初始化（瘦身会软重启框架约 1 分钟）
tools/tv-setup.sh

# 仅配置自启与开机脚本，不执行瘦身
tools/tv-setup.sh --skip-debloat
```

完成后断电重启电视，约 30~40 秒自动完成提权、启动 ADB 并进入简桌面（或设定的开机应用）。日常不再需要电脑端 `:8765` 探针和详细日志时，在电视上打开 **简桌面**，按菜单键进入 **更多设置**，关闭 **「调试模式（探针与日志）」**。

### 一键还原

随时可恢复原厂应用状态（删除开机脚本、关闭开机自启、恢复 15 个系统应用；加 `--uninstall` 同时卸载简桌面）：

```bash
tools/tv-restore.sh --dry-run    # 仅预演，不写入变更
tools/tv-restore.sh              # 还原（保留简桌面）
tools/tv-restore.sh --uninstall  # 还原并卸载简桌面
```

<details>
<summary>手动分步执行与恢复方法</summary>

1. 开启开机自启：
   ```bash
   tools/tv-autostart.sh on
   tools/tv-autostart.sh status
   ```
2. 部署开机脚本：
   ```bash
   tools/tv-bootscript.sh set launcher/scripts/boot.sh
   tools/tv-bootscript.sh run
   ```
3. 系统瘦身（默认 15 个系统冗余包清单见 `tools/debloat-pkgs.txt`；本机型直接执行 `pm disable` 会导致 `system_server` 崩溃，须使用 `tv-disable.sh` 修改 `package-restrictions.xml`）：
   ```bash
   tools/tv-disable.sh $(grep -vE '^\s*(#|$)' tools/debloat-pkgs.txt)
   tools/tv-check.sh
   ```
4. 恢复已停用的应用：
   ```bash
   tools/tv-disable.sh -r <包名>
   ```

</details>

---

## 日常使用

### 遥控器操作
- **OK 键**：打开应用。
- **长按应用卡片**：设为/取消开机启动、调整顺序、从首页移除、静默卸载应用。
- **「＋」卡片**：添加已安装应用到首页。
- **菜单键 / 顶部状态胶囊**：查看 ADB、局域网服务、内存占用与状态，执行**清理后台**，或进入**更多设置**（手机扫码管理、Wi-Fi / 系统设置、开机启动设置、待机唤醒直进、Home 键接管、网页管理台、调试模式（探针与日志）；网页管理台与调试模式同时关闭时停止 `:8765` 监听）。

### 电脑端工具

| 命令 | 说明 |
|---|---|
| `tools/tv-setup.sh [--dry-run \| --skip-debloat]` | 一键初始化（自启 + 开机脚本 + 停用 `tools/debloat-pkgs.txt` 中的系统应用） |
| `tools/tv-restore.sh [--dry-run \| --keep-autostart \| --uninstall]` | 一键还原（删开机脚本 + 关自启 + 恢复默认瘦身清单应用） |
| `tools/tv-disable.sh [-n \| -r] <包名>...` | 停用或恢复指定系统应用（修改 `package-restrictions.xml` 并软重启框架） |
| `tools/tv-install.sh <apk>` | root 静默安装 APK（`pm install -r`） |
| `tools/tv.sh info \| probe \| cmd \| run \| put \| get \| install` | 通过 `:8765` 调试探针操作电视（局域网直连，免令牌） |
| `tools/tv-autostart.sh status \| on \| off` | 查看或开关开机自启 |
| `tools/tv-bootscript.sh set \| run \| log \| show \| rm` | 管理开机脚本与查看日志 |
| `tools/tv-mem.sh` | 查看进程 PSS 内存与 CPU 占用 |
| `tools/tv-check.sh [包名...]` | 核对停用应用与存活进程 |
| `tools/adbroot.sh ensure` | 推送载荷并准备 `csu` 提权环境 |
| `tools/adbroot.sh shell '<cmd>'` | uid 2000 执行 shell（自动过 `smart_ch`） |
| `tools/adbroot.sh root '<cmd>'` | uid 0 执行命令（自动重打 DirtyCOW） |
| `tools/adbroot.sh rootenv '<cmd>'` | root + 完整 `BOOTCLASSPATH` 执行 `pm`/`am`/`dumpsys`/`settings` |
| `tools/adbroot.sh fullroot '<cmd>'` | 经 `modprobe` 以满能力 root 执行命令 |

---

## 目录结构

```text
.
├── prebuilt/         # 预编译包 simplelauncher.apk 与校验值
├── launcher/         # 简桌面源码（提权链、局域网服务、网页管理台、开机脚本）
├── exploit/          # DirtyCOW 载荷、ARMv7 原生执行器、自测与排查工具
├── tools/            # 电脑端维护脚本（adb / 局域网、一键初始化与还原、瘦身）
├── NOTES.md          # 逆向笔记与实测记录
└── .env.example      # 设备 IP / MAC 配置模板
```

详细技术细节与排查记录见 [NOTES.md](NOTES.md)。

---

## 致谢与许可

- 本项目采用 [MIT License](LICENSE) 开源。
- 简桌面首页网格与卡片骨架基于 [rescue-old-android-tv](https://github.com/chuiziyao/rescue-old-android-tv)（无双桌面，MIT License），详见 [launcher/THIRD_PARTY_NOTICES.md](launcher/THIRD_PARTY_NOTICES.md)。
