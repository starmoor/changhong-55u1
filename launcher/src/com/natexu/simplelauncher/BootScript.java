package com.natexu.simplelauncher;

import java.io.File;

/**
 * 开机脚本：本应用私有目录下的 boot.sh，提权链跑通（adb 已起）之后以满能力 root 跑一次，输出写进 boot.sh.log。
 * 满能力 root 走的是 modprobe 那一步（和 tools/adbroot.sh fullroot 同理）：csu 给的 uid 0 没有能力集，杀不了厂商的守护进程。
 * 没有这个文件就什么都不做。文件由电脑端放进来（tools/tv-bootscript.sh，经 8765 的 /put）。
 */
final class BootScript {
    static final String NAME = "boot.sh";
    private static final String LOG = NAME + ".log";
    private static final long TIMEOUT_SEC = 300;

    private BootScript() {}

    static File file(File filesDir) {
        return new File(filesDir, NAME);
    }

    /** 同步跑一遍，返回日志。没有脚本就返回一句说明。 */
    static String run(File filesDir) {
        File f = file(filesDir);
        if (!f.isFile()) {
            Boot.log("开机脚本：没有 " + f + "，跳过");
            return "没有 " + f + "\n";
        }
        File log = new File(filesDir, LOG);
        log.delete();
        String dir = filesDir.getPath();
        String sh = dir + "/" + NAME, out = dir + "/" + LOG;
        // csu 读 stdin：把要挂到 modprobe 上的脚本写到 /dev（root 属主的 tmpfs；无能力的 uid 0 在别处建不了文件），触发，再把 modprobe 改回
        String stdin =
                "busybox rm -f /dev/nx-umh.out /dev/nx-trig.bin\n" +
                "busybox printf '#!/system/bin/sh\\nexport PATH=/sbin:/system/sbin:/system/bin:/system/xbin\\n" +
                "/system/bin/sh " + sh + " > " + out + " 2>&1\\nchmod 644 " + out + "\\n' > /dev/nx-umh.sh\n" +
                "busybox printf '\\377\\377\\000\\000' > /dev/nx-trig.bin\n" +
                "chmod 755 /dev/nx-umh.sh /dev/nx-trig.bin\n" +
                "echo /dev/nx-umh.sh > /proc/sys/kernel/modprobe\n" +
                "/dev/nx-trig.bin 2>/dev/null\n" +
                "echo /sbin/modprobe > /proc/sys/kernel/modprobe\n" +
                "rm -f /dev/nx-umh.sh /dev/nx-trig.bin\n" +
                "echo nx-script-done\n" +
                "exit\n";
        Exec.Result r = Exec.runArgv(stdin, TIMEOUT_SEC, Boot.CSU);
        StringBuilder sb = new StringBuilder();
        sb.append("开机脚本 ").append(sh).append('\n');
        sb.append("触发: ").append(r.out.trim().replace('\n', ' ')).append('\n');
        if (r.timedOut) sb.append("触发等待超时（脚本可能还在跑）\n");
        if (r.error != null) sb.append(r.error).append('\n');
        sb.append("— 脚本输出 —\n").append(readTail(log));
        Boot.log("开机脚本已跑完，日志 " + out);
        return sb.toString();
    }

    /** 最后 8KB：info 页和日志里只看得到这么多。 */
    static String readTail(File log) {
        return IoUtils.readTail(log, 8192);
    }
}
