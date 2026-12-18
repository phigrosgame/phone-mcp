package com.phonemcp;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Collections;

import ai.onnxruntime.OnnxJavaType;
import ai.onnxruntime.OnnxTensor;
import ai.onnxruntime.OrtEnvironment;
import ai.onnxruntime.OrtSession;

/**
 * Camera heading from the minimap, ported from MaaEnd's CameraOrientation (MaaEnd-AI model
 * polar_with_ref.onnx, AGPL-3.0). The minimap is unrolled into a polar strip (42 radii x 360 degrees)
 * next to the same strip cut from the zone's base map at the located position; the model returns a
 * probability for each degree. 0 = map north (up), clockwise. Plain Java, testable on a desktop JVM.
 */
public final class CameraOrientation implements AutoCloseable {

    static final int H = 42, W = 360, ROI_W = 118, ROI_H = 120;
    static final float POLE_U = 59f, POLE_V = 60f, R_IN = 12f, R_OUT = 54f;
    static final int REFINE = 5;
    static final float MIN_PEAK = 0.005f, SECONDARY_RATIO = 0.05f;

    private static final float[] SIN = new float[W], COS = new float[W];
    static {
        for (int i = 0; i < W; i++) {
            double a = Math.toRadians(i);
            SIN[i] = (float) Math.sin(a);
            COS[i] = (float) Math.cos(a);
        }
    }

    public static final class Heading {
        public double deg = Double.NaN, confidence;
        public boolean usedPrior;
        public long ms;
        public String toString() {
            return Double.isNaN(deg) ? "camera heading unknown"
                    : String.format(java.util.Locale.US, "camera %.0f° (conf %.2f%s)", deg, confidence, usedPrior ? ", prior" : "");
        }
    }

    private final OrtEnvironment env;
    private final OrtSession session;
    private final ByteBuffer buf = ByteBuffer.allocateDirect(H * W * 7).order(ByteOrder.nativeOrder());

    public CameraOrientation(byte[] model, String backend, int threads) throws Exception {
        env = OrtEnvironment.getEnvironment();
        OrtSession.SessionOptions o = new OrtSession.SessionOptions();
        Accel.apply(o, backend, threads);
        session = env.createSession(model, o);
    }

    @Override
    public void close() throws Exception {
        session.close();
    }

    /**
     * Minimap resampled to MaaEnd's 1280x720 ROI (118x120, pole at 59,60) by area averaging.
     * One ROI pixel = roi.r / roi.refR screen pixels. Returns packed RGB ints.
     */
    static int[] roi720(int[] screen, int sw, int sh, MapLocator.Roi roi) {
        float k = roi.r / roi.refR;
        int[] out = new int[ROI_W * ROI_H];
        int half = Math.max(0, (int) Math.floor(k / 2));
        for (int v = 0; v < ROI_H; v++)
            for (int u = 0; u < ROI_W; u++) {
                int sx = Math.round(roi.cx + (u - POLE_U) * k), sy = Math.round(roi.cy + (v - POLE_V) * k);
                int r = 0, g = 0, b = 0, n = 0;
                for (int j = -half; j <= half; j++)
                    for (int i = -half; i <= half; i++) {
                        int x = Math.min(sw - 1, Math.max(0, sx + i)), y = Math.min(sh - 1, Math.max(0, sy + j));
                        int p = screen[y * sw + x];
                        r += (p >> 16) & 255; g += (p >> 8) & 255; b += p & 255; n++;
                    }
                out[v * ROI_W + u] = ((r / n) << 16) | ((g / n) << 8) | (b / n);
            }
        return out;
    }

    /** Bilinear sample of a packed ARGB image; out = {a, r, g, b}. Outside: clamp, or 0 when !clamp. */
    static void sample(int[] img, int w, int h, float x, float y, boolean clamp, float[] out) {
        int x0 = (int) Math.floor(x), y0 = (int) Math.floor(y);
        float fx = x - x0, fy = y - y0;
        for (int c = 0; c < 4; c++) {
            int sh = 24 - 8 * c;
            float a = px(img, w, h, x0, y0, clamp, sh), b = px(img, w, h, x0 + 1, y0, clamp, sh);
            float d = px(img, w, h, x0, y0 + 1, clamp, sh), e = px(img, w, h, x0 + 1, y0 + 1, clamp, sh);
            out[c] = (a * (1 - fx) + b * fx) * (1 - fy) + (d * (1 - fx) + e * fx) * fy;
        }
    }

    private static float px(int[] img, int w, int h, int x, int y, boolean clamp, int shift) {
        if (x < 0 || y < 0 || x >= w || y >= h) {
            if (!clamp) return 0f;
            x = Math.min(w - 1, Math.max(0, x));
            y = Math.min(h - 1, Math.max(0, y));
        }
        return (img[y * w + x] >>> shift) & 255;
    }

    private static byte b(float v) {
        return (byte) Math.max(0, Math.min(255, Math.round(v)));
    }

