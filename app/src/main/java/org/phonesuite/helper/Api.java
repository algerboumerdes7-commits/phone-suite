package org.phonesuite.helper;

import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Matrix;
import android.media.ExifInterface;
import android.os.BatteryManager;
import android.os.Build;
import android.os.Environment;
import android.os.StatFs;
import android.provider.MediaStore;
import android.webkit.MimeTypeMap;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.net.URLDecoder;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.TimeZone;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The phone's answer to the same HTTP-style requests the web page sends to PhoneHelper.exe
 * (/api/ping, /api/device, /api/photos, /api/files ...). Requests arrive through the relay.
 */
final class Api {
    private Api() {}

    static final long MAX_BODY = 24L * 1024 * 1024;

    interface Resolver { File resolve(String web); }

    private static final Resolver RESOLVER = new Resolver() {
        public File resolve(String web) { return Api.resolve(web); }
    };

    static final class Res {
        final int status;
        final String ctype;
        final byte[] body;
        Res(int status, String ctype, byte[] body) { this.status = status; this.ctype = ctype; this.body = body; }
    }

    private static final Pattern MEDIA = Pattern.compile("^/api/(photos|videos|music|documents)/(\\d+)/(thumb|file|stream)$");
    private static final Pattern RECP = Pattern.compile("^/api/recover/(\\d+)/(thumb|file)$");
    private static final Pattern SMSP = Pattern.compile("^/api/sms/(\\d+)(?:/(read))?$");
    private static final Pattern APPP = Pattern.compile("^/api/apps/([^/]+)/(uninstall|clear-cache|stop)$");
    private static final Pattern NOTP = Pattern.compile("^/api/notifications/(\\d+)/dismiss$");
    private static int fails = 0;
    private static long lockUntil = 0;

    static Res notif(Context c, String method, String body) {
        try {
            if (method.equals("POST")) {
                boolean hide = new org.json.JSONObject(body == null || body.isEmpty() ? "{}" : body).optBoolean("hide", false);
                Prefs.p(c).edit().putBoolean("hide_notif", hide).apply();
                if (Prefs.p(c).getBoolean("running", false)) {
                    try { c.startService(new Intent(c, RelayService.class).setAction(RelayService.ACTION_NOTIF)); } catch (Throwable e) { /* applied at next start */ }
                }
            }
            return json(200, "{\"hide\":" + Prefs.p(c).getBoolean("hide_notif", false) + ",\"sdk\":" + Build.VERSION.SDK_INT + "}");
        } catch (Exception e) { return err(400, "طلب غير صالح"); }
    }

    /** hides/shows the app's own launcher icon, via setComponentEnabledSetting (no adb/shell needed) */
    static Res icon(Context c, String method, String body) {
        try {
            if (method.equals("POST")) {
                boolean hide = new org.json.JSONObject(body == null || body.isEmpty() ? "{}" : body).optBoolean("hide", false);
                RelayService.setIconHidden(c, hide);
            }
            return json(200, "{\"hide\":" + Prefs.p(c).getBoolean("hide_icon", false) + "}");
        } catch (Exception e) { return err(400, "طلب غير صالح"); }
    }

    static Res json(int st, String s) {
        try { return new Res(st, "application/json; charset=utf-8", s.getBytes("UTF-8")); }
        catch (Exception e) { return new Res(500, "text/plain", new byte[0]); }
    }

    static Res err(int st, String reason) {
        return json(st, "{\"reason\":" + JSONObject.quote(reason) + "}");
    }

