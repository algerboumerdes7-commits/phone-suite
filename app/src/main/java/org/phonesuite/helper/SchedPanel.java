package org.phonesuite.helper;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.TimePickerDialog;
import android.content.DialogInterface;
import android.os.Handler;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.TimePicker;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Schedule panel inside the app. It is hidden until the button is pressed, so the screen stays short.
 * It reads and writes the very same list the web page uses (Rec), so the two always agree.
 */
final class SchedPanel {
    private static final String[] TYPES = {"audio", "camera", "screen", "video", "screenvideo"};
    private static final String[] TYPE_AR = {"تسجيل صوت", "صور الكاميرا", "صور الشاشة", "فيديو الكاميرا", "فيديو الشاشة"};
    private static final String[] DAYS_AR = {"الأحد", "الاثنين", "الثلاثاء", "الأربعاء", "الخميس", "الجمعة", "السبت"};

    private final Activity act;
    private final Handler h = new Handler();
    private final LinearLayout box;
    private final Button toggle;
    private final LinearLayout body;
    private final LinearLayout listBox;
    private final Spinner type, cam, scrSp;
    private final Button timeBtn, daysBtn, saveBtn, cancelBtn;
    private final EditText dur, reps, interval, name;
    private final TextView formTitle, interLbl, repsLbl, camLbl;

    private int editId = 0, editSrc = 0, editScr = 0, editOn = 1, editDate = 0, hh = 8, mm = 0, days = 0;
    private boolean open = false;
    private final Runnable poll = new Runnable() {
        public void run() { if (open) { refresh(); h.postDelayed(this, 3000); } }
    };

    SchedPanel(Activity a) {
        act = a;
        box = new LinearLayout(a);
        box.setOrientation(LinearLayout.VERTICAL);
        toggle = btn("الجدولة", new View.OnClickListener() { public void onClick(View v) { setOpen(!open); } });
        box.addView(toggle);

        body = new LinearLayout(a);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setVisibility(View.GONE);
        box.addView(body);

        body.addView(label("الجدولات الحالية (تظهر نفسها في الصفحة)", true));
        listBox = new LinearLayout(a);
        listBox.setOrientation(LinearLayout.VERTICAL);
        body.addView(listBox);

        formTitle = label("جدولة جديدة", true);
        body.addView(formTitle);
        type = new Spinner(a);
        type.setAdapter(new ArrayAdapter<String>(a, android.R.layout.simple_spinner_dropdown_item, TYPE_AR));
        type.setOnItemSelectedListener(new android.widget.AdapterView.OnItemSelectedListener() {
            public void onItemSelected(android.widget.AdapterView<?> p, View v, int pos, long id) { fixFields(); }
            public void onNothingSelected(android.widget.AdapterView<?> p) { }
        });
        body.addView(type);
        camLbl = label("الكاميرا", false);
        body.addView(camLbl);
        cam = new Spinner(a);
        cam.setAdapter(new ArrayAdapter<String>(a, android.R.layout.simple_spinner_dropdown_item, new String[]{"الكاميرا الخلفية", "الكاميرا الأمامية"}));
        body.addView(cam);
        body.addView(label("حالة الشاشة", false));
        scrSp = new Spinner(a);
        scrSp.setAdapter(new ArrayAdapter<String>(a, android.R.layout.simple_spinner_dropdown_item, new String[]{"مهما كانت حالة الشاشة", "فقط والشاشة مقفلة", "فقط والشاشة مفعّلة"}));
        body.addView(scrSp);
        timeBtn = btn("", new View.OnClickListener() { public void onClick(View v) { pickTime(); } });
        body.addView(timeBtn);
        daysBtn = btn("", new View.OnClickListener() { public void onClick(View v) { pickDays(); } });
        body.addView(daysBtn);
        body.addView(label("المدة بالثواني (لكل ملف)", false));
        dur = num("300");
        body.addView(dur);
        repsLbl = label("عدد مرات التكرار (كل مرة ملف مستقل بنفس المدة)", false);
        body.addView(repsLbl);
        reps = num("1");
        body.addView(reps);
        interLbl = label("الفاصل بين الصور بالثواني", false);
        body.addView(interLbl);
        interval = num("10");
        body.addView(interval);
        name = new EditText(a);
        name.setHint("اسم (اختياري)");
        name.setSingleLine(true);
        body.addView(name);
        saveBtn = btn("حفظ الجدولة", new View.OnClickListener() { public void onClick(View v) { save(); } });
        body.addView(saveBtn);
        cancelBtn = btn("إلغاء التعديل", new View.OnClickListener() { public void onClick(View v) { clearForm(); } });
        body.addView(cancelBtn);
        clearForm();
    }

