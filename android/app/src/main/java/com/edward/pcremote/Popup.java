package com.edward.pcremote;

import android.app.Activity;
import android.content.Context;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.PopupWindow;
import android.widget.ScrollView;
import android.widget.TextView;

/** Small pop-ups that open under a button: a list of choices, or any content. Tap outside or Back closes them. */
final class Popup {
    private Popup() {}

    /** One line in a {@link #list}. */
    static final class Row {
        final String icon, label;
        final Runnable run;
        Row(String icon, String label, Runnable run) { this.icon = icon; this.label = label; this.run = run; }
    }

    /** Shows content under (or, near the bottom, above) the anchor. It scrolls if it's taller than 60% of the screen. */
    static PopupWindow show(Activity a, View anchor, View content, int widthDp, int gravity) {
        int margin = Ui.dp(a, 10);
        int screenW = a.getWindow().getDecorView().getWidth(), screenH = a.getWindow().getDecorView().getHeight();
        int w = Math.min(Ui.dp(a, widthDp), screenW - 2 * margin);
        ScrollView sv = new ScrollView(a);
        sv.addView(content, new ScrollView.LayoutParams(-1, -2));
        GradientDrawable bg = Ui.round(a, Ui.CARD, 18);
        bg.setStroke(Math.max(1, Ui.dp(a, 1)), Ui.CARD2);
        sv.setBackground(bg);
        sv.setClipToOutline(true);
        content.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
        int h = Math.min(content.getMeasuredHeight(), Math.round(screenH * 0.6f));
        PopupWindow p = new PopupWindow(sv, w, h, true);
        p.setBackgroundDrawable(Ui.round(a, Ui.CARD, 18)); // gives the shadow, and lets a tap outside close it
        p.setOutsideTouchable(true);
        p.setElevation(Ui.dp(a, 12));
        p.setAnimationStyle(android.R.style.Animation_Dialog);
        p.showAsDropDown(anchor, 0, Ui.dp(a, 8), gravity);
        return p;
    }

    /** A list of choices with icons. Choosing one closes the list. */
    static void list(Activity a, View anchor, int gravity, java.util.List<Row> rows) {
        LinearLayout box = Ui.vbox(a);
        int p = Ui.dp(a, 6);
        box.setPadding(p, p, p, p);
        PopupWindow[] win = new PopupWindow[1];
        for (Row r : rows) {
            LinearLayout line = Ui.hbox(a);
            line.setPadding(Ui.dp(a, 12), 0, Ui.dp(a, 12), 0);
            Ui.setBg(line, Ui.CARD, 12);
            line.addView(icon(a, r.icon, 22, Ui.ACCENT_LIGHT), new LinearLayout.LayoutParams(Ui.dp(a, 26), Ui.dp(a, 26)));
            TextView t = Ui.text(a, r.label, 16, Ui.TEXT);
            t.setPadding(Ui.dp(a, 14), 0, 0, 0);
            line.addView(t, new LinearLayout.LayoutParams(0, -2, 1));
            line.setOnClickListener(v -> { Ui.haptic(v); win[0].dismiss(); r.run.run(); });
            box.addView(line, new LinearLayout.LayoutParams(-1, Ui.dp(a, 48)));
        }
        win[0] = show(a, anchor, box, 230, gravity);
    }

    /** A plain drawn icon (see {@link TvViews#drawIcon}) that doesn't take touches. */
    static View icon(Context c, String name, float dp, int color) {
        android.graphics.Paint p = TvViews.strokePaint(c, color, dp / 12f);
        return new View(c) {
            @Override protected void onDraw(android.graphics.Canvas cv) {
                TvViews.drawIcon(cv, name, getWidth() / 2f, getHeight() / 2f, Ui.dp(c, dp), p);
            }
        };
    }
}
