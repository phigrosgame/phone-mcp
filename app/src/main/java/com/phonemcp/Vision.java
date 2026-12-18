package com.phonemcp;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;

/** Image recognition without OpenCV: template matching (normalised cross-correlation) and color matching. */
public final class Vision {

    private Vision() {
    }

    /** One recognition result in screen coordinates. */
    public static final class Hit {
        public final int x, y, w, h;
        public final double score;
        public String text; // OCR / element text, or a model's label
        public int cls = -1; // neural network class index
        public int expectedOrder; // position in the node's expected list
        public int trackId;       // > 0 when a tracker follows this object across frames
        public double vx, vy;     // tracked speed in screen pixels per second

        public Hit(int x, int y, int w, int h, double score) {
            this.x = x;
            this.y = y;
            this.w = w;
            this.h = h;
            this.score = score;
        }

        public int[] box() {
            return new int[]{x, y, w, h};
        }

        public int cx() {
            return x + w / 2;
        }

        public int cy() {
            return y + h / 2;
        }

        @Override
        public String toString() {
            return "[" + x + "," + y + "," + w + "," + h + "] score " + String.format(java.util.Locale.US, "%.3f", score)
                    + (text != null ? " \"" + text + "\"" : "")
                    + (trackId > 0 ? String.format(java.util.Locale.US, " id %d speed (%.0f,%.0f) px/s", trackId, vx, vy) : "");
        }

        /** Where the center will be after ms milliseconds, from the tracked speed. */
        public int[] predict(long ms) {
            return new int[]{(int) Math.round(cx() + vx * ms / 1000.0), (int) Math.round(cy() + vy * ms / 1000.0)};
        }
    }

    // ================================================================ template matching

    /**
     * Finds where {@code tpl} appears inside {@code roi} of {@code screen}. Uses TM_CCOEFF_NORMED-style scores
     * (1 = identical, 0 = unrelated). Searches a downscaled copy first, then refines each candidate at full size.
     */
    public static List<Hit> templateMatch(Img screen, int[] roi, Img tpl, double threshold, int maxResults) {
        int[] r = screen.clampRect(roi);
        List<Hit> out = new ArrayList<Hit>();
        if (tpl.w > r[2] || tpl.h > r[3]) return out;
        Img area = screen.crop(r);

        double s = Math.min(1.0, Math.max(14.0 / Math.min(tpl.w, tpl.h), 400.0 / Math.min(screen.w, screen.h)));
        Img aS = s < 1 ? area.resize((int) Math.round(area.w * s), (int) Math.round(area.h * s)) : area;
        Img tS = s < 1 ? tpl.resize(Math.max(1, (int) Math.round(tpl.w * s)), Math.max(1, (int) Math.round(tpl.h * s))) : tpl;
        if (tS.w > aS.w || tS.h > aS.h) return out;

        float[] scores = nccMap(aS.gray(), aS.w, aS.h, tS.gray(), tS.w, tS.h);
        int mw = aS.w - tS.w + 1, mh = aS.h - tS.h + 1;
        double coarse = s < 1 ? threshold - 0.15 : threshold;
        List<int[]> peaks = peaks(scores, mw, mh, coarse, Math.max(1, Math.min(tS.w, tS.h) / 2), maxResults * 3 + 5);

        float[] fullGray = null, tplGray = null;
        for (int[] p : peaks) {
            int bx, by;
            double best;
            if (s < 1) {
                if (fullGray == null) {
                    fullGray = area.gray();
                    tplGray = tpl.gray();
                }
                int cx = (int) Math.round(p[0] / s), cy = (int) Math.round(p[1] / s);
                int rad = (int) Math.ceil(1 / s) + 1;
                int x0 = Math.max(0, cx - rad), y0 = Math.max(0, cy - rad);
                int x1 = Math.min(area.w - tpl.w, cx + rad), y1 = Math.min(area.h - tpl.h, cy + rad);
                best = -2;
                bx = cx;
                by = cy;
                for (int y = y0; y <= y1; y++)
                    for (int x = x0; x <= x1; x++) {
                        double sc = nccAt(fullGray, area.w, x, y, tplGray, tpl.w, tpl.h);
                        if (sc > best) {
                            best = sc;
                            bx = x;
                            by = y;
                        }
                    }
                if (best == -2) continue;
            } else {
                bx = p[0];
                by = p[1];
                best = scores[p[1] * mw + p[0]];
            }
            if (best < threshold) continue;
            Hit h = new Hit(r[0] + bx, r[1] + by, tpl.w, tpl.h, best);
            boolean dup = false;
            for (Hit o : out) {
                if (Math.abs(o.x - h.x) < tpl.w / 2 && Math.abs(o.y - h.y) < tpl.h / 2) {
                    dup = true;
                    break;
                }
            }
            if (!dup) out.add(h);
            if (out.size() >= maxResults) break;
        }
        Collections.sort(out, BY_SCORE);
        return out;
    }

