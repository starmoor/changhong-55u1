package com.natexu.simplelauncher;

import java.nio.ByteBuffer;

/**
 * 原生执行器：libtvexec.so 用裸 syscall（fork/execve/pipe/poll）起子进程并收输出。
 * 这台 YunOS 电视的 Dalvik 上，Runtime.exec 收到的参数数组会变成 int[]（ClassCastException），
 * 所以命令不走 Java 数组，而是用 \u0001 分隔拼成一个 String 传进去，在原生层拆。
 */
final class NativeRunner {
    static boolean available = false;
    static String loadError = "";

    static {
        try {
            System.loadLibrary("tvexec");
            available = true;
        } catch (Throwable t) {
            loadError = Exec.stack(t);
        }
    }

    /** 返回 [exit be32][flags be32][outLen be32] + stdout + stderr。 */
    static native byte[] nativeRun(String argvJoined, String stdin, int timeoutSec);

    /** 库没加载成功时返回 null，调用方自行兜底。
     *  必须串行：原生层拆参数、收输出用的都是全局缓冲区（jni_glue.c / os_exec.c），两个线程同时调会串数据。 */
    static synchronized Exec.Result run(String joined, String stdin, long timeoutSec) {
        if (!available) return null;
        Exec.Result r = new Exec.Result();
        try {
            byte[] b = nativeRun(joined, stdin, (int) Math.min(Integer.MAX_VALUE, timeoutSec));
            if (b == null || b.length < 12) {
                r.error = "原生执行器没有返回数据";
                return r;
            }
            ByteBuffer bb = ByteBuffer.wrap(b);
            int exit = bb.getInt();
            int flags = bb.getInt();
            int outLen = bb.getInt();
            int errLen = b.length - 12 - outLen;
            r.exit = exit;
            r.timedOut = (flags & 1) != 0;
            if ((flags & 2) != 0) r.error = "原生执行器自身出错，rc=" + exit;
            r.out = outLen > 0 ? new String(b, 12, outLen, "UTF-8") : "";
            if (errLen > 0) r.out += (outLen > 0 ? "\n" : "") + "[stderr]\n" + new String(b, 12 + outLen, errLen, "UTF-8");
        } catch (Throwable t) {
            r.error = Exec.stack(t);
        }
        return r;
    }
}
