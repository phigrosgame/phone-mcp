package com.phonemcp;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.InputStream;
import java.util.concurrent.TimeUnit;

/** Runs a shell command with a time limit and an output limit. Used in this app and in the Shizuku shell process. */
final class Term {
    private Term() {
    }

    static final int MAX_OUT = 64 * 1024;

    /** Returns "exit N[ (timed out)][ (output cut)]\n" + combined stdout/stderr. */
    static String run(String command, String workdir, long timeoutMs) {
        long t0 = System.currentTimeMillis();
        Process p;
        try {
            ProcessBuilder pb = new ProcessBuilder("/system/bin/sh", "-c", command).redirectErrorStream(true);
            if (workdir != null && !workdir.isEmpty()) {
                File d = new File(workdir);
                if (!d.isDirectory()) return "error: no such folder " + workdir;
                pb.directory(d);
            }
            p = pb.start();
        } catch (Throwable t) {
            return "error: " + t;
        }
        try {
            p.getOutputStream().close();
        } catch (Throwable ignored) {
        }
        final InputStream in = p.getInputStream();
        final ByteArrayOutputStream bo = new ByteArrayOutputStream();
        final boolean[] cut = {false};
        Thread reader = new Thread(new Runnable() {
            @Override
            public void run() {
                byte[] b = new byte[8192];
                int n;
                try {
                    while ((n = in.read(b)) > 0) {
                        synchronized (bo) {
                            int room = MAX_OUT - bo.size();
                            if (room > 0) bo.write(b, 0, Math.min(room, n));
                            if (n > room) cut[0] = true;
                        }
                    }
                } catch (Throwable ignored) {
                }
            }
        }, "term-reader");
        reader.start();
        boolean done;
        int code = -1;
        try {
            done = waitFor(p, timeoutMs);
            if (done) code = p.exitValue();
        } catch (InterruptedException e) {
            done = false;
        }
        if (!done) p.destroy();
        try {
            reader.join(done ? 2000 : 500);
        } catch (InterruptedException ignored) {
        }
        String out;
        synchronized (bo) {
            try {
                out = bo.toString("UTF-8");
            } catch (Exception e) {
                out = bo.toString();
            }
        }
        StringBuilder sb = new StringBuilder();
        sb.append(done ? "exit " + code : "stopped after " + timeoutMs / 1000 + " s (time limit)");
        if (cut[0]) sb.append(" (output cut at 64 KB)");
        sb.append(", ").append(System.currentTimeMillis() - t0).append(" ms\n").append(out);
        return sb.toString();
    }

    private static boolean waitFor(Process p, long timeoutMs) throws InterruptedException {
        if (android.os.Build.VERSION.SDK_INT >= 26) return p.waitFor(timeoutMs, TimeUnit.MILLISECONDS);
        long end = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < end) {
            try {
                p.exitValue();
                return true;
            } catch (IllegalThreadStateException e) {
                Thread.sleep(50);
            }
        }
        return false;
    }
}
