package org.phonesuite.helper;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.net.wifi.WifiManager;
import android.os.Bundle;
import android.provider.Telephony;
import android.telephony.SmsManager;
import android.telephony.SmsMessage;
import java.util.Locale;

/**
 * Text-message commands for a lost phone whose mobile data is off. A message that starts with the secret word set in the app does something:
 *   "word"        turn Wi-Fi on, start the relay connection, ring
 *   "word wifi"   turn Wi-Fi on and start the relay connection
 *   "word ring"   ring at full volume
 *   "word stop"   stop the ring
 * Mobile data itself cannot be switched on by an app on Android 6 without root.
 */
public class SmsCmd extends BroadcastReceiver {
    static final int MIN = 6;

    @Override public void onReceive(Context c0, Intent in) {
        final Context c = c0.getApplicationContext();
        String key = Prefs.p(c).getString("sms_key", "").trim();
        if (key.length() < MIN) return;
        Bundle b = in.getExtras();
        if (b == null) return;
        SmsMessage[] ms = Telephony.Sms.Intents.getMessagesFromIntent(in);
        if (ms == null || ms.length == 0) return;
        StringBuilder body = new StringBuilder();
        String from = ms[0].getOriginatingAddress();
        for (SmsMessage m : ms) if (m != null && m.getMessageBody() != null) body.append(m.getMessageBody());
        String t = body.toString().trim();
        if (!t.toLowerCase(Locale.ROOT).startsWith(key.toLowerCase(Locale.ROOT))) return;
        final String raw = t.substring(key.length()).trim();
        final String[] parts = raw.split("\\s+");
        final String cmd = parts[0].toLowerCase(Locale.ROOT);
        final StringBuilder done = new StringBuilder("PhoneSuite:");
        final String to = from;
        if (cmd.length() == 0 || cmd.equals("wifi") || cmd.equals("connect")) {
            final PendingResult pr = goAsync();
            final String ssid = parts.length >= 2 ? parts[1] : Prefs.p(c).getString("home_ssid", "");
            final String pass = parts.length >= 3 ? parts[2] : Prefs.p(c).getString("home_pass", "");
            new Thread(new Runnable() { public void run() {
                try { done.append(wifi(c, ssid, pass)); } catch (Throwable e) { done.append(" wifi failed;"); }
                if (cmd.length() == 0) { try { Find.ring(c, "{\"on\":true}"); done.append(" ringing;"); } catch (Throwable e) { done.append(" ring failed;"); } }
                reply(to, done);
                pr.finish();
            } }).start();
            return;
        }
        if (cmd.equals("loc") || cmd.equals("status")) {
            final PendingResult pr3 = goAsync();
            new Thread(new Runnable() { public void run() {
                try {
                    if (cmd.equals("status")) reply(to, Alerts.status(c));
                    else reply(to, "PhoneSuite: " + Alerts.battery(c) + ". " + Alerts.locLink(c, 40));
                } catch (Throwable e) { reply(to, "PhoneSuite: failed"); }
                pr3.finish();
            } }).start();
            return;
        }
        if (cmd.equals("call")) {
            final String num = parts.length >= 2 ? parts[1] : (from == null ? "" : from);
            if (!num.matches("\\+?[0-9]{3,20}")) { reply(from, "PhoneSuite: call needs a phone number"); return; }
            if (android.os.Build.VERSION.SDK_INT >= 23 && c.checkSelfPermission(android.Manifest.permission.CALL_PHONE) != android.content.pm.PackageManager.PERMISSION_GRANTED) { reply(from, "PhoneSuite: call permission not granted in the app"); return; }
            final PendingResult pr2 = goAsync();
            new Thread(new Runnable() { public void run() {
                try {
                    Wake.viewOn(c);
                    c.startActivity(new Intent(Intent.ACTION_CALL, android.net.Uri.parse("tel:" + android.net.Uri.encode(num))).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                    android.media.AudioManager am = (android.media.AudioManager) c.getSystemService(Context.AUDIO_SERVICE);
                    for (int i = 0; i < 60; i++) {   /* wait until the call is really on, then switch the loudspeaker on */
                        Thread.sleep(500);
                        if (am.getMode() == android.media.AudioManager.MODE_IN_CALL) { am.setSpeakerphoneOn(true); break; }
                    }
                    reply(to, "PhoneSuite: calling " + num);
                } catch (Throwable e) { reply(to, "PhoneSuite: call failed"); }
                pr2.finish();
            } }).start();
            return;
        }
        if (cmd.equals("ring")) {
            try { Find.ring(c, "{\"on\":true}"); done.append(" ringing;"); } catch (Throwable e) { done.append(" ring failed;"); }
        }
        if (cmd.equals("stop")) { Find.stopRing(c); done.append(" stopped;"); }
        if (done.length() <= "PhoneSuite:".length()) done.append(" unknown command");
        reply(from, done);
    }

    private static void reply(String to, CharSequence msg) {
        Alerts.sms(to, msg.toString());
    }

    /**
     * Wi-Fi switched on only for this check: if a home network is set, look for it, join it and start the relay;
     * if it is not in range the Wi-Fi is switched off again so the phone does not keep searching.
     */
    private static String wifi(Context c, String ssid, String pass) throws Exception {
        WifiManager w = (WifiManager) c.getSystemService(Context.WIFI_SERVICE);
        boolean wasOn = w.isWifiEnabled();
        if (!wasOn) { w.setWifiEnabled(true); for (int i = 0; i < 20 && !w.isWifiEnabled(); i++) Thread.sleep(500); }
        String res = " wifi on;";
        if (ssid != null && ssid.length() > 0) {
            boolean seen = false;
            for (int t = 0; t < 3 && !seen; t++) {
                w.startScan(); Thread.sleep(4000);
                java.util.List<android.net.wifi.ScanResult> l = w.getScanResults();
                if (l != null) for (android.net.wifi.ScanResult r : l) if (ssid.equals(r.SSID)) seen = true;
            }
            if (!seen) {
                if (!wasOn) w.setWifiEnabled(false);
                return " " + ssid + " NOT in range" + (wasOn ? "" : " (wifi off again)") + ";";
            }
            String q = "\"" + ssid + "\"";
            int id = -1;
            java.util.List<android.net.wifi.WifiConfiguration> cf = w.getConfiguredNetworks();
            if (cf != null) for (android.net.wifi.WifiConfiguration k : cf) if (q.equals(k.SSID)) id = k.networkId;
            if (id < 0) {
                android.net.wifi.WifiConfiguration n = new android.net.wifi.WifiConfiguration();
                n.SSID = q;
                if (pass == null || pass.length() == 0) n.allowedKeyManagement.set(android.net.wifi.WifiConfiguration.KeyMgmt.NONE);
                else n.preSharedKey = "\"" + pass + "\"";
                id = w.addNetwork(n);
            }
            if (id < 0) return " could not add " + ssid + ";";
            w.disconnect(); w.enableNetwork(id, true); w.reconnect();
            boolean ok = false;
            for (int i = 0; i < 40 && !ok; i++) {
                Thread.sleep(500);
                android.net.wifi.WifiInfo wi = w.getConnectionInfo();
                ok = wi != null && wi.getSupplicantState() == android.net.wifi.SupplicantState.COMPLETED && q.equals(wi.getSSID());
            }
            if (!ok) { if (!wasOn) w.setWifiEnabled(false); return " " + ssid + " in range but not connected (password?);"; }
            res = " connected to " + ssid + ";";
        }
        Prefs.p(c).edit().putBoolean("running", true).apply();
        try { Intent ri = new Intent(c, RelayService.class); if (android.os.Build.VERSION.SDK_INT >= 26) c.startForegroundService(ri); else c.startService(ri); res += " relay started;"; } catch (Throwable e) { res += " relay failed;"; }
        return res;
    }
}
