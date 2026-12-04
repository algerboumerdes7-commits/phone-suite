package org.phonesuite.helper;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.telephony.TelephonyManager;
import org.json.JSONObject;
import java.io.File;
import java.io.RandomAccessFile;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * Automatic call recording (microphone only, so the other side is clear only on speaker).
 * A running audio schedule has priority and is never opened twice: the call is cut out of its file when the call ends.
 * With no schedule running, the call gets a recording of its own.
 */
public class CallRec extends BroadcastReceiver {
    static final int CALL_JOB = 999003;

    /* the audio schedule that is recording right now (set by Rec.audio) */
    static volatile File audioFile;
    static volatile long audioBytes;
    static volatile boolean audioOn;
    static volatile int audioRate = 22050;

    private static volatile boolean inCall;
    private static boolean outgoing;
    private static String number = "";
    private static long callStart;
    private static long segStart = -1;   /* byte position in the schedule's file where the call began */

    static boolean enabled(Context c) { return Prefs.p(c).getBoolean("callrec", false); }
    static boolean inCall() { return inCall; }

    private static String name(String kind, String num, long ms) {
        String n = num == null ? "" : num.replaceAll("[^0-9+]", "");
        return "call_" + kind + "_" + (n.length() == 0 ? "unknown" : n) + "_" + new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(new Date(ms));
    }

    @Override public void onReceive(Context c, Intent i) {
        try {
            String a = i.getAction();
            if (!enabled(c)) {   /* switched off: ignore new calls, but still close one that was in progress */
                if (inCall && TelephonyManager.ACTION_PHONE_STATE_CHANGED.equals(a) && TelephonyManager.EXTRA_STATE_IDLE.equals(i.getStringExtra(TelephonyManager.EXTRA_STATE))) end(c.getApplicationContext());
                return;
            }
            if (Intent.ACTION_NEW_OUTGOING_CALL.equals(a)) { outgoing = true; String n = i.getStringExtra(Intent.EXTRA_PHONE_NUMBER); number = n == null ? "" : n; return; }
            if (!TelephonyManager.ACTION_PHONE_STATE_CHANGED.equals(a)) return;
            String st = i.getStringExtra(TelephonyManager.EXTRA_STATE);
            String num = i.getStringExtra(TelephonyManager.EXTRA_INCOMING_NUMBER);
            if (TelephonyManager.EXTRA_STATE_RINGING.equals(st)) { outgoing = false; if (num != null) number = num; }
            else if (TelephonyManager.EXTRA_STATE_OFFHOOK.equals(st)) start(c.getApplicationContext());
            else if (TelephonyManager.EXTRA_STATE_IDLE.equals(st)) end(c.getApplicationContext());
        } catch (Throwable e) { Rec.log(c, "خطأ في تسجيل المكالمة: " + e); }
    }

    /** the pieces of the current call in order: a cut file, or null = a recording of its own made by the call job (found by time when the call ends) */
    private static final java.util.ArrayList<File> pieces = new java.util.ArrayList<File>();

    private static synchronized void start(Context c) {
        if (inCall) return;
        inCall = true; callStart = System.currentTimeMillis(); pieces.clear();
        if (audioOn) { segStart = audioBytes; Rec.log(c, "بدأت مكالمة " + number + " أثناء تسجيل جدولة صوت؛ ستُقتطع منه عند انتهائها."); }
        else { segStart = -1; String r = Rec.startCall(c); if (r == null) pieces.add(null); Rec.log(c, "بدأت مكالمة " + number + (r == null ? "؛ بدأ تسجيلها." : "؛ تعذّر تسجيلها: " + r)); }
    }

    /** a schedule's audio recording has just begun: if a call is already going on, its part starts at the very beginning of the file */
    static synchronized void audioBegan(Context c) {
        if (inCall && enabled(c)) { segStart = 0; Rec.stopCall(); }
    }

    /** a schedule's audio recording stopped (by hand, screen-state rule...) while a call is still going on: keep its part of the call and carry on with a recording of the call's own */
    static synchronized void handOff(Context c, File src, long bytes, int rate) {
        if (!inCall || !enabled(c)) return;
        try {
            if (segStart >= 0 && bytes - segStart >= rate) {
                File p = new File(Rec.dir(), "call_tmp_" + callStart + "_" + pieces.size() + ".wav");
                audioRate = rate; cut(c, src, segStart, bytes, p); pieces.add(p);
            }
            segStart = -1;
            String r = Rec.startCall(c);
            if (r == null) pieces.add(null);
            Rec.log(c, "توقفت جدولة الصوت أثناء المكالمة؛ " + (r == null ? "تابع التطبيق تسجيل المكالمة بنفسه." : "تعذّرت متابعة التسجيل: " + r));
        } catch (Throwable e) { Rec.log(c, "تعذّرت متابعة تسجيل المكالمة: " + e); }
    }

