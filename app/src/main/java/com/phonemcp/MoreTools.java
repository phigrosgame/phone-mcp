package com.phonemcp;

import android.app.Notification;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.ContentValues;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Point;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.MediaStore;
import android.view.accessibility.AccessibilityEvent;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.OutputStream;
import java.text.SimpleDateFormat;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicReference;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * 4.0 tools: look (picture + detections + text in one call), script_vars (numbers shared by scripts),
 * record_frames (game frames for training a model), notifications, clipboard.
 */
final class MoreTools {
    private MoreTools() {
    }

    private static final List<String> NAMES = Arrays.asList("look", "script_vars", "record_frames", "notifications", "clipboard", "speed_test", "virtual_display");

    static boolean handles(String name) {
        return NAMES.contains(name);
    }

    private static JSONObject prop(String type, String desc) throws JSONException {
        return new JSONObject().put("type", type).put("description", desc);
    }

    private static JSONObject tool(String name, String desc, JSONObject props) throws JSONException {
        return new JSONObject().put("name", name).put("description", desc)
                .put("inputSchema", new JSONObject().put("type", "object").put("properties", props));
    }

    static void addTools(JSONArray t) throws JSONException {
        t.put(tool("virtual_display", "A separate screen of its own, like Maa's background display: an app (e.g. a game) runs there while "
                        + "the person keeps using the real screen. Needs Shizuku. "
                        + "action create (width, height, dpi; default landscape at the real screen's size and dpi; also aims the tools at it), "
                        + "launch (package; restart:true closes the app first so it opens on the separate screen, which loses unsaved progress in it, so ask the person first), "
                        + "target (on:true aims screenshot, ocr, recognize, look, scripts, taps, swipes, touch_* and press_key at the separate screen; on:false back at the real screen), "
                        + "status, close (the app on it is closed or moved back), "
                        + "screen_off (turns the real screen's panel black while the phone stays awake, like MAA's 息屏: the game on the separate screen keeps running and takes touches; "
                        + "the person turns it back on by pressing the power key twice, or you call screen_on), screen_on. "
                        + "If the phone itself goes to sleep, the separate screen is woken again by itself (Android 16). "
                        + "While aimed there, get_ui_tree, tap_element, type_text and open_app are refused (they only reach the real screen). "
                        + "Some games show black or refuse to run on a separate screen; sound still plays from the phone.",
                new JSONObject()
                        .put("action", new JSONObject().put("type", "string")
                                .put("enum", new JSONArray().put("create").put("launch").put("target").put("status").put("close").put("screen_off").put("screen_on")))
                        .put("width", prop("integer", "create: width in px (default: the real screen's long side, i.e. landscape for games; for a portrait app give width 1080 and height 2392 or it is drawn sideways)"))
                        .put("height", prop("integer", "create: height in px (default: the real screen's short side)"))
                        .put("dpi", prop("integer", "create: density (default: the real screen's)"))
                        .put("fps", prop("number", "create: refresh rate to ask for (Android 14+), e.g. 10 to make the game draw fewer frames (less power and heat); fixed until the screen is made again"))
                        .put("package", prop("string", "launch: app package, e.g. com.hypergryph.endfield"))
                        .put("restart", prop("boolean", "launch: close the app first (default false)"))
                        .put("on", prop("boolean", "target: true = aim tools at the separate screen, false = the real screen"))));
        t.put(tool("speed_test", "Measure how fast text reading and a detection model run on this phone with each engine (cpu, xnnpack) "
                        + "and thread count, on the current screen. save:true keeps the fastest (or the one given) for scripts, look and ocr. "
                        + "Takes 10-60 s. Current setting: see the result.",
                new JSONObject()
                        .put("backend", new JSONObject().put("type", "string").put("enum", new JSONArray().put("cpu").put("xnnpack").put("both"))
                                .put("description", "engine to test (default both)"))
                        .put("threads", prop("integer", "threads (default auto)"))
                        .put("model", prop("string", "detect model to time (default the first one)"))
                        .put("ocr", prop("boolean", "also time text reading (default true)"))
                        .put("save", prop("boolean", "use the fastest tested setting from now on"))
                        .put("det_limits", prop("array", "line-finder sizes to compare, e.g. [0,1280,960] (0 = default)"))
                        .put("det_limit", prop("integer", "line-finder size to use from now on (0 = default)"))
                        .put("ocr_batch", prop("boolean", "read text lines in batches (true) or one by one (false) from now on"))));
        t.put(tool("look", "See the screen fast in one call: a small picture with boxes drawn, plus a list of what a detection model found "
                        + "(label, score, box, center to tap, and with tracking an id that stays the same across calls and a speed in px/s), "
                        + "and optionally the text on screen. Use it in place of screenshot + recognize when playing in real time. "
                        + "Turn live_capture on first for fresh frames.",
                new JSONObject()
                        .put("model", prop("string", "detect model name from model_list (optional)"))
                        .put("threshold", prop("number", "min score, default 0.3"))
                        .put("expected", prop("array", "only these labels or class indexes (optional)"))
                        .put("track", prop("boolean", "keep ids and speeds across calls (default true with a model)"))
                        .put("text", prop("boolean", "also read the text on screen (slower, default false)"))
                        .put("roi", prop("array", "[x,y,w,h] region to look at (default whole screen)"))
                        .put("image", prop("boolean", "include the picture (default true; false = list only, fastest)"))
                        .put("max_size", prop("integer", "longest side of the picture, default 720"))
                        .put("quality", prop("integer", "JPEG quality, default 60"))));
        t.put(tool("script_vars", "Read or set the numbers that running scripts share (Var recognition, SetVar action, Bar save_as). "
                        + "Use it to steer a running script from outside, e.g. set mode=2, or to read hp saved by a Bar node.",
                new JSONObject()
                        .put("set", new JSONObject().put("type", "object").put("description", "names and numbers to set, e.g. {\"mode\": 2}"))
                        .put("remove", prop("array", "names to remove"))));
        t.put(tool("record_frames", "Record screen frames on the phone (for example game frames to train an enemy detection model). "
                        + "action start {count (max 1000, default 200), interval_ms (min 100, default 500), max_size (default 960), name}; "
                        + "status; stop; preview {name} (a contact sheet of up to 16 frames; with from: consecutive frames from that index, "
                        + "count 1-16, cols, tile (width of each frame in px, default 360, up to 2400), crop [x,y,w,h] in fractions of the frame "
                        + "to zoom in, step to take every Nth frame); red_scan {name, from, to} (per frame: how many strong red pixels the "
                        + "middle of the picture has, and how many more than the frame before: finds the red flashes enemies show before an "
                        + "attack); export {name} (a .zip in the Download folder the person can send to you); list; delete {name}.",
                new JSONObject()
                        .put("action", new JSONObject().put("type", "string")
                                .put("enum", new JSONArray().put("start").put("status").put("stop").put("preview").put("red_scan").put("export").put("list").put("delete")))
                        .put("from", prop("integer", "preview / red_scan: first frame index"))
                        .put("to", prop("integer", "red_scan: last frame index"))
                        .put("cols", prop("integer", "preview: frames per row (default 4)"))
                        .put("tile", prop("integer", "preview: width of each frame in px (default 360)"))
                        .put("step", prop("integer", "preview: every Nth frame from 'from' (default 1)"))
                        .put("crop", prop("array", "preview: [x, y, w, h] as fractions of the frame, e.g. [0.25, 0.1, 0.5, 0.6]"))
                        .put("name", prop("string", "recording name (default: date and time)"))
                        .put("count", prop("integer", "frames to take"))
                        .put("interval_ms", prop("integer", "time between frames"))
                        .put("max_size", prop("integer", "longest side of each saved frame"))));
        t.put(tool("notifications", "Notifications that arrived since the app started (newest first): app, title, text, time. "
                        + "Only ones that came after the accessibility service started; earlier ones are not seen.",
                new JSONObject()
                        .put("limit", prop("integer", "how many, default 20, max 100"))
                        .put("package", prop("string", "only this app's package (optional)"))));
        t.put(tool("clipboard", "Read or set the phone's clipboard. Reading uses Shizuku when connected (Android blocks apps from "
                        + "reading the clipboard in the background).",
                new JSONObject()
                        .put("set", prop("string", "text to put on the clipboard (omit to read)"))));
    }

