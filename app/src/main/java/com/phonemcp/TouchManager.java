package com.phonemcp;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.GestureDescription;
import android.accessibilityservice.GestureDescription.StrokeDescription;
import android.graphics.Path;
import android.os.Handler;
import android.os.HandlerThread;
import android.view.InputDevice;
import android.view.MotionEvent;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * Multi-finger touch on top of AccessibilityService.dispatchGesture.
 *
 * Android cancels a running gesture when a new one is dispatched, and a finger can only stay
 * down between gestures if its stroke was marked "willContinue" and the next gesture continues
 * it. So every gesture this class sends continues every finger that is currently held
 * (touch_down), and adds any new taps / swipes as extra fingers. That is what lets an agent keep
 * a joystick finger down while tapping buttons with other fingers in later calls.
 */
public class TouchManager {

    /** A finger that stays down between calls. */
    private static final class Held {
        float x, y;
        StrokeDescription stroke;
        int pointerId = -1;
    }

    /** A new finger that goes down and up inside one gesture. */
    public static final class Stroke {
        public final List<float[]> points;
        public final long startMs;
        public final long durationMs;

        public Stroke(List<float[]> points, long startMs, long durationMs) {
            this.points = points;
            this.startMs = startMs;
            this.durationMs = durationMs;
        }
    }

    /** A move for a held finger: the path it follows from where it is now. */
    public static final class Move {
        public final List<float[]> points;
        public final long durationMs;

        public Move(List<float[]> points, long durationMs) {
            this.points = points;
            this.durationMs = durationMs;
        }
    }

    private final AccessibilityService service;
    private final LinkedHashMap<String, Held> held = new LinkedHashMap<String, Held>();
    private int screenW = 100000, screenH = 100000;
    /** Gesture results arrive here, so waiting for them never blocks the main thread. */
    private final Handler callbackHandler;

    public TouchManager(AccessibilityService service) {
        this.service = service;
        HandlerThread t = new HandlerThread("gesture-callbacks");
        t.start();
        callbackHandler = new Handler(t.getLooper());
    }

    public synchronized void setScreenSize(int w, int h) {
        screenW = w;
        screenH = h;
    }

    public static int maxStrokes() {
        return GestureDescription.getMaxStrokeCount();
    }

    public static long maxDurationMs() {
        return GestureDescription.getMaxGestureDuration();
    }

    public synchronized String heldSummary() {
        if (held.isEmpty()) return "no fingers held";
        StringBuilder sb = new StringBuilder("held fingers:");
        for (Map.Entry<String, Held> e : held.entrySet()) {
            sb.append(" [").append(e.getKey()).append(" at ").append(Math.round(e.getValue().x))
                    .append(",").append(Math.round(e.getValue().y)).append("]");
        }
        return sb.toString();
    }

    /** True when touches go through Shizuku (real multi-pointer events) instead of accessibility gestures. */
    public boolean injecting() {
        if (!held.isEmpty()) return heldInjected;
        return ShizukuBridge.ready() && !"a11y".equals(Prefs.touchBackend(service));
    }

    public String backendName() {
        return injecting() ? "Shizuku 注入（真多指）" : "無障礙手勢";
    }

    private boolean heldInjected;
    private long gestureDownTime;

    public synchronized boolean isHeld(String id) {
        return held.containsKey(id);
    }

    private float cx(float x) {
        return Math.max(0, Math.min(screenW - 1, x));
    }

    private float cy(float y) {
        return Math.max(0, Math.min(screenH - 1, y));
    }

    private Path pathFrom(float startX, float startY, List<float[]> rest) {
        Path p = new Path();
        p.moveTo(cx(startX), cy(startY));
        if (rest != null) {
            for (float[] pt : rest) p.lineTo(cx(pt[0]), cy(pt[1]));
        }
        return p;
    }

