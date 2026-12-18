package com.phonemcp;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/**
 * Finds where the player is on a big zone map by matching the game's round minimap against it.
 *
 * Same idea as MaaEnd's MapLocator (AGPL-3, github.com/MaaEnd/MaaEnd): both images are turned into
 * "local contrast" (each pixel minus its Gaussian neighbourhood mean, divided by the neighbourhood
 * spread, clipped), then the minimap is slid over the map and scored with masked normalised
 * cross-correlation. Icons, white UI and the player arrow are masked out of the minimap first.
 *
 * Pure Java on int ARGB arrays (no Android classes) so it runs and is tested on a desktop JVM too.
 * Search runs on an image pyramid: 1/8 size for a global search over the whole map, 1/2 size for
 * tracking near the last position, then full size for the final sub-pixel peak.
 */
public final class MapLocator {

    static final float SIGMA = 3f, STD_FLOOR = 6f, CLIP = 3f;
    static final int LEVELS = 4; // 1, 1/2, 1/4, 1/8

    /** One pyramid level: local-contrast values. */
    static final class Level {
        final int w, h;
        final float[] v;
        Level(int w, int h, float[] v) { this.w = w; this.h = h; this.v = v; }
    }

    /** A zone's big map, prepared for matching. */
    public static final class Zone {
        public final String name;
        /** Map pixels per minimap pixel at the reference minimap radius (MaaEnd: ValleyIV 15/16, others 1). */
        public final float scale;
        public final int w, h;
        final Level[] lv = new Level[LEVELS];
        Zone(String name, float scale, int w, int h) { this.name = name; this.scale = scale; this.w = w; this.h = h; }
    }

    /** Where the minimap circle is on the screen. */
    public static final class Roi {
        public float cx, cy, r;
        /** Minimap radius in pixels that the zone scales refer to (MaaEnd's 1280x720 radius). */
        public float refR = 58f;
        public float border = 6f;      // ring cut off at the edge, in minimap pixels at refR
        public float centerR = 12f;    // player arrow cut out of the middle, at refR
        public Roi(float cx, float cy, float r) { this.cx = cx; this.cy = cy; this.r = r; }
    }

    public static final class Result {
        public boolean found;
        public String zone;
        public double x, y;          // map pixels (zone base image)
        public double score;         // masked NCC, -1..1
        public double exclusivity;   // 1 - second peak / best peak
        public String mode = "";     // track | global
        public long ms;
        public String note = "";

        public String toString() {
            if (!found) return "not found (" + note + ") best " + zone + " score " + fmt(score) + " " + ms + " ms";
            return zone + " (" + fmt(x) + ", " + fmt(y) + ") score " + fmt(score) + " excl " + fmt(exclusivity)
                    + " " + mode + " " + ms + " ms" + (note.isEmpty() ? "" : " " + note);
        }
    }

    public static String fmtPub(double d) { return fmt(d); }
    static String fmt(double d) { return String.format(java.util.Locale.US, "%.2f", d); }

    // ---------------------------------------------------------------------------------------------
    // Image helpers

    static float[] gray(int[] argb) {
        float[] g = new float[argb.length];
        for (int i = 0; i < argb.length; i++) {
            int p = argb[i];
            g[i] = 0.299f * ((p >> 16) & 255) + 0.587f * ((p >> 8) & 255) + 0.114f * (p & 255);
        }
        return g;
    }

    static float[] down2(float[] g, int w, int h) {
        int nw = w / 2, nh = h / 2;
        float[] o = new float[nw * nh];
        for (int y = 0; y < nh; y++) {
            int a = 2 * y * w, b = a + w;
            for (int x = 0; x < nw; x++) {
                int i = 2 * x;
                o[y * nw + x] = 0.25f * (g[a + i] + g[a + i + 1] + g[b + i] + g[b + i + 1]);
            }
        }
        return o;
    }

    /** Mask (1 = use) down by 2: a coarse pixel is used only if all four fine pixels are. */
    static boolean[] down2(boolean[] m, int w, int h) {
        int nw = w / 2, nh = h / 2;
        boolean[] o = new boolean[nw * nh];
        for (int y = 0; y < nh; y++) {
            int a = 2 * y * w, b = a + w;
            for (int x = 0; x < nw; x++) {
                int i = 2 * x;
                o[y * nw + x] = m[a + i] && m[a + i + 1] && m[b + i] && m[b + i + 1];
            }
        }
        return o;
    }

