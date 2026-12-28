package com.dhaar.meter;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.os.SystemClock;
import android.view.MotionEvent;
import android.view.View;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/** Whole screen, drawn on a 360 x 720 grid and scaled to fit. */
public class CoreView extends View {
    private static final int BG = 0xFF050816, VIOLET = 0xFF8B5CFF,
            LIME = 0xFF7CFFB2, AMBER = 0xFFFFB020, WHITE = 0xFFEAF6FF, DIM = 0xFF7D8BB0;

    private static final int[] THEMES = {0xFF22E4FF, 0xFFFF4FD8, 0xFFFFD23F};
    private static final String[] THEME_NAMES = {"निळा", "गुलाबी", "सोनेरी"};
    private final SharedPreferences prefs;
    private int tab, theme;
    int target;
    boolean heat, vibrate;
    private String health = "--", tech = "--", cycles = "--";
    private boolean charging;
    private long start, samples;
    private int startPct, lastPct;
    private double peak, sum;

    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path hex = new Path(), path = new Path();
    private final float[] history = new float[60];
    private float scale = 1, dx, dy;

    private boolean plugged;
    private int pct;
    private double power, volts, amps, temp;
    private boolean known;
    private String eta = "";

    public CoreView(Context c) {
        super(c);
        prefs = c.getSharedPreferences("watt", Context.MODE_PRIVATE);
        theme = prefs.getInt("theme", 0);
        target = prefs.getInt("target", 80);
        heat = prefs.getBoolean("heat", true);
        vibrate = prefs.getBoolean("vibrate", true);
        for (int i = 0; i < 6; i++) {
            double a = Math.PI / 3 * i - Math.PI / 2;
            float x = 180 + (float) Math.cos(a) * 128, y = 225 + (float) Math.sin(a) * 128;
            if (i == 0) hex.moveTo(x, y); else hex.lineTo(x, y);
        }
        hex.close();
    }

    void set(boolean plugged, int pct, boolean known, double volts, double amps, double temp, String eta) {
        this.plugged = plugged;
        this.pct = pct;
        this.known = known;
        this.volts = volts;
        this.amps = amps;
        this.temp = temp;
        this.eta = eta;
        power = known ? volts * amps : 0;
        System.arraycopy(history, 1, history, 0, history.length - 1);
        history[history.length - 1] = (float) power;
        session();
        invalidate();
    }

    void details(String health, String tech, String cycles) {
        this.health = health;
        this.tech = tech;
        this.cycles = cycles;
    }

    private void session() {
        if (plugged) {
            if (!charging) {
                charging = true;
                start = System.currentTimeMillis();
                startPct = pct;
                peak = 0;
                sum = 0;
                samples = 0;
            }
            lastPct = pct;
            if (known) {
                peak = Math.max(peak, power);
                sum += power;
                samples++;
            }
        } else if (charging) {
            charging = false;
            String line = new SimpleDateFormat("d MMM HH:mm", Locale.US).format(new Date(start))
                    + "  ·  " + startPct + "→" + lastPct + "%  ·  " + String.format("%.0f W", peak);
            String[] old = prefs.getString("history", "").split("\n");
            for (int i = 0; i < Math.min(4, old.length); i++) {
                if (!old[i].isEmpty()) line += "\n" + old[i];
            }
            prefs.edit().putString("history", line).apply();
        }
    }

    private void row(Canvas c, float y, String name, String value) {
        text(c, name, 32, y, 14, DIM, Paint.Align.LEFT, false);
        text(c, value, 328, y, 16, WHITE, Paint.Align.RIGHT, true);
    }

