package org.phonesuite.helper;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Matrix;
import android.graphics.SurfaceTexture;
import android.content.Context;
import android.hardware.Camera;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/** One picture at a time from the phone's camera. The camera stays open for a few seconds between pictures so a "slow live view" works. */
final class Cam {
    private Cam() {}

    private static Camera cam;
    private static int curId = -1;
    private static long lastUse;
    private static Thread idle;

    static synchronized Api.Res info() {
        StringBuilder sb = new StringBuilder("{\"cameras\":[");
        int n = Camera.getNumberOfCameras();
        for (int i = 0; i < n; i++) {
            Camera.CameraInfo ci = new Camera.CameraInfo();
            Camera.getCameraInfo(i, ci);
            boolean front = ci.facing == Camera.CameraInfo.CAMERA_FACING_FRONT;
            if (i > 0) sb.append(',');
            sb.append("{\"id\":").append(i).append(",\"name\":").append(JSONObject.quote(front ? "كاميرا السيلفي" : "الكاميرا الرئيسية"))
                    .append(",\"facing\":\"").append(front ? "front" : "back").append("\"}");
        }
        return Api.json(200, sb.append("],\"torch\":true,\"hwZoom\":true,\"mic\":true}").toString());
    }

    /** torch on/off and zoom (1 = none, up to what the camera supports) */
    /** continuous | auto (focuses only when asked: tap on the picture) | infinity | macro */
    private static volatile String focusMode = "continuous";

    private static void applyFocus(Camera.Parameters p) {
        List<String> fm = p.getSupportedFocusModes();
        if (fm == null) return;
        String want = focusMode.equals("auto") ? Camera.Parameters.FOCUS_MODE_AUTO : focusMode.equals("infinity") ? Camera.Parameters.FOCUS_MODE_INFINITY
                : focusMode.equals("macro") ? Camera.Parameters.FOCUS_MODE_MACRO : Camera.Parameters.FOCUS_MODE_CONTINUOUS_PICTURE;
        if (fm.contains(want)) p.setFocusMode(want);
        else if (fm.contains(Camera.Parameters.FOCUS_MODE_AUTO)) p.setFocusMode(Camera.Parameters.FOCUS_MODE_AUTO);
    }

    /** focuses on a point of the picture as the page shows it (0..1 across, 0..1 down); rotates it back to the sensor's own orientation */
    private static boolean focusAt(Camera.Parameters p, int id, double u, double v) {
        if (p.getMaxNumFocusAreas() <= 0) return false;
        Camera.CameraInfo ci = new Camera.CameraInfo(); Camera.getCameraInfo(id, ci);
        double x, y;
        switch (ci.orientation) {
            case 90: x = v; y = 1 - u; break;
            case 180: x = 1 - u; y = 1 - v; break;
            case 270: x = 1 - v; y = u; break;
            default: x = u; y = v;
        }
        int cx = (int) Math.round(x * 2000 - 1000), cy = (int) Math.round(y * 2000 - 1000), r = 150;
        android.graphics.Rect rc = new android.graphics.Rect(Math.max(-1000, cx - r), Math.max(-1000, cy - r), Math.min(1000, cx + r), Math.min(1000, cy + r));
        List<Camera.Area> l = new ArrayList<Camera.Area>(); l.add(new Camera.Area(rc, 1000));
        p.setFocusAreas(l);
        return true;
    }

