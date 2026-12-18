package com.phonemcp;

import android.content.ComponentName;
import android.content.Context;
import android.content.ServiceConnection;
import android.os.IBinder;
import android.os.Parcel;
import android.os.ParcelFileDescriptor;
import android.os.SystemClock;
import android.view.KeyEvent;
import android.view.MotionEvent;

import java.io.File;


/**
 * The app side of Shizuku mode. When Shizuku is running and has allowed this app, it starts
 * {@link ShellService} as the shell user and talks to it over a binder.
 */
public final class ShizukuBridge {
    static final int REQ = 42;
    private static volatile IBinder shell;
    private static volatile String lastError = "";
    private static volatile boolean binding;
    private static volatile long bindStartedAt;
    private static volatile int bindTries;
    private static Context appContext;
    private static int versionCode = 1;
    private static Runnable onChange;

    private ShizukuBridge() {
    }

    private static final ServiceConnection CONN = new ServiceConnection() {
        @Override
        public void onServiceConnected(ComponentName name, IBinder service) {
            binding = false;
            if (service != null && service.pingBinder()) {
                shell = service;
                lastError = "";
                log("Shizuku 已連上（shell 身分）");
                applyGuard();
            } else {
                lastError = "Shizuku 給的連線無效";
            }
            changed();
        }

        @Override
        public void onServiceDisconnected(ComponentName name) {
            shell = null;
            binding = false;
            log("Shizuku 連線中斷");
            ScreenCapture cap = ScreenCapture.current;
            if (cap != null && cap.viaShizuku()) cap.stop();
            changed();
        }
    };

    /** Call once (from the accessibility service and the activity). Safe to call again. */
    public static synchronized void init(Context c, Runnable changeListener) {
        if (changeListener != null) onChange = changeListener;
        if (appContext != null) return;
        appContext = c.getApplicationContext();
        try {
            versionCode = appContext.getPackageManager().getPackageInfo(appContext.getPackageName(), 0).versionCode;
        } catch (Exception ignored) {
        }
        try {
            MiniShizuku.addListener(new MiniShizuku.Listener() {
                @Override
                public void onBinderReceived() {
                    tryBind();
                    changed();
                }

                @Override
                public void onBinderDead() {
                    shell = null;
                    binding = false;
                    ScreenCapture cap = ScreenCapture.current;
                    if (cap != null && cap.viaShizuku()) cap.stop();
                    changed();
                }

                @Override
                public void onPermissionResult(int requestCode, boolean granted) {
                    if (granted) {
                        log("Shizuku 已授權");
                        tryBind();
                    } else {
                        log("Shizuku 授權被拒絕");
                    }
                    changed();
                }
            });
        } catch (Throwable t) {
            lastError = t.toString();
        }
    }

    private static void changed() {
        Runnable r = onChange;
        if (r != null) r.run();
    }

    private static void log(String s) {
        PhoneService.log(s);
    }

    public static boolean running() {
        try {
            return MiniShizuku.pingBinder();
        } catch (Throwable t) {
            return false;
        }
    }

    public static boolean permitted() {
        try {
            return MiniShizuku.attached() && MiniShizuku.checkSelfPermission();
        } catch (Throwable t) {
            return false;
        }
    }

    public static boolean ready() {
        IBinder b = shell;
        return b != null && b.pingBinder();
    }

    public static String status() {
        if (ready()) return "已連上（真多指、即時畫面不用按允許）";
        if (!running()) return "沒有偵測到 Shizuku（請先在 Shizuku App 裡啟動）";
        String err = MiniShizuku.lastError + " " + lastError;
        if (err.contains("requires permission"))
            return "Shizuku 沒給「手機 MCP」權限：打開 Shizuku App →「已授權 N 個應用程式」→ 打開「手機 MCP」，再把本 App 從最近使用的 App 滑掉、重新打開";
        if (!MiniShizuku.attached()) return "Shizuku 在執行，正在接上…" + (MiniShizuku.lastError.isEmpty() ? "" : "（" + MiniShizuku.lastError + "）");
        if (!permitted()) return "Shizuku 在執行，但還沒允許「手機 MCP」";
        checkBindTimeout();
        if (binding) return "連線中…（" + (SystemClock.elapsedRealtime() - bindStartedAt) / 1000 + " 秒，第 " + bindTries + " 次"
                + (MiniShizuku.serversAlive() > 1 ? "；有兩個 Shizuku 服務，卡住會自動改連另一個" : "") + "）";
        return "已授權，尚未連上" + (lastError.isEmpty() ? "" : "（" + lastError + "）");
    }

