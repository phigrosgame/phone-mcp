package com.phonemcp;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/** Stores scripts and templates on the phone and runs scripts on their own threads. */
public final class ScriptManager implements Pipeline.Device {

    private static final Pattern NAME = Pattern.compile("[\\p{L}\\p{N}_\\-]{1,40}");

    private final Context ctx;
    private final PhoneTools tools;
    private final File scriptDir, templateDir;
    private final Map<String, Pipeline.Run> runs = new LinkedHashMap<String, Pipeline.Run>();
    private final Map<String, List<String>> logs = new HashMap<String, List<String>>();
    private final Map<String, Object[]> templateCache = new HashMap<String, Object[]>();
    private volatile Ocr ocr;
    private Runnable onChange;
    private final File modelDir;
    /** kind/name -> {lastModified, Nn, lastUsed} */
    private final Map<String, Object[]> models = new HashMap<String, Object[]>();

    public ScriptManager(Context ctx, PhoneTools tools) {
        this.ctx = ctx.getApplicationContext();
        this.tools = tools;
        scriptDir = new File(ctx.getFilesDir(), "scripts");
        templateDir = new File(ctx.getFilesDir(), "templates");
        scriptDir.mkdirs();
        templateDir.mkdirs();
        modelDir = new File(ctx.getFilesDir(), "models");
        new File(modelDir, Nn.DETECT).mkdirs();
        new File(modelDir, Nn.CLASSIFY).mkdirs();
        Accel.backend = Prefs.get(ctx).getString("nn_backend", "cpu");
        Accel.threads = Prefs.get(ctx).getInt("nn_threads", 0);
        Ocr.batch = Prefs.get(ctx).getBoolean("ocr_batch", false);
        Ocr.detLimit = Prefs.get(ctx).getInt("det_limit", 0);
    }

    /** Drops the loaded models so the next use loads them with the current Accel settings. */
    public void resetEngines() {
        synchronized (this) {
            if (ocr != null) {
                try {
                    ocr.close();
                } catch (Exception ignored) {
                }
                ocr = null;
            }
        }
        synchronized (models) {
            for (Object[] c : models.values()) closeQuietly((Nn) c[1]);
            models.clear();
        }
    }

    byte[] assetBytes(String path) throws Exception {
        return asset(path);
    }

    Context context() {
        return ctx;
    }

    // ================================================================ neural network models

    static String checkKind(String kind) {
        if (!Nn.DETECT.equals(kind) && !Nn.CLASSIFY.equals(kind)) throw new IllegalArgumentException("kind must be detect or classify");
        return kind;
    }

    static String modelName(String name) {
        if (name != null && name.toLowerCase(java.util.Locale.US).endsWith(".onnx")) name = name.substring(0, name.length() - 5);
        return checkName(name);
    }

    public File modelFile(String kind, String name) {
        return new File(new File(modelDir, checkKind(kind)), modelName(name) + ".onnx");
    }

    public List<String> modelNames(String kind) {
        List<String> out = new ArrayList<String>();
        File[] fs = new File(modelDir, checkKind(kind)).listFiles();
        if (fs != null) for (File f : fs) if (f.getName().endsWith(".onnx")) out.add(f.getName().substring(0, f.getName().length() - 5));
        java.util.Collections.sort(out);
        return out;
    }

    public boolean deleteModel(String kind, String name) {
        synchronized (models) {
            Object[] c = models.remove(kind + "/" + modelName(name));
            if (c != null) closeQuietly((Nn) c[1]);
        }
        return modelFile(kind, name).delete();
    }

    private static void closeQuietly(Nn n) {
        try {
            n.close();
        } catch (Exception ignored) {
        }
    }

    /** Checks that data is a model ORT can run, then saves it. Returns a description of the model. */
    public String saveModel(String kind, String name, byte[] data) throws Exception {
        Nn n;
        try {
            n = new Nn(checkKind(kind), data, 1);
        } catch (Exception e) {
            throw new IllegalArgumentException("not a usable " + kind + " model: " + e.getMessage());
        }
        String d = describe(n);
        closeQuietly(n);
        write(modelFile(kind, name), data);
        synchronized (models) {
            Object[] c = models.remove(kind + "/" + modelName(name));
            if (c != null) closeQuietly((Nn) c[1]);
        }
        PhoneService.log("模型已存：" + kind + "/" + modelName(name) + "（" + data.length / 1024 + " KB）");
        return d;
    }

    static String describe(Nn n) {
        StringBuilder sb = new StringBuilder("input " + n.inW + "x" + n.inH + ", labels ");
        if (n.names.length == 0) sb.append("(none in metadata)");
        for (int i = 0; i < n.names.length; i++) sb.append(i == 0 ? "" : ", ").append(i).append('=').append(n.names[i]);
        return sb.toString();
    }

