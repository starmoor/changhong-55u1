package com.natexu.simplelauncher;

import android.app.ActivityManager;
import android.content.ComponentName;
import android.content.Context;
import android.provider.Settings;

import java.io.File;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * 首页状态行、详情对话框用的现状汇总（只读，不改任何东西）。
 * adb 是否在跑要起进程去查，由界面在后台线程里查好传进来；这里的几项都是进程内直接读得到的。
 */
final class Status {
    /** secure 表的「已启用的通知监听」，开机自启就登记在这（见 BootListener）。 */
    static final String AUTOSTART_SETTING = "enabled_notification_listeners";

    /** 最近一次读到的自启设置原值；详情对话框里显示，读不到时好排查。 */
    static volatile String autostartRaw = "";

    private Status() {}

    /** 网卡上的 IPv4 地址（回环、链路本地除外），如 192.168.x.x。 */
    static List<String> ipv4() {
        List<String> out = new ArrayList<String>();
        try {
            for (NetworkInterface ni : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if (ni.isLoopback() || !ni.isUp()) continue;
                for (InetAddress ia : Collections.list(ni.getInetAddresses())) {
                    if (ia instanceof Inet4Address && !ia.isLoopbackAddress() && !ia.isLinkLocalAddress()) {
                        out.add(ia.getHostAddress());
                    }
                }
            }
        } catch (Exception ignored) {
        }
        return out;
    }

    /** 每个地址后面接端口，多个用 " / " 隔开；没有地址返回空串。 */
    static String withPort(List<String> ips, String port) {
        StringBuilder sb = new StringBuilder();
        for (String ip : ips) {
            if (sb.length() > 0) sb.append(" / ");
            sb.append(ip).append(':').append(port);
        }
        return sb.toString();
    }

    static boolean autoEnabled(Context ctx) {
        String v = Settings.Secure.getString(ctx.getContentResolver(), AUTOSTART_SETTING);
        if (v == null || v.length() == 0) {
            // 这台 YunOS 不让第三方应用经 provider 读 secure 表（返回 null）；退回 settings 命令行。
            // App 自己的身份（≠2000）跑它不会撞 mksh 的密码门（那道门只对 uid 2000），zygote 带下来的 BOOTCLASSPATH 也齐
            Exec.Result r = Exec.exec("sh", "settings get secure " + AUTOSTART_SETTING, 15);
            v = r.out.trim();
            if (v.equals("null")) v = "";
        }
        autostartRaw = v == null ? "" : v;
        // 列表里的组件名短格式（com.natexu.simplelauncher/.BootListener）和全名格式都认，系统解析时两种都接受
        ComponentName cn = new ComponentName(ctx, BootListener.class);
        String compShort = cn.flattenToShortString();
        String compFull = cn.flattenToString();
        for (String c : autostartRaw.split(":")) {
            if (c.equals(compShort) || c.equals(compFull)) return true;
        }
        return false;
    }

    /** 当前内存使用情况（依赖 ActivityManager.MemoryInfo，API 16+ 原生支持）。 */
    static String memorySummary(Context ctx) {
        try {
            ActivityManager am = (ActivityManager) ctx.getSystemService(Context.ACTIVITY_SERVICE);
            if (am != null) {
                ActivityManager.MemoryInfo mi = new ActivityManager.MemoryInfo();
                am.getMemoryInfo(mi);
                long totalMb = mi.totalMem / (1024L * 1024L);
                long availMb = mi.availMem / (1024L * 1024L);
                long usedMb = Math.max(0L, totalMb - availMb);
                int pct = totalMb > 0 ? (int) (usedMb * 100L / totalMb) : 0;
                return "已用 " + usedMb + " MB / 共 " + totalMb + " MB（可用 " + availMb + " MB，" + pct + "%）";
            }
        } catch (Exception ignored) {
        }
        return "（读取失败）";
    }

    /** 详情对话框的正文。 */
    static String detail(Context ctx, Boolean adbRunning, List<String> ips, boolean autoStart) {
        StringBuilder sb = new StringBuilder();
        sb.append("内存：").append(memorySummary(ctx)).append('\n');
        sb.append("adb：");
        if (adbRunning == null) sb.append("检查中…");
        else if (adbRunning.booleanValue()) sb.append("已开启  ").append(withPort(ips, "5555"));
        else sb.append(Boot.chainRunning() ? "提权中…" : "未开启");
        sb.append('\n');
        boolean webOn = BootLauncher.isWebUiEnabled(ctx);
        boolean debugOn = BootLauncher.isDebugModeEnabled(ctx);
        sb.append("局域网服务：");
        if (ControlService.running && !ips.isEmpty()) {
            sb.append("运行中  http://").append(ips.get(0)).append(':').append(ControlService.PORT).append('/');
        } else if (!webOn && !debugOn) {
            sb.append("已关闭（网页管理台与调试模式均已关）");
        } else {
            sb.append(ControlService.running ? "运行中（没取到 IP）" : "未启动 " + ControlService.lastError);
        }
        sb.append('\n');
        sb.append("开机自启：").append(autoStart ? "已开" : "未开（电脑端运行 tools/tv-autostart.sh on）").append('\n');
        sb.append("开机直进：").append(BootLauncher.describeTarget(ctx)).append('\n');
        sb.append("待机唤醒直进：").append(BootLauncher.isWakeEnterEnabled(ctx) ? "已开" : "已关").append('\n');
        sb.append("Home 键接管：").append(BootLauncher.isHomeGuardEnabled(ctx) ? "已开（按 Home 回到简桌面）" : "已关").append('\n');
        sb.append("网页管理台：").append(webOn ? "已开" : "已关").append('\n');
        sb.append("调试模式（探针与日志）：").append(debugOn ? "已开" : "已关").append('\n');
        File bs = BootScript.file(ctx.getFilesDir());
        sb.append("开机脚本：").append(bs.isFile() ? "已配置 " + bs.getName() : "无");
        if (debugOn) {
            sb.append("\n自启设置值：").append(autostartRaw.length() > 0 ? autostartRaw : "（读不到）");
            String log = Boot.lastLog(ctx.getFilesDir()).trim();
            if (log.length() > 0) sb.append("\n\n— 最近一次提权链 —\n").append(log);
        }
        return sb.toString();
    }
}
