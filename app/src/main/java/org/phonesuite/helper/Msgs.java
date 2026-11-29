package org.phonesuite.helper;

import android.content.ContentResolver;
import android.content.Context;
import android.content.ContentValues;
import android.content.Intent;
import android.database.Cursor;
import android.net.Uri;
import android.provider.CallLog;
import android.provider.ContactsContract;
import android.telephony.SmsManager;

import org.json.JSONObject;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.TimeZone;

/** Text messages (read, send) and the call log (read, ask the phone's dialer to call). */
final class Msgs {
    private Msgs() {}

    private static final Uri SMS = Uri.parse("content://sms");

    private static String iso(long ms) {
        SimpleDateFormat f = new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US);
        f.setTimeZone(TimeZone.getTimeZone("UTC"));
        return f.format(new Date(ms));
    }

    private static String q(String s) { return JSONObject.quote(s == null ? "" : s); }

    /** the last 9 digits are enough to match "+213 555…" with "0555…" */
    private static String key(String num) {
        if (num == null) return "";
        StringBuilder d = new StringBuilder();
        for (int i = 0; i < num.length(); i++) if (Character.isDigit(num.charAt(i))) d.append(num.charAt(i));
        return d.length() > 9 ? d.substring(d.length() - 9) : d.toString();
    }

    private static Map<String, String> names(Context c) {
        Map<String, String> m = new HashMap<String, String>();
        try {
            Cursor cu = c.getContentResolver().query(ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                    new String[]{ContactsContract.CommonDataKinds.Phone.NUMBER, ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME}, null, null, null);
            if (cu != null) {
                try { while (cu.moveToNext()) { String k = key(cu.getString(0)); if (!k.isEmpty() && !m.containsKey(k)) m.put(k, cu.getString(1)); } } finally { cu.close(); }
            }
        } catch (SecurityException e) { /* contacts permission missing: show numbers only */ }
        return m;
    }

    /* ---------- messages ---------- */
    private static final class Conv { long id; String address, last; long date; int unread, count; }

    static Api.Res conversations(Context c) {
        Map<Long, Conv> map = new LinkedHashMap<Long, Conv>();
        Cursor cu = c.getContentResolver().query(SMS, new String[]{"thread_id", "address", "body", "date", "type", "read"}, null, null, "date DESC");
        if (cu != null) {
            try {
                int n = 0;
                while (cu.moveToNext() && n++ < 8000) {
                    long t = cu.getLong(0);
                    Conv v = map.get(t);
                    if (v == null) { v = new Conv(); v.id = t; v.address = cu.getString(1); v.last = cu.getString(2); v.date = cu.getLong(3); map.put(t, v); }
                    v.count++;
                    if (cu.getInt(4) == 1 && cu.getInt(5) == 0) v.unread++;
                }
            } finally { cu.close(); }
        }
        Map<String, String> nm = names(c);
        StringBuilder sb = new StringBuilder("[");
        boolean first = true;
        for (Conv v : map.values()) {
            if (!first) sb.append(',');
            first = false;
            String name = nm.get(key(v.address));
            sb.append("{\"id\":").append(v.id).append(",\"address\":").append(q(v.address)).append(",\"name\":").append(q(name))
                    .append(",\"last\":").append(q(v.last)).append(",\"date\":\"").append(iso(v.date)).append("\",\"unread\":").append(v.unread)
                    .append(",\"count\":").append(v.count).append('}');
        }
        return Api.json(200, sb.append(']').toString());
    }

    static Api.Res thread(Context c, long id) {
        StringBuilder sb = new StringBuilder("[");
        Cursor cu = c.getContentResolver().query(SMS, new String[]{"_id", "body", "date", "type"}, "thread_id=?", new String[]{String.valueOf(id)}, "date ASC");
        boolean first = true;
        if (cu != null) {
            try {
                while (cu.moveToNext()) {
                    if (!first) sb.append(',');
                    first = false;
                    sb.append("{\"id\":").append(cu.getLong(0)).append(",\"out\":").append(cu.getInt(3) != 1)
                            .append(",\"text\":").append(q(cu.getString(1))).append(",\"date\":\"").append(iso(cu.getLong(2))).append("\"}");
                }
            } finally { cu.close(); }
        }
        return Api.json(200, sb.append(']').toString());
    }

    static Api.Res send(Context c, String body) throws Exception {
        JSONObject o = new JSONObject(body);
        String to = o.optString("to", "").trim(), text = o.optString("text", "");
        if (to.isEmpty() || text.isEmpty()) return Api.err(400, "اكتب الرقم والنص.");
        SmsManager sm = SmsManager.getDefault();
        sm.sendMultipartTextMessage(to, null, sm.divideMessage(text), null, null);
        long tid = 0;
        Cursor cu = c.getContentResolver().query(SMS, new String[]{"thread_id", "address"}, null, null, "date DESC LIMIT 500");
        if (cu != null) {
            try { while (cu.moveToNext()) if (key(cu.getString(1)).equals(key(to))) { tid = cu.getLong(0); break; } } finally { cu.close(); }
        }
        return Api.json(200, "{\"ok\":true,\"id\":" + tid + "}");
    }

    /** only the phone's default messages app may change the message store, so this is best effort */
    static Api.Res markRead(Context c, long id) {
        try {
            ContentValues v = new ContentValues();
            v.put("read", 1);
            c.getContentResolver().update(SMS, v, "thread_id=? AND read=0", new String[]{String.valueOf(id)});
        } catch (Throwable e) { /* not the default messages app */ }
        return Api.json(200, "{\"ok\":true}");
    }

    /* ---------- calls ---------- */
    static Api.Res calls(Context c) {
        Map<String, String> nm = names(c);
        StringBuilder sb = new StringBuilder("[");
        Cursor cu = c.getContentResolver().query(CallLog.Calls.CONTENT_URI,
                new String[]{CallLog.Calls._ID, CallLog.Calls.NUMBER, CallLog.Calls.CACHED_NAME, CallLog.Calls.TYPE, CallLog.Calls.DURATION, CallLog.Calls.DATE},
                null, null, CallLog.Calls.DATE + " DESC");
        boolean first = true;
        if (cu != null) {
            try {
                int n = 0;
                while (cu.moveToNext() && n++ < 1000) {
                    int t = cu.getInt(3);
                    String type = t == CallLog.Calls.OUTGOING_TYPE ? "out" : (t == CallLog.Calls.INCOMING_TYPE || t == CallLog.Calls.VOICEMAIL_TYPE) ? "in" : "missed";
                    String number = cu.getString(1), name = cu.getString(2);
                    if (name == null || name.isEmpty()) name = nm.get(key(number));
                    if (!first) sb.append(',');
                    first = false;
                    sb.append("{\"id\":").append(cu.getLong(0)).append(",\"name\":").append(q(name)).append(",\"number\":").append(q(number))
                            .append(",\"type\":\"").append(type).append("\",\"seconds\":").append(cu.getLong(4))
                            .append(",\"date\":\"").append(iso(cu.getLong(5))).append("\"}");
                }
            } finally { cu.close(); }
        }
        return Api.json(200, sb.append(']').toString());
    }

    /** opens the phone's dialer with the number typed in; the call itself is started on the phone */
    static Api.Res dial(Context c, String body) throws Exception {
        String n = new JSONObject(body).optString("number", "").trim();
        if (n.isEmpty()) return Api.err(400, "اكتب الرقم.");
        Intent i = new Intent(Intent.ACTION_DIAL, Uri.fromParts("tel", n, null));
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        c.startActivity(i);
        return Api.json(200, "{\"ok\":true}");
    }
}
