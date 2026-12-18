package com.phonemcp;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Typeface;
import android.media.projection.MediaProjectionManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.text.InputType;
import android.view.View;
import android.widget.Button;
import android.widget.CompoundButton;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import java.util.List;

/** Settings screen: turn the service on, see the address and key to connect with. */
public class MainActivity extends Activity {

    private TextView status, addresses, tokenView, logView, captureView, shizukuView, termuxView;
    private static final int REQ_TERMUX = 10;
    private Switch shizukuSwitch;
    private LinearLayout scriptBox;
    private String scriptSig = "";
    private static final int REQ_CAPTURE = 7, REQ_MODEL_DETECT = 8, REQ_MODEL_CLASSIFY = 9;
    private Switch serverSwitch, screenSwitch;
    private EditText portEdit;
    private TextView geminiKeyState, geminiAgentView;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable ticker = new Runnable() {
        @Override
        public void run() {
            refresh();
            handler.postDelayed(this, 1000);
        }
    };

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    private TextView label(LinearLayout root, String text, float size, boolean bold) {
        TextView t = new TextView(this);
        t.setText(text);
        t.setTextSize(size);
        if (bold) t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setPadding(0, dp(10), 0, dp(4));
        t.setTextIsSelectable(true);
        root.addView(t);
        return t;
    }

