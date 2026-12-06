package com.dafayu.qingchang;

import android.app.Activity;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;

import com.dafayu.qingchang.core.AppNames;
import com.dafayu.qingchang.core.AppState;
import com.dafayu.qingchang.core.LocalPort;
import com.dafayu.qingchang.core.Shell;

import java.util.ArrayList;
import java.util.List;

/**
 * 清场 —— 界面。
 * d8 8.2.2 会崩在匿名内部类上，所有回调一律具名。
 */
public class MainActivity extends Activity {

    private TextView mStatusBar;
    private TextView mDetail;
    private TextView mEmpty;
    private TextView mTitle;
    private AppAdapter mAdapter;
    private ListView mList;
    private TextView mRefreshBtn;
    private TextView mSwitch;
    private volatile boolean mLoopOn = false;
    private volatile boolean mRefreshing = false;
    private String lastPort = "";
    volatile long mLastQueryMs = 0;
    volatile long mLastRenderMs = 0;
    private long mLastRefresh = 0;
    private final Handler mAuto = new Handler(Looper.getMainLooper());
    private static final long AUTO_MS = 3000;
    private final Handler mUi = new Handler(Looper.getMainLooper());

    private volatile boolean mBusy = false;
    private Shell mShell;
    private int mPage = 0;               // 0=用户应用 1=系统应用
    private List<AppState.Item> mData = new ArrayList<AppState.Item>();
    private List<AppState.Item> mShown = new ArrayList<AppState.Item>();
    private AppNames mNames;
    private FishFrames mFish;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        mNames = new AppNames(this);
        FishFrames.load(this);
        setContentView(buildUi());
        setStatus(getString(R.string.status_disconnected), false);
        mDetail.setText(LocalPort.listeningSummary());
        render();
        mAuto.postDelayed(new AutoTick(this), AUTO_MS);
        // 后台把 adb 二进制解出来并验证（不影响主流程）
        new Thread(new SelfTest(this)).start();

