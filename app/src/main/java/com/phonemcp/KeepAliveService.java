package com.phonemcp;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.IBinder;

/**
 * A foreground service that does no work of its own. While the MCP service is on it keeps this
 * app's process at foreground priority, so vivo / Android are much less likely to kill it when
 * another app opens. It shows the same ongoing notification as the accessibility service.
 */
public class KeepAliveService extends Service {
    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        Notification n;
        PhoneService s = PhoneService.instance;
        if (s != null) {
            n = s.buildNotification();
        } else {
            NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
            if (Build.VERSION.SDK_INT >= 26) {
                nm.createNotificationChannel(new NotificationChannel("mcp", "MCP 服務", NotificationManager.IMPORTANCE_LOW));
            }
            Notification.Builder b = Build.VERSION.SDK_INT >= 26 ? new Notification.Builder(this, "mcp") : new Notification.Builder(this);
            n = b.setSmallIcon(android.R.drawable.stat_notify_sync).setContentTitle("手機 MCP").setOngoing(true).build();
        }
        try {
            if (Build.VERSION.SDK_INT >= 34) {
                startForeground(PhoneService.NOTIFICATION_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
            } else {
                startForeground(PhoneService.NOTIFICATION_ID, n);
            }
        } catch (Throwable e) {
            try {
                startForeground(PhoneService.NOTIFICATION_ID, n); // types from the manifest
            } catch (Throwable e2) {
                PhoneService.log("常駐服務無法放到前景：" + e2.getMessage());
                stopSelf();
            }
        }
        return START_STICKY;
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
