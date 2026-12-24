package com.github.speedhunter.harukaze;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.IBinder;
import android.os.PowerManager;

import com.github.speedhunter.R;
import com.github.speedhunter.ui.MainActivity;

/**
 * P2P 建组期间的前台保链服务 + 7z dump 进度通知。
 * 点击通知回跳 MainActivity 并选中「HaruKaze」Tab。
 */
public final class HaruLinkKeeperService extends Service {
    public static final String ACTION_PROGRESS = "progress";
    public static final String ACTION_PROGRESS_END = "progress_end";
    private static final String CHANNEL_ID = "harukaze_link";
    private static final int NOTIFY_ID = 20088;

    private PowerManager.WakeLock wake;
    private WifiManager.WifiLock wifi;

    @Override
    public void onCreate() {
        super.onCreate();
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationManager nm = getSystemService(NotificationManager.class);
            NotificationChannel ch = new NotificationChannel(CHANNEL_ID,
                    "HaruKaze 仪表链路保活", NotificationManager.IMPORTANCE_LOW);
            nm.createNotificationChannel(ch);
        }
    }

    public static void progress(Context ctx, long cur, long total, String text) {
        Intent i = new Intent(ctx, HaruLinkKeeperService.class);
        i.setAction(ACTION_PROGRESS);
        i.putExtra("cur", cur);
        i.putExtra("total", total);
        i.putExtra("text", text == null ? "" : text);
        kick(ctx, i);
    }

    public static void progressEnd(Context ctx) {
        Intent i = new Intent(ctx, HaruLinkKeeperService.class);
        i.setAction(ACTION_PROGRESS_END);
        kick(ctx, i);
    }

    public static void ensure(Context ctx) {
        kick(ctx, new Intent(ctx, HaruLinkKeeperService.class));
    }

    private static void kick(Context ctx, Intent i) {
        try {
            if (Build.VERSION.SDK_INT >= 26) ctx.startForegroundService(i);
            else ctx.startService(i);
        } catch (Exception ignored) { }
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && "stop".equals(intent.getAction())) {
            release();
            stopSelf();
            return START_NOT_STICKY;
        }
        if (intent != null && ACTION_PROGRESS.equals(intent.getAction())) {
            long cur = intent.getLongExtra("cur", 0);
            long total = intent.getLongExtra("total", 0);
            String text = intent.getStringExtra("text");
            startForeground(NOTIFY_ID, buildProgress(cur, total, text));
            acquireLocks();
            return START_NOT_STICKY;
        }
        if (intent != null && ACTION_PROGRESS_END.equals(intent.getAction())) {
            boolean holding = (wifi != null && wifi.isHeld()) || (wake != null && wake.isHeld());
            if (holding) {
                startForeground(NOTIFY_ID, buildKeeper());
            } else {
                release();
                stopSelf();
            }
            return START_NOT_STICKY;
        }
        startForeground(NOTIFY_ID, buildKeeper());
        acquireLocks();
        return START_STICKY;
    }

    private PendingIntent openAppIntent() {
        Intent i = new Intent(this, MainActivity.class)
                .putExtra(MainActivity.EXTRA_TAB, R.id.nav_harukaze)
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        int flags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= 23) flags |= PendingIntent.FLAG_IMMUTABLE;
        return PendingIntent.getActivity(this, 0, i, flags);
    }

    private Notification buildKeeper() {
        Notification.Builder b = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(this, CHANNEL_ID)
                : new Notification.Builder(this);
        return b.setSmallIcon(R.drawable.ic_tab_harukaze)
                .setContentTitle("HaruKaze 仪表链路保活中")
                .setContentText("锁屏或切后台期间保持低延迟 Wi-Fi Direct")
                .setContentIntent(openAppIntent())
                .setOngoing(true)
                .build();
    }

    private Notification buildProgress(long cur, long total, String text) {
        Notification.Builder b = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(this, CHANNEL_ID)
                : new Notification.Builder(this);
        int max = total > 0 ? (int) Math.min(total, Integer.MAX_VALUE) : 0;
        int val = (int) Math.min(cur, Integer.MAX_VALUE);
        return b.setSmallIcon(R.drawable.ic_download)
                .setContentTitle("仪表分区 DUMP 进行中")
                .setContentText(text)
                .setProgress(max, val, total <= 0)
                .setContentIntent(openAppIntent())
                .setOngoing(true)
                .build();
    }

    private void acquireLocks() {
        if (wifi == null) {
            WifiManager wm = (WifiManager) getApplicationContext().getSystemService(WIFI_SERVICE);
            if (wm != null) {
                wifi = wm.createWifiLock(WifiManager.WIFI_MODE_FULL_LOW_LATENCY, "speedhunter:harukaze_link");
                wifi.setReferenceCounted(false);
            }
        }
        if (wake == null) {
            PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
            if (pm != null) {
                wake = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "speedhunter:harukaze_keeper");
                wake.setReferenceCounted(false);
            }
        }
        if (wifi != null && !wifi.isHeld()) wifi.acquire();
        if (wake != null && !wake.isHeld()) wake.acquire(3 * 60 * 60 * 1000L);
    }

    private void release() {
        if (wifi != null && wifi.isHeld()) wifi.release();
        if (wake != null && wake.isHeld()) wake.release();
    }

    @Override
    public void onDestroy() {
        release();
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) { return null; }
}
