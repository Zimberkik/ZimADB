package com.zimsoft.zimadb;

import android.content.Context;
import android.util.Base64;
import android.util.Log;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.math.BigInteger;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.PrivateKey;
import java.security.Signature;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.X509EncodedKeySpec;

import javax.crypto.Cipher;

/**
 * Мини-adb-клиент внутри приложения.
 *
 * На телефоне включён `service.adb.tcp.port=5555`, то есть adbd слушает TCP.
 * Приложение подключается к 127.0.0.1:5555 обычным adb-протоколом и получает
 * настоящий shell (uid 2000) — ровно те же права, что у `adb shell` с ПК.
 *
 * Первый раз система спросит «Разрешить отладку по USB?» с отпечатком ключа:
 * после «Разрешить» ключ сохраняется в adb_keys, и дальше всё молча.
 *
 * Ничего не требует от root. Используется для перезапуска SystemUI
 * (`am crash com.android.systemui`), но годится для любой shell-команды.
 */
public final class AdbClient {

    private static final String TAG = "ZimADB";

    private static final int CNXN = 0x4e584e43;
    private static final int AUTH = 0x48545541;
    private static final int OPEN = 0x4e45504f;
    private static final int OKAY = 0x59414b4f;
    private static final int WRTE = 0x45545257;
    private static final int CLSE = 0x45534c43;
    private static final int STLS = 0x534c5453;
    private static final int A_VERSION = 0x01000000;

    private static final int PORT = 5555;
    private static final String HOST = "127.0.0.1";
    private static final String PREFS = "zimadb";

    /** текущее соединение и флаг отмены — чтобы кнопка могла прервать ожидание */
    private static volatile Socket active;
    private static volatile boolean aborted;

    public static void abort() {
        aborted = true;
        Socket s = active;
        active = null;
        if (s != null) {
            try {
                s.close();
            } catch (IOException ignored) {
            }
        }
    }

    public static boolean isAborted() {
        return aborted;
    }

    /** забрать и сбросить флаг отмены */
    public static boolean consumeAbort() {
        boolean a = aborted;
        aborted = false;
        return a;
    }

    /** Ключ уже принят телефоном (окно «Разрешить» больше не появится). */
    public static boolean isTrusted(Context c) {
        return c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean("adb_trusted", false);
    }

    public static void markTrusted(Context c) {
        c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean("adb_trusted", true).apply();
    }

    public static void markUntrusted(Context c) {
        c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean("adb_trusted", false).apply();
    }

    private AdbClient() {
    }

    /** Порт, на котором слушает adbd (берём из настройки прошивки, иначе 5555). */
    public static int port() {
        try {
            Process p = new ProcessBuilder("getprop", "service.adb.tcp.port").redirectErrorStream(true).start();
            java.io.BufferedReader br = new java.io.BufferedReader(
                    new java.io.InputStreamReader(p.getInputStream()));
            String line = br.readLine();
            br.close();
            if (line != null) {
                line = line.trim();
                if (!line.isEmpty()) return Integer.parseInt(line);
            }
        } catch (Throwable ignored) {
        }
        return PORT;
    }

    /**
     * Выполнить shell-команду через локальный adbd.
     *
     * @return вывод команды; если канал недоступен — бросает IOException,
     *         по тексту которого видно, ждём ли мы разрешения пользователя.
     */
    public static String exec(File keyDir, String command) throws Exception {
        aborted = false;
        Socket s = connect(keyDir);
        active = s;
        try {
            OutputStream os = s.getOutputStream();
            InputStream is = s.getInputStream();
            s.setSoTimeout(20000);

            write(os, OPEN, 1, 0, ("shell:" + command + "\0").getBytes(StandardCharsets.UTF_8));

            ByteArrayOutputStream out = new ByteArrayOutputStream();
            while (true) {
                ByteBuffer h = ByteBuffer.wrap(readFully(is, 24)).order(ByteOrder.LITTLE_ENDIAN);
                int cmd = h.getInt();
                int a0 = h.getInt();
                int a1 = h.getInt();
                int len = h.getInt();
                h.getInt();
                int magic = h.getInt();
                if (magic != (cmd ^ 0xffffffff)) throw new IOException("битый заголовок adb");
                byte[] data = len > 0 ? readFully(is, len) : new byte[0];

                if (cmd == OKAY) {
                    // поток открыт
                } else if (cmd == WRTE) {
                    out.write(data);
                    write(os, OKAY, a0, a1, null);
                } else if (cmd == CLSE) {
                    write(os, CLSE, a0, a1, null);
                    break;
                }
            }
            return out.toString("UTF-8");
        } finally {
            if (active == s) active = null;
            try {
                s.close();
            } catch (IOException ignored) {
            }
        }
    }

