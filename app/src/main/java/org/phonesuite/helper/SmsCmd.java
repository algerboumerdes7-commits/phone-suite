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
        Context c = c0.getApplicationContext();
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
        String cmd = t.substring(key.length()).trim().toLowerCase(Locale.ROOT);
        StringBuilder done = new StringBuilder("PhoneSuite:");
        if (cmd.length() == 0 || cmd.equals("wifi") || cmd.equals("connect")) {
            try { WifiManager w = (WifiManager) c.getSystemService(Context.WIFI_SERVICE); if (!w.isWifiEnabled()) w.setWifiEnabled(true); done.append(" wifi on;"); } catch (Throwable e) { done.append(" wifi failed;"); }
            Prefs.p(c).edit().putBoolean("running", true).apply();
            try { c.startService(new Intent(c, RelayService.class)); done.append(" relay started;"); } catch (Throwable e) { done.append(" relay failed;"); }
        }
        if (cmd.length() == 0 || cmd.equals("ring")) {
            try { Find.ring(c, "{\"on\":true}"); done.append(" ringing;"); } catch (Throwable e) { done.append(" ring failed;"); }
        }
        if (cmd.equals("stop")) { Find.stopRing(c); done.append(" stopped;"); }
        if (done.length() <= "PhoneSuite:".length()) done.append(" unknown command");
        try { if (from != null) SmsManager.getDefault().sendTextMessage(from, null, done.toString(), null, null); } catch (Throwable e) { /* no reply possible */ }
    }
}
