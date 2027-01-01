package com.edward.pcremote;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.os.Handler;
import android.os.Looper;
import android.view.MotionEvent;
import android.view.View;

/** Hand-drawn remote buttons (round keys, the circular d-pad and the volume/channel rockers) with crisp vector icons. */
final class TvViews {
    private TvViews() {}

    /** Theme colours for the remote, picked from the app's light / night palette. */
    static int body() { return Ui.night ? 0xFF0F0F12 : 0xFFFFFFFF; }
    static int key() { return Ui.night ? 0xFF1E1E23 : 0xFFEEF2F8; }
    static int keyDown() { return Ui.night ? 0xFF33333B : 0xFFD5DFEE; }
    static int ring() { return Ui.night ? 0xFF17171B : 0xFFE6ECF5; }
    static int icon() { return Ui.night ? 0xFFE8E8EE : 0xFF1E293B; }

    interface Fire { void fire(String key); }

    /** Press handling shared by all keys: haptic tick, optional repeat while held. */
    static final class Presser {
        private final Handler h = new Handler(Looper.getMainLooper());
        private Runnable rep;

        void down(View v, Fire f, String k, boolean repeat) {
            Ui.haptic(v);
            f.fire(k);
            if (!repeat) return;
            rep = new Runnable() { @Override public void run() { f.fire(k); h.postDelayed(this, 130); } };
            h.postDelayed(rep, 420);
        }

        void up() { if (rep != null) h.removeCallbacks(rep); rep = null; }
    }

    // ------------------------------------------------------------------ icons

