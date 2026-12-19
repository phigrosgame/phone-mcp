package com.phonemcp;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/**
 * 明日方舟：终末地 auto fight, ported from MaaEnd's AutoFight (agent/go-service/autofight, AGPL-3.0) with its
 * YOLO11s screen model autofightv13.onnx (MaaEnd-AI, AGPL-3.0). Without a timeline: hold attack, dodge on the
 * red warnings, lock a target, combo when it lights up, skills in turn, ultimates when full, switch away from an
 * operator in danger. MaaEnd's 1280x720 ADB coordinates are mapped onto the phone: y * s, x * s + an offset that
 * depends on whether the element hangs on the left edge, the middle or the right edge (camera cut-out insets).
 */
final class AutoFight {
    private AutoFight() {
    }

    static boolean handles(String n) {
        return "auto_fight".equals(n) || WarEcho.handles(n);
    }

    private static JSONObject prop(String type, String desc) throws org.json.JSONException {
        return new JSONObject().put("type", type).put("description", desc);
    }

    static void addTools(JSONArray t) throws org.json.JSONException {
        t.put(new JSONObject().put("name", "auto_fight").put("description",
                "明日方舟：终末地: fight by itself (MaaEnd's AutoFight on the phone, with its screen model): holds attack, dodges on red "
                        + "warnings, locks a target, uses combos, picks skills (smart_skill) and full ultimates, switches away from an operator in danger, "
                        + "and stops when the fight is over (or after max_s). action detect (one frame: what the model sees, in screen pixels) "
                        + "| start (background) | status | stop | log (this fight's log, one line per frame: SEE what was seen, WHY a decision, DO each tap; "
                        + "lines, grep, from_s, name). Model loads in a few seconds the first time; it is heavy, so the phone warms up.")
                .put("inputSchema", new JSONObject().put("type", "object").put("properties", new JSONObject()
                        .put("action", new JSONObject().put("type", "string").put("enum", new JSONArray().put("detect").put("start").put("status").put("stop").put("log")))
                        .put("lines", prop("integer", "log: how many lines (default 80, max 2000)"))
                        .put("grep", prop("string", "log: only lines containing this, e.g. \"DO skill 1\" or \"WHY\""))
                        .put("from_s", prop("integer", "log: lines from this second of the fight on"))
                        .put("name", prop("string", "log: a log file name (default: the newest fight)"))
                        .put("attack", prop("boolean", "hold normal attack (default true)"))
                        .put("dodge", prop("boolean", "dodge on warnings (default true)"))
                        .put("model", prop("string", "fp32 (the original screen model) | int8 (a smaller copy, often 2-3x faster on the phone's CPU; default fp32)"))
                        .put("engine", prop("string", "cpu | xnnpack (how the screen model runs; default: the phone's setting from speed_test)"))
                        .put("lock", prop("boolean", "lock a target and look for one (default true)"))
                        .put("search", prop("boolean", "when no enemy can be locked for 8 s and no arrow points to one: look around in quarter turns, then run away from the edge it was stuck at, and lock again (default true)"))
                        .put("combo", prop("boolean", "press combo when it lights up (default true)"))
                        .put("skill", prop("boolean", "use skills (default true)"))
                        .put("end_skill", prop("boolean", "use full ultimates (default true)"))
                        .put("health_switch", prop("boolean", "switch away from an operator with low HP (default true)"))
                        .put("break_power", prop("boolean", "use a skill when an enemy charges up (default true)"))
                        .put("charge_dodge", prop("boolean", "when an enemy starts a charge-up (red circle) and no ultimate is ready to break it: "
                                + "dodge backwards twice, about when the charged attack lands (default true)"))
                        .put("color_dodge", prop("boolean", "dodge by colour (default true): for bosses whose attacks the screen model cannot see (聂菲斯 pink slash walls / beams): a wide wall gets a 息壤 high jump + plunge, a narrow one a dodge. "
                                + "when the pink-red share of the middle of the screen jumps up, high-jump if it is a wide wall, else dodge"))
                        .put("chase", prop("boolean", "when the boss health bar is on screen but nothing can be locked (a boss flying far away, 聂菲斯): run in short steps towards it (the screen arrow when it is off screen, else forward) and try to lock again, instead of only turning on the spot (default true)"))
                        .put("plunge_every_s", prop("number", "while a boss health bar is up, every this many seconds: high jump with the 息壤 button and plunge (下落攻擊), which calls lightning that breaks a boss charge-up in the air (聂菲斯: 'needs a 息壤 jump, then a plunge attack'). 0 = off (default 0; try 4 for 聂菲斯)"))
                        .put("pink_rise", prop("number", "color_dodge: how much the pink share must rise between two frames to count (default 0.010)"))
                        .put("pink_min", prop("number", "color_dodge: the pink share must also be at least this (default 0.018)"))
                        .put("charge_break", prop("string", "how to break an enemy charge-up (red circle): skill (battle skill, default) | "
                                + "combo_ult (for stages where charging enemies are immune to battle skills, like 斬首蓄勢: keep ultimates for "
                                + "charge-ups, interrupt with combo + ultimate, and hold battle skills until the charge is over)"))
                        .put("reserve_skill", prop("integer", "keep this many skill points (0-3, default 0)"))
                        .put("skill_modes", prop("array", "per operator 1-4: cycle | once | never (default all cycle)"))
                        .put("smart_skill", prop("boolean", "pick which skill to use instead of strict turns (default true): learns which "
                                + "operator's skill sets off a combo and prefers it, keeps a healer's skill for when someone's HP is low, "
                                + "uses a break operator's skill on enemy charge-ups, and spreads use so ultimates fill"))
                        .put("skill_roles", prop("array", "per operator 1-4: auto | heal | break (default all auto). heal = only use their "
                                + "skill when an operator's HP is in danger; break = first choice to interrupt a charge-up"))
                        .put("rotation", prop("array", "the owner's skill rotation (排軸), one step per item, done in order and then from the "
                                + "top again: \"skill N\" / \"技能 N\" (battle skill of operator N, waits for a skill point), \"combo\" / \"連攜\" "
                                + "(wait up to 6 s for the combo and press it), \"ult N\" / \"大招 N\" (wait up to 20 s for N's ultimate), "
                                + "\"switch N\" / \"換人 N\", \"wait S\" / \"等 S 秒\". Dodge, lock and attack stay automatic. With a rotation, "
                                + "skills and ultimates outside it are not used, except on_charge / on_danger"))
                        .put("preset", prop("string", "\"主人軸\" = the owner's way with the same team (opener 4+3, every combo pressed with no waiting, 2's skill after a combo, 3's skill every 4 s to stack fire, 1's skill after three of 3's, ultimates 2/3 any time and 4 then 1). A ready rotation: \"42羊狼安\" = team 1 萊萬汀(42) 2 艾爾黛拉(羊) 3 狼衛 4 安塔爾, "
                                + "single-target rotation from prydwen.gg (opener, loop, ultimates 4 then 1). rotation/opener/ult_order given "
                                + "here override the preset's"))
                        .put("opener", prop("array", "steps done once at the start, before the rotation loops (same words as rotation)"))
                        .put("ult_order", prop("array", "with a rotation: operators whose ultimates go together, e.g. [3,1] = when 1's ultimate is full, "
                                + "first cast 3's if it is full, then 1's. Ultimates of operators not listed are cast as soon as they are full"))
                        .put("ult_wait_s", prop("integer", "with a rotation: how long an \"ult N\" step waits for the ultimate before moving on (default 20)"))
                        .put("combo_wait_s", prop("integer", "with a rotation: how long a \"combo\" step waits for the combo before moving on (default 6)"))
                        .put("on_charge", prop("integer", "with a rotation: use operator N's skill when an enemy charges up (0 = no)"))
                        .put("on_danger", prop("integer", "with a rotation: use operator N's skill when an operator's HP is in danger (0 = no)"))
                        .put("reset_learning", prop("boolean", "forget what was learned about which skills set off combos (e.g. after changing the team)"))
                        .put("start_operator", prop("integer", "switch to this operator (1-4) first; 0 = no switch"))
                        .put("max_s", prop("integer", "stop after this many seconds (default 180)"))
                        .put("team_size", prop("integer", "how many operators the team has (1-4; default: counted at the start, 4 with a preset). "
                                + "Keeps the slots right when an operator is already down"))
                        .put("async_capture", prop("boolean", "look at the next frame while taps run, so actions don't wait for the screen (default true)"))
                        .put("interval_ms", prop("integer", "look at the screen at most this often, to keep the phone cooler (default 0 = as fast as the model runs)"))
                        .put("inset", prop("integer", "screen pixels between the screen edge and the game's UI (default: 105 on wide phones, else 0)")))));
        WarEcho.addTools(t);
    }

    // ------------------------------------------------------------------ geometry

    /** MaaEnd 1280x720 layout on this screen. */
    static volatile java.io.File lastLogFile;

    /** action log: the newest fight's log file (or name), the last N lines, optionally only lines containing a word. */
    static JSONObject readLog(JSONObject a) throws Exception {
        PhoneService svc = PhoneService.instance;
        java.io.File dir = new java.io.File(svc.getFilesDir(), "fight-logs");
        java.io.File f = lastLogFile;
        String name = a.optString("name", "");
        if (!name.isEmpty()) f = new java.io.File(dir, name.endsWith(".txt") ? name : name + ".txt");
        if (f == null || !f.exists()) {
            java.io.File[] all = dir.listFiles();
            if (all == null || all.length == 0) return text("no fight logs yet");
            java.util.Arrays.sort(all);
            if (name.isEmpty()) f = all[all.length - 1];
            else {
                StringBuilder sb = new StringBuilder("no log " + name + "; logs: ");
                for (java.io.File x : all) sb.append(x.getName()).append(' ');
                return text(sb.toString());
            }
        }
        String grep = a.optString("grep", "");
        int lines = Math.max(1, Math.min(2000, a.optInt("lines", 80)));
        int from = a.optInt("from_s", -1);
        java.util.ArrayList<String> out = new java.util.ArrayList<String>();
        java.io.BufferedReader r = new java.io.BufferedReader(new java.io.FileReader(f));
        try {
            String ln;
            while ((ln = r.readLine()) != null) {
                if (!grep.isEmpty() && !ln.contains(grep)) continue;
                if (from >= 0) {
                    try {
                        if (Double.parseDouble(ln.trim().split(" ")[0]) < from) continue;
                    } catch (Exception ignored) {
                    }
                    out.add(ln);
                    if (out.size() >= lines) break;
                    continue;
                }
                out.add(ln);
                if (out.size() > lines) out.remove(0);
            }
        } finally {
            r.close();
        }
        StringBuilder sb = new StringBuilder(f.getName()).append(" (").append(f.length() / 1024).append(" KB)\n");
        for (String x : out) sb.append(x).append('\n');
        return text(sb.toString());
    }

