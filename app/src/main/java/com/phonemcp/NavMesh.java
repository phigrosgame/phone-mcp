package com.phonemcp;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.security.MessageDigest;
import java.util.List;
import java.util.Locale;

/**
 * Route planning on 終末地 maps with MaaEnd's navmesh planner (AGPL-3.0, github.com/MaaEnd/MaaEnd,
 * agent/cpp-algo/source/Navmesh), built as a small arm64 program (lib/arm64-v8a/libnavplan.so).
 * It reads MaaEnd-AI's walkable-area data (~136 MB), downloaded once into files/nav/.
 * The program stays running between plans (zones load once) and is stopped after a few idle minutes.
 */
final class NavMesh {
    private NavMesh() {
    }

    static final String AI_SHA = "8fb78b9a6f7e39fc8e3b396b58d47b3404947090";
    static final String BASE = "https://raw.githubusercontent.com/MaaEnd/MaaEnd-AI/" + AI_SHA + "/map/navmesh/";
    static final String[][] FILES = {
            {"base.nav.gz", "88683854", "fe53e4c5392298e45e2a75c5affe16e6f802c26ef10301bdcac751513d17e38b"},
            {"base.fields.nav.gz", "21791979", "bfe47e458dd450f8121cff893f714d06b9c51aa254ccf9aa53aa2d3741301904"},
            {"base.occluder.gz", "25077289", "3ea77b0b16e77b9300db07c94d2379d683fd13e748212eeda3b1016dbef04450"},
    };
    static final long IDLE_MS = 5 * 60_000L;

    static volatile String dlState = "";
    static volatile boolean downloading;

    /** map_locate zone name -> navmesh geometry zone. */
    static String navZone(String zone) {
        if (zone == null) return null;
        switch (zone) {
            case "ValleyIV": return "map01base";
            case "Wuling": return "map02base";
            case "Dung01": return "dung01";
            case "IndieDg005": return "indie_dg005";
            case "IndieDg007": return "indie_dg007";
            case "IndieDg016": return "indie_dg016";
            case "OMVBase01": return "base01";
            default: return null;
        }
    }

    static File dir(Context c) {
        return new File(c.getFilesDir(), "nav");
    }

    static boolean ready(Context c) {
        for (String[] f : FILES) {
            File x = new File(dir(c), f[0]);
            if (!x.isFile() || x.length() != Long.parseLong(f[1])) return false;
        }
        return new File(dir(c), "ok").isFile();
    }

    static String status(Context c) {
        StringBuilder sb = new StringBuilder();
        long have = 0, total = 0;
        for (String[] f : FILES) {
            File x = new File(dir(c), f[0]), part = new File(dir(c), f[0] + ".part");
            total += Long.parseLong(f[1]);
            have += x.isFile() ? x.length() : (part.isFile() ? part.length() : 0);
        }
        sb.append(ready(c) ? "navmesh data ready" : String.format(Locale.US, "navmesh data %.0f / %.0f MB", have / 1e6, total / 1e6));
        if (downloading) sb.append(" (downloading: ").append(dlState).append(')');
        else if (!dlState.isEmpty()) sb.append(" (last download: ").append(dlState).append(')');
        sb.append(proc != null ? "; planner running" : "; planner not running");
        return sb.toString();
    }

