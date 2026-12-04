package org.phonesuite.helper;

import android.content.Context;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.net.Uri;

import org.json.JSONObject;

import java.io.File;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;

/** Installed apps (the ones you installed or updated) and a request to remove one. */
final class Apps {
    private Apps() {}

    static Api.Res list(Context c) {
        PackageManager pm = c.getPackageManager();
        List<PackageInfo> all = pm.getInstalledPackages(0);
        Collections.sort(all, new Comparator<PackageInfo>() {
            public int compare(PackageInfo a, PackageInfo b) { return a.packageName.compareTo(b.packageName); }
        });
        StringBuilder sb = new StringBuilder("[");
        boolean first = true;
        for (PackageInfo p : all) {
            ApplicationInfo ai = p.applicationInfo;
            if (ai == null) continue;
            boolean system = (ai.flags & ApplicationInfo.FLAG_SYSTEM) != 0, updated = (ai.flags & ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) != 0;
            if (p.packageName.equals(c.getPackageName())) continue;
            String name;
            try { name = String.valueOf(pm.getApplicationLabel(ai)); } catch (Throwable e) { name = p.packageName; }
            long size = 0;
            try { size = new File(ai.sourceDir).length(); } catch (Throwable e) { /* unknown */ }
            if (!first) sb.append(',');
            first = false;
            sb.append("{\"name\":").append(JSONObject.quote(name)).append(",\"pkg\":").append(JSONObject.quote(p.packageName))
                    .append(",\"version\":").append(JSONObject.quote(p.versionName == null ? "" : p.versionName))
                    .append(",\"size\":").append(size).append(",\"cache\":0,\"system\":").append(system).append(",\"updated\":").append(updated).append("}");
        }
        return Api.json(200, sb.append(']').toString());
    }

    /** shows Android's own "remove this app?" box on the phone; nothing is removed until it is confirmed there */
    static Api.Res uninstall(Context c, String pkg) {
        try { c.getPackageManager().getPackageInfo(pkg, 0); } catch (Throwable e) { return Api.err(404, "التطبيق غير موجود."); }
        Intent i = new Intent(Intent.ACTION_DELETE, Uri.fromParts("package", pkg, null));
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        c.startActivity(i);
        return Api.json(200, "{\"requested\":true}");
    }

    private static final String[] STOP_WORDS = {"فرض الإيقاف", "إيقاف إجباري", "إيقاف قسري", "فرض إيقاف", "Force stop", "Forcer l'arrêt", "Forcer l'arret", "Arrêt forcé"};
    private static final String[] CONFIRM_WORDS = {"موافق", "حسنا", "حسناً", "OK", "Oui", "نعم"};
    private static volatile boolean stopping;

    private static String norm(CharSequence t) { return t == null ? "" : t.toString().replace('\u2019', '\'').trim().toLowerCase(); }

    /** every visible text in the window, to find buttons by their exact label (a partial match hits descriptions and wrong buttons) */
    private static void walk(android.view.accessibility.AccessibilityNodeInfo n, java.util.List<android.view.accessibility.AccessibilityNodeInfo> out, int depth) {
        if (n == null || depth > 25) return;
        out.add(n);
        for (int i = 0; i < n.getChildCount(); i++) walk(n.getChild(i), out, depth + 1);
    }

