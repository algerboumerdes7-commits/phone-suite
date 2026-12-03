package org.phonesuite.helper;

import android.accessibilityservice.AccessibilityService;
import android.content.Context;
import android.graphics.Rect;
import android.os.Bundle;
import android.util.DisplayMetrics;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;

import org.json.JSONObject;

/**
 * Remote control of the phone screen through the accessibility service (works on Android 6):
 * a click acts on the button under the point, a swipe scrolls the list under the finger, text goes to the focused field.
 * The person must switch the service on once in the phone's Accessibility settings.
 */
public class Ctl extends AccessibilityService {
    private static Ctl instance;
    private static float downX, downY;

    @Override protected void onServiceConnected() { instance = this; }
    @Override public void onAccessibilityEvent(AccessibilityEvent e) {
        try { if (e.getEventType() == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED && e.getPackageName() != null) Cam.onForeground(this, e.getPackageName().toString()); } catch (Throwable x) { /* ignore */ }
        try { if (System.currentTimeMillis() < Inst.autoUntil) Inst.onWindow(getRootInActiveWindow(), e.getPackageName() == null ? null : e.getPackageName().toString()); } catch (Throwable t) { /* ignore */ }
    }
    @Override public void onInterrupt() { }
    @Override public boolean onUnbind(android.content.Intent i) { instance = null; return super.onUnbind(i); }

    static boolean enabled() { return instance != null; }

    static boolean global(int action) { try { return instance != null && instance.performGlobalAction(action); } catch (Throwable e) { return false; } }

    /** the window in front, read on demand (no standing subscription to every content change) */
    static android.view.accessibility.AccessibilityNodeInfo activeRoot() {
        try { return instance == null ? null : instance.getRootInActiveWindow(); } catch (Throwable e) { return null; }
    }

    static Api.Res handle(Context c, String body) {
        Ctl s = instance;
        if (s == null)
            return Api.err(409, "فعّل التحكم أولاً: افتح تطبيق PhoneSuite Helper على الهاتف واضغط «تفعيل التحكم بالشاشة» ثم فعّل الخدمة في إعدادات إمكانية الوصول.");
        try {
            JSONObject o = new JSONObject(body);
            String t = o.optString("t", "");
            DisplayMetrics dm = new DisplayMetrics();
            ((WindowManager) c.getSystemService(Context.WINDOW_SERVICE)).getDefaultDisplay().getRealMetrics(dm);
            float x = (float) (o.optDouble("x", 0) / 10000.0 * dm.widthPixels), y = (float) (o.optDouble("y", 0) / 10000.0 * dm.heightPixels);
            if (t.equals("move")) return ok();
            if (t.equals("down")) { downX = x; downY = y; return ok(); }
            if (t.equals("up")) {
                float d = Math.max(Math.abs(x - downX), Math.abs(y - downY));
                if (d < dm.density * 12) return s.tap(x, y) ? ok() : Api.err(404, "لا يوجد عنصر قابل للنقر في هذا المكان.");
                return s.swipe(downX, downY, x, y) ? ok() : Api.err(404, "لا توجد قائمة قابلة للتمرير في هذا المكان.");
            }
            if (t.equals("wheel")) return s.scrollAny(o.optInt("d", 0) < 0) ? ok() : Api.err(404, "لا يوجد ما يُمرَّر.");
            if (t.equals("nav")) {
                String k = o.optString("k", "");
                int a = k.equals("back") ? GLOBAL_ACTION_BACK : k.equals("home") ? GLOBAL_ACTION_HOME
                        : k.equals("recents") ? GLOBAL_ACTION_RECENTS : k.equals("notifications") ? GLOBAL_ACTION_NOTIFICATIONS : -1;
                return a > 0 && s.performGlobalAction(a) ? ok() : Api.err(400, "أمر غير معروف.");
            }
            if (t.equals("char")) return s.typeText(new String(Character.toChars(o.optInt("c", 32))), false) ? ok() : Api.err(404, "لا يوجد حقل كتابة محدد على الهاتف. انقر على الحقل أولاً.");
            if (t.equals("text")) return s.typeText(o.optString("s", ""), false) ? ok() : Api.err(404, "لا يوجد حقل كتابة محدد على الهاتف. انقر على الحقل أولاً.");
            if (t.equals("key")) {
                int vk = o.optInt("vk", 0);
                if (o.optInt("u", 0) == 1) return ok();
                if (vk == 8) return s.typeText("", true) ? ok() : Api.err(404, "لا يوجد حقل كتابة محدد.");
                if (vk == 27) return s.performGlobalAction(GLOBAL_ACTION_BACK) ? ok() : Api.err(500, "تعذّر الرجوع.");
                return ok();
            }
            return ok();
        } catch (Throwable e) {
            return Api.err(500, "تعذّر تنفيذ الأمر: " + e);
        }
    }

