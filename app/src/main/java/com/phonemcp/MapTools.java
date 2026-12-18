package com.phonemcp;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.BitmapRegionDecoder;
import android.graphics.Rect;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Random;

/**
 * map_locate / map_goto: where the player is on the 明日方舟：终末地 zone maps (from the minimap), and walking to a map
 * point by itself. Zone maps are MaaEnd's public base images (AGPL-3, github.com/MaaEnd/MaaEnd), shipped in assets/maps.
 * Steering needs no camera calibration: the joystick angle that walks toward the target is learned from the player
 * arrow on the minimap (character facing = camera facing + joystick angle).
 * Stuck escape follows BetterGI's TrapEscaper (GPL-3): back + jump, then left, then right, a bit longer each time.
 */
final class MapTools {
    private MapTools() {
    }

    static boolean handles(String n) {
        return "map_locate".equals(n) || "map_goto".equals(n) || "map_route".equals(n);
    }

    private static JSONObject prop(String type, String desc) throws org.json.JSONException {
        return new JSONObject().put("type", type).put("description", desc);
    }

    static void addTools(JSONArray t) throws org.json.JSONException {
        t.put(new JSONObject().put("name", "map_locate").put("description",
                "明日方舟：终末地: where the player is on the zone map, from the round minimap (map pixels of MaaEnd's zone base images; "
                        + "zones: ValleyIV 四號谷地, Wuling 武陵, and small dungeon maps). Also the facing of the player arrow and the camera heading (MaaEnd's orientation model), both 0 = map north/up, clockwise. "
                        + "action locate (default) | calibrate (find the minimap on this screen once, with the game showing the world and the minimap; saved) "
                        + "| trace {name, every, redo} (where the player was in every frame of a record_frames recording, with frame times: replays the person's own walk or measures a run or jump; runs in the background, call again for the result) "
                        + "| zones (list, with sizes) | reset (forget tracking). The first call loads the maps (several seconds). "
                        + "Fails in menus, the big map, cutscenes and factory (工業) view.")
                .put("inputSchema", new JSONObject().put("type", "object").put("properties", new JSONObject()
                        .put("action", new JSONObject().put("type", "string").put("enum", new JSONArray().put("locate").put("calibrate").put("trace").put("zones").put("reset")))
                        .put("name", prop("string", "trace: the record_frames recording"))
                        .put("every", prop("integer", "trace: list every Nth located frame (default 1)"))
                        .put("redo", prop("boolean", "trace: trace again even if done before"))
                        .put("zone", prop("string", "only search this zone (default: keep tracking, else all)"))
                        .put("global", prop("boolean", "search the whole map instead of near the last position"))
                        .put("minimap", prop("array", "set the minimap circle yourself [centre x, centre y, radius] in screen pixels")))));
        t.put(new JSONObject().put("name", "map_goto").put("description",
                "明日方舟：终末地: walk to a map point (map_locate coordinates) by itself, on the phone: holds the joystick toward the target, "
                        + "relocates several times a second, learns the joystick angle from the player arrow, and when stuck jumps and backs off "
                        + "left/right (gives up after 3 failed escapes). With the navmesh data downloaded (map_route), it first plans a route around "
                        + "walls, railings and height changes (MaaEnd's planner) and re-plans when stuck or off the route. Optional path of waypoints. "
                        + "Uses follow_marker's joystick/jump settings. "
                        + "action run (wait, max 120 s) | start (background) | status | stop "
                        + "| jump_test (measure a jump on the phone in one call: runs toward heading or x,y for run_ms, presses jump, keeps going after_ms, "
                        + "and lists the position ~10 times a second with times, take-off point, farthest point and whether the player fell (lost minimap / respawn)).")
                .put("inputSchema", new JSONObject().put("type", "object").put("properties", new JSONObject()
                        .put("action", new JSONObject().put("type", "string").put("enum", new JSONArray().put("run").put("start").put("status").put("stop")))
                        .put("x", prop("number", "target map x"))
                        .put("y", prop("number", "target map y"))
                        .put("path", prop("array", "waypoints [[x,y],...] walked in order (x,y is added as the last one if given). [x,y,1] = jump to reach it (over water, a gap, onto a mushroom cap): "
                                + "the point before it is the take-off spot, reached within 1.5 px, and the player is let stop there first (no sliding off a cap); it presses jump once the stick has pointed there for jump_delay_ms and the point is within jump_at; a 4th number sets jump_at for that point. No back-off escapes next to a jump"))
                        .put("jump_at", prop("number", "jump when the landing point is this close, map px (default 6)"))
                        .put("jump_delay_ms", prop("integer", "turn toward the landing point this long before jumping (default 100)"))
                        .put("zone", prop("string", "zone name (default: the one map_locate tracks)"))
                        .put("tolerance", prop("number", "arrived within this many map pixels (default 3; middle waypoints use 2x)"))
                        .put("walk_near", prop("number", "push the joystick half way (walk) within this distance of the last point (default 6)"))
                        .put("jump_when_stuck", prop("boolean", "jump while escaping (default true)"))
                        .put("route", new JSONObject().put("type", "string").put("enum", new JSONArray().put("auto").put("navmesh").put("straight"))
                                .put("description", "auto (default): plan with the navmesh when its data is downloaded and no path is given; navmesh: require it; straight: old straight lines"))
                        .put("timeout_s", prop("integer", "give up after this many seconds (default 60)"))
                        .put("heading", prop("number", "jump_test: run this way, map degrees (0 = north/up, 90 = east)"))
                        .put("run_ms", prop("integer", "jump_test: run this long before pressing jump (default 800; 0 = standing jump)"))
                        .put("after_ms", prop("integer", "jump_test: keep the stick pushed this long after the jump (default 1200)"))
                        .put("watch_ms", prop("integer", "jump_test: keep watching after letting go, to see a landing or a fall (default 1500)")))));
        t.put(new JSONObject().put("name", "map_route").put("description",
                "明日方舟：终末地 route planning data and preview (MaaEnd's navmesh planner, runs on the phone). "
                        + "action data (status) | download (one time, ~136 MB from MaaEnd-AI on GitHub; Wi-Fi) | delete | "
                        + "plan (from x0,y0 or the current position to x,y in zone; returns the route points, length, drops) | stop (free the planner's memory).")
                .put("inputSchema", new JSONObject().put("type", "object").put("properties", new JSONObject()
                        .put("action", new JSONObject().put("type", "string").put("enum", new JSONArray().put("data").put("download").put("delete").put("plan").put("stop")))
                        .put("zone", prop("string", "map_locate zone (ValleyIV, Wuling, ...); default: the tracked one"))
                        .put("x0", prop("number", "start x (default: current position)"))
                        .put("y0", prop("number", "start y"))
                        .put("x", prop("number", "goal x"))
                        .put("y", prop("number", "goal y"))
                        .put("avoid", prop("array", "areas to avoid [[x,y,r],...]")))));
    }

