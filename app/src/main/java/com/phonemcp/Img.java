package com.phonemcp;

/**
 * A plain ARGB image (no Android classes), so the recognition code can also run and be tested on a desktop JVM.
 */
public final class Img {
    public final int w, h;
    public final int[] px; // 0xAARRGGBB, row-major

    public Img(int w, int h, int[] px) {
        if (w <= 0 || h <= 0) throw new IllegalArgumentException("empty image " + w + "x" + h);
        this.w = w;
        this.h = h;
        this.px = px;
    }

    public Img(int w, int h) {
        this(w, h, new int[w * h]);
    }

    /** Clamp a rectangle [x, y, w, h] to this image. w or h of 0 or less means "to the edge". */
    public int[] clampRect(int[] r) {
        if (r == null) return new int[]{0, 0, w, h};
        int x = Math.max(0, Math.min(w - 1, r[0]));
        int y = Math.max(0, Math.min(h - 1, r[1]));
        int rw = r[2] <= 0 ? w - x : Math.min(r[2], w - x);
        int rh = r[3] <= 0 ? h - y : Math.min(r[3], h - y);
        return new int[]{x, y, Math.max(1, rw), Math.max(1, rh)};
    }

    public Img crop(int[] r) {
        int[] c = clampRect(r);
        int[] out = new int[c[2] * c[3]];
        for (int y = 0; y < c[3]; y++) System.arraycopy(px, (c[1] + y) * w + c[0], out, y * c[2], c[2]);
        return new Img(c[2], c[3], out);
    }

    /** Area-averaging downscale / bilinear upscale. */
    public Img resize(int nw, int nh) {
        nw = Math.max(1, nw);
        nh = Math.max(1, nh);
        if (nw == w && nh == h) return this;
        int[] out = new int[nw * nh];
        if (nw < w && nh < h) {
            // box filter: average all source pixels that fall into each destination pixel
            for (int y = 0; y < nh; y++) {
                int y0 = (int) ((long) y * h / nh), y1 = Math.max(y0 + 1, (int) ((long) (y + 1) * h / nh));
                for (int x = 0; x < nw; x++) {
                    int x0 = (int) ((long) x * w / nw), x1 = Math.max(x0 + 1, (int) ((long) (x + 1) * w / nw));
                    long r = 0, g = 0, b = 0;
                    int n = 0;
                    for (int yy = y0; yy < y1; yy++) {
                        int row = yy * w;
                        for (int xx = x0; xx < x1; xx++) {
                            int p = px[row + xx];
                            r += (p >> 16) & 255;
                            g += (p >> 8) & 255;
                            b += p & 255;
                            n++;
                        }
                    }
                    out[y * nw + x] = 0xff000000 | (int) (r / n) << 16 | (int) (g / n) << 8 | (int) (b / n);
                }
            }
        } else {
            float sx = (float) w / nw, sy = (float) h / nh;
            for (int y = 0; y < nh; y++) {
                float fy = Math.max(0, (y + 0.5f) * sy - 0.5f);
                int y0 = Math.min(h - 1, (int) fy), y1 = Math.min(h - 1, y0 + 1);
                float dy = fy - y0;
                for (int x = 0; x < nw; x++) {
                    float fx = Math.max(0, (x + 0.5f) * sx - 0.5f);
                    int x0 = Math.min(w - 1, (int) fx), x1 = Math.min(w - 1, x0 + 1);
                    float dx = fx - x0;
                    int a = px[y0 * w + x0], b = px[y0 * w + x1], c = px[y1 * w + x0], d = px[y1 * w + x1];
                    int rr = lerp2(a >> 16, b >> 16, c >> 16, d >> 16, dx, dy);
                    int gg = lerp2(a >> 8, b >> 8, c >> 8, d >> 8, dx, dy);
                    int bb = lerp2(a, b, c, d, dx, dy);
                    out[y * nw + x] = 0xff000000 | rr << 16 | gg << 8 | bb;
                }
            }
        }
        return new Img(nw, nh, out);
    }

    private static int lerp2(int a, int b, int c, int d, float dx, float dy) {
        a &= 255;
        b &= 255;
        c &= 255;
        d &= 255;
        float top = a + (b - a) * dx, bot = c + (d - c) * dx;
        return Math.max(0, Math.min(255, Math.round(top + (bot - top) * dy)));
    }

    /** Grayscale (0..255) as floats. */
    public float[] gray() {
        float[] g = new float[w * h];
        for (int i = 0; i < g.length; i++) {
            int p = px[i];
            g[i] = 0.299f * ((p >> 16) & 255) + 0.587f * ((p >> 8) & 255) + 0.114f * (p & 255);
        }
        return g;
    }

    public Img rotate90cw() {
        int[] out = new int[w * h];
        for (int y = 0; y < h; y++)
            for (int x = 0; x < w; x++) out[x * h + (h - 1 - y)] = px[y * w + x];
        return new Img(h, w, out);
    }
}
