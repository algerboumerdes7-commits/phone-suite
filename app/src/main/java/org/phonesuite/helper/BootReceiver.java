package org.phonesuite.helper;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Build;

/**
 * Brings the relay service back whenever the system gives a sign of life: boot, app update, battery saver switched on/off,
 * network change, screen unlocked, and a repeating alarm every 5 minutes (the "watchdog").
 * It only acts if the service was running before (the person did not press Stop).
 */
public class BootReceiver extends BroadcastReceiver {
    static final String WATCHDOG = "org.phonesuite.helper.WATCHDOG";

    @Override public void onReceive(Context c, Intent in) {
        String act = in == null ? "" : String.valueOf(in.getAction());
        if (!act.equals(WATCHDOG)) Rec.log(c, "إشارة النظام: " + act.substring(act.lastIndexOf('.') + 1));
        Rec.check(c);
        Perms.ensure(c);
        if (act.equals(Intent.ACTION_BOOT_COMPLETED) || act.contains("QUICKBOOT") || act.equals(Intent.ACTION_MY_PACKAGE_REPLACED))
            Prefs.p(c).edit().putLong("boot_at", System.currentTimeMillis()).putString("boot_act", act).apply();
        if (!act.equals(WATCHDOG)) Prefs.p(c).edit().putLong("sig_at", System.currentTimeMillis()).putString("sig_act", act.substring(act.lastIndexOf('.') + 1)).apply();
        /* an unset flag counts as "running": the service was started before this version existed */
        if (!Prefs.p(c).getBoolean("running", true)) return;
        if (Prefs.url(c).trim().isEmpty() || Prefs.token(c).trim().isEmpty()) return;
        if (act.equals("android.intent.action.BOOT_COMPLETED") || act.equals("android.intent.action.SIM_STATE_CHANGED") || act.equals("android.intent.action.QUICKBOOT_POWERON")) Alerts.simCheck(c);
        if (act.equals(WATCHDOG)) schedule(c);   /* the check is a one-off alarm: set the next one */
        Intent i = new Intent(c, RelayService.class);
        if (act.equals(WATCHDOG)) i.setAction(WATCHDOG);
        try {
            if (Build.VERSION.SDK_INT >= 26) c.startForegroundService(i); else c.startService(i);
        } catch (Throwable e) { /* the system may refuse; the person can start it from the app */ }
        /* right after a mode change the system is busy (launcher restarting, apps being stopped): try again a few times */
        if (!act.equals(WATCHDOG)) { retry(c, 15000, 1); retry(c, 45000, 2); retry(c, 120000, 3); }
    }

    private static void retry(Context c, long after, int code) {
        try {
            AlarmManager am = (AlarmManager) c.getSystemService(Context.ALARM_SERVICE);
            Intent i = new Intent(c, BootReceiver.class).setAction(WATCHDOG);
            PendingIntent pi = PendingIntent.getBroadcast(c, 20 + code, i, PendingIntent.FLAG_UPDATE_CURRENT);
            am.set(AlarmManager.ELAPSED_REALTIME_WAKEUP, android.os.SystemClock.elapsedRealtime() + after, pi);
        } catch (Throwable e) { /* ignore */ }
    }

    static void schedule(Context c) {
        try {
            AlarmManager am = (AlarmManager) c.getSystemService(Context.ALARM_SERVICE);
            Intent i = new Intent(c, BootReceiver.class).setAction(WATCHDOG);
            PendingIntent pi = PendingIntent.getBroadcast(c, 7, i, PendingIntent.FLAG_UPDATE_CURRENT);
            long at = android.os.SystemClock.elapsedRealtime() + Prefs.retryMin(c) * 60000L;
            if (Build.VERSION.SDK_INT >= 23) {
                try { am.setExactAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, at, pi); }
                catch (SecurityException e) { am.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, at, pi); }   /* exact alarms switched off by the user (Android 12+): an almost exact one still works */
            } else am.set(AlarmManager.ELAPSED_REALTIME_WAKEUP, at, pi);
        } catch (Throwable e) { /* ignore */ }
    }

    static void cancel(Context c) {
        try {
            AlarmManager am = (AlarmManager) c.getSystemService(Context.ALARM_SERVICE);
            Intent i = new Intent(c, BootReceiver.class).setAction(WATCHDOG);
            am.cancel(PendingIntent.getBroadcast(c, 7, i, PendingIntent.FLAG_UPDATE_CURRENT));
        } catch (Throwable e) { /* ignore */ }
    }
}
