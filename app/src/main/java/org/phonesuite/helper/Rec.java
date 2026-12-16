package org.phonesuite.helper;

import android.Manifest;
import android.app.AlarmManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.hardware.Camera;
import android.media.AudioFormat;
import android.media.AudioRecord;
import android.media.MediaRecorder;
import android.os.Build;
import android.os.Environment;
import android.os.PowerManager;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.*;
import java.text.SimpleDateFormat;
import java.util.*;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * Scheduled recordings, same model as the Windows program: a list of named schedules (audio, camera photos, screen photos),
 * each on chosen days at a chosen time for a chosen duration. Results go to /PhoneSuiteRec on the phone:
 *   audio  -> s&lt;id&gt;_audio_&lt;date&gt;_&lt;time&gt;.wav
 *   photos -> a folder s&lt;id&gt;_camera_&lt;...&gt; or s&lt;id&gt;_screen_&lt;...&gt; with 0001.jpg, 0002.jpg ...
 * An alarm wakes the phone at the next start time; the 5-minute watchdog also checks, so a missed alarm is caught up within 10 minutes.
 */
public class Rec extends BroadcastReceiver {
    static final String TICK = "org.phonesuite.helper.REC_TICK";
    private static final int MAX = 32, GRACE = 10 * 60 * 1000;
    private static final Map<Integer, Long> running = new HashMap<Integer, Long>();
    private static final Set<Integer> stops = new HashSet<Integer>();
    private static final Map<Integer, String> errs = new HashMap<Integer, String>();
    private static int micOwner = 0;   /* the audio job that holds the microphone; guarded by running */

    static File dir() { File d = new File(Environment.getExternalStorageDirectory(), "PhoneSuiteRec"); d.mkdirs(); return d; }

    @Override public void onReceive(Context c, Intent in) { log(c, "المنبّه وصل (TICK)"); check(c.getApplicationContext()); }

    /** the last 60 events of the scheduler, for finding out why a run was late or missing */
    static synchronized void log(Context c, String s) {
        try {
            String old = Prefs.p(c).getString("rec_log", "");
            String[] l = old.length() == 0 ? new String[0] : old.split("\n");
            StringBuilder sb = new StringBuilder();
            for (int i = Math.max(0, l.length - 59); i < l.length; i++) sb.append(l[i]).append('\n');
            sb.append(fmt("HH:mm:ss", System.currentTimeMillis())).append(' ').append(s);
            Prefs.p(c).edit().putString("rec_log", sb.toString()).apply();
        } catch (Throwable e) { /* ignore */ }
    }

    /* ---------- storage of the list ---------- */
    private static synchronized JSONArray load(Context c) {
        try { return new JSONArray(Prefs.p(c).getString("sched", "[]")); } catch (Exception e) { return new JSONArray(); }
    }
    private static synchronized void store(Context c, JSONArray a) { Prefs.p(c).edit().putString("sched", a.toString()).apply(); }

    /* ---------- time maths ---------- */
    private static long at(Calendar base, int addDays, int hh, int mm) {
        Calendar k = (Calendar) base.clone();
        k.add(Calendar.DAY_OF_YEAR, addDays);
        k.set(Calendar.HOUR_OF_DAY, hh); k.set(Calendar.MINUTE, mm); k.set(Calendar.SECOND, 0); k.set(Calendar.MILLISECOND, 0);
        return k.getTimeInMillis();
    }
    private static long onDate(int ymd, int hh, int mm) {
        Calendar k = Calendar.getInstance();
        k.clear();
        k.set(ymd / 10000, ymd / 100 % 100 - 1, ymd % 100, hh, mm, 0);
        return k.getTimeInMillis();
    }
    private static boolean dayOn(int days, long ms) {
        Calendar k = Calendar.getInstance(); k.setTimeInMillis(ms);
        return (days >> (k.get(Calendar.DAY_OF_WEEK) - 1) & 1) != 0;
    }
    /** next start time after t, or -1 */
    static long nextAfter(JSONObject s, long t) {
        int days = s.optInt("days"), hh = s.optInt("hh"), mm = s.optInt("mm");
        if (days == 0) { int d = s.optInt("date"); if (d < 20200101) return -1; long m = onDate(d, hh, mm); return m > t ? m : -1; }
        Calendar b = Calendar.getInstance(); b.setTimeInMillis(t);
        for (int i = 0; i <= 8; i++) { long m = at(b, i, hh, mm); if (m > t && dayOn(days, m)) return m; }
        return -1;
    }
    /** a start time in the last 10 minutes that has not been run yet */
    private static long due(JSONObject s, long now) {
        int days = s.optInt("days"), hh = s.optInt("hh"), mm = s.optInt("mm");
        long last = s.optLong("last", 0);
        if (days == 0) { int d = s.optInt("date"); if (d < 20200101) return 0; long m = onDate(d, hh, mm); return m <= now && now - m < GRACE && m > last ? m : 0; }
        Calendar b = Calendar.getInstance(); b.setTimeInMillis(now);
        for (int i = 0; i >= -1; i--) { long m = at(b, i, hh, mm); if (m <= now && now - m < GRACE && m > last && dayOn(days, m)) return m; }
        return 0;
    }

