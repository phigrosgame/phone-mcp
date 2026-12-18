package com.phonemcp;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Runs scripts written in (a subset of) MaaFramework's Pipeline protocol: a JSON object of named nodes, each with a
 * recognition (what to look for), an action (what to do when found) and next / on_error lists (where to go after).
 * Plain Java + org.json so it can be tested off the phone. Nothing in a script can run code: only the recognitions
 * and actions listed here exist.
 */
public final class Pipeline {

    /** What the engine needs from the phone. */
    public interface Device {
        /** A recent full-resolution frame of the screen. */
        Img screen() throws Exception;

        Img template(String name) throws Exception;

        Ocr ocr() throws Exception;

        /** A neural network model saved on the phone (kind detect or classify). */
        Nn model(String kind, String name) throws Exception;

        List<Elem> elements();

        /** Runs one of the phone's MCP tools; returns its MCP result. */
        JSONObject callTool(String name, JSONObject args) throws Exception;
    }

    /** A visible UI element (from the accessibility tree). */
    public static final class Elem {
        public String text = "", desc = "", id = "", cls = "", pkg = "";
        public int x, y, w, h;
        public boolean clickable;
    }

    public static final Set<String> RECOGNITIONS = new LinkedHashSet<String>(java.util.Arrays.asList(
            "DirectHit", "TemplateMatch", "ColorMatch", "OCR", "NeuralNetworkDetect", "NeuralNetworkClassify", "And", "Or", "Element", "Bar", "Var", "Motion"));
    public static final Set<String> ACTIONS = new LinkedHashSet<String>(java.util.Arrays.asList(
            "DoNothing", "Click", "LongPress", "Swipe", "MultiSwipe", "ClickKey", "InputText", "StartApp", "StopTask",
            "PhoneTool", "Log", "Steer", "SetVar", "Combo", "TouchDown", "TouchMove", "TouchUp"));

    /** Numbers shared by every running script (e.g. a movement script and an attack script), by name. */
    public static final java.util.concurrent.ConcurrentHashMap<String, Double> VARS = new java.util.concurrent.ConcurrentHashMap<String, Double>();
    private static final Set<String> NOT_SUPPORTED = new LinkedHashSet<String>(java.util.Arrays.asList(
            "FeatureMatch", "Custom", "Command", "Shell", "StopApp",
            "Scroll", "KeyDown", "KeyUp"));

    static final int DEFAULT_TIMEOUT = 20000, DEFAULT_RATE = 1000, DEFAULT_DELAY = 200;

    private final JSONObject nodes;

    public Pipeline(JSONObject nodes) {
        this.nodes = nodes;
    }

    public JSONObject nodes() {
        return nodes;
    }

    // ================================================================ parsing helpers

    /** {type, param} of a node's (or inline) recognition; supports v1 (flat) and v2 ({type, param}). */
    static Object[] recognitionOf(JSONObject holder) {
        Object r = holder.opt("recognition");
        if (r instanceof JSONObject) {
            JSONObject o = (JSONObject) r;
            return new Object[]{o.optString("type", "DirectHit"), o.optJSONObject("param") != null ? o.optJSONObject("param") : new JSONObject()};
        }
        return new Object[]{r == null ? "DirectHit" : r.toString(), holder};
    }

    static Object[] actionOf(JSONObject node) {
        Object a = node.opt("action");
        if (a instanceof JSONObject) {
            JSONObject o = (JSONObject) a;
            return new Object[]{o.optString("type", "DoNothing"), o.optJSONObject("param") != null ? o.optJSONObject("param") : new JSONObject()};
        }
        return new Object[]{a == null ? "DoNothing" : a.toString(), node};
    }

    /** An entry of next / on_error / interrupt: name plus whether to jump back afterwards. */
    static final class Ref {
        final String name;
        final boolean jumpBack;

        Ref(String name, boolean jumpBack) {
            this.name = name;
            this.jumpBack = jumpBack;
        }
    }

    static List<Ref> refs(Object v, boolean forceJumpBack) {
        List<Ref> out = new ArrayList<Ref>();
        if (v == null || v == JSONObject.NULL) return out;
        if (v instanceof JSONArray) {
            JSONArray a = (JSONArray) v;
            for (int i = 0; i < a.length(); i++) out.addAll(refs(a.opt(i), forceJumpBack));
            return out;
        }
        if (v instanceof JSONObject) {
            JSONObject o = (JSONObject) v;
            String n = o.optString("name", "");
            if (!n.isEmpty()) out.add(new Ref(n, forceJumpBack || o.optBoolean("jump_back", false)));
            return out;
        }
        String s = v.toString().trim();
        boolean jb = forceJumpBack;
        while (s.startsWith("[")) {
            int e = s.indexOf(']');
            if (e < 0) break;
            String attr = s.substring(1, e).trim();
            if (attr.equalsIgnoreCase("JumpBack")) jb = true;
            else throw new IllegalArgumentException("node attribute [" + attr + "] is not supported (only [JumpBack])");
            s = s.substring(e + 1).trim();
        }
        if (!s.isEmpty()) out.add(new Ref(s, jb));
        return out;
    }

    static int[] intArray(Object v) {
        if (!(v instanceof JSONArray)) return null;
        JSONArray a = (JSONArray) v;
        int[] r = new int[a.length()];
        for (int i = 0; i < r.length; i++) r[i] = (int) Math.round(a.optDouble(i, 0));
        return r;
    }

    static List<String> strings(Object v) {
        List<String> out = new ArrayList<String>();
        if (v instanceof JSONArray) {
            JSONArray a = (JSONArray) v;
            for (int i = 0; i < a.length(); i++) out.add(a.optString(i));
        } else if (v != null && v != JSONObject.NULL) out.add(v.toString());
        return out;
    }

    // ================================================================ validation

    /** Checks a pipeline. Returns warnings; throws IllegalArgumentException listing every error. */
    public static List<String> validate(JSONObject p, Set<String> knownTemplates) {
        List<String> errors = new ArrayList<String>(), warnings = new ArrayList<String>();
        if (p.length() == 0) errors.add("the pipeline has no nodes");
        if (p.length() > 500) errors.add("too many nodes (max 500)");
        Iterator<String> it = p.keys();
        while (it.hasNext()) {
            String name = it.next();
            if (name.startsWith("$")) continue;
            Object o = p.opt(name);
            if (!(o instanceof JSONObject)) {
                errors.add(name + ": a node must be a JSON object");
                continue;
            }
            JSONObject n = (JSONObject) o;
            try {
                checkRecognition(name, n, p, knownTemplates, errors, warnings, 0);
                Object[] act = actionOf(n);
                String at = (String) act[0];
                JSONObject ap = (JSONObject) act[1];
                if (NOT_SUPPORTED.contains(at)) errors.add(name + ": action " + at + " is not supported here");
                else if (!ACTIONS.contains(at)) errors.add(name + ": unknown action " + at);
                if ("InputText".equals(at) && !ap.has("input_text")) errors.add(name + ": InputText needs input_text");
                if ("StartApp".equals(at) && !ap.has("package")) errors.add(name + ": StartApp needs package");
                if ("ClickKey".equals(at) && !ap.has("key")) errors.add(name + ": ClickKey needs key");
                if ("MultiSwipe".equals(at) && ap.optJSONArray("swipes") == null) errors.add(name + ": MultiSwipe needs swipes");
                if ("PhoneTool".equals(at) && ap.optString("tool", "").isEmpty()) errors.add(name + ": PhoneTool needs tool");
                for (String k : new String[]{"target", "begin", "end"}) {
                    Object t = ap.opt(k);
                    if (t instanceof String && !p.has((String) t)) errors.add(name + ": " + k + " refers to unknown node " + t);
                }
                for (String k : new String[]{"next", "interrupt", "on_error"}) {
                    for (Ref r : refs(n.opt(k), false)) {
                        if (!p.has(r.name)) errors.add(name + ": " + k + " refers to unknown node " + r.name);
                    }
                }
                if (n.has("interrupt")) warnings.add(name + ": interrupt is old Maa syntax; it runs as [JumpBack] entries after next");
                for (String k : new String[]{"pre_wait_freezes", "post_wait_freezes", "repeat", "anchor", "focus"}) {
                    if (n.has(k)) warnings.add(name + ": " + k + " is ignored here");
                }
            } catch (Exception e) {
                errors.add(name + ": " + e.getMessage());
            }
        }
        if (!errors.isEmpty()) throw new IllegalArgumentException(join(errors));
        return warnings;
    }

