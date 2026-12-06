package com.dafayu.qingchang.core;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * 本地 ADB 端口探测。
 *
 * 不假设任何固定端口：先试常见端口，再扫 /proc/net/tcp 里所有回环监听端口，
 * 最后对每个候选做一次真握手，只认握手通过的。
 */
public final class LocalPort {

    /** 常见候选，按优先级排。5037 是 adb server 自己的端口。 */
    private static final int[] COMMON = {5037, 5555, 5556, 5557, 5558};

    private static final int CONNECT_TIMEOUT_MS = 400;
    private static final int READ_TIMEOUT_MS = 900;

    private LocalPort() {}

    /** 探测结果。port==0 表示没找到。 */
    public static final class Result {
        public final int port;
        public final String detail;
        public Result(int port, String detail) {
            this.port = port;
            this.detail = detail;
        }
        public boolean ok() { return port > 0; }
    }

    /** 本地可用端口：常见端口优先，其次回环监听端口，逐个握手。 */
    public static Result find() {
        Set<Integer> candidates = new LinkedHashSet<Integer>();
        for (int p : COMMON) candidates.add(p);

        // 回环监听端口补进候选，但不压掉常见端口的位置
        for (int p : loopbackListeningPorts()) candidates.add(p);

        StringBuilder tried = new StringBuilder();
        String lastErr = "";
        for (int p : candidates) {
            if (p <= 0 || p > 65535) continue;
            if (tried.length() > 0) tried.append(' ');
            tried.append(p);
            if (handshake(p)) {
                return new Result(p, "握手通过");
            }
            if (lastError != null && lastError.length() > 0) lastErr = lastError;
        }
        String tail = lastErr.length() > 0 ? "；最后异常 " + lastErr : "";
        return new Result(0, "全部失败（试过 " + tried + "）" + tail);
    }

    /** 直接对某个端口做完整握手，给手动填端口用。 */
    public static Result probe(int port) {
        if (port <= 0 || port > 65535) return new Result(0, "端口不合法");
        return handshake(port) ? new Result(port, "握手通过") : new Result(0, "握手失败");
    }

    /**
     * 真握手：连上去发 ADB 的 host 版本查询，看回来是不是 ADB 服务器。
     * 只连得通不算数 —— 碰上一个碰巧开着的端口会误判。
     */
    static boolean handshake(int port) {
        Socket s = new Socket();
        try {
            s.connect(new InetSocketAddress("127.0.0.1", port), CONNECT_TIMEOUT_MS);
            s.setSoTimeout(READ_TIMEOUT_MS);

            OutputStream out = s.getOutputStream();
            // 实测：带长度前缀的 000chost:version 才会回 OKAY，
            // 不带前缀服务器直接不理。
            out.write("000chost:version".getBytes("US-ASCII"));
            out.flush();

            InputStream in = s.getInputStream();
            byte[] head = new byte[4];
            if (!readFully(in, head, 4)) return false;
            String h = new String(head, "US-ASCII");
            return h.equals("OKAY") || h.equals("FAIL");
        } catch (Throwable t) {
            lastError = t.getClass().getSimpleName() + ": " + t.getMessage();
            return false;
        } finally {
            try { s.close(); } catch (Throwable ignored) {}
        }
    }

    /** 最近一次握手的异常文本，给界面看用。 */
    private static volatile String lastError = "";

    public static String lastError() { return lastError; }

    /** 扫 /proc/net/tcp 与 tcp6 里状态为 LISTEN(0A)、地址为回环的端口。 */
    public static List<Integer> loopbackListeningPorts() {
        List<Integer> out = new ArrayList<Integer>();
        collectFrom("/proc/net/tcp", out);
        collectFrom("/proc/net/tcp6", out);
        return out;
    }

    private static void collectFrom(String path, List<Integer> out) {
        File f = new File(path);
        if (!f.canRead()) return;
        BufferedReader r = null;
        try {
            r = new BufferedReader(new FileReader(f));
            String line = r.readLine(); // 表头
            while ((line = r.readLine()) != null) {
                //  sl  local_address rem_address st ...
                String[] cols = line.trim().split("\\s+");
                if (cols.length < 4) continue;
                if (!"0A".equals(cols[3])) continue;      // LISTEN
                String local = cols[1];
                int colon = local.indexOf(':');
                if (colon <= 0) continue;
                String addrHex = local.substring(0, colon);
                if (!isLoopback(addrHex)) continue;
                int port = (int) parseHex(local.substring(colon + 1));
                if (port > 0 && port <= 65535 && !out.contains(port)) out.add(port);
            }
        } catch (Throwable ignored) {
        } finally {
            close(r);
        }
    }

    /** 0100007F = 127.0.0.1；tcp6 里回环是末尾 0100007F 或全零后跟 00000001。 */
    private static boolean isLoopback(String addrHex) {
        if (addrHex == null) return false;
        String a = addrHex.toUpperCase();
        if (a.equals("0100007F")) return true;          // 127.0.0.1
        if (a.equals("00000000000000000000000001000000")) return true; // ::1
        if (a.endsWith("0100007F")) return true;        // ::ffff:127.0.0.1
        if (a.endsWith("00000001") && a.startsWith("00000000000000000000FFFF")) return false;
        return false;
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

    private static long parseHex(String s) {
        if (s == null || s.length() == 0) return -1;
        long v = 0;
        for (int i = 0; i < s.length(); i++) {
            int d = Character.digit(s.charAt(i), 16);
            if (d < 0) return -1;
            v = (v << 4) | d;
        }
        return v;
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

    private static void close(BufferedReader r) {
        if (r != null) {
            try { r.close(); } catch (Throwable ignored) {}
        }
    }

    /** 把探测结果拼成人话。 */
    public static String describe(Result r) {
        if (r == null) return "没探测";
        if (r.ok()) return "127.0.0.1:" + r.port + "（" + r.detail + "）";
        return r.detail;
    }

    /** 供界面展示：读一下当前回环监听端口数量，不握手。 */
    public static String listeningSummary() {
        List<Integer> ls = loopbackListeningPorts();
        if (ls.isEmpty()) return "读不到回环监听端口";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < ls.size() && i < 12; i++) {
            if (i > 0) sb.append(' ');
            sb.append(ls.get(i));
        }
        if (ls.size() > 12) sb.append(" …");
        return ls.size() + " 个：" + sb;
    }

    /** 读一行文本文件，出错给空串。 */
    public static String readLineSafe(File f) {
        BufferedReader r = null;
        try {
            if (f == null || !f.canRead()) return "";
            r = new BufferedReader(new FileReader(f));
            String s = r.readLine();
            return s == null ? "" : s.trim();
        } catch (Throwable t) {
            return "";
        } finally {
            close(r);
        }
    }

    /** 读全部文本，出错给空串。 */
    public static String readAllSafe(File f) {
        BufferedReader r = null;
        StringBuilder sb = new StringBuilder();
        try {
            if (f == null || !f.canRead()) return "";
            r = new BufferedReader(new FileReader(f));
            String s;
            while ((s = r.readLine()) != null) {
                sb.append(s).append('\n');
            }
        } catch (Throwable ignored) {
        } finally {
            close(r);
        }
        return sb.toString();
    }

    /** 简单拼串工具。 */
    public static String join(List<Integer> xs) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < xs.size(); i++) {
            if (i > 0) sb.append(' ');
            sb.append(xs.get(i));
        }
        return sb.toString();
    }

    /** 未使用的占位，保持工具类单一职责。 */
    static String unsupported(InputStreamReader ignored) { return ""; }
}
