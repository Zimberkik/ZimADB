package com.zimsoft.zimadb;

import android.app.job.JobInfo;
import android.app.job.JobParameters;
import android.app.job.JobScheduler;
import android.app.job.JobService;
import android.content.ComponentName;
import android.content.Context;

/**
 * Фоновая автоочистка мусора в корне: раз в 15 минут (минимальный период JobScheduler).
 *
 * Работает без уведомления и без сервиса, переживает перезагрузку (setPersisted).
 * Срабатывает только если в приложении включена галочка «Чистить сама»,
 * и трогает только .png/.xml старше 10 минут и не старше суток.
 */
public class CleanJob extends JobService {

    private static final int JOB_ID = 4712;

    public static void schedule(Context c) {
        JobScheduler js = (JobScheduler) c.getSystemService(Context.JOB_SCHEDULER_SERVICE);
        if (js == null) return;
        JobInfo.Builder b = new JobInfo.Builder(JOB_ID, new ComponentName(c, CleanJob.class));
        b.setPeriodic(ZimShots.PERIOD_MS);
        b.setPersisted(true);
        b.setRequiredNetworkType(JobInfo.NETWORK_TYPE_NONE);
        js.schedule(b.build());
    }

    public static void cancel(Context c) {
        JobScheduler js = (JobScheduler) c.getSystemService(Context.JOB_SCHEDULER_SERVICE);
        if (js == null) return;
        js.cancel(JOB_ID);
    }

    public static void sync(Context c) {
        if (ZimShots.autoOn(c)) schedule(c);
        else cancel(c);
    }

    @Override
    public boolean onStartJob(JobParameters p) {
        new Thread(() -> {
            try { ZimShots.autoClean(this); } catch (Throwable ignored) { }
            jobFinished(p, false);
        }, "zim-shots").start();
        return true;
    }

    @Override
    public boolean onStopJob(JobParameters p) {
        return false;
    }
}
