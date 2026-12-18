package com.phonemcp;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;

/**
 * Follows objects across frames: gives each a stable id and a speed (pixels per second), so a script can lock onto
 * one enemy and aim where it is going. Greedy nearest match between the predicted position of each track and the
 * new hits (same label), within a gate of about two box sizes.
 */
final class Tracker {

    private static final class Track {
        int id;
        double cx, cy, vx, vy;
        long t;
        String label;
        int w, h;
    }

    private final List<Track> tracks = new ArrayList<Track>();
    private int nextId = 1;
    private final long forgetMs;
    /** The id a "lock" node keeps choosing while it is still seen. */
    int lockedId;

    Tracker(long forgetMs) {
        this.forgetMs = Math.max(100, forgetMs);
    }

    synchronized void update(List<Vision.Hit> hits, long now) {
        // forget tracks not seen for a while
        for (int i = tracks.size() - 1; i >= 0; i--) if (now - tracks.get(i).t > forgetMs) tracks.remove(i);
        final List<double[]> pairs = new ArrayList<double[]>(); // {dist, trackIndex, hitIndex}
        for (int ti = 0; ti < tracks.size(); ti++) {
            Track tr = tracks.get(ti);
            double dt = (now - tr.t) / 1000.0;
            double px = tr.cx + tr.vx * dt, py = tr.cy + tr.vy * dt;
            for (int hi = 0; hi < hits.size(); hi++) {
                Vision.Hit h = hits.get(hi);
                if (tr.label != null && h.text != null && !tr.label.equals(h.text)) continue;
                double gate = Math.max(60, 1.5 * Math.max(Math.max(h.w, h.h), Math.max(tr.w, tr.h)));
                double d = Math.hypot(h.cx() - px, h.cy() - py);
                if (d <= gate) pairs.add(new double[]{d, ti, hi});
            }
        }
        Collections.sort(pairs, new Comparator<double[]>() {
            @Override
            public int compare(double[] a, double[] b) {
                return Double.compare(a[0], b[0]);
            }
        });
        boolean[] usedT = new boolean[tracks.size()], usedH = new boolean[hits.size()];
        for (double[] p : pairs) {
            int ti = (int) p[1], hi = (int) p[2];
            if (usedT[ti] || usedH[hi]) continue;
            usedT[ti] = true;
            usedH[hi] = true;
            Track tr = tracks.get(ti);
            Vision.Hit h = hits.get(hi);
            double dt = (now - tr.t) / 1000.0;
            if (dt > 0.001) {
                double nvx = (h.cx() - tr.cx) / dt, nvy = (h.cy() - tr.cy) / dt;
                tr.vx = 0.5 * tr.vx + 0.5 * nvx;
                tr.vy = 0.5 * tr.vy + 0.5 * nvy;
            }
            tr.cx = h.cx();
            tr.cy = h.cy();
            tr.w = h.w;
            tr.h = h.h;
            tr.t = now;
            h.trackId = tr.id;
            h.vx = tr.vx;
            h.vy = tr.vy;
        }
        for (int hi = 0; hi < hits.size(); hi++) {
            if (usedH[hi]) continue;
            Vision.Hit h = hits.get(hi);
            Track tr = new Track();
            tr.id = nextId++;
            tr.cx = h.cx();
            tr.cy = h.cy();
            tr.w = h.w;
            tr.h = h.h;
            tr.t = now;
            tr.label = h.text;
            tracks.add(tr);
            h.trackId = tr.id;
        }
    }

    synchronized int size() {
        return tracks.size();
    }
}
