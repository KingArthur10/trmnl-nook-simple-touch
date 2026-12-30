package com.bpmct.trmnl_nook_simple_touch.lynette;

import android.content.ComponentName;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;

/** Lynette's own settings and state, kept apart from the TRMNL app's prefs. */
final class LynettePrefs {
    private static final String FILE = "lynette";
    static final String HOME_ALIAS = "com.bpmct.trmnl_nook_simple_touch.lynette.LynetteHome";
    static final int DEFAULT_SCREEN_TIMEOUT_MS = 120000;
    static final int MIN_SANE_SCREEN_TIMEOUT_MS = 5000;

    private static SharedPreferences p(Context c) {
        return c.getSharedPreferences(FILE, Context.MODE_PRIVATE);
    }

    static String server(Context c) { return p(c).getString("server", ""); }
    static String token(Context c) { return p(c).getString("token", ""); }

    static boolean configured(Context c) {
        return server(c).length() > 0 && token(c).length() > 0;
    }

    static void setCredentials(Context c, String server, String token) {
        String s = server.trim();
        while (s.endsWith("/")) s = s.substring(0, s.length() - 1);
        p(c).edit().putString("server", s).putString("token", token.trim()).commit();
    }

    /** Base for API paths: http://host:8099/api/v1/ */
    static String apiBase(Context c) { return server(c) + "/api/v1/"; }

    static String bundleJson(Context c) { return p(c).getString("bundle", null); }

    static void saveBundle(Context c, String json, long fetchMs) {
        p(c).edit().putString("bundle", json).putLong("last_ok", System.currentTimeMillis())
                .putInt("failures", 0).putLong("last_fetch_ms", fetchMs).putInt("presses", 0).commit();
    }

    static long lastOk(Context c) { return p(c).getLong("last_ok", 0); }
    static long lastFetchMs(Context c) { return p(c).getLong("last_fetch_ms", -1); }
    static int failures(Context c) { return p(c).getInt("failures", 0); }

    static void addFailure(Context c) {
        p(c).edit().putInt("failures", failures(c) + 1).commit();
    }

    /** Task rows ticked on this Nook that the server hasn't taken yet ("task:<list>:<uid>"), in tap order. */
    static java.util.List<String> pendingTasks(Context c) {
        java.util.List<String> out = new java.util.ArrayList<String>();
        String v = p(c).getString("pending_tasks", "");
        String[] parts = v.split("\n");
        for (int i = 0; i < parts.length; i++) if (parts[i].length() > 0) out.add(parts[i]);
        return out;
    }

    static void setPendingTasks(Context c, java.util.List<String> tasks) {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < tasks.size(); i++) b.append(i > 0 ? "\n" : "").append(tasks.get(i));
        p(c).edit().putString("pending_tasks", b.toString()).commit();
    }

    static int presses(Context c) { return p(c).getInt("presses", 0); }

    static void addPress(Context c) {
        p(c).edit().putInt("presses", presses(c) + 1).commit();
    }

    /** Leave Wi-Fi on between check-ins (for adb over Wi-Fi while developing; costs battery). */
    static boolean keepWifiOn(Context c) { return p(c).getBoolean("keep_wifi_on", false); }
    static void setKeepWifiOn(Context c, boolean v) { p(c).edit().putBoolean("keep_wifi_on", v).commit(); }

    /** Make the NOOK screensaver our dashboard (B&N's screensaver_dir setting). On unless turned off. */
    static boolean manageScreensaver(Context c) { return p(c).getBoolean("manage_screensaver", true); }
    static void setManageScreensaver(Context c, boolean v) { p(c).edit().putBoolean("manage_screensaver", v).commit(); }

    // --- the user's screen timeout, which the sleep trick borrows -----------------------------------
    static int savedScreenTimeout(Context c) {
        return p(c).getInt("screen_timeout", DEFAULT_SCREEN_TIMEOUT_MS);
    }

    /** Remember the user's timeout; a value at or below 5 s is our own leftover, so restore instead. */
    static void captureScreenTimeout(Context c) {
        try {
            int cur = android.provider.Settings.System.getInt(c.getContentResolver(),
                    android.provider.Settings.System.SCREEN_OFF_TIMEOUT, DEFAULT_SCREEN_TIMEOUT_MS);
            if (cur > MIN_SANE_SCREEN_TIMEOUT_MS) {
                p(c).edit().putInt("screen_timeout", cur).commit();
            } else {
                restoreScreenTimeout(c);
            }
        } catch (Throwable t) { /* keep going */ }
    }

    static void restoreScreenTimeout(Context c) {
        int v = savedScreenTimeout(c);
        if (v <= MIN_SANE_SCREEN_TIMEOUT_MS) v = DEFAULT_SCREEN_TIMEOUT_MS;
        try {
            android.provider.Settings.System.putInt(c.getContentResolver(),
                    android.provider.Settings.System.SCREEN_OFF_TIMEOUT, v);
        } catch (Throwable t) { /* keep going */ }
    }

    // --- "use as home screen": an activity-alias that's off unless asked for ------------------------
    static boolean isHome(Context c) {
        int s = c.getPackageManager().getComponentEnabledSetting(new ComponentName(c.getPackageName(), HOME_ALIAS));
        return s == PackageManager.COMPONENT_ENABLED_STATE_ENABLED;
    }

    static void setHome(Context c, boolean on) {
        c.getPackageManager().setComponentEnabledSetting(new ComponentName(c.getPackageName(), HOME_ALIAS),
                on ? PackageManager.COMPONENT_ENABLED_STATE_ENABLED : PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                PackageManager.DONT_KILL_APP);
    }
}
