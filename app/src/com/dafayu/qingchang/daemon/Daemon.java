package com.dafayu.qingchang.daemon;

import android.app.AppOpsManager;
import android.app.usage.UsageStatsManager;
import android.content.Context;
import android.os.Binder;
import android.os.Process;
import android.os.UserHandle;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.PrintWriter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.lang.reflect.Method;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;

/**
 * 常驻守护进程。
 *
 * 由 shell 身份通过 app_process 启动，主线程起一个本地端口听命令。
 * 进程活着期间直接用 Binder 系统服务办事，不启动 cmd / am，所以没有进程启动开销。
 *
 * 启动：
 *   CLASSPATH=<apk 路径> app_process /system/bin --nice-name=qingchang_daemon \
 *       com.dafayu.qingchang.daemon.Daemon
 */
public final class Daemon {

    /** 监听端口。固定值，App 侧知道来这儿找。 */
    public static final int PORT = 45301;

    private static Context sCtx;

    private Daemon() {}

    public static void main(String[] args) {
        int uid = Process.myUid();
        System.out.println("QC_DAEMON_START uid=" + uid);
        log("守护进程启动 uid=" + uid);
        System.out.flush();

        // 尽力弄到一个 Context：构造系统 Context 需要反射，拿不到就直接听端口，
        // 退化成只回 pong，方便排查。
        try {
            sCtx = buildContext();
            System.out.println("QC_DAEMON_CTX=" + (sCtx == null ? "null" : "ok"));
        } catch (Throwable t) {
            System.out.println("QC_DAEMON_CTX_ERR=" + t);
        }
        System.out.flush();

        serve();
    }

    /** 起本地端口，逐条处理命令。 */
    private static void serve() {
        ServerSocket ss = null;
        try {
            ss = new ServerSocket(PORT, 8, InetAddress.getByName("127.0.0.1"));
            System.out.println("QC_DAEMON_LISTEN=" + PORT);
            System.out.flush();
        } catch (Throwable t) {
            System.out.println("QC_DAEMON_LISTEN_ERR=" + t);
            System.out.flush();
            // 监听失败不要退出：让调用方知道进程还在，问题在端口
            try { Thread.sleep(2000); } catch (Throwable ignored) {}
            System.exit(3);
        }

        while (true) {
            try {
                final Socket s = ss.accept();
                // 每条连接单独一个线程：查大小这种慢活不能把快照堵住
                Thread t = new Thread(new ConnWorker(s), "qc-conn");
                t.setDaemon(true);
                t.start();
            } catch (Throwable t) {
                // accept 失败不致命
            }
        }
    }

    /** 每条连接的处理体。 */
    static class ConnWorker implements Runnable {
        private final Socket mSock;
        ConnWorker(Socket s) { mSock = s; }
        @Override public void run() {
            try { handle(mSock); } catch (Throwable ignored) {}
            finally { close(mSock); }
        }
    }

    /** 一条命令一行，回一行一行的结果。 */
    private static void handle(Socket s) {
        BufferedReader in = null;
        OutputStream out = null;
        try {
            s.setSoTimeout(8000);
            in = new BufferedReader(new InputStreamReader(s.getInputStream(), "UTF-8"));
            out = s.getOutputStream();
            String line;
            while ((line = in.readLine()) != null) {
                String resp = dispatch(line.trim());
                out.write((resp + "\n").getBytes("UTF-8"));
                out.flush();
                if ("bye".equals(line.trim())) break;
            }
        } catch (Throwable ignored) {
        }
    }

    /** 命令分发。 */
    private static String dispatch(String cmd) {
        if (cmd.startsWith("ping")) return "pong uid=" + Process.myUid();
        if (cmd.startsWith("bucket ")) return bucket(cmd.substring(7).trim());
        if (cmd.startsWith("uid ")) return uidOf(cmd.substring(4).trim());
        if (cmd.startsWith("version")) return "qc-daemon 1";
        if (cmd.equals("bye")) return "ok bye";
        if (cmd.startsWith("dump")) return dumpMethods();
        if (cmd.startsWith("probe")) return probeObservers();
        if (cmd.startsWith("snapshot")) return snapshot(cmd.length() > 8 ? cmd.substring(8).trim() : "");
        if (cmd.startsWith("procdbg")) return procDebug();
        if (cmd.startsWith("size ")) return sizeOf(cmd.substring(5).trim());
        if (cmd.startsWith("sizes ")) return sizeBatch(cmd.substring(6).trim());
        if (cmd.startsWith("suppress ")) return suppressManual(cmd.substring(9).trim());
        if (cmd.startsWith("unstandby ")) return unstandby(cmd.substring(10).trim());
        if (cmd.startsWith("launch ")) return launch(cmd.substring(7).trim());
        if (cmd.startsWith("appinfo ")) return appInfo(cmd.substring(8).trim());
        if (cmd.startsWith("targets")) return targetsCmd(cmd.length() > 7 ? cmd.substring(7).trim() : "");
        if (cmd.startsWith("opsonly")) return opsOnlyCmd(cmd.length() > 7 ? cmd.substring(7).trim() : "");
        if (cmd.startsWith("loop")) return loopCmd(cmd.length() > 4 ? cmd.substring(4).trim() : "");
        if (cmd.startsWith("log ")) return dumpLog(parseIntSafe(cmd.substring(4).trim(), 100));
        if (cmd.equals("log")) return dumpLog(100);
        if (cmd.startsWith("logdays")) return listDays();
        if (cmd.startsWith("logday")) {
            String rest = cmd.length() > 6 ? cmd.substring(6).trim() : "";
            String day = rest;
            int lim = 500;
            int sp = rest.indexOf(' ');
            if (sp > 0) {
                day = rest.substring(0, sp).trim();
                try { lim = Integer.parseInt(rest.substring(sp + 1).trim()); }
                catch (Throwable ignored) {}
            }
            return readDay(day, Math.max(1, Math.min(5000, lim)));
        }
        if (cmd.equals("logclear")) {
            synchronized (sLogLock) { sLog.clear(); }
            try {
                java.io.File f = new java.io.File(LOG_DIR, "dt-" + today() + ".log");
                new java.io.PrintWriter(new java.io.FileWriter(f, false)).close();
            } catch (Throwable ignored) {}
            return "ok cleared";
        }
        return "err unknown";
    }

