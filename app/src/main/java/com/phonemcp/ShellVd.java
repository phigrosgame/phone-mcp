package com.phonemcp;

import android.content.Context;
import android.view.InputEvent;

import java.lang.reflect.Method;

/**
 * Shell side (inside Shizuku) of the separate screen, like scrcpy --new-display: a display of its own that draws into
 * this app's surface, apps started on it, and touches sent to it. Kept apart from ShellService so that ShellService
 * stays as simple as the versions that are known to start.
 */
final class ShellVd {
    private ShellVd() {
    }


    private static Object vd;              // android.hardware.display.VirtualDisplay
    private static int vdId = -1;
    static volatile boolean vdNoSteal;
    static volatile String focusNote = "";

    static int id() { return vdId; }

    /** A touch on the separate screen made it the phone's top focused screen: give key focus back to the real screen,
     * so the person's back gesture and keyboard keep going to what they are using. The app on the separate screen
     * keeps its own focus there (OWN_FOCUS), so it keeps running. */
    static void giveBackFocus() {
        try {
            Object atm = Class.forName("android.app.ActivityTaskManager").getMethod("getService").invoke(null);
            atm.getClass().getMethod("focusTopTask", int.class).invoke(atm, 0);
            focusNote = "";
        } catch (Throwable t) {
            Throwable c = t instanceof java.lang.reflect.InvocationTargetException && t.getCause() != null ? t.getCause() : t;
            focusNote = " (focus give-back failed: " + c + ")";
        }
    }
    private static android.os.IBinder vdToken;
    private static android.os.IBinder.DeathRecipient vdDeath;
    private static android.os.Binder vdWakeLock;   // keeps the separate screen's own power group awake

    /** A context that names the shell package, so the display service accepts the request from the shell uid. */
    private static Context shellContext() throws Exception {
        Context base = ShellService.userServiceContext;
        if (base == null) {
            Class<?> at = Class.forName("android.app.ActivityThread");
            Object thread = at.getMethod("currentActivityThread").invoke(null);
            if (thread == null) thread = at.getMethod("systemMain").invoke(null);
            base = (Context) at.getMethod("getSystemContext").invoke(thread);
        }
        return new android.content.ContextWrapper(base) {
            @Override
            public String getPackageName() {
                return "com.android.shell";
            }

            @Override
            public String getOpPackageName() {
                return "com.android.shell";
            }

            @Override
            public android.content.AttributionSource getAttributionSource() {
                return new android.content.AttributionSource.Builder(android.os.Process.myUid())
                        .setPackageName("com.android.shell").build();
            }

            @Override
            public Context getApplicationContext() {
                return this;
            }
        };
    }

