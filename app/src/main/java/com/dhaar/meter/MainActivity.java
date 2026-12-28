package com.dhaar.meter;

import android.app.Activity;
import android.content.Intent;
import android.content.IntentFilter;
import android.media.AudioManager;
import android.media.ToneGenerator;
import android.os.BatteryManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.Vibrator;
import android.view.WindowManager;

public class MainActivity extends Activity {
    private final Handler handler = new Handler(Looper.getMainLooper());
    private CoreView view;
    private ToneGenerator tone;
    private boolean rang;

    private final Runnable tick = new Runnable() {
        @Override public void run() {
            update();
            handler.postDelayed(this, 1000);
        }
    };

    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        view = new CoreView(this);
        getWindow().setStatusBarColor(0xFF050816);
        getWindow().setNavigationBarColor(0xFF050816);
        setContentView(view);
        tone = new ToneGenerator(AudioManager.STREAM_ALARM, 100);
    }

    private void update() {
        Intent b = registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
        if (b == null) return;
        int pct = b.getIntExtra(BatteryManager.EXTRA_LEVEL, 0) * 100
                / Math.max(1, b.getIntExtra(BatteryManager.EXTRA_SCALE, 100));
        boolean plugged = b.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0;
        double volts = b.getIntExtra(BatteryManager.EXTRA_VOLTAGE, 0) / 1000.0;
        double temp = b.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) / 10.0;

        BatteryManager bm = (BatteryManager) getSystemService(BATTERY_SERVICE);
        long raw = bm.getLongProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW);
        boolean known = raw != Long.MIN_VALUE && raw != 0;
        // Most phones report microamps, some report milliamps
        double amps = Math.abs(raw) < 20000 ? Math.abs(raw) / 1000.0 : Math.abs(raw) / 1000000.0;

        String eta = plugged ? "" : "चार्जर लावा आणि वेग पाहा";
        if (plugged && Build.VERSION.SDK_INT >= 28) {
            long ms = bm.computeChargeTimeRemaining();
            if (ms > 0) eta = "फुल व्हायला " + (ms / 60000) + " मिनिटे";
        }
        view.set(plugged, pct, known, volts, amps, temp, eta);

        if (plugged && view.alarm && pct >= 80) {
            if (!rang) {
                rang = true;
                tone.startTone(ToneGenerator.TONE_CDMA_ALERT_CALL_GUARD, 3000);
                ((Vibrator) getSystemService(VIBRATOR_SERVICE)).vibrate(1000);
            }
        } else {
            rang = false;
        }
    }

    @Override protected void onResume() {
        super.onResume();
        handler.post(tick);
    }

    @Override protected void onPause() {
        super.onPause();
        handler.removeCallbacks(tick);
    }

    @Override protected void onDestroy() {
        super.onDestroy();
        tone.release();
    }
}
