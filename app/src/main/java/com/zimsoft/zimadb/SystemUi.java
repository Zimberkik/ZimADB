package com.zimsoft.zimadb;

import android.content.Context;
import android.util.Log;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.util.concurrent.TimeUnit;

/**
 * Перезапуск SystemUI (шторка, статус-бар, панель навигации).
 *
 * Три пути, по порядку:
 *   1) локальный adb-канал — приложение коннектится к adbd на 127.0.0.1 и выполняет
 *      команду от uid shell (2000). ПК не нужен, root не нужен. Первый раз система
 *      спросит «Разрешить отладку?» — один тап.
 *   2) su — если на телефоне когда-нибудь появится root.
 *   3) прямой вызов am — сработает только если апп получит FORCE_STOP_PACKAGES.
 *
 * Команда ровно та же, что с ПК: `am crash com.android.systemui`.
 * `am force-stop` для SystemUI использовать нельзя — стирает обои.
 */
public final class SystemUi {

    public static final String CRASH_CMD = "am crash com.android.systemui";

    public static final class Result {
        public final boolean ok;
        public final String how;
        public final String out;

        Result(boolean ok, String how, String out) {
            this.ok = ok;
            this.how = how;
            this.out = out == null ? "" : out;
        }

        public String text() {
            return out.isEmpty() ? how : how + ": " + out;
        }
    }

    private SystemUi() {
    }

    public static Result restart(Context c) {
        Result adb = viaAdb(c);
        if (adb.ok) return adb;
        if (AdbClient.isAborted()) return new Result(false, "отменено", "отменено");

        Result root = tryCmd(new String[]{"su", "-c", CRASH_CMD}, "root");
        if (root.ok) return root;

        Result plain = tryCmd(new String[]{"sh", "-c", CRASH_CMD}, "app");
        if (plain.ok) return plain;

        String why = adb.out.isEmpty() ? plain.out : adb.out;
        return new Result(false, "нет прав", why);
    }

    private static Result viaAdb(Context c) {
        try {
            String out = AdbClient.exec(c.getFilesDir(), CRASH_CMD);
            AdbClient.markTrusted(c);
            String low = out.toLowerCase();
            boolean bad = low.contains("exception") || low.contains("denied")
                    || low.contains("error") || low.contains("not found");
            Log.i("ZimADB", "sysui[adb]: " + (out.isEmpty() ? "(пусто, значит прошло)" : out.replace('\n', '|')));
            return new Result(!bad, "adb", out);
        } catch (Throwable t) {
            Log.i("ZimADB", "sysui[adb]: " + t);
            return new Result(false, "adb", String.valueOf(t.getMessage()));
        }
    }

    /** Просто прогнать команду через adb-канал (диагностика). */
    public static Result shell(Context c, String command) {
        try {
            String out = AdbClient.exec(c.getFilesDir(), command);
            Log.i("ZimADB", "shell[" + command + "]: " + out.replace('\n', '|'));
            return new Result(true, "adb", out);
        } catch (Throwable t) {
            Log.i("ZimADB", "shell[" + command + "]: " + t);
            return new Result(false, "adb", String.valueOf(t.getMessage()));
        }
    }

    private static Result tryCmd(String[] cmd, String how) {
        try {
            ProcessBuilder pb = new ProcessBuilder(cmd);
            pb.redirectErrorStream(true);
            Process p = pb.start();
            StringBuilder sb = new StringBuilder();
            try (BufferedReader br = new BufferedReader(new InputStreamReader(p.getInputStream()))) {
                String line;
                while ((line = br.readLine()) != null) sb.append(line).append('\n');
            }
            boolean done = p.waitFor(6, TimeUnit.SECONDS);
            int code = done ? p.exitValue() : -1;
            String out = sb.toString().trim();
            String low = out.toLowerCase();
            boolean denied = low.contains("permission") || low.contains("denied")
                    || low.contains("not allowed") || low.contains("operation not permitted")
                    || low.contains("no such file");
            boolean ok = done && code == 0 && !denied;
            Log.i("ZimADB", "sysui[" + how + "]: code=" + code + " out=" + out.replace('\n', '|'));
            return new Result(ok, how, out);
        } catch (Throwable t) {
            Log.i("ZimADB", "sysui[" + how + "]: " + t);
            return new Result(false, how, String.valueOf(t.getMessage()));
        }
    }
}
