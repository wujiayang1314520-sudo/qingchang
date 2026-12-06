package com.dafayu.qingchang;

import android.content.Context;
import android.content.res.TypedArray;
import android.graphics.drawable.Drawable;
import android.os.Handler;
import android.os.Looper;

/**
 * 粉鱼表情播放器。
 *
 * 所有可见行共用一个定时器 —— 每行自己开一个的话，80 行会把 UI 线程拖死。
 * 只有可见行才推进帧号，滚出屏幕的行停住。
 */
public final class FishFrames {

    /** 帧间隔，毫秒。 */
    private static final int FRAME_MS = 110;

    private static Drawable[][] sFrames;   // [0]=type [1]=sleep [2]=idle
    private static int sFrameCount;
    private int mFrame;
    private final Handler mHandler;
    private final Runnable mTick;
    private boolean mRunning;

    public FishFrames() {
        mHandler = new Handler(Looper.getMainLooper());
        mTick = new Tick(this);
    }

    /** 一次性把三套帧读进内存。 */
    static void load(Context ctx) {
        if (sFrames != null) return;
        int[] arrays = {
                R.array.pf_type_frames,
                R.array.pf_sleep_frames,
                R.array.pf_idle_frames
        };
        Drawable[][] all = new Drawable[arrays.length][];
        int max = 0;
        for (int a = 0; a < arrays.length; a++) {
            TypedArray ta = ctx.getResources().obtainTypedArray(arrays[a]);
            int n = ta.length();
            Drawable[] ds = new Drawable[n];
            for (int i = 0; i < n; i++) {
                ds[i] = ta.getDrawable(i);
            }
            ta.recycle();
            all[a] = ds;
            if (n > max) max = n;
        }
        sFrames = all;
        sFrameCount = max;
    }

    /** 当前帧号。 */
    int frame() { return mFrame; }

    /** 取某状态第 frame 帧的图。 */
    static Drawable drawableFor(int kind, int frame) {
        if (sFrames == null) return null;
        int k = kind < 0 ? 0 : (kind > 2 ? 2 : kind);
        Drawable[] ds = sFrames[k];
        if (ds == null || ds.length == 0) return null;
        return ds[frame % ds.length];
    }

    void start() {
        if (mRunning) return;
        mRunning = true;
        mHandler.postDelayed(mTick, FRAME_MS);
    }

    void stop() {
        mRunning = false;
        mHandler.removeCallbacks(mTick);
    }

    void advance() {
        mFrame = (mFrame + 1) % (sFrameCount <= 0 ? 1 : sFrameCount);
    }

    boolean running() { return mRunning; }

    /** 每帧回调，宿主据此刷新可见行。 */
    public interface OnFrame {
        void onFrame(int frame);
    }

    private OnFrame mOnFrame;

    public void setOnFrame(OnFrame cb) { mOnFrame = cb; }

    /** 定时推进，同时通知宿主。 */
    static class Tick implements Runnable {
        private final FishFrames f;
        Tick(FishFrames frames) { f = frames; }
        @Override public void run() {
            if (!f.mRunning) return;
            f.advance();
            if (f.mOnFrame != null) f.mOnFrame.onFrame(f.mFrame);
            f.mHandler.postDelayed(this, FRAME_MS);
        }
    }
}
