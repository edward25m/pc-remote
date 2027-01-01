package com.edward.pcremote;

import android.annotation.SuppressLint;
import android.content.Intent;
import android.graphics.Typeface;
import android.os.Bundle;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.PopupWindow;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.List;

/**
 * Full-screen touchpad, for the laptop or (opened with Mouse on the TV remote) the TV. ⇄ TV in the top bar opens the full TV remote.
 *  Top bar: back · title · power (laptop) · ⇄ TV / ⇄ PC · Bluetooth (laptop speaker, or the TV's Bluetooth steps on the TV side).
 *  Two short rows with the arrow keys on the right:
 *    laptop: media keys / website buttons (PotPlayer subtitle buttons while it's open); top-right ⌘ opens the shortcuts pop-up
 *    TV:     play, volume… / Back, Home, Menu, TV cursor; top-right OK
 *  Touchpad, the number pad when open, and the bottom buttons [number pad] [keyboard].
 * A tap that lands in a text box on the laptop opens the keyboard by itself (the PC's TextFocus tells us).
 * While the keyboard is open, everything except the touchpad steps aside so the pad stays big.
 */
public class TouchpadActivity extends BaseActivity implements TvConn.Listener {
    /** Height of the two short rows at the top and the gap between them, in dp. */
    private static final int ROW = 38, GAP = 6, ARROW_W = 46;

    private KeyboardBar kb;
    private LinearLayout top, media, subs, tvMedia, tvRow, numpad, tvNumpad, bottom, tvBtView;
    private IconKey numBtn, kbBtn, powerBtn, cmdBtn, okBtn, cursorBtn;
    private FrameLayout pad;
    private View bar;
    private TextView title, modeBtn, padHint;

    private PadTouch touch;
    private TvPad tvPad;
    private TvConn tv;
    private BtWidget bt;
    private SiteRow sites;
    private PopupWindow shortcuts;
    private boolean typing, potOpen, tvMode;