    private void stats(Canvas c, int main) {
        card(c, 16, 84, 344, 302);
        text(c, "या वेळचे चार्जिंग", 32, 112, 14, main, Paint.Align.LEFT, true);
        long mins = charging ? (System.currentTimeMillis() - start) / 60000 : 0;
        row(c, 146, "वेळ", charging ? mins + " मि" : "--");
        row(c, 176, "वाढलेली बॅटरी", charging ? (lastPct - startPct) + "%" : "--");
        row(c, 206, "कमाल पॉवर", charging ? String.format("%.1f W", peak) : "--");
        row(c, 236, "सरासरी पॉवर", charging && samples > 0 ? String.format("%.1f W", sum / samples) : "--");
        text(c, "ॲप उघडल्यापासून मोजले", 32, 280, 11, DIM, Paint.Align.LEFT, false);

        card(c, 16, 316, 344, 438);
        row(c, 350, "बॅटरी स्थिती", health);
        row(c, 382, "प्रकार", tech);
        row(c, 414, "चार्ज सायकल", cycles);

        card(c, 16, 452, 344, 628);
        text(c, "मागील चार्जिंग", 32, 480, 14, main, Paint.Align.LEFT, true);
        String log = prefs.getString("history", "");
        if (log.isEmpty()) log = "अजून नोंद नाही";
        String[] lines = log.split("\n");
        for (int i = 0; i < lines.length; i++) {
            text(c, lines[i], 32, 510 + i * 25, 13, WHITE, Paint.Align.LEFT, false);
        }
    }

    private void settings(Canvas c, int main) {
        String[] names = {"अलार्म (बॅटरी %)", "गरम बॅटरी इशारा", "व्हायब्रेशन", "रंग", "नोंदी पुसा"};
        String[] values = {target == 0 ? "बंद" : target + "%", heat ? "चालू" : "बंद",
                vibrate ? "चालू" : "बंद", THEME_NAMES[theme], "✕"};
        for (int i = 0; i < names.length; i++) {
            float t = 92 + i * 72;
            card(c, 16, t, 344, t + 60);
            text(c, names[i], 32, t + 36, 16, WHITE, Paint.Align.LEFT, false);
            text(c, values[i], 328, t + 36, 18, main, Paint.Align.RIGHT, true);
        }
        text(c, "बदलण्यासाठी tap करा", 180, 474, 12, DIM, Paint.Align.CENTER, false);
    }

    private void tabs(Canvas c, int main) {
        String[] names = {"LIVE", "आकडे", "सेटिंग"};
        for (int i = 0; i < 3; i++) {
            float l = 16 + i * 112;
            card(c, l, 642, l + 104, 696);
            text(c, names[i], l + 52, 675, 15, i == tab ? main : DIM, Paint.Align.CENTER, true);
        }
    }

    private void text(Canvas c, String s, float x, float y, float size, int color, Paint.Align align, boolean bold) {
        p.setStyle(Paint.Style.FILL);
        p.setColor(color);
        p.setTextSize(size);
        p.setTextAlign(align);
        p.setTypeface(Typeface.create("sans-serif-light", bold ? Typeface.BOLD : Typeface.NORMAL));
        c.drawText(s, x, y, p);
    }

    private void glow(Canvas c, Path shape, int color) {
        p.setStyle(Paint.Style.STROKE);
        int[] widths = {16, 9, 2}, alphas = {25, 60, 255};
        for (int i = 0; i < 3; i++) {
            p.setStrokeWidth(widths[i]);
            p.setColor(color);
            p.setAlpha(alphas[i]);
            c.drawPath(shape, p);
        }
        p.setAlpha(255);
    }

    private void card(Canvas c, float l, float t, float r, float b) {
        RectF box = new RectF(l, t, r, b);
        p.setStyle(Paint.Style.FILL);
        p.setColor(0xFF0D1430);
        c.drawRoundRect(box, 14, 14, p);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(1);
        p.setColor(0x5522E4FF);
        c.drawRoundRect(box, 14, 14, p);
    }

