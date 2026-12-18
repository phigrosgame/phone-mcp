package com.phonemcp;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Finding things without a trained model: color blobs (e.g. red enemy health bars, yellow quest markers)
 * and moving areas (the difference between this frame and the previous one).
 * Both work on a sampled grid (every step-th pixel), so a full 1080x2392 screen takes a few ms.
 */
public final class Blobs {
    private Blobs() {
    }

    /** Filters and grouping for found regions. */
    public static final class Opt {
        public int step = 2;              // sample every step-th pixel in x and y
        public int minPixels = 1;         // minimum matching pixels (counted at full resolution, approximately)
        public int minW = 0, minH = 0, maxW = Integer.MAX_VALUE, maxH = Integer.MAX_VALUE;
        public double aspectMin = 0, aspectMax = Double.MAX_VALUE; // width / height
        public int merge = 0;             // join regions whose gap is at most this many pixels
        public int maxHits = 50;
    }

    /** Connected regions of a sampled mask; mask cell (gx, gy) is screen pixel (ox + gx*step, oy + gy*step). */
    static List<Vision.Hit> regions(boolean[] mask, int gw, int gh, int ox, int oy, Opt o, int screenW, int screenH) {
        int step = Math.max(1, o.step);
        List<int[]> raw = new ArrayList<int[]>(); // x0, y0, x1, y1 (inclusive, screen px), pixel count
        int[] stack = new int[gw * gh];
        boolean[] seen = new boolean[mask.length];
        for (int start = 0; start < mask.length; start++) {
            if (!mask[start] || seen[start]) continue;
            int sp = 0, n = 0, bx0 = gw, by0 = gh, bx1 = -1, by1 = -1;
            stack[sp++] = start;
            seen[start] = true;
            while (sp > 0) {
                int i = stack[--sp];
                int x = i % gw, y = i / gw;
                n++;
                if (x < bx0) bx0 = x;
                if (y < by0) by0 = y;
                if (x > bx1) bx1 = x;
                if (y > by1) by1 = y;
                for (int dy = -1; dy <= 1; dy++)
                    for (int dx = -1; dx <= 1; dx++) {
                        int xx = x + dx, yy = y + dy;
                        if (xx < 0 || yy < 0 || xx >= gw || yy >= gh) continue;
                        int j = yy * gw + xx;
                        if (mask[j] && !seen[j]) {
                            seen[j] = true;
                            stack[sp++] = j;
                        }
                    }
            }
            raw.add(new int[]{ox + bx0 * step, oy + by0 * step,
                    Math.min(screenW - 1, ox + bx1 * step + step - 1), Math.min(screenH - 1, oy + by1 * step + step - 1), n * step * step});
        }
        if (o.merge > 0) raw = merge(raw, o.merge);
        List<Vision.Hit> out = new ArrayList<Vision.Hit>();
        for (int[] b : raw) {
            int w = b[2] - b[0] + 1, h = b[3] - b[1] + 1;
            double aspect = (double) w / h;
            if (b[4] < o.minPixels || w < o.minW || h < o.minH || w > o.maxW || h > o.maxH) continue;
            if (aspect < o.aspectMin || aspect > o.aspectMax) continue;
            out.add(new Vision.Hit(b[0], b[1], w, h, b[4]));
        }
        Collections.sort(out, Vision.BY_SCORE);
        while (out.size() > o.maxHits) out.remove(out.size() - 1);
        return out;
    }

    static List<int[]> merge(List<int[]> boxes, int gap) {
        boolean changed = true;
        List<int[]> l = new ArrayList<int[]>(boxes);
        while (changed) {
            changed = false;
            outer:
            for (int i = 0; i < l.size(); i++) {
                for (int j = i + 1; j < l.size(); j++) {
                    int[] a = l.get(i), b = l.get(j);
                    if (a[0] - gap <= b[2] && b[0] - gap <= a[2] && a[1] - gap <= b[3] && b[1] - gap <= a[3]) {
                        l.set(i, new int[]{Math.min(a[0], b[0]), Math.min(a[1], b[1]), Math.max(a[2], b[2]), Math.max(a[3], b[3]), a[4] + b[4]});
                        l.remove(j);
                        changed = true;
                        break outer;
                    }
                }
            }
        }
        return l;
    }

