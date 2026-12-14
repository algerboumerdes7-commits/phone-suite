package org.phonesuite.helper;

import android.content.Context;
import android.graphics.BitmapFactory;
import android.os.Environment;
import org.json.JSONObject;
import org.json.JSONArray;
import java.io.*;
import java.util.*;
import java.util.zip.CRC32;

/** Scan of the phone's readable storage for recoverable pictures: THUMBDATA caches, trash folders, hidden files, JPEGs inside other files. */
final class Recover {
    private Recover() {}

    static final class Item { int id, w, h; String name, src; long size, date; File file; boolean temp; }

    private static final List<Item> items = new ArrayList<Item>();
    private static final HashSet<String> seen = new HashSet<String>(), crcs = new HashSet<String>();
    private static volatile boolean running, cancel;
    private static volatile int scanned;
    private static volatile String where = "", note = "";
    private static Thread th;
    private static File dir;

    private static final long MAX_FILE = 256L * 1024 * 1024, MAX_JPG = 20L * 1024 * 1024;
    private static final int MAX_ITEMS = 5000;

    static synchronized Api.Res start(final Context c, String body) throws Exception {
        if (running) return Api.json(200, "{\"ok\":true,\"already\":true}");
        final boolean all = body != null && body.length() > 2 && new JSONObject(body).optBoolean("all", false);
        dir = new File(c.getCacheDir(), "rec");
        wipe();
        cancel = false; scanned = 0; running = true; where = ""; note = "";
        th = new Thread(new Runnable() { public void run() {
            try {
                if (android.os.Build.VERSION.SDK_INT >= 30) {
                    /* Android 11+ hides Android/data from apps: RootLite (adb shell user) copies the pictures found there */
                    where = "تجهيز كاش التطبيقات عبر RootLite…";
                    try {
                        note = com.dropidea.rootlite.RecStage.run(c, new kotlin.jvm.functions.Function0<Boolean>() {
                            public Boolean invoke() { return cancel; }
                        });
                    } catch (Throwable e) { note = "تعذّر تجهيز كاش التطبيقات: " + e.getMessage(); }
                }
                ArrayList<File> roots = new ArrayList<File>();
                File p = Environment.getExternalStorageDirectory();
                if (p != null && p.exists()) roots.add(p);
                File[] vols = new File("/storage").listFiles();
                if (vols != null) for (File f : vols)
                    if (f.isDirectory() && f.canRead() && (p == null || !f.getAbsolutePath().equals(p.getAbsolutePath())) && !f.getName().equals("emulated") && !f.getName().equals("self")) roots.add(f);
                for (File r : roots) { if (cancel) break; walk(r, all); }
            } catch (Throwable e) { /* keep what was found */ }
            running = false;
        }}, "recover-scan");
        th.setPriority(Thread.MIN_PRIORITY);
        th.start();
        return Api.json(200, "{\"ok\":true}");
    }

    static Api.Res stop() { cancel = true; return Api.json(200, "{\"ok\":true}"); }

    private static void wipe() {
        synchronized (items) { items.clear(); seen.clear(); crcs.clear(); }
        File[] l = dir.listFiles();
        if (l != null) for (File f : l) f.delete();
        dir.mkdirs();
    }

    static Api.Res status(int since) throws Exception {
        StringBuilder sb = new StringBuilder("{\"running\":").append(running).append(",\"scanned\":").append(scanned)
                .append(",\"where\":").append(JSONObject.quote(where)).append(",\"note\":").append(JSONObject.quote(note)).append(",\"items\":[");
        int n;
        synchronized (items) {
            n = items.size();
            boolean first = true;
            for (int i = Math.max(0, since); i < n && i < since + 400; i++) {
                Item it = items.get(i);
                if (!first) sb.append(',');
                first = false;
                sb.append("{\"id\":").append(it.id).append(",\"name\":").append(JSONObject.quote(it.name))
                        .append(",\"size\":").append(it.size).append(",\"src\":").append(JSONObject.quote(it.src))
                        .append(",\"date\":").append(it.date).append(",\"w\":").append(it.w).append(",\"h\":").append(it.h).append('}');
            }
        }
        return Api.json(200, sb.append("],\"count\":").append(n).append('}').toString());
    }

    private static Item get(int id) {
        synchronized (items) { return id >= 0 && id < items.size() ? items.get(id) : null; }
    }

