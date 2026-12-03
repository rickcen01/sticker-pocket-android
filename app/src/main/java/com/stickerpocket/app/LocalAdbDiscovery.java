package com.stickerpocket.app;

import android.content.Context;
import android.net.Network;
import android.net.nsd.NsdManager;
import android.net.nsd.NsdServiceInfo;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.ext.SdkExtensions;

import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.net.SocketException;
import java.net.UnknownHostException;
import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

/** One user-requested lookup. Service metadata is transient; the caller only receives a local port. */
public final class LocalAdbDiscovery {
    public interface Callback {
        void onPort(int port);
        void onUnavailable();
    }

    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    // Pre-Android 14 resolvers often only accept one active resolution per process.
    private static final ArrayDeque<Resolution> QUEUE = new ArrayDeque<>();
    private static Resolution resolving;
    private final Context context;
    private final NsdManager nsd;
    private final String type;
    private final long timeout;
    private final Map<String, NsdServiceInfo> seen = new HashMap<>();
    private final Runnable timedOut = () -> finish(0, true);
    private Callback callback;
    private WifiManager.MulticastLock multicast;
    private boolean listening;

    public static LocalAdbDiscovery start(Context context, boolean pairing, Callback callback) {
        requireMain();
        LocalAdbDiscovery run = new LocalAdbDiscovery(context, pairing, Objects.requireNonNull(callback));
        MAIN.post(run::begin); // Even an unsupported device returns its cancellation handle before notifying.
        return run;
    }

    private LocalAdbDiscovery(Context context, boolean pairing, Callback callback) {
        this.context = context.getApplicationContext();
        this.callback = callback;
        nsd = this.context.getSystemService(NsdManager.class);
        type = pairing ? "_adb-tls-pairing._tcp" : "_adb-tls-connect._tcp";
        timeout = pairing ? 75_000L : 18_000L;
    }

    public void cancel() {
        requireMain();
        finish(0, false);
    }

    private static void requireMain() {
        if (Looper.myLooper() != Looper.getMainLooper()) throw new IllegalStateException("请在主线程调用。");
    }

    private static boolean modernNsd() {
        return Build.VERSION.SDK_INT >= 34 || Build.VERSION.SDK_INT == 33
                && SdkExtensions.getExtensionVersion(Build.VERSION_CODES.TIRAMISU) >= 7;
    }

    private void begin() {
        if (callback == null) return;
        if (Build.VERSION.SDK_INT < 30 || nsd == null) { finish(0, true); return; }
        try {
            if (!modernNsd()) {
                WifiManager wifi = context.getSystemService(WifiManager.class);
                if (wifi != null) {
                    multicast = wifi.createMulticastLock("StickerPocket:adb");
                    multicast.setReferenceCounted(false);
                    multicast.acquire();
                }
            }
            nsd.discoverServices(type, NsdManager.PROTOCOL_DNS_SD, discovery);
            listening = true;
            MAIN.postDelayed(timedOut, timeout);
        } catch (RuntimeException unavailable) { finish(0, true); }
    }

    private final NsdManager.DiscoveryListener discovery = new NsdManager.DiscoveryListener() {
        @Override public void onDiscoveryStarted(String type) { }
        @Override public void onDiscoveryStopped(String type) { MAIN.post(timedOut); }
        @Override public void onStartDiscoveryFailed(String type, int reason) { MAIN.post(timedOut); }
        @Override public void onStopDiscoveryFailed(String type, int reason) { MAIN.post(timedOut); }
        @Override public void onServiceFound(NsdServiceInfo info) { MAIN.post(() -> found(info)); }
        @Override public void onServiceLost(NsdServiceInfo info) {
            MAIN.post(() -> { if (info != null && sameType(info.getServiceType(), type)) seen.remove(key(info)); });
        }
    };

    private void found(NsdServiceInfo info) {
        if (callback == null || info == null || !sameType(info.getServiceType(), type)) return;
        String name = info.getServiceName();
        if (name == null || name.isEmpty() || name.length() > 255) return;
        List<InetAddress> addresses = hosts(info);
        if (!addresses.isEmpty() && !hasLocalAddress(addresses)) return;
        String key = key(info);
        if (seen.containsKey(key) || seen.size() >= 32) return;
        seen.put(key, info);
        // Port and address are only authoritative in the platform's resolution callback.
        QUEUE.addLast(new Resolution(this, key, info));
        pump();
    }

    private static String key(NsdServiceInfo info) {
        Network network = Build.VERSION.SDK_INT >= 33 ? info.getNetwork() : null;
        return (network == null ? "-" : Long.toString(network.getNetworkHandle())) + "/" + info.getServiceName();
    }

    private static boolean sameNetwork(NsdServiceInfo found, NsdServiceInfo resolved) {
        if (Build.VERSION.SDK_INT < 33) return true;
        Network expected = found.getNetwork();
        Network actual = resolved.getNetwork();
        return expected == null || actual == null || expected.equals(actual);
    }

