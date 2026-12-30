package com.bpmct.trmnl_nook_simple_touch.lynette;

import java.io.File;
import java.io.FileOutputStream;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.TimeZone;

import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.net.ConnectivityManager;
import android.net.NetworkInfo;
import android.net.wifi.WifiManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.SystemClock;
import android.util.Log;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.TextView;

/**
 * Lynette mode: shows the screens the Lynette server rendered, and keeps the Nook asleep the rest of the time.
 *
 * - Scheduled check-in (alarm): screen on, Wi-Fi on, fetch the bundle and any changed images, show the
 *   default screen, write it as the NOOK screensaver, Wi-Fi off, schedule the next alarms, sleep.
 * - Start of sleep hours (alarm): show the night screen and sleep again; no Wi-Fi.
 * - Someone wakes it (n button): show the default screen. Page buttons step through the cached screens
 *   (no Wi-Fi); the refresh zone the server drew fetches now. After the idle timeout it returns to the
 *   default screen and sleeps.
 *
 * Sleep uses the same SCREEN_OFF_TIMEOUT trick as DisplayActivity (see AGENTS.md): the power manager's own
 * screen-off path draws the screensaver and leaves the n button working.
 */
public class LynetteActivity extends Activity {
    static final String TAG = "Lynette";
    static final String EXTRA_REASON = "reason";
    static final String REASON_ALARM = "alarm";
    static final String REASON_NIGHT = "night";
    static final String REASON_BOOT = "boot";
    static final String REASON_SETUP = "setup";

    static final String SCREENSAVER = "/media/screensavers/Lynette/display.png";
    private static final int FORCED_SLEEP_TIMEOUT_MS = 1000;
    private static final long SLEEP_GRACE_MS = 2500;         // let the e-ink finish and a finger lift
    private static final long WIFI_WAIT_MS = 45000;
    private static final long RETRY_AFTER_FAILURE_MS = 10 * Plan.MIN;
    private static final long SETTINGS_HOLD_MS = 3000;       // hold a finger anywhere for settings
    private static final int TAP_SLOP_PX = 30;

    // Page keys, by where they sit on the Nook held upright (n at the bottom): 92 and 94 are the top pair
    // (left and right edge), 93 and 95 the bottom pair. Which pair goes forward depends on how it hangs
    // (Plan.topKeysForward). Checked by injecting scancodes 412/407 (top) and 139/158 (bottom). The D-pad
    // codes (adb, emulators) keep their own direction. Logged at debug level for a new firmware's codes.
    private static final int[] TOP_KEYS = {92, 94};
    private static final int[] BOTTOM_KEYS = {93, 95};
    private static final int[] NEXT_KEYS = {KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_DPAD_DOWN};
    private static final int[] PREV_KEYS = {KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_UP};

    private final Handler handler = new Handler();
    private ImageView imageView;
    private TextView banner;
    private Plan plan;
    private int pos;                     // index into plan.cycle(); 0 = the home position
    private String shownSha;
    private Bitmap shownBitmap;
    private String screensaverKey;       // what's on disk at SCREENSAVER now
    private Bitmap pendingScreensaver;   // a write that failed because /media was away (USB storage)

    private boolean unattended;          // woken by an alarm, nobody's looking: sleep as soon as done
    private boolean fetching;
    private boolean sleepPending;
    private boolean asleep;
    private String fetchReason;
    private long wifiStart;

    private BroadcastReceiver connectivityReceiver;
    private BroadcastReceiver screenOffReceiver;
    private BroadcastReceiver mediaReceiver;
    private long touchDownAt;
    private float touchDownX, touchDownY;

    private final Runnable idleRunnable = new Runnable() {
        public void run() {
            if (fetching) {
                handler.postDelayed(this, 10000);
                return;
            }
            Log.i(TAG, "idle: back to the default screen, sleeping");
            pos = 0;
            show();
            sleepNow();
        }
    };

