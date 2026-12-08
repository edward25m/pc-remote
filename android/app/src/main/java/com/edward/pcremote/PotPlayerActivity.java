package com.edward.pcremote;

import android.app.AlertDialog;
import android.os.Bundle;
import android.text.InputType;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.Switch;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Settings → PotPlayer buttons. These only show on the Mouse page while PotPlayer is open on the PC:
 * the subtitle-search button next to the media keys, and a row of subtitle buttons you choose here.
 */
public class PotPlayerActivity extends BaseActivity {
    private static final int MAX = 6;
    private LinearLayout box;

    @Override protected void onCreate(Bundle b) {
        needsConnection = false;
        super.onCreate(b);
        box = Ui.screen(this, "PotPlayer buttons", true);
        Ui.barButton(this, "Reset", v -> new AlertDialog.Builder(this).setTitle("Reset PotPlayer buttons?")
                .setMessage("Back to: subtitle search = s, and the row Subs on/off (alt+h), Subs slower (<), Subs faster (>).")
                .setPositiveButton("Reset", (d, w) -> {
                    Prefs.sp(this).edit().remove("pot_buttons").remove("pot_search").apply();
                    render();
                }).setNegativeButton("Cancel", null).show());
        render();
    }

    private void render() {
        box.removeAllViews();
        box.addView(Ui.text(this, "These buttons appear on the Mouse page only while PotPlayer is open on the PC, and disappear when it closes. "
                + "They press PotPlayer's own shortcuts (PotPlayer is brought to the front first), so they must match "
                + "PotPlayer → Preferences (F5) → Hotkeys.", 14, Ui.MUTED));

        box.addView(Ui.section(this, "Subtitle search button"));
        box.addView(row("Search subtitles", "Top right of the Mouse page (CC) · shortcut: " + Prefs.potSearch(this),
                () -> editKeys("Subtitle search shortcut", Prefs.potSearch(this), k -> { Prefs.put(this, "pot_search", k); render(); })), lp());

        box.addView(Ui.section(this, "Subtitle row"));
        LinearLayout tg = card();
        LinearLayout tr = Ui.hbox(this);
        LinearLayout texts = Ui.vbox(this);
        TextView t = Ui.text(this, "Show the subtitle row", 16, Ui.TEXT);
        t.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        texts.addView(t);
        texts.addView(Ui.text(this, "The buttons below, in the row under the media keys", 13, Ui.MUTED));
        tr.addView(texts, new LinearLayout.LayoutParams(0, -2, 1));
        Switch sw = new Switch(this);
        sw.setChecked(Prefs.potRow(this));
        sw.setOnCheckedChangeListener((v, on) -> Prefs.put(this, "pot_row", on));
        tr.addView(sw);
        tg.addView(tr);
        box.addView(tg, lp());

        JSONArray btns = Prefs.potButtons(this);
        for (int i = 0; i < btns.length(); i++) {
            JSONObject o = btns.optJSONObject(i);
            if (o == null) continue;
            final int idx = i;
            LinearLayout r = row(o.optString("label"), "Shortcut: " + o.optString("keys"), () -> editButton(idx));
            r.addView(small("▲", () -> move(idx, -1)));
            r.addView(small("▼", () -> move(idx, 1)));
            r.addView(small("✕", () -> remove(idx)));
            box.addView(r, lp());
        }
        if (btns.length() < MAX) {
            TextView add = Ui.button(this, "＋  Add a button", Ui.ACCENT, v -> editButton(-1));
            LinearLayout.LayoutParams al = Ui.lp(-1, -2);
            al.topMargin = Ui.dp(this, 6);
            box.addView(add, al);
        }
        box.addView(Ui.text(this, "\nTap a button to change its name or shortcut. Shortcuts: join keys with +, e.g. alt+h, ctrl+shift+s, "
                + "or a single key like s, <, >, /. PotPlayer's defaults: Alt+H shows/hides subtitles, < and > move them 0.5 s, / resets the timing.", 13, Ui.MUTED));
    }

    // ------------------------------------------------------------ editing

    interface OnKeys { void set(String keys); }