    static boolean sameType(String actual, String wanted) {
        if (actual == null) return false;
        String name = actual.toLowerCase(Locale.ROOT);
        if (name.startsWith(".")) name = name.substring(1); // Older platform resolver presentation.
        if (name.endsWith(".")) name = name.substring(0, name.length() - 1);
        if (name.endsWith(".local")) name = name.substring(0, name.length() - 6);
        return name.equals(wanted);
    }

    @SuppressWarnings("deprecation")
    private static List<InetAddress> hosts(NsdServiceInfo info) {
        if (modernNsd()) {
            List<InetAddress> multiple = info.getHostAddresses();
            if (multiple != null && !multiple.isEmpty()) return multiple;
        }
        InetAddress one = info.getHost();
        return one == null ? Collections.emptyList() : Collections.singletonList(one);
    }

    static boolean hasLocalAddress(List<InetAddress> addresses) {
        for (InetAddress host : addresses) {
            if (host == null) continue;
            try {
                byte[] bytes = host.getAddress();
                // Some vendor NSD implementations return IPv4-mapped IPv6 addresses for their own WLAN.
                if (bytes.length == 16 && bytes[10] == -1 && bytes[11] == -1) {
                    boolean mapped = true;
                    for (int i = 0; i < 10; i++) mapped &= bytes[i] == 0;
                    if (mapped) host = InetAddress.getByAddress(Arrays.copyOfRange(bytes, 12, 16));
                }
                if (host.isAnyLocalAddress() || host.isMulticastAddress()) continue;
                if (host.isLoopbackAddress()) return true;
                NetworkInterface nic = NetworkInterface.getByInetAddress(host);
                if (nic == null) continue;
                if (host instanceof Inet6Address) {
                    int scope = ((Inet6Address) host).getScopeId();
                    if (scope != 0 && host.isLinkLocalAddress() && nic.getIndex() != scope) continue;
                }
                return true;
            } catch (SocketException | UnknownHostException | SecurityException inaccessible) {
                // A wildcard or unrelated address is never substituted when local interfaces are unavailable.
            }
        }
        return false;
    }

    private static boolean validPort(int port) { return port > 0 && port <= 65535; }

    private static void pump() {
        while (resolving == null && !QUEUE.isEmpty()) {
            Resolution next = QUEUE.removeFirst();
            if (!next.live()) continue;
            resolving = next;
            next.start();
        }
    }

    private static final class Resolution implements NsdManager.ResolveListener {
        final LocalAdbDiscovery run;
        final String key;
        final NsdServiceInfo found;
        final Runnable timeout = () -> stop(true);
        int retries;

        Resolution(LocalAdbDiscovery run, String key, NsdServiceInfo found) {
            this.run = run;
            this.key = key;
            this.found = found;
        }

        boolean live() { return run.callback != null && run.seen.get(key) == found; }

        @SuppressWarnings("deprecation")
        void start() {
            MAIN.postDelayed(timeout, 4_000);
            try { run.nsd.resolveService(found, this); }
            catch (RuntimeException unavailable) { complete(null, -1); }
        }

        @Override public void onServiceResolved(NsdServiceInfo info) { MAIN.post(() -> complete(info, 0)); }
        @Override public void onResolveFailed(NsdServiceInfo info, int reason) { MAIN.post(() -> complete(null, reason)); }

        void complete(NsdServiceInfo info, int error) {
            if (resolving != this) return; // Late system callback following cancellation or timeout.
            MAIN.removeCallbacks(timeout);
            resolving = null;
            if (live() && info != null && found.getServiceName().equals(info.getServiceName())
                    && sameNetwork(found, info) && sameType(info.getServiceType(), run.type) && validPort(info.getPort())
                    && hasLocalAddress(hosts(info))) {
                run.finish(info.getPort(), true);
            } else if (live() && error == NsdManager.FAILURE_ALREADY_ACTIVE && retries++ < 3) {
                MAIN.postDelayed(() -> { if (live()) { QUEUE.addLast(this); pump(); } }, 450);
            } else if (live()) {
                run.seen.remove(key); // Do not let already-resolved peers occupy the pending queue limit.
            }
            pump();
        }

        void stop(boolean expired) {
            if (resolving != this) return;
            if (modernNsd()) {
                try { run.nsd.stopServiceResolution(this); } catch (RuntimeException alreadyStopped) { }
            } else if (!expired) {
                // No cancel API on these releases. The OS callback or watchdog releases the serial slot.
                return;
            }
            complete(null, -1);
        }
    }

    private void finish(int port, boolean notify) {
        Callback target = callback;
        if (target == null) return;
        callback = null;
        MAIN.removeCallbacks(timedOut);
        seen.clear();
        QUEUE.removeIf(resolution -> resolution.run == this);
        if (resolving != null && resolving.run == this) resolving.stop(false);
        if (listening) {
            try { nsd.stopServiceDiscovery(discovery); } catch (RuntimeException alreadyStopped) { }
            listening = false;
        }
        if (multicast != null && multicast.isHeld()) {
            try { multicast.release(); } catch (RuntimeException alreadyReleased) { }
        }
        if (notify) {
            if (port > 0) target.onPort(port);
            else target.onUnavailable();
        }
    }
}
