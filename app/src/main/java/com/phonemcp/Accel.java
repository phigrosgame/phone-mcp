package com.phonemcp;

import java.util.HashMap;
import java.util.Map;

import ai.onnxruntime.OrtSession;

/** How the on-phone models run: plain CPU or the XNNPACK engine (often faster on ARM), and how many threads. */
final class Accel {
    private Accel() {
    }

    static volatile String backend = "cpu";
    static volatile int threads = 0; // 0 = auto

    static int autoThreads() {
        return Math.max(2, Math.min(4, Runtime.getRuntime().availableProcessors() / 2));
    }

    static void apply(OrtSession.SessionOptions o, String b, int t) throws Exception {
        int n = t > 0 ? t : autoThreads();
        o.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT);
        if ("xnnpack".equals(b)) {
            o.setIntraOpNumThreads(1);
            o.addConfigEntry("session.intra_op.allow_spinning", "0");
            Map<String, String> m = new HashMap<String, String>();
            m.put("intra_op_num_threads", String.valueOf(n));
            o.addXnnpack(m);
        } else {
            o.setIntraOpNumThreads(n);
        }
    }

    static String describe() {
        return backend + ", " + (threads > 0 ? threads : autoThreads()) + " threads";
    }
}
