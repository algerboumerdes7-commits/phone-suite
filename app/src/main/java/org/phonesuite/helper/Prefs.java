package org.phonesuite.helper;

import android.content.Context;
import android.content.SharedPreferences;

import java.security.SecureRandom;

/** Saved settings: relay address, relay token, pairing PIN and this phone's id. */
final class Prefs {
    private Prefs() {}

    static SharedPreferences p(Context c) {
        return c.getSharedPreferences("phonesuite", Context.MODE_PRIVATE);
    }

    static String url(Context c) { return p(c).getString("url", ""); }
    static String session(Context c) {
        String v = p(c).getString("session", "main").trim().replaceAll("[^A-Za-z0-9_.-]", "");
        return v.isEmpty() ? "main" : v;
    }
    /** minutes between the checks that bring the connection back when it dropped */
    static int retryMin(Context c) { int v = p(c).getInt("retry_min", 2); return v < 1 ? 1 : v > 60 ? 60 : v; }
    static String token(Context c) { return p(c).getString("token", ""); }

    static String pin(Context c) {
        /* رمز هذا البناء بالذات (إن وُجد) يتفوّق دائماً على أي رمز محفوظ من تثبيت سابق — تحديث التطبيق
           (adb install -r) لا يمسح بيانات التطبيق، فبدون هذا كان الرمز القديم يبقى رغم أن اسم ملف
           الـ APK الجديد يعرض رمزاً مختلفاً. بناء محلي بلا هذه الخاصية يحافظ على السلوك القديم. */
        String baked = BuildConfig.PAIRING_PIN;
        if (baked != null && baked.matches("\\d{6}")) {
            if (!baked.equals(p(c).getString("pin", ""))) setPin(c, baked);
            return baked;
        }
        String v = p(c).getString("pin", "");
        if (v.length() < 6) v = newPin(c);
        return v;
    }

    static void setPin(Context c, String v) { p(c).edit().putString("pin", v).apply(); }
    static String newPin(Context c) {
        String v = String.valueOf(100000 + new SecureRandom().nextInt(900000));
        p(c).edit().putString("pin", v).apply();
        return v;
    }

    static String clientId(Context c) {
        String v = p(c).getString("cid", "");
        if (v.isEmpty()) {
            v = "android-" + Long.toString(Math.abs(new SecureRandom().nextLong()), 36);
            p(c).edit().putString("cid", v).apply();
        }
        return v;
    }
}