    /**
     * Makes a new, empty screen of its own (not a mirror) that draws into the app's surface. Apps can be started on it
     * and keep running there while the person uses the real screen. Replaces an earlier one.
     */
    static synchronized String create(android.view.Surface surface, int w, int h, int dpi, android.os.IBinder token, float fps) {
        vdReleaseLocked();
        fpsNote = "";
        if (surface == null || w < 64 || h < 64 || w > 4096 || h > 4096 || dpi < 60 || dpi > 800) return "error: bad surface, size or dpi";
        int base = 1 /* PUBLIC */ | 2 /* PRESENTATION */ | 8 /* OWN_CONTENT_ONLY */ | 64 /* SUPPORTS_TOUCH */
                | 128 /* ROTATES_WITH_CONTENT */ | 256 /* DESTROY_CONTENT_ON_REMOVAL */;
        int extra = 0;
        if (android.os.Build.VERSION.SDK_INT >= 33) {
            extra |= 1024 /* TRUSTED */ | 2048 /* OWN_DISPLAY_GROUP */ | 4096 /* ALWAYS_UNLOCKED */ | 8192 /* TOUCH_FEEDBACK_DISABLED */;
            if (android.os.Build.VERSION.SDK_INT >= 34) extra |= 16384 /* OWN_FOCUS */ | 32768 /* DEVICE_DISPLAY_GROUP */;
        }
        String firstErr = null;
        // Android 15+: STEAL_TOP_FOCUS_DISABLED (1 << 16), so a touch on this screen does not take the phone's key focus
        // (otherwise the person's back gesture and typing go to the app on this screen while they use the real one).
        int noSteal = android.os.Build.VERSION.SDK_INT >= 35 && extra != 0 ? 65536 : 0;
        int[] tries = extra == 0 ? new int[]{base} : noSteal != 0 ? new int[]{base | extra | noSteal, base | extra, base} : new int[]{base | extra, base};
        for (int flags : tries) {
            try {
                java.lang.reflect.Constructor<android.hardware.display.DisplayManager> c =
                        android.hardware.display.DisplayManager.class.getDeclaredConstructor(Context.class);
                c.setAccessible(true);
                android.hardware.display.DisplayManager dm = c.newInstance(shellContext());
                android.hardware.display.VirtualDisplay v = null;
                if (fps > 0 && android.os.Build.VERSION.SDK_INT >= 34) {
                    // Android 14+: ask for a lower refresh rate, so apps on this screen draw fewer frames (less power and heat)
                    try {
                        android.hardware.display.VirtualDisplayConfig cfg = new android.hardware.display.VirtualDisplayConfig.Builder("phone-mcp-screen", w, h, dpi)
                                .setSurface(surface).setFlags(flags).setRequestedRefreshRate(fps).build();
                        v = dm.createVirtualDisplay(cfg, null, null);
                        if (v != null) fpsNote = " at " + fps + " Hz";
                    } catch (Throwable t) {
                        fpsNote = " (refresh rate not set: " + t.getClass().getSimpleName() + ")";
                    }
                }
                if (v == null) v = dm.createVirtualDisplay("phone-mcp-screen", w, h, dpi, surface, flags);
                if (v == null) continue;
                vd = v;
                vdId = v.getDisplay().getDisplayId();
                vdNoSteal = (flags & 65536) != 0;
                break;
            } catch (Throwable t) {
                Throwable c = t instanceof java.lang.reflect.InvocationTargetException && t.getCause() != null ? t.getCause() : t;
                if (firstErr == null) firstErr = c.toString();
            }
        }
        if (vd == null) return "error: " + firstErr;
        if (token != null) {
            vdToken = token;
            vdDeath = new android.os.IBinder.DeathRecipient() {
                @Override
                public void binderDied() {
                    release();
                }
            };
            try {
                token.linkToDeath(vdDeath, 0);
            } catch (Exception e) {
                vdReleaseLocked();
                return "error: app gone";
            }
        }
        String wake = wakeHoldLocked();
        return "ok " + vdId + fpsNote + (vdNoSteal ? " (touches here keep the phone's key focus on the real screen)"
                : " (focus is handed back to the real screen after each touch here)") + (wake == null ? "" : " (" + wake + ")");
    }

    /**
     * The separate screen has its own display group (OWN_DISPLAY_GROUP), and that group has its own power state: with
     * no user activity it dozes after the screen timeout, the game stops drawing and touches are dropped. A bright
     * wake lock tied to this display (with ACQUIRE_CAUSES_WAKEUP) wakes the group and keeps it awake; it touches only
     * this display, never the real screen. Returns null on success, else a short note.
     */
    private static String fpsNote = "";
    private static Thread vdKeeper;   // re-wakes the separate screen every 10 s; one lock alone let it doze

    private static String wakeHoldLocked() {
        String r = wakeAcquireLocked();
        if (vdKeeper == null || !vdKeeper.isAlive()) {
            vdKeeper = new Thread(new Runnable() { public void run() {
                int tick = 0;
                while (true) {
                    try { Thread.sleep(4000); } catch (InterruptedException e) { return; }
                    synchronized (ShellVd.class) {
                        if (vd == null || vdId < 0) { vdKeeper = null; Panel.vdGone(); return; }
                        tick++;
                        userActivityLocked();
                        if (tick % 3 == 0) {
                            wakeAcquireLocked();
                            // Android 16: when the phone goes to sleep (power key / timeout), the separate screen's
                            // power group can be put to sleep too; a wake lock alone does not bring it back, and its
                            // touches are dropped. Wake just this display's group, like MAA-Meow does.
                            if (Boolean.FALSE.equals(interactive(vdId))) wakeDisplay(vdId);
                        }
                        Panel.tick();
                    }
                }
            } }, "phonemcp-vd-keeper");
            vdKeeper.setDaemon(true);
            vdKeeper.start();
        }
        return r;
    }

