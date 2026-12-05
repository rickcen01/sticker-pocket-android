package com.stickerpocket.app;

import android.app.Activity;
import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.os.Binder;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.RemoteException;
import android.os.SystemClock;
import android.util.Log;

import com.stickerpocket.pairing.LocalActivation.StartFailure;

import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.concurrent.CopyOnWriteArraySet;

/** A one-shot, shell-to-host rendezvous for the public images service. No client-facing IPC. */
public final class EmbeddedPublicProvider extends ContentProvider {
    static final String AUTHORITY = "com.stickerpocket.app.embedded-public";
    static final String HANDOFF = "attachPublicImages", SERVICE = "service", LEASE = "host";
    static final String PERMISSION = "android.permission.INTERACT_ACROSS_USERS_FULL";
    static final String STATUS_PREFS = "public-reader-status", LAST_FAILURE = "lastStartFailure";
    private static final int SHELL_UID = 2000;
    private static final long WINDOW_MS = 5 * 60_000L;
    private static final String TAG = "PocketPublicServer";
    private static final Handler main = new Handler(Looper.getMainLooper());
    private static final SecureRandom random = new SecureRandom();
    private static final CopyOnWriteArraySet<Runnable> listeners = new CopyOnWriteArraySet<>();
    private static final IBinder hostLease = new Binder();
    private static byte[] pending;
    private static long expires;
    private static IStickerFiles service;
    private static IBinder.DeathRecipient death;

    private static final Runnable expire = () -> {
        synchronized (EmbeddedPublicProvider.class) {
            if (pending != null && SystemClock.elapsedRealtime() >= expires) {
                clearPending();
                Log.i(TAG, "Activation expired");
                changed();
            }
        }
    };

    @Override public boolean onCreate() { return true; }

    public static synchronized String beginActivation(Activity activity) {
        if (Looper.myLooper() != Looper.getMainLooper() || activity == null || activity.isDestroyed()
                || activity.isFinishing() || !activity.hasWindowFocus()) {
            throw new IllegalStateException("请在前台设置页点按启动。");
        }
        if (isReady()) throw new IllegalStateException("内置媒体服务已启动。");
        clearPending();
        pending = new byte[32];
        random.nextBytes(pending);
        expires = SystemClock.elapsedRealtime() + WINDOW_MS;
        Log.i(TAG, "Activation armed");
        main.postDelayed(expire, WINDOW_MS);
        char[] hex = new char[64];
        String digits = "0123456789abcdef";
        for (int i = 0; i < pending.length; i++) {
            hex[2 * i] = digits.charAt((pending[i] & 255) >>> 4);
            hex[2 * i + 1] = digits.charAt(pending[i] & 15);
        }
        changed();
        return new String(hex);
    }

    public static synchronized boolean isPending() {
        return pending != null && SystemClock.elapsedRealtime() < expires;
    }

    public static synchronized boolean isReady() {
        return service != null && service.asBinder().isBinderAlive();
    }

    public static synchronized IStickerFiles getService() {
        return isReady() ? service : null;
    }

    public static void addListener(Runnable listener) { listeners.add(listener); }
    public static void removeListener(Runnable listener) { listeners.remove(listener); }

    public static synchronized void cancelActivation(String token) {
        if (matches(token)) {
            clearPending();
            Log.i(TAG, "Activation cancelled");
            changed();
        }
    }

    static synchronized void failActivation(Context context, String token, StartFailure failure) {
        if (!matches(token) || isReady()) return;
        clearPending();
        context.getSharedPreferences(STATUS_PREFS, Context.MODE_PRIVATE).edit()
                .putString(LAST_FAILURE, failure.name()).apply();
        changed();
    }

    public static synchronized void stop() {
        clearPending();
        IStickerFiles old = service;
        if (old != null) {
            old.asBinder().unlinkToDeath(death, 0);
            service = null;
            death = null;
            new Thread(() -> {
                try { old.destroy(); } catch (RemoteException | RuntimeException ignored) { }
            }, "public-images-stop").start();
        }
        changed();
    }

    private static void changed() {
        main.post(() -> {
            for (Runnable listener : listeners) listener.run();
        });
    }

    private static void clearPending() {
        main.removeCallbacks(expire);
        if (pending != null) Arrays.fill(pending, (byte) 0);
        pending = null;
        expires = 0;
    }

    private static boolean matches(String token) {
        if (pending == null || token == null || token.length() != 64) return false;
        byte[] candidate = new byte[32];
        for (int i = 0; i < candidate.length; i++) {
            int hi = "0123456789abcdef".indexOf(token.charAt(2 * i));
            int lo = "0123456789abcdef".indexOf(token.charAt(2 * i + 1));
            if (hi < 0 || lo < 0) return false;
            candidate[i] = (byte) ((hi << 4) | lo);
        }
        boolean equal = MessageDigest.isEqual(candidate, pending);
        Arrays.fill(candidate, (byte) 0);
        return equal;
    }

    @Override public Bundle call(String method, String token, Bundle extra) {
        if (Binder.getCallingUid() != SHELL_UID) throw new SecurityException("Shell handoff only");
        getContext().enforceCallingPermission(PERMISSION, "Missing shell provider permission");
        if (!HANDOFF.equals(method) || extra == null) return reject("invalid-request");
        synchronized (EmbeddedPublicProvider.class) {
            if (isReady()) return reject("already-active");
            if (pending == null) return reject("no-pending-activation");
            if (!isPending()) return reject("activation-expired");
            if (!matches(token)) return reject("token-mismatch");
            IBinder binder = extra.getBinder(SERVICE);
            if (binder == null) return reject("service-binder-missing");
            IBinder.DeathRecipient recipient = () -> {
                synchronized (EmbeddedPublicProvider.class) {
                    if (service == null || service.asBinder() != binder) return;
                    service = null;
                    death = null;
                    changed();
                }
            };
            try {
                if (!"com.stickerpocket.app.IStickerFiles".equals(binder.getInterfaceDescriptor())) {
                    return reject("wrong-service-interface");
                }
                binder.linkToDeath(recipient, 0);
            } catch (RemoteException dead) { return reject("service-died"); }
            clearPending();
            service = IStickerFiles.Stub.asInterface(binder);
            death = recipient;
            getContext().getSharedPreferences(STATUS_PREFS, Context.MODE_PRIVATE).edit()
                    .putLong("lastHandshake", System.currentTimeMillis()).remove(LAST_FAILURE).apply();
            changed();
            Bundle reply = new Bundle();
            reply.putBinder(LEASE, hostLease);
            return reply;
        }
    }

    private static Bundle reject(String reason) {
        Log.i(TAG, "Handoff rejected: " + reason);
        return null;
    }

    @Override public Cursor query(Uri uri, String[] projection, String selection, String[] args, String sortOrder) {
        throw new UnsupportedOperationException();
    }
    @Override public String getType(Uri uri) { return null; }
    @Override public Uri insert(Uri uri, ContentValues values) { throw new UnsupportedOperationException(); }
    @Override public int update(Uri uri, ContentValues values, String selection, String[] args) { throw new UnsupportedOperationException(); }
    @Override public int delete(Uri uri, String selection, String[] args) { throw new UnsupportedOperationException(); }
}