    @SuppressLint("ClickableViewAccessibility")
    @Override protected void onCreate(Bundle b) {
        tvMode = getIntent().getBooleanExtra("tv", false); // opens on the laptop unless asked for the TV
        needsConnection = !tvMode;
        super.onCreate(b);
        tv = TvConn.get();
        tv.init(this);
        LinearLayout c = Ui.screen(this, "Mouse", false);
        c.setPadding(Ui.dp(this, 10), Ui.dp(this, 10), Ui.dp(this, 10), Ui.dp(this, 10));
        LinearLayout root = (LinearLayout) c.getParent();
        LinearLayout topBar = Ui.bar(this);
        bar = topBar;
        title = (TextView) topBar.getChildAt(1);
        kb = new KeyboardBar(this);
        root.addView(kb.inputView, 1, Ui.lp(-1, -2)); // what you type shows at the top

        // the laptop's power choices
        powerBtn = new IconKey(this, "power", null);
        powerBtn.colors(Ui.CARD2, Ui.TEXT);
        powerBtn.iconDp = 21;
        powerBtn.radiusDp = 20;
        powerBtn.fireOnUp = true;
        powerBtn.onTap = () -> PowerMenu.show(this, powerBtn);
        powerBtn.setContentDescription("Power: shut down, restart, sleep…");
        LinearLayout.LayoutParams pl = new LinearLayout.LayoutParams(Ui.dp(this, 40), Ui.dp(this, 40));
        pl.setMarginEnd(Ui.dp(this, 6));
        topBar.addView(powerBtn, pl);

        // ⇄ switch: shows where you'd go (TV while on the laptop, PC while on the TV)
        modeBtn = Ui.text(this, "", 14, Ui.TEXT);
        modeBtn.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        modeBtn.setGravity(Gravity.CENTER);
        modeBtn.setPadding(Ui.dp(this, 14), 0, Ui.dp(this, 14), 0);
        Ui.setBg(modeBtn, Ui.CARD2, 20);
        modeBtn.setOnClickListener(v -> { Ui.haptic(v); setMode(!tvMode); });
        LinearLayout.LayoutParams ml = new LinearLayout.LayoutParams(-2, Ui.dp(this, 40));
        ml.setMarginEnd(Ui.dp(this, 6));
        topBar.addView(modeBtn, ml);

        // the laptop's Bluetooth speaker (hidden if none are paired)
        bt = new BtWidget(this);
        LinearLayout.LayoutParams btl = new LinearLayout.LayoutParams(-2, Ui.dp(this, 40));
        btl.setMarginEnd(Ui.dp(this, 4));
        topBar.addView(bt.view, btl);

        // the TV's Bluetooth: replays your recorded steps (Settings → TV Bluetooth steps)
        tvBtView = buildTvBt();
        topBar.addView(tvBtView, new LinearLayout.LayoutParams(-2, Ui.dp(this, 40)));

        // Top block (two short rows), arrow keys on the right:
        //   [ media keys                       ] [ ↑ ] [ ⌘ / OK ]
        //   [ websites / subtitle / TV buttons ] [ ← ] [ ↓ ] [ → ]
        LinearLayout row1 = Ui.hbox(this), row2 = Ui.hbox(this);
        media = Ui.hbox(this);
        mediaKey(media, "prev", false, () -> conn.keysPlain(Keys.PREV)).setContentDescription("Previous");
        mediaKey(media, "playpause", false, () -> conn.keysPlain(Keys.PLAY)).setContentDescription("Play / pause");
        mediaKey(media, "next", false, () -> conn.keysPlain(Keys.NEXT)).setContentDescription("Next");
        mediaKey(media, "voldown", true, () -> conn.keysPlain(Keys.VOLDOWN)).setContentDescription("Volume down");
        mediaKey(media, "mute", false, () -> conn.keysPlain(Keys.MUTE)).setContentDescription("Mute");
        mediaKey(media, "volup", true, () -> conn.keysPlain(Keys.VOLUP)).setContentDescription("Volume up");
        spaceRow(media);
        row1.addView(media, new LinearLayout.LayoutParams(0, -1, 1));

        tvMedia = Ui.hbox(this);
        String[][] tm = {{"rew", "KEY_BACK"}, {"play", "KEY_PLAY"}, {"pause", "KEY_PAUSE"}, {"ff", "KEY_FORWARDS"},
                {"voldown", "KEY_VOLUMEDOWN"}, {"mute", "KEY_MUTE"}, {"volup", "KEY_VOLUMEUP"}};
        for (String[] k : tm) mediaKey(tvMedia, k[0], k[0].startsWith("vol"), () -> tvKey(k[1])).setContentDescription(k[0]);
        spaceRow(tvMedia);
        row1.addView(tvMedia, new LinearLayout.LayoutParams(0, -1, 1));

        row1.addView(arrowKey("up", Keys.UP, "KEY_UP"), arrowLp());

        // top-right: ⌘ shortcuts (laptop), OK on the TV
        FrameLayout slot = new FrameLayout(this);
        cmdBtn = smallKey("cmd", null);
        cmdBtn.fireOnUp = true;
        cmdBtn.onTap = () -> { QuickKeys.releaseNow(); shortcuts = QuickKeys.popup(this, cmdBtn); };
        cmdBtn.setContentDescription("Shortcuts");
        okBtn = new IconKey(this, null, "OK");
        okBtn.colors(Ui.CARD2, Ui.TEXT);
        okBtn.textSp = 13;
        okBtn.radiusDp = 11;
        okBtn.onTap = () -> tvKey("KEY_OK");
        for (View v : new View[]{cmdBtn, okBtn}) slot.addView(v, new FrameLayout.LayoutParams(-1, -1));
        row1.addView(slot, arrowLp());

        sites = new SiteRow(this); // website buttons, unless PotPlayer is open
        row2.addView(sites.view, new LinearLayout.LayoutParams(0, -1, 1));
        subs = Ui.hbox(this); // PotPlayer buttons (Settings → PotPlayer buttons), only while it's open
        row2.addView(subs, new LinearLayout.LayoutParams(0, -1, 1));
        tvRow = Ui.hbox(this);
        tvRowKey("back", "KEY_RETURNS", "Back");
        tvRowKey("home", "KEY_HOME", "Home");
        tvRowKey("menu", "KEY_MENU", "Menu");
        cursorBtn = smallKey("cursor", this::toggleCursor);
        cursorBtn.setContentDescription("TV cursor");
        tvRow.addView(cursorBtn, new LinearLayout.LayoutParams(0, -1, 1));
        spaceRow(tvRow);
        row2.addView(tvRow, new LinearLayout.LayoutParams(0, -1, 1));
        row2.addView(arrowKey("left", Keys.LEFT, "KEY_LEFT"), arrowLp());
        row2.addView(arrowKey("down", Keys.DOWN, "KEY_DOWN"), arrowLp());
        row2.addView(arrowKey("right", Keys.RIGHT, "KEY_RIGHT"), arrowLp());

        top = Ui.vbox(this);
        top.addView(row1, new LinearLayout.LayoutParams(-1, Ui.dp(this, ROW)));
        LinearLayout.LayoutParams r2 = new LinearLayout.LayoutParams(-1, Ui.dp(this, ROW));
        r2.topMargin = Ui.dp(this, GAP);
        top.addView(row2, r2);
        LinearLayout.LayoutParams tl = Ui.lp(-1, -2);
        tl.bottomMargin = Ui.dp(this, 8);
        c.addView(top, tl);

        // the touchpad
        pad = new FrameLayout(this);
        pad.setBackground(Ui.round(this, Ui.CARD, 22));
        if (!Ui.night) pad.setElevation(Ui.dp(this, 1.5f));
        padHint = Ui.text(this, "", 13, Ui.MUTED);
        padHint.setGravity(Gravity.CENTER);
        padHint.setPadding(Ui.dp(this, 12), 0, Ui.dp(this, 12), Ui.dp(this, 14));
        pad.addView(padHint, new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM));
        c.addView(pad, new LinearLayout.LayoutParams(-1, 0, 1));
        touch = new PadTouch(this, pad, on -> { });
        touch.onLeftTap = () -> { wasText = false; kb.cursorMoved(); if (Prefs.autoKeyboard(this)) conn.send(Conn.msg("tf_q")); }; // was it in a text box?
        tvPad = new TvPad(pad);
        pad.setOnTouchListener((v, e) -> {
            if (e.getActionMasked() == MotionEvent.ACTION_DOWN && tvMode && !tv.isConnected()) tvReady();
            if (tvMode) tvPad.onTouch(e); else touch.onTouch(e);
            return true;
        });