    private static void checkRecognition(String name, JSONObject holder, JSONObject p, Set<String> templates,
                                         List<String> errors, List<String> warnings, int depth) {
        if (depth > 8) {
            errors.add(name + ": And / Or nested too deep");
            return;
        }
        Object[] rec = recognitionOf(holder);
        String rt = (String) rec[0];
        JSONObject rp = (JSONObject) rec[1];
        if (NOT_SUPPORTED.contains(rt)) {
            errors.add(name + ": recognition " + rt + " is not supported here");
            return;
        }
        if (!RECOGNITIONS.contains(rt)) {
            errors.add(name + ": unknown recognition " + rt);
            return;
        }
        Object roi = rp.opt("roi");
        if (roi instanceof String && !p.has((String) roi) && !"And".equals(rt)) {
            // may be a sub_name inside an And; checked loosely
            warnings.add(name + ": roi \"" + roi + "\" is not a node name (fine if it is an And sub_name)");
        } else if (roi instanceof JSONArray && ((JSONArray) roi).length() != 4) {
            errors.add(name + ": roi must be [x, y, w, h]");
        }
        if ("TemplateMatch".equals(rt)) {
            List<String> t = strings(rp.opt("template"));
            if (t.isEmpty()) errors.add(name + ": TemplateMatch needs template");
            for (String s : t) {
                String n = stripPng(s);
                if (templates != null && !templates.contains(n)) warnings.add(name + ": template \"" + n + "\" is not saved yet (use template_save)");
            }
        } else if ("ColorMatch".equals(rt)) {
            if (!rp.has("lower") || !rp.has("upper")) errors.add(name + ": ColorMatch needs lower and upper");
            else {
                try {
                    int[][] lo = ranges(rp.opt("lower")), up = ranges(rp.opt("upper"));
                    int ch = Vision.channelCount(rp.optInt("method", Vision.RGB));
                    if (lo.length != up.length) errors.add(name + ": lower and upper need the same number of ranges");
                    for (int[] r : lo) if (r.length != ch) errors.add(name + ": each color range needs " + ch + " values");
                    int m = rp.optInt("method", Vision.RGB);
                    if (m != Vision.RGB && m != Vision.HSV && m != Vision.GRAY) errors.add(name + ": ColorMatch method must be 4 (RGB), 40 (HSV) or 6 (gray)");
                } catch (Exception e) {
                    errors.add(name + ": bad lower / upper: " + e.getMessage());
                }
            }
        } else if ("Motion".equals(rt)) {
            if (rp.optInt("step", 8) < 1 || rp.optInt("step", 8) > 64) errors.add(name + ": Motion step must be 1..64");
            double mf = rp.optDouble("max_fraction", 0.4);
            if (mf <= 0 || mf > 1) errors.add(name + ": Motion max_fraction must be in (0, 1]");
        } else if ("NeuralNetworkDetect".equals(rt) || "NeuralNetworkClassify".equals(rt)) {
            if (rp.optString("model", "").isEmpty()) errors.add(name + ": " + rt + " needs model (a name from model_list)");
            Object th = rp.opt("threshold");
            if (th instanceof JSONArray && ((JSONArray) th).length() != strings(rp.opt("expected")).size())
                errors.add(name + ": threshold list must be as long as expected");
        } else if ("OCR".equals(rt)) {
            for (String e : strings(rp.opt("expected"))) {
                try {
                    Pattern.compile(e);
                } catch (Exception ex) {
                    errors.add(name + ": expected \"" + e + "\" is not a valid regex");
                }
            }
        } else if ("And".equals(rt) || "Or".equals(rt)) {
            JSONArray subs = rp.optJSONArray("And".equals(rt) ? "all_of" : "any_of");
            if (subs == null || subs.length() == 0) {
                errors.add(name + ": " + rt + " needs " + ("And".equals(rt) ? "all_of" : "any_of"));
                return;
            }
            for (int i = 0; i < subs.length(); i++) {
                Object s = subs.opt(i);
                if (s instanceof String) {
                    if (!p.has((String) s)) errors.add(name + ": refers to unknown node " + s);
                } else if (s instanceof JSONObject) {
                    checkRecognition(name, (JSONObject) s, p, templates, errors, warnings, depth + 1);
                } else errors.add(name + ": sub-recognitions must be node names or objects");
            }
        }
    }

    /**
     * The node to start at when none is given. Clients may reorder JSON keys (e.g. sort them), so "the first node"
     * is not reliable: use a node named start / entry / main, else the only node nobody jumps to, else the first.
     */
    public static String guessEntry(JSONObject p) {
        List<String> names = new ArrayList<String>();
        Iterator<String> it = p.keys();
        while (it.hasNext()) {
            String k = it.next();
            if (!k.startsWith("$")) names.add(k);
        }
        if (names.isEmpty()) return "";
        if (p.has("$entry") && p.has(p.optString("$entry"))) return p.optString("$entry");
        for (String want : new String[]{"start", "entry", "main", "Start", "Entry", "Main", "START"}) {
            if (p.has(want)) return want;
        }
        Set<String> targets = new java.util.HashSet<String>();
        for (String k : names) {
            JSONObject n = p.optJSONObject(k);
            if (n == null) continue;
            for (String key : new String[]{"next", "on_error", "interrupt"}) {
                try {
                    for (Ref r : refs(n.opt(key), false)) if (!r.name.equals(k)) targets.add(r.name);
                } catch (Exception ignored) {
                }
            }
        }
        List<String> roots = new ArrayList<String>();
        for (String k : names) if (!targets.contains(k)) roots.add(k);
        if (roots.size() == 1) return roots.get(0);
        return names.get(0);
    }

    static String stripPng(String s) {
        s = s.trim();
        if (s.toLowerCase(Locale.ROOT).endsWith(".png")) s = s.substring(0, s.length() - 4);
        return s;
    }

    static int[][] ranges(Object v) throws JSONException {
        JSONArray a = (JSONArray) v;
        if (a.length() > 0 && a.get(0) instanceof JSONArray) {
            int[][] r = new int[a.length()][];
            for (int i = 0; i < a.length(); i++) r[i] = intArray(a.get(i));
            return r;
        }
        return new int[][]{intArray(a)};
    }

    private static String join(List<String> l) {
        StringBuilder sb = new StringBuilder();
        for (String s : l) sb.append(sb.length() > 0 ? "\n" : "").append(s);
        return sb.toString();
    }

    // ================================================================ running

    public interface Listener {
        void log(String line);
    }

    /** One running (or finished) task. */
    public static final class Run implements Runnable {
        final Pipeline pipe;
        final Device dev;
        final String entry;
        final Listener listener;
        final long maxRuntimeMs;
        public final String fingerId;
        volatile boolean stopRequested;
        volatile Thread thread;
        public volatile String state = "starting", current = "", result = "";
        public volatile long startedAt, endedAt, rounds, hits, recoMs, frames;
        final Map<String, Vision.Hit> lastBox = new HashMap<String, Vision.Hit>();
        /** Fingers held by Steer actions: finger id -> where it is now. */
        final Map<String, int[]> steerHeld = new HashMap<String, int[]>();
        /** Fingers held by TouchDown actions: finger id -> where it is now. */
        final Map<String, int[]> held = new HashMap<String, int[]>();
        /** Previous small gray frame of each Motion recognition. */
        final Map<JSONObject, Blobs.Gray> motionPrev = new java.util.IdentityHashMap<JSONObject, Blobs.Gray>();
        /** Trackers of nodes with track:true, one per recognition object. */
        final Map<JSONObject, Tracker> trackers = new java.util.IdentityHashMap<JSONObject, Tracker>();
        final Map<String, Integer> hitCount = new HashMap<String, Integer>();
        private Img frame;