        mLoopOn = getSharedPreferences("qc", MODE_PRIVATE).getBoolean("loop_on", false);
        paintSwitch(mLoopOn, mLoopOn ? "压制中 · 5s" : "已停止");
        syncLoopState();
    }

    private View buildUi() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(getColor(R.color.bg));

        root.addView(buildTopBar(), new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(buildTabs(), new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(buildListArea(), new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        root.addView(buildBottomBar(), new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return root;
    }

    private View buildTopBar() {
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(dp(20), dp(18), dp(14), dp(10));

        mTitle = new TextView(this);
        mTitle.setText(R.string.app_name);
        mTitle.setTextColor(getColor(R.color.gold));
        mTitle.setTextSize(22);
        mTitle.setTypeface(Typeface.DEFAULT_BOLD);
        mTitle.setLetterSpacing(0.12f);
        bar.addView(mTitle, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        mSwitch = new TextView(this);
        mSwitch.setTextSize(13);
        mSwitch.setTypeface(Typeface.DEFAULT_BOLD);
        mSwitch.setPadding(dp(12), dp(7), dp(12), dp(7));
        mSwitch.setOnClickListener(new SwitchClick(this));
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        slp.rightMargin = dp(6);
        bar.addView(mSwitch, slp);

        TextView settings = new TextView(this);
        settings.setText(R.string.btn_settings);
        settings.setTextColor(getColor(R.color.text_dim));
        settings.setTextSize(14);
        settings.setPadding(dp(12), dp(8), dp(4), dp(8));
        settings.setOnClickListener(new SettingsClick(this));
        bar.addView(settings);

        return bar;
    }

    private View buildTabs() {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setPadding(dp(20), 0, dp(20), dp(8));

        TextView user = new TextView(this);
        user.setText(R.string.tab_user);
        user.setTextSize(14);
        user.setPadding(dp(14), dp(7), dp(14), dp(7));
        user.setOnClickListener(new TabClick(this, 0));
        row.addView(user);
        mTabUser = user;

        TextView sys = new TextView(this);
        sys.setText(R.string.tab_system);
        sys.setTextSize(14);
        sys.setPadding(dp(14), dp(7), dp(14), dp(7));
        sys.setOnClickListener(new TabClick(this, 1));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.leftMargin = dp(8);
        row.addView(sys, lp);
        mTabSystem = sys;

        return row;
    }

    private TextView mTabUser;
    private TextView mTabSystem;

    private View buildListArea() {
        FrameLayout wrap = new FrameLayout(this);

        ListView list = new ListView(this);
        mList = list;
        list.setBackgroundColor(getColor(R.color.bg));
        list.setOnItemClickListener(new RowClick(this));
        list.setOnItemLongClickListener(new RowLongClick(this));
        list.setDivider(null);
        list.setDividerHeight(0);
        mAdapter = new AppAdapter(this);
        list.setAdapter(mAdapter);
        wrap.addView(list, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        mFish = new FishFrames();
        mFish.setOnFrame(new FrameTick(this));
        mFish.start();
        mRebind = new Rebind(this);

        mEmpty = new TextView(this);
        mEmpty.setText(R.string.empty_hint);
        mEmpty.setTextColor(getColor(R.color.text_dim));
        mEmpty.setTextSize(15);
        mEmpty.setGravity(Gravity.CENTER);
        wrap.addView(mEmpty, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        return wrap;
    }

    private View buildBottomBar() {
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(dp(20), dp(6), dp(12), dp(18));

        mDetail = new TextView(this);
        mDetail.setTextSize(11);
        mDetail.setTextColor(getColor(R.color.gold_dim));
        mDetail.setPadding(0, 0, 0, dp(6));
        col.addView(mDetail, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);

        mStatusBar = new TextView(this);
        mStatusBar.setTextSize(13);
        mStatusBar.setTextColor(getColor(R.color.text_dim));
        row.addView(mStatusBar, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView refresh = new TextView(this);
        refresh.setText("刷新");
        refresh.setTextSize(13);
        refresh.setTextColor(getColor(R.color.gold));
        refresh.setPadding(dp(12), dp(10), dp(14), dp(10));
        refresh.setOnClickListener(new RefreshClick(this));
        mRefreshBtn = refresh;
        row.addView(refresh);

        TextView connect = new TextView(this);
        connect.setText(R.string.btn_connect);
        connect.setTextSize(14);
        connect.setTextColor(getColor(R.color.bg));
        connect.setTypeface(Typeface.DEFAULT_BOLD);
        connect.setPadding(dp(20), dp(10), dp(20), dp(10));
        GradientDrawable pill = new GradientDrawable();
        pill.setColor(getColor(R.color.gold));
        pill.setCornerRadius(dp(20));
        connect.setBackground(pill);
        connect.setOnClickListener(new ConnectClick(this));
        row.addView(connect);

        col.addView(row, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return col;
    }

    /* ---------------- 总开关 ---------------- */

    static class SwitchClick implements View.OnClickListener {
        private final MainActivity h;
        SwitchClick(MainActivity host) { h = host; }
        @Override public void onClick(View v) { h.toggleLoop(); }
    }

    static class LoopResult implements Runnable {
        private final MainActivity h;
        private final boolean on;
        private final String msg;
        LoopResult(MainActivity host, boolean o, String m) { h = host; on = o; msg = m; }
        @Override public void run() { h.applyLoopState(on, msg); }
    }

    static class LoopToggleTask implements Runnable {
        private final MainActivity h;
        private final boolean wantOn;
        LoopToggleTask(MainActivity host, boolean on) { h = host; wantOn = on; }
        @Override public void run() {
            String r;
            if (wantOn) {
                r = com.dafayu.qingchang.core.DaemonClient.one("loop start 5");
            } else {
                r = com.dafayu.qingchang.core.DaemonClient.one("loop stop");
            }
            boolean ok = r != null && r.indexOf("ok") >= 0;
            h.mUi.post(new LoopResult(h, wantOn && ok, r == null ? "守护进程没响应" : r));
        }
    }

    void toggleLoop() {
        boolean want = !mLoopOn;
        paintSwitch(want, "…");
        Thread t = new Thread(new LoopToggleTask(this, want), "looptoggle");
        t.setDaemon(true);
        t.start();
    }

    void applyLoopState(boolean on, String msg) {
        mLoopOn = on;
        getSharedPreferences("qc", MODE_PRIVATE).edit().putBoolean("loop_on", on).apply();
        paintSwitch(on, on ? "压制中 · 5s" : "已停止");
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show();
    }

    private void paintSwitch(boolean on, String text) {
        if (mSwitch == null) return;
        mSwitch.setText(text);
        GradientDrawable bg = new GradientDrawable();
        if (on) {
            bg.setColor(getColor(R.color.gold));
            mSwitch.setTextColor(getColor(R.color.bg));
        } else {
            bg.setColor(getColor(R.color.bg_card));
            mSwitch.setTextColor(getColor(R.color.text_dim));
        }
        bg.setCornerRadius(dp(14));
        mSwitch.setBackground(bg);
    }

    /* ---------------- 刷新 ---------------- */

    static class RefreshClick implements View.OnClickListener {
        private final MainActivity h;
        RefreshClick(MainActivity host) { h = host; }
        @Override public void onClick(View v) { h.refreshNow(true); }
    }

    static class AutoTick implements Runnable {
        private final MainActivity h;
        AutoTick(MainActivity host) { h = host; }
        @Override public void run() {
            h.refreshNow(false);
            h.mAuto.postDelayed(this, AUTO_MS);
        }
    }

    /** 后台重新抓状态。manual=true 表示用户点的，允许打断等待。 */
    private long mLastDaemonCheck = 0;

    void refreshNow(boolean manual) {
        if (mShell == null) {
            if (manual) Toast.makeText(this, "还没连上", Toast.LENGTH_SHORT).show();
            return;
        }
        // 每 30 秒探一次守护进程；掉了就补起来
        long now = System.currentTimeMillis();
        if (now - mLastDaemonCheck > 30000) {
            mLastDaemonCheck = now;
            Thread dt = new Thread(new DaemonGuard(this, mShell), "daemonguard");
            dt.setDaemon(true);
            dt.start();
        }
        if (mRefreshing) return;      // 上一轮没跑完就跳过，不排队
        mRefreshing = true;
        if (manual) mRefreshBtn.setTextColor(getColor(R.color.text_dim));
        Thread t = new Thread(new RefreshTask(this, mShell, mPage == 1), "refresh");
        t.setDaemon(true);
        t.start();
    }

    /** 守护进程看门狗：不在就补。 */
    static class DaemonGuard implements Runnable {
        private final MainActivity h;
        private final Shell sh;
        DaemonGuard(MainActivity host, Shell s) { h = host; sh = s; }
        @Override public void run() {
            try {
                if (!sh.daemonAlive()) {
                    String r = sh.startDaemon();
                    android.util.Log.d("QC", "guard start=" + r);
                    if ("started".equals(r)) {
                        // 新进程：名单和循环都得重设
                        com.dafayu.qingchang.core.DaemonClient.one("opsonly com.tencent.mm");
                        h.restoreLoop();
                    }
                }
            } catch (Throwable t) {
                android.util.Log.d("QC", "guard ex " + t);
            }
        }
    }

    static class RefreshTask implements Runnable {
        private final MainActivity h;
        private final Shell sh;
        private final boolean system;
        RefreshTask(MainActivity host, Shell s, boolean sys) {
            h = host; sh = s; system = sys;
        }
        @Override public void run() {
            long t0 = System.currentTimeMillis();
            List<AppState.Item> data = AppState.collect(sh, system);
            h.mLastQueryMs = System.currentTimeMillis() - t0;
            h.onRefreshed(data);
        }
    }

    static class ApplyRefresh implements Runnable {
        private final MainActivity h;
        private final List<AppState.Item> data;
        ApplyRefresh(MainActivity host, List<AppState.Item> d) { h = host; data = d; }
        @Override public void run() { h.applyRefresh(data); }
    }

    void onRefreshed(List<AppState.Item> data) {
        mUi.post(new ApplyRefresh(this, data));
    }

    void applyRefresh(List<AppState.Item> data) {
        mRefreshing = false;
        mRefreshBtn.setTextColor(getColor(R.color.gold));
        if (data == null || data.isEmpty()) return;
        mData = data;
        mLastRefresh = System.currentTimeMillis();
        render();
        fillSizes();
        setStatus(getString(R.string.status_connected, "127.0.0.1:" + lastPort), false);
    }

    /* ---------------- 动画 ---------------- */

    private Rebind mRebind;

    /** 每帧刷新可见行。 */
    static class FrameTick implements FishFrames.OnFrame {
        private final MainActivity h;
        FrameTick(MainActivity host) { h = host; }
        @Override public void onFrame(int frame) {
            if (h.mList != null && h.mRebind != null) {
                h.mList.post(h.mRebind);
            }
        }
    }

    /** 只刷新可见行，不要 notifyDataSetChanged（那会整表重建，太贵）。 */
    static class Rebind implements Runnable {
        private final MainActivity h;
        Rebind(MainActivity host) { h = host; }
        @Override public void run() {
            if (h.mList == null || h.mAdapter == null) return;
            int first = h.mList.getFirstVisiblePosition();
            int last = h.mList.getLastVisiblePosition();
            for (int i = first; i <= last; i++) {
                View v = h.mList.getChildAt(i - first);
                if (v != null) h.mAdapter.bindFace(v, i);
            }
        }
    }

    /* ---------------- 回调 ---------------- */

    static class SettingsClick implements View.OnClickListener {
        private final MainActivity h;
        SettingsClick(MainActivity host) { h = host; }
        @Override public void onClick(View v) {
            h.showMenu();
        }
    }

    static class TabClick implements View.OnClickListener {
        private final MainActivity h;
        private final int page;
        TabClick(MainActivity host, int p) { h = host; page = p; }
        @Override public void onClick(View v) { h.switchPage(page); }
    }

    static class ConnectClick implements View.OnClickListener {
        private final MainActivity h;
        ConnectClick(MainActivity host) { h = host; }
        @Override public void onClick(View v) { h.startConnect(); }
    }

    /** 连接 + 读列表，全在后台线程。 */
    static class ConnectTask implements Runnable {
        private final MainActivity h;
        ConnectTask(MainActivity host) { h = host; }
        @Override public void run() {
            LocalPort.Result r = LocalPort.find();
            String serial = "";
            int n = 0;
            List<AppState.Item> data = new ArrayList<AppState.Item>();
            String err = "";
            if (r.ok()) {
                Shell sh = new Shell(r.port);
                serial = sh.pickSerial();
                if (serial != null && serial.length() > 0) {
                    if (sh.connect()) {
                        // 守护进程没在跑就先拉起来
                        if (!sh.daemonAlive()) {
                            String ds = sh.startDaemon();
                            android.util.Log.d("QC", "daemon start=" + ds);
                        }
                        // 只禁权限名单（不进待机的应用）
                        com.dafayu.qingchang.core.DaemonClient.one(
                                "opsonly com.tencent.mm");
                        // 守护进程可能是刚拉起来的，把之前开着的压制恢复回来
                        h.restoreLoop();
                        data = AppState.collect(sh, h.mPage == 1);
                        n = data.size();
                        h.mShell = sh;
                    } else {
                        err = "shell 不通";
                    }
                } else {
                    err = "没找到可用设备";
                }
            } else {
                err = r.detail;
            }
            h.onConnected(r, serial, data, n, err);
        }
    }

    static class ApplyConnect implements Runnable {
        private final MainActivity h;
        private final LocalPort.Result r;
        private final String serial;
        private final List<AppState.Item> data;
        private final int count;
        private final String err;
        ApplyConnect(MainActivity host, LocalPort.Result res, String s,
                     List<AppState.Item> d, int c, String e) {
            h = host; r = res; serial = s; data = d; count = c; err = e;
        }
        @Override public void run() { h.applyConnect(r, serial, data, count, err); }
    }

    void startConnect() {
        if (mBusy) {
            Toast.makeText(this, "还在连，别急", Toast.LENGTH_SHORT).show();
            return;
        }
        mBusy = true;
        setStatus(getString(R.string.status_connecting), true);
        mDetail.setText("正在扫本地端口…");
        Thread t = new Thread(new ConnectTask(this), "connect");
        t.setDaemon(true);
        t.start();
    }

    void onConnected(LocalPort.Result r, String serial, List<AppState.Item> data, int count, String err) {
        mUi.post(new ApplyConnect(this, r, serial, data, count, err));
    }

    void applyConnect(LocalPort.Result r, String serial, List<AppState.Item> data, int count, String err) {
        mBusy = false;
        if (r != null && r.ok() && err.length() == 0) {
            lastPort = String.valueOf(r.port);
            setStatus(getString(R.string.status_connected, "127.0.0.1:" + r.port), false);
            mDeviceSerial = serial;
            mDetailBase = "设备 " + serial + " · " + count + " 个应用";
            mDetail.setText(mDetailBase);
            mData = data == null ? new ArrayList<AppState.Item>() : data;
            render();
        } else {
            setStatus(getString(R.string.status_failed), false);
            String why = err.length() > 0 ? err : (r == null ? "探测异常" : r.detail);
            mDetail.setText(why);
        }
    }

    void switchPage(int page) {
        if (mPage == page) return;
        mPage = page;
        paintTabs();
        if (mShell != null) {
            startConnect();
        } else {
            render();
        }
    }

    private void paintTabs() {
        boolean u = mPage == 0;
        mTabUser.setTextColor(getColor(u ? R.color.gold : R.color.text_dim));
        mTabSystem.setTextColor(getColor(u ? R.color.text_dim : R.color.gold));
        mTabUser.setTypeface(u ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
        mTabSystem.setTypeface(u ? Typeface.DEFAULT : Typeface.DEFAULT_BOLD);
    }

    private void render() {
        long t0 = System.currentTimeMillis();
        paintTabs();
        List<AppState.Item> sorted = com.dafayu.qingchang.core.SortMode.apply(mData);
        mShown = sorted;
        mAdapter.setItems(sorted);
        mEmpty.setVisibility(sorted.isEmpty() ? View.VISIBLE : View.GONE);
        mLastRenderMs = System.currentTimeMillis() - t0;
        mDetail.setText(mDetailBase()
                + " · 查" + mLastQueryMs + "ms 渲" + mLastRenderMs + "ms");
    }

    /** 给可见行补占用大小。只补还没查过的，避免每轮都算。 */
    void fillSizes() {
        if (mList == null || mAdapter == null) return;
        int first = mList.getFirstVisiblePosition();
        int last = mList.getLastVisiblePosition();
        List<AppState.Item> targets = new ArrayList<AppState.Item>();
        for (int i = first; i <= last && i < mShown.size(); i++) {
            AppState.Item it = mShown.get(i);
            if (it.sizeKb == 0) targets.add(it);
        }
        if (targets.isEmpty()) return;
        Thread t = new Thread(new SizeTask(this, targets), "sizes");
        t.setDaemon(true);
        t.start();
    }

    static class SizeTask implements Runnable {
        private final MainActivity h;
        private final List<AppState.Item> items;
        SizeTask(MainActivity host, List<AppState.Item> xs) { h = host; items = xs; }
        @Override public void run() {
            // 一次连接批量查，别逐包开连接（会跟快照抢）
            List<String> names = new ArrayList<String>();
            for (int i = 0; i < items.size(); i++) names.add(items.get(i).pkg);
            java.util.Map<String, Long> got =
                    com.dafayu.qingchang.core.DaemonClient.sizes(names);
            if (got != null) {
                for (int i = 0; i < items.size(); i++) {
                    AppState.Item it = items.get(i);
                    Long v = got.get(it.pkg);
                    if (v != null) it.sizeKb = v.longValue();
                }
            }
            h.mUi.post(h.mRebind);
        }
    }

    static class RowClick implements android.widget.AdapterView.OnItemClickListener {
        private final MainActivity h;
        RowClick(MainActivity host) { h = host; }
        @Override
        public void onItemClick(android.widget.AdapterView<?> parent, View v, int pos, long id) {
            h.onRowClicked(pos);
        }
    }

    static class RowLongClick implements android.widget.AdapterView.OnItemLongClickListener {
        private final MainActivity h;
        RowLongClick(MainActivity host) { h = host; }
        @Override
        public boolean onItemLongClick(android.widget.AdapterView<?> parent, View v, int pos, long id) {
            h.showRowMenu(pos);
            return true;
        }
    }

    /** 长按菜单：解除压制 / 打开 / 应用信息 / 卸载。 */
    void showRowMenu(int pos) {
        if (pos < 0 || pos >= mShown.size()) return;
        final AppState.Item it = mShown.get(pos);
        final String label = mNames == null ? it.pkg : mNames.label(it.pkg);

        String[] items = {"压制", "解除压制", "打开", "应用信息", "卸载"};
        new android.app.AlertDialog.Builder(this)
                .setTitle(label)
                .setItems(items, new MenuPick(this, it))
                .show();
    }

    static class MenuPick implements android.content.DialogInterface.OnClickListener {
        private final MainActivity h;
        private final AppState.Item it;
        MenuPick(MainActivity host, AppState.Item item) { h = host; it = item; }
        @Override public void onClick(android.content.DialogInterface d, int which) {
            d.dismiss();
            h.runMenuAction(it, which);
        }
    }

    void runMenuAction(AppState.Item it, int which) {
        String pkg = it.pkg;
        if (which == 0) {
            Toast.makeText(this, "压制 " + pkg, Toast.LENGTH_SHORT).show();
            new Thread(new SuppressTask(this, pkg), "suppress").start();
        } else if (which == 1) {
            Toast.makeText(this, "解除压制 " + pkg, Toast.LENGTH_SHORT).show();
            new Thread(new UnstandbyTask(this, pkg), "unstandby").start();
        } else if (which == 2) {
            new Thread(new LaunchTask(this, pkg), "launch").start();
        } else if (which == 3) {
            new Thread(new AppInfoTask(this, pkg), "appinfo").start();
        } else if (which == 4) {
            showUninstall(pkg);
        }
    }

    static class UnstandbyTask implements Runnable {
        private final MainActivity h;
        private final String pkg;
        UnstandbyTask(MainActivity host, String p) { h = host; pkg = p; }
        @Override public void run() {
            String r = com.dafayu.qingchang.core.DaemonClient.unstandby(pkg);
            h.onSuppressed(r);
        }
    }

    static class LaunchTask implements Runnable {
        private final MainActivity h;
        private final String pkg;
        LaunchTask(MainActivity host, String p) { h = host; pkg = p; }
        @Override public void run() {
            com.dafayu.qingchang.core.DaemonClient.launch(pkg);
        }
    }

    static class AppInfoTask implements Runnable {
        private final MainActivity h;
        private final String pkg;
        AppInfoTask(MainActivity host, String p) { h = host; pkg = p; }
        @Override public void run() {
            com.dafayu.qingchang.core.DaemonClient.appInfo(pkg);
        }
    }

    /** 卸载走系统的卸载页，不静默删。 */
    void showUninstall(final String pkg) {
        new android.app.AlertDialog.Builder(this)
                .setTitle("卸载")
                .setMessage("要卸载 " + pkg + " 吗？\n会跳到系统卸载页。")
                .setPositiveButton("去卸载", new UninstallGo(this, pkg))
                .setNegativeButton("取消", new DialogClose())
                .show();
    }

    static class UninstallGo implements android.content.DialogInterface.OnClickListener {
        private final MainActivity h;
        private final String pkg;
        UninstallGo(MainActivity host, String p) { h = host; pkg = p; }
        @Override public void onClick(android.content.DialogInterface d, int w) {
            d.dismiss();
            try {
                android.content.Intent i = new android.content.Intent(
                        android.content.Intent.ACTION_DELETE,
                        android.net.Uri.parse("package:" + pkg));
                h.startActivity(i);
            } catch (Throwable t) {
                Toast.makeText(h, "打不开卸载页", Toast.LENGTH_SHORT).show();
            }
        }
    }

    void onRowClicked(int pos) {
        if (pos < 0 || pos >= mShown.size()) return;
        AppState.Item it = mShown.get(pos);
        String label = mNames == null ? it.pkg : mNames.label(it.pkg);
        Toast.makeText(this, "压 " + label, Toast.LENGTH_SHORT).show();
        Thread t = new Thread(new SuppressTask(this, it.pkg), "suppress");
        t.setDaemon(true);
        t.start();
    }

    static class SuppressTask implements Runnable {
        private final MainActivity h;
        private final String pkg;
        SuppressTask(MainActivity host, String p) { h = host; pkg = p; }
        @Override public void run() {
            String r = com.dafayu.qingchang.core.DaemonClient.suppress(pkg);
            h.onSuppressed(r);
        }
    }

    static class ApplySuppress implements Runnable {
        private final MainActivity h;
        private final String msg;
        ApplySuppress(MainActivity host, String m) { h = host; msg = m; }
        @Override public void run() {
            if (msg != null && msg.length() > 0) {
                Toast.makeText(h, msg, Toast.LENGTH_SHORT).show();
            }
            h.refreshNow(true);
        }
    }

    void onSuppressed(String r) {
        mUi.post(new ApplySuppress(this, r));
    }

    /** 守护进程刚起时，按界面上的开关把循环恢复。 */
    void restoreLoop() {
        final boolean want = mLoopOn;
        if (!want) return;
        String r = com.dafayu.qingchang.core.DaemonClient.one("loop start 5");
        android.util.Log.d("QC", "restoreLoop on=" + want + " r=" + r);
    }

    /** 启动时问一下守护进程循环开没开。 */
    void syncLoopState() {
        Thread t = new Thread(new SyncTask(this), "sync");
        t.setDaemon(true);
        t.start();
    }

    static class SyncTask implements Runnable {
        private final MainActivity h;
        SyncTask(MainActivity host) { h = host; }
        @Override public void run() {
            String r = com.dafayu.qingchang.core.DaemonClient.one("loop status");
            boolean on = r != null && r.indexOf("on=true") >= 0;
            h.mUi.post(new LoopResult(h, on, on ? "压制已在运行" : "压制未开启"));
        }
    }

    static class SelfTest implements Runnable {
        private final MainActivity h;
        SelfTest(MainActivity host) { h = host; }
        @Override public void run() {
            com.dafayu.qingchang.core.AdbBin.Result r =
                    com.dafayu.qingchang.core.AdbBin.run(h, 12000, "version");
            android.util.Log.d("QC", "adbtest code=" + r.code + " out=[" + r.text() + "]");
        }
    }

    /** 设置菜单：日志 / 无线配对。 */
    void showMenu() {
        String[] items = {"压制日志", "无线调试配对"};
        new android.app.AlertDialog.Builder(this)
                .setTitle("设置")
                .setItems(items, new MenuTop(this))
                .show();
    }

    static class MenuTop implements android.content.DialogInterface.OnClickListener {
        private final MainActivity h;
        MenuTop(MainActivity host) { h = host; }
        @Override public void onClick(android.content.DialogInterface d, int which) {
            d.dismiss();
            if (which == 0) h.showLogs();
            else h.openPair();
        }
    }

    /** 进配对页。 */
    void openPair() {
        try {
            startActivity(new android.content.Intent(this, PairActivity.class));
        } catch (Throwable t) {
            Toast.makeText(this, "打不开配对页", Toast.LENGTH_SHORT).show();
        }
    }

    /** 弹一个日志面板。 */
    void showLogs() {
        final String[] holder = new String[]{"读取中…"};
        final TextView box = new TextView(this);
        box.setText("读取中…");
        box.setTextSize(11);
        box.setTextColor(getColor(R.color.text));
        box.setPadding(dp(16), dp(14), dp(16), dp(14));
        box.setTypeface(Typeface.MONOSPACE);

        android.widget.ScrollView sv = new android.widget.ScrollView(this);
        sv.setBackgroundColor(getColor(R.color.bg_card));
        sv.addView(box);

        new android.app.AlertDialog.Builder(this)
                .setTitle("日志")
                .setView(sv)
                .setPositiveButton("关闭", new DialogClose())
                .setNeutralButton("清空", new DialogClear(this))
                .show();

        Thread t = new Thread(new LogTask(this, box), "logload");
        t.setDaemon(true);
        t.start();
    }

    static class DialogClose implements android.content.DialogInterface.OnClickListener {
        @Override public void onClick(android.content.DialogInterface d, int w) { d.dismiss(); }
    }

    static class DialogClear implements android.content.DialogInterface.OnClickListener {
        private final MainActivity mHost;
        DialogClear(MainActivity host) { mHost = host; }
        @Override public void onClick(android.content.DialogInterface d, int w) {
            new Thread(new ClearTask()).start();
            d.dismiss();
        }
    }

    static class ClearTask implements Runnable {
        @Override public void run() {
            com.dafayu.qingchang.core.DaemonClient.one("logclear");
        }
    }

    static class LogTask implements Runnable {
        private final MainActivity h;
        private final TextView box;
        LogTask(MainActivity host, TextView b) { h = host; box = b; }
        @Override public void run() {
            String days = com.dafayu.qingchang.core.DaemonClient.all("logdays");
            String day = "";
            if (days != null && days.trim().length() > 0) {
                String[] ls = days.trim().split("\n");
                if (ls.length > 0) day = ls[0].trim();
            }
            String r = day.length() > 0
                    ? com.dafayu.qingchang.core.DaemonClient.all("logday " + day)
                    : com.dafayu.qingchang.core.DaemonClient.all("logday");
            h.mUi.post(new LogApply(box, r, h.mNames, days));
        }
    }

    static class LogApply implements Runnable {
        private final TextView box;
        private final String text;
        private final AppNames names;
        private final String days;
        LogApply(TextView b, String t, AppNames n, String d) {
            box = b; text = t; names = n; days = d;
        }
        @Override public void run() {
            if (text == null || text.length() == 0) {
                box.setText("还没有日志");
                return;
            }
            // 按时间正序，最新的在最下面（跟聊天记录一样）
            String[] lines = text.split("\n");
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < lines.length; i++) {
                String line = lines[i];
                if (line.length() == 0) continue;
                String pretty = prettyLine(line, names);
                if (pretty == null) continue;      // 内部噪音，不显示
                sb.append(pretty).append('\n');
            }
            if (sb.length() == 0) {
                box.setText("还没有压制记录");
                return;
            }
            box.setText(sb.toString());
            // 打开就停在最下面
            if (box.getParent() instanceof android.widget.ScrollView) {
                final android.widget.ScrollView sv = (android.widget.ScrollView) box.getParent();
                sv.post(new ScrollBottom(sv, box));
            }
        }
    }

    static class ScrollBottom implements Runnable {
        private final android.widget.ScrollView sv;
        private final View content;
        ScrollBottom(android.widget.ScrollView s, View c) { sv = s; content = c; }
        @Override public void run() { sv.scrollTo(0, content.getHeight()); }
    }

    /**
     * 把一行日志翻成人话。
     * ACT|包名|结果|说明  →  时间  应用名  结果  说明
     * 其它行返回 null（不显示）。
     */
    static String prettyLine(String raw, AppNames names) {
        try {
            // 时间戳本身带空格：[12-04 06:20:33]，所以要先找右括号再切
            int rb = raw.indexOf(']');
            if (rb <= 0) return null;
            String time = raw.substring(0, rb + 1);
            String body = raw.substring(rb + 1).trim();

            if (body.startsWith("ACT|")) {
                String[] c = body.split("\\|", 4);
                if (c.length < 4) return null;
                String pkg = c[1];
                String result = c[2];
                String detail = c[3];
                String label = names == null ? pkg : names.label(pkg);
                String mark = "ok".equals(result) ? "✔" : ("skip".equals(result) ? "—" : "✘");
                return time + "  " + mark + " " + label + "\n      " + detail;
            }

            if (body.startsWith("守护进程启动")) {
                return time + "  · 服务已启动";
            }
            if (body.startsWith("游戏在前台")) {
                return time + "  · 检测到游戏在前台，暂停压制";
            }
            if (body.startsWith("离开游戏")) {
                return time + "  · 已离开游戏，恢复压制";
            }
            // audio focus / round playing 之类的内部噪音不显示
            return null;
        } catch (Throwable t) {
            return null;
        }
    }

    private String mDetailBase = "";

    String mDetailBase() {
        return mDetailBase.length() > 0 ? mDetailBase : "设备 " + mDeviceSerial + " · " + mData.size() + " 个应用";
    }

    private String mDeviceSerial = "";

    void setStatus(String text, boolean busy) {
        mStatusBar.setText(text);
        mStatusBar.setTextColor(getColor(busy ? R.color.gold : R.color.text_dim));
    }

    int dp(float v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    /* ---------------- 列表 ---------------- */

    static class AppAdapter extends BaseAdapter {
        private final MainActivity h;
        private List<AppState.Item> mItems = new ArrayList<AppState.Item>();

        AppAdapter(MainActivity host) { h = host; }

        void setItems(List<AppState.Item> items) {
            mItems = items == null ? new ArrayList<AppState.Item>() : items;
            notifyDataSetChanged();
        }

        @Override public int getCount() { return mItems.size(); }
        @Override public Object getItem(int i) { return mItems.get(i); }
        @Override public long getItemId(int i) { return i; }

        /** 只更新某一行的表情帧，不动文字。 */
        void bindFace(View row, int pos) {
            if (row == null || pos < 0 || pos >= mItems.size()) return;
            android.widget.ImageView face =
                    (android.widget.ImageView) row.findViewById(103);
            if (face == null) return;
            AppState.Item p = mItems.get(pos);
            int st = p.state();
            int kind = st == AppState.RUNNING ? 0 : (st == AppState.STANDBY ? 1 : 2);
            int f = h.mFish == null ? 0 : h.mFish.frame();
            Drawable d = FishFrames.drawableFor(kind, f);
            if (d != null) face.setImageDrawable(d);
            face.setAlpha(st == AppState.RUNNING ? 1f
                    : (st == AppState.STANDBY ? 0.85f : 0.18f));
        }

        @Override
        public View getView(int pos, View reuse, ViewGroup parent) {
            LinearLayout row;
            if (reuse instanceof LinearLayout) {
                row = (LinearLayout) reuse;
            } else {
                row = new LinearLayout(h);
                row.setOrientation(LinearLayout.HORIZONTAL);
                row.setGravity(Gravity.CENTER_VERTICAL);
                row.setPadding(h.dp(20), h.dp(8), h.dp(12), h.dp(8));

                LinearLayout textCol = new LinearLayout(h);
                textCol.setOrientation(LinearLayout.VERTICAL);
                row.addView(textCol, new LinearLayout.LayoutParams(0,
                        ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

                TextView name = new TextView(h);
                name.setTextColor(h.getColor(R.color.text));
                name.setTextSize(15);
                name.setId(101);
                textCol.addView(name);

                TextView tag = new TextView(h);
                tag.setTextSize(11);
                tag.setId(102);
                tag.setPadding(0, h.dp(3), 0, 0);
                textCol.addView(tag);

                TextView meta = new TextView(h);
                meta.setTextSize(10);
                meta.setId(104);
                meta.setPadding(0, h.dp(2), 0, 0);
                textCol.addView(meta);

                android.widget.ImageView face = new android.widget.ImageView(h);
                face.setId(103);
                face.setScaleType(android.widget.ImageView.ScaleType.FIT_CENTER);
                LinearLayout.LayoutParams flp = new LinearLayout.LayoutParams(h.dp(46), h.dp(46));
                flp.leftMargin = h.dp(8);
                row.addView(face, flp);
            }
            AppState.Item p = mItems.get(pos);
            TextView name = (TextView) row.findViewById(101);
            TextView tag = (TextView) row.findViewById(102);
            android.widget.ImageView face =
                    (android.widget.ImageView) row.findViewById(103);
            String label = h.mNames == null ? p.pkg : h.mNames.label(p.pkg);
            int st = p.state();
            // 运行中=白，待机=灰白，未运行=接近黑（纯黑会整行消失）
            int color;
            if (st == AppState.RUNNING) color = h.getColor(R.color.st_running);
            else if (st == AppState.STANDBY) color = h.getColor(R.color.st_standby);
            else color = h.getColor(R.color.st_stopped);
            name.setText(label);
            name.setTextColor(color);
            tag.setText(AppState.label(st) + " · " + p.pkg);
            tag.setTextColor(color);
            TextView meta = (TextView) row.findViewById(104);
            if (meta != null) {
                String up = p.uptimeText();
                if (p.pkg.indexOf("termux") >= 0) {
                    android.util.Log.d("QC", "bind pkg=" + p.pkg + " runSec=" + p.runSec
                            + " procs=" + p.procs + " up=[" + up + "]");
                }
                StringBuilder sb = new StringBuilder();
                if (up.length() > 0) sb.append("已运行 ").append(up);
                if (p.procs > 0) {
                    if (sb.length() > 0) sb.append(" · ");
                    sb.append(p.procs).append(" 个进程");
                }
                String sz = p.sizeText();
                if (sz.length() > 0) {
                    if (sb.length() > 0) sb.append(" · ");
                    sb.append(sz);
                }
                meta.setText(sb.toString());
                meta.setTextColor(h.getColor(R.color.gold_dim));
                meta.setAlpha(st == AppState.STOPPED ? 0.6f : 1f);
            }
            bindFace(row, pos);
            return row;
        }
    }
}