    static JSONObject call(String name, JSONObject a, PhoneTools phone, ScriptManager scripts) throws Exception {
        if ("look".equals(name)) return look(a, phone, scripts);
        if ("script_vars".equals(name)) return vars(a);
        if ("record_frames".equals(name)) return record(a, phone, scripts);
        if ("notifications".equals(name)) return notifications(a);
        if ("clipboard".equals(name)) return clipboard(a, phone.service());
        if ("speed_test".equals(name)) return speedTest(a, scripts);
        if ("virtual_display".equals(name)) return virtualDisplay(a, phone);
        return McpServer.errorResult("unknown tool " + name);
    }

    private static JSONObject text(String s) throws JSONException {
        return new JSONObject().put("content", new JSONArray().put(new JSONObject().put("type", "text").put("text", s)));
    }

    // ================================================================ look

    private static final Map<String, Tracker> LOOK_TRACKERS = new HashMap<String, Tracker>();

    private static JSONObject look(JSONObject a, final PhoneTools phone, final ScriptManager scripts) throws Exception {
        long t0 = System.currentTimeMillis();
        final Img frame = scripts.screen();
        long tShot = System.currentTimeMillis() - t0;
        ScreenCapture cap = ScreenCapture.current;
        StringBuilder sb = new StringBuilder();
        sb.append(String.format(Locale.US, "frame %dx%d from %s in %d ms", frame.w, frame.h,
                cap != null && cap.isRunning() ? "live capture" : "a screenshot (turn live_capture on for speed)", tShot));
        List<Vision.Hit> hits = new ArrayList<Vision.Hit>();
        int[] roi = Pipeline.intArray(a.opt("roi"));
        String model = a.optString("model", "");
        if (!model.isEmpty()) {
            JSONObject p = new JSONObject().put("model", model).put("threshold", a.optDouble("threshold", 0.3));
            if (a.has("expected")) p.put("expected", a.get("expected"));
            if (roi != null) p.put("roi", new JSONArray().put(roi[0]).put(roi[1]).put(roi[2]).put(roi[3]));
            Pipeline.Run run = new Pipeline.Run(new Pipeline(new JSONObject()), fixedDevice(frame, scripts), "", 0, "look", null);
            long t1 = System.currentTimeMillis();
            Pipeline.Run.Result r = run.recognize("NeuralNetworkDetect", p, new HashMap<String, List<Vision.Hit>>(), 0);
            hits = r.all;
            long tNn = System.currentTimeMillis() - t1;
            if (a.optBoolean("track", true)) {
                Tracker tr;
                synchronized (LOOK_TRACKERS) {
                    tr = LOOK_TRACKERS.get(model);
                    if (tr == null) {
                        tr = new Tracker(3000);
                        LOOK_TRACKERS.put(model, tr);
                    }
                }
                tr.update(hits, System.currentTimeMillis());
            }
            sb.append(String.format(Locale.US, "\n%d object(s) found by %s in %d ms:", hits.size(), model, tNn));
            int i = 0;
            for (Vision.Hit h : hits) {
                if (i++ >= 40) {
                    sb.append("\n  ...");
                    break;
                }
                sb.append(String.format(Locale.US, "\n  %s %.2f center (%d,%d) box [%d,%d,%d,%d]", h.text, h.score, h.cx(), h.cy(), h.x, h.y, h.w, h.h));
                if (h.trackId > 0) sb.append(String.format(Locale.US, " id %d speed (%.0f,%.0f) px/s", h.trackId, h.vx, h.vy));
            }
        }
        if (a.optBoolean("text", false)) {
            int[] r = frame.clampRect(roi);
            long t2 = System.currentTimeMillis();
            Ocr ocr = scripts.ocr();
            List<Ocr.Text> texts = ocr.read(frame.crop(r));
            sb.append(String.format(Locale.US, "\n%d text line(s) in %d ms (finding lines %d ms, reading %d ms%s):", texts.size(),
                    System.currentTimeMillis() - t2, ocr.lastDetMs, ocr.lastRecMs, Ocr.batch ? ", batched" : ""));
            int i = 0;
            for (Ocr.Text tx : texts) {
                if (i++ >= 60) {
                    sb.append("\n  ...");
                    break;
                }
                sb.append(String.format(Locale.US, "\n  \"%s\" center (%d,%d)", tx.text, r[0] + tx.x + tx.w / 2, r[1] + tx.y + tx.h / 2));
            }
        }
        sb.append(String.format(Locale.US, "\ntotal %d ms", System.currentTimeMillis() - t0));
        if (!a.optBoolean("image", true)) return text(sb.toString());
        Bitmap b = PhoneTools.toBitmap(frame).copy(Bitmap.Config.ARGB_8888, true);
        Canvas c = new Canvas(b);
        Paint box = new Paint();
        box.setStyle(Paint.Style.STROKE);
        box.setStrokeWidth(Math.max(3, frame.w / 250f));
        Paint label = new Paint();
        label.setTextSize(Math.max(24, frame.w / 40f));
        label.setColor(Color.YELLOW);
        label.setShadowLayer(4, 0, 0, Color.BLACK);
        for (Vision.Hit h : hits) {
            box.setColor(Color.YELLOW);
            c.drawRect(h.x, h.y, h.x + h.w, h.y + h.h, box);
            c.drawText((h.text == null ? "" : h.text) + (h.trackId > 0 ? " #" + h.trackId : ""), h.x, Math.max(label.getTextSize(), h.y - 6), label);
        }
        int maxSize = Math.max(200, Math.min(2400, a.optInt("max_size", 720)));
        JSONObject shot = phone.encodeShot(b, new Point(frame.w, frame.h), maxSize, Math.max(10, Math.min(100, a.optInt("quality", 60))), sb.toString());
        return shot;
    }

