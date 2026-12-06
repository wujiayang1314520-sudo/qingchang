package com.dafayu.qingchang.core;

import android.content.Context;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;

/**
 * 内嵌的 adb 客户端。
 *
 * APK 里带的是静态链接的 adb（37.0.0），运行时解到私有目录再执行。
 * 用它是为了走官方的 adb pair / adb connect，配对协议不用自己实现。
 */
public final class AdbBin {

    private static final String NAME = "adb_static";
    /** 打进 lib/ 的名字，系统会解到 nativeLibraryDir。 */
    private static final String LIB_NAME = "libadbexec.so";
    private static volatile File sBin;

    private AdbBin() {}

    /**
     * 取二进制。
     *
     * 应用私有目录是 noexec，放那儿执行不了；系统只有 nativeLibraryDir 允许执行。
     * 所以把 adb 改名成 libadbexec.so 打进 lib/，由系统解到 nativeLibraryDir 再用。
     */
    public static synchronized File ensure(Context ctx) {
        if (sBin != null && sBin.canExecute()) return sBin;

        try {
            String nativeDir = ctx.getApplicationInfo().nativeLibraryDir;
            File f = new File(nativeDir, LIB_NAME);
            if (f.exists()) {
                // 系统解出来的 so 通常就是可执行的
                try { f.setExecutable(true, false); } catch (Throwable ignored) {}
                android.util.Log.d("QC", "adb from nativeLib path=" + f.getAbsolutePath()
                        + " len=" + f.length());
                if (f.canExecute() || f.length() > 1000000) {
                    sBin = f;
                    return f;
                }
            }
        } catch (Throwable t) {
            android.util.Log.d("QC", "adb nativeLib fail " + t);
        }

        // 退路：从 assets 解到私有目录（多半执行不了，留着做排查）
        android.util.Log.d("QC", "adbextract fallback");
        File dir = new File(ctx.getFilesDir(), "bin");
        if (!dir.exists()) dir.mkdirs();
        File f = new File(dir, NAME);
        if (!f.exists() || f.length() == 0) {
            InputStream in = null;
            OutputStream out = null;
            try {
                in = ctx.getAssets().open(NAME);
                out = new FileOutputStream(f);
                byte[] buf = new byte[64 * 1024];
                int n;
                while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            } catch (Throwable t) {
                android.util.Log.d("QC", "adbextract fail " + t);
                return null;
            } finally {
                close(in);
                close(out);
            }
            android.util.Log.d("QC", "adbextract wrote " + f.length());
        }
        try {
            f.setExecutable(true, false);
        } catch (Throwable ignored) {}
        android.util.Log.d("QC", "adbextract ok exec=" + f.canExecute() + " path=" + f.getAbsolutePath());
        sBin = f;
        return f;
    }

    /** 一条命令的执行结果。 */
    public static final class Result {
        public final int code;
        public final String out;
        public final String err;
        public Result(int c, String o, String e) { code = c; out = o; err = e; }
        public boolean ok() { return code == 0; }
        public String text() {
            StringBuilder sb = new StringBuilder();
            if (out != null && out.length() > 0) sb.append(out.trim());
            if (err != null && err.length() > 0) {
                if (sb.length() > 0) sb.append('\n');
                sb.append(err.trim());
            }
            return sb.toString();
        }
    }

    /** 跑一条 adb 命令（带超时）。 */
    public static Result run(Context ctx, long timeoutMs, String... args) {
        File bin = ensure(ctx);
        if (bin == null) return new Result(-1, "", "adb 解压失败");

        String[] cmd = new String[args.length + 1];
        cmd[0] = bin.getAbsolutePath();
        System.arraycopy(args, 0, cmd, 1, args.length);

        Process p = null;
        try {
            ProcessBuilder pb = new ProcessBuilder(cmd);
            // adb 要一个可写的 HOME，不然会去建 //.android 失败
            File home = new File(ctx.getFilesDir(), "adbhome");
            if (!home.exists()) home.mkdirs();
            pb.environment().put("HOME", home.getAbsolutePath());
            pb.redirectErrorStream(false);
            p = pb.start();
            final Process proc = p;

            final StringBuilder outBuf = new StringBuilder();
            final StringBuilder errBuf = new StringBuilder();
            Thread to = new Thread(new Reader(proc.getInputStream(), outBuf));
            Thread te = new Thread(new Reader(proc.getErrorStream(), errBuf));
            to.setDaemon(true); te.setDaemon(true);
            to.start(); te.start();

            boolean finished = waitFor(proc, timeoutMs);
            if (!finished) {
                try { proc.destroyForcibly(); } catch (Throwable ignored) {}
                return new Result(-2, outBuf.toString(), "超时");
            }
            to.join(500); te.join(500);
            int code = proc.exitValue();
            return new Result(code, outBuf.toString(), errBuf.toString());
        } catch (Throwable t) {
            return new Result(-1, "", String.valueOf(t));
        } finally {
            if (p != null) {
                try { p.destroy(); } catch (Throwable ignored) {}
            }
        }
    }

    /** 配对：adb pair host:port code */
    public static Result pair(Context ctx, String hostPort, String code) {
        return run(ctx, 25000, "pair", hostPort, code);
    }

    /** 连接：adb connect host:port */
    public static Result connect(Context ctx, String hostPort) {
        return run(ctx, 15000, "connect", hostPort);
    }

    /** 看设备状态。 */
    public static Result devices(Context ctx) {
        return run(ctx, 8000, "devices");
    }

    /** 跑 shell 命令（走已连接的 adb）。 */
    public static Result shell(Context ctx, String command) {
        return run(ctx, 20000, "shell", command);
    }

    /* ---------------- 内部 ---------------- */

    static class Reader implements Runnable {
        private final InputStream mIn;
        private final StringBuilder mBuf;
        Reader(InputStream in, StringBuilder buf) { mIn = in; mBuf = buf; }
        @Override public void run() {
            BufferedReader r = null;
            try {
                r = new BufferedReader(new InputStreamReader(mIn, "UTF-8"));
                String line;
                while ((line = r.readLine()) != null) {
                    synchronized (mBuf) { mBuf.append(line).append('\n'); }
                }
            } catch (Throwable ignored) {
            } finally {
                if (r != null) try { r.close(); } catch (Throwable ignored) {}
            }
        }
    }

    private static boolean waitFor(Process p, long ms) {
        long end = System.currentTimeMillis() + ms;
        while (System.currentTimeMillis() < end) {
            try {
                p.exitValue();
                return true;
            } catch (IllegalThreadStateException e) {
                try { Thread.sleep(80); } catch (Throwable ignored) {}
            } catch (Throwable t) {
                return false;
            }
        }
        return false;
    }

    private static void close(java.io.Closeable c) {
        if (c != null) try { c.close(); } catch (Throwable ignored) {}
    }
}
