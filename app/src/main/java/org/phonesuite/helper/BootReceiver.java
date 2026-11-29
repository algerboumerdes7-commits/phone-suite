package org.phonesuite.helper;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Build;

/** Starts the relay service again after the phone restarts (or the app is updated), but only if it was running when the phone went off. */
public class BootReceiver extends BroadcastReceiver {
    @Override public void onReceive(Context c, Intent in) {
        if (!Prefs.p(c).getBoolean("running", false)) return;
        if (Prefs.p(c).getString("url", "").trim().isEmpty() || Prefs.p(c).getString("token", "").trim().isEmpty()) return;
        Intent i = new Intent(c, RelayService.class);
        try {
            if (Build.VERSION.SDK_INT >= 26) c.startForegroundService(i); else c.startService(i);
        } catch (Throwable e) { /* the system may refuse; the person can start it from the app */ }
    }
}