    /** Color regions inside roi. lower/upper as in ColorMatch (several ranges allowed). */
    public static List<Vision.Hit> color(Img screen, int[] roi, int method, int[][] lower, int[][] upper, Opt o) {
        int[] r = screen.clampRect(roi);
        int step = Math.max(1, o.step);
        int gw = (r[2] + step - 1) / step, gh = (r[3] + step - 1) / step;
        if (gw <= 0 || gh <= 0) return new ArrayList<Vision.Hit>();
        boolean[] mask = new boolean[gw * gh];
        int[] c = new int[3];
        for (int gy = 0; gy < gh; gy++) {
            int y = r[1] + gy * step;
            int row = y * screen.w;
            for (int gx = 0; gx < gw; gx++) {
                Vision.channels(screen.px[row + r[0] + gx * step], method, c);
                for (int k = 0; k < lower.length; k++) {
                    boolean ok = true;
                    for (int ch = 0; ch < lower[k].length; ch++) {
                        if (c[ch] < lower[k][ch] || c[ch] > upper[k][ch]) {
                            ok = false;
                            break;
                        }
                    }
                    if (ok) {
                        mask[gy * gw + gx] = true;
                        break;
                    }
                }
            }
        }
        return regions(mask, gw, gh, r[0], r[1], o, screen.w, screen.h);
    }

    /** A small grayscale copy of the roi, for motion. */
    public static final class Gray {
        final int[] roi;
        final int step, gw, gh;
        final short[] v;
        final long t;

        Gray(int[] roi, int step, int gw, int gh, short[] v, long t) {
            this.roi = roi;
            this.step = step;
            this.gw = gw;
            this.gh = gh;
            this.v = v;
            this.t = t;
        }

        boolean sameShape(Gray o) {
            return o != null && o.step == step && o.gw == gw && o.gh == gh && java.util.Arrays.equals(o.roi, roi);
        }
    }

    public static Gray gray(Img screen, int[] roi, int step) {
        int[] r = screen.clampRect(roi);
        step = Math.max(1, step);
        int gw = (r[2] + step - 1) / step, gh = (r[3] + step - 1) / step;
        short[] v = new short[Math.max(0, gw * gh)];
        for (int gy = 0; gy < gh; gy++) {
            int row = (r[1] + gy * step) * screen.w + r[0];
            for (int gx = 0; gx < gw; gx++) {
                int p = screen.px[row + gx * step];
                v[gy * gw + gx] = (short) ((((p >> 16) & 255) * 77 + ((p >> 8) & 255) * 150 + (p & 255) * 29) >> 8);
            }
        }
        return new Gray(r, step, gw, gh, v, System.currentTimeMillis());
    }

    /** Result of a motion check. */
    public static final class Motion {
        public final List<Vision.Hit> hits;
        public final double changedFraction;
        public final boolean wholeScreen;

        Motion(List<Vision.Hit> hits, double f, boolean whole) {
            this.hits = hits;
            this.changedFraction = f;
            this.wholeScreen = whole;
        }
    }

    /**
     * Areas that changed between prev and cur by more than threshold (0..255 gray levels).
     * When more than maxFraction of the area changed (camera turned, screen switched), no regions are returned.
     */
    public static Motion motion(Gray prev, Gray cur, int threshold, double maxFraction, Opt o, int screenW, int screenH) {
        if (prev == null || !prev.sameShape(cur)) return new Motion(new ArrayList<Vision.Hit>(), 0, false);
        boolean[] mask = new boolean[cur.v.length];
        int changed = 0;
        for (int i = 0; i < mask.length; i++) {
            if (Math.abs(cur.v[i] - prev.v[i]) > threshold) {
                mask[i] = true;
                changed++;
            }
        }
        double f = mask.length == 0 ? 0 : (double) changed / mask.length;
        if (f > maxFraction) return new Motion(new ArrayList<Vision.Hit>(), f, true);
        Opt oo = o;
        if (oo.step != cur.step) {
            oo = new Opt();
            oo.step = cur.step;
            oo.minPixels = o.minPixels;
            oo.minW = o.minW;
            oo.minH = o.minH;
            oo.maxW = o.maxW;
            oo.maxH = o.maxH;
            oo.aspectMin = o.aspectMin;
            oo.aspectMax = o.aspectMax;
            oo.merge = o.merge;
            oo.maxHits = o.maxHits;
        }
        return new Motion(regions(mask, cur.gw, cur.gh, cur.roi[0], cur.roi[1], oo, screenW, screenH), f, false);
    }
}
