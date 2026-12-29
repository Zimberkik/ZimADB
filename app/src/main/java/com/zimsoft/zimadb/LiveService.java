package com.zimsoft.zimadb;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.database.ContentObserver;
import android.net.ConnectivityManager;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.provider.Settings;

/**
 * «Всегда включённая» плитка.
 *
 * Пока виджет стоит на рабочем столе, этот сервис живёт в фоне и слушает всё,
 * что влияет на его состояние:
 *   • Wi-Fi включили/выключили            (WIFI_STATE_CHANGED)
 *   • Wi-Fi подключился/отвалился         (NETWORK_STATE_CHANGED, CONNECTIVITY)
 *   • тумблер отладки тронули где угодно  (ContentObserver на adb_wifi_enabled)
 *   • Wi-Fi тронули в настройках          (ContentObserver на wifi_on)
 *
 * На любое событие плитка перерисовывается сразу (с паузой 120 мс, чтобы
 * пачка событий дала одну перерисовку). Никакого «раз в минуту» — реакция
 * в тот же момент.
 *
 * Сервис поднимается, когда виджет добавлен, и гасится, когда его убрали.
 * Уведомление тихое и минимальное — только чтобы система не убила процесс.
 */
public class LiveService extends Service {

    private static final String CH_ID = "zim_live";
    private static final int NID = 1001;

    private BroadcastReceiver rx;
    private ContentObserver obs;
    private Handler h;
    private boolean pending;

    /** поднять слежение (если виджета нет — сервис сразу погасится) */
    static void start(Context c) {
        try {
            Intent i = new Intent(c, LiveService.class);
            if (Build.VERSION.SDK_INT >= 26) c.startForegroundService(i);
            else c.startService(i);
        } catch (Throwable t) {
            /* важно видеть в логе: система могла запретить старт FGS из фона */
            android.util.Log.i("ZimADB", "live: старт не удался — " + t);
        }
    }

    static void stop(Context c) {
        try {
            c.stopService(new Intent(c, LiveService.class));
        } catch (Throwable ignored) { }
    }

    @Override
    public void onCreate() {
        super.onCreate();
        h = new Handler(Looper.getMainLooper());
        startForeground(NID, note());

        rx = new BroadcastReceiver() {
            @Override
            public void onReceive(Context ctx, Intent i) {
                kick();
            }
        };
        IntentFilter f = new IntentFilter();
        f.addAction(WifiManager.WIFI_STATE_CHANGED_ACTION);
        f.addAction(WifiManager.NETWORK_STATE_CHANGED_ACTION);
        f.addAction(WifiManager.SUPPLICANT_CONNECTION_CHANGE_ACTION);
        f.addAction(ConnectivityManager.CONNECTIVITY_ACTION);
        try {
            registerReceiver(rx, f);
        } catch (Throwable ignored) { }

        obs = new ContentObserver(h) {
            @Override
            public void onChange(boolean self) {
                kick();
            }
        };
        for (String key : new String[]{Adb.KEY_WIFI, "wifi_on"}) {
            try {
                getContentResolver().registerContentObserver(
                        Settings.Global.getUriFor(key), false, obs);
            } catch (Throwable ignored) { }
        }

        android.util.Log.i("ZimADB", "live: слежение запущено");
    }

    /** перерисовать плитку, склеив события в пачку */
    private void kick() {
        if (pending) return;
        pending = true;
        h.postDelayed(() -> {
            pending = false;
            AdbWidget.push(this);
        }, 120);
    }

    @Override
    public int onStartCommand(Intent i, int flags, int startId) {
        if (!AdbWidget.hasWidgets(this)) {
            stopSelf();
            return START_NOT_STICKY;
        }
        kick();
        return START_STICKY;
    }

    /**
     * Задачу убрали из недавних. XOS на этом останавливает и foreground-сервис
     * (в логах — am_foreground_service_stop STOP_SERVICE), START_STICKY не спасает.
     * Поэтому сразу после свайпа взводим будильник на +3 с: он вернёт сервис
     * и обновит плитку. Приложение в allowlist, так что старт сервиса из фона
     * здесь разрешён.
     */
    @Override
    public void onTaskRemoved(Intent root) {
        android.util.Log.i("ZimADB", "live: задачу убрали — вернусь через 3 с");
        WidgetTick.armSoon(this, 3000L);
        super.onTaskRemoved(root);
    }

    @Override
    public void onDestroy() {
        try {
            if (rx != null) unregisterReceiver(rx);
        } catch (Throwable ignored) { }
        try {
            if (obs != null) getContentResolver().unregisterContentObserver(obs);
        } catch (Throwable ignored) { }
        rx = null;
        obs = null;
        android.util.Log.i("ZimADB", "live: слежение остановлено");
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent i) {
        return null;
    }

    private Notification note() {
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (nm != null && Build.VERSION.SDK_INT >= 26) {
            NotificationChannel ch = new NotificationChannel(CH_ID, "Плитка ADB",
                    NotificationManager.IMPORTANCE_MIN);
            ch.setShowBadge(false);
            ch.enableLights(false);
            ch.enableVibration(false);
            ch.setSound(null, null);
            nm.createNotificationChannel(ch);
        }

        Intent open = new Intent(this, MainActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        int pf = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= 23) pf |= PendingIntent.FLAG_IMMUTABLE;
        PendingIntent pi = PendingIntent.getActivity(this, 3, open, pf);

        Notification.Builder b;
        if (Build.VERSION.SDK_INT >= 26) {
            b = new Notification.Builder(this, CH_ID);
        } else {
            b = new Notification.Builder(this);
        }
        b.setSmallIcon(R.drawable.ic_wifi)
                .setContentTitle("Плитка ADB следит за Wi-Fi")
                .setContentText("Состояние обновляется сразу")
                .setContentIntent(pi)
                .setOngoing(true)
                .setShowWhen(false)
                .setPriority(Notification.PRIORITY_MIN);
        return b.build();
    }
}
