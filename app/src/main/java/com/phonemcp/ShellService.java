package com.phonemcp;

import android.content.Context;
import android.os.Binder;
import android.os.Parcel;
import android.os.ParcelFileDescriptor;
import android.os.SystemClock;
import android.view.InputEvent;
import android.view.KeyEvent;
import android.view.MotionEvent;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.reflect.Method;

/**
 * Runs inside Shizuku as the shell user (started with app_process, not as an app).
 * It does a few fixed things for this app: inject touch and key events, mirror the screen into this app's
 * ImageReader (like scrcpy, no consent dialog), install a new build of this app itself, and run a terminal
 * command only when the person turned that on in the app. Shizuku only gives this binder to com.phonemcp.
 */
public class ShellService extends Binder {
    static final String DESCRIPTOR = "com.phonemcp.IShell";
    static final int PING = 1, INJECT_MOTION = 2, INJECT_KEY = 3, GRANT_PROJECTION = 4, INSTALL_SELF = 5, INSTALL_DOWNLOAD = 6, SET_GUARD = 7, GUARD_STATUS = 8, OPEN_DOWNLOAD = 9, OPEN_MODEL = 10, EXEC = 11, START_CAPTURE = 12, STOP_CAPTURE = 13, GET_CLIPBOARD = 14,
            VD_CREATE = 15, VD_RELEASE = 16, VD_LAUNCH = 17, VD_PANEL = 18;
    /** Shizuku's "destroy" transaction (16777114 in AIDL, +1). */
    static final int DESTROY = 16777115;
    static final String PKG = "com.phonemcp";

    private Object inputManager;
    private Method injectMethod;

    public ShellService() {
        attachInterface(null, DESCRIPTOR);
    }

    /** The context Shizuku hands a user service (null on old Shizuku); the separate screen uses it. */
    static volatile Context userServiceContext;

    public ShellService(Context context) {
        this();
        userServiceContext = context;
    }

    private synchronized boolean inject(InputEvent ev, int mode) throws Exception {
        if (injectMethod == null) {
            try {
                // Android 14+: the hidden InputManagerGlobal holds injectInputEvent.
                Class<?> g = Class.forName("android.hardware.input.InputManagerGlobal");
                inputManager = g.getMethod("getInstance").invoke(null);
                injectMethod = g.getMethod("injectInputEvent", InputEvent.class, int.class);
            } catch (Throwable t) {
                Class<?> c = Class.forName("android.hardware.input.InputManager");
                inputManager = c.getMethod("getInstance").invoke(null);
                injectMethod = c.getMethod("injectInputEvent", InputEvent.class, int.class);
            }
        }
        return (Boolean) injectMethod.invoke(inputManager, ev, mode);
    }

    /** Sends an input event to the given display (-1 leaves it on the main screen). Hidden InputEvent.setDisplayId. */
    private static void setDisplay(InputEvent ev, int displayId) throws Exception {
        if (displayId < 0) return;
        Method m = InputEvent.class.getMethod("setDisplayId", int.class);
        m.invoke(ev, displayId);
    }

    static String run(String... cmd) throws Exception {
        Process p = new ProcessBuilder(cmd).redirectErrorStream(true).start();
        p.getOutputStream().close();
        String out = readAll(p.getInputStream());
        int code = p.waitFor();
        return "exit " + code + (out.trim().isEmpty() ? "" : ": " + out.trim());
    }

    private static String readAll(InputStream in) throws Exception {
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        byte[] b = new byte[8192];
        int n;
        while ((n = in.read(b)) > 0) bo.write(b, 0, n);
        return bo.toString("UTF-8");
    }

    // ---------------------------------------------------------------- screen mirror (scrcpy style)

    private static Object mirror;          // android.hardware.display.VirtualDisplay
    private static android.os.IBinder mirrorToken;
    private static android.os.IBinder.DeathRecipient mirrorDeath;