    static final Comparator<Hit> BY_SCORE = new Comparator<Hit>() {
        @Override
        public int compare(Hit a, Hit b) {
            return Double.compare(b.score, a.score);
        }
    };

    /** Score map for every top-left position; uses integral images for window sums. */
    static float[] nccMap(float[] g, int gw, int gh, float[] t, int tw, int th) {
        int n = tw * th;
        double tm = 0;
        for (float v : t) tm += v;
        tm /= n;
        float[] tz = new float[n];
        double tn = 0;
        for (int i = 0; i < n; i++) {
            tz[i] = (float) (t[i] - tm);
            tn += tz[i] * tz[i];
        }
        tn = Math.sqrt(tn);
        // integral images of g and g^2
        int iw = gw + 1;
        double[] s1 = new double[iw * (gh + 1)], s2 = new double[iw * (gh + 1)];
        for (int y = 0; y < gh; y++) {
            double r1 = 0, r2 = 0;
            for (int x = 0; x < gw; x++) {
                float v = g[y * gw + x];
                r1 += v;
                r2 += v * v;
                s1[(y + 1) * iw + x + 1] = s1[y * iw + x + 1] + r1;
                s2[(y + 1) * iw + x + 1] = s2[y * iw + x + 1] + r2;
            }
        }
        int mw = gw - tw + 1, mh = gh - th + 1;
        float[] out = new float[mw * mh];
        for (int y = 0; y < mh; y++) {
            for (int x = 0; x < mw; x++) {
                double sum = s1[(y + th) * iw + x + tw] - s1[y * iw + x + tw] - s1[(y + th) * iw + x] + s1[y * iw + x];
                double sq = s2[(y + th) * iw + x + tw] - s2[y * iw + x + tw] - s2[(y + th) * iw + x] + s2[y * iw + x];
                double var = sq - sum * sum / n;
                if (tn < 1e-3) { // flat template: compare brightness only
                    out[y * mw + x] = (float) (var < 25.0 * n ? 1 - Math.abs(sum / n - tm) / 255.0 : 0);
                    continue;
                }
                if (var < 1e-3) {
                    out[y * mw + x] = 0;
                    continue;
                }
                double num = 0;
                for (int ty = 0; ty < th; ty++) {
                    int go = (y + ty) * gw + x, to = ty * tw;
                    for (int tx = 0; tx < tw; tx++) num += g[go + tx] * tz[to + tx];
                }
                out[y * mw + x] = (float) (num / (Math.sqrt(var) * tn));
            }
        }
        return out;
    }

    static double nccAt(float[] g, int gw, int x, int y, float[] t, int tw, int th) {
        int n = tw * th;
        double sg = 0, st = 0;
        for (int ty = 0; ty < th; ty++)
            for (int tx = 0; tx < tw; tx++) {
                sg += g[(y + ty) * gw + x + tx];
                st += t[ty * tw + tx];
            }
        double mg = sg / n, mt = st / n, num = 0, dg = 0, dt = 0;
        for (int ty = 0; ty < th; ty++)
            for (int tx = 0; tx < tw; tx++) {
                double a = g[(y + ty) * gw + x + tx] - mg, b = t[ty * tw + tx] - mt;
                num += a * b;
                dg += a * a;
                dt += b * b;
            }
        if (dt < 1e-3) return dg < 25.0 * n ? 1 - Math.abs(mg - mt) / 255.0 : 0;
        if (dg < 1e-3) return 0;
        return num / Math.sqrt(dg * dt);
    }

    /** Local maxima at or above {@code min}, separated by at least {@code sep} pixels, best first. */
    static List<int[]> peaks(float[] m, int w, int h, double min, int sep, int limit) {
        List<int[]> cand = new ArrayList<int[]>();
        for (int y = 0; y < h; y++)
            for (int x = 0; x < w; x++) {
                float v = m[y * w + x];
                if (v < min) continue;
                boolean max = true;
                for (int dy = -1; dy <= 1 && max; dy++)
                    for (int dx = -1; dx <= 1; dx++) {
                        int xx = x + dx, yy = y + dy;
                        if ((dx != 0 || dy != 0) && xx >= 0 && yy >= 0 && xx < w && yy < h && m[yy * w + xx] > v) {
                            max = false;
                            break;
                        }
                    }
                if (max) cand.add(new int[]{x, y, Float.floatToIntBits(v)});
            }
        Collections.sort(cand, new Comparator<int[]>() {
            @Override
            public int compare(int[] a, int[] b) {
                return Float.compare(Float.intBitsToFloat(b[2]), Float.intBitsToFloat(a[2]));
            }
        });
        List<int[]> out = new ArrayList<int[]>();
        for (int[] c : cand) {
            boolean ok = true;
            for (int[] o : out) {
                if (Math.abs(o[0] - c[0]) < sep && Math.abs(o[1] - c[1]) < sep) {
                    ok = false;
                    break;
                }
            }
            if (ok) out.add(c);
            if (out.size() >= limit) break;
        }
        return out;
    }

