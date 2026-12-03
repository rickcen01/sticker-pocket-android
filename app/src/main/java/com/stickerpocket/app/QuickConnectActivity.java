package com.stickerpocket.app;

import android.Manifest;
import android.app.Activity;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.RemoteInput;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Bundle;
import android.net.Uri;
import android.provider.Settings;
import android.text.InputFilter;
import android.text.InputType;
import android.view.View;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import rikka.shizuku.Shizuku;

import static com.stickerpocket.app.PocketUi.*;
import static com.stickerpocket.app.ShizukuConnectSession.Step;

/** First pairing uses Android's code. Reconnection uses this installation's saved identity. */
public final class QuickConnectActivity extends Activity {
    private static final int NOTIFICATION_ID = 3182, ASK_NOTIFY = 3183, OPEN_SETTINGS = 3184;
    private static final String CHANNEL = "local_adb_pairing", CODE = "pair_code";
    private static ShizukuConnectSession active;
    private ShizukuConnectSession session;
    private LinearLayout page;
    private TextView state;
    private EditText code, port;
    private Button send, pair, retry, settings, manual, manager;
    private boolean resumed, managerInstalled;

    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        setTitle("一键连接 Shizuku");
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        session = active;
        boolean fresh = session == null || session.closed;
        if (fresh) {
            cancelNotification(this);
            session = new ShizukuConnectSession(this);
        }
        active = session;
        session.attach(this);

