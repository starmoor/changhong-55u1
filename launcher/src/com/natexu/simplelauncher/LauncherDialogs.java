package com.natexu.simplelauncher;

/*
 * Dialog flows extracted from MainActivity (originally based on WushuangDesktop / rescue-old-android-tv, MIT License).
 * See launcher/THIRD_PARTY_NOTICES.md for details.
 */

import android.app.AlertDialog;
import android.content.DialogInterface;
import android.content.Intent;
import android.graphics.Bitmap;
import android.net.Uri;
import android.provider.Settings;
import android.util.TypedValue;
import android.view.Gravity;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * 简桌面交互弹窗集合：状态详情、更多设置、手机扫码、开机启动选择、添加应用、卡片操作与卸载。
 */
final class LauncherDialogs {

    private static final class MenuEntry {
        final String label;
        final Runnable action;

        MenuEntry(String label, Runnable action) {
            this.label = label;
            this.action = action;
        }
    }

    private LauncherDialogs() {}

    static void showStatus(final MainActivity act, Boolean adbRunning, List<String> ips, boolean autoStart) {
        TextView t = new TextView(act);
        t.setText(Status.detail(act, adbRunning, ips, autoStart));
        t.setTextColor(MainActivity.COLOR_BRIGHT);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        t.setLineSpacing(act.dp(3), 1f);
        t.setPadding(act.dp(22), act.dp(10), act.dp(22), act.dp(8));
        ScrollView sc = new ScrollView(act);
        sc.addView(t);

        AlertDialog.Builder b = new AlertDialog.Builder(act, AlertDialog.THEME_HOLO_DARK);
        b.setTitle("简桌面状态");
        b.setView(sc);
        b.setPositiveButton("清理后台", new DialogInterface.OnClickListener() {
            @Override
            public void onClick(DialogInterface d, int i) {
                act.doCleanMemory();
            }
        });
        b.setNeutralButton("更多设置", new DialogInterface.OnClickListener() {
            @Override
            public void onClick(DialogInterface d, int i) {
                showMoreSettings(act);
            }
        });
        b.setNegativeButton("关闭", null);
        b.show();
    }

    static void showMoreSettings(final MainActivity act) {
        final boolean wakeEnter = BootLauncher.isWakeEnterEnabled(act);
        final boolean homeGuard = BootLauncher.isHomeGuardEnabled(act);
        final boolean webUi = BootLauncher.isWebUiEnabled(act);
        final boolean debugMode = BootLauncher.isDebugModeEnabled(act);

        List<MenuEntry> entries = new ArrayList<MenuEntry>();
        entries.add(new MenuEntry("手机扫码管理（网页管理台）", new Runnable() {
            @Override
            public void run() {
                showWebQr(act);
            }
        }));
        entries.add(new MenuEntry("打开 Wi-Fi 设置", new Runnable() {
            @Override
            public void run() {
                openSettingsAction(act, Settings.ACTION_WIFI_SETTINGS);
            }
        }));
        entries.add(new MenuEntry("打开系统设置", new Runnable() {
            @Override
            public void run() {
                openSettingsAction(act, Settings.ACTION_SETTINGS);
            }
        }));
        entries.add(new MenuEntry("开机启动设置（当前：" + BootLauncher.describeTarget(act) + "）", new Runnable() {
            @Override
            public void run() {
                showBootTarget(act);
            }
        }));
        entries.add(new MenuEntry("待机唤醒直进：" + toggleLabel(wakeEnter), new Runnable() {
            @Override
            public void run() {
                BootLauncher.setWakeEnterEnabled(act, !wakeEnter);
                toast(act, !wakeEnter ? "已开启待机唤醒直进" : "已关闭待机唤醒直进");
            }
        }));
        entries.add(new MenuEntry("Home 键接管：" + toggleLabel(homeGuard), new Runnable() {
            @Override
            public void run() {
                BootLauncher.setHomeGuardEnabled(act, !homeGuard);
                toast(act, !homeGuard ? "已开启 Home 键接管" : "已关闭 Home 键接管");
            }
        }));
        entries.add(new MenuEntry("网页管理台：" + toggleLabel(webUi), new Runnable() {
            @Override
            public void run() {
                BootLauncher.setWebUiEnabled(act, !webUi);
                ControlService.syncServerState(act);
                toast(act, !webUi ? "已开启网页管理台" : "已关闭网页管理台");
            }
        }));
        entries.add(new MenuEntry("调试模式（探针与日志）：" + toggleLabel(debugMode), new Runnable() {
            @Override
            public void run() {
                BootLauncher.setDebugModeEnabled(act, !debugMode);
                ControlService.syncServerState(act);
                toast(act, !debugMode ? "已开启调试模式（探针与日志）" : "已关闭调试模式（探针与日志）");
            }
        }));
        entries.add(new MenuEntry("重试提权", new Runnable() {
            @Override
            public void run() {
                act.retryBoot();
            }
        }));

        showMenu(act, "简桌面设置", entries, "关闭");
    }

