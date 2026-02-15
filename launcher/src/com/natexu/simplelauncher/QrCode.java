package com.natexu.simplelauncher;

import android.graphics.Bitmap;
import android.graphics.Color;

/**
 * 极简零依赖 QR Code 生成器（ISO/IEC 18004，Byte 模式，纠错等级 L，Version 1..4，最大 78 字节）。
 * 仅用于把局域网管理台地址（如 http://192.168.1.100:8765/）渲染成二维码，弹窗关闭即回收，不常驻内存。
 */
final class QrCode {
    private static final int[] DATA_CODEWORDS = { 0, 19, 34, 55, 80 };
    private static final int[] EC_CODEWORDS   = { 0,  7, 10, 15, 20 };
    private static final int[] ALIGN_POS      = { 0,  0, 18, 22, 26 };

    private QrCode() {}

    static Bitmap renderBitmap(String text, int sizePx) {
        boolean[][] m = encode(text);
        if (m == null) return null;
        int n = m.length;
        int quiet = 4;
        int total = n + quiet * 2;
        int scale = Math.max(1, sizePx / total);
        int dim = total * scale;
        int[] pixels = new int[dim * dim];
        for (int i = 0; i < pixels.length; i++) pixels[i] = Color.WHITE;
        for (int y = 0; y < n; y++) {
            for (int x = 0; x < n; x++) {
                if (!m[y][x]) continue;
                int px0 = (x + quiet) * scale;
                int py0 = (y + quiet) * scale;
                for (int dy = 0; dy < scale; dy++) {
                    int row = (py0 + dy) * dim + px0;
                    for (int dx = 0; dx < scale; dx++) {
                        pixels[row + dx] = Color.BLACK;
                    }
                }
            }
        }
        return Bitmap.createBitmap(pixels, dim, dim, Bitmap.Config.ARGB_8888);
    }

    static boolean[][] encode(String text) {
        byte[] data;
        try {
            data = text.getBytes("UTF-8");
        } catch (Exception e) {
            return null;
        }
        int ver = 0;
        for (int v = 1; v <= 4; v++) {
            if (data.length <= DATA_CODEWORDS[v] - 2) {
                ver = v;
                break;
            }
        }
        if (ver == 0) return null;

        int dataCap = DATA_CODEWORDS[ver];
        int ecCap = EC_CODEWORDS[ver];
        byte[] cw = new byte[dataCap];
        int bitPos = 0;
        bitPos = putBits(cw, bitPos, 0x4, 4); // Byte mode
        bitPos = putBits(cw, bitPos, data.length, 8);
        for (byte b : data) bitPos = putBits(cw, bitPos, b & 0xFF, 8);
        int remBits = dataCap * 8 - bitPos;
        if (remBits > 0) bitPos = putBits(cw, bitPos, 0, Math.min(4, remBits));
        while ((bitPos & 7) != 0) bitPos++;
        int padIdx = bitPos / 8;
        int[] pads = { 0xEC, 0x11 };
        for (int i = 0; padIdx < dataCap; padIdx++, i++) cw[padIdx] = (byte) pads[i & 1];

        byte[] ec = rsCompute(cw, ecCap);
        byte[] all = new byte[dataCap + ecCap];
        System.arraycopy(cw, 0, all, 0, dataCap);
        System.arraycopy(ec, 0, all, dataCap, ecCap);

        int size = ver * 4 + 17;
        boolean[][] modules = new boolean[size][size];
        boolean[][] isFunc = new boolean[size][size];

        drawFinder(modules, isFunc, 0, 0);
        drawFinder(modules, isFunc, size - 7, 0);
        drawFinder(modules, isFunc, 0, size - 7);
        if (ALIGN_POS[ver] > 0) drawAlignment(modules, isFunc, ALIGN_POS[ver], ALIGN_POS[ver]);

        for (int i = 8; i < size - 8; i++) {
            setFunc(modules, isFunc, i, 6, (i & 1) == 0);
            setFunc(modules, isFunc, 6, i, (i & 1) == 0);
        }
        setFunc(modules, isFunc, 8, size - 8, true);

        for (int i = 0; i <= 8; i++) {
            if (i != 6) {
                isFunc[8][i] = true;
                isFunc[i][8] = true;
            }
        }
        for (int i = size - 8; i < size; i++) {
            isFunc[8][i] = true;
            isFunc[i][8] = true;
        }

        int bitIdx = 0;
        int totalBits = all.length * 8;
        boolean up = true;
        for (int right = size - 1; right >= 1; right -= 2) {
            if (right == 6) right = 5;
            for (int v = 0; v < size; v++) {
                int y = up ? (size - 1 - v) : v;
                for (int dx = 0; dx < 2; dx++) {
                    int x = right - dx;
                    if (!isFunc[y][x]) {
                        boolean bit = false;
                        if (bitIdx < totalBits) {
                            bit = ((all[bitIdx >>> 3] >>> (7 - (bitIdx & 7))) & 1) != 0;
                            bitIdx++;
                        }
                        modules[y][x] = bit;
                    }
                }
            }
            up = !up;
        }

        for (int y = 0; y < size; y++) {
            for (int x = 0; x < size; x++) {
                if (!isFunc[y][x] && ((x + y) & 1) == 0) {
                    modules[y][x] = !modules[y][x];
                }
            }
        }

        // Format info: EC Level L (01) + Mask 0 (000) -> 0x77C4
        int fmt = 0x77C4;
        for (int i = 0; i < 15; i++) {
            boolean bit = ((fmt >>> i) & 1) != 0;
            if (i < 6) modules[i][8] = bit;
            else if (i < 8) modules[i + 1][8] = bit;
            else modules[size - 15 + i][8] = bit;
            if (i < 8) modules[8][size - 1 - i] = bit;
            else if (i < 9) modules[8][15 - i] = bit;
            else modules[8][14 - i] = bit;
        }
        return modules;
    }