        ScrollView scroll = new ScrollView(this);
        insets(this, scroll);
        scroll.setBackgroundColor(PAPER);
        page = new LinearLayout(this);
        page.setFocusableInTouchMode(true);
        page.setOrientation(LinearLayout.VERTICAL);
        pad(page, 22, 24, 22, 24);
        scroll.addView(page);
        page.addView(text(this, "连接表情口袋和 Shizuku", 25, INK, true));
        state = text(this, "", 16, MUTED, false);
        state.setLineSpacing(dp(this, 3), 1f);
        state.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        page.addView(state, gap(this, -1, -2, 14));
        pair = action("打开无线调试并配对", true, v -> preparePairing());
        retry = action("重新连接", true, v -> session.connect());
        settings = action("打开无线调试设置", false, v -> openSettings());
        manual = action("手动填写端口", false, v -> { session.manual = true; render(); });
        port = field("端口", 5, false);
        code = field("六位配对码", 6, true);
        send = action("配对并连接", true, v -> submit());
        code.setOnEditorActionListener((v, actionId, event) -> {
            if (actionId != EditorInfo.IME_ACTION_DONE) return false;
            submit();
            return true;
        });
        manager = action("打开 Shizuku 管理器", false, v -> {
            Intent target = getPackageManager().getLaunchIntentForPackage("moe.shizuku.privileged.api");
            if (target == null) target = new Intent(Intent.ACTION_VIEW,
                    Uri.parse("https://github.com/RikkaApps/Shizuku/releases/tag/v13.6.0"));
            try { startActivity(target); }
            catch (RuntimeException missing) { state.setText("请打开官方 Shizuku 管理器或从官方发布页安装。"); }
        });
        action("返回", false, v -> finish());
        setContentView(scroll);
        managerInstalled = hasManager();
        if (fresh && managerInstalled) session.begin();
        render();
    }

    private Button action(String label, boolean primary, View.OnClickListener listener) {
        Button view = button(this, label, primary ? PURPLE : LILAC, primary ? WHITE : PURPLE, v -> {
            if (ownsSession()) listener.onClick(v);
        });
        page.addView(view, gap(this, -1, -2, 10));
        return view;
    }

    private EditText field(String name, int length, boolean secret) {
        EditText view = new EditText(this);
        view.setSingleLine();
        view.setInputType(InputType.TYPE_CLASS_NUMBER | (secret ? InputType.TYPE_NUMBER_VARIATION_PASSWORD : 0));
        view.setFilters(new InputFilter[]{new InputFilter.LengthFilter(length)});
        view.setImeOptions(EditorInfo.IME_ACTION_DONE | EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
        view.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        view.setImportantForContentCapture(View.IMPORTANT_FOR_CONTENT_CAPTURE_NO);
        view.setSaveEnabled(false);
        view.setHint(name);
        page.addView(view, gap(this, -1, -2, 10));
        return view;
    }

    private void submit() {
        if (!ownsSession()) return;
        boolean pairing = session.step == Step.CODE;
        int number = 0;
        if (port.getVisibility() == View.VISIBLE) {
            String value = port.getText().toString().trim();
            if (value.matches("[0-9]{1,5}")) number = Integer.parseInt(value);
            if (number < 1 || number > 65535) { port.setError("请输入 1 至 65535 的端口号"); return; }
        }
        if (!pairing) { session.start(number); return; }
        String digits = code.getText().toString();
        if (!digits.matches("[0-9]{6}")) { code.setError("请输入六位数字"); return; }
        code.getText().clear();
        session.submit(digits, number);
    }

    void render() {
        if (!ownsSession()) return;
        Step s = session.step;
        String message = session.message;
        if (!managerInstalled) message = "请先安装官方 Shizuku 13.6.0，再返回本页配对。";
        else if (s == Step.READY) message = session.grantDeclined
                ? "Shizuku 已启动。请打开管理器，在「已授权应用」中允许表情口袋，然后返回本页。"
                : "Shizuku 已启动，正在确认表情口袋的授权…";
        state.setText(message);
        boolean pairing = s == Step.CODE;
        boolean connect = s == Step.RETRY || s == Step.DISCOVER;
        visible(pair, s == Step.NEED_PAIR || s == Step.RETRY || pairing && session.manual);
        pair.setText(s == Step.NEED_PAIR ? "打开无线调试并配对" : "重新配对");
        visible(retry, s == Step.RETRY);
        visible(settings, connect);
        visible(manual, (pairing || connect) && !session.manual);
        visible(port, (pairing || connect) && session.manual);
        port.setHint(pairing ? "配对弹窗中的配对端口" : "无线调试主页的连接端口");
        if (!session.manual) port.getText().clear();
        visible(code, pairing);
        if (!pairing) code.getText().clear();
        visible(send, pairing || connect && session.manual);
        send.setText(pairing ? "配对并连接" : "连接这个端口");
        visible(manager, !managerInstalled || s == Step.NEED_PAIR || s == Step.RETRY || s == Step.READY && session.grantDeclined);
        manager.setText(!managerInstalled ? "下载官方 Shizuku" : s == Step.READY && session.grantDeclined
                ? "打开管理器授权表情口袋" : "打开 Shizuku 管理器");
        if (s == Step.READY && resumed && hasWindowFocus() && !isFinishing()) requestGrant();
    }

    private boolean hasManager() {
        return getPackageManager().getLaunchIntentForPackage("moe.shizuku.privileged.api") != null;
    }

    private boolean ownsSession() {
        return !isFinishing() && session != null && !session.closed && active == session && session.host == this;
    }

    private void requestGrant() {
        if (!ownsSession() || !resumed || !hasWindowFocus()) return;
        try {
            if (Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED) {
                Toast.makeText(this, "表情口袋已连接并获得 Shizuku 授权", Toast.LENGTH_LONG).show();
                setResult(RESULT_OK);
                finish();
            } else session.requestGrant();
        } catch (RuntimeException unavailable) {
            if (!session.checkBinder()) session.connect();
            else session.grantFinished(false);
        }
    }

    @Override public void onWindowFocusChanged(boolean focused) {
        super.onWindowFocusChanged(focused);
        if (focused && state != null && ownsSession()) {
            continuePairingWhenFocused();
            if (session.step == Step.READY) render();
        }
    }

    private static void visible(View view, boolean show) { view.setVisibility(show ? View.VISIBLE : View.GONE); }

    private void preparePairing() {
        NotificationManager nm = getSystemService(NotificationManager.class);
        nm.createNotificationChannel(new NotificationChannel(CHANNEL, "本机无线配对", NotificationManager.IMPORTANCE_DEFAULT));
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
                && !getPreferences(MODE_PRIVATE).getBoolean("askedNotification", false)) {
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, ASK_NOTIFY);
        } else startPairing();
    }

    @Override public void onRequestPermissionsResult(int request, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(request, permissions, results);
        if (request != ASK_NOTIFY || !ownsSession() || results.length == 0) return;
        getPreferences(MODE_PRIVATE).edit().putBoolean("askedNotification", true).apply();
        session.pairAfterPermission = true;
        continuePairingWhenFocused();
    }

    private void continuePairingWhenFocused() {
        if (!ownsSession() || !session.pairAfterPermission || !resumed || !hasWindowFocus()) return;
        session.pairAfterPermission = false;
        if (!session.checkBinder()) startPairing();
    }

    private void startPairing() {
        NotificationManager manager = getSystemService(NotificationManager.class);
        NotificationChannel channel = manager.getNotificationChannel(CHANNEL);
        session.notification = manager.areNotificationsEnabled() && channel != null
                && channel.getImportance() != NotificationManager.IMPORTANCE_NONE;
        session.pairing();
        openSettings();
    }

    private void openSettings() {
        Intent target = new Intent().setClassName("com.android.settings", "com.android.settings.Settings$WirelessDebuggingActivity");
        if (isInMultiWindowMode()) target.addFlags(Intent.FLAG_ACTIVITY_LAUNCH_ADJACENT | Intent.FLAG_ACTIVITY_NEW_TASK);
        try { startActivityForResult(target, OPEN_SETTINGS); }
        catch (RuntimeException unavailable) {
            Intent fallback = new Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS)
                    .putExtra(":settings:fragment_args_key", "toggle_adb_wireless");
            if (isInMultiWindowMode()) fallback.addFlags(Intent.FLAG_ACTIVITY_LAUNCH_ADJACENT | Intent.FLAG_ACTIVITY_NEW_TASK);
            try { startActivityForResult(fallback, OPEN_SETTINGS); }
            catch (RuntimeException missing) {
                state.setText("请手动打开系统「开发者选项 → 无线调试」。");
            }
        }
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request == OPEN_SETTINGS && ownsSession() && session.step == Step.RETRY) session.connect();
    }

    static void updateNotification(ShizukuConnectSession flow) {
        Context app = flow.app;
        Notification.Builder n = new Notification.Builder(app, CHANNEL).setSmallIcon(R.drawable.pocket_icon)
                .setContentTitle("表情口袋 · 本机无线配对").setContentIntent(returnToApp(app))
                .setVisibility(Notification.VISIBILITY_PRIVATE).setOnlyAlertOnce(true)
                .setTimeoutAfter(180_000);
        if (flow.step == Step.CODE) {
            Intent reply = new Intent(app, PairReply.class).setAction(flow.replyToken);
            int flags = PendingIntent.FLAG_UPDATE_CURRENT;
            if (Build.VERSION.SDK_INT >= 31) flags |= PendingIntent.FLAG_MUTABLE;
            PendingIntent answer = PendingIntent.getBroadcast(app, NOTIFICATION_ID, reply, flags);
            RemoteInput input = new RemoteInput.Builder(CODE).setLabel("系统弹窗的六位配对码").build();
            n.setContentText("保持系统配对弹窗打开，点「输入配对码」。").setOngoing(true)
                    .addAction(new Notification.Action.Builder(null, "输入配对码", answer).addRemoteInput(input).build());
        } else {
            String text = flow.step == Step.READY ? "Shizuku 已连接，点此返回表情口袋确认授权" : flow.message;
            n.setContentText(text).setStyle(new Notification.BigTextStyle().bigText(text));
        }
        app.getSystemService(NotificationManager.class).notify(NOTIFICATION_ID, n.build());
    }

    static void cancelNotification(Context app) { app.getSystemService(NotificationManager.class).cancel(NOTIFICATION_ID); }

    private static PendingIntent returnToApp(Context app) {
        Intent back = new Intent(app, QuickConnectActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        return PendingIntent.getActivity(app, NOTIFICATION_ID, back, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
    }

    static void release(ShizukuConnectSession finished) {
        if (active == finished) {
            active = null;
            cancelNotification(finished.app);
        }
    }

    public static final class PairReply extends BroadcastReceiver {
        @Override public void onReceive(Context context, Intent intent) {
            ShizukuConnectSession flow = active;
            if (flow == null || flow.closed) {
                Notification ended = new Notification.Builder(context, CHANNEL).setSmallIcon(R.drawable.pocket_icon)
                        .setContentTitle("本次配对已结束").setContentText("点此返回表情口袋，重新获取系统配对码。")
                        .setContentIntent(returnToApp(context)).setAutoCancel(true).setOnlyAlertOnce(true)
                        .setTimeoutAfter(180_000).setVisibility(Notification.VISIBILITY_PRIVATE).build();
                context.getSystemService(NotificationManager.class).notify(NOTIFICATION_ID, ended);
                return;
            }
            if (flow.closed || flow.step != Step.CODE || flow.replyToken == null || !flow.replyToken.equals(intent.getAction())) return;
            Bundle answers = RemoteInput.getResultsFromIntent(intent);
            CharSequence value = answers == null ? null : answers.getCharSequence(CODE);
            if (value != null) flow.submit(value.toString().trim(), 0);
        }
    }

    @Override protected void onResume() {
        super.onResume();
        if (!ownsSession()) { finish(); return; }
        resumed = true;
        session.foreground();
        boolean installed = hasManager();
        if (!managerInstalled && installed) { managerInstalled = true; session.begin(); }
        if (!session.checkBinder() && session.step == Step.READY) session.connect();
        continuePairingWhenFocused();
        render();
    }
    @Override protected void onPause() { resumed = false; super.onPause(); }
    @Override protected void onStop() {
        if (ownsSession()) session.background();
        super.onStop();
    }
    @Override protected void onDestroy() {
        if (session.host == this) {
            session.host = null;
            if (isFinishing()) session.close();
            else session.background();
        }
        super.onDestroy();
    }
}
