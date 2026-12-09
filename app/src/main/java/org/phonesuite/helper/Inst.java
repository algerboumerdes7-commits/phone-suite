package org.phonesuite.helper;

import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInstaller;
import android.view.accessibility.AccessibilityNodeInfo;
import org.json.JSONObject;
import java.io.*;
import java.util.*;

/** Installs an .apk that was uploaded to the phone, and (if asked) taps the system installer's own buttons. */
public class Inst extends BroadcastReceiver {
    static final String ACT = "org.phonesuite.helper.INSTALL_RESULT";
    static volatile long autoUntil = 0;
    static volatile String last = "";
    static volatile String trail = "";   /* what the system reported, step by step, for the page to show */
    static volatile String pkg = "";

    static Api.Res install(Context c, String body) throws Exception {
        JSONObject o = new JSONObject(body);
        File f = Api.resolve(o.optString("path", ""));
        if (f == null || !f.isFile()) return Api.err(404, "ملف التثبيت غير موجود على الهاتف.");
        if (f.length() < 1024 || !f.getName().toLowerCase(Locale.US).endsWith(".apk")) return Api.err(400, "هذا ليس ملف APK.");
        Wake.keep(c);
        trail = ""; pkg = "";
        try {
            android.content.pm.PackageInfo ai = c.getPackageManager().getPackageArchiveInfo(f.getAbsolutePath(), 0);
            if (ai == null) return Api.err(400, "ملف APK تالف أو غير مكتمل الرفع: لم يستطع النظام قراءته (الحجم على الهاتف " + f.length() + " بايت).");
            pkg = ai.packageName == null ? "" : ai.packageName;
            trail = "الحزمة " + pkg + " الإصدار " + ai.versionName + " (" + ai.versionCode + "), الحجم " + f.length() + "; ";
        } catch (Throwable e) { /* the installer reports the problem itself */ }
        PackageInstaller pi = c.getPackageManager().getPackageInstaller();
        PackageInstaller.SessionParams sp = new PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL);
        int id = pi.createSession(sp);
        PackageInstaller.Session s = pi.openSession(id);
        try {
            OutputStream out = s.openWrite("app.apk", 0, f.length());
            try {
                InputStream in = new FileInputStream(f);
                try { byte[] b = new byte[65536]; int n; while ((n = in.read(b)) > 0) out.write(b, 0, n); } finally { in.close(); }
                s.fsync(out);
            } finally { out.close(); }
            if (o.optBoolean("auto", true) && Ctl.enabled()) autoUntil = System.currentTimeMillis() + 120000; else autoUntil = 0;
            Intent i = new Intent(c, Inst.class).setAction(ACT);
            PendingIntent p = PendingIntent.getBroadcast(c, id, i, PendingIntent.FLAG_UPDATE_CURRENT);
            last = "";
            s.commit(p.getIntentSender());
            if (autoUntil > 0) pollTaps();
        } catch (Exception e) { s.abandon(); throw e; }
        finally { s.close(); }
        return Api.json(200, "{\"ok\":true,\"auto\":" + (autoUntil > 0) + "}");
    }

    /** looks at the installer screen every 0.7 s for two minutes and taps its buttons; nothing runs the rest of the time */
    private static void pollTaps() {
        new Thread(new Runnable() { public void run() {
            while (System.currentTimeMillis() < autoUntil) {
                try {
                    AccessibilityNodeInfo r = Ctl.activeRoot();
                    if (r != null) onWindow(r, r.getPackageName() == null ? null : r.getPackageName().toString());
                    Thread.sleep(700);
                } catch (Throwable e) { return; }
            }
        }}, "inst-taps").start();
    }

    static Api.Res status(Context c) {
        boolean inst = false; String cur = "";
        try { if (pkg.length() > 0) { android.content.pm.PackageInfo pi = c.getPackageManager().getPackageInfo(pkg, 0); inst = true; cur = pi.versionName + " (" + pi.versionCode + ")"; } } catch (Throwable e) { /* not installed */ }
        return Api.json(200, "{\"result\":" + JSONObject.quote(last) + ",\"trail\":" + JSONObject.quote(trail) + ",\"pkg\":" + JSONObject.quote(pkg) + ",\"installed\":" + inst + ",\"cur\":" + JSONObject.quote(cur) + "}");
    }

    @Override public void onReceive(Context c, Intent in) {
        int st = in.getIntExtra(PackageInstaller.EXTRA_STATUS, -1);
        trail += "حالة النظام " + st + (in.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE) == null ? "" : " (" + in.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE) + ")") + "; ";
        if (st == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            Intent confirm = (Intent) in.getParcelableExtra(Intent.EXTRA_INTENT);
            if (confirm != null) { confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK); try { c.startActivity(confirm); } catch (Throwable e) { last = "تعذّر فتح شاشة التثبيت: " + e; } }
        } else if (st == PackageInstaller.STATUS_SUCCESS) last = "ok";
        else {
            String m = in.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE);
            last = "فشل التثبيت (" + st + "): " + (m == null ? "" : m);
        }
    }

    private static final String[] YES = {"install", "installer", "installieren", "تثبيت", "suivant", "next", "التالي", "ok", "موافق", "update", "mettre à jour", "تحديث", "done", "terminé"};
    private static final String[] NO = {"cancel", "annuler", "إلغاء", "open", "ouvrir", "فتح", "uninstall", "désinstaller"};
    private static long lastTap = 0;

    /** called by the accessibility service when a window changes; only inside the 2-minute window after an install request */
    static void onWindow(AccessibilityNodeInfo root, String pkg) {
        if (root == null || System.currentTimeMillis() > autoUntil || pkg == null || !pkg.toLowerCase(Locale.US).contains("installer")) return;
        if (System.currentTimeMillis() - lastTap < 700) return;
        for (String t : YES) {
            List<AccessibilityNodeInfo> l = root.findAccessibilityNodeInfosByText(t);
            if (l == null) continue;
            for (AccessibilityNodeInfo n : l) {
                CharSequence tx = n.getText();
                if (tx == null) continue;
                String s = tx.toString().trim().toLowerCase(Locale.US);
                boolean bad = false;
                for (String x : NO) if (s.equals(x)) bad = true;
                if (bad || s.length() > 20) continue;
                AccessibilityNodeInfo k = n;
                while (k != null && !k.isClickable()) k = k.getParent();
                if (k != null && k.isEnabled()) { lastTap = System.currentTimeMillis(); k.performAction(AccessibilityNodeInfo.ACTION_CLICK); return; }
            }
        }
    }
}
