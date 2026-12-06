package com.dafayu.qingchang.core;

import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.graphics.drawable.Drawable;

import java.util.HashMap;
import java.util.Map;

/**
 * 用本机 PackageManager 把包名翻成显示名（中文/应用自带语言）。
 * ADB 那边只负责给包名，名字这边查。
 */
public final class AppNames {

    private final PackageManager mPm;
    private final Map<String, String> mCache = new HashMap<String, String>();
    private final Map<String, Boolean> mSystem = new HashMap<String, Boolean>();

    public AppNames(Context ctx) {
        mPm = ctx.getPackageManager();
    }

    /** 显示名。查不到退回包名。 */
    public String label(String pkg) {
        if (pkg == null) return "";
        String hit = mCache.get(pkg);
        if (hit != null) return hit;
        String name = pkg;
        try {
            ApplicationInfo ai = mPm.getApplicationInfo(pkg, 0);
            CharSequence cs = mPm.getApplicationLabel(ai);
            if (cs != null && cs.length() > 0) name = cs.toString();
        } catch (Throwable ignored) {
            name = pkg;
        }
        mCache.put(pkg, name);
        return name;
    }

    /** 是否系统应用。查不到按 false。 */
    public boolean isSystem(String pkg) {
        if (pkg == null) return false;
        Boolean hit = mSystem.get(pkg);
        if (hit != null) return hit.booleanValue();
        boolean sys = false;
        try {
            ApplicationInfo ai = mPm.getApplicationInfo(pkg, 0);
            sys = (ai.flags & ApplicationInfo.FLAG_SYSTEM) != 0;
        } catch (Throwable ignored) {}
        mSystem.put(pkg, Boolean.valueOf(sys));
        return sys;
    }

    /** 图标，取不到给 null。 */
    public Drawable icon(String pkg) {
        try {
            return mPm.getApplicationIcon(pkg);
        } catch (Throwable t) {
            return null;
        }
    }

    /** 已安装就 true。 */
    public boolean installed(String pkg) {
        try {
            mPm.getApplicationInfo(pkg, 0);
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    public void clearCache() {
        mCache.clear();
        mSystem.clear();
    }
}
