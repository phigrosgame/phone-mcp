package com.phonemcp;

import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
import android.graphics.Point;
import android.os.SystemClock;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/** self_test and update_self. */
final class SelfTools {
    private SelfTools() {
    }

    static boolean handles(String name) {
        return "self_test".equals(name) || "update_self".equals(name) || "test_pad".equals(name);
    }

    static void addTools(JSONArray t) throws JSONException {
        t.put(new JSONObject().put("name", "self_test")
                .put("description", "Test this app on the phone without touching anything real: it opens its own blank test screen, "
                        + "taps, holds one finger while tapping with another, swipes, captures the screen, reads text with OCR, "
                        + "then closes the test screen and reports what worked and how many milliseconds each step took. "
                        + "Run it after installing a new build.")
                .put("inputSchema", new JSONObject().put("type", "object").put("properties", new JSONObject())));
        JSONObject props = new JSONObject()
                .put("url", new JSONObject().put("type", "string").put("description", "https address of the new phone-mcp.apk"))
                .put("path", new JSONObject().put("type", "string").put("description",
                        "an apk already downloaded to the Download folder, e.g. /sdcard/Download/phone-mcp.apk. "
                                + "A .bin there works too (some chat apps save an apk as .bin). "
                                + "Give \"latest\" for the newest phone-mcp*.apk or phone-mcp*.bin downloaded in the last 2 hours."));
        t.put(new JSONObject().put("name", "test_pad")
                .put("description", "A blank screen of this app for trying touches and scripts safely: open shows it (touches draw dots), "
                        + "events lists the touch events it received since the last call (down/up/pdown/pup with finger counts), close closes it.")
                .put("inputSchema", new JSONObject().put("type", "object").put("properties", new JSONObject()
                        .put("action", new JSONObject().put("type", "string").put("enum", new JSONArray().put("open").put("events").put("close"))))));
        // update_self is gone from the list: the owner installs every new version (installing through Shizuku made it lose this app).
    }

    static JSONObject call(String name, JSONObject a, PhoneTools phone, ScriptManager scripts, Context ctx) throws Exception {
        if ("self_test".equals(name)) return selfTest(phone, scripts, ctx);
        if ("test_pad".equals(name)) return testPad(a.optString("action", "open"), ctx);
        return updateSelf(a, phone, ctx);
    }

