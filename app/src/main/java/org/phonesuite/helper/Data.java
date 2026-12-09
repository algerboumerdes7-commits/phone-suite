package org.phonesuite.helper;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.ContentProviderOperation;
import android.content.ContentResolver;
import android.content.ContentUris;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.provider.ContactsContract;
import android.media.MediaScannerConnection;
import android.provider.MediaStore;
import android.util.Base64;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.RandomAccessFile;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TimeZone;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;

/** Clipboard, contacts, music, documents, delete and new-folder: the parts of the page's API beyond files and photos. */
final class Data {
    private Data() {}

    private static String iso(long ms) {
        SimpleDateFormat f = new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US);
        f.setTimeZone(TimeZone.getTimeZone("UTC"));
        return f.format(new Date(ms));
    }

    private static String q(String s) { return JSONObject.quote(s == null ? "" : s); }

    /* ---------- clipboard ---------- */
    private static final List<String[]> hist = new ArrayList<String[]>();   /* newest first: from, text, date */
    private static String lastClip = null;
    private static long lastClipMs = 0;

    private static <T> T onMain(final Callable<T> job) throws Exception {
        if (Looper.myLooper() == Looper.getMainLooper()) return job.call();
        final Object[] out = new Object[2];
        final CountDownLatch done = new CountDownLatch(1);
        new Handler(Looper.getMainLooper()).post(new Runnable() {
            public void run() {
                try { out[0] = job.call(); } catch (Throwable e) { out[1] = e; }
                done.countDown();
            }
        });
        if (!done.await(15, java.util.concurrent.TimeUnit.SECONDS)) throw new Exception("انتهت مهلة الانتظار.");
        if (out[1] instanceof RuntimeException) throw (RuntimeException) out[1];
        if (out[1] != null) throw new Exception((Throwable) out[1]);
        @SuppressWarnings("unchecked") T r = (T) out[0];
        return r;
    }

    private static void addHist(String from, String text) {
        hist.add(0, new String[]{from, text, iso(System.currentTimeMillis())});
        while (hist.size() > 30) hist.remove(hist.size() - 1);
    }

    static Api.Res clipGet(final Context c) throws Exception {
        String t = onMain(new Callable<String>() {
            public String call() {
                ClipboardManager cm = (ClipboardManager) c.getSystemService(Context.CLIPBOARD_SERVICE);
                if (cm == null || !cm.hasPrimaryClip()) return "";
                ClipData d = cm.getPrimaryClip();
                if (d == null || d.getItemCount() == 0) return "";
                CharSequence s = d.getItemAt(0).coerceToText(c);
                return s == null ? "" : s.toString();
            }
        });
        synchronized (Data.class) {
            if (!t.isEmpty() && !t.equals(lastClip)) {
                if (lastClip != null) addHist("phone", t);
                lastClip = t;
                lastClipMs = System.currentTimeMillis();
            }
            StringBuilder sb = new StringBuilder("{\"text\":").append(q(t)).append(",\"date\":\"").append(iso(lastClipMs)).append("\",\"history\":[");
            for (int i = 0; i < hist.size(); i++) {
                String[] h = hist.get(i);
                if (i > 0) sb.append(',');
                sb.append("{\"from\":").append(q(h[0])).append(",\"text\":").append(q(h[1])).append(",\"date\":").append(q(h[2])).append('}');
            }
            return Api.json(200, sb.append("]}").toString());
        }
    }

    static Api.Res clipSet(final Context c, String body) throws Exception {
        final String t = new JSONObject(body).optString("text", "");
        onMain(new Callable<Boolean>() {
            public Boolean call() {
                ClipboardManager cm = (ClipboardManager) c.getSystemService(Context.CLIPBOARD_SERVICE);
                cm.setPrimaryClip(ClipData.newPlainText("PhoneSuite", t));
                return true;
            }
        });
        synchronized (Data.class) {
            if (!t.isEmpty()) { addHist("pc", t); lastClip = t; lastClipMs = System.currentTimeMillis(); }
        }
        return Api.json(200, "{\"ok\":true}");
    }

    /* ---------- contacts ---------- */
    static Api.Res contacts(Context c) {
        ContentResolver r = c.getContentResolver();
        Map<Long, String> names = new LinkedHashMap<Long, String>();
        Cursor cu = r.query(ContactsContract.Contacts.CONTENT_URI, new String[]{ContactsContract.Contacts._ID, ContactsContract.Contacts.DISPLAY_NAME},
                null, null, ContactsContract.Contacts.DISPLAY_NAME + " COLLATE NOCASE ASC");
        if (cu != null) {
            try { while (cu.moveToNext()) names.put(cu.getLong(0), cu.getString(1)); } finally { cu.close(); }
        }
        Map<Long, List<String>> phones = new HashMap<Long, List<String>>();
        cu = r.query(ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                new String[]{ContactsContract.CommonDataKinds.Phone.CONTACT_ID, ContactsContract.CommonDataKinds.Phone.NUMBER}, null, null, null);
        if (cu != null) {
            try {
                while (cu.moveToNext()) {
                    List<String> l = phones.get(cu.getLong(0));
                    if (l == null) { l = new ArrayList<String>(); phones.put(cu.getLong(0), l); }
                    String n = cu.getString(1);
                    if (n != null && !l.contains(n)) l.add(n);
                }
            } finally { cu.close(); }
        }
        Map<Long, String> mails = new HashMap<Long, String>();
        cu = r.query(ContactsContract.CommonDataKinds.Email.CONTENT_URI,
                new String[]{ContactsContract.CommonDataKinds.Email.CONTACT_ID, ContactsContract.CommonDataKinds.Email.ADDRESS}, null, null, null);
        if (cu != null) {
            try { while (cu.moveToNext()) if (!mails.containsKey(cu.getLong(0))) mails.put(cu.getLong(0), cu.getString(1)); } finally { cu.close(); }
        }
        StringBuilder sb = new StringBuilder("[");
        boolean first = true;
        for (Map.Entry<Long, String> e : names.entrySet()) {
            if (!first) sb.append(',');
            first = false;
            sb.append("{\"id\":").append(e.getKey()).append(",\"name\":").append(q(e.getValue())).append(",\"phones\":[");
            List<String> l = phones.get(e.getKey());
            if (l != null) for (int i = 0; i < l.size(); i++) { if (i > 0) sb.append(','); sb.append(q(l.get(i))); }
            sb.append("],\"email\":").append(q(mails.get(e.getKey()))).append('}');
        }
        return Api.json(200, sb.append(']').toString());
    }

    static Api.Res saveContact(Context c, String body) throws Exception {
        JSONObject o = new JSONObject(body);
        String name = o.optString("name", "").trim(), email = o.optString("email", "").trim();
        JSONArray ph = o.optJSONArray("phones");
        if (name.isEmpty()) return Api.err(400, "اكتب اسم جهة الاتصال.");
        ContentResolver r = c.getContentResolver();
        long contactId = o.optLong("id", 0);
        ArrayList<ContentProviderOperation> ops = new ArrayList<ContentProviderOperation>();
        long raw = 0;
        if (contactId > 0) {
            Cursor cu = r.query(ContactsContract.RawContacts.CONTENT_URI, new String[]{ContactsContract.RawContacts._ID},
                    ContactsContract.RawContacts.CONTACT_ID + "=?", new String[]{String.valueOf(contactId)}, null);
            if (cu != null) { try { if (cu.moveToFirst()) raw = cu.getLong(0); } finally { cu.close(); } }
            if (raw == 0) return Api.err(404, "جهة الاتصال غير موجودة.");
            ops.add(ContentProviderOperation.newDelete(ContactsContract.Data.CONTENT_URI)
                    .withSelection(ContactsContract.Data.RAW_CONTACT_ID + "=? AND " + ContactsContract.Data.MIMETYPE + " IN (?,?,?)",
                            new String[]{String.valueOf(raw), ContactsContract.CommonDataKinds.StructuredName.CONTENT_ITEM_TYPE,
                                    ContactsContract.CommonDataKinds.Phone.CONTENT_ITEM_TYPE, ContactsContract.CommonDataKinds.Email.CONTENT_ITEM_TYPE}).build());
        } else {
            ops.add(ContentProviderOperation.newInsert(ContactsContract.RawContacts.CONTENT_URI)
                    .withValue(ContactsContract.RawContacts.ACCOUNT_TYPE, null).withValue(ContactsContract.RawContacts.ACCOUNT_NAME, null).build());
        }
        ContentProviderOperation.Builder b = ContentProviderOperation.newInsert(ContactsContract.Data.CONTENT_URI);
        if (raw > 0) b.withValue(ContactsContract.Data.RAW_CONTACT_ID, raw); else b.withValueBackReference(ContactsContract.Data.RAW_CONTACT_ID, 0);
        ops.add(b.withValue(ContactsContract.Data.MIMETYPE, ContactsContract.CommonDataKinds.StructuredName.CONTENT_ITEM_TYPE)
                .withValue(ContactsContract.CommonDataKinds.StructuredName.DISPLAY_NAME, name).build());
        if (ph != null) for (int i = 0; i < ph.length(); i++) {
            String p = ph.optString(i, "").trim();
            if (p.isEmpty()) continue;
            ContentProviderOperation.Builder pb = ContentProviderOperation.newInsert(ContactsContract.Data.CONTENT_URI);
            if (raw > 0) pb.withValue(ContactsContract.Data.RAW_CONTACT_ID, raw); else pb.withValueBackReference(ContactsContract.Data.RAW_CONTACT_ID, 0);
            ops.add(pb.withValue(ContactsContract.Data.MIMETYPE, ContactsContract.CommonDataKinds.Phone.CONTENT_ITEM_TYPE)
                    .withValue(ContactsContract.CommonDataKinds.Phone.NUMBER, p)
                    .withValue(ContactsContract.CommonDataKinds.Phone.TYPE, ContactsContract.CommonDataKinds.Phone.TYPE_MOBILE).build());
        }
        if (!email.isEmpty()) {
            ContentProviderOperation.Builder eb = ContentProviderOperation.newInsert(ContactsContract.Data.CONTENT_URI);
            if (raw > 0) eb.withValue(ContactsContract.Data.RAW_CONTACT_ID, raw); else eb.withValueBackReference(ContactsContract.Data.RAW_CONTACT_ID, 0);
            ops.add(eb.withValue(ContactsContract.Data.MIMETYPE, ContactsContract.CommonDataKinds.Email.CONTENT_ITEM_TYPE)
                    .withValue(ContactsContract.CommonDataKinds.Email.ADDRESS, email)
                    .withValue(ContactsContract.CommonDataKinds.Email.TYPE, ContactsContract.CommonDataKinds.Email.TYPE_HOME).build());
        }
        android.content.ContentProviderResult[] res = r.applyBatch(ContactsContract.AUTHORITY, ops);
        if (contactId <= 0 && res.length > 0 && res[0].uri != null) {
            long rawId = ContentUris.parseId(res[0].uri);
            Cursor cu = r.query(ContactsContract.RawContacts.CONTENT_URI, new String[]{ContactsContract.RawContacts.CONTACT_ID},
                    ContactsContract.RawContacts._ID + "=?", new String[]{String.valueOf(rawId)}, null);
            if (cu != null) { try { if (cu.moveToFirst()) contactId = cu.getLong(0); } finally { cu.close(); } }
        }
        return Api.json(200, "{\"id\":" + contactId + "}");
    }

    /* ---------- music and documents (MediaStore) ---------- */
    static Api.Res music(Context c) {
        StringBuilder sb = new StringBuilder("[");
        Cursor cu = c.getContentResolver().query(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                new String[]{MediaStore.Audio.Media._ID, MediaStore.Audio.Media.TITLE, MediaStore.Audio.Media.ARTIST,
                        MediaStore.Audio.Media.DURATION, MediaStore.Audio.Media.SIZE},
                MediaStore.Audio.Media.IS_MUSIC + "!=0", null, MediaStore.Audio.Media.TITLE + " COLLATE NOCASE ASC");
        boolean first = true;
        if (cu != null) {
            try {
                int n = 0;
                while (cu.moveToNext() && n++ < 5000) {
                    String artist = cu.getString(2);
                    if (artist != null && artist.equals("<unknown>")) artist = "";
                    if (!first) sb.append(',');
                    first = false;
                    sb.append("{\"id\":").append(cu.getLong(0)).append(",\"title\":").append(q(cu.getString(1)))
                            .append(",\"artist\":").append(q(artist)).append(",\"seconds\":").append(cu.getLong(3) / 1000)
                            .append(",\"size\":").append(cu.getLong(4)).append('}');
                }
            } finally { cu.close(); }
        }
        return Api.json(200, sb.append(']').toString());
    }

    private static final String[] DOC_EXT = {"pdf", "doc", "docx", "xls", "xlsx", "ppt", "pptx", "txt", "odt", "rtf", "csv", "epub"};

    static Api.Res documents(Context c) {
        StringBuilder where = new StringBuilder();
        String[] args = new String[DOC_EXT.length];
        for (int i = 0; i < DOC_EXT.length; i++) {
            if (i > 0) where.append(" OR ");
            where.append(MediaStore.Files.FileColumns.DATA).append(" LIKE ?");
            args[i] = "%." + DOC_EXT[i];
        }
        StringBuilder sb = new StringBuilder("[");
        Cursor cu = c.getContentResolver().query(MediaStore.Files.getContentUri("external"),
                new String[]{MediaStore.Files.FileColumns._ID, MediaStore.Files.FileColumns.DATA, MediaStore.Files.FileColumns.SIZE, MediaStore.Files.FileColumns.DATE_MODIFIED},
                where.toString(), args, MediaStore.Files.FileColumns.DATE_MODIFIED + " DESC");
        boolean first = true;
        if (cu != null) {
            try {
                int n = 0;
                while (cu.moveToNext() && n++ < 5000) {
                    String p = cu.getString(1);
                    if (p == null) continue;
                    String name = new File(p).getName();
                    int dot = name.lastIndexOf('.');
                    String ext = dot >= 0 ? name.substring(dot + 1).toLowerCase(Locale.US) : "";
                    if (!first) sb.append(',');
                    first = false;
                    sb.append("{\"id\":").append(cu.getLong(0)).append(",\"name\":").append(q(name)).append(",\"ext\":").append(q(ext))
                            .append(",\"size\":").append(cu.getLong(2)).append(",\"date\":\"").append(iso(cu.getLong(3) * 1000L)).append("\"}");
                }
            } finally { cu.close(); }
        }
        return Api.json(200, sb.append(']').toString());
    }

    /** real file of a MediaStore row (kind: photos, videos, music, documents) */
    static File mediaPath(Context c, String kind, long id) {
        Uri uri = kind.equals("photos") ? MediaStore.Images.Media.EXTERNAL_CONTENT_URI
                : kind.equals("videos") ? MediaStore.Video.Media.EXTERNAL_CONTENT_URI
                : kind.equals("music") ? MediaStore.Audio.Media.EXTERNAL_CONTENT_URI : MediaStore.Files.getContentUri("external");
        Cursor cu = c.getContentResolver().query(uri, new String[]{"_data"}, "_id=?", new String[]{String.valueOf(id)}, null);
        if (cu == null) return null;
        try { return cu.moveToFirst() && cu.getString(0) != null ? new File(cu.getString(0)) : null; } finally { cu.close(); }
    }

    /** size, length and tags of one photo / video / song, read from the file itself */
    static Api.Res meta(Context c, String kind, long id) {
        try {
            File f = mediaPath(c, kind, id);
            if (f == null || !f.exists()) return Api.json(200, "{}");
            JSONObject o = new JSONObject();
            if (kind.equals("photos")) {
                android.graphics.BitmapFactory.Options op = new android.graphics.BitmapFactory.Options();
                op.inJustDecodeBounds = true;
                android.graphics.BitmapFactory.decodeFile(f.getPath(), op);
                if (op.outWidth > 0) { o.put("w", op.outWidth); o.put("h", op.outHeight); }
            } else {
                android.media.MediaMetadataRetriever m = new android.media.MediaMetadataRetriever();
                try {
                    m.setDataSource(f.getPath());
                    String d = m.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_DURATION);
                    if (d != null) o.put("seconds", Math.round(Long.parseLong(d) / 1000.0));
                    if (kind.equals("videos")) {
                        String w = m.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH),
                                h = m.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT);
                        if (w != null && h != null) { o.put("w", Integer.parseInt(w)); o.put("h", Integer.parseInt(h)); }
                    } else {
                        String t = m.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_TITLE),
                                a = m.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_ARTIST),
                                b = m.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_ALBUM);
                        if (t != null) o.put("title", t);
                        if (a != null) o.put("artist", a);
                        if (b != null) o.put("album", b);
                    }
                } finally { try { m.release(); } catch (Throwable e) { /* ignore */ } }
            }
            return Api.json(200, o.toString());
        } catch (Throwable e) {
            return Api.json(200, "{}");
        }
    }

    /* ---------- delete / new folder ---------- */
    private static boolean deleteTree(File f) {
        if (f.isDirectory()) {
            File[] k = f.listFiles();
            if (k != null) for (File x : k) deleteTree(x);
        }
        return f.delete();
    }

    static Api.Res delete(Context c, String body, Api.Resolver res) throws Exception {
        JSONObject o = new JSONObject(body);
        String kind = o.optString("kind", "");
        JSONArray ids = o.optJSONArray("ids");
        if (ids == null) return Api.err(400, "لا عناصر للحذف.");
        int n = 0;
        ContentResolver r = c.getContentResolver();
        for (int i = 0; i < ids.length(); i++) {
            if (kind.equals("files")) {
                File f = res.resolve(ids.optString(i, ""));
                if (f != null && f.exists() && !f.equals(res.resolve("/"))) {
                    boolean wasFile = f.isFile();
                    if (deleteTree(f)) {
                        n++;
                        if (wasFile) try { MediaScannerConnection.scanFile(c, new String[]{f.getPath()}, null, null); } catch (Throwable e) { /* gallery refresh is optional */ }
                    }
                }
            } else if (kind.equals("contacts")) {
                n += r.delete(ContentUris.withAppendedId(ContactsContract.Contacts.CONTENT_URI, ids.optLong(i)), null, null) > 0 ? 1 : 0;
            } else if (kind.equals("photos") || kind.equals("videos") || kind.equals("documents")) {
                long id = ids.optLong(i);
                File f = mediaPath(c, kind, id);
                boolean ok = f == null || !f.exists() || f.delete();
                Uri base = kind.equals("photos") ? MediaStore.Images.Media.EXTERNAL_CONTENT_URI
                        : kind.equals("videos") ? MediaStore.Video.Media.EXTERNAL_CONTENT_URI : MediaStore.Files.getContentUri("external");
                try { r.delete(ContentUris.withAppendedId(base, id), null, null); } catch (Throwable e) { /* the row may already be gone */ }
                if (ok) n++;
            }
        }
        return Api.json(200, "{\"ok\":true,\"deleted\":" + n + "}");
    }

    private static boolean copyTree(File from, File to) throws java.io.IOException {
        if (from.isDirectory()) {
            if (!to.isDirectory() && !to.mkdirs()) return false;
            File[] k = from.listFiles();
            boolean ok = true;
            if (k != null) for (File x : k) ok &= copyTree(x, new File(to, x.getName()));
            return ok;
        }
        java.io.InputStream in = new java.io.FileInputStream(from);
        java.io.OutputStream out;
        try { out = new java.io.FileOutputStream(to); } catch (Throwable e) { in.close(); throw e; }
        try {
            byte[] b = new byte[65536];
            int n;
            while ((n = in.read(b)) > 0) out.write(b, 0, n);
        } finally { try { in.close(); } catch (Exception e) { /* ignore */ } out.close(); }
        return true;
    }

    private static File freeName(File dir, String name) {
        File f = new File(dir, name);
        if (!f.exists()) return f;
        int dot = name.lastIndexOf('.');
        String b = dot > 0 ? name.substring(0, dot) : name, e = dot > 0 ? name.substring(dot) : "";
        for (int i = 2; i < 1000; i++) { f = new File(dir, b + " (" + i + ")" + e); if (!f.exists()) return f; }
        return f;
    }

    /** copy or move files/folders into another folder; the same name in the target is never overwritten (a counter is added). */
    static Api.Res transfer(String body, Api.Resolver res, boolean move) throws Exception {
        JSONObject o = new JSONObject(body);
        JSONArray ps = o.optJSONArray("paths");
        File dir = res.resolve(o.optString("to", ""));
        if (ps == null || dir == null || !dir.isDirectory()) return Api.err(400, "المجلد الهدف غير صالح.");
        int done = 0, failed = 0;
        for (int i = 0; i < ps.length(); i++) {
            File f = res.resolve(ps.optString(i, ""));
            try {
                if (f == null || !f.exists() || f.equals(res.resolve("/"))) { failed++; continue; }
                if (f.isDirectory() && (dir.getCanonicalPath() + "/").startsWith(f.getCanonicalPath() + "/")) { failed++; continue; }
                File t = freeName(dir, f.getName());
                if (move && f.getParentFile() != null && f.getParentFile().getCanonicalPath().equals(dir.getCanonicalPath())) { done++; continue; }
                boolean ok = move && f.renameTo(t);
                if (!ok) {
                    ok = copyTree(f, t);
                    if (ok && move) deleteTree(f);
                }
                if (ok) done++; else failed++;
            } catch (Exception e) { failed++; }
        }
        return Api.json(200, "{\"ok\":true,\"done\":" + done + ",\"failed\":" + failed + "}");
    }

    static Api.Res rename(String body, Api.Resolver res) throws Exception {
        JSONObject o = new JSONObject(body);
        File f = res.resolve(o.optString("path", ""));
        String n = o.optString("name", "").trim();
        if (f == null || !f.exists() || f.equals(res.resolve("/"))) return Api.err(400, "المسار غير صالح.");
        if (n.isEmpty() || n.indexOf('/') >= 0 || n.indexOf('\\') >= 0 || n.equals(".") || n.equals("..")) return Api.err(400, "الاسم غير صالح.");
        File t = new File(f.getParentFile(), n);
        if (t.exists()) return Api.err(409, "يوجد ملف بهذا الاسم.");
        if (!f.renameTo(t)) return Api.err(500, "تعذّرت إعادة التسمية.");
        return Api.json(200, "{\"ok\":true}");
    }

    static Api.Res mkdir(String body, Api.Resolver res) throws Exception {
        File f = res.resolve(new JSONObject(body).optString("path", ""));
        if (f == null) return Api.err(400, "مسار غير مسموح.");
        if (f.isDirectory() || f.mkdirs()) return Api.json(200, "{\"ok\":true}");
        return Api.err(400, "تعذّر إنشاء المجلد.");
    }

    /** One piece of an upload from the page. The pieces are collected in "name.phsuite.part" and renamed after the last one. */
    static Api.Res uploadChunk(Context c, String body, Api.Resolver res) throws Exception {
        JSONObject o = new JSONObject(body);
        String web = o.optString("path", "");
        long off = o.optLong("off", 0);
        boolean last = o.optBoolean("last", false);
        byte[] d = Base64.decode(o.optString("b64", ""), Base64.DEFAULT);
        File f = res.resolve(web);
        if (f == null || web.endsWith("/") || f.getName().isEmpty()) return Api.err(400, "مسار غير مسموح.");
        File dir = f.getParentFile();
        if (dir == null || !dir.isDirectory()) return Api.err(404, "المجلد الهدف غير موجود.");
        File part = new File(dir, f.getName() + ".phsuite.part");
        RandomAccessFile raf = new RandomAccessFile(part, "rw");
        try {
            if (off == 0) raf.setLength(0);
            else if (raf.length() != off) return Api.err(409, "ترتيب أجزاء الرفع غير صحيح. أعد رفع الملف.");
            raf.seek(off);
            raf.write(d);
        } finally { raf.close(); }
        String finalName = f.getName();
        if (last) {
            File t = f;
            String nm = f.getName();
            int dot = nm.lastIndexOf('.');
            String stem = dot > 0 ? nm.substring(0, dot) : nm, ext = dot > 0 ? nm.substring(dot) : "";
            for (int n = 1; t.exists(); n++) t = new File(dir, stem + " (" + n + ")" + ext);
            if (!part.renameTo(t)) return Api.err(500, "تعذّر حفظ الملف في الهاتف.");
            finalName = t.getName();
            try { MediaScannerConnection.scanFile(c, new String[]{t.getPath()}, null, null); } catch (Throwable e) { /* gallery refresh is optional */ }
        }
        return Api.json(200, "{\"ok\":true,\"name\":" + q(finalName) + "}");
    }
}
