package com.stickerpocket.app;

import android.content.Context;
import android.content.pm.PackageManager;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;

import com.stickerpocket.pairing.LocalActivation;

import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import rikka.shizuku.Shizuku;

/** A single user-initiated connection. Only the pairing identity survives leaving this flow. */
final class ShizukuConnectSession {
    enum Step { CHECK, NEED_PAIR, CODE, PAIRING, DISCOVER, STARTING, WAIT_BINDER, RETRY, READY }
    private static final long AWAY_TIMEOUT_MS = 3 * 60_000L;
    private static int nextGrantRequest = 32_000;

    final Context app;
    final Handler main = new Handler(Looper.getMainLooper());
    String replyToken;
    final ExecutorService io = Executors.newSingleThreadExecutor();
    private IBinder attachedService;
    final Shizuku.OnBinderReceivedListener binderReceived = () -> {
        attachedService = Shizuku.getBinder();
        checkBinder();
    };
    private final Runnable binderTimeout = () -> {
        if (!checkBinder()) retry("启动器已运行，但表情口袋还没有连上 Shizuku。可重试或打开管理器检查状态。");
    };
    private final Runnable codeTimeout = () -> needPair("本次配对已超时。请重新打开系统的配对码弹窗。");
    private LocalAdbDiscovery discovery;
    private int attempt, pairPort;
    private String digits;
    QuickConnectActivity host;
    Step step = Step.CHECK;
    boolean manual, notification, closed, requestingGrant, grantDeclined, pairAfterPermission;
    String message = "正在检查 Shizuku…";

    private final int grantRequest = nextGrantRequest++;
    private final Runnable grantTimeout = () -> {
        if (!closed && requestingGrant && step == Step.READY) grantFinished(false);
    };
    private final Shizuku.OnRequestPermissionResultListener grantResult = (request, grant) -> {
        if (!closed && request == grantRequest && step == Step.READY) {
            grantFinished(grant == PackageManager.PERMISSION_GRANTED);
        }
    };
    private final Runnable awayTimeout = () -> {
        QuickConnectActivity background = host;
        close();
        if (background != null && !background.isFinishing()) background.finish();
    };

    ShizukuConnectSession(Context context) {
        app = context.getApplicationContext();
        Shizuku.addRequestPermissionResultListener(grantResult);
    }

    void attach(QuickConnectActivity next) {
        QuickConnectActivity former = host;
        host = next;
        main.removeCallbacks(awayTimeout);
        if (former != null && former != next) former.finish();
    }

    void foreground() { main.removeCallbacks(awayTimeout); }

    void background() {
        main.removeCallbacks(awayTimeout);
        main.postDelayed(awayTimeout, AWAY_TIMEOUT_MS);
    }

    void requestGrant() {
        if (closed || requestingGrant || grantDeclined || step != Step.READY) return;
        if (Shizuku.shouldShowRequestPermissionRationale()) {
            grantFinished(false);
            return;
        }
        requestingGrant = true;
        main.postDelayed(grantTimeout, 30_000);
        Shizuku.requestPermission(grantRequest);
    }

    void grantFinished(boolean granted) {
        main.removeCallbacks(grantTimeout);
        boolean changed = requestingGrant || grantDeclined == granted;
        requestingGrant = false;
        grantDeclined = !granted;
        if (changed) update();
    }

    void begin() {
        Shizuku.addBinderReceivedListenerSticky(binderReceived);
        if (checkBinder()) return;
        OfficialManagerBinder.request(this);
        int current = attempt;
        io.execute(() -> {
            boolean paired;
            try { paired = LocalActivation.hasIdentity(app); } catch (Exception failure) { paired = false; }
            boolean saved = paired;
            main.post(() -> {
                if (!current(current) || checkBinder()) return;
                if (saved) connect();
                else needPair("首次连接需要 Android 无线调试显示的六位配对码。以后可直接连接。");
            });
        });
    }

    boolean checkBinder() {
        if (closed) return false;
        try { if (attachedService == null || attachedService != Shizuku.getBinder() || !attachedService.pingBinder()) return false; }
        catch (RuntimeException unavailable) { return false; }
        if (step != Step.READY) {
            reset();
            step = Step.READY;
            message = "Shizuku 已连接，返回表情口袋即可继续。";
            update();
        }
        return true;
    }

    void pairing() {
        reset();
        replyToken = UUID.randomUUID().toString();
        step = Step.CODE;
        message = "在系统「无线调试」中点「使用配对码配对设备」，保持弹窗打开。"
                + (notification ? "下拉通知栏，在表情口袋的通知中输入六位码。也可以分屏在此输入。" : "请将系统设置和表情口袋分屏，在此输入六位码。");
        discover(true);
        main.postDelayed(codeTimeout, 150_000);
        update();
    }