    private static long lastPoll;

    /**
     * Shizuku never answers when the shell side fails to start, which used to leave "連線中" forever. After 20 s, give up
     * on that attempt and try again (a fresh shell process), so a one-off failure fixes itself.
     */
    static void checkBindTimeout() {
        if (!binding || SystemClock.elapsedRealtime() - bindStartedAt < 20000) return;
        binding = false;
        lastError = "Shizuku 20 秒沒有啟動 shell 端（第 " + bindTries + " 次）";
        try {
            MiniShizuku.unbindUserService(new ComponentName(appContext.getPackageName(), ShellService.class.getName()), "phonemcp-shell", versionCode);
        } catch (Throwable t) {
            lastError += "；" + t;
        }
        // Shizuku started twice leaves two servers; one of them never starts our shell side. Use the other one.
        if (MiniShizuku.serversAlive() > 1 && MiniShizuku.switchToOther()) {
            log(lastError + "：發現兩個 Shizuku 服務，改連另一個");
            lastError = "發現兩個 Shizuku 服務，已改連另一個";
            return; // the new server's attach answer calls tryBind()
        }
        log(lastError + "，重試");
        if (bindTries < 6) tryBind();
    }

    /** Called every second or so by the app screen: picks up a permission given in the Shizuku app itself. */
    public static void poll() {
        long now = SystemClock.elapsedRealtime();
        checkBindTimeout();
        if (now - lastPoll < 3000 || ready() || !running()) return;
        lastPoll = now;
        try {
            if (!MiniShizuku.attached()) MiniShizuku.recheck();
            else if (permitted()) tryBind();
        } catch (Throwable t) {
            lastError = t.toString();
        }
    }

    public static void requestPermission() {
        try {
            if (permitted()) tryBind();
            else MiniShizuku.requestPermission(REQ);
        } catch (Throwable t) {
            lastError = t.toString();
        }
    }

    public static synchronized void tryBind() {
        if (appContext == null || ready() || binding || !permitted()) return;
        try {
            binding = true;
            bindStartedAt = SystemClock.elapsedRealtime();
            bindTries++;
            MiniShizuku.bindUserService(new ComponentName(appContext.getPackageName(), ShellService.class.getName()),
                    "phonemcp-shell", versionCode, true, "shell", CONN);
        } catch (Throwable t) {
            binding = false;
            lastError = t.toString();
        }
    }

    private static String call(int code, ParcelWriter w, boolean oneway) throws Exception {
        IBinder b = shell;
        if (b == null) throw new IllegalStateException("Shizuku is not connected");
        Parcel data = Parcel.obtain();
        Parcel reply = oneway ? null : Parcel.obtain();
        try {
            data.writeInterfaceToken(ShellService.DESCRIPTOR);
            if (w != null) w.write(data);
            b.transact(code, data, reply, oneway ? IBinder.FLAG_ONEWAY : 0);
            return reply == null ? "sent" : reply.readString();
        } finally {
            data.recycle();
            if (reply != null) reply.recycle();
        }
    }

    interface ParcelWriter {
        void write(Parcel p) throws Exception;
    }

    /** Round trip time of an empty call, in microseconds. */
    public static long pingMicros() throws Exception {
        long t = SystemClock.elapsedRealtimeNanos();
        call(ShellService.PING, null, false);
        return (SystemClock.elapsedRealtimeNanos() - t) / 1000;
    }

    public static String ping() throws Exception {
        return call(ShellService.PING, null, false);
    }

