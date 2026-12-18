package com.phonemcp;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.media.projection.MediaProjection;
import android.media.projection.MediaProjectionManager;
import android.os.Build;
import android.os.IBinder;

/** Foreground service that holds the MediaProjection for live screen capture (Android requires one). */
public class CaptureService extends Service {

    static final String EXTRA_CODE = "code", EXTRA_DATA = "data", ACTION_STOP = "com.phonemcp.STOP_CAPTURE";
    private static final String CHANNEL = "capture";
    private static volatile CaptureService instance;

    static void stopSelfIfRunning() {
        CaptureService s = instance;
        if (s != null) s.stopSelf();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        instance = this;
        if (intent != null && ACTION_STOP.equals(intent.getAction())) {
            ScreenCapture c = ScreenCapture.current;
            if (c != null) c.stop();
            stopSelf();
            return START_NOT_STICKY;
        }
        NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        if (Build.VERSION.SDK_INT >= 26) {
            nm.createNotificationChannel(new NotificationChannel(CHANNEL, "即時畫面", NotificationManager.IMPORTANCE_LOW));
        }
        PendingIntent stop = PendingIntent.getService(this, 2,
                new Intent(this, CaptureService.class).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE);
        Notification.Builder b = Build.VERSION.SDK_INT >= 26 ? new Notification.Builder(this, CHANNEL) : new Notification.Builder(this);
        Notification n = b.setSmallIcon(android.R.drawable.ic_menu_camera)
                .setContentTitle("即時畫面開啟中")
                .setContentText("腳本可以每秒看很多次畫面")
                .setOngoing(true)
                .addAction(new Notification.Action.Builder(null, "關閉即時畫面", stop).build())
                .build();
        if (Build.VERSION.SDK_INT >= 29) startForeground(3, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION);
        else startForeground(3, n);

        if (intent == null) {
            stopSelf();
            return START_NOT_STICKY;
        }
        try {
            ScreenCapture old = ScreenCapture.current;
            if (old != null) old.stop();
            MediaProjectionManager mpm = (MediaProjectionManager) getSystemService(Context.MEDIA_PROJECTION_SERVICE);
            Intent data = intent.getParcelableExtra(EXTRA_DATA);
            MediaProjection mp = mpm.getMediaProjection(intent.getIntExtra(EXTRA_CODE, 0), data);
            if (mp == null) throw new IllegalStateException("no permission");
            new ScreenCapture(this, mp).start();
        } catch (Exception e) {
            PhoneService.log("live capture failed: " + e.getMessage());
            stopSelf();
        }
        return START_NOT_STICKY;
    }

    @Override
    public void onDestroy() {
        ScreenCapture c = ScreenCapture.current;
        if (c != null) c.stop();
        if (instance == this) instance = null;
        super.onDestroy();
    }
}
