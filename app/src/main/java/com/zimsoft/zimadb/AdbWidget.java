package com.zimsoft.zimadb;

import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.os.Handler;
import android.os.Looper;
import android.widget.RemoteViews;
import android.widget.Toast;

/**
 * Плитка 1×1: тап = включить/выключить беспроводную отладку.
 *
 * Состояния:
 *   зелёная  — отладка по Wi-Fi включена
 *   красная  — выключена
 *   серая    — Wi-Fi нет, отладка по Wi-Fi физически не может работать
 */
public class AdbWidget extends AppWidgetProvider {

    static final String ACTION_TOGGLE = "com.zimsoft.zimadb.action.TOGGLE";
    static final String ACTION_PUSH = "com.zimsoft.zimadb.action.PUSH";
    static final String ACTION_SYSUI = "com.zimsoft.zimadb.action.SYSUI";
    static final String ACTION_SHELL = "com.zimsoft.zimadb.action.SHELL";

    /**
     * Некоторые лончеры (в т.ч. XOS) присылают клик по виджету дважды с разницей
     * ~150 мс. Без этого окна тап переключал бы туда-обратно и выглядел как «сам вернулся».
     */
    private static final long TOGGLE_WINDOW_MS = 700L;
    private static long lastToggleAt = 0L;

    @Override
    public void onUpdate(Context c, AppWidgetManager m, int[] ids) {
        RemoteViews v = build(c);
        for (int id : ids) m.updateAppWidget(id, v);
        SyncJob.schedule(c);
        WidgetTick.arm(c);
        LiveService.start(c);
    }

    @Override
    public void onEnabled(Context c) {
        SyncJob.schedule(c);
        WidgetTick.arm(c);
        LiveService.start(c);
    }

    @Override
    public void onDisabled(Context c) {
        SyncJob.cancel(c);
        WidgetTick.disarm(c);
        LiveService.stop(c);
    }

    /** есть ли плитка на рабочем столе (нужно, чтобы не крутить будильник зря) */
    static boolean hasWidgets(Context c) {
        try {
            AppWidgetManager m = AppWidgetManager.getInstance(c);
            int[] ids = m.getAppWidgetIds(new ComponentName(c, AdbWidget.class));
            return ids != null && ids.length > 0;
        } catch (Throwable t) {
            return false;
        }
    }

    @Override
    public void onReceive(Context c, Intent i) {
        String a = i.getAction();
        if (ACTION_TOGGLE.equals(a) || ACTION_PUSH.equals(a)) SyncJob.schedule(c);
        if (ACTION_TOGGLE.equals(a)) {
            long now = System.currentTimeMillis();
            long dt = now - lastToggleAt;
            if (dt < TOGGLE_WINDOW_MS) {
                android.util.Log.i("ZimADB", "toggle ignored: повтор через " + dt + " мс");
                return;
            }
            lastToggleAt = now;

            if (!Adb.hasPermission(c)) {
                Toast.makeText(c, "Нет разрешения — открой ZimADB", Toast.LENGTH_LONG).show();
                push(c);
                return;
            }
            if (!Adb.hasWifi(c)) {
                Toast.makeText(c, "Wi-Fi выключен — отладка по Wi-Fi не заработает", Toast.LENGTH_LONG).show();
                push(c);
                return;
            }

            boolean was = Adb.isOn(c);
            final boolean want = !was;
            boolean ok = Adb.set(c, want);
            android.util.Log.i("ZimADB", "toggle: было " + was + " → пишем " + want
                    + " ok=" + ok + " сразу после=" + Adb.isOn(c));
            if (!ok) Toast.makeText(c, "Система не приняла переключение", Toast.LENGTH_LONG).show();

            /*
             * Плитка перерисовывается не один раз, а несколько: система может
             * применить настройку с задержкой, а лончер XOS — подхватить
             * RemoteViews не с первого раза. На каждом шаге читаем реальное
             * значение, поэтому последняя перерисовка всегда правдивая.
             */
            final BroadcastReceiver.PendingResult pr = goAsync();
            final Handler h = new Handler(Looper.getMainLooper());
            final long[] delays = {0L, 250L, 900L, 2200L};
            for (int k = 0; k < delays.length; k++) {
                final boolean last = (k == delays.length - 1);
                final boolean retry = (k == 2);
                h.postDelayed(() -> {
                    if (retry && Adb.isOn(c) != want) {
                        boolean again = Adb.set(c, want);
                        android.util.Log.i("ZimADB", "toggle retry: want=" + want + " ok=" + again
                                + " сейчас=" + Adb.isOn(c));
                    }
                    push(c);
                    if (last) pr.finish();
                }, delays[k]);
            }
        } else if (ACTION_PUSH.equals(a)) {
            push(c);
        } else if (ACTION_SYSUI.equals(a)) {
            new Thread(() -> {
                SystemUi.Result r = SystemUi.restart(c);
                android.os.Handler h = new android.os.Handler(android.os.Looper.getMainLooper());
                h.post(() -> Toast.makeText(c, r.ok ? "SystemUI перезапущен" : "Не вышло: " + r.text(),
                        Toast.LENGTH_LONG).show());
            }, "sysui").start();
        } else if (ACTION_SHELL.equals(a)) {
            final String cmd = i.getStringExtra("cmd");
            new Thread(() -> {
                SystemUi.Result r = SystemUi.shell(c, cmd);
                android.os.Handler h = new android.os.Handler(android.os.Looper.getMainLooper());
                h.post(() -> Toast.makeText(c, r.text(), Toast.LENGTH_LONG).show());
            }, "shell").start();
        } else {
            super.onReceive(c, i);
        }
    }

