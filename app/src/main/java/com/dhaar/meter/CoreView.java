package com.dhaar.meter;

import android.content.Context;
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

/** Whole screen, drawn on a 360 x 720 grid and scaled to fit. */
public class CoreView extends View {
    private static final int BG = 0xFF050816, CYAN = 0xFF22E4FF, VIOLET = 0xFF8B5CFF,
            LIME = 0xFF7CFFB2, AMBER = 0xFFFFB020, WHITE = 0xFFEAF6FF, DIM = 0xFF7D8BB0;

    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path hex = new Path(), path = new Path();
    private final float[] history = new float[60];
    private float scale = 1, dx, dy;

    private boolean plugged;
    private int pct;
    private double power, volts, amps, temp;
    private boolean known;
    private String eta = "";
    boolean alarm = true;

    public CoreView(Context c) {
        super(c);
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
        invalidate();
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

        int main = temp >= 43 ? AMBER : plugged ? LIME : CYAN;

        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(1);
        p.setColor(0x14FFFFFF);
        for (int x = 0; x <= 360; x += 30) c.drawLine(x, 0, x, 720, p);
        for (int y = 0; y <= 720; y += 30) c.drawLine(0, y, 360, y, p);

        p.setLetterSpacing(0.3f);
        text(c, "WATT METER", 180, 38, 20, WHITE, Paint.Align.CENTER, true);
        p.setLetterSpacing(0);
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

        card(c, 16, 642, 344, 696);
        text(c, "80% अलार्म", 36, 675, 16, WHITE, Paint.Align.LEFT, true);
        p.setStyle(Paint.Style.FILL);
        p.setColor(alarm ? CYAN : 0xFF2A335A);
        c.drawRoundRect(new RectF(272, 655, 328, 683), 14, 14, p);
        p.setColor(BG);
        c.drawCircle(alarm ? 314 : 286, 669, 11, p);

        postInvalidateDelayed(33);
    }

    @Override public boolean onTouchEvent(MotionEvent e) {
        float y = (e.getY() - dy) / scale;
        if (y < 642 || y > 696) return false;
        if (e.getAction() == MotionEvent.ACTION_UP) {
            alarm = !alarm;
            invalidate();
        }
        return true;
    }
}
