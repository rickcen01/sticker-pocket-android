package com.stickerpocket.app;

import android.app.Activity;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.ResultReceiver;
import android.provider.DocumentsContract;
import android.provider.Settings;
import android.view.Gravity;
import android.view.inputmethod.InputMethodInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

/** Foreground host for the system IME settings, picker, and the pre-MediaStore export flow. */
public final class KeyboardSetupActivity extends Activity {
    private static final String DOUYIN_SETTINGS = "com.stickerpocket.app.DOUYIN_ATTACHMENT_SETTINGS";
    private static final int CREATE = 1;
    private TextView status;
    private LegacyExport export;
    private Button douyinControl;

    static Intent douyinSettings(Context context) {
        return new Intent(context, KeyboardSetupActivity.class).setAction(DOUYIN_SETTINGS);
    }

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        if (GalleryOriginals.PICK_DESTINATION.equals(getIntent().getAction())) {
            setupExport(state);
        } else if (DOUYIN_SETTINGS.equals(getIntent().getAction())) {
            setupDouyin();
        } else {
            setupKeyboard();
        }
    }

    private LinearLayout page(String title) {
        setTitle(title);
        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setBackgroundColor(PocketUi.PAPER);
        PocketUi.insets(this, scroll);
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setGravity(Gravity.CENTER_VERTICAL);
        PocketUi.pad(page, 24, 24, 24, 24);
        scroll.addView(page, -1, -2);
        page.addView(PocketUi.text(this, "表情口袋", 14, PocketUi.PURPLE, true));
        page.addView(PocketUi.text(this, title, 26, PocketUi.INK, true), PocketUi.gap(this, -1, -2, 8));
        status = PocketUi.text(this, "", 16, PocketUi.MUTED, false);
        status.setAccessibilityLiveRegion(android.view.View.ACCESSIBILITY_LIVE_REGION_POLITE);
        status.setLineSpacing(PocketUi.dp(this, 3), 1f);
        page.addView(status, PocketUi.gap(this, -1, -2, 10));
        setContentView(scroll);
        return page;
    }

    private void setupKeyboard() {
        LinearLayout page = page("图片键盘");
        page.addView(PocketUi.button(this, "打开系统输入法设置", PocketUi.LILAC, PocketUi.PURPLE, v -> {
            try { startActivity(new Intent(Settings.ACTION_INPUT_METHOD_SETTINGS)); }
            catch (RuntimeException e) { message("请在手机设置的「输入法」中开启表情口袋。"); }
        }), PocketUi.gap(this, -1, -2, 24));
        page.addView(PocketUi.button(this, "选择当前键盘", PocketUi.PURPLE, PocketUi.WHITE, v -> {
            InputMethodManager manager = getSystemService(InputMethodManager.class);
            try {
                if (manager != null) manager.showInputMethodPicker();
                else message("系统键盘选择器暂不可用。");
            } catch (RuntimeException e) { message("请从系统输入法设置选择当前键盘。"); }
        }), PocketUi.gap(this, -1, -2, 10));
        page.addView(PocketUi.button(this, "返回聊天", PocketUi.PAPER, PocketUi.PURPLE,
                v -> finish()), PocketUi.gap(this, -1, -2, 10));
    }

    private void setupDouyin() {
        LinearLayout page = page("抖音原生附件");
        TextView explanation = PocketUi.text(this,
                "适配 Android 13 及以上的抖音 38.6.0。打开要发送的对话，点悬浮球「收」，再点一张 GIF 或图片。普通图片效果尚待真机确认。\n\n"
                + "表情口袋会在系统相册中为所选原件创建单图专辑，通过无障碍服务识别抖音的聊天和附件控件，打开相册选取这张表情，并代点抖音的发送按钮。对话可能立即收到，请先确认聊天对象。\n\n"
                + "在系统无障碍设置中单独开启「表情口袋 · 抖音附件」。随时可在同一位置关闭，关掉后仍可从悬浮球使用通用快发和系统分享。",
                16, PocketUi.INK, false);
        explanation.setLineSpacing(PocketUi.dp(this, 2), 1f);
        page.addView(explanation, PocketUi.gap(this, -1, -2, 12));
        douyinControl = PocketUi.button(this, "前往系统无障碍设置", PocketUi.PURPLE, PocketUi.WHITE, v -> {
            try { startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)); }
            catch (android.content.ActivityNotFoundException e) { message("请在手机系统设置中打开「无障碍」。"); }
        });
        page.addView(douyinControl, PocketUi.gap(this, -1, -2, 18));
        page.addView(PocketUi.button(this, "返回", PocketUi.PAPER, PocketUi.PURPLE, v -> finish()),
                PocketUi.gap(this, -1, -2, 8));
    }

    @Override protected void onResume() {
        super.onResume();
        if (export == null) updateSetup();
    }

    @Override public void onWindowFocusChanged(boolean focused) {
        super.onWindowFocusChanged(focused);
        if (focused && export == null) updateSetup();
    }

    private void updateSetup() {
        if (status == null) return;
        if (douyinControl != null) {
            boolean supported = Build.VERSION.SDK_INT >= 33;
            boolean active = supported && DouyinAttachmentService.available();
            status.setText(!supported ? "当前系统版本较低，可继续使用通用快发和分享。"
                    : active ? "抖音附件服务已开启" : "抖音附件服务未连接");
            douyinControl.setEnabled(supported);
            douyinControl.setText(active ? "去系统管理或关闭" : "前往系统无障碍设置");
            return;
        }
        ComponentName ime = new ComponentName(this, PocketIme.class);
        InputMethodManager manager = getSystemService(InputMethodManager.class);
        boolean enabled = false, selected = false;
        try {
            if (manager != null) {
                for (InputMethodInfo item : manager.getEnabledInputMethodList()) {
                    if (ime.equals(item.getComponent())) { enabled = true; break; }
                }
            }
            if (Build.VERSION.SDK_INT >= 34 && manager != null) {
                InputMethodInfo current = manager.getCurrentInputMethodInfo();
                selected = current != null && ime.equals(current.getComponent());
            } else {
                String current = Settings.Secure.getString(getContentResolver(), Settings.Secure.DEFAULT_INPUT_METHOD);
                selected = current != null && ime.equals(ComponentName.unflattenFromString(current));
            }
        } catch (RuntimeException ignored) { }
        if (selected) status.setText("当前使用表情口袋。返回聊天并点输入框，即可选择原件；要打字时点「切回打字键盘」。");
        else if (enabled) status.setText("表情口袋已启用。点「选择当前键盘」切换，返回支持图片的聊天输入框即可使用。");
        else status.setText("先在系统输入法设置中启用「表情口袋图片键盘」，再回到这里选择它。");
    }

    @SuppressWarnings("deprecation")
    private void setupExport(Bundle state) {
        page("保存表情原件");
        export = (LegacyExport) getLastNonConfigurationInstance();
        if (export != null) {
            export.host = this;
            status.setText(export.writing ? "正在写入原文件…" : "请选择原件的保存位置。");
            if (export.done) finish();
            return;
        }
        Intent intent = getIntent();
        Uri source = intent.getParcelableExtra(GalleryOriginals.SOURCE);
        ResultReceiver receiver = intent.getParcelableExtra(GalleryOriginals.CALLBACK);
        export = new LegacyExport(getApplicationContext(), source, receiver);
        export.host = this;
        if (source == null || intent.getType() == null) { export.complete(false); return; }
        if (state != null) {
            Uri destination = state.getParcelable("writingTo");
            if (destination != null) { export.write(destination); return; }
            if (state.getBoolean("pickerOpen")) {
                status.setText("请选择原件的保存位置。");
                return;
            }
        }
        status.setText("请选择保存位置。放入 Pictures 后，可在聊天应用的相册查找。");
        Intent pick = new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                .setType(intent.getType()).putExtra(Intent.EXTRA_TITLE, intent.getStringExtra(Intent.EXTRA_TITLE))
                .putExtra(DocumentsContract.EXTRA_INITIAL_URI, DocumentsContract.buildDocumentUri(
                        "com.android.externalstorage.documents", "primary:Pictures"));
        try { startActivityForResult(pick, CREATE); }
        catch (RuntimeException e) { message("系统文件选择器不可用。"); export.complete(false); }
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request != CREATE || export == null || export.done) return;
        if (result == RESULT_OK && data != null && data.getData() != null) export.write(data.getData());
        else export.complete(false);
    }

    @Override public Object onRetainNonConfigurationInstance() { return export; }

    @Override protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        if (export != null) {
            state.putBoolean("pickerOpen", !export.writing && !export.done);
            state.putParcelable("writingTo", export.destination);
        }
    }

    @Override protected void onDestroy() {
        if (export != null && export.host == this) {
            export.host = null;
            if (isFinishing() && !export.writing) export.complete(false);
        }
        super.onDestroy();
    }

    @Override public void onBackPressed() {
        if (export != null && export.writing) message("正在保存原文件。");
        else super.onBackPressed();
    }

    private void message(String text) { Toast.makeText(this, text, Toast.LENGTH_SHORT).show(); }

    private static final class LegacyExport {
        final Context app;
        final Uri source;
        final ResultReceiver receiver;
        KeyboardSetupActivity host;
        Uri destination;
        boolean writing, done;

        LegacyExport(Context app, Uri source, ResultReceiver receiver) {
            this.app = app;
            this.source = source;
            this.receiver = receiver;
        }

        void write(Uri target) {
            if (writing || done) return;
            destination = target;
            writing = true;
            if (host != null) host.status.setText("正在写入原文件…");
            GalleryOriginals.saveDocument(app, source, target, this::complete);
        }

        void complete(boolean success) {
            if (done) return;
            done = true;
            if (host != null) host.finish();
            if (receiver != null) receiver.send(success ? RESULT_OK : RESULT_CANCELED, null);
        }
    }
}
