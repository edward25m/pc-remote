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
    private TextView name, status;
    private LinearLayout extras;
    private TextView extrasToggle;
    private TvViews.Rocker volRocker;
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
        LinearLayout c = Ui.screen(this, "TV remote", true);
        Ui.barButton(this, "⋮", v -> menu());
        TvViews.Fire f = this::send;
        int pad = Ui.dp(this, 18);

        // ---- remote body ----
        LinearLayout body = Ui.vbox(this);
        body.setBackground(Ui.round(this, TvViews.body(), 28));
        if (!Ui.night) body.setElevation(Ui.dp(this, 2));
        body.setPadding(pad, pad, pad, pad);
        body.setGravity(Gravity.CENTER_HORIZONTAL);
        c.addView(body, Ui.lp(-1, -2));

        // header: name + status, power on the right
        LinearLayout head = Ui.hbox(this);
        LinearLayout names = Ui.vbox(this);
        name = Ui.text(this, "", 18, Ui.TEXT);
        name.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        name.setSingleLine(true);
        name.setEllipsize(android.text.TextUtils.TruncateAt.END);
        status = Ui.text(this, "", 13, Ui.MUTED);
        status.setPadding(0, Ui.dp(this, 2), 0, 0);
        names.addView(name);
        names.addView(status);
        head.addView(names, new LinearLayout.LayoutParams(0, -2, 1));
        TvViews.Key power = new TvViews.Key(this, "power", null, null, false, f);
        power.fill = Ui.night ? 0xFF3A1D1D : 0xFFFDE8E8;
        power.fillDown = Ui.night ? 0xFF552626 : 0xFFF9CFCF;
        power.ink = Ui.night ? 0xFFF87171 : 0xFFDC2626;
        power.onTap = this::power;
        head.addView(power, new LinearLayout.LayoutParams(Ui.dp(this, 52), Ui.dp(this, 52)));
        status.setOnClickListener(v -> { if (tv.state == TvConn.IDLE) tv.connect(); });
        body.addView(head, Ui.lp(-1, -2));

        // inputs · home · apps
        body.addView(gap(18));
        body.addView(keyRow(64,
                labelled(tap("input", () -> { if (ready()) tv.requestSources(); }), "Inputs"),
                labelled(key("home", "KEY_HOME", false), "Home"),
                labelled(tap("apps", () -> { if (ready()) tv.requestApps(); }), "Apps")));

        // d-pad
        body.addView(gap(18));
        int size = Math.min(getResources().getDisplayMetrics().widthPixels - Ui.dp(this, 100), Ui.dp(this, 270));
        TvViews.DPad dpad = new TvViews.DPad(this, f);
        body.addView(dpad, new LinearLayout.LayoutParams(size, size));

        // back · menu · exit
        body.addView(gap(16));
        body.addView(keyRow(56,
                labelled(key("back", "KEY_RETURNS", false), "Back"),
                labelled(key("menu", "KEY_MENU", false), "Menu"),
                labelled(key("exit", "KEY_EXIT", false), "Exit")));

        // volume (left) · mute / info (middle) · channels (right)
        body.addView(gap(18));
        LinearLayout rock = Ui.hbox(this);
        rock.setGravity(Gravity.CENTER);
        int rw = Ui.dp(this, 72), rh = Ui.dp(this, 168);
        volRocker = new TvViews.Rocker(this, "VOL", "plus", "KEY_VOLUMEUP", "minus", "KEY_VOLUMEDOWN", f);
        rock.addView(volRocker, new LinearLayout.LayoutParams(rw, rh));
        LinearLayout mid = Ui.vbox(this);
        mid.setGravity(Gravity.CENTER);
        mid.addView(labelled(key("mute", "KEY_MUTE", false), "Mute"));
        mid.addView(gap(14));
        mid.addView(labelled(key("info", "KEY_INFO", false), "Info"));
        rock.addView(mid, new LinearLayout.LayoutParams(0, -2, 1));
        TvViews.Rocker ch = new TvViews.Rocker(this, "CH", "up", "KEY_CHANNELUP", "down", "KEY_CHANNELDOWN", f);
        rock.addView(ch, new LinearLayout.LayoutParams(rw, rh));
        body.addView(rock, Ui.lp(-1, -2));

        // playback strip
        body.addView(gap(20));
        LinearLayout play = Ui.hbox(this);
        play.setBackground(Ui.round(this, TvViews.key(), 26));
        int pp = Ui.dp(this, 4);
        play.setPadding(pp, pp, pp, pp);
        String[][] media = {{"rew", "KEY_BACK"}, {"play", "KEY_PLAY"}, {"pause", "KEY_PAUSE"}, {"stop", "KEY_STOP"}, {"ff", "KEY_FORWARDS"}};
        for (String[] m : media) {
            TvViews.Key k = new TvViews.Key(this, m[0], null, m[1], false, f);
            k.iconDp = 20;
            k.fill = TvViews.key();
            play.addView(k, new LinearLayout.LayoutParams(0, Ui.dp(this, 48), 1));
        }
        body.addView(play, Ui.lp(-1, -2));

        // ---- more keys (folded away) ----
        extrasToggle = Ui.text(this, "", 14, Ui.ACCENT_LIGHT);
        extrasToggle.setTypeface(Typeface.DEFAULT_BOLD);
        extrasToggle.setGravity(Gravity.CENTER);
        extrasToggle.setPadding(0, Ui.dp(this, 16), 0, Ui.dp(this, 10));
        extrasToggle.setOnClickListener(v -> toggleExtras());
        c.addView(extrasToggle, Ui.lp(-1, -2));

        extras = Ui.vbox(this);
        extras.setBackground(Ui.round(this, TvViews.body(), 28));
        if (!Ui.night) extras.setElevation(Ui.dp(this, 2));
        extras.setPadding(pad, pad, pad, pad);
        String[][] nums = {{"1", "2", "3"}, {"4", "5", "6"}, {"7", "8", "9"}, {"·", "0", "CC"}};
        for (String[] r : nums) {
            TvViews.Key[] ks = new TvViews.Key[3];
            for (int i = 0; i < 3; i++) {
                String t = r[i];
                String k = t.equals("·") ? "KEY_CHANNELDOT" : t.equals("CC") ? "KEY_SUBTITLE" : "KEY_" + t;
                ks[i] = new TvViews.Key(this, null, t, k, false, f);
            }
            extras.addView(keyRow(56, ks));
            extras.addView(gap(10));
        }
        LinearLayout colours = Ui.hbox(this);
        int[] cols = {0xFFEF4444, 0xFF22C55E, 0xFFEAB308, 0xFF3B82F6};
        String[] ck = {"KEY_RED", "KEY_GREEN", "KEY_YELLOW", "KEY_BLUE"};
        for (int i = 0; i < 4; i++) {
            TvViews.Key k = new TvViews.Key(this, null, null, ck[i], false, f);
            k.fill = cols[i];
            k.fillDown = cols[i] & 0xB0FFFFFF;
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, Ui.dp(this, 28), 1);
            if (i < 3) lp.setMarginEnd(Ui.dp(this, 12));
            colours.addView(k, lp);
        }
        LinearLayout.LayoutParams cl = Ui.lp(-1, -2);
        cl.topMargin = Ui.dp(this, 6);
        extras.addView(colours, cl);
        extras.setVisibility(Prefs.sp(this).getBoolean("tv_extras", false) ? View.VISIBLE : View.GONE);
        c.addView(extras, Ui.lp(-1, -2));
        updateExtrasLabel();

        TextView tip = Ui.text(this, "Hold an arrow, volume or channel button to repeat. Your phone's volume buttons also change the TV volume here.", 12, Ui.MUTED);
        tip.setGravity(Gravity.CENTER);
        tip.setPadding(Ui.dp(this, 12), Ui.dp(this, 14), Ui.dp(this, 12), Ui.dp(this, 8));
        c.addView(tip, Ui.lp(-1, -2));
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
                if (v >= 0) volRocker.setValue(String.valueOf(v));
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
        extrasToggle.setText(extras.getVisibility() == View.VISIBLE ? "Hide numbers & colour keys  ▴" : "Numbers & colour keys  ▾");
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

    private TvViews.Key key(String icon, String k, boolean repeat) {
        return new TvViews.Key(this, icon, null, k, repeat, this::send);
    }

    private TvViews.Key tap(String icon, Runnable r) {
        TvViews.Key k = new TvViews.Key(this, icon, null, null, false, this::send);
        k.onTap = r;
        return k;
    }

    /** A round key with a small caption underneath. */
    private LinearLayout labelled(TvViews.Key k, String caption) {
        LinearLayout l = Ui.vbox(this);
        l.setGravity(Gravity.CENTER_HORIZONTAL);
        int s = Ui.dp(this, 56);
        l.addView(k, new LinearLayout.LayoutParams(s, s));
        TextView t = Ui.text(this, caption, 11, Ui.MUTED);
        t.setGravity(Gravity.CENTER);
        t.setPadding(0, Ui.dp(this, 5), 0, 0);
        l.addView(t);
        return l;
    }

    /** Evenly spaced row of keys (or captioned keys). */
    private LinearLayout keyRow(int hDp, View... views) {
        LinearLayout r = Ui.hbox(this);
        for (View v : views) {
            LinearLayout cell = Ui.hbox(this);
            cell.setGravity(Gravity.CENTER);
            if (v instanceof TvViews.Key) cell.addView(v, new LinearLayout.LayoutParams(Ui.dp(this, hDp + 8), Ui.dp(this, hDp)));
            else cell.addView(v);
            r.addView(cell, new LinearLayout.LayoutParams(0, -2, 1));
        }
        return r;
    }

    private View gap(int dp) {
        View v = new View(this);
        v.setLayoutParams(Ui.lp(1, Ui.dp(this, dp)));
        return v;
    }
}