    private final Runnable connectivityTimeout = new Runnable() {
        public void run() {
            cancelConnectivityWait();
            fetchFailed("no Wi-Fi connection");
        }
    };

    private final Runnable forceSleep = new Runnable() {
        public void run() {
            if (!sleepPending) return;
            try {
                android.provider.Settings.System.putInt(getContentResolver(),
                        android.provider.Settings.System.SCREEN_OFF_TIMEOUT, FORCED_SLEEP_TIMEOUT_MS);
            } catch (Throwable t) {
                Log.w(TAG, "could not shorten the screen timeout: " + t);
            }
        }
    };

    private final Runnable hideBanner = new Runnable() {
        public void run() { setBanner(null); }
    };

    // --- lifecycle -----------------------------------------------------------------------------------------
    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        requestWindowFeature(Window.FEATURE_NO_TITLE);
        Window w = getWindow();
        w.setFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN, WindowManager.LayoutParams.FLAG_FULLSCREEN);
        // A dashboard: it sits above the (non-PIN) lock screen. With a PIN set, the lock screen still wins.
        w.addFlags(WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED | WindowManager.LayoutParams.FLAG_DISMISS_KEYGUARD
                | WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON);
        keepAwake(true);

        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Color.WHITE);
        imageView = new ImageView(this);
        imageView.setScaleType(ImageView.ScaleType.FIT_CENTER);
        root.addView(imageView, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.FILL_PARENT,
                ViewGroup.LayoutParams.FILL_PARENT));
        banner = new TextView(this);
        banner.setBackgroundColor(Color.BLACK);
        banner.setTextColor(Color.WHITE);
        banner.setTextSize(18);
        banner.setPadding(16, 10, 16, 10);
        banner.setGravity(Gravity.CENTER);
        banner.setVisibility(TextView.GONE);
        root.addView(banner, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.FILL_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM));
        setContentView(root);

        LynettePrefs.captureScreenTimeout(this);
        screenOffReceiver = new BroadcastReceiver() {
            @Override
            public void onReceive(Context c, Intent i) {
                LynettePrefs.restoreScreenTimeout(c);
                sleepPending = false;
                asleep = true;
                unattended = false;
                handler.removeCallbacks(idleRunnable);
                LynetteAlarmReceiver.release();
                Log.i(TAG, "screen off");
            }
        };
        registerReceiver(screenOffReceiver, new IntentFilter(Intent.ACTION_SCREEN_OFF));
        mediaReceiver = new BroadcastReceiver() {
            @Override
            public void onReceive(Context c, Intent i) {
                if (pendingScreensaver != null) writeScreensaver(pendingScreensaver, screensaverKey);
            }
        };
        IntentFilter mf = new IntentFilter(Intent.ACTION_MEDIA_MOUNTED);
        mf.addDataScheme("file");
        registerReceiver(mediaReceiver, mf);

        loadPlan();
        handleIntent(getIntent());
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleIntent(intent);
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (asleep) {
            // Woken by hand (n button). An alarm wake has already set `unattended` in onNewIntent.
            asleep = false;
            if (!unattended) {
                Log.i(TAG, "woken by hand");
                pos = 0;
                show();
                armIdle();
            }
        }
        if (!sleepPending) keepAwake(true);
        if (!unattended && !sleepPending && !fetching) armIdle();
    }

    @Override
    protected void onPause() {
        super.onPause();
        // Settings (or anything else) on top: no idle sleep under it, and never strand the 1 s timeout.
        // The screen turning off also pauses us; the screen-off receiver has already restored the timeout.
        handler.removeCallbacks(idleRunnable);
        handler.removeCallbacks(forceSleep);
        if (sleepPending) {
            sleepPending = false;
            LynettePrefs.restoreScreenTimeout(this);
        }
    }

    @Override
    protected void onDestroy() {
        handler.removeCallbacks(idleRunnable);
        handler.removeCallbacks(forceSleep);
        cancelConnectivityWait();
        try { unregisterReceiver(screenOffReceiver); } catch (Throwable t) { /* gone */ }
        try { unregisterReceiver(mediaReceiver); } catch (Throwable t) { /* gone */ }
        LynettePrefs.restoreScreenTimeout(this);
        LynetteAlarmReceiver.release();
        super.onDestroy();
    }

    private void handleIntent(Intent intent) {
        String reason = intent == null ? null : intent.getStringExtra(EXTRA_REASON);
        if (intent != null) intent.removeExtra(EXTRA_REASON);
        if (!LynettePrefs.configured(this)) {
            setBanner("Lynette isn't set up yet. Hold a finger on the screen for 3 seconds for settings.");
            startActivity(new Intent(this, LynetteSettingsActivity.class));
            return;
        }
        asleep = false;
        if (REASON_ALARM.equals(reason) || REASON_BOOT.equals(reason)) {
            unattended = true;
            pos = 0;
            show();
            startFetch(reason);
        } else if (REASON_NIGHT.equals(reason)) {
            unattended = true;
            pos = 0;
            show();
            handler.postDelayed(new Runnable() {
                public void run() { sleepNow(); }
            }, 1500);
        } else if (REASON_SETUP.equals(reason)) {
            unattended = false;
            pos = 0;
            startFetch("setup");
            armIdle();
        } else {
            // Launcher, or the n button (HOME) while awake: the default screen.
            unattended = false;
            cancelSleep();
            pos = 0;
            show();
            armIdle();
        }
    }

    // --- display -------------------------------------------------------------------------------------------
    private void loadPlan() {
        String json = LynettePrefs.bundleJson(this);
        if (json == null) return;
        try {
            plan = Plan.parse(json);
        } catch (Exception e) {
            Log.w(TAG, "stored bundle unreadable: " + e);
            plan = null;
        }
    }

    private File cacheFile(String sha) {
        File dir = new File(getFilesDir(), "screens");
        if (!dir.exists()) dir.mkdirs();
        return new File(dir, sha + ".png");
    }

    private Plan.Screen current() {
        if (plan == null) return null;
        List<Plan.Screen> cycle = plan.cycle(System.currentTimeMillis());
        if (cycle.isEmpty()) return null;
        if (pos < 0 || pos >= cycle.size()) pos = 0;
        return cycle.get(pos);
    }

    /** Show the screen at `pos`, with a "not updated since" strip when the data is old. Full e-ink refresh. */
    private void show() {
        Plan.Screen s = current();
        if (s == null) {
            if (LynettePrefs.configured(this)) setBanner("Waiting for the first update…");
            return;
        }
        String stale = staleText();
        List<Plan.Zone> ticks = tickedZones(s);
        StringBuilder key0 = new StringBuilder(s.sha + "|" + stale);
        for (int i = 0; i < ticks.size(); i++) key0.append('|').append(ticks.get(i).action);
        String key = key0.toString();
        if (!key.equals(shownSha)) {
            Bitmap base = BitmapFactory.decodeFile(cacheFile(s.sha).getPath());
            if (base == null) {
                setBanner("Screen " + s.title + " isn't downloaded yet");
                return;
            }
            Bitmap b = stale == null ? base : withStrip(base, stale);
            if (!ticks.isEmpty()) {
                Bitmap t = withTicks(b, ticks);
                if (b != base) b.recycle();
                b = t;
            }
            imageView.setImageBitmap(b);
            if (shownBitmap != null && shownBitmap != b && !shownBitmap.isRecycled()) shownBitmap.recycle();
            if (b != base) base.recycle();
            shownBitmap = b;
            shownSha = key;
            fullRefresh();
        }
        if (pos == 0) {
            screensaverKey = key;
            writeScreensaver(shownBitmap, key);
        }
    }

    private String staleText() {
        if (plan == null) return null;
        long last = LynettePrefs.lastOk(this);
        long now = System.currentTimeMillis();
        long limit = Math.max(2L * plan.intervalMin * Plan.MIN, 3L * 60 * Plan.MIN);
        if (plan.inSleep(now) || now - last < limit) return null;
        SimpleDateFormat f = new SimpleDateFormat("EEE h:mm a");
        f.setTimeZone(new java.util.SimpleTimeZone(plan.utcOffsetMin * 60 * 1000, "server"));
        return "Not updated since " + f.format(new Date(last));
    }

    /** The server's picture with a black strip along its (logical) bottom edge, turned to match. */
    private Bitmap withStrip(Bitmap base, String text) {
        int rot = plan.rotation();
        int nw = base.getWidth(), nh = base.getHeight();
        boolean sideways = rot == 90 || rot == 270;
        int lw = sideways ? nh : nw, lh = sideways ? nw : nh;
        int sh = 34;
        Bitmap strip = Bitmap.createBitmap(lw, sh, Bitmap.Config.RGB_565);
        Canvas sc = new Canvas(strip);
        sc.drawColor(Color.BLACK);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setColor(Color.WHITE);
        p.setTextSize(20);
        p.setTypeface(Typeface.DEFAULT_BOLD);
        p.setTextAlign(Paint.Align.CENTER);
        sc.drawText(text, lw / 2f, sh / 2f + 7, p);
        // logical rect (0, lh-sh, lw, sh) -> native, as canvas.py rect_to_native does
        int x = 0, y = lh - sh, w = lw, h = sh, nx, ny;
        if (rot == 90) { nx = y; ny = lw - (x + w); }
        else if (rot == 270) { nx = lh - (y + h); ny = x; }
        else if (rot == 180) { nx = lw - (x + w); ny = lh - (y + h); }
        else { nx = x; ny = y; }
        Matrix m = new Matrix();
        m.postRotate(-rot);   // PIL turns counter-clockwise; Android's positive angle is clockwise
        Bitmap turned = Bitmap.createBitmap(strip, 0, 0, lw, sh, m, false);
        Bitmap out = base.copy(Bitmap.Config.RGB_565, true);
        new Canvas(out).drawBitmap(turned, nx, ny, null);
        strip.recycle();
        if (turned != strip) turned.recycle();
        return out;
    }

    /** This screen's task rows that were ticked here and not yet taken by the server. */
    private List<Plan.Zone> tickedZones(Plan.Screen s) {
        List<Plan.Zone> out = new java.util.ArrayList<Plan.Zone>();
        List<String> pending = LynettePrefs.pendingTasks(this);
        if (pending.isEmpty()) return out;
        for (int i = 0; i < s.zones.length; i++) {
            Plan.Zone z = s.zones[i];
            if (z.tickBox != null && pending.contains(z.action)) out.add(z);
        }
        return out;
    }

    /** The server's picture with ticked rows drawn over it: the box filled black with a white check, the title
     *  struck through. Native coordinates from the bundle, so no rotation here. No Wi-Fi: the tick goes to the
     *  server with the next check-in. */
    private Bitmap withTicks(Bitmap src, List<Plan.Zone> zones) {
        Bitmap out = src.copy(Bitmap.Config.RGB_565, true);
        Canvas cv = new Canvas(out);
        Paint box = new Paint(Paint.ANTI_ALIAS_FLAG);
        box.setColor(Color.BLACK);
        Paint check = new Paint(Paint.ANTI_ALIAS_FLAG);
        check.setColor(Color.WHITE);
        check.setStrokeWidth(4);
        check.setStrokeCap(Paint.Cap.ROUND);
        Paint strike = new Paint();
        strike.setColor(Color.BLACK);
        strike.setStrokeWidth(2);
        for (int i = 0; i < zones.size(); i++) {
            Plan.Zone z = zones.get(i);
            int[] b = z.tickBox, k = z.tickCheck, s = z.tickStrike;
            cv.drawRoundRect(new RectF(b[0], b[1], b[0] + b[2], b[1] + b[3]), 4, 4, box);
            cv.drawLine(k[0], k[1], k[2], k[3], check);
            cv.drawLine(k[2], k[3], k[4], k[5], check);
            cv.drawLine(s[0], s[1], s[2], s[3], strike);
        }
        return out;
    }

    /** A tap on a task row ticks it, or unticks it if it was ticked here and hasn't gone to the server yet. */
    private void toggleTask(String action) {
        List<String> pending = LynettePrefs.pendingTasks(this);
        boolean ticked = !pending.remove(action);
        if (ticked) pending.add(action);
        LynettePrefs.setPendingTasks(this, pending);
        Log.i(TAG, "task " + (ticked ? "ticked" : "unticked") + "; " + pending.size() + " for the next check-in");
        show();
    }

    private void setBanner(String text) {
        handler.removeCallbacks(hideBanner);
        if (text == null) {
            if (banner.getVisibility() != TextView.GONE) {
                banner.setVisibility(TextView.GONE);
                fullRefresh();
            }
        } else {
            banner.setText(text);
            banner.setVisibility(TextView.VISIBLE);
        }
    }

    private void flashBanner(String text, long ms) {
        setBanner(text);
        handler.postDelayed(hideBanner, ms);
    }

    /** Full (flashing) e-ink refresh once the new picture is in the framebuffer: no ghosting between screens. */
    private void fullRefresh() {
        getWindow().getDecorView().invalidate();
        handler.postDelayed(new Runnable() {
            public void run() {
                try {
                    java.io.FileWriter fw = new java.io.FileWriter(
                            "/sys/devices/platform/omap3epfb.0/graphics/fb0/epd_refresh");
                    fw.write("1");
                    fw.close();
                } catch (Exception e) { /* the next normal update will do */ }
            }
        }, 150);
    }

    private void writeScreensaver(Bitmap b, String key) {
        if (b == null || key == null) return;
        File f = new File(SCREENSAVER);
        if (key.equals(lastScreensaverKey) && f.exists()) return;
        try {
            File dir = f.getParentFile();
            if (!dir.exists() && !dir.mkdirs()) throw new java.io.IOException("can't make " + dir);
            File tmp = new File(dir, ".display.png.tmp");
            FileOutputStream out = new FileOutputStream(tmp);
            b.compress(Bitmap.CompressFormat.PNG, 100, out);
            out.close();
            if (!tmp.renameTo(f)) throw new java.io.IOException("rename failed");
            lastScreensaverKey = key;
            pendingScreensaver = null;
            useAsScreensaver(dir.getPath(), f.getName());
        } catch (Throwable t) {
            Log.w(TAG, "screensaver write failed (USB storage mounted?): " + t);
            pendingScreensaver = b;
        }
    }

    private String lastScreensaverKey;

    /** Point the NOOK's screensaver at our folder, the way B&N's Settings → Display → Screensaver does
     *  (Settings_Screen.screenSaverChange: the folder's full path, then the file shown). */
    private void useAsScreensaver(String dir, String file) {
        if (!LynettePrefs.manageScreensaver(this)) return;
        try {
            android.content.ContentResolver cr = getContentResolver();
            if (!dir.equals(android.provider.Settings.System.getString(cr, "screensaver_dir"))
                    || !file.equals(android.provider.Settings.System.getString(cr, "screensaver_current_file"))) {
                android.provider.Settings.System.putString(cr, "screensaver_dir", dir);
                android.provider.Settings.System.putString(cr, "screensaver_current_file", file);
                Log.i(TAG, "NOOK screensaver set to " + dir);
            }
        } catch (Throwable t) {
            Log.w(TAG, "screensaver setting: " + t);
        }
    }

    // --- input ---------------------------------------------------------------------------------------------
    private static boolean in(int[] codes, int code) {
        for (int i = 0; i < codes.length; i++) if (codes[i] == code) return true;
        return false;
    }

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        Log.d(TAG, "key " + keyCode);
        if (in(NEXT_KEYS, keyCode)) { move(1); return true; }
        if (in(PREV_KEYS, keyCode)) { move(-1); return true; }
        boolean top = in(TOP_KEYS, keyCode);
        if (top || in(BOTTOM_KEYS, keyCode)) {
            boolean topForward = plan == null || plan.topKeysForward();   // no plan yet: the default, n on the left
            move(top == topForward ? 1 : -1);
            return true;
        }
        // Hardware buttons only turn pages. Settings are on the screen (hold a finger 3 s), never on a key: some
        // firmware mods remap page keys to MENU or BACK, and a page press must never open settings.
        if (keyCode == KeyEvent.KEYCODE_MENU || keyCode == KeyEvent.KEYCODE_BACK) return true;
        return super.onKeyDown(keyCode, event);
    }

    @Override
    public void onUserInteraction() {
        super.onUserInteraction();
        LynettePrefs.addPress(this);
        if (unattended || sleepPending) {
            // Someone walked up during an unattended wake: stay up for them.
            unattended = false;
            cancelSleep();
        }
        armIdle();
    }

    @Override
    public boolean dispatchTouchEvent(MotionEvent e) {
        int a = e.getAction();
        if (a == MotionEvent.ACTION_DOWN) {
            touchDownAt = SystemClock.uptimeMillis();
            touchDownX = e.getX();
            touchDownY = e.getY();
        } else if (a == MotionEvent.ACTION_UP) {
            long held = SystemClock.uptimeMillis() - touchDownAt;
            boolean still = Math.abs(e.getX() - touchDownX) < TAP_SLOP_PX && Math.abs(e.getY() - touchDownY) < TAP_SLOP_PX;
            if (held >= SETTINGS_HOLD_MS && still) {
                startActivity(new Intent(this, LynetteSettingsActivity.class));
            } else if (held < 1000 && still) {
                tap((int) e.getX(), (int) e.getY());
            }
        }
        return super.dispatchTouchEvent(e);
    }

    private void tap(int x, int y) {
        Plan.Screen s = current();
        if (s == null) return;
        for (int i = 0; i < s.zones.length; i++) {
            if (s.zones[i].contains(x, y)) {
                act(s.zones[i].action);
                return;
            }
        }
    }

    private void act(String action) {
        Log.i(TAG, "tap: " + action);
        if ("refresh".equals(action)) {
            if (fetching) return;
            setBanner("Updating…");
            startFetch("manual");
        } else if ("next".equals(action)) {
            move(1);
        } else if ("prev".equals(action)) {
            move(-1);
        } else if (action.startsWith("task:")) {
            toggleTask(action);
        } else if (action.startsWith("screen:") && plan != null) {
            String id = action.substring(7);
            List<Plan.Screen> cycle = plan.cycle(System.currentTimeMillis());
            for (int i = 0; i < cycle.size(); i++) {
                if (cycle.get(i).id.equals(id)) {
                    pos = i;
                    show();
                    return;
                }
            }
        }
    }

    private void move(int d) {
        if (plan == null) return;
        int n = plan.cycle(System.currentTimeMillis()).size();
        if (n == 0) return;
        pos = ((pos + d) % n + n) % n;
        show();
        armIdle();
    }

    private void armIdle() {
        handler.removeCallbacks(idleRunnable);
        long ms = (plan == null ? 120 : plan.idleSeconds) * 1000L;
        handler.postDelayed(idleRunnable, ms);
    }

    // --- check-in --------------------------------------------------------------------------------------------
    private void startFetch(String reason) {
        if (fetching) return;
        fetching = true;
        fetchReason = reason;
        wifiStart = SystemClock.elapsedRealtime();
        if (isConnected()) {
            fetch(0);
            return;
        }
        WifiManager wm = (WifiManager) getSystemService(Context.WIFI_SERVICE);
        try {
            int st = wm.getWifiState();
            if (st == WifiManager.WIFI_STATE_DISABLED || st == WifiManager.WIFI_STATE_DISABLING) wm.setWifiEnabled(true);
        } catch (Throwable t) {
            Log.w(TAG, "wifi on: " + t);
        }
        connectivityReceiver = new BroadcastReceiver() {
            @Override
            public void onReceive(Context c, Intent i) {
                if (!isConnected() || connectivityReceiver == null) return;
                cancelConnectivityWait();
                fetch(SystemClock.elapsedRealtime() - wifiStart);
            }
        };
        registerReceiver(connectivityReceiver, new IntentFilter(ConnectivityManager.CONNECTIVITY_ACTION));
        handler.postDelayed(connectivityTimeout, WIFI_WAIT_MS);
    }

    private boolean isConnected() {
        try {
            ConnectivityManager cm = (ConnectivityManager) getSystemService(Context.CONNECTIVITY_SERVICE);
            NetworkInfo ni = cm.getActiveNetworkInfo();
            return ni != null && ni.isConnected();
        } catch (Throwable t) {
            return false;
        }
    }

    private void cancelConnectivityWait() {
        handler.removeCallbacks(connectivityTimeout);
        if (connectivityReceiver != null) {
            try { unregisterReceiver(connectivityReceiver); } catch (Throwable t) { /* gone */ }
            connectivityReceiver = null;
        }
    }

    /** Bundle, then the images it names that aren't cached yet; on a worker thread. */
    private void fetch(final long wifiMs) {
        final Context ctx = getApplicationContext();
        final String base = LynettePrefs.apiBase(ctx);
        final String token = LynettePrefs.token(ctx);
        Plan.Screen cur = current();
        final java.util.Map<String, String> headers = DeviceInfo.headers(ctx, fetchReason, wifiMs,
                cur == null ? null : cur.id, versionName());
        new Thread(new Runnable() {
            public void run() {
                long t0 = SystemClock.elapsedRealtime();
                try {
                    String json = new String(Net.get(base + "bundle", token, headers), "UTF-8");
                    Plan p = Plan.parse(json);
                    Set<String> keep = new HashSet<String>();
                    List<Plan.Screen> all = new java.util.ArrayList<Plan.Screen>(p.screens);
                    if (p.night != null) all.add(p.night);
                    for (Plan.Screen s : all) {
                        keep.add(s.sha + ".png");
                        File f = cacheFile(s.sha);
                        if (f.exists()) continue;
                        byte[] png = Net.get(base + s.image, token, null);
                        if (!s.sha.equals(Net.sha256(png))) throw new java.io.IOException("image " + s.id + " corrupted");
                        File tmp = new File(f.getPath() + ".tmp");
                        FileOutputStream out = new FileOutputStream(tmp);
                        out.write(png);
                        out.close();
                        tmp.renameTo(f);
                    }
                    File[] old = new File(getFilesDir(), "screens").listFiles();
                    if (old != null) for (int i = 0; i < old.length; i++) if (!keep.contains(old[i].getName())) old[i].delete();
                    final String ok = json;
                    final long took = SystemClock.elapsedRealtime() - t0;
                    handler.post(new Runnable() {
                        public void run() { fetched(ok, took); }
                    });
                } catch (final Throwable t) {
                    Log.w(TAG, "check-in failed: " + t);
                    handler.post(new Runnable() {
                        public void run() { fetchFailed(t instanceof Net.HttpError && ((Net.HttpError) t).code == 401
                                ? "the server doesn't accept this Nook's token" : String.valueOf(t.getMessage())); }
                    });
                }
            }
        }, "lynette-fetch").start();
    }

    private void fetched(String json, long took) {
        Plan.Screen before = current();
        try {
            plan = Plan.parse(json);
        } catch (Exception e) {
            fetchFailed("bad bundle");
            return;
        }
        LynettePrefs.saveBundle(this, json, took);
        fetching = false;
        if (!plan.tasksAck.isEmpty()) {
            List<String> pending = LynettePrefs.pendingTasks(this);
            pending.removeAll(plan.tasksAck);
            LynettePrefs.setPendingTasks(this, pending);
            Log.i(TAG, "server took " + plan.tasksAck.size() + " task tick(s); " + pending.size() + " still waiting");
        }
        Log.i(TAG, "check-in ok (" + fetchReason + "), " + plan.screens.size() + " screens, " + took + " ms");
        // A manual refresh keeps you on the screen you were looking at.
        pos = 0;
        if (!unattended && before != null) {
            List<Plan.Screen> cycle = plan.cycle(System.currentTimeMillis());
            for (int i = 0; i < cycle.size(); i++) if (cycle.get(i).id.equals(before.id)) pos = i;
        }
        shownSha = null;
        setBanner(null);
        show();
        afterFetch();
    }

    private void fetchFailed(String why) {
        fetching = false;
        LynettePrefs.addFailure(this);
        Log.w(TAG, "check-in failed (" + fetchReason + "): " + why);
        if (!unattended) flashBanner("Couldn't update: " + why, 8000);
        show();   // adds the "not updated since" strip when it's been a while
        afterFetch();
    }

    private void afterFetch() {
        wifiOff();
        scheduleAlarms();
        if (unattended) {
            sleepNow();
        } else {
            armIdle();
        }
    }

    private void wifiOff() {
        if (LynettePrefs.keepWifiOn(this)) return;
        try {
            WifiManager wm = (WifiManager) getSystemService(Context.WIFI_SERVICE);
            if (wm.isWifiEnabled()) wm.setWifiEnabled(false);
        } catch (Throwable t) {
            Log.w(TAG, "wifi off: " + t);
        }
    }

    private void scheduleAlarms() {
        if (plan == null) return;
        long now = System.currentTimeMillis();
        long next = plan.nextWake(now);
        if (next > 0 && LynettePrefs.failures(this) == 1) next = Math.min(next, now + RETRY_AFTER_FAILURE_MS);
        LynetteAlarmReceiver.set(this, LynetteAlarmReceiver.ACTION_CHECKIN, next);
        LynetteAlarmReceiver.set(this, LynetteAlarmReceiver.ACTION_NIGHT, plan.nextSleepStart(now));
        SimpleDateFormat f = new SimpleDateFormat("MM-dd HH:mm");
        f.setTimeZone(TimeZone.getDefault());
        Log.i(TAG, "next check-in " + (next > 0 ? f.format(new Date(next)) : "none (paused)"));
    }

    // --- sleep -------------------------------------------------------------------------------------------------
    private void keepAwake(boolean on) {
        if (on) getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        else getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
    }

    /** Home screen up, screensaver written, alarms set, Wi-Fi off; then let the power manager blank the screen. */
    private void sleepNow() {
        handler.removeCallbacks(idleRunnable);
        if (pos != 0) {
            pos = 0;
            show();
        }
        if (pendingScreensaver != null) writeScreensaver(pendingScreensaver, screensaverKey);
        scheduleAlarms();
        wifiOff();
        keepAwake(false);
        sleepPending = true;
        LynetteAlarmReceiver.release();
        handler.removeCallbacks(forceSleep);
        handler.postDelayed(forceSleep, SLEEP_GRACE_MS);
    }

    private void cancelSleep() {
        handler.removeCallbacks(forceSleep);
        if (sleepPending) {
            sleepPending = false;
            LynettePrefs.restoreScreenTimeout(this);
        }
        keepAwake(true);
    }

    private String versionName() {
        try {
            return getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
        } catch (Exception e) {
            return "?";
        }
    }
}