    // ------------------------------------------------------------------ zones & locator

    private static volatile MapLocator loc;
    private static final java.util.HashMap<String, String> zoneFiles = new java.util.HashMap<String, String>();
    private static final java.util.HashMap<String, BitmapRegionDecoder> regions = new java.util.HashMap<String, BitmapRegionDecoder>();
    private static volatile CameraOrientation ori;
    private static volatile String oriError;

    /** Camera heading from the minimap (MaaEnd's orientation model), or null when it can't run. */
    static synchronized CameraOrientation.Heading camHeading(Context c, MapLocator l, MapLocator.Result r, Img f, double prior) {
        if (r == null || !r.found || oriError != null) return null;
        try {
            if (ori == null) {
                InputStream in = c.getAssets().open("maps/polar_with_ref.onnx");
                java.io.ByteArrayOutputStream o = new java.io.ByteArrayOutputStream();
                try {
                    byte[] buf = new byte[65536];
                    int n;
                    while ((n = in.read(buf)) > 0) o.write(buf, 0, n);
                } finally {
                    in.close();
                }
                ori = new CameraOrientation(o.toByteArray(), "cpu", 2);
            }
            MapLocator.Zone z = null;
            for (MapLocator.Zone q : l.zones) if (q.name.equals(r.zone)) z = q;
            String file = zoneFiles.get(r.zone);
            if (z == null || file == null) return null;
            BitmapRegionDecoder dec = regions.get(r.zone);
            if (dec == null) {
                InputStream in = c.getAssets().open(file);
                try {
                    dec = BitmapRegionDecoder.newInstance(in, false);
                } finally {
                    in.close();
                }
                regions.put(r.zone, dec);
            }
            int pad = (int) Math.ceil(56 * z.scale) + 3;
            int x0 = Math.max(0, (int) Math.floor(r.x) - pad), y0 = Math.max(0, (int) Math.floor(r.y) - pad);
            int x1 = Math.min(z.w, (int) Math.ceil(r.x) + pad), y1 = Math.min(z.h, (int) Math.ceil(r.y) + pad);
            if (x1 <= x0 || y1 <= y0) return null;
            BitmapFactory.Options op = new BitmapFactory.Options();
            op.inPreferredConfig = Bitmap.Config.ARGB_8888;
            op.inPremultiplied = false;
            Bitmap bm = dec.decodeRegion(new Rect(x0, y0, x1, y1), op);
            int aw = bm.getWidth(), ah = bm.getHeight();
            int[] px = new int[aw * ah];
            bm.getPixels(px, 0, aw, 0, 0, aw, ah);
            bm.recycle();
            return ori.predict(f.px, f.w, f.h, l.roi, px, aw, ah, r.x - x0, r.y - y0, z.scale, prior);
        } catch (Throwable t) {
            oriError = String.valueOf(t);
            return null;
        }
    }

    static synchronized MapLocator locator(Context c, Img screen) throws Exception {
        if (loc != null) return loc;
        MapLocator.Roi roi;
        String saved = Prefs.get(c).getString("map_roi", "");
        if (!saved.isEmpty()) {
            JSONArray a = new JSONArray(saved);
            roi = new MapLocator.Roi((float) a.getDouble(0), (float) a.getDouble(1), (float) a.getDouble(2));
        } else roi = MapLocator.phoneGuess(screen.w, screen.h);
        MapLocator l = new MapLocator(roi);
        JSONArray zs = new JSONArray(readAsset(c, "maps/zones.json"));
        for (int i = 0; i < zs.length(); i++) {
            JSONObject z = zs.getJSONObject(i);
            InputStream in = c.getAssets().open(z.getString("file"));
            Bitmap b;
            try {
                b = BitmapFactory.decodeStream(in);
            } finally {
                in.close();
            }
            int[] px = new int[b.getWidth() * b.getHeight()];
            b.getPixels(px, 0, b.getWidth(), 0, 0, b.getWidth(), b.getHeight());
            int w = b.getWidth(), h = b.getHeight();
            b.recycle();
            l.zones.add(MapLocator.buildZone(z.getString("name"), (float) z.optDouble("scale", 1), w, h, px));
            zoneFiles.put(z.getString("name"), z.getString("file"));
        }
        loc = l;
        return l;
    }