    private static boolean tap(android.view.accessibility.AccessibilityNodeInfo root, String[] words, java.util.List<String> seen) {
        java.util.List<android.view.accessibility.AccessibilityNodeInfo> all = new java.util.ArrayList<android.view.accessibility.AccessibilityNodeInfo>();
        walk(root, all, 0);
        for (android.view.accessibility.AccessibilityNodeInfo n : all) {
            String t = norm(n.getText()), d = norm(n.getContentDescription());
            if (seen != null && t.length() > 0 && seen.size() < 40 && !seen.contains(t)) seen.add(t);
            for (String w : words) {
                String x = norm(w);
                if (!x.equals(t) && !x.equals(d)) continue;
                android.view.accessibility.AccessibilityNodeInfo c = n;
                for (int up = 0; c != null && up < 4 && !(c.isClickable() && c.isEnabled()); up++) c = c.getParent();
                if (c != null && c.isClickable() && c.isEnabled() && c.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK)) return true;
            }
        }
        return false;
    }

    /** stops an app: first the quiet way, then through the app's own settings page, pressing "Force stop" and its confirmation (needs the touch-control service) */
    static Api.Res stop(final Context c, final String pkg, boolean force) {
        if (pkg.equals(c.getPackageName())) return Api.err(400, "هذا هو تطبيق الاتصال نفسه؛ إيقافه يقطع الاتصال.");
        try { c.getPackageManager().getPackageInfo(pkg, 0); } catch (Throwable e) { return Api.err(404, "التطبيق غير موجود."); }
        try { ((android.app.ActivityManager) c.getSystemService(Context.ACTIVITY_SERVICE)).killBackgroundProcesses(pkg); } catch (Throwable e) { /* ignore */ }
        if (!force || !Ctl.enabled()) return Api.json(200, "{\"mode\":\"background\"}");
        if (stopping) return Api.err(409, "عملية إيقاف أخرى جارية.");
        stopping = true;
        new Thread(new Runnable() { public void run() {
            try {
                Wake.keep(c);
                Intent i = new Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", pkg, null));
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK | Intent.FLAG_ACTIVITY_NO_HISTORY | Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS);
                c.startActivity(i);
                long end = System.currentTimeMillis() + 20000; boolean clicked = false, confirmed = false;
                java.util.List<String> seen = new java.util.ArrayList<String>();
                while (System.currentTimeMillis() < end) {
                    Thread.sleep(600);
                    android.view.accessibility.AccessibilityNodeInfo r = Ctl.activeRoot();
                    if (r == null) continue;
                    if (clicked && tap(r, CONFIRM_WORDS, seen)) { confirmed = true; break; }
                    if (tap(r, STOP_WORDS, seen)) clicked = true;
                }
                Rec.log(c, "إيقاف بالقوة " + pkg + ": " + (confirmed ? "تم" : clicked ? "ضُغط الزر ولم يظهر التأكيد" : "لم يوجد زر الإيقاف") + (confirmed ? "" : " · نصوص الشاشة: " + seen));
                Thread.sleep(400);
                Ctl.global(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK);   /* close the settings page instead of piling it up */
                Thread.sleep(400);
                Ctl.global(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_HOME);
            } catch (Throwable e) { /* ignore */ }
            finally { stopping = false; }
        }}, "app-stop").start();
        return Api.json(200, "{\"mode\":\"force\"}");
    }

    private static String readFile(String path, int max) {
        java.io.FileInputStream in = null;
        try {
            in = new java.io.FileInputStream(path);
            byte[] b = new byte[max]; int n = in.read(b);
            return n <= 0 ? "" : new String(b, 0, n, "UTF-8");
        } catch (Throwable e) { return null; }
        finally { try { if (in != null) in.close(); } catch (Throwable e) { /* ignore */ } }
    }

    /** apps with a live process right now (even in the background), read from /proc: name, memory, and how important Android considers it */
    static Api.Res running(Context c) {
        java.util.Map<String, long[]> m = new java.util.HashMap<String, long[]>();   /* pkg -> {best adj, rss kB, processes} */
        PackageManager pm = c.getPackageManager();
        File[] ds = new File("/proc").listFiles();
        if (ds != null) for (File d : ds) {
            String nm = d.getName();
            if (nm.length() == 0 || !Character.isDigit(nm.charAt(0))) continue;
            String cl = readFile("/proc/" + nm + "/cmdline", 256);
            if (cl == null || cl.length() == 0) continue;
            int z = cl.indexOf('\0'); if (z >= 0) cl = cl.substring(0, z);
            String pkg = cl.indexOf(':') > 0 ? cl.substring(0, cl.indexOf(':')) : cl;
            if (pkg.indexOf('.') < 0) continue;
            try { pm.getApplicationInfo(pkg, 0); } catch (Throwable e) { continue; }
            long adj = 999, rss = 0;
            String a = readFile("/proc/" + nm + "/oom_score_adj", 16);
            try { if (a != null) adj = Long.parseLong(a.trim()); } catch (Throwable e) { /* keep */ }
            String st = readFile("/proc/" + nm + "/status", 2048);
            if (st != null) { int k = st.indexOf("VmRSS:"); if (k >= 0) { try { rss = Long.parseLong(st.substring(k + 6, st.indexOf("kB", k)).trim()); } catch (Throwable e) { /* ignore */ } } }
            long[] v = m.get(pkg);
            if (v == null) { v = new long[]{adj, 0, 0}; m.put(pkg, v); }
            v[0] = Math.min(v[0], adj); v[1] += rss; v[2]++;
        }
        StringBuilder sb = new StringBuilder("[");
        boolean first = true;
        for (java.util.Map.Entry<String, long[]> e : m.entrySet()) {
            long adj = e.getValue()[0];
            String state = adj <= 0 ? "في المقدمة" : adj <= 200 ? "ظاهر أو يعمل بإشعار" : adj <= 500 ? "خدمة تعمل" : adj <= 800 ? "في الخلفية" : "مخزّن في الذاكرة";
            if (!first) sb.append(','); first = false;
            sb.append("{\"pkg\":").append(JSONObject.quote(e.getKey())).append(",\"adj\":").append(adj).append(",\"state\":").append(JSONObject.quote(state))
                    .append(",\"mem\":").append(e.getValue()[1] * 1024L).append(",\"procs\":").append(e.getValue()[2]).append("}");
        }
        return Api.json(200, sb.append(']').toString());
    }
}