    static final class Layout {
        final double s, left, mid, right;
        final int uiX0, uiW, h;

        Layout(int w, int h, int inset) {
            this.h = h;
            s = h / 720.0;
            left = inset;
            right = w - inset - 1280 * s;
            mid = (left + right) / 2;
            uiX0 = inset;
            uiW = Math.max(1, w - 2 * inset);
        }

        static int defaultInset(int w, int h) {
            return (double) w / h > 2.0 ? (int) Math.round(105 * h / 1080.0) : 0;
        }

        double off(char anchor) {
            return anchor == 'L' ? left : anchor == 'R' ? right : mid;
        }

        int[] pt(double x, double y, char a) {
            return new int[]{(int) Math.round(x * s + off(a)), (int) Math.round(y * s)};
        }

        int[] rect(int x, int y, int w, int hh, char a) {
            return new int[]{(int) Math.round(x * s + off(a)), (int) Math.round(y * s), (int) Math.round(w * s), (int) Math.round(hh * s)};
        }
    }

    static final class D {
        final String label;
        final float score;
        final int x, y, w, h;
        boolean used;

        D(String label, float score, int x, int y, int w, int h) {
            this.label = label;
            this.score = score;
            this.x = x;
            this.y = y;
            this.w = w;
            this.h = h;
        }
    }

    static final class Frame {
        final long t;
        final List<D> d;

        Frame(long t, List<D> d) {
            this.t = t;
            this.d = d;
        }
    }

    // ------------------------------------------------------------------ model

    private static volatile Nn nn;

    private static volatile String nnKey = "";

    static synchronized Nn model(Context c) throws Exception {
        return model(c, "fp32", Accel.backend);
    }

    static synchronized Nn model(Context c, String kind, String engine) throws Exception {
        String key = kind + "/" + engine;
        if (nn != null && key.equals(nnKey)) return nn;
        if (nn != null) {
            try { nn.close(); } catch (Exception ignored) { }
            nn = null;
        }
        InputStream in = c.getAssets().open("int8".equals(kind) ? "models/autofightv13_int8.onnx" : "models/autofightv13.onnx");
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        try {
            byte[] buf = new byte[1 << 16];
            int n;
            while ((n = in.read(buf)) > 0) o.write(buf, 0, n);
        } finally {
            in.close();
        }
        nn = new Nn(Nn.DETECT, o.toByteArray(), engine, Accel.threads);
        nnKey = key;
        return nn;
    }

    /** The game UI part of the screen squeezed to 1280x720 (what the model was trained on), boxes back in screen pixels. */
    static List<D> detect(Nn m, Img f, Layout L, float minScore) throws Exception {
        Img ui = f.crop(new int[]{L.uiX0, 0, L.uiW, f.h}).resize(1280, 720);
        List<Nn.Det> ds = m.detect(ui, minScore, 0.45f);
        double fx = (double) L.uiW / 1280, fy = (double) f.h / 720;
        List<D> out = new ArrayList<D>();
        for (Nn.Det d : ds)
            out.add(new D(m.label(d.cls), d.score, (int) Math.round(L.uiX0 + d.x * fx), (int) Math.round(d.y * fy),
                    (int) Math.round(d.w * fx), (int) Math.round(d.h * fy)));
        return out;
    }

    /** Share of strongly pink / red pixels in the middle of the screen (grid sample), and how wide a band they make
     *  (share of grid columns that have some). Boss slash walls and beams of 聂菲斯 are pink-red on a green floor. */
    static float[] pinkShare(Img f) {
        int x0 = f.w / 10, x1 = f.w * 9 / 10, y0 = f.h / 4, y1 = f.h * 3 / 4, step = Math.max(4, f.h / 135);
        int n = 0, hit = 0, cols = 0, colHit = 0;
        for (int x = x0; x < x1; x += step) {
            int c = 0;
            for (int y = y0; y < y1; y += step) {
                int p = f.px[y * f.w + x];
                int r = (p >> 16) & 255, g = (p >> 8) & 255, b = p & 255;
                n++;
                if (r > 190 && r - g > 100 && r - b > 20 && b < 210 && g < 150) {
                    hit++;
                    c++;
                }
            }
            cols++;
            if (c >= 3) colHit++;
        }
        return new float[]{n == 0 ? 0 : (float) hit / n, cols == 0 ? 0 : (float) colHit / cols};
    }

    /** 萊萬汀's 熔火 (dragon fire) stacks: the four-petal icon left of the field operator's HP bar (layout 480,647 'M').
     *  A lit petal is pink, an unlit one grey. Returns 0-4, or -1 when the icon isn't there (another operator on the field). */
    static int fireStacks(Img f, Layout L) {
        int[] c = L.pt(480, 647, 'M');
        int d = (int) Math.round(8 * L.s);
        int lit = 0, grey = 0;
        for (int k = 0; k < 4; k++) {
            int x = c[0] + (k % 2 == 0 ? -d : d), y = c[1] + (k < 2 ? -d : d);
            int R = 0, G = 0, B = 0, n = 0;
            for (int dy = -1; dy <= 1; dy++)
                for (int dx = -1; dx <= 1; dx++) {
                    int xx = x + dx, yy = y + dy;
                    if (xx < 0 || yy < 0 || xx >= f.w || yy >= f.h) continue;
                    int q = f.px[yy * f.w + xx];
                    R += (q >> 16) & 255;
                    G += (q >> 8) & 255;
                    B += q & 255;
                    n++;
                }
            if (n == 0) continue;
            R /= n;
            G /= n;
            B /= n;
            if (R > 170 && R - G > 70 && B > 75 && B + 25 > G) lit++;
            else if (Math.max(R, Math.max(G, B)) - Math.min(R, Math.min(G, B)) < 25 && R > 35 && R < 140) grey++;
        }
        return lit + grey >= 3 ? lit : -1;
    }

    // ------------------------------------------------------------------ screen analysis (screenanalyzer.go)

    static final class Analyzer {
        final ArrayList<Frame> frames = new ArrayList<Frame>();
        final Layout L;
        final int[][] energy, character, endSkill;
        final int[] facingL, facingR, facingB, targetCenter, dodgeCompat;

        Analyzer(Layout L) {
            this.L = L;
            energy = new int[][]{L.rect(540, 600, 50, 80, 'M'), L.rect(615, 600, 50, 80, 'M'), L.rect(690, 600, 50, 80, 'M')};
            character = new int[][]{L.rect(865, 50, 100, 100, 'R'), L.rect(965, 50, 100, 100, 'R'), L.rect(1065, 50, 100, 100, 'R'), L.rect(1165, 50, 100, 100, 'R')};
            endSkill = new int[][]{L.rect(858, 575, 57, 105, 'R'), L.rect(844, 472, 54, 103, 'R'), L.rect(905, 386, 57, 107, 'R'), L.rect(1003, 362, 57, 106, 'R')};
            facingL = L.rect(330, 200, 320, 400, 'M');
            facingR = L.rect(650, 200, 320, 400, 'M');
            facingB = L.rect(330, 480, 640, 150, 'M');
            targetCenter = L.rect(340, 0, 600, 720, 'M');
            dodgeCompat = L.rect(500, 265, 280, 325, 'M');
        }

        void add(long now, List<D> d) {
            frames.add(new Frame(now, d));
            while (!frames.isEmpty() && now - frames.get(0).t > 30000) frames.remove(0);
        }

        static boolean hit(D d, int[] r) {
            return r == null || (d.x < r[0] + r[2] && r[0] < d.x + d.w && d.y < r[1] + r[3] && r[1] < d.y + d.h);
        }

        boolean inFrames(String label, int n, boolean unused, int[] region) {
            int total = 0, matched = 0;
            for (int fi = frames.size() - 1; fi >= 0 && total < n; fi--) {
                total++;
                for (D d : frames.get(fi).d) {
                    if (unused && d.used) continue;
                    if (!hit(d, region)) continue;
                    if (d.label.equals(label)) {
                        matched++;
                        break;
                    }
                }
            }
            if (matched == 0) return false;
            return !(total > 1 && matched * 2 <= total);
        }

        boolean inDuration(String label, long ms, int[] region) {
            long cut = System.currentTimeMillis() - ms;
            for (int fi = frames.size() - 1; fi >= 0; fi--) {
                if (frames.get(fi).t < cut) break;
                for (D d : frames.get(fi).d) if (d.label.equals(label) && hit(d, region)) return true;
            }
            return false;
        }

        void markUsed(String label) {
            for (Frame f : frames) for (D d : f.d) if (d.label.equals(label)) d.used = true;
        }

        int energyLevel(boolean unused) {
            int lv = 0;
            for (int[] r : energy) if (inFrames("EnergyLevelFull", 5, unused, r)) lv++;
            if (lv > 0) return lv;
            return inFrames("EnergyLevelEmpty", 5, unused, energy[0]) ? 0 : -1;
        }

