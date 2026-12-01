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
}