    static Pipeline.Device fixedDevice(final Img frame, final ScriptManager scripts) {
        return new Pipeline.Device() {
            @Override
            public Img screen() {
                return frame;
            }

            @Override
            public Img template(String n) throws Exception {
                return scripts.template(n);
            }

            @Override
            public Ocr ocr() throws Exception {
                return scripts.ocr();
            }

            @Override
            public Nn model(String kind, String n) throws Exception {
                return scripts.model(kind, n);
            }

            @Override
            public List<Pipeline.Elem> elements() {
                return scripts.elements();
            }

            @Override
            public JSONObject callTool(String n, JSONObject args) {
                throw new UnsupportedOperationException();
            }
        };
    }

    // ================================================================ speed_test

    // ================================================================ separate screen

    private static void releaseFingers(PhoneTools phone) {
        try {
            phone.callTool("touch_up", new JSONObject().put("finger", "all"));
        } catch (Exception ignored) {
        }
    }

    private static JSONObject virtualDisplay(JSONObject a, PhoneTools phone) throws Exception {
        String action = a.optString("action", "status");
        VirtualScreen v = VirtualScreen.current;
        if ("create".equals(action)) {
            android.util.DisplayMetrics dm = phone.service().getResources().getDisplayMetrics();
            releaseFingers(phone);
            VirtualScreen.target = false;
            android.graphics.Point real = phone.screenSize();
            int longSide = Math.max(real.x, real.y), shortSide = Math.min(real.x, real.y);
            int w = a.optInt("width", longSide), h = a.optInt("height", shortSide), dpi = a.optInt("dpi", dm.densityDpi);
            w = w / 2 * 2;
            h = h / 2 * 2;
            float fps = (float) a.optDouble("fps", 0);
            VirtualScreen nv = VirtualScreen.create(w, h, dpi, fps);
            VirtualScreen.target = true;
            return text("made a separate screen (display " + nv.displayId + ", " + w + "x" + h + " at " + dpi + " dpi" + (VirtualScreen.lastNote.isEmpty() ? "" : ", " + VirtualScreen.lastNote) + "); the tools now aim at it. "
                    + "Next: virtual_display action:launch with the app's package. " + nv.status());
        }
        if ("status".equals(action)) return text(v == null ? "no separate screen (action create makes one)" : v.status());
        if (v == null || !v.isRunning()) return McpServer.errorResult("no separate screen yet; call virtual_display action:create first");
        if ("launch".equals(action)) {
            String pkg = a.optString("package", "").trim();
            if (pkg.isEmpty()) return McpServer.errorResult("give package");
            long before = v.frameCount();
            String r = v.launch(pkg, a.optBoolean("restart", false));
            if (r == null || r.startsWith("error")) return McpServer.errorResult(String.valueOf(r));
            long drew = 0;
            for (int i = 0; i < 20 && drew < 3; i++) { Thread.sleep(150); drew = v.frameCount() - before; }
            String note;
            if (drew >= 3) note = "it is drawing on the separate screen; screenshot to see it.";
            else if (r.contains("top-most instance") || r.contains("brought to the front"))
                note = "the app was already open on the real screen and stayed there (it allows only one window). "
                        + "Close it on the real screen first, or use restart:true to move it (this closes the app and loses unsaved progress, so ask the person first).";
            else note = "nothing new drawn on the separate screen yet; wait a moment and screenshot. If it stays black, the app may have opened on the real screen.";
            return text(r + "\n" + note
                    + "\n" + v.status());
        }
        if ("target".equals(action)) {
            boolean on = a.optBoolean("on", true);
            if (on != VirtualScreen.target) releaseFingers(phone);
            VirtualScreen.target = on;
            PhoneService.log(on ? "AI 改看獨立螢幕" : "AI 改看實體螢幕");
            return text(on ? "tools now aim at the separate screen (display " + v.displayId + ")" : "tools now aim at the real screen");
        }
        if ("screen_off".equals(action) || "screen_on".equals(action)) {
            String r = ShizukuBridge.vdPanel("screen_on".equals(action) ? 1 : 0);
            if (r == null || r.startsWith("error")) return McpServer.errorResult(String.valueOf(r));
            PhoneService.log("screen_off".equals(action) ? "實體螢幕已關（背景螢幕繼續跑）" : "實體螢幕已亮回");
            return text(r);
        }
        if ("close".equals(action)) {
            releaseFingers(phone);
            v.close();
            return text("closed the separate screen; tools aim at the real screen again");
        }
        return McpServer.errorResult("unknown action " + action + " (create, launch, target, status, close, screen_off, screen_on)");
    }