    /**
     * Sends one gesture.
     *
     * @param strokes new fingers that go down and up inside this gesture (taps, swipes, ...)
     * @param moves   held fingers to move (keyed by finger id); they stay down afterwards
     * @param downs   new fingers to put down and keep down (id -> x,y)
     * @param ups     held fingers to lift
     * @return a short text report
     */
    public synchronized String perform(List<Stroke> strokes, Map<String, Move> moves,
                                       Map<String, float[]> downs, Set<String> ups) throws Exception {
        if (strokes == null) strokes = Collections.emptyList();
        if (moves == null) moves = Collections.emptyMap();
        if (downs == null) downs = Collections.emptyMap();
        if (ups == null) ups = Collections.emptySet();
        if (injecting()) return performInjected(strokes, moves, downs, ups);
        if (VirtualScreen.aimed())
            throw new IllegalStateException("touches on the separate screen need Shizuku injection; accessibility gestures only reach the real screen");

        for (String id : moves.keySet()) {
            if (!held.containsKey(id)) throw new IllegalArgumentException("finger '" + id + "' is not held; call touch_down first");
        }
        for (String id : ups) {
            if (!held.containsKey(id)) throw new IllegalArgumentException("finger '" + id + "' is not held");
        }
        for (String id : downs.keySet()) {
            if (held.containsKey(id)) throw new IllegalArgumentException("finger '" + id + "' is already held; use touch_move or touch_up");
        }

        long end = 1;
        for (Stroke s : strokes) {
            if (s.points == null || s.points.isEmpty()) throw new IllegalArgumentException("a stroke needs at least one point");
            if (s.durationMs <= 0) throw new IllegalArgumentException("duration_ms must be > 0");
            if (s.startMs < 0) throw new IllegalArgumentException("start_ms must be >= 0");
            end = Math.max(end, s.startMs + s.durationMs);
        }
        for (Move m : moves.values()) {
            if (m.durationMs <= 0) throw new IllegalArgumentException("duration_ms must be > 0");
            end = Math.max(end, m.durationMs);
        }

        int total = held.size() + downs.size() + strokes.size();
        if (total > maxStrokes()) {
            throw new IllegalArgumentException("too many fingers at once: " + total + " (this phone allows "
                    + maxStrokes() + ", counting held fingers)");
        }
        if (end > maxDurationMs()) {
            throw new IllegalArgumentException("gesture too long: " + end + " ms (max " + maxDurationMs() + " ms)");
        }

        GestureDescription.Builder b = new GestureDescription.Builder();
        final Map<String, StrokeDescription> newHeldStrokes = new LinkedHashMap<String, StrokeDescription>();
        final Map<String, float[]> newHeldPos = new LinkedHashMap<String, float[]>();

        for (Map.Entry<String, Held> e : held.entrySet()) {
            String id = e.getKey();
            Held h = e.getValue();
            StrokeDescription next;
            if (ups.contains(id)) {
                next = h.stroke.continueStroke(pathFrom(h.x, h.y, null), 0, 1, false);
            } else if (moves.containsKey(id)) {
                Move m = moves.get(id);
                next = h.stroke.continueStroke(pathFrom(h.x, h.y, m.points), 0, m.durationMs, true);
                float[] last = m.points.isEmpty() ? new float[]{h.x, h.y} : m.points.get(m.points.size() - 1);
                newHeldStrokes.put(id, next);
                newHeldPos.put(id, new float[]{cx(last[0]), cy(last[1])});
            } else {
                // Stay where it is for the length of this gesture.
                next = h.stroke.continueStroke(pathFrom(h.x, h.y, null), 0, end, true);
                newHeldStrokes.put(id, next);
                newHeldPos.put(id, new float[]{h.x, h.y});
            }
            b.addStroke(next);
        }
        for (Map.Entry<String, float[]> e : downs.entrySet()) {
            float[] p = e.getValue();
            StrokeDescription sd = new StrokeDescription(pathFrom(p[0], p[1], null), 0, Math.max(1, Math.min(end, 50)), true);
            b.addStroke(sd);
            newHeldStrokes.put(e.getKey(), sd);
            newHeldPos.put(e.getKey(), new float[]{cx(p[0]), cy(p[1])});
        }
        for (Stroke s : strokes) {
            float[] first = s.points.get(0);
            List<float[]> rest = s.points.subList(1, s.points.size());
            b.addStroke(new StrokeDescription(pathFrom(first[0], first[1], rest), s.startMs, s.durationMs, false));
        }

        GestureDescription g = b.build();
        final CountDownLatch latch = new CountDownLatch(1);
        final boolean[] ok = {false};
        boolean accepted = service.dispatchGesture(g, new AccessibilityService.GestureResultCallback() {
            @Override
            public void onCompleted(GestureDescription gestureDescription) {
                ok[0] = true;
                latch.countDown();
            }

            @Override
            public void onCancelled(GestureDescription gestureDescription) {
                latch.countDown();
            }
        }, callbackHandler);
        if (!accepted) {
            held.clear();
            throw new IllegalStateException("the system refused the gesture (is the accessibility service on and the screen unlocked?)");
        }
        boolean finished = latch.await(end + 5000, TimeUnit.MILLISECONDS);
        if (!finished || !ok[0]) {
            // A cancelled gesture also lifts any held fingers.
            held.clear();
            throw new IllegalStateException(finished
                    ? "the gesture was cancelled (a real touch on the screen, or the screen turned off, cancels it); held fingers were released"
                    : "the gesture did not finish in time; held fingers were released");
        }

        held.clear();
        heldInjected = false;
        for (Map.Entry<String, StrokeDescription> e : newHeldStrokes.entrySet()) {
            Held h = new Held();
            h.stroke = e.getValue();
            float[] p = newHeldPos.get(e.getKey());
            h.x = p[0];
            h.y = p[1];
            held.put(e.getKey(), h);
        }
        return "done in " + end + " ms; " + heldSummary();
    }