    /** Mirrors the main screen into the app's surface. Replaces an earlier mirror. */
    private static synchronized String startCapture(android.view.Surface surface, int w, int h, android.os.IBinder token) {
        stopCaptureLocked();
        if (surface == null || w <= 0 || h <= 0) return "error: bad surface or size";
        try {
            // Android 14+: hidden static DisplayManager.createVirtualDisplay(name, w, h, displayIdToMirror, surface),
            // which the shell user may call (this is what scrcpy uses).
            Method m = android.hardware.display.DisplayManager.class.getMethod("createVirtualDisplay",
                    String.class, int.class, int.class, int.class, android.view.Surface.class);
            mirror = m.invoke(null, "phone-mcp-mirror", w, h, 0, surface);
        } catch (Throwable t) {
            Throwable c = t instanceof java.lang.reflect.InvocationTargetException && t.getCause() != null ? t.getCause() : t;
            return "error: " + c;
        }
        if (mirror == null) return "error: no display";
        if (token != null) {
            mirrorToken = token;
            mirrorDeath = new android.os.IBinder.DeathRecipient() {
                @Override
                public void binderDied() {
                    stopCapture();
                }
            };
            try {
                token.linkToDeath(mirrorDeath, 0);
            } catch (Exception e) {
                stopCaptureLocked();
                return "error: app gone";
            }
        }
        return "ok " + w + "x" + h;
    }

    private static synchronized String stopCapture() {
        return stopCaptureLocked();
    }

    private static String stopCaptureLocked() {
        if (mirrorToken != null && mirrorDeath != null) {
            try {
                mirrorToken.unlinkToDeath(mirrorDeath, 0);
            } catch (Exception ignored) {
            }
        }
        mirrorToken = null;
        mirrorDeath = null;
        if (mirror == null) return "not running";
        try {
            mirror.getClass().getMethod("release").invoke(mirror);
        } catch (Throwable ignored) {
        }
        mirror = null;
        return "stopped";
    }