    static synchronized Api.Res set(int id, String body) {
        try {
            JSONObject o = new JSONObject(body);
            open(id);
            Camera.Parameters p = cam.getParameters();
            if (o.has("torch")) {
                List<String> fm = p.getSupportedFlashModes();
                if (fm == null || !fm.contains(Camera.Parameters.FLASH_MODE_TORCH)) return Api.err(501, "هذه الكاميرا لا تملك مصباحاً.");
                torchOn = o.optBoolean("torch");
                p.setFlashMode(torchOn ? Camera.Parameters.FLASH_MODE_TORCH : Camera.Parameters.FLASH_MODE_OFF);
            }
            if (o.has("focus")) { focusMode = o.optString("focus", "continuous"); applyFocus(p); }
            boolean tapFocus = false;
            if (o.has("focusAt")) {
                JSONObject f = o.getJSONObject("focusAt");
                if (!focusAt(p, id, f.optDouble("u", .5), f.optDouble("v", .5))) return Api.err(501, "هذه الكاميرا لا تدعم التركيز على نقطة.");
                if (focusMode.equals("continuous")) { focusMode = "auto"; applyFocus(p); }
                tapFocus = true;
            }
            if (o.has("zoom")) {
                if (!p.isZoomSupported()) return Api.err(501, "هذه الكاميرا لا تدعم التكبير.");
                List<Integer> r = p.getZoomRatios();
                double z = o.optDouble("zoom", 1) * 100;
                int k = 0;
                for (int i = 0; i < r.size(); i++) if (r.get(i) <= z) k = i;
                p.setZoom(k);
            }
            cam.setParameters(p);
            if (tapFocus) { try { cam.autoFocus(new Camera.AutoFocusCallback() { public void onAutoFocus(boolean ok, Camera c) { } }); } catch (Throwable e) { /* ignore */ } }
            lastUse = System.currentTimeMillis();
            startIdleWatch();
            return Api.json(200, "{\"ok\":true}");
        } catch (RuntimeException e) {
            if (e instanceof SecurityException) throw e;
            return Api.err(500, "تعذّر تغيير إعداد الكاميرا: " + e.getMessage());
        } catch (Exception e) {
            return Api.err(500, "تعذّر تغيير إعداد الكاميرا: " + e);
        }
    }

    static boolean isOpen() { return cam != null; }

    /* ---- the phone's own camera app has priority ---- */
    private static volatile boolean otherCam;
    private static volatile String camApps;   /* packages of the phone's camera apps, found once */

    private static volatile long otherSince;

    /** true only while the phone's camera app really is in front: the flag set by window events is double-checked against the window that is in front now, because a missed event must never leave the camera blocked */
    static boolean otherInFront() {
        if (!otherCam) return false;
        try {
            Context c = appCtx;
            if (c != null && !((android.os.PowerManager) c.getSystemService(Context.POWER_SERVICE)).isInteractive()) { otherCam = false; return false; }
            android.view.accessibility.AccessibilityNodeInfo r = Ctl.activeRoot();
            if (r != null && r.getPackageName() != null) {
                if (c != null && !isCameraApp(c, r.getPackageName().toString())) { otherCam = false; return false; }
            } else if (System.currentTimeMillis() - otherSince > 60000) { otherCam = false; return false; }
        } catch (Throwable e) { /* keep the flag */ }
        return otherCam;
    }

    private static volatile String lastCamPkg;
    private static volatile Context appCtx;

    /** opens the camera; if the phone's camera app is still holding it from the background, that app is closed and the open is tried once more */
    static Camera openCamera(int id) {
        try { return Camera.open(id); }
        catch (RuntimeException e) {
            String p = lastCamPkg; Context c = appCtx;
            if (p == null || c == null) throw e;
            try {
                ((android.app.ActivityManager) c.getSystemService(Context.ACTIVITY_SERVICE)).killBackgroundProcesses(p);
                Thread.sleep(700);
            } catch (Throwable x) { /* ignore */ }
            return Camera.open(id);
        }
    }

    private static boolean isCameraApp(Context c, String pkg) {
        if (pkg == null) return false;
        if (pkg.toLowerCase().contains("camera")) return true;
        if (camApps == null) {
            StringBuilder sb = new StringBuilder("|");
            try {
                for (String act : new String[]{android.provider.MediaStore.ACTION_IMAGE_CAPTURE, android.provider.MediaStore.ACTION_VIDEO_CAPTURE, android.provider.MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA, android.provider.MediaStore.INTENT_ACTION_VIDEO_CAMERA}) {
                    for (android.content.pm.ResolveInfo ri : c.getPackageManager().queryIntentActivities(new android.content.Intent(act), 0))
                        if (ri.activityInfo != null) sb.append(ri.activityInfo.packageName).append('|');
                }
            } catch (Throwable e) { /* ignore */ }
            camApps = sb.toString();
        }
        return camApps.contains("|" + pkg + "|");
    }

