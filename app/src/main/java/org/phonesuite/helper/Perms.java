package org.phonesuite.helper;

import android.content.ContentResolver;
import android.content.Context;
import android.content.pm.PackageManager;
import android.provider.Settings;

/**
 * The system turns off the accessibility service and the notification listener when it force-stops the app (battery saver).
 * If the person gave the app the special permission WRITE_SECURE_SETTINGS once (one adb command from a computer), the app switches both back on by itself.
 */
final class Perms {
    private Perms() { }

    static final String ADB = "adb shell pm grant org.phonesuite.helper android.permission.WRITE_SECURE_SETTINGS";

    static boolean canWrite(Context c) {
        return c.checkSelfPermission("android.permission.WRITE_SECURE_SETTINGS") == PackageManager.PERMISSION_GRANTED;
    }

    /** Switches both services back on if they were switched off; returns true if anything changed. */
    static boolean ensure(Context c) {
        if (!canWrite(c)) { remind(c); return false; }
        boolean ch = false;
        try {
            ContentResolver r = c.getContentResolver();
            String pkg = c.getPackageName();
            ch |= add(r, "enabled_accessibility_services", pkg + "/" + pkg + ".Ctl");
            if (Settings.Secure.getInt(r, "accessibility_enabled", 0) != 1) { Settings.Secure.putInt(r, "accessibility_enabled", 1); ch = true; }
            ch |= add(r, "enabled_notification_listeners", pkg + "/" + pkg + ".NotifService");
        } catch (Throwable e) { /* ignore */ }
        if (ch) Rec.log(c, "أُعيد تفعيل التحكم بالشاشة وقراءة الإشعارات تلقائياً.");
        return ch;
    }

    /** Without the special permission: a notification that opens the right settings page with one tap. */
    private static void remind(Context c) {
        rebindListener(c);
        try {
            android.app.NotificationManager nm = (android.app.NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
            boolean ctl = Ctl.enabled(), nt = NotifService.enabled();
            if (ctl && nt) { nm.cancel(77); return; }
            if (!Prefs.p(c).getBoolean("running", true)) return;
            android.content.Intent in = new android.content.Intent(ctl ? "android.settings.ACTION_NOTIFICATION_LISTENER_SETTINGS" : Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK);
            android.app.PendingIntent pi = android.app.PendingIntent.getActivity(c, 77, in, android.app.PendingIntent.FLAG_UPDATE_CURRENT);
            android.app.Notification.Builder b;
            if (android.os.Build.VERSION.SDK_INT >= 26) {
                nm.createNotificationChannel(new android.app.NotificationChannel("perm", "تنبيه الصلاحيات", android.app.NotificationManager.IMPORTANCE_DEFAULT));
                b = new android.app.Notification.Builder(c, "perm");
            } else b = new android.app.Notification.Builder(c);
            String what = !ctl && !nt ? "التحكم بالشاشة وقراءة الإشعارات" : !ctl ? "التحكم بالشاشة" : "قراءة الإشعارات";
            nm.notify(77, b.setContentTitle("PhoneSuite Helper").setContentText("تعطّل " + what + ". المس هنا لتفعيله.").setSmallIcon(android.R.drawable.stat_sys_warning).setContentIntent(pi).setAutoCancel(true).build());
        } catch (Throwable e) { /* ignore */ }
    }

    /**
     * The notification listener stays in the system's list after the app is stopped, but the system does not bind it again until the app is opened.
     * Switching its component off and on makes the system bind it again (works without any special permission on Android 6).
     */
    static void rebindListener(Context c) {
        try {
            if (NotifService.enabled()) return;
            String list = Settings.Secure.getString(c.getContentResolver(), "enabled_notification_listeners");
            if (list == null || !list.contains(c.getPackageName())) return;
            android.content.ComponentName cn = new android.content.ComponentName(c, NotifService.class);
            PackageManager pm = c.getPackageManager();
            pm.setComponentEnabledSetting(cn, PackageManager.COMPONENT_ENABLED_STATE_DISABLED, PackageManager.DONT_KILL_APP);
            pm.setComponentEnabledSetting(cn, PackageManager.COMPONENT_ENABLED_STATE_ENABLED, PackageManager.DONT_KILL_APP);
        } catch (Throwable e) { /* ignore */ }
    }

    private static boolean add(ContentResolver r, String key, String comp) {
        String cur = Settings.Secure.getString(r, key);
        if (cur == null) cur = "";
        String shortForm = comp.replace("/" + comp.substring(0, comp.indexOf('/')) + ".", "/.");
        for (String t : cur.split(":")) if (t.equals(comp) || t.equals(shortForm)) return false;
        Settings.Secure.putString(r, key, cur.isEmpty() ? comp : cur + ":" + comp);
        return true;
    }
}
