package app.revanced.extension.gamehub.privacy;

import android.app.Application;
import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;
import android.util.Log;

import java.io.FileInputStream;
import java.security.SecureRandom;

/**
 * Seeds privacy-friendly defaults into GameHub's default preference file
 * ({@code <package>_preferences}) at the very start of {@code AndroidApp.onCreate},
 * before {@code Ltf2;->e()} starts Firebase/Mob and before any screen reads them.
 * GameHub 7.0 keys (telemetry audit N5/N6/N13, TELEMETRY_700.md §3.6–3.7):
 *
 * <ul>
 * <li>{@code privacy_product_experience_improvement} = false — the "product
 *     experience improvement" switch defaults to TRUE in code and gates the host
 *     BI + Firebase facade, the Firebase relay provider and the PC Engine plugin's
 *     own BI/Firebase events (the plugin reads this file directly).</li>
 * <li>{@code persistent_device_id} = 16 random hex chars — otherwise GameHub stores
 *     {@code Settings.Secure.ANDROID_ID} here once the agreement is accepted and
 *     sends it with every event and in the {@code clientparams} header (host
 *     {@code Lzna;->a()}, PC plugin {@code xjp/w82.a()} read this pref first).</li>
 * <li>{@code debug_steam_network_acceleration_enabled} = false — the Steam
 *     "network acceleration" (default on) routes Steam web traffic through rules
 *     and a TLS proxy fetched from api-*-gamehub.xiaoji.com. Turned OFF rather
 *     than pointed at loopback: a non-https endpoint makes the plugin fall back to
 *     XiaoJi's.</li>
 * </ul>
 *
 * Plus, in prefs {@code xj_server_environment}: {@code server_environment} =
 * "online" (guards host and PC Engine plugin against the TEST-server fallback).
 *
 * Each value is written ONLY when absent, so a user who turns a switch back on in
 * GameHub's settings keeps that choice, and an existing device id is kept. Runs in
 * the main process only: SharedPreferences are not multi-process safe, and the
 * plugin processes start after the main process has written the file.
 */
public final class BhPrivacyDefaults {
    private static final String TAG = "BhPrivacy";

    static final String KEY_PRODUCT_EXPERIENCE = "privacy_product_experience_improvement";
    static final String KEY_DEVICE_ID = "persistent_device_id";
    static final String KEY_STEAM_ACCELERATION = "debug_steam_network_acceleration_enabled";
    static final String ENV_PREFS = "xj_server_environment";
    static final String KEY_SERVER_ENV = "server_environment";
    static final String ENV_ONLINE = "online";

    private BhPrivacyDefaults() {}

    public static void apply(Context app) {
        try {
            if (app == null || !isMainProcess(app)) return;
            SharedPreferences sp = app.getSharedPreferences(app.getPackageName() + "_preferences",
                    Context.MODE_PRIVATE);
            SharedPreferences.Editor ed = null;
            if (!sp.contains(KEY_PRODUCT_EXPERIENCE)) {
                ed = sp.edit();
                ed.putBoolean(KEY_PRODUCT_EXPERIENCE, false);
            }
            String id = sp.getString(KEY_DEVICE_ID, null);
            if (id == null || id.trim().isEmpty()) {
                if (ed == null) ed = sp.edit();
                ed.putString(KEY_DEVICE_ID, randomHex(16));
            }
            if (!sp.contains(KEY_STEAM_ACCELERATION)) {
                if (ed == null) ed = sp.edit();
                ed.putBoolean(KEY_STEAM_ACCELERATION, false);
            }
            if (ed != null && ed.commit()) Log.i(TAG, "privacy defaults seeded");

            // Server environment guard (GameHub 7.0): host Lav0; and the PC Engine
            // plugin (xjp/ae) both use a saved `server_environment` from prefs
            // `xj_server_environment` before any other rule; without one the plugin
            // falls back to "debuggable ? Test : Online", and Test = XiaoJi's
            // dev2-gamehub-api servers (401). Pin Online (env enum name "online",
            // matched case-insensitively) — it is also the env whose hosts the
            // "Redirect catalog API" patch points at the BannerHub Worker.
            SharedPreferences envSp = app.getSharedPreferences(ENV_PREFS, Context.MODE_PRIVATE);
            String env = envSp.getString(KEY_SERVER_ENV, null);
            if (env == null || env.trim().isEmpty()) {
                if (envSp.edit().putString(KEY_SERVER_ENV, ENV_ONLINE).commit()) {
                    Log.i(TAG, "server_environment pinned to " + ENV_ONLINE);
                }
            }
        } catch (Throwable t) {
            Log.w(TAG, "privacy defaults failed", t);
        }
    }

    private static String randomHex(int len) {
        byte[] b = new byte[(len + 1) / 2];
        new SecureRandom().nextBytes(b);
        StringBuilder sb = new StringBuilder(len);
        for (byte x : b) sb.append(String.format("%02x", x & 0xff));
        return sb.substring(0, len);
    }

    private static boolean isMainProcess(Context app) {
        String name = null;
        if (Build.VERSION.SDK_INT >= 28) {
            name = Application.getProcessName();
        } else {
            try (FileInputStream in = new FileInputStream("/proc/self/cmdline")) {
                byte[] buf = new byte[256];
                int n = in.read(buf);
                int end = 0;
                while (end < n && buf[end] != 0) end++;
                name = new String(buf, 0, end);
            } catch (Throwable ignored) { }
        }
        return name == null || name.equals(app.getPackageName());
    }
}
