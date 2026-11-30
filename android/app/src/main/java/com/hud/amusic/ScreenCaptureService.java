package com.hud.amusic;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.IBinder;

import androidx.core.app.NotificationCompat;

public class ScreenCaptureService extends Service {
    public static final String CHANNEL_ID = "amusic_wyn_capture";
    public static final int NOTIF_ID = 4102;

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent == null && !HudCaptureManager.get(getApplicationContext()).isCapturing()) {
            stopSelf();
            return START_NOT_STICKY;
        }
        createChannel();
        boolean isProjection = intent != null && intent.getBooleanExtra("projection", false);
        Notification notification = new NotificationCompat.Builder(this, CHANNEL_ID)
                .setContentTitle("Amusic HUD")
                .setContentText("Đang giữ kết nối hiển thị app tốc độ trên Android Auto")
                .setSmallIcon(R.mipmap.ic_launcher)
                .setOngoing(true)
                .setSilent(true)
                .build();

        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                int fgsType = isProjection
                        ? ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
                        : ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC;
                try {
                    startForeground(NOTIF_ID, notification, fgsType);
                } catch (Throwable t) {
                    if (isProjection) {
                        startForeground(NOTIF_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
                    } else {
                        throw t;
                    }
                }
            } else {
                startForeground(NOTIF_ID, notification);
            }
        } catch (Throwable ignored) {
            try {
                startForeground(NOTIF_ID, notification);
            } catch (Throwable ignored2) {
                stopSelf();
            }
        }
        return START_NOT_STICKY;
    }

    private void createChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationManager nm = getSystemService(NotificationManager.class);
            if (nm != null && nm.getNotificationChannel(CHANNEL_ID) == null) {
                NotificationChannel ch = new NotificationChannel(
                        CHANNEL_ID,
                        "Chụp hình HUD",
                        NotificationManager.IMPORTANCE_LOW
                );
                ch.setShowBadge(false);
                nm.createNotificationChannel(ch);
            }
        }
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public void onTaskRemoved(Intent rootIntent) {
        if (!AutoBridge.get().isAaConnected()) {
            HudCaptureManager.get(getApplicationContext()).stopAndKillTargetApp(null);
            stopSelf();
        }
        super.onTaskRemoved(rootIntent);
    }

    @Override
    public void onDestroy() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            stopForeground(STOP_FOREGROUND_REMOVE);
        } else {
            stopForeground(true);
        }
        try {
            NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
            if (nm != null) nm.cancel(NOTIF_ID);
        } catch (Throwable ignored) {
        }
        super.onDestroy();
    }
}
