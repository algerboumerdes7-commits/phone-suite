package org.phonesuite.helper;

import android.app.KeyguardManager;
import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;

/**
 * While the page is controlling or watching the screen: turn the screen on and keep it on, and lift a plain "swipe" lock screen.
 * A PIN, pattern or password lock cannot be lifted from outside; the screen then stays on but locked.
 */
final class Wake {
    private Wake() {}

    private static PowerManager.WakeLock wl;
    private static KeyguardManager.KeyguardLock kl;
    private static boolean lifted;
    private static final Handler H = new Handler(Looper.getMainLooper());
    private static final Runnable END = new Runnable() {
        public void run() { end(); }
    };

    @SuppressWarnings("deprecation")
    /** the screen view and touch control light the screen only if the user left that option on in the page */
    static boolean viewOn(Context c) { return Prefs.p(c).getBoolean("wake_view", true); }

    static void keepView(Context c) { if (viewOn(c)) keep(c); }

    static synchronized void keep(Context c) {
        try {
            Context a = c.getApplicationContext();
            if (wl == null) {
                PowerManager pm = (PowerManager) a.getSystemService(Context.POWER_SERVICE);
                wl = pm.newWakeLock(PowerManager.SCREEN_BRIGHT_WAKE_LOCK | PowerManager.ACQUIRE_CAUSES_WAKEUP | PowerManager.ON_AFTER_RELEASE, "phonesuite:screen");
                wl.setReferenceCounted(false);
            }
            if (!wl.isHeld()) wl.acquire();
            KeyguardManager km = (KeyguardManager) a.getSystemService(Context.KEYGUARD_SERVICE);
            if (!lifted && !km.isKeyguardSecure()) {
                if (kl == null) kl = km.newKeyguardLock("phonesuite");
                kl.disableKeyguard();
                lifted = true;
            }
        } catch (Throwable e) { /* the system may refuse; control still works while the screen is on */ }
        H.removeCallbacks(END);
        H.postDelayed(END, 45000);   /* no request for 45 s: give the screen back to the phone */
    }

    @SuppressWarnings("deprecation")
    private static synchronized void end() {
        try { if (wl != null && wl.isHeld()) wl.release(); } catch (Throwable e) { /* ignore */ }
        try { if (kl != null && lifted) kl.reenableKeyguard(); } catch (Throwable e) { /* ignore */ }
        lifted = false;
    }
}
