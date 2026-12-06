package com.dafayu.qingchang.core;

import java.util.ArrayList;
import java.util.List;

/**
 * 清单排序。
 *
 * 注意：d8 8.2.2 处理 java.util.Comparator 的类会崩（不是匿名类的问题，是接口本身），
 * 所以这里手写排序，不用 Collections.sort。
 */
public final class SortMode {

    public static final int NAME = 0;
    public static final int SIZE = 1;
    public static final int UID = 2;

    public static final String[] LABELS = {"名字", "大小", "UID"};

    private SortMode() {}

    public static String label(int mode) {
        if (mode < 0 || mode >= LABELS.length) return LABELS[NAME];
        return LABELS[mode];
    }

    /**
     * 先按状态分组（运行中 > 待机中 > 未运行），组内按名字排。
     * 手写插入排序 —— d8 8.2.2 处理 Comparator 会崩。
     */
    public static List<AppState.Item> apply(List<AppState.Item> in) {
        List<AppState.Item> out = new ArrayList<AppState.Item>();
        if (in == null) return out;
        out.addAll(in);
        int n = out.size();
        for (int i = 1; i < n; i++) {
            AppState.Item cur = out.get(i);
            int r = rank(cur);
            String key = lower(cur.pkg);
            int j = i - 1;
            while (j >= 0) {
                AppState.Item prev = out.get(j);
                int pr = rank(prev);
                boolean move = pr > r
                        || (pr == r && lower(prev.pkg).compareTo(key) > 0);
                if (!move) break;
                out.set(j + 1, prev);
                j--;
            }
            out.set(j + 1, cur);
        }
        return out;
    }

    /** 状态到组号的映射：运行中=0，待机=1，未运行=2。 */
    private static int rank(AppState.Item it) {
        int st = it.state();
        if (st == AppState.RUNNING) return 0;
        if (st == AppState.STANDBY) return 1;
        return 2;
    }

    private static String lower(String s) {
        return s == null ? "" : s.toLowerCase();
    }
}