        public Run(Pipeline pipe, Device dev, String entry, long maxRuntimeMs, String fingerId, Listener l) {
            this.pipe = pipe;
            this.dev = dev;
            this.entry = entry;
            this.maxRuntimeMs = maxRuntimeMs;
            this.fingerId = fingerId;
            this.listener = l;
        }

        public void stop() {
            stopRequested = true;
            Thread t = thread;
            if (t != null) t.interrupt();
        }

        public boolean isAlive() {
            return "running".equals(state) || "starting".equals(state);
        }

        void log(String s) {
            if (listener != null) listener.log(s);
        }

        private void checkStop() throws InterruptedException {
            if (stopRequested || Thread.currentThread().isInterrupted()) throw new InterruptedException();
            if (maxRuntimeMs > 0 && System.currentTimeMillis() - startedAt > maxRuntimeMs) {
                throw new TimeLimit();
            }
        }

        static final class TimeLimit extends InterruptedException {
        }

        private void sleep(long ms) throws InterruptedException {
            if (ms <= 0) return;
            long end = System.currentTimeMillis() + ms;
            while (true) {
                checkStop();
                long left = end - System.currentTimeMillis();
                if (left <= 0) return;
                Thread.sleep(Math.min(left, 200));
            }
        }

        JSONObject node(String name) {
            JSONObject n = pipe.nodes.optJSONObject(name);
            if (n == null) throw new IllegalArgumentException("unknown node " + name);
            return n;
        }

        private Img lastRoundFrame;

        Img frame() throws Exception {
            if (frame == null) {
                frame = dev.screen();
                frames++;
            }
            return frame;
        }

        @Override
        public void run() {
            thread = Thread.currentThread();
            startedAt = System.currentTimeMillis();
            state = "running";
            log("start at " + entry);
            try {
                result = execute();
                state = "finished";
            } catch (TimeLimit e) {
                state = "stopped";
                result = "time limit reached";
            } catch (InterruptedException e) {
                state = "stopped";
                result = "stopped";
            } catch (Throwable e) {
                state = "failed";
                result = e.getClass().getSimpleName() + ": " + e.getMessage();
            } finally {
                endedAt = System.currentTimeMillis();
                try {
                    // never leave a finger of this script held down
                    dev.callTool("touch_up", new JSONObject().put("finger", fingerId));
                } catch (Throwable ignored) {
                }
                for (String f : new ArrayList<String>(steerHeld.keySet())) {
                    try {
                        dev.callTool("touch_up", new JSONObject().put("finger", f));
                    } catch (Throwable ignored) {
                    }
                }
                steerHeld.clear();
                for (String f : new ArrayList<String>(held.keySet())) {
                    try {
                        dev.callTool("touch_up", new JSONObject().put("finger", f));
                    } catch (Throwable ignored) {
                    }
                }
                held.clear();
                log(state + ": " + result + String.format(Locale.US, " (%d rounds, %d hits, %.0f ms avg recognition)",
                        rounds, hits, rounds == 0 ? 0.0 : (double) recoMs / rounds));
            }
        }

        private static final class Frame {
            final List<Ref> list, onError;
            final long timeout;
            final int rate;

            Frame(List<Ref> list, List<Ref> onError, long timeout, int rate) {
                this.list = list;
                this.onError = onError;
                this.timeout = timeout;
                this.rate = rate;
            }
        }

        private String execute() throws Exception {
            JSONObject e = node(entry);
            Frame cur = new Frame(Collections.singletonList(new Ref(entry, false)), new ArrayList<Ref>(),
                    e.optLong("timeout", DEFAULT_TIMEOUT), e.optInt("rate_limit", DEFAULT_RATE));
            Deque<Frame> stack = new ArrayDeque<Frame>();
            boolean usedOnError = false;
            while (true) {
                long since = System.currentTimeMillis();
                String hitName = null;
                Vision.Hit hitBox = null;
                while (hitName == null) {
                    checkStop();
                    long roundStart = System.currentTimeMillis();
                    frame = null;
                    for (Ref r : cur.list) {
                        JSONObject n = node(r.name);
                        if (!n.optBoolean("enabled", true)) continue;
                        Integer hc = hitCount.get(r.name);
                        if (n.has("max_hit") && hc != null && hc >= n.optInt("max_hit")) continue;
                        Vision.Hit h = recognizeNode(r.name, n);
                        if (h != null) {
                            hitName = r.name;
                            hitBox = h;
                            if (r.jumpBack) stack.push(cur);
                            break;
                        }
                    }
                    rounds++;
                    recoMs += System.currentTimeMillis() - roundStart;
                    if (hitName != null) break;
                    if (cur.timeout >= 0 && System.currentTimeMillis() - since > cur.timeout) {
                        if (!cur.onError.isEmpty() && !usedOnError) {
                            log("nothing matched within " + cur.timeout + " ms; going to on_error");
                            cur = new Frame(cur.onError, new ArrayList<Ref>(), cur.timeout, cur.rate);
                            usedOnError = true;
                            since = System.currentTimeMillis();
                            continue;
                        }
                        throw new IllegalStateException("timed out: none of " + names(cur.list) + " appeared within " + cur.timeout + " ms");
                    }
                    long wait = cur.rate - (System.currentTimeMillis() - roundStart);
                    // rate_limit 0 on a still screen: the same frame would be checked again at once; wait a moment for a new one
                    if (wait <= 0 && frame != null && frame == lastRoundFrame) wait = 4;
                    lastRoundFrame = frame;
                    sleep(wait);
                }
                hits++;
                current = hitName;
                lastBox.put(hitName, hitBox);
                Integer hc = hitCount.get(hitName);
                hitCount.put(hitName, hc == null ? 1 : hc + 1);
                JSONObject n = node(hitName);
                log("hit " + hitName + " " + hitBox);

                sleep(n.optLong("pre_delay", DEFAULT_DELAY));
                boolean ok;
                String stop;
                try {
                    stop = act(hitName, n, hitBox);
                    ok = true;
                } catch (InterruptedException ie) {
                    throw ie;
                } catch (Exception ex) {
                    log("action failed in " + hitName + ": " + ex.getMessage());
                    stop = null;
                    ok = false;
                }
                if (stop != null) return stop;
                sleep(n.optLong("post_delay", DEFAULT_DELAY));

                List<Ref> onError = refs(n.opt("on_error"), false);
                if (!ok) {
                    if (onError.isEmpty()) throw new IllegalStateException("action of " + hitName + " failed");
                    cur = new Frame(onError, new ArrayList<Ref>(), n.optLong("timeout", DEFAULT_TIMEOUT), n.optInt("rate_limit", DEFAULT_RATE));
                    usedOnError = true;
                    continue;
                }
                List<Ref> next = refs(n.opt("next"), false);
                next.addAll(refs(n.opt("interrupt"), true));
                usedOnError = false;
                if (next.isEmpty()) {
                    if (stack.isEmpty()) return "done (last node " + hitName + ")";
                    cur = stack.pop();
                    continue;
                }
                cur = new Frame(next, onError, n.optLong("timeout", DEFAULT_TIMEOUT), n.optInt("rate_limit", DEFAULT_RATE));
            }
        }

        private static String names(List<Ref> l) {
            List<String> s = new ArrayList<String>();
            for (Ref r : l) s.add(r.name);
            return s.toString();
        }

        // ------------------------------------------------------------ recognition

