package com.edward.pcremote;

import android.app.Activity;
import android.app.AlertDialog;
import android.graphics.Bitmap;
import android.net.Uri;
import android.text.InputType;
import android.view.Gravity;
import android.widget.EditText;
import android.widget.LinearLayout;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Website buttons on the Mouse page, left of the ← key (PotPlayer's buttons take their place while it's open).
 * Tap = open in Chrome on the laptop · hold = edit, add, move, remove.
 * Up to {@link #NAMED} show their names; more than that become circles with the sites' logos.
 */
final class SiteRow {
    static final int MAX = 5, NAMED = 3;

    final LinearLayout view;
    private final Activity a;
    private static final Set<String> asked = new HashSet<>(); // logos already asked for since the app started

    SiteRow(Activity a) {
        this.a = a;
        view = Ui.hbox(a);
        render();
    }

    void render() {
        view.removeAllViews();
        JSONArray s = Prefs.sites(a);
        boolean circles = s.length() > NAMED;
        for (int i = 0; i < s.length(); i++) {
            JSONObject o = s.optJSONObject(i);
            if (o == null) continue;
            final int idx = i;
            String label = o.optString("label");
            IconKey k = new IconKey(a, null, circles ? first(label) : label);
            k.colors(Ui.CARD2, Ui.ACCENT_LIGHT);
            k.textSp = circles ? 16 : 13;
            k.radiusDp = 11;
            k.circle = circles;
            if (circles) {
                Bitmap b = Keys.image(o);
                k.img = b;
                if (b == null) askLogo(o.optString("url"));
            }
            k.setContentDescription(label + ". Hold to change.");
            k.fireOnUp = true;
            k.onTap = () -> open(o.optString("url"), label);
            k.onHold = () -> menu(k, idx);
            add(k, i < s.length() - 1);
        }
        if (s.length() == 0) {
            IconKey k = new IconKey(a, null, "+ Add a website");
            k.colors(Ui.CARD2, Ui.ACCENT_LIGHT);
            k.textSp = 13;
            k.radiusDp = 11;
            k.fireOnUp = true;
            k.onTap = () -> edit(-1);
            add(k, false);
        }
    }

    private void add(IconKey k, boolean gap) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -1, 1);
        if (gap) lp.setMarginEnd(Ui.dp(a, 5));
        view.addView(k, lp);
    }

    private static String first(String s) { return s.isEmpty() ? "?" : s.substring(0, s.offsetByCodePoints(0, 1)).toUpperCase(); }

    private void open(String url, String label) {
        Conn c = Conn.get();
        if (!c.isConnected()) { Ui.toast(a, "Not connected to the laptop"); return; }
        if (c.pcSites) c.send(Conn.msg("site", "url", url));
        else c.run(url); // PC program not updated yet: opens in its default browser
        Ui.toast(a, "Opening " + label);
    }

    private void askLogo(String url) {
        Conn c = Conn.get();
        if (c.isConnected() && c.pcSites && asked.add(url)) c.send(Conn.msg("site_icon", "url", url));
    }

    /** The laptop found a site's logo. */
    void onLogo(JSONObject m) {
        String png = m.optString("png");
        if (png.isEmpty()) return;
        JSONArray s = Prefs.sites(a);
        try {
            for (int i = 0; i < s.length(); i++)
                if (s.getJSONObject(i).optString("url").equals(m.optString("url"))) s.getJSONObject(i).put("img", png);
        } catch (Exception ignored) {}
        Prefs.setSites(a, s);
        render();
    }

    private void menu(IconKey k, int idx) {
        int n = Prefs.sites(a).length();
        List<Popup.Row> rows = new ArrayList<>();
        rows.add(new Popup.Row("pencil", "Edit", () -> edit(idx)));
        rows.add(new Popup.Row("plus", "Add a website", () -> {
            if (Prefs.sites(a).length() >= MAX) Ui.toast(a, MAX + " websites is the most that fits. Remove one first.");
            else edit(-1);
        }));
        if (idx > 0) rows.add(new Popup.Row("left", "Move left", () -> move(idx, idx - 1)));
        if (idx < n - 1) rows.add(new Popup.Row("right", "Move right", () -> move(idx, idx + 1)));
        rows.add(new Popup.Row("trash", "Remove", () -> remove(idx)));
        Popup.list(a, k, Gravity.START, rows);
    }

    private void move(int from, int to) {
        JSONArray s = Prefs.sites(a);
        try {
            Object x = s.get(from), y = s.get(to);
            s.put(from, y);
            s.put(to, x);
        } catch (Exception ignored) {}
        Prefs.setSites(a, s);
        render();
    }

    private void remove(int idx) {
        JSONArray s = Prefs.sites(a);
        s.remove(idx);
        Prefs.setSites(a, s);
        render();
    }

    private EditText field(String hint, String value, int type) {
        EditText e = new EditText(a);
        e.setHint(hint);
        e.setText(value);
        e.setSingleLine(true);
        e.setTextColor(Ui.TEXT);
        e.setHintTextColor(Ui.MUTED);
        e.setInputType(InputType.TYPE_CLASS_TEXT | type);
        return e;
    }

    /** idx = -1 adds a new one. */
    private void edit(int idx) {
        JSONObject o = idx >= 0 ? Prefs.sites(a).optJSONObject(idx) : null;
        LinearLayout w = Ui.vbox(a);
        int p = Ui.dp(a, 20);
        w.setPadding(p, Ui.dp(a, 8), p, 0);
        EditText url = field("Address (e.g. youtube.com)", o == null ? "" : o.optString("url"), InputType.TYPE_TEXT_VARIATION_URI);
        EditText name = field("Name on the button (optional)", o == null ? "" : o.optString("label"), InputType.TYPE_TEXT_FLAG_CAP_WORDS);
        w.addView(url);
        w.addView(name);
        AlertDialog d = new AlertDialog.Builder(a).setTitle(o == null ? "Add a website" : "Edit website").setView(w)
                .setPositiveButton("Save", null).setNegativeButton("Cancel", null).create();
        d.show();
        d.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> { // stays open if the address is wrong
            String u = clean(url.getText().toString());
            if (u == null) { Ui.toast(a, "That doesn't look like a website address"); return; }
            String n = name.getText().toString().trim();
            if (n.isEmpty()) n = nameOf(u);
            JSONArray s = Prefs.sites(a);
            try {
                JSONObject nb = new JSONObject().put("label", n).put("url", u);
                if (o != null && o.optString("url").equals(u) && o.has("img")) nb.put("img", o.optString("img"));
                if (idx >= 0) s.put(idx, nb); else s.put(nb);
            } catch (Exception ignored) {}
            Prefs.setSites(a, s);
            render();
            d.dismiss();
        });
    }

    /** "youtube.com" → "https://youtube.com"; null if it isn't a website address. */
    static String clean(String s) {
        s = s.trim();
        if (s.isEmpty() || s.contains(" ")) return null;
        if (!s.contains("://")) s = "https://" + s;
        Uri u = Uri.parse(s).normalizeScheme();
        String host = u.getHost();
        if (!("http".equals(u.getScheme()) || "https".equals(u.getScheme())) || host == null || !host.contains(".")) return null;
        return u.toString();
    }

    /** "https://www.youtube.com/x" → "Youtube". */
    private static String nameOf(String url) {
        String h = Uri.parse(url).getHost();
        if (h.startsWith("www.")) h = h.substring(4);
        h = h.substring(0, Math.max(1, h.indexOf('.')));
        return h.substring(0, 1).toUpperCase() + h.substring(1);
    }
}