    /** Подключиться и пройти авторизацию. */
    private static Socket connect(File keyDir) throws Exception {
        KeyPair kp = loadOrCreateKey(keyDir);
        Socket s = new Socket();
        s.connect(new InetSocketAddress(HOST, port()), 4000);
        s.setSoTimeout(30000);

        OutputStream os = s.getOutputStream();
        InputStream is = s.getInputStream();

        write(os, CNXN, A_VERSION, 4096, "host::\0".getBytes(StandardCharsets.UTF_8));

        int tokens = 0;
        boolean keySent = false;
        int signsAfterKey = 0;

        try {
        while (true) {
            ByteBuffer h = ByteBuffer.wrap(readFully(is, 24)).order(ByteOrder.LITTLE_ENDIAN);
            int cmd = h.getInt();
            int a0 = h.getInt();
            h.getInt();
            int len = h.getInt();
            h.getInt();
            int magic = h.getInt();
            if (magic != (cmd ^ 0xffffffff)) throw new IOException("битый заголовок adb");
            byte[] data = len > 0 ? readFully(is, len) : new byte[0];

            if (cmd == CNXN) {
                return s;
            }
            if (cmd == STLS) {
                throw new IOException("порт требует TLS — нужен не 5555, а порт беспроводной отладки");
            }
            if (cmd == AUTH) {
                if (a0 == 1) {              // TOKEN
                    tokens++;
                    if (keySent) {
                        // ключ уже отправлен и пользователь нажал «Разрешить»:
                        // adbd прислал новый токен — подписываем его, иначе окно будет висеть дальше
                        if (++signsAfterKey > 3) {
                            throw new IOException("ключ отклонён — нажми «Разрешить» в окне на телефоне");
                        }
                        write(os, AUTH, 2, 0, sign(kp.getPrivate(), data));
                    } else if (tokens == 1) {
                        // первая попытка: подписываем токен своим ключом
                        write(os, AUTH, 2, 0, sign(kp.getPrivate(), data));
                    } else {
                        // подпись не приняли — телефон ключа не знает, шлём публичный,
                        // система покажет окно «Разрешить отладку»
                        write(os, AUTH, 3, 0, pubkeyPayload(kp));
                        keySent = true;
                        s.setSoTimeout(90000);
                        Log.i(TAG, "adb: ждём подтверждения ключа на экране телефона");
                    }
                } else if (a0 == 3) {       // просят публичный ключ (на всякий случай)
                    write(os, AUTH, 3, 0, pubkeyPayload(kp));
                    keySent = true;
                    s.setSoTimeout(90000);
                    Log.i(TAG, "adb: ждём подтверждения ключа на экране телефона");
                } else {
                    throw new IOException("неизвестный AUTH " + a0);
                }
                continue;
            }
            throw new IOException("неожиданный пакет adb 0x" + Integer.toHexString(cmd));
        }
        } catch (SocketTimeoutException te) {
            if (aborted) throw new IOException("отменено");
            throw new IOException("телефон не ответил — подтверди окно «Разрешить отладку»");
        } catch (IOException io) {
            if (aborted) throw new IOException("отменено");
            if (keySent) {
                throw new IOException("окно «Разрешить отладку» закрыто — нажми кнопку ещё раз и тапни «Разрешить»");
            }
            throw io;
        }
    }

    // ---------------------------------------------------------------- ключи

    private static KeyPair loadOrCreateKey(File dir) throws Exception {
        File pub = new File(dir, "adb_pub.key");
        File priv = new File(dir, "adb_priv.key");
        if (pub.exists() && priv.exists()) {
            try {
                byte[] p1 = readAll(pub);
                byte[] p2 = readAll(priv);
                KeyFactory kf = KeyFactory.getInstance("RSA");
                return new KeyPair(kf.generatePublic(new X509EncodedKeySpec(p1)),
                        kf.generatePrivate(new PKCS8EncodedKeySpec(p2)));
            } catch (Throwable t) {
                Log.i(TAG, "adb: старый ключ не прочитался, делаю новый: " + t);
            }
        }
        KeyPairGenerator g = KeyPairGenerator.getInstance("RSA");
        g.initialize(2048);
        KeyPair kp = g.generateKeyPair();
        writeAll(pub, kp.getPublic().getEncoded());
        writeAll(priv, kp.getPrivate().getEncoded());
        return kp;
    }

