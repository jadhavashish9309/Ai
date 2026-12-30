package com.dhaar.camera;

import android.Manifest;
import android.app.Activity;
import android.content.ContentValues;
import android.content.pm.PackageManager;
import android.graphics.*;
import android.hardware.camera2.*;
import android.hardware.camera2.params.*;
import android.media.*;
import android.net.Uri;
import android.os.*;
import android.provider.MediaStore;
import android.util.Size;
import android.view.*;
import android.widget.*;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.util.*;

public class MainActivity extends Activity implements TextureView.SurfaceTextureListener {
    static final int ISO = 0, SS = 1, EV = 2, FOCUS = 3, WB = 4, ZOOM = 5;
    static final String[] TABS = {"ISO", "SHUTTER", "EV", "FOCUS", "WB", "ZOOM"};
    static final double[] SPEEDS = {1/8000d,1/4000d,1/2000d,1/1000d,1/500d,1/250d,1/125d,1/60d,1/30d,1/15d,1/8d,1/4d,1/2d,1,2,4,8,15,30};
    static final int[] ISOS = {25,50,64,100,125,160,200,250,320,400,500,640,800,1000,1250,1600,2000,2500,3200,4000,5000,6400,12800};
    static final String[] WB_NAMES = {"Auto","Tungsten","Fluorescent","Daylight","Cloudy","Shade"};
    static final int[] WB_MODES = {1,2,3,5,6,8};
    static final String[] FLASH = {"⚡ Off","⚡ Auto","⚡ On","🔦 Torch"};
    static final int[] TIMERS = {0,3,10};

    CameraManager manager;
    CameraDevice camera;
    CameraCaptureSession session;
    CameraCharacteristics info;
    ImageReader jpegReader, rawReader;
    Surface previewSurface;
    Handler bg, ui = new Handler(Looper.getMainLooper());
    TextureView texture;
    Overlay overlay;
    TextView status, value;
    SeekBar bar;
    Button autoBtn, flashBtn, timerBtn, rawBtn, shutter;
    final Button[] tabs = new Button[TABS.length];
    String[] ids;
    int camIndex, tab = ISO, flash, timer, rotation;
    boolean manual, manualFocus, rawOn, busy, opening;
    int iso = 100, ev, wb;
    long exposure = 10_000_000L, lastExposure = 10_000_000L;
    int lastIso = 100;
    float focusDist, lastFocus, zoom = 1f;
    MeteringRectangle[] afArea;
    TotalCaptureResult rawResult;
    Image rawImage;