        Vision.Hit recognizeNode(String name, JSONObject n) throws Exception {
            Object[] rec = recognitionOf(n);
            Result r = recognize((String) rec[0], (JSONObject) rec[1], new HashMap<String, List<Vision.Hit>>(), 0);
            boolean inverse = n.optBoolean("inverse", false);
            if (!inverse) return r.best;
            if (r.best != null) return null;
            int[] roi = resolveRoi((JSONObject) rec[1], null);
            Img f = frameOrNull();
            int[] b = roi != null ? roi : (f != null ? new int[]{0, 0, f.w, f.h} : new int[]{0, 0, 1, 1});
            return new Vision.Hit(b[0], b[1], b[2], b[3], 1);
        }

        private Img frameOrNull() {
            try {
                return frame();
            } catch (Exception e) {
                return null;
            }
        }

        public static final class Result {
            public List<Vision.Hit> all = new ArrayList<Vision.Hit>();
            public Vision.Hit best;
        }

        int[] resolveRoi(JSONObject p, Map<String, List<Vision.Hit>> subs) {
            Object roi = p.opt("roi");
            int[] r = null;
            if (roi instanceof JSONArray) r = intArray(roi);
            else if (roi instanceof String) {
                String s = (String) roi;
                Vision.Hit h = null;
                if (subs != null && subs.containsKey(s) && !subs.get(s).isEmpty()) h = subs.get(s).get(0);
                else if (lastBox.containsKey(s)) h = lastBox.get(s);
                if (h == null) throw new NoRoi();
                r = h.box();
            }
            int[] off = intArray(p.opt("roi_offset"));
            if (off != null && off.length == 4) {
                if (r == null) r = new int[]{0, 0, 0, 0};
                r = new int[]{r[0] + off[0], r[1] + off[1], r[2] + off[2], r[3] + off[3]};
            }
            return r;
        }

        static final class NoRoi extends RuntimeException {
        }

        /** Runs one recognition and returns all its results plus the chosen one (null = no hit). */
        public Result recognize(String type, JSONObject p, Map<String, List<Vision.Hit>> subs, int depth) throws Exception {
            Result res = new Result();
            if (depth > 8) throw new IllegalArgumentException("And / Or nested too deep");
            int[] roi;
            try {
                roi = resolveRoi(p, subs);
            } catch (NoRoi e) {
                return res; // referenced region not found: no hit
            }
            if ("DirectHit".equals(type)) {
                int[] b = roi;
                if (b == null) {
                    Img f = frame();
                    b = new int[]{0, 0, f.w, f.h};
                } else if (b[2] <= 0 || b[3] <= 0) b = frame().clampRect(b);
                res.all.add(new Vision.Hit(b[0], b[1], b[2], b[3], 1));
            } else if ("TemplateMatch".equals(type)) {
                List<String> tps = strings(p.opt("template"));
                Object th = p.opt("threshold");
                for (int i = 0; i < tps.size(); i++) {
                    double t = 0.7;
                    if (th instanceof JSONArray) t = ((JSONArray) th).optDouble(i, 0.7);
                    else if (th != null) t = p.optDouble("threshold", 0.7);
                    Img tpl = dev.template(stripPng(tps.get(i)));
                    res.all.addAll(Vision.templateMatch(frame(), roi, tpl, t, 20));
                }
            } else if ("ColorMatch".equals(type)) {
                if (p.optBoolean("connected", false)) {
                    Blobs.Opt o = blobOpt(p, 1);
                    o.minPixels = Math.max(1, p.optInt("count", 1));
                    res.all.addAll(Blobs.color(frame(), roi, p.optInt("method", Vision.RGB), ranges(p.get("lower")), ranges(p.get("upper")), o));
                } else {
                    res.all.addAll(Vision.colorMatch(frame(), roi, p.optInt("method", Vision.RGB),
                            ranges(p.get("lower")), ranges(p.get("upper")), p.optInt("count", 1), false));
                }
            } else if ("Motion".equals(type)) {
                Img f = frame();
                int step = Math.max(1, Math.min(64, p.optInt("step", 8)));
                Blobs.Gray cur = Blobs.gray(f, roi, step);
                Blobs.Gray prev;
                synchronized (motionPrev) {
                    prev = motionPrev.put(p, cur);
                }
                long maxAge = p.optLong("max_gap_ms", 1500);
                if (prev != null && cur.t - prev.t > maxAge) prev = null; // too old to compare
                Blobs.Opt o = blobOpt(p, step);
                o.minPixels = Math.max(1, p.optInt("count", step * step * 4));
                if (!p.has("merge")) o.merge = step * 3;
                Blobs.Motion m = Blobs.motion(prev, cur, p.optInt("threshold", 30), p.optDouble("max_fraction", 0.4), o, f.w, f.h);
                if (p.has("save_as")) VARS.put(p.getString("save_as"), m.changedFraction);
                res.all.addAll(m.hits);
            } else if ("OCR".equals(type)) {
                res.all.addAll(ocr(p, roi));
            } else if ("NeuralNetworkDetect".equals(type)) {
                res.all.addAll(nnDetect(p, roi));
            } else if ("NeuralNetworkClassify".equals(type)) {
                res.all.addAll(nnClassify(p, roi));
            } else if ("Element".equals(type)) {
                res.all.addAll(elements(p, roi));
            } else if ("And".equals(type)) {
                JSONArray all = p.getJSONArray("all_of");
                Map<String, List<Vision.Hit>> local = new HashMap<String, List<Vision.Hit>>(subs);
                List<Vision.Hit> chosen = new ArrayList<Vision.Hit>();
                for (int i = 0; i < all.length(); i++) {
                    Object[] sr = subRecognition(all.get(i));
                    JSONObject sp = (JSONObject) sr[1];
                    Result r = recognize((String) sr[0], sp, local, depth + 1);
                    if (r.best == null) return res;
                    chosen.add(r.best);
                    String sub = all.get(i) instanceof JSONObject ? ((JSONObject) all.get(i)).optString("sub_name", "") : "";
                    if (sub.isEmpty()) sub = sp.optString("sub_name", "");
                    if (!sub.isEmpty()) local.put(sub, Collections.singletonList(r.best));
                }
                int bi = Math.max(0, Math.min(chosen.size() - 1, p.optInt("box_index", 0)));
                res.all.add(chosen.get(bi));
            } else if ("Or".equals(type)) {
                JSONArray any = p.getJSONArray("any_of");
                for (int i = 0; i < any.length(); i++) {
                    Object[] sr = subRecognition(any.get(i));
                    Result r = recognize((String) sr[0], (JSONObject) sr[1], subs, depth + 1);
                    if (r.best != null) {
                        res.all.add(r.best);
                        break;
                    }
                }
            } else if ("Bar".equals(type)) {
                Vision.Hit h = bar(p, roi);
                double v = h.score;
                if (p.has("save_as")) VARS.put(p.getString("save_as"), v);
                if (v >= p.optDouble("min", 0) && v <= p.optDouble("max", 1)) res.all.add(h);
            } else if ("Var".equals(type)) {
                Double v = VARS.get(p.getString("name"));
                if (v != null && v >= p.optDouble("min", -Double.MAX_VALUE) && v <= p.optDouble("max", Double.MAX_VALUE)
                        && (!p.has("equals") || Math.abs(v - p.optDouble("equals")) < 1e-9)) {
                    Img f = frame();
                    Vision.Hit h = new Vision.Hit(0, 0, f.w, f.h, v);
                    h.text = String.valueOf(v);
                    res.all.add(h);
                }
            } else {
                throw new IllegalArgumentException("unsupported recognition " + type);
            }
            Tracker tracker = null;
            if (p.optBoolean("track", false) || p.optBoolean("lock", false)) {
                synchronized (trackers) {
                    tracker = trackers.get(p);
                    if (tracker == null) {
                        tracker = new Tracker(p.optLong("forget_ms", 1000));
                        trackers.put(p, tracker);
                    }
                }
                tracker.update(res.all, System.currentTimeMillis());
            }
            order(res.all, p.optString("order_by", "Horizontal"));
            int idx = p.optInt("index", 0);
            int n = res.all.size();
            if (idx < 0) idx += n;
            if (n > 0 && idx >= 0 && idx < n) res.best = res.all.get(idx);
            if (tracker != null && p.optBoolean("lock", false) && n > 0) {
                // keep the same object while it is still seen
                for (Vision.Hit h : res.all) {
                    if (h.trackId == tracker.lockedId && tracker.lockedId > 0) {
                        res.best = h;
                        break;
                    }
                }
                if (res.best != null) tracker.lockedId = res.best.trackId;
            }
            return res;
        }

