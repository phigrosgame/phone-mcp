package com.phonemcp;

import android.content.ComponentName;
import android.content.ServiceConnection;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.RemoteException;

import java.util.ArrayList;
import java.util.List;

import moe.shizuku.server.IShizukuApplication;
import moe.shizuku.server.IShizukuService;
import moe.shizuku.server.IShizukuServiceConnection;

/**
 * A small Shizuku client (API v13 protocol) written without lambdas, because the official library's
 * lambdas cannot be converted by this project's build tools and crashed the app.
 */
public final class MiniShizuku {
    public interface Listener {
        void onBinderReceived();

        void onBinderDead();

        void onPermissionResult(int requestCode, boolean granted);
    }

    static volatile String lastError = "";
    private static volatile IBinder binder;
    private static volatile IShizukuService service;
    private static volatile boolean bound; // bindApplication has arrived
    private static volatile boolean permissionGranted;
    private static volatile int serverVersion = -1;
    private static volatile IShizukuServiceConnection.Stub userConn; // keep alive
    private static final List<Listener> LISTENERS = new ArrayList<Listener>();
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    private MiniShizuku() {
    }

    private static final IBinder.DeathRecipient DEATH = new IBinder.DeathRecipient() {
        @Override
        public void binderDied() {
            binder = null;
            service = null;
            bound = false;
            permissionGranted = false;
            post(new Runnable() {
                @Override
                public void run() {
                    for (Listener l : snapshot()) l.onBinderDead();
                }
            });
        }
    };

    private static final IShizukuApplication.Stub APP = new IShizukuApplication.Stub() {
        @Override
        public void bindApplication(Bundle data) {
            if (data != null) {
                serverVersion = data.getInt("shizuku:attach-reply-version", -1);
                permissionGranted = data.getBoolean("shizuku:attach-reply-permission-granted", false);
            }
            lastError = "";
            if (bound) return;
            bound = true;
            post(new Runnable() {
                @Override
                public void run() {
                    for (Listener l : snapshot()) l.onBinderReceived();
                }
            });
        }

        @Override
        public void dispatchRequestPermissionResult(final int requestCode, Bundle data) {
            final boolean allowed = data != null && data.getBoolean("shizuku:request-permission-reply-allowed", false);
            if (allowed) permissionGranted = true;
            // Our attach may have failed earlier in this process (Shizuku answered nothing while we had no
            // permission). With permission now, the service answers again, so finish connecting.
            if (allowed && !bound) markAttachedIfAlive("after permission");
            post(new Runnable() {
                @Override
                public void run() {
                    for (Listener l : snapshot()) l.onPermissionResult(requestCode, allowed);
                }
            });
        }

        @Override
        public void showPermissionConfirmation(int requestUid, int requestPid, String requestPackageName, int requestCode) {
            // Only used by Sui; Shizuku shows its own dialog.
        }
    };

    private static void post(Runnable r) {
        MAIN.post(r);
    }

    private static List<Listener> snapshot() {
        synchronized (LISTENERS) {
            return new ArrayList<Listener>(LISTENERS);
        }
    }

    /** Adds a listener; if the binder is already here, tells it at once (on the main thread). */
    public static void addListener(final Listener l) {
        synchronized (LISTENERS) {
            LISTENERS.add(l);
        }
        if (bound && pingBinder()) {
            post(new Runnable() {
                @Override
                public void run() {
                    l.onBinderReceived();
                }
            });
        }
    }

    /** Every Shizuku server that sent us its binder (normally one; two when Shizuku was started twice). */
    private static final List<IBinder> SEEN = new ArrayList<IBinder>();
    private static volatile String pkgName = "";

    /** How many different Shizuku servers are alive right now. */
    static synchronized int serversAlive() {
        int n = 0;
        for (IBinder x : SEEN) if (x.pingBinder()) n++;
        return n;
    }

    /** Use another live Shizuku server than the current one (the current one never starts our shell side). */
    static synchronized boolean switchToOther() {
        IBinder cur = binder;
        for (IBinder x : new ArrayList<IBinder>(SEEN)) {
            if (x != cur && x.pingBinder()) {
                onBinderReceived(x, pkgName);
                return true;
            }
        }
        return false;
    }

