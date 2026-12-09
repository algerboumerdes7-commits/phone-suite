package org.phonesuite.helper;

import android.app.Notification;
import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.os.Bundle;
import android.service.notification.NotificationListenerService;
import android.service.notification.StatusBarNotification;

import org.json.JSONObject;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.TimeZone;

/** Lets the page read and dismiss the phone's notifications. The user turns it on in Settings > Notification access. */
public class NotifService extends NotificationListenerService {
    static volatile NotifService instance = null;
    private static final Map<Integer, String> keys = new HashMap<Integer, String>();

    @Override public void onListenerConnected() {
        instance = this;
        /* the system starts this service by itself after every boot (when notification access is on), so it also brings the relay service back */
        try {
            Context c = getApplicationContext();
            Prefs.p(c).edit().putLong("boot_at", System.currentTimeMillis()).putString("boot_act", "listener").apply();
            if (Prefs.p(c).getBoolean("running", true) && !Prefs.url(c).trim().isEmpty() && !Prefs.token(c).trim().isEmpty())
                { android.content.Intent ri = new android.content.Intent(c, RelayService.class); if (android.os.Build.VERSION.SDK_INT >= 26) c.startForegroundService(ri); else c.startService(ri); }
        } catch (Throwable e) { /* ignore */ }
    }
    @Override public void onListenerDisconnected() { if (instance == this) instance = null; }
    @Override public void onDestroy() { if (instance == this) instance = null; super.onDestroy(); }

    private static String iso(long ms) {
        SimpleDateFormat f = new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US);
        f.setTimeZone(TimeZone.getTimeZone("UTC"));
        return f.format(new Date(ms));
    }

    private static String s(CharSequence c) { return c == null ? "" : c.toString(); }

    static boolean enabled() { return instance != null; }

    static Api.Res list(Context ctx) {
        NotifService n = instance;
        if (n == null) return Api.err(409, "ميزة الإشعارات غير مفعّلة. في تطبيق الهاتف اضغط «السماح بقراءة الإشعارات» وفعّل PhoneSuite Helper.");
        StatusBarNotification[] all;
        try { all = n.getActiveNotifications(); } catch (Throwable e) { return Api.err(500, "تعذّر قراءة الإشعارات: " + e); }
        PackageManager pm = ctx.getPackageManager();
        StringBuilder sb = new StringBuilder("[");
        boolean first = true;
        if (all != null) {
            synchronized (keys) {
                keys.clear();
                for (StatusBarNotification sbn : all) {
                    if (sbn.getPackageName().equals(ctx.getPackageName())) continue;
                    if ((sbn.getNotification().flags & Notification.FLAG_ONGOING_EVENT) != 0) continue;
                    Bundle ex = sbn.getNotification().extras;
                    String title = ex == null ? "" : s(ex.getCharSequence(Notification.EXTRA_TITLE));
                    String text = ex == null ? "" : s(ex.getCharSequence(Notification.EXTRA_TEXT));
                    if (title.isEmpty() && text.isEmpty()) continue;
                    String app = sbn.getPackageName();
                    try { ApplicationInfo ai = pm.getApplicationInfo(sbn.getPackageName(), 0); app = s(pm.getApplicationLabel(ai)); } catch (Throwable e) { /* keep the package name */ }
                    int id = sbn.getKey().hashCode() & 0x7fffffff;
                    keys.put(id, sbn.getKey());
                    if (!first) sb.append(',');
                    first = false;
                    sb.append("{\"id\":").append(id).append(",\"app\":").append(JSONObject.quote(app)).append(",\"title\":").append(JSONObject.quote(title))
                            .append(",\"text\":").append(JSONObject.quote(text)).append(",\"date\":\"").append(iso(sbn.getPostTime())).append("\"}");
                }
            }
        }
        return Api.json(200, sb.append(']').toString());
    }

    static Api.Res dismiss(int id) {
        NotifService n = instance;
        if (n == null) return Api.err(409, "ميزة الإشعارات غير مفعّلة.");
        String k;
        synchronized (keys) { k = keys.get(id); }
        if (k != null) n.cancelNotification(k);
        return Api.json(200, "{\"ok\":true}");
    }

    static Api.Res clear() {
        NotifService n = instance;
        if (n == null) return Api.err(409, "ميزة الإشعارات غير مفعّلة.");
        n.cancelAllNotifications();
        return Api.json(200, "{\"ok\":true}");
    }
}