    private static int putBits(byte[] buf, int bitPos, int val, int count) {
        for (int i = count - 1; i >= 0; i--) {
            if (((val >>> i) & 1) != 0) buf[bitPos >>> 3] |= (byte) (1 << (7 - (bitPos & 7)));
            bitPos++;
        }
        return bitPos;
    }

    private static void setFunc(boolean[][] m, boolean[][] f, int x, int y, boolean v) {
        m[y][x] = v;
        f[y][x] = true;
    }

    private static void drawFinder(boolean[][] m, boolean[][] f, int x0, int y0) {
        int size = m.length;
        for (int dy = -1; dy <= 7; dy++) {
            for (int dx = -1; dx <= 7; dx++) {
                int x = x0 + dx, y = y0 + dy;
                if (x < 0 || y < 0 || x >= size || y >= size) continue;
                boolean dark = dx >= 0 && dx <= 6 && dy >= 0 && dy <= 6 &&
                        (dx == 0 || dx == 6 || dy == 0 || dy == 6 || (dx >= 2 && dx <= 4 && dy >= 2 && dy <= 4));
                setFunc(m, f, x, y, dark);
            }
        }
    }

    private static void drawAlignment(boolean[][] m, boolean[][] f, int cx, int cy) {
        for (int dy = -2; dy <= 2; dy++) {
            for (int dx = -2; dx <= 2; dx++) {
                setFunc(m, f, cx + dx, cy + dy, Math.max(Math.abs(dx), Math.abs(dy)) != 1);
            }
        }
    }

    private static byte[] rsCompute(byte[] data, int ecLen) {
        int[] gen = new int[ecLen + 1];
        gen[0] = 1;
        int root = 1;
        for (int i = 0; i < ecLen; i++) {
            for (int j = i + 1; j >= 1; j--) gen[j] = gfMul(gen[j], root) ^ gen[j - 1];
            gen[0] = gfMul(gen[0], root);
            root = gfMul(root, 2);
        }
        int[] rem = new int[ecLen];
        for (byte b : data) {
            int factor = (b & 0xFF) ^ rem[0];
            System.arraycopy(rem, 1, rem, 0, ecLen - 1);
            rem[ecLen - 1] = 0;
            for (int j = 0; j < ecLen; j++) rem[j] ^= gfMul(gen[ecLen - 1 - j], factor);
        }
        byte[] out = new byte[ecLen];
        for (int i = 0; i < ecLen; i++) out[i] = (byte) rem[i];
        return out;
    }

    private static int gfMul(int x, int y) {
        int z = 0;
        for (int i = 7; i >= 0; i--) {
            z = (z << 1) ^ ((z >>> 7) * 0x11D);
            z ^= ((y >>> i) & 1) * x;
        }
        return z;
    }
}
