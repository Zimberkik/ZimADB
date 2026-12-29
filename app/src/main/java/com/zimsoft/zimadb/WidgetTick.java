package com.zimsoft.zimadb;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Build;

/**
 * Страховка для плитки: раз в 10 минут будим себя и перерисовываем виджет.
 *
 * Основное слежение — в LiveService (реакция на Wi-Fi и настройку в тот же момент).
 * Этот будильник нужен только на случай, если система всё-таки прибила сервис:
 * он поднимает его обратно и обновляет состояние.
 *
 * Сюда же приходят BOOT_COMPLETED и MY_PACKAGE_REPLACED — после перезагрузки
 * и после обновления приложения будильник и сервис взводятся заново.
 */
public class WidgetTick extends BroadcastReceiver {

    static final String ACTION = "com.zimsoft.zimadb.action.TICK";

    /** страховочный период: 90 секунд */
    static final long PERIOD_MS = 90_000L;

    private static final int REQ = 4712;

    private static PendingIntent pi(Context c) {
        Intent i = new Intent(c, WidgetTick.class).setAction(ACTION);
        int f = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= 23) f |= PendingIntent.FLAG_IMMUTABLE;
        return PendingIntent.getBroadcast(c, REQ, i, f);
    }

    /** взвести следующий тик */
    static void arm(Context c) {
        AlarmManager am = (AlarmManager) c.getSystemService(Context.ALARM_SERVICE);
        if (am == null) return;
        long at = System.currentTimeMillis() + PERIOD_MS;
        try {
            if (Build.VERSION.SDK_INT >= 23) {
                am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi(c));
            } else {
                am.set(AlarmManager.RTC_WAKEUP, at, pi(c));
            }
        } catch (Throwable t) {
            try {
                am.set(AlarmManager.RTC_WAKEUP, at, pi(c));
            } catch (Throwable ignored) { }
        }
    }

    /** снять тик (виджет убрали с рабочего стола) */
    static void disarm(Context c) {
        AlarmManager am = (AlarmManager) c.getSystemService(Context.ALARM_SERVICE);
        if (am == null) return;
        try {
            am.cancel(pi(c));
        } catch (Throwable ignored) { }
    }

    /** срочно разбудить себя — например, сразу после свайпа из недавних */
    static void armSoon(Context c, long delayMs) {
        AlarmManager am = (AlarmManager) c.getSystemService(Context.ALARM_SERVICE);
        if (am == null) return;
        long at = System.currentTimeMillis() + delayMs;
        try {
            if (Build.VERSION.SDK_INT >= 23) {
                am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi(c));
            } else {
                am.setExact(AlarmManager.RTC_WAKEUP, at, pi(c));
            }
        } catch (Throwable t) {
            try {
                am.set(AlarmManager.RTC_WAKEUP, at, pi(c));
            } catch (Throwable ignored) { }
        }
    }

    @Override
    public void onReceive(Context c, Intent i) {
        AdbWidget.push(c);
        if (AdbWidget.hasWidgets(c)) {
            arm(c);
            LiveService.start(c);
        } else {
            disarm(c);
        }
        SyncJob.schedule(c);
    }
}
