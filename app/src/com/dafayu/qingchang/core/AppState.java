package com.dafayu.qingchang.core;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 应用状态采集。
 *
 * 一次连接里跑三条命令，拼成一张表：
 *  1. pm list packages -3 -U / -s -U   包名 + uid
 *  2. ps -A -o UID                     每个 uid 的进程数
 *  3. for ... am get-standby-bucket    每个包的待机桶
 *
 * 不逐包开连接——80 个包逐条问会慢到没法用。
 */
public final class AppState {

    /** 状态：未运行 */
    public static final int STOPPED = 0;
    /** 状态：待机中（桶 40/45） */
    public static final int STANDBY = 1;
    /** 状态：运行中 */
    public static final int RUNNING = 2;

    public static final class Item {
        public final String pkg;
        public final int uid;
        public int procs;      // 同 uid 进程数
        public int bucket;     // 待机桶，-1 未知
        public long runSec;    // 已运行秒数，0 表示没在跑
        public long sizeKb;    // 占用大小 KB，0 表示没查
        public Item(String pkg, int uid) {
            this.pkg = pkg;
            this.uid = uid;
            this.procs = 0;
            this.bucket = -1;
            this.runSec = 0;
            this.sizeKb = 0;
        }

        /** 运行时长，人话。 */
        public String uptimeText() {
            if (runSec <= 0) return "";
            long s = runSec;
            long d = s / 86400; s %= 86400;
            long h = s / 3600;  s %= 3600;
            long m = s / 60;
            if (d > 0) return d + "天" + h + "时";
            if (h > 0) return h + "时" + m + "分";
            return m + "分";
        }

        /** 占用大小，人话。 */
        public String sizeText() {
            if (sizeKb <= 0) return "";
            if (sizeKb >= 1024L * 1024) return String.format("%.1fG", sizeKb / 1048576.0);
            if (sizeKb >= 1024) return String.format("%.0fM", sizeKb / 1024.0);
            return sizeKb + "K";
        }

        /** 归到三档。 */
        public int state() {
            if (procs <= 0) return STOPPED;
            if (bucket == 40 || bucket == 45) return STANDBY;
            return RUNNING;
        }
    }

    private AppState() {}

    /** 采集某一页（系统/用户）的状态。守护进程优先。 */
    public static List<Item> collect(Shell sh, boolean system) {
        // 快路径：守护进程一次给全
        long t0 = System.currentTimeMillis();
        List<Item> fast = DaemonClient.snapshot(system);
        long dt = System.currentTimeMillis() - t0;
        android.util.Log.d("QC", "snapshot took " + dt + "ms n=" + (fast == null ? -1 : fast.size()));
        if (fast != null && !fast.isEmpty()) return fast;

        List<Item> out = new ArrayList<Item>();
        if (sh == null) return out;

        // 1) 包名 + uid
        String flag = system ? "-s" : "-3";
        String listText = sh.run("pm list packages " + flag + " -U");
        if (listText == null || listText.length() == 0) return out;

        Map<Integer, Item> byUid = new HashMap<Integer, Item>();
        String[] lines = listText.split("\n");
        for (int i = 0; i < lines.length; i++) {
            Item it = parseLine(lines[i]);
            if (it == null) continue;
            out.add(it);
            // uid 可能多值（共享 uid），都记下来
            byUid.put(Integer.valueOf(it.uid), it);
        }
        if (out.isEmpty()) return out;

        // 2) 进程数：一次 ps，按 uid 计数
        String psText = sh.run("ps -A -o UID");
        Map<Integer, Integer> procs = new HashMap<Integer, Integer>();
        if (psText != null) {
            String[] pl = psText.split("\n");
            for (int i = 0; i < pl.length; i++) {
                String t = pl[i].trim();
                if (t.length() == 0) continue;
                if (t.equalsIgnoreCase("UID")) continue;
                int u = parseInt(t, -1);
                if (u < 0) continue;
                Integer k = Integer.valueOf(u);
                Integer c = procs.get(k);
                procs.put(k, Integer.valueOf(c == null ? 1 : c.intValue() + 1));
            }
        }

        // 3) 待机桶
        Map<String, Integer> buckets = collectBuckets(sh, out);

        // 填回去
        for (int i = 0; i < out.size(); i++) {
            Item it = out.get(i);
            Integer c = procs.get(Integer.valueOf(it.uid));
            it.procs = c == null ? 0 : c.intValue();
            Integer b = buckets.get(it.pkg);
            it.bucket = b == null ? -1 : b.intValue();
        }
        return out;
    }

    /**
     * 拿待机桶。优先走守护进程（Binder 直连，微秒级），
     * 守护进程不在才退回逐包 cmd 循环（约 3 秒）。
     */
    static Map<String, Integer> collectBuckets(Shell sh, List<Item> items) {
        Map<String, Integer> buckets = new HashMap<String, Integer>();
        List<String> pkgs = new ArrayList<String>();
        for (int i = 0; i < items.size(); i++) pkgs.add(items.get(i).pkg);

        // ---- 快路径：守护进程 ----
        int[] fast = DaemonClient.buckets(pkgs);
        if (fast != null && fast.length == pkgs.size()) {
            for (int i = 0; i < pkgs.size(); i++) {
                buckets.put(pkgs.get(i), Integer.valueOf(fast[i]));
            }
            return buckets;
        }

        // ---- 慢路径：cmd 循环 ----
        StringBuilder cmd = new StringBuilder();
        cmd.append("for p in");
        for (int i = 0; i < pkgs.size(); i++) cmd.append(' ').append(pkgs.get(i));
        cmd.append("; do echo \"$p|$(cmd activity get-standby-bucket $p 2>/dev/null)\"; done");
        String bucketText = sh.run(cmd.toString());
        if (bucketText != null) {
            String[] bl = bucketText.split("\n");
            for (int i = 0; i < bl.length; i++) {
                String t = bl[i].trim();
                int bar = t.indexOf('|');
                if (bar <= 0) continue;
                String pkg = t.substring(0, bar).trim();
                int b = parseInt(t.substring(bar + 1).trim(), -1);
                if (pkg.length() > 0) buckets.put(pkg, Integer.valueOf(b));
            }
        }
        return buckets;
    }

    /** 解析 "package:com.x uid:10377,99910377"。 */
    static Item parseLine(String raw) {
        if (raw == null) return null;
        String l = raw.trim();
        if (!l.startsWith("package:")) return null;
        String rest = l.substring(8);
        String pkg = rest;
        int uid = -1;
        int sp = rest.indexOf(' ');
        if (sp > 0) {
            pkg = rest.substring(0, sp).trim();
            String tail = rest.substring(sp + 1).trim();
            if (tail.startsWith("uid:")) {
                String u = tail.substring(4).trim();
                int comma = u.indexOf(',');
                if (comma > 0) u = u.substring(0, comma);
                uid = parseInt(u, -1);
            }
        }
        if (pkg.length() == 0) return null;
        return new Item(pkg, uid);
    }

    static int parseInt(String s, int def) {
        if (s == null) return def;
        try { return Integer.parseInt(s.trim()); } catch (Throwable t) { return def; }
    }

    /** 状态中文名。 */
    public static String label(int state) {
        if (state == RUNNING) return "运行中";
        if (state == STANDBY) return "待机中";
        return "未运行";
    }
}
