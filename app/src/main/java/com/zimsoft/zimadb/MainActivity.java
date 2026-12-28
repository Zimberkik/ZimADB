package com.zimsoft.zimadb;

import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.view.View;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.ContextCompat;

import com.google.android.material.materialswitch.MaterialSwitch;

public class MainActivity extends AppCompatActivity {

    private MaterialSwitch sw;
    private TextView tvState;
    private TextView tvPermState;
    private TextView tvPermHint;
    private View cardPerm;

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
        h.removeCallbacks(tick);
        h.postDelayed(tick, 1500);
    }

    @Override
    protected void onPause() {
        super.onPause();
        h.removeCallbacks(tick);
    }
}
