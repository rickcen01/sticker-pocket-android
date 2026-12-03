package com.stickerpocket.app;

import android.content.Context;
import android.content.Intent;
import android.os.Binder;
import android.os.Bundle;
import android.os.IBinder;
import android.os.Parcel;
import android.os.RemoteException;

import com.stickerpocket.pairing.LocalActivation;
import java.io.IOException;
import rikka.shizuku.Shizuku;

/** Requests the standard service handle if a newly started manager missed our foreground transition. */
final class OfficialManagerBinder {
    private static final String MANAGER = "moe.shizuku.privileged.api";
    private static final String ACTION = "rikka.shizuku.intent.action.REQUEST_BINDER";

    private OfficialManagerBinder() {}

    static void request(ShizukuConnectSession flow) {
        Context app = flow.app;
        try {
            int managerUid = LocalActivation.officialManagerUid(app);
            Binder reply = new Binder() {
                @Override protected boolean onTransact(int transaction, Parcel data, Parcel out, int flags) throws RemoteException {
                    if (transaction != IBinder.FIRST_CALL_TRANSACTION) return super.onTransact(transaction, data, out, flags);
                    if (Binder.getCallingUid() != managerUid) return false;
                    IBinder service = data.readStrongBinder();
                    if (service != null) flow.main.post(() -> {
                        if (flow.closed || !service.isBinderAlive() || Shizuku.pingBinder()) return;
                        // Attach with this application's own identity. The manager still decides its permission.
                        Shizuku.onBinderReceived(service, app.getPackageName());
                    });
                    return true;
                }
            };
            Bundle message = new Bundle();
            message.putBinder("binder", reply);
            app.sendBroadcast(new Intent(ACTION).setClassName(MANAGER, "moe.shizuku.manager.receiver.ShizukuReceiver")
                    .putExtra("data", message));
        } catch (IOException | RuntimeException unavailable) {
            // The normal ShizukuProvider handoff remains available on older versions and OEM builds.
        }
    }
}
