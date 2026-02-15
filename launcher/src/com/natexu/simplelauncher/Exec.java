package com.natexu.simplelauncher;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.List;

/**
 * 在电视上执行命令：优先走原生执行器（NativeRunner），Java 的 Runtime.exec 只做兜底。
 *
 * 执行方式：
 *   sh      普通 App 身份
 *   su      su -c <命令>          （SuperSU / ChainsDD 风格）
 *   su0     su 0 sh -c <命令>     （AOSP 工程固件 su 风格）
 *   sustdin su 从标准输入吃命令    （AOSP su 无参数 = root shell 读 stdin）
 */
final class Exec {
    static final int MAX_OUTPUT = 32 * 1024 * 1024;

    static final class Result {
        String out = "";
        int exit = -1;
        boolean timedOut;
        String error;
    }

    static final String SH = "/system/bin/sh";
    static final String SU = "/system/xbin/su";

    private Exec() {}

    static Result exec(String runner, String cmd, long timeoutSec) {
        String joined;
        String stdin = null;
        if ("su".equals(runner)) joined = SU + "\u0001-c\u0001" + cmd;
        else if ("su0".equals(runner)) joined = SU + "\u00010\u0001" + SH + "\u0001-c\u0001" + cmd;
        else if ("sustdin".equals(runner)) {
            joined = SU;
            stdin = cmd + "\nexit\n";
        } else {
            joined = SH + "\u0001-c\u0001" + cmd;
        }
        Result r = NativeRunner.run(joined, stdin, timeoutSec);
        if (r != null) return r;
        return javaRun(joined, stdin, timeoutSec);
    }

    /** 直接给 argv（不经 sh），命令可从 stdin 读。 */
    static Result runArgv(String stdin, long timeoutSec, String... argv) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < argv.length; i++) {
            if (i > 0) sb.append('\u0001');
            sb.append(argv[i]);
        }
        String joined = sb.toString();
        Result r = NativeRunner.run(joined, stdin, timeoutSec);
        if (r != null) return r;
        return javaRun(joined, stdin, timeoutSec);
    }

    static String stack(Throwable e) {
        StringBuilder sb = new StringBuilder(e.toString());
        StackTraceElement[] st = e.getStackTrace();
        for (int i = 0; i < st.length && i < 12; i++) sb.append("\n    at ").append(st[i]);
        return sb.toString();
    }

    // —— 兜底：Java 的 Runtime.exec。数组用 ArrayList.toArray 造，避开 filled-new-array ——
    private static Result javaRun(String joined, String stdin, long timeoutSec) {
        Result r = new Result();
        try {
            List<String> list = new ArrayList<String>();
            int start = 0;
            for (int i = 0; i <= joined.length(); i++) {
                if (i == joined.length() || joined.charAt(i) == '\u0001') {
                    list.add(joined.substring(start, i));
                    start = i + 1;
                }
            }
            String[] argv = list.toArray(new String[list.size()]);
            final Process p = Runtime.getRuntime().exec(argv);
            if (stdin != null) {
                OutputStream os = null;
                try {
                    os = p.getOutputStream();
                    os.write(stdin.getBytes("UTF-8"));
                } catch (IOException ignored) {
                } finally {
                    closeQuietly(os);
                }
            }
            final ByteArrayOutputStream out = new ByteArrayOutputStream();
            final ByteArrayOutputStream err = new ByteArrayOutputStream();
            Thread outT = pump(p.getInputStream(), out);
            Thread errT = pump(p.getErrorStream(), err);
            // 兼容 Android API 19（Process.waitFor(long, TimeUnit) 在 API 26 才加入）
            Thread waiter = new Thread() {
                @Override
                public void run() {
                    try {
                        p.waitFor();
                    } catch (InterruptedException ignored) {
                    }
                }
            };
            waiter.setDaemon(true);
            waiter.start();
            waiter.join(Math.max(1L, timeoutSec) * 1000L);
            r.timedOut = waiter.isAlive();
            if (r.timedOut) {
                p.destroy();
                waiter.interrupt();
            }
            outT.join(3000);
            errT.join(3000);
            r.out = new String(out.toByteArray(), "UTF-8");
            String e = new String(err.toByteArray(), "UTF-8");
            if (e.length() > 0) r.out += (r.out.length() > 0 ? "\n" : "") + "[stderr]\n" + e;
            try {
                r.exit = p.exitValue();
            } catch (IllegalThreadStateException ex) {
                r.exit = -1;
            }
        } catch (Exception e) {
            r.error = stack(e);
        }
        return r;
    }

    private static Thread pump(final InputStream in, final ByteArrayOutputStream buf) {
        Thread t = new Thread() {
            @Override
            public void run() {
                byte[] b = new byte[8192];
                int n;
                try {
                    while ((n = in.read(b)) > 0) {
                        int keep = Math.min(n, Math.max(0, MAX_OUTPUT - buf.size()));
                        if (keep > 0) buf.write(b, 0, keep);
                    }
                } catch (IOException ignored) {
                } finally {
                    closeQuietly(in);
                }
            }
        };
        t.setDaemon(true);
        t.start();
        return t;
    }

    private static void closeQuietly(java.io.Closeable c) {
        if (c == null) return;
        try {
            c.close();
        } catch (Exception ignored) {
        }
    }
}
