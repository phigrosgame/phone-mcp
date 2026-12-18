package com.phonemcp;

import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Bundle;

import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/** Runs a command inside Termux with its RUN_COMMAND intent and waits for the result. */
final class TermuxRunner {
    private TermuxRunner() {
    }

    static final String PKG = "com.termux";
    static final String PERMISSION = "com.termux.permission.RUN_COMMAND";
    static final String RESULT_ACTION = "com.phonemcp.TERMUX_RESULT";
    static final String SETUP = "mkdir -p ~/.termux && echo 'allow-external-apps=true' >> ~/.termux/termux.properties && termux-reload-settings";

    private static final AtomicInteger NEXT = new AtomicInteger((int) (System.currentTimeMillis() % 100000));
    private static final Map<Integer, Slot> WAITING = new HashMap<Integer, Slot>();

    private static final class Slot {
        final CountDownLatch done = new CountDownLatch(1);
        Bundle result;
    }

    static boolean installed(Context c) {
        try {
            c.getPackageManager().getPackageInfo(PKG, 0);
            return true;
        } catch (PackageManager.NameNotFoundException e) {
            return false;
        }
    }

    static boolean permitted(Context c) {
        return c.checkSelfPermission(PERMISSION) == PackageManager.PERMISSION_GRANTED;
    }

    static String status(Context c) {
        if (!installed(c)) return "沒有安裝 Termux";
        if (!permitted(c)) return "還沒允許本 App 叫 Termux 跑指令（按下面的按鈕）";
        return "已允許（Termux 裡也要開 allow-external-apps，見下面說明）";
    }

    static String run(Context c, String command, String workdir, long timeoutMs) throws Exception {
        if (!installed(c)) return "error: Termux is not installed";
        if (!permitted(c)) return "error: the person has not allowed this app to run Termux commands yet "
                + "(app button 「允許 AI 用 Termux」), and Termux needs allow-external-apps=true in ~/.termux/termux.properties";
        int id = NEXT.incrementAndGet();
        Slot slot = new Slot();
        synchronized (WAITING) {
            WAITING.put(id, slot);
        }
        try {
            Intent back = new Intent(RESULT_ACTION).setClass(c, TermuxResultReceiver.class).putExtra("id", id);
            int flags = PendingIntent.FLAG_ONE_SHOT | (Build.VERSION.SDK_INT >= 31 ? PendingIntent.FLAG_MUTABLE : 0);
            PendingIntent pi = PendingIntent.getBroadcast(c, id, back, flags);
            Intent i = new Intent("com.termux.RUN_COMMAND");
            i.setClassName(PKG, "com.termux.app.RunCommandService");
            i.putExtra("com.termux.RUN_COMMAND_PATH", "/data/data/com.termux/files/usr/bin/bash");
            i.putExtra("com.termux.RUN_COMMAND_ARGUMENTS", new String[]{"-lc", command});
            i.putExtra("com.termux.RUN_COMMAND_WORKDIR", workdir == null || workdir.isEmpty() ? "/data/data/com.termux/files/home" : workdir);
            i.putExtra("com.termux.RUN_COMMAND_BACKGROUND", true);
            i.putExtra("com.termux.RUN_COMMAND_RUNNER", "app-shell");
            i.putExtra("com.termux.RUN_COMMAND_COMMAND_LABEL", "手機 MCP");
            i.putExtra("com.termux.RUN_COMMAND_PENDING_INTENT", pi);
            long t0 = System.currentTimeMillis();
            if (Build.VERSION.SDK_INT >= 26) c.startForegroundService(i);
            else c.startService(i);
            if (!slot.done.await(timeoutMs + 5000, TimeUnit.MILLISECONDS)) {
                return "no answer from Termux after " + timeoutMs / 1000 + " s. If Termux showed a notification about "
                        + "allow-external-apps, the person must run this once in Termux: " + SETUP;
            }
            Bundle r = slot.result;
            if (r == null) return "error: Termux sent no result";
            StringBuilder sb = new StringBuilder();
            int err = r.getInt("err", 0);
            String errmsg = r.getString("errmsg", "");
            if (err > 1 || (errmsg != null && !errmsg.isEmpty())) sb.append("termux error ").append(err).append(": ").append(errmsg).append('\n');
            sb.append("exit ").append(r.getInt("exitCode", -1)).append(", ").append(System.currentTimeMillis() - t0).append(" ms\n");
            String out = r.getString("stdout", "");
            String errOut = r.getString("stderr", "");
            if (out != null && !out.isEmpty()) sb.append(cut(out));
            if (errOut != null && !errOut.isEmpty()) sb.append(out == null || out.isEmpty() ? "" : "\n").append("[stderr]\n").append(cut(errOut));
            return sb.toString();
        } finally {
            synchronized (WAITING) {
                WAITING.remove(id);
            }
        }
    }

    private static String cut(String s) {
        return s.length() > Term.MAX_OUT ? s.substring(0, Term.MAX_OUT) + "\n(output cut at 64 KB)" : s;
    }

    static void deliver(int id, Bundle result) {
        Slot s;
        synchronized (WAITING) {
            s = WAITING.get(id);
        }
        if (s == null) return;
        s.result = result;
        s.done.countDown();
    }

    /** Gets Termux's answer (through the PendingIntent) and hands it to the waiting call. */
    public static final class TermuxResultReceiver extends BroadcastReceiver {
        @Override
        public void onReceive(Context context, Intent intent) {
            Bundle b = intent.getBundleExtra("result");
            deliver(intent.getIntExtra("id", -1), b);
        }
    }
}
