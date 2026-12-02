/*
 * UserService bootstrap adapted from RikkaApps/Shizuku-API
 * 01e08879d58a5cb11a333535c6ddce9f7b7c88ff, server-shared/.../UserService.java.
 * Copyright (c) 2021 RikkaW, MIT (third_party/shizuku/LICENSE-api).
 * Modified: fixed installed package, service constructor and owner; no caller-supplied
 * UID, service class, file path or program. Uses platform reflection in the shell VM.
 *
 * Binder handoff/host-death lifecycle adapted from Shizuku 13.5.4 ServiceStarter
 * and IContentProviderCompat, Apache-2.0 (third_party/shizuku/LICENSE-manager).
 */
package com.stickerpocket.app;

import android.app.ActivityManager;
import android.content.AttributionSource;
import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.pm.ProviderInfo;
import android.os.Binder;
import android.os.Build;
import android.os.Bundle;
import android.os.IBinder;
import android.os.Looper;
import android.os.Process;
import android.os.UserHandle;
import android.util.Log;

import java.lang.reflect.Constructor;
import java.lang.reflect.InvocationTargetException;

/** Fixed app_process entrypoint for an explicitly authorized, primary-user, public-media session. */
public final class EmbeddedPublicServer {
    private static final String HOST = "com.stickerpocket.app";
    private static final String CLASS = "com.stickerpocket.app.PublicStickerService";
    private static final String AUTHORITY = EmbeddedPublicProvider.AUTHORITY;
    private static final String SHELL = "com.android.shell";
    private static final int SHELL_UID = 2000;
    private static final String TAG = "PocketPublicServer";
    // Keep the remote binder and the service strongly reachable for the session lifetime.
    private static IBinder hostLease, service;

    private EmbeddedPublicServer() {}

    public static void main(String[] args) {
        if (Process.myUid() != SHELL_UID || args.length != 1 || !args[0].matches("[0-9a-f]{64}")) {
            System.exit(2);
            return;
        }
        String step = "initialize";
        try {
            Log.i(TAG, "Bootstrap entered");
            if (Looper.getMainLooper() == null) Looper.prepareMainLooper();
            Class<?> threadClass = Class.forName("android.app.ActivityThread");
            Object thread = threadClass.getMethod("systemMain").invoke(null);
            Context system = (Context) threadClass.getMethod("getSystemContext").invoke(thread);
            int currentUser = (Integer) ActivityManager.class.getMethod("getCurrentUser").invoke(null);
            // This shell process can only represent user 0's shared storage.
            if (currentUser != 0) throw new SecurityException("different user");

            step = "verify-install";
            ApplicationInfo installed = system.getPackageManager().getApplicationInfo(HOST, 0);
            if (!installed.sourceDir.equals(System.getenv("CLASSPATH")) || installed.uid < 10000
                    || !Process.myUserHandle().equals(UserHandle.getUserHandleForUid(installed.uid))) {
                throw new SecurityException("unexpected installation");
            }
            ProviderInfo receiver = system.getPackageManager().resolveContentProvider(AUTHORITY, 0);
            if (receiver == null || !HOST.equals(receiver.packageName) || !receiver.exported
                    || receiver.applicationInfo.uid != installed.uid
                    || !EmbeddedPublicProvider.PERMISSION.equals(receiver.readPermission)
                    || !EmbeddedPublicProvider.PERMISSION.equals(receiver.writePermission)) {
                throw new SecurityException("unexpected provider");
            }

            step = "create-public-service";
            service = createUserService(system, installed.uid);
            step = "handoff";
            hostLease = sendToHost(service, args[0]);
            step = "watch-host";
            hostLease.linkToDeath(() -> System.exit(0), 0);
            Log.i(TAG, "Public images service attached");
            System.out.println("pocket-public-start");
            System.out.flush();
            Looper.loop();
            System.exit(0);
        } catch (Exception | LinkageError failure) {
            // Never log the nonce, arguments, APK path or provider metadata.
            Throwable cause = failure;
            while (cause instanceof InvocationTargetException && cause.getCause() != null) cause = cause.getCause();
            Log.w(TAG, "Stopped at " + step + " (" + cause.getClass().getSimpleName() + ")");
            System.exit(1);
        }
    }

