package com.natexu.simplelauncher;

import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.net.Uri;
import android.os.IBinder;

import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.NetworkInterface;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URLDecoder;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 简桌面的局域网 HTTP 服务（:8765，仅限家庭局域网使用，免令牌）：
 *   网页管理台（由「网页管理台」开关控制）：
 *     GET  /                网页管理台
 *     GET  /info            设备状态摘要
 *     GET  /apps            应用列表与开机直进设置
 *     GET/POST /tiles       读写首页应用卡片
 *     POST /bootapp?pkg=    设置开机直进目标
 *     POST /clean           一键清理后台内存
 *     POST /key?code=       发送遥控器按键
 *     POST /install?name=   上传 APK 静默安装
 *   调试探针（由「调试模式（探针与日志）」开关控制）：
 *     GET  /probe           重跑提权链（拉起 adbd）
 *     POST /bootscript      执行开机脚本（files/boot.sh，满能力 root）
 *     POST /cmd             执行 shell 命令（头 X-Runner=auto|sh|root，X-Timeout=秒）
 *     POST /run?argv=       执行任意 argv（\u0001 分隔、URL 编码）
 *     PUT/POST /put?path=   写入文件
 *     GET  /raw?path=       读取文件
 *     POST /stop            停止服务
 * 当「网页管理台」与「调试模式」均关闭时，自动关闭 :8765 监听端口。
 */
public class ControlService extends Service {
    static final int PORT = 8765;
    static final int MAX_BODY = 64 * 1024 * 1024;
    private static final int MAX_HEADER_LINE = 16 * 1024;
    private static final int WORKER_THREADS = 6;
    private static final long WATCH_INTERVAL_MS = 30000;
    private static final String DENY_DEBUG =
            "403 调试模式已关闭（在电视上：简桌面 → 更多设置 → 开启调试模式）\n";

    static volatile boolean running = false;
    static volatile String lastError = "";
    private static volatile ControlService instance;

