package com.natexu.simplelauncher;

import android.content.Context;

import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.RandomAccessFile;

/**
 * 轻量文件与环境工具：统一流关闭、兼容 /proc 虚拟文件读取与大日志尾部读取。
 */
final class IoUtils {
    private static final int MAX_READ_TEXT_BYTES = 1024 * 1024;

    private IoUtils() {}

    static void closeQuietly(Closeable c) {
        if (c == null) return;
        try {
            c.close();
        } catch (Exception ignored) {
        }
    }

    /**
     * 读取 UTF-8 文本文件，不依赖 File.length()，因此可正确读取 /proc、/sys 等虚拟文件。
     */
    static String readText(File f) {
        if (f == null || !f.isFile()) return "";
        FileInputStream in = null;
        try {
            in = new FileInputStream(f);
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int total = 0;
            int n;
            while ((n = in.read(buf)) > 0) {
                int keep = Math.min(n, MAX_READ_TEXT_BYTES - total);
                if (keep > 0) {
                    bos.write(buf, 0, keep);
                    total += keep;
                }
                if (total >= MAX_READ_TEXT_BYTES) break;
            }
            return new String(bos.toByteArray(), "UTF-8");
        } catch (Exception e) {
            return "";
        } finally {
            closeQuietly(in);
        }
    }

    /** 读取文件末尾最多 maxBytes 字节，避免大日志文件引发 OOM。 */
    static String readTail(File f, int maxBytes) {
        if (f == null || !f.isFile()) return "（没有输出文件）\n";
        RandomAccessFile raf = null;
        try {
            raf = new RandomAccessFile(f, "r");
            long len = raf.length();
            long start = Math.max(0L, len - maxBytes);
            raf.seek(start);
            int toRead = (int) (len - start);
            byte[] buf = new byte[toRead];
            int off = 0;
            while (off < toRead) {
                int n = raf.read(buf, off, toRead - off);
                if (n < 0) break;
                off += n;
            }
            return (start > 0 ? "…\n" : "") + new String(buf, 0, off, "UTF-8");
        } catch (Exception e) {
            return "读不了 " + f + ": " + e + "\n";
        } finally {
            closeQuietly(raf);
        }
    }

    static void writeBytes(File f, byte[] data, boolean append) throws IOException {
        FileOutputStream fos = null;
        try {
            fos = new FileOutputStream(f, append);
            fos.write(data);
        } finally {
            closeQuietly(fos);
        }
    }

    static byte[] readAsset(Context ctx, String name) throws IOException {
        InputStream is = null;
        try {
            is = ctx.getAssets().open(name);
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = is.read(buf)) > 0) {
                bos.write(buf, 0, n);
            }
            return bos.toByteArray();
        } finally {
            closeQuietly(is);
        }
    }

    /**
     * 经 csu 以 root 执行命令时前置的环境变量。
     * csu 启动的 sh 默认缺少 BOOTCLASSPATH，在 YunOS 上以 root 运行 pm/am 等 Java 工具会触发 SIGSEGV；
     * 本进程继承自 zygote，环境里包含完整 BOOTCLASSPATH。
     */
    static String rootPrelude() {
        String bcp = System.getenv("BOOTCLASSPATH");
        StringBuilder sb = new StringBuilder();
        sb.append("export PATH=/sbin:/vendor/bin:/system/sbin:/system/bin:/system/xbin\n");
        if (bcp != null && bcp.length() > 0) {
            sb.append("export BOOTCLASSPATH=").append(bcp).append('\n');
        }
        sb.append("export LD_LIBRARY_PATH=/system/lib:/vendor/lib:/system/lib/egl\n");
        return sb.toString();
    }
}
