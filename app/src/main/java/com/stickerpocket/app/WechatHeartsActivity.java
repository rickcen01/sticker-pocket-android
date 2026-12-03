package com.stickerpocket.app;

import android.content.Intent;
import android.view.Gravity;
import android.widget.LinearLayout;

import static com.stickerpocket.app.PocketUi.*;

/** Shows only originals explicitly filed as WeChat hearts. The complete list lives in WeChat. */
public final class WechatHeartsActivity extends MainActivity {
    @Override boolean heartLibrary() { return true; }

    @Override LinearLayout toolbar() {
        LinearLayout bar = new LinearLayout(this);
        pad(bar, 18, 8, 12, 6);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.addView(text(this, "微信爱心表情", 23, INK, true), new LinearLayout.LayoutParams(0, -2, 1));
        bar.addView(button(this, "返回", PAPER, PURPLE, v -> finish()));
        return bar;
    }

    @Override LinearLayout header() {
        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.VERTICAL);
        pad(head, 18, 6, 18, 6);
        LinearLayout panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setBackground(shape(this, LILAC, 20));
        pad(panel, 16, 16, 16, 12);
        panel.addView(text(this, "微信中的完整爱心列表", 20, INK, true));
        panel.addView(text(this, "打开微信，依次点「我 → 表情 → 设置 → 我添加的表情」。", 15, INK, false),
                gap(this, -1, -2, 6));
        panel.addView(button(this, "打开微信查看", PURPLE, WHITE, v -> openWechat()), gap(this, -2, -2, 10));
        head.addView(panel);
        LinearLayout title = new LinearLayout(this);
        title.setGravity(Gravity.CENTER_VERTICAL);
        title.addView(text(this, "我导入的爱心原件", 21, INK, true), new LinearLayout.LayoutParams(0, -2, 1));
        count = text(this, "", 14, MUTED, false);
        title.addView(count);
        head.addView(title, gap(this, -1, -2, 20));
        head.addView(button(this, "导入爱心原件", LILAC, PURPLE, v -> pick(false)), gap(this, -1, -2, 8));
        return head;
    }

    private void openWechat() {
        Intent launcher = getPackageManager().getLaunchIntentForPackage("com.tencent.mm");
        if (launcher != null) {
            try { startActivity(launcher); return; }
            catch (android.content.ActivityNotFoundException | SecurityException ignored) { }
        }
        toast("当前安卓用户中没有可打开的微信。");
    }
}