    static void drawIcon(Canvas c, String name, float cx, float cy, float s, Paint p) {
        // s = icon box size; draw in a 24-unit grid scaled to s
        float u = s / 24f;
        float l = cx - 12 * u, t = cy - 12 * u;
        Path path = new Path();
        Paint.Style keep = p.getStyle();
        p.setStyle(Paint.Style.STROKE);
        switch (name) {
            case "power":
                c.drawArc(new RectF(l + 5 * u, t + 5.5f * u, l + 19 * u, t + 19.5f * u), -60, 300, false, p);
                c.drawLine(cx, t + 3 * u, cx, t + 11 * u, p);
                break;
            case "home":
                path.moveTo(l + 4 * u, t + 11 * u); path.lineTo(cx, t + 4 * u); path.lineTo(l + 20 * u, t + 11 * u);
                path.moveTo(l + 6.5f * u, t + 9.5f * u); path.lineTo(l + 6.5f * u, t + 20 * u); path.lineTo(l + 17.5f * u, t + 20 * u); path.lineTo(l + 17.5f * u, t + 9.5f * u);
                c.drawPath(path, p);
                break;
            case "back":
                path.moveTo(l + 9 * u, t + 5 * u); path.lineTo(l + 4 * u, t + 10 * u); path.lineTo(l + 9 * u, t + 15 * u);
                path.moveTo(l + 4 * u, t + 10 * u); path.lineTo(l + 14 * u, t + 10 * u);
                path.cubicTo(l + 22 * u, t + 10 * u, l + 22 * u, t + 20 * u, l + 14 * u, t + 20 * u);
                path.lineTo(l + 10 * u, t + 20 * u);
                c.drawPath(path, p);
                break;
            case "menu":
                for (int i = 0; i < 3; i++) c.drawLine(l + 5 * u, t + (7 + 5 * i) * u, l + 19 * u, t + (7 + 5 * i) * u, p);
                break;
            case "exit":
                c.drawLine(l + 7 * u, t + 7 * u, l + 17 * u, t + 17 * u, p);
                c.drawLine(l + 17 * u, t + 7 * u, l + 7 * u, t + 17 * u, p);
                break;
            case "input":
                c.drawRoundRect(new RectF(l + 3 * u, t + 5 * u, l + 21 * u, t + 17 * u), 2 * u, 2 * u, p);
                c.drawLine(l + 8 * u, t + 20.5f * u, l + 16 * u, t + 20.5f * u, p);
                path.moveTo(l + 8 * u, t + 11 * u); path.lineTo(l + 15 * u, t + 11 * u);
                path.moveTo(l + 12 * u, t + 8 * u); path.lineTo(l + 15 * u, t + 11 * u); path.lineTo(l + 12 * u, t + 14 * u);
                c.drawPath(path, p);
                break;
            case "keyboard":
                c.drawRoundRect(new RectF(l + 2 * u, t + 6 * u, l + 22 * u, t + 18 * u), 2.5f * u, 2.5f * u, p);
                p.setStyle(Paint.Style.FILL);
                for (int i = 0; i < 5; i++) {
                    c.drawCircle(l + (6 + 3 * i) * u, t + 9.8f * u, 0.9f * u, p);
                    if (i < 4) c.drawCircle(l + (7.5f + 3 * i) * u, t + 12.6f * u, 0.9f * u, p);
                }
                p.setStyle(Paint.Style.STROKE);
                c.drawLine(l + 8 * u, t + 15.4f * u, l + 16 * u, t + 15.4f * u, p);
                break;
            case "apps":
                for (int i = 0; i < 2; i++) for (int j = 0; j < 2; j++)
                    c.drawRoundRect(new RectF(l + (4 + 9 * i) * u, t + (4 + 9 * j) * u, l + (11 + 9 * i) * u, t + (11 + 9 * j) * u), 2 * u, 2 * u, p);
                break;
            case "mute":
                path.moveTo(l + 3 * u, t + 9 * u); path.lineTo(l + 7 * u, t + 9 * u); path.lineTo(l + 12 * u, t + 4.5f * u);
                path.lineTo(l + 12 * u, t + 19.5f * u); path.lineTo(l + 7 * u, t + 15 * u); path.lineTo(l + 3 * u, t + 15 * u); path.close();
                c.drawPath(path, p);
                c.drawLine(l + 15.5f * u, t + 9 * u, l + 21 * u, t + 15 * u, p);
                c.drawLine(l + 21 * u, t + 9 * u, l + 15.5f * u, t + 15 * u, p);
                break;
            case "info":
                c.drawCircle(cx, cy, 9 * u, p);
                c.drawLine(cx, t + 11 * u, cx, t + 17 * u, p);
                p.setStyle(Paint.Style.FILL);
                c.drawCircle(cx, t + 7.6f * u, 1.2f * u, p);
                break;
            case "play":
                p.setStyle(Paint.Style.FILL);
                path.moveTo(l + 8 * u, t + 5 * u); path.lineTo(l + 19 * u, cy); path.lineTo(l + 8 * u, t + 19 * u); path.close();
                c.drawPath(path, p);
                break;
            case "pause":
                p.setStyle(Paint.Style.FILL);
                c.drawRoundRect(new RectF(l + 6 * u, t + 5 * u, l + 10 * u, t + 19 * u), u, u, p);
                c.drawRoundRect(new RectF(l + 14 * u, t + 5 * u, l + 18 * u, t + 19 * u), u, u, p);
                break;
            case "stop":
                p.setStyle(Paint.Style.FILL);
                c.drawRoundRect(new RectF(l + 6 * u, t + 6 * u, l + 18 * u, t + 18 * u), 2 * u, 2 * u, p);
                break;
            case "rew":
            case "ff":
                p.setStyle(Paint.Style.FILL);
                boolean ff = name.equals("ff");
                for (int i = 0; i < 2; i++) {
                    float x0 = l + (ff ? 3 + 9 * i : 21 - 9 * i) * u, x1 = x0 + (ff ? 9 : -9) * u;
                    path.moveTo(x0, t + 6 * u); path.lineTo(x1, cy); path.lineTo(x0, t + 18 * u); path.close();
                }
                c.drawPath(path, p);
                break;
            case "up": case "down": case "left": case "right":
                float r = 4.5f * u;
                if (name.equals("up")) { path.moveTo(cx - r * 1.4f, cy + r * 0.7f); path.lineTo(cx, cy - r * 0.7f); path.lineTo(cx + r * 1.4f, cy + r * 0.7f); }
                if (name.equals("down")) { path.moveTo(cx - r * 1.4f, cy - r * 0.7f); path.lineTo(cx, cy + r * 0.7f); path.lineTo(cx + r * 1.4f, cy - r * 0.7f); }
                if (name.equals("left")) { path.moveTo(cx + r * 0.7f, cy - r * 1.4f); path.lineTo(cx - r * 0.7f, cy); path.lineTo(cx + r * 0.7f, cy + r * 1.4f); }
                if (name.equals("right")) { path.moveTo(cx - r * 0.7f, cy - r * 1.4f); path.lineTo(cx + r * 0.7f, cy); path.lineTo(cx - r * 0.7f, cy + r * 1.4f); }
                c.drawPath(path, p);
                break;
            case "arrow_back":
                c.drawLine(l + 19.5f * u, cy, l + 5 * u, cy, p);
                path.moveTo(l + 11.5f * u, t + 5.5f * u); path.lineTo(l + 5 * u, cy); path.lineTo(l + 11.5f * u, t + 18.5f * u);
                c.drawPath(path, p);
                break;
            case "numpad": // phone dial pad: 3 x 3 dots and one below
                p.setStyle(Paint.Style.FILL);
                for (int i = 0; i < 3; i++) for (int j = 0; j < 3; j++)
                    c.drawCircle(l + (6 + 6 * i) * u, t + (3.5f + 5.5f * j) * u, 1.75f * u, p);
                c.drawCircle(cx, t + 20 * u, 1.75f * u, p);
                break;
            case "keypad": // number pad: 3 x 3 keys and a wide 0
                p.setStyle(Paint.Style.FILL);
                for (int i = 0; i < 3; i++) for (int j = 0; j < 3; j++)
                    c.drawRoundRect(new RectF(l + (2.5f + 7 * i) * u, t + (1.5f + 5.6f * j) * u, l + (7.5f + 7 * i) * u, t + (5.6f + 5.6f * j) * u), 1.2f * u, 1.2f * u, p);
                c.drawRoundRect(new RectF(l + 2.5f * u, t + 18.3f * u, l + 21.5f * u, t + 22.4f * u), 1.2f * u, 1.2f * u, p);
                break;
            case "kbd": // keyboard: outline, two rows of keys and a space bar
                c.drawRoundRect(new RectF(l + u, t + 5 * u, l + 23 * u, t + 19 * u), 2.6f * u, 2.6f * u, p);
                p.setStyle(Paint.Style.FILL);
                for (int i = 0; i < 6; i++)
                    c.drawRoundRect(new RectF(l + (3.9f + 2.75f * i) * u, t + 7.7f * u, l + (5.9f + 2.75f * i) * u, t + 9.7f * u), 0.5f * u, 0.5f * u, p);
                for (int i = 0; i < 5; i++)
                    c.drawRoundRect(new RectF(l + (5.3f + 2.75f * i) * u, t + 11 * u, l + (7.3f + 2.75f * i) * u, t + 13 * u), 0.5f * u, 0.5f * u, p);
                c.drawRoundRect(new RectF(l + 7 * u, t + 14.6f * u, l + 17 * u, t + 16.4f * u), 0.6f * u, 0.6f * u, p);
                break;
            case "arrows": // four arrow heads, like the arrow keys
                p.setStyle(Paint.Style.FILL);
                path.moveTo(cx, t + 2.5f * u); path.lineTo(cx + 4 * u, t + 7.5f * u); path.lineTo(cx - 4 * u, t + 7.5f * u); path.close();
                path.moveTo(cx, t + 21.5f * u); path.lineTo(cx + 4 * u, t + 16.5f * u); path.lineTo(cx - 4 * u, t + 16.5f * u); path.close();
                path.moveTo(l + 2.5f * u, cy); path.lineTo(l + 7.5f * u, cy - 4 * u); path.lineTo(l + 7.5f * u, cy + 4 * u); path.close();
                path.moveTo(l + 21.5f * u, cy); path.lineTo(l + 16.5f * u, cy - 4 * u); path.lineTo(l + 16.5f * u, cy + 4 * u); path.close();
                c.drawPath(path, p);
                c.drawCircle(cx, cy, 1.8f * u, p);
                break;
            case "enter": // ↵
                path.moveTo(l + 19 * u, t + 5 * u); path.lineTo(l + 19 * u, t + 13.5f * u); path.lineTo(l + 5.5f * u, t + 13.5f * u);
                path.moveTo(l + 9.5f * u, t + 9.5f * u); path.lineTo(l + 5.5f * u, t + 13.5f * u); path.lineTo(l + 9.5f * u, t + 17.5f * u);
                c.drawPath(path, p);
                break;
            case "prev":
                p.setStyle(Paint.Style.FILL);
                c.drawRoundRect(new RectF(l + 4.5f * u, t + 6 * u, l + 7 * u, t + 18 * u), u, u, p);
                path.moveTo(l + 19.5f * u, t + 6 * u); path.lineTo(l + 8.5f * u, cy); path.lineTo(l + 19.5f * u, t + 18 * u); path.close();
                c.drawPath(path, p);
                break;
            case "next":
                p.setStyle(Paint.Style.FILL);
                c.drawRoundRect(new RectF(l + 17 * u, t + 6 * u, l + 19.5f * u, t + 18 * u), u, u, p);
                path.moveTo(l + 4.5f * u, t + 6 * u); path.lineTo(l + 15.5f * u, cy); path.lineTo(l + 4.5f * u, t + 18 * u); path.close();
                c.drawPath(path, p);
                break;
            case "playpause":
                p.setStyle(Paint.Style.FILL);
                path.moveTo(l + 2.5f * u, t + 6 * u); path.lineTo(l + 11.5f * u, cy); path.lineTo(l + 2.5f * u, t + 18 * u); path.close();
                c.drawPath(path, p);
                c.drawRoundRect(new RectF(l + 14 * u, t + 6 * u, l + 16.6f * u, t + 18 * u), u, u, p);
                c.drawRoundRect(new RectF(l + 19 * u, t + 6 * u, l + 21.6f * u, t + 18 * u), u, u, p);
                break;
            case "voldown":
            case "volup":
                path.moveTo(l + 2.5f * u, t + 9.5f * u); path.lineTo(l + 6.5f * u, t + 9.5f * u); path.lineTo(l + 11.5f * u, t + 5 * u);
                path.lineTo(l + 11.5f * u, t + 19 * u); path.lineTo(l + 6.5f * u, t + 14.5f * u); path.lineTo(l + 2.5f * u, t + 14.5f * u); path.close();
                c.drawPath(path, p);
                c.drawLine(l + 15 * u, cy, l + 21.5f * u, cy, p);
                if (name.equals("volup")) c.drawLine(l + 18.25f * u, cy - 3.25f * u, l + 18.25f * u, cy + 3.25f * u, p);
                break;
            case "cc": // subtitles
                c.drawRoundRect(new RectF(l + 2 * u, t + 4.5f * u, l + 22 * u, t + 19.5f * u), 3 * u, 3 * u, p);
                c.drawArc(new RectF(l + 5.5f * u, t + 9 * u, l + 11.5f * u, t + 15 * u), 45, 270, false, p);
                c.drawArc(new RectF(l + 12.5f * u, t + 9 * u, l + 18.5f * u, t + 15 * u), 45, 270, false, p);
                break;
            case "bt":
                path.moveTo(l + 7 * u, t + 7.5f * u); path.lineTo(l + 16.5f * u, t + 16 * u); path.lineTo(cx, t + 20.5f * u);
                path.lineTo(cx, t + 3.5f * u); path.lineTo(l + 16.5f * u, t + 8 * u); path.lineTo(l + 7 * u, t + 16.5f * u);
                c.drawPath(path, p);
                break;
            case "cmd": // ⌘ command key: a square with a loop at each corner
                c.drawLine(l + 6.5f * u, t + 9 * u, l + 17.5f * u, t + 9 * u, p);
                c.drawLine(l + 6.5f * u, t + 15 * u, l + 17.5f * u, t + 15 * u, p);
                c.drawLine(l + 9 * u, t + 6.5f * u, l + 9 * u, t + 17.5f * u, p);
                c.drawLine(l + 15 * u, t + 6.5f * u, l + 15 * u, t + 17.5f * u, p);
                c.drawArc(new RectF(l + 4 * u, t + 4 * u, l + 9 * u, t + 9 * u), 90, 270, false, p);
                c.drawArc(new RectF(l + 15 * u, t + 4 * u, l + 20 * u, t + 9 * u), 180, 270, false, p);
                c.drawArc(new RectF(l + 4 * u, t + 15 * u, l + 9 * u, t + 20 * u), 0, 270, false, p);
                c.drawArc(new RectF(l + 15 * u, t + 15 * u, l + 20 * u, t + 20 * u), -90, 270, false, p);
                break;
            case "cursor": // mouse pointer
                path.moveTo(l + 6 * u, t + 3 * u); path.lineTo(l + 6 * u, t + 19 * u); path.lineTo(l + 10 * u, t + 15 * u);
                path.lineTo(l + 13 * u, t + 21 * u); path.lineTo(l + 15.5f * u, t + 20 * u); path.lineTo(l + 12.5f * u, t + 14 * u);
                path.lineTo(l + 18 * u, t + 14 * u); path.close();
                c.drawPath(path, p);
                break;
            case "lock":
                c.drawRoundRect(new RectF(l + 5 * u, t + 10.5f * u, l + 19 * u, t + 20.5f * u), 2.8f * u, 2.8f * u, p);
                path.moveTo(l + 8 * u, t + 10.5f * u); path.lineTo(l + 8 * u, t + 7.5f * u);
                path.cubicTo(l + 8 * u, t + 2.2f * u, l + 16 * u, t + 2.2f * u, l + 16 * u, t + 7.5f * u);
                path.lineTo(l + 16 * u, t + 10.5f * u);
                c.drawPath(path, p);
                c.drawLine(cx, t + 14.6f * u, cx, t + 16.6f * u, p);
                break;
            case "moon":
                path.moveTo(l + 20.5f * u, t + 13.5f * u);
                path.cubicTo(l + 14.5f * u, t + 16.5f * u, l + 7.5f * u, t + 10.5f * u, l + 10.5f * u, t + 3.5f * u);
                path.cubicTo(l + 3.5f * u, t + 5 * u, l + 1 * u, t + 13.5f * u, l + 6 * u, t + 18 * u);
                path.cubicTo(l + 11 * u, t + 22.5f * u, l + 19 * u, t + 20 * u, l + 20.5f * u, t + 13.5f * u);
                path.close();
                c.drawPath(path, p);
                break;
            case "restart":
                c.drawArc(new RectF(l + 3.5f * u, t + 3.5f * u, l + 20.5f * u, t + 20.5f * u), 10, 305, false, p);
                path.moveTo(l + 20.5f * u, t + 3.5f * u); path.lineTo(l + 20.5f * u, t + 8.3f * u); path.lineTo(l + 15.7f * u, t + 8.3f * u);
                path.moveTo(l + 18 * u, t + 6 * u); path.lineTo(l + 20.5f * u, t + 8.3f * u);
                c.drawPath(path, p);
                break;
            case "signout":
                path.moveTo(l + 9.5f * u, t + 20.5f * u); path.lineTo(l + 6 * u, t + 20.5f * u);
                path.quadTo(l + 3.5f * u, t + 20.5f * u, l + 3.5f * u, t + 18 * u); path.lineTo(l + 3.5f * u, t + 6 * u);
                path.quadTo(l + 3.5f * u, t + 3.5f * u, l + 6 * u, t + 3.5f * u); path.lineTo(l + 9.5f * u, t + 3.5f * u);
                path.moveTo(l + 16 * u, t + 7.5f * u); path.lineTo(l + 20.5f * u, cy); path.lineTo(l + 16 * u, t + 16.5f * u);
                path.moveTo(l + 20.5f * u, cy); path.lineTo(l + 9.5f * u, cy);
                c.drawPath(path, p);
                break;
            case "snow": // snowflake: hibernate
                c.save();
                for (int i = 0; i < 6; i++) {
                    c.drawLine(cx, cy, cx, t + 2.5f * u, p);
                    c.drawLine(cx, t + 6.5f * u, cx - 2.6f * u, t + 4 * u, p);
                    c.drawLine(cx, t + 6.5f * u, cx + 2.6f * u, t + 4 * u, p);
                    c.rotate(60, cx, cy);
                }
                c.restore();
                break;
            case "screen_off":
                c.drawRoundRect(new RectF(l + 2.5f * u, t + 4 * u, l + 21.5f * u, t + 16.5f * u), 2.2f * u, 2.2f * u, p);
                c.drawLine(l + 8 * u, t + 20.5f * u, l + 16 * u, t + 20.5f * u, p);
                c.drawLine(l + 9.7f * u, t + 7.9f * u, l + 14.3f * u, t + 12.6f * u, p);
                c.drawLine(l + 14.3f * u, t + 7.9f * u, l + 9.7f * u, t + 12.6f * u, p);
                break;
            case "cancel":
                c.drawCircle(cx, cy, 9 * u, p);
                c.drawLine(l + 9 * u, t + 9 * u, l + 15 * u, t + 15 * u, p);
                c.drawLine(l + 15 * u, t + 9 * u, l + 9 * u, t + 15 * u, p);
                break;
            case "pencil":
                path.moveTo(l + 4 * u, t + 20 * u); path.lineTo(l + 5 * u, t + 15.5f * u); path.lineTo(l + 16.5f * u, t + 4 * u);
                path.lineTo(l + 20 * u, t + 7.5f * u); path.lineTo(l + 8.5f * u, t + 19 * u); path.close();
                path.moveTo(l + 13.5f * u, t + 7 * u); path.lineTo(l + 17 * u, t + 10.5f * u);
                c.drawPath(path, p);
                break;
            case "trash":
                c.drawLine(l + 4 * u, t + 6.5f * u, l + 20 * u, t + 6.5f * u, p);
                path.moveTo(l + 9 * u, t + 6.5f * u); path.lineTo(l + 9 * u, t + 3.5f * u); path.lineTo(l + 15 * u, t + 3.5f * u); path.lineTo(l + 15 * u, t + 6.5f * u);
                path.moveTo(l + 6 * u, t + 6.5f * u); path.lineTo(l + 7 * u, t + 20.5f * u); path.lineTo(l + 17 * u, t + 20.5f * u); path.lineTo(l + 18 * u, t + 6.5f * u);
                c.drawPath(path, p);
                c.drawLine(l + 10.2f * u, t + 10.5f * u, l + 10.2f * u, t + 16.5f * u, p);
                c.drawLine(l + 13.8f * u, t + 10.5f * u, l + 13.8f * u, t + 16.5f * u, p);
                break;
            case "plus":
                c.drawLine(cx - 6 * u, cy, cx + 6 * u, cy, p);
                c.drawLine(cx, cy - 6 * u, cx, cy + 6 * u, p);
                break;
            case "minus":
                c.drawLine(cx - 6 * u, cy, cx + 6 * u, cy, p);
                break;
        }
        p.setStyle(keep);
    }

