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
import java.util.List;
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

    /** the first call starts a search that keeps listening for up to 3 minutes (GPS may need that outdoors); the page asks again until it has a position */
    static Api.Res location(final Context c0) throws Exception {
        final Context c = c0.getApplicationContext();
        if (Build.VERSION.SDK_INT >= 23 && c.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED)
            return Api.err(501, "لم تُمنح صلاحية الموقع. افتح تطبيق الهاتف واضغط «منح الصلاحيات».");
        final LocationManager lm = (LocationManager) c.getSystemService(Context.LOCATION_SERVICE);
        if (lm.getProviders(true).isEmpty()) return Api.err(409, "خدمة الموقع مغلقة في الهاتف. فعّل «الموقع» من الإعدادات.");
        synchronized (Find.class) {
            Location f = found;
            if (f != null && System.currentTimeMillis() - f.getTime() < 120000) return fix(f);
            if (searching) return Api.json(200, "{\"searching\":true,\"elapsed\":" + (System.currentTimeMillis() - searchStart) / 1000 + "}");
            if (failMsg != null) { String m = failMsg; failMsg = null; return Api.err(504, m); }
            Location best = null;
            for (String p : lm.getProviders(true)) {
                Location l = null;
                try { l = lm.getLastKnownLocation(p); } catch (SecurityException e) { /* ignore */ }
                if (l != null && (best == null || l.getTime() > best.getTime())) best = l;
            }
            if (best != null && System.currentTimeMillis() - best.getTime() < 120000) { found = best; return fix(best); }
            searching = true; searchStart = System.currentTimeMillis();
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
        HandlerThread ht = new HandlerThread("find-loc-l"); ht.start();
        final LocationListener li = new LocationListener() {
            public void onLocationChanged(Location l) { if (got[0] == null || l.getAccuracy() <= got[0].getAccuracy() || l.getTime() - got[0].getTime() > 60000) got[0] = l; if (l.getAccuracy() < 60) good.countDown(); }
            public void onStatusChanged(String p, int s, Bundle b) { }
            public void onProviderEnabled(String p) { }
            public void onProviderDisabled(String p) { }
        };
        try {
            /* every source, including the passive one: a fix that another app (Maps, say) obtains is delivered here too */
            for (String p : lm.getAllProviders()) { try { lm.requestLocationUpdates(p, 0, 0, li, ht.getLooper()); } catch (Throwable e) { /* a disabled or missing source */ } }
            long end = System.currentTimeMillis() + 180000;
            while (System.currentTimeMillis() < end) {
                if (good.await(2, TimeUnit.SECONDS)) break;
                if (got[0] != null && System.currentTimeMillis() - got[0].getTime() < 5000 && System.currentTimeMillis() - searchStart > 20000) break;   /* a usable (if rough) fix after 20 s is enough */
            }
        } catch (InterruptedException e) { /* ignore */ }
        finally { try { lm.removeUpdates(li); } catch (Throwable e) { /* ignore */ } ht.quit(); }
        synchronized (Find.class) {
            if (got[0] != null) found = got[0];
            else if (stale != null) found = stale;
            else {
                StringBuilder d = new StringBuilder();
                for (String p : lm.getAllProviders()) {
                    if (p.equals(LocationManager.PASSIVE_PROVIDER)) continue;
                    boolean on = false;
                    try { on = lm.isProviderEnabled(p); } catch (Throwable e) { /* ignore */ }
                    d.append(p.equals("gps") ? "GPS" : p.equals("network") ? "الشبكة" : p).append(": ").append(on ? "مفعّل" : "مغلق").append(" · ");
                }
                failMsg = "لم يصل أي موقع خلال 3 دقائق. حالة المصادر: " + d + "جرّب فتح تطبيق خرائط على الهاتف نفسه ليحدد موقعه، ثم أعد المحاولة هنا (يلتقط التطبيق ما يجده تطبيق الخرائط). وإن كان الهاتف داخل مبنى فاخرج إلى مكان مكشوف.";
            }
            searching = false;
        }
    }
}
