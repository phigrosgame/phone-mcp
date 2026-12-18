package com.phonemcp;

import android.accessibilityservice.AccessibilityService;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Build;
import android.os.PowerManager;
import android.view.accessibility.AccessibilityEvent;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * The accessibility service: it is what lets the app tap, swipe, read the screen and take
 * screenshots. While it is on and the switch in the app is on, it also runs the MCP server.
 */
public class PhoneService extends AccessibilityService implements SharedPreferences.OnSharedPreferenceChangeListener {

    static volatile PhoneService instance;
    private static final List<String> LOG = new ArrayList<String>();
    private static final int NOTIF_ID = 1;
    private static final String CHANNEL = "mcp";

    private TouchManager touch;
    PhoneTools tools;
    ScriptManager scripts;
    private McpServer server;
    private int runningPort = -1;
    private String runningToken = null;
    private volatile String foreground = "?";
    private PowerManager.WakeLock screenLock;
    private String lastError = null;
    private java.util.Timer idleTimer;
    Bubble bubble;
    private volatile boolean notifiedPaused;

    public static void log(String line) {
        String t = new SimpleDateFormat("HH:mm:ss", Locale.US).format(new Date());
        synchronized (LOG) {
            LOG.add(t + "  " + line);
            while (LOG.size() > 60) LOG.remove(0);
        }
    }

    public static String logText() {
        StringBuilder sb = new StringBuilder();
        synchronized (LOG) {
            for (int i = LOG.size() - 1; i >= 0; i--) sb.append(LOG.get(i)).append('\n');
        }
        return sb.toString();
    }

    public boolean isServerRunning() {
        return server != null && server.isRunning();
    }

    public String lastError() {
        return lastError;
    }

    public String foregroundPackage() {
        return foreground;
    }

    @Override
    protected void onServiceConnected() {
        super.onServiceConnected();
        instance = this;
        touch = new TouchManager(this);
        tools = new PhoneTools(this, touch);
        scripts = new ScriptManager(this, tools);
        scripts.setOnChange(new Runnable() {
            @Override
            public void run() {
                updateNotification();
            }
        });
        Prefs.get(this).registerOnSharedPreferenceChangeListener(this);
        log("accessibility service on");
        idleTimer = new java.util.Timer("phonemcp-idle", true);
        idleTimer.schedule(new java.util.TimerTask() {
            @Override
            public void run() {
                ScriptManager s = scripts;
                if (s != null) s.releaseIdleOcr();
            }
        }, 30000, 30000);
        ShizukuBridge.init(this, null);
        ShizukuBridge.tryBind();
        bubble = new Bubble(this);
        Presence.onChange = new Runnable() {
            @Override
            public void run() {
                Bubble b = bubble;
                if (b != null) b.poke();
                if (notifiedPaused != Presence.paused) {
                    notifiedPaused = Presence.paused;
                    updateNotification();
                }
            }
        };
        applyState();
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        if (event != null && event.getEventType() == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
                && event.getPackageName() != null) {
            foreground = event.getPackageName().toString();
        }
        if (event != null && event.getEventType() == AccessibilityEvent.TYPE_NOTIFICATION_STATE_CHANGED) {
            MoreTools.onNotification(this, event);
        }
    }

    @Override
    public void onInterrupt() {
    }

    @Override
    public void onSharedPreferenceChanged(SharedPreferences sp, String key) {
        if ("bubble_x".equals(key) || "bubble_y".equals(key) || "shizuku_asked_version".equals(key)
                || (key != null && key.startsWith("gemini_"))) return;
        applyState();
    }

    /** Starts, restarts or stops the server to match the settings. */
    synchronized void applyState() {
        boolean enabled = Prefs.enabled(this);
        int port = Prefs.port(this);
        String token = Prefs.token(this);
        if (server != null && (!enabled || port != runningPort || !token.equals(runningToken))) {
            try {
                touch.releaseAll();
            } catch (Exception ignored) {
                touch.forget();
            }
            server.stop();
            server = null;
        }
        if (enabled && server == null) {
            McpServer s = new McpServer(port, token, new ScriptTools(tools, scripts), new McpServer.Logger() {
                @Override
                public void log(String line) {
                    PhoneService.log(line);
                }
            });
            try {
                s.start();
                server = s;
                runningPort = port;
                runningToken = token;
                lastError = null;
            } catch (Exception e) {
                lastError = "could not open port " + port + ": " + e.getMessage();
                log(lastError);
            }
        }
        updateScreenLock(enabled && server != null && Prefs.keepScreenOn(this));
        updateNotification();
        if (enabled && server != null && Prefs.overlay(this)) bubble.show();
        else bubble.hide();
        ShizukuBridge.applyGuard();
    }

