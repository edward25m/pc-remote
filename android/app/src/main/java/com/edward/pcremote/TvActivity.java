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
    // shortcuts
    private LinearLayout shortcutRow;
    private int pendingSc = -1, pendingPick = -2; // pendingPick: -2 none, -1 add new, else shortcut index
    private boolean wantApps, wantSources;
    private static final String[] DEFAULT_SC = {"Spotify", "Browser", "HDMI 3", "YouTube", "Cinejoy", "Sportika"};
    /** Home-screen web shortcuts: they aren't apps, so they open as websites. */
    private static final String[][] WEB_SC = {{"cinejoy", "https://cinejoy.pk/"}, {"sportika", "https://sportika.net/"}};
    private AlertDialog typeDialog;
    private long typeClosedAt;
    private boolean cursorOn;
    private float cAnchorX, cAnchorY;
    private long cLastT;
    private LinearLayout segBox, padBottom;
    private BtWidget bt;
    // laptop / TV touchpad
    private View scroll;
    private LinearLayout padPanel;
    private TextView padBtn, padStatus, padHint, segPc, segTv, kbBtn, cursorBtn, backBtn;
    private View titleBar;
    private KeyboardBar kb;
    private PadTouch touch;
    private boolean padShown, padTv;
    private float tx, ty, tTravel, density;
    private long tDown;
    private int tFingers;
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
        padBtn = Ui.barButton(this, "Mouse", v -> togglePad());
        titleBar = Ui.bar(this);
        Ui.barButton(this, "⋮", v -> menu());
        density = getResources().getDisplayMetrics().density;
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

        // shortcuts (apps / inputs) — long-press one to change or remove it
        body.addView(gap(14));
        shortcutRow = Ui.hbox(this);
        android.widget.HorizontalScrollView hs = new android.widget.HorizontalScrollView(this);
        hs.setHorizontalScrollBarEnabled(false);
        hs.addView(shortcutRow);
        body.addView(hs, Ui.lp(-1, -2));
        fillShortcuts();

        // laptop's Bluetooth speaker: one-tap connect / disconnect
        body.addView(gap(12));
        bt = new BtWidget(this, TvViews.key());
        body.addView(bt.view, Ui.lp(-1, -2));

        // inputs · home · apps
        body.addView(gap(18));
        body.addView(keyRow(64,
                labelled(tap("input", () -> { if (ready()) { wantSources = true; tv.requestSources(); } }), "Inputs"),
                labelled(key("home", "KEY_HOME", false), "Home"),
                labelled(tap("apps", () -> { if (ready()) { wantApps = true; tv.requestApps(); } }), "Apps"),
                labelled(tap("keyboard", this::typeToTv), "Type")));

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

        scroll = (View) c.getParent();
        buildPad((LinearLayout) scroll.getParent());
        if (getIntent().getBooleanExtra("pad", false)) togglePad();
    }

    @Override protected void onResume() {
        super.onResume();
        tv.addListener(this);
        if (TvConn.hasTv(this) && tv.state == TvConn.IDLE) tv.connect();
        render();
        if (tv.state == TvConn.NEED_PIN) askPin(false);
        bt.refresh();
    }

    @Override protected void onPause() {
        if (touch != null) touch.release();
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
            case "apps":
                if (wantApps) { wantApps = false; showApps(data); }
                shortcutData();
                break;
            case "sources":
                if (wantSources) { wantSources = false; showSources(data); }
                shortcutData();
                break;
            case "volume":
                int v = (Integer) data;
                if (v >= 0) volRocker.setValue(String.valueOf(v));
                break;
            case "textbox":
                // a text box opened on the TV (search, browser address bar…): bring up the phone keyboard
                if (data != null && (typeDialog == null || !typeDialog.isShowing())
                        && System.currentTimeMillis() - typeClosedAt > 4000) typeToTv();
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


    // ------------------------------------------------------------------ shortcuts

    private JSONArray loadSc() {
        JSONArray a = null;
        try {
            String j = Prefs.sp(this).getString("tv_shortcuts", null);
            if (j != null) a = new JSONArray(j);
        } catch (Exception ignored) {}
        boolean fresh = a == null;
        if (fresh) {
            a = new JSONArray();
            for (String l : DEFAULT_SC) { JSONObject o = new JSONObject(); try { o.put("label", l); } catch (Exception ignored) {} a.put(o); }
        }
        // Cinejoy and Sportika are web shortcuts on the TV's home screen, not apps: open them as websites (once)
        if (fresh || !Prefs.sp(this).getBoolean("tv_web_v1", false)) {
            for (int i = 0; i < a.length(); i++) {
                JSONObject o = a.optJSONObject(i);
                if (o == null || !o.optString("web").isEmpty()) continue;
                for (String[] w : WEB_SC) if (norm(o.optString("label")).equals(w[0])) {
                    o.remove("app"); o.remove("source");
                    try { o.put("web", w[1]); } catch (Exception ignored) {}
                }
            }
            saveSc(a);
            Prefs.put(this, "tv_web_v1", true);
        }
        return a;
    }

    private void saveSc(JSONArray a) { Prefs.put(this, "tv_shortcuts", a.toString()); }

    private void fillShortcuts() {
        shortcutRow.removeAllViews();
        JSONArray a = loadSc();
        for (int i = 0; i < a.length(); i++) {
            final int idx = i;
            TextView t = chip(a.optJSONObject(i).optString("label"));
            t.setOnClickListener(v -> { Ui.haptic(v); openShortcut(idx); });
            t.setOnLongClickListener(v -> { editShortcut(idx); return true; });
            shortcutRow.addView(t);
        }
        TextView add = chip("+  Add");
        add.setTextColor(Ui.ACCENT_LIGHT);
        add.setOnClickListener(v -> { if (ready()) pickTarget(-1); });
        shortcutRow.addView(add);
    }

    private TextView chip(String label) {
        TextView t = Ui.text(this, label, 14, Ui.TEXT);
        t.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        t.setBackground(Ui.round(this, TvViews.key(), 18));
        t.setPadding(Ui.dp(this, 16), Ui.dp(this, 10), Ui.dp(this, 16), Ui.dp(this, 10));
        t.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
        lp.setMarginEnd(Ui.dp(this, 8));
        t.setLayoutParams(lp);
        return t;
    }

    private void openShortcut(int i) {
        if (!ready()) return;
        JSONObject sc = loadSc().optJSONObject(i);
        if (sc == null) return;
        if (!sc.optString("web").isEmpty()) { tv.openWeb(sc.optString("label"), sc.optString("web")); Ui.toast(this, "Opening " + sc.optString("label")); return; }
        if (sc.optJSONObject("app") != null) { tv.launch(sc.optJSONObject("app")); Ui.toast(this, "Opening " + sc.optString("label")); return; }
        if (sc.optJSONObject("source") != null) { tv.source(sc.optJSONObject("source")); Ui.toast(this, "Switching to " + sc.optString("label")); return; }
        // not linked yet: look it up in the TV's apps and inputs by name
        pendingSc = i;
        Ui.toast(this, "Finding " + sc.optString("label") + " on the TV…");
        tv.requestApps();
        tv.requestSources();
        h.postDelayed(() -> { if (pendingSc == i) resolve(true); }, 4000);
    }

    /** Called whenever a list arrives from the TV. */
    private void shortcutData() {
        if (pendingSc >= 0 && tv.apps != null && tv.sources != null) resolve(false);
        if (pendingPick >= -1 && tv.apps != null && tv.sources != null) {
            int p = pendingPick;
            pendingPick = -2;
            showPicker(p);
        }
    }

    private void resolve(boolean timedOut) {
        int i = pendingSc;
        if (i < 0) return;
        JSONArray a = loadSc();
        JSONObject sc = a.optJSONObject(i);
        if (sc == null) { pendingSc = -1; return; }
        JSONObject[] hit = find(sc.optString("label"));
        if (hit != null) {
            pendingSc = -1;
            link(a, i, hit[0], hit[1], true);
        } else if (timedOut || (tv.apps != null && tv.sources != null)) {
            pendingSc = -1;
            if (tv.apps == null && tv.sources == null) { Ui.toast(this, "The TV didn't send its apps list. Try again."); return; }
            Ui.toast(this, "Couldn't find \"" + sc.optString("label") + "\" on the TV. Pick what it should open.");
            showPicker(i);
        }
    }

    private static String norm(String s) { return s == null ? "" : s.toLowerCase(java.util.Locale.US).replaceAll("[^a-z0-9]", ""); }

    /** {app, null} or {null, source} matching the label, else null. */
    private JSONObject[] find(String label) {
        String n = norm(label);
        if (n.isEmpty()) return null;
        JSONArray src = tv.sources, ap = tv.apps;
        if (src != null) for (int i = 0; i < src.length(); i++) {
            JSONObject o = src.optJSONObject(i);
            if (o != null && (norm(o.optString("displayname")).equals(n) || norm(o.optString("sourcename")).equals(n))) return new JSONObject[]{null, o};
        }
        if (ap != null) {
            for (int i = 0; i < ap.length(); i++) {
                JSONObject o = ap.optJSONObject(i);
                if (o != null && norm(o.optString("name")).equals(n)) return new JSONObject[]{o, null};
            }
            for (int i = 0; i < ap.length(); i++) {
                JSONObject o = ap.optJSONObject(i);
                String m = o == null ? "" : norm(o.optString("name"));
                if (m.length() >= 4 && n.length() >= 4 && (m.contains(n) || n.contains(m))) return new JSONObject[]{o, null};
            }
        }
        return null;
    }

    private void link(JSONArray a, int i, JSONObject app, JSONObject source, boolean open) {
        try {
            JSONObject sc = a.getJSONObject(i);
            sc.remove("app"); sc.remove("source"); sc.remove("web");
            if (app != null) sc.put("app", app);
            if (source != null) sc.put("source", source);
        } catch (Exception ignored) {}
        saveSc(a);
        if (open) openShortcut(i);
    }

    /** i = shortcut to link, or -1 to add a new one. Fetches the lists first if needed. */
    private void pickTarget(int i) {
        pendingPick = i;
        tv.requestApps();
        tv.requestSources();
        h.postDelayed(() -> {
            if (pendingPick == i) { pendingPick = -2; if (tv.apps != null || tv.sources != null) showPicker(i); else Ui.toast(this, "The TV didn't send its apps list. Try again."); }
        }, 4000);
    }

    private void showPicker(int i) {
        if (isFinishing()) return;
        List<String> labels = new ArrayList<>();
        List<JSONObject[]> targets = new ArrayList<>();
        labels.add("🌐  A website…");
        targets.add(null);
        JSONArray ap = tv.apps, src = tv.sources;
        if (src != null) for (int k = 0; k < src.length(); k++) {
            JSONObject o = src.optJSONObject(k);
            if (o == null) continue;
            String n = o.optString("displayname");
            if (n.isEmpty()) n = o.optString("sourcename");
            if (n.isEmpty()) continue;
            labels.add("Input · " + n);
            targets.add(new JSONObject[]{null, o});
        }
        if (ap != null) for (int k = 0; k < ap.length(); k++) {
            JSONObject o = ap.optJSONObject(k);
            if (o == null || o.optString("name").isEmpty()) continue;
            labels.add(o.optString("name"));
            targets.add(new JSONObject[]{o, null});
        }
        JSONArray a = loadSc();
        String title = i < 0 ? "Add a shortcut" : "What should \"" + a.optJSONObject(i).optString("label") + "\" open?";
        new AlertDialog.Builder(this).setTitle(title)
                .setItems(labels.toArray(new String[0]), (d, w) -> {
                    JSONObject[] t = targets.get(w);
                    if (t == null) { askWeb(i); return; }
                    JSONArray arr = loadSc();
                    int idx = i;
                    if (idx < 0) {
                        JSONObject o = new JSONObject();
                        String l = t[0] != null ? t[0].optString("name") : labels.get(w).replace("Input · ", "");
                        try { o.put("label", l); } catch (Exception ignored) {}
                        arr.put(o);
                        idx = arr.length() - 1;
                    }
                    link(arr, idx, t[0], t[1], false);
                    fillShortcuts();
                })
                .setNegativeButton("Cancel", null).show();
    }

    private void editShortcut(int i) {
        JSONArray a = loadSc();
        String label = a.optJSONObject(i).optString("label");
        String[] items = {"Change what it opens", "Open a website instead", "Rename", "Move left", "Remove"};
        new AlertDialog.Builder(this).setTitle(label).setItems(items, (d, w0) -> {
            int w = w0 == 0 ? 0 : w0 == 1 ? -1 : w0 - 1;
            if (w == -1) { askWeb(i); return; }
            if (w == 0) { if (ready()) pickTarget(i); }
            else if (w == 1) {
                EditText e = new EditText(this);
                e.setText(label);
                LinearLayout box = Ui.vbox(this);
                box.setPadding(Ui.dp(this, 20), Ui.dp(this, 8), Ui.dp(this, 20), 0);
                box.addView(e);
                new AlertDialog.Builder(this).setTitle("Rename").setView(box)
                        .setPositiveButton("Save", (d2, w2) -> {
                            JSONArray arr = loadSc();
                            try { arr.getJSONObject(i).put("label", e.getText().toString().trim()); } catch (Exception ignored) {}
                            saveSc(arr);
                            fillShortcuts();
                        }).setNegativeButton("Cancel", null).show();
            } else if (w == 2 && i > 0) {
                JSONArray arr = loadSc(), out = new JSONArray();
                for (int k = 0; k < arr.length(); k++) {
                    if (k == i - 1) out.put(arr.opt(i));
                    if (k != i) out.put(arr.opt(k));
                }
                saveSc(out);
                fillShortcuts();
            } else if (w == 3) {
                JSONArray arr = loadSc(), out = new JSONArray();
                for (int k = 0; k < arr.length(); k++) if (k != i) out.put(arr.opt(k));
                saveSc(out);
                fillShortcuts();
            }
        }).show();
    }

    /** i = shortcut to point at a website, or -1 to add a new website shortcut. */
    private void askWeb(int i) {
        JSONArray a = loadSc();
        JSONObject cur = i >= 0 ? a.optJSONObject(i) : null;
        LinearLayout box = Ui.vbox(this);
        box.setPadding(Ui.dp(this, 20), Ui.dp(this, 8), Ui.dp(this, 20), 0);
        EditText name = new EditText(this);
        name.setHint("Name (e.g. Cinejoy)");
        if (cur != null) name.setText(cur.optString("label"));
        EditText url = new EditText(this);
        url.setHint("Web address (e.g. cinejoy.pk)");
        url.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        if (cur != null) url.setText(cur.optString("web"));
        box.addView(name);
        box.addView(url);
        new AlertDialog.Builder(this).setTitle("Open a website").setView(box)
                .setPositiveButton("Save", (d, w) -> {
                    String u = url.getText().toString().trim();
                    if (u.isEmpty()) return;
                    if (!u.matches("(?i)^[a-z]+://.*")) u = "https://" + u;
                    String n = name.getText().toString().trim();
                    if (n.isEmpty()) n = android.net.Uri.parse(u).getHost() == null ? u : android.net.Uri.parse(u).getHost();
                    JSONArray arr = loadSc();
                    try {
                        JSONObject o = i >= 0 ? arr.getJSONObject(i) : new JSONObject();
                        o.remove("app"); o.remove("source");
                        o.put("label", n);
                        o.put("web", u);
                        if (i < 0) arr.put(o);
                    } catch (Exception ignored) {}
                    saveSc(arr);
                    fillShortcuts();
                })
                .setNegativeButton("Cancel", null).show();
    }

    // ------------------------------------------------------------------ typing on the TV

    /** A text box on the phone: what you type is sent into the text box that's open on the TV. */
    private void typeToTv() {
        if (!ready()) return;
        if (typeDialog != null && typeDialog.isShowing()) return;
        EditText e = new EditText(this);
        e.setHint("Type here, then Send");
        e.setTextSize(18);
        e.setSingleLine(true);
        e.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_SEND);
        LinearLayout box = Ui.vbox(this);
        int p = Ui.dp(this, 20);
        box.setPadding(p, Ui.dp(this, 8), p, 0);
        box.addView(e);
        TextView tip = Ui.text(this, "First select a search bar or text box on the TV (it may open by itself). Then type here and tap Send.", 12, Ui.MUTED);
        tip.setPadding(0, Ui.dp(this, 6), 0, 0);
        box.addView(tip);
        typeDialog = new AlertDialog.Builder(this)
                .setTitle("Type on the TV")
                .setView(box)
                .setPositiveButton("Send", (d, w) -> sendText(e, false))
                .setNeutralButton("Send + OK", (d, w) -> sendText(e, true))
                .setNegativeButton("Close", null)
                .create();
        typeDialog.setOnDismissListener(d -> typeClosedAt = System.currentTimeMillis());
        e.setOnEditorActionListener((v, id, ev) -> { sendText(e, false); typeDialog.dismiss(); return true; });
        typeDialog.getWindow().setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE);
        typeDialog.show();
        e.requestFocus();
    }

    private void sendText(EditText e, boolean thenOk) {
        String s = e.getText().toString();
        if (!s.isEmpty() && tv.isConnected()) tv.text(s);
        if (thenOk) h.postDelayed(() -> send("KEY_OK"), 400);
    }

    // ------------------------------------------------------------------ touchpad (laptop or TV)

    @SuppressLint("ClickableViewAccessibility")
    private void buildPad(LinearLayout root) {
        kb = new KeyboardBar(this);
        root.addView(kb.inputView, 1, Ui.lp(-1, -2));

        padPanel = Ui.vbox(this);
        int p = Ui.dp(this, 14);
        padPanel.setPadding(p, p, p, p);
        padPanel.setVisibility(View.GONE);

        // which device the pad controls
        LinearLayout seg = Ui.hbox(this);
        segBox = seg;
        seg.setBackground(Ui.round(this, TvViews.key(), 22));
        int sp = Ui.dp(this, 4);
        seg.setPadding(sp, sp, sp, sp);
        segPc = Ui.text(this, "Laptop", 15, Ui.TEXT);
        segTv = Ui.text(this, "TV", 15, Ui.TEXT);
        for (TextView t : new TextView[]{segPc, segTv}) {
            t.setGravity(Gravity.CENTER);
            t.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            seg.addView(t, new LinearLayout.LayoutParams(0, Ui.dp(this, 40), 1));
        }
        segPc.setOnClickListener(v -> setPadTarget(false));
        segTv.setOnClickListener(v -> setPadTarget(true));
        padPanel.addView(seg, Ui.lp(-1, -2));

        padStatus = Ui.text(this, "", 13, Ui.MUTED);
        padStatus.setGravity(Gravity.CENTER);
        padStatus.setPadding(0, Ui.dp(this, 8), 0, Ui.dp(this, 8));
        padPanel.addView(padStatus, Ui.lp(-1, -2));

        android.widget.FrameLayout padView = new android.widget.FrameLayout(this);
        padView.setBackground(Ui.round(this, TvViews.body(), 24));
        if (!Ui.night) padView.setElevation(Ui.dp(this, 2));
        padHint = Ui.text(this, "", 13, Ui.MUTED);
        padHint.setGravity(Gravity.CENTER);
        padHint.setPadding(Ui.dp(this, 12), 0, Ui.dp(this, 12), Ui.dp(this, 16));
        padView.addView(padHint, new android.widget.FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM));
        padPanel.addView(padView, new LinearLayout.LayoutParams(-1, 0, 1));
        touch = new PadTouch(this, padView, on -> { if (!padTv) padHint.setText(on ? "Holding · move to drag · tap to drop" : pcHint()); });
        padView.setOnTouchListener((v, e) -> {
            if (e.getActionMasked() == MotionEvent.ACTION_DOWN) v.getParent().requestDisallowInterceptTouchEvent(true);
            if (padTv) tvPad(e); else touch.onTouch(e);
            return true;
        });

        LinearLayout bottom = Ui.hbox(this);
        padBottom = bottom;
        bottom.setPadding(0, Ui.dp(this, 10), 0, 0);
        kbBtn = Ui.button(this, "⌨  Keyboard", Ui.ACCENT, v -> { if (padTv) typeToTv(); else kb.toggle(); });
        cursorBtn = Ui.button(this, "TV cursor", Ui.CARD2, v -> {
            if (!ready()) return;
            tv.cursorMode();
            cursorOn = !cursorOn;
            styleCursor();
            Ui.toast(this, cursorOn ? "TV cursor on: slide on the pad to move it (faster slides go further), tap to click."
                    : "TV cursor off: swipes are arrow keys again.");
        });
        backBtn = Ui.button(this, "Back", Ui.CARD2, v -> send("KEY_RETURNS"));
        LinearLayout.LayoutParams l1 = new LinearLayout.LayoutParams(0, Ui.dp(this, 52), 1);
        l1.setMarginEnd(Ui.dp(this, 10));
        LinearLayout.LayoutParams l0 = new LinearLayout.LayoutParams(0, Ui.dp(this, 52), 1);
        l0.setMarginEnd(Ui.dp(this, 10));
        bottom.addView(kbBtn, l0);
        bottom.addView(cursorBtn, l1);
        bottom.addView(backBtn, new LinearLayout.LayoutParams(0, Ui.dp(this, 52), 1));
        padPanel.addView(bottom, Ui.lp(-1, -2));

        root.addView(padPanel, new LinearLayout.LayoutParams(-1, 0, 1));
        root.addView(kb.keysView, Ui.lp(-1, -2));
        // while typing to the laptop, only the touchpad stays so it keeps a usable size
        kb.setOnShown(on -> {
            int vis = on ? View.GONE : View.VISIBLE;
            titleBar.setVisibility(vis);
            segBox.setVisibility(vis);
            padStatus.setVisibility(vis);
            padBottom.setVisibility(vis);
            padHint.setVisibility(vis);
        });
        padTv = Prefs.sp(this).getBoolean("tv_pad_tv", false);
        setPadTarget(padTv);
    }

    private String pcHint() { return "Tap = click  ·  2-finger tap = right-click\n2 fingers = scroll  ·  Hold = pick up, tap again = drop"; }

    private void togglePad() {
        padShown = !padShown;
        scroll.setVisibility(padShown ? View.GONE : View.VISIBLE);
        padPanel.setVisibility(padShown ? View.VISIBLE : View.GONE);
        padBtn.setText(padShown ? "Remote" : "Mouse");
        if (!padShown) { kb.hide(); touch.release(); }
        updatePad();
    }

    private void setPadTarget(boolean tvMode) {
        if (padTv != tvMode && touch != null) touch.release();
        padTv = tvMode;
        Prefs.put(this, "tv_pad_tv", tvMode);
        Ui.setBg(segPc, tvMode ? TvViews.key() : Ui.ACCENT, 18);
        Ui.setBg(segTv, tvMode ? Ui.ACCENT : TvViews.key(), 18);
        segPc.setTextColor(tvMode ? Ui.TEXT : Ui.WHITE);
        segTv.setTextColor(tvMode ? Ui.WHITE : Ui.TEXT);
        if (tvMode && kb.isShown()) kb.hide();
        kbBtn.setText(tvMode ? "⌨  Type" : "⌨  Keyboard");
        cursorBtn.setVisibility(tvMode ? View.VISIBLE : View.GONE);
        backBtn.setVisibility(tvMode ? View.VISIBLE : View.GONE);
        styleCursor();
        updatePad();
    }

    private void styleCursor() {
        if (cursorBtn == null) return;
        cursorBtn.setText(cursorOn ? "Cursor ON" : "TV cursor");
        Ui.setBg(cursorBtn, cursorOn ? Ui.ACCENT : Ui.CARD2, 14);
        cursorBtn.setTextColor(cursorOn ? Ui.WHITE : Ui.TEXT);
        if (padTv) padHint.setText(cursorOn ? "Slide = move the TV cursor  ·  Tap = click  ·  2-finger tap = Back"
                : "Swipe = arrows  ·  Tap = OK  ·  2-finger tap = Back");
        else padHint.setText(pcHint());
    }

    private void updatePad() {
        if (padStatus == null) return;
        if (padTv) padStatus.setText(tv.isConnected() ? "Controlling the TV" : "Not connected to the TV");
        else padStatus.setText(conn.isConnected() ? "Controlling " + conn.pcName()
                : "Not connected to the laptop. Connect it from the home screen first.");
    }

    /** TV mode: each short swipe sends one arrow; tap = OK; two-finger tap = Back. */
    private void tvPad(MotionEvent e) {
        if (cursorOn) { tvCursor(e); return; }
        float step = 30 * density;
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                tx = e.getX(); ty = e.getY(); tTravel = 0; tFingers = 1; tDown = System.currentTimeMillis();
                break;
            case MotionEvent.ACTION_POINTER_DOWN:
                tFingers = Math.max(tFingers, e.getPointerCount());
                break;
            case MotionEvent.ACTION_MOVE: {
                if (e.getPointerCount() > 1) break;
                float dx = e.getX() - tx, dy = e.getY() - ty;
                if (Math.abs(dx) >= step && Math.abs(dx) >= Math.abs(dy)) {
                    send(dx > 0 ? "KEY_RIGHT" : "KEY_LEFT");
                    Ui.haptic(padPanel);
                    tTravel += Math.abs(dx); tx = e.getX(); ty = e.getY();
                } else if (Math.abs(dy) >= step) {
                    send(dy > 0 ? "KEY_DOWN" : "KEY_UP");
                    Ui.haptic(padPanel);
                    tTravel += Math.abs(dy); tx = e.getX(); ty = e.getY();
                }
                break;
            }
            case MotionEvent.ACTION_UP: {
                boolean tap = tTravel == 0 && Math.hypot(e.getX() - tx, e.getY() - ty) < 12 * density
                        && System.currentTimeMillis() - tDown < 350;
                if (tap) { Ui.haptic(padPanel); send(tFingers >= 2 ? "KEY_RETURNS" : "KEY_OK"); }
                break;
            }
        }
    }

    /**
     * TV cursor mode: the TV moves its browser cursor a small step per arrow, so the pad sends arrows in
     * small steps, both directions at once for diagonals, and more of them the faster you slide.
     */
    private void tvCursor(MotionEvent e) {
        float step = 9 * density;
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                cAnchorX = tx = e.getX(); cAnchorY = ty = e.getY(); tTravel = 0; tFingers = 1;
                tDown = cLastT = System.currentTimeMillis();
                break;
            case MotionEvent.ACTION_POINTER_DOWN:
                tFingers = Math.max(tFingers, e.getPointerCount());
                break;
            case MotionEvent.ACTION_MOVE: {
                if (e.getPointerCount() > 1) break;
                long now = System.currentTimeMillis();
                float dx = e.getX() - cAnchorX, dy = e.getY() - cAnchorY;
                float dist = (float) Math.hypot(e.getX() - tx, e.getY() - ty) / density;
                float speed = dist / Math.max(1, now - cLastT); // dp per ms
                tx = e.getX(); ty = e.getY(); cLastT = now;
                int mult = speed > 1.6f ? 3 : speed > 0.7f ? 2 : 1;
                int nx = (int) (Math.abs(dx) / step), ny = (int) (Math.abs(dy) / step);
                if (nx > 0) {
                    for (int k = 0; k < Math.min(nx * mult, 6); k++) tv.key(dx > 0 ? "KEY_RIGHT" : "KEY_LEFT");
                    cAnchorX += Math.signum(dx) * nx * step;
                    tTravel += nx;
                }
                if (ny > 0) {
                    for (int k = 0; k < Math.min(ny * mult, 6); k++) tv.key(dy > 0 ? "KEY_DOWN" : "KEY_UP");
                    cAnchorY += Math.signum(dy) * ny * step;
                    tTravel += ny;
                }
                break;
            }
            case MotionEvent.ACTION_UP: {
                boolean tap = tTravel == 0 && System.currentTimeMillis() - tDown < 350;
                if (tap && ready()) { Ui.haptic(padPanel); tv.key(tFingers >= 2 ? "KEY_RETURNS" : "KEY_OK"); }
                break;
            }
        }
    }

    // ------------------------------------------------------------------ phone volume keys → TV

    @Override public void onBackPressed() {
        if (kb != null && kb.isShown()) kb.hide();
        else if (padShown) togglePad();
        else super.onBackPressed();
    }

    @Override public void onState(int st) {
        super.onState(st);
        updatePad();
        bt.onState(st);
    }

    @Override public void onMessage(String t, JSONObject m) {
        super.onMessage(t, m);
        bt.onMessage(t, m);
    }

    @Override public boolean dispatchKeyEvent(KeyEvent e) {
        int k = e.getKeyCode();
        if ((k == KeyEvent.KEYCODE_VOLUME_UP || k == KeyEvent.KEYCODE_VOLUME_DOWN) && tv.isConnected() && !(padShown && !padTv)) {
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
