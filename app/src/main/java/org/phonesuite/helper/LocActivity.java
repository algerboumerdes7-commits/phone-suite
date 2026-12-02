package org.phonesuite.helper;

import android.app.Activity;
import android.content.Context;
import android.graphics.Color;
import android.location.GpsStatus;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Finds the position while this small screen is in front. Many phones give location to a visible app only,
 * which is why the same registration works in a standalone GPS app but not from the background service.
 */
public class LocActivity extends Activity implements LocationListener, GpsStatus.Listener {
    private LocationManager lm;
    private Location got;
    private final Map<String, Integer> counts = new HashMap<String, Integer>();
    private final StringBuilder events = new StringBuilder();
    private final Handler h = new Handler(Looper.getMainLooper());
    private TextView state;
    private boolean finished;
    private long start;

    @Override public void onCreate(Bundle b) {
        super.onCreate(b);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON | WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED | WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON | WindowManager.LayoutParams.FLAG_DISMISS_KEYGUARD);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setGravity(Gravity.CENTER);
        box.setBackgroundColor(Color.argb(235, 20, 40, 60));
        int p = (int) (24 * getResources().getDisplayMetrics().density);
        box.setPadding(p, p, p, p);
        TextView t = new TextView(this);
        t.setText("جارٍ تحديد موقع الهاتف…");
        t.setTextColor(Color.WHITE); t.setTextSize(20); t.setGravity(Gravity.CENTER);
        state = new TextView(this);
        state.setTextColor(Color.LTGRAY); state.setTextSize(14); state.setGravity(Gravity.CENTER); state.setPadding(0, p / 2, 0, p / 2);
        Button cancel = new Button(this);
        cancel.setText("إلغاء");
        cancel.setOnClickListener(new android.view.View.OnClickListener() { public void onClick(android.view.View v) { end(null); } });
        box.addView(t); box.addView(state); box.addView(cancel);
        setContentView(box);
        lm = (LocationManager) getSystemService(Context.LOCATION_SERVICE);
        start = System.currentTimeMillis();
        String mode = Find.mode;
        boolean useG = !mode.equals("network"), useN = !mode.equals("gps");
        List<String> all = lm.getAllProviders();
        try {
            if (useG && all.contains(LocationManager.GPS_PROVIDER)) try { lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, 1000, 0.5f, this, Looper.getMainLooper()); } catch (Throwable e) { ev("gps: " + e); }
            if (useN && all.contains(LocationManager.NETWORK_PROVIDER)) try { lm.requestLocationUpdates(LocationManager.NETWORK_PROVIDER, 5000, 5f, this, Looper.getMainLooper()); } catch (Throwable e) { ev("network: " + e); }
            if (all.contains(LocationManager.PASSIVE_PROVIDER)) try { lm.requestLocationUpdates(LocationManager.PASSIVE_PROVIDER, 0, 0, this, Looper.getMainLooper()); } catch (Throwable e) { /* ignore */ }
            try { lm.addGpsStatusListener(this); } catch (Throwable e) { /* ignore */ }
        } catch (SecurityException e) { ev("permission: " + e); }
        h.postDelayed(tick, 1500);
    }

    private void ev(String s) { synchronized (events) { events.append(s).append("; "); } }

    private final Runnable tick = new Runnable() { public void run() {
        if (finished) return;
        long el = System.currentTimeMillis() - start;
        StringBuilder pg = new StringBuilder();
        synchronized (counts) { for (Map.Entry<String, Integer> en : counts.entrySet()) pg.append(en.getKey()).append(": ").append(en.getValue()).append(" · "); }
        String info = pg.length() == 0 ? "لم تصل أي قراءة بعد" : "القراءات الواردة — " + pg;
        Find.progress = info;
        state.setText(info + "\n" + (el / 1000) + " ثانية");
        if (Find.cancel) { end(null); return; }
        if (got != null && (got.getAccuracy() < 60 || el > 20000)) { end(got); return; }
        if (el > 180000) { end(null); return; }
        h.postDelayed(this, 1000);
    }};

    @Override public void onLocationChanged(Location l) {
        if (l == null) return;
        synchronized (counts) { String p = String.valueOf(l.getProvider()); Integer n = counts.get(p); counts.put(p, n == null ? 1 : n + 1); }
        if (got == null || l.getAccuracy() <= got.getAccuracy() || l.getTime() - got.getTime() > 60000) got = l;
    }
    @Override public void onStatusChanged(String p, int s, Bundle b) { ev(p + " status=" + s); }
    @Override public void onProviderEnabled(String p) { ev(p + " on"); }
    @Override public void onProviderDisabled(String p) { ev(p + " off"); }
    @Override public void onGpsStatusChanged(int e) { }

    private void end(Location l) {
        if (finished) return;
        finished = true;
        h.removeCallbacks(tick);
        try { lm.removeUpdates(this); lm.removeGpsStatusListener(this); } catch (Throwable e) { /* ignore */ }
        String ev; synchronized (events) { ev = events.toString(); }
        Find.complete(l, Find.failText(lm, ev));
        finish();
    }

    @Override protected void onDestroy() { end(got); super.onDestroy(); }
}
