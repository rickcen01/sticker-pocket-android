package com.stickerpocket.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.text.InputType;
import android.view.View;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import com.stickerpocket.pairing.LocalActivation;
import com.stickerpocket.pairing.LocalActivation.StartFailure;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/** Foreground setup for the public shared-media reader on this device. */
public final class EmbeddedSetupActivity extends Activity {
    static final String RETURN_ON_CONNECT = "com.stickerpocket.app.RETURN_ON_CONNECT";
    private Setup setup;
    private LinearLayout page;
    private EditText pairPort, code, connectionPort;
    private Button pairButton, startButton, stopButton, forgetButton;
    private TextView state, feedback;
    private final Runnable changed = this::render;

    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        setTitle("内置媒体服务");
        setup = (Setup) getLastNonConfigurationInstance();
        if (setup == null) setup = new Setup(getApplicationContext());
        setup.host = this;
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        ScrollView scroll = new ScrollView(this);
        PocketUi.insets(this, scroll);
        scroll.setBackgroundColor(PocketUi.PAPER);
        page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setFocusableInTouchMode(true);
        PocketUi.pad(page, 24, 24, 24, 28);
        scroll.addView(page, -1, -2);
        text("内置媒体服务", 26, true);
        text("授权后，表情口袋可以读取微信、QQ、抖音的外部媒体缓存和公开相册，以及下载和图片目录里的 GIF。扫描时只读取你选择的来源。", 15, false);
        state = text("", 17, true);
        state.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        if (Build.VERSION.SDK_INT >= 30) {
            text("在系统「开发者选项」中打开「无线调试」。从最近任务将设置和表情口袋分屏，配对弹窗就能保持打开。若手机未提供分屏，可以用最近任务切换；弹窗已关闭时请重新获取配对码。", 15, false);
            button("打开系统开发者选项", false, v -> openSettings());
            text("首次配对", 20, true);
            text("在「无线调试」点「使用配对码配对设备」。输入弹窗里地址冒号后的端口和六位配对码。", 15, false);
            pairPort = field("配对端口", false);
            code = field("六位配对码", true);
            pairButton = button("与本机配对", false, v -> pair());
            text("启动内置媒体服务", 20, true);
            text("关闭配对弹窗，在「无线调试」主页找到「IP 地址和端口」。只填写此处冒号后的连接端口。", 15, false);
            connectionPort = field("连接端口", false);
            startButton = button("授权并启动内置媒体服务", true, v -> {
                if (EmbeddedPublicProvider.isReady()) {
                    setResult(RESULT_OK);
                    finish();
                } else startReader();
            });
            if (saved != null) {
                pairPort.setText(saved.getString("pairPort", ""));
                connectionPort.setText(saved.getString("connectionPort", ""));
            }
        }
        feedback = text("", 15, false);
        feedback.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        stopButton = button("停止内置媒体服务", false, v -> setup.stop());
        if (Build.VERSION.SDK_INT >= 30) {
            forgetButton = button("清除本机配对", false, v -> new AlertDialog.Builder(this)
                    .setTitle("清除本机配对？").setMessage("将停止内置媒体服务，并清除表情口袋保存的本机配对凭据。"
                            + "你也可以在系统无线调试的「已配对的设备」中移除对应记录。")
                    .setNegativeButton("取消", null).setPositiveButton("停止并清除", (d, w) -> setup.forget()).show());
        }
        button("返回", false, v -> finish());
        setContentView(scroll);
        render();
    }

    private TextView text(String value, int size, boolean bold) {
        TextView view = PocketUi.text(this, value, size, bold ? PocketUi.INK : PocketUi.MUTED, bold);
        view.setLineSpacing(PocketUi.dp(this, 2), 1f);
        page.addView(view, PocketUi.gap(this, -1, -2, page.getChildCount() == 0 ? 0 : bold ? 22 : 8));
        return view;
    }

    private Button button(String label, boolean primary, View.OnClickListener click) {
        Button view = PocketUi.button(this, label, primary ? PocketUi.PURPLE : PocketUi.LILAC,
                primary ? PocketUi.WHITE : PocketUi.PURPLE, click);
        page.addView(view, PocketUi.gap(this, -1, -2, 10));
        return view;
    }

    private EditText field(String name, boolean secret) {
        TextView label = text(name, 14, false);
        EditText view = new EditText(this);
        view.setSingleLine();
        view.setInputType(InputType.TYPE_CLASS_NUMBER | (secret ? InputType.TYPE_NUMBER_VARIATION_PASSWORD : 0));
        view.setImeOptions(EditorInfo.IME_ACTION_DONE | EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
        view.setId(View.generateViewId());
        view.setSaveEnabled(false);
        view.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        if (Build.VERSION.SDK_INT >= 29) view.setImportantForContentCapture(View.IMPORTANT_FOR_CONTENT_CAPTURE_NO);
        label.setLabelFor(view.getId());
        page.addView(view, -1, -2);
        return view;
    }

    private void openSettings() {
        Intent intent = new Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS);
        if (isInMultiWindowMode()) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_LAUNCH_ADJACENT);
        try { startActivity(intent); }
        catch (RuntimeException unavailable) {
            setup.message = "请手动打开系统设置，搜索「开发者选项」或「无线调试」。";
            render();
        }
    }

    private int port(EditText field) {
        String digits = field.getText().toString().trim();
        if (digits.matches("[0-9]{1,5}")) {
            int number = Integer.parseInt(digits);
            if (number > 0 && number <= 65535) return number;
        }
        field.setError("请填写 1 至 65535 的端口号。");
        field.requestFocus();
        return 0;
    }

    private void pair() {
        int port = port(pairPort);
        if (port == 0) return;
        String digits = code.getText().toString();
        if (!digits.matches("[0-9]{6}")) {
            code.setError("请输入系统弹窗显示的六位数字。");
            code.requestFocus();
            return;
        }
        code.getText().clear();
        setup.pair(port, digits);
    }

    private void startReader() {
        int port = port(connectionPort);
        if (port != 0) setup.start(this, port);
    }

    private void render() {
        if (state == null || feedback == null) return;
        boolean ready = EmbeddedPublicProvider.isReady();
        boolean pending = EmbeddedPublicProvider.isPending();
        if (setup.operation == Operation.START && ready) setup.connected();
        if (ready && getIntent().getBooleanExtra(RETURN_ON_CONNECT, false)) {
            setResult(RESULT_OK);
            if (!isFinishing()) finish();
            return;
        }
        boolean idle = setup.operation == Operation.IDLE;
        if (ready) state.setText("内置媒体服务已连接");
        else if (pending) state.setText("等待内置媒体服务握手");
        else if (Build.VERSION.SDK_INT < 30) state.setText("本机无线调试配对需要 Android 11 或更高版本。当前系统可在「查找 GIF」选择图库或文件夹。");
        else {
            SharedPreferences history = getSharedPreferences(EmbeddedPublicProvider.STATUS_PREFS, MODE_PRIVATE);
            long last = history.getLong("lastHandshake", 0);
            String lastTime = last == 0 ? "" : android.text.format.DateUtils.formatDateTime(this, last,
                    android.text.format.DateUtils.FORMAT_SHOW_DATE | android.text.format.DateUtils.FORMAT_SHOW_TIME);
            String status = "内置媒体服务未连接";
            if (!lastTime.isEmpty()) status += "\n上次成功连接于 " + lastTime;
            String code = history.getString(EmbeddedPublicProvider.LAST_FAILURE, "");
            for (StartFailure failure : StartFailure.values()) {
                if (failure.name().equals(code)) status += "\n上次启动失败：" + failure.message;
            }
            state.setText(status);
        }
        if (pairButton != null) {
            pairButton.setEnabled(idle && !ready && !pending);
            startButton.setText(ready ? "已连接 · 选择查找目录" : "授权并启动内置媒体服务");
            startButton.setEnabled(idle && !pending);
            pairPort.setEnabled(idle && !ready && !pending);
            code.setEnabled(idle && !ready && !pending);
            connectionPort.setEnabled(idle && !ready && !pending);
            forgetButton.setEnabled(setup.operation != Operation.FORGET);
        }
        stopButton.setVisibility(ready || pending || setup.operation == Operation.START ? View.VISIBLE : View.GONE);
        String detail = ready ? "" : setup.message;
        feedback.setText(detail);
        feedback.setVisibility(detail.isEmpty() ? View.GONE : View.VISIBLE);
    }

    @Override protected void onStart() {
        super.onStart();
        EmbeddedPublicProvider.addListener(changed);
        render();
    }
    @Override protected void onStop() {
        EmbeddedPublicProvider.removeListener(changed);
        super.onStop();
    }
    @Override protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        if (pairPort != null) {
            out.putString("pairPort", pairPort.getText().toString());
            out.putString("connectionPort", connectionPort.getText().toString());
        }
    }
    @Override public Object onRetainNonConfigurationInstance() { return setup; }
    @Override protected void onDestroy() {
        setup.host = null;
        if (!isChangingConfigurations()) setup.leave();
        super.onDestroy();
    }

    private enum Operation { IDLE, PAIR, START, FORGET }

    private static final class Setup {
        // Serializing key operations also lets an explicit forget finish after a still-closing pairing attempt.
        private static final ExecutorService IO = Executors.newSingleThreadExecutor();
        final Context context;
        final Handler main = new Handler(Looper.getMainLooper());
        EmbeddedSetupActivity host;
        Operation operation = Operation.IDLE;
        String message = "", nonce;
        int version;
        Future<?> task;
        final Runnable timeout = () -> {
            if (operation != Operation.START) return;
            if (EmbeddedPublicProvider.isReady()) connected();
            else failed(StartFailure.HANDOFF_TIMEOUT);
            paint();
        };

        Setup(Context context) { this.context = context; }
        void paint() { if (host != null) host.render(); }

        void pair(int port, String digits) {
            if (operation != Operation.IDLE) return;
            operation = Operation.PAIR;
            message = "正在与本机配对…";
            int request = ++version;
            paint();
            task = IO.submit(() -> {
                boolean ok;
                try { LocalActivation.pair(context, port, digits); ok = true; }
                catch (Exception failure) { ok = false; }
                String result = ok ? "本机配对已完成。请输入无线调试主页上的连接端口。"
                        : "配对未完成。请保持系统配对弹窗打开，用当前的配对端口和新配对码重试。";
                main.post(() -> complete(request, result));
            });
        }

        void start(EmbeddedSetupActivity activity, int port) {
            if (operation != Operation.IDLE) return;
            final String token;
            try { token = EmbeddedPublicProvider.beginActivation(activity); }
            catch (IllegalStateException unavailable) {
                message = "请先回到此页面，确认当前服务状态后再启动。";
                paint();
                return;
            }
            nonce = token;
            operation = Operation.START;
            int request = ++version;
            message = "已授权本次启动，正在连接本机端口…";
            paint();
            main.postDelayed(timeout, 45_000);
            task = IO.submit(() -> {
                StartFailure failure = tryStart(port, token);
                main.post(() -> {
                    if (request != version) return;
                    if (EmbeddedPublicProvider.isReady()) connected();
                    else if (failure != null) failed(failure);
                    else message = "启动请求已送出，正在等待服务握手。";
                    paint();
                });
            });
        }

        private StartFailure tryStart(int port, String token) {
            try { LocalActivation.start(context, port, token); return null; }
            catch (LocalActivation.StartException failure) { return failure.stage; }
            catch (Exception | LinkageError failure) { return StartFailure.PREPARE; }
        }

        private void failed(StartFailure failure) {
            EmbeddedPublicProvider.failActivation(context, nonce, failure);
            cancel();
            message = "";
        }

        void connected() {
            main.removeCallbacks(timeout);
            version++;
            nonce = null;
            task = null;
            operation = Operation.IDLE;
            message = "";
        }

        void complete(int request, String result) {
            if (request != version) return;
            task = null;
            operation = Operation.IDLE;
            message = result;
            paint();
        }

        void cancel() {
            main.removeCallbacks(timeout);
            ++version;
            String pending = nonce;
            nonce = null;
            operation = Operation.IDLE;
            if (task != null) { task.cancel(true); task = null; }
            if (pending != null) EmbeddedPublicProvider.cancelActivation(pending);
        }

        void stop() {
            cancel();
            EmbeddedPublicProvider.stop();
            message = "内置媒体服务已停止。";
            paint();
        }

        void forget() {
            if (operation == Operation.FORGET) return;
            cancel();
            EmbeddedPublicProvider.stop();
            operation = Operation.FORGET;
            message = "正在清除本应用的配对凭据…";
            int request = ++version;
            paint();
            task = IO.submit(() -> {
                boolean ok;
                try { LocalActivation.forget(context); ok = true; }
                catch (Exception failure) { ok = false; }
                String result = ok ? "本应用保存的配对凭据已清除。"
                        : "清除配对凭据未完成，请重试。也可以从系统无线调试中移除配对记录。";
                main.post(() -> complete(request, result));
            });
        }

        void leave() {
            if (operation != Operation.FORGET) cancel();
        }
    }
}