    /** 直接拿 usagestats 的 Binder，不依赖 Context。 */
    private static Object usageStats() {
        if (sUsage != null) return sUsage;
        try {
            Class<?> sm = Class.forName("android.os.ServiceManager");
            Method get = sm.getMethod("getService", String.class);
            Object binder = get.invoke(null, "usagestats");
            if (binder == null) return null;
            Class<?> stub = Class.forName("android.app.usage.IUsageStatsManager$Stub");
            Method as = stub.getMethod("asInterface", android.os.IBinder.class);
            sUsage = as.invoke(null, binder);
        } catch (Throwable t) {
            sUsage = null;
        }
        return sUsage;
    }

    private static Object sUsage;

    /** 读待机桶。失败给 -1。 */
    private static String bucket(String pkg) {
        if (pkg.length() == 0) return "err nopkg";

        // 1) Binder 直连 IUsageStatsManager
        try {
            Object svc = usageStats();
            if (svc != null) {
                Method m = svc.getClass().getMethod("getAppStandbyBucket",
                        String.class, String.class, int.class);
                Object r = m.invoke(svc, pkg, "com.android.shell", Integer.valueOf(0));
                if (r instanceof Integer) return "ok " + r;
            }
        } catch (Throwable t) {
            lastErr = t.getClass().getSimpleName() + ":" + t.getMessage();
        }

        // 2) 万一有 Context，退回 UsageStatsManager
        try {
            if (sCtx != null) {
                UsageStatsManager um = (UsageStatsManager)
                        sCtx.getSystemService(Context.USAGE_STATS_SERVICE);
                if (um != null) {
                    Method m = UsageStatsManager.class.getMethod(
                            "getAppStandbyBucket", String.class, int.class);
                    Object r = m.invoke(um, pkg, Integer.valueOf(0));
                    if (r instanceof Integer) return "ok " + r;
                }
            }
        } catch (Throwable t2) {
            if (lastErr.length() == 0) lastErr = t2.getClass().getSimpleName();
        }
        return "-1 err=" + lastErr;
    }

    private static volatile String lastErr = "";

    /* ---------------- 日志 ---------------- */

    private static final int LOG_MAX = 2000;
    private static final java.util.ArrayDeque<String> sLog =
            new java.util.ArrayDeque<String>();
    private static final Object sLogLock = new Object();
    /** 日志目录：按天分文件，保留 30 天。 */
    private static final String LOG_DIR = "/data/local/tmp/qc_logs";
    private static final int KEEP_DAYS = 30;
    private static volatile String sCurDay = "";

    static void log(String msg) {
        String line = stamp() + " " + msg;
        synchronized (sLogLock) {
            sLog.addLast(line);
            while (sLog.size() > LOG_MAX) sLog.removeFirst();
        }
        // 按天落盘
        appendToDayFile(line);
    }

    /** 当前日期字符串 2026-12-04 */
    private static String today() {
        return new java.text.SimpleDateFormat("yyyy-MM-dd").format(new java.util.Date());
    }

    /** 把一行追加到当天文件。 */
    private static void appendToDayFile(String line) {
        try {
            String day = today();
            if (!day.equals(sCurDay)) {
                sCurDay = day;
                ensureDir();
                pruneOld();
            }
            java.io.File f = new java.io.File(LOG_DIR, "dt-" + day + ".log");
            java.io.PrintWriter w = new java.io.PrintWriter(
                    new java.io.FileWriter(f, true), true);
            w.println(line);
            w.close();
        } catch (Throwable ignored) {}
    }

    private static void ensureDir() {
        try {
            java.io.File d = new java.io.File(LOG_DIR);
            if (!d.exists()) d.mkdirs();
        } catch (Throwable ignored) {}
    }

    /** 删掉超过 KEEP_DAYS 天的日志文件。 */
    private static void pruneOld() {
        try {
            java.io.File d = new java.io.File(LOG_DIR);
            String[] names = d.list();
            if (names == null) return;
            long cutoff = System.currentTimeMillis() - KEEP_DAYS * 86400000L;
            for (int i = 0; i < names.length; i++) {
                String n = names[i];
                if (!n.startsWith("dt-") || !n.endsWith(".log")) continue;
                java.io.File f = new java.io.File(d, n);
                if (f.lastModified() < cutoff) f.delete();
            }
        } catch (Throwable ignored) {}
    }

    /** 列出有日志的日期，新的在前。 */
    private static String listDays() {
        ensureDir();
        StringBuilder sb = new StringBuilder();
        try {
            java.io.File d = new java.io.File(LOG_DIR);
            String[] names = d.list();
            if (names == null) return "";
            java.util.List<String> days = new ArrayList<String>();
            for (int i = 0; i < names.length; i++) {
                String n = names[i];
                if (n.startsWith("dt-") && n.endsWith(".log")) {
                    days.add(n.substring(3, n.length() - 4));
                }
            }
            java.util.Collections.sort(days);
            for (int i = days.size() - 1; i >= 0; i--) {
                sb.append(days.get(i)).append('\n');
            }
        } catch (Throwable ignored) {}
        return sb.toString();
    }

    /** 读某天的日志，从尾往前取最多 limit 行。 */
    private static String readDay(String day, int limit) {
        if (day == null || day.length() == 0) day = today();
        java.io.File f = new java.io.File(LOG_DIR, "dt-" + day + ".log");
        if (!f.canRead()) return "";
        java.util.ArrayDeque<String> tail = new java.util.ArrayDeque<String>();
        java.io.BufferedReader r = null;
        try {
            r = new java.io.BufferedReader(new java.io.FileReader(f));
            String line;
            while ((line = r.readLine()) != null) {
                tail.addLast(line);
                while (tail.size() > limit) tail.removeFirst();
            }
        } catch (Throwable ignored) {
        } finally {
            if (r != null) try { r.close(); } catch (Throwable ignored) {}
        }
        StringBuilder sb = new StringBuilder();
        for (java.util.Iterator<String> it = tail.iterator(); it.hasNext(); ) {
            sb.append(it.next()).append('\n');
        }
        return sb.toString();
    }