    private static synchronized void end(final Context c) {
        if (!inCall) return;
        inCall = false;
        final long began = callStart, finished = System.currentTimeMillis();
        final String num = number, kind = outgoing ? "out" : "in";
        final long from = segStart, to = audioBytes; final File src = audioFile; final boolean on = audioOn; final int rate = audioRate;
        final java.util.ArrayList<File> list = new java.util.ArrayList<File>(pieces);
        segStart = -1; number = ""; outgoing = false; pieces.clear();
        new Thread(new Runnable() { public void run() {
            try {
                if (from >= 0 && on && src != null && to > from) {
                    File p = new File(Rec.dir(), "call_tmp_" + began + "_" + list.size() + ".wav");
                    audioRate = rate; cut(c, src, from, to, p); list.add(p);
                }
                if (Rec.callRunning()) { Rec.stopCall(); for (int k = 0; k < 20 && Rec.callRunning(); k++) Thread.sleep(300); }
                /* the call job's own recordings, oldest first, fill the gaps (null) in order */
                java.util.ArrayList<File> own = new java.util.ArrayList<File>();
                File[] l = Rec.dir().listFiles();
                if (l != null) for (File f : l) if (f.getName().startsWith("s" + CALL_JOB + "_audio_") && f.lastModified() >= began - 3000) own.add(f);
                java.util.Collections.sort(own, new java.util.Comparator<File>() { public int compare(File a, File b) { return Long.compare(a.lastModified(), b.lastModified()); } });
                java.util.ArrayList<File> all = new java.util.ArrayList<File>(); int oi = 0;
                for (File f : list) { if (f != null) all.add(f); else if (oi < own.size()) all.add(own.get(oi++)); }
                while (oi < own.size()) all.add(own.get(oi++));
                for (int k = 0; k < all.size(); k++)
                    all.get(k).renameTo(new File(Rec.dir(), name(kind, num, began) + (all.size() > 1 ? "_part" + (k + 1) : "") + ".wav"));
                Rec.log(c, "انتهت المكالمة " + num + " (" + (finished - began) / 1000 + " ث)؛ " + (all.isEmpty() ? "لم يُحفظ لها تسجيل." : "حُفظ تسجيلها في " + all.size() + " ملف."));
                Rec.prune(c);
            } catch (Throwable e) { Rec.log(c, "تعذّر حفظ تسجيل المكالمة: " + e); }
        }}, "call-save").start();
    }

    /** copies [from, to) bytes of the PCM data of a WAV file that is still being written into a new WAV file */
    private static void cut(Context c, File src, long from, long to, File out) throws Exception {
        int rate = audioRate;
        from &= ~1L; to &= ~1L;
        long len = to - from;
        if (len < rate) return;   /* under half a second */
        RandomAccessFile in = new RandomAccessFile(src, "r");
        java.io.FileOutputStream o = new java.io.FileOutputStream(out);
        try {
            java.io.ByteArrayOutputStream h = new java.io.ByteArrayOutputStream();
            h.write("RIFF".getBytes()); le(h, 36 + len, 4); h.write("WAVEfmt ".getBytes()); le(h, 16, 4); le(h, 1, 2); le(h, 1, 2); le(h, rate, 4); le(h, rate * 2, 4); le(h, 2, 2); le(h, 16, 2);
            h.write("data".getBytes()); le(h, len, 4);
            o.write(h.toByteArray());
            in.seek(44 + from);
            byte[] b = new byte[16384];
            long left = len;
            while (left > 0) { int n = in.read(b, 0, (int) Math.min(b.length, left)); if (n <= 0) break; o.write(b, 0, n); left -= n; }
        } finally { try { in.close(); } catch (Throwable e) { /* ignore */ } try { o.close(); } catch (Throwable e) { /* ignore */ } }
    }

    private static void le(java.io.ByteArrayOutputStream h, long v, int n) { for (int i = 0; i < n; i++) h.write((int) ((v >> (8 * i)) & 0xff)); }

    static Api.Res api(Context c, String method, String body) throws Exception {
        if (method.equals("POST")) Prefs.p(c).edit().putBoolean("callrec", new JSONObject(body).optBoolean("on", false)).apply();
        boolean perm = android.os.Build.VERSION.SDK_INT < 23 || (c.checkSelfPermission(android.Manifest.permission.READ_PHONE_STATE) == android.content.pm.PackageManager.PERMISSION_GRANTED);
        return Api.json(200, "{\"on\":" + enabled(c) + ",\"perm\":" + perm + "}");
    }
}