    private static void userActivityLocked() {
        try {
            Object b = Class.forName("android.os.ServiceManager").getMethod("getService", String.class).invoke(null, "power");
            Object pm = Class.forName("android.os.IPowerManager$Stub")
                    .getMethod("asInterface", android.os.IBinder.class).invoke(null, b);
            for (java.lang.reflect.Method m : pm.getClass().getMethods())
                if (m.getName().equals("userActivity") && m.getParameterTypes().length == 4
                        && m.getParameterTypes()[0] == int.class) {
                    m.invoke(pm, vdId, android.os.SystemClock.uptimeMillis(), 0, 0);  // displayId, time, event, flags
                    return;
                }
        } catch (Throwable ignored) { }
    }

    static Object powerManager() throws Exception {
        Object b = Class.forName("android.os.ServiceManager").getMethod("getService", String.class).invoke(null, "power");
        return Class.forName("android.os.IPowerManager$Stub").getMethod("asInterface", android.os.IBinder.class).invoke(null, b);
    }

    /** isDisplayInteractive(displayId) (Android 14+), else null. */
    static Boolean interactive(int displayId) {
        try {
            Object pm = powerManager();
            return (Boolean) pm.getClass().getMethod("isDisplayInteractive", int.class).invoke(pm, displayId);
        } catch (Throwable t) {
            return null;
        }
    }

