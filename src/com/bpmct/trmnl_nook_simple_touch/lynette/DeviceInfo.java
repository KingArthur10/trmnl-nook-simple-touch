package com.bpmct.trmnl_nook_simple_touch.lynette;

import java.io.BufferedReader;
import java.io.FileReader;
import java.util.LinkedHashMap;
import java.util.Map;

import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.net.wifi.WifiInfo;
import android.net.wifi.WifiManager;
import android.os.BatteryManager;
import android.os.SystemClock;

/** The check-in's telemetry headers: battery, signal, timings. The server keeps them to estimate battery life. */
final class DeviceInfo {
    /** The NOOK's fuel gauge (bq27510); current in µA, negative while discharging on most kernels. */
    private static final String[] CURRENT_FILES = {
            "/sys/class/power_supply/bq27510-0/current_now",
            "/sys/class/power_supply/battery/current_now",
    };

    static Map<String, String> headers(Context c, String wakeReason, long wifiMs, String screen, String version) {
        Map<String, String> h = new LinkedHashMap<String, String>();
        try {
            Intent b = c.registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
            if (b != null) {
                int level = b.getIntExtra(BatteryManager.EXTRA_LEVEL, -1);
                int scale = b.getIntExtra(BatteryManager.EXTRA_SCALE, -1);
                if (level >= 0 && scale > 0) h.put("X-Battery-Percent", String.valueOf(Math.round(level * 100f / scale)));
                int mv = b.getIntExtra(BatteryManager.EXTRA_VOLTAGE, -1);
                if (mv > 0) h.put("X-Battery-mV", String.valueOf(mv));
                int temp = b.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Integer.MIN_VALUE);
                if (temp != Integer.MIN_VALUE) h.put("X-Battery-Temp", String.valueOf(temp / 10f));
                int status = b.getIntExtra(BatteryManager.EXTRA_STATUS, -1);
                int plugged = b.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0);
                boolean charging = plugged != 0 || status == BatteryManager.BATTERY_STATUS_CHARGING;
                h.put("X-Charging", charging ? "1" : "0");
            }
        } catch (Throwable t) { /* leave battery out */ }
        Integer ma = currentMa();
        if (ma != null) h.put("X-Battery-mA", String.valueOf(ma));
        try {
            WifiManager wm = (WifiManager) c.getSystemService(Context.WIFI_SERVICE);
            WifiInfo wi = wm == null ? null : wm.getConnectionInfo();
            if (wi != null && wi.getRssi() < 0 && wi.getRssi() > -127) h.put("X-RSSI", String.valueOf(wi.getRssi()));
        } catch (Throwable t) { /* leave it out */ }
        h.put("X-Wake-Reason", wakeReason);
        if (wifiMs >= 0) h.put("X-Wifi-ms", String.valueOf(wifiMs));
        long lastFetch = LynettePrefs.lastFetchMs(c);
        if (lastFetch >= 0) h.put("X-Fetch-ms", String.valueOf(lastFetch));
        h.put("X-Uptime-s", String.valueOf(SystemClock.elapsedRealtime() / 1000L));
        h.put("X-App-Version", version);
        if (screen != null) h.put("X-Screen", screen);
        h.put("X-Presses", String.valueOf(LynettePrefs.presses(c)));
        java.util.List<String> ticks = LynettePrefs.pendingTasks(c);
        if (!ticks.isEmpty()) {
            StringBuilder b = new StringBuilder();
            for (int i = 0; i < ticks.size(); i++) b.append(i > 0 ? "," : "").append(ticks.get(i));
            h.put("X-Tasks-Done", b.toString());
        }
        return h;
    }

    private static Integer currentMa() {
        for (int i = 0; i < CURRENT_FILES.length; i++) {
            BufferedReader r = null;
            try {
                r = new BufferedReader(new FileReader(CURRENT_FILES[i]), 64);
                long v = Long.parseLong(r.readLine().trim());
                if (Math.abs(v) > 20000) v = v / 1000;   // µA on this kernel; some report mA
                return Integer.valueOf((int) v);
            } catch (Throwable t) {
                // try the next
            } finally {
                if (r != null) try { r.close(); } catch (Throwable t) { /* ignore */ }
            }
        }
        return null;
    }
}