    private static JSONObject speedTest(JSONObject a, ScriptManager scripts) throws Exception {
        String which = a.optString("backend", "both");
        int threads = a.optInt("threads", 0);
        List<String> backends = "both".equals(which) ? Arrays.asList("cpu", "xnnpack") : Arrays.asList(which);
        Img frame = scripts.screen();
        String model = a.optString("model", "");
        if (model.isEmpty()) {
            List<String> ms = scripts.modelNames("detect");
            if (!ms.isEmpty()) model = ms.get(0);
        }
        byte[] modelBytes = null;
        if (!model.isEmpty()) {
            File f = scripts.modelFile("detect", model);
            if (f.exists()) {
                modelBytes = new byte[(int) f.length()];
                java.io.DataInputStream in = new java.io.DataInputStream(new FileInputStream(f));
                try {
                    in.readFully(modelBytes);
                } finally {
                    in.close();
                }
            }
        }
        boolean doOcr = a.optBoolean("ocr", true);
        byte[] det = doOcr ? scripts.assetBytes("ocr/det.onnx") : null, rec = doOcr ? scripts.assetBytes("ocr/rec.onnx") : null;
        int[] top = new int[]{0, 0, frame.w, Math.min(frame.h, 1000)};
        Img part = frame.crop(top);
        StringBuilder sb = new StringBuilder("screen " + frame.w + "x" + frame.h + ", " + Runtime.getRuntime().availableProcessors()
                + " cores; current setting: " + Accel.describe());
        String best = null;
        long bestScore = Long.MAX_VALUE;
        for (String b : backends) {
            sb.append("\n").append(b).append(", ").append(threads > 0 ? threads : Accel.autoThreads()).append(" threads:");
            long score = 0;
            try {
                if (modelBytes != null) {
                    long t0 = System.currentTimeMillis();
                    Nn n = new Nn("detect", modelBytes, b, threads);
                    long load = System.currentTimeMillis() - t0;
                    try {
                        n.detect(frame, 0.3f, 0.45f);
                        long t1 = System.currentTimeMillis();
                        for (int i = 0; i < 5; i++) n.detect(frame, 0.3f, 0.45f);
                        long per = (System.currentTimeMillis() - t1) / 5;
                        score += per * 10;
                        sb.append(String.format(Locale.US, " %s detect %d ms per screen (load %d ms);", model, per, load));
                    } finally {
                        n.close();
                    }
                }
                if (doOcr) {
                    long t0 = System.currentTimeMillis();
                    Ocr o = new Ocr(det, rec, b, threads);
                    long load = System.currentTimeMillis() - t0;
                    try {
                        o.read(part);
                        boolean was = Ocr.batch;
                        Ocr.batch = !was;
                        long tb = System.currentTimeMillis();
                        o.read(part);
                        long other = System.currentTimeMillis() - tb;
                        Ocr.batch = was;
                        long t1 = System.currentTimeMillis();
                        List<Ocr.Text> r = o.read(part);
                        long full = System.currentTimeMillis() - t1;
                        sb.append(String.format(Locale.US, " text %s %d ms vs %s %d ms (det %d ms);", was ? "batched" : "line by line", full,
                                was ? "line by line" : "batched", other, o.lastDetMs));
                        JSONArray lims = a.optJSONArray("det_limits");
                        if (lims != null) {
                            int keep = Ocr.detLimit;
                            for (int li = 0; li < lims.length(); li++) {
                                Ocr.detLimit = lims.optInt(li);
                                long tl = System.currentTimeMillis();
                                List<Ocr.Text> rl = o.read(part);
                                StringBuilder words = new StringBuilder();
                                for (Ocr.Text tx : rl) if (words.length() < 60) words.append(tx.text).append('|');
                                sb.append(String.format(Locale.US, " [det_limit %d: %d ms, det %d ms, %d lines: %s]", Ocr.detLimit,
                                        System.currentTimeMillis() - tl, o.lastDetMs, rl.size(), words));
                            }
                            Ocr.detLimit = keep;
                        }
                        long t2 = System.currentTimeMillis();
                        for (int i = 0; i < 3; i++) o.readLine(part.crop(new int[]{0, 0, Math.min(part.w, 600), Math.min(part.h, 60)}));
                        long line = (System.currentTimeMillis() - t2) / 3;
                        score += full;
                        sb.append(String.format(Locale.US, " text: top %d px with %d lines %d ms, one line %d ms (load %d ms)", part.h, r.size(), full, line, load));
                    } finally {
                        o.close();
                    }
                }
                if (score < bestScore) {
                    bestScore = score;
                    best = b;
                }
            } catch (Throwable e) {
                sb.append(" failed: ").append(e.getClass().getSimpleName()).append(": ").append(e.getMessage());
            }
        }
        if (a.has("det_limit")) {
            Ocr.detLimit = a.getInt("det_limit");
            Prefs.get(scripts.context()).edit().putInt("det_limit", Ocr.detLimit).apply();
            sb.append("\nline finder limit now ").append(Ocr.detLimit == 0 ? "default" : Ocr.detLimit + " px");
        }
        if (a.has("ocr_batch")) {
            Ocr.batch = a.getBoolean("ocr_batch");
            Prefs.get(scripts.context()).edit().putBoolean("ocr_batch", Ocr.batch).apply();
            sb.append("\ntext reading now ").append(Ocr.batch ? "batched" : "line by line");
        }
        if (a.optBoolean("save", false) && best != null) {
            Accel.backend = best;
            Accel.threads = threads;
            Prefs.get(scripts.context()).edit().putString("nn_backend", best).putInt("nn_threads", threads).apply();
            scripts.resetEngines();
            PhoneService.log("模型執行方式改為 " + Accel.describe());
            sb.append("\nsaved: ").append(Accel.describe());
        }
        return text(sb.toString());
    }