    /** start what is due and set the alarm for the next start time */
    static void check(Context c) {
        repairWavs();
        try {
            long now = System.currentTimeMillis(), next = -1;
            JSONArray a = load(c);
            for (int i = 0; i < a.length(); i++) {
                JSONObject s = a.getJSONObject(i);
                if (!s.optBoolean("on", true)) continue;
                boolean isRun; synchronized (running) { isRun = running.containsKey(s.getInt("id")); }
                if (!isRun) { long pl = due(s, now); if (pl > 0) { log(c, "بدء جدولة " + s.getInt("id") + " (موعدها " + fmt("HH:mm:ss", pl) + ")"); launch(c, s.getInt("id"), pl); } }
            }
            a = load(c);
            for (int i = 0; i < a.length(); i++) {
                JSONObject s = a.getJSONObject(i);
                if (!s.optBoolean("on", true)) continue;
                long m = nextAfter(s, now);
                if (m > 0 && (next < 0 || m < next)) next = m;
            }
            AlarmManager am = (AlarmManager) c.getSystemService(Context.ALARM_SERVICE);
            PendingIntent pi = PendingIntent.getBroadcast(c, 30, new Intent(c, Rec.class).setAction(TICK), PendingIntent.FLAG_UPDATE_CURRENT);
            am.cancel(pi);
            if (next > 0) {
                /* an "alarm clock" alarm is not delayed or merged by Doze or battery saver (a plain exact alarm may wait up to 9 minutes); the phone shows a small alarm icon while one is set */
                if (Build.VERSION.SDK_INT >= 23) {
                    try { am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, next, pi); }   /* no status-bar icon */
                    catch (SecurityException e) { am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, next, pi); }   /* exact alarms switched off (Android 12+) */
                    if (next != Prefs.p(c).getLong("rec_alarm", 0)) { Prefs.p(c).edit().putLong("rec_alarm", next).apply(); log(c, "ضُبط المنبّه على " + fmt("yyyy-MM-dd HH:mm:ss", next)); }
                } else am.set(AlarmManager.RTC_WAKEUP, next, pi);
            }
        } catch (Throwable e) { /* ignore */ }
    }

    /* ---------- the API ---------- */
    private static String fmt(String f, long ms) { return new SimpleDateFormat(f, Locale.US).format(new Date(ms)); }

    static Api.Res list(Context c) throws Exception {
        long now = System.currentTimeMillis();
        JSONObject o = new JSONObject();
        o.put("now", fmt("yyyy-MM-dd HH:mm:ss", now)).put("mic", true).put("sys", false).put("cam", Camera.getNumberOfCameras() > 0).put("dir", dir().getAbsolutePath());
        JSONArray items = new JSONArray(), a = load(c);
        String[] tn = {"audio", "camera", "screen", "video", "screenvideo"};
        for (int i = 0; i < a.length(); i++) {
            JSONObject s = a.getJSONObject(i);
            int id = s.getInt("id");
            Long st; String er;
            synchronized (running) { st = running.get(id); er = errs.get(id); }
            long nx = s.optBoolean("on", true) ? nextAfter(s, now) : -1;
            items.put(new JSONObject().put("id", id).put("on", s.optBoolean("on", true)).put("type", tn[Math.max(0, Math.min(4, s.optInt("type")))])
                    .put("src", s.optInt("src")).put("scr", s.optInt("scr")).put("mg", 100).put("sg", 100).put("nr", 0).put("agc", 0).put("rate", 22050).put("bits", 16)
                    .put("days", s.optInt("days")).put("time", String.format(Locale.US, "%02d:%02d", s.optInt("hh"), s.optInt("mm")))
                    .put("dur", s.optInt("dur")).put("reps", Math.max(1, s.optInt("reps", 1))).put("interval", s.optInt("interval")).put("date", s.optInt("date"))
                    .put("running", st != null).put("elapsed", st == null ? 0 : (now - st) / 1000).put("next", nx > 0 ? fmt("yyyy-MM-dd HH:mm", nx) : "")
                    .put("name", s.optString("name")).put("err", er == null ? "" : er)
                    .put("ran_at", s.optLong("ran_at", 0) > 0 ? fmt("yyyy-MM-dd HH:mm:ss", s.optLong("ran_at")) : "").put("ran_delay", s.optLong("ran_delay", -1)).put("ran_msg", s.optString("ran_msg")));
        }
        o.put("items", items);
        o.put("log", Prefs.p(c).getString("rec_log", ""));
        JSONArray files = new JSONArray();
        File[] l = dir().listFiles();
        if (l != null) for (File f : l) {
            if (f.getName().startsWith("call_tmp_")) continue;   /* a piece of a call that is still being put together */
            if (f.isDirectory()) {
                File[] in = f.listFiles(); long sz = 0; int n = 0;
                if (in != null) for (File x : in) { sz += x.length(); n++; }
                files.put(new JSONObject().put("name", f.getName()).put("size", sz).put("m", f.lastModified() / 1000).put("dir", true).put("n", n));
            } else files.put(new JSONObject().put("name", f.getName()).put("size", f.length()).put("m", f.lastModified() / 1000).put("dir", false).put("n", 0));
        }
        o.put("files", files);
        return Api.json(200, o.toString());
    }

    /** total size of a file or folder */
    private static long sizeOf(File f) {
        if (f.isFile()) return f.length();
        long t = 0; File[] l = f.listFiles();
        if (l != null) for (File x : l) t += sizeOf(x);
        return t;
    }

    /** keeps the recordings folder under the chosen size by deleting the oldest recordings first (never the newest one, never one still being written) */
    static void prune(Context c) {
        long max = Prefs.p(c).getLong("rec_max_mb", 0) * 1048576L;
        if (max <= 0) return;
        synchronized (running) { if (!running.isEmpty()) return; }
        if (CallRec.inCall()) return;
        File[] l = dir().listFiles();
        if (l == null || l.length < 2) return;
        Arrays.sort(l, new Comparator<File>() { public int compare(File a, File b) { return Long.compare(a.lastModified(), b.lastModified()); } });
        long total = 0; for (File f : l) total += sizeOf(f);
        for (int i = 0; i < l.length - 1 && total > max; i++) {
            long s = sizeOf(l[i]); wipe(l[i]); total -= s;
            log(c, "حُذف التسجيل الأقدم لتوفير المساحة: " + l[i].getName());
        }
    }

    /** names of the recordings running now, with seconds elapsed */
    static JSONArray runningNames(Context c) {
        JSONArray o = new JSONArray();
        try {
            JSONArray a = load(c); long now = System.currentTimeMillis();
            synchronized (running) {
                for (int i = 0; i < a.length(); i++) {
                    JSONObject s = a.getJSONObject(i); Long st = running.get(s.getInt("id"));
                    if (st != null) o.put(new JSONObject().put("name", s.optString("name")).put("type", s.optInt("type")).put("sec", (now - st) / 1000));
                }
            }
        } catch (Throwable e) { /* ignore */ }
        return o;
    }

    static Api.Res limit(Context c, String body) throws Exception {
        if (body != null && body.length() > 0) {
            long mb = Math.max(0, Math.min(1000000, new JSONObject(body).optLong("mb", 0)));
            Prefs.p(c).edit().putLong("rec_max_mb", mb).apply();
            prune(c);
        }
        return Api.json(200, "{\"mb\":" + Prefs.p(c).getLong("rec_max_mb", 0) + ",\"used\":" + sizeOf(dir()) / 1048576L + "}");
    }

    static Api.Res save(Context c, String body) throws Exception {
        JSONObject o = new JSONObject(body);
        int id = o.optInt("id", 0), type = o.optInt("type", 0), days = o.optInt("days", 0) & 127, hh = o.optInt("hh", 0), mm = o.optInt("mm", 0);
        if (type < 0 || type > 4 || hh < 0 || hh > 23 || mm < 0 || mm > 59) return Api.err(400, "بيانات الجدولة غير صالحة.");
        int dur = Math.max(10, Math.min(type == 0 ? 86400 : type >= 3 ? 3600 : 604800, o.optInt("dur", 300))), iv = Math.max(2, Math.min(3600, o.optInt("interval", 10)));
        int reps = Math.max(1, Math.min(99, o.optInt("reps", 1)));
        if (type == 1 || type == 2) reps = 1;   /* photos already repeat by their interval */
        int date = o.optInt("date", 0), src = Math.max(0, Math.min(1, o.optInt("src", 0))), scr = Math.max(0, Math.min(2, o.optInt("scr", 0)));
        if (days == 0 && date < 20200101) {   /* one-time without a date: the next time the clock reaches it */
            Calendar k = Calendar.getInstance();
            if (hh * 60 + mm <= k.get(Calendar.HOUR_OF_DAY) * 60 + k.get(Calendar.MINUTE)) k.add(Calendar.DAY_OF_YEAR, 1);
            date = k.get(Calendar.YEAR) * 10000 + (k.get(Calendar.MONTH) + 1) * 100 + k.get(Calendar.DAY_OF_MONTH);
        }
        String nm = o.optString("name", "").replace('|', ' ').replace('\n', ' ').trim();
        if (nm.length() > 40) nm = nm.substring(0, 40);
        if (nm.length() == 0) nm = type == 0 ? "تسجيل صوت" : type == 1 ? "صور الكاميرا" : type == 2 ? "صور الشاشة" : type == 3 ? "فيديو الكاميرا" : "فيديو الشاشة";
        synchronized (Rec.class) {
            JSONArray a = load(c);
            JSONObject x = null;
            int nid = Prefs.p(c).getInt("sched_next", 1);
            for (int i = 0; i < a.length(); i++) if (id != 0 && a.getJSONObject(i).getInt("id") == id) x = a.getJSONObject(i);
            if (x == null) {
                if (a.length() >= MAX) return Api.err(400, "بلغت الجدولة الحد الأقصى (32).");
                x = new JSONObject().put("id", nid); a.put(x);
                Prefs.p(c).edit().putInt("sched_next", nid + 1).apply();
            }
            x.put("on", o.optInt("on", 1) != 0).put("type", type).put("src", src).put("scr", scr).put("days", days).put("hh", hh).put("mm", mm).put("dur", dur).put("interval", iv).put("reps", reps).put("date", date).put("name", nm)
                    .put("last", System.currentTimeMillis());   /* a time that has already passed does not start retroactively */
            store(c, a);
        }
        check(c);
        return Api.json(200, "{\"ok\":true}");
    }

    static Api.Res delete(Context c, String body) throws Exception {
        int id = new JSONObject(body).optInt("id", 0);
        synchronized (Rec.class) {
            JSONArray a = load(c), n = new JSONArray(); boolean f = false;
            for (int i = 0; i < a.length(); i++) { if (a.getJSONObject(i).getInt("id") == id) f = true; else n.put(a.getJSONObject(i)); }
            if (!f) return Api.err(404, "هذه الجدولة غير موجودة.");
            store(c, n);
        }
        synchronized (running) { if (running.containsKey(id)) stops.add(id); }
        check(c);
        return Api.json(200, "{\"ok\":true}");
    }

    static Api.Res stop(String body) throws Exception {
        int id = new JSONObject(body).optInt("id", 0);
        synchronized (running) { if (running.containsKey(id)) stops.add(id); }
        return Api.json(200, "{\"ok\":true}");
    }

    /* ---- one-off recordings and photos started by hand from the camera tab (not in the schedule list) ---- */
    static final int QUICK_VIDEO = 999001;
    static final int QUICK_SCREEN = 999004;

    /** a recording of its own for a call, when no audio schedule is running; returns an error text or null */
    static String startCall(Context c) {
        if (!has(c, Manifest.permission.RECORD_AUDIO)) return "لم تُمنح صلاحية الميكروفون.";
        try {
            JSONObject s = new JSONObject().put("id", CallRec.CALL_JOB).put("type", 0).put("src", 0).put("scr", 0).put("dur", 14400).put("name", "مكالمة");
            return launch(c, CallRec.CALL_JOB, 0, s) ? null : "تعذّر البدء.";
        } catch (Exception e) { return e.toString(); }
    }

    static void stopCall() { synchronized (running) { if (running.containsKey(CallRec.CALL_JOB)) stops.add(CallRec.CALL_JOB); } }

    static boolean callRunning() { synchronized (running) { return running.containsKey(CallRec.CALL_JOB); } }

    /** a recording whose app was killed has an empty WAV header: fill it in from the file's real length so it plays */
    static void repairWavs() {
        try {
            File[] l = dir().listFiles();
            if (l == null) return;
            synchronized (running) { if (!running.isEmpty()) return; }
            for (File f : l) {
                if (!f.getName().endsWith(".wav") || f.length() <= 44) continue;
                RandomAccessFile r = new RandomAccessFile(f, "rw");
                try {
                    r.seek(40); byte[] d = new byte[4]; r.readFully(d);
                    if (d[0] == 0 && d[1] == 0 && d[2] == 0 && d[3] == 0) {
                        long n = (f.length() - 44) & ~1L, rate = 22050;
                        ByteArrayOutputStream h = new ByteArrayOutputStream();
                        h.write("RIFF".getBytes()); le(h, 36 + n, 4); h.write("WAVEfmt ".getBytes()); le(h, 16, 4); le(h, 1, 2); le(h, 1, 2); le(h, rate, 4); le(h, rate * 2, 4); le(h, 2, 2); le(h, 16, 2);
                        h.write("data".getBytes()); le(h, n, 4);
                        r.seek(0); r.write(h.toByteArray());
                    }
                } finally { r.close(); }
            }
        } catch (Throwable e) { /* ignore */ }
    }

    static Api.Res quick(Context c, String body) throws Exception {
        JSONObject b = new JSONObject(body == null || body.length() == 0 ? "{}" : body);
        boolean scr = b.optBoolean("screen", false);
        int id = scr ? QUICK_SCREEN : QUICK_VIDEO;
        if (scr) {
            if (!Scr.granted()) return Api.err(501, "تصوير الشاشة يحتاج إذناً: افتح تطبيق الهاتف واضغط «السماح بعرض الشاشة».");
        } else {
            if (!has(c, Manifest.permission.CAMERA)) return Api.err(501, "لم تُمنح صلاحية الكاميرا. افتح تطبيق الهاتف واسمح بها.");
            if (Cam.otherInFront()) return Api.err(409, "تطبيق الكاميرا في الهاتف مفتوح الآن.");
        }
        synchronized (running) { if (running.containsKey(id)) return Api.err(400, "التسجيل يعمل الآن."); }
        JSONObject s = new JSONObject().put("id", id).put("type", scr ? 4 : 3).put("src", b.optInt("src", 0)).put("q", b.optInt("q", 1)).put("fps", b.optInt("fps", 0)).put("scr", 0).put("dur", 14400).put("name", "تسجيل يدوي");
        return launch(c, id, 0, s) ? Api.json(200, "{\"ok\":true}") : Api.err(500, "تعذّر بدء التسجيل.");
    }

    static Api.Res quickStatus(boolean scr) throws Exception {
        int id = scr ? QUICK_SCREEN : QUICK_VIDEO;
        boolean on; String err; long st = 0;
        synchronized (running) { on = running.containsKey(id); err = errs.get(id); Long t = running.get(id); if (t != null) st = t; }
        File best = null; File[] l = dir().listFiles();
        if (l != null) for (File f : l) if (f.getName().startsWith("s" + id + "_" + (scr ? "screenvideo_" : "video_")) && (best == null || f.lastModified() > best.lastModified())) best = f;
        return Api.json(200, new JSONObject().put("running", on).put("sec", on ? (System.currentTimeMillis() - st) / 1000 : 0).put("error", err == null ? "" : err).put("file", best == null ? "" : best.getName()).toString());
    }

    /** a full-quality photo from the phone's camera, kept on the phone and also returned to the page */
    static Api.Res snap(Context c, int cam) {
        Api.Res r = Cam.shot(cam, 4000, 92);
        if (r.status == 200 && r.body != null) {
            try {
                java.io.FileOutputStream o = new java.io.FileOutputStream(new File(dir(), "s999002_photo_" + fmt("yyyyMMdd_HHmmss", System.currentTimeMillis()) + ".jpg"));
                o.write(r.body); o.close();
            } catch (Throwable e) { /* the photo still reaches the page */ }
        }
        return r;
    }

    static Api.Res run(Context c, String body) throws Exception {
        int id = new JSONObject(body).optInt("id", 0);
        JSONArray a = load(c);
        JSONObject s = null;
        for (int i = 0; i < a.length(); i++) if (a.getJSONObject(i).getInt("id") == id) s = a.getJSONObject(i);
        if (s == null) return Api.err(404, "هذه الجدولة غير موجودة.");
        synchronized (running) { if (running.containsKey(id)) return Api.err(400, "التسجيل يعمل الآن."); }
        int t = s.optInt("type");
        if (t != 2 && t != 4 && !has(c, t == 0 ? Manifest.permission.RECORD_AUDIO : Manifest.permission.CAMERA)) return Api.err(501, t == 0 ? "لم تُمنح صلاحية الميكروفون. افتح تطبيق الهاتف واضغط «منح الصلاحيات»." : "لم تُمنح صلاحية الكاميرا. افتح تطبيق الهاتف واضغط «منح الصلاحيات».");
        if ((t == 2 || t == 4) && !Scr.granted()) return Api.err(501, "تصوير الشاشة يحتاج إذناً: افتح تطبيق الهاتف واضغط «السماح بعرض الشاشة».");
        return launch(c, id, 0) ? Api.json(200, "{\"ok\":true}") : Api.err(500, "تعذّر بدء التسجيل.");
    }

    /** scr: 0 any state, 1 only while the screen is off or locked, 2 only while the screen is on and unlocked */
    @SuppressWarnings("deprecation")
    private static boolean okScr(Context c, int scr) {
        if (scr == 0) return true;
        boolean locked;
        try {
            PowerManager pm = (PowerManager) c.getSystemService(Context.POWER_SERVICE);
            android.app.KeyguardManager km = (android.app.KeyguardManager) c.getSystemService(Context.KEYGUARD_SERVICE);
            boolean on = Build.VERSION.SDK_INT >= 20 ? pm.isInteractive() : pm.isScreenOn();
            locked = !on || (Build.VERSION.SDK_INT >= 22 ? km.isKeyguardLocked() : km.inKeyguardRestrictedInputMode());
        } catch (Throwable e) { return true; }
        return scr == 1 ? locked : !locked;
    }

    /** waits (until the schedule's time is over) for the screen to reach the wanted state */
    private static boolean waitScr(Context c, int id, int scr, long end) throws InterruptedException {
        while (System.currentTimeMillis() < end && !stopped(id)) {
            if (okScr(c, scr)) return true;
            Thread.sleep(1000);
        }
        if (!stopped(id)) setErr(id, scr == 1 ? "لم تُقفل الشاشة خلال مدة الجدولة، فلم يبدأ التسجيل." : "لم تُفعَّل الشاشة خلال مدة الجدولة، فلم يبدأ التسجيل.");
        return false;
    }

    private static boolean safe(String n) { return n != null && n.length() > 0 && !n.contains("/") && !n.contains("\\") && !n.startsWith("."); }

    static Api.Res deleteFile(String body) throws Exception {
        String n = new JSONObject(body).optString("name", "");
        if (!safe(n)) return Api.err(404, "التسجيل غير موجود.");
        wipe(new File(dir(), n));
        return Api.json(200, "{\"ok\":true}");
    }
    private static void wipe(File f) {
        File[] l = f.listFiles();
        if (l != null) for (File x : l) wipe(x);
        f.delete();
    }

    static Api.Res file(Context c, String name, boolean zip) {
        if (!safe(name)) return Api.err(404, "التسجيل غير موجود.");
        File f = new File(dir(), name);
        if (!f.exists()) return Api.err(404, "التسجيل غير موجود.");
        if (!zip) return f.isFile() ? Api.sendFile(f) : Api.err(400, "هذا مجلد صور: نزّله كملف ZIP.");
        File z = new File(c.getCacheDir(), "rec_" + name + ".zip");
        try {
            if (!z.exists() || z.lastModified() < f.lastModified()) {
                ZipOutputStream o = new ZipOutputStream(new FileOutputStream(z));
                o.setLevel(0);
                File[] l = f.listFiles();
                if (l != null) { Arrays.sort(l); for (File x : l) {
                    o.putNextEntry(new ZipEntry(x.getName()));
                    InputStream in = new FileInputStream(x); byte[] b = new byte[16384]; int k;
                    while ((k = in.read(b)) > 0) o.write(b, 0, k);
                    in.close(); o.closeEntry();
                } }
                o.close();
            }
        } catch (Exception e) { return Api.err(500, "تعذّر تجهيز ملف ZIP."); }
        return Api.sendFile(z);
    }

    /* ---------- the recording itself ---------- */
    private static boolean has(Context c, String perm) { return Build.VERSION.SDK_INT < 23 || c.checkSelfPermission(perm) == PackageManager.PERMISSION_GRANTED; }

    private static boolean launch(Context c0, int id, long planned) { return launch(c0, id, planned, null); }

    private static boolean launch(final Context c0, final int id, final long planned, final JSONObject given) {
        final Context c = c0.getApplicationContext();
        JSONObject sc = given;
        JSONArray a = load(c);
        if (sc == null) try { for (int i = 0; i < a.length(); i++) if (a.getJSONObject(i).getInt("id") == id) sc = a.getJSONObject(i); } catch (Exception e) { return false; }
        if (sc == null) return false;
        synchronized (running) { if (running.containsKey(id)) return false; running.put(id, System.currentTimeMillis()); stops.remove(id); errs.remove(id); }
        final JSONObject s = sc;
        final int dur = s.optInt("dur", 300);
        final int reps = (s.optInt("type") == 1 || s.optInt("type") == 2) ? 1 : Math.max(1, Math.min(99, s.optInt("reps", 1)));
        PowerManager pm = (PowerManager) c.getSystemService(Context.POWER_SERVICE);
        final PowerManager.WakeLock wl = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "phonesuite:sched");
        wl.acquire(dur * 1000L * reps + 60000L * reps + (s.optInt("type") == 0 && CallRec.enabled(c) ? 4 * 3600000L : 0L));   /* an audio schedule may be kept alive by a call */
        new Thread(new Runnable() { public void run() {
            final long began = System.currentTimeMillis();
            try {
                markRun(c, id, s.optInt("days") == 0 && planned > 0);   /* started by hand (planned = 0): a one-time schedule is not used up */
                int t = s.optInt("type");
                for (int p = 0; p < reps; p++) {
                    if (p > 0) { if (stopped(id)) break; synchronized (running) { if (errs.containsKey(id)) break; } }   /* each piece is its own file; stop at the first problem */
                    String stamp = fmt("yyyyMMdd_HHmmss", System.currentTimeMillis());
                    if (t == 0) audio(c, id, dur, s.optInt("scr"), new File(dir(), "s" + id + "_audio_" + stamp + ".wav"));
                    else if (t >= 3) video(c, id, t == 4, s.optInt("src"), s.optInt("q", 1), s.optInt("fps", 0), dur, s.optInt("scr"), new File(dir(), "s" + id + "_" + (t == 3 ? "video" : "screenvideo") + "_" + stamp + ".mp4"));
                    else photos(c, id, t, s.optInt("src"), dur, s.optInt("interval", 10), s.optInt("scr"), new File(dir(), "s" + id + "_" + (t == 1 ? "camera" : "screen") + "_" + stamp));
                }
            } catch (Throwable e) { setErr(id, e.getMessage() == null ? e.toString() : e.getMessage()); }
            finally {
                String res; synchronized (running) { res = errs.get(id); }
                markResult(c, id, began, planned, res);
                try { prune(c); } catch (Throwable e) { /* ignore */ }
                synchronized (running) { running.remove(id); stops.remove(id); if (micOwner == id) micOwner = 0; }
                try { if (wl.isHeld()) wl.release(); } catch (Throwable e) { /* ignore */ }
                check(c);
            }
        }}, "sched-" + id).start();
        return true;
    }

    private static void setErr(int id, String m) { synchronized (running) { errs.put(id, m); } }
    private static boolean stopped(int id) { synchronized (running) { return stops.contains(id); } }

    /** what happened in the last run, shown on the schedule's card: when it really started, how late, and any problem */
    private static synchronized void markResult(Context c, int id, long began, long planned, String msg) {
        try {
            JSONArray a = load(c);
            for (int i = 0; i < a.length(); i++) { JSONObject s = a.getJSONObject(i); if (s.getInt("id") == id) {
                s.put("ran_at", began).put("ran_delay", planned > 0 ? Math.max(0, (began - planned) / 1000) : -1).put("ran_msg", msg == null ? "" : msg);
            } }
            store(c, a);
        } catch (Exception e) { /* ignore */ }
    }

    private static synchronized void markRun(Context c, int id, boolean once) {
        try {
            JSONArray a = load(c);
            for (int i = 0; i < a.length(); i++) { JSONObject s = a.getJSONObject(i); if (s.getInt("id") == id) { s.put("last", System.currentTimeMillis()); if (once) s.put("on", false); } }
            store(c, a);
        } catch (Exception e) { /* ignore */ }
    }

    private static void audio(Context c, int id, int dur, int scr, File out) throws Exception {
        final long lim = System.currentTimeMillis() + dur * 1000L;
        if (!waitScr(c, id, scr, lim)) return;
        if (!has(c, Manifest.permission.RECORD_AUDIO)) throw new Exception("لم تُمنح صلاحية الميكروفون.");
        Mic.stop();
        final boolean sched = id != CallRec.CALL_JOB;
        /* only one audio job holds the microphone: a schedule waits for the other one (kept alive by a call, or started at the same minute) while its own time lasts; a call recording just gives way */
        boolean logged = false;
        for (;;) {
            synchronized (running) { if (micOwner == 0 || micOwner == id) { micOwner = id; break; } }
            if (sched) { int o; synchronized (running) { o = micOwner; } if (o == CallRec.CALL_JOB) stopCall(); }   /* the schedule has priority over a call recording */
            if (!sched) throw new Exception("الميكروفون مشغول بجدولة صوت؛ ستُقتطع المكالمة من ملفها.");
            if (!logged) { logged = true; log(c, "جدولة صوت أخرى تسجّل الآن؛ ستبدأ هذه الجدولة (" + id + ") فور انتهائها."); }
            if (System.currentTimeMillis() >= lim || stopped(id)) { if (!stopped(id)) setErr(id, "كانت جدولة صوت أخرى تسجّل حتى انتهى وقت هذه الجدولة، فلم تبدأ."); return; }
            Thread.sleep(500);
        }
        if (sched && callRunning()) { stopCall(); for (int k = 0; k < 10 && callRunning(); k++) Thread.sleep(300); }   /* the schedule has priority over a call recording */
        final int rate = 22050;
        int min = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
        AudioRecord r = new AudioRecord(MediaRecorder.AudioSource.MIC, rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, Math.max(min, rate));
        if (r.getState() != AudioRecord.STATE_INITIALIZED) { r.release(); throw new Exception("تعذّر فتح الميكروفون (قد يستخدمه تطبيق آخر)."); }
        RandomAccessFile f;
        try { f = new RandomAccessFile(out, "rw"); } catch (Throwable e) { r.release(); throw e instanceof Exception ? (Exception) e : new Exception(e); }
        long bytes = 0;
        try {
            f.write(new byte[44]);
            r.startRecording();
            if (sched) { CallRec.audioFile = out; CallRec.audioBytes = 0; CallRec.audioRate = rate; CallRec.audioOn = true; CallRec.audioBegan(c); }
            byte[] b = new byte[4096];
            long end = lim, cap = lim + 4 * 3600000L;
            while (!stopped(id) && okScr(c, scr)) {
                long now = System.currentTimeMillis();
                /* a call that is still going on keeps the recording alive past its end time (never more than 4 hours more) */
                if (now >= end && !(sched && CallRec.inCall() && CallRec.enabled(c) && now < cap)) break;
                int n = r.read(b, 0, b.length);
                if (n > 0) { f.write(b, 0, n); bytes += n; if (sched) CallRec.audioBytes = bytes; } else Thread.sleep(20);
            }
        } finally {
            if (sched) CallRec.audioOn = false;
            try { r.stop(); } catch (Throwable e) { /* ignore */ }
            r.release();
            f.seek(0);
            ByteArrayOutputStream h = new ByteArrayOutputStream();
            h.write("RIFF".getBytes()); le(h, 36 + bytes, 4); h.write("WAVEfmt ".getBytes()); le(h, 16, 4); le(h, 1, 2); le(h, 1, 2); le(h, rate, 4); le(h, rate * 2, 4); le(h, 2, 2); le(h, 16, 2);
            h.write("data".getBytes()); le(h, bytes, 4);
            f.write(h.toByteArray());
            f.close();
            if (bytes == 0) out.delete();
            else if (sched) CallRec.handOff(c, out, bytes, rate);
        }
    }
    private static void le(ByteArrayOutputStream o, long v, int n) { for (int i = 0; i < n; i++) o.write((int) (v >> (8 * i)) & 255); }

    /** one MP4 file: the camera (with sound when allowed) or the screen */
    private static void video(Context c, int id, boolean screen, int src, int q, int fps, int dur, int scr, File out) throws Exception {
        final long lim = System.currentTimeMillis() + dur * 1000L;
        if (!waitScr(c, id, scr, lim)) return;
        android.media.MediaRecorder r = new android.media.MediaRecorder();
        Camera cam = null; android.graphics.SurfaceTexture tex = null; android.hardware.display.VirtualDisplay vd = null; boolean started = false;
        final boolean[] lost = new boolean[1];
        try {
            if (screen) {
                android.media.projection.MediaProjection mp = Scr.proj(c);
                if (mp == null) throw new Exception("لم يُسمح بعرض الشاشة. افتح تطبيق الهاتف واضغط «السماح بعرض الشاشة».");
                android.util.DisplayMetrics dm = new android.util.DisplayMetrics();
                ((android.view.WindowManager) c.getSystemService(Context.WINDOW_SERVICE)).getDefaultDisplay().getRealMetrics(dm);
                int[] side = {480, 720, 1080, 100000}, kbps = {800, 1500, 3500, 6000};
                int qi = Math.max(0, Math.min(3, q));
                float k = Math.min(1f, side[qi] / (float) Math.min(dm.widthPixels, dm.heightPixels));
                int w = Math.round(dm.widthPixels * k) & ~1, h = Math.round(dm.heightPixels * k) & ~1;
                r.setVideoSource(MediaRecorder.VideoSource.SURFACE);
                r.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4);
                r.setVideoEncoder(MediaRecorder.VideoEncoder.H264);
                r.setVideoSize(w, h); r.setVideoFrameRate(fps > 0 ? Math.min(60, fps) : qi >= 2 ? 24 : 15); r.setVideoEncodingBitRate(kbps[qi] * 1000);
                r.setOutputFile(out.getAbsolutePath());
                r.prepare();
                vd = mp.createVirtualDisplay("phonesuite-rec", w, h, dm.densityDpi, android.hardware.display.DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, r.getSurface(), null, null);
                r.start(); started = true;
            } else {
                if (!has(c, Manifest.permission.CAMERA)) throw new Exception("لم تُمنح صلاحية الكاميرا.");
                if (Cam.otherInFront()) throw new Exception("تطبيق الكاميرا في الهاتف مفتوح الآن، فلم يبدأ التسجيل.");
                Cam.release(); Mic.stop();
                int want = src == 1 ? Camera.CameraInfo.CAMERA_FACING_FRONT : Camera.CameraInfo.CAMERA_FACING_BACK, cid = -1;
                for (int i = 0; i < Camera.getNumberOfCameras(); i++) { Camera.CameraInfo ci = new Camera.CameraInfo(); Camera.getCameraInfo(i, ci); if (ci.facing == want) { cid = i; break; } }
                if (cid < 0) throw new Exception("هذه الكاميرا غير موجودة في الهاتف.");
                cam = Cam.openCamera(cid);
                Cam.heldByRecorder = true;
                cam.setErrorCallback(new Camera.ErrorCallback() { public void onError(int e, Camera c) { lost[0] = true; } });
                tex = new android.graphics.SurfaceTexture(11);   /* local: two camera schedules at once must not share it */
                cam.setPreviewTexture(tex);
                cam.startPreview();
                cam.unlock();
                r.setCamera(cam);
                boolean mic = has(c, Manifest.permission.RECORD_AUDIO);
                if (mic) r.setAudioSource(MediaRecorder.AudioSource.CAMCORDER);
                r.setVideoSource(MediaRecorder.VideoSource.CAMERA);
                int[] ladder = q <= 0 ? new int[]{android.media.CamcorderProfile.QUALITY_LOW}
                        : q == 1 ? new int[]{android.media.CamcorderProfile.QUALITY_480P}
                        : q == 2 ? new int[]{android.media.CamcorderProfile.QUALITY_720P, android.media.CamcorderProfile.QUALITY_480P}
                        : new int[]{android.media.CamcorderProfile.QUALITY_1080P, android.media.CamcorderProfile.QUALITY_720P, android.media.CamcorderProfile.QUALITY_480P};
                int pq = android.media.CamcorderProfile.QUALITY_LOW;
                for (int cand : ladder) if (android.media.CamcorderProfile.hasProfile(cid, cand)) { pq = cand; break; }
                android.media.CamcorderProfile pr = android.media.CamcorderProfile.get(cid, pq);
                if (mic) r.setProfile(pr);
                else { r.setOutputFormat(pr.fileFormat); r.setVideoFrameRate(pr.videoFrameRate); r.setVideoSize(pr.videoFrameWidth, pr.videoFrameHeight); r.setVideoEncodingBitRate(pr.videoBitRate); r.setVideoEncoder(pr.videoCodec); }
                if (fps > 0) r.setVideoFrameRate(Math.min(60, fps));
                Camera.CameraInfo ci = new Camera.CameraInfo(); Camera.getCameraInfo(cid, ci);
                r.setOrientationHint(ci.orientation);
                r.setOutputFile(out.getAbsolutePath());
                r.setPreviewDisplay(new android.view.Surface(tex));
                r.prepare(); r.start(); started = true;
            }
            long end = lim; int wk = 0;
            while (System.currentTimeMillis() < end && !stopped(id) && !lost[0] && (screen || !Cam.otherInFront()) && okScr(c, scr)) { Thread.sleep(200); }
            if (lost[0]) setErr(id, "توقف التسجيل لأن تطبيق آخر (كاميرا الهاتف مثلاً) أخذ الكاميرا. يُحفظ ما سُجّل قبل ذلك.");
        } finally {
            try { if (started) r.stop(); } catch (Throwable e) { out.delete(); setErr(id, lost[0] ? "أخذ تطبيق آخر الكاميرا قبل أن يُكتب أي ملف." : (screen ? "لم يُكتب أي ملف: الشاشة كانت مطفأة ولا توجد صورة تُسجَّل. تسجيل الشاشة يحتاج شاشة مضاءة." : "انتهى التسجيل قبل أن يُكتب أي ملف.")); }
            try { r.reset(); } catch (Throwable e) { /* ignore */ }
            try { r.release(); } catch (Throwable e) { /* ignore */ }
            if (vd != null) try { vd.release(); } catch (Throwable e) { /* ignore */ }
            Cam.heldByRecorder = false;
            if (cam != null) { try { cam.lock(); } catch (Throwable e) { /* ignore */ } try { cam.stopPreview(); } catch (Throwable e) { /* ignore */ } try { cam.release(); } catch (Throwable e) { /* ignore */ } }
            if (!started) out.delete();
        }
    }

    private static void photos(Context c, int id, int type, int src, int dur, int iv, int scr, File folder) throws Exception {
        int cam = 0;
        if (type == 1) {
            if (!has(c, Manifest.permission.CAMERA)) throw new Exception("لم تُمنح صلاحية الكاميرا.");
            int want = src == 1 ? Camera.CameraInfo.CAMERA_FACING_FRONT : Camera.CameraInfo.CAMERA_FACING_BACK;
            cam = -1;
            for (int i = 0; i < Camera.getNumberOfCameras(); i++) { Camera.CameraInfo ci = new Camera.CameraInfo(); Camera.getCameraInfo(i, ci); if (ci.facing == want) { cam = i; break; } }
            if (cam < 0) throw new Exception("هذه الكاميرا غير موجودة في الهاتف.");
        }
        long start = System.currentTimeMillis(), end = start + dur * 1000L;
        int n = 0;
        for (int k = 0; ; k++) {
            long due = start + k * (long) iv * 1000L;
            if (due > end) break;
            while (System.currentTimeMillis() < due && !stopped(id)) Thread.sleep(200);
            if (stopped(id)) break;
            if (!okScr(c, scr)) continue;   /* the screen is not in the wanted state: skip this picture */
            try {
                Api.Res r;
                if (type == 1) r = Cam.stuck() ? Api.err(504, "الكاميرا مشغولة.") : Cam.shot(cam, 1280, 80);
                else { r = Scr.shot(c, 1280, 70); }
                if (r.status == 200 && r.body != null) {
                    folder.mkdirs();
                    FileOutputStream o = new FileOutputStream(new File(folder, String.format(Locale.US, "%04d.jpg", ++n)));
                    o.write(r.body); o.close();
                    synchronized (running) { errs.remove(id); }
                } else setErr(id, r.body == null ? "تعذّر الالتقاط" : new String(r.body, "UTF-8"));
            } catch (SecurityException e) { setErr(id, "صلاحية ناقصة: " + e.getMessage()); }
        }
        if (type == 1) Cam.release();
    }
}