    /** перерисовать все плитки на рабочем столе */
    static void push(Context c) {
        android.util.Log.i("ZimADB", "push: wifi=" + Adb.hasWifi(c) + " adb=" + Adb.isOn(c)
                + " perm=" + Adb.hasPermission(c));
        AppWidgetManager m = AppWidgetManager.getInstance(c);
        int[] ids = m.getAppWidgetIds(new ComponentName(c, AdbWidget.class));
        if (ids == null || ids.length == 0) return;
        RemoteViews v = build(c);
        for (int id : ids) m.updateAppWidget(id, v);
    }

    static RemoteViews build(Context c) {
        boolean perm = Adb.hasPermission(c);
        boolean on = Adb.isOn(c);
        boolean wifi = Adb.hasWifi(c);

        int bg;
        int title;
        int state;
        int dot;
        int icon;
        String label;

        if (!wifi) {
            bg = R.drawable.wg_gray;
            title = 0xFF8E9BA8;
            state = 0xFF6E7C8B;
            dot = R.drawable.dot_w_gray;
            icon = 0xFF5E6A77;
            label = "NO WIFI";
        } else if (on) {
            bg = R.drawable.wg_on;
            title = 0xFF04241A;
            state = 0xFF0A3D2B;
            dot = R.drawable.dot_w_on;
            icon = 0xFF06231A;
            label = "ON";
        } else {
            bg = R.drawable.wg_off;
            title = 0xFFFFFFFF;
            state = 0xFFDCE5EE;
            dot = R.drawable.dot_w_light;
            icon = 0xFFFFFFFF;
            label = "OFF";
        }

        RemoteViews v = new RemoteViews(c.getPackageName(), R.layout.widget_adb);
        v.setInt(R.id.wgRoot, "setBackgroundResource", bg);
        v.setImageViewResource(R.id.wgIcon, R.drawable.ic_wifi);
        v.setInt(R.id.wgIcon, "setColorFilter", icon);
        v.setTextViewText(R.id.wgTitle, "ADB");
        v.setTextColor(R.id.wgTitle, title);
        v.setTextViewText(R.id.wgState, label);
        v.setTextColor(R.id.wgState, state);
        v.setInt(R.id.wgDot, "setBackgroundResource", dot);

        if (perm) {
            Intent t = new Intent(c, AdbWidget.class).setAction(ACTION_TOGGLE);
            v.setOnClickPendingIntent(R.id.wgRoot, PendingIntent.getBroadcast(c, 1, t,
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE));
        } else {
            Intent o = new Intent(c, MainActivity.class)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
            v.setOnClickPendingIntent(R.id.wgRoot, PendingIntent.getActivity(c, 2, o,
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE));
        }
        return v;
    }
}