    // ================================================================ color matching

    public static final int RGB = 4, HSV = 40, GRAY = 6;

    /**
     * Counts pixels inside {@code roi} whose color lies within any [lower, upper] range.
     * method 4 = RGB, 40 = HSV (OpenCV scale: H 0-179, S and V 0-255), 6 = gray.
     * Not connected: one hit (bounding box of all matching pixels) when at least {@code count} match.
     * Connected: one hit per 8-connected blob of at least {@code count} pixels, biggest first.
     */
    public static List<Hit> colorMatch(Img screen, int[] roi, int method, int[][] lower, int[][] upper,
                                       int count, boolean connected) {
        int[] r = screen.clampRect(roi);
        int rw = r[2], rh = r[3];
        boolean[] mask = new boolean[rw * rh];
        int total = 0, minX = Integer.MAX_VALUE, minY = Integer.MAX_VALUE, maxX = -1, maxY = -1;
        int[] c = new int[3];
        for (int y = 0; y < rh; y++) {
            int row = (r[1] + y) * screen.w + r[0];
            for (int x = 0; x < rw; x++) {
                channels(screen.px[row + x], method, c);
                boolean in = false;
                for (int k = 0; k < lower.length && !in; k++) {
                    boolean ok = true;
                    for (int ch = 0; ch < lower[k].length; ch++) {
                        if (c[ch] < lower[k][ch] || c[ch] > upper[k][ch]) {
                            ok = false;
                            break;
                        }
                    }
                    in = ok;
                }
                if (in) {
                    mask[y * rw + x] = true;
                    total++;
                    if (x < minX) minX = x;
                    if (y < minY) minY = y;
                    if (x > maxX) maxX = x;
                    if (y > maxY) maxY = y;
                }
            }
        }
        List<Hit> out = new ArrayList<Hit>();
        count = Math.max(1, count);
        if (!connected) {
            if (total >= count) out.add(new Hit(r[0] + minX, r[1] + minY, maxX - minX + 1, maxY - minY + 1, total));
            return out;
        }
        int[] stack = new int[rw * rh];
        for (int start = 0; start < mask.length; start++) {
            if (!mask[start]) continue;
            int sp = 0, n = 0, bx0 = rw, by0 = rh, bx1 = -1, by1 = -1;
            stack[sp++] = start;
            mask[start] = false;
            while (sp > 0) {
                int i = stack[--sp];
                int x = i % rw, y = i / rw;
                n++;
                if (x < bx0) bx0 = x;
                if (y < by0) by0 = y;
                if (x > bx1) bx1 = x;
                if (y > by1) by1 = y;
                for (int dy = -1; dy <= 1; dy++)
                    for (int dx = -1; dx <= 1; dx++) {
                        int xx = x + dx, yy = y + dy;
                        if (xx < 0 || yy < 0 || xx >= rw || yy >= rh) continue;
                        int j = yy * rw + xx;
                        if (mask[j]) {
                            mask[j] = false;
                            stack[sp++] = j;
                        }
                    }
            }
            if (n >= count) out.add(new Hit(r[0] + bx0, r[1] + by0, bx1 - bx0 + 1, by1 - by0 + 1, n));
        }
        Collections.sort(out, BY_SCORE);
        return out;
    }

    static void channels(int p, int method, int[] c) {
        int rr = (p >> 16) & 255, gg = (p >> 8) & 255, bb = p & 255;
        if (method == GRAY) {
            c[0] = (int) Math.round(0.299 * rr + 0.587 * gg + 0.114 * bb);
        } else if (method == HSV) {
            int max = Math.max(rr, Math.max(gg, bb)), min = Math.min(rr, Math.min(gg, bb));
            int d = max - min;
            double hh;
            if (d == 0) hh = 0;
            else if (max == rr) hh = 60.0 * (gg - bb) / d;
            else if (max == gg) hh = 120 + 60.0 * (bb - rr) / d;
            else hh = 240 + 60.0 * (rr - gg) / d;
            if (hh < 0) hh += 360;
            c[0] = (int) Math.round(hh / 2) % 180;
            c[1] = max == 0 ? 0 : (int) Math.round(255.0 * d / max);
            c[2] = max;
        } else {
            c[0] = rr;
            c[1] = gg;
            c[2] = bb;
        }
    }

    public static int channelCount(int method) {
        return method == GRAY ? 1 : 3;
    }
}
