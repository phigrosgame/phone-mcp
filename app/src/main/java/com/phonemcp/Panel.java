package com.phonemcp;

import android.os.Build;
import android.os.IBinder;

import java.lang.reflect.Method;

/**
 * Runs in the Shizuku shell process. Turns the real screen's panel off while the phone stays awake (scrcpy's
 * --turn-screen-off, MAA-Meow's 息屏): the screen is black and draws almost no power, but the system still counts
 * the phone as in use, so the game on the separate screen keeps running and its touches are not dropped.
 * The phone is kept awake by user activity on the real display every few seconds (from ShellVd's keeper).
 * When the phone really goes to sleep (the person presses the power key), the system owns the panel again and
 * this stops; the next power-key press wakes the phone with the screen on as usual.
 */
final class Panel {
    private static boolean off;
    private static long offSince;
    private static Class<?> displayControl;

    static synchronized String set(boolean on) {
        if (!on && !ShellVd.running()) return "error: needs a separate screen first (virtual_display create)";
        if (!on && Boolean.FALSE.equals(ShellVd.interactive(0))) return "error: the phone is asleep; the screen is already off";
        String r = power(on ? 2 : 0);
        if (r != null) return "error: " + r;
        off = !on;
        offSince = System.currentTimeMillis();
        if (off) ShellVd.userActivity(0);
        return on ? "real screen on" : "real screen panel off; phone kept awake";
    }

    static synchronized String status() {
        return off ? "real screen panel off for " + (System.currentTimeMillis() - offSince) / 1000 + " s" : "real screen panel normal";
    }

    /** Called every 4 s by ShellVd's keeper, holding ShellVd's lock. */
    static synchronized void tick() {
        if (!off) return;
        if (Boolean.FALSE.equals(ShellVd.interactive(0))) {   // the person put the phone to sleep: the system owns the panel now
            off = false;
            return;
        }
        ShellVd.userActivity(0);   // keep the phone awake (no screen timeout) while the panel is dark
    }

    static synchronized void vdGone() {
        if (off) {
            power(2);
            off = false;
        }
    }

    /** null on success. */
    private static String power(int mode) {
        try {
            Class<?> sc = Class.forName("android.view.SurfaceControl");
            Method set = sc.getMethod("setDisplayPowerMode", IBinder.class, int.class);
            long[] ids = null;
            boolean viaDc = false;
            try {
                ids = (long[]) sc.getMethod("getPhysicalDisplayIds").invoke(null);
            } catch (NoSuchMethodException e) {
                if (Build.VERSION.SDK_INT >= 34) {
                    ids = (long[]) dc().getMethod("getPhysicalDisplayIds").invoke(null);
                    viaDc = true;
                }
            }
            if (ids == null || ids.length == 0) {
                IBinder t = (IBinder) sc.getMethod("getInternalDisplayToken").invoke(null);
                if (t == null) return "no built-in display";
                set.invoke(null, t, mode);
                return null;
            }
            int ok = 0;
            for (long id : ids) {
                IBinder t = (IBinder) (viaDc ? dc() : sc).getMethod("getPhysicalDisplayToken", long.class).invoke(null, id);
                if (t == null) continue;
                set.invoke(null, t, mode);
                ok++;
            }
            return ok > 0 ? null : "no display token";
        } catch (Throwable t) {
            Throwable c = t instanceof java.lang.reflect.InvocationTargetException && t.getCause() != null ? t.getCause() : t;
            return c.toString();
        }
    }

    /** com.android.server.display.DisplayControl from the system server class path (Android 14+), like scrcpy. */
    private static Class<?> dc() throws Exception {
        if (displayControl != null) return displayControl;
        Class<?> f = Class.forName("com.android.internal.os.ClassLoaderFactory");
        Method create = f.getDeclaredMethod("createClassLoader", String.class, String.class, String.class,
                ClassLoader.class, int.class, boolean.class, String.class);
        ClassLoader cl = (ClassLoader) create.invoke(null, android.system.Os.getenv("SYSTEMSERVERCLASSPATH"), null, null,
                ClassLoader.getSystemClassLoader(), 0, true, null);
        Class<?> c = cl.loadClass("com.android.server.display.DisplayControl");
        Method load = Runtime.class.getDeclaredMethod("loadLibrary0", Class.class, String.class);
        load.setAccessible(true);
        load.invoke(Runtime.getRuntime(), c, "android_servers");
        displayControl = c;
        return c;
    }
}
