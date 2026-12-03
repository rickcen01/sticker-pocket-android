package com.stickerpocket.pairing;

import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.os.Build;
import android.os.Looper;
import android.os.Process;
import java.io.File;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.locks.ReentrantLock;

/** Explicit, blocking operations for this installation's local public-media reader. */
public final class LocalActivation {
    private static final String OWNER = "com.stickerpocket.app";
    private static final ReentrantLock OPERATION = new ReentrantLock();
    private static final ScheduledThreadPoolExecutor TIMER = new ScheduledThreadPoolExecutor(1, runnable -> {
        Thread thread = new Thread(runnable, "Pocket pairing timeout");
        thread.setDaemon(true);
        return thread;
    });

    static { TIMER.setRemoveOnCancelPolicy(true); }
    private LocalActivation() {}

    public enum StartFailure {
        PREPARE("未能准备本次启动。请回到表情口袋设置页重新点按启动。"),
        NO_IDENTITY("找不到本机配对身份。请先使用系统的六位配对码完成配对。"),
        READ_IDENTITY("无法读取已保存的本机配对身份。请解锁手机后重试，仍失败时可清除本机配对并重新配对。"),
        CONNECT("未能连上本机无线调试端口。请确认无线调试已开启，并重新填写无线调试主页上的连接端口。"),
        SESSION("已连上本机端口，但无线调试安全会话或服务交接未完成。请核对主页的连接端口，并确认系统仍保留本机配对。"),
        SESSION_TIMEOUT("已连上本机端口，等待无线调试安全会话或服务交接超时。请保持无线调试开启后重试。"),
        HANDOFF_TIMEOUT("等待公开媒体服务握手超时。请确认无线调试仍开启，并重新核对主页的连接端口。");

        public final String message;
        StartFailure(String message) { this.message = message; }
    }

    public static final class StartException extends IOException {
        public final StartFailure stage;
        private StartException(StartFailure stage) { super(stage.message); this.stage = stage; }
    }

    /** Indicates that the encrypted local pairing record exists. Starting validates its contents. */
    public static boolean hasIdentity(Context context) throws IOException {
        return SavedIdentity.hasRecord(owner(context));
    }

    /** Read-only attestation of the launcher in the currently installed official package. */
    static File verifiedOfficialShizukuStarter(Context context) throws IOException {
        return OfficialShizukuInstallation.verify(owner(context));
    }

    public static int officialManagerUid(Context context) throws IOException {
        return OfficialShizukuInstallation.trustedManager(owner(context).getPackageManager()).applicationInfo.uid;
    }

    public static void pair(Context context, int port, String code) throws Exception {
        if (code == null || !code.matches("[0-9]{6}")) throw new IOException("请输入系统显示的六位配对码。");
        checkPort(port);
        Context owner = owner(context);
        begin();
        byte[] password = code.getBytes(StandardCharsets.US_ASCII);
        try {
            KeyPair identity = SavedIdentity.load(owner);
            boolean fresh = identity == null;
            if (fresh) identity = SavedIdentity.generate();
            try (Socket socket = new Socket()) {
                ScheduledFuture<?> timeout = deadline(socket);
                try {
                    connect(socket, port);
                    try (PairingConnectionCtx pairing = new PairingConnectionCtx(socket, password, identity, "StickerPocket@Android")) {
                        pairing.start();
                    }
                } finally { timeout.cancel(false); }
            }
            if (fresh) SavedIdentity.save(owner, identity);
        } catch (Exception | LinkageError failure) {
            throw new IOException("本机配对失败，请检查系统配对弹窗中的端口和六位码，再试一次。");
        } finally {
            Arrays.fill(password, (byte) 0);
            OPERATION.unlock();
        }
    }

