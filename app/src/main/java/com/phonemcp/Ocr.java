package com.phonemcp;

import java.nio.FloatBuffer;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Map;

import ai.onnxruntime.OnnxTensor;
import ai.onnxruntime.OrtEnvironment;
import ai.onnxruntime.OrtSession;

/**
 * On-device text recognition with the PaddleOCR PP-OCRv4 models (det + rec, ONNX, Chinese + English),
 * run by ONNX Runtime. No network. Plain Java so it can be tested on a desktop JVM too.
 */
public final class Ocr implements AutoCloseable {

    private final OrtEnvironment env;
    private final OrtSession det, rec;
    private final String detIn, recIn;
    private final String[] chars;

    /** Longest side the detector sees; bigger finds smaller text but is slower. */
    public int maxSide = 1600;
    /** Read lines in batches (one model run per 8 lines) instead of one run per line. */
    public static volatile boolean batch = false;
    /** When > 0: the line finder sees the image shrunk so its longest side is at most this (faster, may miss tiny text). */
    public static volatile int detLimit = 0;
    /** Milliseconds of the last read(): finding lines, reading them. */
    public volatile long lastDetMs, lastRecMs;

    public Ocr(byte[] detModel, byte[] recModel, int threads) throws Exception {
        this(detModel, recModel, "cpu", threads);
    }

    public Ocr(byte[] detModel, byte[] recModel, String backend, int threads) throws Exception {
        env = OrtEnvironment.getEnvironment();
        OrtSession.SessionOptions o = new OrtSession.SessionOptions();
        Accel.apply(o, backend, threads);
        det = env.createSession(detModel, o);
        rec = env.createSession(recModel, o);
        detIn = det.getInputNames().iterator().next();
        recIn = rec.getInputNames().iterator().next();
        Map<String, String> meta = rec.getMetadata().getCustomMetadata();
        String c = meta.get("character");
        if (c == null) throw new IllegalStateException("rec model has no character list");
        String[] lines = c.split("\r?\n", -1);
        List<String> l = new ArrayList<String>();
        l.add(""); // CTC blank
        for (String s : lines) l.add(s);
        // drop a trailing empty line from split, then the space character PaddleOCR appends
        if (l.size() > 1 && l.get(l.size() - 1).isEmpty()) l.remove(l.size() - 1);
        l.add(" ");
        chars = l.toArray(new String[0]);
    }

    public static final class Text {
        public final String text;
        public final double score;
        public final int x, y, w, h;

        Text(String text, double score, int x, int y, int w, int h) {
            this.text = text;
            this.score = score;
            this.x = x;
            this.y = y;
            this.w = w;
            this.h = h;
        }
    }

    /** Detect every text line in the image, then read each one. Coordinates are relative to {@code img}. */
    public List<Text> read(Img img) throws Exception {
        long t0 = System.currentTimeMillis();
        List<int[]> boxes = detect(img);
        lastDetMs = System.currentTimeMillis() - t0;
        t0 = System.currentTimeMillis();
        List<Text> out = new ArrayList<Text>();
        if (!batch) {
            for (int[] b : boxes) {
                String[] r = new String[1];
                double sc = recognize(img.crop(b), r);
                if (r[0].trim().isEmpty()) continue;
                out.add(new Text(r[0].trim(), sc, b[0], b[1], b[2], b[3]));
            }
        } else {
        // read lines in batches of similar width: one model run per batch is much faster than one per line
        final Img[] lines = new Img[boxes.size()];
        Integer[] order = new Integer[boxes.size()];
        for (int i = 0; i < lines.length; i++) {
            Img l = img.crop(boxes.get(i));
            if (l.h >= l.w * 1.5) l = l.rotate90cw().rotate90cw().rotate90cw();
            lines[i] = l;
            order[i] = i;
        }
        java.util.Arrays.sort(order, new Comparator<Integer>() {
            @Override
            public int compare(Integer a, Integer b) {
                return Double.compare((double) lines[a].w / lines[a].h, (double) lines[b].w / lines[b].h);
            }
        });
        final int B = 8;
        for (int s = 0; s < order.length; s += B) {
            int n = Math.min(B, order.length - s);
            Img[] batch = new Img[n];
            for (int k = 0; k < n; k++) batch[k] = lines[order[s + k]];
            String[] texts = new String[n];
            double[] scores = recognizeBatch(batch, texts);
            for (int k = 0; k < n; k++) {
                if (texts[k].trim().isEmpty()) continue;
                int[] b = boxes.get(order[s + k]);
                out.add(new Text(texts[k].trim(), scores[k], b[0], b[1], b[2], b[3]));
            }
        }
        }
        lastRecMs = System.currentTimeMillis() - t0;
        Collections.sort(out, new Comparator<Text>() {
            @Override
            public int compare(Text a, Text b) {
                // same line if vertical centers are close
                int ca = a.y + a.h / 2, cb = b.y + b.h / 2;
                if (Math.abs(ca - cb) < Math.min(a.h, b.h) / 2) return Integer.compare(a.x, b.x);
                return Integer.compare(ca, cb);
            }
        });
        return out;
    }