    /** Fills buf with the [1,42,360,7] strip: observed B,G,R then reference B,G,R,A (BGR over white). */
    void buildStrip(int[] roi, int[] asset, int aw, int ah, double x, double y, float scale) {
        buf.clear();
        float[] o = new float[4], r = new float[4];
        float step = (R_OUT - R_IN) / H;
        for (int row = 0; row < H; row++) {
            float rad = R_IN + step * (row + 0.5f);
            for (int col = 0; col < W; col++) {
                float u = POLE_U + rad * SIN[col], v = POLE_V - rad * COS[col];
                sample(roi, ROI_W, ROI_H, u, v, true, o);
                sample(asset, aw, ah, (float) (x + (u - POLE_U) * scale), (float) (y + (v - POLE_V) * scale), false, r);
                float al = r[0] / 255f;
                buf.put(b(o[3])).put(b(o[2])).put(b(o[1]));
                buf.put(b(r[3] * al + 255 * (1 - al))).put(b(r[2] * al + 255 * (1 - al))).put(b(r[1] * al + 255 * (1 - al))).put(b(r[0]));
            }
        }
        buf.flip();
    }

    /**
     * Camera heading. asset = zone base image (ARGB, not premultiplied), x/y = located position in it,
     * scale = zone scale (ValleyIV 15/16). prior = last heading or NaN.
     */
    public synchronized Heading predict(int[] screen, int sw, int sh, MapLocator.Roi roi,
                                        int[] asset, int aw, int ah, double x, double y, float scale, double prior) throws Exception {
        long t0 = System.currentTimeMillis();
        buildStrip(roi720(screen, sw, sh, roi), asset, aw, ah, x, y, scale);
        float[] pmf;
        OnnxTensor in = OnnxTensor.createTensor(env, buf, new long[]{1, H, W, 7}, OnnxJavaType.UINT8);
        try {
            OrtSession.Result res = session.run(Collections.singletonMap("strip", in));
            try {
                pmf = ((float[][]) ((OnnxTensor) res.get(0)).getValue())[0];
            } finally {
                res.close();
            }
        } finally {
            in.close();
        }
        Heading hd = decode(pmf, prior);
        hd.ms = System.currentTimeMillis() - t0;
        return hd;
    }

    static double circ(double a, double b, int n) {
        double d = Math.abs(a - b);
        return Math.min(d, n - d);
    }

    /** MaaEnd decode_pmf: argmax (or the peak near the prior when there are two), then a +-5 bin circular mean. */
    static Heading decode(float[] pmf, double prior) {
        Heading h = new Heading();
        int n = pmf.length;
        if (n == 0) return h;
        double rs = 0, rc = 0;
        int center = 0;
        for (int j = 0; j < n; j++) {
            if (!(pmf[j] >= 0) || Float.isInfinite(pmf[j])) return h;
            double t = 2 * Math.PI * j / n;
            rs += pmf[j] * Math.sin(t);
            rc += pmf[j] * Math.cos(t);
            if (pmf[j] > pmf[center]) center = j;
        }
        int primary = center;
        if (!Double.isNaN(prior)) {
            double pb = ((prior % 360 + 360) % 360) * n / 360.0;
            int priorPeak = primary;
            double nearest = REFINE + 1;
            boolean hasPrior = false, hasSecondary = false;
            for (int j = 0; j < n; j++) {
                if (pmf[j] < MIN_PEAK || pmf[j] < pmf[primary] * SECONDARY_RATIO) continue;
                double pd = circ(j, primary, n);
                if (j != primary && pd <= 2 * REFINE) continue;
                if (pmf[j] <= pmf[(j + n - 1) % n] || pmf[j] < pmf[(j + 1) % n]) continue;
                boolean localMax = true;
                for (int o = -REFINE; o <= REFINE; o++) if (pmf[((j + o) % n + n) % n] > pmf[j]) { localMax = false; break; }
                if (!localMax) continue;
                hasSecondary |= pd > 2 * REFINE;
                double d = circ(j, pb, n);
                if (d <= REFINE && d < nearest) { priorPeak = j; nearest = d; hasPrior = true; }
            }
            if (hasSecondary && hasPrior) { center = priorPeak; h.usedPrior = true; }
        }
        double ws = 0, wc = 0, mass = 0;
        for (int o = -REFINE; o <= REFINE; o++) {
            int col = ((center + o) % n + n) % n;
            double t = 2 * Math.PI * col / n;
            ws += pmf[col] * Math.sin(t);
            wc += pmf[col] * Math.cos(t);
            mass += pmf[col];
        }
        double dec = (Math.toDegrees(Math.atan2(ws, wc)) + 360) % 360;
        if (dec >= 360) dec = 0;
        double align = Math.cos(Math.toRadians(Math.abs(dec - Math.toDegrees(Math.atan2(rs, rc)))));
        h.deg = dec;
        h.confidence = h.usedPrior && mass > 0 ? Math.min(1, Math.max(0, Math.hypot(ws, wc) / mass))
                : Math.min(1, Math.max(0, Math.hypot(rs, rc) * align));
        return h;
    }
}
