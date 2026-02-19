package com.natexu.simplelauncher;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.text.TextUtils;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * 已安装应用目录与首页卡片持久化封装。
 * 统一桌面 UI、开机直进选择与网页管理台的应用列表查询，避免多处重复遍历与排序。
 */
final class AppCatalog {
    static final String KEY_TILES = "tiles";

    static final class AppItem {
        final String pkg;
        final String label;

        AppItem(String pkg, String label) {
            this.pkg = pkg;
            this.label = label;
        }
    }

    private AppCatalog() {}

    /** 查询所有可启动应用（排除简桌面自身和原桌面），按显示名忽略大小写排序。 */
    static List<AppItem> listLaunchableApps(Context ctx) {
        List<AppItem> items = new ArrayList<AppItem>();
        try {
            PackageManager pm = ctx.getPackageManager();
            Intent it = new Intent(Intent.ACTION_MAIN, null);
            it.addCategory(Intent.CATEGORY_LAUNCHER);
            List<ResolveInfo> ris = pm.queryIntentActivities(it, 0);
            String self = ctx.getPackageName();
            Set<String> seen = new LinkedHashSet<String>();
            for (ResolveInfo ri : ris) {
                if (ri.activityInfo == null) continue;
                String p = ri.activityInfo.packageName;
                if (p == null || p.equals(self) || p.equals(BootLauncher.ORIG_HOME) || !seen.add(p)) {
                    continue;
                }
                CharSequence raw = ri.loadLabel(pm);
                String label = (raw != null && raw.length() > 0) ? raw.toString().replace('\n', ' ') : p;
                items.add(new AppItem(p, label));
            }
            Collections.sort(items, new Comparator<AppItem>() {
                @Override
                public int compare(AppItem a, AppItem b) {
                    return a.label.compareToIgnoreCase(b.label);
                }
            });
        } catch (Exception ignored) {
        }
        return items;
    }

    static boolean isInstalled(Context ctx, String pkg) {
        try {
            ctx.getPackageManager().getApplicationInfo(pkg, 0);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    static String appLabel(Context ctx, String pkg) {
        try {
            PackageManager pm = ctx.getPackageManager();
            CharSequence l = pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0));
            return (l != null && l.length() > 0) ? l.toString() : pkg;
        } catch (Exception e) {
            return null;
        }
    }

    static List<String> loadTiles(Context ctx) {
        SharedPreferences sp = ctx.getSharedPreferences(BootLauncher.PREFS, Context.MODE_PRIVATE);
        String saved = sp.getString(KEY_TILES, "");
        List<String> out = new ArrayList<String>();
        if (saved != null && saved.length() > 0) {
            for (String p : saved.split(",")) {
                String trimmed = p.trim();
                if (trimmed.length() > 0 && !out.contains(trimmed)) {
                    out.add(trimmed);
                }
            }
        }
        return out;
    }

    static String loadTilesRaw(Context ctx) {
        SharedPreferences sp = ctx.getSharedPreferences(BootLauncher.PREFS, Context.MODE_PRIVATE);
        String saved = sp.getString(KEY_TILES, "");
        return saved == null ? "" : saved;
    }

    static void saveTiles(Context ctx, List<String> tiles) {
        saveTilesRaw(ctx, TextUtils.join(",", tiles));
    }

    static void saveTilesRaw(Context ctx, String csv) {
        SharedPreferences sp = ctx.getSharedPreferences(BootLauncher.PREFS, Context.MODE_PRIVATE);
        sp.edit().putString(KEY_TILES, csv == null ? "" : csv.trim()).commit();
    }
}
