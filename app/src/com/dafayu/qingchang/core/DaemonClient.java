package com.dafayu.qingchang.core;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.util.ArrayList;
import java.util.List;

/**
 * 守护进程客户端。
 *
 * 守护进程是 shell 身份起的常驻进程（见 daemon.Daemon），
 * 直接走 Binder 查待机桶，一次往返微秒级。
 * 连不上就返回 null，调用方退回 cmd 方式。
 */
public final class DaemonClient {

    /** 与 daemon.Daemon.PORT 保持一致。 */
    public static final int PORT = 45301;

    private static final int CONNECT_MS = 400;
    private static final int READ_MS = 6000;

    private DaemonClient() {}

    /** 守护进程在不在（一次 ping）。 */
    public static boolean alive() {
        String r = one("ping");
        return r != null && r.indexOf("pong") >= 0;
    }

    /** 只发一条命令，拿一行结果。连不上返回 null。 */
    public static String one(String cmd) {
        Socket s = null;
        try {
            s = new Socket();
            s.connect(new InetSocketAddress("127.0.0.1", PORT), CONNECT_MS);
            s.setSoTimeout(READ_MS);
            OutputStream out = s.getOutputStream();
            BufferedReader in = new BufferedReader(
                    new InputStreamReader(s.getInputStream(), "UTF-8"));
            out.write((cmd + "\n").getBytes("UTF-8"));
            out.flush();
            return in.readLine();
        } catch (Throwable t) {
            return null;
        } finally {
            close(s);
        }
    }

    /** 发一条命令，读到流结束，返回全部文本。连不上返回 null。 */
    public static String all(String cmd) {
        Socket s = null;
        try {
            s = new Socket();
            s.connect(new InetSocketAddress("127.0.0.1", PORT), CONNECT_MS);
            s.setSoTimeout(READ_MS);
            OutputStream out = s.getOutputStream();
            BufferedReader in = new BufferedReader(
                    new InputStreamReader(s.getInputStream(), "UTF-8"));
            // 必须带 bye，否则守护进程会一直等下一行
            out.write((cmd + "\nbye\n").getBytes("UTF-8"));
            out.flush();
            StringBuilder sb = new StringBuilder();
            String line;
            while ((line = in.readLine()) != null) {
                if ("ok bye".equals(line.trim())) break;
                sb.append(line).append('\n');
            }
            return sb.toString();
        } catch (Throwable t) {
            return null;
        } finally {
            close(s);
        }
    }