        static Blobs.Opt blobOpt(JSONObject p, int defStep) {
            Blobs.Opt o = new Blobs.Opt();
            o.step = Math.max(1, Math.min(64, p.optInt("step", defStep)));
            int[] mn = intArray(p.opt("min_size")), mx = intArray(p.opt("max_size"));
            if (mn != null && mn.length == 2) {
                o.minW = mn[0];
                o.minH = mn[1];
            }
            if (mx != null && mx.length == 2) {
                o.maxW = mx[0] <= 0 ? Integer.MAX_VALUE : mx[0];
                o.maxH = mx[1] <= 0 ? Integer.MAX_VALUE : mx[1];
            }
            JSONArray asp = p.optJSONArray("aspect");
            if (asp != null && asp.length() == 2) {
                o.aspectMin = asp.optDouble(0, 0);
                o.aspectMax = asp.optDouble(1, Double.MAX_VALUE) <= 0 ? Double.MAX_VALUE : asp.optDouble(1);
            }
            o.merge = Math.max(0, p.optInt("merge", 0));
            o.maxHits = Math.max(1, Math.min(200, p.optInt("max_hits", 50)));
            return o;
        }

        Object[] subRecognition(Object s) {
            if (s instanceof String) return recognitionOf(node((String) s));
            return recognitionOf((JSONObject) s);
        }

        List<Vision.Hit> ocr(JSONObject p, int[] roi) throws Exception {
            Img f = frame();
            int[] r = f.clampRect(roi);
            Img area = f.crop(r);
            Ocr o = dev.ocr();
            List<Ocr.Text> texts;
            if (p.optBoolean("only_rec", false)) {
                texts = new ArrayList<Ocr.Text>();
                texts.add(o.readLine(area));
            } else texts = o.read(area);
            List<String> expected = strings(p.opt("expected"));
            List<Pattern> pats = new ArrayList<Pattern>();
            for (String e : expected) pats.add(Pattern.compile(e));
            List<String[]> repl = new ArrayList<String[]>();
            Object rp = p.opt("replace");
            if (rp instanceof JSONArray) {
                JSONArray a = (JSONArray) rp;
                if (a.length() == 2 && a.opt(0) instanceof String) repl.add(new String[]{a.optString(0), a.optString(1)});
                else for (int i = 0; i < a.length(); i++) {
                    JSONArray pr = a.optJSONArray(i);
                    if (pr != null && pr.length() == 2) repl.add(new String[]{pr.optString(0), pr.optString(1)});
                }
            }
            double th = p.optDouble("threshold", 0.3);
            List<Vision.Hit> out = new ArrayList<Vision.Hit>();
            for (Ocr.Text t : texts) {
                if (t.score < th || t.text.isEmpty()) continue;
                String s = t.text;
                for (String[] x : repl) s = s.replaceAll(x[0], x[1]);
                boolean ok = pats.isEmpty();
                for (Pattern pt : pats) if (pt.matcher(s).find()) {
                    ok = true;
                    break;
                }
                if (!ok) continue;
                Vision.Hit h = new Vision.Hit(r[0] + t.x, r[1] + t.y, t.w, t.h, t.score);
                h.text = s;
                out.add(h);
            }
            return out;
        }

        /** expected: class indexes or label names (mixed allowed); empty = every class. Returns {classIndex -> order}. */
        static Map<Integer, Integer> expectedClasses(Object expected, Nn n, List<String> labels) {
            Map<Integer, Integer> m = new HashMap<Integer, Integer>();
            List<Object> ex = new ArrayList<Object>();
            if (expected instanceof JSONArray) for (int i = 0; i < ((JSONArray) expected).length(); i++) ex.add(((JSONArray) expected).opt(i));
            else if (expected != null) ex.add(expected);
            for (int i = 0; i < ex.size(); i++) {
                Object e = ex.get(i);
                int c = -1;
                if (e instanceof Number) c = ((Number) e).intValue();
                else {
                    String s = String.valueOf(e);
                    c = labels.indexOf(s);
                    if (c < 0) for (int k = 0; k < n.names.length; k++) if (n.names[k].equals(s)) c = k;
                    if (c < 0) try {
                        c = Integer.parseInt(s.trim());
                    } catch (NumberFormatException ignored) {
                        throw new IllegalArgumentException("expected \"" + s + "\" is not a label of this model (" + java.util.Arrays.toString(n.names) + ")");
                    }
                }
                if (!m.containsKey(c)) m.put(c, i);
            }
            return m;
        }

        static double thresholdFor(JSONObject p, int order, double def) {
            Object th = p.opt("threshold");
            if (th instanceof JSONArray) return ((JSONArray) th).optDouble(Math.max(0, order), def);
            return th == null ? def : p.optDouble("threshold", def);
        }

        String labelOf(Nn n, List<String> labels, int c) {
            if (c >= 0 && c < labels.size()) return labels.get(c);
            return n.label(c);
        }

        /**
         * Bar: how full a bar is (HP, energy, progress). Each column (horizontal) or row (vertical) of the roi counts as
         * filled when at least `fill` (default 0.5) of its pixels have the bar's color. Value = filled / total, 0..1,
         * or with contiguous:true the filled run from the start side (left, or bottom for vertical; reverse:true flips).
         */
        Vision.Hit bar(JSONObject p, int[] roi) throws Exception {
            if (roi == null) throw new IllegalArgumentException("Bar needs roi [x,y,w,h] around the bar");
            Img f = frame();
            int[] r = f.clampRect(roi);
            int method = p.optInt("method", Vision.RGB);
            int[][] lo = ranges(p.get("lower")), hi = ranges(p.get("upper"));
            boolean vertical = "vertical".equals(p.optString("direction", "horizontal"));
            boolean reverse = p.optBoolean("reverse", false);
            double fillNeed = p.optDouble("fill", 0.5);
            int lines = vertical ? r[3] : r[2], across = vertical ? r[2] : r[3];
            boolean[] filled = new boolean[Math.max(1, lines)];
            int[] c = new int[3];
            int count = 0;
            for (int i = 0; i < lines; i++) {
                int in = 0;
                for (int j = 0; j < across; j++) {
                    int x = vertical ? r[0] + j : r[0] + i, y = vertical ? r[1] + i : r[1] + j;
                    Vision.channels(f.px[y * f.w + x], method, c);
                    for (int k = 0; k < lo.length; k++) {
                        boolean ok = true;
                        for (int ch = 0; ch < lo[k].length; ch++)
                            if (c[ch] < lo[k][ch] || c[ch] > hi[k][ch]) {
                                ok = false;
                                break;
                            }
                        if (ok) {
                            in++;
                            break;
                        }
                    }
                }
                filled[i] = across > 0 && in >= fillNeed * across;
                if (filled[i]) count++;
            }
            double v;
            if (p.optBoolean("contiguous", false)) {
                // vertical bars fill from the bottom unless reverse
                boolean fromEnd = vertical != reverse;
                int run = 0, gap = 0, maxGap = p.optInt("gap", 2);
                for (int k = 0; k < lines; k++) {
                    int i = fromEnd ? lines - 1 - k : k;
                    if (filled[i]) {
                        run += gap + 1;
                        gap = 0;
                    } else if (++gap > maxGap) break;
                }
                v = lines == 0 ? 0 : (double) run / lines;
            } else v = lines == 0 ? 0 : (double) count / lines;
            Vision.Hit h = new Vision.Hit(r[0], r[1], r[2], r[3], v);
            h.text = String.format(Locale.US, "%.0f%%", v * 100);
            return h;
        }

