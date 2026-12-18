package com.phonemcp;

import android.content.Context;
import android.graphics.PixelFormat;
import android.graphics.Point;
import android.hardware.display.DisplayManager;
import android.hardware.display.VirtualDisplay;
import android.media.Image;
import android.media.ImageReader;
import android.media.projection.MediaProjection;
import android.os.Handler;
import android.os.HandlerThread;
import android.util.DisplayMetrics;
import android.view.Display;

import java.nio.ByteBuffer;
import java.util.Locale;

/**
 * Continuous screen capture with MediaProjection: the screen is mirrored into an ImageReader, so a fresh frame is
 * always ready (up to the screen's refresh rate) instead of one screenshot at a time (about 3 per second).
 * Follows rotation: when a game turns landscape, the capture is resized to match.
 * Two sources: MediaProjection (the system asks the person once), or, when Shizuku is connected, a mirror made by the
 * shell side (like scrcpy), which needs no dialog.
 */
public final class ScreenCapture {

    static volatile ScreenCapture current;

    private final Context ctx;
    private final MediaProjection projection;
    private final HandlerThread thread = new HandlerThread("screen-capture");
    private final Handler handler;
    private VirtualDisplay display;
    private ImageReader reader;
    private int width, height;
    private volatile boolean running;

    // latest frame (raw RGBA copy) and its converted form
    private final Object lock = new Object();
    private ByteBuffer raw;
    private int rawW, rawH, rawStride;
    private long rawSeq, rawTime;
    private Img cachedImg;
    private long cachedSeq = -1;

    // stats
    private long framesInWindow, windowStart = System.currentTimeMillis();
    private volatile float fps;
    private volatile long lastConvertMs;

    /** Keeps the shell-side mirror alive: when this app dies, Shizuku's side sees it and stops the mirror. */
    private final android.os.Binder token = new android.os.Binder();

    public ScreenCapture(Context ctx, MediaProjection projection) {
        this.ctx = ctx.getApplicationContext();
        this.projection = projection;
        thread.start();
        handler = new Handler(thread.getLooper());
    }

    /** Shizuku source: no MediaProjection, no dialog. */
    public ScreenCapture(Context ctx) {
        this(ctx, null);
    }

    public boolean viaShizuku() {
        return projection == null;
    }

    /** Starts live capture through Shizuku. Throws if Shizuku cannot mirror the screen. */
    public static ScreenCapture startWithShizuku(Context ctx) throws Exception {
        if (!ShizukuBridge.ready()) throw new IllegalStateException("Shizuku is not connected");
        ScreenCapture old = current;
        if (old != null) old.stop();
        ScreenCapture c = new ScreenCapture(ctx);
        try {
            c.start();
        } catch (Exception e) {
            c.thread.quitSafely();
            throw e;
        }
        return c;
    }

    public void start() throws Exception {
        if (projection == null) {
            Point p = screenSize();
            width = p.x;
            height = p.y;
            reader = newReader(width, height);
            String r = ShizukuBridge.startCapture(reader.getSurface(), width, height, token);
            if (r == null || !r.startsWith("ok")) {
                reader.close();
                throw new IllegalStateException("Shizuku screen mirror failed: " + r);
            }
            running = true;
            current = this;
            PhoneService.log("live screen capture on through Shizuku (" + width + "x" + height + ", no dialog)");
            return;
        }
        projection.registerCallback(new MediaProjection.Callback() {
            @Override
            public void onStop() {
                PhoneService.log("screen capture stopped by the system");
                stop();
            }
        }, handler);
        Point p = screenSize();
        width = p.x;
        height = p.y;
        reader = newReader(width, height);
        DisplayMetrics dm = ctx.getResources().getDisplayMetrics();
        display = projection.createVirtualDisplay("phone-mcp", width, height, dm.densityDpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, reader.getSurface(), null, handler);
        running = true;
        current = this;
        PhoneService.log("live screen capture on (" + width + "x" + height + ")");
    }