    static synchronized void onBinderReceived(IBinder b, String packageName) {
        if (b == null) return;
        if (packageName != null) pkgName = packageName;
        boolean known = false;
        for (java.util.Iterator<IBinder> it = SEEN.iterator(); it.hasNext(); ) {
            IBinder x = it.next();
            if (x == b) known = true;
            else if (!x.pingBinder()) it.remove();
        }
        if (!known) SEEN.add(b);
        if (binder == b && pingBinder()) return;
        IBinder old = binder;
        if (old != null) {
            try {
                old.unlinkToDeath(DEATH, 0);
            } catch (Throwable ignored) {
            }
        }
        binder = b;
        service = IShizukuService.Stub.asInterface(b);
        bound = false;
        try {
            b.linkToDeath(DEATH, 0);
        } catch (Throwable ignored) {
        }
        try {
            Bundle args = new Bundle();
            args.putInt("shizuku:attach-api-version", 13);
            args.putString("shizuku:attach-package-name", packageName);
            service.attachApplication(APP, args);
            lastError = "";
        } catch (Throwable t) {
            // Shizuku throws when this process was already attached (it keeps one record per
            // process and fails to build the reply). The connection still works, so check it.
            markAttachedIfAlive("attachApplication: " + t);
        }
        if (!bound) {
            MAIN.postDelayed(new Runnable() {
                @Override
                public void run() {
                    if (!bound) markAttachedIfAlive("Shizuku did not answer attachApplication");
                }
            }, 3000);
        }
    }

    private static void markAttachedIfAlive(String why) {
        IShizukuService s = service;
        if (s == null) return;
        try {
            serverVersion = s.getVersion();
            try {
                permissionGranted = s.checkSelfPermission();
            } catch (Throwable ignored) {
            }
            lastError = "";
            if (!bound) {
                bound = true;
                post(new Runnable() {
                    @Override
                    public void run() {
                        for (Listener l : snapshot()) l.onBinderReceived();
                    }
                });
            }
        } catch (Throwable t2) {
            lastError = why + " / " + t2;
        }
    }

    /** Tries again to confirm the connection (e.g. after the person allowed us in the Shizuku app). */
    public static void recheck() {
        if (service != null && !bound) markAttachedIfAlive("Shizuku did not answer attachApplication");
    }

    public static boolean pingBinder() {
        IBinder b = binder;
        return b != null && b.pingBinder();
    }

    /** True when Shizuku answered our attach (needs Shizuku 11 or newer). */
    public static boolean attached() {
        return bound && pingBinder();
    }

    public static int serverVersion() {
        return serverVersion;
    }

    public static boolean checkSelfPermission() {
        if (permissionGranted) return true;
        IShizukuService s = service;
        if (s == null) return false;
        try {
            permissionGranted = s.checkSelfPermission();
        } catch (Throwable t) {
            lastError = "checkSelfPermission: " + t;
        }
        return permissionGranted;
    }

    public static void requestPermission(int requestCode) throws RemoteException {
        IShizukuService s = service;
        if (s == null) throw new IllegalStateException("Shizuku binder not received");
        s.requestPermission(requestCode);
    }

    /**
     * Starts a class of this app as a Shizuku "user service" (runs as the shell user) and hands
     * its binder to {@code conn} on the main thread.
     */
    public static void bindUserService(final ComponentName component, String tag, int versionCode, boolean daemon,
                                       String processSuffix, final ServiceConnection conn) throws RemoteException {
        IShizukuService s = service;
        if (s == null) throw new IllegalStateException("Shizuku binder not received");
        Bundle b = new Bundle();
        b.putParcelable("shizuku:user-service-arg-component", component);
        b.putBoolean("shizuku:user-service-arg-debuggable", false);
        b.putInt("shizuku:user-service-arg-version-code", versionCode);
        b.putBoolean("shizuku:user-service-arg-daemon", daemon);
        b.putBoolean("shizuku:user-service-arg-use-32-bit-app-process", false);
        b.putString("shizuku:user-service-arg-process-name", processSuffix);
        b.putString("shizuku:user-service-arg-tag", tag);
        IShizukuServiceConnection.Stub c = new IShizukuServiceConnection.Stub() {
            @Override
            public void connected(final IBinder service) {
                post(new Runnable() {
                    @Override
                    public void run() {
                        conn.onServiceConnected(component, service);
                    }
                });
            }

            @Override
            public void died() {
                post(new Runnable() {
                    @Override
                    public void run() {
                        conn.onServiceDisconnected(component);
                    }
                });
            }
        };
        userConn = c;
        int r = s.addUserService(c, b);
        if (r != 0) lastError = "addUserService returned " + r;
    }

    /** Asks Shizuku to stop and forget the user service (so the next bind starts a fresh shell process). */
    public static void unbindUserService(ComponentName component, String tag, int versionCode) throws RemoteException {
        IShizukuService s = service;
        if (s == null) return;
        Bundle b = new Bundle();
        b.putParcelable("shizuku:user-service-arg-component", component);
        b.putBoolean("shizuku:user-service-arg-debuggable", false);
        b.putInt("shizuku:user-service-arg-version-code", versionCode);
        b.putString("shizuku:user-service-arg-tag", tag);
        b.putBoolean("shizuku:user-service-remove", true);
        b.putBoolean("shizuku:user-service-arg-remove", true);
        s.removeUserService(userConn, b);
    }
}
