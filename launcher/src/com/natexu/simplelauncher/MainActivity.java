package com.natexu.simplelauncher;

/*
 * Based on WushuangDesktop (无双桌面) from rescue-old-android-tv
 * Copyright (c) 2026 B站-锤无双 (rescue-old-android-tv) — MIT License
 * See launcher/THIRD_PARTY_NOTICES.md for the full license text.
 *
 * Modifications for Changhong 55U1 (LM7T / YunOS 3.0.2):
 *   - Inline status pill beside the title (adb / LAN IP / autostart) + status dialog (OK or MENU)
 *   - Pinned first tile for the stock launcher (com.yunos.tv.homeshell) using its own app icon
 *   - Minimum 2-row grid proportion so 1..4 tiles keep the original square card ratio
 *   - Background root chain & LAN control service startup (Boot / ControlService)
 */

import android.app.Activity;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.os.Handler;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.Locale;

public class MainActivity extends Activity {

    private static final int ID_STATUS = 0x7f0e0001;
    private static final int ID_FIRST_CARD = 0x7f0e0002;

    static final int COLOR_TEXT = 0xFF8FA3B8;
    static final int COLOR_BRIGHT = 0xFFDCE6F2;
    static final int COLOR_TITLE = 0xFF7B8A99;
    static final int COLOR_CLOCK = 0xFFF2F5F9;
    static final int COLOR_MUTED = 0xFF4A5866;
    static final int COLOR_ACCENT = 0xFF4C8DFF;
    static final int COLOR_OK = 0xFF3DDC84;
    static final int COLOR_BUSY = 0xFFF5B942;
    static final int COLOR_BAD = 0xFFFF6B6B;
    static final int COLOR_IDLE = 0xFF6C7A89;

    private static volatile MainActivity activeInstance;

    private float density;
    private LinearLayout gridBox;
    private final List<String> tiles = new ArrayList<String>();
    private final Handler handler = new Handler();
    private TextView clockView;
    private TextView dateView;
    private final SimpleDateFormat timeFmt = new SimpleDateFormat("HH:mm", Locale.CHINA);
    private final SimpleDateFormat dateFmt = new SimpleDateFormat("M月d日 EEEE", Locale.CHINA);

    // 标题旁状态胶囊：adb 状态由 refreshState() 在后台线程查询，查到前为 null
    private View statusDot;
    private TextView statusAdb;
    private TextView statusAuto;
    private Boolean adbRunning;
    private List<String> ips = Collections.emptyList();
    private boolean autoStart;

    private final Runnable clockTick = new Runnable() {
        @Override
        public void run() {
            updateClock();
            handler.postDelayed(this, 20000);
        }
    };

    static void notifyTilesChanged() {
        final MainActivity a = activeInstance;
        if (a != null) {
            a.postUi(new Runnable() {
                @Override
                public void run() {
                    a.loadTiles();
                    a.rebuildGrid();
                }
            });
        }
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        Boot.syncDebug(this);
        density = getResources().getDisplayMetrics().density;
        loadTiles();

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundResource(R.drawable.home_bg);
        root.setPadding(dp(44), dp(26), dp(44), dp(18));

        root.addView(buildHeader());

        gridBox = new LinearLayout(this);
        gridBox.setOrientation(LinearLayout.VERTICAL);
        gridBox.setLayoutParams(new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));
        root.addView(gridBox);

        TextView hint = new TextView(this);
        hint.setText("按遥控器 OK 打开应用 · 长按卡片可设开机启动或移除 · 点「＋」添加 · 菜单键看状态与设置");
        hint.setTextColor(COLOR_MUTED);
        hint.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        hint.setPadding(0, dp(6), 0, 0);
        root.addView(hint);

