package com.phonemcp;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;

/**
 * 明日方舟：终末地 event "战争回响": walk the menus into one challenge stage with OCR checks at every step, then start
 * auto_fight. One call does what took a dozen screenshot / tap round trips. Coordinates are for a 2392x1080 screen and
 * are scaled to the frame size.
 */
final class WarEcho {
    private WarEcho() {
    }

    static volatile boolean running, stopFlag;
    static volatile String last = "not run yet";
    /** the run in progress, so status can show its log live (6.28) */
    static volatile Run cur;

    static boolean handles(String n) {
        return "war_echo".equals(n);
    }

    private static JSONObject prop(String type, String desc) throws org.json.JSONException {
        return new JSONObject().put("type", type).put("description", desc);
    }

    static void addTools(JSONArray t) throws org.json.JSONException {
        t.put(new JSONObject().put("name", "war_echo").put("description",
                "明日方舟：终末地 event 战争回响: from the game's main screen (or the stage list, or the team screen), open the event, pick the "
                        + "stage and difficulty, start the challenge, close the stage notes, walk to the start point and touch it, then start "
                        + "auto_fight. Runs in the background: action start | status | stop. touch_start: only walk to the light point (觸摸光點) and touch it, from where the player stands in any stage. test_frames {name}: run the 触碰 prompt-bar test and the glow finder on every frame of a record_frames recording (one line per frame). Every step checks the screen text before it taps.")
                .put("inputSchema", new JSONObject().put("type", "object").put("properties", new JSONObject()
                        .put("action", new JSONObject().put("type", "string").put("enum", new JSONArray().put("start").put("touch_start").put("status").put("stop").put("test_frames")))
                        .put("stage", prop("string", "斩首蓄势 | 铳弹砺石 | 裂地旧创 (traditional characters are fine)"))
                        .put("difficulty", prop("string", "普通 | 困难 | 残酷 (traditional characters are fine; default 困难)"))
                        .put("fight", prop("boolean", "start auto_fight once in the stage (default true)"))
                        .put("fight_args", prop("object", "arguments passed on to auto_fight (action start is added), e.g. "
                                + "{\"preset\":\"42羊狼安\",\"model\":\"int8\",\"charge_break\":\"combo_ult\"}")))
                        .put("required", new JSONArray().put("action"))));
    }

    static JSONObject text(String s) throws Exception {
        return AutoFight.text(s);
    }

    private static final String TRAD = "斬勢銃彈礪舊創難殘戰爭響撥開說明觸碰擊離";
    private static final String SIMP = "斩势铳弹砺旧创难残战争响拨开说明触碰击离";

