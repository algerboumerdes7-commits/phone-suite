package org.phonesuite.helper;

import android.Manifest;
import android.content.Context;
import android.content.pm.PackageManager;
import android.media.AudioFormat;
import android.media.AudioRecord;
import android.media.MediaRecorder;
import android.os.Build;
import android.util.Base64;

/**
 * The phone's microphone for the page's "listen" and "record sound" buttons. The relay cannot carry a never-ending
 * stream, so the phone keeps the last seconds of sound in memory and the page pulls what is new about once a second.
 */
final class Mic {
    private Mic() {}

    static final int RATE = 22050;
    private static final int RING = RATE * 2 * 12;          /* 12 seconds of 16-bit mono */
    private static final byte[] ring = new byte[RING];
    private static final Object lock = new Object();
    private static long total = 0;                          /* bytes recorded since the microphone was opened */
    private static volatile boolean run = false;
    private static volatile long lastPull = 0;
    private static AudioRecord rec;

    private static synchronized void ensure(Context c) {   /* two pulls arriving together must not open the microphone twice */
        if (run) return;
        if (Build.VERSION.SDK_INT >= 23 && c.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED)
            throw new SecurityException("RECORD_AUDIO");
        int min = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
        final AudioRecord r = new AudioRecord(MediaRecorder.AudioSource.MIC, RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, Math.max(min, RATE));
        if (r.getState() != AudioRecord.STATE_INITIALIZED) { r.release(); throw new IllegalStateException("تعذّر فتح الميكروفون (قد يستخدمه تطبيق آخر)."); }
        r.startRecording();
        synchronized (lock) { total = 0; }
        rec = r;
        run = true;
        lastPull = System.currentTimeMillis();
        Thread t = new Thread(new Runnable() {
            public void run() {
                byte[] b = new byte[4096];
                try {
                    while (Mic.run && System.currentTimeMillis() - lastPull < 8000) {
                        int n = r.read(b, 0, b.length);
                        if (n <= 0) { Thread.sleep(20); continue; }
                        synchronized (lock) {
                            for (int i = 0; i < n; i++) ring[(int) ((total + i) % RING)] = b[i];
                            total += n;
                            lock.notifyAll();
                        }
                    }
                } catch (Throwable e) { /* stop below */ }
                stop();
            }
        }, "mic-read");
        t.setDaemon(true);
        t.start();
    }

    static void stop() {
        run = false;
        AudioRecord r = rec;
        rec = null;
        if (r != null) {
            try { r.stop(); } catch (Throwable e) { /* ignore */ }
            try { r.release(); } catch (Throwable e) { /* ignore */ }
        }
        synchronized (lock) { lock.notifyAll(); }
    }

    /** returns {"pos":next,"rate":22050,"b64":"..."}; pos = -1 on the first call (start from now) */
    static Api.Res pull(Context c, long pos) {
        try {
            ensure(c);
            lastPull = System.currentTimeMillis();
            byte[] out;
            long next;
            synchronized (lock) {
                if (pos < 0 || pos > total) pos = total;
                long t0 = System.currentTimeMillis();
                while (run && total - pos < 8000 && System.currentTimeMillis() - t0 < 1500) lock.wait(200);
                if (total - pos > RING) pos = total - RING;
                int n = (int) Math.min(total - pos, RATE * 2 * 2);       /* at most two seconds per answer */
                out = new byte[n];
                for (int i = 0; i < n; i++) out[i] = ring[(int) ((pos + i) % RING)];
                next = pos + n;
            }
            lastPull = System.currentTimeMillis();
            return Api.json(200, "{\"pos\":" + next + ",\"rate\":" + RATE + ",\"b64\":\"" + Base64.encodeToString(out, Base64.NO_WRAP) + "\"}");
        } catch (SecurityException e) {
            throw e;
        } catch (Exception e) {
            return Api.err(500, e.getMessage() == null ? "تعذّر تشغيل الميكروفون." : e.getMessage());
        }
    }
}