    static Paint strokePaint(Context c, int color, float widthDp) {
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setColor(color);
        p.setStrokeWidth(Ui.dp(c, widthDp));
        p.setStrokeCap(Paint.Cap.ROUND);
        p.setStrokeJoin(Paint.Join.ROUND);
        return p;
    }

    // ------------------------------------------------------------------ round key

    /** A round (or pill-shaped) key with an icon or short text. */
    @SuppressLint("ViewConstructor")
    static final class Key extends View {
        private final String icon, text, keyName;
        private final boolean repeat;
        private final Fire fire;
        private final Presser presser = new Presser();
        private final Paint bg = new Paint(Paint.ANTI_ALIAS_FLAG), fg;
        private final Paint tp = new Paint(Paint.ANTI_ALIAS_FLAG);
        int fill = key(), fillDown = keyDown(), ink = icon();
        float iconDp = 24;
        Runnable onTap;

        Key(Context c, String icon, String text, String keyName, boolean repeat, Fire fire) {
            super(c);
            this.icon = icon; this.text = text; this.keyName = keyName; this.repeat = repeat; this.fire = fire;
            fg = strokePaint(c, ink, 2f);
            tp.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            tp.setTextAlign(Paint.Align.CENTER);
            setClickable(true);
        }

        @Override protected void onDraw(Canvas c) {
            float w = getWidth(), h = getHeight();
            bg.setColor(isPressed() ? fillDown : fill);
            float r = Math.min(w, h) / 2f;
            c.drawRoundRect(new RectF(0, 0, w, h), r, r, bg);
            fg.setColor(ink);
            if (icon != null) drawIcon(c, icon, w / 2f, h / 2f, Ui.dp(getContext(), iconDp), fg);
            if (text != null) {
                tp.setColor(ink);
                tp.setTextSize(Ui.dp(getContext(), text.length() > 2 ? 14 : 20));
                c.drawText(text, w / 2f, h / 2f - (tp.descent() + tp.ascent()) / 2f, tp);
            }
        }

