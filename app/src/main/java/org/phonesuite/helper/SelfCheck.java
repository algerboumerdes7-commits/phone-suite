package org.phonesuite.helper;

import android.Manifest;
import android.content.Context;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.PowerManager;
import android.os.StatFs;
import android.os.Environment;
import org.json.JSONArray;
import org.json.JSONObject;

/** What works on the phone and what needs attention, for the page's "فحص الجهاز" box. */
final class SelfCheck {
    private SelfCheck() {}

    private static void add(JSONArray a, boolean ok, String label, String detail) throws Exception {
        a.put(new JSONObject().put("ok", ok).put("label", label).put("detail", detail));
    }

    private static boolean has(Context c, String p) { return Build.VERSION.SDK_INT < 23 || c.checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED; }

    static Api.Res run(Context c) throws Exception {
        JSONArray a = new JSONArray();
        boolean st = has(c, Manifest.permission.READ_EXTERNAL_STORAGE) && has(c, Manifest.permission.WRITE_EXTERNAL_STORAGE);
        add(a, st, "الوصول إلى الملفات", st ? "مسموح." : "غير مسموح: افتح التطبيق على الهاتف واسمح بالتخزين.");
        add(a, has(c, Manifest.permission.CAMERA), "الكاميرا", has(c, Manifest.permission.CAMERA) ? "مسموحة." : "غير مسموحة: اسمح بالكاميرا من التطبيق.");
        add(a, has(c, Manifest.permission.RECORD_AUDIO), "الميكروفون", has(c, Manifest.permission.RECORD_AUDIO) ? "مسموح." : "غير مسموح: اسمح بالميكروفون من التطبيق.");
        boolean sms = has(c, Manifest.permission.READ_SMS) && has(c, Manifest.permission.SEND_SMS);
        add(a, sms, "الرسائل", sms ? "مسموحة." : "غير مسموحة: اسمح بالرسائل من التطبيق.");
        boolean con = has(c, Manifest.permission.READ_CONTACTS) && has(c, Manifest.permission.READ_CALL_LOG);
        add(a, con, "جهات الاتصال وسجل المكالمات", con ? "مسموحة." : "غير مسموحة: اسمح بها من التطبيق.");
        boolean loc = has(c, Manifest.permission.ACCESS_FINE_LOCATION);
        add(a, loc, "صلاحية الموقع", loc ? "مسموحة." : "غير مسموحة: لن يعمل البحث عن الهاتف.");
        add(a, Ctl.enabled(), "التحكم باللمس (خدمة إمكانية الوصول)", Ctl.enabled() ? "مفعّلة." : "غير مفعّلة: فعّلها من إعدادات الهاتف > إمكانية الوصول.");
        add(a, NotifService.enabled(), "قراءة الإشعارات", NotifService.enabled() ? "مفعّلة." : "غير مفعّلة: فعّلها من إعدادات الهاتف > الإشعارات > الوصول إلى الإشعارات.");
        add(a, Scr.granted(), "عرض الشاشة وتسجيلها", Scr.granted() ? "مسموح." : "غير مسموح: افتح التطبيق على الهاتف واضغط «السماح بعرض الشاشة». يضيع الإذن عند إعادة تشغيل الخدمة.");
        try {
            boolean ig = Build.VERSION.SDK_INT < 23 || ((PowerManager) c.getSystemService(Context.POWER_SERVICE)).isIgnoringBatteryOptimizations(c.getPackageName());
            add(a, ig, "استثناء من توفير البطارية", ig ? "مستثنى." : "غير مستثنى: قد يوقف النظام التطبيق والجدولة. استثنِه من إعدادات البطارية.");
        } catch (Throwable e) { /* ignore */ }
        try {
            StatFs s = new StatFs(Environment.getExternalStorageDirectory().getPath());
            long free = s.getAvailableBytes() / 1048576L;
            add(a, free > 300, "المساحة الفارغة", free + " ميغابت" + (free > 300 ? "." : " فقط: قد تفشل التسجيلات."));
        } catch (Throwable e) { /* ignore */ }
        add(a, true, "اتصال الهاتف بالمرحّل", "يعمل (وصلك هذا الرد عبره).");
        return Api.json(200, new JSONObject().put("platform", "android").put("version", Build.MODEL).put("checks", a).toString());
    }
}