    /** Adaptation of the pinned upstream UserService.create package-context/class-loader path. */
    private static IBinder createUserService(Context system, int ownerUid) throws Exception {
        UserHandle owner = UserHandle.getUserHandleForUid(ownerUid);
        Context context = (Context) Context.class.getMethod("createPackageContextAsUser",
                String.class, int.class, UserHandle.class).invoke(system, HOST,
                Context.CONTEXT_INCLUDE_CODE | Context.CONTEXT_IGNORE_SECURITY, owner);
        ClassLoader classLoader = context.getClassLoader();
        Class<?> serviceClass = classLoader.loadClass(CLASS);
        Constructor<?> constructor = serviceClass.getDeclaredConstructor(int.class);
        constructor.setAccessible(true);
        return (IBinder) constructor.newInstance(ownerUid);
    }

    private static IBinder sendToHost(IBinder restrictedService, String token) throws Exception {
        Object am = ActivityManager.class.getMethod("getService").invoke(null);
        Class<?> iam = Class.forName("android.app.IActivityManager");
        Binder connection = new Binder();
        Object holder;
        if (Build.VERSION.SDK_INT >= 29) {
            holder = iam.getMethod("getContentProviderExternal", String.class, int.class, IBinder.class,
                    String.class).invoke(am, AUTHORITY, 0, connection, HOST);
        } else {
            holder = iam.getMethod("getContentProviderExternal", String.class, int.class, IBinder.class)
                    .invoke(am, AUTHORITY, 0, connection);
        }
        if (holder == null) throw rejected("provider-holder-missing");
        try {
            Object provider = holder.getClass().getField("provider").get(holder);
            if (provider == null) throw rejected("provider-missing");
            Bundle args = new Bundle();
            args.putBinder(EmbeddedPublicProvider.SERVICE, restrictedService);
            Bundle reply = callProvider(provider, token, args);
            if (reply == null) throw rejected("reply-missing");
            IBinder lease = reply.getBinder(EmbeddedPublicProvider.LEASE);
            if (lease == null) throw rejected("lease-missing");
            return lease;
        } finally {
            iam.getMethod("removeContentProviderExternal", String.class, IBinder.class)
                    .invoke(am, AUTHORITY, connection);
        }
    }

    private static SecurityException rejected(String reason) {
        Log.w(TAG, "Handoff failed: " + reason);
        return new SecurityException();
    }

    private static Bundle callProvider(Object provider, String token, Bundle data) throws Exception {
        Class<?> ipc = Class.forName("android.content.IContentProvider");
        String method = EmbeddedPublicProvider.HANDOFF;
        if (Build.VERSION.SDK_INT >= 31) {
            try {
                AttributionSource caller = new AttributionSource.Builder(SHELL_UID).setPackageName(SHELL).build();
                return (Bundle) ipc.getMethod("call", AttributionSource.class, String.class, String.class,
                        String.class, Bundle.class).invoke(provider, caller, AUTHORITY, method, token, data);
            } catch (NoSuchMethodException oldVendorInterface) {
                // Some vendor builds retain the Android 11 call signature.
            }
        }
        if (Build.VERSION.SDK_INT >= 30) {
            return (Bundle) ipc.getMethod("call", String.class, String.class, String.class, String.class,
                    String.class, Bundle.class).invoke(provider, SHELL, null, AUTHORITY, method, token, data);
        }
        if (Build.VERSION.SDK_INT >= 29) {
            return (Bundle) ipc.getMethod("call", String.class, String.class, String.class, String.class,
                    Bundle.class).invoke(provider, SHELL, AUTHORITY, method, token, data);
        }
        return (Bundle) ipc.getMethod("call", String.class, String.class, String.class, Bundle.class)
                .invoke(provider, SHELL, method, token, data);
    }
}