    /** called by the accessibility service whenever another window comes to the front */
    static void onForeground(Context c, String pkg) {
        if (pkg == null || pkg.equals(c.getPackageName()) || pkg.equals("com.android.systemui") || pkg.equals("android")) return;
        appCtx = c.getApplicationContext();
        boolean cam2 = isCameraApp(c, pkg);
        if (cam2) lastCamPkg = pkg;
        if (cam2 == otherCam) return;
        otherCam = cam2;
        if (cam2) otherSince = System.currentTimeMillis();
        if (cam2) new Thread(new Runnable() { public void run() { release(); } }, "cam-yield").start();
    }

    static synchronized void release() {
        if (cam != null) {
            try { cam.stopPreview(); } catch (Throwable e) { /* already stopped */ }
            try { cam.release(); } catch (Throwable e) { /* ignore */ }
            cam = null;
            curId = -1;
        }
        torchOn = false;
    }

    private static void startIdleWatch() {
        if (idle != null && idle.isAlive()) return;
        idle = new Thread(new Runnable() {
            public void run() {
                try {
                    for (;;) {
                        Thread.sleep(3000);
                        synchronized (Cam.class) {
                            if (cam == null) return;
                            if (!torchOn && System.currentTimeMillis() - lastUse > 10000) { release(); return; }
                        }
                    }
                } catch (InterruptedException e) { /* stopped */ }
            }
        }, "cam-idle");
        idle.setDaemon(true);
        idle.start();
    }

    /** true while a video recording (schedule or by hand) holds the camera: live view must not try to open it, nor close the phone's camera app because of it */
    static volatile boolean heldByRecorder;

    private static void open(int id) throws Exception {
        if (heldByRecorder) throw new IllegalStateException("الكاميرا تُستعمل الآن في تسجيل فيديو على الهاتف.");
        if (otherInFront()) throw new IllegalStateException("الكاميرا مستعملة الآن بتطبيق الكاميرا في الهاتف. تعود تلقائياً عند إغلاقه.");
        if (cam != null && curId == id) return;
        release();
        if (id < 0 || id >= Camera.getNumberOfCameras()) throw new IllegalArgumentException("كاميرا غير موجودة.");
        cam = openCamera(id);
        curId = id;
        /* the phone's own camera app has priority: when it (or any app in front) takes the camera, let go at once and open again on the next request */
        cam.setErrorCallback(new Camera.ErrorCallback() {
            public void onError(int error, Camera c) {
                new Thread(new Runnable() { public void run() { release(); } }, "cam-yield").start();
            }
        });
        try { cam.enableShutterSound(false); } catch (Throwable e) { /* the phone may force the sound (some regions/models) */ }
        tex = new SurfaceTexture(10);   /* kept in a field: if it is garbage collected the preview stops and the picture never arrives */
        cam.setPreviewTexture(tex);
        Camera.Parameters p = cam.getParameters();
        applyFocus(p);
        try {   /* biggest preview up to 1280 wide, so preview-frame pictures stay sharp */
            Camera.Size pb = null;
            for (Camera.Size s : p.getSupportedPreviewSizes()) if (s.width <= 1280 && (pb == null || s.width * s.height > pb.width * pb.height)) pb = s;
            if (pb != null) p.setPreviewSize(pb.width, pb.height);
        } catch (Throwable e) { /* keep the default */ }
        p.setJpegQuality(85);
        cam.setParameters(p);
        cam.startPreview();
        Thread.sleep(700);            /* let exposure settle after opening */
    }

    private static volatile long busySince;
    private static SurfaceTexture tex;
    private static volatile boolean torchOn;

    /** true when a camera request has been running for too long (the camera driver is stuck): new requests then answer at once instead of piling up */
    static boolean stuck() { long b = busySince; return b > 0 && System.currentTimeMillis() - b > 15000; }

    static synchronized Api.Res shot(int id, int width, int quality) {
        busySince = System.currentTimeMillis();
        try {
            return shot0(id, width, quality);
        } finally { busySince = 0; }
    }