    /** Read the whole image as one line (no detection). */
    public Text readLine(Img img) throws Exception {
        String[] r = new String[1];
        double sc = recognize(img, r);
        return new Text(r[0].trim(), sc, 0, 0, img.w, img.h);
    }

    // ================================================================ detection (DBNet)

    List<int[]> detect(Img img) throws Exception {
        double ratio = detLimit > 0 ? Math.min(1.0, (double) detLimit / Math.max(img.w, img.h))
                : Math.min((double) maxSide / Math.max(img.w, img.h), Math.max(1.0, Math.min(3.0, 736.0 / Math.min(img.w, img.h))));
        int rw = Math.max(32, (int) Math.round(img.w * ratio / 32) * 32);
        int rh = Math.max(32, (int) Math.round(img.h * ratio / 32) * 32);
        Img s = img.resize(rw, rh);
        float[] in = new float[3 * rw * rh];
        int plane = rw * rh;
        for (int i = 0; i < plane; i++) {
            int p = s.px[i];
            // BGR order, (v/255 - 0.5) / 0.5
            in[i] = (p & 255) / 127.5f - 1f;
            in[plane + i] = ((p >> 8) & 255) / 127.5f - 1f;
            in[2 * plane + i] = ((p >> 16) & 255) / 127.5f - 1f;
        }
        float[] prob;
        try (OnnxTensor t = OnnxTensor.createTensor(env, FloatBuffer.wrap(in), new long[]{1, 3, rh, rw});
             OrtSession.Result res = det.run(Collections.singletonMap(detIn, t))) {
            FloatBuffer fb = ((OnnxTensor) res.get(0)).getFloatBuffer();
            prob = new float[fb.remaining()];
            fb.get(prob);
        }
        if (prob.length != plane) throw new IllegalStateException("unexpected detector output size");

        // binarize at 0.3, dilate 2x2
        boolean[] bin = new boolean[plane];
        for (int y = 0; y < rh; y++)
            for (int x = 0; x < rw; x++) {
                boolean v = prob[y * rw + x] > 0.3f
                        || (x > 0 && prob[y * rw + x - 1] > 0.3f)
                        || (y > 0 && prob[(y - 1) * rw + x] > 0.3f)
                        || (x > 0 && y > 0 && prob[(y - 1) * rw + x - 1] > 0.3f);
                bin[y * rw + x] = v;
            }
        double sx = (double) img.w / rw, sy = (double) img.h / rh;
        List<int[]> boxes = new ArrayList<int[]>();
        int[] stack = new int[plane];
        for (int start = 0; start < plane && boxes.size() < 1000; start++) {
            if (!bin[start]) continue;
            int sp = 0, n = 0, x0 = rw, y0 = rh, x1 = -1, y1 = -1;
            double sum = 0;
            stack[sp++] = start;
            bin[start] = false;
            while (sp > 0) {
                int i = stack[--sp];
                int x = i % rw, y = i / rw;
                n++;
                sum += prob[i];
                if (x < x0) x0 = x;
                if (y < y0) y0 = y;
                if (x > x1) x1 = x;
                if (y > y1) y1 = y;
                for (int dy = -1; dy <= 1; dy++)
                    for (int dx = -1; dx <= 1; dx++) {
                        int xx = x + dx, yy = y + dy;
                        if (xx < 0 || yy < 0 || xx >= rw || yy >= rh) continue;
                        int j = yy * rw + xx;
                        if (bin[j]) {
                            bin[j] = false;
                            stack[sp++] = j;
                        }
                    }
            }
            int bw = x1 - x0 + 1, bh = y1 - y0 + 1;
            if (Math.min(bw, bh) < 3) continue;
            if (sum / n < 0.5) continue; // box_thresh
            double d = (double) bw * bh * 1.6 / (2.0 * (bw + bh)); // unclip ratio 1.6
            double ex0 = x0 - d, ey0 = y0 - d, ex1 = x1 + 1 + d, ey1 = y1 + 1 + d;
            if (Math.min(ex1 - ex0, ey1 - ey0) < 5) continue;
            int ox0 = clamp((int) Math.floor(ex0 * sx), img.w - 1), oy0 = clamp((int) Math.floor(ey0 * sy), img.h - 1);
            int ox1 = clamp((int) Math.ceil(ex1 * sx), img.w), oy1 = clamp((int) Math.ceil(ey1 * sy), img.h);
            if (ox1 - ox0 <= 3 || oy1 - oy0 <= 3) continue;
            boxes.add(new int[]{ox0, oy0, ox1 - ox0, oy1 - oy0});
        }
        return boxes;
    }

    private static int clamp(int v, int max) {
        return Math.max(0, Math.min(max, v));
    }

