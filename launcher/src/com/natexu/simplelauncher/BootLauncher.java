package com.natexu.simplelauncher;

import android.app.ActivityManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.os.SystemClock;

import java.io.File;
import java.util.List;

/**
 * 开机直进控制：
 *   - 默认开机直接进简桌面；
 *   - 若在桌面设置了开机启动应用（boot_app），则开机直接进该应用（未安装或启动失败时回退到简桌面）；
 *   - 靠 /proc/sys/kernel/random/boot_id 保证每次开机只自动拉起一次，进程被杀重绑或升级 APK 时不打扰用户。
 */
final class BootLauncher {
    static final String PREFS = "home";
    static final String KEY_AUTO_ENTER = "boot_auto_enter";
    static final String KEY_WAKE_ENTER = "wake_auto_enter";
    static final String KEY_BOOT_APP = "boot_app";
    static final String KEY_HOME_GUARD = "home_guard";
    static final String KEY_WEB_UI = "web_ui";
    static final String KEY_DEBUG_MODE = "debug_mode";
    private static final String KEY_LAST_BOOT_ID = "last_boot_id";
    static final String ORIG_HOME = "com.yunos.tv.homeshell";

    /** 用户主动点「原桌面」卡片时置 true，离开原桌面后自动复位。 */
    private static volatile boolean allowOrigHome = false;
    /** 最近一次熄屏时的 elapsedRealtime（毫秒），用于待机唤醒直进。 */
    private static volatile long lastScreenOffAt = 0L;

    /** 超过这个开机时长（毫秒）才首次绑定，说明不是刚开机（例如刚覆盖安装新版），只记 boot_id 不切屏。 */
    private static final long MAX_BOOT_UPTIME_MS = 180000L;

    private BootLauncher() {}