    private ImageReader newReader(int w, int h) {
        ImageReader r = ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 3);
        r.setOnImageAvailableListener(new ImageReader.OnImageAvailableListener() {
            @Override
            public void onImageAvailable(ImageReader ir) {
                onFrame(ir);
            }
        }, handler);
        return r;
    }

    private Point screenSize() {
        DisplayManager dm = (DisplayManager) ctx.getSystemService(Context.DISPLAY_SERVICE);
        Point p = new Point();
        dm.getDisplay(Display.DEFAULT_DISPLAY).getRealSize(p);
        return p;
    }

    private void onFrame(ImageReader ir) {
        Image img = null;
        try {
            img = ir.acquireLatestImage();
            if (img == null || ir != reader) return;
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
            }
            framesInWindow++;
            long now = System.currentTimeMillis();
            if (now - windowStart >= 1000) {
                fps = framesInWindow * 1000f / (now - windowStart);
                framesInWindow = 0;
                windowStart = now;
            }
        } catch (Exception e) {
            // a frame lost during a resize is fine
        } finally {
            if (img != null) img.close();
        }
        // follow rotation
        Point p = screenSize();
        if (p.x != width || p.y != height) resize(p.x, p.y);
    }

    private void resize(int w, int h) {
        if (projection == null) {
            try {
                ImageReader old = reader;
                width = w;
                height = h;
                reader = newReader(w, h);
                String r = ShizukuBridge.startCapture(reader.getSurface(), w, h, token);
                old.close();
                PhoneService.log("screen capture follows rotation: " + w + "x" + h + (r.startsWith("ok") ? "" : " (" + r + ")"));
            } catch (Exception e) {
                PhoneService.log("capture resize failed: " + e.getMessage());
            }
            return;
        }
        try {
            ImageReader old = reader;
            width = w;
            height = h;
            reader = newReader(w, h);
            display.resize(w, h, ctx.getResources().getDisplayMetrics().densityDpi);
            display.setSurface(reader.getSurface());
            old.close();
            PhoneService.log("screen capture follows rotation: " + w + "x" + h);
        } catch (Exception e) {
            PhoneService.log("capture resize failed: " + e.getMessage());
        }
    }

    public boolean isRunning() {
        return running;
    }

    /**
     * The newest frame as an Img (converted once per frame). The screen only produces frames when something on it
     * changes, so an old frame of a still screen is still correct. Returns null before the first frame.
     */
    public Img latest(long unusedMaxAgeMs) {
        synchronized (lock) {
            if (raw == null) return null;
            if (cachedSeq == rawSeq && cachedImg != null) return cachedImg;
            long t0 = System.currentTimeMillis();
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
            lastConvertMs = System.currentTimeMillis() - t0;
            return cachedImg;
        }
    }

    public String status() {
        long age;
        synchronized (lock) {
            age = raw == null ? -1 : System.currentTimeMillis() - rawTime;
        }
        return String.format(Locale.US, "live capture%s %dx%d, %.0f new frames/s (frames only arrive when the screen changes), last frame %s, convert %d ms",
                projection == null ? " (Shizuku)" : "", width, height, fps, age < 0 ? "none yet" : age + " ms ago", lastConvertMs);
    }

    public void stop() {
        if (!running) return;
        running = false;
        if (current == this) current = null;
        if (projection == null) {
            try {
                ShizukuBridge.stopCapture();
            } catch (Exception ignored) {
            }
        }
        try {
            if (display != null) display.release();
        } catch (Exception ignored) {
        }
        try {
            if (reader != null) reader.close();
        } catch (Exception ignored) {
        }
        if (projection != null) {
            try {
                projection.stop();
            } catch (Exception ignored) {
            }
            thread.quitSafely();
            CaptureService.stopSelfIfRunning();
        } else {
            thread.quitSafely();
        }
    }
}
