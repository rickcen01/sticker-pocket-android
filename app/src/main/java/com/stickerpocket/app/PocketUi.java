package com.stickerpocket.app;

import android.app.Activity;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

final class PocketUi {
    static final int PAPER = 0xfffaf7f2, INK = 0xff27243a, MUTED = 0xff615d6c;
    static final int PURPLE = 0xff5743b4, LILAC = 0xffece6fb, LINE = 0xffded9d4;
    static final int WHITE = Color.WHITE;
    private PocketUi() {}

    static int dp(Context c, int value) {
        return Math.round(c.getResources().getDisplayMetrics().density * value);
    }

    static GradientDrawable shape(Context c, int color, int radius) {
        GradientDrawable box = new GradientDrawable();
        box.setColor(color);
        box.setCornerRadius(dp(c, radius));
        return box;
    }

    static TextView text(Context c, String value, int size, int color, boolean bold) {
        TextView view = new TextView(c);
        view.setText(value);
        view.setTextSize(size);
        view.setTextColor(color);
        if (bold) view.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        view.setIncludeFontPadding(false);
        return view;
    }

    static Button button(Context c, String value, int fill, int color, View.OnClickListener click) {
        Button button = new Button(c);
        button.setText(value);
        button.setTextSize(14);
        button.setTextColor(color);
        button.setAllCaps(false);
        button.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        button.setMinimumWidth(0);
        button.setMinWidth(0);
        button.setMinHeight(dp(c, 48));
        button.setMinimumHeight(dp(c, 48));
        button.setGravity(Gravity.CENTER);
        button.setPadding(dp(c, 15), dp(c, 6), dp(c, 15), dp(c, 6));
        button.setStateListAnimator(null);
        button.setBackground(new RippleDrawable(ColorStateList.valueOf(0x26766b9e), shape(c, fill, 15), null));
        button.setOnClickListener(click);
        return button;
    }

    static void pad(View v, int left, int top, int right, int bottom) {
        Context c = v.getContext();
        v.setPadding(dp(c, left), dp(c, top), dp(c, right), dp(c, bottom));
    }

    static LinearLayout.LayoutParams gap(Context c, int width, int height, int top) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(width, height);
        p.topMargin = dp(c, top);
        return p;
    }

    static void insets(Activity activity, View root) {
        activity.getWindow().setStatusBarColor(Color.TRANSPARENT);
        activity.getWindow().setNavigationBarColor(Color.TRANSPARENT);
        activity.getWindow().getDecorView().setSystemUiVisibility(
                View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                | View.SYSTEM_UI_FLAG_LAYOUT_STABLE | View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
                | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR);
        root.setOnApplyWindowInsetsListener((v, i) -> {
            v.setPadding(i.getSystemWindowInsetLeft(), i.getSystemWindowInsetTop(),
                    i.getSystemWindowInsetRight(), i.getSystemWindowInsetBottom());
            return i;
        });
    }

}
