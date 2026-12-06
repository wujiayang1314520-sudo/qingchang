package com.dafayu.qingchang;

import android.app.Activity;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import com.dafayu.qingchang.core.AdbBin;

/**
 * 无线调试配对页。
 *
 * 用户只要：打开系统「无线调试」→ 点「使用配对码配对设备」→ 把 6 位码填进来。
 * 端口自动扫，不用手抄。
 */
public class PairActivity extends Activity {

    private EditText mCode;
    private EditText mHostPort;
    private TextView mStatus;
    private TextView mHint;
    private final Handler mUi = new Handler(Looper.getMainLooper());
    private volatile boolean mBusy = false;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        setContentView(buildUi());
        prefill();
    }

    private View buildUi() {
        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(getColor(R.color.bg));

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(22), dp(26), dp(22), dp(22));

        TextView title = new TextView(this);
        title.setText("无线调试配对");
        title.setTextColor(getColor(R.color.gold));
        title.setTextSize(21);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        root.addView(title);

        mHint = new TextView(this);
        mHint.setTextSize(13);
        mHint.setTextColor(getColor(R.color.text_dim));
        mHint.setPadding(0, dp(14), 0, dp(4));
        mHint.setText("1. 设置 → 开发者选项 → 打开「无线调试」\n"
                + "2. 点「使用配对码配对设备」\n"
                + "3. 把 6 位配对码填在下面");
        root.addView(mHint);

        root.addView(label("配对地址"));
        mHostPort = new EditText(this);
        mHostPort.setSingleLine(true);
        mHostPort.setTextSize(15);
        mHostPort.setTextColor(getColor(R.color.text));
        mHostPort.setHintTextColor(getColor(R.color.text_dim));
        mHostPort.setHint("127.0.0.1:8902");
        styleBox(mHostPort);
        root.addView(mHostPort);

        root.addView(label("配对码"));
        mCode = new EditText(this);
        mCode.setSingleLine(true);
        mCode.setTextSize(18);
        mCode.setTextColor(getColor(R.color.gold));
        mCode.setHintTextColor(getColor(R.color.text_dim));
        mCode.setHint("6 位数字");
        mCode.setInputType(InputType.TYPE_CLASS_NUMBER);
        styleBox(mCode);
        root.addView(mCode);

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setPadding(0, dp(20), 0, 0);

        TextView scan = pill("自动找端口", false);
        scan.setOnClickListener(new ScanClick(this));
        row.addView(scan);

        TextView pair = pill("配对", true);
        pair.setOnClickListener(new PairClick(this));
        LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        plp.leftMargin = dp(10);
        row.addView(pair, plp);

        root.addView(row);

        TextView conn = pill("连接", true);
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        clp.topMargin = dp(10);
        conn.setOnClickListener(new ConnectClick(this));
        root.addView(conn, clp);

        mStatus = new TextView(this);
        mStatus.setTextSize(12);
        mStatus.setTextColor(getColor(R.color.text_dim));
        mStatus.setPadding(0, dp(18), 0, 0);
        mStatus.setText("等待操作");
        root.addView(mStatus);

        scroll.addView(root);
        return scroll;
    }

    private TextView label(String text) {
        TextView t = new TextView(this);
        t.setText(text);
        t.setTextSize(12);
        t.setTextColor(getColor(R.color.text_dim));
        t.setPadding(0, dp(16), 0, dp(6));
        return t;
    }

    private void styleBox(EditText e) {
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(getColor(R.color.bg_card));
        bg.setCornerRadius(dp(10));
        e.setBackground(bg);
        e.setPadding(dp(14), dp(12), dp(14), dp(12));
    }

    private TextView pill(String text, boolean primary) {
        TextView t = new TextView(this);
        t.setText(text);
        t.setTextSize(14);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setGravity(Gravity.CENTER);
        t.setPadding(dp(18), dp(11), dp(18), dp(11));
        GradientDrawable bg = new GradientDrawable();
        if (primary) {
            bg.setColor(getColor(R.color.gold));
            t.setTextColor(getColor(R.color.bg));
        } else {
            bg.setColor(getColor(R.color.bg_card));
            t.setTextColor(getColor(R.color.gold));
        }
        bg.setCornerRadius(dp(18));
        t.setBackground(bg);
        return t;
    }

    /** 预填：扫到的配对端口，或常见默认。 */
    private void prefill() {
        new Thread(new ScanTask(this, true)).start();
        // 顺手把 adb 二进制解出来，顺便验证能不能跑
        new Thread(new ExtractTask(this)).start();
    }

    static class ExtractTask implements Runnable {
        private final PairActivity h;
        ExtractTask(PairActivity host) { h = host; }
        @Override public void run() {
            AdbBin.Result r = AdbBin.run(h, 10000, "version");
            h.mUi.post(new ExtractApply(h, r));
        }
    }

    static class ExtractApply implements Runnable {
        private final PairActivity h;
        private final AdbBin.Result r;
        ExtractApply(PairActivity host, AdbBin.Result res) { h = host; r = res; }
        @Override public void run() {
            String t = r.text();
            if (t.indexOf("Android Debug Bridge") >= 0) {
                h.setStatus("adb 就绪：" + t.split("\n")[0]);
            } else {
                h.setStatus("adb 没起来：" + t);
            }
        }
    }

    /* ---------------- 回调 ---------------- */

    static class ScanClick implements View.OnClickListener {
        private final PairActivity h;
        ScanClick(PairActivity host) { h = host; }
        @Override public void onClick(View v) {
            h.setStatus("正在找配对端口…");
            new Thread(new ScanTask(h, false)).start();
        }
    }

    static class PairClick implements View.OnClickListener {
        private final PairActivity h;
        PairClick(PairActivity host) { h = host; }
        @Override public void onClick(View v) { h.doPair(); }
    }

    static class ConnectClick implements View.OnClickListener {
        private final PairActivity h;
        ConnectClick(PairActivity host) { h = host; }
        @Override public void onClick(View v) { h.doConnect(); }
    }

    static class ScanTask implements Runnable {
        private final PairActivity h;
        private final boolean quiet;
        ScanTask(PairActivity host, boolean q) { h = host; quiet = q; }
        @Override public void run() {
            String found = findPairPort();
            h.mUi.post(new ScanApply(h, found, quiet));
        }
    }

    static class ScanApply implements Runnable {
        private final PairActivity h;
        private final String found;
        private final boolean quiet;
        ScanApply(PairActivity host, String f, boolean q) { h = host; found = f; quiet = q; }
        @Override public void run() {
            if (found != null && found.length() > 0) {
                h.mHostPort.setText(found);
                if (!quiet) h.setStatus("找到 " + found);
            } else {
                if (!quiet) h.setStatus("没找到，手动填配对端口（无线调试页会显示）");
            }
        }
    }

    static class PairTask implements Runnable {
        private final PairActivity h;
        private final String hostPort;
        private final String code;
        PairTask(PairActivity host, String hp, String c) { h = host; hostPort = hp; code = c; }
        @Override public void run() {
            AdbBin.Result r = AdbBin.pair(h, hostPort, code);
            h.mUi.post(new PairApply(h, r));
        }
    }

    static class PairApply implements Runnable {
        private final PairActivity h;
        private final AdbBin.Result r;
        PairApply(PairActivity host, AdbBin.Result res) { h = host; r = res; }
        @Override public void run() {
            h.mBusy = false;
            String t = r.text();
            boolean ok = t.toLowerCase().indexOf("successfully paired") >= 0
                    || t.toLowerCase().indexOf("already paired") >= 0;
            if (ok) {
                h.setStatus("配对成功。现在点「连接」。\n" + t);
            } else {
                h.setStatus("配对没成：\n" + t);
            }
        }
    }

    static class ConnTask implements Runnable {
        private final PairActivity h;
        private final String hostPort;
        ConnTask(PairActivity host, String hp) { h = host; hostPort = hp; }
        @Override public void run() {
            AdbBin.Result r = AdbBin.connect(h, hostPort);
            AdbBin.Result d = AdbBin.devices(h);
            h.mUi.post(new ConnApply(h, r, d));
        }
    }

    static class ConnApply implements Runnable {
        private final PairActivity h;
        private final AdbBin.Result r;
        private final AdbBin.Result d;
        ConnApply(PairActivity host, AdbBin.Result res, AdbBin.Result dev) { h = host; r = res; d = dev; }
        @Override public void run() {
            h.mBusy = false;
            h.setStatus("连接结果：\n" + r.text() + "\n\n设备：\n" + d.text());
        }
    }

    /* ---------------- 逻辑 ---------------- */

    /** 扫本机回环上像 adb 配对端口的，返回 "127.0.0.1:port"。 */
    static String findPairPort() {
        int[] cands = {8902, 8903, 8901, 8904, 8905, 8906, 8907};
        for (int i = 0; i < cands.length; i++) {
            if (portOpen(cands[i])) return "127.0.0.1:" + cands[i];
        }
        java.util.List<Integer> ls = com.dafayu.qingchang.core.LocalPort.loopbackListeningPorts();
        for (int i = 0; i < ls.size(); i++) {
            if (portOpen(ls.get(i).intValue())) return "127.0.0.1:" + ls.get(i);
        }
        return "";
    }

    static boolean portOpen(int port) {
        java.net.Socket s = new java.net.Socket();
        try {
            s.connect(new java.net.InetSocketAddress("127.0.0.1", port), 250);
            return true;
        } catch (Throwable t) {
            return false;
        } finally {
            try { s.close(); } catch (Throwable ignored) {}
        }
    }

    void doPair() {
        if (mBusy) return;
        String hp = mHostPort.getText().toString().trim();
        String code = mCode.getText().toString().trim();
        if (hp.length() == 0) {
            Toast.makeText(this, "先填配对地址", Toast.LENGTH_SHORT).show();
            return;
        }
        if (code.length() != 6) {
            Toast.makeText(this, "配对码是 6 位", Toast.LENGTH_SHORT).show();
            return;
        }
        mBusy = true;
        setStatus("正在配对 " + hp + " …");
        new Thread(new PairTask(this, hp, code)).start();
    }

    void doConnect() {
        if (mBusy) return;
        mBusy = true;
        // 连接用的是无线调试的「连接端口」，不是配对端口；先试 5555 和常见的
        String hp = mHostPort.getText().toString().trim();
        String host = hp;
        int colon = hp.lastIndexOf(':');
        if (colon > 0) host = hp.substring(0, colon);
        String target = host + ":5555";
        setStatus("正在连接 " + target + " …");
        new Thread(new ConnTask(this, target)).start();
    }

    void setStatus(String s) {
        if (mStatus != null) mStatus.setText(s);
    }

    private int dp(float v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }
}
