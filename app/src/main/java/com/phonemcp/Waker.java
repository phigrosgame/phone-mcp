package com.phonemcp;

import android.app.KeyguardManager;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.PowerManager;
import android.os.SystemClock;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;

/**
 * Turns the screen on the way MAA-Meow does (system wake, then the WAKEUP key, then the POWER key, checking after each),
 * and clears a lock screen that has no PIN / pattern / password. A secure lock is never typed or replayed: the user unlocks
 * it, and we post a notification asking them to.
 */
final class Waker {
    private Waker() {
    }

    /** Tools that need a lit screen on the real display. */
    static final Set<String> SCREEN_TOOLS = new HashSet<String>(Arrays.asList(
            "screenshot", "tap", "long_press", "swipe", "gesture", "touch_down", "touch_move", "tap_element",
            "type_text", "press_key", "open_app", "get_ui_tree", "ocr", "recognize", "look", "live_capture",
            "follow_marker", "record_frames", "script_start"));

    /** Of those, the ones that touch the screen: on a secure lock screen they could count as wrong unlock tries. */
    static final Set<String> TOUCH_TOOLS = new HashSet<String>(Arrays.asList(
            "tap", "long_press", "swipe", "gesture", "touch_down", "touch_move", "tap_element", "type_text",
            "follow_marker", "script_start"));

    static final int LOCKED = 2, ON = 1, FAILED = 0;
    private static final int NOTIF_ID = 4711;
    private static final String CHANNEL = "unlock";
    private static long lastNotify;

    static boolean screenOn(Context c) {
        PowerManager pm = (PowerManager) c.getSystemService(Context.POWER_SERVICE);
        return pm.isInteractive();
    }

    static boolean locked(Context c) {
        KeyguardManager km = (KeyguardManager) c.getSystemService(Context.KEYGUARD_SERVICE);
        return km != null && km.isKeyguardLocked();
    }

    static boolean secure(Context c) {
        KeyguardManager km = (KeyguardManager) c.getSystemService(Context.KEYGUARD_SERVICE);
        return km != null && (Build.VERSION.SDK_INT >= 23 ? km.isDeviceSecure() : km.isKeyguardSecure());
    }

    /** Result plus a one-line account of what was done, for the tool's answer. */
    static final class Result {
        final int code;
        final String text;

        Result(int code, String text) {
            this.code = code;
            this.text = text;
        }
    }

    private static boolean poll(Context c, long ms) {
        long end = SystemClock.elapsedRealtime() + ms;
        while (SystemClock.elapsedRealtime() < end) {
            if (screenOn(c)) return true;
            SystemClock.sleep(60);
        }
        return screenOn(c);
    }

    private static String sh(String cmd) {
        if (!ShizukuBridge.ready()) return null;
        try {
            return ShizukuBridge.exec(cmd, null, 4000);
        } catch (Exception e) {
            return null;
        }
    }

    /** Turns the screen on if needed, then clears a lock screen that has no PIN. */
    @SuppressWarnings("deprecation")
    static synchronized Result wake(Context c) {
        StringBuilder log = new StringBuilder();
        boolean wasOn = screenOn(c);
        if (!wasOn) {
            PowerManager pm = (PowerManager) c.getSystemService(Context.POWER_SERVICE);
            try {
                PowerManager.WakeLock wl = pm.newWakeLock(PowerManager.SCREEN_BRIGHT_WAKE_LOCK
                        | PowerManager.ACQUIRE_CAUSES_WAKEUP | PowerManager.ON_AFTER_RELEASE, "phonemcp:wake");
                wl.acquire(3000);
            } catch (RuntimeException ignored) {
            }
            if (poll(c, 700)) log.append("screen on (wake lock)");
            else if (sh("input keyevent KEYCODE_WAKEUP") != null && poll(c, 1500)) log.append("screen on (WAKEUP key)");
            else if (!screenOn(c) && sh("input keyevent KEYCODE_POWER") != null && poll(c, 1500)) log.append("screen on (POWER key)");
            if (!screenOn(c)) return new Result(FAILED, "could not turn the screen on"
                    + (ShizukuBridge.ready() ? "" : " (Shizuku is not connected, so the key fallbacks were not tried)"));
            // Give the lock screen a moment to settle before asking it to go away, as MAA does.
            SystemClock.sleep(350);
        } else {
            log.append("screen already on");
        }
        if (!locked(c)) return new Result(ON, log.append(", not locked").toString());
        if (secure(c)) {
            notifyUnlock(c);
            holdForUnlock(c);
            return new Result(LOCKED, log.append(", locked with a PIN / pattern / password: the user has to unlock it "
                    + "(a notification asks them to). Don't tap on the lock screen.").toString());
        }
        sh("wm dismiss-keyguard");
        long end = SystemClock.elapsedRealtime() + 2500;
        while (locked(c) && SystemClock.elapsedRealtime() < end) SystemClock.sleep(80);
        if (!locked(c)) return new Result(ON, log.append(", swipe lock cleared").toString());
        return new Result(LOCKED, log.append(", lock screen (no PIN) did not go away; swipe up on it to open it").toString());
    }

    /** Before a screen tool: wake if the screen is off. Returns an error text when the tool should not run, else null. */
    static String before(Context c, String tool) {
        if (!SCREEN_TOOLS.contains(tool) || !Prefs.autoWake(c)) return null;
        if (VirtualScreen.aimed()) return null;
        if (screenOn(c) && !locked(c)) return null;
        Result r = wake(c);
        if (r.code == FAILED) return r.text;
        if (r.code == LOCKED && TOUCH_TOOLS.contains(tool)) return "the phone is locked. " + r.text;
        return null;
    }

    private static PowerManager.WakeLock unlockHold;

    /** Keeps the lock screen lit for a while so the user can unlock it (the lock screen's own timeout is about 10 s). */
    @SuppressWarnings("deprecation")
    private static void holdForUnlock(Context c) {
        try {
            if (unlockHold == null) {
                PowerManager pm = (PowerManager) c.getSystemService(Context.POWER_SERVICE);
                unlockHold = pm.newWakeLock(PowerManager.SCREEN_BRIGHT_WAKE_LOCK | PowerManager.ON_AFTER_RELEASE, "phonemcp:unlock");
                unlockHold.setReferenceCounted(false);
            }
            unlockHold.acquire(45000);
        } catch (RuntimeException ignored) {
        }
    }

    private static void notifyUnlock(Context c) {
        long now = SystemClock.elapsedRealtime();
        if (now - lastNotify < 120000) return;
        lastNotify = now;
        try {
            NotificationManager nm = (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
            if (Build.VERSION.SDK_INT >= 26)
                nm.createNotificationChannel(new NotificationChannel(CHANNEL, "請解鎖手機", NotificationManager.IMPORTANCE_HIGH));
            Intent open = new Intent(c, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            PendingIntent pi = PendingIntent.getActivity(c, 0, open,
                    PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0));
            Notification.Builder b = Build.VERSION.SDK_INT >= 26 ? new Notification.Builder(c, CHANNEL) : new Notification.Builder(c);
            b.setSmallIcon(android.R.drawable.ic_lock_lock)
                    .setContentTitle("手機 MCP 需要你解鎖")
                    .setContentText("AI 要操作手機，但螢幕鎖著。解鎖後它會繼續。")
                    .setAutoCancel(true)
                    .setContentIntent(pi);
            nm.notify(NOTIF_ID, b.build());
        } catch (RuntimeException ignored) {
        }
    }
}