    @Override
    public Nn model(String kind, String name) throws Exception {
        File f = modelFile(kind, name);
        if (!f.exists()) throw new IllegalArgumentException("no " + kind + " model named " + modelName(name) + " (see model_list)");
        String key = kind + "/" + modelName(name);
        synchronized (models) {
            Object[] c = models.get(key);
            if (c != null && (Long) c[0] == f.lastModified()) {
                c[2] = System.currentTimeMillis();
                return (Nn) c[1];
            }
            if (c != null) closeQuietly((Nn) c[1]);
            long t0 = System.currentTimeMillis();
            byte[] data = new byte[(int) f.length()];
            java.io.DataInputStream in = new java.io.DataInputStream(new java.io.FileInputStream(f));
            try {
                in.readFully(data);
            } finally {
                in.close();
            }
            Nn n = new Nn(kind, data, Accel.backend, Accel.threads);
            models.put(key, new Object[]{f.lastModified(), n, System.currentTimeMillis()});
            PhoneService.log("模型載入 " + key + "（" + (System.currentTimeMillis() - t0) + " ms）");
            return n;
        }
    }

    private void releaseIdleModels() {
        synchronized (models) {
            java.util.Iterator<Map.Entry<String, Object[]>> it = models.entrySet().iterator();
            while (it.hasNext()) {
                Object[] c = it.next().getValue();
                if (System.currentTimeMillis() - (Long) c[2] > OCR_IDLE_MS) {
                    closeQuietly((Nn) c[1]);
                    it.remove();
                }
            }
        }
    }

    public void setOnChange(Runnable r) {
        onChange = r;
    }

    static String checkName(String name) {
        if (name == null || !NAME.matcher(name).matches()) {
            throw new IllegalArgumentException("name must be 1-40 letters, digits, _ or - (Chinese is fine)");
        }
        return name;
    }

    // ================================================================ Device

    @Override
    public Img screen() throws Exception {
        return tools.screenImg();
    }

    @Override
    public Img template(String name) throws Exception {
        File f = new File(templateDir, checkName(name) + ".png");
        if (!f.exists()) throw new IllegalArgumentException("no template named " + name + " (use template_save)");
        synchronized (templateCache) {
            Object[] c = templateCache.get(name);
            if (c != null && (Long) c[0] == f.lastModified()) return (Img) c[1];
            Bitmap b = BitmapFactory.decodeFile(f.getPath());
            if (b == null) throw new IllegalStateException("template " + name + " is not a readable PNG");
            int[] px = new int[b.getWidth() * b.getHeight()];
            b.getPixels(px, 0, b.getWidth(), 0, 0, b.getWidth(), b.getHeight());
            Img img = new Img(b.getWidth(), b.getHeight(), px);
            b.recycle();
            templateCache.put(name, new Object[]{f.lastModified(), img});
            return img;
        }
    }

    private volatile long ocrUsedAt;
    private static final long OCR_IDLE_MS = 120000;

    /**
     * Frees the text recognition models (about 100-200 MB) after 2 minutes without use, unless a
     * script is running, so the system is less likely to kill the app. They load again on the next use.
     */
    public synchronized void releaseIdleOcr() {
        if (running().isEmpty()) releaseIdleModels();
        if (ocr == null || System.currentTimeMillis() - ocrUsedAt < OCR_IDLE_MS || !running().isEmpty()) return;
        try {
            ocr.close();
        } catch (Exception ignored) {
        }
        ocr = null;
        PhoneService.log("文字辨識模型閒置，已釋放記憶體");
    }

    @Override
    public synchronized Ocr ocr() throws Exception {
        ocrUsedAt = System.currentTimeMillis();
        synchronized (this) {
            if (ocr == null) {
                long t0 = System.currentTimeMillis();
                ocr = new Ocr(asset("ocr/det.onnx"), asset("ocr/rec.onnx"), Accel.backend, Accel.threads);
                PhoneService.log("text recognition model loaded (" + (System.currentTimeMillis() - t0) + " ms)");
            }
            return ocr;
        }
    }

    private byte[] asset(String path) throws Exception {
        InputStream in = ctx.getAssets().open(path);
        try {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[65536];
            int n;
            while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
            return bos.toByteArray();
        } finally {
            in.close();
        }
    }

    @Override
    public List<Pipeline.Elem> elements() {
        return tools.elements();
    }

    @Override
    public JSONObject callTool(String name, JSONObject args) throws Exception {
        return tools.callTool(name, args);
    }

    // ================================================================ scripts

    public Set<String> templateNames() {
        Set<String> s = new HashSet<String>();
        String[] l = templateDir.list();
        if (l != null) for (String f : l) if (f.endsWith(".png")) s.add(f.substring(0, f.length() - 4));
        return s;
    }

    public List<String> scriptNames() {
        List<String> s = new ArrayList<String>();
        String[] l = scriptDir.list();
        if (l != null) {
            Arrays.sort(l);
            for (String f : l) if (f.endsWith(".json")) s.add(f.substring(0, f.length() - 5));
        }
        return s;
    }