        boolean facingLeft() { return inFrames("EnemyFacing", 3, false, facingL); }
        boolean facingRight() { return inFrames("EnemyFacing", 3, false, facingR); }
        boolean facingBack() { return inFrames("EnemyFacing", 3, false, facingB); }
        boolean target() { return inDuration("EnemyTarget", 5000, null); }
        boolean locked() { return inFrames("EnemyLocked", 1, false, null); }
        boolean lockedReliable() { return inFrames("EnemyLocked", 5, false, null); }
        boolean dodge() { return inFrames("EnemyDodge", 1, false, null); }
        boolean groundDodge() { return inFrames("EnemyAttackGroundDodge", 1, false, null); }
        boolean accumulating(boolean unused) { return inFrames("EnemyAccumulatingPower", 3, unused, null); }
        boolean comboActive() { return inFrames("CharacterComboActive", 1, false, null); }
        boolean level() { return inFrames("CharacterLevel", 5, false, null); }
        boolean boss() { return inDuration("EnemyBossHealth", 3000, null); }

        boolean dodgeCompat() {
            if (frames.isEmpty()) return false;
            for (D d : frames.get(frames.size() - 1).d)
                if (d.label.equals("EnemyDodge")) {
                    int cx = d.x + d.w / 2, cy = d.y + d.h / 2;
                    int[] r = dodgeCompat;
                    return !(cx >= r[0] && cx < r[0] + r[2] && cy >= r[1] && cy < r[1] + r[3]);
                }
            return false;
        }

        List<Integer> slots(String label, int n, boolean unused, int[][] regions) {
            List<Integer> out = new ArrayList<Integer>();
            for (int i = 0; i < 4; i++) if (inFrames(label, n, unused, regions[i])) out.add(i + 1);
            return out;
        }

        int lastSel = 0;

        int select() {
            for (int i = 0; i < 4; i++) if (inFrames("CharacterSelect", 5, false, character[i])) return lastSel = i + 1;
            // The selected-portrait frame is often hidden by effects or status icons; the HP / energy bars still show
            // the fight HUD, so keep the last known operator rather than calling it "not in a fight".
            if (lastSel > 0 && hud()) return lastSel;
            return 0;
        }

        boolean hud() {
            for (int fi = frames.size() - 1, n = 0; fi >= 0 && n < 5; fi--, n++)
                for (D d : frames.get(fi).d)
                    if (d.label.startsWith("CharacterHealth") || d.label.startsWith("EnergyLevel") || d.label.equals("CharacterComboFull")) return true;
            return false;
        }

        List<Integer> endSkillFull(boolean unused) { return slots("EndSkillFullADB", 5, unused, endSkill); }
        List<Integer> comboFull() { return slots("CharacterComboFull", 3, false, character); }
        List<Integer> healthNormal() { return slots("CharacterHealthNormal", 3, false, character); }
        List<Integer> healthDanger() { return slots("CharacterHealthDangerous", 3, false, character); }
    }

    // ------------------------------------------------------------------ actions (resource_adb AutoFight/Action.json)

    static final int ATTACK = 0, COMBO = 1, SKILL = 2, END_SKILL = 6, LOCK = 10, DODGE = 11, SLEEP = 12, SWITCH = 13,
            BACK = 17, FORWARD = 18, LEFT = 19, RIGHT = 20, REASSERT = 21, JUMP = 22, PLUNGE = 23;

    static final class Act {
        final long at;
        final int a;

        Act(long at, int a) {
            this.at = at;
            this.a = a;
        }
    }

    // ------------------------------------------------------------------ run

    static final class Params {
        boolean attack = true, dodge = true, dodgeCompat = false, lock = true, combo = true, skill = true, endSkill = true,
                healthSwitch = true, breakPower = true, search = true;
        String chargeBreak = "skill";
        boolean chargeDodge = true;
        boolean colorDodge = true;
        double pinkRise = 0.010, pinkMin = 0.018;
        double plungeEveryS = 0;
        boolean ownerPlan = false;   // preset 主人軸: the owner's own way of playing the 42羊狼安 team (priorities, never waits)
        boolean chase = true;
        boolean asyncCapture = true;
        int reserve = 0, startOperator = 0, maxS = 180, inset = -1, intervalMs = 0, teamSize = 0;
        String[] modes = {"cycle", "cycle", "cycle", "cycle"};
        String[] roles = {"auto", "auto", "auto", "auto"};
        boolean smart = true, resetLearning = false;
        String[] rotation;  // parsed steps: "skill 2", "combo", "ult 3", "switch 1", "wait 1.5"
        String[] opener;
        int[] ultOrder = new int[0];
        int onCharge = 0, onDanger = 0;
        long ultWaitMs = 20000, comboWaitMs = 6000;
        String[] parsed;
    }

    /** Turns the owner's rotation lines (English or Chinese) into steps; returns an error or null. */
    static String parseRotation(JSONArray in, Params p) {
        String err = parseSteps(in, p);
        if (err == null) p.rotation = p.parsed;
        return err;
    }

    /** Rotations the owner asked for, by team. Slots are the portraits 1-4 at the top right. */
    static String applyPreset(String name, Params p) {
        String n = name.replace(" ", "").replace("+", "").toLowerCase(Locale.US);
        if (n.equals("主人軸") || n.equals("主人轴") || n.equals("owner") || n.equals("42羊狼安主人")) {
            // The owner's words (12/19): open with 安塔爾 + 狼衛 skills; press every combo, never wait for one;
            // 羊 (艾爾黛拉) skill right after a combo shows; in between keep 狼衛's skill going to stack fire, but not
            // spammed (his combo also adds fire and has a cooldown); at about 4 stacks of fire, 萊萬汀's skill;
            // 羊 and 狼 ultimates any time, 安塔爾's ultimate just before 萊萬汀's.
            p.ownerPlan = true;
            if (p.startOperator == 0) p.startOperator = 1;   // 萊萬汀 stays on the field (the owner's words)
            p.rotation = null;
            p.opener = null;
            p.ultOrder = new int[]{4, 1};
            p.onDanger = p.onDanger == 0 ? 2 : p.onDanger;
            if (p.teamSize == 0) p.teamSize = 4;
            return null;
        }
        if (n.equals("42羊狼安") || n.equals("laevatain") || n.equals("萊萬汀") || n.equals("莱万汀")) {
            // prydwen.gg Laevatain single-target team (Laevatain, Ardelia, Wulfgard, Antal). Final Strikes = 42 keeps attacking.
            String e = parseSteps(new JSONArray(java.util.Arrays.asList(
                    "換人 1", "技能 4", "技能 3", "等 2", "連攜", "連攜", "連攜", "等 2", "連攜", "技能 1")), p);
            if (e != null) return e;
            p.opener = p.parsed;
            e = parseSteps(new JSONArray(java.util.Arrays.asList(
                    "等 2", "連攜", "等 2", "連攜", "技能 3", "連攜", "連攜", "技能 2", "等 4", "技能 1", "連攜")), p);
            if (e != null) return e;
            p.rotation = p.parsed;
            p.ultOrder = new int[]{4, 1};
            p.onCharge = p.onCharge == 0 ? 3 : p.onCharge;   // Wulfgard's skill interrupts and doesn't use 42's points
            p.onDanger = p.onDanger == 0 ? 2 : p.onDanger;   // Ardelia heals
            if (p.teamSize == 0) p.teamSize = 4;
            return null;
        }
        return "unknown preset: " + name + " (known: 42羊狼安, 主人軸)";
    }

    static String parseSteps(JSONArray in, Params p) {
        ArrayList<String> out = new ArrayList<String>();
        for (int i = 0; i < in.length(); i++) {
            String raw = in.optString(i, "").trim();
            if (raw.isEmpty()) continue;
            String t = raw.toLowerCase(Locale.US).replace("號", "").replace("号", "").replace("秒", "").trim();
            java.util.regex.Matcher num = java.util.regex.Pattern.compile("(\\d+(?:\\.\\d+)?)").matcher(t);
            String n = num.find() ? num.group(1) : null;
            String kind;
            if (t.startsWith("skill") || t.startsWith("技能") || t.startsWith("戰技") || t.startsWith("战技")) kind = "skill";
            else if (t.startsWith("combo") || t.startsWith("連攜") || t.startsWith("连携")) kind = "combo";
            else if (t.startsWith("ult") || t.startsWith("大招") || t.startsWith("終結技") || t.startsWith("终结技")) kind = "ult";
            else if (t.startsWith("switch") || t.startsWith("換人") || t.startsWith("换人") || t.startsWith("切")) kind = "switch";
            else if (t.startsWith("wait") || t.startsWith("等")) kind = "wait";
            else return "rotation step " + (i + 1) + " not understood: " + raw;
            if (!"combo".equals(kind)) {
                if (n == null) return "rotation step " + (i + 1) + " needs a number: " + raw;
                if (!"wait".equals(kind)) {
                    int k = (int) Double.parseDouble(n);
                    if (k < 1 || k > 4) return "rotation step " + (i + 1) + ": operator must be 1-4: " + raw;
                }
                out.add(kind + " " + n);
            } else {
                out.add(kind);
            }
        }
        if (out.isEmpty()) return "rotation is empty";
        p.parsed = out.toArray(new String[0]);
        return null;
    }

    static volatile boolean running, stopFlag;
    private static volatile String last = "not run yet";

    static JSONObject text(String s) throws Exception {
        return new JSONObject().put("content", new JSONArray().put(new JSONObject().put("type", "text").put("text", s)));
    }