    static void showWebQr(final MainActivity act) {
        if (!BootLauncher.isWebUiEnabled(act)) {
            toast(act, "网页管理台已关闭，请先开启");
            return;
        }
        List<String> ips = act.currentIps();
        if (ips.isEmpty()) {
            toast(act, "尚未获取到电视局域网 IP");
            return;
        }
        String url = "http://" + ips.get(0) + ":" + ControlService.PORT + "/";
        LinearLayout box = new LinearLayout(act);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setGravity(Gravity.CENTER_HORIZONTAL);
        box.setPadding(act.dp(24), act.dp(16), act.dp(24), act.dp(12));

        final Bitmap bmp = QrCode.renderBitmap(url, act.dp(240));
        final ImageView iv = bmp != null ? new ImageView(act) : null;
        if (iv != null) {
            iv.setImageBitmap(bmp);
            iv.setLayoutParams(new LinearLayout.LayoutParams(act.dp(240), act.dp(240)));
            box.addView(iv);
        }
        TextView tv = new TextView(act);
        tv.setText("手机连同一 Wi-Fi 扫码直接打开：\n" + url);
        tv.setTextColor(MainActivity.COLOR_BRIGHT);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        tv.setGravity(Gravity.CENTER);
        tv.setPadding(0, act.dp(12), 0, 0);
        box.addView(tv);

        AlertDialog dialog = new AlertDialog.Builder(act, AlertDialog.THEME_HOLO_DARK)
                .setTitle("手机扫码管理")
                .setView(box)
                .setNegativeButton("关闭", null)
                .create();
        dialog.setOnDismissListener(new DialogInterface.OnDismissListener() {
            @Override
            public void onDismiss(DialogInterface d) {
                if (iv != null) iv.setImageDrawable(null);
                if (bmp != null && !bmp.isRecycled()) bmp.recycle();
            }
        });
        dialog.show();
    }

    static void showBootTarget(final MainActivity act) {
        final boolean autoEnter = BootLauncher.isAutoEnterEnabled(act);
        final String curPkg = BootLauncher.getBootApp(act);
        List<MenuEntry> entries = new ArrayList<MenuEntry>();

        entries.add(new MenuEntry((autoEnter && curPkg.length() == 0 ? "✓ " : "   ") + "开机进入简桌面", new Runnable() {
            @Override
            public void run() {
                BootLauncher.setAutoEnterEnabled(act, true);
                BootLauncher.setBootApp(act, "");
                toast(act, "开机将直接进入简桌面");
                act.rebuildGrid();
            }
        }));

        for (final AppCatalog.AppItem app : AppCatalog.listLaunchableApps(act)) {
            boolean selected = autoEnter && app.pkg.equals(curPkg);
            entries.add(new MenuEntry((selected ? "✓ " : "   ") + app.label, new Runnable() {
                @Override
                public void run() {
                    BootLauncher.setAutoEnterEnabled(act, true);
                    BootLauncher.setBootApp(act, app.pkg);
                    toast(act, "开机将直接进入「" + app.label + "」");
                    act.rebuildGrid();
                }
            }));
        }

        entries.add(new MenuEntry((!autoEnter ? "✓ " : "   ") + "关闭开机直进（保持原桌面）", new Runnable() {
            @Override
            public void run() {
                BootLauncher.setAutoEnterEnabled(act, false);
                toast(act, "已关闭开机直进");
                act.rebuildGrid();
            }
        }));

        showMenu(act, "开机启动设置", entries, "取消");
    }

    static void showAddApp(final MainActivity act, final List<String> tiles) {
        List<MenuEntry> entries = new ArrayList<MenuEntry>();
        for (final AppCatalog.AppItem app : AppCatalog.listLaunchableApps(act)) {
            if (tiles.contains(app.pkg)) continue;
            entries.add(new MenuEntry(app.label, new Runnable() {
                @Override
                public void run() {
                    if (!tiles.contains(app.pkg)) {
                        tiles.add(app.pkg);
                        act.persistAndRebuild();
                    }
                }
            }));
        }
        if (entries.isEmpty()) {
            toast(act, "没有可添加的应用了");
            return;
        }
        showMenu(act, "添加应用到首页", entries, "取消");
    }