    private static byte[] readAll(File f) throws IOException {
        byte[] raw = new byte[(int) f.length()];
        try (FileInputStream in = new FileInputStream(f)) {
            int off = 0;
            while (off < raw.length) {
                int r = in.read(raw, off, raw.length - off);
                if (r < 0) break;
                off += r;
            }
        }
        return Base64.decode(new String(raw, StandardCharsets.UTF_8).trim(), Base64.DEFAULT);
    }

    private static void writeAll(File f, byte[] data) throws IOException {
        try (FileOutputStream out = new FileOutputStream(f)) {
            out.write(Base64.encodeToString(data, Base64.NO_WRAP).getBytes(StandardCharsets.UTF_8));
        }
    }

    private static byte[] sign(PrivateKey key, byte[] token) throws Exception {
        Signature sg = Signature.getInstance("SHA1withRSA");
        sg.initSign(key);
        sg.update(token);
        return sg.sign();
    }

    /** Публичный ключ + комментарий, как ждёт adbd в пакете AUTH(3). */
    private static byte[] pubkeyPayload(KeyPair kp) {
        byte[] key = pubkeyBlob((RSAPublicKey) kp.getPublic());
        byte[] tail = " zimadb@android\0".getBytes(StandardCharsets.UTF_8);
        byte[] payload = new byte[key.length + tail.length];
        System.arraycopy(key, 0, payload, 0, key.length);
        System.arraycopy(tail, 0, payload, key.length, tail.length);
        return payload;
    }

    /** Тот самый android_pubkey (RSAPublicKey) в little-endian, как ждёт adbd. */
    private static byte[] pubkeyBlob(RSAPublicKey pub) {
        BigInteger n = pub.getModulus();
        BigInteger e = pub.getPublicExponent();
        byte[] nb = toFixedLE(n, 256);

        BigInteger two32 = BigInteger.ONE.shiftLeft(32);
        BigInteger inv = n.mod(two32).modInverse(two32);
        long n0inv = two32.subtract(inv).longValue();

        byte[] rr = toFixedLE(BigInteger.ONE.shiftLeft(4096).mod(n), 256);

        ByteBuffer b = ByteBuffer.allocate(4 + 4 + 256 + 256 + 4).order(ByteOrder.LITTLE_ENDIAN);
        b.putInt(64);
        b.putInt((int) n0inv);
        b.put(nb);
        b.put(rr);
        b.putInt(e.intValue());
        return b.array();
    }

    private static byte[] toFixedLE(BigInteger v, int size) {
        byte[] be = v.toByteArray();
        byte[] le = new byte[size];
        int n = Math.min(be.length, size);
        for (int i = 0; i < n; i++) le[i] = be[be.length - 1 - i];
        return le;
    }

    // ------------------------------------------------------------ транспорт

    private static void write(OutputStream os, int cmd, int a0, int a1, byte[] data) throws IOException {
        int len = data == null ? 0 : data.length;
        ByteBuffer b = ByteBuffer.allocate(24 + len).order(ByteOrder.LITTLE_ENDIAN);
        b.putInt(cmd);
        b.putInt(a0);
        b.putInt(a1);
        b.putInt(len);
        b.putInt(checksum(data, len));
        b.putInt(cmd ^ 0xffffffff);
        if (len > 0) b.put(data);
        os.write(b.array());
        os.flush();
    }

    private static int checksum(byte[] data, int len) {
        int s = 0;
        for (int i = 0; i < len; i++) s += data[i] & 0xFF;
        return s;
    }

    private static byte[] readFully(InputStream is, int n) throws IOException {
        byte[] b = new byte[n];
        int off = 0;
        while (off < n) {
            int r = is.read(b, off, n - off);
            if (r < 0) throw new IOException("adb закрыл соединение");
            off += r;
        }
        return b;
    }
}