    void submit(String code, int manualPort) {
        if (step != Step.CODE) return;
        if (code == null || !code.matches("[0-9]{6}")) {
            message = "请输入当前系统弹窗里的六位数字。";
            update();
            return;
        }
        digits = code;
        if (manualPort > 0) pairPort = manualPort;
        if (pairPort == 0) {
            message = "已收到配对码，正在等待本机配对端口。请保持系统弹窗打开。";
            update();
        } else pair();
    }

    private void pair() {
        cancelDiscovery();
        main.removeCallbacks(codeTimeout);
        final int current = ++attempt, port = pairPort;
        final String code = digits;
        digits = null;
        step = Step.PAIRING;
        message = "正在与本机配对…";
        update();
        io.execute(() -> {
            boolean success;
            try { LocalActivation.pair(app, port, code); success = true; }
            catch (Exception | LinkageError failure) { success = false; }
            boolean paired = success;
            main.post(() -> {
                if (!current(current)) return;
                if (paired) connect();
                else needPair("配对未完成。请打开新的配对码弹窗，再输入它显示的六位码。");
            });
        });
    }

    void connect() {
        if (checkBinder()) return;
        reset();
        step = Step.DISCOVER;
        message = "正在查找这台手机的无线调试连接端口…";
        discover(false);
        update();
    }

    private void discover(boolean pairing) {
        int current = attempt;
        discovery = LocalAdbDiscovery.start(app, pairing, new LocalAdbDiscovery.Callback() {
            @Override public void onPort(int port) {
                if (!current(current)) return;
                discovery = null;
                if (!pairing) { start(port); return; }
                pairPort = port;
                if (digits != null) pair();
                else { message = "已找到本机配对端口。请在" + (notification ? "通知或本页" : "本页") + "输入系统显示的六位码。"; update(); }
            }

            @Override public void onUnavailable() {
                if (!current(current)) return;
                discovery = null;
                if (!pairing) { retry("没有发现本机连接端口。请确认 Wi-Fi 和无线调试已开启，然后重试。也可以手动填写连接端口。"); return; }
                manual = true;
                message = "尚未发现配对端口。可按系统弹窗填写配对端口和六位码，或重新开始配对。";
                update();
            }
        });
    }

    void start(int port) {
        if (step != Step.DISCOVER && step != Step.RETRY) return;
        if (checkBinder()) return;
        reset();
        int current = attempt;
        step = Step.STARTING;
        message = "正在通过本机无线调试启动官方 Shizuku…";
        update();
        io.execute(() -> {
            String error = null;
            try { LocalActivation.startOfficialShizuku(app, port); }
            catch (Exception failure) { error = failure.getMessage(); if (error == null) error = "本机连接未成功，请重试。"; }
            catch (LinkageError failure) { error = "当前系统未能启动 Shizuku。"; }
            String reason = error;
            main.post(() -> {
                if (!current(current) || checkBinder()) return;
                if (reason != null) { retry(reason); return; }
                step = Step.WAIT_BINDER;
                message = "正在等待官方 Shizuku 连接到表情口袋…";
                // The native starter forks before the manager receives the new Binder.
                for (long delay : new long[]{300, 1200, 3500, 8000}) {
                    main.postDelayed(() -> {
                        if (current(current) && step == Step.WAIT_BINDER && !checkBinder())
                            OfficialManagerBinder.request(this);
                    }, delay);
                }
                main.postDelayed(binderTimeout, 15_000);
                update();
            });
        });
    }

    private void retry(String reason) {
        reset();
        step = Step.RETRY;
        message = reason;
        update();
    }

    private void needPair(String reason) {
        reset();
        step = Step.NEED_PAIR;
        message = reason;
        update();
    }

    private boolean current(int expected) { return !closed && attempt == expected; }

    private void cancelDiscovery() {
        if (discovery != null) discovery.cancel();
        discovery = null;
    }

    private void reset() {
        ++attempt;
        replyToken = null;
        requestingGrant = false;
        grantDeclined = false;
        pairAfterPermission = false;
        cancelDiscovery();
        main.removeCallbacks(codeTimeout);
        main.removeCallbacks(binderTimeout);
        main.removeCallbacks(grantTimeout);
        digits = null;
        pairPort = 0;
        manual = false;
    }

    private void update() {
        if (host != null) host.render();
        if (notification && !closed) QuickConnectActivity.updateNotification(this);
    }

    void close() {
        if (closed) return;
        closed = true;
        reset();
        host = null;
        main.removeCallbacks(awayTimeout);
        Shizuku.removeRequestPermissionResultListener(grantResult);
        Shizuku.removeBinderReceivedListener(binderReceived);
        io.shutdownNow();
        QuickConnectActivity.release(this);
    }
}