        // number pads, folded away until their button is tapped
        numpad = buildNumpad();
        c.addView(numpad, Ui.lp(-1, -2));
        tvNumpad = buildTvNumpad();
        c.addView(tvNumpad, Ui.lp(-1, -2));

        // bottom buttons: number pad · keyboard
        bottom = Ui.hbox(this);
        bottom.setPadding(0, Ui.dp(this, 10), 0, 0);
        numBtn = bottomKey("keypad", v -> setNumpad(!numpadOpen()));
        numBtn.setContentDescription("Number pad");
        kbBtn = bottomKey("kbd", v -> { if (tvMode) TvType.show(this); else kb.toggle(); });
        kbBtn.colors(Ui.CARD2, Ui.TEXT);
        kbBtn.setContentDescription("Keyboard");
        c.addView(bottom, Ui.lp(-1, -2));

        root.addView(kb.keysView, Ui.lp(-1, -2)); // special keys sit just above the phone keyboard
        kb.setOnShown(on -> { typing = on; layoutParts(); });

        buildSubs();
        layoutParts();
        if (!tvMode && getIntent().getBooleanExtra("keyboard", false)) kb.show();
    }

    // ---------------- laptop ⇄ TV ----------------

    /** ⇄ TV opens the full TV remote in place of this page; ⇄ PC (from the TV touchpad) comes back to the laptop. */
    private void setMode(boolean toTv) {
        touch.release();
        tvPad.release();
        if (kb.isShown()) kb.hide();
        if (toTv) {
            startActivity(new Intent(this, TvActivity.class).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_NO_ANIMATION));
            finish();
            overridePendingTransition(0, 0);
            return;
        }
        tvMode = false;
        needsConnection = true;
        if (!conn.isConnected()) Ui.toast(this, "Not connected to the laptop");
        layoutParts();
    }

    /** Shows the parts that belong to the laptop or the TV side, and hides the rest while typing. */
    private void layoutParts() {
        boolean on = numpadOpen();
        int vis = typing ? View.GONE : View.VISIBLE;
        bar.setVisibility(vis);
        top.setVisibility(vis);
        bottom.setVisibility(vis);
        title.setText(tvMode ? "TV" : "Mouse");
        modeBtn.setText(tvMode ? "⇄  PC" : "⇄  TV");
        modeBtn.setContentDescription(tvMode ? "Switch to the laptop" : "Switch to the TV");
        bt.setHidden(tvMode);
        powerBtn.setVisibility(tvMode ? View.GONE : View.VISIBLE);
        tvBtView.setVisibility(tvMode ? View.VISIBLE : View.GONE);
        media.setVisibility(tvMode ? View.GONE : View.VISIBLE);
        tvMedia.setVisibility(tvMode ? View.VISIBLE : View.GONE);
        tvRow.setVisibility(tvMode ? View.VISIBLE : View.GONE);
        updatePot();
        numpad.setVisibility(!typing && on && !tvMode ? View.VISIBLE : View.GONE);
        tvNumpad.setVisibility(!typing && on && tvMode ? View.VISIBLE : View.GONE);
        numBtn.colors(on ? Ui.ACCENT : Ui.CARD2, on ? Ui.WHITE : Ui.TEXT);
        styleCursor();
    }

    private void styleCursor() {
        cursorBtn.colors(Ui.CARD, tvPad.cursor ? Ui.ACCENT_LIGHT : Ui.TEXT);
        padHint.setVisibility(tvMode ? View.VISIBLE : View.GONE);
        padHint.setText(tvPad.cursor ? "Slide = move the TV cursor (faster goes further)\nTap = click  ·  2-finger tap = Back"
                : "Swipe = arrows  ·  swipe and hold = keep going\nTap = OK  ·  2-finger tap = Back");
    }

    private void toggleCursor() {
        if (!tvReady()) return;
        tv.cursorMode();
        tvPad.cursor = !tvPad.cursor;
        styleCursor();
        Ui.toast(this, tvPad.cursor ? "TV cursor on (works in the TV browser)" : "TV cursor off: swipes are arrows again");
    }

    private boolean tvReady() {
        if (tv.isConnected()) return true;
        if (!TvConn.hasTv(this)) { startActivity(new Intent(this, TvSetupActivity.class)); return false; }
        Ui.toast(this, tv.state == TvConn.CONNECTING ? "Still connecting to the TV…" : "Not connected to the TV");
        if (tv.state == TvConn.IDLE) tv.connect();
        return false;
    }

    private void tvKey(String k) { if (tvReady()) tv.key(k); }

    private LinearLayout buildTvBt() {
        LinearLayout v = Ui.hbox(this);
        v.setPadding(Ui.dp(this, 6), 0, Ui.dp(this, 14), 0);
        Ui.setBg(v, Ui.CARD2, 20);
        TvViews.Key icon = new TvViews.Key(this, "bt", null, null, false, null);
        icon.fill = 0;
        icon.fillDown = 0;
        icon.iconDp = 20;
        icon.onTap = this::tvBluetooth;
        v.addView(icon, new LinearLayout.LayoutParams(Ui.dp(this, 30), Ui.dp(this, 30)));
        TextView t = Ui.text(this, "Bluetooth", 14, Ui.TEXT);
        t.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        v.addView(t, new LinearLayout.LayoutParams(-2, -2));
        v.setContentDescription("Turn the TV's Bluetooth on or off. Hold to change the steps.");
        v.setOnClickListener(x -> { Ui.haptic(x); tvBluetooth(); });
        v.setOnLongClickListener(x -> { startActivity(new Intent(this, TvBtActivity.class)); return true; });
        return v;
    }

    private void tvBluetooth() {
        if (!TvBt.has(this)) {
            Ui.toast(this, "First show the app how you switch the TV's Bluetooth");
            startActivity(new Intent(this, TvBtActivity.class));
            return;
        }
        if (!tvReady()) return;
        if (TvBt.running()) { Ui.toast(this, "Still switching…"); return; }
        if (TvBt.run(this)) Ui.toast(this, "Switching the TV's Bluetooth…");
    }

    // ---------------- top rows ----------------

    private IconKey mediaKey(LinearLayout row, String icon, boolean repeat, Runnable r) {
        IconKey k = smallKey(icon, r);
        k.repeat = repeat;
        row.addView(k, new LinearLayout.LayoutParams(0, -1, 1));
        return k;
    }

    private void tvRowKey(String icon, String key, String desc) {
        IconKey k = smallKey(icon, () -> tvKey(key));
        k.setContentDescription(desc);
        tvRow.addView(k, new LinearLayout.LayoutParams(0, -1, 1));
    }

    /** A short button for the top rows. */
    private IconKey smallKey(String icon, Runnable r) {
        IconKey k = new IconKey(this, icon, null);
        k.colors(Ui.CARD, Ui.TEXT);
        k.iconDp = 20;
        k.radiusDp = 11;
        k.strokeDp = 2f;
        k.onTap = () -> { QuickKeys.releaseNow(); r.run(); };
        return k;
    }

    /** ↑ ← ↓ →: they repeat while held, on the laptop or the TV. */
    private IconKey arrowKey(String icon, int vk, String tvk) {
        IconKey k = smallKey(icon, () -> { if (tvMode) tvKey(tvk); else conn.keys(vk); });
        k.colors(Ui.CARD2, Ui.TEXT);
        k.iconDp = 22;
        k.strokeDp = 2.4f;
        k.repeat = true;
        k.setContentDescription(icon + " arrow");
        return k;
    }

    private LinearLayout.LayoutParams arrowLp() {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(Ui.dp(this, ARROW_W), -1);
        lp.setMarginStart(Ui.dp(this, GAP));
        return lp;
    }

    /** Gaps between the visible buttons of a row (hidden ones take no room, the rest share the width). */
    private void spaceRow(LinearLayout row) {
        View last = null;
        for (int i = 0; i < row.getChildCount(); i++) if (row.getChildAt(i).getVisibility() != View.GONE) last = row.getChildAt(i);
        for (int i = 0; i < row.getChildCount(); i++) {
            View v = row.getChildAt(i);
            LinearLayout.LayoutParams lp = (LinearLayout.LayoutParams) v.getLayoutParams();
            lp.setMarginEnd(v == last ? 0 : Ui.dp(this, 5));
            v.setLayoutParams(lp);
        }
    }

    // ---------------- PotPlayer ----------------

    private void subtitleSearch() { potKeys(Prefs.potSearch(this), "subtitle search"); }

    /** Sends a PotPlayer shortcut; the PC brings PotPlayer to the front first. */
    private void potKeys(String combo, String what) {
        List<Integer> vks = Keys.parse(combo);
        if (vks == null) { Ui.toast(this, "Set a shortcut for " + what + " in Settings → PotPlayer buttons"); return; }
        JSONArray a = new JSONArray();
        for (int v : vks) a.put(v);
        conn.send(Conn.msg("pot_keys", "vks", a));
    }

    private void buildSubs() {
        subs.removeAllViews();
        IconKey cc = smallKey("cc", this::subtitleSearch);
        cc.colors(Ui.CARD2, Ui.ACCENT_LIGHT);
        cc.setContentDescription("Search subtitles (PotPlayer)");
        subs.addView(cc, new LinearLayout.LayoutParams(Ui.dp(this, 40), -1));
        JSONArray btns = Prefs.potButtons(this);
        for (int i = 0; i < btns.length(); i++) {
            JSONObject o = btns.optJSONObject(i);
            if (o == null) continue;
            String label = o.optString("label"), keys = o.optString("keys");
            IconKey k = new IconKey(this, null, label.isEmpty() ? keys : label);
            k.colors(Ui.CARD2, Ui.ACCENT_LIGHT);
            k.textSp = 13;
            k.radiusDp = 11;
            k.onTap = () -> potKeys(keys, "\"" + label + "\"");
            subs.addView(k, new LinearLayout.LayoutParams(0, -1, 1));
        }
        spaceRow(subs);
        updatePot();
    }

    /** Left of the ← key: website buttons, or PotPlayer's while it's open. */
    private void updatePot() {
        boolean pot = potOpen && conn.isConnected() && Prefs.potRow(this);
        subs.setVisibility(!tvMode && pot ? View.VISIBLE : View.GONE);
        sites.view.setVisibility(!tvMode && !pot ? View.VISIBLE : View.GONE);
        cmdBtn.setVisibility(tvMode ? View.GONE : View.VISIBLE);
        okBtn.setVisibility(tvMode ? View.VISIBLE : View.GONE);
    }

    // ---------------- number pads ----------------

    private boolean numpadOpen() {
        String p = Prefs.sp(this).getString("pad_panel", null);
        if (p == null) return Prefs.sp(this).getBoolean("numpad_open", false); // from older versions
        return p.equals("num");
    }

    private void setNumpad(boolean on) {
        Prefs.put(this, "pad_panel", on ? "num" : "");
        layoutParts();
    }

    private IconKey bottomKey(String icon, View.OnClickListener l) {
        IconKey k = new IconKey(this, icon, null);
        k.iconDp = 32;
        k.strokeDp = 2.2f;
        k.radiusDp = 14;
        k.onTap = () -> l.onClick(k);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, Ui.dp(this, 56), 1);
        if (bottom.getChildCount() > 0) lp.setMarginStart(Ui.dp(this, 10));
        bottom.addView(k, lp);
        return k;
    }

    private LinearLayout buildNumpad() {
        LinearLayout box = Ui.vbox(this);
        box.setPadding(0, Ui.dp(this, 8), 0, 0);
        // F1–F12 in two rows of six
        for (int r = 0; r < 2; r++) {
            LinearLayout line = Ui.hbox(this);
            for (int i = 0; i < 6; i++) {
                int n = r * 6 + i + 1;
                TextView t = padKey("F" + n, 14, Ui.ACCENT_LIGHT, () -> conn.keys(Keys.F1 + n - 1));
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, Ui.dp(this, 38), 1);
                if (i < 5) lp.setMarginEnd(Ui.dp(this, 6));
                line.addView(t, lp);
            }
            LinearLayout.LayoutParams ll = Ui.lp(-1, -2);
            ll.bottomMargin = Ui.dp(this, 6);
            box.addView(line, ll);
        }
        // phone order: 1 2 3 on top, 0 in the middle below 7 8 9
        String[][] rows = {{"1", "2", "3", "⌫"}, {"4", "5", "6", "−"}, {"7", "8", "9", "+"}, {".", "0", "Tab", "↵"}};
        for (String[] r : rows) {
            LinearLayout line = Ui.hbox(this);
            for (int i = 0; i < r.length; i++) {
                String k = r[i];
                boolean side = i == 3 || k.equals("Tab") || k.equals(".");
                TextView t = padKey(k, k.length() > 1 ? 15 : 20, side ? Ui.ACCENT_LIGHT : Ui.TEXT, () -> numKey(k));
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, Ui.dp(this, 44), 1);
                if (i < r.length - 1) lp.setMarginEnd(Ui.dp(this, 6));
                line.addView(t, lp);
            }
            LinearLayout.LayoutParams ll = Ui.lp(-1, -2);
            ll.bottomMargin = Ui.dp(this, 6);
            box.addView(line, ll);
        }
        return box;
    }

    /** The TV's number keys and colour keys. */
    private LinearLayout buildTvNumpad() {
        LinearLayout box = Ui.vbox(this);
        box.setPadding(0, Ui.dp(this, 8), 0, 0);
        String[][] rows = {{"1", "2", "3"}, {"4", "5", "6"}, {"7", "8", "9"}, {"·", "0", "CC"}};
        for (String[] r : rows) {
            LinearLayout line = Ui.hbox(this);
            for (int i = 0; i < r.length; i++) {
                String t = r[i];
                String k = t.equals("·") ? "KEY_CHANNELDOT" : t.equals("CC") ? "KEY_SUBTITLE" : "KEY_" + t;
                TextView v = padKey(t, t.length() > 1 ? 15 : 20, t.length() > 1 || t.equals("·") ? Ui.ACCENT_LIGHT : Ui.TEXT, () -> tvKey(k));
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, Ui.dp(this, 44), 1);
                if (i < r.length - 1) lp.setMarginEnd(Ui.dp(this, 6));
                line.addView(v, lp);
            }
            LinearLayout.LayoutParams ll = Ui.lp(-1, -2);
            ll.bottomMargin = Ui.dp(this, 6);
            box.addView(line, ll);
        }
        LinearLayout colours = Ui.hbox(this);
        int[] cols = {0xFFE57373, 0xFF81C784, 0xFFFFD54F, 0xFF7986CB};
        String[] ck = {"KEY_RED", "KEY_GREEN", "KEY_YELLOW", "KEY_BLUE"};
        for (int i = 0; i < 4; i++) {
            String k = ck[i];
            TextView v = new TextView(this);
            Ui.setBg(v, cols[i], 10);
            v.setOnClickListener(x -> { Ui.haptic(x); tvKey(k); });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, Ui.dp(this, 26), 1);
            if (i < 3) lp.setMarginEnd(Ui.dp(this, 10));
            colours.addView(v, lp);
        }
        box.addView(colours, Ui.lp(-1, -2));
        return box;
    }

    private TextView padKey(String label, float sp, int color, Runnable r) {
        TextView t = Ui.text(this, label, sp, color);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setGravity(Gravity.CENTER);
        t.setSingleLine(true);
        Ui.setBg(t, Ui.CARD2, 12);
        t.setOnClickListener(v -> { Ui.haptic(v); QuickKeys.releaseNow(); r.run(); });
        return t;
    }

    private void numKey(String k) {
        switch (k) {
            case "⌫": conn.keys(Keys.BACK); break;
            case "↵": conn.keys(Keys.ENTER); break;
            case "Tab": conn.keys(Keys.TAB); break;
            case "−": conn.text("-"); break;
            default: conn.text(k);
        }
    }

    // ---------------- lifecycle ----------------

    @Override protected void onResume() {
        super.onResume();
        tv.addListener(this);
        if (tvMode && TvConn.hasTv(this) && tv.state == TvConn.IDLE) tv.connect();
        bt.refresh();
        buildSubs();                     // pick up changes from Settings → PotPlayer buttons
        sites.render();
        layoutParts();
        if (conn.isConnected()) conn.send(Conn.msg("pot_q"));
    }

    @Override protected void onPause() {
        QuickKeys.releaseNow();
        touch.release();
        tvPad.release();
        tv.removeListener(this);
        super.onPause();
    }

    @Override public void onState(int st) {
        super.onState(st);
        bt.onState(st);
        if (tvMode) bt.setHidden(true);
        if (st == Conn.CONNECTED) conn.send(Conn.msg("pot_q"));
        else potOpen = false;
        updatePot();
    }

    @Override public void onMessage(String t, JSONObject m) {
        super.onMessage(t, m);
        bt.onMessage(t, m);
        if (t.equals("pot")) { potOpen = m.optBoolean("on"); updatePot(); }
        if (t.equals("site_icon")) sites.onLogo(m);
        if (t.equals("textfocus") && !tvMode) {
            if (m.optBoolean("on")) { if (!wasText) kb.openFor(m.optBoolean("multi")); wasText = !m.optBoolean("final"); }
            else { wasText = false; if (m.optBoolean("final")) kb.closeIfAuto(); }
        }
    }

    /** This tap was already reported as being in a text box (the PC checks a few times). */
    private boolean wasText;

    @Override public void onMods() {
        super.onMods();
        if (shortcuts != null) Ui.paintMods(shortcuts.getContentView());
    }

    @Override public void onTvState() { }

    @Override public void onTvData(String kind, Object data) {
        if (!tvMode) return;
        if (kind.equals("textbox")) TvType.onTextbox(this, data); // a text box opened on the TV: bring up the keyboard
        else if (kind.equals("pin")) Ui.toast(this, "The TV wants a code: open the TV remote page to pair");
    }

    /** On the TV side the phone's volume buttons change the TV volume. */
    @Override public boolean dispatchKeyEvent(KeyEvent e) {
        int k = e.getKeyCode();
        if (tvMode && (k == KeyEvent.KEYCODE_VOLUME_UP || k == KeyEvent.KEYCODE_VOLUME_DOWN) && tv.isConnected()) {
            if (e.getAction() == KeyEvent.ACTION_DOWN) tv.key(k == KeyEvent.KEYCODE_VOLUME_UP ? "KEY_VOLUMEUP" : "KEY_VOLUMEDOWN");
            return true;
        }
        return super.dispatchKeyEvent(e);
    }

    @Override public void onBackPressed() {
        if (kb.isShown()) kb.hide(); else super.onBackPressed();
    }
}