    private static Api.Res shot0(int id, int width, int quality) {
        try {
            open(id);
            /* a still capture makes the torch blink, a preview frame does not; and every still capture restarts the preview, which re-positions the lens (audible ticking, worst in macro), so with a chosen focus mode the live picture comes from preview frames */
            if (torchOn || (!focusMode.equals("continuous") && width < 3000)) return previewShot(id, width, quality);   /* a still capture makes the torch blink, a preview frame does not */
            Camera.Parameters p = cam.getParameters();
            Camera.Size best = null;
            for (Camera.Size s : p.getSupportedPictureSizes()) {
                if (s.width >= width && (best == null || s.width < best.width)) best = s;
            }
            if (best == null) for (Camera.Size s : p.getSupportedPictureSizes()) if (best == null || s.width > best.width) best = s;
            if (best != null) { p.setPictureSize(best.width, best.height); cam.setParameters(p); }
            final byte[][] out = new byte[1][];
            final CountDownLatch done = new CountDownLatch(1);
            cam.takePicture(null, null, new Camera.PictureCallback() {
                public void onPictureTaken(byte[] data, Camera c) { out[0] = data; done.countDown(); }
            });
            if (!done.await(10, TimeUnit.SECONDS) || out[0] == null) { release(); return Api.err(500, "انتهت مهلة التقاط الصورة."); }
            try { cam.startPreview(); } catch (Throwable e) { release(); }
            lastUse = System.currentTimeMillis();
            startIdleWatch();
            Camera.CameraInfo ci = new Camera.CameraInfo();
            Camera.getCameraInfo(id, ci);
            return new Api.Res(200, "image/jpeg", process(out[0], ci.orientation, width, quality));
        } catch (RuntimeException e) {
            release();
            if (e instanceof SecurityException) throw e;
            return Api.err(500, "تعذّر فتح الكاميرا (قد يستخدمها تطبيق آخر، أو لم تُمنح الصلاحية): " + e);
        } catch (Exception e) {
            release();
            return Api.err(500, "تعذّر التقاط الصورة: " + e);
        }
    }

    private static Api.Res previewShot(int id, int width, int quality) throws Exception {
        final byte[][] fr = new byte[1][];
        final int[] wh = new int[2];
        final CountDownLatch got = new CountDownLatch(1);
        cam.setOneShotPreviewCallback(new Camera.PreviewCallback() {
            public void onPreviewFrame(byte[] data, Camera c) {
                Camera.Size sz = c.getParameters().getPreviewSize();
                wh[0] = sz.width; wh[1] = sz.height;
                fr[0] = data;
                got.countDown();
            }
        });
        if (!got.await(5, TimeUnit.SECONDS) || fr[0] == null) return Api.err(500, "لم يصل إطار المعاينة من الكاميرا.");
        android.graphics.YuvImage yi = new android.graphics.YuvImage(fr[0], android.graphics.ImageFormat.NV21, wh[0], wh[1], null);
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        yi.compressToJpeg(new android.graphics.Rect(0, 0, wh[0], wh[1]), 90, bo);
        lastUse = System.currentTimeMillis();
        startIdleWatch();
        Camera.CameraInfo ci = new Camera.CameraInfo();
        Camera.getCameraInfo(id, ci);
        return new Api.Res(200, "image/jpeg", process(bo.toByteArray(), ci.orientation, width, quality));
    }

    private static byte[] process(byte[] jpeg, int rotate, int width, int quality) {
        BitmapFactory.Options o = new BitmapFactory.Options();
        o.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(jpeg, 0, jpeg.length, o);
        int s = 1;
        while (o.outWidth / (s * 2) >= width) s *= 2;
        BitmapFactory.Options d = new BitmapFactory.Options();
        d.inSampleSize = s;
        Bitmap bm = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.length, d);
        if (bm == null) return jpeg;
        Matrix m = new Matrix();
        if (rotate != 0) m.postRotate(rotate);
        float k = bm.getWidth() > width && rotate % 180 == 0 ? (float) width / bm.getWidth() : (bm.getHeight() > width && rotate % 180 != 0 ? (float) width / bm.getHeight() : 1f);
        if (k < 1f) m.postScale(k, k);
        Bitmap r = Bitmap.createBitmap(bm, 0, 0, bm.getWidth(), bm.getHeight(), m, true);
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        r.compress(Bitmap.CompressFormat.JPEG, Math.max(20, Math.min(95, quality)), bo);
        if (r != bm) r.recycle();
        bm.recycle();
        return bo.toByteArray();
    }
}