    View view() { return box; }

    /** called when the screen comes back: show what the page may have changed */
    void onResume() { if (open) refresh(); }
    void onPause() { h.removeCallbacks(poll); }

    private void setOpen(boolean o) {
        open = o;
        body.setVisibility(o ? View.VISIBLE : View.GONE);
        toggle.setText(o ? "إخفاء الجدولة" : "الجدولة");
        h.removeCallbacks(poll);
        if (o) { refresh(); h.postDelayed(poll, 3000); }
    }

    /* ---------- list ---------- */

    private void refresh() {
        try {
            Api.Res r = Rec.list(act);
            JSONArray items = new JSONObject(new String(r.body, "UTF-8")).getJSONArray("items");
            listBox.removeAllViews();
            if (items.length() == 0) { listBox.addView(label("لا جدولات.", false)); return; }
            for (int i = 0; i < items.length(); i++) listBox.addView(row(items.getJSONObject(i)));
        } catch (Throwable e) {
            listBox.removeAllViews();
            listBox.addView(label("تعذّرت قراءة الجدولات.", false));
        }
    }

    private int typeIndex(String t) {
        for (int i = 0; i < TYPES.length; i++) if (TYPES[i].equals(t)) return i;
        return 0;
    }

    private String daysText(int d, int date) {
        if (d == 0) return date >= 20200101 ? "مرة واحدة " + (date / 10000) + "-" + two(date / 100 % 100) + "-" + two(date % 100) : "مرة واحدة";
        if ((d & 127) == 127) return "كل يوم";
        StringBuilder s = new StringBuilder();
        for (int i = 0; i < 7; i++) if ((d >> i & 1) != 0) { if (s.length() > 0) s.append("، "); s.append(DAYS_AR[i]); }
        return s.toString();
    }

    private String two(int v) { return v < 10 ? "0" + v : "" + v; }

    private View row(final JSONObject s) throws Exception {
        final int id = s.getInt("id");
        final boolean on = s.optBoolean("on", true), running = s.optBoolean("running", false);
        LinearLayout r = new LinearLayout(act);
        r.setOrientation(LinearLayout.VERTICAL);
        r.setPadding(0, dp(8), 0, dp(8));
        StringBuilder t = new StringBuilder();
        t.append(s.optString("name")).append("\n").append(TYPE_AR[typeIndex(s.optString("type"))]).append(typeIndex(s.optString("type")) == 1 || typeIndex(s.optString("type")) == 3 ? (s.optInt("src") == 1 ? " (الأمامية)" : " (الخلفية)") : "").append(" — ").append(s.optString("time"))
         .append(" — ").append(daysText(s.optInt("days"), s.optInt("date")));
        t.append("\n").append("المدة ").append(s.optInt("dur")).append(" ث");
        if (s.optInt("reps", 1) > 1) t.append(" × ").append(s.optInt("reps")).append(" مرات");
        if (!on) t.append(" — متوقفة");
        else if (s.optString("next").length() > 0) t.append(" — التالي: ").append(s.optString("next"));
        if (s.optInt("scr") == 1) t.append(" — والشاشة مقفلة فقط"); else if (s.optInt("scr") == 2) t.append(" — والشاشة مفعّلة فقط");
        if (running) t.append("\nتعمل الآن");
        if (s.optString("err").length() > 0) t.append("\nخطأ: ").append(s.optString("err"));
        TextView tv = new TextView(act);
        tv.setText(t.toString());
        tv.setGravity(Gravity.START);
        r.addView(tv);
        LinearLayout b = new LinearLayout(act);
        b.setOrientation(LinearLayout.HORIZONTAL);
        if (!running) b.addView(small("سجّل الآن", new View.OnClickListener() { public void onClick(View v) { runNow(id); } }));
        b.addView(small(on ? "إيقاف الجدولة" : "تفعيل", new View.OnClickListener() { public void onClick(View v) { setOn(s, !on); } }));
        b.addView(small("تعديل", new View.OnClickListener() { public void onClick(View v) { load(s); } }));
        if (running) b.addView(small("أوقف التشغيل", new View.OnClickListener() { public void onClick(View v) { stopRun(id); } }));
        b.addView(small("حذف", new View.OnClickListener() { public void onClick(View v) { confirmDelete(id); } }));
        r.addView(b);
        return r;
    }

