package com.phonemcp;

import android.content.Context;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * The small floating bubble that tells the person what the AI is doing. Tapping it opens
 * 暫停 AI / 繼續 and 留言給 AI. Dragging moves it (the position is kept).
 */
final class Bubble {
    private final PhoneService svc;
    private final WindowManager wm;
    private final Handler main = new Handler(Looper.getMainLooper());
    private LinearLayout root;
    private TextView status;
    private LinearLayout panel;
    private LinearLayout noteRow;
    private Button pauseBtn;
    private EditText note;
    private WindowManager.LayoutParams lp;
    private boolean shown;
    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            refresh();
            main.postDelayed(this, 1000);
        }
    };

    Bubble(PhoneService svc) {
        this.svc = svc;
        this.wm = (WindowManager) svc.getSystemService(Context.WINDOW_SERVICE);
    }

    private int dp(int v) {
        return Math.round(v * svc.getResources().getDisplayMetrics().density);
    }

    void show() {
        main.post(new Runnable() {
            @Override
            public void run() {
                if (shown) return;
                try {
                    build();
                    wm.addView(root, lp);
                    shown = true;
                    main.post(tick);
                } catch (Exception e) {
                    PhoneService.log("浮標顯示失敗：" + e.getMessage());
                }
            }
        });
    }

    void hide() {
        main.post(new Runnable() {
            @Override
            public void run() {
                main.removeCallbacks(tick);
                if (!shown) return;
                try {
                    wm.removeView(root);
                } catch (Exception ignored) {
                }
                shown = false;
            }
        });
    }

    /** Poked by Presence when something changes, so the bubble doesn't wait for the next tick. */
    void poke() {
        main.post(new Runnable() {
            @Override
            public void run() {
                refresh();
            }
        });
    }

    /** Where the bubble is on the screen (for get_screen_info), or null when it isn't shown. */
    Rect bounds() {
        final LinearLayout r = root;
        if (!shown || r == null || r.getWidth() == 0) return null;
        int[] p = new int[2];
        r.getLocationOnScreen(p);
        return new Rect(p[0], p[1], p[0] + r.getWidth(), p[1] + r.getHeight());
    }

    private Button button(String text, View.OnClickListener l) {
        Button b = new Button(svc);
        b.setText(text);
        b.setTextSize(13);
        b.setAllCaps(false);
        b.setMinWidth(0);
        b.setMinimumWidth(0);
        b.setMinHeight(0);
        b.setMinimumHeight(0);
        b.setPadding(dp(10), dp(6), dp(10), dp(6));
        b.setOnClickListener(l);
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-2, -2);
        p.rightMargin = dp(6);
        b.setLayoutParams(p);
        return b;
    }

    private void build() {
        root = new LinearLayout(svc);
        root.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(Color.argb(205, 20, 20, 24));
        bg.setCornerRadius(dp(14));
        root.setBackground(bg);
        root.setPadding(dp(10), dp(5), dp(10), dp(5));

        status = new TextView(svc);
        status.setTextColor(Color.WHITE);
        status.setTextSize(12);
        status.setSingleLine(true);
        status.setEllipsize(TextUtils.TruncateAt.END);
        status.setMaxWidth(svc.getResources().getDisplayMetrics().widthPixels * 3 / 5);
        root.addView(status);

        panel = new LinearLayout(svc);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setVisibility(View.GONE);
        LinearLayout buttons = new LinearLayout(svc);
        buttons.setOrientation(LinearLayout.HORIZONTAL);
        buttons.setPadding(0, dp(6), 0, 0);
        pauseBtn = button("暫停 AI", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                Presence.setPaused(!Presence.paused);
                refresh();
            }
        });
        buttons.addView(pauseBtn);
        buttons.addView(button("留言給 AI", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                openNote(noteRow.getVisibility() != View.VISIBLE);
            }
        }));
        buttons.addView(button("收起", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                collapse();
            }
        }));
        panel.addView(buttons);

        noteRow = new LinearLayout(svc);
        noteRow.setOrientation(LinearLayout.HORIZONTAL);
        noteRow.setVisibility(View.GONE);
        note = new EditText(svc);
        note.setHint("想對 AI 說的話");
        note.setTextColor(Color.WHITE);
        note.setHintTextColor(Color.GRAY);
        note.setTextSize(14);
        note.setSingleLine(true);
        note.setImeOptions(EditorInfo.IME_ACTION_SEND);
        note.setLayoutParams(new LinearLayout.LayoutParams(dp(200), -2));
        note.setOnEditorActionListener(new TextView.OnEditorActionListener() {
            @Override
            public boolean onEditorAction(TextView v, int actionId, android.view.KeyEvent event) {
                sendNote();
                return true;
            }
        });
        noteRow.addView(note);
        noteRow.addView(button("送出", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                sendNote();
            }
        }));
        panel.addView(noteRow);
        root.addView(panel);

        status.setOnTouchListener(new View.OnTouchListener() {
            float downX, downY;
            int startX, startY;
            boolean moved;

            @Override
            public boolean onTouch(View v, MotionEvent e) {
                switch (e.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        downX = e.getRawX();
                        downY = e.getRawY();
                        startX = lp.x;
                        startY = lp.y;
                        moved = false;
                        return true;
                    case MotionEvent.ACTION_MOVE:
                        float dx = e.getRawX() - downX, dy = e.getRawY() - downY;
                        if (Math.abs(dx) > dp(8) || Math.abs(dy) > dp(8)) moved = true;
                        if (moved) {
                            lp.x = Math.max(0, startX + (int) dx);
                            lp.y = Math.max(0, startY + (int) dy);
                            update();
                        }
                        return true;
                    case MotionEvent.ACTION_UP:
                        if (moved) {
                            Prefs.get(svc).edit().putInt("bubble_x", lp.x).putInt("bubble_y", lp.y).apply();
                        } else if (Presence.paused && panel.getVisibility() != View.VISIBLE) {
                            Presence.setPaused(false);
                            refresh();
                        } else {
                            if (panel.getVisibility() == View.VISIBLE) collapse();
                            else panel.setVisibility(View.VISIBLE);
                            refresh();
                        }
                        return true;
                    default:
                        return false;
                }
            }
        });

        lp = new WindowManager.LayoutParams(-2, -2, WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
                PixelFormat.TRANSLUCENT);
        lp.gravity = Gravity.TOP | Gravity.LEFT;
        lp.x = Prefs.get(svc).getInt("bubble_x", dp(8));
        lp.y = Prefs.get(svc).getInt("bubble_y", dp(36));
        lp.setTitle("phonemcp-bubble");
        refresh();
    }

    private void update() {
        try {
            if (shown) wm.updateViewLayout(root, lp);
        } catch (Exception ignored) {
        }
    }

    private void openNote(boolean open) {
        noteRow.setVisibility(open ? View.VISIBLE : View.GONE);
        if (open) {
            lp.flags &= ~WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE;
            update();
            note.requestFocus();
            main.postDelayed(new Runnable() {
                @Override
                public void run() {
                    InputMethodManager imm = (InputMethodManager) svc.getSystemService(Context.INPUT_METHOD_SERVICE);
                    if (imm != null) imm.showSoftInput(note, InputMethodManager.SHOW_IMPLICIT);
                }
            }, 150);
        } else {
            InputMethodManager imm = (InputMethodManager) svc.getSystemService(Context.INPUT_METHOD_SERVICE);
            if (imm != null) imm.hideSoftInputFromWindow(note.getWindowToken(), 0);
            lp.flags |= WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE;
            update();
        }
    }

    private void sendNote() {
        String t = note.getText().toString();
        if (t.trim().isEmpty()) return;
        Presence.addNote(t);
        note.setText("");
        openNote(false);
        refresh();
    }

    private void collapse() {
        openNote(false);
        panel.setVisibility(View.GONE);
    }

    private void refresh() {
        if (status == null) return;
        boolean hide = Presence.idleHidden();
        int want = hide ? View.GONE : View.VISIBLE;
        if (root != null && root.getVisibility() != want) {
            if (hide) collapse();
            root.setVisibility(want);
        }
        if (hide) return;
        String s = Presence.line();
        int n = Presence.pendingNotes();
        if (n > 0) s = s + "｜留言 " + n + " 則待送";
        status.setText(s);
        pauseBtn.setText(Presence.paused ? "繼續" : "暫停 AI");
    }
}