        setContentView(root);
        startService(new Intent(this, ControlService.class));
        rebuildGrid();
        handler.post(clockTick);
        // 桌面刚起时系统还在忙，稍等再启动提权链
        handler.postDelayed(new Runnable() {
            @Override
            public void run() {
                startBoot();
            }
        }, 3000);
    }

    @Override
    protected void onResume() {
        super.onResume();
        activeInstance = this;
        loadTiles();
        rebuildGrid();
        refreshState();
    }

    @Override
    protected void onPause() {
        if (activeInstance == this) {
            activeInstance = null;
        }
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        handler.removeCallbacksAndMessages(null);
        super.onDestroy();
    }

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        if (keyCode == KeyEvent.KEYCODE_MENU) {
            LauncherDialogs.showStatus(this, adbRunning, ips, autoStart);
            return true;
        }
        return super.onKeyDown(keyCode, event);
    }

    @Override
    public void onBackPressed() {
        // Home app: swallow BACK.
    }

    void postUi(final Runnable r) {
        handler.post(new Runnable() {
            @Override
            public void run() {
                if (!isFinishing()) {
                    r.run();
                }
            }
        });
    }

    List<String> currentIps() {
        return ips;
    }

    int dp(float v) {
        return (int) (v * density + 0.5f);
    }

    void persistAndRebuild() {
        AppCatalog.saveTiles(this, tiles);
        rebuildGrid();
    }

    void retryBoot() {
        adbRunning = null;
        Toast.makeText(this, "正在重新执行提权链…", Toast.LENGTH_SHORT).show();
        startBoot();
    }

    void doCleanMemory() {
        Toast.makeText(this, "正在清理后台…", Toast.LENGTH_SHORT).show();
        new Thread() {
            @Override
            public void run() {
                final String msg = BootLauncher.cleanMemory(getApplicationContext());
                postUi(new Runnable() {
                    @Override
                    public void run() {
                        Toast.makeText(MainActivity.this, msg, Toast.LENGTH_LONG).show();
                    }
                });
            }
        }.start();
    }

    private void startBoot() {
        Boot.startAsync(this, 1, new Boot.Done() {
            @Override
            public void onDone(String log) {
                refreshState();
            }
        });
        updateStatus();
    }

    private void updateClock() {
        Date now = new Date();
        if (clockView != null) {
            clockView.setText(timeFmt.format(now));
        }
        if (dateView != null) {
            dateView.setText(dateFmt.format(now));
        }
    }

    private View buildHeader() {
        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);

        TextView title = new TextView(this);
        title.setText("简桌面");
        title.setTextColor(COLOR_TITLE);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 22);
        header.addView(title);

        header.addView(buildStatusPill());

        View spacer = new View(this);
        spacer.setLayoutParams(new LinearLayout.LayoutParams(0, 0, 1f));
        header.addView(spacer);

        LinearLayout clockBox = new LinearLayout(this);
        clockBox.setOrientation(LinearLayout.VERTICAL);
        clockBox.setGravity(Gravity.END);

        Date now = new Date();
        clockView = new TextView(this);
        clockView.setTextColor(COLOR_CLOCK);
        clockView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 34);
        clockView.setText(timeFmt.format(now));
        clockBox.addView(clockView);

        dateView = new TextView(this);
        dateView.setText(dateFmt.format(now));
        dateView.setTextColor(COLOR_IDLE);
        dateView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        dateView.setGravity(Gravity.END);
        clockBox.addView(dateView);

        header.addView(clockBox);
        return header;
    }

    /** 标题右侧的状态胶囊：不占额外纵向高度，按确定（或菜单键）看详情与重试提权。 */
    private View buildStatusPill() {
        LinearLayout pill = new LinearLayout(this);
        pill.setId(ID_STATUS);
        pill.setOrientation(LinearLayout.HORIZONTAL);
        pill.setGravity(Gravity.CENTER_VERTICAL);
        pill.setPadding(dp(12), dp(6), dp(14), dp(6));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.leftMargin = dp(18);
        pill.setLayoutParams(lp);
        pill.setFocusable(true);
        pill.setClickable(true);
        pill.setNextFocusDownId(ID_FIRST_CARD);
        pill.setBackgroundResource(R.drawable.status_bg);
        pill.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                LauncherDialogs.showStatus(MainActivity.this, adbRunning, ips, autoStart);
            }
        });

        statusDot = new View(this);
        LinearLayout.LayoutParams dotLp = new LinearLayout.LayoutParams(dp(8), dp(8));
        dotLp.rightMargin = dp(8);
        statusDot.setLayoutParams(dotLp);
        pill.addView(statusDot);

        statusAdb = statusText();
        pill.addView(statusAdb);

        TextView sep = statusText();
        sep.setText("  ·  ");
        sep.setTextColor(COLOR_MUTED);
        pill.addView(sep);

        statusAuto = statusText();
        pill.addView(statusAuto);

        updateStatus();
        return pill;
    }

    private TextView statusText() {
        TextView t = new TextView(this);
        t.setTextColor(COLOR_TEXT);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        t.setSingleLine(true);
        return t;
    }

    /**
     * 查一次现状（adbd、网卡 IP、开机自启开关），放后台线程，回来再刷新状态胶囊。
     * 只在回到前台或提权链跑完时查，没有定时轮询。
     */
    private void refreshState() {
        new Thread() {
            @Override
            public void run() {
                final boolean adb = "running".equals(Exec.exec("sh", "getprop init.svc.adbd", 5).out.trim());
                final List<String> addrs = Status.ipv4();
                final boolean auto = Status.autoEnabled(MainActivity.this);
                postUi(new Runnable() {
                    @Override
                    public void run() {
                        adbRunning = adb;
                        ips = addrs;
                        autoStart = auto;
                        updateStatus();
                    }
                });
            }
        }.start();
    }

    private void updateStatus() {
        boolean pending = Boot.chainRunning() || !Boot.attempted();
        int dot;
        String s;
        int color = COLOR_TEXT;
        if (adbRunning == null) {
            dot = COLOR_IDLE;
            s = pending ? "adb 提权中…" : "adb 检查中…";
        } else if (adbRunning.booleanValue()) {
            dot = COLOR_OK;
            s = "adb " + (ips.isEmpty() ? "已开启" : Status.withPort(ips, "5555"));
            color = COLOR_BRIGHT;
        } else if (pending) {
            dot = COLOR_BUSY;
            s = "adb 提权中…";
        } else {
            dot = COLOR_BAD;
            s = "adb 未开启";
        }
        statusAdb.setText(s);
        statusAdb.setTextColor(color);
        GradientDrawable d = new GradientDrawable();
        d.setShape(GradientDrawable.OVAL);
        d.setColor(dot);
        statusDot.setBackground(d);
        statusAuto.setText(autoStart ? "自启已开" : "自启未开");
        statusAuto.setTextColor(autoStart ? COLOR_TEXT : COLOR_BUSY);
    }

    void rebuildGrid() {
        gridBox.removeAllViews();
        List<View> cards = new ArrayList<View>();
        if (AppCatalog.isInstalled(this, BootLauncher.ORIG_HOME)) {
            cards.add(buildOrigCard());
        }
        for (String pkg : tiles) {
            if (AppCatalog.isInstalled(this, pkg)) {
                cards.add(buildCard(pkg));
            }
        }
        cards.add(buildAddCard());

        int columns = 4;
        int rows = 0;
        for (int i = 0; i < cards.size(); i += columns) {
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setLayoutParams(new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));
            for (int j = 0; j < columns; j++) {
                int idx = i + j;
                if (idx < cards.size()) {
                    View c = cards.get(idx);
                    if (rows == 0) {
                        c.setNextFocusUpId(ID_STATUS);
                    }
                    row.addView(c);
                } else {
                    View spacer = new View(this);
                    LinearLayout.LayoutParams sp = new LinearLayout.LayoutParams(0,
                            LinearLayout.LayoutParams.MATCH_PARENT, 1f);
                    sp.setMargins(dp(8), dp(8), dp(8), dp(8));
                    spacer.setLayoutParams(sp);
                    row.addView(spacer);
                }
            }
            gridBox.addView(row);
            rows++;
        }
        // 卡片少于一行时补一个空占位行，保持两行布局一致的方卡比例，不被拉成整屏长条
        while (rows < 2) {
            View emptyRow = new View(this);
            emptyRow.setLayoutParams(new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));
            gridBox.addView(emptyRow);
            rows++;
        }

        final View first = cards.get(0);
        first.setId(ID_FIRST_CARD);
        first.post(new Runnable() {
            @Override
            public void run() {
                first.requestFocus();
            }
        });
    }

    private View buildCard(final String pkg) {
        LinearLayout card = baseCard();
        Drawable icon = null;
        CharSequence name = pkg;
        try {
            PackageManager pm = getPackageManager();
            ApplicationInfo ai = pm.getApplicationInfo(pkg, 0);
            CharSequence l = pm.getApplicationLabel(ai);
            if (l != null && l.length() > 0) {
                name = l;
            }
            icon = pm.getApplicationIcon(ai);
        } catch (Exception ignored) {
        }
        fillCard(card, icon, name);
        if (BootLauncher.isAutoEnterEnabled(this) && pkg.equals(BootLauncher.getBootApp(this))) {
            TextView badge = new TextView(this);
            badge.setText("开机启动");
            badge.setTextColor(COLOR_OK);
            badge.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
            LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT);
            bp.topMargin = dp(4);
            badge.setLayoutParams(bp);
            card.addView(badge);
        }

        card.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                launch(pkg);
            }
        });
        card.setOnLongClickListener(new View.OnLongClickListener() {
            @Override
            public boolean onLongClick(View v) {
                LauncherDialogs.showCardActions(MainActivity.this, tiles, pkg);
                return true;
            }
        });
        return card;
    }

    /** 「原桌面」卡片：厂商把开机桌面写死为原桌面且不可停用，固定留在第一格，沿用原桌面自己的图标。 */
    private View buildOrigCard() {
        LinearLayout card = baseCard();
        Drawable icon = null;
        try {
            icon = getPackageManager().getApplicationIcon(BootLauncher.ORIG_HOME);
        } catch (Exception ignored) {
        }
        fillCard(card, icon, "原桌面");
        card.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                BootLauncher.allowOrigHomeOnce();
                launch(BootLauncher.ORIG_HOME);
            }
        });
        return card;
    }

    private void fillCard(LinearLayout card, Drawable icon, CharSequence name) {
        ImageView iv = new ImageView(this);
        iv.setLayoutParams(new LinearLayout.LayoutParams(dp(64), dp(64)));
        iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
        if (icon != null) {
            iv.setImageDrawable(icon);
        } else {
            iv.setImageResource(android.R.drawable.ic_menu_manage);
        }
        TextView label = new TextView(this);
        label.setTextColor(COLOR_BRIGHT);
        label.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18);
        label.setMaxLines(2);
        label.setGravity(Gravity.CENTER);
        label.setText(name);
        LinearLayout.LayoutParams lpp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        lpp.topMargin = dp(12);
        label.setLayoutParams(lpp);
        card.addView(iv);
        card.addView(label);
    }

    private View buildAddCard() {
        LinearLayout card = baseCard();
        TextView plus = new TextView(this);
        plus.setText("＋");
        plus.setTextColor(COLOR_ACCENT);
        plus.setTextSize(TypedValue.COMPLEX_UNIT_SP, 42);
        plus.setGravity(Gravity.CENTER);
        TextView label = new TextView(this);
        label.setText("添加应用");
        label.setTextColor(COLOR_TEXT);
        label.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18);
        LinearLayout.LayoutParams lpp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        lpp.topMargin = dp(6);
        label.setLayoutParams(lpp);
        card.addView(plus);
        card.addView(label);
        card.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                LauncherDialogs.showAddApp(MainActivity.this, tiles);
            }
        });
        return card;
    }

    private LinearLayout baseCard() {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setGravity(Gravity.CENTER);
        card.setFocusable(true);
        card.setFocusableInTouchMode(true);
        card.setClickable(true);
        card.setBackgroundResource(R.drawable.card_bg);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.MATCH_PARENT, 1f);
        lp.setMargins(dp(8), dp(8), dp(8), dp(8));
        card.setLayoutParams(lp);
        card.setOnFocusChangeListener(new View.OnFocusChangeListener() {
            @Override
            public void onFocusChange(View v, boolean hasFocus) {
                v.animate().scaleX(hasFocus ? 1.04f : 1f)
                        .scaleY(hasFocus ? 1.04f : 1f)
                        .setDuration(120).start();
            }
        });
        return card;
    }

    private void launch(String pkg) {
        if (!BootLauncher.launchPackage(this, pkg)) {
            Toast.makeText(this, "启动失败：" + pkg, Toast.LENGTH_SHORT).show();
        }
    }

    private void loadTiles() {
        tiles.clear();
        tiles.addAll(AppCatalog.loadTiles(this));
    }
}