    public List<String> save(String name, JSONObject pipeline, String entry, String description) throws Exception {
        checkName(name);
        if (pipeline.toString().length() > 256 * 1024) throw new IllegalArgumentException("pipeline is too big (max 256 KB)");
        List<String> warnings = Pipeline.validate(pipeline, templateNames());
        if (entry == null || entry.isEmpty()) entry = Pipeline.guessEntry(pipeline);
        if (!pipeline.has(entry)) throw new IllegalArgumentException("entry node " + entry + " is not in the pipeline");
        JSONObject doc = new JSONObject().put("description", description == null ? "" : description)
                .put("entry", entry).put("pipeline", pipeline)
                .put("saved", new SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(new Date()));
        write(new File(scriptDir, name + ".json"), doc.toString(2).getBytes("UTF-8"));
        changed();
        return warnings;
    }

    public JSONObject load(String name) throws Exception {
        File f = new File(scriptDir, checkName(name) + ".json");
        if (!f.exists()) throw new IllegalArgumentException("no script named " + name);
        return new JSONObject(new String(read(f), "UTF-8"));
    }

    public boolean delete(String name) {
        stop(name);
        boolean ok = new File(scriptDir, checkName(name) + ".json").delete();
        changed();
        return ok;
    }

    public synchronized String start(final String name, String entry, long maxRuntimeMs) throws Exception {
        JSONObject doc = load(name);
        Pipeline.Run old = runs.get(name);
        if (old != null && old.isAlive()) throw new IllegalStateException("script " + name + " is already running");
        if (entry == null || entry.isEmpty()) entry = doc.getString("entry");
        JSONObject pipe = doc.getJSONObject("pipeline");
        if (!pipe.has(entry)) throw new IllegalArgumentException("no node named " + entry);
        final List<String> log = new ArrayList<String>();
        synchronized (logs) {
            logs.put(name, log);
        }
        Pipeline.Run run = new Pipeline.Run(new Pipeline(pipe), this, entry, maxRuntimeMs, "script-" + name,
                new Pipeline.Listener() {
                    @Override
                    public void log(String line) {
                        String t = new SimpleDateFormat("HH:mm:ss.SSS", Locale.US).format(new Date());
                        synchronized (log) {
                            log.add(t + " " + line);
                            while (log.size() > 300) log.remove(0);
                        }
                        if (line.startsWith("start") || line.startsWith("finished") || line.startsWith("failed")
                                || line.startsWith("stopped") || line.startsWith("log:")) {
                            PhoneService.log("script " + name + ": " + line);
                        }
                    }
                });
        runs.put(name, run);
        Thread t = new Thread(run, "script-" + name);
        t.setDaemon(true);
        t.start();
        // update the notification when the script ends by itself
        Thread watcher = new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    Thread.sleep(300);
                    changed();
                    while (true) {
                        Pipeline.Run r;
                        synchronized (ScriptManager.this) {
                            r = runs.get(name);
                        }
                        if (r == null || !r.isAlive()) break;
                        Thread.sleep(500);
                    }
                } catch (InterruptedException ignored) {
                }
                changed();
            }
        });
        watcher.setDaemon(true);
        watcher.start();
        return entry;
    }

    public synchronized boolean stop(String name) {
        Pipeline.Run r = runs.get(name);
        if (r == null || !r.isAlive()) return false;
        r.stop();
        changed();
        return true;
    }

    public synchronized int stopAll() {
        int n = 0;
        for (Pipeline.Run r : runs.values()) {
            if (r.isAlive()) {
                r.stop();
                n++;
            }
        }
        changed();
        return n;
    }

    public synchronized List<String> running() {
        List<String> l = new ArrayList<String>();
        for (Map.Entry<String, Pipeline.Run> e : runs.entrySet()) if (e.getValue().isAlive()) l.add(e.getKey());
        return l;
    }

    public synchronized Pipeline.Run run(String name) {
        return runs.get(name);
    }

    public List<String> log(String name, int lines) {
        synchronized (logs) {
            List<String> l = logs.get(name);
            if (l == null) return new ArrayList<String>();
            synchronized (l) {
                return new ArrayList<String>(l.subList(Math.max(0, l.size() - lines), l.size()));
            }
        }
    }

    private void changed() {
        Runnable r = onChange;
        if (r != null) r.run();
    }

    // ================================================================ templates

    public File templateFile(String name) {
        return new File(templateDir, checkName(name) + ".png");
    }

    public void saveTemplate(String name, Bitmap b) throws Exception {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        b.compress(Bitmap.CompressFormat.PNG, 100, bos);
        write(templateFile(name), bos.toByteArray());
    }

    public boolean deleteTemplate(String name) {
        return templateFile(name).delete();
    }

    static void write(File f, byte[] data) throws Exception {
        File tmp = new File(f.getPath() + ".tmp");
        FileOutputStream out = new FileOutputStream(tmp);
        try {
            out.write(data);
        } finally {
            out.close();
        }
        if (!tmp.renameTo(f)) throw new IllegalStateException("could not save " + f.getName());
    }

    static byte[] read(File f) throws Exception {
        FileInputStream in = new FileInputStream(f);
        try {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[16384];
            int n;
            while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
            return bos.toByteArray();
        } finally {
            in.close();
        }
    }
}
