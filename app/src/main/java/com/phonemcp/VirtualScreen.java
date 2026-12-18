package com.phonemcp;

import android.graphics.PixelFormat;
import android.media.Image;
import android.media.ImageReader;
import android.os.Handler;
import android.os.HandlerThread;

import java.nio.ByteBuffer;
import java.util.Locale;

/**
 * A separate screen of its own (like Maa's / scrcpy's "new display"): made by the Shizuku shell side, it draws into
 * this app's ImageReader and nobody sees it. An app (a game) can be started on it and keeps running there while the
 * person uses the real screen. When "aimed at" (target on), screenshots, OCR, recognition, scripts, taps, swipes and
 * Shizuku key presses go to this screen instead of the real one.
 */
public final class VirtualScreen {

    static volatile VirtualScreen current;
    /** Whether the tools aim at this screen instead of the real one. */
    static volatile boolean target;

    final int width, height, dpi, displayId;
    volatile String app = "";
    private final ImageReader reader;
    private volatile boolean running = true;

    private final Object lock = new Object();
    private ByteBuffer raw;
    private int rawW, rawH, rawStride;
    private long rawSeq, rawTime, created = System.currentTimeMillis();
    private Img cachedImg;
    private long cachedSeq = -1;
    private long framesInWindow, windowStart = System.currentTimeMillis();
    private volatile long totalFrames;
    private volatile float fps;

    private VirtualScreen(int w, int h, int dpi, ImageReader reader, int id) {
        this.width = w;
        this.height = h;
        this.dpi = dpi;
        this.reader = reader;
        this.displayId = id;
    }

    /** The display id touches and keys go to: the separate screen when aimed at, otherwise -1 (the real screen). */
    static int targetDisplay() {
        VirtualScreen v = current;
        return v != null && target && v.running ? v.displayId : -1;
    }

    static boolean aimed() {
        return targetDisplay() >= 0;
    }