    private static Api.Res ok() { return Api.json(200, "{\"ok\":true}"); }

    /* ---------- finding things on the screen ---------- */
    private static boolean has(AccessibilityNodeInfo n, float x, float y) {
        Rect r = new Rect();
        n.getBoundsInScreen(r);
        return r.contains(Math.round(x), Math.round(y));
    }

    /** deepest node under the point that is visible and matches (clickable / scrollable) */
    private static AccessibilityNodeInfo find(AccessibilityNodeInfo n, float x, float y, boolean scroll) {
        if (n == null || !n.isVisibleToUser() || !has(n, x, y)) return null;
        for (int i = 0; i < n.getChildCount(); i++) {
            AccessibilityNodeInfo r = find(n.getChild(i), x, y, scroll);
            if (r != null) return r;
        }
        if (scroll ? n.isScrollable() : (n.isClickable() || n.isLongClickable() || n.isCheckable())) return n;
        return null;
    }

    private boolean tap(float x, float y) {
        AccessibilityNodeInfo r = getRootInActiveWindow();
        if (r == null) return false;
        AccessibilityNodeInfo n = find(r, x, y, false);
        if (n == null) return false;
        if (n.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true;
        AccessibilityNodeInfo p = n.getParent();
        while (p != null) { if (p.isClickable() && p.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true; p = p.getParent(); }
        return false;
    }

    private boolean swipe(float x1, float y1, float x2, float y2) {
        AccessibilityNodeInfo r = getRootInActiveWindow();
        if (r == null) return false;
        AccessibilityNodeInfo n = find(r, x1, y1, true);
        if (n == null) return false;
        boolean vertical = Math.abs(y2 - y1) >= Math.abs(x2 - x1);
        boolean forward = vertical ? y2 < y1 : x2 < x1;
        return n.performAction(forward ? AccessibilityNodeInfo.ACTION_SCROLL_FORWARD : AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD);
    }

    private static AccessibilityNodeInfo biggestScrollable(AccessibilityNodeInfo n) {
        if (n == null || !n.isVisibleToUser()) return null;
        AccessibilityNodeInfo best = n.isScrollable() ? n : null;
        for (int i = 0; i < n.getChildCount(); i++) {
            AccessibilityNodeInfo c = biggestScrollable(n.getChild(i));
            if (c == null) continue;
            if (best == null) { best = c; continue; }
            Rect a = new Rect(), b = new Rect();
            best.getBoundsInScreen(a);
            c.getBoundsInScreen(b);
            if ((long) b.width() * b.height() > (long) a.width() * a.height()) best = c;
        }
        return best;
    }

    private boolean scrollAny(boolean forward) {
        AccessibilityNodeInfo n = biggestScrollable(getRootInActiveWindow());
        return n != null && n.performAction(forward ? AccessibilityNodeInfo.ACTION_SCROLL_FORWARD : AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD);
    }

    /** add text to the end of the field that has the keyboard (or remove the last character) */
    private boolean typeText(String add, boolean backspace) {
        AccessibilityNodeInfo r = getRootInActiveWindow();
        if (r == null) return false;
        AccessibilityNodeInfo f = r.findFocus(AccessibilityNodeInfo.FOCUS_INPUT);
        if (f == null || !f.isEditable()) return false;
        CharSequence cur = f.getText();
        String s = cur == null ? "" : cur.toString();
        if (android.os.Build.VERSION.SDK_INT >= 26 && (f.isShowingHintText() || (f.getHintText() != null && s.equals(String.valueOf(f.getHintText()))))) s = "";
        s = backspace ? (s.isEmpty() ? s : s.substring(0, s.length() - 1)) : s + add;
        Bundle b = new Bundle();
        b.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, s);
        return f.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, b);
    }
}
