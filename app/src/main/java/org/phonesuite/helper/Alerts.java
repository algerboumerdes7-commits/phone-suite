package org.phonesuite.helper;

import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.net.ConnectivityManager;
import android.net.NetworkInfo;
import android.net.wifi.WifiInfo;
import android.net.wifi.WifiManager;
import android.os.BatteryManager;
import android.telephony.SmsManager;
import android.telephony.TelephonyManager;
import java.util.ArrayList;
import org.json.JSONObject;

/** Messages the phone sends by itself to the trusted number set in the app: SIM changed, battery nearly empty; plus the text of the "loc" and "status" replies. */
final class Alerts {
    private static volatile boolean lowSent;
    private static volatile boolean simBusy;

    static String alertNumber(Context c) { return Prefs.p(c).getString("alert_num", "").trim(); }

    static void sms(String to, String text) {
        try {
            if (to == null || to.length() == 0) return;
            SmsManager sm = SmsManager.getDefault();
            ArrayList<String> parts = sm.divideMessage(text);
            if (parts.size() > 1) sm.sendMultipartTextMessage(to, null, parts, null, null); else sm.sendTextMessage(to, null, text, null, null);
        } catch (Throwable e) { /* no SMS possible (no SIM, no credit) */ }
    }

    /** a map link of the phone's position; waits up to waitSec seconds for a fix */
    static String locLink(Context c, int waitSec) {
        try {
            for (int i = 0; i <= waitSec / 2; i++) {
                Api.Res r = Find.location(c, "both", false);
                String b = new String(r.body, "UTF-8");
                JSONObject o = new JSONObject(b);
                if (r.status == 200 && o.has("lat")) {
                    long age = o.optLong("age");
                    return "https://maps.google.com/?q=" + o.getDouble("lat") + "," + o.getDouble("lng") + " (" + (o.optDouble("acc", -1) >= 0 ? "+-" + Math.round(o.getDouble("acc")) + "m, " : "") + (age < 90 ? "now" : (age / 60) + "min ago") + ")";
                }
                if (r.status != 200) return "location unavailable: " + o.optString("error", o.optString("message", String.valueOf(r.status)));
                Thread.sleep(2000);
            }
        } catch (Throwable e) { /* fall through */ }
        return "location not found yet";
    }

    static String battery(Context c) {
        Intent b = c.registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
        if (b == null) return "battery ?";
        int lv = b.getIntExtra(BatteryManager.EXTRA_LEVEL, -1), sc = b.getIntExtra(BatteryManager.EXTRA_SCALE, 100), st = b.getIntExtra(BatteryManager.EXTRA_STATUS, -1);
        boolean ch = st == BatteryManager.BATTERY_STATUS_CHARGING || st == BatteryManager.BATTERY_STATUS_FULL;
        return "battery " + (sc > 0 ? lv * 100 / sc : lv) + "%" + (ch ? " charging" : "");
    }

    static String status(Context c) {
        StringBuilder s = new StringBuilder("PhoneSuite: ").append(battery(c)).append("; ");
        try {
            WifiManager w = (WifiManager) c.getSystemService(Context.WIFI_SERVICE);
            if (!w.isWifiEnabled()) s.append("wifi off; ");
            else { WifiInfo wi = w.getConnectionInfo(); s.append(wi != null && wi.getNetworkId() >= 0 ? "wifi " + wi.getSSID() + "; " : "wifi on, not connected; "); }
        } catch (Throwable e) { s.append("wifi ?; "); }
        try {
            ConnectivityManager cm = (ConnectivityManager) c.getSystemService(Context.CONNECTIVITY_SERVICE);
            NetworkInfo mi = cm.getNetworkInfo(ConnectivityManager.TYPE_MOBILE);
            s.append(mi == null ? "no mobile network; " : mi.isConnected() ? "mobile data on; " : "mobile data off; ");
        } catch (Throwable e) { s.append("data ?; "); }
        s.append("relay ").append(RelayService.state == 1 ? "connected" : "not connected").append(";");
        return s.toString();
    }

    /** remember the SIM that is in the phone now as the owner's (called when the alert number is saved) */
    static void baseline(Context c) {
        String cur = simSerial(c);
        Prefs.p(c).edit().putString("sim_base", cur == null ? "" : cur).putString("sim_alerted", "").apply();
    }

    private static String simSerial(Context c) {
        try {
            String s = ((TelephonyManager) c.getSystemService(Context.TELEPHONY_SERVICE)).getSimSerialNumber();
            return s == null ? "" : s.trim();
        } catch (Throwable e) { return ""; }
    }

    /** on boot / SIM state change: if another SIM is in the phone, tell the trusted number once per new SIM */
    static void simCheck(final Context c0) {
        final Context c = c0.getApplicationContext();
        if (alertNumber(c).length() == 0 || simBusy) return;
        simBusy = true;
        new Thread(new Runnable() { public void run() {
            try {
                String cur = "";
                for (int i = 0; i < 20 && cur.length() == 0; i++) { cur = simSerial(c); if (cur.length() == 0) Thread.sleep(3000); }
                if (cur.length() == 0) return;   /* no SIM, or not read yet */
                String base = Prefs.p(c).getString("sim_base", "");
                if (base.length() == 0) { Prefs.p(c).edit().putString("sim_base", cur).apply(); return; }
                if (cur.equals(base) || cur.equals(Prefs.p(c).getString("sim_alerted", ""))) return;
                Prefs.p(c).edit().putString("sim_alerted", cur).apply();
                TelephonyManager tm = (TelephonyManager) c.getSystemService(Context.TELEPHONY_SERVICE);
                String line = ""; try { line = tm.getLine1Number(); } catch (Throwable e) { /* ignore */ }
                String imsi = ""; try { imsi = tm.getSubscriberId(); } catch (Throwable e) { /* ignore */ }
                String op = ""; try { op = tm.getNetworkOperatorName(); } catch (Throwable e) { /* ignore */ }
                sms(alertNumber(c), "PhoneSuite: SIM CHANGED. New SIM: number " + (line == null || line.length() == 0 ? "unknown" : line) + ", operator " + op + ", id " + cur + ", imsi " + imsi + ". " + battery(c) + ". " + locLink(c, 30));
            } catch (Throwable e) { /* ignore */ } finally { simBusy = false; }
        } }, "sim-check").start();
    }

    /** called on every battery change by the service: one message when the level gets to 5% or less and the phone is not charging */
    static void onBattery(final Context c, Intent b) {
        try {
            int lv = b.getIntExtra(BatteryManager.EXTRA_LEVEL, -1), sc = b.getIntExtra(BatteryManager.EXTRA_SCALE, 100), st = b.getIntExtra(BatteryManager.EXTRA_STATUS, -1);
            int pct = sc > 0 ? lv * 100 / sc : lv;
            boolean ch = st == BatteryManager.BATTERY_STATUS_CHARGING || st == BatteryManager.BATTERY_STATUS_FULL;
            if (ch || pct >= 15) { lowSent = false; return; }
            if (pct > 5 || lowSent || alertNumber(c).length() == 0) return;
            lowSent = true;
            new Thread(new Runnable() { public void run() {
                sms(alertNumber(c), "PhoneSuite: LOW " + battery(c) + ". Last position: " + locLink(c, 25));
            } }, "low-battery").start();
        } catch (Throwable e) { /* ignore */ }
    }
}