    // ================================================================ recognition (CTC)

    /** Reads several lines (already horizontal) in one model run. */
    double[] recognizeBatch(Img[] lines, String[] out) throws Exception {
        final int H = 48;
        int n = lines.length, imgW = 320;
        Img[] rs = new Img[n];
        for (int k = 0; k < n; k++) {
            double ratio = (double) lines[k].w / lines[k].h;
            int rw = Math.max(1, Math.min(H * 50, (int) Math.ceil(H * ratio)));
            rs[k] = lines[k].resize(rw, H);
            imgW = Math.max(imgW, rw);
        }
        int plane = H * imgW;
        float[] in = new float[n * 3 * plane];
        for (int k = 0; k < n; k++) {
            Img s = rs[k];
            int base = k * 3 * plane;
            for (int y = 0; y < H; y++)
                for (int x = 0; x < s.w; x++) {
                    int p = s.px[y * s.w + x];
                    int i = base + y * imgW + x;
                    in[i] = (p & 255) / 127.5f - 1f;
                    in[plane + i] = ((p >> 8) & 255) / 127.5f - 1f;
                    in[2 * plane + i] = ((p >> 16) & 255) / 127.5f - 1f;
                }
        }
        float[] pr;
        long[] shape;
        try (OnnxTensor t = OnnxTensor.createTensor(env, FloatBuffer.wrap(in), new long[]{n, 3, H, imgW});
             OrtSession.Result res = rec.run(Collections.singletonMap(recIn, t))) {
            OnnxTensor o = (OnnxTensor) res.get(0);
            shape = o.getInfo().getShape();
            FloatBuffer fb = o.getFloatBuffer();
            pr = new float[fb.remaining()];
            fb.get(pr);
        }
        int T = (int) shape[1], C = (int) shape[2];
        double[] scores = new double[n];
        for (int k = 0; k < n; k++) {
            int off = k * T * C;
            StringBuilder sb = new StringBuilder();
            double conf = 0;
            int kept = 0, prev = -1;
            for (int t = 0; t < T; t++) {
                int best = 0;
                float bv = pr[off + t * C];
                for (int c = 1; c < C; c++) {
                    float v = pr[off + t * C + c];
                    if (v > bv) {
                        bv = v;
                        best = c;
                    }
                }
                if (best != 0 && best != prev && best < chars.length) {
                    sb.append(chars[best]);
                    conf += bv;
                    kept++;
                }
                prev = best;
            }
            out[k] = sb.toString();
            scores[k] = kept == 0 ? 0 : conf / kept;
        }
        return scores;
    }

    double recognize(Img line, String[] out) throws Exception {
        if (line.h >= line.w * 1.5) { // vertical text: turn it to horizontal (counter-clockwise)
            line = line.rotate90cw().rotate90cw().rotate90cw();
        }
        final int H = 48;
        double ratio = (double) line.w / line.h;
        int imgW = (int) (H * Math.max(320.0 / H, ratio));
        imgW = Math.min(imgW, H * 50);
        int resizedW = Math.min(imgW, (int) Math.ceil(H * ratio));
        Img s = line.resize(Math.max(1, resizedW), H);
        float[] in = new float[3 * H * imgW];
        int plane = H * imgW;
        for (int y = 0; y < H; y++)
            for (int x = 0; x < s.w; x++) {
                int p = s.px[y * s.w + x];
                int i = y * imgW + x;
                in[i] = (p & 255) / 127.5f - 1f;
                in[plane + i] = ((p >> 8) & 255) / 127.5f - 1f;
                in[2 * plane + i] = ((p >> 16) & 255) / 127.5f - 1f;
            }
        float[] pr;
        long[] shape;
        try (OnnxTensor t = OnnxTensor.createTensor(env, FloatBuffer.wrap(in), new long[]{1, 3, H, imgW});
             OrtSession.Result res = rec.run(Collections.singletonMap(recIn, t))) {
            OnnxTensor o = (OnnxTensor) res.get(0);
            shape = o.getInfo().getShape();
            FloatBuffer fb = o.getFloatBuffer();
            pr = new float[fb.remaining()];
            fb.get(pr);
        }
        int T = (int) shape[1], C = (int) shape[2];
        StringBuilder sb = new StringBuilder();
        double conf = 0;
        int kept = 0, prev = -1;
        for (int t = 0; t < T; t++) {
            int best = 0;
            float bv = pr[t * C];
            for (int c = 1; c < C; c++) {
                float v = pr[t * C + c];
                if (v > bv) {
                    bv = v;
                    best = c;
                }
            }
            if (best != 0 && best != prev && best < chars.length) {
                sb.append(chars[best]);
                conf += bv;
                kept++;
            }
            prev = best;
        }
        out[0] = sb.toString();
        return kept == 0 ? 0 : conf / kept;
    }

    @Override
    public void close() throws Exception {
        det.close();
        rec.close();
    }
}