    /** Injects a touch event. Moves go one-way (in order, without waiting); downs and ups wait. */
    public static void inject(final MotionEvent ev) throws Exception {
        int a = ev.getActionMasked();
        boolean oneway = a == MotionEvent.ACTION_MOVE;
        String r = call(ShellService.INJECT_MOTION, new ParcelWriter() {
            @Override
            public void write(Parcel p) {
                p.writeInt(0); // INJECT_INPUT_EVENT_MODE_ASYNC
                ev.writeToParcel(p, 0);
                p.writeInt(VirtualScreen.targetDisplay());
            }
        }, oneway);
        if (!oneway && !"ok".equals(r)) throw new IllegalStateException("touch injection failed: " + r);
    }

    public static void key(int keyCode) throws Exception {
        long now = SystemClock.uptimeMillis();
        injectKey(new KeyEvent(now, now, KeyEvent.ACTION_DOWN, keyCode, 0));
        injectKey(new KeyEvent(now, SystemClock.uptimeMillis(), KeyEvent.ACTION_UP, keyCode, 0));
    }

    private static void injectKey(final KeyEvent ev) throws Exception {
        String r = call(ShellService.INJECT_KEY, new ParcelWriter() {
            @Override
            public void write(Parcel p) {
                p.writeInt(0);
                ev.writeToParcel(p, 0);
                p.writeInt(VirtualScreen.targetDisplay());
            }
        }, false);
        if (!"ok".equals(r)) throw new IllegalStateException("key injection failed: " + r);
    }

