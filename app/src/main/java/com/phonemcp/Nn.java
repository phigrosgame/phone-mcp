package com.phonemcp;

import java.nio.FloatBuffer;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import ai.onnxruntime.NodeInfo;
import ai.onnxruntime.OnnxTensor;
import ai.onnxruntime.OrtEnvironment;
import ai.onnxruntime.OrtSession;
import ai.onnxruntime.TensorInfo;

/**
 * Neural-network recognition in the style of MaaFramework's NeuralNetworkDetect / NeuralNetworkClassify:
 * an ONNX model run by ONNX Runtime on the phone. Detect takes YOLOv8 / YOLO11 exports (output
 * [1, 4 + classes, boxes]); Classify takes any [1, 3, H, W] -> [1, classes] model. Plain Java, so it
 * can be tested on a desktop JVM too.
 */
public final class Nn implements AutoCloseable {

    public static final String DETECT = "detect", CLASSIFY = "classify";

    private final OrtEnvironment env;
    private final OrtSession session;
    private final String input;
    public final String kind;
    public final int inW, inH;
    public final String[] names;
    /** Milliseconds of the last run (resize + model + decode). */
    public volatile long lastMs;

    public Nn(String kind, byte[] model, int threads) throws Exception {
        this(kind, model, "cpu", threads);
    }

    public Nn(String kind, byte[] model, String backend, int threads) throws Exception {
        this.kind = kind;
        env = OrtEnvironment.getEnvironment();
        OrtSession.SessionOptions o = new OrtSession.SessionOptions();
        Accel.apply(o, backend, threads);
        session = env.createSession(model, o);
        input = session.getInputNames().iterator().next();
        NodeInfo ni = session.getInputInfo().get(input);
        long[] shape = ((TensorInfo) ni.getInfo()).getShape();
        if (shape.length != 4) throw new IllegalArgumentException("model input must be [1, 3, H, W], got " + java.util.Arrays.toString(shape));
        int def = DETECT.equals(kind) ? 640 : 224;
        inH = shape[2] > 0 ? (int) shape[2] : def;
        inW = shape[3] > 0 ? (int) shape[3] : def;
        Map<String, String> meta = session.getMetadata().getCustomMetadata();
        String n = null;
        for (String k : new String[]{"names", "name", "labels", "class_names"}) {
            if (meta.containsKey(k)) {
                n = meta.get(k);
                break;
            }
        }
        names = parseNames(n);
    }

    /** Ultralytics writes names as "{0: 'enemy', 1: 'boss'}"; also accepts a JSON list or one name per line. */
    static String[] parseNames(String s) {
        if (s == null || s.trim().isEmpty()) return new String[0];
        List<String> out = new ArrayList<String>();
        s = s.trim();
        if (s.startsWith("{")) {
            Matcher m = Pattern.compile("(\\d+)\\s*:\\s*(?:'([^']*)'|\"([^\"]*)\")").matcher(s);
            while (m.find()) {
                int i = Integer.parseInt(m.group(1));
                while (out.size() <= i) out.add("");
                out.set(i, m.group(2) != null ? m.group(2) : m.group(3));
            }
        } else if (s.startsWith("[")) {
            Matcher m = Pattern.compile("'([^']*)'|\"([^\"]*)\"").matcher(s);
            while (m.find()) out.add(m.group(1) != null ? m.group(1) : m.group(2));
        } else {
            for (String l : s.split("\r?\n|,")) if (!l.trim().isEmpty()) out.add(l.trim());
        }
        return out.toArray(new String[0]);
    }

    public String label(int cls) {
        return cls >= 0 && cls < names.length && !names[cls].isEmpty() ? names[cls] : "Unknown" + (names.length == 0 ? "" : "");
    }

    public static final class Det {
        public final int cls;
        public final float score;
        public final int x, y, w, h; // in the image given to run()

        Det(int cls, float score, int x, int y, int w, int h) {
            this.cls = cls;
            this.score = score;
            this.x = x;
            this.y = y;
            this.w = w;
            this.h = h;
        }
    }

    /** RGB / 255, CHW, after scaling {@code img} by s and placing it at (px, py) on a gray (114) canvas. */
    private float[] tensor(Img img, double s, int px, int py, boolean letterbox) {
        int W = inW, H = inH, plane = W * H;
        float[] t = new float[3 * plane];
        float gray = 114f / 255f;
        if (letterbox) java.util.Arrays.fill(t, gray);
        int nw = letterbox ? (int) Math.round(img.w * s) : W, nh = letterbox ? (int) Math.round(img.h * s) : H;
        Img r = img.resize(nw, nh);
        for (int y = 0; y < nh; y++) {
            int ty = y + py;
            if (ty < 0 || ty >= H) continue;
            for (int x = 0; x < nw; x++) {
                int tx = x + px;
                if (tx < 0 || tx >= W) continue;
                int p = r.px[y * nw + x], i = ty * W + tx;
                t[i] = ((p >> 16) & 255) / 255f;
                t[plane + i] = ((p >> 8) & 255) / 255f;
                t[2 * plane + i] = (p & 255) / 255f;
            }
        }
        return t;
    }

