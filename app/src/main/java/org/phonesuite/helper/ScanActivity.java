package org.phonesuite.helper;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Color;
import android.hardware.Camera;
import android.os.Bundle;
import android.view.Gravity;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.TextView;
import com.google.zxing.BarcodeFormat;
import com.google.zxing.BinaryBitmap;
import com.google.zxing.DecodeHintType;
import com.google.zxing.MultiFormatReader;
import com.google.zxing.PlanarYUVLuminanceSource;
import com.google.zxing.Result;
import com.google.zxing.common.HybridBinarizer;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;

/** Reads the QR code the web page shows ("PS1", relay address, relay token) and hands it back to the main screen. */
public class ScanActivity extends Activity implements SurfaceHolder.Callback, Camera.PreviewCallback {
    private Camera cam;
    private SurfaceView sv;
    private final MultiFormatReader reader = new MultiFormatReader();
    private volatile boolean done = false;
    private long last = 0;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        FrameLayout f = new FrameLayout(this);
        sv = new SurfaceView(this);
        f.addView(sv, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        TextView t = new TextView(this);
        t.setText("وجّه الكاميرا إلى رمز QR الظاهر في صفحة الاتصال");
        t.setTextColor(Color.WHITE); t.setBackgroundColor(0xAA000000); t.setTextSize(16); t.setPadding(24, 24, 24, 24); t.setGravity(Gravity.CENTER);
        f.addView(t, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM));
        setContentView(f);
        Map<DecodeHintType, Object> hints = new EnumMap<DecodeHintType, Object>(DecodeHintType.class);
        List<BarcodeFormat> fm = new ArrayList<BarcodeFormat>(); fm.add(BarcodeFormat.QR_CODE);
        hints.put(DecodeHintType.POSSIBLE_FORMATS, fm);
        hints.put(DecodeHintType.TRY_HARDER, Boolean.TRUE);
        reader.setHints(hints);
        sv.getHolder().addCallback(this);
    }

    @Override public void surfaceCreated(SurfaceHolder h) {
        try {
            Cam.release();   /* the phone's camera may still be held by the service */
            cam = Camera.open(0);
            cam.setDisplayOrientation(90);
            Camera.Parameters p = cam.getParameters();
            Camera.Size best = null;
            for (Camera.Size s : p.getSupportedPreviewSizes()) if (s.width <= 1280 && (best == null || s.width > best.width)) best = s;
            if (best != null) p.setPreviewSize(best.width, best.height);
            if (p.getSupportedFocusModes().contains(Camera.Parameters.FOCUS_MODE_CONTINUOUS_PICTURE)) p.setFocusMode(Camera.Parameters.FOCUS_MODE_CONTINUOUS_PICTURE);
            cam.setParameters(p);
            cam.setPreviewDisplay(h);
            cam.setPreviewCallback(this);
            cam.startPreview();
        } catch (Throwable e) {
            android.widget.Toast.makeText(this, "تعذّر فتح الكاميرا: " + e.getMessage(), android.widget.Toast.LENGTH_LONG).show();
            finish();
        }
    }

    @Override public void surfaceChanged(SurfaceHolder h, int f, int w, int hh) { }
    @Override public void surfaceDestroyed(SurfaceHolder h) { closeCam(); }

    @Override public void onPreviewFrame(byte[] data, Camera c) {
        long now = System.currentTimeMillis();
        if (done || now - last < 250) return;
        last = now;
        try {
            Camera.Size s = c.getParameters().getPreviewSize();
            Result r = reader.decodeWithState(new BinaryBitmap(new HybridBinarizer(new PlanarYUVLuminanceSource(data, s.width, s.height, 0, 0, s.width, s.height, false))));
            String t = r.getText();
            if (t != null && t.startsWith("PS1\n")) {
                String[] a = t.split("\n");
                if (a.length >= 3 && a[1].length() > 0 && a[2].length() > 0) {
                    done = true;
                    setResult(RESULT_OK, new Intent().putExtra("url", a[1]).putExtra("token", a[2]));
                    finish();
                }
            }
        } catch (Throwable e) { /* no code in this frame */ }
        finally { reader.reset(); }
    }

    private void closeCam() {
        if (cam != null) { try { cam.setPreviewCallback(null); cam.stopPreview(); } catch (Throwable e) { /* ignore */ } try { cam.release(); } catch (Throwable e) { /* ignore */ } cam = null; }
    }

    @Override protected void onPause() { closeCam(); super.onPause(); }
}
