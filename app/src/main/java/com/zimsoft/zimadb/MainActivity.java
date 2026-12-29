package com.zimsoft.zimadb;

import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.view.View;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.ContextCompat;

import com.google.android.material.materialswitch.MaterialSwitch;

import java.util.Locale;

public class MainActivity extends AppCompatActivity {

    private MaterialSwitch sw;
    private TextView tvState;
    private TextView tvPermState;
    private TextView tvPermHint;
    private View cardPerm;

    /* карточка скринов */
    private MaterialSwitch swShots;
    private TextView tvShotsState;
    private TextView tvShotsAuto;
    private boolean internalShots;
    private volatile boolean shotsBusy;

    /** защита от рекурсии: программная установка свитча не должна писать настройку */
    private boolean internal;
    private boolean lastPerm;
    /** идёт запрос к adbd — кнопку не дёргаем, чтобы не плодить потоки */
    private volatile boolean busy;

    private final Handler h = new Handler(Looper.getMainLooper());
    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            render();
            h.postDelayed(this, 1500);
        }
    };

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        setContentView(R.layout.activity_main);

        sw = findViewById(R.id.swAdb);
        tvState = findViewById(R.id.tvState);
        tvPermState = findViewById(R.id.tvPermState);
        tvPermHint = findViewById(R.id.tvPermHint);
        cardPerm = findViewById(R.id.cardPerm);

        swShots = findViewById(R.id.swShots);
        tvShotsState = findViewById(R.id.tvShotsState);
        tvShotsAuto = findViewById(R.id.tvShotsAuto);

        /* плитка на столе — поднимаем постоянное слежение за Wi-Fi */
        if (AdbWidget.hasWidgets(this)) LiveService.start(this);

        swShots.setOnCheckedChangeListener((v, checked) -> {
            if (internalShots) return;
            if (checked && !hasAllFiles()) {
                Toast.makeText(this, "Сначала дай доступ ко всем файлам", Toast.LENGTH_LONG).show();
                renderShots();
                return;
            }
            ZimShots.setAuto(this, checked);
            CleanJob.sync(this);
            Toast.makeText(this, checked
                    ? "Автоочистка включена: раз в 15 мин, скрины старше 10 мин"
                    : "Автоочистка выключена", Toast.LENGTH_LONG).show();
            renderShots();
        });

        findViewById(R.id.btnShotsClean).setOnClickListener(v -> cleanShotsNow());

        CleanJob.sync(this);

        sw.setOnCheckedChangeListener((v, checked) -> {
            if (internal) return;
            if (!Adb.hasPermission(this)) {
                Toast.makeText(this, "Сначала выдай разрешение (команда ниже)", Toast.LENGTH_LONG).show();
                render();
                return;
            }
            if (!Adb.set(this, checked)) {
                Toast.makeText(this, "Система не приняла переключение", Toast.LENGTH_LONG).show();
            } else if (Adb.isOn(this) != checked) {
                Toast.makeText(this, "Прошивка не применила изменение", Toast.LENGTH_LONG).show();
            }
            render();
            AdbWidget.push(this);
        });

        findViewById(R.id.btnCopy).setOnClickListener(v -> copy(Adb.GRANT_CMD));

        findViewById(R.id.tvCmd).setOnClickListener(v -> copy(Adb.GRANT_CMD));

        SyncJob.schedule(this);

        findViewById(R.id.btnSysUi).setOnClickListener(v -> restartSystemUi());

        try {
            TextView ver = findViewById(R.id.tvVersion);
            String vn = getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
            if (ver != null && vn != null) ver.setText("ZimSoft · ZimTools " + vn);
        } catch (Throwable ignored) {
        }
    }

    /**
     * Перезапуск SystemUI. Из обычного приложения это невозможно без shell-прав
     * (система требует FORCE_STOP_PACKAGES), поэтому сначала пробуем su/прямой вызов,
     * а если не вышло — честно говорим и отдаём готовую команду для ПК.
     */
    private void restartSystemUi() {
        if (busy) {
            // второй тап во время ожидания — отменяем и глушим текущую попытку
            AdbClient.abort();
            Toast.makeText(this, "Отменено — жми ещё раз", Toast.LENGTH_SHORT).show();
            return;
        }
        if (!AdbClient.isTrusted(this)) {
            new AlertDialog.Builder(this)
                    .setTitle("Разрешить отладку")
                    .setMessage("Сейчас система покажет своё окно «Разрешить отладку?» с ключом zimadb@android.\n\n"
                            + "Тапни «Разрешить» и поставь галочку «Всегда разрешать с этого компьютера» — окно исчезнет, "
                            + "а кнопка заработает навсегда, без ПК. Больше это окно не появится.")
                    .setPositiveButton("Понятно", (d, w) -> doRestartSystemUi())
                    .setNegativeButton("Отмена", null)
                    .show();
            return;
        }
        doRestartSystemUi();
    }

    private void doRestartSystemUi() {
        busy = true;
        new Thread(() -> {
            SystemUi.Result r;
            try {
                r = SystemUi.restart(this);
            } catch (Throwable t) {
                r = new SystemUi.Result(false, "сбой", String.valueOf(t.getMessage()));
            }
            final SystemUi.Result res = r;
            runOnUiThread(() -> {
                busy = false;
                if (AdbClient.consumeAbort()) return;   // отменили — молчим
                if (res.ok) {
                    Toast.makeText(this, "SystemUI перезапущен", Toast.LENGTH_SHORT).show();
                    return;
                }
                AdbClient.markUntrusted(this);
                String pcCmd = "adb shell " + SystemUi.CRASH_CMD;
                String why = res.text();
                int nl = why.indexOf('\n');
                if (nl > 0) why = why.substring(0, nl);
                if (why.length() > 180) why = why.substring(0, 180) + "…";
                new AlertDialog.Builder(this)
                        .setTitle("Не получилось")
                        .setMessage("Причина: " + why
                                + "\n\nС ПК это работает одной командой:\n" + pcCmd
                                + "\n\nЕсли окно «Разрешить отладку» не появилось — проверь, что включена отладка по Wi-Fi.")
                        .setPositiveButton("Копировать команду", (d, w) -> copy(pcCmd))
                        .setNegativeButton("Закрыть", null)
                        .show();
            });
        }, "sysui-restart").start();
    }

    /* ---------- скрины ---------- */

    private boolean hasAllFiles() {
        try { return Environment.isExternalStorageManager(); } catch (Throwable t) { return false; }
    }

    private void renderShots() {
        if (swShots == null) return;
        boolean perm = hasAllFiles();
        boolean auto = ZimShots.autoOn(this);

        internalShots = true;
        swShots.setChecked(auto && perm);
        internalShots = false;
        swShots.setEnabled(perm);
        swShots.setAlpha(perm ? 1f : 0.4f);

        if (!perm) {
            tvShotsState.setText("нет доступа");
            tvShotsState.setTextColor(ContextCompat.getColor(this, R.color.danger));
            if (tvShotsAuto != null) tvShotsAuto.setText("раз в 15 мин · старше 10 мин");
            return;
        }
        if (shotsBusy) return;
        shotsBusy = true;
        new Thread(() -> {
            long[] st = ZimShots.scan();
            long[] au = ZimShots.scanAuto();
            runOnUiThread(() -> {
                shotsBusy = false;
                if (isFinishing() || tvShotsState == null) return;
                tvShotsState.setText(st[0] == 0 ? "нет .png" : (st[0] + " шт · " + fmt(st[1])));
                tvShotsState.setTextColor(ContextCompat.getColor(this, st[0] == 0 ? R.color.text_dim : R.color.accent));
                if (tvShotsAuto != null) {
                    tvShotsAuto.setText(ZimShots.autoOn(this)
                            ? "вкл · раз в 15 мин · под нож сейчас " + au[0] + " шт"
                            : "выкл · раз в 15 мин · старше 10 мин");
                }
            });
        }, "shots-scan").start();
    }

    private void cleanShotsNow() {
        if (!hasAllFiles()) {
            Toast.makeText(this, "Сначала дай доступ ко всем файлам", Toast.LENGTH_LONG).show();
            openAllFiles();
            return;
        }
        new Thread(() -> {
            long[] st = ZimShots.scan();
            runOnUiThread(() -> {
                if (isFinishing()) return;
                if (st[0] == 0) {
                    Toast.makeText(this, "Скринов нет — чистить нечего", Toast.LENGTH_SHORT).show();
                    return;
                }
                new AlertDialog.Builder(this)
                        .setTitle("Очистить скрины?")
                        .setMessage("Удалю " + st[0] + " скриншотов (" + fmt(st[1]) + ") — из корня хранилища и папок Screenshot.\n\n"
                                + "Фото, загрузки, документы и папки не трогаю.")
                        .setPositiveButton("Удалить", (d, w) -> doCleanShots())
                        .setNegativeButton("Отмена", null)
                        .show();
            });
        }, "shots-scan").start();
    }

    private void doCleanShots() {
        new Thread(() -> {
            long[] r = ZimShots.clear(this, false);
            runOnUiThread(() -> {
                if (isFinishing()) return;
                String msg = "Удалено " + r[0] + " скринов · " + fmt(r[2]);
                if (r[1] > 0) msg += " · " + r[1] + " не удалилось";
                Toast.makeText(this, msg, Toast.LENGTH_LONG).show();
                renderShots();
            });
        }, "shots-clean").start();
    }

    private void openAllFiles() {
        try {
            Intent i = new Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION);
            i.setData(Uri.parse("package:" + getPackageName()));
            startActivity(i);
        } catch (Throwable t) {
            try { startActivity(new Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)); } catch (Throwable ignored) { }
        }
    }

    private static String fmt(long b) {
        if (b < 1024) return b + " Б";
        if (b < 1048576) return (b / 1024) + " КБ";
        if (b < 1073741824L) return String.format(Locale.ROOT, "%.1f МБ", b / 1048576.0);
        return String.format(Locale.ROOT, "%.2f ГБ", b / 1073741824.0);
    }

    private void copy(String s) {
        ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm == null) return;
        cm.setPrimaryClip(ClipData.newPlainText("adb", s));
        Toast.makeText(this, "Команда скопирована", Toast.LENGTH_SHORT).show();
    }

    private void render() {
        boolean perm = Adb.hasPermission(this);
        boolean on = Adb.isOn(this);
        boolean wifi = Adb.hasWifi(this);

        internal = true;
        sw.setChecked(on);
        internal = false;
        sw.setEnabled(perm);
        sw.setAlpha(perm ? 1f : 0.4f);

        if (!wifi) {
            tvState.setText(on ? "Включена, но Wi-Fi выключен" : "Выключена · Wi-Fi выключен");
            tvState.setTextColor(ContextCompat.getColor(this, R.color.text_dim));
        } else if (on) {
            tvState.setText("Включена");
            tvState.setTextColor(ContextCompat.getColor(this, R.color.accent));
        } else {
            tvState.setText("Выключена");
            tvState.setTextColor(ContextCompat.getColor(this, R.color.danger));
        }

        cardPerm.setVisibility(perm ? View.GONE : View.VISIBLE);
        tvPermState.setText(perm ? "выдано" : "нет доступа");
        tvPermState.setTextColor(ContextCompat.getColor(this, perm ? R.color.accent : R.color.danger));

        if (perm != lastPerm) {
            lastPerm = perm;
            AdbWidget.push(this);
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        lastPerm = Adb.hasPermission(this);
        View btn = findViewById(R.id.btnSysUi);
        if (btn != null && !busy) btn.setEnabled(true);
        render();
        renderShots();
        h.removeCallbacks(tick);
        h.postDelayed(tick, 1500);
    }

    @Override
    protected void onPause() {
        super.onPause();
        h.removeCallbacks(tick);
    }
}
