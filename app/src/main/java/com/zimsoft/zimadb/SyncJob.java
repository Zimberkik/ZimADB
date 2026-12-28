package com.zimsoft.zimadb;

import android.app.job.JobInfo;
import android.app.job.JobParameters;
import android.app.job.JobScheduler;
import android.app.job.JobService;
import android.content.ComponentName;
import android.content.Context;
import android.net.Uri;
import android.provider.Settings;

/**
 * Держит плитку в актуальном состоянии без фонового сервиса и уведомления.
 *
 * JobScheduler умеет будить приложение при изменении содержимого провайдера:
 * подписываемся на URI настройки adb_wifi_enabled — и плитка перерисовывается
 * сразу после того, как настройку тронули где угодно (Настройки, плитка, adb).
 * Job одноразовый, поэтому после каждого срабатывания ставим его заново.
 *
 * Состояние Wi-Fi ловим не здесь: у JobScheduler нет триггера «сеть пропала».
 * Для этого у плитки есть periodic update раз в 30 минут + перерисовка при тапе.
 */
public class SyncJob extends JobService {

    private static final int JOB_CONTENT = 4711;

    /** Настройки, изменение которых должно сразу перерисовать плитку. */
    private static final String[] WATCHED = {
            Adb.KEY_WIFI,   // adb_wifi_enabled — сама отладка
            "wifi_on"       // Settings.Global.WIFI_ON — включён ли Wi-Fi вообще
    };

    public static void schedule(Context c) {
        JobScheduler js = (JobScheduler) c.getSystemService(Context.JOB_SCHEDULER_SERVICE);
        if (js == null) return;
        JobInfo.Builder b = new JobInfo.Builder(JOB_CONTENT, new ComponentName(c, SyncJob.class));
        for (String key : WATCHED) {
            Uri uri = Settings.Global.getUriFor(key);
            b.addTriggerContentUri(new JobInfo.TriggerContentUri(uri,
                    JobInfo.TriggerContentUri.FLAG_NOTIFY_FOR_DESCENDANTS));
        }
        b.setTriggerContentUpdateDelay(0).setTriggerContentMaxDelay(2000);
        js.schedule(b.build());
    }

    public static void cancel(Context c) {
        JobScheduler js = (JobScheduler) c.getSystemService(Context.JOB_SCHEDULER_SERVICE);
        if (js == null) return;
        js.cancel(JOB_CONTENT);
    }

    @Override
    public boolean onStartJob(JobParameters p) {
        AdbWidget.push(this);
        schedule(this);
        return false;
    }

    @Override
    public boolean onStopJob(JobParameters p) {
        return false;
    }
}