    // ================================================================ Shizuku injection

    /** One finger's timeline inside an injected gesture. */
    private static final class Track {
        String heldId;          // finger id when it stays down (touch_down) or was already down
        int pointerId = -1;
        long downAt;            // ms from start; < 0 = already down
        long upAt = -1;         // ms from start; -1 = stays down
        float sx, sy;           // start position
        List<float[]> path;     // waypoints after start (may be empty)
        long moveStart, moveDur = 1;
        boolean active, done;
        float lx = Float.NaN, ly = Float.NaN;

        float[] pos(long t) {
            if (path == null || path.isEmpty() || t <= moveStart) return new float[]{sx, sy};
            double f = Math.min(1.0, (t - moveStart) / (double) Math.max(1, moveDur));
            int n = path.size();
            double seg = f * n;
            int i = Math.min(n - 1, (int) seg);
            double r = seg - i;
            float ax = i == 0 ? sx : path.get(i - 1)[0], ay = i == 0 ? sy : path.get(i - 1)[1];
            float[] b = path.get(i);
            return new float[]{(float) (ax + (b[0] - ax) * r), (float) (ay + (b[1] - ay) * r)};
        }
    }

    private String performInjected(List<Stroke> strokes, Map<String, Move> moves,
                                   Map<String, float[]> downs, Set<String> ups) throws Exception {
        for (String id : moves.keySet()) if (!held.containsKey(id)) throw new IllegalArgumentException("finger '" + id + "' is not held; call touch_down first");
        for (String id : ups) if (!held.containsKey(id)) throw new IllegalArgumentException("finger '" + id + "' is not held");
        for (String id : downs.keySet()) if (held.containsKey(id)) throw new IllegalArgumentException("finger '" + id + "' is already held; use touch_move or touch_up");
        long end = 0;
        List<Track> tracks = new ArrayList<Track>();
        for (Map.Entry<String, Held> e : held.entrySet()) {
            Track t = new Track();
            t.heldId = e.getKey();
            t.pointerId = e.getValue().pointerId;
            t.downAt = -1;
            t.active = true;
            t.sx = t.lx = e.getValue().x;
            t.sy = t.ly = e.getValue().y;
            if (ups.contains(t.heldId)) {
                t.upAt = 0;
                t.heldId = null;
            } else if (moves.containsKey(t.heldId)) {
                Move m = moves.get(t.heldId);
                if (m.durationMs <= 0) throw new IllegalArgumentException("duration_ms must be > 0");
                t.path = clampAll(m.points);
                t.moveDur = m.durationMs;
                end = Math.max(end, m.durationMs);
            }
            tracks.add(t);
        }
        for (Map.Entry<String, float[]> e : downs.entrySet()) {
            Track t = new Track();
            t.heldId = e.getKey();
            t.downAt = 0;
            t.sx = cx(e.getValue()[0]);
            t.sy = cy(e.getValue()[1]);
            tracks.add(t);
        }
        for (Stroke s : strokes) {
            if (s.points == null || s.points.isEmpty()) throw new IllegalArgumentException("a stroke needs at least one point");
            if (s.durationMs <= 0) throw new IllegalArgumentException("duration_ms must be > 0");
            if (s.startMs < 0) throw new IllegalArgumentException("start_ms must be >= 0");
            Track t = new Track();
            t.downAt = s.startMs;
            t.upAt = s.startMs + s.durationMs;
            t.sx = cx(s.points.get(0)[0]);
            t.sy = cy(s.points.get(0)[1]);
            t.path = clampAll(s.points.subList(1, s.points.size()));
            t.moveStart = s.startMs;
            t.moveDur = s.durationMs;
            tracks.add(t);
            end = Math.max(end, t.upAt);
        }
        if (tracks.size() > 20) throw new IllegalArgumentException("too many fingers at once: " + tracks.size() + " (max 20)");
        if (end > 600000) throw new IllegalArgumentException("gesture too long: " + end + " ms (max 600000 ms in Shizuku mode)");

        List<Track> active = new ArrayList<Track>();
        for (Track t : tracks) if (t.active) active.add(t);
        long t0 = android.os.SystemClock.uptimeMillis();
        int events = 0;
        try {
            while (true) {
                long now = android.os.SystemClock.uptimeMillis() - t0;
                // 1. fingers that lift now: first move them to their last point, then lift
                boolean lifting = false;
                for (Track t : active) if (t.upAt >= 0 && t.upAt <= now) lifting = true;
                if (lifting) {
                    if (moveAll(active, now)) events++;
                    for (Track t : new ArrayList<Track>(active)) {
                        if (t.upAt >= 0 && t.upAt <= now) {
                            sendUpDown(active, t, false);
                            active.remove(t);
                            t.active = false;
                            t.done = true;
                            events++;
                        }
                    }
                }
                // 2. fingers that go down now
                for (Track t : tracks) {
                    if (!t.active && !t.done && t.downAt <= now) {
                        t.pointerId = freePointer(active);
                        float[] p = t.pos(now);
                        t.lx = p[0];
                        t.ly = p[1];
                        if (active.isEmpty()) gestureDownTime = android.os.SystemClock.uptimeMillis();
                        active.add(t);
                        t.active = true;
                        sendUpDown(active, t, true);
                        events++;
                    }
                }
                // 3. move whoever moved
                if (moveAll(active, now)) events++;
                boolean pending = false;
                for (Track t : tracks) if ((!t.active && !t.done) || (t.active && t.upAt >= 0)) pending = true;
                if (!pending && now >= end) break;
                Thread.sleep(6);
            }
        } catch (Exception e) {
            cancelAll(active);
            held.clear();
            throw e;
        }
        held.clear();
        heldInjected = false;
        for (Track t : active) {
            if (t.heldId == null) continue;
            Held h = new Held();
            h.x = t.lx;
            h.y = t.ly;
            h.pointerId = t.pointerId;
            held.put(t.heldId, h);
            heldInjected = true;
        }
        return "done in " + end + " ms (Shizuku, " + events + " events); " + heldSummary();
    }