    /** Resumable download with SHA-256 checks; runs in the background. */
    static synchronized String startDownload(final Context c) {
        if (downloading) return "already downloading: " + dlState;
        if (ready(c)) return "already downloaded";
        downloading = true;
        dlState = "starting";
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    File d = dir(c);
                    if (!d.isDirectory() && !d.mkdirs()) throw new Exception("cannot make " + d);
                    for (String[] f : FILES) {
                        File out = new File(d, f[0]);
                        long size = Long.parseLong(f[1]);
                        if (out.isFile() && out.length() == size) continue;
                        File part = new File(d, f[0] + ".part");
                        for (int attempt = 1; ; attempt++) {
                            try {
                                fetch(BASE + f[0], part, size, f[0]);
                                break;
                            } catch (Exception e) {
                                if (attempt >= 6) throw e;
                                dlState = f[0] + ": " + e.getMessage() + ", retry " + attempt;
                                Thread.sleep(3000L * attempt);
                            }
                        }
                        dlState = f[0] + ": checking";
                        String h = sha256(part);
                        if (!h.equals(f[2])) {
                            part.delete();
                            throw new Exception(f[0] + " checksum mismatch");
                        }
                        if (!part.renameTo(out)) throw new Exception("rename failed");
                    }
                    new FileOutputStream(new File(d, "ok")).close();
                    dlState = "done";
                } catch (Throwable e) {
                    dlState = "failed: " + e.getMessage();
                } finally {
                    downloading = false;
                }
            }
        }, "nav-download").start();
        return "download started (" + String.format(Locale.US, "%.0f", totalMb()) + " MB; best on Wi-Fi). Check with map_route action data.";
    }

    static double totalMb() {
        long t = 0;
        for (String[] f : FILES) t += Long.parseLong(f[1]);
        return t / 1e6;
    }

    static void fetch(String url, File part, long size, String label) throws Exception {
        long have = part.isFile() ? part.length() : 0;
        if (have > size) {
            part.delete();
            have = 0;
        }
        if (have == size) return;
        HttpURLConnection h = (HttpURLConnection) new URL(url).openConnection();
        h.setConnectTimeout(20000);
        h.setReadTimeout(30000);
        if (have > 0) h.setRequestProperty("Range", "bytes=" + have + "-");
        int code = h.getResponseCode();
        boolean append = code == 206;
        if (code != 200 && code != 206) throw new Exception("HTTP " + code);
        if (!append) have = 0;
        try (InputStream in = h.getInputStream(); OutputStream out = new FileOutputStream(part, append)) {
            byte[] buf = new byte[1 << 16];
            int n;
            long lastShow = 0;
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
                have += n;
                long now = System.currentTimeMillis();
                if (now - lastShow > 500) {
                    dlState = String.format(Locale.US, "%s %.1f / %.1f MB", label, have / 1e6, size / 1e6);
                    lastShow = now;
                }
            }
        } finally {
            h.disconnect();
        }
        if (part.length() != size) throw new Exception("short read " + part.length() + "/" + size);
    }

    static String sha256(File f) throws Exception {
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        try (InputStream in = new FileInputStream(f)) {
            byte[] buf = new byte[1 << 16];
            int n;
            while ((n = in.read(buf)) > 0) md.update(buf, 0, n);
        }
        StringBuilder sb = new StringBuilder();
        for (byte b : md.digest()) sb.append(String.format("%02x", b));
        return sb.toString();
    }

    static synchronized void deleteData(Context c) {
        stop();
        File[] fs = dir(c).listFiles();
        if (fs != null) for (File f : fs) f.delete();
        dlState = "";
    }

    // ------------------------------------------------------------------ planner process

    private static Process proc;
    private static OutputStream pin;
    private static BufferedReader pout;
    private static long lastUse;
    private static Thread reaper;

    static synchronized void stop() {
        if (proc != null) {
            proc.destroy();
            proc = null;
            pin = null;
            pout = null;
        }
    }

    private static void ensure(Context c) throws Exception {
        if (proc != null) {
            try {
                proc.exitValue();
                proc = null; // it ended
            } catch (IllegalThreadStateException alive) {
                return;
            }
        }
        if (!ready(c)) throw new Exception("navmesh data not downloaded (map_route action download)");
        File bin = new File(c.getApplicationInfo().nativeLibraryDir, "libnavplan.so");
        if (!bin.isFile()) throw new Exception("planner program missing in this build");
        ProcessBuilder pb = new ProcessBuilder(bin.getAbsolutePath(), new File(dir(c), "base.nav.gz").getAbsolutePath(),
                new File(dir(c), "nogo_zones.json").getAbsolutePath());
        pb.redirectErrorStream(false);
        Process p = pb.start();
        // drain stderr so it never blocks
        final InputStream err = p.getErrorStream();
        new Thread(new Runnable() {
            @Override
            public void run() {
                byte[] b = new byte[4096];
                try {
                    while (err.read(b) > 0) {
                    }
                } catch (Exception ignored) {
                }
            }
        }, "navplan-err").start();
        pin = p.getOutputStream();
        pout = new BufferedReader(new InputStreamReader(p.getInputStream(), "UTF-8"));
        proc = p;
        String first = pout.readLine();
        if (first == null || !first.contains("\"ready\":true")) {
            stop();
            throw new Exception("planner failed to start: " + first);
        }
        if (reaper == null) {
            reaper = new Thread(new Runnable() {
                @Override
                public void run() {
                    while (true) {
                        try {
                            Thread.sleep(30_000);
                        } catch (InterruptedException e) {
                            return;
                        }
                        synchronized (NavMesh.class) {
                            if (proc != null && System.currentTimeMillis() - lastUse > IDLE_MS) stop();
                        }
                    }
                }
            }, "navplan-reaper");
            reaper.setDaemon(true);
            reaper.start();
        }
    }

    private static synchronized JSONObject ask(Context c, String line) throws Exception {
        ensure(c);
        lastUse = System.currentTimeMillis();
        try {
            pin.write((line + "\n").getBytes("UTF-8"));
            pin.flush();
            String r = pout.readLine();
            if (r == null) throw new Exception("planner stopped");
            lastUse = System.currentTimeMillis();
            return new JSONObject(r);
        } catch (Exception e) {
            stop();
            throw e;
        }
    }

    static JSONObject warm(Context c, String navZone) throws Exception {
        return ask(c, "warm " + navZone);
    }

    /** Plan in base-map pixels. discs: {x, y, r} areas to avoid (e.g. where we got stuck). */
    static JSONObject plan(Context c, String navZone, double sx, double sy, double gx, double gy, List<double[]> discs) throws Exception {
        StringBuilder sb = new StringBuilder();
        sb.append(navZone).append(String.format(Locale.US, " %.3f %.3f %.3f %.3f -1e30 -1e30 ", sx, sy, gx, gy));
        int n = discs == null ? 0 : Math.min(64, discs.size());
        sb.append(n);
        for (int i = 0; i < n; i++) {
            double[] d = discs.get(i);
            sb.append(String.format(Locale.US, " %.2f %.2f %.2f", d[0], d[1], d[2]));
        }
        return ask(c, sb.toString());
    }

    /** Waypoints to drive: the planner's waypoint indices if given, else every point. Returns {x, y, height, clearance, isDrop}. */
    static java.util.ArrayList<double[]> waypoints(JSONObject plan) throws Exception {
        JSONArray pts = plan.getJSONArray("points");
        JSONArray wp = plan.optJSONArray("waypoints");
        JSONArray clr = plan.optJSONArray("clearance");
        JSONArray drops = plan.optJSONArray("drops");
        java.util.HashSet<Integer> dropIdx = new java.util.HashSet<Integer>();
        if (drops != null) for (int i = 0; i < drops.length(); i++) dropIdx.add(drops.getJSONArray(i).getInt(0));
        java.util.ArrayList<double[]> out = new java.util.ArrayList<double[]>();
        java.util.ArrayList<Integer> idx = new java.util.ArrayList<Integer>();
        if (wp != null && wp.length() > 0) for (int i = 0; i < wp.length(); i++) idx.add(wp.getInt(i));
        else for (int i = 1; i < pts.length(); i++) idx.add(i);
        for (int i : idx) {
            JSONArray p = pts.getJSONArray(i);
            double c = clr != null && i < clr.length() ? clr.getDouble(i) : 1.5;
            boolean drop = false;
            for (int d : dropIdx) if (d == i || d == i + 1) drop = true; // the edge or its landing
            out.add(new double[]{p.getDouble(0), p.getDouble(1), p.length() > 2 ? p.getDouble(2) : Double.NaN, c, drop ? 1 : 0});
        }
        return out;
    }

    /** Distance from (x,y) to the polyline pts[from..] (base pixels), starting from the previous point. */
    static double offTrack(double x, double y, double[] prev, List<double[]> pts, int from) {
        double best = Double.MAX_VALUE;
        double[] a = prev;
        for (int i = from; i < pts.size() && i < from + 3; i++) {
            double[] b = pts.get(i);
            if (a != null) best = Math.min(best, segDist(x, y, a[0], a[1], b[0], b[1]));
            a = b;
        }
        return best;
    }

    static double segDist(double px, double py, double ax, double ay, double bx, double by) {
        double vx = bx - ax, vy = by - ay, l2 = vx * vx + vy * vy;
        double t = l2 < 1e-9 ? 0 : Math.max(0, Math.min(1, ((px - ax) * vx + (py - ay) * vy) / l2));
        return Math.hypot(px - (ax + t * vx), py - (ay + t * vy));
    }
}