    /** wakeUpWithDisplayId (Android 16): wakes only that display's power group. */
    static boolean wakeDisplay(int displayId) {
        try {
            Object pm = powerManager();
            pm.getClass().getMethod("wakeUpWithDisplayId", long.class, int.class, String.class, String.class, int.class)
                    .invoke(pm, android.os.SystemClock.uptimeMillis(), 2, "phonemcp:vd", "com.android.shell", displayId);
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    static void userActivity(int displayId) {
        try {
            Object pm = powerManager();
            for (java.lang.reflect.Method m : pm.getClass().getMethods())
                if (m.getName().equals("userActivity") && m.getParameterTypes().length == 4
                        && m.getParameterTypes()[0] == int.class) {
                    m.invoke(pm, displayId, android.os.SystemClock.uptimeMillis(), 0, 0);
                    return;
                }
        } catch (Throwable ignored) { }
    }

    private static String wakeAcquireLocked() {
        android.os.Binder old = vdWakeLock;
        if (vdId < 0) return "no display";
        try {
            Class<?> sm = Class.forName("android.os.ServiceManager");
            Object b = sm.getMethod("getService", String.class).invoke(null, "power");
            Object pm = Class.forName("android.os.IPowerManager$Stub")
                    .getMethod("asInterface", android.os.IBinder.class).invoke(null, b);
            java.lang.reflect.Method acq = null;
            for (java.lang.reflect.Method m : pm.getClass().getMethods())
                if (m.getName().equals("acquireWakeLock")) acq = m;
            if (acq == null) return "no wake lock call";
            android.os.Binder lock = new android.os.Binder();
            int flags = 0x0000000a /* SCREEN_BRIGHT_WAKE_LOCK */ | 0x10000000 /* ACQUIRE_CAUSES_WAKEUP */;
            Class<?>[] pt = acq.getParameterTypes();
            Object[] args = new Object[pt.length];
            int ints = 0, strs = 0;
            for (int i = 0; i < pt.length; i++) {
                if (pt[i] == android.os.IBinder.class) args[i] = lock;
                else if (pt[i] == int.class) args[i] = ints++ == 0 ? flags : vdId;  // flags, then displayId
                else if (pt[i] == String.class) args[i] = strs++ == 0 ? "phonemcp:vd" : (strs == 2 ? "com.android.shell" : null);
                else args[i] = null;
            }
            acq.invoke(pm, args);
            vdWakeLock = old;
            wakeReleaseLocked();   // drop the previous lock only once the new one holds
            vdWakeLock = lock;
            return null;
        } catch (Throwable t) {
            Throwable c = t instanceof java.lang.reflect.InvocationTargetException && t.getCause() != null ? t.getCause() : t;
            return "wake lock failed: " + c;
        }
    }

    private static void wakeReleaseLocked() {
        if (vdWakeLock == null) return;
        try {
            Class<?> sm = Class.forName("android.os.ServiceManager");
            Object b = sm.getMethod("getService", String.class).invoke(null, "power");
            Object pm = Class.forName("android.os.IPowerManager$Stub")
                    .getMethod("asInterface", android.os.IBinder.class).invoke(null, b);
            for (java.lang.reflect.Method m : pm.getClass().getMethods())
                if (m.getName().equals("releaseWakeLock")) {
                    Class<?>[] pt = m.getParameterTypes();
                    Object[] args = new Object[pt.length];
                    for (int i = 0; i < pt.length; i++) args[i] = pt[i] == android.os.IBinder.class ? vdWakeLock : (pt[i] == int.class ? 0 : null);
                    m.invoke(pm, args);
                }
        } catch (Throwable ignored) {
        }
        vdWakeLock = null;
    }

    /** Wakes the separate screen again if its power group went to sleep anyway. */
    static synchronized String wake() {
        if (vd == null) return "not running";
        String r = wakeHoldLocked();
        return r == null ? "awake" : r;
    }

    static synchronized boolean running() {
        return vd != null && vdId >= 0;
    }

    static synchronized String release() {
        Panel.vdGone();
        return vdReleaseLocked();
    }

    private static String vdReleaseLocked() {
        if (vdToken != null && vdDeath != null) {
            try {
                vdToken.unlinkToDeath(vdDeath, 0);
            } catch (Exception ignored) {
            }
        }
        vdToken = null;
        vdDeath = null;
        wakeReleaseLocked();
        if (vd == null) return "not running";
        try {
            vd.getClass().getMethod("release").invoke(vd);
        } catch (Throwable ignored) {
        }
        vd = null;
        vdId = -1;
        return "closed";
    }

    /** Starts an app's launcher activity on the separate screen. restart: stop the app first so it opens there. */
    static synchronized String launch(String pkg, boolean restart) throws Exception {
        if (vd == null || vdId < 0) return "error: no separate screen; create it first";
        wakeHoldLocked();  // wake its power group again in case it dozed
        if (pkg == null || !pkg.matches("[A-Za-z0-9_]+(\\.[A-Za-z0-9_]+)+")) return "error: bad package name";
        String res = ShellService.run("cmd", "package", "resolve-activity", "--brief", "-a", "android.intent.action.MAIN",
                "-c", "android.intent.category.LAUNCHER", pkg);
        String comp = null;
        for (String line : res.split("\n")) {
            int i = line.indexOf(pkg + "/");
            if (i >= 0) comp = line.substring(i).trim();
        }
        if (comp == null) return "error: " + pkg + " has no launcher activity (" + res.trim() + ")";
        String out = "";
        if (restart) out = ShellService.run("am", "force-stop", pkg) + "; ";
        out += ShellService.run("am", "start", "--display", String.valueOf(vdId), "-a", "android.intent.action.MAIN",
                "-c", "android.intent.category.LAUNCHER", "-f", "0x10200000", "-n", comp);
        if (!restart && (out.contains("top-most instance") || out.contains("brought to the front"))) {
            // The app is already open on another screen, so Android just brought that window forward.
            // Ask for a second window (new task) on the separate screen; apps that allow only one ignore this.
            out += " | second try in a new window: " + ShellService.run("am", "start", "--display", String.valueOf(vdId),
                    "-a", "android.intent.action.MAIN", "-c", "android.intent.category.LAUNCHER", "-f", "0x18000000", "-n", comp);
        }
        return "display " + vdId + " " + comp + ": " + out;
    }

}