    // ================================================================ script_vars

    private static JSONObject vars(JSONObject a) throws Exception {
        JSONObject set = a.optJSONObject("set");
        if (set != null) {
            JSONArray names = set.names();
            if (names != null) for (int i = 0; i < names.length(); i++) {
                String n = names.getString(i);
                Pipeline.VARS.put(n, set.getDouble(n));
            }
        }
        JSONArray rm = a.optJSONArray("remove");
        if (rm != null) for (int i = 0; i < rm.length(); i++) Pipeline.VARS.remove(rm.optString(i));
        if (Pipeline.VARS.isEmpty()) return text("no shared numbers yet");
        StringBuilder sb = new StringBuilder();
        List<String> keys = new ArrayList<String>(Pipeline.VARS.keySet());
        java.util.Collections.sort(keys);
        for (String k : keys) sb.append(k).append(" = ").append(Pipeline.VARS.get(k)).append('\n');
        return text(sb.toString().trim());
    }

    // ================================================================ record_frames

    private static volatile Thread recThread;
    private static volatile String recName = "", recState = "idle";
    private static volatile int recDone, recWanted;

    private static File framesRoot(Context c) {
        File d = new File(c.getFilesDir(), "frames");
        d.mkdirs();
        return d;
    }

    private static String cleanName(String n) {
        n = n.replaceAll("[^A-Za-z0-9_\\-]", "_");
        if (n.isEmpty() || n.length() > 60) throw new IllegalArgumentException("name: 1-60 letters, digits, _ or -");
        return n;
    }

