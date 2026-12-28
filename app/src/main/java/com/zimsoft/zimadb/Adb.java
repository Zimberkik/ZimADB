package com.zimsoft.zimadb;

import android.content.Context;
import android.content.pm.PackageManager;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.wifi.WifiManager;
import android.provider.Settings;

/**
 * Единственная точка работы с системной настройкой беспроводной отладки.
 * Android 11+ хранит её в Settings.Global.ADB_WIFI_ENABLED — ровно то же
 * значение, что переключает тумблер в Настройках → Отладка по Wi-Fi.
 */
public final class Adb {

    public static final String KEY_WIFI = "adb_wifi_enabled";
    /** имя разрешения, которое нельзя запросить из кода — только adb'шкой */
    public static final String PERM = "android.permission.WRITE_SECURE_SETTINGS";
    /** готовая команда для ПК */
    public static final String GRANT_CMD =
            "adb shell pm grant com.zimsoft.zimadb android.permission.WRITE_SECURE_SETTINGS";

    private Adb() {
    }

    public static boolean isOn(Context c) {
        try {
            return Settings.Global.getInt(c.getContentResolver(), KEY_WIFI, 0) == 1;
        } catch (Throwable t) {
            return false;
        }
    }

    public static boolean hasPermission(Context c) {
        return c.checkSelfPermission(PERM) == PackageManager.PERMISSION_GRANTED;
    }

    /** @return true, если система приняла новое значение */
    public static boolean set(Context c, boolean on) {
        try {
            return Settings.Global.putInt(c.getContentResolver(), KEY_WIFI, on ? 1 : 0);
        } catch (Throwable t) {
            return false;
        }
    }

    public static boolean toggle(Context c) {
        return set(c, !isOn(c));
    }

    /**
     * Есть ли Wi-Fi. Смотрим и радио, и реальные сети: при включённом VPN
     * (TUN) активной сетью числится VPN, поэтому одного activeNetwork мало.
     * Если проверить не удалось вообще (нет разрешений) — считаем, что Wi-Fi есть:
     * лучше недокрасть, чем наврать серым на рабочем Wi-Fi.
     */
    public static boolean hasWifi(Context c) {
        boolean known = false;
        try {
            ConnectivityManager cm = (ConnectivityManager) c.getSystemService(Context.CONNECTIVITY_SERVICE);
            if (cm != null) {
                known = true;
                for (Network n : cm.getAllNetworks()) {
                    NetworkCapabilities caps = cm.getNetworkCapabilities(n);
                    if (caps != null && caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) return true;
                }
            }
        } catch (Throwable ignored) {
        }
        try {
            WifiManager wm = (WifiManager) c.getApplicationContext().getSystemService(Context.WIFI_SERVICE);
            if (wm != null) {
                known = true;
                if (wm.isWifiEnabled()) return true;
            }
        } catch (Throwable ignored) {
        }
        return !known;
    }
}