    @SuppressWarnings("deprecation")
    private void updateScreenLock(boolean on) {
        if (on && screenLock == null) {
            PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
            screenLock = pm.newWakeLock(PowerManager.SCREEN_BRIGHT_WAKE_LOCK, "phonemcp:screen");
            screenLock.acquire();
        } else if (!on && screenLock != null) {
            if (screenLock.isHeld()) screenLock.release();
            screenLock = null;
        }
    }

    private boolean keepAliveOn;

    /** A foreground service in this process makes vivo / Android much less likely to kill it. */
    private void updateKeepAlive(boolean on) {
        if (on == keepAliveOn) return;
        Intent i = new Intent(this, KeepAliveService.class);
        try {
            if (on) {
                if (Build.VERSION.SDK_INT >= 26) startForegroundService(i);
                else startService(i);
            } else {
                stopService(i);
            }
            keepAliveOn = on;
        } catch (Exception e) {
            log("常駐服務" + (on ? "啟動" : "停止") + "失敗：" + e.getMessage());
        }
    }

    static final int NOTIFICATION_ID = NOTIF_ID;

    private synchronized void updateNotification() {
        NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        List<String> running = scripts == null ? new ArrayList<String>() : scripts.running();
        if (server == null && running.isEmpty()) {
            updateKeepAlive(false);
            nm.cancel(NOTIF_ID);
            return;
        }
        try {
            nm.notify(NOTIF_ID, buildNotification());
        } catch (SecurityException e) {
            // Notification permission not granted (Android 13+); the app screen still shows the state.
        }
        updateKeepAlive(true);
    }

    /** The ongoing notification: shared with KeepAliveService, which shows it as its foreground notification. */
    synchronized Notification buildNotification() {
        NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        List<String> running = scripts == null ? new ArrayList<String>() : scripts.running();
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationChannel ch = new NotificationChannel(CHANNEL, "MCP 服務", NotificationManager.IMPORTANCE_LOW);
            ch.setDescription("AI 能操控手機時顯示");
            nm.createNotificationChannel(ch);
        }
        Intent open = new Intent(this, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        PendingIntent pi = PendingIntent.getActivity(this, 0, open,
                PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0));
        String addr = Net.firstAddress();
        Notification.Builder b = Build.VERSION.SDK_INT >= 26 ? new Notification.Builder(this, CHANNEL) : new Notification.Builder(this);
        b.setSmallIcon(android.R.drawable.stat_notify_sync)
                .setContentTitle(Presence.paused ? "AI 已暫停（不能操控手機）" : running.isEmpty() ? "AI 可以操控這臺手機" : "腳本運行中：" + join(running))
                .setContentText(server == null ? "MCP 服務關著" : "MCP 服務開著：" + (addr == null ? "無網絡" : addr) + ":" + runningPort + "，點這裡關閉")
                .setOngoing(true)
                .setContentIntent(pi);
        if (!running.isEmpty()) {
            PendingIntent stop = PendingIntent.getBroadcast(this, 1,
                    new Intent(this, ScriptStopReceiver.class).setAction(ScriptStopReceiver.ACTION),
                    PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
            b.addAction(new Notification.Action.Builder(null, "停止全部腳本", stop).build());
        }
        if (server != null) {
            boolean p = Presence.paused;
            PendingIntent pause = PendingIntent.getBroadcast(this, p ? 3 : 2,
                    new Intent(this, AiPauseReceiver.class).setAction(p ? AiPauseReceiver.RESUME : AiPauseReceiver.PAUSE),
                    PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
            b.addAction(new Notification.Action.Builder(null, p ? "繼續" : "暫停 AI", pause).build());
        }
        return b.build();
    }

    private static String join(List<String> l) {
        StringBuilder sb = new StringBuilder();
        for (String s : l) sb.append(sb.length() > 0 ? "、" : "").append(s);
        return sb.toString();
    }

    /** The person pressed 暫停 AI: lift any held fingers and stop the scripts the AI started. */
    void stopForPause() {
        try {
            if (scripts != null) scripts.stopAll();
        } catch (Exception ignored) {
        }
        try {
            if (touch != null) touch.releaseAll();
        } catch (Exception e) {
            if (touch != null) touch.forget();
        }
    }

    private void shutdown() {
        Presence.onChange = null;
        if (bubble != null) bubble.hide();
        if (idleTimer != null) {
            idleTimer.cancel();
            idleTimer = null;
        }
        Prefs.get(this).unregisterOnSharedPreferenceChangeListener(this);
        if (scripts != null) {
            scripts.setOnChange(null);
            scripts.stopAll();
        }
        if (server != null) {
            if (touch != null) touch.forget();
            server.stop();
            server = null;
        }
        updateScreenLock(false);
        updateKeepAlive(false);
        ((NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE)).cancel(NOTIF_ID);
        instance = null;
    }

    @Override
    public boolean onUnbind(Intent intent) {
        log("accessibility service off");
        shutdown();
        return super.onUnbind(intent);
    }

    @Override
    public void onDestroy() {
        if (instance == this) shutdown();
        super.onDestroy();
    }
}
