package org.phonesuite.helper;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.IBinder;
import android.os.PowerManager;
import android.util.Base64;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import javax.net.ssl.HttpsURLConnection;

/**
 * Keeps the phone connected to the relay (the same long-poll the Windows helper uses) and answers the web page's requests.
 * Runs as a foreground service so Android does not stop it when the screen is off.
 */
public class RelayService extends Service {
    static final String ACTION_STOP = "org.phonesuite.helper.STOP";
    static final int CHUNK = 180000;
    private static final String CHANNEL = "phonesuite", CHANNEL_HIDDEN = "phonesuite_hidden";
    static final String ACTION_NOTIF = "org.phonesuite.helper.NOTIF";
    static final String ACTION_ICON = "org.phonesuite.helper.ICON";
    private String lastText = "جارٍ الاتصال بالمرحّل…";

    /** 0 stopped, 1 connected, 2 error, 3 connecting */
    static volatile int state = 0;
    static volatile String msg = "";

    private volatile boolean running = false;
    static volatile long lastLoop = 0;
    private Thread loop;
    private volatile int gen = 0;   /* a restarted loop gets a new number, so an old loop still blocked in the network call ends instead of running beside the new one */
    private ExecutorService pool, slow, ordered;
    private PowerManager.WakeLock wl;
    private WifiManager.WifiLock wfl;
    private String base, token, cid, sess;
    private int ctr = 0;

    private static final class Stash {
        final byte[] data; final String ctype; final int status; final long exp;
        Stash(byte[] d, String c, int s) { data = d; ctype = c; status = s; exp = System.currentTimeMillis() + 120000; }
    }
    private final Map<String, Stash> stash = new HashMap<String, Stash>();

