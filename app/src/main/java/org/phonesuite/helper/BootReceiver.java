package org.phonesuite.helper;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Build;

/** Starts the relay service again after the phone restarts (or the app is updated), but only if it was running when the phone went off. */
public class BootReceiver extends BroadcastReceiver {
    @Override public void onReceive(Context c, Intent in) {
        /* remember that the phone told us it started (shown in the app, so you can tell whether the system called us at all) */
        Prefs.p(c).edit().putLong("boot_at", System.currentTimeMillis()).putString("boot_act", String.valueOf(in == null ? "" : in.getAction())).apply();
        /* an unset flag counts as "running": the service was started before this version existed */
        if (!Prefs.p(c).getBoolean("running", true)) return;
        if (Prefs.url(c).trim().isEmpty() || Prefs.token(c).trim().isEmpty()) return;
        Intent i = new Intent(c, RelayService.class);
        try {
            if (Build.VERSION.SDK_INT >= 26) c.startForegroundService(i); else c.startService(i);
        } catch (Throwable e) { /* the system may refuse; the person can start it from the app */ }
    }
}