    static Api.Res thumb(int id) {
        Item it = get(id);
        if (it == null || !it.file.isFile()) return Api.err(404, "غير موجود. أعد الفحص.");
        byte[] t = Api.makeThumb(it.file, 240);
        if (t != null) return new Api.Res(200, "image/jpeg; thumb=1", t);
        return Api.err(415, "تعذّر إنشاء مصغّرة.");
    }

    static Api.Res file(int id) {
        Item it = get(id);
        if (it == null || !it.file.isFile()) return Api.err(404, "غير موجود. أعد الفحص.");
        return Api.sendFile(it.file);
    }

    static Api.Res save(String body) throws Exception {
        JSONArray ids = new JSONObject(body).getJSONArray("ids");
        File out = new File(Environment.getExternalStorageDirectory(), "PhotoRecovery");
        if (!out.exists() && !out.mkdirs()) return Api.err(500, "تعذّر إنشاء مجلد PhotoRecovery على الهاتف.");
        int saved = 0;
        for (int i = 0; i < ids.length(); i++) {
            Item it = get(ids.getInt(i));
            if (it == null || !it.file.isFile()) continue;
            String name = it.temp ? "Recovered_" + it.id + ".jpg" : it.name;
            File dst = new File(out, name);
            if (dst.exists()) dst = new File(out, it.id + "_" + name);
            InputStream in = null; OutputStream os = null;
            try {
                in = new FileInputStream(it.file); os = new FileOutputStream(dst);
                byte[] b = new byte[16384]; int k;
                while ((k = in.read(b)) > 0) os.write(b, 0, k);
                saved++;
            } catch (Exception e) { /* skip */ }
            finally { try { if (in != null) in.close(); } catch (Exception e) {} try { if (os != null) os.close(); } catch (Exception e) {} }
        }
        return Api.json(200, "{\"saved\":" + saved + ",\"dir\":" + JSONObject.quote(out.getAbsolutePath()) + "}");
    }

    /* ---------- scan ---------- */
    private static void walk(File d, boolean all) {
        if (d == null || cancel || !d.isDirectory() || !d.canRead()) return;
        String p = d.getAbsolutePath();
        if (p.startsWith("/proc") || p.startsWith("/sys") || p.startsWith("/dev") || p.contains("/Android/obb") || p.endsWith("/PhotoRecovery")) return;
        where = p;
        File[] l = d.listFiles();
        if (l == null) return;
        String lp = p.toLowerCase(Locale.US);
        boolean hinted = lp.contains("/.") || lp.contains("trash") || lp.contains("thumbnail") || lp.contains("recycle") || lp.contains("lost");
        for (File f : l) {
            if (cancel || items.size() >= MAX_ITEMS) return;
            if (f.isDirectory()) { walk(f, all); continue; }
            if (!f.isFile() || !f.canRead()) continue;
            scanned++;
            String n = f.getName().toLowerCase(Locale.US);
            if (n.endsWith(".part")) continue;
            if (n.contains("thumbdata")) { carve(f); continue; }
            long len = f.length();
            if (len < 8) continue;
            boolean img = isImageName(n);
            if (img) {
                if (all || hinted || n.startsWith(".")) add(f, f.getName(), shortSrc(p), false, f.lastModified());
                continue;
            }
            if (len > MAX_FILE) continue;
            if (n.endsWith(".apk") || n.endsWith(".zip") || n.endsWith(".mp4") || n.endsWith(".3gp") || n.endsWith(".mkv") || n.endsWith(".mp3") || n.endsWith(".odex") || n.endsWith(".dex") || n.endsWith(".so")) continue;
            if (detect(f)) { add(f, f.getName(), shortSrc(p), false, f.lastModified()); continue; }
            carve(f);
        }
    }

    private static String shortSrc(String p) {
        String r = Environment.getExternalStorageDirectory().getAbsolutePath();
        String rel = p.startsWith(r) ? p.substring(r.length()) : p;
        if (rel.startsWith("/RootLite/.rec/")) rel = rel.substring("/RootLite/.rec".length()); /* copies made by RecStage keep their original path */
        return rel + "/";
    }

    private static boolean isImageName(String n) {
        return n.endsWith(".jpg") || n.endsWith(".jpeg") || n.endsWith(".png") || n.endsWith(".webp") || n.endsWith(".gif") || n.endsWith(".bmp")
                || n.endsWith(".heic") || n.endsWith(".heif") || n.endsWith(".dng") || n.endsWith(".avif") || n.endsWith(".tmp") || n.endsWith(".thumb");
    }