    private List<float[]> clampAll(List<float[]> pts) {
        List<float[]> l = new ArrayList<float[]>();
        if (pts != null) for (float[] p : pts) l.add(new float[]{cx(p[0]), cy(p[1])});
        return l;
    }

    private static int freePointer(List<Track> active) {
        for (int id = 0; id < 32; id++) {
            boolean used = false;
            for (Track t : active) if (t.pointerId == id) used = true;
            if (!used) return id;
        }
        throw new IllegalStateException("no free pointer id");
    }

    private boolean moveAll(List<Track> active, long now) throws Exception {
        if (active.isEmpty()) return false;
        boolean moved = false;
        for (Track t : active) {
            float[] p = t.pos(t.upAt >= 0 ? Math.min(now, t.upAt) : now);
            if (Math.abs(p[0] - t.lx) > 0.5f || Math.abs(p[1] - t.ly) > 0.5f) {
                t.lx = p[0];
                t.ly = p[1];
                moved = true;
            }
        }
        if (moved) send(active, MotionEvent.ACTION_MOVE);
        return moved;
    }

    private void sendUpDown(List<Track> active, Track t, boolean down) throws Exception {
        int idx = active.indexOf(t);
        int action;
        if (active.size() == 1) action = down ? MotionEvent.ACTION_DOWN : MotionEvent.ACTION_UP;
        else action = (down ? MotionEvent.ACTION_POINTER_DOWN : MotionEvent.ACTION_POINTER_UP)
                | (idx << MotionEvent.ACTION_POINTER_INDEX_SHIFT);
        send(active, action);
    }

    private void cancelAll(List<Track> active) {
        try {
            if (!active.isEmpty()) send(active, MotionEvent.ACTION_CANCEL);
        } catch (Exception ignored) {
        }
        active.clear();
    }

    private void send(List<Track> active, int action) throws Exception {
        int n = active.size();
        MotionEvent.PointerProperties[] props = new MotionEvent.PointerProperties[n];
        MotionEvent.PointerCoords[] coords = new MotionEvent.PointerCoords[n];
        for (int i = 0; i < n; i++) {
            Track t = active.get(i);
            props[i] = new MotionEvent.PointerProperties();
            props[i].id = t.pointerId;
            props[i].toolType = MotionEvent.TOOL_TYPE_FINGER;
            coords[i] = new MotionEvent.PointerCoords();
            coords[i].x = t.lx;
            coords[i].y = t.ly;
            coords[i].pressure = 1f;
            coords[i].size = 1f;
        }
        MotionEvent ev = MotionEvent.obtain(gestureDownTime, android.os.SystemClock.uptimeMillis(), action, n, props, coords,
                0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0);
        try {
            ShizukuBridge.inject(ev);
        } finally {
            ev.recycle();
        }
    }

    /** Lifts every held finger. Safe to call when none is held. */
    public synchronized String releaseAll() throws Exception {
        if (held.isEmpty()) return "no fingers held";
        return perform(null, null, null, new java.util.HashSet<String>(held.keySet()));
    }

    public synchronized void forget() {
        held.clear();
        heldInjected = false;
    }

    public static List<float[]> points(float... xy) {
        List<float[]> l = new ArrayList<float[]>();
        for (int i = 0; i + 1 < xy.length; i += 2) l.add(new float[]{xy[i], xy[i + 1]});
        return l;
    }
}
