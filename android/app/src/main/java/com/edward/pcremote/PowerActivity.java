package com.edward.pcremote;

import android.graphics.Typeface;
import android.os.Bundle;
import android.view.Gravity;
import android.widget.FrameLayout;
import android.widget.GridLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

/** Shut down, restart, sleep, lock… */
public class PowerActivity extends BaseActivity {
    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        LinearLayout c = Ui.screen(this, "Power", true);
        GridLayout g = new GridLayout(this);
        g.setColumnCount(2);
        for (PowerMenu.Item it : PowerMenu.ITEMS) add(g, it);
        c.addView(g, Ui.lp(-1, -2));
    }

    private void add(GridLayout g, PowerMenu.Item it) {
        LinearLayout t = Ui.vbox(this);
        t.setGravity(Gravity.CENTER);
        Ui.setBg(t, Ui.CARD, 20);
        if (!Ui.night) t.setElevation(Ui.dp(this, 1.5f));
        FrameLayout badge = new FrameLayout(this);
        badge.setBackground(Ui.round(this, Ui.CARD2, 27));
        badge.addView(Popup.icon(this, it.icon, 27, Ui.ACCENT_LIGHT), new FrameLayout.LayoutParams(-1, -1));
        t.addView(badge, new LinearLayout.LayoutParams(Ui.dp(this, 54), Ui.dp(this, 54)));
        TextView n = Ui.text(this, it.label, 15, Ui.TEXT);
        n.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        n.setGravity(Gravity.CENTER);
        n.setPadding(0, Ui.dp(this, 10), 0, 0);
        t.addView(n);
        t.setOnClickListener(v -> { Ui.haptic(v); PowerMenu.run(this, it); });
        GridLayout.LayoutParams lp = new GridLayout.LayoutParams(GridLayout.spec(GridLayout.UNDEFINED, 1f), GridLayout.spec(GridLayout.UNDEFINED, 1f));
        lp.width = 0;
        lp.height = Ui.dp(this, 118);
        int m = Ui.dp(this, 6);
        lp.setMargins(m, m, m, m);
        g.addView(t, lp);
    }
}