    private void setOn(JSONObject s, boolean on) {
        try {
            String[] tm = s.optString("time", "00:00").split(":");
            JSONObject o = new JSONObject().put("id", s.getInt("id")).put("on", on ? 1 : 0).put("type", typeIndex(s.optString("type")))
                    .put("src", s.optInt("src")).put("scr", s.optInt("scr")).put("days", s.optInt("days"))
                    .put("hh", Integer.parseInt(tm[0])).put("mm", Integer.parseInt(tm[1])).put("dur", s.optInt("dur", 300))
                    .put("interval", s.optInt("interval", 10)).put("reps", s.optInt("reps", 1)).put("date", s.optInt("date")).put("name", s.optString("name"));
            Api.Res r = Rec.save(act, o.toString());
            if (r.status != 200) toast(msg(r));
        } catch (Throwable e) { toast("تعذّر التغيير."); }
        refresh();
    }

    /** start this schedule right now, with its own duration and repeat count */
    private void runNow(int id) {
        try {
            Api.Res r = Rec.run(act, new JSONObject().put("id", id).toString());
            toast(r.status == 200 ? "بدأ التسجيل الآن." : msg(r));
        } catch (Throwable e) { toast("تعذّر البدء."); }
        h.postDelayed(new Runnable() { public void run() { refresh(); } }, 1000);
    }

    private void stopRun(int id) {
        try { Rec.stop(new JSONObject().put("id", id).toString()); toast("أُرسل أمر الإيقاف."); } catch (Throwable e) { toast("تعذّر الإيقاف."); }
        h.postDelayed(new Runnable() { public void run() { refresh(); } }, 1500);
    }

