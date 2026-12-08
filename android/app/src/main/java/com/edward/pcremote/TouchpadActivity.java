package com.edward.pcremote;

import android.annotation.SuppressLint;
import android.graphics.Typeface;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.List;

/**
 * Full-screen touchpad.
 *  Top bar: back · "Mouse" · the laptop's Bluetooth speaker (tap to connect / disconnect).
 *  Two short rows: media keys and (while PotPlayer is open) the subtitle buttons, with the arrow keys
 *  on the right and PotPlayer's subtitle search (CC) above the → key.
 *  Touchpad: tap = click · 2-finger tap = right-click · 3-finger tap = middle-click · 2 fingers = scroll ·
 *  hold = pick up (drag), tap again = drop.
 *  Shortcut strip, the number pad (with F1–F12) when open, and the bottom buttons [number pad] [keyboard].
 * While the keyboard is open, everything except the touchpad steps aside so the pad stays big.
 */
public class TouchpadActivity extends BaseActivity {
    /** Height of the two short rows at the top (media / subtitles + arrows) and the gap between them, in dp. */
    private static final int ROW = 38, GAP = 6, ARROW_W = 46;

    private KeyboardBar kb;
    private LinearLayout top, quick, media, subs, numpad, bottom;
    private IconKey numBtn, ccBtn;
    private FrameLayout pad;
    private View bar;

    private PadTouch touch;
    private BtWidget bt;
    private boolean typing, potOpen;

    @SuppressLint("ClickableViewAccessibility")
    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        LinearLayout c = Ui.screen(this, "Mouse", false);
        c.setPadding(Ui.dp(this, 10), Ui.dp(this, 10), Ui.dp(this, 10), Ui.dp(this, 10));
        LinearLayout root = (LinearLayout) c.getParent();
        LinearLayout topBar = Ui.bar(this);
        bar = topBar;
        kb = new KeyboardBar(this);
        root.addView(kb.inputView, 1, Ui.lp(-1, -2)); // what you type shows at the top

        // the laptop's Bluetooth speaker, on the right of the title bar (hidden if none are paired)
        bt = new BtWidget(this);
        LinearLayout.LayoutParams btl = new LinearLayout.LayoutParams(-2, Ui.dp(this, 40));
        btl.setMarginEnd(Ui.dp(this, 4));
        topBar.addView(bt.view, btl);

        // Top block (two short rows), arrow keys on the right:
        //   [ media keys            ] [ ↑ ] [ CC ]
        //   [ subtitle buttons ] [ ← ] [ ↓ ] [ → ]
        LinearLayout row1 = Ui.hbox(this), row2 = Ui.hbox(this);
        media = Ui.hbox(this);
        mediaKey("prev", false, () -> conn.keysPlain(Keys.PREV)).setContentDescription("Previous");
        mediaKey("playpause", false, () -> conn.keysPlain(Keys.PLAY)).setContentDescription("Play / pause");
        mediaKey("next", false, () -> conn.keysPlain(Keys.NEXT)).setContentDescription("Next");
        mediaKey("voldown", true, () -> conn.keysPlain(Keys.VOLDOWN)).setContentDescription("Volume down");
        mediaKey("mute", false, () -> conn.keysPlain(Keys.MUTE)).setContentDescription("Mute");
        mediaKey("volup", true, () -> conn.keysPlain(Keys.VOLUP)).setContentDescription("Volume up");
        spaceRow(media);
        row1.addView(media, new LinearLayout.LayoutParams(0, -1, 1));
        row1.addView(arrowKey("up", Keys.UP), arrowLp());
        ccBtn = smallKey("cc", this::subtitleSearch); // only while PotPlayer is open (its space stays, so the arrows line up)
        ccBtn.colors(Ui.CARD, Ui.ACCENT_LIGHT);
        ccBtn.setContentDescription("Search subtitles (PotPlayer)");
        ccBtn.setVisibility(View.INVISIBLE);
        row1.addView(ccBtn, arrowLp());

        subs = Ui.hbox(this); // PotPlayer subtitle row (Settings → PotPlayer buttons)
        subs.setVisibility(View.INVISIBLE);
        row2.addView(subs, new LinearLayout.LayoutParams(0, -1, 1));
        row2.addView(arrowKey("left", Keys.LEFT), arrowLp());
        row2.addView(arrowKey("down", Keys.DOWN), arrowLp());
        row2.addView(arrowKey("right", Keys.RIGHT), arrowLp());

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
        c.addView(pad, new LinearLayout.LayoutParams(-1, 0, 1));
        touch = new PadTouch(this, pad, this::showHolding);
        pad.setOnTouchListener((v, e) -> { touch.onTouch(e); return true; });

