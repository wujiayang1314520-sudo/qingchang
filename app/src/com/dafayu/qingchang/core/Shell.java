package com.dafayu.qingchang.core;

import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.util.ArrayList;
import java.util.List;

/**
 * 最小的 ADB 客户端。
 *
 * 协议要点（踩过坑，记下来）：
 *  - 每次操作都要新开一条连接；
 *  - 先发 host:transport:<序列号>，收到 OKAY 之后再发 shell:<命令>；
 *  - 中间不要夹 host:version，夹了 transport 就不认。
 */
public final class Shell {

    private static final int CONNECT_TIMEOUT_MS = 1200;
    private static final int READ_TIMEOUT_MS = 20000;
    private static final int SEND_GAP_MS = 180;

    private final int mPort;
    private volatile String mSerial = "";

    public Shell(int port) {
        mPort = port;
    }

    public int port() { return mPort; }
    public String serial() { return mSerial; }

    /** 找一台处于 device 状态的设备序列号，找不到返回空串。 */
    public String pickSerial() {
        String raw = runHost("host:devices");
        if (raw == null) return "";
        String[] lines = raw.split("\n");
        String fallback = "";
        for (int i = 0; i < lines.length; i++) {
            String l = lines[i].trim();
            if (l.length() == 0) continue;
            String[] cols = l.split("\\s+");
            if (cols.length < 2) continue;
            if ("device".equals(cols[1])) {
                mSerial = cols[0];
                return mSerial;
            }
            if (fallback.length() == 0) fallback = cols[0];
        }
        mSerial = fallback;
        return mSerial;
    }

    /** 跑一次 host: 请求（需要单独新连接的那种）。 */
    private String runHost(String request) {
        Socket s = new Socket();
        try {
            s.connect(new InetSocketAddress("127.0.0.1", mPort), CONNECT_TIMEOUT_MS);
            s.setSoTimeout(READ_TIMEOUT_MS);
            InputStream in = s.getInputStream();
            OutputStream out = s.getOutputStream();

            if (!sendOk(out, in, request)) return null;
            // OKAY 后面跟 4 位长度 + 正文；host:devices 有，host:transport 没有
            byte[] lenBuf = new byte[4];
            s.setSoTimeout(1200);
            try {
                if (!readFully(in, lenBuf, 4)) return "";
            } catch (Throwable t) {
                return "";
            }
            int n = parseHex4(new String(lenBuf, "US-ASCII"));
            if (n <= 0) return "";
            byte[] body = new byte[n];
            if (!readFully(in, body, n)) return "";
            return new String(body, "UTF-8");
        } catch (Throwable t) {
            return null;
        } finally {
            try { s.close(); } catch (Throwable ignored) {}
        }
    }

    /** 跑一条 shell 命令，返回 stdout。失败返回空串。 */
    public String run(String command) {
        Socket s = new Socket();
        try {
            s.connect(new InetSocketAddress("127.0.0.1", mPort), CONNECT_TIMEOUT_MS);
            s.setSoTimeout(READ_TIMEOUT_MS);
            InputStream in = s.getInputStream();
            OutputStream out = s.getOutputStream();

            if (mSerial == null || mSerial.length() == 0) {
                // 还不知道序列号，先挑一台
                s.close();
                if (pickSerial().length() == 0) return "";
                return run(command);
            }

            if (!sendOk(out, in, "host:transport:" + mSerial)) return "";
            if (!sendOk(out, in, "shell:" + command)) return "";

            StringBuilder sb = new StringBuilder();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) {
                sb.append(new String(buf, 0, n, "UTF-8"));
            }
            return sb.toString();
        } catch (Throwable t) {
            return "";
        } finally {
            try { s.close(); } catch (Throwable ignored) {}
        }
    }

    private static boolean sendOk(OutputStream out, InputStream in, String payload) {
        try {
            byte[] b = payload.getBytes("UTF-8");
            out.write(String.format("%04x", b.length).getBytes("US-ASCII"));
            out.write(b);
            out.flush();
            Thread.sleep(SEND_GAP_MS);
            byte[] st = new byte[4];
            if (!readFully(in, st, 4)) return false;
            return "OKAY".equals(new String(st, "US-ASCII"));
        } catch (Throwable t) {
            return false;
        }
    }

    private static boolean readFully(InputStream in, byte[] buf, int n) throws Exception {
        int got = 0;
        while (got < n) {
            int r = in.read(buf, got, n - got);
            if (r <= 0) return false;
            got += r;
        }
        return true;
    }

    private static int parseHex4(String s) {
        if (s == null || s.length() != 4) return -1;
        int v = 0;
        for (int i = 0; i < 4; i++) {
            int d = Character.digit(s.charAt(i), 16);
            if (d < 0) return -1;
            v = (v << 4) | d;
        }
        return v;
    }

    /* ---------------- 应用清单 ---------------- */

    public static final class Pkg {
        public final String name;
        public final boolean system;
        public Pkg(String name, boolean system) {
            this.name = name;
            this.system = system;
        }
        @Override public String toString() { return name; }
    }

    /** 系统包清单。 */
    public List<Pkg> listSystem() {
        return parse(run("pm list packages -s"), true);
    }

    /** 第三方包清单。 */
    public List<Pkg> listThird() {
        return parse(run("pm list packages -3"), false);
    }

    /** 全部包清单，系统标出来。 */
    public List<Pkg> listAll() {
        List<Pkg> third = listThird();
        List<Pkg> sys = listSystem();
        List<Pkg> all = new ArrayList<Pkg>();
        all.addAll(third);
        all.addAll(sys);
        return all;
    }

    private static List<Pkg> parse(String text, boolean system) {
        List<Pkg> out = new ArrayList<Pkg>();
        if (text == null || text.length() == 0) return out;
        String[] lines = text.split("\n");
        for (int i = 0; i < lines.length; i++) {
            String l = lines[i].trim();
            if (!l.startsWith("package:")) continue;
            String p = l.substring(8).trim();
            if (p.length() > 0) out.add(new Pkg(p, system));
        }
        return out;
    }

    /** 挑一台设备并验证能跑命令。 */
    public boolean connect() {
        String s = pickSerial();
        if (s == null || s.length() == 0) return false;
        String probe = run("echo __ok__");
        return probe != null && probe.indexOf("__ok__") >= 0;
    }

    /** 用 ADB shell 把守护进程拉起来（如果没在跑）。 */
    public String startDaemon() {
        // 已经活着就不重复起
        String ping = run("echo ping | toybox nc 127.0.0.1 45301 2>/dev/null");
        if (ping != null && ping.indexOf("pong") >= 0) return "already";

        String cmd = "APK=$(pm path com.dafayu.qingchang | head -1 | cut -d: -f2); "
                + "nohup sh -c \"CLASSPATH=$APK app_process /system/bin "
                + "--nice-name=qingchang_daemon com.dafayu.qingchang.daemon.Daemon\" "
                + "> /data/local/tmp/qc_daemon.log 2>&1 &";
        run(cmd);
        try { Thread.sleep(2500); } catch (Throwable ignored) {}

        String check = run("echo ping | toybox nc 127.0.0.1 45301 2>/dev/null");
        return (check != null && check.indexOf("pong") >= 0) ? "started" : "failed";
    }

    /** 守护进程在不在。 */
    public boolean daemonAlive() {
        String p = run("echo ping | toybox nc 127.0.0.1 45301 2>/dev/null");
        return p != null && p.indexOf("pong") >= 0;
    }

    /** 连着就 true。 */
    public boolean alive() {
        String p = run("echo __ping__");
        return p != null && p.indexOf("__ping__") >= 0;
    }
}