    /**
     * 一条连接里批量查待机桶。
     * 返回与 pkgs 同序的桶号；失败的元素是 -1。整条连接失败返回 null。
     */
    public static int[] buckets(List<String> pkgs) {
        if (pkgs == null || pkgs.isEmpty()) return new int[0];
        Socket s = null;
        BufferedReader in = null;
        try {
            s = new Socket();
            s.connect(new InetSocketAddress("127.0.0.1", PORT), CONNECT_MS);
            s.setSoTimeout(READ_MS);
            OutputStream out = s.getOutputStream();
            in = new BufferedReader(new InputStreamReader(s.getInputStream(), "UTF-8"));

            int n = pkgs.size();
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < n; i++) {
                sb.append("bucket ").append(pkgs.get(i)).append('\n');
            }
            sb.append("bye\n");
            out.write(sb.toString().getBytes("UTF-8"));
            out.flush();

            int[] res = new int[n];
            for (int i = 0; i < n; i++) {
                String line = in.readLine();
                res[i] = parseBucket(line);
            }
            return res;
        } catch (Throwable t) {
            return null;
        } finally {
            close(s);
        }
    }

    /** "ok 45" / "-1 err=..." / null → 45 / -1 / -1 */
    static int parseBucket(String line) {
        if (line == null) return -1;
        String t = line.trim();
        if (t.startsWith("ok ")) {
            try { return Integer.parseInt(t.substring(3).trim()); }
            catch (Throwable e) { return -1; }
        }
        return -1;
    }

    /**
     * 一次拿全量快照：包名 uid 进程数 桶号。
     * 返回解析好的 Item 列表；守护进程不在返回 null。
     */
    public static List<AppState.Item> snapshot(boolean system) {
        Socket s = null;
        BufferedReader in = null;
        int lineno = 0;
        try {
            s = new Socket();
            s.connect(new InetSocketAddress("127.0.0.1", PORT), CONNECT_MS);
            s.setSoTimeout(READ_MS);
            OutputStream out = s.getOutputStream();
            in = new BufferedReader(new InputStreamReader(s.getInputStream(), "UTF-8"));

            // 必须带 bye：守护进程读到 bye 才结束流，否则会一直等到读超时
            out.write(("snapshot " + (system ? "system" : "third") + "\nbye\n").getBytes("UTF-8"));
            out.flush();

            List<AppState.Item> res = new ArrayList<AppState.Item>();
            String line;
            while ((line = in.readLine()) != null) {
                lineno++;
                if (line.length() == 0) continue;
                String[] c = line.trim().split("\\s+");
                if (c.length < 4) continue;
                String pkg = c[0];
                if (pkg.length() == 0) continue;
                int uid = parseInt(c[1], -1);
                int procs = parseInt(c[2], 0);
                int bucket = parseInt(c[3], -1);
                long runSec = c.length > 4 ? parseLong(c[4], 0) : 0;
                AppState.Item it = new AppState.Item(pkg, uid);
                it.procs = procs;
                it.bucket = bucket;
                it.runSec = runSec;
                res.add(it);
            }
            return res;
        } catch (Throwable t) {
            return null;
        } finally {
            close(s);
        }
    }

    private static int parseInt(String v, int def) {
        try { return Integer.parseInt(v.trim()); } catch (Throwable t) { return def; }
    }

    private static long parseLong(String v, long def) {
        try { return Long.parseLong(v.trim()); } catch (Throwable t) { return def; }
    }

    /** 批量查占用：一次连接拿多个包。返回 pkg->KB，失败返回 null。 */
    public static java.util.Map<String, Long> sizes(List<String> pkgs) {
        if (pkgs == null || pkgs.isEmpty()) return null;
        Socket s = null;
        BufferedReader in = null;
        try {
            s = new Socket();
            s.connect(new InetSocketAddress("127.0.0.1", PORT), CONNECT_MS);
            s.setSoTimeout(30000);
            OutputStream out = s.getOutputStream();
            in = new BufferedReader(new InputStreamReader(s.getInputStream(), "UTF-8"));

            StringBuilder sb = new StringBuilder("sizes ");
            for (int i = 0; i < pkgs.size(); i++) {
                if (i > 0) sb.append(',');
                sb.append(pkgs.get(i));
            }
            sb.append("\nbye\n");
            out.write(sb.toString().getBytes("UTF-8"));
            out.flush();

            java.util.Map<String, Long> res = new java.util.HashMap<String, Long>();
            String line;
            while ((line = in.readLine()) != null) {
                if (line.length() == 0) break;
                int sp = line.lastIndexOf(' ');
                if (sp <= 0) continue;
                String pkg = line.substring(0, sp).trim();
                long kb = parseLong(line.substring(sp + 1).trim(), 0);
                res.put(pkg, Long.valueOf(kb));
            }
            return res;
        } catch (Throwable t) {
            return null;
        } finally {
            close(s);
        }
    }

    /** 压制一个包，返回结果文本；守护进程不在返回 null。 */
    public static String suppress(String pkg) {
        return one("suppress " + pkg);
    }

    /** 解除压制。 */
    public static String unstandby(String pkg) {
        return one("unstandby " + pkg);
    }

    /** 打开应用。 */
    public static String launch(String pkg) { return one("launch " + pkg); }

    /** 打开应用信息页。 */
    public static String appInfo(String pkg) { return one("appinfo " + pkg); }

    /** 查单个包的占用（KB）。守护进程不在返回 0。 */
    public static long sizeOf(String pkg) {
        String r = one("size " + pkg);
        if (r == null) return 0;
        try { return Long.parseLong(r.trim()); } catch (Throwable t) { return 0; }
    }

    private static void close(Socket s) {
        if (s != null) {
            try { s.close(); } catch (Throwable ignored) {}
        }
    }

    /** 方便外部拼包名数组。 */
    public static List<String> names(List<String> in) {
        return new ArrayList<String>(in);
    }
}