        List<Vision.Hit> nnDetect(JSONObject p, int[] roi) throws Exception {
            Img f = frame();
            int[] r = f.clampRect(roi);
            Nn n = dev.model(Nn.DETECT, p.getString("model"));
            List<String> labels = strings(p.opt("labels"));
            Map<Integer, Integer> want = expectedClasses(p.opt("expected"), n, labels);
            double minTh = 1;
            if (want.isEmpty()) minTh = thresholdFor(p, 0, 0.3);
            else for (Integer o : want.values()) minTh = Math.min(minTh, thresholdFor(p, o, 0.3));
            List<Nn.Det> dets = n.detect(r[2] == f.w && r[3] == f.h ? f : f.crop(r), (float) minTh, (float) p.optDouble("iou", 0.45));
            List<Vision.Hit> out = new ArrayList<Vision.Hit>();
            for (Nn.Det d : dets) {
                Integer o = want.get(d.cls);
                if (!want.isEmpty() && o == null) continue;
                if (d.score < thresholdFor(p, o == null ? 0 : o, 0.3)) continue;
                Vision.Hit h = new Vision.Hit(r[0] + d.x, r[1] + d.y, d.w, d.h, d.score);
                h.text = labelOf(n, labels, d.cls);
                h.cls = d.cls;
                h.expectedOrder = o == null ? 0 : o;
                out.add(h);
            }
            return out;
        }

        List<Vision.Hit> nnClassify(JSONObject p, int[] roi) throws Exception {
            Img f = frame();
            int[] r = f.clampRect(roi);
            Nn n = dev.model(Nn.CLASSIFY, p.getString("model"));
            List<String> labels = strings(p.opt("labels"));
            float[] prob = n.classify(f.crop(r));
            int best = 0;
            for (int i = 1; i < prob.length; i++) if (prob[i] > prob[best]) best = i;
            Map<Integer, Integer> want = expectedClasses(p.opt("expected"), n, labels);
            List<Vision.Hit> out = new ArrayList<Vision.Hit>();
            Integer o = want.get(best);
            if (!want.isEmpty() && o == null) {
                lastClassify = labelOf(n, labels, best) + " " + String.format(Locale.US, "%.2f", prob[best]);
                return out;
            }
            if (prob[best] < thresholdFor(p, o == null ? 0 : o, 0)) return out;
            Vision.Hit h = new Vision.Hit(r[0], r[1], r[2], r[3], prob[best]);
            h.text = labelOf(n, labels, best);
            h.cls = best;
            h.expectedOrder = o == null ? 0 : o;
            out.add(h);
            return out;
        }

        /** What the last NeuralNetworkClassify saw when it was not an expected class (for the recognize tool). */
        public volatile String lastClassify;

        List<Vision.Hit> elements(JSONObject p, int[] roi) {
            String text = p.optString("text", ""), desc = p.optString("desc", ""), id = p.optString("resource_id", "");
            String cls = p.optString("class_name", ""), pkg = p.optString("package", "");
            Pattern re = p.has("text_regex") ? Pattern.compile(p.optString("text_regex")) : null;
            List<Vision.Hit> out = new ArrayList<Vision.Hit>();
            for (Elem e : dev.elements()) {
                if (!text.isEmpty() && !e.text.contains(text) && !e.desc.contains(text)) continue;
                if (re != null && !re.matcher(e.text).find() && !re.matcher(e.desc).find()) continue;
                if (!desc.isEmpty() && !e.desc.contains(desc)) continue;
                if (!id.isEmpty() && !e.id.equals(id) && !e.id.endsWith(":id/" + id)) continue;
                if (!cls.isEmpty() && !e.cls.endsWith(cls)) continue;
                if (!pkg.isEmpty() && !e.pkg.equals(pkg)) continue;
                if (p.has("clickable") && p.optBoolean("clickable") != e.clickable) continue;
                if (roi != null) {
                    int cx = e.x + e.w / 2, cy = e.y + e.h / 2;
                    int rw = roi[2] <= 0 ? Integer.MAX_VALUE / 2 : roi[2], rh = roi[3] <= 0 ? Integer.MAX_VALUE / 2 : roi[3];
                    if (cx < roi[0] || cy < roi[1] || cx >= roi[0] + rw || cy >= roi[1] + rh) continue;
                }
                Vision.Hit h = new Vision.Hit(e.x, e.y, Math.max(1, e.w), Math.max(1, e.h), 1);
                h.text = !e.text.isEmpty() ? e.text : e.desc;
                out.add(h);
            }
            return out;
        }

        static void order(List<Vision.Hit> l, String by) {
            if ("Score".equals(by)) Collections.sort(l, Vision.BY_SCORE);
            else if ("Expected".equals(by)) Collections.sort(l, new Comparator<Vision.Hit>() {
                @Override
                public int compare(Vision.Hit a, Vision.Hit b) {
                    return a.expectedOrder != b.expectedOrder ? Integer.compare(a.expectedOrder, b.expectedOrder) : Double.compare(b.score, a.score);
                }
            });
            else if ("Area".equals(by)) Collections.sort(l, new Comparator<Vision.Hit>() {
                @Override
                public int compare(Vision.Hit a, Vision.Hit b) {
                    return Long.compare((long) b.w * b.h, (long) a.w * a.h);
                }
            });
            else if ("Length".equals(by)) Collections.sort(l, new Comparator<Vision.Hit>() {
                @Override
                public int compare(Vision.Hit a, Vision.Hit b) {
                    return Integer.compare(b.text == null ? 0 : b.text.length(), a.text == null ? 0 : a.text.length());
                }
            });
            else if ("Vertical".equals(by)) Collections.sort(l, new Comparator<Vision.Hit>() {
                @Override
                public int compare(Vision.Hit a, Vision.Hit b) {
                    return a.x != b.x ? Integer.compare(a.x, b.x) : Integer.compare(a.y, b.y);
                }
            });
            else if (!"Random".equals(by)) Collections.sort(l, new Comparator<Vision.Hit>() {
                @Override
                public int compare(Vision.Hit a, Vision.Hit b) {
                    return a.y != b.y ? Integer.compare(a.y, b.y) : Integer.compare(a.x, b.x);
                }
            });
            else Collections.shuffle(l);
        }

        // ------------------------------------------------------------ actions