    private void show(final TextView t, final View b, final String msg, final boolean enable) {
        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                t.setText(msg);
                if (enable) b.setEnabled(true);
            }
        });
    }

    private Button button(LinearLayout root, String text, View.OnClickListener l) {
        Button b = new Button(this);
        b.setText(text);
        b.setAllCaps(false);
        b.setOnClickListener(l);
        root.addView(b);
        return b;
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        ScrollView scroll = new ScrollView(this);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(18), dp(18), dp(18), dp(30));
        scroll.addView(root);
        setContentView(scroll);

        label(root, "手機 MCP", 24, true);
        status = label(root, "", 15, false);

        final TextView updateInfo = label(root, "", 13, false);
        updateInfo.setVisibility(View.GONE);
        button(root, "更新（安裝下載資料夾裡的新版 phone-mcp）", new View.OnClickListener() {
            @Override
            public void onClick(final View v) {
                v.setEnabled(false);
                updateInfo.setVisibility(View.VISIBLE);
                updateInfo.setText("檢查中…");
                new Thread(new Runnable() {
                    @Override
                    public void run() {
                        final Updater.Found f = Updater.check(MainActivity.this);
                        String msg = f.message;
                        if (f.ok) {
                            msg += "\n正在打開系統安裝畫面，請在那裡按「更新」。";
                            show(updateInfo, v, msg, false);
                            try {
                                String r = Updater.install(MainActivity.this, f);
                                show(updateInfo, v, f.message + "\n" + r, true);
                            } catch (Exception e) {
                                show(updateInfo, v, f.message + "\n安裝失敗：" + e.getMessage(), true);
                            }
                        } else {
                            show(updateInfo, v, msg, true);
                        }
                    }
                }).start();
            }
        });

        final TextView notesView = label(root, "", 12, false);
        notesView.setVisibility(View.GONE);
        button(root, "AI 筆記（手機狀態、你的規則、做到哪）：顯示／隱藏", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (notesView.getVisibility() == View.VISIBLE) {
                    notesView.setVisibility(View.GONE);
                    return;
                }
                notesView.setText(Notes.state(MainActivity.this) + "\n" + Notes.notes(MainActivity.this));
                notesView.setVisibility(View.VISIBLE);
            }
        });

        buildGemini(root);

        button(root, "① 打開無障礙設置，開啟「手機 MCP」", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS));
            }
        });
        button(root, "如果開關是灰色的：打開本 App 的應用信息 →（右上角 ⋮）允許受限設置", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        Uri.parse("package:" + getPackageName())));
            }
        });
        if (Build.VERSION.SDK_INT >= 33) {
            button(root, "允許通知（服務開著時會一直顯示提醒）", new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"}, 1);
                }
            });
        }

        serverSwitch = new Switch(this);
        serverSwitch.setText("② 開啟 MCP 服務（讓 AI 連進來）");
        serverSwitch.setTextSize(16);
        serverSwitch.setPadding(0, dp(14), 0, dp(6));
        root.addView(serverSwitch);
        serverSwitch.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(CompoundButton b, boolean on) {
                Prefs.get(MainActivity.this).edit().putBoolean("enabled", on).apply();
            }
        });

        screenSwitch = new Switch(this);
        screenSwitch.setText("服務開著時讓屏幕保持亮著（屏幕關了就點不了）");
        screenSwitch.setPadding(0, dp(6), 0, dp(6));
        root.addView(screenSwitch);
        screenSwitch.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(CompoundButton b, boolean on) {
                Prefs.get(MainActivity.this).edit().putBoolean("keep_screen_on", on).apply();
            }
        });

        label(root, "端口", 14, true);
        LinearLayout portRow = new LinearLayout(this);
        root.addView(portRow);
        portEdit = new EditText(this);
        portEdit.setInputType(InputType.TYPE_CLASS_NUMBER);
        portEdit.setText(String.valueOf(Prefs.port(this)));
        portRow.addView(portEdit, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));
        Button savePort = new Button(this);
        savePort.setText("保存端口");
        portRow.addView(savePort);
        savePort.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                try {
                    int p = Integer.parseInt(portEdit.getText().toString().trim());
                    if (p < 1024 || p > 65535) throw new NumberFormatException();
                    Prefs.get(MainActivity.this).edit().putInt("port", p).apply();
                    toast("端口已改成 " + p);
                } catch (NumberFormatException e) {
                    toast("端口要在 1024 到 65535 之間");
                }
            }
        });

        label(root, "密鑰（只有帶這個密鑰的 AI 才能連進來，別給別人）", 14, true);
        tokenView = label(root, "", 14, false);
        tokenView.setTypeface(Typeface.MONOSPACE);
        button(root, "複製密鑰", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                copy("token", Prefs.token(MainActivity.this));
            }
        });
        button(root, "換一個新密鑰（舊的立刻失效）", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                Prefs.get(MainActivity.this).edit().putString("token", McpServer.newToken()).apply();
                toast("已換新密鑰，記得更新電腦上的設置");
            }
        });

        label(root, "連接網址（電腦和手機要在同一個 Wi-Fi）", 14, true);
        addresses = label(root, "", 14, false);
        addresses.setTypeface(Typeface.MONOSPACE);
        button(root, "複製 Claude Code 的連接命令", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                String ip = Net.firstAddress();
                if (ip == null) {
                    toast("手機沒連上網絡");
                    return;
                }
                copy("command", "claude mcp add --transport http phone http://" + ip + ":" + Prefs.port(MainActivity.this)
                        + "/mcp --header \"Authorization: Bearer " + Prefs.token(MainActivity.this) + "\"");
            }
        });
        button(root, "複製帶密鑰的網址（給只能填網址的工具用）", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                String ip = Net.firstAddress();
                if (ip == null) {
                    toast("手機沒連上網絡");
                    return;
                }
                copy("url", "http://" + ip + ":" + Prefs.port(MainActivity.this) + "/mcp?token=" + Prefs.token(MainActivity.this));
            }
        });

        label(root, "外網網址（ngrok 這類通道用 https；上面兩個按鈕是同一個 Wi-Fi 用的 http，本來就沒有 s）", 14, true);
        final EditText hostEdit = new EditText(this);
        hostEdit.setSingleLine(true);
        hostEdit.setHint("例如 xxx.ngrok-free.dev");
        hostEdit.setText(Prefs.publicHost(this));
        root.addView(hostEdit);
        button(root, "複製外網連接網址（https，給 claude.ai 連接器用）", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                String h = hostEdit.getText().toString().trim();
                h = h.replaceFirst("(?i)^https?://", "");
                int slash = h.indexOf('/');
                if (slash >= 0) h = h.substring(0, slash);
                if (h.isEmpty()) {
                    toast("先填外網網域");
                    return;
                }
                Prefs.get(MainActivity.this).edit().putString("public_host", h).apply();
                copy("url", "https://" + h + "/mcp?token=" + Prefs.token(MainActivity.this));
            }
        });

        label(root, "即時畫面（給腳本和遊戲用，每秒可看很多次畫面）", 14, true);
        captureView = label(root, "", 13, false);
        button(root, "開啟即時畫面（Shizuku 連上時不用按允許；沒連上時系統會問，選「整個屏幕」）", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (!ShizukuBridge.ready()) {
                    askProjection();
                    return;
                }
                new Thread(new Runnable() {
                    @Override
                    public void run() {
                        try {
                            ScreenCapture.startWithShizuku(MainActivity.this);
                            toastLater("即時畫面已開啟（透過 Shizuku）");
                        } catch (final Exception e) {
                            PhoneService.log("Shizuku 即時畫面失敗，改用系統錄屏：" + e.getMessage());
                            runOnUiThread(new Runnable() {
                                @Override
                                public void run() {
                                    askProjection();
                                }
                            });
                        }
                    }
                }).start();
            }
        });
        button(root, "關閉即時畫面", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                ScreenCapture c = ScreenCapture.current;
                if (c != null) c.stop();
            }
        });

        label(root, "Shizuku 模式（進階，可不用）", 14, true);
        label(root, "開了以後觸控改用系統層的真多指事件（最多 20 指、沒有 60 秒限制、比較快），即時畫面也不用按允許。"
                + "\n啟動 Shizuku（vivo）：設定 → 系統管理 → 開發者選項 → 打開「無線調試」；在 Shizuku App 裡按「通過無線調試啟動」→「配對」，"
                + "照提示在通知欄輸入配對碼，再按「啟動」。手機重開機後要再啟動一次。", 13, false);
        shizukuView = label(root, "", 13, false);
        button(root, "向 Shizuku 要求授權", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                ShizukuBridge.init(MainActivity.this, null);
                ShizukuBridge.requestPermission();
            }
        });
        shizukuSwitch = new Switch(this);
        shizukuSwitch.setText("Shizuku 連上時，觸控改用 Shizuku");
        shizukuSwitch.setChecked(!"a11y".equals(Prefs.touchBackend(this)));
        shizukuSwitch.setOnCheckedChangeListener(new android.widget.CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(android.widget.CompoundButton b, boolean on) {
                Prefs.get(MainActivity.this).edit().putString("touch_backend", on ? "auto" : "a11y").apply();
            }
        });
        root.addView(shizukuSwitch);
        Switch guardSwitch = new Switch(this);
        guardSwitch.setText("被系統關掉時，用 Shizuku 自動救回（也會把本 App 加進省電白名單）");
        guardSwitch.setChecked(Prefs.guard(this));
        guardSwitch.setOnCheckedChangeListener(new android.widget.CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(android.widget.CompoundButton b, boolean on) {
                Prefs.get(MainActivity.this).edit().putBoolean("guard", on).apply();
                ShizukuBridge.init(MainActivity.this, null);
                ShizukuBridge.applyGuard();
            }
        });
        root.addView(guardSwitch);
        Switch bubbleSwitch = new Switch(this);
        bubbleSwitch.setText("在螢幕角落顯示 AI 狀態浮標（點它可以暫停 AI、留言給 AI）");
        bubbleSwitch.setChecked(Prefs.overlay(this));
        bubbleSwitch.setOnCheckedChangeListener(new android.widget.CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(android.widget.CompoundButton b, boolean on) {
                Prefs.get(MainActivity.this).edit().putBoolean("overlay", on).apply();
            }
        });
        root.addView(bubbleSwitch);
        label(root, "守護只在「設定」裡本 App 的無障礙還開著時才會動作：如果是你自己把無障礙關掉，它不會幫你打開。"
                + "要完全停掉：關這個開關，或關上面的 MCP 服務開關。", 12, false);
        label(root, "終端機指令（不用點畫面的事，像清檔案、看儲存空間）", 14, true);
        Switch termSwitch = new Switch(this);
        termSwitch.setText("允許 AI 執行終端機指令");
        termSwitch.setChecked(Prefs.terminal(this));
        termSwitch.setOnCheckedChangeListener(new android.widget.CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(android.widget.CompoundButton b, boolean on) {
                Prefs.get(MainActivity.this).edit().putBoolean("terminal", on).apply();
                PhoneService.log(on ? "已允許 AI 執行終端機指令" : "已關閉 AI 執行終端機指令");
            }
        });
        root.addView(termSwitch);
        label(root, "每條指令都會顯示在浮標和下面的記錄裡，按「暫停 AI」會擋住。"
                + "Shizuku 連上時，指令用 ADB 的身分跑（可以清別的 App 快取、改系統設定）；也可以借用 Termux 裡裝好的工具。", 12, false);
        termuxView = label(root, "", 13, false);
        button(root, "允許 AI 用 Termux（要求權限）", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (!TermuxRunner.installed(MainActivity.this)) {
                    android.widget.Toast.makeText(MainActivity.this, "沒有安裝 Termux", android.widget.Toast.LENGTH_SHORT).show();
                    return;
                }
                requestPermissions(new String[]{TermuxRunner.PERMISSION}, REQ_TERMUX);
            }
        });
        label(root, "Termux 自己也要開一次：打開 Termux，貼上下面複製的指令，按 Enter。", 12, false);
        button(root, "複製 Termux 設定指令", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                android.content.ClipboardManager cm = (android.content.ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
                cm.setPrimaryClip(android.content.ClipData.newPlainText("termux", TermuxRunner.SETUP));
                android.widget.Toast.makeText(MainActivity.this, "已複製，去 Termux 貼上後按 Enter", android.widget.Toast.LENGTH_LONG).show();
            }
        });
        label(root, "辨識模型（給腳本找敵人、判斷狀態用）", 14, true);
        label(root, "AI 通常會自己匯入。如果要你手動：選下載資料夾裡的 .onnx 檔。", 12, false);
        button(root, "匯入偵測模型（找物體位置）", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                pickModel(REQ_MODEL_DETECT);
            }
        });
        button(root, "匯入分類模型（判斷固定位置是什麼）", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                pickModel(REQ_MODEL_CLASSIFY);
            }
        });

        label(root, "腳本（AI 寫好存在手機上，手機自己跑）", 14, true);
        scriptBox = new LinearLayout(this);
        scriptBox.setOrientation(LinearLayout.VERTICAL);
        root.addView(scriptBox);
        button(root, "停止全部腳本", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                PhoneService svc = PhoneService.instance;
                if (svc != null && svc.scripts != null) toast("已停止 " + svc.scripts.stopAll() + " 個腳本");
            }
        });

        label(root, "vivo / OriginOS 防止後臺被關", 14, true);
        label(root, "1. 下面按鈕：電池 → 允許後臺高耗電 / 不限制\n2. 最近任務裡把本 App 下拉鎖住\n3. i管家 → 應用管理 → 自啟動：允許本 App", 13, false);
        button(root, "打開本 App 的電池設置", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                try {
                    startActivity(new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                            Uri.parse("package:" + getPackageName())));
                } catch (Exception e) {
                    startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                            Uri.parse("package:" + getPackageName())));
                }
            }
        });

        label(root, "記錄", 14, true);
        logView = label(root, "", 12, false);
        logView.setTypeface(Typeface.MONOSPACE);
    }

    private void pickModel(int req) {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*");
        try {
            startActivityForResult(i, req);
        } catch (Exception e) {
            toast("打不開檔案選擇器：" + e.getMessage());
        }
    }

    private void importModel(final String kind, final Uri uri) {
        final PhoneService svc = PhoneService.instance;
        if (svc == null || svc.scripts == null) {
            toast("先開啟無障礙服務再匯入");
            return;
        }
        toast("檢查模型中…");
        new Thread(new Runnable() {
            @Override
            public void run() {
                String msg;
                try {
                    String name = "model";
                    android.database.Cursor c = getContentResolver().query(uri, null, null, null, null);
                    if (c != null) {
                        try {
                            int col = c.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME);
                            if (c.moveToFirst() && col >= 0) name = c.getString(col);
                        } finally {
                            c.close();
                        }
                    }
                    name = name.replaceAll("\\.(onnx|bin)$", "").replaceAll("[^\\p{L}\\p{N}_\\-]", "_");
                    if (name.length() > 40) name = name.substring(0, 40);
                    java.io.InputStream in = getContentResolver().openInputStream(uri);
                    java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
                    try {
                        byte[] buf = new byte[65536];
                        int n;
                        while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
                    } finally {
                        in.close();
                    }
                    String d = svc.scripts.saveModel(kind, name, bos.toByteArray());
                    msg = "已匯入 " + kind + "/" + name + "：" + d;
                } catch (Exception e) {
                    msg = "匯入失敗：" + e.getMessage();
                }
                final String m = msg;
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        Toast.makeText(MainActivity.this, m, Toast.LENGTH_LONG).show();
                    }
                });
            }
        }).start();
    }

    private void askProjection() {
        MediaProjectionManager mpm = (MediaProjectionManager) getSystemService(Context.MEDIA_PROJECTION_SERVICE);
        startActivityForResult(mpm.createScreenCaptureIntent(), REQ_CAPTURE);
    }

    private void toastLater(final String msg) {
        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                Toast.makeText(MainActivity.this, msg, Toast.LENGTH_SHORT).show();
            }
        });
    }

    @Override
    protected void onActivityResult(int req, int result, Intent data) {
        super.onActivityResult(req, result, data);
        if ((req == REQ_MODEL_DETECT || req == REQ_MODEL_CLASSIFY) && result == RESULT_OK && data != null && data.getData() != null) {
            importModel(req == REQ_MODEL_DETECT ? Nn.DETECT : Nn.CLASSIFY, data.getData());
            return;
        }
        if (req != REQ_CAPTURE) return;
        if (result != RESULT_OK || data == null) {
            toast("沒有允許錄屏");
            return;
        }
        Intent i = new Intent(this, CaptureService.class)
                .putExtra(CaptureService.EXTRA_CODE, result).putExtra(CaptureService.EXTRA_DATA, data);
        if (Build.VERSION.SDK_INT >= 26) startForegroundService(i);
        else startService(i);
    }

    private void refreshScripts() {
        final PhoneService svc = PhoneService.instance;
        if (svc == null || svc.scripts == null) {
            if (!scriptSig.equals("off")) {
                scriptBox.removeAllViews();
                TextView t = new TextView(this);
                t.setText("（無障礙服務開啟後才能跑腳本）");
                scriptBox.addView(t);
                scriptSig = "off";
            }
            return;
        }
        final List<String> names = svc.scripts.scriptNames();
        List<String> running = svc.scripts.running();
        String sig = names + "|" + running;
        if (sig.equals(scriptSig)) return;
        scriptSig = sig;
        scriptBox.removeAllViews();
        if (names.isEmpty()) {
            TextView t = new TextView(this);
            t.setText("還沒有腳本。請 AI 用 script_save 建一個。");
            scriptBox.addView(t);
        }
        for (final String n : names) {
            final boolean on = running.contains(n);
            Button b = new Button(this);
            b.setAllCaps(false);
            b.setText((on ? "■ 停止  " : "▶ 運行  ") + n);
            b.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    try {
                        if (on) svc.scripts.stop(n);
                        else svc.scripts.start(n, null, 0);
                    } catch (Exception e) {
                        toast(e.getMessage());
                    }
                    scriptSig = "";
                }
            });
            scriptBox.addView(b);
        }
    }


    /** 5.2: Gemini key (typed here only, never shown again), test button, and the Gemini agent. */
    private void buildGemini(LinearLayout root) {
        label(root, "Gemini（Google AI Studio）", 18, true);
        geminiKeyState = label(root, "", 14, false);
        final EditText keyEdit = new EditText(this);
        keyEdit.setHint("貼上 API key（只存在這臺手機）");
        keyEdit.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        keyEdit.setSingleLine(true);
        root.addView(keyEdit);
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        root.addView(row);
        Button save = new Button(this);
        save.setText("儲存 key");
        save.setAllCaps(false);
        save.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                String k = keyEdit.getText().toString().trim();
                if (k.isEmpty()) {
                    toast("先貼上 key");
                    return;
                }
                Prefs.get(MainActivity.this).edit().putString("gemini_key", k).apply();
                keyEdit.setText("");
                Gemini.forgetModel();
                toast("已儲存");
                refreshGemini();
            }
        });
        row.addView(save);
        Button clear = new Button(this);
        clear.setText("清除 key");
        clear.setAllCaps(false);
        clear.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                Prefs.get(MainActivity.this).edit().remove("gemini_key").apply();
                Gemini.forgetModel();
                toast("已清除");
                refreshGemini();
            }
        });
        row.addView(clear);

        label(root, "模型（auto＝自動選最新的 Flash）", 13, false);
        final EditText modelEdit = new EditText(this);
        modelEdit.setSingleLine(true);
        modelEdit.setText(Prefs.geminiModel(this));
        root.addView(modelEdit);
        button(root, "儲存模型", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                String m = modelEdit.getText().toString().trim();
                Prefs.get(MainActivity.this).edit().putString("gemini_model", m.isEmpty() ? "auto" : m).apply();
                Gemini.forgetModel();
                toast("已儲存");
            }
        });

        final TextView testView = label(root, "", 13, false);
        testView.setVisibility(View.GONE);
        button(root, "測試 Gemini（文字、圖片、看畫面、點按鈕、JSON、代理工具）", new View.OnClickListener() {
            @Override
            public void onClick(final View v) {
                if (!Gemini.hasKey(MainActivity.this)) {
                    toast("還沒填 key");
                    return;
                }
                v.setEnabled(false);
                testView.setVisibility(View.VISIBLE);
                testView.setText("測試中…（大約 20–60 秒）");
                new Thread(new Runnable() {
                    @Override
                    public void run() {
                        String r = GeminiTools.runTest(MainActivity.this);
                        PhoneService.log("Gemini 測試：\n" + r);
                        show(testView, v, r, true);
                    }
                }).start();
            }
        });

        label(root, "Gemini 代理：給它一個目標，它自己看畫面操作（不會買東西、不輸入密碼、不發訊息）", 13, false);
        final EditText goalEdit = new EditText(this);
        goalEdit.setHint("例如：打開時鐘 App，設一個早上 7 點的鬧鐘");
        root.addView(goalEdit);
        LinearLayout row2 = new LinearLayout(this);
        row2.setOrientation(LinearLayout.HORIZONTAL);
        root.addView(row2);
        Button start = new Button(this);
        start.setText("開始");
        start.setAllCaps(false);
        start.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                String g = goalEdit.getText().toString().trim();
                if (g.isEmpty()) {
                    toast("先寫目標");
                    return;
                }
                if (!Gemini.hasKey(MainActivity.this)) {
                    toast("還沒填 key");
                    return;
                }
                if (PhoneService.instance == null) {
                    toast("先開無障礙服務");
                    return;
                }
                toast(GeminiAgent.start(MainActivity.this, g, 40, 4000));
            }
        });
        row2.addView(start);
        Button stop = new Button(this);
        stop.setText("停止");
        stop.setAllCaps(false);
        stop.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                GeminiAgent.stop();
            }
        });
        row2.addView(stop);
        geminiAgentView = label(root, "", 12, false);
        refreshGemini();
    }

    private void refreshGemini() {
        if (geminiKeyState == null) return;
        geminiKeyState.setText(Gemini.hasKey(this) ? "✅ key：已設定" : "⏸ key：未設定");
        String st = GeminiAgent.status(6);
        geminiAgentView.setText(st);
    }

    private void toast(String s) {
        Toast.makeText(this, s, Toast.LENGTH_SHORT).show();
    }

    private void copy(String what, String text) {
        ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        cm.setPrimaryClip(ClipData.newPlainText(what, text));
        toast("已複製");
    }

    private boolean accessibilityOn() {
        String enabled = Settings.Secure.getString(getContentResolver(), Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
        if (enabled == null) return false;
        String me = new ComponentName(this, PhoneService.class).flattenToString();
        String meShort = new ComponentName(this, PhoneService.class).flattenToShortString();
        for (String s : enabled.split(":")) {
            if (s.equalsIgnoreCase(me) || s.equalsIgnoreCase(meShort)) return true;
        }
        return false;
    }

    private void refresh() {
        boolean a11y = accessibilityOn() && PhoneService.instance != null;
        PhoneService svc = PhoneService.instance;
        boolean enabled = Prefs.enabled(this);
        StringBuilder s = new StringBuilder();
        s.append(a11y ? "✅ 無障礙服務：已開啟\n" : "❌ 無障礙服務：未開啟（先做第①步）\n");
        if (!enabled) s.append("⏸ MCP 服務：關著\n");
        else if (svc != null && svc.isServerRunning()) s.append("✅ MCP 服務：運行中，AI 可以操控這臺手機\n");
        else if (svc != null && svc.lastError() != null) s.append("⚠️ MCP 服務啟動失敗：").append(svc.lastError()).append('\n');
        else s.append("⏳ MCP 服務：等無障礙服務開啟\n");
        if (Build.VERSION.SDK_INT < 30) s.append("注意：Android 11 以下不能截圖，只能讀畫面元素\n");
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission("android.permission.POST_NOTIFICATIONS") != PackageManager.PERMISSION_GRANTED) {
            s.append("提示：還沒允許通知\n");
        }
        status.setText(s.toString());

        if (serverSwitch.isChecked() != enabled) serverSwitch.setChecked(enabled);
        boolean keep = Prefs.keepScreenOn(this);
        if (screenSwitch.isChecked() != keep) screenSwitch.setChecked(keep);
        tokenView.setText(Prefs.token(this));

        List<String> ips = Net.addresses();
        StringBuilder a = new StringBuilder();
        if (ips.isEmpty()) a.append("（沒有網絡）");
        for (String ip : ips) a.append("http://").append(ip).append(':').append(Prefs.port(this)).append("/mcp\n");
        addresses.setText(a.toString());
        logView.setText(PhoneService.logText());
        ScreenCapture cap = ScreenCapture.current;
        captureView.setText(cap != null && cap.isRunning() ? "✅ " + cap.status() : "⏸ 關著：腳本用一般截圖，每秒約 3 張");
        ShizukuBridge.poll();
        shizukuView.setText((ShizukuBridge.ready() ? "✅ " : "⏸ ") + ShizukuBridge.status());
        if (termuxView != null) termuxView.setText("Termux：" + TermuxRunner.status(this));
        refreshScripts();
        refreshGemini();
    }

    @Override
    protected void onResume() {
        super.onResume();
        ShizukuBridge.init(this, null);
        ShizukuBridge.tryBind();
        handler.post(ticker);
        // After an update Shizuku may forget this app; ask once per version when the app is opened.
        handler.postDelayed(new Runnable() {
            @Override
            public void run() {
                askShizukuOnce();
            }
        }, 2500);
    }

    private void askShizukuOnce() {
        try {
            if (!ShizukuBridge.running() || !MiniShizuku.attached() || ShizukuBridge.permitted()) return;
            int vc = getPackageManager().getPackageInfo(getPackageName(), 0).versionCode;
            android.content.SharedPreferences sp = Prefs.get(this);
            if (sp.getInt("shizuku_asked_version", 0) == vc) return;
            sp.edit().putInt("shizuku_asked_version", vc).apply();
            ShizukuBridge.requestPermission();
        } catch (Throwable ignored) {
        }
    }

    @Override
    protected void onPause() {
        super.onPause();
        handler.removeCallbacks(ticker);
    }
}
