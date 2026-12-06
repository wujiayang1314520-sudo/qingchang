package com.dafayu.qingchang;

import android.app.Activity;
import android.graphics.Typeface;
import android.os.Bundle;
import android.view.Gravity;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;

public class SettingsActivity extends Activity {
    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(getColor(R.color.bg));
        root.setPadding(dp(24), dp(28), dp(24), dp(24));

        TextView h = new TextView(this);
        h.setText("设置");
        h.setTextColor(getColor(R.color.gold));
        h.setTextSize(22);
        h.setTypeface(Typeface.DEFAULT_BOLD);
        root.addView(h);

        TextView note = new TextView(this);
        note.setText("壳还在立，这一页先空着。");
        note.setTextColor(getColor(R.color.text_dim));
        note.setTextSize(14);
        note.setPadding(0, dp(16), 0, 0);
        root.addView(note, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        setContentView(root);
    }

    private int dp(float v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }
}
