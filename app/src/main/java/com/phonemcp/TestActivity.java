package com.phonemcp;

import android.app.Activity;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.os.Bundle;
import android.os.SystemClock;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;

import java.util.ArrayList;
import java.util.List;

/** A blank screen the self test touches and reads, so testing never presses anything real. */
public class TestActivity extends Activity {
    static volatile TestActivity instance;
    static final List<long[]> events = new ArrayList<long[]>(); // {uptime, action, pointerCount, x0, y0}
    static final String TEXT = "PHONE MCP TEST 2468";

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        setContentView(new Pad(this));
    }

    @Override
    protected void onResume() {
        super.onResume();
        instance = this;
    }

    @Override
    protected void onPause() {
        super.onPause();
        if (instance == this) instance = null;
    }

    static void clear() {
        synchronized (events) {
            events.clear();
        }
    }

    static List<long[]> snapshot() {
        synchronized (events) {
            return new ArrayList<long[]>(events);
        }
    }

    static final class Pad extends View {
        final Paint text = new Paint(Paint.ANTI_ALIAS_FLAG), red = new Paint(), dot = new Paint(Paint.ANTI_ALIAS_FLAG);
        final List<float[]> dots = new ArrayList<float[]>();

        Pad(Context c) {
            super(c);
            setBackgroundColor(Color.WHITE);
            text.setColor(Color.BLACK);
            red.setColor(Color.rgb(230, 20, 20));
            dot.setColor(Color.rgb(30, 90, 230));
        }

        @Override
        protected void onDraw(Canvas c) {
            int w = getWidth(), h = getHeight();
            text.setTextSize(w / 14f);
            c.drawText(TEXT, w * 0.06f, h * 0.12f, text);
            c.drawRect(w * 0.4f, h * 0.2f, w * 0.6f, h * 0.2f + w * 0.2f, red);
            for (float[] d : dots) c.drawCircle(d[0], d[1], 12, dot);
        }

        @Override
        public boolean onTouchEvent(MotionEvent e) {
            synchronized (events) {
                events.add(new long[]{SystemClock.uptimeMillis(), e.getActionMasked(), e.getPointerCount(),
                        Math.round(e.getRawX()), Math.round(e.getRawY())});
            }
            for (int i = 0; i < e.getPointerCount(); i++) dots.add(new float[]{e.getX(i), e.getY(i)});
            if (dots.size() > 400) dots.subList(0, 200).clear();
            invalidate();
            return true;
        }
    }
}