    static float[] kernel(float sigma) {
        int r = (int) Math.ceil(sigma * 3);
        float[] k = new float[2 * r + 1];
        float s = 0;
        for (int i = -r; i <= r; i++) { k[i + r] = (float) Math.exp(-(i * i) / (2.0 * sigma * sigma)); s += k[i + r]; }
        for (int i = 0; i < k.length; i++) k[i] /= s;
        return k;
    }

    /** Separable Gaussian blur, edges replicated (like OpenCV's default reflect closely enough). */
    static float[] blur(float[] src, int w, int h, float[] k) {
        int r = k.length / 2;
        float[] tmp = new float[w * h], out = new float[w * h];
        for (int y = 0; y < h; y++) {
            int row = y * w;
            for (int x = 0; x < w; x++) {
                float s = 0;
                for (int i = -r; i <= r; i++) {
                    int xx = x + i;
                    if (xx < 0) xx = -xx - 1; else if (xx >= w) xx = 2 * w - xx - 1;
                    if (xx < 0) xx = 0; else if (xx >= w) xx = w - 1;
                    s += k[i + r] * src[row + xx];
                }
                tmp[row + x] = s;
            }
        }
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                float s = 0;
                for (int i = -r; i <= r; i++) {
                    int yy = y + i;
                    if (yy < 0) yy = -yy - 1; else if (yy >= h) yy = 2 * h - yy - 1;
                    if (yy < 0) yy = 0; else if (yy >= h) yy = h - 1;
                    s += k[i + r] * tmp[yy * w + x];
                }
                out[y * w + x] = s;
            }
        }
        return out;
    }

    static float[] lcn(float[] g, int w, int h) {
        float[] k = kernel(SIGMA);
        float[] sq = new float[g.length];
        for (int i = 0; i < g.length; i++) sq[i] = g[i] * g[i];
        float[] m = blur(g, w, h, k), m2 = blur(sq, w, h, k);
        float[] o = new float[g.length];
        for (int i = 0; i < g.length; i++) {
            float sd = (float) Math.sqrt(Math.max(m2[i] - m[i] * m[i], 0f));
            float v = (g[i] - m[i]) / Math.max(sd, STD_FLOOR);
            o[i] = v > CLIP ? CLIP : (v < -CLIP ? -CLIP : v);
        }
        return o;
    }

    // ---------------------------------------------------------------------------------------------
    // Zones

    public static Zone buildZone(String name, float scale, int w, int h, int[] argb) {
        Zone z = new Zone(name, scale, w, h);
        float[] g = gray(argb);
        int cw = w, ch = h;
        for (int l = 0; l < LEVELS; l++) {
            if (l > 0) { g = down2(g, cw, ch); cw /= 2; ch /= 2; }
            z.lv[l] = new Level(cw, ch, lcn(g, cw, ch));
        }
        return z;
    }

    // ---------------------------------------------------------------------------------------------
    // Template from the minimap

    static final class Tmpl {
        int w, h;
        int[] off;      // offsets dy*levelW+dx, filled per level width at match time
        int[] dx, dy;
        float[] t;      // zero-mean template values on the mask
        float sumT2;
        int n;
    }

    static final class Pyr {
        final Tmpl[] lv = new Tmpl[LEVELS];
    }

    static boolean isIcon(int p, int iconDiff) {
        int r = (p >> 16) & 255, g = (p >> 8) & 255, b = p & 255;
        return (r > 100 && g > 100 && Math.min(r, g) - b > iconDiff) || (b > 140 && b > r + 50);
    }

    static boolean isWhite(int p, int white) {
        return ((p >> 16) & 255) >= white && ((p >> 8) & 255) >= white && (p & 255) >= white;
    }

    static boolean[] dilateOut(boolean[] bad, int w, int h, int rad) {
        boolean[] o = new boolean[bad.length];
        for (int y = 0; y < h; y++)
            for (int x = 0; x < w; x++) {
                if (!bad[y * w + x]) continue;
                for (int j = Math.max(0, y - rad); j <= Math.min(h - 1, y + rad); j++)
                    for (int i = Math.max(0, x - rad); i <= Math.min(w - 1, x + rad); i++) o[j * w + i] = true;
            }
        return o;
    }

    /** Builds the template pyramid from a screenshot. scaleExtra multiplies the zone scale (for calibration). */
    static Pyr template(int[] screen, int sw, int sh, Roi roi, float zoneScale, int white, int iconDiff, int dark) {
        int r = Math.round(roi.r);
        int x0 = Math.round(roi.cx) - r, y0 = Math.round(roi.cy) - r, d = 2 * r;
        int[] crop = new int[d * d];
        for (int y = 0; y < d; y++)
            for (int x = 0; x < d; x++) {
                int sx = Math.min(sw - 1, Math.max(0, x0 + x)), sy = Math.min(sh - 1, Math.max(0, y0 + y));
                crop[y * d + x] = screen[sy * sw + sx];
            }
        float k = roi.r / roi.refR;
        float inner = (r - roi.border * k), center = roi.centerR * k;
        boolean[] bad = new boolean[d * d];
        boolean[] icon = new boolean[d * d];
        for (int i = 0; i < crop.length; i++) {
            int q = crop[i];
            bad[i] = isWhite(q, white) || (((q >> 16) & 255) < dark && ((q >> 8) & 255) < dark && (q & 255) < dark);
            icon[i] = isIcon(crop[i], iconDiff);
        }
        int dil = Math.max(1, Math.round(2 * k));
        bad = dilateOut(bad, d, d, dil);
        icon = dilateOut(icon, d, d, dil);
        boolean[] mask = new boolean[d * d];
        float c = (d - 1) / 2f;
        double sum = 0;
        int cnt = 0;
        float[] g = gray(crop);
        for (int y = 0; y < d; y++)
            for (int x = 0; x < d; x++) {
                float rr = (float) Math.hypot(x - c, y - c);
                int i = y * d + x;
                mask[i] = rr <= inner && rr > center && !bad[i] && !icon[i];
                if (mask[i]) { sum += g[i]; cnt++; }
            }
        float mean = cnt > 0 ? (float) (sum / cnt) : 128f;
        for (int i = 0; i < g.length; i++) if (!mask[i]) g[i] = mean;

        // resize to map pixels: one minimap pixel = zoneScale * refR / r map pixels
        float s = zoneScale * roi.refR / roi.r;
        int n0 = Math.max(16, Math.round(d * s));
        float[] gs = resizeF(g, d, d, n0, n0);
        boolean[] ms = resizeMask(mask, d, d, n0, n0);

        Pyr p = new Pyr();
        int cw = n0, ch = n0;
        for (int l = 0; l < LEVELS; l++) {
            if (l > 0) { gs = down2(gs, cw, ch); ms = down2(ms, cw, ch); cw /= 2; ch /= 2; }
            float[] v = lcn(gs, cw, ch);
            p.lv[l] = makeTmpl(v, ms, cw, ch);
        }
        return p;
    }

    static Tmpl makeTmpl(float[] v, boolean[] m, int w, int h) {
        Tmpl t = new Tmpl();
        t.w = w; t.h = h;
        int n = 0;
        double s = 0;
        for (int i = 0; i < m.length; i++) if (m[i]) { n++; s += v[i]; }
        t.n = n;
        t.dx = new int[n]; t.dy = new int[n]; t.t = new float[n];
        float mean = n > 0 ? (float) (s / n) : 0;
        int j = 0;
        double s2 = 0;
        for (int y = 0; y < h; y++)
            for (int x = 0; x < w; x++)
                if (m[y * w + x]) {
                    t.dx[j] = x; t.dy[j] = y;
                    float c = v[y * w + x] - mean;
                    t.t[j++] = c;
                    s2 += c * c;
                }
        t.sumT2 = (float) s2;
        return t;
    }

    static float[] resizeF(float[] g, int w, int h, int nw, int nh) {
        float[] o = new float[nw * nh];
        float fx = (float) w / nw, fy = (float) h / nh;
        if (fx >= 1 && fy >= 1) { // area average
            for (int y = 0; y < nh; y++) {
                float sy0 = y * fy, sy1 = sy0 + fy;
                for (int x = 0; x < nw; x++) {
                    float sx0 = x * fx, sx1 = sx0 + fx;
                    double s = 0, a = 0;
                    for (int yy = (int) sy0; yy < Math.min(h, (int) Math.ceil(sy1)); yy++) {
                        float wy = Math.min(sy1, yy + 1) - Math.max(sy0, yy);
                        for (int xx = (int) sx0; xx < Math.min(w, (int) Math.ceil(sx1)); xx++) {
                            float wx = Math.min(sx1, xx + 1) - Math.max(sx0, xx);
                            s += g[yy * w + xx] * wx * wy; a += wx * wy;
                        }
                    }
                    o[y * nw + x] = (float) (s / a);
                }
            }
        } else { // bilinear
            for (int y = 0; y < nh; y++) {
                float sy = Math.max(0, (y + 0.5f) * fy - 0.5f);
                int y0 = Math.min(h - 1, (int) sy), y1 = Math.min(h - 1, y0 + 1);
                float ty = sy - y0;
                for (int x = 0; x < nw; x++) {
                    float sx = Math.max(0, (x + 0.5f) * fx - 0.5f);
                    int x0 = Math.min(w - 1, (int) sx), x1 = Math.min(w - 1, x0 + 1);
                    float tx = sx - x0;
                    float a = g[y0 * w + x0] * (1 - tx) + g[y0 * w + x1] * tx;
                    float b = g[y1 * w + x0] * (1 - tx) + g[y1 * w + x1] * tx;
                    o[y * nw + x] = a * (1 - ty) + b * ty;
                }
            }
        }
        return o;
    }

    static boolean[] resizeMask(boolean[] m, int w, int h, int nw, int nh) {
        float[] f = new float[m.length];
        for (int i = 0; i < m.length; i++) f[i] = m[i] ? 1f : 0f;
        float[] r = resizeF(f, w, h, nw, nh);
        boolean[] o = new boolean[r.length];
        for (int i = 0; i < r.length; i++) o[i] = r[i] > 0.99f;
        return o;
    }

    // ---------------------------------------------------------------------------------------------
    // Matching

    /** Masked NCC of template t at top-left (x, y) of level L. */
    static float score(Level L, Tmpl t, int x, int y) {
        if (x < 0 || y < 0 || x + t.w > L.w || y + t.h > L.h || t.n < 20) return -1f;
        float[] v = L.v;
        int base = y * L.w + x, W = L.w;
        double si = 0, si2 = 0, sti = 0;
        int[] dx = t.dx, dy = t.dy;
        float[] tt = t.t;
        for (int j = 0; j < t.n; j++) {
            float iv = v[base + dy[j] * W + dx[j]];
            si += iv; si2 += iv * iv; sti += tt[j] * iv;
        }
        double var = si2 - si * si / t.n;
        if (var < 1e-6 || t.sumT2 < 1e-6) return -1f;
        return (float) (sti / Math.sqrt(var * t.sumT2));
    }

    /** Scores a window of top-left positions [x0..x1]x[y0..y1]; returns the score map. */
    static float[] scan(final Level L, final Tmpl t, final int x0, final int y0, final int x1, final int y1, ExecutorService pool) {
        final int ww = x1 - x0 + 1, hh = y1 - y0 + 1;
        final float[] out = new float[Math.max(0, ww * hh)];
        if (ww <= 0 || hh <= 0) return out;
        int threads = pool == null || hh < 32 ? 1 : Runtime.getRuntime().availableProcessors();
        if (threads <= 1) {
            for (int y = 0; y < hh; y++) for (int x = 0; x < ww; x++) out[y * ww + x] = score(L, t, x0 + x, y0 + y);
            return out;
        }
        List<Future<?>> fs = new ArrayList<Future<?>>();
        final int chunk = (hh + threads - 1) / threads;
        for (int k = 0; k < threads; k++) {
            final int a = k * chunk, b = Math.min(hh, a + chunk);
            if (a >= b) break;
            fs.add(pool.submit(new Runnable() {
                public void run() {
                    for (int y = a; y < b; y++) for (int x = 0; x < ww; x++) out[y * ww + x] = score(L, t, x0 + x, y0 + y);
                }
            }));
        }
        for (Future<?> f : fs) try { f.get(); } catch (Exception e) { throw new RuntimeException(e); }
        return out;
    }

    static final class Peak {
        int x, y; float s;
        Peak(int x, int y, float s) { this.x = x; this.y = y; this.s = s; }
    }

    /** Top k local maxima of a score map, at least rad apart. Coordinates are map-window relative. */
    static List<Peak> peaks(float[] m, int w, int h, int k, int rad) {
        List<Peak> out = new ArrayList<Peak>();
        boolean[] taken = new boolean[m.length];
        for (int n = 0; n < k; n++) {
            int bi = -1; float bs = -2;
            for (int i = 0; i < m.length; i++) if (!taken[i] && m[i] > bs) { bs = m[i]; bi = i; }
            if (bi < 0 || bs <= -1) break;
            int px = bi % w, py = bi / w;
            out.add(new Peak(px, py, bs));
            for (int y = Math.max(0, py - rad); y <= Math.min(h - 1, py + rad); y++)
                for (int x = Math.max(0, px - rad); x <= Math.min(w - 1, px + rad); x++) taken[y * w + x] = true;
        }
        return out;
    }

    /** Best position near (cx, cy) (template top-left, level-0 pixels): half-res window then full-res polish. */
    static double[] refine(Zone z, Pyr p, double cx, double cy, int halfRad) {
        Level L1 = z.lv[1];
        Tmpl t1 = p.lv[1];
        int hx = (int) Math.round(cx / 2), hy = (int) Math.round(cy / 2);
        int x0 = hx - halfRad, y0 = hy - halfRad, x1 = hx + halfRad, y1 = hy + halfRad;
        float[] m = scan(L1, t1, x0, y0, x1, y1, null);
        int ww = x1 - x0 + 1, hh = y1 - y0 + 1;
        List<Peak> pk = peaks(m, ww, hh, 2, Math.max(3, 10));
        if (pk.isEmpty()) return null;
        Peak best = pk.get(0);
        double excl = pk.size() > 1 && best.s > 0 ? 1 - Math.max(0, pk.get(1).s) / best.s : 1;
        // full-res polish ±3 around 2x the half-res peak
        Level L0 = z.lv[0];
        Tmpl t0 = p.lv[0];
        int fx = 2 * (x0 + best.x), fy = 2 * (y0 + best.y);
        int r = 3, fw = 2 * r + 1;
        float[] f = scan(L0, t0, fx - r, fy - r, fx + r, fy + r, null);
        int bi = 0;
        for (int i = 1; i < f.length; i++) if (f[i] > f[bi]) bi = i;
        int bx = bi % fw, by = bi / fw;
        double sx = bx, sy = by;
        if (bx > 0 && bx < fw - 1) sx += sub(f[by * fw + bx - 1], f[bi], f[by * fw + bx + 1]);
        if (by > 0 && by < fw - 1) sy += sub(f[(by - 1) * fw + bx], f[bi], f[(by + 1) * fw + bx]);
        double tx = fx - r + sx, ty = fy - r + sy;
        return new double[]{tx + t0.w / 2.0, ty + t0.h / 2.0, f[bi], excl};
    }

    static double sub(float a, float b, float c) {
        double d = a - 2 * b + c;
        if (Math.abs(d) < 1e-9) return 0;
        double o = 0.5 * (a - c) / d;
        return Math.max(-0.5, Math.min(0.5, o));
    }

    // ---------------------------------------------------------------------------------------------
    // Locator with tracking

    public static final float SCORE_FLOOR = 0.47f;
    /** The phone's minimap is see-through and has a black void area, so a right spot can score only 0.4-0.5.
     *  A global hit below SCORE_FLOOR is still taken when it scores weakFloor or more and stands well clear
     *  of every other spot (exclusivity weakExcl or more); tracking keeps going down to trackFloor. */
    public float weakFloor = 0.38f, weakExcl = 0.45f, trackFloor = 0.38f;
    public static final double FAR_JUMP = 80;     // map px between frames before a global hit is doubted
    public static final int TRACK_HALF_RAD = 25;  // half-res pixels = ±50 map px
    public static final int MAX_LOST = 3;

    public final List<Zone> zones = new ArrayList<Zone>();
    public Roi roi;
    public int white = 250, iconDiff = 40, dark = 0;
    /** Pyramid level of the whole-map search (3 = 1/8 size, 2 = 1/4) and how many of its best spots get checked. */
    public int coarseLevel = 3, coarsePeaks = 24;
    private ExecutorService pool;

    // tracking state
    private Zone tZone;
    private double tx, ty, vx, vy;
    private long tTime;
    private int lost = MAX_LOST;

    public MapLocator(Roi roi) { this.roi = roi; }

    private ExecutorService pool() {
        if (pool == null) pool = Executors.newFixedThreadPool(Math.max(1, Runtime.getRuntime().availableProcessors()));
        return pool;
    }

    public void close() { if (pool != null) pool.shutdownNow(); pool = null; }

    public void reset() { lost = MAX_LOST; tZone = null; vx = vy = 0; }

    public Zone zone(String name) {
        for (Zone z : zones) if (z.name.equalsIgnoreCase(name)) return z;
        return null;
    }

    /** Locate from a screenshot. zoneName null = keep tracking zone / search all. forceGlobal skips tracking. */
    public Result locate(int[] screen, int sw, int sh, String zoneName, boolean forceGlobal, long now) {
        long t0 = System.currentTimeMillis();
        Result res = new Result();
        Zone only = zoneName == null ? null : zone(zoneName);
        boolean tracking = !forceGlobal && lost < MAX_LOST && tZone != null && (only == null || only == tZone);
        if (tracking) {
            double dt = Math.min(2.0, Math.max(0, (now - tTime) / 1000.0));
            double px = tx + vx * dt, py = ty + vy * dt;
            Pyr p = template(screen, sw, sh, roi, tZone.scale, white, iconDiff, dark);
            Tmpl t0l = p.lv[0];
            double[] r = refine(tZone, p, px - t0l.w / 2.0, py - t0l.h / 2.0, TRACK_HALF_RAD);
            if (r != null && r[2] >= trackFloor) {
                accept(res, tZone, r, now, "track");
                res.ms = System.currentTimeMillis() - t0;
                return res;
            }
            lost++;
            if (r != null) { res.score = r[2]; }
            if (lost < MAX_LOST) {
                res.found = false; res.zone = tZone.name; res.note = "lost " + lost + "/" + MAX_LOST;
                res.ms = System.currentTimeMillis() - t0;
                return res;
            }
        }
        // global search over the chosen zone(s)
        double bestRank = -9;
        double[] best = null;
        Zone bestZ = null;
        List<double[]> cands = new ArrayList<double[]>();
        List<Zone> candZ = new ArrayList<Zone>();
        for (Zone z : zones) {
            if (only != null && z != only) continue;
            Pyr p = template(screen, sw, sh, roi, z.scale, white, iconDiff, dark);
            int cl = coarseLevel, f = 1 << cl;
            Level L3 = z.lv[cl];
            Tmpl t3 = p.lv[cl];
            int ww = L3.w - t3.w + 1, hh = L3.h - t3.h + 1;
            if (ww <= 0 || hh <= 0 || t3.n < 20) continue;
            float[] m = scan(L3, t3, 0, 0, ww - 1, hh - 1, pool());
            List<Peak> pk = peaks(m, ww, hh, coarsePeaks, 3);
            for (Peak q : pk) {
                double[] r = refine(z, p, q.x * (double) f, q.y * (double) f, f);
                if (r == null) continue;
                cands.add(r); candZ.add(z);
                double rank = r[2];
                if (rank > bestRank) { bestRank = rank; best = r; bestZ = z; }
            }
        }
        if (best != null) { // exclusivity against the best other candidate that is somewhere else
            double second = 0;
            for (int i = 0; i < cands.size(); i++) {
                double[] c = cands.get(i);
                if (c == best) continue;
                if (candZ.get(i) == bestZ && Math.hypot(c[0] - best[0], c[1] - best[1]) < 20) continue;
                second = Math.max(second, c[2]);
            }
            best[3] = best[2] > 0 ? 1 - second / best[2] : 0;
        }
        if (best == null) {
            res.note = "no zone searchable"; res.ms = System.currentTimeMillis() - t0; return res;
        }
        res.score = best[2];
        res.zone = bestZ.name;
        boolean weakOk = best[2] >= weakFloor && best[3] >= weakExcl;
        if (best[2] < SCORE_FLOOR && !weakOk) {
            res.x = best[0]; res.y = best[1]; res.exclusivity = best[3];
            res.note = String.format(java.util.Locale.US, "score below %.2f, best guess (%.0f, %.0f)", SCORE_FLOOR, best[0], best[1]); res.ms = System.currentTimeMillis() - t0;
            return res;
        }
        // a global hit far from where tracking just was is held back once (likely a lookalike)
        accept(res, bestZ, best, now, best[2] < SCORE_FLOOR ? "global-weak" : "global");
        res.ms = System.currentTimeMillis() - t0;
        return res;
    }

    private void accept(Result res, Zone z, double[] r, long now, String mode) {
        if (tZone == z && lost < MAX_LOST && now > tTime) {
            double dt = (now - tTime) / 1000.0;
            if (dt > 0.05 && dt < 3) {
                double nvx = (r[0] - tx) / dt, nvy = (r[1] - ty) / dt;
                double sp = Math.hypot(nvx, nvy);
                if (sp > 60) { nvx *= 60 / sp; nvy *= 60 / sp; }
                vx = 0.5 * vx + 0.5 * nvx; vy = 0.5 * vy + 0.5 * nvy;
            }
        } else { vx = vy = 0; }
        tZone = z; tx = r[0]; ty = r[1]; tTime = now; lost = 0;
        res.found = true; res.zone = z.name; res.x = r[0]; res.y = r[1]; res.score = r[2]; res.exclusivity = r[3];
        res.mode = mode;
    }


    // ---------------------------------------------------------------------------------------------
    // Player arrow in the middle of the minimap

    /**
     * Facing of the player arrow in degrees, 0 = up (north on the map), clockwise; NaN when not found.
     * Takes the white blob nearest the centre, finds its three corners and returns the direction of the sharpest one
     * (the tip), like MaaEnd's InferYellowArrowRotation.
     */
    public static double arrowHeading(int[] screen, int sw, int sh, Roi roi, int white) {
        float k = roi.r / roi.refR;
        int rad = Math.max(6, Math.round(12 * k));
        int cx = Math.round(roi.cx), cy = Math.round(roi.cy);
        int d = 2 * rad + 1;
        boolean[] wm = new boolean[d * d];
        for (int y = 0; y < d; y++)
            for (int x = 0; x < d; x++) {
                int sx = cx - rad + x, sy = cy - rad + y;
                if (sx < 0 || sy < 0 || sx >= sw || sy >= sh) continue;
                wm[y * d + x] = isWhite(screen[sy * sw + sx], white);
            }
        // seed: white pixel nearest the centre
        int seed = -1; double bd = 1e9;
        for (int i = 0; i < wm.length; i++) if (wm[i]) {
            double dd = Math.hypot(i % d - rad, i / d - rad);
            if (dd < bd) { bd = dd; seed = i; }
        }
        if (seed < 0 || bd > 5 * k + 1) return Double.NaN;
        int[] q = new int[d * d]; boolean[] in = new boolean[d * d];
        int qh = 0, qt = 0; q[qt++] = seed; in[seed] = true;
        while (qh < qt) {
            int i = q[qh++], x = i % d, y = i / d;
            for (int dy = -1; dy <= 1; dy++) for (int dx = -1; dx <= 1; dx++) {
                int nx = x + dx, ny = y + dy;
                if (nx < 0 || ny < 0 || nx >= d || ny >= d) continue;
                int j = ny * d + nx;
                if (wm[j] && !in[j]) { in[j] = true; q[qt++] = j; }
            }
        }
        int n = qt;
        if (n < 6 * k * k || n > 120 * k * k) return Double.NaN;
        double mx = 0, my = 0;
        for (int i = 0; i < n; i++) { mx += q[i] % d; my += q[i] / d; }
        mx /= n; my /= n;
        // three corners: farthest from centroid, then farthest from that, then farthest from the line between them
        int a = far(q, n, d, mx, my), b = far(q, n, d, q[a] % d, q[a] / d);
        double ax = q[a] % d, ay = q[a] / d, bx = q[b] % d, by = q[b] / d;
        int c = 0; double cd = -1;
        for (int i = 0; i < n; i++) {
            double px = q[i] % d, py = q[i] / d;
            double dist = Math.abs((bx - ax) * (ay - py) - (ax - px) * (by - ay));
            if (dist > cd) { cd = dist; c = i; }
        }
        double[][] P = {{ax, ay}, {bx, by}, {q[c] % d, q[c] / d}};
        int tip = 0; double best = -2;
        for (int i = 0; i < 3; i++) {
            double[] o = P[i], u = P[(i + 1) % 3], v = P[(i + 2) % 3];
            double ux = u[0] - o[0], uy = u[1] - o[1], vx = v[0] - o[0], vy = v[1] - o[1];
            double nn = Math.sqrt((ux * ux + uy * uy) * (vx * vx + vy * vy));
            double cos = nn < 1e-9 ? -1 : (ux * vx + uy * vy) / nn;
            if (cos > best) { best = cos; tip = i; }
        }
        double fx = P[tip][0] - mx, fy = P[tip][1] - my;
        if (Math.hypot(fx, fy) < 1e-6) return Double.NaN;
        double deg = Math.toDegrees(Math.atan2(fx, -fy));
        return deg < 0 ? deg + 360 : deg;
    }

    private static int far(int[] q, int n, int d, double x0, double y0) {
        int bi = 0; double bd = -1;
        for (int i = 0; i < n; i++) {
            double dd = Math.hypot(q[i] % d - x0, q[i] / d - y0);
            if (dd > bd) { bd = dd; bi = i; }
        }
        return bi;
    }

    // ---------------------------------------------------------------------------------------------
    // Finding the minimap on a phone screen

    /**
     * Where MaaEnd's Android settings put the minimap, for a landscape screen of this size before the
     * left safe-area inset: 1280x720 UI scaled 1/0.8 (mobile UI is larger), ROI {49,44,118,120}.
     */
    public static Roi phoneGuess(int sw, int sh) {
        float s = Math.min(sw, sh) / 720f;
        Roi r = new Roi(108f / 0.8f * s, 104f / 0.8f * s, 58f / 0.8f * s);
        return r;
    }

    /** Tries left insets (notch / safe area) and small size changes; keeps the minimap place that matches best. */
    public Result calibrate(int[] screen, int sw, int sh, String zoneName) {
        long t0 = System.currentTimeMillis();
        Roi g = phoneGuess(sw, sh);
        Roi keep = roi;
        Result best = null; float bestOx = 0;
        int step = Math.max(4, Math.round(sh / 180f));
        for (int ox = 0; ox <= Math.round(sh * 0.22f); ox += step) {
            roi = new Roi(g.cx + ox, g.cy, g.r);
            reset();
            Result r = locate(screen, sw, sh, zoneName, true, 0);
            if (best == null || r.score > best.score) { best = r; bestOx = ox; }
        }
        Result out = best;
        if (best != null && best.found) {
            Zone z = zone(best.zone);
            float bcx = g.cx + bestOx, bcy = g.cy, br = g.r;
            // the player arrow sits at the minimap centre: matching alone cannot tell a moved centre from a moved player
            float[] ac = arrowCentre(screen, sw, sh, bcx, bcy, br * 0.4f, 220, br / 58f);
            String how = "arrow";
            if (ac != null) { bcx = ac[0]; bcy = ac[1]; } else how = "no arrow found, centre from matching only";
            double bs = -2;
            float bestR = br;
            double[] pos = {best.x, best.y};
            for (float f = 0.86f; f <= 1.141f; f += 0.02f) {
                Roi c = new Roi(bcx, bcy, br * f);
                Pyr p = template(screen, sw, sh, c, z.scale, white, iconDiff, dark);
                double[] r = refine(z, p, pos[0] - p.lv[0].w / 2.0, pos[1] - p.lv[0].h / 2.0, 8);
                if (r != null && r[2] > bs) { bs = r[2]; bestR = br * f; }
            }
            roi = new Roi(bcx, bcy, bestR);
            reset();
            out = locate(screen, sw, sh, best.zone, true, 0);
            out.note = String.format(java.util.Locale.US, "minimap centre (%.1f, %.1f) radius %.1f (%s)", roi.cx, roi.cy, roi.r, how);
        } else {
            roi = keep;
        }
        if (out != null) out.ms = System.currentTimeMillis() - t0;
        return out;
    }


    /** Centre of the white player-arrow blob nearest (cx, cy) within searchR, or null. k = minimap radius / 58. */
    public static float[] arrowCentre(int[] screen, int sw, int sh, float cx, float cy, float searchR, int white, float k) {
        int R = Math.round(searchR), x0 = Math.round(cx) - R, y0 = Math.round(cy) - R, d = 2 * R + 1;
        boolean[] wm = new boolean[d * d];
        for (int y = 0; y < d; y++)
            for (int x = 0; x < d; x++) {
                int sx = x0 + x, sy = y0 + y;
                if (sx >= 0 && sy >= 0 && sx < sw && sy < sh) wm[y * d + x] = isWhite(screen[sy * sw + sx], white);
            }
        boolean[] seen = new boolean[d * d];
        int[] q = new int[d * d];
        float[] best = null; double bd = 1e9;
        for (int s0 = 0; s0 < wm.length; s0++) {
            if (!wm[s0] || seen[s0]) continue;
            int qh = 0, qt = 0; q[qt++] = s0; seen[s0] = true;
            int minx = d, maxx = 0, miny = d, maxy = 0; double mx = 0, my = 0;
            while (qh < qt) {
                int i = q[qh++], x = i % d, y = i / d;
                mx += x; my += y;
                minx = Math.min(minx, x); maxx = Math.max(maxx, x); miny = Math.min(miny, y); maxy = Math.max(maxy, y);
                for (int dy = -1; dy <= 1; dy++) for (int dx = -1; dx <= 1; dx++) {
                    int nx = x + dx, ny = y + dy;
                    if (nx < 0 || ny < 0 || nx >= d || ny >= d) continue;
                    int j = ny * d + nx;
                    if (wm[j] && !seen[j]) { seen[j] = true; q[qt++] = j; }
                }
            }
            int n = qt, span = Math.max(maxx - minx, maxy - miny) + 1;
            if (n < 8 * k * k || n > 120 * k * k || span > 20 * k || span < 4 * k) continue;
            float fx = x0 + (float) (mx / n), fy = y0 + (float) (my / n);
            double dd = Math.hypot(fx - cx, fy - cy);
            if (dd < bd) { bd = dd; best = new float[]{fx, fy}; }
        }
        return best;
    }

    public double[] velocity() { return new double[]{vx, vy}; }
}
