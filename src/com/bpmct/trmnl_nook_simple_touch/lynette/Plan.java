package com.bpmct.trmnl_nook_simple_touch.lynette;

import java.util.ArrayList;
import java.util.List;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * A Lynette bundle: the screens, their tap zones and the Nook's schedule, as the server sent them.
 *
 * The schedule is computed here too, so the Nook keeps to it when a check-in fails. Times are worked out
 * in the server's local time (utc_offset_min from the bundle), never the Nook's own time zone setting;
 * the same rules as the server's schedule.py.
 */
final class Plan {
    static final long MIN = 60L * 1000L;
    static final long DAY = 24L * 60L * MIN;

    static final class Zone {
        int x, y, w, h;
        String action;
        // task rows: what to draw when tapped, native px. Box x,y,w,h; check x1,y1..x3,y3; strike x1,y1,x2,y2
        int[] tickBox, tickCheck, tickStrike;

        boolean contains(int px, int py) {
            return px >= x && px < x + w && py >= y && py < y + h;
        }
    }

    static final class Screen {
        String id, title, role, image, sha;
        Zone[] zones = new Zone[0];
    }

    final List<Screen> screens = new ArrayList<Screen>();
    Screen night;
    String defaultId;
    String generated;
    int intervalMin = 60;
    int idleSeconds = 120;
    boolean sleepEnabled = true;
    int sleepStartMin = 60;   // minutes after midnight
    int sleepEndMin = 300;
    boolean paused;
    int utcOffsetMin;
    String orientation = "landscape_n_left";
    /** Task ticks the server took at this check-in: the Nook can forget them. */
    final List<String> tasksAck = new ArrayList<String>();

    static Plan parse(String json) throws JSONException {
        JSONObject o = new JSONObject(json);
        Plan p = new Plan();
        JSONArray arr = o.getJSONArray("screens");
        for (int i = 0; i < arr.length(); i++) p.screens.add(screen(arr.getJSONObject(i)));
        if (!o.isNull("night")) p.night = screen(o.getJSONObject("night"));
        p.defaultId = o.optString("default", null);
        p.generated = o.optString("generated", "");
        JSONObject s = o.getJSONObject("settings");
        p.intervalMin = Math.max(5, s.optInt("wake_interval_min", 60));
        p.idleSeconds = Math.max(15, s.optInt("idle_timeout_s", 120));
        p.sleepEnabled = s.optBoolean("sleep_enabled", true);
        p.sleepStartMin = hhmm(s.optString("sleep_start", "01:00"), 60);
        p.sleepEndMin = hhmm(s.optString("sleep_end", "05:00"), 300);
        p.paused = s.optBoolean("paused", false);
        p.utcOffsetMin = s.optInt("utc_offset_min", 0);
        p.orientation = s.optString("orientation", "landscape_n_left");
        JSONArray ack = o.optJSONArray("tasks_ack");
        if (ack != null) for (int i = 0; i < ack.length(); i++) p.tasksAck.add(ack.getString(i));
        if (p.screens.isEmpty()) throw new JSONException("bundle has no screens");
        return p;
    }

    private static Screen screen(JSONObject o) throws JSONException {
        Screen s = new Screen();
        s.id = o.getString("id");
        s.title = o.optString("title", s.id);
        s.role = o.optString("role", "normal");
        s.image = o.getString("image");
        s.sha = o.getString("sha256");
        JSONArray t = o.optJSONArray("touch");
        if (t != null) {
            s.zones = new Zone[t.length()];
            for (int i = 0; i < t.length(); i++) {
                JSONObject z = t.getJSONObject(i);
                Zone zone = new Zone();
                zone.x = z.getInt("x");
                zone.y = z.getInt("y");
                zone.w = z.getInt("w");
                zone.h = z.getInt("h");
                zone.action = z.getString("action");
                JSONObject tk = z.optJSONObject("tick");
                if (tk != null) {
                    zone.tickBox = ints(tk.getJSONArray("box"), 4);
                    zone.tickCheck = ints(tk.getJSONArray("check"), 6);
                    zone.tickStrike = ints(tk.getJSONArray("strike"), 4);
                }
                s.zones[i] = zone;
            }
        }
        return s;
    }

    private static int[] ints(JSONArray a, int n) throws JSONException {
        if (a.length() != n) throw new JSONException("expected " + n + " numbers");
        int[] out = new int[n];
        for (int i = 0; i < n; i++) out[i] = a.getInt(i);
        return out;
    }

    private static int hhmm(String v, int dflt) {
        try {
            int c = v.indexOf(':');
            return Integer.parseInt(v.substring(0, c)) * 60 + Integer.parseInt(v.substring(c + 1, c + 3));
        } catch (Exception e) {
            return dflt;
        }
    }

    /** What the page buttons step through. During sleep hours the night screen comes first. */
    List<Screen> cycle(long nowMs) {
        List<Screen> out = new ArrayList<Screen>();
        if (night != null && inSleep(nowMs)) out.add(night);
        out.addAll(screens);
        return out;
    }

    Screen byId(String id) {
        for (Screen s : screens) if (s.id.equals(id)) return s;
        if (night != null && night.id.equals(id)) return night;
        return null;
    }

    // --- schedule, in the server's local time --------------------------------------------------------
    private long local(long utcMs) {
        return utcMs + utcOffsetMin * MIN;
    }

    private long utc(long localMs) {
        return localMs - utcOffsetMin * MIN;
    }

    private static long midnight(long localMs) {
        return localMs - ((localMs % DAY) + DAY) % DAY;
    }

    private boolean sleepActive() {
        return sleepEnabled && sleepStartMin != sleepEndMin;
    }

    private boolean inSleepLocal(long localMs) {
        if (!sleepActive()) return false;
        int m = (int) ((localMs - midnight(localMs)) / MIN);
        int a = sleepStartMin, b = sleepEndMin;
        return a < b ? (m >= a && m < b) : (m >= a || m < b);
    }

    boolean inSleep(long nowMs) {
        return inSleepLocal(local(nowMs));
    }

    /** Next scheduled check-in: the next multiple of the interval after midnight, outside sleep hours. -1 if paused. */
    long nextWake(long nowMs) {
        if (paused) return -1;
        long l = local(nowMs);
        long mid = midnight(l);
        long step = intervalMin * MIN;
        long cand = mid + ((l - mid) / step + 1) * step;
        if (inSleepLocal(cand)) {
            long end = midnight(cand) + sleepEndMin * MIN;
            if (end <= cand) end += DAY;
            cand = end;
        }
        return utc(cand);
    }

    /** When the night screen should go up: the next start of sleep hours. -1 if there are none. */
    long nextSleepStart(long nowMs) {
        if (!sleepActive() || night == null) return -1;
        long l = local(nowMs);
        long cand = midnight(l) + sleepStartMin * MIN;
        if (cand <= l) cand += DAY;
        return utc(cand);
    }

    /** Degrees counter-clockwise the server turned its picture to fit the panel (canvas.py ORIENTATIONS). */
    int rotation() {
        if ("portrait".equals(orientation)) return 0;
        if ("portrait_flipped".equals(orientation)) return 180;
        if ("landscape_n_right".equals(orientation)) return 270;
        return 90;
    }

    /** Whether the two page keys at the top of the Nook (held upright, n at the bottom) turn forward. Forward
     *  is to the right in landscape and down in portrait, as the Nook hangs: with n on the left the top keys
     *  are on the right; upside down they're at the bottom. */
    boolean topKeysForward() {
        return "landscape_n_left".equals(orientation) || "portrait_flipped".equals(orientation);
    }
}