    static String simp(String s) {
        StringBuilder b = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            int k = TRAD.indexOf(c);
            b.append(k >= 0 ? SIMP.charAt(k) : c);
        }
        return b.toString().trim();
    }

    static JSONObject call(String name, JSONObject a, final ScriptTools b) throws Exception {
        final PhoneService svc = PhoneService.instance;
        if (svc == null) return McpServer.errorResult("accessibility service is off");
        String act = a.optString("action", "status");
        if ("status".equals(act)) {
            Run c = cur;
            if (running && c != null) return text(String.format(Locale.US, "running. %.0f s: %s. log: %s",
                    (System.currentTimeMillis() - c.t0) / 1000.0, c.step, c.log));
            return text((running ? "running. " : "") + last);
        }
        if ("stop".equals(act)) {
            stopFlag = true;
            if (AutoFight.running) AutoFight.stopFlag = true;
            return text(running ? "stopping" : "not running (auto_fight told to stop too)");
        }
        if ("test_frames".equals(act)) {
            // 6.31: check the detectors on recorded frames (record_frames), so they are tuned on real pictures
            java.io.File d = new java.io.File(new java.io.File(svc.getFilesDir(), "frames"), a.optString("name", "").replaceAll("[^A-Za-z0-9_\\-]", "_"));
            java.io.File[] fs = d.listFiles();
            if (fs == null || fs.length == 0) return McpServer.errorResult("no such recording: " + d.getName());
            java.util.Arrays.sort(fs);
            Run r = new Run(svc, b);
            StringBuilder out = new StringBuilder();
            int bars = 0;
            for (java.io.File f : fs) {
                if (!f.getName().endsWith(".jpg")) continue;
                android.graphics.Bitmap bm = android.graphics.BitmapFactory.decodeFile(f.getPath());
                if (bm == null) continue;
                int[] px = new int[bm.getWidth() * bm.getHeight()];
                bm.getPixels(px, 0, bm.getWidth(), 0, 0, bm.getWidth(), bm.getHeight());
                Img im = new Img(bm.getWidth(), bm.getHeight(), px);
                bm.recycle();
                boolean bar = r.promptBar(im);
                double gx = r.orbOn(im);
                if (bar) bars++;
                out.append(f.getName().replace(".jpg", "")).append(bar ? " BAR" : "")
                        .append(Double.isNaN(gx) ? "" : String.format(Locale.US, " glow(%.2f,%.2f) size %d", gx, r.orbY, r.orbR)).append('\n');
            }
            return text(bars + " frames with the prompt bar\n" + out);
        }
        if ("touch_start".equals(act)) {
            if (running) return McpServer.errorResult("already running; stop it first");
            running = true;
            stopFlag = false;
            last = "starting";
            new Thread(new Runnable() {
                @Override
                public void run() {
                    Run r = new Run(svc, b);
                    try {
                        r.say("find the start point (light point)");
                        last = (r.findStart() ? "touched the start point. " : "couldn't find the light point. ") + r.log;
                    } catch (Throwable e) {
                        last = "error at step " + r.step + ": " + e.getMessage() + ". " + r.log;
                    } finally {
                        running = false;
                    }
                }
            }, "war-echo-touch").start();
            return text("walking to the light point on the phone (war_echo status / stop)");
        }
        if (!"start".equals(act)) return McpServer.errorResult("action must be start, touch_start, status or stop");
        final String stage = simp(a.optString("stage", ""));
        if (!stage.equals("斩首蓄势") && !stage.equals("铳弹砺石") && !stage.equals("裂地旧创"))
            return McpServer.errorResult("stage must be 斩首蓄势, 铳弹砺石 or 裂地旧创");
        final String diff = simp(a.optString("difficulty", "困难"));
        if (!diff.equals("普通") && !diff.equals("困难") && !diff.equals("残酷"))
            return McpServer.errorResult("difficulty must be 普通, 困难 or 残酷");
        final boolean fight = a.optBoolean("fight", true);
        final JSONObject fa = new JSONObject();
        JSONObject in = a.optJSONObject("fight_args");
        if (in != null) {
            Iterator<String> it = in.keys();
            while (it.hasNext()) {
                String k = it.next();
                fa.put(k, in.get(k));
            }
        }
        fa.put("action", "start");
        if (running) return McpServer.errorResult("already running; stop it first");
        if (fight && AutoFight.running) return McpServer.errorResult("auto_fight is already running");
        running = true;
        stopFlag = false;
        last = "starting";
        new Thread(new Runnable() {
            @Override
            public void run() {
                Run r = new Run(svc, b);
                try {
                    last = r.go(stage, diff, fight, fa);
                } catch (Throwable e) {
                    last = "error at step " + r.step + ": " + e.getMessage() + ". " + r.log;
                } finally {
                    running = false;
                }
            }
        }, "war-echo").start();
        return text("started " + stage + " " + diff + " (war_echo status / stop)");
    }

    static final class Run {
        final PhoneService svc;
        final ScriptTools b;
        final StringBuilder log = new StringBuilder();
        String step = "start";
        int w = 2392, h = 1080;
        List<Ocr.Text> seen;
        final long t0 = System.currentTimeMillis();

        Run(PhoneService svc, ScriptTools b) {
            this.svc = svc;
            this.b = b;
            cur = this;
        }

        /** a log line with the second it happened (6.28) */
        void note(String s) {
            synchronized (log) {
                log.append(String.format(Locale.US, "[%.1f] ", (System.currentTimeMillis() - t0) / 1000.0)).append(s);
            }
        }

        void say(String s) {
            step = s;
            last = String.format(Locale.US, "%.0f s: %s. %s", (System.currentTimeMillis() - t0) / 1000.0, s, log);
        }

        void check() throws Exception {
            if (stopFlag) throw new Exception("stopped");
        }

        List<Ocr.Text> look() throws Exception {
            check();
            Img f = svc.scripts.screen();
            w = f.w;
            h = f.h;
            seen = svc.scripts.ocr().read(f);
            return seen;
        }

        /** the text line that contains key, inside [x0,x1) of the width (fractions), or null. */
        Ocr.Text find(String key, double x0, double x1) {
            if (seen == null) return null;
            Ocr.Text best = null;
            for (Ocr.Text t : seen) {
                if (t.text.contains("UID")) continue;   // never use or log the account id line
                if (!simp(t.text).contains(key)) continue;
                double cx = (t.x + t.w / 2.0) / w;
                if (cx < x0 || cx >= x1) continue;
                if (best == null || t.score > best.score) best = t;
            }
            return best;
        }

        Ocr.Text find(String key) {
            return find(key, 0, 1.01);
        }

        void tapAt(Ocr.Text t) throws Exception {
            b.callTool("tap", new JSONObject().put("x", t.x + t.w / 2).put("y", t.y + t.h / 2).put("duration_ms", 120));
        }

        void tapRef(int x, int y) throws Exception {
            check();
            b.callTool("tap", new JSONObject().put("x", Math.round(x * (w / 2392.0))).put("y", Math.round(y * (h / 1080.0)))
                    .put("duration_ms", 120));
        }

        /** OCR only part of the screen (fractions of width / height): much faster than the whole frame. */
        List<Ocr.Text> lookPart(double x0, double y0, double x1, double y1) throws Exception {
            check();
            Img f = svc.scripts.screen();
            w = f.w;
            h = f.h;
            int rx = (int) (x0 * w), ry = (int) (y0 * h);
            Img c = f.crop(new int[]{rx, ry, (int) ((x1 - x0) * w), (int) ((y1 - y0) * h)});
            List<Ocr.Text> in = svc.scripts.ocr().read(c);
            java.util.ArrayList<Ocr.Text> out = new java.util.ArrayList<Ocr.Text>();
            for (Ocr.Text t : in) out.add(new Ocr.Text(t.text, t.score, t.x + rx, t.y + ry, t.w, t.h));
            seen = out;
            return out;
        }

        Ocr.Text waitForPart(String key, double x0, double y0, double x1, double y1, long ms) throws Exception {
            long end = System.currentTimeMillis() + ms;
            while (true) {
                lookPart(x0, y0, x1, y1);
                Ocr.Text t = find(key);
                if (t != null) return t;
                if (System.currentTimeMillis() > end) return null;
                Thread.sleep(500);
            }
        }

        // ---------------------------------------------------------------- finding the start point (触碰)

        Ocr.Text touchPrompt() throws Exception {
            lookPart(0.52, 0.48, 0.82, 0.70);
            return find("触碰");
        }

        boolean objectiveTouch() throws Exception {
            lookPart(0.0, 0.33, 0.36, 0.48);
            return find("触摸光点") != null || find("光点") != null;
        }

        /** The 触碰 prompt bar (6.26): a dark grey rounded bar right of the player at about x 0.61-0.76, y 0.56-0.62,
         *  on lighter ground. Cheap pixel test, so it can run every frame while walking (OCR takes about 1 s and
         *  the prompt shows for only about 1 s when walking past the light point). */
        boolean promptBar(Img f) {
            // 6.31: checked on the owner's own walk (frames 48-50): bar x 0.61-0.76, y 0.56-0.62; round white icon
            // centred at (0.6225, 0.592); 触碰 text at x 0.64-0.665. Dark ground alone passed the old test, so the
            // icon must be there too.
            int x0 = (int) (f.w * 0.675), x1 = (int) (f.w * 0.725), dark = 0, n = 0;   // right of the 触碰 text, before the bar fades
            int yc = (int) (f.h * 0.59), ya = (int) (f.h * 0.525), yb = (int) (f.h * 0.66);
            float band = 0, above = 0, below = 0;
            for (int x = x0; x < x1; x += 3) {
                for (int dy = -6; dy <= 6; dy += 3) {
                    int q = f.px[(yc + (int) (dy * f.h / 1080.0)) * f.w + x];
                    int r = (q >> 16) & 255, g = (q >> 8) & 255, bb = q & 255;
                    int lum = (r + g + bb) / 3, sat = Math.max(r, Math.max(g, bb)) - Math.min(r, Math.min(g, bb));
                    n++;
                    if (lum < 85 && sat < 30) dark++;
                    band += lum;
                }
                above += lumAt(f, x, ya);
                below += lumAt(f, x, yb);
            }
            int cols = (x1 - x0 + 2) / 3;
            band /= n;
            above /= cols;
            below /= cols;
            if (!(dark >= n * 0.8 && above > band + 30 && below > band + 30)) return false;
            // the icon: a white ring with a dark middle, inside the dark bar
            int ix0 = (int) (f.w * 0.611), ix1 = (int) (f.w * 0.634), iy0 = (int) (f.h * 0.567), iy1 = (int) (f.h * 0.617);
            int white = 0, m = 0;
            for (int y = iy0; y < iy1; y += 2)
                for (int x = ix0; x < ix1; x += 2) {
                    m++;
                    if (lumAt(f, x, y) > 190) white++;
                }
            return m > 0 && white >= m * 0.12 && white <= m * 0.7;
        }

        int lumAt(Img f, int x, int y) {
            int q = f.px[y * f.w + x];
            return (((q >> 16) & 255) + ((q >> 8) & 255) + (q & 255)) / 3;
        }

        /** set by stick(): the prompt bar showed while walking */
        boolean barSeen;

        /** Joystick push: deg 0 = forward, 90 = right. While held, watches every frame for the 触碰 prompt bar and
         *  lets go at once when it shows (6.26: it used to walk on past the prompt). */
        void stick(double deg, long ms) throws Exception {
            check();
            barSeen = false;
            double sx = w / 2392.0, sy = h / 1080.0;
            int cx = (int) Math.round(395 * sx), cy = (int) Math.round(830 * sy), r = (int) Math.round(130 * sy);
            b.callTool("touch_down", new JSONObject().put("finger", "we_stick").put("x", cx).put("y", cy));
            try {
                int tx = cx + (int) Math.round(Math.sin(Math.toRadians(deg)) * r), ty = cy - (int) Math.round(Math.cos(Math.toRadians(deg)) * r);
                for (int i = 1; i <= 4; i++) {
                    b.callTool("touch_move", new JSONObject().put("finger", "we_stick")
                            .put("x", cx + (tx - cx) * i / 4).put("y", cy + (ty - cy) * i / 4));
                    Thread.sleep(30);
                }
                long end = System.currentTimeMillis() + Math.max(0, ms - 120);
                int hits = 0;
                while (System.currentTimeMillis() < end) {
                    check();
                    if (promptBar(svc.scripts.screen())) {
                        if (++hits >= 1) {   // 6.32: one frame is enough now that the icon is checked too (no false hits on the recordings)
                            barSeen = true;
                            note("prompt bar while walking; ");
                            break;
                        }
                    } else hits = 0;
                    Thread.sleep(20);
                }
            } finally {
                b.callTool("touch_up", new JSONObject().put("finger", "we_stick"));
            }
            Thread.sleep(250);
        }

        /** After a push: touch the prompt if it is there. Reads 触碰 with OCR; if OCR misses but the bar is on screen,
         *  taps the bar. If the bar showed while walking but is gone now (walked past), steps back in short pushes. */
        int tries;

        boolean tryTouch() throws Exception {
            boolean seenWalking = barSeen;
            for (int back = 0; back < 4; back++) {
                // 6.30: OCR takes ~1 s, so only read when the cheap bar test sees the prompt (or every 4th try)
                boolean bar = promptBar(svc.scripts.screen());
                if (!bar && !seenWalking) {
                    if ((tries++ % 4) != 3) return false;
                    // 6.30: walking onto the light can start the stage with no prompt to press (狩獵 12-19):
                    // every 4th try also read the objective
                    if (!objectiveTouch()) {
                        note("objective changed while walking: started; ");
                        return true;
                    }
                }
                Ocr.Text t = touchPrompt();
                if (t != null) return touchAndCheck(t);
                if (bar || promptBar(svc.scripts.screen())) {
                    note("tap prompt bar (OCR missed); ");
                    tapRef((int) (2392 * 0.64), (int) (1080 * 0.59));
                    return touchedCheck();
                }
                if (!seenWalking) return false;
                note("walked past the prompt, step back; ");
                stick(180, 160);
                if (barSeen) seenWalking = true;
            }
            return false;
        }

        /** Turn the camera: positive = right. A 600 px swipe on the right half is about 90 degrees. */
        void turn(double deg) throws Exception {
            check();
            double sx = w / 2392.0, sy = h / 1080.0;
            int px = (int) Math.round(deg / 90.0 * 600 * sx);
            if (Math.abs(px) < 8) return;
            int x0 = (int) Math.round(1500 * sx), y = (int) Math.round(560 * sy);
            int x1 = Math.max(1, Math.min(w - 2, x0 + px));
            if (x1 - x0 != px) x0 = Math.max(1, Math.min(w - 2, x1 - px));
            b.callTool("gesture", new JSONObject().put("strokes", new JSONArray().put(new JSONObject()
                    .put("points", new JSONArray().put(new JSONArray().put(x0).put(y)).put(new JSONArray().put(x0 + px).put(y)))
                    .put("duration_ms", 450))));
            Thread.sleep(350);
        }

        /** The light point: a small white glowing spot on the ground, clearly brighter than a ring around it.
         *  Returns its x as a fraction of the width, or NaN. Player, joystick and buttons are masked out. */
        double orbY = 0.5;

        double orb() throws Exception {
            check();
            Img f = svc.scripts.screen();
            w = f.w;
            h = f.h;
            return orbOn(f);
        }

        double orbOn(Img f) {
            int sw = 320, sh = Math.max(1, f.h * 320 / f.w);
            Img s = f.resize(sw, sh);
            float[] lum = new float[sw * sh];
            boolean[] grey = new boolean[sw * sh];
            for (int i = 0; i < lum.length; i++) {
                int q = s.px[i], r = (q >> 16) & 255, g = (q >> 8) & 255, bb = q & 255;
                lum[i] = (r + g + bb) / 3f;
                grey[i] = Math.max(r, Math.max(g, bb)) - Math.min(r, Math.min(g, bb)) <= 25;
            }
            double best = 0, bx = Double.NaN;
            for (int y = (int) (sh * 0.33); y < (int) (sh * 0.88); y++) {
                for (int x = (int) (sw * 0.10); x < (int) (sw * 0.73); x++) {
                    if (x < sw * 0.22 && y > sh * 0.62) continue;           // joystick
                    if (x > sw * 0.62 && y > sh * 0.80) continue;           // buttons
                    if (x > sw * 0.42 && x < sw * 0.58 && y > sh * 0.38) continue;   // the player
                    int i = y * sw + x;
                    // the glow peaks near 230 (235 missed it, 6.16); its core is a small bright disc, not one pixel
                    if (lum[i] < 222 || !grey[i]) continue;
                    if (x < 1 || y < 1 || x >= sw - 1 || y >= sh - 1) continue;
                    float core = 0;
                    for (int dy = -1; dy <= 1; dy++) for (int dx = -1; dx <= 1; dx++) core += lum[(y + dy) * sw + x + dx];
                    if (core / 9 < 205) continue;
                    float[] ring = new float[24];
                    int n = 0;
                    for (int r : new int[]{7, 10})
                        for (int a = 0; a < 360; a += 30) {
                            int yy = (int) (y + r * Math.sin(Math.toRadians(a))), xx = (int) (x + r * Math.cos(Math.toRadians(a)));
                            if (yy >= 0 && yy < sh && xx >= 0 && xx < sw) ring[n++] = lum[yy * sw + xx];
                        }
                    if (n < 20) continue;
                    java.util.Arrays.sort(ring, 0, n);
                    float c = lum[i] - ring[(int) (n * 0.8)];
                    if (c >= 60 && c > best) {
                        best = c;
                        bx = (x + 0.5) / sw;
                        orbY = (y + 0.5) / sh;
                    }
                }
            }
            orbR = 0;
            if (!Double.isNaN(bx)) {
                // glow size: bright pixels around the peak (it shrinks as the player gets close, owner 12-19)
                int px0 = (int) (bx * sw), py0 = (int) (orbY * sh);
                for (int y = Math.max(0, py0 - 8); y <= Math.min(sh - 1, py0 + 8); y++)
                    for (int x = Math.max(0, px0 - 8); x <= Math.min(sw - 1, px0 + 8); x++)
                        if (lum[y * sw + x] >= 200 && grey[y * sw + x]) orbR++;
            }
            return bx;
        }

        /** bright pixels of the last glow found by orb() (on a 320-wide copy of the screen) */
        int orbR;

        /** 6.28: after the tap the objective text can still read 触摸光点 for a few seconds while the stage
         *  starts (ENDFIELD banner), which made it think the touch failed and walk on. Wait up to ~7 s for the
         *  objective to change, or for the fight's 击败 objective. */
        boolean touchAndCheck(Ocr.Text t) throws Exception {
            tapAt(t);
            note("tapped 触碰; ");
            return touchedCheck();
        }

        boolean touchedCheck() throws Exception {
            for (int i = 0; i < 5; i++) {
                Thread.sleep(1200);
                if (!objectiveTouch()) {
                    note("objective changed: touched; ");
                    return true;
                }
                if (find("击败") != null || find("敌方") != null) return true;
            }
            note("objective still 触摸光点 after the tap; ");
            return false;
        }

        /** Find the light point and touch it: look around for the glow, walk to it in short pushes, and fall back to
         *  walking a line forward and back. Ground truth is the 触碰 prompt (read with OCR). */
        boolean findStart() throws Exception {
            // some runs start the fight at once (timer running, objective already 击败所有敌方单位): nothing to touch
            for (int i = 0; i < 2; i++) {
                lookPart(0.0, 0.33, 0.36, 0.48);
                if (find("触摸") != null || find("光点") != null) break;
                if (find("击败") != null || find("敌方") != null) {
                    note("no light point this time (fight already on); ");
                    return true;
                }
                Thread.sleep(600);
            }
            Ocr.Text t = touchPrompt();
            if (t != null && touchAndCheck(t)) return true;
            // 6.31: owner 12-19: the light is almost always straight ahead of the spawn: just walk forward
            // (pushes of 0.7 s, watching every frame for the prompt), and only then go looking for the glow
            // 6.32: the party spawns facing the light, but the camera can face the other way (傀·殘酷: the portal).
            // Look around for the glow (ahead, behind, sides), aim the camera at it once, then walk straight on,
            // watching every frame for the prompt; correct the aim only when the glow shows clearly off to a side.
            double gx = Double.NaN;
            double[] looks = {180, 90, 180};
            for (int i = 0; i <= looks.length; i++) {
                gx = orb();
                if (!Double.isNaN(gx)) break;
                if (i < looks.length) turn(looks[i]);
            }
            if (!Double.isNaN(gx)) {
                // 傀 (owner's recording 12-19): the light can be right beside the spawn, low on the screen at
                // (0.60-0.69, 0.57-0.80): the owner got the prompt with one 0.5 s push. So: look first, then push.
                note(String.format(Locale.US, "glow (%.2f,%.2f) size %d; ", gx, orbY, orbR));
                if (orbY < 0.62 && Math.abs(gx - 0.5) > 0.04) turn((gx - 0.5) * 80);
                for (int k = 0; k < 24; k++) {
                    double x = k == 0 ? gx : orb();
                    if (!Double.isNaN(x) && orbY >= 0.62) {
                        double deg = Math.toDegrees(Math.atan2((x - 0.5) * w, Math.max((0.86 - orbY) * h * 2.0, 1)));
                        note(String.format(Locale.US, "near (%.2f,%.2f): push %.0f deg; ", x, orbY, deg));
                        stick(deg, 200);
                    } else {
                        if (!Double.isNaN(x) && k > 0 && Math.abs(x - 0.5) > 0.1) {
                            note(String.format(Locale.US, "re-aim (%.2f,%.2f); ", x, orbY));
                            turn((x - 0.5) * 80);
                        }
                        stick(0, 350);   // owner: 0.7 s pushes run past the prompt
                    }
                    if (tryTouch()) return true;
                }
            } else note("no glow ahead, behind or to the sides; ");
            note("not there yet: old search; ");
            int walks = 0;
            for (int look = 0; look < 8 && walks < 30; look++) {
                double x = orb();
                if (Double.isNaN(x)) {
                    turn(45);
                    continue;
                }
                note(String.format(Locale.US, "glow at %.2f; ", x));
                for (int k = 0; k < 10 && walks < 30; k++) {
                    double off = x - 0.5;
                    if (orbY > 0.62) {
                        // 6.30: close (low on the screen, beside the feet): don't turn, push the stick toward it on the
                        // screen (feet at about 0.5, 0.86); turning a little and walking forward went past it
                        double dx = (x - 0.5) * w, dy = (0.86 - orbY) * h * 2.0;
                        double deg = Math.toDegrees(Math.atan2(dx, Math.max(dy, 1)));
                        note(String.format(Locale.US, "near: push %.0f deg; ", deg));
                        stick(deg, orbY > 0.75 ? 160 : 220);
                    } else {
                        if (Math.abs(off) > 0.07) turn(off * 80);
                        stick(0, orbY > 0.58 ? 300 : 420);
                    }
                    note(String.format(Locale.US, "step (%.2f,%.2f); ", x, orbY));
                    walks++;
                    if (tryTouch()) return true;
                    double px = x, py = orbY;
                    x = orb();
                    if (!Double.isNaN(x)) {
                        note(String.format(Locale.US, "size %d; ", orbR));
                        continue;
                    }
                    // the glow was low and in the middle, and now it is gone: the player's body covers it, so we
                    // are on it (owner 12-19). Don't turn away: inch forward, then back, checking for the prompt.
                    // 6.29: we just turned to put the glow in the middle, which is where the player stands, so a far
                    // glow (high on the screen) is now behind the body too: walk straight on, watching for the prompt
                    // and for the glow to show again beside or below the body.
                    double expX = Math.abs(px - 0.5) > 0.07 ? 0.5 : px;
                    if (py <= 0.55 && Math.abs(expX - 0.5) < 0.15) {
                        note("glow behind the body (far): walk straight; ");
                        boolean again = false;
                        for (int j = 0; j < 8; j++) {
                            stick(0, 420);
                            walks++;
                            if (tryTouch()) return true;
                            x = orb();
                            if (!Double.isNaN(x)) {
                                note(String.format(Locale.US, "glow again at (%.2f,%.2f) size %d; ", x, orbY, orbR));
                                again = true;
                                break;
                            }
                        }
                        if (again) continue;
                        py = 0.6;   // walked a good way: it should be close now, inch around
                    }
                    if (py > 0.55 && Math.abs(expX - 0.5) < 0.15) {
                        note("glow hidden by the body: inch; ");
                        // 6.30: a small search around where it went: toward its side first, then the other ways
                        double side = px >= 0.5 ? 90 : -90;
                        double[] dirs = {side * 0.5, side, 0, 180, -side, side * 1.5};
                        for (double d : dirs) {
                            stick(d, 140);
                            if (tryTouch()) return true;
                            if (!Double.isNaN(orb()) && orbY > 0.62) break;
                        }
                        x = orb();
                        if (!Double.isNaN(x)) continue;
                    }
                    break;
                }
                look = -1;   // walked toward something: look around again from here
                if (walks >= 30) break;
            }
            // fallback: a line forward, then back past the spawn
            for (int k = 0; k < 8; k++) {
                stick(0, 350);
                if (tryTouch()) return true;
            }
            turn(180);
            for (int k = 0; k < 16; k++) {
                stick(0, 350);
                if (tryTouch()) return true;
            }
            return false;
        }

        /** wait (checking every ~0.8 s) until key shows in the region; null on timeout. */
        Ocr.Text waitFor(String key, double x0, double x1, long ms) throws Exception {
            long end = System.currentTimeMillis() + ms;
            while (true) {
                look();
                Ocr.Text t = find(key, x0, x1);
                if (t != null) return t;
                if (System.currentTimeMillis() > end) return null;
                Thread.sleep(800);
            }
        }

        Ocr.Text need(String key, double x0, double x1, long ms) throws Exception {
            Ocr.Text t = waitFor(key, x0, x1, ms);
            if (t == null) throw new Exception("didn't see " + key + " within " + ms / 1000 + " s");
            return t;
        }

        void tapText(String key, double x0, double x1, long ms) throws Exception {
            say("tap " + key);
            tapAt(need(key, x0, x1, ms));
            note(key + "; ");
            Thread.sleep(900);
        }

        String go(String stage, String diff, boolean fight, JSONObject fa) throws Exception {
            say("look at the screen");
            look();
            boolean inStage = find("撤离") != null;
            boolean atTeam = !inStage && find("开始挑战", 0.5, 1.01) != null && find(stage) == null;
            if (!inStage && !atTeam) {
                if (find(stage) == null) {
                    // the event center opens on whichever event was last shown, and other events have 前往 buttons too:
                    // only trust 前往 when this page's title (right side) is 战争回响
                    if (find("战争回响", 0.6, 1.01) == null || find("前往", 0.7, 1.01) == null) {
                        if (find("活动中心", 0, 0.3) == null) {
                            say("open the event center");
                            Ocr.Text c = null;
                            for (int i = 0; i < 3 && c == null; i++) {
                                tapRef(1740, 56);
                                c = waitForPart("活动中心", 0, 0, 0.3, 0.12, 5000);
                            }
                            if (c == null) throw new Exception("the event center didn't open");
                            note("event center; ");
                            Thread.sleep(600);
                            look();
                        }
                        say("pick 战争回响 in the event list");
                        tapAt(need("战争回响", 0, 0.3, 8000));
                        note("战争回响; ");
                        need("战争回响", 0.6, 1.01, 8000);
                    }
                    tapText("前往", 0.7, 1.01, 8000);
                }
                tapText(stage, 0, 1.01, 10000);
                tapText(diff, 0, 0.6, 6000);
                tapText("开始挑战", 0, 1.01, 6000);
                Thread.sleep(1500);
            }
            if (!inStage) {
                // team screen: its own 开始挑战 button on the right
                tapText("开始挑战", 0.5, 1.01, 10000);
                say("wait for the stage to load");
                long end = System.currentTimeMillis() + 40000;
                while (true) {
                    look();
                    if (find("关卡说明") != null) {
                        tapRef(2061, 270);
                        note("closed the stage notes; ");
                        Thread.sleep(1000);
                        continue;
                    }
                    if (find("撤离") != null) break;
                    if (System.currentTimeMillis() > end) throw new Exception("the stage didn't load within 40 s");
                    Thread.sleep(1000);
                }
                Thread.sleep(800);
                say("find the start point (light point)");
                if (!findStart()) throw new Exception("couldn't find the light point to touch");
                note("touched the start point; ");
                Thread.sleep(1500);
            } else {
                note("already in the stage; ");
            }
            if (!fight) return "in the stage. " + log;
            check();
            say("start auto_fight");
            JSONObject r = AutoFight.call("auto_fight", fa, b);
            String rs = r.toString();
            if (r.optBoolean("isError")) throw new Exception("auto_fight: " + rs);
            return String.format(Locale.US, "in the stage after %d s; auto_fight started (auto_fight status). %s",
                    (System.currentTimeMillis() - t0) / 1000, log);
        }
    }
}