        /** Returns a non-null message when the task should end (StopTask). */
        String act(String name, JSONObject n, Vision.Hit box) throws Exception {
            Object[] a = actionOf(n);
            String t = (String) a[0];
            JSONObject p = (JSONObject) a[1];
            JSONObject r = null;
            if ("DoNothing".equals(t)) return null;
            if ("StopTask".equals(t)) return "StopTask in " + name;
            if ("Click".equals(t)) {
                int[] pt = point(p.opt("target"), p.opt("target_offset"), box);
                r = dev.callTool("tap", new JSONObject().put("x", pt[0]).put("y", pt[1]));
            } else if ("LongPress".equals(t)) {
                int[] pt = point(p.opt("target"), p.opt("target_offset"), box);
                r = dev.callTool("long_press", new JSONObject().put("x", pt[0]).put("y", pt[1]).put("duration_ms", p.optLong("duration", 1000)));
            } else if ("Swipe".equals(t)) {
                r = swipe(p, box);
            } else if ("MultiSwipe".equals(t)) {
                JSONArray sw = p.getJSONArray("swipes");
                JSONArray strokes = new JSONArray();
                for (int i = 0; i < sw.length(); i++) {
                    JSONObject s = sw.getJSONObject(i);
                    List<int[]> pts = path(s, box);
                    JSONArray pa = new JSONArray();
                    for (int[] q : pts) pa.put(new JSONArray().put(q[0]).put(q[1]));
                    strokes.put(new JSONObject().put("points", pa).put("start_ms", s.optLong("starting", 0))
                            .put("duration_ms", sumLong(s.opt("duration"), 200) + sumLong(s.opt("end_hold"), 0)));
                }
                r = dev.callTool("gesture", new JSONObject().put("strokes", strokes));
            } else if ("ClickKey".equals(t)) {
                for (Object k : listOf(p.opt("key"))) {
                    r = dev.callTool("press_key", new JSONObject().put("key", keyName(k)));
                    if (r.optBoolean("isError")) break;
                }
            } else if ("InputText".equals(t)) {
                r = dev.callTool("type_text", new JSONObject().put("text", fill(p.getString("input_text"), box)));
            } else if ("StartApp".equals(t)) {
                String pkg = p.getString("package");
                int slash = pkg.indexOf('/');
                if (slash > 0) pkg = pkg.substring(0, slash);
                r = dev.callTool("open_app", pkg.contains(".") ? new JSONObject().put("package", pkg) : new JSONObject().put("name", pkg));
            } else if ("PhoneTool".equals(t)) {
                String tool = p.getString("tool");
                JSONObject args = p.optJSONObject("args") != null ? new JSONObject(p.getJSONObject("args").toString()) : new JSONObject();
                if (tool.startsWith("touch_") && !args.has("finger")) args.put("finger", fingerId);
                fillTargets(args, box);
                r = dev.callTool(tool, args);
            } else if ("Log".equals(t)) {
                log("log: " + fill(p.optString("message", "{text}"), box));
                return null;
            } else if ("Steer".equals(t)) {
                steer(p, box);
                return null;
            } else if ("SetVar".equals(t)) {
                String vn = p.getString("name");
                if (p.has("add")) {
                    Double old = VARS.get(vn);
                    VARS.put(vn, (old == null ? 0 : old) + p.optDouble("add"));
                } else if (p.optBoolean("from_hit", false)) VARS.put(vn, box.score);
                else if (p.optBoolean("remove", false)) VARS.remove(vn);
                else VARS.put(vn, p.optDouble("value", 1));
                return null;
            } else if ("Combo".equals(t)) {
                combo(p, box);
                return null;
            } else if ("TouchDown".equals(t) || "TouchMove".equals(t)) {
                String finger = fingerId + ":" + p.optString("finger", "hold");
                int[] pt = point(p.opt("target"), p.opt("target_offset"), box);
                int[] cur = held.get(finger);
                if ("TouchDown".equals(t) || cur == null) {
                    if (cur != null) check(dev.callTool("touch_up", new JSONObject().put("finger", finger)));
                    check(dev.callTool("touch_down", new JSONObject().put("finger", finger).put("x", pt[0]).put("y", pt[1])));
                } else if (cur[0] != pt[0] || cur[1] != pt[1]) {
                    check(dev.callTool("touch_move", new JSONObject().put("finger", finger).put("x", pt[0]).put("y", pt[1])
                            .put("duration_ms", Math.max(1, p.optLong("duration", 100)))));
                }
                held.put(finger, pt);
                return null;
            } else if ("TouchUp".equals(t)) {
                String fn = p.optString("finger", "hold");
                List<String> ids = new ArrayList<String>();
                if ("all".equals(fn)) ids.addAll(held.keySet());
                else ids.add(fingerId + ":" + fn);
                for (String f : ids) {
                    if (held.remove(f) != null) check(dev.callTool("touch_up", new JSONObject().put("finger", f)));
                }
                return null;
            } else throw new IllegalArgumentException("unsupported action " + t);
            if (r != null && r.optBoolean("isError")) throw new IllegalStateException(firstText(r));
            return null;
        }

        /**
         * Steer: keeps a finger held and moves it from the target's position, every time the node hits.
         * Joystick (default): the finger sits at center + direction(aim -> target) * radius.
         * relative:true (camera drag): the finger moves by gain * (target - aim), lifting and starting again at center
         * when it would leave the radius. release:true lifts the finger.
         */
        private void steer(JSONObject p, Vision.Hit box) throws Exception {
            String finger = fingerId + ":" + p.optString("finger", "joy");
            int[] cur = steerHeld.get(finger);
            if (p.optBoolean("release", false)) {
                if (cur != null) {
                    steerHeld.remove(finger);
                    check(dev.callTool("touch_up", new JSONObject().put("finger", finger)));
                }
                return;
            }
            int[] c = intArray(p.opt("center"));
            if (c == null || c.length != 2) throw new IllegalArgumentException("Steer needs center: [x, y] (where the finger goes down)");
            int radius = Math.max(1, p.optInt("radius", 150));
            long moveMs = Math.max(1, p.optLong("move_ms", 30));
            int[] tp = point(p.opt("target"), p.opt("target_offset"), box);
            if (p.has("lead_ms") && box.trackId > 0 && (p.opt("target") == null || Boolean.TRUE.equals(p.opt("target")))) {
                int[] ahead = box.predict(p.optLong("lead_ms"));
                tp = new int[]{tp[0] + ahead[0] - box.cx(), tp[1] + ahead[1] - box.cy()};
            }
            int[] aim;
            if (p.has("aim")) aim = point(p.opt("aim"), null, box);
            else {
                Img f = frame();
                aim = new int[]{f.w / 2, f.h / 2};
            }
            double dx = tp[0] - aim[0], dy = tp[1] - aim[1];
            String axis = p.optString("axis", "xy");
            if ("x".equals(axis)) dy = 0;
            else if ("y".equals(axis)) dx = 0;
            if ("away".equals(p.optString("mode", "toward"))) {
                dx = -dx;
                dy = -dy;
            }
            double dist = Math.hypot(dx, dy);
            double dead = p.optDouble("deadzone", 0);
            int nx, ny;
            if (!p.optBoolean("relative", false)) {
                if (dist <= dead || dist == 0) {
                    nx = c[0];
                    ny = c[1];
                } else {
                    double k = p.optBoolean("proportional", false) ? Math.min(1.0, dist / p.optDouble("full_at", radius * 2.0)) : 1.0;
                    nx = c[0] + (int) Math.round(dx / dist * radius * k);
                    ny = c[1] + (int) Math.round(dy / dist * radius * k);
                }
                if (cur == null) {
                    check(dev.callTool("touch_down", new JSONObject().put("finger", finger).put("x", c[0]).put("y", c[1])));
                    cur = c;
                }
            } else {
                if (dist <= dead) return;
                double gain = p.optDouble("gain", 0.3);
                double maxStep = p.optDouble("max_step", radius / 2.0);
                double mx = dx * gain, my = dy * gain, ml = Math.hypot(mx, my);
                if (ml > maxStep) {
                    mx = mx / ml * maxStep;
                    my = my / ml * maxStep;
                }
                if (cur == null) {
                    check(dev.callTool("touch_down", new JSONObject().put("finger", finger).put("x", c[0]).put("y", c[1])));
                    cur = c;
                }
                nx = cur[0] + (int) Math.round(mx);
                ny = cur[1] + (int) Math.round(my);
                if (Math.hypot(nx - c[0], ny - c[1]) > radius) {
                    // out of room: lift, put the finger down at the center again, and continue from there
                    check(dev.callTool("touch_up", new JSONObject().put("finger", finger)));
                    steerHeld.remove(finger);
                    check(dev.callTool("touch_down", new JSONObject().put("finger", finger).put("x", c[0]).put("y", c[1])));
                    cur = c;
                    nx = c[0] + (int) Math.round(mx);
                    ny = c[1] + (int) Math.round(my);
                }
            }
            steerHeld.put(finger, cur);
            if (nx != cur[0] || ny != cur[1]) {
                check(dev.callTool("touch_move", new JSONObject().put("finger", finger).put("x", nx).put("y", ny).put("duration_ms", moveMs)));
            }
            steerHeld.put(finger, new int[]{nx, ny});
        }