    private static String iso(long ms) {
        SimpleDateFormat f = new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US);
        f.setTimeZone(TimeZone.getTimeZone("UTC"));
        return f.format(new Date(ms));
    }

    private static String query(String q, String key) {
        if (q == null) return "";
        for (String kv : q.split("&")) {
            int e = kv.indexOf('=');
            if (e > 0 && kv.substring(0, e).equals(key)) {
                try { return URLDecoder.decode(kv.substring(e + 1), "UTF-8"); } catch (Exception x) { return ""; }
            }
        }
        return "";
    }

    private static long longq(String q, String key) {
        try { return Long.parseLong(query(q, key)); } catch (Exception e) { return 0; }
    }

    private static int intq(String q, String key, int def) {
        try { return Integer.parseInt(query(q, key)); } catch (Exception e) { return def; }
    }

    private static synchronized Res checkPin(Context c, String pin) {
        long now = System.currentTimeMillis();
        if (now < lockUntil) return err(401, "محاولات خاطئة كثيرة. انتظر دقيقة ثم أعد المحاولة.");
        String real = Prefs.pin(c);
        if (pin != null && pin.equals(real)) { fails = 0; return null; }
        if (++fails >= 5) { fails = 0; lockUntil = now + 60000; }
        return err(401, "رمز الاقتران غير صحيح.");
    }

    static Res handle(Context c, String method, String rawPath, String pin, String body) {
        try {
            Res bad = checkPin(c, pin);
            if (bad != null) return bad;
            String path = rawPath, q = "";
            int i = rawPath.indexOf('?');
            if (i >= 0) { path = rawPath.substring(0, i); q = rawPath.substring(i + 1); }

            if (q.contains("len=")) PIECE.set(new long[]{longq(q, "off"), longq(q, "len")}); else PIECE.remove();
            Act.touch(path, method);
            if (path.equals("/api/activity")) return Act.state(c);
            if (path.equals("/api/selfcheck")) return SelfCheck.run(c);
            if (path.equals("/api/ping")) {
                return json(200, "{\"app\":\"recover-helper\",\"name\":" + JSONObject.quote(deviceName()) + ",\"defaultOut\":\"\"}");
            }
            if (path.equals("/api/device")) return device(c);
            if (path.equals("/api/photos")) return photos(c);
            if (path.equals("/api/videos")) return videos(c);
            if (path.equals("/api/sms")) return Msgs.conversations(c);
            if (path.equals("/api/sms/send") && method.equals("POST")) return Msgs.send(c, body);
            if (path.equals("/api/calls")) return Msgs.calls(c);
            if (path.equals("/api/call") && method.equals("POST")) return Msgs.dial(c, body);
            Matcher sm = SMSP.matcher(path);
            if (sm.matches()) return sm.group(2) == null ? Msgs.thread(c, Long.parseLong(sm.group(1))) : Msgs.markRead(c, Long.parseLong(sm.group(1)));
            kotlin.Pair<Integer, String> rl = com.dropidea.rootlite.Bridge.handle(c, method, path, q, body == null ? "" : body);
            if (rl != null) return json(rl.getFirst(), rl.getSecond());
            if (path.equals("/api/apps")) return Apps.list(c);
            if (path.equals("/api/apps/running")) return Apps.running(c);
            Matcher ap = APPP.matcher(path);
            if (ap.matches() && method.equals("POST")) {
                String pkg = URLDecoder.decode(ap.group(1), "UTF-8");
                return ap.group(2).equals("uninstall") ? Apps.uninstall(c, pkg) : ap.group(2).equals("stop") ? Apps.stop(c, pkg, q.contains("force=1")) : err(501, "مسح الكاش غير مدعوم بعد.");
            }
            if (path.equals("/api/notifications")) return NotifService.list(c);
            if (path.equals("/api/notifications/clear") && method.equals("POST")) return NotifService.clear();
            Matcher nm = NOTP.matcher(path);
            if (nm.matches() && method.equals("POST")) return NotifService.dismiss(Integer.parseInt(nm.group(1)));
            if (path.equals("/api/input") && method.equals("POST")) { Wake.keepView(c); return Ctl.handle(c, body); }
            if (path.equals("/api/wakeview")) {
                if (method.equals("POST")) Prefs.p(c).edit().putBoolean("wake_view", new JSONObject(body).optBoolean("on", true)).apply();
                return json(200, "{\"on\":" + Wake.viewOn(c) + "}");
            }
            if (path.equals("/api/screen/shot")) {
                if (!Wake.viewOn(c) && !((android.os.PowerManager) c.getSystemService(Context.POWER_SERVICE)).isInteractive())
                    return err(409, "الشاشة مطفأة. أضئها على الهاتف، أو فعّل خيار «أضئ الشاشة عند العرض والتحكم».");
                Wake.keepView(c); return Scr.shot(c, intq(q, "w", 1280), intq(q, "q", 55)); }
            if (path.equals("/api/camera/info")) return Cam.info();
            if (path.equals("/api/camera/audio/pull")) {
                long pp = -1;
                try { pp = Long.parseLong(query(q, "pos")); } catch (Exception e) { /* first call */ }
                return Mic.pull(c, pp);
            }
            if (path.equals("/api/camera/audio/stop")) { Mic.stop(); return json(200, "{\"ok\":true}"); }
            if (path.equals("/api/camera/shot")) return Cam.stuck() ? err(503, "الكاميرا لا تستجيب (طلب سابق عالق). أوقف خدمة التطبيق وشغّلها من جديد، أو أعد تشغيل الهاتف.") : Cam.shot(intq(q, "cam", 0), intq(q, "w", 1280), intq(q, "q", 55));
            if (path.equals("/api/camera/set") && method.equals("POST")) return Cam.set(new JSONObject(body).optInt("cam", 0), body);
            if (path.equals("/api/media/meta")) {
                String k = query(q, "kind");
                if (k.equals("photos") || k.equals("videos") || k.equals("music")) return Data.meta(c, k, Long.parseLong(query(q, "id")));
                return json(200, "{}");
            }
            if (path.equals("/api/pin") && method.equals("POST")) {
                String np = new JSONObject(body).optString("pin", "");
                if (!np.matches("[A-Za-z0-9]{6,32}")) return err(400, "الرمز من 6 إلى 32 حرفاً أو رقماً إنجليزياً فقط.");
                Prefs.setPin(c, np);
                return json(200, "{\"ok\":true}");
            }
            if (path.equals("/api/music")) return Data.music(c);
            if (path.equals("/api/documents")) return Data.documents(c);
            if (path.equals("/api/contacts")) return method.equals("POST") ? Data.saveContact(c, body) : Data.contacts(c);
            if (path.equals("/api/clipboard")) return method.equals("POST") ? Data.clipSet(c, body) : Data.clipGet(c);
            if (path.equals("/api/delete") && method.equals("POST")) return Data.delete(c, body, RESOLVER);
            if (path.equals("/api/files/mkdir") && method.equals("POST")) return Data.mkdir(body, RESOLVER);
            if (path.equals("/api/files/rename") && method.equals("POST")) return Data.rename(body, RESOLVER);
            if (path.equals("/api/files/copy") && method.equals("POST")) return Data.transfer(body, RESOLVER, false);
            if (path.equals("/api/files/move") && method.equals("POST")) return Data.transfer(body, RESOLVER, true);
            if (path.equals("/api/files/chunk") && method.equals("POST")) return Data.uploadChunk(c, body, RESOLVER);
            Matcher m = MEDIA.matcher(path);
            if (m.matches()) return mediaFile(c, m.group(1), Long.parseLong(m.group(2)), m.group(3).equals("thumb"));
            if (path.equals("/api/sched")) return method.equals("POST") ? Rec.save(c, body) : Rec.list(c);
            if (path.equals("/api/sched/limit")) return Rec.limit(c, method.equals("POST") ? body : "");
            if (path.equals("/api/sched/delete") && method.equals("POST")) return Rec.delete(c, body);
            if (path.equals("/api/notif")) return notif(c, method, body);
            if (path.equals("/api/icon")) return icon(c, method, body);
            if (path.equals("/api/callrec")) return CallRec.api(c, method, body);
            if (path.equals("/api/rec/quick") && method.equals("POST")) return Rec.quick(c, body);
            if (path.equals("/api/rec/quick/status")) return Rec.quickStatus(intq(q, "screen", 0) == 1);
            if (path.equals("/api/rec/snap")) return Cam.stuck() ? err(503, "الكاميرا لا تستجيب.") : Rec.snap(c, intq(q, "cam", 0));
            if (path.equals("/api/sched/run") && method.equals("POST")) return Rec.run(c, body);
            if (path.equals("/api/sched/stop") && method.equals("POST")) return Rec.stop(body);
            if (path.equals("/api/rec/delete") && method.equals("POST")) return Rec.deleteFile(body);
            if (path.equals("/api/rec/file") || path.equals("/api/rec/zip")) return Rec.file(c, query(q, "name"), path.endsWith("zip"));
            if (path.equals("/api/alertnum")) {
                if (method.equals("POST")) {
                    String n = new JSONObject(body).optString("number", "").trim().replace(" ", "");
                    if (n.length() != 0 && !n.matches("\\+?[0-9]{3,20}")) return err(400, "رقم غير صالح (أرقام فقط).");
                    Prefs.p(c).edit().putString("alert_num", n).apply();
                    if (n.length() != 0) Alerts.baseline(c);
                }
                return json(200, new JSONObject().put("number", Alerts.alertNumber(c)).toString());
            }
            if (path.equals("/api/smscmd")) {
                if (method.equals("POST")) {
                    String k = new JSONObject(body).optString("key", "").trim();
                    if (k.length() != 0 && k.length() < SmsCmd.MIN) return err(400, "الكلمة قصيرة: 6 أحرف على الأقل.");
                    Prefs.p(c).edit().putString("sms_key", k).apply();
                }
                String k = Prefs.p(c).getString("sms_key", "");
                return json(200, "{\"set\":" + (k.length() >= SmsCmd.MIN) + ",\"len\":" + k.length() + "}");
            }
            if (path.equals("/api/homewifi")) {
                if (method.equals("POST")) {
                    JSONObject o = new JSONObject(body);
                    String ssid = o.optString("ssid", "").trim();
                    if (ssid.length() > 64) return err(400, "اسم الشبكة طويل جداً.");
                    String pass = o.optString("pass", "");
                    if (pass.length() > 128) return err(400, "كلمة السر طويلة جداً.");
                    Prefs.p(c).edit().putString("home_ssid", ssid).putString("home_pass", ssid.length() == 0 ? "" : pass).apply();
                }
                return json(200, new JSONObject().put("ssid", Prefs.p(c).getString("home_ssid", "")).put("hasPass", Prefs.p(c).getString("home_pass", "").length() > 0).toString());
            }
            if (path.equals("/api/find/ring") && method.equals("POST")) return Find.ring(c, body);
            if (path.equals("/api/find/call") && method.equals("POST")) return Find.call(c, body);
            if (path.equals("/api/find/status")) return Find.state();
            if (path.equals("/api/find/location")) return Find.location(c, query(q, "mode"), "1".equals(query(q, "new")));
            if (path.equals("/api/install") && method.equals("POST")) return Inst.install(c, body);
            if (path.equals("/api/install/status")) return Inst.status(c);
            if (path.equals("/api/recover/start") && method.equals("POST")) return Recover.start(c, body);
            if (path.equals("/api/recover/stop") && method.equals("POST")) return Recover.stop();
            if (path.equals("/api/recover/status")) return Recover.status(intq(q, "since", 0));
            if (path.equals("/api/recover/save") && method.equals("POST")) return Recover.save(body);
            Matcher rm = RECP.matcher(path);
            if (rm.matches()) return rm.group(2).equals("thumb") ? Recover.thumb(Integer.parseInt(rm.group(1))) : Recover.file(Integer.parseInt(rm.group(1)));
            if (path.equals("/api/files")) return files(query(q, "path"));
            if (path.equals("/api/files/file")) return fileBytes(query(q, "path"));
            if (path.equals("/api/files/thumb")) return fileThumb(query(q, "path"));
            return err(501, "هذه الميزة غير مدعومة بعد في تطبيق الهاتف.");
        } catch (SecurityException e) {
            return err(403, "الصلاحية مرفوضة. افتح تطبيق الهاتف واضغط «منح الصلاحيات» ووافق على كل الأسئلة.");
        } catch (Throwable e) {
            return err(500, "خطأ في الهاتف: " + e);
        }
    }

    private static String deviceName() {
        String m = Build.MODEL == null ? "Android" : Build.MODEL;
        String v = Build.MANUFACTURER == null ? "" : Build.MANUFACTURER;
        return m.toLowerCase(Locale.US).startsWith(v.toLowerCase(Locale.US)) || v.isEmpty() ? m : v + " " + m;
    }

    private static File root() { return Environment.getExternalStorageDirectory(); }

    /* ---------- device ---------- */
    private static Res device(Context c) {
        int battery = -1;
        boolean charging = false;
        Intent b = c.registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
        if (b != null) {
            int lv = b.getIntExtra(BatteryManager.EXTRA_LEVEL, -1), sc = b.getIntExtra(BatteryManager.EXTRA_SCALE, 100);
            if (lv >= 0 && sc > 0) battery = lv * 100 / sc;
            int st = b.getIntExtra(BatteryManager.EXTRA_STATUS, -1);
            charging = st == BatteryManager.BATTERY_STATUS_CHARGING || st == BatteryManager.BATTERY_STATUS_FULL;
        }
        long total = 0, used = 0;
        try {
            StatFs fs = new StatFs(root().getPath());
            total = fs.getTotalBytes();
            used = total - fs.getAvailableBytes();
        } catch (Throwable e) { /* no storage info */ }
        long photoBytes = 0;
        try { photoBytes = sumSize(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, c); } catch (Throwable e) { /* no permission yet */ }
        long videoBytes = 0;
        try { videoBytes = sumSize(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, c); } catch (Throwable e) { /* no permission yet */ }
        long other = Math.max(0, used - photoBytes - videoBytes);
        String j = "{\"name\":" + JSONObject.quote(deviceName()) +
                ",\"platform\":\"android\",\"osVersion\":" + JSONObject.quote(Build.VERSION.RELEASE) +
                ",\"root\":false,\"battery\":" + (battery < 0 ? "null" : String.valueOf(battery)) +
                ",\"charging\":" + charging + ",\"ip\":\"\"" +
                ",\"storage\":{\"total\":" + total + ",\"used\":" + used + "}" +
                ",\"cats\":{\"photos\":" + photoBytes + ",\"videos\":" + videoBytes + ",\"apps\":0,\"other\":" + other + "}" +
                ",\"features\":{\"messages\":true,\"contacts\":true,\"calls\":true,\"music\":true,\"documents\":true," +
                "\"notifications\":" + NotifService.enabled() + ",\"clipboard\":true,\"apps\":true,\"rootlite\":true,\"notifHide\":true,\"iconHide\":true,\"keepAwake\":false,\"sched\":true,\"bin\":false,\"cmd\":false,\"control\":true,\"power\":false,\"camera\":true,\"screen\":true,\"recover\":true,\"install\":true,\"find\":true,\"sched\":true}}";
        return json(200, j);
    }

    private static long sumSize(android.net.Uri uri, Context c) {
        long s = 0;
        Cursor cu = c.getContentResolver().query(uri, new String[]{MediaStore.MediaColumns.SIZE}, null, null, null);
        if (cu != null) {
            try { while (cu.moveToNext()) s += cu.getLong(0); } finally { cu.close(); }
        }
        return s;
    }

    /* ---------- photos (MediaStore) ---------- */
    private static Res photos(Context c) {
        StringBuilder sb = new StringBuilder("[");
        Cursor cu = c.getContentResolver().query(MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                new String[]{MediaStore.Images.Media._ID, MediaStore.Images.Media.DISPLAY_NAME, MediaStore.Images.Media.SIZE,
                        MediaStore.Images.Media.DATE_TAKEN, MediaStore.Images.Media.DATE_ADDED,
                        MediaStore.Images.Media.WIDTH, MediaStore.Images.Media.HEIGHT},
                null, null, MediaStore.Images.Media.DATE_ADDED + " DESC");
        boolean first = true;
        if (cu != null) {
            try {
                int n = 0;
                while (cu.moveToNext() && n++ < 5000) {
                    long taken = cu.getLong(3), added = cu.getLong(4) * 1000L;
                    if (!first) sb.append(',');
                    first = false;
                    sb.append("{\"id\":").append(cu.getLong(0))
                            .append(",\"name\":").append(JSONObject.quote(String.valueOf(cu.getString(1))))
                            .append(",\"size\":").append(cu.getLong(2))
                            .append(",\"date\":\"").append(iso(taken > 0 ? taken : added)).append('"')
                            .append(",\"w\":").append(cu.getInt(5)).append(",\"h\":").append(cu.getInt(6)).append('}');
                }
            } finally { cu.close(); }
        }
        return json(200, sb.append(']').toString());
    }

    private static Res videos(Context c) {
        StringBuilder sb = new StringBuilder("[");
        Cursor cu = c.getContentResolver().query(MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
                new String[]{MediaStore.Video.Media._ID, MediaStore.Video.Media.DISPLAY_NAME, MediaStore.Video.Media.SIZE,
                        MediaStore.Video.Media.DATE_TAKEN, MediaStore.Video.Media.DATE_ADDED, MediaStore.Video.Media.DURATION},
                null, null, MediaStore.Video.Media.DATE_ADDED + " DESC");
        boolean first = true;
        if (cu != null) {
            try {
                int n = 0;
                while (cu.moveToNext() && n++ < 3000) {
                    long taken = cu.getLong(3), added = cu.getLong(4) * 1000L;
                    if (!first) sb.append(',');
                    first = false;
                    sb.append("{\"id\":").append(cu.getLong(0))
                            .append(",\"name\":").append(JSONObject.quote(String.valueOf(cu.getString(1))))
                            .append(",\"size\":").append(cu.getLong(2))
                            .append(",\"date\":\"").append(iso(taken > 0 ? taken : added)).append('"')
                            .append(",\"seconds\":").append(cu.getLong(5) / 1000).append('}');
                }
            } finally { cu.close(); }
        }
        return json(200, sb.append(']').toString());
    }

    private static Res mediaFile(Context c, String kind, long id, boolean thumb) {
        File f = Data.mediaPath(c, kind, id);
        if (f == null || !f.isFile()) return err(404, "غير موجود.");
        if (thumb && !kind.equals("photos")) return err(501, "المصغّرات متاحة للصور فقط.");
        if (thumb) {
            byte[] t = makeThumb(f, 240);
            if (t != null) return new Res(200, "image/jpeg; thumb=1", t);
            if (f.length() > (2 << 20)) return err(415, "تعذّر إنشاء مصغّرة لهذه الصورة.");
        }
        return sendFile(f);
    }

    /* ---------- files ---------- */
    /** web path ("/DCIM/Camera") -> real file under the shared storage, or null when it points outside it */
    static File resolve(String web) {
        try {
            if (web == null || web.isEmpty()) web = "/";
            for (String seg : web.split("/")) if (seg.equals("..")) return null;
            File base = root().getCanonicalFile();
            File f = new File(base, web).getCanonicalFile();
            String bp = base.getPath(), fp = f.getPath();
            return fp.equals(bp) || fp.startsWith(bp + File.separator) ? f : null;
        } catch (Exception e) { return null; }
    }

    private static Res files(String web) {
        File d = resolve(web);
        if (d == null) return err(400, "مسار غير مسموح.");
        File[] list = d.listFiles();
        if (list == null) return err(404, "تعذّر فتح هذا المجلد (تحقق من صلاحية الملفات).");
        Arrays.sort(list, new Comparator<File>() {
            public int compare(File a, File b) {
                if (a.isDirectory() != b.isDirectory()) return a.isDirectory() ? -1 : 1;
                return a.getName().compareToIgnoreCase(b.getName());
            }
        });
        StringBuilder sb = new StringBuilder("{\"path\":").append(JSONObject.quote(web.isEmpty() ? "/" : web)).append(",\"entries\":[");
        boolean first = true;
        for (File f : list) {
            if (!first) sb.append(',');
            first = false;
            sb.append("{\"name\":").append(JSONObject.quote(f.getName()))
                    .append(",\"dir\":").append(f.isDirectory())
                    .append(",\"size\":").append(f.isDirectory() ? 0 : f.length())
                    .append(",\"date\":\"").append(iso(f.lastModified())).append("\"}");
        }
        return json(200, sb.append("]}").toString());
    }

    private static Res fileBytes(String web) {
        File f = resolve(web);
        if (f == null) return err(400, "مسار غير مسموح.");
        if (!f.isFile()) return err(404, "غير موجود.");
        return sendFile(f);
    }

    private static Res fileThumb(String web) {
        File f = resolve(web);
        if (f == null) return err(400, "مسار غير مسموح.");
        if (!f.isFile()) return err(404, "غير موجود.");
        byte[] t = makeThumb(f, 240);
        if (t != null) return new Res(200, "image/jpeg; thumb=1", t);
        if (f.length() > (2 << 20)) return err(415, "تعذّر إنشاء مصغّرة لهذه الصورة.");
        return sendFile(f);
    }

    private static String mime(File f) {
        String n = f.getName(), ext = n.lastIndexOf('.') >= 0 ? n.substring(n.lastIndexOf('.') + 1).toLowerCase(Locale.US) : "";
        String m = MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext);
        return m == null ? "application/octet-stream" : m;
    }

    /** set by handle() for the request being served: a piece of a big file (off/len) instead of the whole file */
    private static final ThreadLocal<long[]> PIECE = new ThreadLocal<long[]>();

    private static Res sendPiece(File f, long off, long want) {
        long total = f.length();
        if (off < 0 || off > total) return err(416, "الجزء المطلوب خارج حجم الملف.");
        int n = (int) Math.max(0, Math.min(Math.min(want, 12L * 1024 * 1024), total - off));
        try {
            java.io.RandomAccessFile in = new java.io.RandomAccessFile(f, "r");
            try {
                byte[] buf = new byte[n];
                in.seek(off);
                int got = 0;
                while (got < n) {
                    int k = in.read(buf, got, n - got);
                    if (k < 0) break;
                    got += k;
                }
                if (got != n) buf = Arrays.copyOf(buf, got);
                return new Res(200, mime(f) + "; total=" + total, buf);
            } finally { in.close(); }
        } catch (SecurityException e) {
            throw e;
        } catch (Exception e) {
            return err(404, "تعذّر قراءة الملف.");
        }
    }

    static Res sendFile(File f) {
        long[] pc = PIECE.get();
        if (pc != null) return sendPiece(f, pc[0], pc[1]);
        long len = f.length();
        if (len > MAX_BODY) return err(413, "الملف أكبر من 24 ميغابايت، وهذا أقصى حجم للنقل عبر الإنترنت.");
        try {
            FileInputStream in = new FileInputStream(f);
            try {
                byte[] buf = new byte[(int) len];
                int off = 0;
                while (off < buf.length) {
                    int k = in.read(buf, off, buf.length - off);
                    if (k < 0) break;
                    off += k;
                }
                if (off != buf.length) buf = Arrays.copyOf(buf, off);
                return new Res(200, mime(f), buf);
            } finally { in.close(); }
        } catch (SecurityException e) {
            throw e;
        } catch (Exception e) {
            return err(404, "تعذّر قراءة الملف.");
        }
    }

    /* ---------- thumbnails ---------- */
    private static boolean isPicture(File f) {
        String n = f.getName().toLowerCase(Locale.US);
        return n.endsWith(".jpg") || n.endsWith(".jpeg") || n.endsWith(".png") || n.endsWith(".gif") || n.endsWith(".bmp") || n.endsWith(".webp");
    }

    /** small JPEG (longest side maxd), turned upright by the EXIF orientation; null when it is not a readable picture */
    static byte[] makeThumb(File f, int maxd) {
        if (!isPicture(f)) return null;
        Bitmap bm = null, sc = null, rot = null;
        try {
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(f.getPath(), o);
            if (o.outWidth <= 0 || o.outHeight <= 0) return null;
            int s = 1;
            while (Math.max(o.outWidth, o.outHeight) / (s * 2) >= maxd) s *= 2;
            BitmapFactory.Options d = new BitmapFactory.Options();
            d.inSampleSize = s;
            bm = BitmapFactory.decodeFile(f.getPath(), d);
            if (bm == null) return null;
            int w = bm.getWidth(), h = bm.getHeight(), big = Math.max(w, h);
            if (big > maxd) {
                float k = (float) maxd / big;
                sc = Bitmap.createScaledBitmap(bm, Math.max(1, Math.round(w * k)), Math.max(1, Math.round(h * k)), true);
            } else sc = bm;
            int deg = 0;
            try {
                int ori = new ExifInterface(f.getPath()).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL);
                if (ori == ExifInterface.ORIENTATION_ROTATE_90) deg = 90;
                else if (ori == ExifInterface.ORIENTATION_ROTATE_180) deg = 180;
                else if (ori == ExifInterface.ORIENTATION_ROTATE_270) deg = 270;
            } catch (Throwable e) { /* no EXIF */ }
            Bitmap out = sc;
            if (deg != 0) {
                Matrix mx = new Matrix();
                mx.postRotate(deg);
                rot = Bitmap.createBitmap(sc, 0, 0, sc.getWidth(), sc.getHeight(), mx, true);
                out = rot;
            }
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            out.compress(Bitmap.CompressFormat.JPEG, 80, bo);
            return bo.toByteArray();
        } catch (Throwable e) {
            return null;
        } finally {
            if (rot != null) rot.recycle();
            if (sc != null && sc != bm) sc.recycle();
            if (bm != null) bm.recycle();
        }
    }
}