    static JSONObject call(String name, JSONObject a, final ScriptTools b) throws Exception {
        if (WarEcho.handles(name)) return WarEcho.call(name, a, b);
        final PhoneService svc = PhoneService.instance;
        if (svc == null) return McpServer.errorResult("accessibility service is off");
        String act = a.optString("action", "detect");
        if ("status".equals(act)) return text((running ? "running. " : "") + last);
        if ("log".equals(act)) return readLog(a);
        if ("stop".equals(act)) {
            stopFlag = true;
            return text(running ? "stopping" : "not running");
        }
        final Params p = new Params();
        p.attack = a.optBoolean("attack", true);
        p.dodge = a.optBoolean("dodge", true);
        p.lock = a.optBoolean("lock", true);
        p.search = a.optBoolean("search", true);
        p.combo = a.optBoolean("combo", true);
        p.skill = a.optBoolean("skill", true);
        p.endSkill = a.optBoolean("end_skill", true);
        p.healthSwitch = a.optBoolean("health_switch", true);
        p.breakPower = a.optBoolean("break_power", true);
        p.chargeBreak = a.optString("charge_break", "skill");
        p.chargeDodge = a.optBoolean("charge_dodge", true);
        // 6.30: off unless the 息壤 plunge is on (聂菲斯): in 狩獵 every one of 28 dodges came from purple effects,
        // and a dodge during 萊萬汀's skill or an ultimate throws away her 熔火 (owner 12-19)
        p.colorDodge = a.optBoolean("color_dodge", a.optDouble("plunge_every_s", 0) > 0);
        p.pinkRise = a.optDouble("pink_rise", 0.010);
        p.plungeEveryS = Math.max(0, a.optDouble("plunge_every_s", 0));
        p.chase = a.optBoolean("chase", true);
        p.pinkMin = a.optDouble("pink_min", 0.018);
        if (!p.chargeBreak.equals("skill") && !p.chargeBreak.equals("combo_ult"))
            return McpServer.errorResult("charge_break must be skill or combo_ult");
        p.reserve = a.optInt("reserve_skill", 0);
        p.startOperator = a.optInt("start_operator", 0);
        p.maxS = Math.max(5, a.optInt("max_s", 180));
        p.inset = a.optInt("inset", -1);
        p.intervalMs = Math.max(0, Math.min(2000, a.optInt("interval_ms", 0)));
        p.asyncCapture = a.optBoolean("async_capture", true);
        p.teamSize = Math.max(0, Math.min(4, a.optInt("team_size", 0)));
        JSONArray m = a.optJSONArray("skill_modes");
        if (m != null) for (int i = 0; i < 4 && i < m.length(); i++) p.modes[i] = m.optString(i, "cycle");
        p.smart = a.optBoolean("smart_skill", true);
        p.resetLearning = a.optBoolean("reset_learning", false);
        p.onCharge = a.optInt("on_charge", 0);
        p.ultWaitMs = Math.max(1, a.optInt("ult_wait_s", 20)) * 1000L;
        p.comboWaitMs = Math.max(1, a.optInt("combo_wait_s", 6)) * 1000L;
        p.onDanger = a.optInt("on_danger", 0);  // a preset fills these only when they are 0
        String preset = a.optString("preset", "").trim();
        if (!preset.isEmpty()) {
            String err = applyPreset(preset, p);
            if (err != null) return McpServer.errorResult(err);
        }
        JSONArray op = a.optJSONArray("opener");
        if (op != null && op.length() > 0) {
            String err = parseSteps(op, p);
            if (err != null) return McpServer.errorResult("opener: " + err);
            p.opener = p.parsed;
        }
        JSONArray uo = a.optJSONArray("ult_order");
        if (uo != null) {
            p.ultOrder = new int[uo.length()];
            for (int i = 0; i < uo.length(); i++) p.ultOrder[i] = uo.optInt(i, 0);
        }
        JSONArray rot = a.optJSONArray("rotation");
        if (rot != null && rot.length() > 0) {
            String err = parseRotation(rot, p);
            if (err != null) return McpServer.errorResult(err);
        }
        JSONArray ro = a.optJSONArray("skill_roles");
        if (ro != null) for (int i = 0; i < 4 && i < ro.length(); i++) p.roles[i] = ro.optString(i, "auto");

        long t0 = System.currentTimeMillis();
        String mk = a.optString("model", "fp32"), eng = a.optString("engine", Accel.backend);
        if (!mk.equals("fp32") && !mk.equals("int8")) return McpServer.errorResult("model must be fp32 or int8");
        if (!eng.equals("cpu") && !eng.equals("xnnpack")) return McpServer.errorResult("engine must be cpu or xnnpack");
        if (running && !(mk + "/" + eng).equals(nnKey)) return McpServer.errorResult("a fight is running with another model; stop it first");
        Nn model = model(svc, mk, eng);
        final String modelNote = mk + " on " + eng;
        long load = System.currentTimeMillis() - t0;
        if ("detect".equals(act)) {
            long c0 = System.currentTimeMillis();
            Img f = svc.scripts.screen();
            long c1 = System.currentTimeMillis();
            Layout L = new Layout(f.w, f.h, p.inset >= 0 ? p.inset : Layout.defaultInset(f.w, f.h));
            List<D> ds = detect(model, f, L, 0.3f);
            long c2 = System.currentTimeMillis();
            StringBuilder sb = new StringBuilder();
            sb.append(String.format(Locale.US, "screen %d ms, resize %d ms; ", c1 - c0, Math.max(0, c2 - c1 - model.lastMs)));
            if (load > 50) sb.append("(model loaded in ").append(load).append(" ms) ");
            sb.append(String.format(Locale.US, "%s: model %d ms, %d boxes on %dx%d:", modelNote, model.lastMs, ds.size(), f.w, f.h));
            for (D d : ds) sb.append(String.format(Locale.US, "\n%s %.2f [%d,%d,%d,%d]", d.label, d.score, d.x, d.y, d.w, d.h));
            Analyzer an = new Analyzer(L);
            an.add(System.currentTimeMillis(), ds);
            sb.append(String.format(Locale.US, "\nselected operator %d, energy %d, in fight %b", an.select(), an.energyLevel(false),
                    an.energyLevel(false) >= 0 && !an.level()));
            return text(sb.toString());
        }
        if (running) return McpServer.errorResult("already running; stop it first");
        running = true;
        stopFlag = false;
        last = "starting";
        final Nn mm = model;
        new Thread(new Runnable() {
            @Override
            public void run() {
                Fight fg = null;
                try {
                    fg = new Fight(svc, b, mm, p);
                    fg.modelName = modelNote;
                    last = fg.run();
                } catch (Throwable e) {
                    last = "error: " + e;
                } finally {
                    if (fg != null) {
                        fg.flog("END " + last);
                        fg.flogClose();
                        fg.stopProducer();
                    }
                    running = false;
                    Presence.setAiStatus("done", "自動戰鬥結束");
                }
            }
        }, "auto-fight").start();
        return text("started (auto_fight status / stop)" + (load > 50 ? "; model loaded in " + load + " ms" : ""));
    }

    static final class Fight {
        final PhoneService svc;
        final ScriptTools b;
        final Nn m;
        final Params p;
        volatile Layout L;
        Analyzer an;
        final ArrayList<Act> queue = new ArrayList<Act>();
        long lastDodgeAt;
        /** 6.30: no dodge until then: 萊萬汀's skill (a dodge cancels her 熔火) and any ultimate (owner: just attack) */
        long noDodgeUntil;
        boolean attackHeld;
        final StringBuilder log = new StringBuilder();
        int frames;
        long detMs, capMs, prepMs;
        long frameAt;            // when the frame now being acted on was captured
        int warnFrames, dodges;
        float pinkNow, wideNow, pinkPrev;
        int fireNow = -1;
        long lastPinkAt, lastChaseAt, lastPlungeAt;
        int chases, plunges;
        int pinkJumps, pinkDodges;
        long reactSum, reactMax;
        long lastWarnFrameAt;
        int searches;
        long lastLockedAt;
        String modelName = "";

        Fight(PhoneService svc, ScriptTools b, Nn m, Params p) {
            this.svc = svc;
            this.b = b;
            this.m = m;
            this.p = p;
            try {
                java.io.File dir = new java.io.File(svc.getFilesDir(), "fight-logs");
                dir.mkdirs();
                java.io.File[] old = dir.listFiles();
                if (old != null && old.length > 30) {   // keep the newest 30
                    java.util.Arrays.sort(old);
                    for (int i = 0; i < old.length - 30; i++) old[i].delete();
                }
                logFile = new java.io.File(dir, new java.text.SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(new java.util.Date()) + ".txt");
                flog = new java.io.BufferedWriter(new java.io.FileWriter(logFile));
                lastLogFile = logFile;
            } catch (Exception e) {
                flog = null;
            }
            fightT0 = System.currentTimeMillis();
        }

        java.io.File logFile;
        java.io.BufferedWriter flog;
        long fightT0;

        /** One line in this fight's log file (what was seen, what was done and why), for finding out later why something was missed. */
        void flog(String line) {
            if (flog == null) return;
            try {
                flog.write(String.format(Locale.US, "%7.2f %s%n", (System.currentTimeMillis() - fightT0) / 1000.0, line));
            } catch (Exception ignored) {
            }
        }

        void flogClose() {
            if (flog == null) return;
            try {
                flog.close();
            } catch (Exception ignored) {
            }
            flog = null;
        }

        void enqueue(long at, int a) {
            queue.add(new Act(at, a));
            Collections.sort(queue, new Comparator<Act>() {
                @Override
                public int compare(Act x, Act y) {
                    return x.at < y.at ? -1 : x.at > y.at ? 1 : 0;
                }
            });
            if (a == DODGE || a == BACK || a == FORWARD || a == LEFT || a == RIGHT) lastDodgeAt = System.currentTimeMillis();
        }

        /** One finished frame from the capture thread. */
        static final class Shot {
            long seq, at, t, cap, prep, det;
            int w, h;
            List<D> ds;
            float pink, wide;
            int fire = -1;
        }

        final Object shotLock = new Object();
        Shot shot;
        long usedSeq;
        Thread producer;
        volatile boolean producing;
        volatile Exception producerError;