    @Override public IBinder onBind(Intent i) { return null; }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && ACTION_NOTIF.equals(intent.getAction())) {
            /* the button in the app: show or hide the notification of a service that is already running */
            if (!running) { stopSelf(); return START_NOT_STICKY; }
            applyNotification();
            return START_STICKY;
        }
        if (intent != null && ACTION_ICON.equals(intent.getAction())) {
            /* called from the page or from the PC tool: the app itself disables/enables its own launcher icon, so no shell permission is needed */
            boolean hide = intent.getBooleanExtra("hide", false);
            setIconHidden(hide);
            if (!running) { stopSelf(); return START_NOT_STICKY; }
            return START_STICKY;
        }
        if (intent != null && ACTION_STOP.equals(intent.getAction())) {
            Prefs.p(this).edit().putBoolean("running", false).apply();
            BootReceiver.cancel(this);
            stopSelf();
            return START_NOT_STICKY;
        }
        if (!running) {
            long hb = Prefs.p(this).getLong("hb", 0), gap = hb == 0 ? 0 : (System.currentTimeMillis() - hb) / 1000;
            String why = intent == null ? "أعاده النظام" : intent.getAction() != null ? "حارس التشغيل" : "فتح التطبيق أو بدء يدوي";
            Rec.log(this, "بدأت خدمة المرحّل (" + why + ")" + (gap > 90 ? "، آخر نبضة قبل " + (gap >= 3600 ? gap / 3600 + " ساعة" : gap / 60 + " دقيقة") : ""));
        }
        if (intent != null && intent.hasExtra("t_url") && (getApplicationInfo().flags & android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0) {
            /* used only by the automatic emulator test (GitHub Actions): points the app at a stand-in relay */
            String tt = intent.getStringExtra("t_token"), tp = intent.getStringExtra("t_pin"), ts = intent.getStringExtra("t_sess");
            Prefs.p(this).edit().putString("url", intent.getStringExtra("t_url")).putString("token", tt != null ? tt : "test-token").putString("pin", tp != null ? tp : "123456").putString("session", ts != null ? ts : "main").apply();
        }
        Prefs.p(this).edit().putBoolean("running", true).apply();
        Perms.ensure(this);
        BootReceiver.schedule(this);
        if (batRx == null) {
            batRx = new android.content.BroadcastReceiver() { @Override public void onReceive(Context c, Intent i) { Alerts.onBattery(c.getApplicationContext(), i); } };
            try { registerReceiver(batRx, new android.content.IntentFilter(Intent.ACTION_BATTERY_CHANGED)); } catch (Throwable e) { batRx = null; }
        }
        if (running && intent != null && BootReceiver.WATCHDOG.equals(intent.getAction()) && (state != 1 || System.currentTimeMillis() - lastLoop > 150000)) {
            /* not connected at the time of the check, or the poll loop has not moved for 2.5 minutes (network stack frozen by battery saver, say): start it again from scratch */
            running = false;
            try { if (loop != null) loop.interrupt(); } catch (Throwable e) { /* ignore */ }
            if (pool != null) pool.shutdownNow();
            if (slow != null) slow.shutdownNow();
            if (ordered != null) ordered.shutdownNow();
        }
        if (running) return START_STICKY;
        base = Prefs.url(this).trim();
        if (!base.isEmpty()) {
            if (base.startsWith("http://10.0.2.2:") && (getApplicationInfo().flags & android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0) { /* emulator test: keep plain http */ }
            else if (base.regionMatches(true, 0, "http://", 0, 7)) base = base.substring(7);
            else if (base.regionMatches(true, 0, "https://", 0, 8)) base = base.substring(8);
            if (!base.startsWith("http://10.0.2.2:")) base = "https://" + base;      // the relay is always HTTPS (Android blocks plain http)
        }
        while (base.endsWith("/")) base = base.substring(0, base.length() - 1);
        token = Prefs.token(this).trim();
        cid = Prefs.clientId(this);
        sess = Prefs.session(this);
        lastText = "جارٍ الاتصال بالمرحّل…";
        startForeground(1, notification(lastText));
        watchNetwork();
        if (base.isEmpty() || token.isEmpty()) {
            state = 2;
            msg = "اكتب عنوان المرحّل والرمز ثم ابدأ الخدمة.";
            stopForeground(true);
            stopSelf();
            return START_NOT_STICKY;
        }
        running = true;
        lastLoop = System.currentTimeMillis();
        state = 3;
        msg = "جارٍ الاتصال بالمرحّل…";
        try { if (wl != null && wl.isHeld()) wl.release(); } catch (Throwable e) { /* ignore */ }     /* a restart must not orphan the old locks */
        try { if (wfl != null && wfl.isHeld()) wfl.release(); } catch (Throwable e) { /* ignore */ }
        PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
        wl = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "phonesuite:relay");
        wl.setReferenceCounted(false);
        wl.acquire();
        try {
            WifiManager wm = (WifiManager) getApplicationContext().getSystemService(Context.WIFI_SERVICE);
            wfl = wm.createWifiLock(WifiManager.WIFI_MODE_FULL, "phonesuite:relay");
            wfl.setReferenceCounted(false);
            wfl.acquire();
        } catch (Throwable e) { wfl = null; }
        pool = Executors.newFixedThreadPool(8);
        ordered = Executors.newSingleThreadExecutor();   /* touch events (down/move/up) must run in the order they arrived */
        slow = Executors.newFixedThreadPool(2);   /* screen and camera pictures take seconds: they must not hold up everything else */
        final int myGen = ++gen;
        loop = new Thread(new Runnable() { public void run() { pollLoop(myGen); } }, "relay-poll");
        loop.start();
        return START_STICKY;
    }

    private android.content.BroadcastReceiver batRx;

    @Override public void onDestroy() {
        Rec.log(this, "توقفت خدمة المرحّل (onDestroy)");
        if (netCb != null) { try { ((android.net.ConnectivityManager) getSystemService(Context.CONNECTIVITY_SERVICE)).unregisterNetworkCallback(netCb); } catch (Throwable e) { /* ignore */ } netCb = null; }
        if (batRx != null) { try { unregisterReceiver(batRx); } catch (Throwable e) { /* ignore */ } batRx = null; }
        running = false;
        state = 0;
        msg = "الخدمة متوقفة.";
        if (pool != null) pool.shutdownNow();
        if (slow != null) slow.shutdownNow();
        if (ordered != null) ordered.shutdownNow();
        Cam.release();
        Mic.stop();
        if (loop != null) loop.interrupt();
        try { if (wl != null && wl.isHeld()) wl.release(); } catch (Throwable e) { /* ignore */ }
        try { if (wfl != null && wfl.isHeld()) wfl.release(); } catch (Throwable e) { /* ignore */ }
        super.onDestroy();
    }

    /** the app disables/enables its own launcher icon; no shell permission is needed, because a package always owns its own components */
    static void setIconHidden(Context c, boolean hide) {
        try {
            c.getPackageManager().setComponentEnabledSetting(
                new ComponentName(c, MainActivity.class),
                hide ? PackageManager.COMPONENT_ENABLED_STATE_DISABLED : PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
                PackageManager.DONT_KILL_APP);
            Prefs.p(c).edit().putBoolean("hide_icon", hide).apply();
        } catch (Throwable e) { /* best effort; the page/tool can retry */ }
    }
    private void setIconHidden(boolean hide) { setIconHidden(this, hide); }

    /** re-posts the foreground notification with the user's current choice (Prefs "hide_notif"); the service itself keeps running */
    private void applyNotification() {
        try {
            stopForeground(true);
            startForeground(1, notification(lastText));
        } catch (Throwable e) {
            try { startForeground(1, notification(lastText)); } catch (Throwable e2) { /* the service keeps its current state */ }
        }
    }

    private Notification notification(String text) {
        NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        PendingIntent pi = PendingIntent.getActivity(this, 0, new Intent(this, MainActivity.class), 0);
        boolean hide = Prefs.p(this).getBoolean("hide_notif", false);
        Notification.Builder b;
        if (Build.VERSION.SDK_INT >= 26) {
            nm.createNotificationChannel(new NotificationChannel(CHANNEL, "PhoneSuite", NotificationManager.IMPORTANCE_LOW));
            if (hide) {
                /* a channel that is switched off: the system does not show what is posted to it, and the service stays a foreground service */
                nm.createNotificationChannel(new NotificationChannel(CHANNEL_HIDDEN, "PhoneSuite (مخفي)", NotificationManager.IMPORTANCE_NONE));
            }
            b = new Notification.Builder(this, hide ? CHANNEL_HIDDEN : CHANNEL);
        } else {
            b = new Notification.Builder(this);
            if (hide) b.setPriority(Notification.PRIORITY_MIN);     /* Android 7 and older cannot hide it completely: lowest priority, no icon, no text */
        }
        if (hide && Build.VERSION.SDK_INT < 26) {
            return b.setSmallIcon(R.drawable.ic_blank).setContentIntent(pi).setOngoing(true).build();
        }
        return b.setContentTitle("PhoneSuite Helper").setContentText(text)
                .setSmallIcon(android.R.drawable.stat_notify_sync).setContentIntent(pi).setOngoing(true).build();
    }

    /* ---------- network ---------- */
    private static final class HttpErr extends Exception {
        final int code;
        HttpErr(int c) { super("HTTP " + c); code = c; }
    }

    /* A call that never comes back (name lookup stuck while mobile data is still waking up) must not freeze the loop: it runs on its own thread and is given up on after a deadline. */
    private String post(final String path, final String body, final int readMs) throws Exception {
        final String[] out = new String[1];
        final Throwable[] err = new Throwable[1];
        final boolean[] done = new boolean[1];
        Thread t = new Thread(new Runnable() { public void run() {
            try { out[0] = postNow(path, body, readMs); } catch (Throwable e) { err[0] = e; }
            synchronized (done) { done[0] = true; done.notifyAll(); }
        } }, "relay-http");
        t.setDaemon(true);
        t.start();
        long end = System.currentTimeMillis() + readMs + 25000;
        synchronized (done) {
            while (!done[0]) {
                long left = end - System.currentTimeMillis();
                if (left <= 0) break;
                done.wait(left);
            }
        }
        if (!done[0]) { t.interrupt(); throw new java.io.IOException("انتهت مهلة الاتصال (الشبكة لم تردّ)"); }
        if (err[0] instanceof Exception) throw (Exception) err[0];
        if (err[0] != null) throw new Exception(err[0]);
        return out[0];
    }

    /* connect through the network the system uses right now, not through one the process remembered (Wi-Fi that is gone, say) */
    private HttpURLConnection open(URL u) throws Exception {
        try {
            android.net.ConnectivityManager cm = (android.net.ConnectivityManager) getSystemService(Context.CONNECTIVITY_SERVICE);
            android.net.Network n = cm.getActiveNetwork();
            if (n != null) return (HttpURLConnection) n.openConnection(u);
        } catch (Throwable e) { /* fall back to the normal way */ }
        return (HttpURLConnection) u.openConnection();
    }

    private long lastHb = 0, downAt = 0;
    private volatile HttpURLConnection pollConn;
    private volatile boolean netCut;
    private android.net.ConnectivityManager.NetworkCallback netCb;

    /** When the network changes (Wi-Fi lost, mobile data back), the waiting poll is on a dead connection: cut it so a new one starts at once instead of after its timeout. */
    private void watchNetwork() {
        if (netCb != null) return;
        try {
            android.net.ConnectivityManager cm = (android.net.ConnectivityManager) getSystemService(Context.CONNECTIVITY_SERVICE);
            netCb = new android.net.ConnectivityManager.NetworkCallback() {
                @Override public void onAvailable(android.net.Network n) { cut(); }
                @Override public void onLost(android.net.Network n) { cut(); }
                private void cut() { netCut = true; final HttpURLConnection c = pollConn; if (c != null) new Thread(new Runnable() { public void run() { try { c.disconnect(); } catch (Throwable e) { /* ignore */ } } }).start(); }
            };
            cm.registerNetworkCallback(new android.net.NetworkRequest.Builder().addCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET).build(), netCb);
        } catch (Throwable e) { netCb = null; }
    }

    private String postNow(String path, String body, int readMs) throws Exception {
        HttpURLConnection c = open(new URL(base + path + "?session=" + sess));
        if (path.startsWith("/device/poll")) pollConn = c;
        if (c instanceof HttpsURLConnection) ((HttpsURLConnection) c).setSSLSocketFactory(Tls.get(this));
        try {
            c.setRequestMethod("POST");
            c.setDoOutput(true);
            c.setConnectTimeout(15000);
            c.setReadTimeout(readMs);
            c.setRequestProperty("Authorization", "Bearer " + token);
            c.setRequestProperty("Content-Type", "application/json");
            byte[] b = body.getBytes("UTF-8");
            c.setFixedLengthStreamingMode(b.length);
            OutputStream os = c.getOutputStream();
            os.write(b);
            os.close();
            int code = c.getResponseCode();
            if (code >= 400) throw new HttpErr(code);
            InputStream in = c.getInputStream();
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            byte[] t = new byte[8192];
            int k;
            while ((k = in.read(t)) > 0) bo.write(t, 0, k);
            in.close();
            return bo.toString("UTF-8");
        } finally {
            c.disconnect();
        }
    }

    private void pollLoop(int myGen) {
        int fails = 0;
        String pollBody = "{\"role\":\"android\",\"client_id\":" + JSONObject.quote(cid) + ",\"name\":" + JSONObject.quote(deviceName()) + "}";
        while (running && myGen == gen) {
            lastLoop = System.currentTimeMillis();
            if (lastLoop - lastHb > 60000) { lastHb = lastLoop; Prefs.p(this).edit().putLong("hb", lastLoop).apply(); }
            try {
                String r = post("/device/poll", pollBody, 26000);
                if (state != 1) { state = 1; msg = "متصل بالمرحّل."; Rec.log(this, "اتصل بالمرحّل" + (downAt > 0 ? " بعد انقطاع " + (System.currentTimeMillis() - downAt) / 1000 + " ث" : "")); downAt = 0; }
                fails = 0;
                JSONArray cs = new JSONObject(r).optJSONArray("commands");
                if (cs != null) for (int i = 0; i < cs.length(); i++) {
                    final JSONObject cmd = cs.getJSONObject(i);
                    Runnable job = new Runnable() { public void run() { handle(cmd); } };
                    String pl = cmd.optJSONObject("payload") == null ? "" : cmd.optJSONObject("payload").optString("path", "");
                    if (pl.startsWith("/api/screen") || pl.startsWith("/api/camera") || pl.startsWith("/api/find/location") || pl.startsWith("/api/files/chunk")) slow.execute(job); else if (pl.startsWith("/api/input")) ordered.execute(job); else pool.execute(job);
                }
            } catch (HttpErr e) {
                state = 2;
                msg = e.code == 401 ? "رمز المرحّل (token) غير صحيح." : "المرحّل ردّ بالحالة " + e.code + ".";
                fails++;
                pause(fails < 5 ? 3000 : 15000);
            } catch (InterruptedException e) {
                return;
            } catch (Throwable e) {
                if (!running) return;
                if (netCut) { netCut = false; pause(400); continue; }
                if (downAt == 0) { downAt = System.currentTimeMillis(); Rec.log(this, "انقطع الاتصال بالمرحّل: " + e); }
                state = 2;
                msg = "تعذّر الاتصال بالمرحّل: " + e;
                fails++;
                pause(fails < 5 ? 3000 : 15000);
            }
        }
    }

    private static String deviceName() {
        String m = android.os.Build.MODEL == null ? "" : android.os.Build.MODEL.trim();
        String b = android.os.Build.MANUFACTURER == null ? "" : android.os.Build.MANUFACTURER.trim();
        if (!m.isEmpty() && !b.isEmpty() && !m.toLowerCase().startsWith(b.toLowerCase())) m = b + " " + m;
        if (m.isEmpty()) m = "Android";
        return m.length() > 40 ? m.substring(0, 40) : m;
    }

    private void pause(long ms) {
        try { Thread.sleep(ms); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
    }

    /* ---------- commands from the page ---------- */
    private void respond(String rid, boolean ok, JSONObject payload, String err) {
        try {
            JSONObject o = new JSONObject();
            o.put("role", "android");
            o.put("request_id", rid);
            o.put("success", ok);
            if (payload != null) o.put("payload", payload);
            if (err != null) o.put("error", err);
            String s = o.toString();
            for (int t = 0; t < 3; t++) {
                try { post("/device/respond", s, 15000); return; } catch (Exception e) { pause(500); }
            }
        } catch (Exception e) { /* nothing more to do */ }
    }

    private void sendChunk(String rid, int status, String ctype, String id, byte[] d, long off) throws Exception {
        int n = (int) Math.min(CHUNK, d.length - off);
        JSONObject p = new JSONObject();
        p.put("status", status);
        p.put("ctype", ctype == null ? "" : ctype);
        p.put("total", d.length);
        p.put("off", off);
        p.put("more", off + n < d.length);
        p.put("id", id);
        p.put("b64", Base64.encodeToString(d, (int) off, n, Base64.NO_WRAP));
        respond(rid, true, p, null);
    }

    private void handle(JSONObject cmd) {
        String rid = cmd.optString("request_id", "");
        try {
            String act = cmd.optString("action", "");
            JSONObject pl = cmd.optJSONObject("payload");
            if (rid.isEmpty() || pl == null) { respond(rid, false, null, "طلب غير صالح."); return; }
            if (act.equals("chunk")) {
                String id = pl.optString("id", "");
                long off = Long.parseLong(pl.optString("off", "0"));
                Stash s;
                synchronized (stash) { s = stash.get(id); }
                if (s == null || off < 0 || off >= s.data.length) { respond(rid, false, null, "انتهت صلاحية هذا الجزء. أعد الطلب."); return; }
                sendChunk(rid, 200, "", id, s.data, off);
                if (off + CHUNK >= s.data.length) synchronized (stash) { stash.remove(id); }
            } else if (act.equals("http")) {
                String method = pl.optString("method", "GET"), path = pl.optString("path", ""), pin = pl.optString("pin", ""), body = pl.optString("body", "");
                if (!path.startsWith("/api/") || path.length() > 1500 || path.indexOf(' ') >= 0 || path.indexOf('\n') >= 0) { respond(rid, false, null, "طلب غير صالح."); return; }
                if (path.startsWith("/api/files/upload") || path.contains("/stream") || path.startsWith("/api/screen?") || path.startsWith("/api/camera?") || path.startsWith("/api/camera/audio?")) {
                    respond(rid, false, null, "هذه الميزة (بث أو رفع) غير مدعومة عبر الإنترنت."); return;
                }
                Api.Res r = Api.handle(this, method, path, pin, body);
                if (r.body.length <= CHUNK) { sendChunk(rid, r.status, r.ctype, "", r.body, 0); return; }
                String id = System.currentTimeMillis() + "-" + (++ctr);
                synchronized (stash) {
                    long now = System.currentTimeMillis();
                    for (Iterator<Map.Entry<String, Stash>> it = stash.entrySet().iterator(); it.hasNext(); ) if (it.next().getValue().exp < now) it.remove();
                    if (stash.size() >= 8) { respond(rid, false, null, "الجهاز مشغول بتحويل ملفات كبيرة. أعد المحاولة بعد قليل."); return; }
                    stash.put(id, new Stash(r.body, r.ctype, r.status));
                }
                sendChunk(rid, r.status, r.ctype, id, r.body, 0);
            } else {
                respond(rid, false, null, "أمر غير معروف.");
            }
        } catch (Throwable e) {
            respond(rid, false, null, "خطأ في الهاتف: " + e);
        }
    }
}