    /** YOLO detection on img. Returns boxes in img coordinates, best first, after per-class NMS. */
    public List<Det> detect(Img img, float minScore, float iou) throws Exception {
        long t0 = System.currentTimeMillis();
        double s = Math.min((double) inW / img.w, (double) inH / img.h);
        int nw = (int) Math.round(img.w * s), nh = (int) Math.round(img.h * s);
        int px = (inW - nw) / 2, py = (inH - nh) / 2;
        float[] data = tensor(img, s, px, py, true);
        List<Det> raw = new ArrayList<Det>();
        OnnxTensor in = OnnxTensor.createTensor(env, FloatBuffer.wrap(data), new long[]{1, 3, inH, inW});
        try {
            OrtSession.Result res = session.run(Collections.singletonMap(input, in));
            try {
                OnnxTensor out = (OnnxTensor) res.get(0);
                long[] sh = out.getInfo().getShape();
                FloatBuffer fb = out.getFloatBuffer();
                float[] o = new float[fb.remaining()];
                fb.get(o);
                if (sh.length != 3) throw new IllegalStateException("unexpected detect output shape " + java.util.Arrays.toString(sh));
                int a = (int) sh[1], b = (int) sh[2];
                // YOLOv8/11: [1, 4+nc, N] with N (anchors) > 4+nc. Some exports are transposed: [1, N, 4+nc].
                boolean transposed = a > b;
                int feats = transposed ? b : a, n = transposed ? a : b, nc = feats - 4;
                if (nc < 1) throw new IllegalStateException("output has no class scores: " + java.util.Arrays.toString(sh));
                for (int i = 0; i < n; i++) {
                    int best = -1;
                    float bs = minScore;
                    for (int c = 0; c < nc; c++) {
                        float v = transposed ? o[i * feats + 4 + c] : o[(4 + c) * n + i];
                        if (v > bs) {
                            bs = v;
                            best = c;
                        }
                    }
                    if (best < 0) continue;
                    float cx = transposed ? o[i * feats] : o[i], cy = transposed ? o[i * feats + 1] : o[n + i];
                    float w = transposed ? o[i * feats + 2] : o[2 * n + i], h = transposed ? o[i * feats + 3] : o[3 * n + i];
                    double x0 = (cx - w / 2 - px) / s, y0 = (cy - h / 2 - py) / s;
                    double x1 = (cx + w / 2 - px) / s, y1 = (cy + h / 2 - py) / s;
                    x0 = Math.max(0, x0);
                    y0 = Math.max(0, y0);
                    x1 = Math.min(img.w, x1);
                    y1 = Math.min(img.h, y1);
                    if (x1 - x0 < 1 || y1 - y0 < 1) continue;
                    raw.add(new Det(best, bs, (int) Math.round(x0), (int) Math.round(y0),
                            (int) Math.round(x1 - x0), (int) Math.round(y1 - y0)));
                }
            } finally {
                res.close();
            }
        } finally {
            in.close();
        }
        List<Det> out = nms(raw, iou);
        lastMs = System.currentTimeMillis() - t0;
        return out;
    }

    static List<Det> nms(List<Det> l, float iou) {
        Collections.sort(l, new java.util.Comparator<Det>() {
            @Override
            public int compare(Det a, Det b) {
                return Float.compare(b.score, a.score);
            }
        });
        List<Det> keep = new ArrayList<Det>();
        for (Det d : l) {
            boolean ok = true;
            for (Det k : keep) {
                if (k.cls == d.cls && iou(k, d) > iou) {
                    ok = false;
                    break;
                }
            }
            if (ok) keep.add(d);
            if (keep.size() >= 300) break;
        }
        return keep;
    }

    static float iou(Det a, Det b) {
        int x0 = Math.max(a.x, b.x), y0 = Math.max(a.y, b.y);
        int x1 = Math.min(a.x + a.w, b.x + b.w), y1 = Math.min(a.y + a.h, b.y + b.h);
        if (x1 <= x0 || y1 <= y0) return 0;
        float inter = (float) (x1 - x0) * (y1 - y0);
        return inter / ((float) a.w * a.h + (float) b.w * b.h - inter);
    }

    /** Classifies the whole img (stretched to the model's input). Returns a probability per class. */
    public float[] classify(Img img) throws Exception {
        long t0 = System.currentTimeMillis();
        float[] data = tensor(img, 1, 0, 0, false);
        OnnxTensor in = OnnxTensor.createTensor(env, FloatBuffer.wrap(data), new long[]{1, 3, inH, inW});
        float[] o;
        try {
            OrtSession.Result res = session.run(Collections.singletonMap(input, in));
            try {
                FloatBuffer fb = ((OnnxTensor) res.get(0)).getFloatBuffer();
                o = new float[fb.remaining()];
                fb.get(o);
            } finally {
                res.close();
            }
        } finally {
            in.close();
        }
        // Softmax unless the model already gives probabilities.
        float sum = 0, min = Float.MAX_VALUE, max = -Float.MAX_VALUE;
        for (float v : o) {
            sum += v;
            min = Math.min(min, v);
            max = Math.max(max, v);
        }
        if (min < 0 || max > 1 || Math.abs(sum - 1) > 0.01) {
            double z = 0;
            for (int i = 0; i < o.length; i++) {
                o[i] = (float) Math.exp(o[i] - max);
                z += o[i];
            }
            for (int i = 0; i < o.length; i++) o[i] /= z;
        }
        lastMs = System.currentTimeMillis() - t0;
        return o;
    }

    @Override
    public void close() throws Exception {
        session.close();
    }
}