        void startProducer() {
            if (!p.asyncCapture || producer != null) return;
            producing = true;
            producer = new Thread(new Runnable() {
                @Override
                public void run() {
                    long seq = 0, lastAt = 0;
                    try {
                        while (producing && !stopFlag) {
                            long now = System.currentTimeMillis();
                            if (p.intervalMs > 0 && now - lastAt < p.intervalMs) Thread.sleep(p.intervalMs - (now - lastAt));
                            lastAt = System.currentTimeMillis();
                            long c0 = System.currentTimeMillis();
                            Img f = svc.scripts.screen();
                            long c1 = System.currentTimeMillis();
                            Layout l = L;
                            if (l == null || l.h != f.h) l = new Layout(f.w, f.h, p.inset >= 0 ? p.inset : Layout.defaultInset(f.w, f.h));
                            List<D> ds = detect(m, f, l, 0.3f);
                            Shot s = new Shot();
                            s.seq = ++seq;
                            s.at = c1;
                            s.t = System.currentTimeMillis();
                            s.cap = c1 - c0;
                            s.det = m.lastMs;
                            s.prep = Math.max(0, s.t - c1 - m.lastMs);
                            s.w = f.w;
                            s.h = f.h;
                            s.ds = ds;
                            float[] pk = pinkShare(f);
                            s.pink = pk[0];
                            s.wide = pk[1];
                            s.fire = fireStacks(f, new Layout(f.w, f.h, p.inset >= 0 ? p.inset : Layout.defaultInset(f.w, f.h)));
                            synchronized (shotLock) {
                                shot = s;
                                shotLock.notifyAll();
                            }
                        }
                    } catch (Exception e) {
                        producerError = e;
                        synchronized (shotLock) {
                            shotLock.notifyAll();
                        }
                    }
                }
            }, "fight-capture");
            producer.start();
        }

        void stopProducer() {
            producing = false;
            if (producer != null) {
                try {
                    producer.join(3000);
                } catch (InterruptedException ignored) {
                }
                producer = null;
            }
        }

        int stalls;
        long stalledMs;
        long[] seenAt = new long[5];
        boolean[] downLogged = new boolean[5];
        long fightStart;

        /** An operator whose portrait has shown no HP bar for 6 s is down (its portrait is crossed out). */
        boolean down(int op, long now) {
            if (op < 1 || op > 4) return false;
            return now - fightStart > 6000 && now - seenAt[op] > 6000;
        }

        void markDown(int op) {
            if (!downLogged[op]) {
                downLogged[op] = true;
                log.append("operator ").append(op).append(" down; ");
            }
        }

        boolean capture() throws Exception {
            if (producer != null) {
                Shot s;
                synchronized (shotLock) {
                    long t0 = System.currentTimeMillis(), until = t0 + 20000;
                    while ((shot == null || shot.seq == usedSeq) && producerError == null && !stopFlag) {
                        long left = until - System.currentTimeMillis();
                        if (left <= 0) {
                            // the phone is short of memory and the capture thread is stalled: wait, don't end the fight
                            stalls++;
                            stalledMs += System.currentTimeMillis() - t0;
                            if (stalledMs > 90000) throw new Exception("no new screen frame (stalled " + stalledMs / 1000 + " s in all)");
                            return false;
                        }
                        shotLock.wait(left);
                    }
                    if (System.currentTimeMillis() - t0 > 3000) {
                        stalls++;
                        stalledMs += System.currentTimeMillis() - t0;
                    }
                    if (producerError != null) throw producerError;
                    s = shot;
                }
                if (s == null) return false;
                usedSeq = s.seq;
                if (L == null || L.h != s.h) {
                    L = new Layout(s.w, s.h, p.inset >= 0 ? p.inset : Layout.defaultInset(s.w, s.h));
                    if (an == null) an = new Analyzer(L);
                }
                an.add(s.t, s.ds);
                pinkNow = s.pink;
                wideNow = s.wide;
                fireNow = s.fire;
                frames++;
                detMs += s.det;
                capMs += s.cap;
                prepMs += s.prep;
                frameAt = s.at;
                return true;
            }
            long c0 = System.currentTimeMillis();
            Img f = svc.scripts.screen();
            long c1 = System.currentTimeMillis();
            if (L == null || L.h != f.h) {
                L = new Layout(f.w, f.h, p.inset >= 0 ? p.inset : Layout.defaultInset(f.w, f.h));
                if (an == null) an = new Analyzer(L);
            }
            List<D> ds = detect(m, f, L, 0.3f);
            an.add(System.currentTimeMillis(), ds);
            float[] pk2 = pinkShare(f);
            pinkNow = pk2[0];
            wideNow = pk2[1];
            fireNow = fireStacks(f, L);
            frames++;
            detMs += m.lastMs;
            capMs += c1 - c0;
            prepMs += Math.max(0, System.currentTimeMillis() - c1 - m.lastMs);
            frameAt = c1;
            return true;
        }

        void tap(double x, double y, char anchor) throws Exception {
            int[] q = L.pt(x, y, anchor);
            b.callTool("tap", new JSONObject().put("x", q[0]).put("y", q[1]));
        }

        void attackDown() throws Exception {
            int[] q = L.pt(1051, 554, 'R');
            b.callTool("touch_down", new JSONObject().put("finger", "fight_atk").put("x", q[0]).put("y", q[1]));
            attackHeld = true;
        }

        void attackUp() {
            try {
                b.callTool("touch_up", new JSONObject().put("finger", "fight_atk"));
            } catch (Exception ignored) {
            }
            attackHeld = false;
        }

        /** Joystick push in one direction (0 = forward), a dodge, then release. */
        void move(double deg) throws Exception {
            int[] c = L.pt(195, 551, 'L');
            int r = (int) Math.round(60 * L.s);
            b.callTool("touch_down", new JSONObject().put("finger", "fight_stick").put("x", c[0]).put("y", c[1]));
            b.callTool("touch_move", new JSONObject().put("finger", "fight_stick")
                    .put("x", c[0] + (int) Math.round(Math.sin(Math.toRadians(deg)) * r))
                    .put("y", c[1] - (int) Math.round(Math.cos(Math.toRadians(deg)) * r)).put("duration_ms", 40));
            Thread.sleep(60);
            tap(1169, 625, 'R');
            Thread.sleep(80);
            b.callTool("touch_up", new JSONObject().put("finger", "fight_stick"));
        }

        /** Camera turn by dragging across the middle of the screen (400 layout px is about a quarter turn). */
        void turn(double dx) throws Exception {
            int[] a = L.pt(640 - dx / 2, 300, 'M'), c = L.pt(640 + dx / 2, 300, 'M');
            b.callTool("swipe", new JSONObject().put("x1", a[0]).put("y1", a[1]).put("x2", c[0]).put("y2", c[1]).put("duration_ms", 350));
            Thread.sleep(250);
        }

        /** Run with the joystick (0 = away from the camera, 180 = towards it) for ms. */
        void walk(double deg, long ms) throws Exception {
            int[] c = L.pt(195, 551, 'L');
            int r = (int) Math.round(60 * L.s);
            b.callTool("touch_down", new JSONObject().put("finger", "fight_stick").put("x", c[0]).put("y", c[1]));
            try {
                b.callTool("touch_move", new JSONObject().put("finger", "fight_stick")
                        .put("x", c[0] + (int) Math.round(Math.sin(Math.toRadians(deg)) * r))
                        .put("y", c[1] - (int) Math.round(Math.cos(Math.toRadians(deg)) * r)).put("duration_ms", 80));
                long t = System.currentTimeMillis();
                while (System.currentTimeMillis() - t < ms && !stopFlag) Thread.sleep(100);
            } finally {
                b.callTool("touch_up", new JSONObject().put("finger", "fight_stick"));
            }
        }

        boolean tryLock() throws Exception {
            tap(817, 648, 'R');
            long t = System.currentTimeMillis();
            while (System.currentTimeMillis() - t < 900 && !stopFlag) capture();
            return an.locked();
        }

        /** The boss' health bar is up but it cannot be locked (flying far away): run forward a little, then try to lock. */
        void chaseStep() throws Exception {
            // run towards the boss: the screen arrow says where it is when it is off screen
            boolean fb = an.facingBack(), fl = an.facingLeft(), fr = an.facingRight();
            walk(fb ? 180 : fl ? -90 : fr ? 90 : 0, 1100);
            if (tryLock()) {
                lastLockedAt = System.currentTimeMillis();
                log.append("chase: locked; ");
            }
        }

        /** Nothing to lock and no arrow to an enemy (they are far away, or the fight pushed us to the arena's edge):
         * look around in quarter turns, locking after each; then run back from where we were stuck and look again. */
        boolean search() throws Exception {
            searches++;
            boolean held = attackHeld;
            if (held) attackUp();
            try {
                for (int k = 1; k <= 4 && !stopFlag; k++) {
                    turn(400);
                    if (tryLock()) {
                        log.append("search: enemy after ").append(k).append("/4 turn; ");
                        return true;
                    }
                }
                for (int k = 0; k < 2 && !stopFlag; k++) {
                    walk(k == 0 ? 180 : 0, 2500);
                    if (tryLock()) {
                        log.append("search: enemy after running; ");
                        return true;
                    }
                    if (k == 0) for (int j = 0; j < 2; j++) {
                        turn(400);
                        if (tryLock()) {
                            log.append("search: enemy after running and turning; ");
                            return true;
                        }
                    }
                }
                log.append("search: none; ");
                return false;
            } finally {
                if (held && !stopFlag) attackDown();
            }
        }