    @Override
    protected boolean onTransact(int code, Parcel data, Parcel reply, int flags) throws android.os.RemoteException {
        if (code == DESTROY) {
            System.exit(0);
            return true;
        }
        if (code < PING || code > VD_PANEL) return super.onTransact(code, data, reply, flags);
        data.enforceInterface(DESCRIPTOR);
        String result;
        try {
            switch (code) {
                case PING:
                    result = "uid " + android.os.Process.myUid() + " pid " + android.os.Process.myPid() + " uptime " + SystemClock.uptimeMillis();
                    break;
                case INJECT_MOTION: {
                    int mode = data.readInt();
                    MotionEvent ev = MotionEvent.CREATOR.createFromParcel(data);
                    int disp = data.dataAvail() >= 4 ? data.readInt() : -1;
                    setDisplay(ev, disp);
                    boolean ok = inject(ev, mode);
                    if (ok && disp > 0 && disp == ShellVd.id() && !ShellVd.vdNoSteal
                            && ev.getActionMasked() == MotionEvent.ACTION_DOWN) ShellVd.giveBackFocus();
                    ev.recycle();
                    result = ok ? "ok" : "refused";
                    break;
                }
                case INJECT_KEY: {
                    int mode = data.readInt();
                    KeyEvent ev = KeyEvent.CREATOR.createFromParcel(data);
                    if (data.dataAvail() >= 4) setDisplay(ev, data.readInt());
                    result = inject(ev, mode) ? "ok" : "refused";
                    break;
                }
                case GRANT_PROJECTION:
                    result = run("appops", "set", PKG, "PROJECT_MEDIA", "allow");
                    break;
                case INSTALL_SELF: {
                    long size = data.readLong();
                    ParcelFileDescriptor pfd = ParcelFileDescriptor.CREATOR.createFromParcel(data);
                    result = install(pfd, size);
                    break;
                }
                case INSTALL_DOWNLOAD: {
                    // Only an .apk or .bin (how some chat apps save an .apk) directly in the Download
                    // folder, and still only this app's package with the same signing key.
                    String path = data.readString();
                    if ("latest".equals(path)) path = latestDownload();
                    if (path == null) {
                        result = "error: no phone-mcp*.apk or phone-mcp*.bin from the last 2 hours in the Download folder";
                    } else if (!path.matches("/(sdcard|storage/emulated/0)/Download/[^/]+\\.(apk|bin)")) {
                        result = "error: only an .apk or .bin in the Download folder can be installed";
                    } else {
                        java.io.File f = new java.io.File(path);
                        result = f.getName() + ": " + install(ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY), f.length());
                    }
                    break;
                }
                case SET_GUARD: {
                    boolean on = data.readInt() != 0;
                    String component = data.readString();
                    int port = data.readInt();
                    result = setGuard(on, component, port);
                    break;
                }
                case GUARD_STATUS:
                    result = guardStatus();
                    break;
                case START_CAPTURE: {
                    android.view.Surface surface = android.view.Surface.CREATOR.createFromParcel(data);
                    int w = data.readInt(), h = data.readInt();
                    android.os.IBinder token = data.readStrongBinder();
                    result = startCapture(surface, w, h, token);
                    break;
                }
                case STOP_CAPTURE:
                    result = stopCapture();
                    break;
                case GET_CLIPBOARD:
                    result = clipboardText();
                    break;
                case VD_CREATE: {
                    android.view.Surface surface = android.view.Surface.CREATOR.createFromParcel(data);
                    int w = data.readInt(), h = data.readInt(), dpi = data.readInt();
                    android.os.IBinder token = data.readStrongBinder();
                    float fps = data.dataAvail() >= 4 ? data.readFloat() : 0f;
                    result = ShellVd.create(surface, w, h, dpi, token, fps);
                    break;
                }
                case VD_RELEASE:
                    result = ShellVd.release();
                    break;
                case VD_PANEL: {
                    int mode = data.readInt();   // 0 off, 1 on, 2 status
                    result = mode == 2 ? Panel.status() : Panel.set(mode == 1);
                    break;
                }
                case VD_LAUNCH: {
                    String pkg = data.readString();
                    boolean restart = data.readInt() != 0;
                    result = ShellVd.launch(pkg, restart);
                    break;
                }
                case EXEC: {
                    // A terminal command the person turned on in the app (run as the shell user, like adb shell).
                    String command = data.readString();
                    String workdir = data.readString();
                    long timeoutMs = data.readLong();
                    result = Term.run(command, workdir, timeoutMs);
                    break;
                }
                case OPEN_MODEL: {
                    // A model file the person downloaded: only an .onnx (or .bin, how some apps save
                    // downloads) directly in the Download folder, read-only.
                    String want = data.readString();
                    java.io.File f = null;
                    java.io.File dir = new java.io.File("/sdcard/Download");
                    if ("latest".equals(want)) {
                        java.io.File[] fs = dir.listFiles();
                        if (fs != null) for (java.io.File x : fs) {
                            if (x.isFile() && x.getName().toLowerCase(java.util.Locale.US).endsWith(".onnx")
                                    && (f == null || x.lastModified() > f.lastModified())) f = x;
                        }
                    } else if (want != null && want.matches("[^/\\\\]+\\.(onnx|bin)")) {
                        f = new java.io.File(dir, want);
                        if (!f.isFile()) f = null;
                    }
                    if (f == null) {
                        if (reply != null) reply.writeString("error: no such .onnx file in the Download folder");
                        return true;
                    }
                    ParcelFileDescriptor pfd = ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY);
                    if (reply != null) {
                        reply.writeString(f.getName());
                        pfd.writeToParcel(reply, android.os.Parcelable.PARCELABLE_WRITE_RETURN_VALUE);
                    } else pfd.close();
                    return true;
                }
                case OPEN_DOWNLOAD: {
                    // Hands the app a read-only handle to the newest phone-mcp*.apk / *.bin in the
                    // Download folder (any age), so the app can check it before installing it.
                    java.io.File f = newestDownload(0);
                    if (f == null) {
                        if (reply != null) reply.writeInt(0);
                        return true;
                    }
                    ParcelFileDescriptor pfd = ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY);
                    if (reply != null) {
                        reply.writeInt(1);
                        reply.writeString(f.getName());
                        reply.writeLong(f.lastModified());
                        reply.writeLong(f.length());
                        pfd.writeToParcel(reply, android.os.Parcelable.PARCELABLE_WRITE_RETURN_VALUE);
                    } else {
                        pfd.close();
                    }
                    return true;
                }
                default:
                    result = "unknown";
            }
        } catch (Throwable t) {
            Throwable c = t.getCause() != null ? t.getCause() : t;
            result = "error: " + c.getClass().getSimpleName() + ": " + c.getMessage();
        }
        if (reply != null) reply.writeString(result);
        return true;
    }

    /** The clipboard as text, read as the shell user (apps can't read it in the background). */
    private static String clipboardText() throws Exception {
        Class<?> sm = Class.forName("android.os.ServiceManager");
        android.os.IBinder b = (android.os.IBinder) sm.getMethod("getService", String.class).invoke(null, "clipboard");
        Object cb = Class.forName("android.content.IClipboard$Stub").getMethod("asInterface", android.os.IBinder.class).invoke(null, b);
        for (java.lang.reflect.Method m : cb.getClass().getMethods()) {
            if (!m.getName().equals("getPrimaryClip")) continue;
            Class<?>[] ps = m.getParameterTypes();
            Object[] args = new Object[ps.length];
            boolean pkgSet = false;
            for (int i = 0; i < ps.length; i++) {
                if (ps[i] == String.class) {
                    args[i] = pkgSet ? null : "com.android.shell"; // package, then attribution tag (none)
                    pkgSet = true;
                }
                else if (ps[i] == int.class) args[i] = 0;
                else args[i] = null;
            }
            android.content.ClipData d = (android.content.ClipData) m.invoke(cb, args);
            if (d == null || d.getItemCount() == 0) return "";
            CharSequence t = d.getItemAt(0).getText();
            if (t == null && d.getItemAt(0).getUri() != null) t = d.getItemAt(0).getUri().toString();
            return t == null ? "" : t.toString();
        }
        return "error: no getPrimaryClip";
    }

    /** Newest phone-mcp*.apk / *.bin in the Download folder from the last two hours. */
    private static String latestDownload() {
        java.io.File f = newestDownload(2 * 3600 * 1000L);
        return f == null ? null : "/sdcard/Download/" + f.getName();
    }

    /** Newest phone-mcp*.apk / *.bin directly in the Download folder; maxAgeMs 0 means any age. */
    private static java.io.File newestDownload(long maxAgeMs) {
        java.io.File dir = new java.io.File("/sdcard/Download");
        java.io.File[] fs = dir.listFiles();
        java.io.File best = null;
        if (fs != null) {
            for (java.io.File f : fs) {
                String n = f.getName().toLowerCase(java.util.Locale.US);
                if (!f.isFile() || !n.startsWith("phone-mcp") || !(n.endsWith(".apk") || n.endsWith(".bin") || n.endsWith(".patch"))) continue;
                if (maxAgeMs > 0 && System.currentTimeMillis() - f.lastModified() > maxAgeMs) continue;
                if (best == null || f.lastModified() > best.lastModified()) best = f;
            }
        }
        return best;
    }

    // ================================================================ guard

    /*
     * The guard brings the app back when the system has killed it. It only acts while this app's
     * accessibility service is still switched on in Settings, so it never turns the service on
     * against the user's choice; it only makes Android start it again. It runs in this shell
     * process, which outlives the app (Shizuku daemon mode), and stops with the app's switch.
     */
    private static final Object GUARD_LOCK = new Object();
    private static Thread guardThread;
    private static volatile boolean guardOn;
    private static volatile String guardComponent;
    private static volatile int guardPort;
    private static final java.util.LinkedList<String> GUARD_LOG = new java.util.LinkedList<String>();

    private static void glog(String s) {
        String t = new java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.US).format(new java.util.Date());
        synchronized (GUARD_LOG) {
            GUARD_LOG.add(t + "  " + s);
            while (GUARD_LOG.size() > 20) GUARD_LOG.removeFirst();
        }
    }

    private static String guardStatus() {
        StringBuilder sb = new StringBuilder(guardOn ? "guard on" : "guard off");
        synchronized (GUARD_LOG) {
            for (String l : GUARD_LOG) sb.append('\n').append(l);
        }
        return sb.toString();
    }

    private static String setGuard(boolean on, String component, int port) throws Exception {
        if (component == null || !component.startsWith(PKG + "/")) return "error: bad component";
        synchronized (GUARD_LOCK) {
            guardComponent = component;
            guardPort = port;
            if (on && !guardOn) {
                guardOn = true;
                glog("開啟守護（port " + port + "）");
                // Keep Android's battery saver from stopping the app in the background.
                glog("省電白名單：" + run("cmd", "deviceidle", "whitelist", "+" + PKG));
                glog("背景執行：" + run("cmd", "appops", "set", PKG, "RUN_ANY_IN_BACKGROUND", "allow"));
                guardThread = new Thread(new Runnable() {
                    public void run() {
                        guardLoop();
                    }
                }, "phonemcp-guard");
                guardThread.setDaemon(true);
                guardThread.start();
            } else if (!on && guardOn) {
                guardOn = false;
                glog("關閉守護");
                if (guardThread != null) guardThread.interrupt();
                guardThread = null;
            }
        }
        return guardStatus();
    }

    private static boolean portUp(int port) {
        java.net.Socket s = new java.net.Socket();
        try {
            s.connect(new java.net.InetSocketAddress("127.0.0.1", port), 1500);
            return true;
        } catch (Exception e) {
            return false;
        } finally {
            try {
                s.close();
            } catch (Exception ignored) {
            }
        }
    }

    private static String setting() throws Exception {
        Process p = new ProcessBuilder("settings", "get", "secure", "enabled_accessibility_services").redirectErrorStream(true).start();
        p.getOutputStream().close();
        String v = readAll(p.getInputStream()).trim();
        p.waitFor();
        return "null".equals(v) ? "" : v;
    }

    private static boolean listed(String value, String component) {
        String shortForm = component.replace(PKG + "/" + PKG + ".", PKG + "/.");
        for (String c : value.split(":")) {
            if (c.equalsIgnoreCase(component) || c.equalsIgnoreCase(shortForm)) return true;
        }
        return false;
    }

    private static void guardLoop() {
        int fails = 0;
        long lastFix = 0;
        while (guardOn) {
            try {
                Thread.sleep(5000);
            } catch (InterruptedException e) {
                if (!guardOn) return;
            }
            try {
                if (portUp(guardPort)) {
                    if (fails >= 2) glog("服務回來了");
                    fails = 0;
                    continue;
                }
                fails++;
                if (fails < 2 || System.currentTimeMillis() - lastFix < 30000) continue;
                String comp = guardComponent;
                String value = setting();
                if (!listed(value, comp)) {
                    if (fails == 2) glog("服務停了，但設定裡無障礙是關的（使用者關的），不處理");
                    continue;
                }
                lastFix = System.currentTimeMillis();
                // Step 1: start the app's process; Android then binds the accessibility service again.
                glog("服務停了，叫醒 App：" + run("am", "broadcast", "-n", PKG + "/.WakeReceiver", "-f", "0x01000000"));
                Thread.sleep(6000);
                if (portUp(guardPort)) {
                    glog("叫醒後服務回來了");
                    fails = 0;
                    continue;
                }
                // Step 2: write the same setting again without and then with this app, which makes
                // Android rebind the service. Other apps' services are left exactly as they were.
                StringBuilder without = new StringBuilder();
                for (String c : value.split(":")) {
                    if (c.isEmpty() || listed(c, comp)) continue;
                    if (without.length() > 0) without.append(':');
                    without.append(c);
                }
                if (without.length() == 0) run("settings", "delete", "secure", "enabled_accessibility_services");
                else run("settings", "put", "secure", "enabled_accessibility_services", without.toString());
                Thread.sleep(800);
                glog("重新綁定無障礙：" + run("settings", "put", "secure", "enabled_accessibility_services", value));
                run("settings", "put", "secure", "accessibility_enabled", "1");
            } catch (Throwable t) {
                glog("守護出錯：" + t);
            }
        }
    }

    /**
     * Installs a new build of this app. "--pkg" makes Android itself refuse any APK whose
     * package is not com.phonemcp, and an update must carry the same signing key.
     */
    private static String install(ParcelFileDescriptor pfd, long size) throws Exception {
        Process p = new ProcessBuilder("pm", "install", "-r", "--pkg", PKG, "-S", String.valueOf(size))
                .redirectErrorStream(true).start();
        InputStream in = new ParcelFileDescriptor.AutoCloseInputStream(pfd);
        OutputStream out = p.getOutputStream();
        byte[] b = new byte[65536];
        long left = size;
        int n;
        while (left > 0 && (n = in.read(b, 0, (int) Math.min(b.length, left))) > 0) {
            out.write(b, 0, n);
            left -= n;
        }
        out.close();
        in.close();
        String o = readAll(p.getInputStream());
        int code = p.waitFor();
        return "exit " + code + ": " + o.trim();
    }
}
