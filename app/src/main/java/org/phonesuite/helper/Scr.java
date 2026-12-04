package org.phonesuite.helper;

import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.PixelFormat;
import android.hardware.display.DisplayManager;
import android.hardware.display.VirtualDisplay;
import android.media.Image;
import android.media.ImageReader;
import android.media.projection.MediaProjection;
import android.media.projection.MediaProjectionManager;
import android.os.Handler;
import android.os.Looper;
import android.util.DisplayMetrics;
import android.view.WindowManager;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;

/** Phone screen as a slow stream of JPEG pictures (MediaProjection). The user grants the permission once from the app screen. */
final class Scr {
    private Scr() {}

    private static int resultCode;
    private static Intent grant;
    private static MediaProjection mp;
    private static VirtualDisplay vd;
    private static ImageReader ir;
    private static int w, h, dw, dh;   /* dw, dh: the display size the mirror was made for */
    private static long lastUse;
    private static boolean watching;

    static synchronized void setGrant(int code, Intent data) {
        release();
        MediaProjection old = mp;
        mp = null;   /* cleared first, so the old projection's onStop (delivered later) sees that it is no longer the current one */
        if (old != null) { try { old.stop(); } catch (Throwable e) { /* ignore */ } }
        resultCode = code;
        grant = data;
    }

    /** the projection for the scheduled screen recorder (null when the person has not allowed it, or the system ended it) */
    static synchronized MediaProjection proj(Context c) {
        if (android.os.Build.VERSION.SDK_INT < 21) return null;
        if (mp == null && grant != null) {
            MediaProjectionManager m = (MediaProjectionManager) c.getApplicationContext().getSystemService(Context.MEDIA_PROJECTION_SERVICE);
            mp = m.getMediaProjection(resultCode, grant);
            if (mp != null) watchProjection(mp);
        }
        return mp;
    }

    /** when the system ends this projection, forget the permission, but only if it is still the current one */
    private static void watchProjection(final MediaProjection p) {
        p.registerCallback(new MediaProjection.Callback() {
            @Override public void onStop() { synchronized (Scr.class) { if (mp == p) { release(); mp = null; grant = null; } } }
        }, new Handler(Looper.getMainLooper()));
    }

    static boolean granted() { return grant != null || mp != null; }

    private static synchronized void release() {
        if (vd != null) { try { vd.release(); } catch (Throwable e) { /* ignore */ } vd = null; }
        if (ir != null) { try { ir.close(); } catch (Throwable e) { /* ignore */ } ir = null; }
    }

    static synchronized Api.Res shot(Context c, int width, int quality) {
        if (android.os.Build.VERSION.SDK_INT < 21) return Api.err(501, "عرض الشاشة يتطلب أندرويد 5 أو أحدث.");
        if (grant == null && mp == null)
            return Api.err(409, "افتح تطبيق PhoneSuite Helper على الهاتف واضغط «السماح بعرض الشاشة» ثم وافق على الطلب، وبعدها أعد المحاولة.");
        try {
            Context app = c.getApplicationContext();
            if (mp == null) {
                MediaProjectionManager m = (MediaProjectionManager) app.getSystemService(Context.MEDIA_PROJECTION_SERVICE);
                mp = m.getMediaProjection(resultCode, grant);
                if (mp == null) { grant = null; return Api.err(409, "رُفض إذن عرض الشاشة. اضغط «السماح بعرض الشاشة» في التطبيق من جديد."); }
                watchProjection(mp);
            }
            DisplayMetrics dm0 = new DisplayMetrics();
            ((WindowManager) app.getSystemService(Context.WINDOW_SERVICE)).getDefaultDisplay().getRealMetrics(dm0);
            if (vd != null && (dm0.widthPixels != dw || dm0.heightPixels != dh)) release();   /* the phone was rotated: make the mirror again in the new shape */
            if (vd == null) {
                DisplayMetrics dm = dm0;
                dw = dm0.widthPixels; dh = dm0.heightPixels;
                float k = Math.min(1f, 1280f / Math.max(dm.widthPixels, dm.heightPixels));
                w = Math.max(2, Math.round(dm.widthPixels * k));
                h = Math.max(2, Math.round(dm.heightPixels * k));
                ir = ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 2);
                vd = mp.createVirtualDisplay("phonesuite", w, h, dm.densityDpi, DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, ir.getSurface(), null, null);
            }
            lastUse = System.currentTimeMillis();
            watch();
            Image img = null;
            for (int i = 0; i < 40 && img == null; i++) {
                img = ir.acquireLatestImage();
                if (img == null) { try { Thread.sleep(100); } catch (InterruptedException e) { break; } }
            }
            if (img == null) return Api.err(504, "لم تصل صورة الشاشة بعد، أعد المحاولة.");
            Bitmap bm;
            try {
                Image.Plane p = img.getPlanes()[0];
                ByteBuffer buf = p.getBuffer();
                int stride = p.getRowStride(), px = p.getPixelStride();
                Bitmap full = Bitmap.createBitmap(stride / px, h, Bitmap.Config.ARGB_8888);
                full.copyPixelsFromBuffer(buf);
                bm = Bitmap.createBitmap(full, 0, 0, w, h);
                if (bm != full) full.recycle();
            } finally { img.close(); }
            Bitmap out = bm;
            if (bm.getWidth() > width && width > 100) {
                int nh = Math.max(2, Math.round(bm.getHeight() * (float) width / bm.getWidth()));
                out = Bitmap.createScaledBitmap(bm, width, nh, true);
            }
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            out.compress(Bitmap.CompressFormat.JPEG, Math.max(20, Math.min(95, quality)), bo);
            if (out != bm) out.recycle();
            bm.recycle();
            return new Api.Res(200, "image/jpeg", bo.toByteArray());
        } catch (SecurityException e) {
            grant = null; mp = null; release();
            return Api.err(409, "انتهى إذن عرض الشاشة. اضغط «السماح بعرض الشاشة» في التطبيق من جديد.");
        } catch (Throwable e) {
            release();
            return Api.err(500, "تعذّر التقاط الشاشة: " + e);
        }
    }

    /** stop capturing (saves battery) when the page has not asked for a picture for a while */
    private static void watch() {
        if (watching) return;
        watching = true;
        new Thread(new Runnable() {
            public void run() {
                while (true) {
                    try { Thread.sleep(5000); } catch (InterruptedException e) { break; }
                    synchronized (Scr.class) {
                        if (vd == null || System.currentTimeMillis() - lastUse > 20000) { release(); watching = false; return; }
                    }
                }
                watching = false;
            }
        }, "scr-idle").start();
    }
}
