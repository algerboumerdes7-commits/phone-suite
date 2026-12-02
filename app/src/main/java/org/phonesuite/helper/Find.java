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

    static Api.Res location(Context c) throws Exception {
        if (Build.VERSION.SDK_INT >= 23 && c.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED)
            return Api.err(501, "لم تُمنح صلاحية الموقع. افتح تطبيق الهاتف واضغط «منح الصلاحيات».");
        final LocationManager lm = (LocationManager) c.getSystemService(Context.LOCATION_SERVICE);
        List<String> provs = lm.getProviders(true);
        if (provs.isEmpty()) return Api.err(409, "خدمة الموقع مغلقة في الهاتف. فعّل «الموقع» من الإعدادات.");
        Location best = null;
        for (String p : provs) {
            Location l = null;
            try { l = lm.getLastKnownLocation(p); } catch (SecurityException e) { /* ignore */ }
            if (l != null && (best == null || l.getTime() > best.getTime())) best = l;
        }
        if (best == null || System.currentTimeMillis() - best.getTime() > 120000) {
            final Location[] got = new Location[1];
            final CountDownLatch done = new CountDownLatch(1);
            HandlerThread ht = new HandlerThread("find-loc"); ht.start();
            final LocationListener li = new LocationListener() {
                public void onLocationChanged(Location l) { if (got[0] == null || l.getAccuracy() < got[0].getAccuracy()) got[0] = l; if (l.getAccuracy() < 60) done.countDown(); }
                public void onStatusChanged(String p, int s, Bundle b) { }
                public void onProviderEnabled(String p) { }
                public void onProviderDisabled(String p) { }
            };
            try {
                for (String p : provs) if (!p.equals(LocationManager.PASSIVE_PROVIDER)) lm.requestLocationUpdates(p, 0, 0, li, ht.getLooper());
                done.await(25, TimeUnit.SECONDS);
            } finally { lm.removeUpdates(li); ht.quit(); }
            if (got[0] != null) best = got[0];
        }
        if (best == null) {
            StringBuilder d = new StringBuilder();
            for (String p : lm.getAllProviders()) {
                if (p.equals(LocationManager.PASSIVE_PROVIDER)) continue;
                boolean on = false;
                try { on = lm.isProviderEnabled(p); } catch (Throwable e) { /* ignore */ }
                d.append(p.equals("gps") ? "GPS" : p.equals("network") ? "الشبكة" : p).append(": ").append(on ? "مفعّل" : "مغلق").append(" · ");
            }
            boolean netOn = false;
            try { netOn = lm.getAllProviders().contains(LocationManager.NETWORK_PROVIDER) && lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER); } catch (Throwable e) { /* ignore */ }
            return Api.err(504, "لم يصل أي موقع خلال 25 ثانية. حالة المصادر: " + d + (netOn ? "الشبكة مفعّلة لكنها لم تعطِ موقعاً: قد تكون خدمات الموقع (Google) غير متوفرة في هذا الهاتف، أو الإنترنت/الواي فاي مطفأ." : "فعّل في إعدادات الموقع وضع «دقة عالية» (GPS مع الشبكة) وشغّل الواي فاي.") + " وإن كان GPS وحده فجرّب الخروج إلى مكان مكشوف.");
        }
        JSONObject o = new JSONObject().put("lat", best.getLatitude()).put("lng", best.getLongitude()).put("acc", best.hasAccuracy() ? best.getAccuracy() : -1)
                .put("time", best.getTime()).put("provider", String.valueOf(best.getProvider())).put("age", Math.max(0, (System.currentTimeMillis() - best.getTime()) / 1000));
        return Api.json(200, o.toString());
    }
}