    public static void start(Context context, int port, String nonce) throws Exception {
        if (nonce == null || !nonce.matches("[0-9a-f]{64}")) throw new IOException("本次启动凭据无效，请重新开始。");
        checkPort(port);
        Context owner = owner(context);
        ApplicationInfo info = owner.getPackageManager().getApplicationInfo(OWNER, 0);
        String base = info.sourceDir;
        if (info.uid != Process.myUid() || base == null || !base.equals(owner.getApplicationInfo().sourceDir)
                || !base.matches("/(?:data/app|mnt/expand/[a-fA-F0-9-]{36}/app)/(?:[a-zA-Z0-9_~+=-]+/)*com\\.stickerpocket\\.app-[a-zA-Z0-9_~+=-]+/base\\.apk")
                || !base.equals(new File(base).getCanonicalPath())) throw new IOException("当前安装路径不受支持。");
        startLocal(owner, port, base, nonce, null);
    }

    /** Launches the installed manager. The Android client must separately check its Binder and permission. */
    public static void startOfficialShizuku(Context context, int port) throws Exception {
        checkPort(port);
        Context app = owner(context);
        File starter = verifiedOfficialShizukuStarter(app);
        startLocal(app, port, null, null, starter);
    }

    private static void startLocal(Context owner, int port, String base, String nonce, File starter) throws IOException {
        begin();
        StartFailure stage = StartFailure.READ_IDENTITY;
        AtomicBoolean expired = new AtomicBoolean();
        try {
            KeyPair identity = SavedIdentity.load(owner);
            if (identity == null) throw new StartException(StartFailure.NO_IDENTITY);
            stage = StartFailure.CONNECT;
            try (Socket socket = new Socket()) {
                ScheduledFuture<?> timeout = deadline(socket, expired);
                try {
                    connect(socket, port);
                    stage = StartFailure.SESSION;
                    if (starter == null) PublicReaderTransport.start(socket, identity, base, nonce);
                    else PublicReaderTransport.startManager(socket, identity, starter);
                } finally { timeout.cancel(false); }
            }
        } catch (StartException known) {
            throw known;
        } catch (Exception | LinkageError failure) {
            if (stage == StartFailure.SESSION && (expired.get() || failure instanceof SocketTimeoutException)) {
                stage = StartFailure.SESSION_TIMEOUT;
            }
            throw new StartException(stage);
        } finally { OPERATION.unlock(); }
    }

    public static void forget(Context context) throws Exception {
        Context owner = owner(context);
        begin();
        try {
            SavedIdentity.forget(owner);
        } catch (Exception failure) {
            throw new IOException("无法移除本机配对身份，请重试。");
        } finally { OPERATION.unlock(); }
    }

    private static Context owner(Context context) throws IOException {
        if (Build.VERSION.SDK_INT < 30) throw new IOException("本机无线配对需要 Android 11 或更高版本。");
        Context app = context == null ? null : context.getApplicationContext();
        if (app == null || !OWNER.equals(app.getPackageName()) || app.getApplicationInfo().uid != Process.myUid())
            throw new IOException("无法确认当前应用。");
        return app;
    }

    private static void begin() throws IOException {
        if (Looper.myLooper() == Looper.getMainLooper()) throw new IOException("请在后台线程调用本机配对。");
        if (!OPERATION.tryLock()) throw new IOException("上一次本机操作仍在进行。");
    }

    private static void checkPort(int port) throws IOException {
        if (port < 1 || port > 65535) throw new IOException("请输入 1 到 65535 之间的端口。");
    }

    private static void connect(Socket socket, int port) throws IOException {
        InetAddress local = InetAddress.getByAddress(new byte[]{127, 0, 0, 1});
        socket.connect(new InetSocketAddress(local, port), 6_000);
        socket.setSoTimeout(8_000);
        socket.setTcpNoDelay(true);
    }

    private static ScheduledFuture<?> deadline(Socket socket) {
        return deadline(socket, null);
    }

    private static ScheduledFuture<?> deadline(Socket socket, AtomicBoolean expired) {
        return TIMER.schedule(() -> {
            if (expired != null) expired.set(true);
            try { socket.close(); } catch (IOException ignored) {}
        }, 20, TimeUnit.SECONDS);
    }
}