    static void showCardActions(final MainActivity act, final List<String> tiles, final String pkg) {
        final String name = AppCatalog.appLabel(act, pkg);
        final String display = name != null ? name : pkg;
        final boolean isBoot = BootLauncher.isAutoEnterEnabled(act) && pkg.equals(BootLauncher.getBootApp(act));
        final int idx = tiles.indexOf(pkg);

        List<MenuEntry> entries = new ArrayList<MenuEntry>();
        entries.add(new MenuEntry(isBoot ? "取消开机启动（改为进简桌面）" : "设为开机启动", new Runnable() {
            @Override
            public void run() {
                if (isBoot) {
                    BootLauncher.setBootApp(act, "");
                    toast(act, "已取消，开机将直接进入简桌面");
                } else {
                    BootLauncher.setAutoEnterEnabled(act, true);
                    BootLauncher.setBootApp(act, pkg);
                    toast(act, "开机将直接进入「" + display + "」");
                }
                act.rebuildGrid();
            }
        }));
        if (idx > 0) {
            entries.add(new MenuEntry("向前移动", new Runnable() {
                @Override
                public void run() {
                    Collections.swap(tiles, idx, idx - 1);
                    act.persistAndRebuild();
                }
            }));
        }
        if (idx >= 0 && idx < tiles.size() - 1) {
            entries.add(new MenuEntry("向后移动", new Runnable() {
                @Override
                public void run() {
                    Collections.swap(tiles, idx, idx + 1);
                    act.persistAndRebuild();
                }
            }));
        }
        entries.add(new MenuEntry("从首页移除", new Runnable() {
            @Override
            public void run() {
                askRemove(act, tiles, pkg, display);
            }
        }));
        entries.add(new MenuEntry("卸载应用", new Runnable() {
            @Override
            public void run() {
                askUninstall(act, tiles, pkg, display);
            }
        }));

        showMenu(act, display, entries, "取消");
    }

    private static void askRemove(final MainActivity act, final List<String> tiles, final String pkg, final String display) {
        AlertDialog.Builder b = new AlertDialog.Builder(act, AlertDialog.THEME_HOLO_DARK);
        b.setTitle("从首页移除");
        b.setMessage("「" + display + "」要从首页移除吗？（不会卸载）");
        b.setPositiveButton("移除", new DialogInterface.OnClickListener() {
            @Override
            public void onClick(DialogInterface d, int i) {
                tiles.remove(pkg);
                if (pkg.equals(BootLauncher.getBootApp(act))) {
                    BootLauncher.setBootApp(act, "");
                }
                act.persistAndRebuild();
            }
        });
        b.setNegativeButton("取消", null);
        b.show();
    }

    private static void askUninstall(final MainActivity act, final List<String> tiles, final String pkg, final String display) {
        AlertDialog.Builder b = new AlertDialog.Builder(act, AlertDialog.THEME_HOLO_DARK);
        b.setTitle("卸载应用");
        b.setMessage("确定要卸载「" + display + "」吗？（" + pkg + "）");
        b.setPositiveButton("卸载", new DialogInterface.OnClickListener() {
            @Override
            public void onClick(DialogInterface d, int i) {
                toast(act, "正在卸载「" + display + "」…");
                new Thread() {
                    @Override
                    public void run() {
                        Exec.Result r = Exec.runArgv(
                                IoUtils.rootPrelude() + "/system/bin/pm uninstall " + pkg + "\nexit\n",
                                60, Boot.CSU);
                        final boolean ok = r != null && r.out.contains("Success") && !r.timedOut;
                        act.postUi(new Runnable() {
                            @Override
                            public void run() {
                                if (ok) {
                                    tiles.remove(pkg);
                                    if (pkg.equals(BootLauncher.getBootApp(act))) {
                                        BootLauncher.setBootApp(act, "");
                                    }
                                    act.persistAndRebuild();
                                    toast(act, "已静默卸载「" + display + "」");
                                } else {
                                    try {
                                        Intent it = new Intent(Intent.ACTION_DELETE, Uri.parse("package:" + pkg));
                                        it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                                        act.startActivity(it);
                                    } catch (Exception e) {
                                        toast(act, "卸载失败");
                                    }
                                }
                            }
                        });
                    }
                }.start();
            }
        });
        b.setNegativeButton("取消", null);
        b.show();
    }

    private static void openSettingsAction(MainActivity act, String action) {
        try {
            Intent it = new Intent(action);
            it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            act.startActivity(it);
        } catch (Exception e) {
            if (!Settings.ACTION_SETTINGS.equals(action)) {
                openSettingsAction(act, Settings.ACTION_SETTINGS);
            } else {
                toast(act, "无法打开系统设置");
            }
        }
    }

    private static void showMenu(MainActivity act, String title, final List<MenuEntry> entries, String negativeLabel) {
        String[] labels = new String[entries.size()];
        for (int i = 0; i < entries.size(); i++) {
            labels[i] = entries.get(i).label;
        }
        AlertDialog.Builder b = new AlertDialog.Builder(act, AlertDialog.THEME_HOLO_DARK);
        b.setTitle(title);
        b.setItems(labels, new DialogInterface.OnClickListener() {
            @Override
            public void onClick(DialogInterface d, int which) {
                if (which >= 0 && which < entries.size()) {
                    entries.get(which).action.run();
                }
            }
        });
        b.setNegativeButton(negativeLabel, null);
        b.show();
    }

    private static String toggleLabel(boolean on) {
        return on ? "已开（点击关闭）" : "已关（点击开启）";
    }

    private static void toast(MainActivity act, String msg) {
        Toast.makeText(act, msg, Toast.LENGTH_SHORT).show();
    }
}
