package org.phonesuite.helper;

import org.json.JSONArray;
import org.json.JSONObject;
import java.util.*;

/** What the phone is doing for the page right now, and the last few things it did; shown in the page's top bar. */
final class Act {
    private Act() {}
    private static final long ACTIVE = 8000;
    private static final Map<String, Long> last = new LinkedHashMap<String, Long>();
    private static final LinkedList<String[]> log = new LinkedList<String[]>();   /* {time ms, label} */

    /** the name shown for a request, or null for background polling that is not worth showing */
    static String label(String path, String method) {
        if (path.equals("/api/ping") || path.equals("/api/device") || path.equals("/api/activity") || path.startsWith("/api/notifications")
                || path.equals("/api/find/status") || path.equals("/api/install/status") || path.startsWith("/api/recover/status")
                || (path.equals("/api/sched") && !method.equals("POST")) || path.equals("/api/sched/limit")) return null;
        if (path.startsWith("/api/screen")) return "عرض الشاشة";
        if (path.startsWith("/api/input")) return "التحكم باللمس";
        if (path.startsWith("/api/camera/audio")) return "التقاط الصوت";
        if (path.startsWith("/api/camera")) return "الكاميرا";
        if (path.startsWith("/api/files")) return "تصفح الملفات";
        if (path.startsWith("/api/photos") || path.startsWith("/api/videos") || path.startsWith("/api/music") || path.startsWith("/api/documents") || path.startsWith("/api/media")) return "تصفح الوسائط";
        if (path.startsWith("/api/sms") || path.startsWith("/api/call")) return "الرسائل والمكالمات";
        if (path.startsWith("/api/contacts")) return "جهات الاتصال";
        if (path.startsWith("/api/apps")) return "التطبيقات";
        if (path.startsWith("/api/clipboard")) return "الحافظة";
        if (path.startsWith("/api/find")) return "البحث عن الهاتف";
        if (path.startsWith("/api/recover")) return "استعادة الملفات";
        if (path.startsWith("/api/install")) return "تثبيت تطبيق";
        if (path.startsWith("/api/sched") || path.startsWith("/api/rec/")) return "الجدولة والتسجيلات";
        if (path.startsWith("/api/delete")) return "حذف ملفات";
        return null;
    }

    static synchronized void touch(String path, String method) {
        String l = label(path, method);
        if (l == null) return;
        long now = System.currentTimeMillis();
        Long p = last.get(l);
        last.put(l, now);
        if (p == null || now - p > 30000) {
            log.addFirst(new String[]{String.valueOf(now), l});
            while (log.size() > 25) log.removeLast();
        }
    }

    static synchronized Api.Res state(android.content.Context c) throws Exception {
        long now = System.currentTimeMillis();
        JSONArray cur = new JSONArray(), lg = new JSONArray();
        for (Map.Entry<String, Long> e : last.entrySet()) if (now - e.getValue() < ACTIVE) cur.put(e.getKey());
        for (String[] r : log) lg.put(new JSONObject().put("t", Long.parseLong(r[0])).put("l", r[1]));
        return Api.json(200, new JSONObject().put("now", cur).put("rec", Rec.runningNames(c)).put("ago", now).put("log", lg).toString());
    }
}