    private ServerSocket server;
    private ExecutorService workers;
    private BroadcastReceiver screenReceiver;
    private Thread watchThread;
    private Thread homeGuardThread;

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        Boot.syncDebug(this);
        instance = this;
        syncServerState(this);
        startWatchdog(getApplicationContext());
        startHomeGuard(getApplicationContext());
        registerScreenReceiver();
        return START_STICKY;
    }

    @Override
    public void onDestroy() {
        if (screenReceiver != null) {
            try {
                unregisterReceiver(screenReceiver);
            } catch (Exception ignored) {
            }
            screenReceiver = null;
        }
        stopBackgroundLoops();
        stopServer();
        instance = null;
        super.onDestroy();
    }

    /** 按「网页管理台」和「调试模式」开关动态启停 :8765 监听。 */
    static void syncServerState(Context ctx) {
        if (ctx == null) return;
        boolean need = BootLauncher.isWebUiEnabled(ctx) || BootLauncher.isDebugModeEnabled(ctx);
        ControlService s = instance;
        if (s == null) {
            if (need) {
                try {
                    ctx.startService(new Intent(ctx, ControlService.class));
                } catch (Exception ignored) {
                }
            }
            return;
        }
        if (need) {
            s.startServer();
        } else {
            s.stopServer();
        }
    }

    /** "接口名 IP" 列表。 */
    static List<String> addresses() {
        List<String> out = new ArrayList<String>();
        try {
            for (NetworkInterface ni : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if (ni.isLoopback() || !ni.isUp()) continue;
                for (InetAddress ia : Collections.list(ni.getInetAddresses())) {
                    if (ia instanceof Inet4Address && !ia.isLoopbackAddress()) {
                        out.add(ni.getName() + " " + ia.getHostAddress());
                    }
                }
            }
        } catch (Exception ignored) {
        }
        return out;
    }

    private synchronized void registerScreenReceiver() {
        if (screenReceiver != null) return;
        screenReceiver = new BroadcastReceiver() {
            @Override
            public void onReceive(Context context, Intent intent) {
                String action = intent == null ? null : intent.getAction();
                if (Intent.ACTION_SCREEN_OFF.equals(action)) {
                    BootLauncher.onScreenOff();
                } else if (Intent.ACTION_SCREEN_ON.equals(action)) {
                    BootLauncher.onScreenOn(context);
                }
            }
        };
        IntentFilter f = new IntentFilter();
        f.addAction(Intent.ACTION_SCREEN_OFF);
        f.addAction(Intent.ACTION_SCREEN_ON);
        registerReceiver(screenReceiver, f);
    }

    /**
     * 轻量 Home 键接管：每 800ms 做一次轻量 Binder 查询，若前台从非原桌面切回原桌面且非用户主动点「原桌面」卡片，
     * 立即拉回简桌面。关闭开关时自动进入 2s 休眠。
     */
    private synchronized void startHomeGuard(final Context ctx) {
        if (homeGuardThread != null && homeGuardThread.isAlive()) return;
        homeGuardThread = new Thread() {
            @Override
            public void run() {
                String lastTop = "";
                while (!isInterrupted()) {
                    try {
                        if (!BootLauncher.isHomeGuardEnabled(ctx)) {
                            lastTop = "";
                            Thread.sleep(2000);
                            continue;
                        }
                        String top = BootLauncher.topActivityPackage(ctx);
                        if (top.length() > 0 && !top.equals(lastTop)) {
                            if (BootLauncher.ORIG_HOME.equals(top)) {
                                if (!BootLauncher.isOrigHomeAllowed() && lastTop.length() > 0) {
                                    BootLauncher.launchSelf(ctx);
                                }
                            } else {
                                BootLauncher.clearOrigHomeAllowed();
                            }
                            lastTop = top;
                        }
                        Thread.sleep(800);
                    } catch (InterruptedException e) {
                        return;
                    } catch (Throwable ignored) {
                        try {
                            Thread.sleep(2000);
                        } catch (InterruptedException e) {
                            return;
                        }
                    }
                }
            }
        };
        homeGuardThread.setDaemon(true);
        homeGuardThread.setName("nx-home-guard");
        homeGuardThread.start();
    }

    /** 看门狗：每 30 秒检查 adbd 是否存活，异常退出时自动重跑提权链恢复。 */
    private synchronized void startWatchdog(final Context ctx) {
        if (watchThread != null && watchThread.isAlive()) return;
        watchThread = new Thread() {
            @Override
            public void run() {
                while (!isInterrupted()) {
                    try {
                        Thread.sleep(WATCH_INTERVAL_MS);
                    } catch (InterruptedException e) {
                        return;
                    }
                    try {
                        Exec.Result r = Exec.exec("sh", "getprop init.svc.adbd", 10);
                        String state = r.out.trim();
                        if (!"running".equals(state) && Boot.startAsync(ctx, 1, null)) {
                            Boot.log("看门狗：adbd 状态=" + (state.length() > 0 ? state : "未知") + "，重跑提权链");
                        }
                    } catch (Throwable e) {
                        Boot.log("看门狗异常: " + Exec.stack(e));
                    }
                }
            }
        };
        watchThread.setDaemon(true);
        watchThread.setName("nx-watch");
        watchThread.start();
    }

    private synchronized void stopBackgroundLoops() {
        if (watchThread != null) {
            watchThread.interrupt();
            watchThread = null;
        }
        if (homeGuardThread != null) {
            homeGuardThread.interrupt();
            homeGuardThread = null;
        }
    }

    private synchronized void startServer() {
        if (running) return;
        instance = this;
        try {
            server = new ServerSocket();
            server.setReuseAddress(true);
            server.bind(new InetSocketAddress(PORT));
            workers = Executors.newFixedThreadPool(WORKER_THREADS);
            running = true;
            lastError = "";
            Thread t = new Thread() {
                @Override
                public void run() {
                    acceptLoop();
                }
            };
            t.setDaemon(true);
            t.setName("nx-http-accept");
            t.start();
        } catch (Exception e) {
            running = false;
            lastError = e.toString();
            IoUtils.closeQuietly(server);
            server = null;
            if (workers != null) {
                workers.shutdownNow();
                workers = null;
            }
        }
        Boot.log("控制服务 :8765 " + (running ? "运行中" : lastError));
    }

    private synchronized void stopServer() {
        running = false;
        IoUtils.closeQuietly(server);
        server = null;
        if (workers != null) {
            workers.shutdownNow();
            workers = null;
        }
    }

    private void acceptLoop() {
        while (running) {
            try {
                final Socket s = server.accept();
                ExecutorService pool = workers;
                if (pool == null || pool.isShutdown()) {
                    IoUtils.closeQuietly(s);
                    break;
                }
                pool.execute(new Runnable() {
                    @Override
                    public void run() {
                        handle(s);
                    }
                });
            } catch (Exception e) {
                if (!running) break;
                lastError = e.toString();
            }
        }
    }

    private void handle(Socket socket) {
        try {
            socket.setSoTimeout(30000);
            InputStream in = socket.getInputStream();
            OutputStream out = socket.getOutputStream();

            String reqLine = readLine(in);
            if (reqLine == null) return;
            String[] parts = reqLine.split(" ");
            String method = parts.length > 0 ? parts[0] : "GET";
            String target = parts.length > 1 ? parts[1] : "/";

            Map<String, String> headers = new LinkedHashMap<String, String>();
            String line;
            while ((line = readLine(in)) != null && line.length() > 0) {
                int i = line.indexOf(':');
                if (i > 0) {
                    headers.put(line.substring(0, i).trim().toLowerCase(Locale.US), line.substring(i + 1).trim());
                }
            }

            byte[] body = new byte[0];
            String cl = headers.get("content-length");
            if (cl != null) {
                long n;
                try {
                    n = Long.parseLong(cl.trim());
                } catch (NumberFormatException e) {
                    text(out, 400, "无效 Content-Length\n");
                    return;
                }
                if (n < 0) {
                    text(out, 400, "无效 Content-Length\n");
                    return;
                }
                if (n > MAX_BODY) {
                    text(out, 413, "请求体超过上限（64MB）\n");
                    return;
                }
                if (n > 0) {
                    body = readFully(in, (int) n);
                }
            }

            String path = target;
            String query = "";
            int q = target.indexOf('?');
            if (q >= 0) {
                path = target.substring(0, q);
                query = target.substring(q + 1);
            }
            route(method, path, parseQuery(query), headers, body, out);
        } catch (Exception e) {
            Boot.log("HTTP 处理异常: " + e);
        } finally {
            IoUtils.closeQuietly(socket);
        }
    }

    private void route(String method, String path, Map<String, String> params,
                       Map<String, String> headers, byte[] body, OutputStream out) throws IOException {
        boolean webUiOn = BootLauncher.isWebUiEnabled(this);
        boolean debugOn = BootLauncher.isDebugModeEnabled(this);

        if ("GET".equals(method) && "/".equals(path)) {
            if (webUiOn) serveWebUi(out);
            else if (debugOn) text(out, 200, infoText(true));
            else text(out, 403, "网页管理台已关闭\n");
            return;
        }
        if ("GET".equals(method) && "/info".equals(path)) {
            text(out, 200, infoText(debugOn));
            return;
        }
        if ((webUiOn || debugOn) && "POST".equals(method) && "/install".equals(path)) {
            text(out, 200, install(params.get("name"), body));
            return;
        }

        // —— 网页管理台接口 ——
        if (webUiOn && handleWebUiRoute(method, path, params, body, out)) {
            return;
        }

        // —— 调试探针接口 ——
        if (handleDebugRoute(method, path, params, headers, body, debugOn, out)) {
            return;
        }

        text(out, 404, "404\n");
    }

    private boolean handleWebUiRoute(String method, String path, Map<String, String> params,
                                     byte[] body, OutputStream out) throws IOException {
        if ("POST".equals(method) && "/clean".equals(path)) {
            text(out, 200, BootLauncher.cleanMemory(getApplicationContext()) + "\n");
            return true;
        }
        if ("POST".equals(method) && "/key".equals(path)) {
            String code = params.get("code");
            if (code == null || !code.matches("\\d{1,3}")) {
                text(out, 400, "无效按键码\n");
            } else {
                Exec.runArgv(IoUtils.rootPrelude() + "/system/bin/input keyevent " + code + "\nexit\n", 10, Boot.CSU);
                text(out, 200, "ok\n");
            }
            return true;
        }
        if ("GET".equals(method) && "/apps".equals(path)) {
            text(out, 200, listAppsText());
            return true;
        }
        if ("GET".equals(method) && "/tiles".equals(path)) {
            text(out, 200, AppCatalog.loadTilesRaw(this) + "\n");
            return true;
        }
        if ("POST".equals(method) && "/tiles".equals(path)) {
            AppCatalog.saveTilesRaw(this, new String(body, "UTF-8"));
            MainActivity.notifyTilesChanged();
            text(out, 200, "ok\n");
            return true;
        }
        if ("POST".equals(method) && "/bootapp".equals(path)) {
            String pkg = params.get("pkg");
            if ("__off__".equals(pkg)) {
                BootLauncher.setAutoEnterEnabled(this, false);
                text(out, 200, "已关闭开机直进\n");
            } else {
                BootLauncher.setAutoEnterEnabled(this, true);
                BootLauncher.setBootApp(this, pkg == null ? "" : pkg);
                text(out, 200, "已保存：" + BootLauncher.describeTarget(this) + "\n");
            }
            return true;
        }
        return false;
    }

    private boolean handleDebugRoute(String method, String path, Map<String, String> params,
                                     Map<String, String> headers, byte[] body, boolean debugOn,
                                     OutputStream out) throws IOException {
        boolean isDebugEndpoint = ("GET".equals(method) && ("/probe".equals(path) || "/raw".equals(path)))
                || ("POST".equals(method) && ("/bootscript".equals(path) || "/cmd".equals(path)
                || "/run".equals(path) || "/put".equals(path) || "/stop".equals(path)))
                || ("PUT".equals(method) && "/put".equals(path));
        if (!isDebugEndpoint) return false;
        if (!debugOn) {
            text(out, 403, DENY_DEBUG);
            return true;
        }
        if ("/probe".equals(path)) {
            text(out, 200, Boot.go(getApplicationContext(), getFilesDir()));
        } else if ("/bootscript".equals(path)) {
            text(out, 200, BootScript.run(getFilesDir()));
        } else if ("/cmd".equals(path)) {
            String runner = headers.get("x-runner");
            if (runner == null || "auto".equals(runner)) runner = "sh";
            long timeout = timeoutOf(headers);
            String script = new String(body, "UTF-8");
            Exec.Result r = "root".equals(runner)
                    ? Exec.runArgv(IoUtils.rootPrelude() + script + "\nexit\n", timeout, Boot.CSU)
                    : Exec.exec("sh", script, timeout);
            text(out, 200, format(r, runner));
        } else if ("/run".equals(path)) {
            String argv = params.get("argv");
            if (argv == null || argv.length() == 0) {
                text(out, 400, "缺 argv 参数（\\u0001 分隔，URL 编码）\n");
            } else {
                Exec.Result r = NativeRunner.run(argv, body.length > 0 ? new String(body, "UTF-8") : null, timeoutOf(headers));
                if (r == null) r = new Exec.Result();
                text(out, 200, format(r, "native"));
            }
        } else if ("/put".equals(path)) {
            text(out, 200, putFile(params.get("path"), body));
        } else if ("/raw".equals(path)) {
            raw(out, params.get("path"));
        } else if ("/stop".equals(path)) {
            text(out, 200, "stopping\n");
            stopSelf();
        }
        return true;
    }

    private String infoText(boolean debugOn) {
        StringBuilder sb = new StringBuilder();
        sb.append("简桌面服务\n");
        sb.append("内存: ").append(Status.memorySummary(this)).append('\n');
        sb.append("服务: ").append(running ? "运行中 :" + PORT : "未启动 " + lastError).append('\n');
        sb.append("调试模式: ").append(debugOn ? "已开" : "已关").append('\n');
        for (String a : addresses()) sb.append("地址: ").append(a).append('\n');
        if (debugOn) {
            for (String m : readMacs()) sb.append("MAC: ").append(m).append('\n');
            sb.append("— 最近一次提权链 —\n").append(IoUtils.readText(new File(getFilesDir(), "boot.log")));
            if (BootScript.file(getFilesDir()).isFile()) {
                sb.append("— 开机脚本 ").append(BootScript.file(getFilesDir())).append(" —\n");
                sb.append(BootScript.readTail(new File(getFilesDir(), "boot.sh.log")));
            }
        }
        return sb.toString();
    }

    private static List<String> readMacs() {
        List<String> ml = new ArrayList<String>();
        try {
            for (NetworkInterface ni : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                byte[] mac = ni.getHardwareAddress();
                if (mac == null || mac.length == 0) continue;
                StringBuilder m = new StringBuilder();
                for (int i = 0; i < mac.length; i++) {
                    if (i > 0) m.append(':');
                    m.append(String.format(Locale.US, "%02x", (Object) mac[i]));
                }
                ml.add(m.toString());
            }
        } catch (Exception ignored) {
        }
        return ml;
    }

    private static long timeoutOf(Map<String, String> headers) {
        long timeout = 60;
        try {
            timeout = Long.parseLong(headers.get("x-timeout"));
        } catch (Exception ignored) {
        }
        return Math.max(5, Math.min(900, timeout));
    }

    private static String format(Exec.Result r, String via) {
        if (r == null) return "[执行器不可用]\n";
        return r.out
                + (r.timedOut ? "\n[超时，已终止]\n" : "")
                + (r.error != null ? "[异常] " + r.error + "\n" : "")
                + "[exit=" + r.exit + " via=" + via + "]\n";
    }

    /**
     * 存到本应用私有目录再安装：/sdcard 冷启动后可能未挂载，而 /data/data 下各层目录设为 755/644 后
     * pm 和 system_server 均可读取。优先 root 静默安装，失败时回退到系统安装界面。
     */
    private String install(String name, byte[] body) {
        String base = (name == null) ? "" : new File(name).getName();
        base = base.replaceAll("[^A-Za-z0-9._-]", "_").replace("..", "_");
        if (base.length() == 0 || base.startsWith(".")) base = "upload.apk";
        if (!base.toLowerCase(Locale.US).endsWith(".apk")) base = base + ".apk";
        try {
            File dir = new File(getFilesDir(), "nx");
            dir.mkdirs();
            File f = new File(dir, base);
            IoUtils.writeBytes(f, body, false);
            Exec.exec("sh", "chmod 755 " + dir + "; chmod 644 " + f, 10);
            Exec.Result r = Exec.runArgv(IoUtils.rootPrelude() + "/system/bin/pm install -r " + f + "\nexit\n", 600, Boot.CSU);
            String pm = r.out.trim();
            if (pm.contains("Success") && !r.timedOut) {
                f.delete();
                return "已静默安装 " + f + "（" + body.length + " 字节）\n" + pm + "\n";
            }
            Intent it = new Intent(Intent.ACTION_INSTALL_PACKAGE);
            it.setDataAndType(Uri.fromFile(f), "application/vnd.android.package-archive");
            it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(it);
            return "pm 没装成（csu 不是 root？降级？签名不一致？），已改为弹出系统安装界面，请在电视上点「安装」\n"
                    + (r.error != null ? r.error + "\n" : "") + pm + "\n";
        } catch (Exception e) {
            return "推送失败: " + e + "\n";
        }
    }

    private String putFile(String path, byte[] body) {
        if (path == null || !path.startsWith("/")) return "path 必须是绝对路径\n";
        try {
            File f = new File(path);
            File d = f.getParentFile();
            if (d != null && !d.exists() && !d.mkdirs()) return "建不了目录: " + d + "\n";
            IoUtils.writeBytes(f, body, false);
            return "写入 " + body.length + " 字节 -> " + path + "\n";
        } catch (Exception e) {
            return "写入失败: " + e + "\n";
        }
    }

    private void raw(OutputStream out, String path) throws IOException {
        File f = new File(path == null ? "" : path);
        if (path == null || !path.startsWith("/") || !f.isFile() || !f.canRead()) {
            text(out, 404, "读不了: " + path + "\n");
            return;
        }
        long len = f.length();
        // /proc、/sys 这类虚拟文件 length()==0，只能读到 EOF 为止，不报 Content-Length
        boolean known = len > 0;
        byte[] head = ((known ? "HTTP/1.1 200 OK\r\n" : "HTTP/1.0 200 OK\r\n")
                + "Content-Type: application/octet-stream\r\n"
                + (known ? "Content-Length: " + len + "\r\n" : "")
                + "Connection: close\r\n\r\n").getBytes("UTF-8");
        out.write(head);
        FileInputStream in = new FileInputStream(f);
        try {
            byte[] b = new byte[65536];
            int n;
            while ((n = in.read(b)) > 0) out.write(b, 0, n);
            out.flush();
        } finally {
            IoUtils.closeQuietly(in);
        }
    }

    private void serveWebUi(OutputStream out) throws IOException {
        try {
            byte[] b = IoUtils.readAsset(this, "web.html");
            String head = "HTTP/1.1 200 OK"
                    + "\r\nContent-Type: text/html; charset=utf-8"
                    + "\r\nContent-Length: " + b.length
                    + "\r\nConnection: close\r\n\r\n";
            out.write(head.getBytes("UTF-8"));
            out.write(b);
            out.flush();
        } catch (Exception e) {
            text(out, 500, "web.html 读取失败: " + e + "\n");
        }
    }

    private String listAppsText() {
        StringBuilder sb = new StringBuilder();
        if (!BootLauncher.isAutoEnterEnabled(this)) sb.append("__off__\n");
        else sb.append(BootLauncher.getBootApp(this)).append('\n');
        for (AppCatalog.AppItem app : AppCatalog.listLaunchableApps(this)) {
            sb.append(app.pkg).append('\t').append(app.label).append('\n');
        }
        return sb.toString();
    }

    private void text(OutputStream out, int code, String body) throws IOException {
        byte[] b = body.getBytes("UTF-8");
        String head = "HTTP/1.1 " + code + " " + (code == 200 ? "OK" : "Err")
                + "\r\nContent-Type: text/plain; charset=utf-8"
                + "\r\nContent-Length: " + b.length
                + "\r\nConnection: close\r\n\r\n";
        out.write(head.getBytes("UTF-8"));
        out.write(b);
        out.flush();
    }

    private static Map<String, String> parseQuery(String query) {
        Map<String, String> m = new LinkedHashMap<String, String>();
        if (query == null || query.length() == 0) return m;
        for (String kv : query.split("&")) {
            int i = kv.indexOf('=');
            try {
                String k = URLDecoder.decode(i > 0 ? kv.substring(0, i) : kv, "UTF-8");
                String v = URLDecoder.decode(i > 0 ? kv.substring(i + 1) : "", "UTF-8");
                m.put(k, v);
            } catch (Exception ignored) {
            }
        }
        return m;
    }

    private static String readLine(InputStream in) throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        int c;
        while ((c = in.read()) != -1) {
            if (c == '\n') break;
            if (c != '\r') {
                if (bos.size() >= MAX_HEADER_LINE) {
                    throw new IOException("HTTP header line too long");
                }
                bos.write(c);
            }
        }
        if (c == -1 && bos.size() == 0) return null;
        return new String(bos.toByteArray(), "UTF-8");
    }

    private static byte[] readFully(InputStream in, int len) throws IOException {
        byte[] buf = new byte[len];
        int off = 0;
        while (off < len) {
            int n = in.read(buf, off, len - off);
            if (n < 0) throw new EOFException("unexpected EOF after " + off + "/" + len + " bytes");
            off += n;
        }
        return buf;
    }
}