    @Override protected void onDraw(Canvas c) {
        long now = SystemClock.uptimeMillis();
        c.drawColor(BG);
        scale = Math.min(getWidth() / 360f, getHeight() / 720f);
        dx = (getWidth() - 360 * scale) / 2;
        dy = (getHeight() - 720 * scale) / 2;
        c.translate(dx, dy);
        c.scale(scale, scale);

        int main = temp >= 43 ? AMBER : plugged ? LIME : THEMES[theme];

        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(1);
        p.setColor(0x14FFFFFF);
        for (int x = 0; x <= 360; x += 30) c.drawLine(x, 0, x, 720, p);
        for (int y = 0; y <= 720; y += 30) c.drawLine(0, y, 360, y, p);

        p.setLetterSpacing(0.3f);
        text(c, "WATT METER", 180, 38, 20, WHITE, Paint.Align.CENTER, true);
        p.setLetterSpacing(0);
        tabs(c, main);
        if (tab != 0) {
            if (tab == 1) stats(c, main); else settings(c, main);
            postInvalidateDelayed(500);
            return;
        }
        text(c, temp >= 43 ? "● बॅटरी गरम आहे" : plugged ? "● चार्ज होत आहे" : "● बॅटरीवर", 180, 64, 13, main,
                Paint.Align.CENTER, false);

        // liquid level inside the hexagon
        c.save();
        c.clipPath(hex);
        float level = 353 - 256 * pct / 100f;
        for (int layer = 0; layer < 2; layer++) {
            path.reset();
            path.moveTo(40, 370);
            for (int x = 40; x <= 320; x += 4) {
                path.lineTo(x, level + (float) Math.sin(x / 28.0 + now / (layer == 0 ? 450.0 : -650.0)) * 6);
            }
            path.lineTo(320, 370);
            path.close();
            p.setStyle(Paint.Style.FILL);
            p.setShader(new LinearGradient(0, level, 0, 353, main & 0x66FFFFFF, VIOLET & 0x44FFFFFF, Shader.TileMode.CLAMP));
            c.drawPath(path, p);
            p.setShader(null);
        }
        c.restore();
        glow(c, hex, main);

        // orbiting sparks, faster while charging
        p.setStyle(Paint.Style.FILL);
        for (int i = 0; i < 18; i++) {
            double a = now / (plugged ? 900.0 : 2800.0) + i * Math.PI / 9;
            p.setColor(i % 2 == 0 ? main : VIOLET);
            c.drawCircle(180 + (float) Math.cos(a) * 148, 225 + (float) Math.sin(a) * 148, i % 3 == 0 ? 3 : 1.5f, p);
        }

        text(c, known ? String.format("%.1f", power) : "--", 180, 232, 72, WHITE, Paint.Align.CENTER, false);
        text(c, plugged ? "WATT · चार्जिंग" : "WATT · वापर", 180, 262, 14, main, Paint.Align.CENTER, true);
        text(c, pct + "%", 180, 312, 30, WHITE, Paint.Align.CENTER, true);

        String[] names = {"व्होल्टेज", "करंट", "तापमान"};
        String[] values = {String.format("%.2f V", volts), known ? String.format("%.2f A", amps) : "--",
                String.format("%.1f°C", temp)};
        for (int i = 0; i < 3; i++) {
            float l = 16 + i * 112;
            card(c, l, 392, l + 104, 462);
            text(c, names[i], l + 52, 416, 12, DIM, Paint.Align.CENTER, false);
            text(c, values[i], l + 52, 446, 20, WHITE, Paint.Align.CENTER, true);
        }

        card(c, 16, 476, 344, 602);
        float max = 5;
        for (float v : history) max = Math.max(max, v);
        text(c, "LIVE POWER · ६० सेकंद", 30, 498, 11, DIM, Paint.Align.LEFT, true);
        text(c, String.format("कमाल %.0f W", max), 330, 498, 11, DIM, Paint.Align.RIGHT, false);
        path.reset();
        for (int i = 0; i < history.length; i++) {
            float x = 30 + i * 300f / (history.length - 1), y = 590 - history[i] / max * 80;
            if (i == 0) path.moveTo(x, y); else path.lineTo(x, y);
        }
        glow(c, path, main);

        text(c, eta, 180, 628, 14, WHITE, Paint.Align.CENTER, false);

        postInvalidateDelayed(33);
    }

    @Override public boolean onTouchEvent(MotionEvent e) {
        if (e.getAction() != MotionEvent.ACTION_UP) return true;
        float x = (e.getX() - dx) / scale, y = (e.getY() - dy) / scale;
        if (y >= 642 && y <= 696) {
            tab = Math.max(0, Math.min(2, (int) ((x - 16) / 112)));
        } else if (tab == 2 && y >= 92 && y < 452) {
            int i = (int) ((y - 92) / 72);
            if (i == 0) target = target == 0 ? 80 : target == 80 ? 90 : target == 90 ? 100 : 0;
            else if (i == 1) heat = !heat;
            else if (i == 2) vibrate = !vibrate;
            else if (i == 3) theme = (theme + 1) % THEMES.length;
            else prefs.edit().remove("history").apply();
            prefs.edit().putInt("target", target).putBoolean("heat", heat)
                    .putBoolean("vibrate", vibrate).putInt("theme", theme).apply();
        }
        invalidate();
        return true;
    }
}