        @SuppressLint("ClickableViewAccessibility")
        @Override public boolean onTouchEvent(MotionEvent e) {
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    setPressed(true); invalidate();
                    if (onTap != null) { Ui.haptic(this); onTap.run(); }
                    else presser.down(this, fire, keyName, repeat);
                    return true;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    setPressed(false); invalidate();
                    presser.up();
                    return true;
            }
            return true;
        }
    }

    // ------------------------------------------------------------------ d-pad

    /** Circular d-pad: four arrow segments around a big OK button. Arrows repeat while held. */
    static final class DPad extends View {
        private final Fire fire;
        private final Presser presser = new Presser();
        private final Paint bg = new Paint(Paint.ANTI_ALIAS_FLAG), seg = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint ok = new Paint(Paint.ANTI_ALIAS_FLAG), ink, okText = new Paint(Paint.ANTI_ALIAS_FLAG);
        private String down = null;

        DPad(Context c, Fire fire) {
            super(c);
            this.fire = fire;
            ink = strokePaint(c, icon(), 2.6f);
            okText.setColor(Ui.WHITE);
            okText.setTextAlign(Paint.Align.CENTER);
            okText.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
            setClickable(true);
        }

        @Override protected void onDraw(Canvas c) {
            float w = getWidth(), h = getHeight(), cx = w / 2f, cy = h / 2f, R = Math.min(w, h) / 2f, r = R * 0.40f;
            bg.setColor(key());
            c.drawCircle(cx, cy, R, bg);
            if (down != null && !down.equals("ok")) {
                seg.setColor(keyDown());
                float start = down.equals("right") ? -45 : down.equals("down") ? 45 : down.equals("left") ? 135 : 225;
                c.drawArc(new RectF(cx - R, cy - R, cx + R, cy + R), start, 90, true, seg);
            }
            // soft ring between the arrows and OK
            bg.setColor(ring());
            c.drawCircle(cx, cy, r + Ui.dp(getContext(), 7), bg);
            ok.setColor("ok".equals(down) ? 0xFF3D5886 : Ui.ACCENT);
            c.drawCircle(cx, cy, r, ok);
            okText.setTextSize(r * 0.42f);
            c.drawText("OK", cx, cy - (okText.descent() + okText.ascent()) / 2f, okText);
            float d = (R + r) / 2f + Ui.dp(getContext(), 2), s = Math.max(Ui.dp(getContext(), 26), R * 0.24f);
            ink.setColor(icon());
            drawIcon(c, "up", cx, cy - d, s, ink);
            drawIcon(c, "down", cx, cy + d, s, ink);
            drawIcon(c, "left", cx - d, cy, s, ink);
            drawIcon(c, "right", cx + d, cy, s, ink);
        }

        private String zone(float x, float y) {
            float cx = getWidth() / 2f, cy = getHeight() / 2f, R = Math.min(getWidth(), getHeight()) / 2f;
            float dx = x - cx, dy = y - cy, dist = (float) Math.hypot(dx, dy);
            if (dist > R * 1.05f) return null;
            if (dist < R * 0.40f) return "ok";
            if (Math.abs(dx) > Math.abs(dy)) return dx > 0 ? "right" : "left";
            return dy > 0 ? "down" : "up";
        }

        @SuppressLint("ClickableViewAccessibility")
        @Override public boolean onTouchEvent(MotionEvent e) {
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    down = zone(e.getX(), e.getY());
                    if (down == null) return false;
                    invalidate();
                    String k = down.equals("ok") ? "KEY_OK" : "KEY_" + down.toUpperCase(java.util.Locale.US);
                    presser.down(this, fire, k, !down.equals("ok"));
                    return true;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    down = null; invalidate();
                    presser.up();
                    return true;
            }
            return true;
        }
    }

    // ------------------------------------------------------------------ rocker

    /** Tall pill with + / up on top and − / down at the bottom (volume, channels). Repeats while held. */
    static final class Rocker extends View {
        private final String label, upKey, downKey, upIcon, downIcon;
        private final Fire fire;
        private final Presser presser = new Presser();
        private final Paint bg = new Paint(Paint.ANTI_ALIAS_FLAG), ink, lp = new Paint(Paint.ANTI_ALIAS_FLAG), vp = new Paint(Paint.ANTI_ALIAS_FLAG);
        private int pressed = 0; // 1 top, -1 bottom
        private String value = "";

        Rocker(Context c, String label, String upIcon, String upKey, String downIcon, String downKey, Fire fire) {
            super(c);
            this.label = label; this.upIcon = upIcon; this.upKey = upKey; this.downIcon = downIcon; this.downKey = downKey; this.fire = fire;
            ink = strokePaint(c, icon(), 2.4f);
            lp.setTextAlign(Paint.Align.CENTER);
            lp.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
            lp.setLetterSpacing(0.12f);
            vp.setTextAlign(Paint.Align.CENTER);
            vp.setTypeface(Typeface.create("sans-serif", Typeface.NORMAL));
            setClickable(true);
        }

        void setValue(String v) { value = v == null ? "" : v; invalidate(); }

        @Override protected void onDraw(Canvas c) {
            float w = getWidth(), h = getHeight(), r = w / 2f;
            bg.setColor(key());
            c.drawRoundRect(new RectF(0, 0, w, h), r, r, bg);
            if (pressed != 0) {
                bg.setColor(keyDown());
                c.save();
                c.clipRect(0, pressed > 0 ? 0 : h / 2f, w, pressed > 0 ? h / 2f : h);
                c.drawRoundRect(new RectF(0, 0, w, h), r, r, bg);
                c.restore();
            }
            float s = Ui.dp(getContext(), 26);
            ink.setColor(icon());
            drawIcon(c, upIcon, w / 2f, r + Ui.dp(getContext(), 4), s, ink);
            drawIcon(c, downIcon, w / 2f, h - r - Ui.dp(getContext(), 4), s, ink);
            lp.setColor(Ui.MUTED);
            lp.setTextSize(Ui.dp(getContext(), 12));
            float mid = h / 2f;
            if (value.isEmpty()) {
                c.drawText(label, w / 2f, mid - (lp.descent() + lp.ascent()) / 2f, lp);
            } else {
                c.drawText(label, w / 2f, mid - Ui.dp(getContext(), 4), lp);
                vp.setColor(icon());
                vp.setTextSize(Ui.dp(getContext(), 16));
                c.drawText(value, w / 2f, mid + Ui.dp(getContext(), 15), vp);
            }
        }

        @SuppressLint("ClickableViewAccessibility")
        @Override public boolean onTouchEvent(MotionEvent e) {
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    pressed = e.getY() < getHeight() / 2f ? 1 : -1;
                    invalidate();
                    presser.down(this, fire, pressed > 0 ? upKey : downKey, true);
                    return true;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    pressed = 0; invalidate();
                    presser.up();
                    return true;
            }
            return true;
        }
    }
}