    /**
     * 记一条压制动作，结构化：ACT|包名|结果|说明
     * 结果取值：ok=压成 / skip=跳过 / fail=失败
     */
    /** 每个包上次记录的动作，用来去重，避免每 5 秒刷同样的行。 */
    private static final Map<String, String> sActSeen = new HashMap<String, String>();

    static void act(String pkg, String result, String detail) {
        act(pkg, result, detail, false);
    }

    /**
     * force=true 用于手动压制：用户主动点的，每次都记，不去重。
     * force=false 用于自动循环：同样的结果不重复刷屏。
     */
    static void act(String pkg, String result, String detail, boolean force) {
        String key = result + "|" + detail;
        String prev = sActSeen.get(pkg);
        if (!force && key.equals(prev)) return;
        sActSeen.put(pkg, key);
        log("ACT|" + pkg + "|" + result + "|" + detail);
    }

    private static String stamp() {
        java.text.SimpleDateFormat f = new java.text.SimpleDateFormat("MM-dd HH:mm:ss");
        return "[" + f.format(new java.util.Date()) + "]";
    }

    private static String dumpLog(int n) {
        StringBuilder sb = new StringBuilder();
        synchronized (sLogLock) {
            int size = sLog.size();
            int skip = Math.max(0, size - n);
            int i = 0;
            for (java.util.Iterator<String> it = sLog.iterator(); it.hasNext(); ) {
                String l = it.next();
                if (i++ < skip) continue;
                sb.append(l).append('\n');
            }
        }
        return sb.toString();
    }

    /* ---------------- 自动压制（A） ---------------- */

    /** 只禁权限、不进待机的名单（微信这类）。 */
    private static volatile String[] sOpsOnly = {};

    /** 目标应用。沿用 v23 的 TARGETS。 */
    private static volatile String[] sTargets = {
            "com.smile.gifmaker", "com.kugou.android"
    };

    /** 轮询间隔（秒）。5 秒一轮会让守护进程全天占 CPU，放宽到 30 秒。 */
    private static volatile int sInterval = 30;

    /** 自动压制线程是否在跑。 */
    private static volatile boolean sLoopOn = false;
    private static volatile int sLoopRounds = 0;
    private static volatile String sLoopLast = "";
    private static volatile long sLoopLastAt = 0;

    private static String targetsCmd(String arg) {
        if (arg.length() == 0) return join(sTargets);
        String[] parts = arg.split("[,\\s]+");
        List<String> keep = new ArrayList<String>();
        for (int i = 0; i < parts.length; i++) {
            String p = parts[i].trim();
            if (p.length() > 0) keep.add(p);
        }
        sTargets = keep.toArray(new String[keep.size()]);
        return "ok " + join(sTargets);
    }

    private static String opsOnlyCmd(String arg) {
        if (arg.length() == 0) return join(sOpsOnly);
        String[] parts = arg.split("[,\\s]+");
        List<String> keep = new ArrayList<String>();
        for (int i = 0; i < parts.length; i++) {
            String p = parts[i].trim();
            if (p.length() > 0) keep.add(p);
        }
        sOpsOnly = keep.toArray(new String[keep.size()]);
        return "ok " + join(sOpsOnly);
    }

    private static boolean inOpsOnly(String pkg) {
        String[] a = sOpsOnly;
        if (a == null) return false;
        for (int i = 0; i < a.length; i++) {
            if (a[i].equals(pkg)) return true;
        }
        return false;
    }

