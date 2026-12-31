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
    static final String[] TABS = {"ISO", "Tv", "+/−", "AF/MF", "WB", "ZOOM"};
    static final double[] SPEEDS = {1/8000d,1/4000d,1/2000d,1/1000d,1/500d,1/250d,1/125d,1/60d,1/30d,1/15d,1/8d,1/4d,1/2d,1,2,4,8,15,30};
    static final int[] ISOS = {25,50,64,100,125,160,200,250,320,400,500,640,800,1000,1250,1600,2000,2500,3200,4000,5000,6400,12800};
    static final String[] WB_NAMES = {"Auto","Tungsten","Fluorescent","Daylight","Cloudy","Shade"};
    static final int[] WB_MODES = {1,2,3,5,6,8};
    static final String[] FLASH = {"⚡ OFF","⚡ AUTO","⚡ ON","⚡ TORCH"};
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
    TextView value;
    Dial bar;
    ModeDial modeDial;
    Lcd lcd;
    ImageView thumb;
    Uri lastUri;
    Size previewSize;
    android.media.MediaActionSound sound;
    Button autoBtn, flashBtn, timerBtn, rawBtn, shutter;
    final Button[] tabs = new Button[TABS.length];
    String[] ids;
    int camIndex, tab = ISO, flash, timer, rotation = 270;
    boolean manual, manualFocus, rawOn, busy, opening;
    float meterStops;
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
        sound = new android.media.MediaActionSound();
        sound.load(android.media.MediaActionSound.SHUTTER_CLICK);
        buildUi();
        new OrientationEventListener(this) {
            @Override public void onOrientationChanged(int d) {
                if (d != ORIENTATION_UNKNOWN) rotation = ((d + 45) / 90 * 90) % 360;
            }
        }.enable();
    }

    static android.graphics.drawable.GradientDrawable shape(int fill, int stroke, float radius, int strokeWidth) {
        android.graphics.drawable.GradientDrawable d = new android.graphics.drawable.GradientDrawable();
        d.setColor(fill);
        d.setCornerRadius(radius);
        d.setStroke(strokeWidth, stroke);
        return d;
    }

    Button button(String text, View.OnClickListener l) {
        Button b = new Button(this);
        b.setText(text);
        b.setTextColor(Color.WHITE);
        b.setTextSize(12);
        b.setTypeface(Typeface.DEFAULT_BOLD);
        b.setAllCaps(false);
        b.setBackground(shape(0xFF26282B, 0xFF4A4D52, dp(8), dp(1)));
        b.setStateListAnimator(null);
        b.setMinWidth(0); b.setMinimumWidth(0); b.setMinHeight(0); b.setMinimumHeight(0);
        b.setPadding(dp(2), 0, dp(2), 0);
        b.setOnClickListener(l);
        return b;
    }

    LinearLayout.LayoutParams weighted(int w, int h, float weight) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(w, h, weight);
        p.setMargins(dp(2), dp(2), dp(2), dp(2));
        return p;
    }

    LinearLayout column() {
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setGravity(Gravity.CENTER_HORIZONTAL);
        c.setPadding(dp(6), dp(4), dp(6), dp(4));
        return c;
    }

    void buildUi() {
        LinearLayout root = new LinearLayout(this);
        root.setBackgroundColor(0xFF141517);

        LinearLayout left = column();
        modeDial = new ModeDial();
        modeDial.setOnClickListener(v -> {
            if (!manual && !canManual()) { toast("Ya lens madhe M mode nahi"); return; }
            if (manual) manual = false; else goManual();
            showTab(); preview();
        });
        left.addView(modeDial, weighted(dp(78), dp(78), 0));
        flashBtn = button(FLASH[0], v -> { flash = (flash + 1) % 4; flashBtn.setText(FLASH[flash]); preview(); });
        timerBtn = button("⏱ OFF", v -> { timer = (timer + 1) % 3; timerBtn.setText(timer == 0 ? "⏱ OFF" : "⏱ " + TIMERS[timer] + "s"); });
        rawBtn = button("JPEG", v -> {
            if (rawReader == null) { toast("Ya camera madhe RAW nahi"); return; }
            rawOn = !rawOn; rawBtn.setText(rawOn ? "RAW+J" : "JPEG"); status();
        });
        Button flip = button("⟳ LENS", v -> {
            if (ids == null || busy) return;
            camIndex = (camIndex + 1) % ids.length;
            close(); resetSettings(); open();
        });
        for (Button b : new Button[]{flashBtn, timerBtn, rawBtn, flip}) left.addView(b, weighted(-1, 0, 1));
        root.addView(left, new LinearLayout.LayoutParams(dp(96), -1));

        LinearLayout middle = new LinearLayout(this);
        middle.setOrientation(LinearLayout.VERTICAL);
        middle.setBackgroundColor(Color.BLACK);
        FrameLayout box = new FrameLayout(this);
        texture = new TextureView(this);
        texture.setSurfaceTextureListener(this);
        overlay = new Overlay();
        overlay.setOnTouchListener((v, e) -> {
            if (e.getAction() == MotionEvent.ACTION_UP) tapFocus(e.getX(), e.getY(), v.getWidth(), v.getHeight());
            return true;
        });
        box.addView(texture, new FrameLayout.LayoutParams(-1, -1, Gravity.CENTER));
        box.addView(overlay, new FrameLayout.LayoutParams(-1, -1, Gravity.CENTER));
        box.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
            int h = Math.min(b - t, (r - l) * 3 / 4), w = h * 4 / 3;
            if (h > 0 && texture.getLayoutParams().width != w) v.post(() -> {
                texture.setLayoutParams(new FrameLayout.LayoutParams(w, h, Gravity.CENTER));
                overlay.setLayoutParams(new FrameLayout.LayoutParams(w, h, Gravity.CENTER));
            });
        });
        middle.addView(box, new LinearLayout.LayoutParams(-1, 0, 1));
        lcd = new Lcd();
        middle.addView(lcd, new LinearLayout.LayoutParams(-1, dp(46)));
        root.addView(middle, new LinearLayout.LayoutParams(0, -1, 1));

        LinearLayout right = column();
        for (int i = 0; i < TABS.length; i++) {
            final int n = i;
            tabs[i] = button(TABS[i], v -> { tab = n; showTab(); });
        }
        for (int i = 0; i < TABS.length; i += 2) {
            LinearLayout r = new LinearLayout(this);
            r.addView(tabs[i], weighted(0, -1, 1));
            r.addView(tabs[i + 1], weighted(0, -1, 1));
            right.addView(r, new LinearLayout.LayoutParams(-1, 0, 1));
        }
        value = new TextView(this);
        value.setTextColor(0xFFFFB300);
        value.setTextSize(13);
        value.setGravity(Gravity.CENTER);
        value.setSingleLine(true);
        right.addView(value, new LinearLayout.LayoutParams(-1, -2));
        LinearLayout wheel = new LinearLayout(this);
        bar = new Dial();
        autoBtn = button("A", v -> reset());
        wheel.addView(bar, weighted(0, dp(40), 1));
        wheel.addView(autoBtn, weighted(dp(34), dp(40), 0));
        right.addView(wheel, new LinearLayout.LayoutParams(-1, -2));
        shutter = button("", v -> shoot());
        shutter.setBackground(new android.graphics.drawable.LayerDrawable(new android.graphics.drawable.Drawable[]{
                shape(0xFF9EA3A8, 0xFF5A5E63, dp(60), dp(3)), new android.graphics.drawable.InsetDrawable(shape(0xFFE9ECEF, 0xFFB0B4B8, dp(60), dp(2)), dp(9))}));
        right.addView(shutter, weighted(dp(76), dp(76), 0));
        thumb = new ImageView(this);
        thumb.setScaleType(ImageView.ScaleType.CENTER_CROP);
        thumb.setBackground(shape(0xFF26282B, 0xFF4A4D52, dp(4), dp(1)));
        thumb.setContentDescription("Shevatcha photo");
        thumb.setOnClickListener(v -> {
            if (lastUri == null) return;
            try {
                startActivity(new android.content.Intent(android.content.Intent.ACTION_VIEW)
                        .setDataAndType(lastUri, "image/jpeg").addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION));
            } catch (Exception e) { toast("Gallery ughda"); }
        });
        right.addView(thumb, weighted(dp(58), dp(40), 0));
        root.addView(right, new LinearLayout.LayoutParams(dp(150), -1));
        setContentView(root);
    }

    @Override public void onWindowFocusChanged(boolean focused) {
        super.onWindowFocusChanged(focused);
        if (focused) getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_FULLSCREEN);
    }

    @Override public boolean onKeyDown(int key, KeyEvent e) {
        if (key == KeyEvent.KEYCODE_VOLUME_DOWN || key == KeyEvent.KEYCODE_VOLUME_UP) {
            if (e.getRepeatCount() == 0) shoot();
            return true;
        }
        return super.onKeyDown(key, e);
    }

    // Sensor frames are landscape; turn them upright for a landscape screen.
    void transform() {
        if (previewSize == null || texture.getWidth() == 0) return;
        float w = texture.getWidth(), h = texture.getHeight(), cx = w / 2, cy = h / 2;
        int turn = getWindowManager().getDefaultDisplay().getRotation();
        Matrix m = new Matrix();
        if (turn == Surface.ROTATION_90 || turn == Surface.ROTATION_270) {
            RectF view = new RectF(0, 0, w, h), buf = new RectF(0, 0, previewSize.getHeight(), previewSize.getWidth());
            buf.offset(cx - buf.centerX(), cy - buf.centerY());
            m.setRectToRect(view, buf, Matrix.ScaleToFit.FILL);
            float scale = Math.max(h / previewSize.getHeight(), w / previewSize.getWidth());
            m.postScale(scale, scale, cx, cy);
            m.postRotate(90 * (turn - 2), cx, cy);
        }
        texture.setTransform(m);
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
        for (int i = 0; i < tabs.length; i++) {
            tabs[i].setTextColor(i == tab ? 0xFF111111 : Color.WHITE);
            tabs[i].setBackground(shape(i == tab ? 0xFFFFB300 : 0xFF26282B, 0xFF4A4D52, dp(8), dp(1)));
        }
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
        bar.set(Math.max(max, 0), pos);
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
        if ((tab == ISO || tab == SS) && !canManual()) s = "Manual nahi";
        else if (tab == ISO) s = manual ? "ISO " + iso : "ISO Auto";
        else if (tab == SS) s = manual ? "Shutter " + speed(exposure) : "Shutter Auto";
        else if (tab == EV) s = manual ? "M: EV band" : "EV " + evText(ev);
        else if (tab == FOCUS) s = minFocus() == 0 ? "Fixed focus" : manualFocus ? "MF " + focusText(focusDist) : "Auto focus";
        else if (tab == WB) s = "WB " + WB_NAMES[wb];
        else s = String.format(Locale.US, "Zoom %.1fx", zoom);
        value.setText(s);
        status();
    }

    void status() {
        if (info == null) return;
        lcd.invalidate();
        modeDial.invalidate();
    }

    // ---------- camera ----------
    @Override protected void onResume() { super.onResume(); if (texture.isAvailable()) open(); }
    @Override protected void onPause() { ui.removeCallbacksAndMessages(null); busy = false; close(); super.onPause(); }
    public void onSurfaceTextureAvailable(SurfaceTexture s, int w, int h) { open(); }
    public void onSurfaceTextureSizeChanged(SurfaceTexture s, int w, int h) { transform(); }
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
            previewSize = small;
            transform();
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
        float sx = flipped ? 1 - u : u, sy = flipped ? 1 - v : v;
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
            sound.play(android.media.MediaActionSound.SHUTTER_CLICK);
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
        if (ext.equals("jpg")) {
            Bitmap small = getContentResolver().loadThumbnail(uri, new Size(240, 180), null);
            ui.post(() -> { lastUri = uri; thumb.setImageBitmap(small); });
        }
    }

    // ---------- control wheel ----------
    class Dial extends View {
        final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        int max, pos;
        float lastX, carry;

        Dial() { super(MainActivity.this); }

        void set(int m, int v) { max = m; pos = Math.max(0, Math.min(m, v)); invalidate(); }

        @Override public boolean onTouchEvent(MotionEvent e) {
            if (e.getAction() == MotionEvent.ACTION_DOWN) {
                lastX = e.getX(); carry = 0;
                getParent().requestDisallowInterceptTouchEvent(true);
            } else if (e.getAction() == MotionEvent.ACTION_MOVE && max > 0) {
                carry += e.getX() - lastX;
                lastX = e.getX();
                float step = max > 30 ? dp(3) : dp(14);
                int n = (int) (carry / step);
                int next = Math.max(0, Math.min(max, pos + n));
                carry -= n * step;
                if (next != pos) {
                    pos = next;
                    performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                    change(pos);
                    invalidate();
                }
            }
            return true;
        }

        @Override protected void onDraw(Canvas c) {
            float w = getWidth(), h = getHeight();
            p.setStyle(Paint.Style.FILL);
            p.setShader(new LinearGradient(0, 0, w, 0, new int[]{0xFF111111, 0xFF6B6F75, 0xFF111111}, null, Shader.TileMode.CLAMP));
            c.drawRoundRect(0, 0, w, h, dp(6), dp(6), p);
            p.setShader(null);
            p.setColor(max > 0 ? 0xCCFFFFFF : 0x44FFFFFF);
            p.setStrokeWidth(dp(2));
            float gap = dp(9), shift = (pos * gap / 2) % gap;
            for (float x = shift; x < w; x += gap) c.drawLine(x, h * .2f, x, h * .8f, p);
        }
    }

    class ModeDial extends View {
        final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);

        ModeDial() { super(MainActivity.this); setContentDescription("Mode dial"); }

        @Override protected void onDraw(Canvas c) {
            float cx = getWidth() / 2f, cy = getHeight() / 2f, r = Math.min(cx, cy) - dp(3);
            p.setStyle(Paint.Style.FILL);
            p.setColor(0xFF2E3135);
            c.drawCircle(cx, cy, r, p);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(dp(4));
            p.setPathEffect(new DashPathEffect(new float[]{dp(3), dp(3)}, 0));
            p.setColor(0xFF8A8F95);
            c.drawCircle(cx, cy, r, p);
            p.setPathEffect(null);
            p.setStyle(Paint.Style.FILL);
            p.setTextAlign(Paint.Align.CENTER);
            p.setTypeface(Typeface.DEFAULT_BOLD);
            p.setColor(manual ? 0xFFFFB300 : 0xFF4CD964);
            p.setTextSize(manual ? dp(30) : dp(18));
            c.drawText(manual ? "M" : "AUTO", cx, cy - (p.ascent() + p.descent()) / 2, p);
        }
    }

    // ---------- bottom LCD with exposure meter ----------
    class Lcd extends View {
        final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);

        Lcd() { super(MainActivity.this); }

        @Override protected void onDraw(Canvas c) {
            float w = getWidth(), h = getHeight(), y = h / 2 + dp(6);
            c.drawColor(Color.BLACK);
            if (info == null) return;
            float[] ap = info.get(CameraCharacteristics.LENS_INFO_AVAILABLE_APERTURES);
            p.setTypeface(Typeface.create(Typeface.MONOSPACE, Typeface.BOLD));
            p.setColor(0xFF7CFC7C);
            p.setTextSize(dp(17));
            p.setTextAlign(Paint.Align.LEFT);
            c.drawText(speed(manual ? exposure : lastExposure), dp(10), y, p);
            if (ap != null && ap.length > 0) c.drawText("F" + ap[0], w * .17f, y, p);
            p.setTextAlign(Paint.Align.RIGHT);
            c.drawText("ISO " + (manual ? iso : lastIso), w - dp(10), y, p);
            p.setTextSize(dp(11));
            c.drawText((manualFocus ? "MF" : "AF") + "  " + (rawOn ? "RAW" : "JPG"), w * .8f, y, p);
            float mid = w * .47f, unit = w * .035f;
            p.setTextAlign(Paint.Align.CENTER);
            p.setStrokeWidth(dp(2));
            for (int i = -9; i <= 9; i++) {
                float x = mid + i * unit / 3;
                c.drawLine(x, h * .52f, x, h * (i % 3 == 0 ? .72f : .63f), p);
                if (i % 3 == 0) c.drawText(i == 0 ? "0" : String.format(Locale.US, "%+d", i / 3), x, h * .4f, p);
            }
            float x = mid + Math.max(-3, Math.min(3, meterStops)) * unit;
            p.setColor(0xFFFFB300);
            c.drawRect(x - dp(2), h * .76f, x + dp(2), h * .95f, p);
        }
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
            if (small == null) small = Bitmap.createBitmap(80, 60, Bitmap.Config.ARGB_8888);
            texture.getBitmap(small);
            Arrays.fill(bins, 0);
            long sum = 0;
            for (int y = 0; y < 60; y++)
                for (int x = 0; x < 80; x++) {
                    int c = small.getPixel(x, y);
                    int light = (Color.red(c) * 3 + Color.green(c) * 6 + Color.blue(c)) / 10;
                    sum += light;
                    bins[light / 4]++;
                }
            // Rough meter: how many stops the picture is above or below mid grey.
            meterStops = (float) (2.2 * Math.log(Math.max(1, sum / 4800.0) / 118) / Math.log(2));
            lcd.invalidate();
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
            p.setColor(0xAAE53935);
            for (int i = -2; i <= 2; i++)
                for (int j = -1; j <= 1; j++) {
                    if (Math.abs(i) == 2 && j != 0) continue;
                    float ax = w / 2f + i * w * .13f, ay = h / 2f + j * h * .17f;
                    c.drawRect(ax - dp(7), ay - dp(7), ax + dp(7), ay + dp(7), p);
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
