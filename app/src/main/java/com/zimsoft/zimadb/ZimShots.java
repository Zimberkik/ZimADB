package com.zimsoft.zimadb;

import android.content.ContentResolver;
import android.content.Context;
import android.content.SharedPreferences;
import android.os.Environment;
import android.provider.MediaStore;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Корень хранилища: поиск, подсчёт, удаление .png и .xml.
 *
 * Трогаем ТОЛЬКО файлы с расширением .png и .xml в самом корне /sdcard
 * (без захода в папки). Фото, загрузки, документы, папки — не удаляются никогда.
 *
 * Автоочистка (галочка в приложении) идёт раз в 15 минут и сносит .png/.xml
 * старше 10 минут (чтобы успел прочитать), но не старше суток — архив не трогает.
 */
public class ZimShots {

    public static final String PREFS = "zim_shots";
    public static final String KEY_AUTO = "auto";

    /** свежие скрины не трогаем — их ещё читают */
    public static final long KEEP_MS = 10 * 60 * 1000L;
    /** архив старше суток автоочистка не трогает */
    public static final long AUTO_MAX_AGE_MS = 24 * 60 * 60 * 1000L;
    /** период автоочистки */
    public static final long PERIOD_MS = 15 * 60 * 1000L;

    private static final String[] DIRS = {
            ""                        /* только сам корень /sdcard, без подпапок */
    };

    private ZimShots() { }

    /* ---------- галочка «чистить сама» ---------- */

    public static boolean autoOn(Context ctx) {
        try {
            return ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_AUTO, false);
        } catch (Throwable e) { return false; }
    }

    public static void setAuto(Context ctx, boolean on) {
        try {
            SharedPreferences sp = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
            sp.edit().putBoolean(KEY_AUTO, on).apply();
        } catch (Throwable ignored) { }
    }

    /* ---------- поиск ---------- */

    private static boolean isTarget(File f) {
        if (f == null || !f.isFile()) return false;
        String n = f.getName().toLowerCase(Locale.ROOT);
        return n.endsWith(".png") || n.endsWith(".xml");
    }

    private static void collect(File dir, boolean recursive, List<File> out) {
        File[] list;
        try { list = dir.listFiles(); } catch (Throwable e) { return; }
        if (list == null) return;
        for (File f : list) {
            if (f.isDirectory()) {
                if (recursive && !f.getName().startsWith(".")) collect(f, true, out);
            } else if (isTarget(f)) {
                out.add(f);
            }
        }
    }

    public static List<File> find() {
        List<File> out = new ArrayList<>();
        File root = Environment.getExternalStorageDirectory();
        for (String rel : DIRS) {
            File d = rel.isEmpty() ? root : new File(root, rel);
            if (!d.isDirectory()) continue;
            collect(d, !rel.isEmpty(), out);
        }
        return out;
    }

    /* ---------- операции ---------- */

    /** @return { количество, байты } */
    public static long[] scan() {
        long count = 0, bytes = 0;
        try {
            for (File f : find()) { count++; bytes += f.length(); }
        } catch (Throwable ignored) { }
        return new long[]{count, bytes};
    }

    /** @return { количество, байты } только для файлов, которые заберёт автоочистка */
    public static long[] scanAuto() {
        long count = 0, bytes = 0;
        long now = System.currentTimeMillis();
        try {
            for (File f : find()) {
                long age = now - f.lastModified();
                if (age < KEEP_MS || age > AUTO_MAX_AGE_MS) continue;
                count++; bytes += f.length();
            }
        } catch (Throwable ignored) { }
        return new long[]{count, bytes};
    }

    /**
     * @param onlyAuto true — удалять только то, что попадает под правила автоочистки
     * @return { удалено, ошибок, байты }
     */
    public static long[] clear(Context ctx, boolean onlyAuto) {
        long done = 0, failed = 0, bytes = 0;
        List<String> gone = new ArrayList<>();
        long now = System.currentTimeMillis();
        try {
            for (File f : find()) {
                if (onlyAuto) {
                    long age = now - f.lastModified();
                    if (age < KEEP_MS || age > AUTO_MAX_AGE_MS) continue;
                }
                long len = f.length();
                String path = f.getAbsolutePath();
                boolean ok;
                try { ok = f.delete(); } catch (Throwable e) { ok = false; }
                if (ok) {
                    done++;
                    bytes += len;
                    /* в медиатеке висят только картинки — .xml там искать нечего */
                    if (path.toLowerCase(Locale.ROOT).endsWith(".png")) gone.add(path);
                } else failed++;
            }
            purge(ctx, gone);
        } catch (Throwable ignored) { }
        return new long[]{done, failed, bytes};
    }

    /** вызов из фонового задания: работает только если галочка включена */
    public static long[] autoClean(Context ctx) {
        if (!autoOn(ctx)) return new long[]{0, 0, 0};
        return clear(ctx, true);
    }

    /** убрать записи из медиатеки, чтобы в галерее не висели битые превью */
    private static void purge(Context ctx, List<String> paths) {
        if (ctx == null || paths == null || paths.isEmpty()) return;
        try {
            ContentResolver cr = ctx.getContentResolver();
            for (int i = 0; i < paths.size(); i += 200) {
                List<String> chunk = paths.subList(i, Math.min(paths.size(), i + 200));
                StringBuilder sb = new StringBuilder("_data IN (");
                for (int j = 0; j < chunk.size(); j++) { if (j > 0) sb.append(','); sb.append('?'); }
                sb.append(')');
                try {
                    cr.delete(MediaStore.Files.getContentUri("external"), sb.toString(), chunk.toArray(new String[0]));
                } catch (Throwable ignored) { }
            }
        } catch (Throwable ignored) { }
    }
}