    private static String join(String[] a) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < a.length; i++) {
            if (i > 0) sb.append(' ');
            sb.append(a[i]);
        }
        return sb.toString();
    }

    /** loop start [间隔秒] / loop stop / loop status */
    private static String loopCmd(String arg) {
        if (arg.startsWith("stop")) {
            sLoopOn = false;
            return "ok stopped";
        }
        if (arg.startsWith("status")) {
            return "on=" + sLoopOn + " rounds=" + sLoopRounds
                    + " interval=" + sInterval + " last=" + sLoopLast
                    + " at=" + sLoopLastAt;
        }
        if (arg.startsWith("start")) {
            String rest = arg.substring(5).trim();
            if (rest.length() > 0) {
                try { sInterval = Math.max(2, Integer.parseInt(rest)); }
                catch (Throwable ignored) {}
            }
            if (!sLoopOn) {
                sLoopOn = true;
                Thread t = new Thread(new AutoLoop(), "qc-autoloop");
                t.setDaemon(true);
                t.start();
            }
            return "ok started interval=" + sInterval;
        }
        return "err loop usage";
    }

    /** 自动压制主循环。 */
    static class AutoLoop implements Runnable {
        @Override public void run() {
            while (sLoopOn) {
                long t0 = System.currentTimeMillis();
                try {
                    oneRound();
                } catch (Throwable t) {
                    sLoopLast = "EX " + t.getClass().getSimpleName();
                }
                sLoopRounds++;
                sLoopLastAt = System.currentTimeMillis();
                long spent = System.currentTimeMillis() - t0;
                long wait = sInterval * 1000L - spent;
                if (wait < 500) wait = 500;
                try { Thread.sleep(wait); } catch (Throwable ignored) {}
            }
        }
    }

    /** 游戏包。沿用 v23 的 GAME_PKGS。 */
    private static final String[] GAME_PKGS = {
            "com.tencent.tmgp.sgame", "com.tencent.mf.uam",
            "com.tencent.tmgp.dfm", "com.tencent.tmgp.pubgmhd",
            "com.netease.mrzh", "com.miHoYo.Yuanshen",
            "com.levelinfinite.sgameGlobal", "com.tencent.ig"
    };

    /** 每个包上次记过的结果，用来去重。 */
    private static final Map<String, String> sLastKey = new HashMap<String, String>();

    /** 上轮是不是在游戏里，用来只在切换时打日志。 */
    private static volatile boolean sInGame = false;

    /** 上一轮的“前台|播放集合”签名，用来避免每轮都落盘。 */
    private static volatile String sLastPlaySig = "";

    /** 压一遍目标清单。 */
    private static void oneRound() {
        String[] tg = sTargets;

        // 游戏让路：前台是游戏就整轮跳过
        String fg = foregroundPkg();
        if (isGame(fg)) {
            if (!sInGame) {
                sInGame = true;
                sLoopLast = "游戏在前台（" + fg + "），暂停压制";
                log("游戏在前台 " + fg + "，暂停压制");
            }
            return;
        }
        if (sInGame) {
            sInGame = false;
            sLoopLast = "已离开游戏，恢复压制";
            log("离开游戏，恢复压制");
            // 这一轮继续往下压，不等下一轮
        }

        if (tg == null || tg.length == 0) return;

        // 音频焦点 + 真实音轨：在放音的不压
        java.util.Set<String> playing = playingFocusPackages();
        // 只在播放集合变化时落盘，避免每轮都写一行同样的内容
        String playSig = fg + "|" + playing.toString();
        if (!playSig.equals(sLastPlaySig)) {
            sLastPlaySig = playSig;
            log("round playing=" + playing + " fg=" + fg);
        }

        StringBuilder log = new StringBuilder();
        for (int i = 0; i < tg.length; i++) {
            String pkg = tg[i];
            if (pkg.length() == 0) continue;
            // 正在前台用着的，绝不压
            if (pkg.equals(fg)) {
                log.append(pkg).append("=前台跳过 ");
                continue;
            }
            // 手里有音频焦点且确实在出声 → 不压
            if (playing.contains(pkg)) {
                log.append(pkg).append("=播放中跳过 ");
                String key0 = pkg + "|playing";
                if (!key0.equals(sLastKey.get(pkg))) {
                    sLastKey.put(pkg, key0);
                    act(pkg, "skip", "正在放声音，跳过不动");
                }
                continue;
            }
            String r = suppress(pkg);
            String w = firstWord(r);
            log.append(pkg).append('=').append(w).append(' ');
            // 只在结果变化时记一条，避免每 5 秒刷同样的行
            String key = pkg + "|" + r;
            String prev = sLastKey.get(pkg);
            if (!"noop".equals(w) && !key.equals(prev)) {
                sLastKey.put(pkg, key);
                Daemon.log(pkg + " " + r);
            }
        }
        sLoopLast = log.toString().trim();
    }

    /** 当前前台包名，取不到返回空串。 */
    private static String foregroundPkg() {
        String out = exec("dumpsys activity activities");
        if (out == null || out.length() == 0) return "";

        // topResumedActivity= 是当前最顶层且只有一条；ResumedActivity: 可能是历史任务里的旧记录，
        // 先取 top，拿不到再退回旧的。
        String p = pickActivityLine(out, "topResumedActivity=");
        if (p.length() > 0) return p;
        return pickActivityLine(out, "ResumedActivity:");
    }

    private static String pickActivityLine(String dump, String marker) {
        String[] lines = dump.split("\\n");
        for (int i = 0; i < lines.length; i++) {
            String l = lines[i];
            int k = l.indexOf(marker);
            if (k < 0) continue;
            int u = l.indexOf(" u0 ", k);
            if (u < 0) continue;
            String rest = l.substring(u + 4).trim();
            int slash = rest.indexOf('/');
            if (slash > 0) return rest.substring(0, slash).trim();
        }
        return "";
    }

    /**
     * 真正在出声、不该被压的包。
     *
     * 照 v23 的两段判断：
     *  1) audio_focus_holders —— 只在 "Audio Focus stack entries" 到空行之间找 pack:
     *  2) audio_tracks_real  —— 同一 uid 下 state:started 且 mutedState:none 的音轨数
     * 焦点在手且真实音轨 > 0 才算在放；焦点在手但音轨为 0 是伪焦点，照压。
     * 没有焦点的（比如切到后台的短视频）直接不保护。
     */
    private static java.util.Set<String> playingFocusPackages() {
        java.util.Set<String> out = new java.util.HashSet<String>();
        String outText = exec("dumpsys audio");
        if (outText == null || outText.length() == 0) return out;

        String[] lines = outText.split("\\n");

        // ---- 1) 焦点栈区间内的包 ----
        java.util.Set<String> focus = new java.util.HashSet<String>();
        boolean inFocus = false;
        for (int i = 0; i < lines.length; i++) {
            String l = lines[i];
            if (l.indexOf("Audio Focus stack entries") >= 0) { inFocus = true; continue; }
            if (inFocus && l.trim().length() == 0) { inFocus = false; continue; }
            if (!inFocus) continue;
            String p = pickPack(l);
            if (p.length() > 0) focus.add(p);
        }
        if (focus.isEmpty()) return out;

        // ---- 2) 每包按 uid 数真实音轨 ----
        for (java.util.Iterator<String> it = focus.iterator(); it.hasNext(); ) {
            String pkg = it.next();
            int uid = uidFromPm(pkg);
            if (uid <= 0) continue;
            int real = realTracks(lines, uid);
            log("audio focus " + pkg + " uid=" + uid + " realTracks=" + real);
            if (real > 0) out.add(pkg);
        }
        return out;
    }

    /** 从一行里抠出 pack: 后面的包名。 */
    private static String pickPack(String line) {
        String key = "pack: ";
        int k = line.indexOf(key);
        if (k < 0) return "";
        String rest = line.substring(k + key.length()).trim();
        int sp = rest.indexOf(' ');
        String p = sp > 0 ? rest.substring(0, sp) : rest;
        // 只认像包名的
        for (int i = 0; i < p.length(); i++) {
            char c = p.charAt(i);
            boolean ok = (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z')
                    || (c >= '0' && c <= '9') || c == '.' || c == '_';
            if (!ok) return "";
        }
        return p;
    }

    /** 数某 uid 下真正在出声的音轨：state:started 且 mutedState:none。 */
    private static int realTracks(String[] lines, int uid) {
        String needle = "u/pid:" + uid + "/";
        int c = 0;
        for (int i = 0; i < lines.length; i++) {
            String l = lines[i];
            if (l.indexOf("AudioPlaybackConfiguration") < 0) continue;
            if (l.indexOf(needle) < 0) continue;
            if (l.indexOf("state:started") < 0) continue;
            if (l.indexOf("mutedState:none") < 0) continue;
            c++;
        }
        return c;
    }

    private static boolean isGame(String pkg) {
        if (pkg == null || pkg.length() == 0) return false;
        for (int i = 0; i < GAME_PKGS.length; i++) {
            if (GAME_PKGS[i].equals(pkg)) return true;
        }
        return false;
    }

    private static int parseIntSafe(String v, int def) {
        try { return Integer.parseInt(v.trim()); } catch (Throwable t) { return def; }
    }

    private static String firstWord(String s) {
        if (s == null) return "";
        int sp = s.indexOf(' ');
        return sp > 0 ? s.substring(0, sp) : s;
    }

    /** 绝对不能碰的包（和 uid）。照 v23 的 KEEP_MUST。 */
    private static final String[] KEEP_MUST = {
            "com.android.systemui", "com.android.phone"
    };

    /** 保护 uid 集合，启动时算一次。 */
    private static java.util.Set<Integer> sProtectedUids;
    private static boolean sProtectedTried;

    private static java.util.Set<Integer> protectedUids() {
        if (sProtectedTried) return sProtectedUids;
        sProtectedTried = true;
        java.util.Set<Integer> set = new java.util.HashSet<Integer>();
        for (int i = 0; i < KEEP_MUST.length; i++) {
            int uid = uidOfInt(KEEP_MUST[i]);
            if (uid > 0) set.add(Integer.valueOf(uid));
        }
        sProtectedUids = set;
        return set;
    }

    private static int uidOfInt(String pkg) {
        try {
            return exec("pm list packages -U " + pkg) == null ? -1 : -1;
        } catch (Throwable t) {
            return -1;
        }
    }

    /**
     * 压制一个包。照 v23 的顺序：
     * 1) 与保护包同 uid → 整包不动
     * 2) 没进程 → 只压待机
     * 3) 有闹钟 → 待机 + 强停 + 再待机
     * 4) 没闹钟 → 只压待机
     */
    private static String suppress(String pkg) {
        return suppress(pkg, false);
    }

    private static String suppress(String pkg, boolean manual) {
        if (pkg.length() == 0) return "err nopkg";

        // 只禁权限、不进待机的名单：不碰桶，不杀进程
        if (inOpsOnly(pkg)) {
            return opsOnly(pkg);
        }

        // uid
        int uid = uidFromPm(pkg);
        if (uid <= 0) return "err nouid";

        // 1) 保护 uid 拦截
        java.util.Set<Integer> prot = protectedUids();
        if (prot.contains(Integer.valueOf(uid))) {
            act(pkg, "skip", "受保护的应用，没动", manual);
            return "noop 与受保护包共享 uid=" + uid;
        }

        // 进程数
        Map<Integer, Integer> procs = new HashMap<Integer, Integer>();
        readProc(procs, null);
        Integer pc = procs.get(Integer.valueOf(uid));
        int before = pc == null ? 0 : pc.intValue();

        if (before == 0) {
            standbyOnly(pkg);
            act(pkg, "ok", "本来就没在跑，已压到待机", manual);
            return "standby 没有进程在跑，已压回待机";
        }

        // 闹钟
        int alarm = alarmPresent(pkg);
        if (alarm == 2) {
            standbyOnly(pkg);
            act(pkg, "ok", "已压到待机（闹钟状态读不到，" + before + " 个进程没杀）", manual);
            return "standby 闹钟状态未知，已保守压到待机（" + before + " 进程未杀）";
        }
        if (alarm == 1) {
            standbyOnly(pkg);
            exec("cmd appops set " + pkg + " START_FOREGROUND deny");
            exec("am force-stop " + pkg);
            try { Thread.sleep(1500); } catch (Throwable ignored) {}
            int after = procCount(uid);
            standbyOnly(pkg);
            act(pkg, "ok", "有闹钟，已强制停止（进程 " + before + " → " + after + "）", manual);
            return "kill 有闹钟，已强制停止（" + before + " → " + after + "）";
        }
        standbyOnly(pkg);
        act(pkg, "ok", "已压到待机（" + before + " 个进程没杀）", manual);
        return "standby 无闹钟，已压到待机（" + before + " 进程未杀）";
    }

    /** 用户手动点的压制：每次都记日志。 */
    private static String suppressManual(String pkg) {
        String r = suppress(pkg, true);
        return r;
    }

    /** 打开应用（优先桌面入口）。 */
    private static String launch(String pkg) {
        if (pkg.length() == 0) return "err nopkg";
        String r = exec("monkey -p " + pkg + " -c android.intent.category.LAUNCHER 1");
        if (r != null && r.indexOf("No activities found") >= 0) {
            exec("cmd package resolve-activity --brief " + pkg);
            exec("am start -n " + pkg + "/.MainActivity");
        }
        return "ok launched";
    }

    /** 打开系统的应用信息页。 */
    private static String appInfo(String pkg) {
        if (pkg.length() == 0) return "err nopkg";
        exec("am start -a android.settings.APPLICATION_DETAILS_SETTINGS -d package:" + pkg);
        return "ok appinfo";
    }

    /** 解除压制：把桶拉回 active。 */
    private static String unstandby(String pkg) {
        if (pkg.length() == 0) return "err nopkg";
        try {
            Object svc = usageStats();
            if (svc != null) {
                Method m = null;
                Method[] ms = svc.getClass().getMethods();
                for (int i = 0; i < ms.length; i++) {
                    if (ms[i].getName().equals("setAppStandbyBucket")) { m = ms[i]; break; }
                }
                if (m != null) {
                    Class<?>[] ps = m.getParameterTypes();
                    if (ps.length == 3) {
                        StringBuilder sig = new StringBuilder();
                        for (int j = 0; j < ps.length; j++) sig.append(ps[j].getSimpleName()).append(' ');
                        log("setBucket sig=" + sig);
                        try {
                            m.invoke(svc, pkg, Integer.valueOf(10), Integer.valueOf(0));
                            return "ok";
                        } catch (Throwable e1) {
                            Throwable cause = e1.getCause() == null ? e1 : e1.getCause();
                            return "err " + cause.getClass().getSimpleName() + ":" + cause.getMessage();
                        }
                    }
                }
            }
        } catch (Throwable t) {
            return "err " + t.getClass().getSimpleName();
        }
        exec("cmd appops set " + pkg + " RUN_IN_BACKGROUND allow");
        return "ok";
    }

    /**
     * 只禁后台权限，不动待机桶。
     * 用于微信这类：能限制它后台，但不能让系统把它当待机应用掐掉推送。
     */
    private static String opsOnly(String pkg) {
        StringBuilder done = new StringBuilder();
        if (exec("cmd appops set " + pkg + " RUN_IN_BACKGROUND ignore") != null)
            done.append("后台限制 ");
        if (exec("cmd appops set " + pkg + " RUN_ANY_IN_BACKGROUND ignore") != null)
            done.append("后台唤醒限制 ");
        act(pkg, "ok", "已禁后台权限（没进待机、没杀进程）", false);
        return "opsonly 已禁后台权限（未进待机、未杀进程）";
    }

    /** 只压待机：一次 appops 调用 + 一次桶设置。 */
    private static void standbyOnly(String pkg) {
        exec("cmd appops set " + pkg + " RUN_IN_BACKGROUND ignore RUN_ANY_IN_BACKGROUND ignore");
        exec("cmd activity set-standby-bucket --user 0 " + pkg + " restricted");
    }

    /** 包名 -> uid。 */
    private static int uidFromPm(String pkg) {
        String out = exec("pm list packages -U " + pkg);
        if (out == null) return -1;
        String[] lines = out.split("\\n");
        for (int i = 0; i < lines.length; i++) {
            String l = lines[i].trim();
            if (!l.startsWith("package:")) continue;
            int ui = l.indexOf("uid:");
            if (ui < 0) continue;
            String u = l.substring(ui + 4);
            int comma = u.indexOf(',');
            if (comma > 0) u = u.substring(0, comma);
            try { return Integer.parseInt(u.trim()); } catch (Throwable ignored) {}
        }
        return -1;
    }

    /** 数某 uid 的进程。 */
    private static int procCount(int uid) {
        Map<Integer, Integer> m = new HashMap<Integer, Integer>();
        readProc(m, null);
        Integer c = m.get(Integer.valueOf(uid));
        return c == null ? 0 : c.intValue();
    }

    /** 有没有闹钟：1 有，0 没有，2 未知。 */
    private static int alarmPresent(String pkg) {
        String out = exec("dumpsys alarm");
        if (out == null || out.length() == 0) return 2;
        // 只认 alarm 行的格式 tag=*walarm*:pkg/.Recv
        String[] lines = out.split("\\n");
        for (int i = 0; i < lines.length; i++) {
            String l = lines[i];
            if (l.indexOf(pkg + "/") >= 0 && l.indexOf("tag=") >= 0) return 1;
        }
        return 0;
    }

    /** 单包大小（KB）：APK 目录 + 数据目录。 */
    private static String sizeOf(String pkg) {
        long kb = 0;
        try {
            String path = exec("pm path " + pkg);
            if (path != null) {
                String[] ls = path.split("\\n");
                for (int i = 0; i < ls.length; i++) {
                    String l = ls[i].trim();
                    if (!l.startsWith("package:")) continue;
                    String apk = l.substring(8);
                    int slash = apk.lastIndexOf('/');
                    if (slash > 0) {
                        kb += dirSizeKb(new java.io.File(apk.substring(0, slash)), 0);
                    }
                }
            }
        } catch (Throwable ignored) {}
        // 数据目录（可读时才算）
        try {
            kb += dirSizeKb(new java.io.File("/data/data/" + pkg), 0);
        } catch (Throwable ignored) {}
        return String.valueOf(kb);
    }

    /** 批量算大小，参数是逗号分隔的包名。 */
    private static String sizeBatch(String csv) {
        StringBuilder sb = new StringBuilder();
        if (csv.length() == 0) return "";
        String[] ps = csv.split(",");
        for (int i = 0; i < ps.length; i++) {
            String p = ps[i].trim();
            if (p.length() == 0) continue;
            sb.append(p).append(' ').append(sizeOf(p)).append('\n');
        }
        return sb.toString();
    }

    /** 排查 /proc 读取。 */
    private static String procDebug() {
        StringBuilder sb = new StringBuilder();
        java.io.File dir = new java.io.File("/proc");
        String[] names = dir.list();
        sb.append("list=").append(names == null ? "null" : String.valueOf(names.length)).append(' ');
        sb.append("canRead=").append(dir.canRead()).append(' ');
        Map<Integer, Integer> m = new HashMap<Integer, Integer>();
        readProcUids(m);
        sb.append("uids=").append(m.size()).append(' ');
        if (names != null && names.length > 2) {
            sb.append("sample=");
            int shown = 0;
            for (int i = 0; i < names.length && shown < 3; i++) {
                String n = names[i];
                if (n.length() == 0 || n.charAt(0) < '0' || n.charAt(0) > '9') continue;
                try {
                    java.io.BufferedReader r = new java.io.BufferedReader(
                            new java.io.FileReader("/proc/" + n + "/status"));
                    String line;
                    while ((line = r.readLine()) != null) {
                        if (line.startsWith("Uid:")) {
                            sb.append(n).append(':').append(line.substring(4).trim()).append(';');
                            break;
                        }
                    }
                    r.close();
                } catch (Throwable t) {
                    sb.append(n).append(":ERR").append(t.getClass().getSimpleName()).append(';');
                }
                shown++;
            }
        }
        return sb.toString();
    }

    /**
     * 一次返回全量快照：每行 "包名 uid 进程数 桶号"。
     * 参数 "system" 取系统包，否则第三方包。
     */
    private static String snapshot(String which) {
        StringBuilder sb = new StringBuilder();
        // 1) 一次遍历 /proc：进程数 + 最早启动时间
        Map<Integer, Integer> procs = new HashMap<Integer, Integer>();
        Map<Integer, Long> starts = new HashMap<Integer, Long>();
        readProc(procs, starts);
        double up = uptimeSec();
        final double hz = 100.0;   // 常见 HZ；偏差不影响量级

        // 2) 包列表：走 pm 命令（守护进程里没有 PackageManager 时用它）
        String list = exec("pm list packages " + (which.startsWith("system") ? "-s -U" : "-3 -U"));
        if (list == null) return "err nolist";

        String[] lines = list.split("\n");
        List<String[]> rows = new ArrayList<String[]>();
        for (int i = 0; i < lines.length; i++) {
            String l = lines[i].trim();
            if (!l.startsWith("package:")) continue;
            String rest = l.substring(8);
            String pkg = rest;
            int uid = -1;
            int sp = rest.indexOf(' ');
            if (sp > 0) {
                pkg = rest.substring(0, sp);
                String tail = rest.substring(sp + 1).trim();
                if (tail.startsWith("uid:")) {
                    String u = tail.substring(4);
                    int c = u.indexOf(',');
                    if (c > 0) u = u.substring(0, c);
                    try { uid = Integer.parseInt(u.trim()); } catch (Throwable t) { uid = -1; }
                }
            }
            if (pkg.length() == 0) continue;
            rows.add(new String[]{pkg, String.valueOf(uid)});
        }

        // 3) 桶号：Binder 直连
        int[] buckets = new int[rows.size()];
        for (int i = 0; i < rows.size(); i++) {
            buckets[i] = queryBucket(rows.get(i)[0]);
        }

        for (int i = 0; i < rows.size(); i++) {
            int uid = -1;
            try { uid = Integer.parseInt(rows.get(i)[1]); } catch (Throwable ignored) {}
            Integer p = procs.get(Integer.valueOf(uid));
            int procCount = p == null ? 0 : p.intValue();

            long runSec = 0;
            Long st = starts.get(Integer.valueOf(uid));
            if (st != null && up > 0) {
                double startSec = st.longValue() / hz;
                double v = up - startSec;
                if (v > 0) runSec = (long) v;
            }
            if (procCount == 0) runSec = 0;

            sb.append(rows.get(i)[0]).append(' ')
              .append(uid).append(' ')
              .append(procCount).append(' ')
              .append(buckets[i]).append(' ')
              .append(runSec).append('\n');
        }
        return sb.toString();
    }

    /** uid -> 进程数 */
    private static void readProcUids(Map<Integer, Integer> out) {
        readProc(out, null);
    }

    /** uid -> 最早启动的进程 starttime（jiffies）。 */
    private static void readProcStarts(Map<Integer, Long> out) {
        readProc(null, out);
    }

    /** 一次遍历 /proc，同时统计进程数和最早启动时间。 */
    private static void readProc(Map<Integer, Integer> counts, Map<Integer, Long> starts) {
        java.io.File dir = new java.io.File("/proc");
        String[] names = dir.list();
        if (names == null) return;
        for (int i = 0; i < names.length; i++) {
            String n = names[i];
            if (n.length() == 0 || n.charAt(0) < '0' || n.charAt(0) > '9') continue;
            int uid = -1;
            try {
                java.io.BufferedReader r = new java.io.BufferedReader(
                        new java.io.FileReader("/proc/" + n + "/status"));
                String line;
                while ((line = r.readLine()) != null) {
                    if (line.startsWith("Uid:")) {
                        String[] parts = line.substring(4).trim().split("\\s+");
                        if (parts.length > 0) uid = Integer.parseInt(parts[0]);
                        break;
                    }
                }
                r.close();
            } catch (Throwable ignored) {
                continue;
            }
            if (uid < 0) continue;
            Integer k = Integer.valueOf(uid);

            if (counts != null) {
                Integer c = counts.get(k);
                counts.put(k, Integer.valueOf(c == null ? 1 : c.intValue() + 1));
            }
            if (starts != null) {
                long st = readStartTime("/proc/" + n + "/stat");
                if (st > 0) {
                    Long cur = starts.get(k);
                    if (cur == null || st < cur.longValue()) starts.put(k, Long.valueOf(st));
                }
            }
        }
    }

    /** /proc/<pid>/stat 第 22 项：进程启动时刻（单位 jiffies）。 */
    private static long readStartTime(String path) {
        try {
            java.io.BufferedReader r = new java.io.BufferedReader(new java.io.FileReader(path));
            String line = r.readLine();
            r.close();
            if (line == null) return -1;
            int rp = line.lastIndexOf(')');
            if (rp < 0) return -1;
            String[] f = line.substring(rp + 2).split("\\s+");
            // comm 之后从 state 开始，第 22 项在这里是下标 19
            if (f.length <= 19) return -1;
            return Long.parseLong(f[19]);
        } catch (Throwable t) {
            return -1;
        }
    }

    /** 读 /proc/uptime 的秒数。 */
    private static double uptimeSec() {
        try {
            java.io.BufferedReader r = new java.io.BufferedReader(new java.io.FileReader("/proc/uptime"));
            String line = r.readLine();
            r.close();
            if (line == null) return -1;
            int sp = line.indexOf(' ');
            String v = sp > 0 ? line.substring(0, sp) : line;
            return Double.parseDouble(v);
        } catch (Throwable t) {
            return -1;
        }
    }

    /** 递归算目录大小（KB）。 */
    private static long dirSizeKb(java.io.File f, int depth) {
        if (f == null || depth > 8) return 0;
        try {
            if (f.isFile()) return f.length() / 1024;
            java.io.File[] kids = f.listFiles();
            if (kids == null) return 0;
            long sum = 0;
            for (int i = 0; i < kids.length; i++) sum += dirSizeKb(kids[i], depth + 1);
            return sum;
        } catch (Throwable t) {
            return 0;
        }
    }

    /** 跑一条 shell 命令，返回 stdout。 */
    private static String exec(String cmd) {
        try {
            java.lang.Process p = Runtime.getRuntime().exec(new String[]{"/system/bin/sh", "-c", cmd});
            java.io.BufferedReader r = new java.io.BufferedReader(
                    new java.io.InputStreamReader(p.getInputStream(), "UTF-8"));
            StringBuilder sb = new StringBuilder();
            String line;
            while ((line = r.readLine()) != null) sb.append(line).append('\n');
            r.close();
            p.waitFor();
            return sb.toString();
        } catch (Throwable t) {
            return null;
        }
    }

    /** 单包查桶，返回 -1 表示失败。 */
    private static int queryBucket(String pkg) {
        try {
            Object svc = usageStats();
            if (svc != null) {
                Method m = svc.getClass().getMethod("getAppStandbyBucket",
                        String.class, String.class, int.class);
                Object r = m.invoke(svc, pkg, "com.android.shell", Integer.valueOf(0));
                if (r instanceof Integer) return ((Integer) r).intValue();
            }
        } catch (Throwable ignored) {}
        return -1;
    }

    /** 测 ActivityManager 的观察者接口能不能用（只测通不通，不注册）。 */
    private static String probeObservers() {
        StringBuilder sb = new StringBuilder();
        try {
            Class<?> sm = Class.forName("android.os.ServiceManager");
            Method get = sm.getMethod("getService", String.class);
            Object binder = get.invoke(null, "activity");
            if (binder == null) return "no activity svc";
            Class<?> stub = Class.forName("android.app.IActivityManager$Stub");
            Method as = stub.getMethod("asInterface", android.os.IBinder.class);
            Object am = as.invoke(null, binder);
            if (am == null) return "asInterface null";

            Method[] ms = am.getClass().getMethods();
            for (int i = 0; i < ms.length; i++) {
                String n = ms[i].getName().toLowerCase();
                if (n.indexOf("observer") >= 0 && (n.indexOf("register") >= 0 || n.indexOf("uid") >= 0)) {
                    sb.append(ms[i].getName()).append('(');
                    Class<?>[] ps = ms[i].getParameterTypes();
                    for (int j = 0; j < ps.length; j++) {
                        if (j > 0) sb.append(',');
                        sb.append(ps[j].getSimpleName());
                    }
                    sb.append(") ");
                }
            }
        } catch (Throwable t) {
            return "probe err " + t.getClass().getSimpleName() + ":" + t.getMessage();
        }
        return sb.length() == 0 ? "no observer method" : sb.toString();
    }

    /** 把所有与 standby/bucket 相关的方法签名打出来。 */
    private static String dumpMethods() {
        StringBuilder sb = new StringBuilder();
        try {
            Object svc = usageStats();
            if (svc == null) return "no svc";
            Method[] ms = svc.getClass().getMethods();
            for (int i = 0; i < ms.length; i++) {
                String n = ms[i].getName().toLowerCase();
                if (n.indexOf("standby") >= 0 || n.indexOf("bucket") >= 0) {
                    sb.append(ms[i].getName()).append('(');
                    Class<?>[] ps = ms[i].getParameterTypes();
                    for (int j = 0; j < ps.length; j++) {
                        if (j > 0) sb.append(',');
                        sb.append(ps[j].getSimpleName());
                    }
                    sb.append(") ");
                }
            }
        } catch (Throwable t) {
            return "dump err " + t;
        }
        return sb.length() == 0 ? "no match" : sb.toString();
    }

    private static Object sAppOps;
    private static boolean sAppOpsTried;

    private static Object getAppOpsService() {
        if (sAppOpsTried) return sAppOps;
        sAppOpsTried = true;
        try {
            Class<?> am = Class.forName("android.app.ActivityThread");
            Method cur = am.getMethod("currentActivityThread");
            Object thr = cur.invoke(null);
            Method getSvc = am.getMethod("getSystemService", String.class);
            sAppOps = getSvc.invoke(thr, Context.APP_OPS_SERVICE);
        } catch (Throwable ignored) {
            sAppOps = null;
        }
        return sAppOps;
    }

    /** 包名到 uid，走 PackageManager。 */
    private static String uidOf(String pkg) {
        if (sCtx == null) return "-1";
        try {
            int uid = sCtx.getPackageManager()
                    .getApplicationInfo(pkg, 0).uid;
            return String.valueOf(uid);
        } catch (Throwable t) {
            return "-1";
        }
    }

    /** 反射拿一个系统 Context。拿不到返回 null。 */
    private static Context buildContext() {
        try {
            Class<?> at = Class.forName("android.app.ActivityThread");
            Method cur = at.getMethod("currentActivityThread");
            Object thr = cur.invoke(null);
            if (thr == null) {
                Method sys = at.getMethod("systemMain");
                thr = sys.invoke(null);
            }
            Method getSys = at.getMethod("getSystemContext");
            return (Context) getSys.invoke(thr);
        } catch (Throwable t) {
            return null;
        }
    }

    private static void close(Socket s) {
        if (s != null) {
            try { s.close(); } catch (Throwable ignored) {}
        }
    }

    /** 占位，避免未使用告警。 */
    static Object unused() {
        return new Binder();
    }

    static Object unusedUser() {
        return UserHandle.getUserHandleForUid(0);
    }

    static Object unusedOps() {
        return AppOpsManager.MODE_ALLOWED;
    }
}
