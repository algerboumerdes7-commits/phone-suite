package org.phonesuite.helper;

import android.Manifest;
import android.app.AlarmManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.SurfaceTexture;
import android.hardware.Camera;
import android.hardware.display.DisplayManager;
import android.hardware.display.VirtualDisplay;
import android.media.CamcorderProfile;
import android.media.MediaRecorder;
import android.media.projection.MediaProjection;
import android.os.Build;
import android.os.Environment;
import android.os.PowerManager;
import android.os.StatFs;
import android.util.DisplayMetrics;
import android.view.Surface;
import android.view.WindowManager;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.File;
import java.text.SimpleDateFormat;
import java.util.*;

/**
 * Scheduled recording of the camera, the microphone or the screen into /PhoneSuiteRec on the phone.
 * An alarm wakes the phone every N minutes; the page lists the files and downloads them.
 */
public class Rec extends BroadcastReceiver {
    static final String TICK = "org.phonesuite.helper.REC_TICK";
    private static volatile boolean busy, stopNow;
    private static volatile String last = "";
    private static volatile long startedAt, curDur;
    private static volatile String curMode = "";
    private static SurfaceTexture tex;

    static File dir() { File d = new File(Environment.getExternalStorageDirectory(), "PhoneSuiteRec"); d.mkdirs(); return d; }

    static JSONObject sched(Context c) {
        try { return new JSONObject(Prefs.p(c).getString("rec_sched", "{}")); } catch (Exception e) { return new JSONObject(); }
    }

    /** body: {enabled, mode: back|front|audio|screen, every (minutes), dur (seconds), maxmb} */
    static Api.Res set(Context c, String body) throws Exception {
        JSONObject o = new JSONObject(body), n = new JSONObject();
        n.put("enabled", o.optBoolean("enabled", false));
        String m = o.optString("mode", "back");
        n.put("mode", m.equals("front") || m.equals("audio") || m.equals("screen") ? m : "back");
        n.put("every", Math.max(1, Math.min(1440, o.optInt("every", 30))));
        n.put("dur", Math.max(5, Math.min(600, o.optInt("dur", 20))));
        n.put("maxmb", Math.max(50, Math.min(20000, o.optInt("maxmb", 500))));
        Prefs.p(c).edit().putString("rec_sched", n.toString()).apply();
        reschedule(c);
        return Api.json(200, "{\"ok\":true}");
    }

