package com.edward.pcremote;

import android.annotation.SuppressLint;
import android.app.AlertDialog;
import android.content.Intent;
import android.graphics.Typeface;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.widget.EditText;
import android.widget.GridLayout;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/** Remote control for a Hisense VIDAA TV. Works straight over Wi-Fi; no PC needed. */
public class TvActivity extends BaseActivity implements TvConn.Listener {
    private TvConn tv;
    private TextView name, status, powerBtn;
    private LinearLayout extras;
    private TextView extrasToggle;
    private SeekBar volBar;
    private boolean volTouching;
    private AlertDialog pinDialog;
    private final Handler h = new Handler(Looper.getMainLooper());

    @Override protected void onCreate(Bundle b) {
        needsConnection = false;
        super.onCreate(b);
        tv = TvConn.get();
        tv.init(this);
        if (!TvConn.hasTv(this)) {
            startActivity(new Intent(this, TvSetupActivity.class).putExtra("first", true));
        }
        LinearLayout c = Ui.screen(this, "TV", true);
        Ui.barButton(this, "⋮", v -> menu());

        // ---- header ----
        LinearLayout card = Ui.vbox(this);
        card.setBackground(Ui.round(this, Ui.CARD, 20));
        if (!Ui.night) card.setElevation(Ui.dp(this, 1.5f));
        int p = Ui.dp(this, 14);
        card.setPadding(p, p, p, p);
        LinearLayout row = Ui.hbox(this);
        TextView icon = Ui.text(this, "📺", 28, Ui.TEXT);
        icon.setPadding(0, 0, Ui.dp(this, 12), 0);
        row.addView(icon);
        LinearLayout names = Ui.vbox(this);
        name = Ui.text(this, "", 19, Ui.TEXT);
        name.setTypeface(Typeface.DEFAULT_BOLD);
        status = Ui.text(this, "", 13, Ui.MUTED);
        names.addView(name);
        names.addView(status);
        row.addView(names, new LinearLayout.LayoutParams(0, -2, 1));
        powerBtn = Ui.button(this, "⏻", Ui.ACCENT, v -> power());
        powerBtn.setTextSize(24);
        row.addView(powerBtn, new LinearLayout.LayoutParams(Ui.dp(this, 64), Ui.dp(this, 56)));
        card.addView(row);
        status.setOnClickListener(v -> { if (tv.state == TvConn.IDLE) tv.connect(); });
        c.addView(card, Ui.lp(-1, -2));

        // ---- top keys ----
        c.addView(gap(10));
        c.addView(row(small("⌂ Home", "KEY_HOME"), small("↩ Back", "KEY_RETURNS"), small("☰ Menu", "KEY_MENU")), rowLp(56));
        c.addView(row(action("⇄ Inputs", v -> { if (ready()) tv.requestSources(); }),
                action("▦ Apps", v -> { if (ready()) tv.requestApps(); }),
                small("✕ Exit", "KEY_EXIT")), rowLp(56));

        // ---- d-pad ----
        c.addView(gap(6));
        GridLayout pad = new GridLayout(this);
        pad.setColumnCount(3);
        String[][] cells = {
                {null, null}, {"▲", "KEY_UP"}, {null, null},
                {"◀", "KEY_LEFT"}, {"OK", "KEY_OK"}, {"▶", "KEY_RIGHT"},
                {null, null}, {"▼", "KEY_DOWN"}, {null, null}};
        int cell = Ui.dp(this, 84);
        for (String[] cl : cells) {
            View v;
            if (cl[0] == null) v = new View(this);
            else {
                TextView t = repeatKey(cl[0], cl[1], cl[1].equals("KEY_OK") ? Ui.ACCENT : Ui.CARD, !cl[1].equals("KEY_OK"));
                t.setTextSize(cl[1].equals("KEY_OK") ? 22 : 28);
                v = t;
            }
            GridLayout.LayoutParams lp = new GridLayout.LayoutParams();
            lp.width = cell; lp.height = cell;
            int m = Ui.dp(this, 4);
            lp.setMargins(m, m, m, m);
            pad.addView(v, lp);
        }
        LinearLayout padWrap = Ui.hbox(this);
        padWrap.setGravity(Gravity.CENTER);
        padWrap.addView(pad);
        c.addView(padWrap, Ui.lp(-1, -2));

        // ---- volume & channels ----
        c.addView(gap(8));
        TextView vd = repeatKey("🔉", "KEY_VOLUMEDOWN", Ui.CARD, true);
        TextView mu = key("🔇", "KEY_MUTE", Ui.CARD);
        TextView vu = repeatKey("🔊", "KEY_VOLUMEUP", Ui.CARD, true);
        for (TextView t : new TextView[]{vd, mu, vu}) t.setTextSize(26);
        c.addView(row(vd, mu, vu), rowLp(70));
        volBar = new SeekBar(this);
        volBar.setMax(100);
        volBar.setVisibility(View.GONE);
        volBar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar s, int v, boolean user) { }
            @Override public void onStartTrackingTouch(SeekBar s) { volTouching = true; }
            @Override public void onStopTrackingTouch(SeekBar s) { volTouching = false; tv.setVolume(s.getProgress()); }
        });
        c.addView(volBar, rowLp(36));
        c.addView(row(repeatKey("CH −", "KEY_CHANNELDOWN", Ui.CARD2, true), repeatKey("CH +", "KEY_CHANNELUP", Ui.CARD2, true)), rowLp(56));

        // ---- playback ----
        c.addView(row(small("⏪", "KEY_BACK"), small("▶", "KEY_PLAY"), small("⏸", "KEY_PAUSE"),
                small("⏹", "KEY_STOP"), small("⏩", "KEY_FORWARDS")), rowLp(56));

        // ---- numbers & colour keys (folded away) ----
        extrasToggle = Ui.text(this, "▸  Numbers, colour keys, subtitles", 15, Ui.ACCENT_LIGHT);
        extrasToggle.setTypeface(Typeface.DEFAULT_BOLD);
        extrasToggle.setPadding(Ui.dp(this, 4), Ui.dp(this, 12), 0, Ui.dp(this, 8));
        extrasToggle.setOnClickListener(v -> toggleExtras());
        c.addView(extrasToggle);
        extras = Ui.vbox(this);
        extras.addView(row(small("1", "KEY_1"), small("2", "KEY_2"), small("3", "KEY_3")), rowLp(52));
        extras.addView(row(small("4", "KEY_4"), small("5", "KEY_5"), small("6", "KEY_6")), rowLp(52));
        extras.addView(row(small("7", "KEY_7"), small("8", "KEY_8"), small("9", "KEY_9")), rowLp(52));
        extras.addView(row(small("·", "KEY_CHANNELDOT"), small("0", "KEY_0"), small("ⓘ Info", "KEY_INFO")), rowLp(52));
        extras.addView(row(colour(0xFFDC2626, "KEY_RED"), colour(0xFF16A34A, "KEY_GREEN"),
                colour(0xFFEAB308, "KEY_YELLOW"), colour(0xFF2563EB, "KEY_BLUE")), rowLp(44));
        extras.addView(row(small("Subtitles", "KEY_SUBTITLE"), small("Long OK", "KEY_OK_LONG_PRESS")), rowLp(52));
        extras.setVisibility(Prefs.sp(this).getBoolean("tv_extras", false) ? View.VISIBLE : View.GONE);
        c.addView(extras, Ui.lp(-1, -2));
        updateExtrasLabel();

        TextView tip = Ui.text(this, "Tip: hold an arrow or volume button to repeat. Your phone's volume buttons change the TV volume on this screen.", 13, Ui.MUTED);
        tip.setPadding(Ui.dp(this, 4), Ui.dp(this, 14), Ui.dp(this, 4), 0);
        c.addView(tip);
    }

    @Override protected void onResume() {
        super.onResume();
        tv.addListener(this);
        if (TvConn.hasTv(this) && tv.state == TvConn.IDLE) tv.connect();
        render();
        if (tv.state == TvConn.NEED_PIN) askPin(false);
    }

    @Override protected void onPause() {
        tv.removeListener(this);
        h.removeCallbacksAndMessages(null);
        super.onPause();
    }

    // ------------------------------------------------------------------ state

    @Override public void onTvState() { render(); }

    @Override public void onTvData(String kind, Object data) {
        switch (kind) {
            case "pin": askPin(false); break;
            case "badpin": askPin(true); break;
            case "paired":
                if (pinDialog != null) { pinDialog.dismiss(); pinDialog = null; }
                Ui.toast(this, "Paired with the TV");
                break;
            case "apps": showApps(data); break;
            case "sources": showSources(data); break;
            case "volume":
                int v = (Integer) data;
                if (v >= 0 && !volTouching) { volBar.setVisibility(View.VISIBLE); volBar.setProgress(v); }
                break;
        }
    }

    private void render() {
        JSONObject t = TvConn.tv(this);
        name.setText(t.optString("name", "").isEmpty() ? (TvConn.hasTv(this) ? "Hisense TV" : "No TV yet") : t.optString("name"));
        String s;
        switch (tv.state) {
            case TvConn.CONNECTED: s = "● Connected" + (tv.watching.isEmpty() ? "" : " · " + tv.watching); break;
            case TvConn.NEED_PIN: s = "Type the code shown on the TV"; break;
            case TvConn.CONNECTING: s = tv.status; break;
            default: s = (tv.status.isEmpty() ? "Not connected" : tv.status) + "  · tap to retry";
        }
        if (!TvConn.hasTv(this)) s = "Tap ⋮ → Choose TV";
        status.setText(s);
        status.setTextColor(tv.isConnected() ? Ui.ON : Ui.MUTED);
    }

    private boolean ready() {
        if (tv.isConnected()) return true;
        if (!TvConn.hasTv(this)) { startActivity(new Intent(this, TvSetupActivity.class)); return false; }
        Ui.toast(this, tv.state == TvConn.CONNECTING ? "Still connecting to the TV…" : "Not connected to the TV");
        if (tv.state == TvConn.IDLE) tv.connect();
        return false;
    }

    private void power() {
        if (!TvConn.hasTv(this)) { startActivity(new Intent(this, TvSetupActivity.class)); return; }
        if (tv.isConnected()) tv.key("KEY_POWER");
        else tv.powerOn();
    }

    // ------------------------------------------------------------------ dialogs

    private void askPin(boolean wrong) {
        if (isFinishing()) return;
        if (pinDialog != null && pinDialog.isShowing()) {
            if (wrong) Ui.toast(this, "That code didn't work. Try again.");
            return;
        }
        EditText e = new EditText(this);
        e.setInputType(InputType.TYPE_CLASS_NUMBER);
        e.setHint("4-digit code");
        e.setTextSize(24);
        e.setGravity(Gravity.CENTER);
        LinearLayout box = Ui.vbox(this);
        int p = Ui.dp(this, 20);
        box.setPadding(p, Ui.dp(this, 8), p, 0);
        box.addView(e);
        pinDialog = new AlertDialog.Builder(this)
                .setTitle(wrong ? "Wrong code, try again" : "Pair with the TV")
                .setMessage("Type the code shown on the TV screen.")
                .setView(box)
                .setPositiveButton("Pair", (d, w) -> { tv.sendPin(e.getText().toString()); pinDialog = null; })
                .setNegativeButton("Cancel", (d, w) -> pinDialog = null)
                .show();
        e.requestFocus();
        e.postDelayed(() -> {
            android.view.inputmethod.InputMethodManager im = (android.view.inputmethod.InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
            im.showSoftInput(e, 0);
        }, 200);
    }

    private void menu() {
        String[] items = {"Choose TV / TV settings", "Enter the code shown on the TV", "Pair again"};
        new AlertDialog.Builder(this).setItems(items, (d, w) -> {
            if (w == 0) startActivity(new Intent(this, TvSetupActivity.class));
            else if (w == 1) { if (ready()) askPin(false); }
            else if (w == 2) { if (TvConn.hasTv(this)) tv.pairAgain(); }
        }).show();
    }

    private static JSONArray list(Object data, String... keys) {
        if (data instanceof JSONArray) return (JSONArray) data;
        if (data instanceof JSONObject) {
            JSONObject o = (JSONObject) data;
            for (String k : keys) if (o.optJSONArray(k) != null) return o.optJSONArray(k);
            java.util.Iterator<String> it = o.keys();
            while (it.hasNext()) { JSONArray a = o.optJSONArray(it.next()); if (a != null) return a; }
        }
        return new JSONArray();
    }

    private void showApps(Object data) {
        JSONArray a = list(data, "applist", "apps", "list");
        if (a.length() == 0) { Ui.toast(this, "The TV didn't send its app list"); return; }
        List<JSONObject> apps = new ArrayList<>();
        List<String> labels = new ArrayList<>();
        for (int i = 0; i < a.length(); i++) {
            JSONObject o = a.optJSONObject(i);
            if (o == null || o.optString("name").isEmpty()) continue;
            apps.add(o);
            labels.add(o.optString("name"));
        }
        new AlertDialog.Builder(this).setTitle("Open an app on the TV")
                .setItems(labels.toArray(new String[0]), (d, w) -> tv.launch(apps.get(w)))
                .setNegativeButton("Close", null).show();
    }

    private void showSources(Object data) {
        JSONArray a = list(data, "sourcelist", "sources", "list");
        if (a.length() == 0) { Ui.toast(this, "The TV didn't send its inputs"); return; }
        List<JSONObject> srcs = new ArrayList<>();
        List<String> labels = new ArrayList<>();
        for (int i = 0; i < a.length(); i++) {
            JSONObject o = a.optJSONObject(i);
            if (o == null) continue;
            String n = o.optString("displayname");
            if (n.isEmpty()) n = o.optString("sourcename");
            if (n.isEmpty()) continue;
            if (!o.optString("sourcename").isEmpty() && !n.equals(o.optString("sourcename"))) n += "  (" + o.optString("sourcename") + ")";
            srcs.add(o);
            labels.add(n);
        }
        new AlertDialog.Builder(this).setTitle("Switch input")
                .setItems(labels.toArray(new String[0]), (d, w) -> tv.source(srcs.get(w)))
                .setNegativeButton("Close", null).show();
    }

    private void toggleExtras() {
        boolean show = extras.getVisibility() != View.VISIBLE;
        extras.setVisibility(show ? View.VISIBLE : View.GONE);
        Prefs.put(this, "tv_extras", show);
        updateExtrasLabel();
    }

    private void updateExtrasLabel() {
        extrasToggle.setText((extras.getVisibility() == View.VISIBLE ? "▾" : "▸") + "  Numbers, colour keys, subtitles");
    }

    // ------------------------------------------------------------------ phone volume keys → TV

    @Override public boolean dispatchKeyEvent(KeyEvent e) {
        int k = e.getKeyCode();
        if ((k == KeyEvent.KEYCODE_VOLUME_UP || k == KeyEvent.KEYCODE_VOLUME_DOWN) && tv.isConnected()) {
            if (e.getAction() == KeyEvent.ACTION_DOWN) tv.key(k == KeyEvent.KEYCODE_VOLUME_UP ? "KEY_VOLUMEUP" : "KEY_VOLUMEDOWN");
            return true;
        }
        return super.dispatchKeyEvent(e);
    }

    // ------------------------------------------------------------------ button helpers

    private void send(String k) { if (ready()) tv.key(k); }

    private TextView key(String label, String k, int color) {
        return Ui.button(this, label, color, v -> send(k));
    }

    private TextView small(String label, String k) {
        TextView t = key(label, k, Ui.CARD2);
        t.setTextSize(15);
        return t;
    }

    private TextView action(String label, View.OnClickListener l) {
        TextView t = Ui.button(this, label, Ui.CARD2, l);
        t.setTextSize(15);
        return t;
    }

    private TextView colour(int color, String k) {
        TextView t = Ui.button(this, "", Ui.CARD2, v -> send(k));
        t.setBackground(Ui.round(this, color, 12));
        return t;
    }

    /** A button that repeats while held (arrows, volume, channels). */
    @SuppressLint("ClickableViewAccessibility")
    private TextView repeatKey(String label, String k, int color, boolean repeat) {
        TextView t = Ui.button(this, label, color, null);
        if (!repeat) { t.setOnClickListener(v -> { Ui.haptic(v); send(k); }); return t; }
        Runnable[] rep = new Runnable[1];
        rep[0] = () -> { if (tv.isConnected()) { tv.key(k); h.postDelayed(rep[0], 140); } };
        t.setOnTouchListener((v, ev) -> {
            switch (ev.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    v.setPressed(true);
                    Ui.haptic(v);
                    send(k);
                    h.postDelayed(rep[0], 450);
                    return true;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    v.setPressed(false);
                    h.removeCallbacks(rep[0]);
                    return true;
            }
            return true;
        });
        return t;
    }

    private LinearLayout row(TextView... views) {
        LinearLayout r = Ui.hbox(this);
        for (int i = 0; i < views.length; i++) {
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -1, 1);
            if (i < views.length - 1) lp.setMarginEnd(Ui.dp(this, 8));
            r.addView(views[i], lp);
        }
        return r;
    }

    private LinearLayout.LayoutParams rowLp(int hDp) {
        LinearLayout.LayoutParams lp = Ui.lp(-1, Ui.dp(this, hDp));
        lp.bottomMargin = Ui.dp(this, 8);
        return lp;
    }

    private View gap(int dp) {
        View v = new View(this);
        v.setLayoutParams(Ui.lp(1, Ui.dp(this, dp)));
        return v;
    }
}