    private void confirmDelete(final int id) {
        new AlertDialog.Builder(act).setMessage("حذف هذه الجدولة؟")
                .setPositiveButton("حذف", new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface d, int w) {
                        try { Rec.delete(act, new JSONObject().put("id", id).toString()); } catch (Throwable e) { toast("تعذّر الحذف."); }
                        if (editId == id) clearForm();
                        refresh();
                    }
                }).setNegativeButton("لا", null).show();
    }

    /* ---------- form ---------- */

    private void load(JSONObject s) {
        try {
            editId = s.getInt("id");
            editDate = s.optInt("date"); editSrc = s.optInt("src"); cam.setSelection(s.optInt("src") == 1 ? 1 : 0); editScr = s.optInt("scr"); scrSp.setSelection(Math.max(0, Math.min(2, editScr))); editOn = s.optBoolean("on", true) ? 1 : 0;
            String[] tm = s.optString("time", "08:00").split(":");
            hh = Integer.parseInt(tm[0]); mm = Integer.parseInt(tm[1]);
            days = s.optInt("days") & 127;
            type.setSelection(typeIndex(s.optString("type")));
            dur.setText("" + s.optInt("dur", 300));
            reps.setText("" + Math.max(1, s.optInt("reps", 1)));
            interval.setText("" + s.optInt("interval", 10));
            name.setText(s.optString("name"));
            formTitle.setText("تعديل جدولة");
            saveBtn.setText("حفظ التعديل");
            cancelBtn.setVisibility(View.VISIBLE);
            showTimeDays();
            fixFields();
        } catch (Throwable e) { toast("تعذّر فتح الجدولة."); }
    }

    private void clearForm() {
        editId = 0; editDate = 0; editSrc = 0; cam.setSelection(0); editScr = 0; scrSp.setSelection(0); editOn = 1; hh = 8; mm = 0; days = 0;
        type.setSelection(0);
        dur.setText("300");
        reps.setText("1");
        interval.setText("10");
        name.setText("");
        formTitle.setText("جدولة جديدة");
        saveBtn.setText("حفظ الجدولة");
        cancelBtn.setVisibility(View.GONE);
        showTimeDays();
        fixFields();
    }

    private void fixFields() {
        boolean photos = type.getSelectedItemPosition() == 1 || type.getSelectedItemPosition() == 2;
        int tp = type.getSelectedItemPosition();
        boolean usesCam = tp == 1 || tp == 3;
        camLbl.setVisibility(usesCam ? View.VISIBLE : View.GONE);
        cam.setVisibility(usesCam ? View.VISIBLE : View.GONE);
        repsLbl.setVisibility(photos ? View.GONE : View.VISIBLE);
        reps.setVisibility(photos ? View.GONE : View.VISIBLE);
        interLbl.setVisibility(photos ? View.VISIBLE : View.GONE);
        interval.setVisibility(photos ? View.VISIBLE : View.GONE);
    }

    private void showTimeDays() {
        timeBtn.setText("الوقت: " + two(hh) + ":" + two(mm));
        daysBtn.setText("الأيام: " + (days == 0 ? "مرة واحدة (في أول موعد قادم)" : daysText(days, 0)));
    }

    private void pickTime() {
        new TimePickerDialog(act, new TimePickerDialog.OnTimeSetListener() {
            public void onTimeSet(TimePicker p, int hour, int minute) { hh = hour; mm = minute; showTimeDays(); }
        }, hh, mm, true).show();
    }

    private void pickDays() {
        final boolean[] sel = new boolean[7];
        for (int i = 0; i < 7; i++) sel[i] = (days >> i & 1) != 0;
        new AlertDialog.Builder(act).setTitle("الأيام (بلا اختيار = مرة واحدة)")
                .setMultiChoiceItems(DAYS_AR, sel, new DialogInterface.OnMultiChoiceClickListener() {
                    public void onClick(DialogInterface d, int i, boolean c) { sel[i] = c; }
                })
                .setPositiveButton("تم", new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface d, int w) {
                        int v = 0;
                        for (int i = 0; i < 7; i++) if (sel[i]) v |= 1 << i;
                        days = v; showTimeDays();
                    }
                }).setNegativeButton("إلغاء", null).show();
    }

    private void save() {
        try {
            int ty = type.getSelectedItemPosition();
            JSONObject o = new JSONObject().put("id", editId).put("on", editOn).put("type", ty).put("src", (ty == 1 || ty == 3) ? cam.getSelectedItemPosition() : editSrc).put("scr", scrSp.getSelectedItemPosition())
                    .put("days", days).put("hh", hh).put("mm", mm).put("date", days == 0 ? editDate : 0)
                    .put("dur", intOf(dur, 300)).put("reps", intOf(reps, 1)).put("interval", intOf(interval, 10)).put("name", name.getText().toString().trim());
            Api.Res r = Rec.save(act, o.toString());
            if (r.status != 200) { toast(msg(r)); return; }
            toast(editId == 0 ? "أُضيفت الجدولة." : "حُفظ التعديل.");
            clearForm();
            refresh();
        } catch (Throwable e) { toast("تعذّر الحفظ."); }
    }

    /* ---------- small helpers ---------- */

    private int intOf(EditText e, int def) {
        try { return Integer.parseInt(e.getText().toString().trim()); } catch (Throwable x) { return def; }
    }

    private String msg(Api.Res r) {
        try { return new JSONObject(new String(r.body, "UTF-8")).optString("reason", "تعذّر الحفظ."); } catch (Throwable e) { return "تعذّر الحفظ."; }
    }

    private void toast(String s) { Toast.makeText(act, s, Toast.LENGTH_LONG).show(); }

    private int dp(int v) { return (int) (v * act.getResources().getDisplayMetrics().density + 0.5f); }

    private Button btn(String t, View.OnClickListener l) {
        Button b = new Button(act);
        b.setText(t);
        b.setOnClickListener(l);
        return b;
    }

    private Button small(String t, View.OnClickListener l) {
        Button b = btn(t, l);
        b.setTextSize(12);
        b.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return b;
    }

    private TextView label(String s, boolean bold) {
        TextView t = new TextView(act);
        t.setText(s);
        t.setTextSize(bold ? 14 : 12);
        t.setGravity(Gravity.START);
        if (bold) t.setTypeface(t.getTypeface(), android.graphics.Typeface.BOLD);
        t.setPadding(0, dp(6), 0, dp(2));
        return t;
    }

    private EditText num(String v) {
        EditText e = new EditText(act);
        e.setInputType(InputType.TYPE_CLASS_NUMBER);
        e.setText(v);
        e.setSingleLine(true);
        return e;
    }
}