    static void reschedule(Context c) {
        try {
            AlarmManager am = (AlarmManager) c.getSystemService(Context.ALARM_SERVICE);
            PendingIntent pi = PendingIntent.getBroadcast(c, 30, new Intent(c, Rec.class).setAction(TICK), PendingIntent.FLAG_UPDATE_CURRENT);
            am.cancel(pi);
            JSONObject s = sched(c);
            if (!s.optBoolean("enabled", false)) return;
            long at = System.currentTimeMillis() + s.optInt("every", 30) * 60000L;
            if (Build.VERSION.SDK_INT >= 23) am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi);
            else am.set(AlarmManager.RTC_WAKEUP, at, pi);
        } catch (Throwable e) { /* ignore */ }
    }

    @Override public void onReceive(final Context c0, Intent in) {
        final Context c = c0.getApplicationContext();
        reschedule(c);
        JSONObject s = sched(c);
        if (!s.optBoolean("enabled", false) || busy) return;
        final String mode = s.optString("mode", "back");
        final int dur = s.optInt("dur", 20);
        PowerManager pm = (PowerManager) c.getSystemService(Context.POWER_SERVICE);
        final PowerManager.WakeLock wl = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "phonesuite:rec");
        wl.acquire((dur + 40) * 1000L);
        new Thread(new Runnable() { public void run() {
            try { record(c, mode, dur); } finally { try { if (wl.isHeld()) wl.release(); } catch (Throwable e) { /* ignore */ } }
        }}, "rec").start();
    }

    static Api.Res now(final Context c, String body) throws Exception {
        if (busy) return Api.err(409, "هناك تسجيل جارٍ الآن.");
        JSONObject o = new JSONObject(body);
        final String mode = o.optString("mode", "back");
        final int dur = Math.max(3, Math.min(600, o.optInt("dur", 10)));
        new Thread(new Runnable() { public void run() { record(c, mode, dur); } }, "rec-now").start();
        return Api.json(200, "{\"ok\":true}");
    }

    static Api.Res stop() { stopNow = true; return Api.json(200, "{\"ok\":true}"); }

    static Api.Res delete(String body) throws Exception {
        JSONArray a = new JSONObject(body).getJSONArray("names");
        int k = 0;
        for (int i = 0; i < a.length(); i++) {
            String n = a.getString(i);
            if (n.contains("/") || n.contains("\\") || n.startsWith(".")) continue;
            if (new File(dir(), n).delete()) k++;
        }
        return Api.json(200, "{\"deleted\":" + k + "}");
    }

    static Api.Res state(Context c) {
        try {
            JSONObject o = new JSONObject();
            o.put("sched", sched(c)).put("busy", busy).put("mode", curMode).put("last", last).put("screen", Scr.granted());
            if (busy) o.put("left", Math.max(0, curDur - (System.currentTimeMillis() - startedAt) / 1000));
            JSONArray a = new JSONArray();
            File[] l = dir().listFiles();
            long total = 0;
            if (l != null) {
                Arrays.sort(l, new Comparator<File>() { public int compare(File x, File y) { return Long.valueOf(y.lastModified()).compareTo(x.lastModified()); } });
                for (File f : l) {
                    if (!f.isFile()) continue;
                    total += f.length();
                    if (a.length() < 300) a.put(new JSONObject().put("name", f.getName()).put("size", f.length()).put("time", f.lastModified()));
                }
            }
            o.put("files", a).put("total", total);
            try { StatFs st = new StatFs(Environment.getExternalStorageDirectory().getPath()); o.put("free", (long) st.getAvailableBlocks() * st.getBlockSize()); } catch (Throwable e) { /* ignore */ }
            return Api.json(200, o.toString());
        } catch (Exception e) { return Api.err(500, String.valueOf(e)); }
    }

    private static boolean has(Context c, String perm) {
        return Build.VERSION.SDK_INT < 23 || c.checkSelfPermission(perm) == PackageManager.PERMISSION_GRANTED;
    }

    private static synchronized boolean claim(String mode, int dur) {
        if (busy) return false;
        busy = true; stopNow = false; curMode = mode; curDur = dur; startedAt = System.currentTimeMillis();
        return true;
    }

    static void record(Context c, String mode, int dur) {
        if (!claim(mode, dur)) return;
        MediaRecorder r = null; Camera cam = null; VirtualDisplay vd = null;
        File out = null; boolean started = false;
        try {
            String stamp = new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(new Date());
            boolean audio = mode.equals("audio"), screen = mode.equals("screen");
            if (!audio && !screen && !has(c, Manifest.permission.CAMERA)) throw new Exception("لم تُمنح صلاحية الكاميرا.");
            if ((audio || !screen) && !has(c, Manifest.permission.RECORD_AUDIO)) { if (audio) throw new Exception("لم تُمنح صلاحية الميكروفون."); }
            out = new File(dir(), "rec_" + stamp + "_" + (audio ? "audio.m4a" : screen ? "screen.mp4" : (mode.equals("front") ? "front.mp4" : "back.mp4")));
            r = new MediaRecorder();
            if (audio) {
                Mic.stop();
                r.setAudioSource(MediaRecorder.AudioSource.MIC);
                r.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4);
                r.setAudioEncoder(MediaRecorder.AudioEncoder.AAC);
                r.setAudioEncodingBitRate(64000); r.setAudioSamplingRate(44100);
                r.setOutputFile(out.getAbsolutePath());
                r.prepare(); r.start(); started = true;
            } else if (screen) {
                MediaProjection mp = Scr.proj(c);
                if (mp == null) throw new Exception("لم يُسمح بعرض الشاشة. افتح التطبيق على الهاتف واضغط «السماح بعرض الشاشة».");
                DisplayMetrics dm = new DisplayMetrics();
                ((WindowManager) c.getSystemService(Context.WINDOW_SERVICE)).getDefaultDisplay().getRealMetrics(dm);
                float k = Math.min(1f, 720f / Math.min(dm.widthPixels, dm.heightPixels));
                int w = Math.round(dm.widthPixels * k) & ~1, h = Math.round(dm.heightPixels * k) & ~1;
                r.setVideoSource(MediaRecorder.VideoSource.SURFACE);
                r.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4);
                r.setVideoEncoder(MediaRecorder.VideoEncoder.H264);
                r.setVideoSize(w, h); r.setVideoFrameRate(15); r.setVideoEncodingBitRate(1500000);
                r.setOutputFile(out.getAbsolutePath());
                r.prepare();
                vd = mp.createVirtualDisplay("phonesuite-rec", w, h, dm.densityDpi, DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, r.getSurface(), null, null);
                Wake.keep(c);
                r.start(); started = true;
            } else {
                Cam.release();
                Mic.stop();
                int want = mode.equals("front") ? Camera.CameraInfo.CAMERA_FACING_FRONT : Camera.CameraInfo.CAMERA_FACING_BACK, id = -1;
                for (int i = 0; i < Camera.getNumberOfCameras(); i++) { Camera.CameraInfo ci = new Camera.CameraInfo(); Camera.getCameraInfo(i, ci); if (ci.facing == want) { id = i; break; } }
                if (id < 0) throw new Exception("هذه الكاميرا غير موجودة في الهاتف.");
                cam = Camera.open(id);
                tex = new SurfaceTexture(11);
                cam.setPreviewTexture(tex);
                cam.startPreview();
                cam.unlock();
                r.setCamera(cam);
                boolean mic = has(c, Manifest.permission.RECORD_AUDIO);
                if (mic) r.setAudioSource(MediaRecorder.AudioSource.CAMCORDER);
                r.setVideoSource(MediaRecorder.VideoSource.CAMERA);
                CamcorderProfile pr = CamcorderProfile.hasProfile(id, CamcorderProfile.QUALITY_480P) ? CamcorderProfile.get(id, CamcorderProfile.QUALITY_480P) : CamcorderProfile.get(id, CamcorderProfile.QUALITY_LOW);
                if (!mic) { r.setOutputFormat(pr.fileFormat); r.setVideoFrameRate(pr.videoFrameRate); r.setVideoSize(pr.videoFrameWidth, pr.videoFrameHeight); r.setVideoEncodingBitRate(pr.videoBitRate); r.setVideoEncoder(pr.videoCodec); }
                else r.setProfile(pr);
                Camera.CameraInfo ci = new Camera.CameraInfo(); Camera.getCameraInfo(id, ci);
                r.setOrientationHint(ci.orientation);
                r.setOutputFile(out.getAbsolutePath());
                r.setPreviewDisplay(new Surface(tex));
                r.prepare(); r.start(); started = true;
            }
            for (int i = 0; i < dur * 5 && !stopNow; i++) Thread.sleep(200);
            last = "ok:" + out.getName();
        } catch (Throwable e) {
            last = "فشل التسجيل: " + (e.getMessage() == null ? e.toString() : e.getMessage());
            if (out != null) { try { out.delete(); } catch (Throwable x) { /* ignore */ } }
            started = false;
        } finally {
            if (r != null) {
                try { if (started) r.stop(); } catch (Throwable e) { last = "فشل التسجيل: انتهى قبل أن يُكتب أي ملف."; if (out != null) out.delete(); }
                try { r.reset(); } catch (Throwable e) { /* ignore */ }
                try { r.release(); } catch (Throwable e) { /* ignore */ }
            }
            if (vd != null) try { vd.release(); } catch (Throwable e) { /* ignore */ }
            if (cam != null) { try { cam.lock(); } catch (Throwable e) { /* ignore */ } try { cam.stopPreview(); } catch (Throwable e) { /* ignore */ } try { cam.release(); } catch (Throwable e) { /* ignore */ } }
            trim(c);
            busy = false;
        }
    }

    /** keep the folder under the chosen size: the oldest files go first */
    private static void trim(Context c) {
        try {
            long max = sched(c).optInt("maxmb", 500) * 1024L * 1024L;
            File[] l = dir().listFiles();
            if (l == null) return;
            Arrays.sort(l, new Comparator<File>() { public int compare(File x, File y) { return Long.valueOf(x.lastModified()).compareTo(y.lastModified()); } });
            long total = 0;
            for (File f : l) total += f.length();
            for (File f : l) { if (total <= max) break; total -= f.length(); f.delete(); }
        } catch (Throwable e) { /* ignore */ }
    }
}