        String actName(int a) {
            if (a == ATTACK) return "attack";
            if (a == COMBO) return "combo";
            if (a >= SKILL && a < SKILL + 4) return "skill " + (a - SKILL + 1);
            if (a >= END_SKILL && a < END_SKILL + 4) return "ult " + (a - END_SKILL + 1);
            if (a == LOCK) return "lock";
            if (a == DODGE) return "dodge";
            if (a == SLEEP) return "sleep";
            if (a >= SWITCH && a < SWITCH + 4) return "switch " + (a - SWITCH + 1);
            if (a == BACK) return "back";
            if (a == FORWARD) return "forward";
            if (a == LEFT) return "left";
            if (a == RIGHT) return "right";
            if (a == REASSERT) return "re-press attack";
            if (a == JUMP) return "high jump";
            if (a == PLUNGE) return "plunge";
            return "action " + a;
        }

        static final double[][] SKILL_BTN = {{926, 629}, {911, 525}, {975, 439}, {1072, 412}};
        static final double[][] SWITCH_BTN = {{913, 110}, {1004, 110}, {1102, 109}, {1196, 111}};

        void drain() throws Exception {
            long now = System.currentTimeMillis();
            while (!queue.isEmpty() && queue.get(0).at <= now) {
                int a = queue.remove(0).a;
                flog("DO " + actName(a));
                if (a == ATTACK) tap(1051, 554, 'R');
                else if (a == COMBO) tap(874, 423, 'R');
                else if (a >= SKILL && a < SKILL + 4) {
                    tap(SKILL_BTN[a - SKILL][0], SKILL_BTN[a - SKILL][1], 'R');
                    if (a == SKILL) noDodgeUntil = Math.max(noDodgeUntil, System.currentTimeMillis() + 2500);
                }
                else if (a >= END_SKILL && a < END_SKILL + 4) {
                    noDodgeUntil = Math.max(noDodgeUntil, System.currentTimeMillis() + 4000);
                    int[] q = L.pt(SKILL_BTN[a - END_SKILL][0], SKILL_BTN[a - END_SKILL][1], 'R');
                    b.callTool("long_press", new JSONObject().put("x", q[0]).put("y", q[1]).put("duration_ms", 1500));
                } else if (a == LOCK) tap(817, 648, 'R');
                else if (a == DODGE && System.currentTimeMillis() < noDodgeUntil) {
                    flog("WHY skip dodge: 萊萬汀 skill or an ultimate is going");
                }
                else if (a == DODGE) {
                    tap(1169, 625, 'R');
                    dodges++;
                    long r = System.currentTimeMillis() - lastWarnFrameAt;   // from the frame that showed the warning
                    if (lastWarnFrameAt > 0 && r < 10000) {
                        reactSum += r;
                        reactMax = Math.max(reactMax, r);
                    }
                }
                else if (a == JUMP) tap(1175, 277, 'R');   // 息壤 high-jump button (yellow ring, right side above the jump button)
                else if (a == PLUNGE) {
                    plunges++;
                    if (attackHeld) {
                        attackUp();
                        attackDown();
                    } else tap(1051, 554, 'R');
                }
                else if (a == SLEEP) Thread.sleep(1000);
                else if (a >= SWITCH && a < SWITCH + 4) {
                    log.append("switch to ").append(a - SWITCH + 1).append("; ");
                    tap(SWITCH_BTN[a - SWITCH][0], SWITCH_BTN[a - SWITCH][1], 'R');
                } else if (a == BACK) move(180);
                else if (a == FORWARD) move(0);
                else if (a == LEFT) move(-90);
                else if (a == RIGHT) move(90);
                else if (a == REASSERT) {
                    attackUp();
                    attackDown();
                }
            }
        }

        // ---- smart skill choice: which operator's skill sets off a combo, learned across fights
        final double[] uses = new double[4], hits = new double[4];
        int pendSlot = -1, lastSkillSlot = -1;
        long pendAt;
        boolean comboWas;

        void loadLearning() {
            android.content.SharedPreferences sp = Prefs.get(svc);
            if (p.resetLearning) sp.edit().remove("af_learn").apply();
            String v = sp.getString("af_learn", "");
            String[] parts = v.split(",");
            if (parts.length == 8) {
                for (int i = 0; i < 4; i++) {
                    uses[i] = Double.parseDouble(parts[i]) * 0.8;  // older fights count less, so a new team is learned again
                    hits[i] = Double.parseDouble(parts[4 + i]) * 0.8;
                }
            }
        }

        void saveLearning() {
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < 8; i++) sb.append(i > 0 ? "," : "").append(String.format(Locale.US, "%.2f", i < 4 ? uses[i] : hits[i - 4]));
            Prefs.get(svc).edit().putString("af_learn", sb.toString()).apply();
        }

        /** After a skill, a combo lighting up within 3 s counts for that operator. */
        void watchCombo(long now, boolean comboNow) {
            if (pendSlot >= 0) {
                if (comboNow && !comboWas && now - pendAt <= 3000) {
                    hits[pendSlot] += 1;
                    pendSlot = -1;
                } else if (now - pendAt > 3000) {
                    pendSlot = -1;
                }
            }
            comboWas = comboNow;
        }

        String learned(int count) {
            StringBuilder sb = new StringBuilder("skill→combo: ");
            for (int i = 0; i < Math.min(4, count); i++)
                sb.append(i + 1).append(String.format(Locale.US, " %.0f/%.0f", hits[i], uses[i])).append(i < count - 1 ? ", " : "; ");
            return sb.toString();
        }

        /** Picks an operator 1-4 for a skill, or 0 to keep the skill points. */
        int chooseSkill(boolean[] usedOnce, int cycle, int count, boolean interrupt, boolean danger) {
            int n = count <= 0 || count > 4 ? 4 : count;
            int best = 0;
            double bestScore = -1e9;
            for (int k = 0; k < n; k++) {
                int c = ((cycle - 1 + k) % n + n) % n;  // ties go to whoever's turn it is
                if ("never".equals(p.modes[c])) continue;
                if ("once".equals(p.modes[c]) && usedOnce[c]) continue;
                String role = p.roles[c];
                double score = 2 * (hits[c] + 0.5) / (uses[c] + 1);  // combo rate, starting from a guess of 50%
                if (uses[c] < 2) score += 0.5;                        // try everyone a few times
                if (c == lastSkillSlot && n > 1) score -= 0.3;         // spread use so more ultimates fill
                if ("heal".equals(role)) score += danger ? 6 : -5;
                if (interrupt && "break".equals(role)) score += 6;
                if (score > bestScore) {
                    bestScore = score;
                    best = c + 1;
                }
            }
            if (bestScore < -1) return 0;  // only a healer left and nobody needs healing
            if (best > 0 && "once".equals(p.modes[best - 1])) usedOnce[best - 1] = true;
            return best;
        }

        int rotIdx = 0;
        long rotStepAt = 0, lastOverride = 0;
        int rotLoops = 0;

        boolean inOpener;

        String[] steps() {
            return inOpener ? p.opener : p.rotation;
        }

        void rotNext(long now) {
            rotIdx++;
            if (rotIdx >= steps().length) {
                rotIdx = 0;
                if (inOpener) inOpener = false;
                else rotLoops++;
            }
            rotStepAt = now;
        }

        /** With a rotation: grouped ultimates (ult_order) together, other ultimates as soon as they are full. */
        void ultimates(long now, List<Integer> endFull, int count, boolean hasTarget, boolean charging) {
            if (!hasTarget || endFull.isEmpty() || now - lastUltAt < 3000) return;
            if (holdUlt(now, charging)) return;
            boolean[] full = new boolean[5];
            for (int r : endFull) {
                int opn = r + count - 4;
                if (opn >= 1 && opn <= 4) full[opn] = true;
            }
            java.util.HashSet<Integer> grouped = new java.util.HashSet<Integer>();
            for (int o : p.ultOrder) grouped.add(o);
            int main = p.ultOrder.length > 0 ? p.ultOrder[p.ultOrder.length - 1] : 0;
            long at = now;
            boolean cast = false;
            if (main >= 1 && main <= 4 && full[main]) {
                for (int o : p.ultOrder) {
                    if (o >= 1 && o <= 4 && full[o]) {
                        enqueue(at, END_SKILL + o - 1);
                        at += 2500;  // let one ultimate's animation finish before the next
                        log.append("ult ").append(o).append("; ");
                        cast = true;
                    }
                }
            } else {
                for (int o = 1; o <= 4; o++) {
                    if (full[o] && !grouped.contains(o)) {
                        enqueue(at, END_SKILL + o - 1);
                        log.append("ult ").append(o).append("; ");
                        cast = true;
                        break;
                    }
                }
            }
            if (cast) {
                an.markUsed("EndSkillFullADB");
                lastUltAt = now;
            }
        }

        long lastUltAt;
        long ultHeldSince;
        int charges, chargeUlts, chargeDodges;
        long lastChargeSeenAt;

        /** A new charge-up (red circle) seen in one frame: the charged hit lands about 1 s after the circle shows
         *  (recorded in 斬首蓄勢·殘酷), and the circle is seen 0.3-0.6 s late. If no ultimate can break it, dodge
         *  backwards now and again 0.55 s later so one dodge covers the hit. */
        void chargeDodge(long now, List<Integer> endFull, int count) {
            if (!p.chargeDodge || !an.inFrames("EnemyAccumulatingPower", 1, false, null)) return;
            boolean fresh = now - lastChargeSeenAt > 1500;
            lastChargeSeenAt = now;
            if (!fresh) return;
            boolean ultReady = false;
            if (comboUlt() && p.endSkill && now - lastUltAt >= 3000)
                for (int r : endFull) {
                    int o = r + count - 4;
                    if (o >= 1 && o <= 4 && !down(o, now)) ultReady = true;
                }
            if (ultReady || now - lastUltAt < 400) return;
            enqueue(now, BACK);
            enqueue(now + 550, BACK);
            chargeDodges++;
        }
        boolean wasCharging;

        boolean comboUlt() {
            return "combo_ult".equals(p.chargeBreak);
        }

        /** combo_ult: keep a full ultimate for the next charge-up, but not for more than 30 s. */
        boolean holdUlt(long now, boolean charging) {
            if (!comboUlt() || charging) {
                ultHeldSince = 0;
                return false;
            }
            if (ultHeldSince == 0) ultHeldSince = now;
            return now - ultHeldSince < 30000;
        }

