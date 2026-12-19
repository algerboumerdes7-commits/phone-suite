package org.phonesuite.helper;

import android.Manifest;
import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.PowerManager;
import android.provider.Settings;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

/** One simple screen: relay address + token, the pairing PIN, start/stop, and the two Android permissions that matter. */
public class MainActivity extends Activity {
    private EditText url, token, session;
    private TextView status, pin, perm;
    private SchedPanel sched;
    private android.widget.CheckBox notifHide, iconHide;
    private final Handler h = new Handler();
    private final Runnable tick = new Runnable() {
        public void run() { refresh(); h.postDelayed(this, 1000); }
    };

    private int dp(int v) { return (int) (v * getResources().getDisplayMetrics().density + 0.5f); }

    private TextView text(String s, int sp, boolean bold) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(sp);
        t.setGravity(Gravity.START);
        if (bold) t.setTypeface(t.getTypeface(), android.graphics.Typeface.BOLD);
        t.setPadding(0, dp(6), 0, dp(2));
        return t;
    }

    private EditText field(String hint, String value, boolean secret) {
        EditText e = new EditText(this);
        e.setHint(hint);
        e.setText(value);
        e.setSingleLine(true);
        e.setInputType(secret ? (InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD) : (InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI));
        e.setTextDirection(View.TEXT_DIRECTION_LTR);
        return e;
    }

    private Button button(String label, View.OnClickListener l) {
        Button b = new Button(this);
        b.setText(label);
        b.setOnClickListener(l);
        return b;
    }

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        try {
            if (getIntent().hasExtra("t_url") && (getApplicationInfo().flags & android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0) {
                /* automatic emulator test only (debug build): hand the stand-in relay address to the service */
                Intent ti = new Intent(this, RelayService.class).putExtra("t_url", getIntent().getStringExtra("t_url"));
                for (String k : new String[]{"t_token", "t_pin", "t_sess"}) if (getIntent().hasExtra(k)) ti.putExtra(k, getIntent().getStringExtra(k));
                if (Build.VERSION.SDK_INT >= 26) startForegroundService(ti); else startService(ti);
                if (getIntent().getBooleanExtra("t_grant", false) && Build.VERSION.SDK_INT >= 21)   /* cloud phone: ask for screen sharing right away (pre-approved with appops) */
                    getWindow().getDecorView().postDelayed(new Runnable() { public void run() { try { startActivityForResult(((android.media.projection.MediaProjectionManager) getSystemService(Context.MEDIA_PROJECTION_SERVICE)).createScreenCaptureIntent(), 77); } catch (Throwable e) { /* ignore */ } } }, 4000);
            }
        } catch (Throwable e) { /* ignore */ }
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(16), dp(16), dp(16), dp(24));
        root.setLayoutDirection(View.LAYOUT_DIRECTION_RTL);

        root.addView(text("PhoneSuite Helper", 22, true));
        root.addView(text("يجعل هذا الهاتف يظهر في صفحة التحكم عبر المرحّل.", 14, false));

        root.addView(text("عنوان المرحّل", 14, true));
        url = field("https://xxxx.workers.dev", Prefs.url(this), false);
        root.addView(url);
        root.addView(text("رمز المرحّل (token)", 14, true));
        token = field("", Prefs.token(this), true);
        root.addView(token);
        root.addView(button("مسح رمز QR من صفحة الاتصال (يملأ عنوان المرحّل والرمز)", new View.OnClickListener() {
            public void onClick(View v) {
                if (Build.VERSION.SDK_INT >= 23 && checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
                    requestPermissions(new String[]{Manifest.permission.CAMERA}, 2);
                    Toast.makeText(MainActivity.this, "اسمح بالكاميرا ثم اضغط الزر من جديد.", Toast.LENGTH_LONG).show();
                    return;
                }
                startActivityForResult(new Intent(MainActivity.this, ScanActivity.class), 78);
            }
        }));
        root.addView(text("اسم الجلسة (يجب أن يكون مختلفاً لكل جهاز)", 14, true));
        session = field("main", Prefs.session(this), false);
        root.addView(session);

        root.addView(text("رمز الاقتران (اكتبه في الصفحة)", 14, true));
        pin = text(Prefs.pin(this), 30, true);
        pin.setTextDirection(View.TEXT_DIRECTION_LTR);
        root.addView(pin);
        root.addView(button("رمز اقتران جديد", new View.OnClickListener() {
            public void onClick(View v) { pin.setText(Prefs.newPin(MainActivity.this)); }
        }));

        root.addView(text("إعادة محاولة الاتصال تلقائياً إن انقطع، كل", 14, true));
        final int[] mins = {1, 2, 3, 5, 10, 15, 30};
        String[] labels = new String[mins.length];
        for (int k = 0; k < mins.length; k++) labels[k] = mins[k] + (mins[k] == 1 ? " دقيقة" : " دقائق");
        android.widget.Spinner rs = new android.widget.Spinner(this);
        rs.setAdapter(new android.widget.ArrayAdapter<String>(this, android.R.layout.simple_spinner_dropdown_item, labels));
        int cur = Prefs.retryMin(this), sel = 1;
        for (int k = 0; k < mins.length; k++) if (mins[k] == cur) sel = k;
        rs.setSelection(sel);
        rs.setOnItemSelectedListener(new android.widget.AdapterView.OnItemSelectedListener() {
            public void onItemSelected(android.widget.AdapterView<?> p, View v, int pos, long id) {
                if (Prefs.retryMin(MainActivity.this) == mins[pos]) return;
                Prefs.p(MainActivity.this).edit().putInt("retry_min", mins[pos]).apply();
                if (Prefs.p(MainActivity.this).getBoolean("running", false)) BootReceiver.schedule(MainActivity.this);
            }
            public void onNothingSelected(android.widget.AdapterView<?> p) { }
        });
        root.addView(rs);

        status = text("", 16, true);
        root.addView(status);
        root.addView(button("بدء الخدمة", new View.OnClickListener() {
            public void onClick(View v) { start(); }
        }));
        root.addView(button("إيقاف الخدمة", new View.OnClickListener() {
            public void onClick(View v) { Prefs.p(MainActivity.this).edit().putBoolean("running", false).apply(); BootReceiver.cancel(MainActivity.this); stopService(new Intent(MainActivity.this, RelayService.class)); }
        }));
        /* خانة الإشعار مثل التي في الصفحة، لكن فقط على أندرويد 8 فما فوق (SDK 26+): هناك "hide_notif" هو
           المرجع الحقيقي الوحيد، تماماً كما تستعمله الصفحة. على أندرويد 6/7 (SDK أقل) تتحكم الصفحة بالإشعار
           عبر appops مباشرة من خلال RootLite، وهذا المتغيّر لا يعكس تلك الحالة إطلاقاً — فخانة هنا كانت ستُظهر
           شيئاً مختلفاً عن الصفحة دون أي خلل في المزامنة نفسها. لذلك لا نعرضها على هذه الإصدارات، وتبقى الصفحة
           المرجع الوحيد للإشعار عليها كما كانت قبل هذا التغيير. */
        if (Build.VERSION.SDK_INT >= 26) {
            notifHide = new android.widget.CheckBox(this);
            notifHide.setText("إخفاء إشعار الخدمة");
            notifHide.setChecked(Prefs.p(this).getBoolean("hide_notif", false));
            notifHide.setOnCheckedChangeListener(new android.widget.CompoundButton.OnCheckedChangeListener() {
                public void onCheckedChanged(android.widget.CompoundButton c, boolean checked) {
                    if (Prefs.p(MainActivity.this).getBoolean("hide_notif", false) == checked) return;   /* تغيير من refresh()، وليس ضغطة من المستخدم */
                    Prefs.p(MainActivity.this).edit().putBoolean("hide_notif", checked).apply();
                    try { startService(new Intent(MainActivity.this, RelayService.class).setAction(RelayService.ACTION_NOTIF)); } catch (Throwable e) { /* يُطبَّق عند بدء الخدمة التالي */ }
                }
            });
            root.addView(notifHide);
        }

        iconHide = new android.widget.CheckBox(this);
        iconHide.setText("إخفاء أيقونة التطبيق");
        iconHide.setChecked(Prefs.p(this).getBoolean("hide_icon", false));
        iconHide.setOnCheckedChangeListener(new android.widget.CompoundButton.OnCheckedChangeListener() {
            public void onCheckedChanged(android.widget.CompoundButton c, boolean checked) {
                if (Prefs.p(MainActivity.this).getBoolean("hide_icon", false) == checked) return;   /* تغيير من refresh()، وليس ضغطة من المستخدم */
                try { startService(new Intent(MainActivity.this, RelayService.class).setAction(RelayService.ACTION_ICON).putExtra("hide", checked)); } catch (Throwable e) { /* يُطبَّق عند بدء الخدمة التالي */ }
            }
        });
        root.addView(iconHide);

        perm = text("", 14, false);
        root.addView(perm);
        root.addView(button("منح الصلاحيات (الملفات والجهات والرسائل والكاميرا والميكروفون)", new View.OnClickListener() {
            public void onClick(View v) {
                if (Build.VERSION.SDK_INT >= 23)
                    requestPermissions(new String[]{Manifest.permission.READ_EXTERNAL_STORAGE, Manifest.permission.WRITE_EXTERNAL_STORAGE,
                            Manifest.permission.READ_CONTACTS, Manifest.permission.WRITE_CONTACTS,
                            Manifest.permission.READ_SMS, Manifest.permission.SEND_SMS, Manifest.permission.RECEIVE_SMS, Manifest.permission.READ_CALL_LOG, Manifest.permission.READ_PHONE_STATE, Manifest.permission.PROCESS_OUTGOING_CALLS, Manifest.permission.CALL_PHONE, Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO, Manifest.permission.ACCESS_FINE_LOCATION}, 1);
            }
        }));
        root.addView(button("السماح بعرض الشاشة (كل مرة تُشغَّل الخدمة)", new View.OnClickListener() {
            public void onClick(View v) {
                if (Build.VERSION.SDK_INT < 21) return;
                android.media.projection.MediaProjectionManager m = (android.media.projection.MediaProjectionManager) getSystemService(Context.MEDIA_PROJECTION_SERVICE);
                startActivityForResult(m.createScreenCaptureIntent(), 77);
            }
        }));
        root.addView(button("تفعيل التحكم بالشاشة (إمكانية الوصول)", new View.OnClickListener() {
            public void onClick(View v) { startActivity(new Intent(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS)); }
        }));
        root.addView(button("السماح بقراءة الإشعارات", new View.OnClickListener() {
            public void onClick(View v) {
                try { startActivity(new Intent("android.settings.ACTION_NOTIFICATION_LISTENER_SETTINGS")); }
                catch (Throwable e) { Toast.makeText(MainActivity.this, "افتح إعدادات الإشعارات يدوياً وفعّل الوصول للتطبيق.", Toast.LENGTH_LONG).show(); }
            }
        }));
        root.addView(button("السماح بالعمل في الخلفية (مهم)", new View.OnClickListener() {
            public void onClick(View v) { allowBackground(); }
        }));

        sched = new SchedPanel(this);
        root.addView(sched.view());

        ScrollView sv = new ScrollView(this);
        sv.addView(root);
        setContentView(sv);
    }

    @Override protected void onActivityResult(int req, int res, Intent data) {
        if (req == 78) {
            if (res == RESULT_OK && data != null) {
                url.setText(data.getStringExtra("url")); token.setText(data.getStringExtra("token"));
                save();
                Toast.makeText(this, "تم ملء عنوان المرحّل والرمز. اضغط «بدء الخدمة».", Toast.LENGTH_LONG).show();
            }
            return;
        }
        if (req == 77) {
            if (res == RESULT_OK && data != null) { Scr.setGrant(res, data); Toast.makeText(this, "تم السماح بعرض الشاشة.", Toast.LENGTH_SHORT).show(); }
            else Toast.makeText(this, "لم يُسمح بعرض الشاشة.", Toast.LENGTH_SHORT).show();
        }
    }

    private void save() {
        Prefs.p(this).edit().putString("url", url.getText().toString().trim()).putString("token", token.getText().toString().trim()).putString("session", session.getText().toString().trim()).apply();
    }

    private void start() {
        save();
        Prefs.p(this).edit().putBoolean("running", true).apply();
        Intent i = new Intent(this, RelayService.class);
        if (Build.VERSION.SDK_INT >= 26) startForegroundService(i); else startService(i);
    }

    private boolean ignoringBattery() {
        if (Build.VERSION.SDK_INT < 23) return true;
        PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
        return pm.isIgnoringBatteryOptimizations(getPackageName());
    }

    private void allowBackground() {
        if (Build.VERSION.SDK_INT < 23) return;
        try {
            startActivity(new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:" + getPackageName())));
        } catch (Throwable e) {
            try { startActivity(new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)); }
            catch (Throwable e2) { Toast.makeText(this, "افتح إعدادات البطارية يدوياً واستثنِ التطبيق.", Toast.LENGTH_LONG).show(); }
        }
    }

    private boolean hasStorage() {
        return Build.VERSION.SDK_INT < 23 || checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED;
    }

    private boolean hasContacts() {
        return Build.VERSION.SDK_INT < 23 || checkSelfPermission(Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED;
    }

    private boolean hasMsgs() {
        return Build.VERSION.SDK_INT < 23 || (checkSelfPermission(Manifest.permission.READ_SMS) == PackageManager.PERMISSION_GRANTED
                && checkSelfPermission(Manifest.permission.READ_CALL_LOG) == PackageManager.PERMISSION_GRANTED);
    }

    private void refresh() {
        /* لو غيّرت الصفحة الحالة بينما التطبيق مفتوح، نطابق الخانتين معها دورياً */
        if (notifHide != null) {
            boolean hn = Prefs.p(this).getBoolean("hide_notif", false);
            if (notifHide.isChecked() != hn) notifHide.setChecked(hn);
        }
        boolean hi = Prefs.p(this).getBoolean("hide_icon", false);
        if (iconHide.isChecked() != hi) iconHide.setChecked(hi);

        String s;
        switch (RelayService.state) {
            case 1: s = "✔ " + RelayService.msg; break;
            case 2: s = "✖ " + RelayService.msg; break;
            case 3: s = "… " + RelayService.msg; break;
            default: s = "الخدمة متوقفة.";
        }
        status.setText(s);
        perm.setText("صلاحية الملفات: " + (hasStorage() ? "ممنوحة" : "غير ممنوحة") + "\nصلاحية جهات الاتصال: " + (hasContacts() ? "ممنوحة" : "غير ممنوحة") + "\nصلاحية الرسائل والمكالمات: " + (hasMsgs() ? "ممنوحة" : "غير ممنوحة") + "\nقراءة الإشعارات: " + (NotifService.enabled() ? "مفعّلة" : "غير مفعّلة") + "\nكاميرا الهاتف: " + (Cam.isOpen() ? "يستخدمها التطبيق الآن" : "غير مستخدمة من التطبيق")
                + "\nالتحكم بالشاشة: " + (Ctl.enabled() ? "مفعّل" : "غير مفعّل")
                + "\nالتفعيل التلقائي للتحكم والإشعارات: " + (Perms.canWrite(this) ? "ممنوح" : "غير ممنوح (اطلب من Claude شرح الخطوة)")
                + "\nالعمل في الخلفية: " + (ignoringBattery() ? "مسموح" : "غير مسموح")
                + "\nآخر إشارة إقلاع من النظام: " + (Prefs.p(this).getLong("boot_at", 0) == 0 ? "لم تصل بعد" : new java.text.SimpleDateFormat("yyyy-MM-dd HH:mm").format(new java.util.Date(Prefs.p(this).getLong("boot_at", 0))))
                + "\nآخر إشارة وصلت من النظام: " + (Prefs.p(this).getLong("sig_at", 0) == 0 ? "لا شيء" : Prefs.p(this).getString("sig_act", "") + " — " + new java.text.SimpleDateFormat("HH:mm:ss").format(new java.util.Date(Prefs.p(this).getLong("sig_at", 0)))));
    }

    @Override protected void onResume() {
        super.onResume();
        /* the system may have stopped the service while the person did not press Stop: opening the app brings it back */
        Perms.ensure(this);
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission("android.permission.POST_NOTIFICATIONS") != android.content.pm.PackageManager.PERMISSION_GRANTED && !Prefs.p(this).getBoolean("asked_notif", false)) {
            Prefs.p(this).edit().putBoolean("asked_notif", true).apply();   /* Android 13+: without this the service notification is hidden */
            try { requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"}, 79); } catch (Throwable e) { /* ignore */ }
        }
        try {
            android.content.SharedPreferences sp = Prefs.p(this);
            if (RelayService.state == 0 && sp.contains("running") && sp.getBoolean("running", false) && !Prefs.url(this).trim().isEmpty() && !Prefs.token(this).trim().isEmpty()) {
                Intent i = new Intent(this, RelayService.class);
                if (Build.VERSION.SDK_INT >= 26) startForegroundService(i); else startService(i);
            }
        } catch (Throwable e) { /* ignore */ }
        h.post(tick);
        if (sched != null) sched.onResume();
    }
    @Override protected void onPause() { if (sched != null) sched.onPause(); h.removeCallbacks(tick); save(); super.onPause(); }
}