    static boolean isWakeEnterEnabled(Context ctx) {
        return ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_WAKE_ENTER, true);
    }

    static void setWakeEnterEnabled(Context ctx, boolean enabled) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_WAKE_ENTER, enabled).commit();
    }

    static void onScreenOff() {
        lastScreenOffAt = SystemClock.elapsedRealtime();
    }

    static void onScreenOn(final Context ctx) {
        long offAt = lastScreenOffAt;
        lastScreenOffAt = 0L;
        if (offAt <= 0L) return;
        long sleptMs = SystemClock.elapsedRealtime() - offAt;
        if (sleptMs < 3000L) return;
        final Context app = ctx.getApplicationContext();
        if (!isAutoEnterEnabled(app) || !isWakeEnterEnabled(app)) return;
        Thread t = new Thread() {
            @Override
            public void run() {
                sleepQuietly(1000);
                String target = launchConfiguredTarget(app);
                Boot.log("待机唤醒直进：已拉起 " + target);
            }
        };
        t.setName("nx-wake-launch");
        t.setDaemon(true);
        t.start();
    }

    static boolean isHomeGuardEnabled(Context ctx) {
        return ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_HOME_GUARD, true);
    }

    static void setHomeGuardEnabled(Context ctx, boolean enabled) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_HOME_GUARD, enabled).commit();
    }

    static boolean isWebUiEnabled(Context ctx) {
        return ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_WEB_UI, true);
    }

    static void setWebUiEnabled(Context ctx, boolean enabled) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_WEB_UI, enabled).commit();
    }

    static boolean isDebugModeEnabled(Context ctx) {
        return ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_DEBUG_MODE, true);
    }

    static void setDebugModeEnabled(Context ctx, boolean enabled) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_DEBUG_MODE, enabled).commit();
        Boot.setDebugEnabled(enabled);
    }

    static void allowOrigHomeOnce() {
        allowOrigHome = true;
    }

    static boolean isOrigHomeAllowed() {
        return allowOrigHome;
    }

    static void clearOrigHomeAllowed() {
        allowOrigHome = false;
    }

    static boolean isAutoEnterEnabled(Context ctx) {
        SharedPreferences sp = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        return sp.getBoolean(KEY_AUTO_ENTER, true);
    }

    static void setAutoEnterEnabled(Context ctx, boolean enabled) {
        SharedPreferences sp = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        sp.edit().putBoolean(KEY_AUTO_ENTER, enabled).commit();
    }

    static String getBootApp(Context ctx) {
        SharedPreferences sp = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        String pkg = sp.getString(KEY_BOOT_APP, "");
        return pkg == null ? "" : pkg.trim();
    }

    static void setBootApp(Context ctx, String pkg) {
        SharedPreferences sp = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        sp.edit().putString(KEY_BOOT_APP, pkg == null ? "" : pkg.trim()).commit();
    }

    static String describeTarget(Context ctx) {
        if (!isAutoEnterEnabled(ctx)) {
            return "已关闭（保持原桌面）";
        }
        String pkg = getBootApp(ctx);
        if (pkg.length() == 0) {
            return "简桌面";
        }
        String label = appLabel(ctx, pkg);
        if (label != null) {
            return label + "（" + pkg + "）";
        }
        return pkg + "（未安装，将回退到简桌面）";
    }

    static String appLabel(Context ctx, String pkg) {
        return AppCatalog.appLabel(ctx, pkg);
    }

    /**
     * 由 BootListener.onCreate() 调用。
     * 判断是否为本次开机首次拉起，若是则在后台等待系统就绪后拉起目标界面。
     */
    static void onBootListenerCreated(final Context ctx) {
        final Context app = ctx.getApplicationContext();
        final String bootId = readBootId();
        SharedPreferences sp = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        String lastBootId = sp.getString(KEY_LAST_BOOT_ID, "");

        if (bootId.length() > 0 && bootId.equals(lastBootId)) {
            Boot.log("开机直进：本次开机已执行过，跳过");
            return;
        }
        if (bootId.length() > 0) {
            sp.edit().putString(KEY_LAST_BOOT_ID, bootId).commit();
        }

        long uptimeMs = SystemClock.elapsedRealtime();
        if (uptimeMs > MAX_BOOT_UPTIME_MS) {
            Boot.log("开机直进：当前开机已 " + (uptimeMs / 1000) + "s，非冷启动，跳过切屏");
            return;
        }
        if (!isAutoEnterEnabled(app)) {
            Boot.log("开机直进：设置已关闭，保持原桌面");
            return;
        }

        Thread t = new Thread() {
            @Override
            public void run() {
                waitForBootCompleted();
                // 稍等原桌面完成它的开机首次 startHomeActivity，避免刚拉起就被盖住
                sleepQuietly(1000);
                String target = launchConfiguredTarget(app);
                Boot.log("开机直进：已拉起 " + target);

                // 防抢焦补刀：3 秒后再看一眼，如果仍被原桌面盖在前面，再补拉一次
                sleepQuietly(3000);
                String topPkg = topActivityPackage(app);
                if (ORIG_HOME.equals(topPkg)) {
                    Boot.log("开机直进：检测到原桌面仍在最前，补拉 " + target);
                    launchConfiguredTarget(app);
                }
            }
        };
        t.setName("nx-boot-launch");
        t.setDaemon(true);
        t.start();
    }

    private static void waitForBootCompleted() {
        for (int i = 0; i < 60; i++) {
            String v = Exec.exec("sh", "getprop sys.boot_completed", 3).out.trim();
            if ("1".equals(v)) {
                return;
            }
            sleepQuietly(500);
        }
    }

    private static String launchConfiguredTarget(Context ctx) {
        String pkg = getBootApp(ctx);
        if (pkg.length() > 0 && !pkg.equals(ctx.getPackageName())) {
            if (launchPackage(ctx, pkg)) {
                return pkg;
            }
            Boot.log("开机直进：启动 " + pkg + " 失败，回退到简桌面");
        }
        launchSelf(ctx);
        return ctx.getPackageName();
    }

    static void launchSelf(Context ctx) {
        // 按 Home 键后系统 stopAppSwitches() 会延迟普通后台 startActivity 5 秒；优先走 root am start 绕过延迟
        Exec.Result r = Exec.runArgv(
                IoUtils.rootPrelude() + "/system/bin/am start -n "
                        + ctx.getPackageName() + "/.MainActivity\nexit\n",
                5, Boot.CSU);
        if (r != null && r.exit == 0) {
            return;
        }
        try {
            Intent it = new Intent(ctx, MainActivity.class);
            it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
            ctx.startActivity(it);
        } catch (Exception e) {
            Boot.log("开机直进：启动简桌面异常 " + e.getMessage());
        }
    }

    static boolean launchPackage(Context ctx, String pkg) {
        try {
            PackageManager pm = ctx.getPackageManager();
            Intent it = pm.getLaunchIntentForPackage(pkg);
            if (it == null) {
                Intent home = new Intent(Intent.ACTION_MAIN);
                home.addCategory(Intent.CATEGORY_HOME);
                home.setPackage(pkg);
                List<ResolveInfo> ris = pm.queryIntentActivities(home, 0);
                if (!ris.isEmpty()) {
                    ResolveInfo ri = ris.get(0);
                    it = new Intent(Intent.ACTION_MAIN);
                    it.addCategory(Intent.CATEGORY_HOME);
                    it.setComponent(new ComponentName(ri.activityInfo.packageName, ri.activityInfo.name));
                }
            }
            if (it == null) {
                return false;
            }
            it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            ctx.startActivity(it);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    @SuppressWarnings("deprecation")
    static String topActivityPackage(Context ctx) {
        try {
            ActivityManager am = (ActivityManager) ctx.getSystemService(Context.ACTIVITY_SERVICE);
            if (am == null) return "";
            List<ActivityManager.RunningTaskInfo> tasks = am.getRunningTasks(1);
            if (tasks != null && !tasks.isEmpty() && tasks.get(0).topActivity != null) {
                return tasks.get(0).topActivity.getPackageName();
            }
        } catch (Exception ignored) {
        }
        return "";
    }

    /** 一键清理后台进程并统计释放的内存。 */
    static String cleanMemory(Context ctx) {
        long beforeKb = availableMemKb(ctx);
        int killed = 0;
        try {
            ActivityManager am = (ActivityManager) ctx.getSystemService(Context.ACTIVITY_SERVICE);
            if (am != null) {
                List<ActivityManager.RunningAppProcessInfo> procs = am.getRunningAppProcesses();
                if (procs != null) {
                    String self = ctx.getPackageName();
                    for (ActivityManager.RunningAppProcessInfo p : procs) {
                        if (p.pkgList == null) continue;
                        if (p.importance <= ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND) continue;
                        for (String pkg : p.pkgList) {
                            if (self.equals(pkg) || ORIG_HOME.equals(pkg) || "android".equals(pkg)) continue;
                            am.killBackgroundProcesses(pkg);
                            killed++;
                        }
                    }
                }
            }
        } catch (Exception ignored) {
        }
        // 若已有 root，补一次 am kill-all（带 BOOTCLASSPATH）
        Exec.runArgv(IoUtils.rootPrelude() + "/system/bin/am kill-all\nexit\n", 15, Boot.CSU);
        sleepQuietly(300);
        long afterKb = availableMemKb(ctx);
        long freedMb = Math.max(0L, (afterKb - beforeKb) / 1024L);
        long availMb = afterKb / 1024L;
        if (freedMb > 0) {
            return "已清理后台（" + killed + " 项），释放约 " + freedMb + " MB（当前可用 " + availMb + " MB）";
        }
        return "已清理后台（" + killed + " 项），当前可用内存约 " + availMb + " MB";
    }

    private static long availableMemKb(Context ctx) {
        try {
            ActivityManager am = (ActivityManager) ctx.getSystemService(Context.ACTIVITY_SERVICE);
            if (am != null) {
                ActivityManager.MemoryInfo mi = new ActivityManager.MemoryInfo();
                am.getMemoryInfo(mi);
                return mi.availMem / 1024L;
            }
        } catch (Exception ignored) {
        }
        return 0;
    }

    private static String readBootId() {
        return IoUtils.readText(new File("/proc/sys/kernel/random/boot_id")).trim();
    }

    private static void sleepQuietly(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException ignored) {
        }
    }
}