    private static boolean detect(File f) {
        InputStream in = null;
        try {
            in = new FileInputStream(f); byte[] b = new byte[12]; int n = in.read(b);
            if (n >= 3 && (b[0] & 255) == 255 && (b[1] & 255) == 216 && (b[2] & 255) == 255) return true;
            if (n >= 8 && b[0] == (byte) 137 && b[1] == 80 && b[2] == 78 && b[3] == 71) return true;
            if (n >= 12 && b[0] == 'R' && b[1] == 'I' && b[2] == 'F' && b[3] == 'F' && b[8] == 'W' && b[9] == 'E' && b[10] == 'B' && b[11] == 'P') return true;
            if (n >= 6 && b[0] == 'G' && b[1] == 'I' && b[2] == 'F' && b[3] == '8') return true;
        } catch (Exception e) { }
        finally { try { if (in != null) in.close(); } catch (Exception e) {} }
        return false;
    }

    private static boolean valid(File f) {
        BitmapFactory.Options o = new BitmapFactory.Options();
        o.inJustDecodeBounds = true;
        BitmapFactory.decodeFile(f.getAbsolutePath(), o);
        return o.outWidth > 0 && o.outHeight > 0;
    }

    private static void add(File f, String name, String src, boolean temp, long date) {
        synchronized (items) {
            if (!temp && !seen.add(f.getAbsolutePath())) return;
            if (items.size() >= MAX_ITEMS) { if (temp) f.delete(); return; }
            Item it = new Item();
            it.id = items.size(); it.name = name; it.src = src; it.size = f.length(); it.file = f; it.temp = temp; it.date = date;
            try {
                BitmapFactory.Options o = new BitmapFactory.Options();
                o.inJustDecodeBounds = true;
                BitmapFactory.decodeFile(f.getAbsolutePath(), o);
                if (o.outWidth > 0) { it.w = o.outWidth; it.h = o.outHeight; }
            } catch (Throwable e) { /* size stays unknown */ }
            items.add(it);
        }
    }

    /** streaming JPEG carve: finds FFD8 .. FFD9 runs inside any file; the source is only read */
    private static void carve(File source) {
        InputStream in = null; java.io.OutputStream out = null; File cur = null;
        boolean inside = false; long written = 0; int prev = -1;
        CRC32 crc = new CRC32();
        byte[] buf = new byte[65536];
        String src = shortSrc(source.getParent() == null ? "" : source.getParent()) + source.getName();
        try {
            in = new FileInputStream(source);
            int got;
            while ((got = in.read(buf)) > 0) {
                if (cancel) break;
                for (int i = 0; i < got; i++) {
                    int v = buf[i] & 255;
                    if (!inside) {
                        if (prev == 0xFF && v == 0xD8) {
                            cur = new File(dir, "c" + System.nanoTime() + ".jpg");
                            out = new java.io.BufferedOutputStream(new FileOutputStream(cur), 65536);
                            out.write(0xFF); out.write(0xD8);
                            crc.reset(); crc.update(0xFF); crc.update(0xD8);
                            written = 2; inside = true; prev = -1;
                            continue;
                        }
                    } else {
                        out.write(v); crc.update(v); written++;
                        if (prev == 0xFF && v == 0xD9) {
                            out.close(); out = null;
                            boolean keep = written > 1024 && written < MAX_JPG && valid(cur);
                            if (keep) {
                                String key = written + ":" + crc.getValue();
                                synchronized (items) { keep = crcs.add(key); }
                            }
                            if (keep && items.size() < MAX_ITEMS) add(cur, "Recovered_" + (items.size() + 1) + ".jpg", src, true, source.lastModified()); else cur.delete();
                            cur = null; inside = false; written = 0;
                        } else if (written > MAX_JPG) {
                            out.close(); out = null; cur.delete(); cur = null; inside = false; written = 0;
                        }
                    }
                    prev = v;
                }
                if (items.size() >= MAX_ITEMS) break;
            }
        } catch (Exception e) { }
        finally {
            try { if (in != null) in.close(); } catch (Exception e) {}
            try { if (out != null) out.close(); } catch (Exception e) {}
            if (cur != null) cur.delete();
        }
    }
}