    private EditText field(String hint, String value) {
        EditText e = new EditText(this);
        e.setHint(hint);
        e.setText(value);
        e.setSingleLine(true);
        e.setTextColor(Ui.TEXT);
        e.setHintTextColor(Ui.MUTED);
        e.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS | InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD);
        e.setImportantForAutofill(android.view.View.IMPORTANT_FOR_AUTOFILL_NO);
        return e;
    }

    private void editKeys(String title, String current, OnKeys cb) {
        LinearLayout w = Ui.vbox(this);
        int p = Ui.dp(this, 20);
        w.setPadding(p, Ui.dp(this, 8), p, 0);
        EditText keys = field("Shortcut (e.g. s or alt+h)", current);
        w.addView(keys);
        new AlertDialog.Builder(this).setTitle(title).setView(w)
                .setPositiveButton("Save", (d, x) -> {
                    String k = keys.getText().toString().trim();
                    if (Keys.parse(k) == null) { Ui.toast(this, "I don't understand \"" + k + "\""); return; }
                    cb.set(k);
                }).setNegativeButton("Cancel", null).show();
    }

    /** idx = -1 adds a new button. */
    private void editButton(int idx) {
        JSONArray btns = Prefs.potButtons(this);
        JSONObject o = idx >= 0 ? btns.optJSONObject(idx) : null;
        LinearLayout w = Ui.vbox(this);
        int p = Ui.dp(this, 20);
        w.setPadding(p, Ui.dp(this, 8), p, 0);
        EditText name = field("Name on the button (e.g. Subs on/off)", o == null ? "" : o.optString("label"));
        name.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        EditText keys = field("PotPlayer shortcut (e.g. alt+h)", o == null ? "" : o.optString("keys"));
        w.addView(name);
        w.addView(keys);
        new AlertDialog.Builder(this).setTitle(o == null ? "New button" : "Change button").setView(w)
                .setPositiveButton("Save", (d, x) -> {
                    String k = keys.getText().toString().trim();
                    if (Keys.parse(k) == null) { Ui.toast(this, "I don't understand \"" + k + "\""); return; }
                    String n = name.getText().toString().trim();
                    try {
                        JSONObject nb = new JSONObject().put("label", n.isEmpty() ? k : n).put("keys", k);
                        if (idx >= 0) btns.put(idx, nb); else btns.put(nb);
                        Prefs.setPotButtons(this, btns);
                    } catch (Exception ignored) {}
                    render();
                }).setNegativeButton("Cancel", null).show();
    }

    private void move(int idx, int dir) {
        JSONArray btns = Prefs.potButtons(this);
        int to = idx + dir;
        if (to < 0 || to >= btns.length()) return;
        try {
            Object a = btns.get(idx), b = btns.get(to);
            btns.put(idx, b);
            btns.put(to, a);
        } catch (Exception ignored) {}
        Prefs.setPotButtons(this, btns);
        render();
    }

    private void remove(int idx) {
        JSONArray btns = Prefs.potButtons(this), out = new JSONArray();
        for (int i = 0; i < btns.length(); i++) if (i != idx) out.put(btns.opt(i));
        Prefs.setPotButtons(this, out);
        render();
    }

    // ------------------------------------------------------------ widgets

    private LinearLayout card() {
        LinearLayout c = Ui.vbox(this);
        int p = Ui.dp(this, 14);
        c.setPadding(p, p, p, p);
        c.setBackground(Ui.round(this, Ui.CARD, 16));
        return c;
    }

    private LinearLayout row(String label, String sub, Runnable onTap) {
        LinearLayout r = Ui.hbox(this);
        Ui.setBg(r, Ui.CARD, 14);
        int p = Ui.dp(this, 10);
        r.setPadding(Ui.dp(this, 14), p, p, p);
        LinearLayout col = Ui.vbox(this);
        TextView l = Ui.text(this, label, 15, Ui.TEXT);
        l.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        col.addView(l);
        col.addView(Ui.text(this, sub, 12, Ui.MUTED));
        r.addView(col, new LinearLayout.LayoutParams(0, -2, 1));
        r.setOnClickListener(v -> { Ui.haptic(v); onTap.run(); });
        return r;
    }

    private TextView small(String s, Runnable r) {
        TextView t = Ui.text(this, s, 18, Ui.ACCENT_LIGHT);
        t.setPadding(Ui.dp(this, 12), Ui.dp(this, 4), Ui.dp(this, 12), Ui.dp(this, 4));
        t.setOnClickListener(v -> { Ui.haptic(v); r.run(); });
        return t;
    }

    private LinearLayout.LayoutParams lp() {
        LinearLayout.LayoutParams lp = Ui.lp(-1, -2);
        lp.bottomMargin = Ui.dp(this, 8);
        return lp;
    }
}