        /** An enemy is charging: cast one full ultimate (at most one every 3 s). */
        void chargeUlt(long now, List<Integer> endFull, int count) {
            if (endFull.isEmpty() || now - lastUltAt < 3000) return;
            for (int r : endFull) {
                int o = r + count - 4;
                if (o < 1 || o > 4) continue;
                an.markUsed("EndSkillFullADB");
                enqueue(now, END_SKILL + o - 1);
                lastUltAt = now;
                ultHeldSince = 0;
                chargeUlts++;
                log.append("charge→ult ").append(o).append("; ");
                return;
            }
        }

        // ---- 主人軸: the owner's own priorities (no fixed order, nothing waits)
        int ownerOpen = 0, wolfSkills = 0;
        long lastComboSeenAt, lastWolfAt, lastSheepAt, lastOwnerSkillAt;

        long lastFieldFix;

        long lastComboTap;

        void ownerPlan(long now, int energy, boolean comboNow, boolean danger, int sel) {
            if (comboNow) lastComboSeenAt = now;
            // 萊萬汀 (1) is the one on the field: switch back whenever someone else is
            if (sel >= 1 && sel != 1 && !down(1, now) && now - lastFieldFix >= 3000) {
                lastFieldFix = now;
                enqueue(now, SWITCH);
                log.append("field→1; ");
                flog("WHY switch 1: operator " + sel + " is on the field, 萊萬汀 should be");
            }
            // the owner presses every combo: when the model doesn't see one lit, still tap the combo button now and
            // then (it does nothing when no combo is up), so a missed detection doesn't leave a combo unused
            if (!comboNow && now - lastComboTap >= 1500) {
                lastComboTap = now;
                enqueue(now, COMBO);
            }
            if (energy < 1 || now - lastOwnerSkillAt < 700) return;
            int slot = 0;
            String why = null;
            if (ownerOpen < 2) {                                   // opener: 安塔爾, then 狼衛
                slot = ownerOpen == 0 ? 4 : 3;
                ownerOpen++;
                why = "open";
            } else if (fireNow >= 4 && !down(1, now)) {
                slot = 1;                                         // 4 stacks of 熔火: 萊萬汀's skill
                wolfSkills = 0;
                why = "fire 4";
            } else if (danger && p.onDanger >= 1 && !down(p.onDanger, now) && now - lastSheepAt >= 4000) {
                slot = p.onDanger;
                why = "danger";
            } else if (now - lastComboSeenAt < 1500 && now - lastSheepAt >= 8000 && !down(2, now)) {
                slot = 2;                                         // 羊's skill right after a combo: longer, stronger buff
                why = "after combo";
            } else if (fireNow < 0 && wolfSkills >= 3 && !down(1, now)) {
                slot = 1;                                         // icon not seen: guess from 狼衛's skills
                wolfSkills = 0;
                why = "fire guessed";
            } else if (fireNow < 4 && now - lastWolfAt >= 4000 && !down(3, now)) {
                slot = 3;                                         // keep stacking fire, not spammed
                wolfSkills++;
                lastWolfAt = now;
                why = "fire " + fireNow + "<4";
            }
            if (slot == 0) return;
            if (slot == 2) lastSheepAt = now;
            useSkill(now, slot);
            an.markUsed("EnergyLevelFull");
            lastOwnerSkillAt = now;
            log.append("skill ").append(slot).append(" (").append(why).append("); ");
            flog("WHY skill " + slot + ": " + why + " (energy " + energy + ")");
            if (log.length() > 1500) log.delete(0, log.length() - 1200);
        }

        /** One look at the current rotation step; does it when its condition holds. */
        void rotation(long now, int energy, List<Integer> endFull, boolean comboNow, boolean interrupt, boolean danger, int count) {
            if (rotStepAt == 0) rotStepAt = now;
            if (comboUlt() && interrupt) {  // battle skills can't break this charge: combo (pressed by the automatic rule) + ultimate
                chargeUlt(now, endFull, count);
                return;
            }
            // the owner's overrides come first, at most once every 2 s
            if (now - lastOverride >= 2000 && energy >= 1) {
                if (interrupt && !comboUlt() && p.onCharge >= 1 && p.onCharge <= 4 && !down(p.onCharge, now)) {
                    useSkill(now, p.onCharge);
                    lastOverride = now;
                    log.append("charge→skill ").append(p.onCharge).append("; ");
                    return;
                }
                if (danger && p.onDanger >= 1 && p.onDanger <= 4 && !down(p.onDanger, now)) {
                    useSkill(now, p.onDanger);
                    lastOverride = now;
                    log.append("danger→skill ").append(p.onDanger).append("; ");
                    return;
                }
            }
            String step = steps()[rotIdx];
            String[] w = step.split(" ");
            long el = now - rotStepAt;
            if (w.length > 1 && ("skill".equals(w[0]) || "ult".equals(w[0]) || "switch".equals(w[0]))) {
                int who = Integer.parseInt(w[1]);
                if (down(who, now)) {
                    markDown(who);
                    rotNext(now);
                    return;
                }
            }
            if ("skill".equals(w[0])) {
                if (energy >= 1) {
                    useSkill(now, Integer.parseInt(w[1]));
                    an.markUsed("EnergyLevelFull");
                    rotNext(now);
                }
            } else if ("combo".equals(w[0])) {
                if (comboNow) {  // the combo itself is pressed by the automatic rule
                    rotNext(now);
                } else if (el > p.comboWaitMs) {
                    log.append("no combo at step ").append(rotIdx + 1).append(inOpener ? " of opener" : "").append("; ");
                    rotNext(now);
                }
            } else if ("ult".equals(w[0])) {
                int op = Integer.parseInt(w[1]);
                int region = op - count + 4;  // the ultimate buttons hang from the right, like MaaEnd's mapping
                if (endFull.contains(region)) {
                    an.markUsed("EndSkillFullADB");
                    enqueue(now, END_SKILL + op - 1);
                    rotNext(now);
                } else if (el > p.ultWaitMs) {
                    log.append("ult ").append(op).append(" not full at step ").append(rotIdx + 1).append("; ");
                    rotNext(now);
                }
            } else if ("switch".equals(w[0])) {
                enqueue(now, SWITCH + Integer.parseInt(w[1]) - 1);
                rotNext(now);
            } else if ("wait".equals(w[0])) {
                if (el >= (long) (Double.parseDouble(w[1]) * 1000)) rotNext(now);
            }
        }

        void useSkill(long now, int slot) {
            enqueue(now, SKILL + slot - 1);
            uses[slot - 1] += 1;
            pendSlot = slot - 1;
            pendAt = now;
            lastSkillSlot = slot - 1;
        }

        int[] pickSkill(boolean[] usedOnce, int cycle, int count) {
            int n = count <= 0 || count > 4 ? 4 : count;
            for (int i = 0; i < n; i++) {
                int c = ((cycle - 1 + i) % n + n) % n;
                if ("never".equals(p.modes[c])) continue;
                if ("once".equals(p.modes[c])) {
                    if (usedOnce[c]) continue;
                    usedOnce[c] = true;
                }
                return new int[]{c + 1, c + 2};
            }
            return null;
        }