    private static JSONObject record(JSONObject a, PhoneTools phone, final ScriptManager scripts) throws Exception {
        final Context ctx = phone.service();
        String action = a.optString("action", "status");
        File root = framesRoot(ctx);
        if ("start".equals(action)) {
            if (recThread != null && recThread.isAlive()) return McpServer.errorResult("already recording " + recName + "; stop it first");
            final String name = cleanName(a.optString("name", new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(new Date())));
            final File dir = new File(root, name);
            dir.mkdirs();
            final int count = Math.max(1, Math.min(1000, a.optInt("count", 200)));
            final long interval = Math.max(100, a.optLong("interval_ms", 500));
            final int maxSize = Math.max(160, Math.min(2400, a.optInt("max_size", 960)));
            final int start = existing(dir);
            recName = name;
            recDone = 0;
            recWanted = count;
            recState = "recording";
            PhoneService.log("開始錄畫面：" + name + "（" + count + " 張，每 " + interval + " ms）");
            recThread = new Thread(new Runnable() {
                @Override
                public void run() {
                    try {
                        for (int i = 0; i < count; i++) {
                            long t = System.currentTimeMillis();
                            if (Thread.interrupted()) throw new InterruptedException();
                            Img f = scripts.screen();
                            Bitmap b = PhoneTools.toBitmap(f);
                            float s = Math.min(1f, (float) maxSize / Math.max(b.getWidth(), b.getHeight()));
                            if (s < 1f) {
                                Bitmap sm = Bitmap.createScaledBitmap(b, Math.round(b.getWidth() * s), Math.round(b.getHeight() * s), true);
                                b.recycle();
                                b = sm;
                            }
                            FileOutputStream out = new FileOutputStream(new File(dir, String.format(Locale.US, "%05d.jpg", start + i)));
                            b.compress(Bitmap.CompressFormat.JPEG, 90, out);
                            out.close();
                            b.recycle();
                            // when the frame was taken, for map_locate action trace (speed, jump timing)
                            try {
                                java.io.FileWriter tw = new java.io.FileWriter(new File(dir, "times.txt"), true);
                                tw.write(String.format(Locale.US, "%05d %d\n", start + i, t));
                                tw.close();
                            } catch (Exception ignored) {
                            }
                            recDone = i + 1;
                            long left = interval - (System.currentTimeMillis() - t);
                            if (left > 0) Thread.sleep(left);
                        }
                        recState = "finished";
                    } catch (InterruptedException e) {
                        recState = "stopped";
                    } catch (Throwable e) {
                        recState = "failed: " + e.getMessage();
                    }
                    PhoneService.log("錄畫面結束：" + name + "，" + recDone + " 張（" + recState + "）");
                }
            }, "record-frames");
            recThread.start();
            return text("recording " + name + ": " + count + " frames every " + interval + " ms (about "
                    + (count * interval / 1000) + " s). Check with action status.");
        }
        if ("stop".equals(action)) {
            Thread t = recThread;
            if (t == null || !t.isAlive()) return text("not recording");
            t.interrupt();
            t.join(3000);
            return text("stopped " + recName + " after " + recDone + " frames");
        }
        if ("status".equals(action)) {
            return text(recName.isEmpty() ? "nothing recorded since the app started" : recName + ": " + recState + ", " + recDone + "/" + recWanted + " frames");
        }
        if ("list".equals(action)) {
            String[] l = root.list();
            if (l == null || l.length == 0) return text("no recordings");
            Arrays.sort(l);
            StringBuilder sb = new StringBuilder();
            for (String n : l) {
                File d = new File(root, n);
                long size = 0;
                File[] fs = d.listFiles();
                int nj = 0;
                if (fs != null) for (File f : fs) {
                    size += f.length();
                    if (f.getName().endsWith(".jpg")) nj++;
                }
                sb.append(n).append("  ").append(nj).append(" frames, ").append(size / 1024).append(" KB\n");
            }
            return text(sb.toString().trim());
        }
        String name = cleanName(a.optString("name", recName));
        File dir = new File(root, name);
        File[] all = dir.listFiles();
        if (all == null || all.length == 0) return McpServer.errorResult("no recording named " + name);
        File[] files = jpgs(dir);
        if ("delete".equals(action)) {
            files = all;
            if (recThread != null && recThread.isAlive() && name.equals(recName)) return McpServer.errorResult("stop the recording first");
            for (File f : files) f.delete();
            dir.delete();
            PhoneService.log("刪除錄影畫面：" + name);
            return text("deleted " + name + " (" + files.length + " frames)");
        }
        if (files.length == 0) return McpServer.errorResult("recording " + name + " has no frames");
        if ("red_scan".equals(action)) {
            int from = Math.max(0, a.optInt("from", 0)), to = Math.min(files.length - 1, a.optInt("to", files.length - 1));
            StringBuilder sb = new StringBuilder(name + " red pixels (frame:count:+rise), middle of the picture:\n");
            int prev = -1;
            java.util.ArrayList<int[]> rises = new java.util.ArrayList<int[]>();
            for (int i = from; i <= to; i++) {
                android.graphics.BitmapFactory.Options o = new android.graphics.BitmapFactory.Options();
                o.inSampleSize = 2;
                Bitmap b = android.graphics.BitmapFactory.decodeFile(files[i].getPath(), o);
                if (b == null) continue;
                int w = b.getWidth(), h = b.getHeight();
                int[] px = new int[w * h];
                b.getPixels(px, 0, w, 0, 0, w, h);
                b.recycle();
                int cnt = 0;
                for (int y = (int) (h * 0.12); y < (int) (h * 0.88); y++)
                    for (int x = (int) (w * 0.12); x < (int) (w * 0.76); x++) {
                        if (x < w * 0.30 && y < h * 0.52) continue;        // objective text and HUD on the left
                        int q = px[y * w + x], r = (q >> 16) & 255, g = (q >> 8) & 255, bb = q & 255;
                        if (r > 190 && g < 80 && bb < 80 && r - Math.max(g, bb) > 130) cnt++;
                    }
                int rise = prev < 0 ? 0 : cnt - prev;
                prev = cnt;
                sb.append(i).append(':').append(cnt);
                if (rise > 0) sb.append(":+").append(rise);
                sb.append(' ');
                rises.add(new int[]{i, cnt, rise});
            }
            java.util.Collections.sort(rises, new java.util.Comparator<int[]>() {
                public int compare(int[] x, int[] y) { return y[2] - x[2]; }
            });
            sb.append("\nbiggest rises: ");
            for (int i = 0; i < Math.min(25, rises.size()); i++) sb.append(rises.get(i)[0]).append("(+").append(rises.get(i)[2]).append(") ");
            return text(sb.toString());
        }
        if ("preview".equals(action)) {
            boolean run = a.has("from");
            int from = Math.max(0, Math.min(files.length - 1, a.optInt("from", 0)));
            int step = Math.max(1, a.optInt("step", 1));
            int n = run ? Math.max(1, Math.min(16, Math.min(a.optInt("count", 16), (files.length - from + step - 1) / step)))
                    : Math.min(16, files.length);
            int cols = Math.max(1, Math.min(n, a.optInt("cols", 4))), rows = (n + cols - 1) / cols;
            org.json.JSONArray cr = a.optJSONArray("crop");
            if (cr == null && a.has("crop")) {   // also take "0.2,0.1,0.5,0.6" or "[0.2,0.1,0.5,0.6]" as text
                String cs = String.valueOf(a.opt("crop")).replace("[", "").replace("]", "").trim();
                String[] parts = cs.split("[,\\s]+");
                if (parts.length == 4) {
                    cr = new org.json.JSONArray();
                    try {
                        for (String q : parts) cr.put(Double.parseDouble(q));
                    } catch (Exception e) {
                        cr = null;
                    }
                }
            }
            double[] crop = cr != null && cr.length() == 4
                    ? new double[]{cr.optDouble(0), cr.optDouble(1), cr.optDouble(2), cr.optDouble(3)} : new double[]{0, 0, 1, 1};
            Bitmap first = android.graphics.BitmapFactory.decodeFile(files[0].getPath());
            int fw0 = first.getWidth(), fh0 = first.getHeight();
            first.recycle();
            int cw = Math.max(80, Math.min(2400, a.optInt("tile", 360)));
            int ch = (int) Math.round((double) cw * (crop[3] * fh0) / (crop[2] * fw0));
            Bitmap sheet = Bitmap.createBitmap(cw * cols, ch * rows, Bitmap.Config.ARGB_8888);
            Canvas c = new Canvas(sheet);
            Paint p = new Paint();
            p.setColor(Color.YELLOW);
            p.setTextSize(28);
            p.setShadowLayer(4, 0, 0, Color.BLACK);
            for (int i = 0; i < n; i++) {
                int idx = run ? from + i * step : (int) ((long) i * (files.length - 1) / Math.max(1, n - 1));
                if (idx >= files.length) break;
                Bitmap b = android.graphics.BitmapFactory.decodeFile(files[idx].getPath());
                if (b == null) continue;
                if (cr != null) {
                    int x0 = (int) (crop[0] * b.getWidth()), y0 = (int) (crop[1] * b.getHeight());
                    int ww = Math.max(1, Math.min(b.getWidth() - x0, (int) (crop[2] * b.getWidth())));
                    int hh = Math.max(1, Math.min(b.getHeight() - y0, (int) (crop[3] * b.getHeight())));
                    Bitmap cb = Bitmap.createBitmap(b, x0, y0, ww, hh);
                    b.recycle();
                    b = cb;
                }
                Bitmap sm = Bitmap.createScaledBitmap(b, cw, ch, true);
                b.recycle();
                c.drawBitmap(sm, (i % cols) * cw, (i / cols) * ch, null);
                c.drawText(files[idx].getName(), (i % cols) * cw + 8, (i / cols) * ch + 34, p);
                sm.recycle();
            }
            return phone.encodeShot(sheet, new Point(sheet.getWidth(), sheet.getHeight()), 2400, 75,
                    name + ": " + files.length + " frames; showing " + n + (run ? " from frame " + from + (step > 1 ? " every " + step : "")
                            : " spread across the recording"));
        }
        if ("export".equals(action)) {
            String zipName = "phone-mcp-frames-" + name + ".zip";
            OutputStream os;
            Uri uri = null;
            if (Build.VERSION.SDK_INT >= 29) {
                ContentValues v = new ContentValues();
                v.put(MediaStore.Downloads.DISPLAY_NAME, zipName);
                v.put(MediaStore.Downloads.MIME_TYPE, "application/zip");
                uri = ctx.getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v);
                if (uri == null) return McpServer.errorResult("could not create the file in Download");
                os = ctx.getContentResolver().openOutputStream(uri);
            } else {
                return McpServer.errorResult("export needs Android 10 or newer");
            }
            long total = 0;
            ZipOutputStream z = new ZipOutputStream(os);
            byte[] buf = new byte[65536];
            for (File f : files) {
                z.putNextEntry(new ZipEntry(name + "/" + f.getName()));
                FileInputStream in = new FileInputStream(f);
                int k;
                while ((k = in.read(buf)) > 0) {
                    z.write(buf, 0, k);
                    total += k;
                }
                in.close();
                z.closeEntry();
            }
            z.close();
            PhoneService.log("匯出錄影畫面：Download/" + zipName);
            return text("saved Download/" + zipName + " (" + files.length + " frames, " + total / 1024 + " KB). "
                    + "The person can attach it in the chat so you can label and train with it.");
        }
        return McpServer.errorResult("unknown action " + action);
    }

    private static int existing(File dir) {
        return jpgs(dir).length;
    }

    /** The frames of a recording, in order (times.txt and trace.txt sit beside them). */
    static File[] jpgs(File dir) {
        File[] l = dir.listFiles(new java.io.FileFilter() {
            @Override
            public boolean accept(File f) {
                return f.getName().endsWith(".jpg");
            }
        });
        if (l == null) return new File[0];
        Arrays.sort(l);
        return l;
    }

    static File framesDir(Context c, String name) {
        return new File(framesRoot(c), cleanName(name));
    }

    // ================================================================ notifications

    private static final ArrayDeque<String[]> NOTES = new ArrayDeque<String[]>(); // {time, package, title, text}

    static void onNotification(Context self, AccessibilityEvent e) {
        try {
            CharSequence pkg = e.getPackageName();
            if (pkg == null || self.getPackageName().contentEquals(pkg)) return;
            String title = "", body = "";
            if (e.getParcelableData() instanceof Notification) {
                Notification n = (Notification) e.getParcelableData();
                Bundle x = n.extras;
                if (x != null) {
                    CharSequence t = x.getCharSequence(Notification.EXTRA_TITLE);
                    CharSequence b = x.getCharSequence(Notification.EXTRA_BIG_TEXT);
                    if (b == null) b = x.getCharSequence(Notification.EXTRA_TEXT);
                    title = t == null ? "" : t.toString();
                    body = b == null ? "" : b.toString();
                }
            } else {
                title = "(toast)";
            }
            if (body.isEmpty() && e.getText() != null && !e.getText().isEmpty()) {
                StringBuilder sb = new StringBuilder();
                for (CharSequence cs : e.getText()) sb.append(cs).append(' ');
                body = sb.toString().trim();
            }
            if (title.isEmpty() && body.isEmpty()) return;
            if (body.length() > 500) body = body.substring(0, 500) + "…";
            String time = new SimpleDateFormat("MM-dd HH:mm:ss", Locale.US).format(new Date());
            synchronized (NOTES) {
                NOTES.addFirst(new String[]{time, pkg.toString(), title, body});
                while (NOTES.size() > 100) NOTES.removeLast();
            }
        } catch (Throwable ignored) {
        }
    }

    private static JSONObject notifications(JSONObject a) throws Exception {
        int limit = Math.max(1, Math.min(100, a.optInt("limit", 20)));
        String only = a.optString("package", "");
        StringBuilder sb = new StringBuilder();
        int n = 0;
        synchronized (NOTES) {
            for (String[] s : NOTES) {
                if (!only.isEmpty() && !only.equals(s[1])) continue;
                if (n++ >= limit) break;
                sb.append(s[0]).append("  ").append(s[1]).append("  ").append(s[2]).append(s[3].isEmpty() ? "" : ": " + s[3]).append('\n');
            }
        }
        return text(n == 0 ? "no notifications seen since the accessibility service started" : sb.toString().trim());
    }

    // ================================================================ clipboard

    private static JSONObject clipboard(JSONObject a, final Context ctx) throws Exception {
        if (a.has("set")) {
            final String s = a.getString("set");
            final CountDownLatch done = new CountDownLatch(1);
            new Handler(Looper.getMainLooper()).post(new Runnable() {
                @Override
                public void run() {
                    try {
                        ClipboardManager cm = (ClipboardManager) ctx.getSystemService(Context.CLIPBOARD_SERVICE);
                        cm.setPrimaryClip(ClipData.newPlainText("phone-mcp", s));
                    } finally {
                        done.countDown();
                    }
                }
            });
            done.await();
            PhoneService.log("設定剪貼簿（" + s.length() + " 字）");
            return text("clipboard set (" + s.length() + " characters)");
        }
        String shellErr = "";
        if (ShizukuBridge.ready()) {
            String r = ShizukuBridge.clipboard();
            if (r != null && !r.startsWith("error")) return text("clipboard: " + r);
            shellErr = " (Shizuku: " + r + ")";
        }
        final AtomicReference<String> got = new AtomicReference<String>();
        final CountDownLatch done = new CountDownLatch(1);
        new Handler(Looper.getMainLooper()).post(new Runnable() {
            @Override
            public void run() {
                try {
                    ClipboardManager cm = (ClipboardManager) ctx.getSystemService(Context.CLIPBOARD_SERVICE);
                    ClipData d = cm.getPrimaryClip();
                    if (d != null && d.getItemCount() > 0) {
                        CharSequence t = d.getItemAt(0).coerceToText(ctx);
                        got.set(t == null ? "" : t.toString());
                    }
                } catch (Throwable ignored) {
                } finally {
                    done.countDown();
                }
            }
        });
        done.await();
        if (got.get() == null) return McpServer.errorResult("Android didn't let this app read the clipboard"
                + (ShizukuBridge.ready() ? shellErr : " (connect Shizuku to read it)"));
        return text("clipboard: " + got.get());
    }
}