        /**
         * Combo: steps in order with exact waits, e.g. a skill rotation.
         * A step is {tap:[x,y]} | {tap:true} (this hit) | {hold:[x,y], ms} | {swipe:[x1,y1,x2,y2], ms} | {key:"back"} |
         * {wait:ms} | {tool, args}; each may add wait_ms after it.
         */
        private void combo(JSONObject p, Vision.Hit box) throws Exception {
            JSONArray steps = p.getJSONArray("steps");
            if (steps.length() > 100) throw new IllegalArgumentException("Combo: at most 100 steps");
            for (int i = 0; i < steps.length(); i++) {
                checkStop();
                JSONObject st = steps.getJSONObject(i);
                if (st.has("wait")) sleep(st.optLong("wait"));
                else if (st.has("tap")) {
                    int[] pt = point(st.opt("tap"), st.opt("offset"), box);
                    check(dev.callTool("tap", new JSONObject().put("x", pt[0]).put("y", pt[1])));
                } else if (st.has("hold")) {
                    int[] pt = point(st.opt("hold"), st.opt("offset"), box);
                    check(dev.callTool("long_press", new JSONObject().put("x", pt[0]).put("y", pt[1]).put("duration_ms", st.optLong("ms", 500))));
                } else if (st.has("swipe")) {
                    int[] a = intArray(st.opt("swipe"));
                    if (a == null || a.length != 4) throw new IllegalArgumentException("Combo swipe needs [x1,y1,x2,y2]");
                    check(dev.callTool("swipe", new JSONObject().put("x1", a[0]).put("y1", a[1]).put("x2", a[2]).put("y2", a[3])
                            .put("duration_ms", st.optLong("ms", 200))));
                } else if (st.has("key")) {
                    check(dev.callTool("press_key", new JSONObject().put("key", keyName(st.opt("key")))));
                } else if (st.has("tool")) {
                    JSONObject args = st.optJSONObject("args") != null ? new JSONObject(st.getJSONObject("args").toString()) : new JSONObject();
                    String tool = st.getString("tool");
                    if (tool.startsWith("script_") || tool.equals("run_command") || tool.startsWith("update"))
                        throw new IllegalArgumentException("Combo can't run " + tool);
                    if (tool.startsWith("touch_") && !args.has("finger")) args.put("finger", fingerId);
                    fillTargets(args, box);
                    check(dev.callTool(tool, args));
                } else throw new IllegalArgumentException("Combo step " + i + " has nothing to do");
                if (st.has("wait_ms")) sleep(st.optLong("wait_ms"));
            }
        }

        private static void check(JSONObject r) {
            if (r != null && r.optBoolean("isError")) throw new IllegalStateException(firstText(r));
        }

        /** In PhoneTool args, "x"/"y" given as "target" or a node name use that node's box center. */
        private void fillTargets(JSONObject args, Vision.Hit box) throws JSONException {
            Object x = args.opt("x");
            if (x instanceof String || Boolean.TRUE.equals(x)) {
                int[] pt = point(Boolean.TRUE.equals(x) || "target".equals(x) ? Boolean.TRUE : x, null, box);
                args.put("x", pt[0]).put("y", pt[1]);
            }
        }

        private JSONObject swipe(JSONObject p, Vision.Hit box) throws Exception {
            List<int[]> pts = path(p, box);
            long dur = sumLong(p.opt("duration"), 200), hold = sumLong(p.opt("end_hold"), 0);
            JSONArray pa = new JSONArray();
            for (int[] q : pts) pa.put(new JSONArray().put(q[0]).put(q[1]));
            if (hold <= 0) {
                return dev.callTool("gesture", new JSONObject().put("strokes", new JSONArray()
                        .put(new JSONObject().put("points", pa).put("duration_ms", dur))));
            }
            // hold at the end: press, move, wait, lift (uses this script's own finger)
            int[] b = pts.get(0);
            JSONObject r = dev.callTool("touch_down", new JSONObject().put("finger", fingerId).put("x", b[0]).put("y", b[1]));
            if (r.optBoolean("isError")) return r;
            JSONArray rest = new JSONArray();
            for (int i = 1; i < pts.size(); i++) rest.put(new JSONArray().put(pts.get(i)[0]).put(pts.get(i)[1]));
            r = dev.callTool("touch_move", new JSONObject().put("finger", fingerId).put("points", rest).put("duration_ms", dur));
            if (r.optBoolean("isError")) return r;
            sleep(hold);
            return dev.callTool("touch_up", new JSONObject().put("finger", fingerId));
        }

        List<int[]> path(JSONObject s, Vision.Hit box) throws JSONException {
            List<int[]> pts = new ArrayList<int[]>();
            pts.add(point(s.has("begin") ? s.opt("begin") : Boolean.TRUE, s.opt("begin_offset"), box));
            Object end = s.has("end") ? s.opt("end") : Boolean.TRUE;
            Object eo = s.opt("end_offset");
            if (end instanceof JSONArray && ((JSONArray) end).length() > 0 && !(((JSONArray) end).opt(0) instanceof Number)) {
                JSONArray ea = (JSONArray) end;
                for (int i = 0; i < ea.length(); i++) {
                    Object off = eo instanceof JSONArray && ((JSONArray) eo).opt(0) instanceof JSONArray ? ((JSONArray) eo).opt(i) : eo;
                    pts.add(point(ea.opt(i), off, box));
                }
            } else pts.add(point(end, eo, box));
            return pts;
        }

        /** Maa target: true = this node's box, "Name" = that node's last box, [x,y] = point, [x,y,w,h] = box center. */
        int[] point(Object target, Object offset, Vision.Hit box) {
            int[] r;
            if (target == null || Boolean.TRUE.equals(target)) r = box.box();
            else if (target instanceof String) {
                Vision.Hit h = lastBox.get(target);
                if (h == null) throw new IllegalArgumentException("node " + target + " has not been hit yet, so it has no position");
                r = h.box();
            } else {
                int[] a = intArray(target);
                if (a == null || (a.length != 2 && a.length != 4)) throw new IllegalArgumentException("target must be true, a node name, [x,y] or [x,y,w,h]");
                r = a.length == 2 ? new int[]{a[0], a[1], 0, 0} : a;
            }
            int[] off = intArray(offset);
            if (off != null) {
                r = r.clone();
                for (int i = 0; i < Math.min(4, off.length); i++) r[i] += off[i];
            }
            return new int[]{r[0] + r[2] / 2, r[1] + r[3] / 2};
        }

        private static long sumLong(Object v, long def) {
            if (v instanceof JSONArray) {
                long s = 0;
                JSONArray a = (JSONArray) v;
                for (int i = 0; i < a.length(); i++) s += a.optLong(i);
                return s;
            }
            if (v instanceof Number) return ((Number) v).longValue();
            return def;
        }

        private static List<Object> listOf(Object v) {
            List<Object> l = new ArrayList<Object>();
            if (v instanceof JSONArray) for (int i = 0; i < ((JSONArray) v).length(); i++) l.add(((JSONArray) v).opt(i));
            else if (v != null) l.add(v);
            return l;
        }

        static String keyName(Object k) {
            if (k instanceof Number) {
                switch (((Number) k).intValue()) {
                    case 3:
                        return "home";
                    case 4:
                        return "back";
                    case 66:
                        return "enter";
                    case 187:
                        return "recents";
                    default:
                        throw new IllegalArgumentException("key code " + k + " is not supported; use home, back, enter, recents, notifications, quick_settings, lock_screen");
                }
            }
            return k.toString();
        }

        private static String fill(String s, Vision.Hit box) {
            return s.replace("{text}", box != null && box.text != null ? box.text : "");
        }

        private static String firstText(JSONObject r) {
            JSONArray c = r.optJSONArray("content");
            if (c != null) for (int i = 0; i < c.length(); i++) {
                JSONObject o = c.optJSONObject(i);
                if (o != null && "text".equals(o.optString("type"))) return o.optString("text");
            }
            return "tool error";
        }
    }
}