    /** Makes a new separate screen (closing an earlier one). */
    static synchronized VirtualScreen create(int w, int h, int dpi, float fps) throws Exception {
        if (!ShizukuBridge.ready()) throw new IllegalStateException("a separate screen needs Shizuku (start Shizuku and allow 手機 MCP)");
        VirtualScreen old = current;
        if (old != null) old.close();
        HandlerThread th = new HandlerThread("virtual-screen-frames");
        th.start();
        final Handler handler = new Handler(th.getLooper());
        ImageReader r = ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 3);
        final VirtualScreen[] self = {null};
        r.setOnImageAvailableListener(new ImageReader.OnImageAvailableListener() {
            @Override
            public void onImageAvailable(ImageReader ir) {
                VirtualScreen v = self[0];
                if (v != null) v.onFrame(ir);
                else {
                    Image i = ir.acquireLatestImage();
                    if (i != null) i.close();
                }
            }
        }, handler);
        android.os.Binder tok = new android.os.Binder();
        String res = ShizukuBridge.vdCreate(r.getSurface(), w, h, dpi, tok, fps);
        if (res == null || !res.startsWith("ok ")) {
            r.close();
            th.quitSafely();
            throw new IllegalStateException("the separate screen could not be made: " + res
                    + (res != null && res.contains("older") ? "" : " (if this says unknown transaction, reopen the 手機 MCP app so the Shizuku side restarts)"));
        }
        String rest = res.substring(3).trim();
        int sp = rest.indexOf(' ');
        int id = Integer.parseInt(sp < 0 ? rest : rest.substring(0, sp));
        lastNote = sp < 0 ? "" : rest.substring(sp + 1);
        VirtualScreen v = new VirtualScreen(w, h, dpi, r, id);
        v.handlerThread = th;
        v.tokenRef = tok;
        self[0] = v;
        current = v;
        PhoneService.log("AI 開了一個獨立螢幕 " + w + "x" + h + " (display " + id + ")");
        return v;
    }

    static volatile String lastNote = "";
    private volatile long lastWant;
    private volatile boolean skipped;
    private HandlerThread handlerThread;
    @SuppressWarnings("unused")
    private android.os.Binder tokenRef; // keeps the shell side's death watch alive while this object lives

    String launch(String pkg, boolean restart) throws Exception {
        String r = ShizukuBridge.vdLaunch(pkg, restart);
        if (r != null && !r.startsWith("error")) {
            app = pkg;
            PhoneService.log("AI 在獨立螢幕開啟 " + pkg + (restart ? "（先關閉再開）" : ""));
        }
        return r;
    }

    private void onFrame(ImageReader ir) {
        Image img = null;
        try {
            img = ir.acquireLatestImage();
            if (img == null) return;
            long t = System.currentTimeMillis();
            totalFrames++;
            framesInWindow++;
            if (t - windowStart >= 1000) {
                fps = framesInWindow * 1000f / (t - windowStart);
                framesInWindow = 0;
                windowStart = t;
            }
            // nobody has looked for a few seconds: skip the copy (it was most of the cost of a running screen)
            if (raw != null && t - lastWant > 3000) {
                skipped = true;
                return;
            }
            Image.Plane pl = img.getPlanes()[0];
            ByteBuffer src = pl.getBuffer();
            int stride = pl.getRowStride() / 4;
            synchronized (lock) {
                if (raw == null || raw.capacity() < src.remaining()) raw = ByteBuffer.allocateDirect(src.remaining());
                raw.clear();
                raw.put(src);
                raw.flip();
                rawW = img.getWidth();
                rawH = img.getHeight();
                rawStride = stride;
                rawSeq++;
                rawTime = System.currentTimeMillis();
                skipped = false;
                lock.notifyAll();
            }
        } catch (Exception ignored) {
        } finally {
            if (img != null) img.close();
        }
    }

    /** The newest frame, or null before the app on it has drawn anything. */
    Img latest() {
        synchronized (lock) {
            long now = System.currentTimeMillis();
            boolean idle = now - lastWant > 3000;
            lastWant = now;
            if (raw == null) return null;
            if (idle && skipped) {
                // frames were being skipped: wait for a fresh one (a still screen sends none, then the last copy is current)
                long seq = rawSeq, until = now + 250;
                while (rawSeq == seq && System.currentTimeMillis() < until) {
                    try {
                        lock.wait(Math.max(1, until - System.currentTimeMillis()));
                    } catch (InterruptedException e) {
                        break;
                    }
                }
            }
            if (cachedSeq == rawSeq && cachedImg != null) return cachedImg;
            int w = rawW, h = rawH, stride = rawStride;
            int[] px = new int[w * h];
            ByteBuffer b = raw.duplicate();
            byte[] row = new byte[stride * 4];
            for (int y = 0; y < h; y++) {
                b.position(y * stride * 4);
                b.get(row, 0, Math.min(row.length, b.remaining()));
                int o = y * w;
                for (int x = 0, i = 0; x < w; x++, i += 4) {
                    px[o + x] = 0xff000000 | (row[i] & 255) << 16 | (row[i + 1] & 255) << 8 | (row[i + 2] & 255);
                }
            }
            cachedImg = new Img(w, h, px);
            cachedSeq = rawSeq;
            return cachedImg;
        }
    }

    /** A black frame of the right size, for before anything has been drawn. */
    Img blank() {
        return new Img(width, height, new int[width * height]);
    }

    long frameCount() { return totalFrames; }

    String status() {
        long age;
        synchronized (lock) {
            age = raw == null ? -1 : System.currentTimeMillis() - rawTime;
        }
        return String.format(Locale.US, "separate screen display %d, %dx%d at %d dpi, app %s, tools aimed %s, %.0f new frames/s, %d frames so far, last frame %s, open %d s",
                displayId, width, height, dpi, app.isEmpty() ? "(none started yet)" : app,
                target ? "HERE (screenshot, ocr, recognize, scripts, taps and Shizuku keys go to this screen)" : "at the real screen",
                (age < 0 || age > 1500) ? 0f : fps, totalFrames, age < 0 ? "none yet (an app has to draw on it first)" : age + " ms ago" + (age > 1500 ? " (a still screen sends no new frames; that is normal)" : ""),
                (System.currentTimeMillis() - created) / 1000);
    }

    boolean isRunning() {
        return running;
    }

    synchronized void close() {
        if (!running) return;
        running = false;
        if (current == this) {
            current = null;
            target = false;
        }
        try {
            ShizukuBridge.vdRelease();
        } catch (Exception ignored) {
        }
        try {
            reader.close();
        } catch (Exception ignored) {
        }
        if (handlerThread != null) handlerThread.quitSafely();
        PhoneService.log("AI 關閉獨立螢幕（上面的 App 會被關掉或移回主螢幕）");
    }
}