    static String readAsset(Context c, String name) throws Exception {
        InputStream in = c.getAssets().open(name);
        try {
            java.io.ByteArrayOutputStream o = new java.io.ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) o.write(buf, 0, n);
            return o.toString("UTF-8");
        } finally {
            in.close();
        }
    }

    private static JSONObject text(String s) throws Exception {
        return new JSONObject().put("content", new JSONArray().put(new JSONObject().put("type", "text").put("text", s)));
    }

    static String describe(MapLocator l, MapLocator.Result r, Img f) {
        double hd = MapLocator.arrowHeading(f.px, f.w, f.h, l.roi, 220);
        return r + (Double.isNaN(hd) ? "; arrow not seen" : String.format(Locale.US, "; facing %.0f°", hd));
    }

    static JSONObject call(String name, JSONObject a, ScriptTools backend) throws Exception {
        PhoneService svc = PhoneService.instance;
        if (svc == null) return McpServer.errorResult("accessibility service is off");
        if ("map_goto".equals(name)) return goTo(svc, a, backend);
        if ("map_route".equals(name)) return route(svc, a);
        String act = a.optString("action", "locate");
        Img f = svc.scripts.screen();
        long t0 = System.currentTimeMillis();
        boolean fresh = loc == null;
        MapLocator l = locator(svc, f);
        String load = fresh ? String.format(Locale.US, "(maps loaded in %d ms) ", System.currentTimeMillis() - t0) : "";
        JSONArray mm = a.optJSONArray("minimap");
        if (mm != null && mm.length() == 3) {
            l.roi = new MapLocator.Roi((float) mm.getDouble(0), (float) mm.getDouble(1), (float) mm.getDouble(2));
            l.reset();
            Prefs.get(svc).edit().putString("map_roi", mm.toString()).apply();
        }
        if ("zones".equals(act)) {
            StringBuilder sb = new StringBuilder(load);
            for (MapLocator.Zone z : l.zones) sb.append(z.name).append(' ').append(z.w).append('x').append(z.h).append(" scale ").append(z.scale).append('\n');
            sb.append(String.format(Locale.US, "minimap circle (%.1f, %.1f) r %.1f", l.roi.cx, l.roi.cy, l.roi.r));
            return text(sb.toString());
        }
        if ("reset".equals(act)) {
            l.reset();
            return text("tracking reset");
        }
        if ("trace".equals(act)) return trace(svc, l, a);
        String zone = a.optString("zone", "");
        if ("calibrate".equals(act)) {
            MapLocator.Result r;
            synchronized (l) {
                r = l.calibrate(f.px, f.w, f.h, zone.isEmpty() ? null : zone);
            }
            if (r != null && r.found)
                Prefs.get(svc).edit().putString("map_roi", new JSONArray().put(l.roi.cx).put(l.roi.cy).put(l.roi.r).toString()).apply();
            return text(load + (r == null ? "no zone maps" : (r.found ? "calibrated, saved. " : "not found; nothing saved. ") + describe(l, r, f)));
        }
        MapLocator.Result r;
        String auto = "";
        synchronized (l) {
            r = l.locate(f.px, f.w, f.h, zone.isEmpty() ? null : zone, a.optBoolean("global", false), System.currentTimeMillis());
            // never calibrated on this phone: the minimap may sit further in (a camera cut-out shifts it), so find it once
            if (!r.found && Prefs.get(svc).getString("map_roi", "").isEmpty()) {
                MapLocator.Result c = l.calibrate(f.px, f.w, f.h, zone.isEmpty() ? null : zone);
                if (c != null && c.found) {
                    Prefs.get(svc).edit().putString("map_roi", new JSONArray().put(l.roi.cx).put(l.roi.cy).put(l.roi.r).toString()).apply();
                    r = c;
                    auto = "(minimap found and saved) ";
                }
            }
        }
        CameraOrientation.Heading ch = camHeading(svc, l, r, f, Double.NaN);
        String cam = ch != null ? "; " + ch : (r.found && oriError != null ? "; camera heading unavailable: " + oriError : "");
        return text(load + auto + describe(l, r, f) + cam);
    }

    // ------------------------------------------------------------------ trace a recording

    private static volatile Thread traceThread;
    private static volatile String traceName = "", traceState = "";

    /** Where the player was in each frame of a record_frames recording (the person's own walk, a jump test). */
    static JSONObject trace(final PhoneService svc, final MapLocator live, JSONObject a) throws Exception {
        final String name = a.optString("name", "");
        if (name.isEmpty()) return McpServer.errorResult("give name: a record_frames recording");
        final File dir = MoreTools.framesDir(svc, name);
        final File out = new File(dir, "trace.txt");
        Thread t = traceThread;
        if (t != null && t.isAlive()) return text("tracing " + traceName + ": " + traceState + " (call again later)");
        if (out.exists() && !a.optBoolean("redo", false)) {
            String all = new String(readFile(out), "UTF-8");
            int every = Math.max(1, a.optInt("every", 1));
            if (every == 1) return text(all);
            StringBuilder sb = new StringBuilder();
            int k = 0;
            for (String line : all.split("\n")) {
                if (line.isEmpty() || !Character.isDigit(line.charAt(0))) sb.append(line).append('\n');
                else if (k++ % every == 0) sb.append(line).append('\n');
            }
            return text(sb.toString());
        }
        final File[] frames = MoreTools.jpgs(dir);
        if (frames.length == 0) return McpServer.errorResult("no recording named " + name);
        final java.util.HashMap<String, Long> times = new java.util.HashMap<String, Long>();
        File tf = new File(dir, "times.txt");
        if (tf.exists()) for (String line : new String(readFile(tf), "UTF-8").split("\n")) {
            String[] q = line.trim().split(" ");
            if (q.length == 2) try {
                times.put(q[0], Long.parseLong(q[1]));
            } catch (NumberFormatException ignored) {
            }
        }
        final String zone = a.optString("zone", "");
        final long interval = a.optLong("interval_ms", 500);
        android.util.DisplayMetrics dm = new android.util.DisplayMetrics();
        ((android.view.WindowManager) svc.getSystemService(Context.WINDOW_SERVICE)).getDefaultDisplay().getRealMetrics(dm);
        final int sw = Math.max(dm.widthPixels, dm.heightPixels), sh = Math.min(dm.widthPixels, dm.heightPixels);
        traceName = name;
        traceState = "0/" + frames.length;
        traceThread = new Thread(new Runnable() {
            @Override
            public void run() {
                StringBuilder sb = new StringBuilder();
                int found = 0, lostFrom = -1;
                long t0 = -1;
                try {
                    MapLocator.Roi ro = new MapLocator.Roi(live.roi.cx, live.roi.cy, live.roi.r);
                    ro.refR = live.roi.refR;
                    ro.border = live.roi.border;
                    ro.centerR = live.roi.centerR;
                    MapLocator l = new MapLocator(ro);
                    l.zones.addAll(live.zones);
                    boolean global = true;
                    for (int i = 0; i < frames.length; i++) {
                        String idx = frames[i].getName().replace(".jpg", "");
                        Long tm = times.get(idx);
                        long tms = tm != null ? tm : i * interval;
                        if (t0 < 0) t0 = tms;
                        Bitmap b = BitmapFactory.decodeFile(frames[i].getPath());
                        if (b == null) continue;
                        // frames are saved small; the minimap circle is in real screen pixels
                        int fw = b.getWidth() > b.getHeight() ? sw : sh, fh = b.getWidth() > b.getHeight() ? sh : sw;
                        Bitmap big = b.getWidth() == fw ? b : Bitmap.createScaledBitmap(b, fw, fh, true);
                        if (big != b) b.recycle();
                        int[] px = new int[fw * fh];
                        big.getPixels(px, 0, fw, 0, 0, fw, fh);
                        big.recycle();
                        MapLocator.Result r = l.locate(px, fw, fh, zone.isEmpty() ? null : zone, global, tms);
                        if (r.found) {
                            if (lostFrom >= 0) sb.append(String.format(Locale.US, "# frames %d-%d not found (menu, map, loading, cutscene or blur)\n", lostFrom, i - 1));
                            lostFrom = -1;
                            double hd = MapLocator.arrowHeading(px, fw, fh, l.roi, 220);
                            sb.append(String.format(Locale.US, "%s %.2f %.2f %.2f %s %.2f\n", idx, (tms - t0) / 1000.0, r.x, r.y,
                                    Double.isNaN(hd) ? "-" : String.format(Locale.US, "%.0f", hd), r.score));
                            found++;
                            global = false;
                        } else {
                            if (lostFrom < 0) lostFrom = i;
                            if (lostFrom >= 0 && i - lostFrom >= 3) global = true; // came back somewhere else (teleport, fell and respawned)
                        }
                        traceState = (i + 1) + "/" + frames.length + " frames, " + found + " found";
                    }
                    if (lostFrom >= 0) sb.append(String.format(Locale.US, "# frames %d-%d not found\n", lostFrom, frames.length - 1));
                    String head = String.format(Locale.US, "trace of %s: %d frames, %d located%s. columns: frame, seconds, map x, map y, arrow facing (deg, 0 = north), score\n",
                            name, frames.length, found, times.isEmpty() ? " (no frame times saved; seconds assume " + interval + " ms apart)" : "");
                    java.io.FileOutputStream fo = new java.io.FileOutputStream(out);
                    fo.write((head + sb).getBytes("UTF-8"));
                    fo.close();
                    traceState = "done: " + found + "/" + frames.length + " located";
                } catch (Throwable e) {
                    traceState = "failed: " + e;
                }
            }
        }, "map-trace");
        traceThread.start();
        return text("tracing " + name + " (" + frames.length + " frames) in the background; call map_locate action trace with the same name again for the result");
    }

    static byte[] readFile(File f) throws Exception {
        java.io.FileInputStream in = new java.io.FileInputStream(f);
        try {
            java.io.ByteArrayOutputStream o = new java.io.ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) o.write(buf, 0, n);
            return o.toByteArray();
        } finally {
            in.close();
        }
    }

    // ------------------------------------------------------------------ walking

    private static volatile boolean running, stopFlag;
    private static volatile String last = "not run yet";

    static JSONObject goTo(final PhoneService svc, JSONObject a, final ScriptTools b) throws Exception {
        String act = a.optString("action", "run");
        if ("status".equals(act)) return text((running ? "running. " : "") + last);
        if ("stop".equals(act)) {
            stopFlag = true;
            return text(running ? "stopping" : "not running");
        }
        if ("jump_test".equals(act)) {
            if (running) return McpServer.errorResult("map_goto is running; stop it first");
            running = true;
            stopFlag = false;
            try {
                Walk w = new Walk();
                w.nav = NavTools.cfg(svc);
                w.zone = a.optString("zone", "");
                w.pts = new ArrayList<double[]>();
                last = w.jumpTest(svc, b, a);
            } catch (Throwable e) {
                last = "error: " + e;
            } finally {
                running = false;
            }
            return text(last);
        }
        final List<double[]> pts = new ArrayList<double[]>();
        JSONArray p = a.optJSONArray("path");
        if (p != null) for (int i = 0; i < p.length(); i++) {
            JSONArray q = p.getJSONArray(i);
            // [x, y] or [x, y, 1] = jump to reach this point (a gap, water, a mushroom cap), optional 4th: jump when this close (map px)
            if (q.length() >= 3 && q.optDouble(2, 0) > 0)
                pts.add(new double[]{q.getDouble(0), q.getDouble(1), 1, q.optDouble(3, a.optDouble("jump_at", 6))});
            else pts.add(new double[]{q.getDouble(0), q.getDouble(1)});
        }
        if (a.has("x") && a.has("y")) pts.add(new double[]{a.getDouble("x"), a.getDouble("y")});
        if (pts.isEmpty()) return McpServer.errorResult("give x and y, or path");
        if (running) return McpServer.errorResult("already running; stop it first");
        final Walk w = new Walk();
        w.nav = NavTools.cfg(svc);
        w.pts = pts;
        w.zone = a.optString("zone", "");
        w.tol = a.optDouble("tolerance", 3);
        w.walkNear = a.optDouble("walk_near", 6);
        w.jumpStuck = a.optBoolean("jump_when_stuck", true);
        w.jumpDelay = Math.max(0, a.optLong("jump_delay_ms", 100));
        String rt = a.optString("route", "auto");
        boolean dataOk = NavMesh.ready(svc);
        if ("navmesh".equals(rt) && !dataOk) return McpServer.errorResult("navmesh data not downloaded (map_route action download)");
        w.useNav = !"straight".equals(rt) && dataOk && (p == null || "navmesh".equals(rt));
        final int timeout = Math.max(5, a.optInt("timeout_s", 60));
        running = true;
        stopFlag = false;
        if ("start".equals(act)) {
            new Thread(new Runnable() {
                @Override
                public void run() {
                    try {
                        last = w.run(svc, b, timeout);
                    } catch (Throwable e) {
                        last = "error: " + e;
                    } finally {
                        running = false;
                    }
                }
            }, "map-goto").start();
            return text("started (map_goto status / stop)");
        }
        try {
            last = w.run(svc, b, Math.min(120, timeout));
        } catch (Throwable e) {
            last = "error: " + e;
        } finally {
            running = false;
        }
        return text(last);
    }

    static JSONObject route(PhoneService svc, JSONObject a) throws Exception {
        String act = a.optString("action", "data");
        if ("data".equals(act)) return text(NavMesh.status(svc));
        if ("download".equals(act)) return text(NavMesh.startDownload(svc));
        if ("delete".equals(act)) {
            NavMesh.deleteData(svc);
            return text("navmesh data deleted");
        }
        if ("stop".equals(act)) {
            NavMesh.stop();
            return text("planner stopped");
        }
        if (!a.has("x") || !a.has("y")) return McpServer.errorResult("give x and y");
        String zone = a.optString("zone", "");
        double sx, sy;
        if (a.has("x0") && a.has("y0")) {
            sx = a.getDouble("x0");
            sy = a.getDouble("y0");
            if (zone.isEmpty()) return McpServer.errorResult("give zone with x0,y0");
        } else {
            Img f = svc.scripts.screen();
            MapLocator l = locator(svc, f);
            MapLocator.Result r;
            synchronized (l) {
                r = l.locate(f.px, f.w, f.h, zone.isEmpty() ? null : zone, false, System.currentTimeMillis());
            }
            if (!r.found) return McpServer.errorResult("current position not found (minimap); give x0,y0 and zone");
            sx = r.x;
            sy = r.y;
            zone = r.zone;
        }
        String nz = NavMesh.navZone(zone);
        if (nz == null) return McpServer.errorResult("no navmesh for zone " + zone);
        ArrayList<double[]> discs = new ArrayList<double[]>();
        JSONArray av = a.optJSONArray("avoid");
        if (av != null) for (int i = 0; i < av.length(); i++) {
            JSONArray q = av.getJSONArray(i);
            discs.add(new double[]{q.getDouble(0), q.getDouble(1), q.optDouble(2, 3)});
        }
        JSONObject plan = NavMesh.plan(svc, nz, sx, sy, a.getDouble("x"), a.getDouble("y"), discs);
        if (!plan.optBoolean("ok")) return text(String.format(Locale.US, "no route from (%.1f,%.1f) in %s: %s", sx, sy, zone, plan.optString("error")));
        StringBuilder sb = new StringBuilder(String.format(Locale.US, "route in %s from (%.1f,%.1f): %.0f px, planned in %s ms. waypoints [x,y,height,clearance,drop]:\n",
                zone, sx, sy, plan.optDouble("length"), plan.opt("ms")));
        for (double[] q : NavMesh.waypoints(plan))
            sb.append(String.format(Locale.US, "[%.1f,%.1f,%.1f,%.1f%s] ", q[0], q[1], q[2], q[3], q[4] > 0 ? ",drop" : ""));
        return text(sb.toString().trim());
    }

    static double norm(double d) {
        d %= 360;
        if (d > 180) d -= 360;
        if (d < -180) d += 360;
        return d;
    }

    static final class Walk {
        NavTools.Cfg nav;
        List<double[]> pts;
        String zone;
        double tol, walkNear;
        long jumpDelay = 100;
        boolean jumpStuck;
        boolean useNav;
        boolean planned;
        int replans;
        double[] goal;
        final ArrayList<double[]> discs = new ArrayList<double[]>();
        ArrayList<double[]> wp; // navmesh waypoints {x, y, h, clearance, drop}
        double[] prevPt;

        int[] held;
        double stickAngle;
        long stickSince;
        final Random rnd = new Random();

        void stick(ScriptTools b, double angleDeg, double power) throws Exception {
            double r = nav.radius * Math.max(0, Math.min(1, power));
            int nx = nav.joystick[0] + (int) Math.round(Math.sin(Math.toRadians(angleDeg)) * r);
            int ny = nav.joystick[1] - (int) Math.round(Math.cos(Math.toRadians(angleDeg)) * r);
            if (held == null) {
                b.callTool("touch_down", new JSONObject().put("finger", "map").put("x", nav.joystick[0]).put("y", nav.joystick[1]));
                held = new int[]{nav.joystick[0], nav.joystick[1]};
            }
            if (Math.abs(norm(angleDeg - stickAngle)) > 12) stickSince = System.currentTimeMillis();
            stickAngle = angleDeg;
            if (Math.abs(nx - held[0]) + Math.abs(ny - held[1]) < 6) return;
            b.callTool("touch_move", new JSONObject().put("finger", "map").put("x", nx).put("y", ny).put("duration_ms", 30));
            held = new int[]{nx, ny};
        }

        void release(ScriptTools b) {
            if (held == null) return;
            try {
                b.callTool("touch_up", new JSONObject().put("finger", "map"));
            } catch (Exception ignored) {
            }
            held = null;
        }

        void jump(ScriptTools b) throws Exception {
            if (nav.jump != null && nav.jump.length == 2)
                b.callTool("tap", new JSONObject().put("x", nav.jump[0]).put("y", nav.jump[1]));
        }

        boolean sleep(long ms) throws InterruptedException {
            long end = System.currentTimeMillis() + ms;
            while (System.currentTimeMillis() < end) {
                if (stopFlag) return false;
                Thread.sleep(20);
            }
            return true;
        }

        String run(PhoneService svc, ScriptTools b, int timeoutS) throws Exception {
            long start = System.currentTimeMillis(), end = start + timeoutS * 1000L;
            Img f0 = svc.scripts.screen();
            MapLocator l = locator(svc, f0);
            StringBuilder log = new StringBuilder();
            if (Prefs.get(svc).getString("map_roi", "").isEmpty()) synchronized (l) {
                MapLocator.Result c = l.calibrate(f0.px, f0.w, f0.h, zone.isEmpty() ? null : zone);
                if (c != null && c.found) {
                    Prefs.get(svc).edit().putString("map_roi", new JSONArray().put(l.roi.cx).put(l.roi.cy).put(l.roi.r).toString()).apply();
                    log.append("minimap found and saved; ");
                }
            }
            Presence.setAiStatus("working", "地圖導航中");
            int idx = 0, frames = 0, lostFrames = 0, escapes = 0, failedEscapes = 0, jumpedFor = -1, segIdx = -1;
            long segStart = 0;
            boolean needReplan = false;
            double camYaw = Double.NaN;
            int camModelFrames = 0;
            double[] pos = null;
            ArrayList<double[]> hist = new ArrayList<double[]>(); // t, x, y
            double escapeStartDist = -1;
            double randOff = 0;
            try {
                while (!stopFlag) {
                    long now = System.currentTimeMillis();
                    if (now > end) return done(log, "timeout after " + timeoutS + " s", pos, idx, frames);
                    Img f = svc.scripts.screen();
                    frames++;
                    MapLocator.Result r;
                    synchronized (l) {
                        r = l.locate(f.px, f.w, f.h, zone.isEmpty() ? null : zone, false, now);
                    }
                    if (!r.found) {
                        lostFrames++;
                        if (lostFrames == 6) release(b); // stop walking blind
                        if (lostFrames > 30) return done(log, "lost the position (minimap not matched: menu, cutscene or other zone?)", pos, idx, frames);
                        if (!sleep(80)) break;
                        continue;
                    }
                    lostFrames = 0;
                    pos = new double[]{r.x, r.y};
                    if (useNav && (!planned || needReplan)) {
                        release(b);
                        if (goal == null) goal = pts.get(pts.size() - 1);
                        String nz = NavMesh.navZone(r.zone);
                        if (nz == null) {
                            useNav = false;
                            log.append("no navmesh for zone ").append(r.zone).append(", straight lines; ");
                        } else {
                            Presence.setAiStatus("working", "規劃路線中");
                            JSONObject plan = NavMesh.plan(svc, nz, r.x, r.y, goal[0], goal[1], discs);
                            Presence.setAiStatus("working", "地圖導航中");
                            if (plan.optBoolean("ok")) {
                                wp = NavMesh.waypoints(plan);
                                pts = new ArrayList<double[]>();
                                for (double[] q : wp) pts.add(new double[]{q[0], q[1]});
                                if (pts.isEmpty()) pts.add(goal);
                                idx = 0;
                                prevPt = new double[]{r.x, r.y};
                                log.append(String.format(Locale.US, "%s route %.0f px, %d points, %s ms; ", planned ? "re-planned" : "planned",
                                        plan.optDouble("length"), pts.size(), plan.opt("ms")));
                            } else {
                                log.append("route planning failed: ").append(plan.optString("error")).append(planned ? "; " : ", straight line; ");
                                if (!planned) {
                                    wp = null;
                                    pts = new ArrayList<double[]>();
                                    pts.add(goal);
                                    idx = 0;
                                } else if (failedEscapes >= 2) {
                                    release(b);
                                    return done(log, "stuck and no other route", pos, idx, frames);
                                }
                            }
                            planned = true;
                            needReplan = false;
                            hist.clear();
                            continue;
                        }
                    }
                    hist.add(new double[]{now, r.x, r.y});
                    while (hist.size() > 2 && now - hist.get(0)[0] > 4000) hist.remove(0);

                    double[] tgt = pts.get(idx);
                    boolean lastPt = idx == pts.size() - 1;
                    boolean jumpPt = tgt.length >= 4 && tgt[2] > 0;
                    // the next point is a jump too: stop on this one precisely (a small cap), not 2x tolerance away
                    boolean nextJump = !lastPt && pts.get(idx + 1).length >= 4 && pts.get(idx + 1)[2] > 0;
                    double dx = tgt[0] - r.x, dy = tgt[1] - r.y, dist = Math.hypot(dx, dy);
                    double ptTol = lastPt ? tol : 2 * tol;
                    if (wp != null && !lastPt && idx < wp.size()) ptTol = Math.max(1.5, Math.min(2 * tol, wp.get(idx)[3] + 0.5));
                    if (jumpPt || nextJump) ptTol = Math.min(ptTol, 1.5);
                    if (segIdx != idx) {
                        segIdx = idx;
                        segStart = now;
                    }
                    // jump once the stick has pointed at the landing spot for a moment (the character has turned), and it is in reach
                    if (jumpPt && jumpedFor != idx && dist <= tgt[3] && now - segStart >= jumpDelay) {
                        jumpedFor = idx;
                        jump(b);
                        log.append(String.format(Locale.US, "jumped toward point %d from (%.1f,%.1f), %.1f px away at %.1f s; ", idx + 1, r.x, r.y, dist, (now - start) / 1000.0));
                        hist.clear();
                    }
                    if (dist <= ptTol && nextJump && !settled(svc, b, l, tgt, ptTol)) {
                        // slid past the take-off spot (momentum, landing on a small cap): walk back slowly before jumping
                        hist.clear();
                        continue;
                    }
                    if (dist <= ptTol) {
                        log.append(String.format(Locale.US, "reached point %d (%.0f,%.0f) at %.1f s; ", idx + 1, tgt[0], tgt[1], (now - start) / 1000.0));
                        if (lastPt) {
                            release(b);
                            return done(log, "arrived", pos, idx + 1, frames);
                        }
                        prevPt = tgt;
                        idx++;
                        hist.clear();
                        failedEscapes = 0;
                        continue;
                    }
                    // drifted off the planned route (pushed, fell, wrong side of a railing): plan again from here
                    if (wp != null && replans < 12 && prevPt != null) {
                        double clr = idx < wp.size() ? wp.get(idx)[3] : 1.5;
                        double off = NavMesh.offTrack(r.x, r.y, prevPt, pts, idx);
                        if (off > Math.max(5, 3 * clr)) {
                            log.append(String.format(Locale.US, "off the route by %.0f px at (%.0f,%.0f); ", off, r.x, r.y));
                            replans++;
                            needReplan = true;
                            continue;
                        }
                    }
                    double bearing = Math.toDegrees(Math.atan2(dx, -dy));
                    double facing = MapLocator.arrowHeading(f.px, f.w, f.h, l.roi, 220);
                    // camera heading straight from the minimap (MaaEnd's model), every 3rd frame
                    boolean modelYaw = false;
                    if (frames % 3 == 1 || Double.isNaN(camYaw)) {
                        CameraOrientation.Heading ch = camHeading(svc, l, r, f, camYaw);
                        if (ch != null && !Double.isNaN(ch.deg) && ch.confidence >= 0.4) {
                            camYaw = Double.isNaN(camYaw) ? ch.deg : norm(camYaw + 0.6 * norm(ch.deg - camYaw));
                            modelYaw = true;
                            if (++camModelFrames == 1) log.append(String.format(Locale.US, "camera heading %.0f° from the minimap (%d ms); ", ch.deg, ch.ms));
                        }
                    }
                    // fallback: learn the camera facing once the joystick has pointed the same way for a moment
                    if (camModelFrames == 0 && !modelYaw && held != null && !Double.isNaN(facing) && now - stickSince > 350) {
                        double est = norm(facing - stickAngle);
                        camYaw = Double.isNaN(camYaw) ? est : norm(camYaw + 0.5 * norm(est - camYaw));
                    }
                    double ang = Double.isNaN(camYaw) ? 0 : norm(bearing - camYaw);
                    double power = lastPt && dist < walkNear && !jumpPt ? 0.5 : 1;
                    if (nextJump && dist < 3) power = dist < 1.5 ? 0.3 : 0.5; // line up on the take-off spot
                    stick(b, ang + randOff, power);
                    if (now - stickSince > 1500) randOff *= 0.5;

                    // stuck: moved under 2 map px in the last 2.5 s while pushing
                    double[] old = null;
                    for (double[] h : hist) if (now - h[0] >= 2500) old = h;
                    if (old != null && Math.hypot(r.x - old[1], r.y - old[2]) < 2 && (jumpPt || nextJump)) {
                        // backing off or side-stepping on a cap or a ledge drops the player in the water: stop instead
                        release(b);
                        return done(log, "stuck next to a jump (no escape moves there)", pos, idx, frames);
                    }
                    if (old != null && Math.hypot(r.x - old[1], r.y - old[2]) < 2) {
                        if (escapeStartDist >= 0 && dist > escapeStartDist - 3) failedEscapes++;
                        else failedEscapes = 0;
                        if (failedEscapes >= 3) {
                            release(b);
                            return done(log, "stuck: 3 escapes did not help", pos, idx, frames);
                        }
                        if (wp != null && replans < 12 && failedEscapes >= 1) {
                            // the escape did not help: block this spot and route around it
                            discs.add(new double[]{r.x + Math.sin(Math.toRadians(bearing)) * 1.5, r.y - Math.cos(Math.toRadians(bearing)) * 1.5, 2.5});
                            replans++;
                            needReplan = true;
                            log.append(String.format(Locale.US, "blocked near (%.0f,%.0f), re-planning around it; ", r.x, r.y));
                            escapeStartDist = dist;
                            if (!escape(b, ang, 0)) break;
                            hist.clear();
                            continue;
                        }
                        escapes++;
                        escapeStartDist = dist;
                        log.append(String.format(Locale.US, "stuck at (%.0f,%.0f), escape %d; ", r.x, r.y, escapes));
                        if (!escape(b, ang, failedEscapes)) break;
                        // add 30-45° to the next tries so they don't repeat the same blocked line
                        randOff = norm(randOff + (rnd.nextBoolean() ? 1 : -1) * (30 + rnd.nextInt(16)));
                        hist.clear();
                        continue;
                    }
                    if (!sleep(60)) break;
                }
                return done(log, "stopped", pos, idx, frames);
            } finally {
                release(b);
                Presence.setAiStatus("done", "地圖導航結束");
            }
        }

        /** One jump, measured on the phone: no network delay between the stick, the jump and the positions. */
        String jumpTest(PhoneService svc, ScriptTools b, JSONObject a) throws Exception {
            long runMs = Math.max(0, Math.min(5000, a.optLong("run_ms", 800)));
            long afterMs = Math.max(0, Math.min(5000, a.optLong("after_ms", 1200)));
            long watchMs = Math.max(0, Math.min(6000, a.optLong("watch_ms", 1500)));
            Img f0 = svc.scripts.screen();
            MapLocator l = locator(svc, f0);
            MapLocator.Result r0;
            synchronized (l) {
                r0 = l.locate(f0.px, f0.w, f0.h, zone.isEmpty() ? null : zone, false, System.currentTimeMillis());
            }
            if (!r0.found) return "start position not found (minimap); the game must show the world";
            double bearing;
            if (a.has("x") && a.has("y")) bearing = Math.toDegrees(Math.atan2(a.getDouble("x") - r0.x, -(a.getDouble("y") - r0.y)));
            else if (a.has("heading")) bearing = a.getDouble("heading");
            else return "give heading (map degrees) or x,y";
            double cam = Double.NaN;
            for (int i = 0; i < 4 && Double.isNaN(cam); i++) {
                Img f = i == 0 ? f0 : svc.scripts.screen();
                CameraOrientation.Heading ch = camHeading(svc, l, r0, f, Double.NaN);
                if (ch != null && !Double.isNaN(ch.deg) && ch.confidence >= 0.4) cam = ch.deg;
            }
            if (Double.isNaN(cam)) return "camera heading not found from the minimap; try again";
            double ang = norm(bearing - cam);
            Presence.setAiStatus("working", "量跳躍");
            ArrayList<double[]> s = new ArrayList<double[]>(); // t ms, found, x, y, facing
            long t0 = System.currentTimeMillis(), jumpT = -1;
            double[] take = null;
            boolean pushing = true;
            try {
                stick(b, ang, 1);
                while (!stopFlag) {
                    long t = System.currentTimeMillis() - t0;
                    if (t > runMs + afterMs + watchMs) break;
                    if (jumpT < 0 && t >= runMs) {
                        jump(b);
                        jumpT = System.currentTimeMillis() - t0;
                    }
                    if (pushing && t >= runMs + afterMs) {
                        release(b);
                        pushing = false;
                    }
                    Img f = svc.scripts.screen();
                    long tf = System.currentTimeMillis() - t0;
                    MapLocator.Result r;
                    synchronized (l) {
                        r = l.locate(f.px, f.w, f.h, zone.isEmpty() ? null : zone, false, System.currentTimeMillis());
                    }
                    double hd = r.found ? MapLocator.arrowHeading(f.px, f.w, f.h, l.roi, 220) : Double.NaN;
                    s.add(new double[]{tf, r.found ? 1 : 0, r.x, r.y, hd});
                    if (jumpT >= 0 && take == null && r.found) take = new double[]{r.x, r.y};
                    sleep(30);
                }
            } finally {
                release(b);
                Presence.setAiStatus("done", "量跳躍結束");
            }
            // farthest along the run direction from the start, and where it ended
            double ux = Math.sin(Math.toRadians(bearing)), uy = -Math.cos(Math.toRadians(bearing));
            double best = -1e9;
            double[] far = null, lastPos = null;
            int lost = 0, lostAfterJump = 0;
            StringBuilder rows = new StringBuilder();
            for (double[] q : s) {
                if (q[1] < 1) {
                    lost++;
                    if (jumpT >= 0 && q[0] >= jumpT) lostAfterJump++;
                    rows.append(String.format(Locale.US, "%.2f -\n", q[0] / 1000.0));
                    continue;
                }
                double along = (q[2] - r0.x) * ux + (q[3] - r0.y) * uy;
                if (along > best) {
                    best = along;
                    far = new double[]{q[2], q[3], q[0]};
                }
                lastPos = new double[]{q[2], q[3]};
                rows.append(String.format(Locale.US, "%.2f %.2f %.2f %s\n", q[0] / 1000.0, q[2], q[3], Double.isNaN(q[4]) ? "-" : String.format(Locale.US, "%.0f", q[4])));
            }
            boolean fell = lostAfterJump >= 4 || (far != null && lastPos != null && Math.hypot(lastPos[0] - far[0], lastPos[1] - far[1]) > 8);
            StringBuilder out = new StringBuilder(String.format(Locale.US,
                    "jump test: start (%.1f,%.1f), run %.0f° (camera %.0f°), run %d ms, jump pressed at %.2f s, %d samples (%d without the minimap). ",
                    r0.x, r0.y, ((bearing % 360) + 360) % 360, cam, runMs, jumpT / 1000.0, s.size(), lost));
            if (take != null) out.append(String.format(Locale.US, "take-off (%.1f,%.1f), %.1f px from the start. ", take[0], take[1], Math.hypot(take[0] - r0.x, take[1] - r0.y)));
            if (far != null && take != null) out.append(String.format(Locale.US, "farthest (%.1f,%.1f) at %.2f s: %.1f px past the take-off. ", far[0], far[1], far[2] / 1000.0,
                    (far[0] - take[0]) * ux + (far[1] - take[1]) * uy));
            if (lastPos != null) out.append(String.format(Locale.US, "last seen (%.1f,%.1f). ", lastPos[0], lastPos[1]));
            out.append(fell ? "LOOKS LIKE A FALL (water / respawn). " : "landed. ");
            out.append("\ncolumns: seconds, map x, map y, arrow facing\n").append(rows);
            return out.toString();
        }

        /** At a take-off spot: let go of the stick, wait until the player stops (landing, sliding), and say whether it is still on the spot. */
        boolean settled(PhoneService svc, ScriptTools b, MapLocator l, double[] tgt, double tol) throws Exception {
            release(b);
            double[] prev = null;
            long until = System.currentTimeMillis() + 1200;
            while (System.currentTimeMillis() < until && !stopFlag) {
                Img f = svc.scripts.screen();
                MapLocator.Result r;
                synchronized (l) {
                    r = l.locate(f.px, f.w, f.h, zone.isEmpty() ? null : zone, false, System.currentTimeMillis());
                }
                if (r.found) {
                    if (prev != null && Math.hypot(r.x - prev[0], r.y - prev[1]) < 0.12) return Math.hypot(r.x - tgt[0], r.y - tgt[1]) <= tol;
                    prev = new double[]{r.x, r.y};
                }
                if (!sleep(60)) return false;
            }
            return prev != null && Math.hypot(prev[0] - tgt[0], prev[1] - tgt[1]) <= tol;
        }

        /** BetterGI-style: back off with a jump, then sideways left, then right; longer on later tries. */
        boolean escape(ScriptTools b, double forward, int n) throws Exception {
            long k = 1 + n;
            stick(b, forward + 180, 1);
            if (jumpStuck) {
                if (!sleep(120)) return false;
                jump(b);
            }
            if (!sleep(380 * k)) return false;
            stick(b, forward - 90, 1);
            if (jumpStuck) jump(b);
            if (!sleep(700 * k)) return false;
            stick(b, forward + 90, 1);
            if (!sleep(700 * k)) return false;
            stick(b, forward, 1);
            if (jumpStuck) {
                if (!sleep(150)) return false;
                jump(b);
            }
            return true;
        }

        String done(StringBuilder log, String why, double[] pos, int reached, int frames) {
            return why + (pos == null ? "" : String.format(Locale.US, " at (%.1f, %.1f)", pos[0], pos[1]))
                    + String.format(Locale.US, ", %d/%d points, %d frames. ", reached, pts.size(), frames) + log;
        }
    }
}
