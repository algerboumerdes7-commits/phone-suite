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
        if (!canWrite(c)) return false;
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

    private static boolean add(ContentResolver r, String key, String comp) {
        String cur = Settings.Secure.getString(r, key);
        if (cur == null) cur = "";
        String shortForm = comp.replace("/" + comp.substring(0, comp.indexOf('/')) + ".", "/.");
        for (String t : cur.split(":")) if (t.equals(comp) || t.equals(shortForm)) return false;
        Settings.Secure.putString(r, key, cur.isEmpty() ? comp : cur + ":" + comp);
        return true;
    }
}
