package org.phonesuite.helper;

import android.Manifest;
import android.content.Context;
import android.content.pm.PackageManager;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.media.AudioManager;
import android.media.MediaPlayer;
import android.media.RingtoneManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.os.Vibrator;
import org.json.JSONObject;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/** "Find my phone": a loud alarm sound and the phone's position */
final class Find {
    private Find() {}
    private static MediaPlayer mp;
    private static int oldVol = -1;
    private static final Handler H = new Handler(Looper.getMainLooper());
    private static final Runnable AUTO = new Runnable() { public void run() { stopRing(null); } };
    private static Context ctx;

    static synchronized Api.Res ring(Context c, String body) throws Exception {
        boolean on = new JSONObject(body).optBoolean("on", true);
        if (!on) { stopRing(c); return state(); }
        ctx = c.getApplicationContext();
        if (mp != null) return state();
        AudioManager am = (AudioManager) ctx.getSystemService(Context.AUDIO_SERVICE);
        oldVol = am.getStreamVolume(AudioManager.STREAM_ALARM);
        am.setStreamVolume(AudioManager.STREAM_ALARM, am.getStreamMaxVolume(AudioManager.STREAM_ALARM), 0);
        Uri u = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM);
        if (u == null) u = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE);
        MediaPlayer p = new MediaPlayer();
        try {
            p.setDataSource(ctx, u);
            p.setAudioStreamType(AudioManager.STREAM_ALARM);
            p.setLooping(true);
            p.prepare();
            p.start();
        } catch (Exception e) { p.release(); if (oldVol >= 0) am.setStreamVolume(AudioManager.STREAM_ALARM, oldVol, 0); oldVol = -1; return Api.err(500, "تعذّر تشغيل صوت التنبيه: " + e.getMessage()); }
        mp = p;
        try { ((Vibrator) ctx.getSystemService(Context.VIBRATOR_SERVICE)).vibrate(new long[]{0, 800, 400}, 0); } catch (Throwable e) { /* ignore */ }
        Wake.keep(ctx);
        H.removeCallbacks(AUTO);
        H.postDelayed(AUTO, 120000);   /* never runs forever */
        return state();
    }

    static synchronized void stopRing(Context c) {
        H.removeCallbacks(AUTO);
        if (mp != null) { try { mp.stop(); } catch (Throwable e) { /* ignore */ } mp.release(); mp = null; }
        Context k = ctx != null ? ctx : c;
        if (k != null) {
            try { ((Vibrator) k.getSystemService(Context.VIBRATOR_SERVICE)).cancel(); } catch (Throwable e) { /* ignore */ }
            try { if (oldVol >= 0) ((AudioManager) k.getSystemService(Context.AUDIO_SERVICE)).setStreamVolume(AudioManager.STREAM_ALARM, oldVol, 0); } catch (Throwable e) { /* ignore */ }
        }
        oldVol = -1;
    }

    static synchronized Api.Res state() { return Api.json(200, "{\"ringing\":" + (mp != null) + "}"); }

    private static volatile Location found;
    private static volatile boolean searching;
    private static volatile long searchStart;
    private static volatile String failMsg;
    private static volatile long foundAt;   /* when the search finished: a rough or old result is still handed over once instead of searching again forever */

    /** the first call starts a search that keeps listening for up to 3 minutes (GPS may need that outdoors); the page asks again until it has a position */
    private static volatile boolean cancel;
    private static volatile String progress = "";
    private static volatile String mode = "both";

    static Api.Res location(final Context c0, String m, boolean fresh) throws Exception {
        final Context c = c0.getApplicationContext();
        if (Build.VERSION.SDK_INT >= 23 && c.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED)
            return Api.err(501, "لم تُمنح صلاحية الموقع. افتح تطبيق الهاتف واضغط «منح الصلاحيات».");
        final LocationManager lm = (LocationManager) c.getSystemService(Context.LOCATION_SERVICE);
        if (lm.getProviders(true).isEmpty()) return Api.err(409, "خدمة الموقع مغلقة في الهاتف. فعّل «الموقع» من الإعدادات.");
        if (fresh) {   /* the person pressed the button: forget the old result and any search still running */
            if (searching) { cancel = true; for (int i = 0; i < 40 && searching; i++) Thread.sleep(100); }
            found = null; failMsg = null;
        }
        synchronized (Find.class) {
            Location f = found;
            if (f != null && (System.currentTimeMillis() - f.getTime() < 120000 || System.currentTimeMillis() - foundAt < 30000)) return fix(f);
            if (searching) return Api.json(200, "{\"searching\":true,\"elapsed\":" + (System.currentTimeMillis() - searchStart) / 1000 + ",\"info\":" + JSONObject.quote(progress) + "}");
            if (failMsg != null) { String fm = failMsg; failMsg = null; return Api.err(504, fm); }
            Location best = null;
            for (String p : lm.getProviders(true)) {
                Location l = null;
                try { l = lm.getLastKnownLocation(p); } catch (SecurityException e) { /* ignore */ }
                if (l != null && (best == null || l.getTime() > best.getTime())) best = l;
            }
            if (best != null && System.currentTimeMillis() - best.getTime() < 120000) { found = best; return fix(best); }
            mode = "gps".equals(m) || "network".equals(m) ? m : "both";
            searching = true; cancel = false; progress = ""; searchStart = System.currentTimeMillis();
            final Location stale = best;
            new Thread(new Runnable() { public void run() { search(c, lm, stale); } }, "find-loc").start();
        }
        return Api.json(200, "{\"searching\":true,\"elapsed\":0}");
    }

    private static Api.Res fix(Location b) throws Exception {
        JSONObject o = new JSONObject().put("lat", b.getLatitude()).put("lng", b.getLongitude()).put("acc", b.hasAccuracy() ? b.getAccuracy() : -1)
                .put("time", b.getTime()).put("provider", String.valueOf(b.getProvider())).put("age", Math.max(0, (System.currentTimeMillis() - b.getTime()) / 1000));
        return Api.json(200, o.toString());
    }

    private static void search(Context c, LocationManager lm, Location stale) {
        final Location[] got = new Location[1];
        final CountDownLatch good = new CountDownLatch(1);
        final Map<String, Integer> counts = new HashMap<String, Integer>();
        final StringBuilder events = new StringBuilder();
        final LocationListener li = new LocationListener() {
            public void onLocationChanged(Location l) {
                synchronized (counts) { Integer n = counts.get(l.getProvider()); counts.put(String.valueOf(l.getProvider()), n == null ? 1 : n + 1); }
                if (got[0] == null || l.getAccuracy() <= got[0].getAccuracy() || l.getTime() - got[0].getTime() > 60000) got[0] = l;
                if (l.getAccuracy() < 60) good.countDown();
            }
            public void onStatusChanged(String p, int st, Bundle b) { synchronized (events) { events.append(p).append(" status=").append(st).append("; "); } }
            public void onProviderEnabled(String p) { synchronized (events) { events.append(p).append(" on; "); } }
            public void onProviderDisabled(String p) { synchronized (events) { events.append(p).append(" off; "); } }
        };
        final android.location.GpsStatus.Listener gl = new android.location.GpsStatus.Listener() { public void onGpsStatusChanged(int e) { } };
        try {
            /* same registration as the standalone GPS app that works on this phone: main looper, GPS every second, network every 5 s */
            List<String> all = lm.getAllProviders();
            boolean useG = !mode.equals("network"), useN = !mode.equals("gps");
            if (useG && all.contains(LocationManager.GPS_PROVIDER)) try { lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, 1000, 0.5f, li, Looper.getMainLooper()); } catch (Throwable e) { synchronized (events) { events.append("gps: ").append(e).append("; "); } }
            if (useN && all.contains(LocationManager.NETWORK_PROVIDER)) try { lm.requestLocationUpdates(LocationManager.NETWORK_PROVIDER, 5000, 5f, li, Looper.getMainLooper()); } catch (Throwable e) { synchronized (events) { events.append("network: ").append(e).append("; "); } }
            if (all.contains(LocationManager.PASSIVE_PROVIDER)) try { lm.requestLocationUpdates(LocationManager.PASSIVE_PROVIDER, 0, 0, li, Looper.getMainLooper()); } catch (Throwable e) { /* ignore */ }
            try { lm.addGpsStatusListener(gl); } catch (Throwable e) { /* ignore */ }
            long end = System.currentTimeMillis() + 180000;
            while (System.currentTimeMillis() < end && !cancel) {
                if (good.await(2, TimeUnit.SECONDS)) break;
                StringBuilder pg = new StringBuilder();
                synchronized (counts) { for (Map.Entry<String, Integer> en : counts.entrySet()) pg.append(en.getKey()).append(": ").append(en.getValue()).append(" · "); }
                progress = pg.length() == 0 ? "لم تصل أي قراءة بعد" : "القراءات الواردة — " + pg;
                if (got[0] != null && System.currentTimeMillis() - searchStart > 20000) break;   /* a usable (if rough) fix after 20 s is enough */
            }
        } catch (InterruptedException e) { /* ignore */ }
        finally { try { lm.removeUpdates(li); lm.removeGpsStatusListener(gl); } catch (Throwable e) { /* ignore */ } }
        synchronized (Find.class) {
            if (cancel) { /* replaced by a new search */ }
            else if (got[0] != null) found = got[0];
            else if (stale != null) found = stale;
            else {
                StringBuilder d = new StringBuilder();
                for (String p : lm.getAllProviders()) {
                    if (p.equals(LocationManager.PASSIVE_PROVIDER)) continue;
                    boolean on = false;
                    try { on = lm.isProviderEnabled(p); } catch (Throwable e) { /* ignore */ }
                    d.append(p.equals("gps") ? "GPS" : p.equals("network") ? "الشبكة" : p).append(": ").append(on ? "مفعّل" : "مغلق").append(" · ");
                }
                String ev; synchronized (events) { ev = events.toString(); }
                failMsg = "لم يصل أي موقع خلال 3 دقائق. حالة المصادر: " + d + "الأحداث: " + (ev.length() == 0 ? "لا شيء" : ev) + "— إن كان تطبيق GPS المنفصل يحدد موقعك فالمشكلة أن النظام لا يعطي الموقع لتطبيق يعمل في الخلفية: جرّب استثناء التطبيق من توفير البطارية وإضافته للتطبيقات المحمية.";
            }
            foundAt = System.currentTimeMillis();
            searching = false;
        }
    }

    /** the phone dials the given number and, once the call is on, switches the loudspeaker on (used by the page's "call me" button) */
    static Api.Res call(final Context c, String body) throws Exception {
        org.json.JSONObject jb = new org.json.JSONObject(body == null || body.length() == 0 ? "{}" : body);
        String num = jb.optString("number", "").trim();
        final boolean spk = jb.optBoolean("speaker", true);
        if (!num.matches("\\+?[0-9]{3,20}")) return Api.err(400, "اكتب رقم هاتف صحيحاً (أرقام فقط).");
        if (android.os.Build.VERSION.SDK_INT >= 23 && c.checkSelfPermission(android.Manifest.permission.CALL_PHONE) != android.content.pm.PackageManager.PERMISSION_GRANTED)
            return Api.err(501, "صلاحية إجراء المكالمات غير ممنوحة: افتح تطبيق الهاتف ووافق عليها.");
        final String n = num;
        c.startActivity(new android.content.Intent(android.content.Intent.ACTION_CALL, android.net.Uri.parse("tel:" + android.net.Uri.encode(n))).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK));
        new Thread(new Runnable() { public void run() {
            try {
                android.media.AudioManager am = (android.media.AudioManager) c.getSystemService(Context.AUDIO_SERVICE);
                for (int i = 0; i < 60; i++) { Thread.sleep(500); if (am.getMode() == android.media.AudioManager.MODE_IN_CALL) { if (spk) am.setSpeakerphoneOn(true); break; } }
            } catch (Throwable e) { /* the call itself is already on its way */ }
        } }).start();
        return Api.json(200, "{\"ok\":true}");
    }
}
