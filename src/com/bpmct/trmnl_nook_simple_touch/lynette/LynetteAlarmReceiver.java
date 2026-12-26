package com.bpmct.trmnl_nook_simple_touch.lynette;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.PowerManager;
import android.util.Log;

/**
 * Wakes the Nook for a scheduled check-in or the switch to the night screen, and after a reboot or an update.
 *
 * Declared in the manifest, so alarms still work if the process was killed while asleep. It turns the
 * screen on (the e-ink only shows something new while awake) and hands over to LynetteActivity, which
 * releases the wake lock when it puts the Nook back to sleep.
 */
public class LynetteAlarmReceiver extends BroadcastReceiver {
    static final String TAG = "Lynette";
    static final String ACTION_CHECKIN = "com.bpmct.trmnl_nook_simple_touch.lynette.CHECKIN";
    static final String ACTION_NIGHT = "com.bpmct.trmnl_nook_simple_touch.lynette.NIGHT";
    private static final long WAKE_LOCK_MAX_MS = 3 * 60 * 1000L;
    private static PowerManager.WakeLock wakeLock;

    @Override
    public void onReceive(Context context, Intent intent) {
        String action = intent.getAction();
        if (!LynettePrefs.configured(context)) return;
        String reason;
        if (ACTION_CHECKIN.equals(action)) reason = LynetteActivity.REASON_ALARM;
        else if (ACTION_NIGHT.equals(action)) reason = LynetteActivity.REASON_NIGHT;
        else if (Intent.ACTION_BOOT_COMPLETED.equals(action)) reason = LynetteActivity.REASON_BOOT;
        else if (Intent.ACTION_PACKAGE_REPLACED.equals(action) && intent.getData() != null
                && context.getPackageName().equals(intent.getData().getSchemeSpecificPart())) {
            reason = LynetteActivity.REASON_BOOT;   // an update may drop our alarms: check in and re-arm
        }
        else return;
        Log.i(TAG, "wake: " + reason);
        acquire(context);
        Intent i = new Intent(context, LynetteActivity.class);
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        i.putExtra(LynetteActivity.EXTRA_REASON, reason);
        context.startActivity(i);
    }

    /** Screen on and CPU awake until the activity is done (or 3 minutes, whichever comes first). */
    static synchronized void acquire(Context c) {
        if (wakeLock == null) {
            PowerManager pm = (PowerManager) c.getApplicationContext().getSystemService(Context.POWER_SERVICE);
            wakeLock = pm.newWakeLock(PowerManager.FULL_WAKE_LOCK | PowerManager.ACQUIRE_CAUSES_WAKEUP, "lynette");
            wakeLock.setReferenceCounted(false);
        }
        wakeLock.acquire(WAKE_LOCK_MAX_MS);
    }

    static synchronized void release() {
        if (wakeLock != null && wakeLock.isHeld()) wakeLock.release();
    }

    // --- scheduling --------------------------------------------------------------------------------------
    private static PendingIntent pi(Context c, String action) {
        Intent i = new Intent(c, LynetteAlarmReceiver.class);
        i.setAction(action);
        return PendingIntent.getBroadcast(c, 0, i, PendingIntent.FLAG_UPDATE_CURRENT);
    }

    /** Arm (or cancel, with atMs < 0) one of the two alarms. RTC_WAKEUP: it wakes the CPU from suspend. */
    static void set(Context c, String action, long atMs) {
        AlarmManager am = (AlarmManager) c.getSystemService(Context.ALARM_SERVICE);
        PendingIntent p = pi(c, action);
        if (atMs < 0) {
            am.cancel(p);
        } else {
            am.set(AlarmManager.RTC_WAKEUP, atMs, p);
        }
    }
}