        // shortcut strip (Alt+Tab, Desktop, Copy…): ▲ shows them all
        quick = QuickKeys.row(this);
        c.addView(quick, Ui.lp(-1, -2));

        // number pad (with F1–F12), folded away until its button is tapped
        numpad = buildNumpad();
        c.addView(numpad, Ui.lp(-1, -2));

        // bottom buttons: number pad · keyboard
        bottom = Ui.hbox(this);
        bottom.setPadding(0, Ui.dp(this, 10), 0, 0);
        numBtn = bottomKey("keypad", v -> setNumpad(!numpadOpen()));
        numBtn.setContentDescription("Number pad");
        IconKey kbBtn = bottomKey("kbd", v -> kb.toggle());
        kbBtn.colors(Ui.ACCENT, Ui.WHITE);
        kbBtn.setContentDescription("Keyboard");
        c.addView(bottom, Ui.lp(-1, -2));

        root.addView(kb.keysView, Ui.lp(-1, -2)); // special keys sit just above the phone keyboard
        kb.setOnShown(this::typing);

        applyNumpad();
        buildSubs();
        if (getIntent().getBooleanExtra("keyboard", false)) kb.show();
    }

    // ---------------- media + PotPlayer ----------------

    private IconKey mediaKey(String icon, boolean repeat, Runnable r) {
        IconKey k = smallKey(icon, r);
        k.repeat = repeat;
        media.addView(k, new LinearLayout.LayoutParams(0, -1, 1));
        return k;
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

    /** ↑ ← ↓ →: they repeat while held. */
    private IconKey arrowKey(String icon, int vk) {
        IconKey k = smallKey(icon, () -> conn.keys(vk));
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

    private void updatePot() {
        boolean open = potOpen && conn.isConnected();
        // INVISIBLE (not GONE) so the arrow keys keep their places
        ccBtn.setVisibility(open ? View.VISIBLE : View.INVISIBLE);
        subs.setVisibility(open && Prefs.potRow(this) && subs.getChildCount() > 0 ? View.VISIBLE : View.INVISIBLE);
    }

    // ---------------- typing / holding ----------------

    /** While typing, only the touchpad stays (plus the typed text and special keys), so it keeps a usable size. */
    private void typing(boolean on) {
        typing = on;
        int vis = on ? View.GONE : View.VISIBLE;
        if (bar != null) bar.setVisibility(vis);
        top.setVisibility(vis);
        quick.setVisibility(vis);
        bottom.setVisibility(vis);
        applyNumpad();
    }

    /** The touchpad turns blue while something is picked up (tap to drop). */
    private void showHolding(boolean on) {
        pad.setBackground(Ui.round(this, on ? Ui.SELECTED : Ui.CARD, 22));
    }

    // ---------------- number pad / arrow keys ----------------

    private boolean numpadOpen() {
        String p = Prefs.sp(this).getString("pad_panel", null);
        if (p == null) return Prefs.sp(this).getBoolean("numpad_open", false); // from older versions
        return p.equals("num");
    }

    private void setNumpad(boolean on) {
        Prefs.put(this, "pad_panel", on ? "num" : "");
        applyNumpad();
    }

    private void applyNumpad() {
        boolean on = numpadOpen();
        numpad.setVisibility(!typing && on ? View.VISIBLE : View.GONE);
        numBtn.colors(on ? Ui.ACCENT : Ui.CARD2, on ? Ui.WHITE : Ui.TEXT);
        QuickKeys.refresh(this, quick, !on); // with the number pad open the shortcut strip stays one line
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
        String[][] rows = {{"7", "8", "9", "⌫"}, {"4", "5", "6", "−"}, {"1", "2", "3", "+"}, {"0", ".", "Tab", "↵"}};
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
        QuickKeys.refresh(this, quick, !numpadOpen()); // pick up changes from the editor
        bt.refresh();
        buildSubs();                     // pick up changes from Settings → PotPlayer buttons
        if (conn.isConnected()) conn.send(Conn.msg("pot_q"));
    }

    @Override protected void onPause() {
        QuickKeys.releaseNow();
        touch.release();
        super.onPause();
    }

    @Override public void onState(int st) {
        super.onState(st);
        bt.onState(st);
        if (st == Conn.CONNECTED) conn.send(Conn.msg("pot_q"));
        else potOpen = false;
        updatePot();
    }

    @Override public void onMessage(String t, JSONObject m) {
        super.onMessage(t, m);
        bt.onMessage(t, m);
        if (t.equals("pot")) { potOpen = m.optBoolean("on"); updatePot(); }
    }

    @Override public void onBackPressed() {
        if (kb.isShown()) kb.hide(); else super.onBackPressed();
    }
}