    private static JSONObject testPad(String action, Context ctx) throws Exception {
        if ("open".equals(action)) {
            TestActivity.clear();
            ctx.startActivity(new Intent(ctx, TestActivity.class)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_NO_ANIMATION));
            long until = SystemClock.uptimeMillis() + 4000;
            while (TestActivity.instance == null && SystemClock.uptimeMillis() < until) Thread.sleep(20);
            return text(TestActivity.instance == null ? "the test screen did not open" : "test screen open");
        }
        if ("close".equals(action)) {
            TestActivity a = TestActivity.instance;
            if (a != null) a.finish();
            return text("closed");
        }
        StringBuilder seq = new StringBuilder();
        String[] names = {"down", "up", "move", "cancel", "out", "pdown", "pup"};
        long first = -1;
        int moves = 0;
        for (long[] e : TestActivity.snapshot()) {
            if (first < 0) first = e[0];
            if (e[1] == 2) {
                moves++;
                continue;
            }
            if (moves > 0) seq.append(" move x").append(moves);
            moves = 0;
            String nm = e[1] >= 0 && e[1] < names.length ? names[(int) e[1]] : String.valueOf(e[1]);
            if (seq.length() < 3000) seq.append(' ').append(nm).append(e[2]).append('@').append(e[0] - first).append("(").append(e[3]).append(',').append(e[4]).append(')');
        }
        if (moves > 0) seq.append(" move x").append(moves);
        TestActivity.clear();
        return text(seq.length() == 0 ? "no touch events" : "events (name+fingers@ms(x,y)):" + seq);
    }

    private static JSONObject text(String s) throws JSONException {
        return new JSONObject().put("content", new JSONArray().put(new JSONObject().put("type", "text").put("text", s)));
    }

    // ================================================================ self_test

    private static long[] waitFor(int action, long since, long timeoutMs) throws InterruptedException {
        long end = SystemClock.uptimeMillis() + timeoutMs;
        while (SystemClock.uptimeMillis() < end) {
            for (long[] e : TestActivity.snapshot()) if (e[1] == action && e[0] >= since) return e;
            Thread.sleep(3);
        }
        return null;
    }

    private static JSONObject selfTest(PhoneTools phone, ScriptManager scripts, Context ctx) throws Exception {
        StringBuilder r = new StringBuilder();
        int ok = 0, total = 0;
        r.append("phone-mcp ").append(phone.appVersion()).append("\n");
        r.append("touch backend: ").append(phone.touchBackendName()).append("\n");
        if (ShizukuBridge.ready()) r.append("Shizuku round trip: ").append(ShizukuBridge.pingMicros()).append(" µs\n");

        ctx.startActivity(new Intent(ctx, TestActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_NO_ANIMATION));
        long until = SystemClock.uptimeMillis() + 4000;
        while (TestActivity.instance == null && SystemClock.uptimeMillis() < until) Thread.sleep(20);
        if (TestActivity.instance == null) {
            return McpServer.errorResult(r + "FAIL: the test screen did not open (is the screen on and unlocked?)");
        }
        Thread.sleep(500);
        try {
            Point scr = phone.screenSize();
            int W = scr.x, H = scr.y;

            // 1. one tap
            total++;
            TestActivity.clear();
            long t = SystemClock.uptimeMillis();
            phone.callTool("tap", new JSONObject().put("x", W / 2).put("y", H * 55 / 100));
            long callMs = SystemClock.uptimeMillis() - t;
            long[] down = waitFor(MotionEvent_DOWN, t, 1500);
            if (down == null) r.append("FAIL tap: the test screen saw no touch\n");
            else {
                double err = Math.hypot(down[3] - W / 2.0, down[4] - H * 0.55);
                boolean good = err < 6;
                if (good) ok++;
                r.append(good ? "ok   " : "FAIL ").append(String.format(Locale.US,
                        "tap: touch arrived %d ms after the call, call took %d ms, position off by %.1f px%n", down[0] - t, callMs, err));
            }

            // 2. hold one finger, tap with another
            total++;
            TestActivity.clear();
            t = SystemClock.uptimeMillis();
            phone.callTool("touch_down", new JSONObject().put("finger", "selftest").put("x", W / 4).put("y", H * 70 / 100));
            long holdMs = SystemClock.uptimeMillis() - t;
            Thread.sleep(150);
            long t2 = SystemClock.uptimeMillis();
            phone.callTool("tap", new JSONObject().put("x", W * 3 / 4).put("y", H * 70 / 100));
            long tapMs = SystemClock.uptimeMillis() - t2;
            Thread.sleep(150);
            phone.callTool("touch_up", new JSONObject().put("finger", "selftest"));
            Thread.sleep(200);
            int maxP = 0;
            boolean liftedEarly = false, sawSecond = false;
            boolean started = false;
            for (long[] e : TestActivity.snapshot()) {
                if (e[0] < t) continue; // late events from the previous step
                if (e[1] == 0) started = true;
                if (!started) continue;
                maxP = (int) Math.max(maxP, e[2]);
                if (e[1] == 5) sawSecond = true;               // ACTION_POINTER_DOWN
                if (e[1] == 1 && !sawSecond) liftedEarly = true; // ACTION_UP before the second finger
            }
            StringBuilder seq = new StringBuilder();
            long firstT = -1;
            String[] names = {"down", "up", "move", "cancel", "out", "pdown", "pup"};
            String lastName = "";
            for (long[] e : TestActivity.snapshot()) {
                if (firstT < 0) firstT = e[0];
                String nm = e[1] >= 0 && e[1] < names.length ? names[(int) e[1]] : String.valueOf(e[1]);
                if (nm.equals("move") && lastName.equals("move")) continue;
                lastName = nm;
                if (seq.length() < 300) seq.append(' ').append(nm).append(e[2]).append('@').append(e[0] - firstT);
            }
            boolean good2 = maxP >= 2 && !liftedEarly;
            if (good2) ok++;
            r.append(good2 ? "ok   " : "FAIL ").append(String.format(Locale.US,
                    "hold + tap: up to %d fingers at once%s; touch_down took %d ms, tap while holding took %d ms%n",
                    maxP, liftedEarly ? ", but the held finger was lifted first" : "", holdMs, tapMs));
            if (!good2) r.append("     events (name, fingers @ ms):").append(seq).append('\n');

            // 3. swipe
            total++;
            TestActivity.clear();
            t = SystemClock.uptimeMillis();
            phone.callTool("swipe", new JSONObject().put("x1", W / 5).put("y1", H * 85 / 100).put("x2", W * 4 / 5).put("y2", H * 85 / 100).put("duration_ms", 300));
            Thread.sleep(150);
            List<long[]> ev = TestActivity.snapshot();
            int moves = 0;
            long d0 = -1, d1 = -1, lastX = -1;
            for (long[] e : ev) {
                if (e[1] == 0 && d0 < 0) d0 = e[0];
                if (e[1] == 2) moves++;
                if (e[1] == 1) {
                    d1 = e[0];
                    lastX = e[3];
                }
            }
            boolean good3 = d0 >= 0 && d1 >= 0 && Math.abs(lastX - W * 4 / 5) < 10;
            if (good3) ok++;
            r.append(good3 ? "ok   " : "FAIL ").append(String.format(Locale.US,
                    "swipe 300 ms: lasted %d ms, %d move events, ended %d px from the target%n",
                    d1 - d0, moves, lastX < 0 ? -1 : Math.abs(lastX - W * 4 / 5)));

            // 4. screen capture
            total++;
            Img img = null;
            long[] ms = new long[3];
            for (int i = 0; i < 3; i++) {
                long c = SystemClock.uptimeMillis();
                img = phone.screenImg();
                ms[i] = SystemClock.uptimeMillis() - c;
            }
            int[] redRoi = {W * 40 / 100, H * 20 / 100, W * 20 / 100, W * 20 / 100};
            List<Vision.Hit> red = Vision.colorMatch(img, redRoi, Vision.RGB, new int[][]{{200, 0, 0}}, new int[][]{{255, 60, 60}}, 1000, false);
            boolean good4 = !red.isEmpty();
            if (good4) ok++;
            r.append(good4 ? "ok   " : "FAIL ").append(String.format(Locale.US, "capture (%s, %dx%d): %d / %d / %d ms; %s%n",
                    ScreenCapture.current != null ? "live" : "accessibility screenshot", img.w, img.h, ms[0], ms[1], ms[2],
                    good4 ? "the test screen's red square is visible" : "the red square was NOT found (old frame or wrong screen)"));

            // 5. OCR
            total++;
            try {
                Ocr ocr = scripts.ocr();
                Img top = img.crop(new int[]{0, 0, W, H * 20 / 100});
                long c = SystemClock.uptimeMillis();
                List<Ocr.Text> lines = ocr.read(top);
                long ocrMs = SystemClock.uptimeMillis() - c;
                StringBuilder sb = new StringBuilder();
                for (Ocr.Text l : lines) sb.append(l.text).append(' ');
                boolean good5 = sb.toString().contains("2468");
                if (good5) ok++;
                r.append(good5 ? "ok   " : "FAIL ").append("OCR of the top fifth: ").append(ocrMs).append(" ms, read \"")
                        .append(sb.toString().trim()).append("\" (expected ").append(TestActivity.TEXT).append(")\n");
            } catch (Exception e) {
                r.append("FAIL OCR: ").append(e.getMessage()).append('\n');
            }
        } finally {
            try {
                phone.callTool("touch_up", new JSONObject().put("finger", "selftest"));
            } catch (Exception ignored) {
            }
            TestActivity a = TestActivity.instance;
            if (a != null) a.finish();
        }
        r.insert(0, "self test: " + ok + " of " + total + " passed\n");
        PhoneService.log("自我測試：" + ok + "/" + total + " 通過");
        return ok == total ? text(r.toString()) : McpServer.errorResult(r.toString());
    }

    private static final int MotionEvent_DOWN = 0;

    // ================================================================ update_self

    private static JSONObject updateSelf(JSONObject a, PhoneTools phone, final Context ctx) throws Exception {
        if (Boolean.TRUE.booleanValue()) { // always: the rest is kept only for reference
            return McpServer.errorResult("update_self is turned off: the phone's owner installs every new version of this app themselves "
                    + "(installing through Shizuku made Shizuku lose this app). Send them the apk and ask them to install it.");
        }
        if (!ShizukuBridge.ready()) {
            return McpServer.errorResult("update_self needs Shizuku mode, which is not connected (" + ShizukuBridge.status() + "). "
                    + "Update the normal way: download the apk on the phone, open it, and tap Update in the system installer.");
        }
        final String path = a.optString("path", "").trim();
        String url = a.optString("url", "").trim();
        if ("latest".equals(path)) {
            final Updater.Found f = Updater.check(ctx);
            if (!f.ok) return McpServer.errorResult(f.message);
            later(new Install() {
                public String run() throws Exception {
                    return Updater.install(ctx, f);
                }
            });
            return text(f.message + "\nInstalling now; the app restarts, so reconnect in about 20-40 s, then call get_screen_info (version) and self_test. Was: " + phone.appVersion());
        }
        if (!path.isEmpty()) {
            PhoneService.log("自我更新：從下載資料夾安裝 " + ("latest".equals(path) ? "最新下載的檔案" : new File(path).getName()));
            later(new Install() {
                public String run() throws Exception {
                    return ShizukuBridge.installDownload(path);
                }
            });
            return text("installing " + path + " (only com.phonemcp signed with the same key is accepted). The app restarts now; "
                    + "reconnect in about 20-40 s, then call get_screen_info (version) and self_test. Current: " + phone.appVersion());
        }
        if (url.isEmpty()) return McpServer.errorResult("give url or path");
        if (!url.toLowerCase(Locale.US).startsWith("https://")) return McpServer.errorResult("url must start with https://");

        File dir = new File(ctx.getCacheDir(), "update");
        dir.mkdirs();
        final File apk = new File(dir, "new.apk");
        download(url, apk);
        PackageManager pm = ctx.getPackageManager();
        PackageInfo neu = pm.getPackageArchiveInfo(apk.getPath(), PackageManager.GET_SIGNATURES);
        PackageInfo cur = pm.getPackageInfo(ctx.getPackageName(), PackageManager.GET_SIGNATURES);
        if (neu == null) return refuse(apk, "the download is not a valid apk");
        if (!ctx.getPackageName().equals(neu.packageName)) return refuse(apk, "the apk is " + neu.packageName + ", not this app");
        if (!sameSigner(cur.signatures, neu.signatures)) return refuse(apk, "the apk is signed with a different key");
        if (neu.versionCode < cur.versionCode) return refuse(apk, "the apk is older (versionCode " + neu.versionCode + " < " + cur.versionCode + ")");
        String what = neu.versionName + " (versionCode " + neu.versionCode + ")";
        PhoneService.log("自我更新：下載完成，安裝 " + what);
        later(new Install() {
            public String run() throws Exception {
                return ShizukuBridge.installSelf(apk);
            }
        });
        return text("downloaded and checked " + what + " (" + apk.length() / 1024 + " KB). Installing now; the app restarts, "
                + "so reconnect in about 20-40 s, then call get_screen_info (version) and self_test. Was: " + phone.appVersion());
    }

    interface Install {
        String run() throws Exception;
    }

    /** Installs after the reply has gone out, because a successful install kills this process. */
    private static void later(final Install job) {
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    Thread.sleep(800);
                    PhoneService.log("自我更新結果：" + job.run());
                } catch (Throwable t) {
                    PhoneService.log("自我更新失敗：" + t.getMessage());
                }
            }
        }, "update-self").start();
    }

    private static JSONObject refuse(File apk, String why) throws JSONException {
        apk.delete();
        PhoneService.log("自我更新拒絕：" + why);
        return McpServer.errorResult("refused: " + why);
    }

    private static boolean sameSigner(Signature[] a, Signature[] b) {
        if (a == null || b == null || a.length == 0) return false;
        return Arrays.equals(a, b);
    }

    static byte[] readAll(File f) throws Exception {
        if (f.length() > 200L * 1024 * 1024) throw new IllegalStateException("file too big");
        byte[] d = new byte[(int) f.length()];
        java.io.DataInputStream in = new java.io.DataInputStream(new java.io.FileInputStream(f));
        try {
            in.readFully(d);
        } finally {
            in.close();
        }
        return d;
    }

    static void download(String url, File to) throws Exception {
        for (int hop = 0; hop < 5; hop++) {
            HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
            c.setInstanceFollowRedirects(false);
            c.setConnectTimeout(15000);
            c.setReadTimeout(30000);
            int code = c.getResponseCode();
            if (code >= 300 && code < 400) {
                String loc = c.getHeaderField("Location");
                c.disconnect();
                if (loc == null) throw new IllegalStateException("redirect without an address");
                url = new URL(new URL(url), loc).toString();
                if (!url.startsWith("https://")) throw new IllegalStateException("redirected away from https");
                continue;
            }
            if (code != 200) throw new IllegalStateException("download failed: HTTP " + code);
            InputStream in = c.getInputStream();
            FileOutputStream out = new FileOutputStream(to);
            byte[] b = new byte[65536];
            long total = 0;
            int n;
            try {
                while ((n = in.read(b)) > 0) {
                    total += n;
                    if (total > 200L * 1024 * 1024) throw new IllegalStateException("file too big (over 200 MB)");
                    out.write(b, 0, n);
                }
            } finally {
                out.close();
                in.close();
            }
            return;
        }
        throw new IllegalStateException("too many redirects");
    }
}