    int dp(float v) { return (int) (v * getResources().getDisplayMetrics().density); }

    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        manager = getSystemService(CameraManager.class);
        HandlerThread t = new HandlerThread("cam");
        t.start();
        bg = new Handler(t.getLooper());
        buildUi();
        new OrientationEventListener(this) {
            @Override public void onOrientationChanged(int d) {
                if (d != ORIENTATION_UNKNOWN) rotation = ((d + 45) / 90 * 90) % 360;
            }
        }.enable();
    }

    Button button(String text, View.OnClickListener l) {
        Button b = new Button(this);
        b.setText(text);
        b.setTextColor(Color.WHITE);
        b.setTextSize(13);
        b.setAllCaps(false);
        b.setBackgroundColor(Color.TRANSPARENT);
        b.setMinWidth(0); b.setMinimumWidth(0);
        b.setPadding(dp(4), 0, dp(4), 0);
        b.setOnClickListener(l);
        return b;
    }

    LinearLayout row(View... views) {
        LinearLayout r = new LinearLayout(this);
        r.setGravity(Gravity.CENTER_VERTICAL);
        for (View v : views) r.addView(v, new LinearLayout.LayoutParams(0, dp(44), 1));
        return r;
    }

    void buildUi() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.BLACK);
        flashBtn = button(FLASH[0], v -> { flash = (flash + 1) % 4; flashBtn.setText(FLASH[flash]); preview(); });
        timerBtn = button("⏱ Off", v -> { timer = (timer + 1) % 3; timerBtn.setText(timer == 0 ? "⏱ Off" : "⏱ " + TIMERS[timer] + "s"); });
        Button grid = button("▦ Grid", v -> { overlay.grid = !overlay.grid; overlay.invalidate(); });
        rawBtn = button("JPEG", v -> {
            if (rawReader == null) { toast("Ya camera madhe RAW nahi"); return; }
            rawOn = !rawOn; rawBtn.setText(rawOn ? "RAW+JPEG" : "JPEG");
        });
        Button flip = button("🔄 Lens", v -> {
            if (ids == null || busy) return;
            camIndex = (camIndex + 1) % ids.length;
            close(); resetSettings(); open();
        });
        root.addView(row(flashBtn, timerBtn, grid, rawBtn, flip));

        status = new TextView(this);
        status.setTextColor(0xFFFFB300);
        status.setTypeface(Typeface.MONOSPACE);
        status.setGravity(Gravity.CENTER);
        status.setTextSize(13);
        root.addView(status);

        FrameLayout box = new FrameLayout(this);
        texture = new TextureView(this);
        texture.setSurfaceTextureListener(this);
        overlay = new Overlay();
        overlay.setOnTouchListener((v, e) -> {
            if (e.getAction() == MotionEvent.ACTION_UP) tapFocus(e.getX(), e.getY(), v.getWidth(), v.getHeight());
            return true;
        });
        int w = getResources().getDisplayMetrics().widthPixels;
        int h = Math.min(w * 4 / 3, getResources().getDisplayMetrics().heightPixels - dp(270));
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(h * 3 / 4, h, Gravity.CENTER);
        box.addView(texture, lp);
        box.addView(overlay, new FrameLayout.LayoutParams(lp));
        root.addView(box, new LinearLayout.LayoutParams(-1, 0, 1));

        value = new TextView(this);
        value.setTextColor(Color.WHITE);
        value.setTextSize(16);
        value.setGravity(Gravity.CENTER);
        root.addView(value);

        bar = new SeekBar(this);
        bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            public void onProgressChanged(SeekBar s, int p, boolean user) { if (user) change(p); }
            public void onStartTrackingTouch(SeekBar s) {}
            public void onStopTrackingTouch(SeekBar s) {}
        });
        autoBtn = button("AUTO", v -> reset());
        LinearLayout slide = new LinearLayout(this);
        slide.addView(bar, new LinearLayout.LayoutParams(0, dp(40), 1));
        slide.addView(autoBtn, new LinearLayout.LayoutParams(dp(72), dp(40)));
        root.addView(slide);

        for (int i = 0; i < TABS.length; i++) {
            final int n = i;
            tabs[i] = button(TABS[i], v -> { tab = n; showTab(); });
        }
        root.addView(row(tabs));

        shutter = button("", v -> shoot());
        android.graphics.drawable.GradientDrawable circle = new android.graphics.drawable.GradientDrawable();
        circle.setShape(android.graphics.drawable.GradientDrawable.OVAL);
        circle.setColor(Color.WHITE);
        circle.setStroke(dp(4), 0xFF888888);
        shutter.setBackground(circle);
        LinearLayout.LayoutParams sp = new LinearLayout.LayoutParams(dp(68), dp(68));
        sp.gravity = Gravity.CENTER;
        sp.setMargins(0, dp(4), 0, dp(16));
        root.addView(shutter, sp);
        setContentView(root);
    }

    void toast(String s) { ui.post(() -> Toast.makeText(this, s, Toast.LENGTH_SHORT).show()); }

    boolean has(int capability) {
        int[] c = info.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES);
        if (c != null) for (int x : c) if (x == capability) return true;
        return false;
    }

    boolean canManual() { return info != null && has(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_SENSOR); }

    float minFocus() {
        Float f = info == null ? null : info.get(CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE);
        return f == null ? 0 : f;
    }

    void resetSettings() {
        manual = manualFocus = rawOn = false;
        ev = 0; wb = 0; zoom = 1f; afArea = null;
        rawBtn.setText("JPEG");
    }

    // ---------- controls ----------
    List<Integer> isoList() {
        android.util.Range<Integer> r = info.get(CameraCharacteristics.SENSOR_INFO_SENSITIVITY_RANGE);
        List<Integer> out = new ArrayList<>();
        for (int v : ISOS) if (r != null && r.contains(v)) out.add(v);
        return out;
    }

    List<Long> speedList() {
        android.util.Range<Long> r = info.get(CameraCharacteristics.SENSOR_INFO_EXPOSURE_TIME_RANGE);
        List<Long> out = new ArrayList<>();
        for (double v : SPEEDS) { long ns = (long) (v * 1e9); if (r != null && r.contains(ns)) out.add(ns); }
        return out;
    }

    static int nearest(List<? extends Number> list, double v) {
        int best = 0;
        for (int i = 1; i < list.size(); i++)
            if (Math.abs(list.get(i).doubleValue() - v) < Math.abs(list.get(best).doubleValue() - v)) best = i;
        return best;
    }

    void goManual() {
        if (manual) return;
        manual = true;
        iso = lastIso; exposure = lastExposure; ev = 0;
    }

    void change(int p) {
        if (info == null) return;
        if (tab == ISO && canManual() && !isoList().isEmpty()) { goManual(); iso = isoList().get(p); }
        else if (tab == SS && canManual() && !speedList().isEmpty()) { goManual(); exposure = speedList().get(p); }
        else if (tab == EV) ev = info.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_RANGE).getLower() + p;
        else if (tab == FOCUS && minFocus() > 0) { manualFocus = true; focusDist = minFocus() * p / 100f; }
        else if (tab == WB) wb = p;
        else if (tab == ZOOM) zoom = 1 + (maxZoom() - 1) * p / 100f;
        label();
        preview();
    }

    void reset() {
        if (tab == ISO || tab == SS) manual = false;
        else if (tab == EV) ev = 0;
        else if (tab == FOCUS) { manualFocus = false; afArea = null; }
        else if (tab == WB) wb = 0;
        else zoom = 1f;
        showTab();
        preview();
    }

    float maxZoom() {
        Float z = info.get(CameraCharacteristics.SCALER_AVAILABLE_MAX_DIGITAL_ZOOM);
        return z == null ? 1 : z;
    }

    void showTab() {
        if (info == null) return;
        for (int i = 0; i < tabs.length; i++) tabs[i].setTextColor(i == tab ? 0xFFFFB300 : Color.WHITE);
        int max = 0, pos = 0;
        if (tab == ISO && canManual()) { max = isoList().size() - 1; pos = nearest(isoList(), manual ? iso : lastIso); }
        else if (tab == SS && canManual()) { max = speedList().size() - 1; pos = nearest(speedList(), manual ? exposure : lastExposure); }
        else if (tab == EV && !manual) {
            android.util.Range<Integer> r = info.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_RANGE);
            max = r.getUpper() - r.getLower(); pos = ev - r.getLower();
        }
        else if (tab == FOCUS && minFocus() > 0) { max = 100; pos = (int) ((manualFocus ? focusDist : lastFocus) / minFocus() * 100); }
        else if (tab == WB) { max = WB_NAMES.length - 1; pos = wb; }
        else if (tab == ZOOM) { max = 100; pos = maxZoom() > 1 ? (int) ((zoom - 1) / (maxZoom() - 1) * 100) : 0; }
        bar.setMax(Math.max(max, 0));
        bar.setProgress(pos);
        bar.setEnabled(max > 0);
        label();
    }

    static String speed(long ns) {
        double s = ns / 1e9;
        return s >= 0.4 ? String.format(Locale.US, "%.1fs", s) : "1/" + Math.round(1 / s);
    }

    String focusText(float d) { return d <= 0.01f ? "∞" : String.format(Locale.US, "%.2fm", 1 / d); }

    String evText(int steps) {
        return String.format(Locale.US, "%+.1f", steps * info.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_STEP).floatValue());
    }

    void label() {
        String s;
        if ((tab == ISO || tab == SS) && !canManual()) s = "Ya lens madhe manual ISO/shutter nahi";
        else if (tab == ISO) s = manual ? "ISO " + iso : "ISO Auto";
        else if (tab == SS) s = manual ? "Shutter " + speed(exposure) : "Shutter Auto";
        else if (tab == EV) s = manual ? "M mode madhe EV nahi (AUTO dabaa)" : "EV " + evText(ev);
        else if (tab == FOCUS) s = minFocus() == 0 ? "Fixed focus" : manualFocus ? "MF " + focusText(focusDist) : "Auto focus";
        else if (tab == WB) s = "WB " + WB_NAMES[wb];
        else s = String.format(Locale.US, "Zoom %.1fx", zoom);
        value.setText(s);
        status();
    }

    void status() {
        if (info == null) return;
        float[] ap = info.get(CameraCharacteristics.LENS_INFO_AVAILABLE_APERTURES);
        status.setText((manual ? "M" : "AUTO") + "  ISO " + (manual ? iso : lastIso) + "  " + speed(manual ? exposure : lastExposure)
                + (ap != null && ap.length > 0 ? "  f/" + ap[0] : "") + "  " + evText(ev) + "  " + (manualFocus ? "MF" : "AF"));
    }

    // ---------- camera ----------
    @Override protected void onResume() { super.onResume(); if (texture.isAvailable()) open(); }
    @Override protected void onPause() { ui.removeCallbacksAndMessages(null); busy = false; close(); super.onPause(); }
    public void onSurfaceTextureAvailable(SurfaceTexture s, int w, int h) { open(); }
    public void onSurfaceTextureSizeChanged(SurfaceTexture s, int w, int h) {}
    public boolean onSurfaceTextureDestroyed(SurfaceTexture s) { return true; }
    public void onSurfaceTextureUpdated(SurfaceTexture s) { overlay.histogram(); }

    @Override public void onRequestPermissionsResult(int code, String[] p, int[] r) {
        if (r.length > 0 && r[0] == PackageManager.PERMISSION_GRANTED) open();
        else toast("Camera permission dya");
    }

    static Size largest(Size[] sizes, boolean fourThree) {
        Size best = null;
        for (Size s : sizes) {
            if (fourThree && Math.abs(s.getWidth() * 3 - s.getHeight() * 4) > 16) continue;
            if (best == null || (long) s.getWidth() * s.getHeight() > (long) best.getWidth() * best.getHeight()) best = s;
        }
        return best != null ? best : sizes[0];
    }

    void open() {
        if (camera != null || opening) return;
        if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.CAMERA}, 1);
            return;
        }
        try {
            ids = manager.getCameraIdList();
            info = manager.getCameraCharacteristics(ids[camIndex]);
            StreamConfigurationMap map = info.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP);
            Size jpeg = largest(map.getOutputSizes(ImageFormat.JPEG), true);
            jpegReader = ImageReader.newInstance(jpeg.getWidth(), jpeg.getHeight(), ImageFormat.JPEG, 2);
            jpegReader.setOnImageAvailableListener(r -> {
                try (Image im = r.acquireNextImage()) {
                    ByteBuffer b = im.getPlanes()[0].getBuffer();
                    byte[] data = new byte[b.remaining()];
                    b.get(data);
                    save("jpg", "image/jpeg", out -> out.write(data));
                } catch (Exception e) { toast("Save zhala nahi: " + e.getMessage()); }
            }, bg);
            if (has(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_RAW)) {
                Size raw = largest(map.getOutputSizes(ImageFormat.RAW_SENSOR), false);
                rawReader = ImageReader.newInstance(raw.getWidth(), raw.getHeight(), ImageFormat.RAW_SENSOR, 2);
                rawReader.setOnImageAvailableListener(r -> { rawImage = r.acquireNextImage(); saveRaw(); }, bg);
            }
            Size small = null;
            for (Size s : map.getOutputSizes(SurfaceTexture.class))
                if (s.getWidth() <= 1600 && Math.abs(s.getWidth() * 3 - s.getHeight() * 4) <= 16
                        && (small == null || s.getWidth() > small.getWidth())) small = s;
            if (small == null) small = map.getOutputSizes(SurfaceTexture.class)[0];
            SurfaceTexture st = texture.getSurfaceTexture();
            st.setDefaultBufferSize(small.getWidth(), small.getHeight());
            previewSurface = new Surface(st);
            opening = true;
            manager.openCamera(ids[camIndex], new CameraDevice.StateCallback() {
                public void onOpened(CameraDevice d) { opening = false; camera = d; startSession(); ui.post(() -> showTab()); }
                public void onDisconnected(CameraDevice d) { opening = false; d.close(); camera = null; }
                public void onError(CameraDevice d, int e) { opening = false; d.close(); camera = null; toast("Camera error " + e); }
            }, bg);
        } catch (Exception e) { opening = false; toast("Camera ughadla nahi: " + e.getMessage()); }
    }

    void startSession() {
        try {
            List<Surface> out = new ArrayList<>(Arrays.asList(previewSurface, jpegReader.getSurface()));
            if (rawReader != null) out.add(rawReader.getSurface());
            camera.createCaptureSession(out, new CameraCaptureSession.StateCallback() {
                public void onConfigured(CameraCaptureSession s) { session = s; preview(); }
                public void onConfigureFailed(CameraCaptureSession s) { toast("Camera session fail"); }
            }, bg);
        } catch (Exception e) { toast(String.valueOf(e.getMessage())); }
    }

    void close() {
        opening = false;
        if (session != null) { session.close(); session = null; }
        if (camera != null) { camera.close(); camera = null; }
        if (jpegReader != null) { jpegReader.close(); jpegReader = null; }
        if (rawReader != null) { rawReader.close(); rawReader = null; }
        rawImage = null; rawResult = null;
    }

    Rect crop() {
        Rect a = info.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE);
        int w = (int) (a.width() / zoom), h = (int) (a.height() / zoom);
        int x = (a.width() - w) / 2, y = (a.height() - h) / 2;
        return new Rect(x, y, x + w, y + h);
    }

    void apply(CaptureRequest.Builder b, boolean still) {
        b.set(CaptureRequest.SCALER_CROP_REGION, crop());
        b.set(CaptureRequest.CONTROL_AWB_MODE, WB_MODES[wb]);
        if (manualFocus) {
            b.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_OFF);
            b.set(CaptureRequest.LENS_FOCUS_DISTANCE, focusDist);
        } else if (afArea != null) {
            b.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_AUTO);
            b.set(CaptureRequest.CONTROL_AF_REGIONS, afArea);
        } else b.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE);
        if (flash == 3) b.set(CaptureRequest.FLASH_MODE, CaptureRequest.FLASH_MODE_TORCH);
        if (manual) {
            long e = exposure;
            int s = iso;
            // Long exposures would freeze the preview, so show a brighter short one instead.
            if (!still && e > 66_000_000L) {
                android.util.Range<Integer> r = info.get(CameraCharacteristics.SENSOR_INFO_SENSITIVITY_RANGE);
                s = (int) Math.min(r.getUpper(), s * (e / 66_000_000d));
                e = 66_000_000L;
            }
            b.set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_OFF);
            b.set(CaptureRequest.SENSOR_SENSITIVITY, s);
            b.set(CaptureRequest.SENSOR_EXPOSURE_TIME, e);
            if (still && (flash == 1 || flash == 2)) b.set(CaptureRequest.FLASH_MODE, CaptureRequest.FLASH_MODE_SINGLE);
        } else {
            b.set(CaptureRequest.CONTROL_AE_MODE, flash == 1 ? CaptureRequest.CONTROL_AE_MODE_ON_AUTO_FLASH
                    : flash == 2 ? CaptureRequest.CONTROL_AE_MODE_ON_ALWAYS_FLASH : CaptureRequest.CONTROL_AE_MODE_ON);
            b.set(CaptureRequest.CONTROL_AE_EXPOSURE_COMPENSATION, ev);
        }
    }

    final CameraCaptureSession.CaptureCallback meter = new CameraCaptureSession.CaptureCallback() {
        int count;
        @Override public void onCaptureCompleted(CameraCaptureSession s, CaptureRequest q, TotalCaptureResult r) {
            if (++count % 10 != 0) return;
            Integer i = r.get(CaptureResult.SENSOR_SENSITIVITY);
            Long e = r.get(CaptureResult.SENSOR_EXPOSURE_TIME);
            Float f = r.get(CaptureResult.LENS_FOCUS_DISTANCE);
            if (!manual && i != null && e != null) { lastIso = i; lastExposure = e; }
            if (!manualFocus && f != null) lastFocus = f;
            ui.post(() -> status());
        }
    };

    void preview() {
        if (session == null) return;
        try {
            CaptureRequest.Builder b = camera.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW);
            b.addTarget(previewSurface);
            apply(b, false);
            session.setRepeatingRequest(b.build(), meter, bg);
        } catch (Exception e) { toast(String.valueOf(e.getMessage())); }
    }

    void tapFocus(float x, float y, int w, int h) {
        if (session == null || minFocus() == 0) return;
        Integer max = info.get(CameraCharacteristics.CONTROL_MAX_REGIONS_AF);
        if (max == null || max == 0) return;
        float u = x / w, v = y / h;
        boolean flipped = info.get(CameraCharacteristics.SENSOR_ORIENTATION) == 270;
        float sx = flipped ? 1 - v : v, sy = flipped ? u : 1 - u;
        Rect c = crop();
        int size = c.width() / 10;
        int px = c.left + (int) (sx * c.width()), py = c.top + (int) (sy * c.height());
        px = Math.max(c.left, Math.min(c.right - size, px - size / 2));
        py = Math.max(c.top, Math.min(c.bottom - size, py - size / 2));
        manualFocus = false;
        afArea = new MeteringRectangle[]{new MeteringRectangle(px, py, size, size, 1000)};
        overlay.focus(x, y);
        preview();
        try {
            CaptureRequest.Builder b = camera.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW);
            b.addTarget(previewSurface);
            apply(b, false);
            b.set(CaptureRequest.CONTROL_AF_TRIGGER, CaptureRequest.CONTROL_AF_TRIGGER_START);
            session.capture(b.build(), null, bg);
        } catch (Exception e) { toast(String.valueOf(e.getMessage())); }
        showTab();
    }

    // ---------- shooting ----------
    void shoot() {
        if (session == null || busy) return;
        busy = true;
        countdown(TIMERS[timer]);
    }

    void countdown(int left) {
        if (left > 0) {
            overlay.message(String.valueOf(left));
            ui.postDelayed(() -> countdown(left - 1), 1000);
            return;
        }
        overlay.message("");
        if (!manual && (flash == 1 || flash == 2) && session != null) {
            try {
                CaptureRequest.Builder b = camera.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW);
                b.addTarget(previewSurface);
                apply(b, false);
                b.set(CaptureRequest.CONTROL_AE_PRECAPTURE_TRIGGER, CaptureRequest.CONTROL_AE_PRECAPTURE_TRIGGER_START);
                session.capture(b.build(), null, bg);
            } catch (Exception e) { toast(String.valueOf(e.getMessage())); }
            ui.postDelayed(this::capture, 900);
        } else capture();
    }

    void capture() {
        if (session == null) { busy = false; return; }
        try {
            CaptureRequest.Builder b = camera.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE);
            b.addTarget(jpegReader.getSurface());
            boolean raw = rawOn && rawReader != null;
            if (raw) b.addTarget(rawReader.getSurface());
            apply(b, true);
            int sensor = info.get(CameraCharacteristics.SENSOR_ORIENTATION);
            boolean front = info.get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_FRONT;
            b.set(CaptureRequest.JPEG_ORIENTATION, (sensor + (front ? 360 - rotation : rotation)) % 360);
            b.set(CaptureRequest.JPEG_QUALITY, (byte) 97);
            if (manual && exposure > 500_000_000L) overlay.message("Phone halvu naka…");
            session.capture(b.build(), new CameraCaptureSession.CaptureCallback() {
                @Override public void onCaptureCompleted(CameraCaptureSession s, CaptureRequest q, TotalCaptureResult r) {
                    if (raw) { rawResult = r; saveRaw(); }
                    ui.post(() -> { busy = false; overlay.message(""); overlay.flash(); afterShot(); });
                }
                @Override public void onCaptureFailed(CameraCaptureSession s, CaptureRequest q, CaptureFailure f) {
                    ui.post(() -> { busy = false; overlay.message(""); toast("Photo nahi nighala"); });
                }
            }, bg);
        } catch (Exception e) { busy = false; toast(String.valueOf(e.getMessage())); }
    }

    void afterShot() { preview(); }

    synchronized void saveRaw() {
        if (rawImage == null || rawResult == null) return;
        Image im = rawImage;
        TotalCaptureResult r = rawResult;
        rawImage = null; rawResult = null;
        try (DngCreator dng = new DngCreator(info, r)) {
            Integer o = r.get(CaptureResult.JPEG_ORIENTATION);
            int deg = o == null ? 90 : o;
            dng.setOrientation(deg == 90 ? 6 : deg == 180 ? 3 : deg == 270 ? 8 : 1);
            save("dng", "image/x-adobe-dng", out -> dng.writeImage(out, im));
        } catch (Exception e) { toast("RAW save zhala nahi"); }
        finally { im.close(); }
    }

    interface Writer { void write(OutputStream out) throws Exception; }

    void save(String ext, String mime, Writer w) throws Exception {
        ContentValues v = new ContentValues();
        v.put(MediaStore.MediaColumns.DISPLAY_NAME, "DSLR_" + new java.text.SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US).format(new Date()) + "." + ext);
        v.put(MediaStore.MediaColumns.MIME_TYPE, mime);
        v.put(MediaStore.MediaColumns.RELATIVE_PATH, "DCIM/DSLR Camera");
        Uri uri = getContentResolver().insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, v);
        try (OutputStream out = getContentResolver().openOutputStream(uri)) { w.write(out); }
        catch (Exception e) { getContentResolver().delete(uri, null, null); throw e; }
        toast("Gallery madhe save: " + ext.toUpperCase(Locale.US));
    }

    // ---------- viewfinder overlay ----------
    class Overlay extends View {
        boolean grid = true;
        final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        final int[] bins = new int[64];
        float fx = -1, fy;
        long last, focusAt, flashAt;
        String text = "";
        Bitmap small;

        Overlay() { super(MainActivity.this); }

        void focus(float x, float y) { fx = x; fy = y; focusAt = SystemClock.uptimeMillis(); invalidate(); postInvalidateDelayed(1600); }
        void message(String s) { text = s; invalidate(); }
        void flash() { flashAt = SystemClock.uptimeMillis(); invalidate(); postInvalidateDelayed(120); }

        void histogram() {
            long now = SystemClock.uptimeMillis();
            if (now - last < 300) return;
            last = now;
            if (small == null) small = Bitmap.createBitmap(60, 80, Bitmap.Config.ARGB_8888);
            texture.getBitmap(small);
            Arrays.fill(bins, 0);
            for (int y = 0; y < 80; y++)
                for (int x = 0; x < 60; x++) {
                    int c = small.getPixel(x, y);
                    bins[(Color.red(c) * 3 + Color.green(c) * 6 + Color.blue(c)) / 40]++;
                }
            invalidate();
        }

        @Override protected void onDraw(Canvas c) {
            int w = getWidth(), h = getHeight();
            long now = SystemClock.uptimeMillis();
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(dp(1));
            if (grid) {
                p.setColor(0x66FFFFFF);
                for (int i = 1; i < 3; i++) {
                    c.drawLine(w * i / 3f, 0, w * i / 3f, h, p);
                    c.drawLine(0, h * i / 3f, w, h * i / 3f, p);
                }
            }
            if (fx >= 0 && now - focusAt < 1500) {
                p.setColor(0xFFFFB300);
                p.setStrokeWidth(dp(2));
                c.drawRect(fx - dp(30), fy - dp(30), fx + dp(30), fy + dp(30), p);
            }
            p.setStyle(Paint.Style.FILL);
            int max = 1;
            for (int b : bins) max = Math.max(max, b);
            float bw = dp(1.5f), bh = dp(44);
            p.setColor(0x88000000);
            c.drawRect(dp(8), dp(8), dp(8) + bw * 64, dp(8) + bh, p);
            p.setColor(Color.WHITE);
            for (int i = 0; i < 64; i++)
                c.drawRect(dp(8) + i * bw, dp(8) + bh - bh * bins[i] / max, dp(8) + (i + 1) * bw, dp(8) + bh, p);
            if (!text.isEmpty()) {
                p.setTextAlign(Paint.Align.CENTER);
                p.setTextSize(text.length() < 3 ? dp(90) : dp(20));
                c.drawText(text, w / 2f, h / 2f, p);
            }
            if (now - flashAt < 100) c.drawColor(0xCC000000);
        }
    }
}