    /** Tells the shell side whether to guard the app (switch on and MCP service on). Runs off the main thread. */
    public static void applyGuard() {
        final Context c = appContext;
        if (c == null || !ready()) return;
        final boolean on = Prefs.guard(c) && Prefs.enabled(c);
        final int port = Prefs.port(c);
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    String r = call(ShellService.SET_GUARD, new ParcelWriter() {
                        @Override
                        public void write(Parcel p) {
                            p.writeInt(on ? 1 : 0);
                            p.writeString(c.getPackageName() + "/" + PhoneService.class.getName());
                            p.writeInt(port);
                        }
                    }, false);
                    String first = r == null ? "" : r.split("\n")[0];
                    log("守護：" + (first.equals("guard on") ? "開著" : first.equals("guard off") ? "關著" : first));
                } catch (Exception e) {
                    log("守護設定失敗：" + e.getMessage());
                }
            }
        }).start();
    }

    /** The guard's state and its recent log lines, from the shell side. */
    public static String guardStatus() {
        try {
            return ready() ? call(ShellService.GUARD_STATUS, null, false) : "Shizuku not connected";
        } catch (Exception e) {
            return "error: " + e.getMessage();
        }
    }

    /** Runs a command as the shell user (like adb shell). */
    public static String exec(final String command, final String workdir, final long timeoutMs) throws Exception {
        return call(ShellService.EXEC, new ParcelWriter() {
            @Override
            public void write(Parcel p) {
                p.writeString(command);
                p.writeString(workdir == null ? "" : workdir);
                p.writeLong(timeoutMs);
            }
        }, false);
    }

    /** Has the shell side mirror the screen into this surface (no consent dialog). token: its death stops the mirror. */
    public static String startCapture(final android.view.Surface surface, final int w, final int h, final IBinder token) throws Exception {
        return call(ShellService.START_CAPTURE, new ParcelWriter() {
            @Override
            public void write(Parcel p) {
                surface.writeToParcel(p, 0);
                p.writeInt(w);
                p.writeInt(h);
                p.writeStrongBinder(token);
            }
        }, false);
    }

    /** Has the shell side make a separate screen (not a mirror) drawing into this surface. Returns "ok <displayId>". */
    public static String vdCreate(final android.view.Surface surface, final int w, final int h, final int dpi, final IBinder token, final float fps) throws Exception {
        return call(ShellService.VD_CREATE, new ParcelWriter() {
            @Override
            public void write(Parcel p) {
                surface.writeToParcel(p, 0);
                p.writeInt(w);
                p.writeInt(h);
                p.writeInt(dpi);
                p.writeStrongBinder(token);
                p.writeFloat(fps);
            }
        }, false);
    }

    public static String vdRelease() throws Exception {
        return call(ShellService.VD_RELEASE, null, false);
    }

    public static String vdLaunch(final String pkg, final boolean restart) throws Exception {
        return call(ShellService.VD_LAUNCH, new ParcelWriter() {
            @Override
            public void write(Parcel p) {
                p.writeString(pkg);
                p.writeInt(restart ? 1 : 0);
            }
        }, false);
    }

    /** mode 0 = real screen panel off (phone kept awake), 1 = on, 2 = status. */
    public static String vdPanel(final int mode) throws Exception {
        return call(ShellService.VD_PANEL, new ParcelWriter() {
            @Override
            public void write(Parcel p) {
                p.writeInt(mode);
            }
        }, false);
    }

    /** The clipboard text, read on the shell side. */
    public static String clipboard() throws Exception {
        return call(ShellService.GET_CLIPBOARD, null, false);
    }

    public static String stopCapture() throws Exception {
        return call(ShellService.STOP_CAPTURE, null, false);
    }

    /** Lets this app record the screen without the "start recording?" dialog. */
    public static String grantProjection() throws Exception {
        return call(ShellService.GRANT_PROJECTION, null, false);
    }

    /** Installs this app's APK from the Download folder (shell can read it; Android checks the package). */
    /**
     * Copies the newest phone-mcp*.apk / *.bin from the Download folder (read by the shell side,
     * which may read it) to dest. Returns "name|lastModified", or null when there is none.
     */
    public static String copyLatestDownload(File dest) throws Exception {
        IBinder b = shell;
        if (b == null) throw new IllegalStateException("Shizuku is not connected");
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(ShellService.DESCRIPTOR);
            b.transact(ShellService.OPEN_DOWNLOAD, data, reply, 0);
            if (reply.dataAvail() < 4) throw new IllegalStateException("the Shizuku side is an older version; reopen the app");
            if (reply.readInt() == 0) return null;
            String name = reply.readString();
            long modified = reply.readLong();
            reply.readLong();
            ParcelFileDescriptor pfd = ParcelFileDescriptor.CREATOR.createFromParcel(reply);
            java.io.InputStream in = new ParcelFileDescriptor.AutoCloseInputStream(pfd);
            java.io.OutputStream out = new java.io.FileOutputStream(dest);
            try {
                byte[] buf = new byte[65536];
                int n;
                while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            } finally {
                in.close();
                out.close();
            }
            return name + "|" + modified;
        } finally {
            data.recycle();
            reply.recycle();
        }
    }

    /** Copies an .onnx from the Download folder ("latest" or a file name) to dest. Returns its name, or "error: ...". */
    public static String copyDownloadFile(String which, File dest) throws Exception {
        IBinder b = shell;
        if (b == null) throw new IllegalStateException("Shizuku is not connected");
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(ShellService.DESCRIPTOR);
            data.writeString(which);
            b.transact(ShellService.OPEN_MODEL, data, reply, 0);
            String name = reply.readString();
            if (name == null) return "error: the Shizuku side is an older version; reopen the app";
            if (name.startsWith("error")) return name;
            ParcelFileDescriptor pfd = ParcelFileDescriptor.CREATOR.createFromParcel(reply);
            java.io.InputStream in = new ParcelFileDescriptor.AutoCloseInputStream(pfd);
            java.io.OutputStream out = new java.io.FileOutputStream(dest);
            try {
                byte[] buf = new byte[65536];
                int n;
                while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            } finally {
                in.close();
                out.close();
            }
            return name;
        } finally {
            data.recycle();
            reply.recycle();
        }
    }

    public static String installDownload(final String path) throws Exception {
        return call(ShellService.INSTALL_DOWNLOAD, new ParcelWriter() {
            @Override
            public void write(Parcel p) {
                p.writeString(path);
            }
        }, false);
    }

    /** Installs an APK of this app (checked by the caller and by Android). Usually this process is killed when it succeeds. */
    public static String installSelf(File apk) throws Exception {
        final long size = apk.length();
        final ParcelFileDescriptor pfd = ParcelFileDescriptor.open(apk, ParcelFileDescriptor.MODE_READ_ONLY);
        try {
            return call(ShellService.INSTALL_SELF, new ParcelWriter() {
                @Override
                public void write(Parcel p) {
                    p.writeLong(size);
                    pfd.writeToParcel(p, 0);
                }
            }, false);
        } finally {
            pfd.close();
        }
    }
}