        String run() throws Exception {
            long start = System.currentTimeMillis(), end = start + p.maxS * 1000L;
            Presence.setAiStatus("working", "自動戰鬥中");
            long overSince = 0, pauseStart = 0, noLockStart = 0, lastLockAttempt = 0, lastReassert = start, lastCap = 0;
            int noLockFrames = 0;
            int lockStage = -1;
            boolean firstNoLock = true;
            int count = -1, cycle = 1;
            boolean[] usedOnce = new boolean[4];
            lastDodgeAt = start;
            lastLockedAt = start;
            String why = "stopped";
            if (p.smart) loadLearning();
            inOpener = p.opener != null && p.rotation != null;
            capture();   // first frame on this thread: sets up the layout and analyzer
            startProducer();
            if (p.startOperator >= 1 && p.startOperator <= 4) {
                tap(SWITCH_BTN[p.startOperator - 1][0], SWITCH_BTN[p.startOperator - 1][1], 'R');
                log.append("start operator ").append(p.startOperator).append("; ");
            }
            if (p.attack) attackDown();
            try {
                while (true) {
                    if (stopFlag) break;
                    long now = System.currentTimeMillis();
                    if (now > end) {
                        why = "time limit " + p.maxS + " s";
                        break;
                    }
                    if (producer == null && p.intervalMs > 0 && now - lastCap < p.intervalMs) Thread.sleep(p.intervalMs - (now - lastCap));
                    lastCap = System.currentTimeMillis();
                    if (!capture()) continue;
                    if (frames % 20 == 0) last = String.format(Locale.US, "fighting: %d frames (screen %d, resize %d, model %d ms each; %s), "
                            + "%d warning frames, %d dodges, %d charge-ups (%d dodged), colour: %d jumps %d dodges (pink %.3f wide %.2f), chase %d, plunges %d. %s", frames, capMs / frames, prepMs / frames, detMs / frames, modelName, warnFrames, dodges, charges, chargeDodges, pinkJumps, pinkDodges, pinkNow, wideNow, chases, plunges, log);
                    now = System.currentTimeMillis();
                    int sel = an.select();
                    if (sel == 0) { // not in the fight HUD (ultimate animation, menu, result screen)
                        noLockStart = now;
                        lockStage = -1;
                        if (pauseStart == 0) pauseStart = now;
                        if (now - pauseStart >= 25000) {  // portrait check can miss for a while (status icons, ultimates)
                            why = "no fight screen for 25 s";
                            break;
                        }
                        continue;
                    }
                    pauseStart = 0;
                    List<Integer> comboFull = an.comboFull();
                    if (an.level() && !an.target() && !an.facingLeft() && !an.facingRight() && !an.facingBack() && comboFull.isEmpty() && !an.boss()) {
                        // a boss fight can show this for a moment (an operator goes down, the target is lost): only a steady 4 s is the end
                        if (overSince == 0) overSince = now;
                        if (now - overSince >= 4000) {
                            why = "fight over";
                            break;
                        }
                    } else overSince = 0;
                    List<Integer> hn = an.healthNormal(), hd = an.healthDanger();
                    if (count == -1) {
                        count = p.teamSize > 0 ? p.teamSize : Math.max(hn.size() + hd.size(), comboFull.size());
                        if (count <= 0) count = 4;
                        log.append(count).append(" operators; ");
                        fightStart = now;
                        for (int o = 1; o <= 4; o++) seenAt[o] = now;
                    }
                    for (int r : hn) if (r + count - 4 >= 1) seenAt[r + count - 4] = now;
                    for (int r : hd) if (r + count - 4 >= 1) seenAt[r + count - 4] = now;
                    if (p.dodge && (an.groundDodge() || (p.dodgeCompat ? an.dodgeCompat() : an.dodge()))) {
                        warnFrames++;
                        lastWarnFrameAt = frameAt;
                        enqueue(now, DODGE);
                    }

                    if (p.plungeEveryS > 0 && an.boss() && now - lastPlungeAt >= (long) (p.plungeEveryS * 1000)
                            && now - lastPinkAt >= 1500) {
                        lastPlungeAt = now;
                        enqueue(now, JUMP);
                        enqueue(now + 450, PLUNGE);
                    }
                    if (p.colorDodge) {
                        float rise = pinkNow - pinkPrev;
                        pinkPrev = pinkNow;
                        if (pinkNow >= p.pinkMin && rise >= p.pinkRise && now - lastPinkAt >= 700) {
                            lastPinkAt = now;
                            lastWarnFrameAt = frameAt;
                            if (wideNow >= 0.55f && p.plungeEveryS > 0) {   // only stages with the 息壤 high-jump button
                                pinkJumps++;
                                enqueue(now, JUMP);
                                enqueue(now + 450, PLUNGE);
                            } else {
                                pinkDodges++;
                                enqueue(now, DODGE);
                            }
                        }
                    }

                    if (p.lock) {
                        if (!an.inFrames("CharacterSelect", 1, false, null)) {
                            noLockStart = now;
                            lockStage = -1;
                        } else if (an.locked()) {
                            lastLockedAt = now;
                            noLockStart = now;
                            noLockFrames = 0;
                            lockStage = -1;
                            firstNoLock = false;
                            if (now - lastDodgeAt >= 5000) enqueue(now, FORWARD);
                        } else if (p.chase && an.boss() && now - lastLockedAt >= 2500 && now - lastChaseAt >= 1500) {
                            lastChaseAt = now;
                            chases++;
                            chaseStep();
                            noLockStart = 0;
                            noLockFrames = 0;
                            lockStage = -1;
                            continue;
                        } else if (p.search && now - lastLockedAt >= 8000 && searches < 40
                                && !an.facingLeft() && !an.facingRight() && !an.facingBack()) {
                            search();
                            lastLockedAt = System.currentTimeMillis();
                            noLockStart = 0;
                            noLockFrames = 0;
                            lockStage = -1;
                            firstNoLock = true;
                            continue;
                        } else {
                            noLockFrames++;
                            if (noLockStart == 0 || now - noLockStart >= 5000) {
                                noLockStart = now;
                                lockStage = -1;
                            }
                            long el = now - noLockStart;
                            if (el < 3000) {
                                if (firstNoLock) {
                                    enqueue(now, LOCK);
                                    lastLockAttempt = now;
                                    noLockFrames = 0;
                                    firstNoLock = false;
                                } else if (el >= 1000 && now - lastLockAttempt >= 1000 && noLockFrames >= 3) {
                                    enqueue(now, LOCK);
                                    lastLockAttempt = now;
                                    noLockFrames = 0;
                                }
                            } else if (lockStage < 2) {
                                boolean fb = an.facingBack(), fl = an.facingLeft(), fr = an.facingRight();
                                enqueue(now + 1, fb ? BACK : fl ? LEFT : fr ? RIGHT : FORWARD);
                                long lockAt = now + 2;
                                if (fb || fl || fr) {
                                    enqueue(now + 2, SLEEP);
                                    enqueue(now + 3, SLEEP);
                                    lockAt = now + 4;
                                }
                                enqueue(lockAt, LOCK);
                                lastLockAttempt = lockAt;
                                noLockFrames = 0;
                                lockStage = 2;
                            }
                        }
                    }
                    boolean hasTarget = !p.lock || an.locked();
                    if (p.healthSwitch && hd.contains(sel) && !hn.isEmpty()) enqueue(now + 1, SWITCH + hn.get(0) - 1);

                    List<Integer> endFull = an.endSkillFull(true);
                    int energy = an.energyLevel(true);
                    boolean comboNow = an.comboActive();
                    watchCombo(now, comboNow);
                    if (p.combo && comboNow) enqueue(now, COMBO);
                    boolean charging = p.breakPower && an.accumulating(true);
                    if (charging && !wasCharging) charges++;
                    wasCharging = charging;
                    if (comboUlt() && charging && p.endSkill && p.rotation == null) chargeUlt(now, endFull, count);
                    else if (p.rotation == null && !p.ownerPlan && p.endSkill && hasTarget && !endFull.isEmpty() && !holdUlt(now, charging)
                            && now - lastUltAt >= 3000) {
                        an.markUsed("EndSkillFullADB");
                        int idx = endFull.get(0);
                        if (idx >= 5 - count) {
                            enqueue(now, END_SKILL + idx + count - 4 - 1);
                            lastUltAt = now;
                        }
                    }
                    chargeDodge(now, endFull, count);
                    boolean danger = !hd.isEmpty();
                    flog(String.format(Locale.US, "SEE sel=%d energy=%d fire=%d combo=%s comboFull=%s ultFull=%s lock=%s boss=%s charge=%s hpLow=%s pink=%.3f",
                            sel, energy, fireNow, comboNow ? "lit" : "-", comboFull, endFull, an.locked() ? "y" : "n", an.boss() ? "y" : "n",
                            charging ? "y" : "n", hd, pinkNow));
                    if (p.ownerPlan) {
                        ownerPlan(now, energy, comboNow, danger, sel);
                        if (p.endSkill) ultimates(now, endFull, count, hasTarget, charging);
                    } else if (p.rotation != null) {
                        rotation(now, energy, endFull, comboNow, charging, danger, count);
                        if (p.endSkill) ultimates(now, endFull, count, hasTarget, charging);
                    } else if (comboUlt() && charging) {
                        // hold battle skills until the charge is over (they do nothing to a charging enemy here)
                    } else if (p.skill && energy >= 1 && p.smart) {
                        boolean interrupt = !comboUlt() && charging;
                        boolean healNeeded = false;
                        if (danger) for (int i = 0; i < 4; i++) if ("heal".equals(p.roles[i])) healNeeded = true;
                        if (interrupt || healNeeded || (energy > p.reserve && hasTarget)) {
                            int slot = chooseSkill(usedOnce, cycle, count, interrupt, danger);
                            if (slot > 0) {
                                useSkill(now, slot);
                                cycle = slot % Math.max(1, count) + 1;
                            }
                        }
                        an.markUsed("EnergyLevelFull");
                    } else if (p.skill && energy >= 1) {
                        if (charging && !comboUlt()) {
                            int[] o = pickSkill(usedOnce, cycle, count);
                            if (o != null) {
                                enqueue(now, SKILL + o[0] - 1);
                                cycle = o[1];
                            }
                        } else if (energy > p.reserve && hasTarget) {
                            int[] o = pickSkill(usedOnce, cycle, count);
                            if (o != null) {
                                enqueue(now, SKILL + o[0] - 1);
                                cycle = o[1];
                            }
                        }
                        an.markUsed("EnergyLevelFull");
                    }
                    if (p.attack && now - lastReassert >= 5000) {
                        lastReassert = now;
                        enqueue(now, REASSERT);
                    }
                    drain();
                }
            } finally {
                if (attackHeld) attackUp();
                try {
                    b.callTool("touch_up", new JSONObject().put("finger", "fight_stick"));
                } catch (Exception ignored) {
                }
            }
            try {
                if (!stopFlag) {
                    long w = System.currentTimeMillis();
                    while (System.currentTimeMillis() - w < 3000 && !stopFlag) capture();
                    if (an.lockedReliable()) tap(817, 648, 'R'); // release the lock so later steps can move freely
                }
            } finally {
                stopProducer();
            }
            if (stalls > 0) log.append("screen stalled ").append(stalls).append(" times, ").append(stalledMs / 1000).append(" s in all; ");
            if (p.rotation != null) log.append("rotation: ").append(rotLoops).append(" loops, at step ").append(rotIdx + 1).append("; ");
            if (p.smart) {
                saveLearning();
                log.append(learned(count));
            }
            long secs = (System.currentTimeMillis() - start) / 1000;
            int fr = Math.max(1, frames);
            return String.format(Locale.US, "%s after %d s, %d frames (%.1f per s; each: screen %d ms, resize %d ms, model %d ms; %s). "
                            + "dodge warnings in %d frames, %d dodges, reaction from the warning frame avg %d ms, max %d ms. "
                            + "enemy charge-ups %d, broken with an ultimate %d, dodged %d. colour: %d jumps %d dodges; chase %d; plunges %d. %s",
                    why, secs, frames, frames * 1000.0 / Math.max(1, System.currentTimeMillis() - start), capMs / fr, prepMs / fr, detMs / fr,
                    modelName, warnFrames, dodges, dodges > 0 ? reactSum / dodges : 0, reactMax, charges, chargeUlts, chargeDodges,
                    pinkJumps, pinkDodges, chases, plunges, log);
        }
    }
}
