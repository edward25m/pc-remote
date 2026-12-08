package com.edward.pcremote;

import android.app.Activity;
import android.app.AlertDialog;
import android.graphics.Typeface;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.HashMap;
import java.util.Map;

/**
 * The laptop's Bluetooth speakers / headphones.
 * One paired device → its name with a Connect / Disconnect button.
 * Several → a "Bluetooth devices" button that lists them, each with its own button.
 * Hidden while the laptop isn't connected or has none paired.
 */
final class BtWidget {
    final LinearLayout view;
    private final Activity a;
    private final Conn conn = Conn.get();
    private final Handler h = new Handler(Looper.getMainLooper());
    private final TvViews.Key icon;
    private final TextView title, sub, btn;
    private JSONArray devs;
    /** device name → the state we asked for (cleared when the laptop reports it, or after a while) */
    private final Map<String, Boolean> busy = new HashMap<>();
    private AlertDialog dlg;
    private LinearLayout dlgList;
    /** Small pill for a title bar (Mouse page): Bluetooth icon + name, blue while connected. Tap to (dis)connect. */
    private final boolean compact;

    BtWidget(Activity a, int rowColor) {
        this.a = a;
        this.compact = false;
        view = Ui.hbox(a);
        view.setBackground(Ui.round(a, rowColor, 20));
        int p = Ui.dp(a, 10);
        view.setPadding(p, p, p, p);
        view.setGravity(Gravity.CENTER_VERTICAL);

        icon = new TvViews.Key(a, "bt", null, null, false, null);
        icon.fill = Ui.night ? 0xFF0F0F12 : 0xFFFFFFFF;
        icon.iconDp = 22;
        icon.onTap = this::tapRow;
        view.addView(icon, new LinearLayout.LayoutParams(Ui.dp(a, 40), Ui.dp(a, 40)));

        LinearLayout txt = Ui.vbox(a);
        txt.setPadding(Ui.dp(a, 10), 0, Ui.dp(a, 8), 0);
        title = Ui.text(a, "", 15, Ui.TEXT);
        title.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        title.setSingleLine(true);
        title.setEllipsize(android.text.TextUtils.TruncateAt.END);
        sub = Ui.text(a, "", 12, Ui.MUTED);
        sub.setSingleLine(true);
        sub.setEllipsize(android.text.TextUtils.TruncateAt.END);
        txt.addView(title);
        txt.addView(sub);
        txt.setOnClickListener(v -> tapRow());
        view.addView(txt, new LinearLayout.LayoutParams(0, -2, 1));

        btn = pill("");
        btn.setOnClickListener(v -> { Ui.haptic(v); tapButton(); });
        view.addView(btn, new LinearLayout.LayoutParams(-2, Ui.dp(a, 40)));
        render();
    }

    /** The compact pill version. */
    BtWidget(Activity a) {
        this.a = a;
        this.compact = true;
        view = Ui.hbox(a);
        view.setGravity(Gravity.CENTER_VERTICAL);
        view.setPadding(Ui.dp(a, 6), 0, Ui.dp(a, 14), 0);
        view.setMinimumHeight(Ui.dp(a, 40));

        icon = new TvViews.Key(a, "bt", null, null, false, null);
        icon.fill = 0;
        icon.fillDown = 0;
        icon.iconDp = 20;
        icon.onTap = this::tapButton;
        view.addView(icon, new LinearLayout.LayoutParams(Ui.dp(a, 30), Ui.dp(a, 30)));

        title = Ui.text(a, "", 14, Ui.TEXT);
        title.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        title.setSingleLine(true);
        title.setEllipsize(android.text.TextUtils.TruncateAt.END);
        title.setMaxWidth(Ui.dp(a, 140));
        title.setPadding(Ui.dp(a, 2), 0, 0, 0);
        view.addView(title, new LinearLayout.LayoutParams(-2, -2));
        sub = Ui.text(a, "", 12, Ui.MUTED); // not shown in the pill
        btn = pill("");                      // not shown in the pill
        view.setClickable(true);
        view.setOnClickListener(v -> { Ui.haptic(v); tapButton(); });
        render();
    }

    void refresh() {
        if (conn.isConnected()) conn.send(Conn.msg("bt_list"));
        render();
    }

    void onState(int s) {
        if (s == Conn.CONNECTED) refresh();
        else { devs = null; busy.clear(); render(); }
    }

    /** Pass every message from the PC here; returns true if it was a Bluetooth one. */
    boolean onMessage(String t, JSONObject m) {
        if (t.equals("bt_msg")) {
            String msg = m.optString("msg");
            // only failures need a toast; progress shows on the button
            if (!msg.startsWith("Connecting") && !msg.startsWith("Disconnecting")) Ui.toast(a, msg);
            return true;
        }
        if (!t.equals("bt_list")) return false;
        devs = m.optJSONArray("devs");
        if (devs != null) for (int i = 0; i < devs.length(); i++) {
            JSONObject o = devs.optJSONObject(i);
            Boolean want = busy.get(o.optString("name"));
            if (want != null && want == o.optBoolean("on")) busy.remove(o.optString("name"));
        }
        render();
        return true;
    }

    private int count() { return devs == null ? 0 : devs.length(); }

    private boolean hidden;

    /** Keeps the widget out of the way (e.g. while the keyboard is open). */
    void setHidden(boolean h) { hidden = h; render(); }

    private void render() {
        boolean show = !hidden && conn.isConnected() && count() > 0;
        view.setVisibility(show ? View.VISIBLE : View.GONE);
        if (show && compact) {
            boolean on;
            if (count() == 1) {
                JSONObject d = devs.optJSONObject(0);
                String n = d.optString("name");
                on = d.optBoolean("on");
                Boolean want = busy.get(n);
                title.setText(want != null ? n + " …" : n);
                view.setContentDescription(n + (on ? ", connected. Tap to disconnect" : ", not connected. Tap to connect"));
            } else {
                int n = 0;
                for (int i = 0; i < count(); i++) if (devs.optJSONObject(i).optBoolean("on")) n++;
                on = n > 0;
                title.setText(n > 0 ? n + " connected" : count() + " devices");
                view.setContentDescription("Bluetooth devices");
            }
            Ui.setBg(view, on ? Ui.ACCENT : Ui.CARD2, 20);
            title.setTextColor(on ? Ui.WHITE : Ui.TEXT);
            icon.ink = on ? Ui.WHITE : TvViews.icon();
            icon.invalidate();
        } else if (show) {
            if (count() == 1) {
                JSONObject d = devs.optJSONObject(0);
                String n = d.optString("name");
                boolean on = d.optBoolean("on");
                Boolean want = busy.get(n);
                title.setText(n);
                sub.setText(want != null ? (want ? "Connecting…" : "Disconnecting…") : on ? "Connected to " + conn.pcName() : "Not connected");
                styleButton(btn, on, want != null);
                icon.ink = on ? Ui.ACCENT_LIGHT : TvViews.icon();
            } else {
                int n = 0;
                StringBuilder names = new StringBuilder();
                for (int i = 0; i < count(); i++) {
                    JSONObject d = devs.optJSONObject(i);
                    if (d.optBoolean("on")) { n++; names.append(names.length() > 0 ? ", " : "").append(d.optString("name")); }
                }
                title.setText("Bluetooth devices");
                sub.setText(n == 0 ? count() + " paired · none connected" : "Connected: " + names);
                btn.setText("Show " + count());
                btn.setBackground(Ui.round(a, Ui.ACCENT, 20));
                btn.setTextColor(Ui.WHITE);
                icon.ink = n > 0 ? Ui.ACCENT_LIGHT : TvViews.icon();
            }
            icon.invalidate();
        }
        if (dlg != null && dlg.isShowing()) fillDialog();
    }

    private void tapRow() { if (count() > 1) openList(); }

    private void tapButton() {
        if (count() == 1) toggle(devs.optJSONObject(0));
        else if (count() > 1) openList();
    }

    private void toggle(JSONObject d) {
        if (!conn.isConnected()) { Ui.toast(a, "Connect to the laptop first"); return; }
        String n = d.optString("name");
        if (busy.containsKey(n)) return;
        boolean turnOn = !d.optBoolean("on");
        busy.put(n, turnOn);
        conn.send(Conn.msg("bt_audio", "name", n, "a", turnOn ? "on" : "off"));
        render();
        h.postDelayed(() -> { if (busy.remove(n) != null) refresh(); }, 12000);
    }

    // ---------------- list of several devices ----------------

    private void openList() {
        dlgList = Ui.vbox(a);
        int p = Ui.dp(a, 16);
        dlgList.setPadding(p, Ui.dp(a, 4), p, 0);
        ScrollView sv = new ScrollView(a);
        sv.addView(dlgList);
        fillDialog();
        dlg = new AlertDialog.Builder(a).setTitle(conn.pcName() + "'s Bluetooth devices")
                .setView(sv).setPositiveButton("Close", null).show();
        dlg.setOnDismissListener(d -> { dlg = null; dlgList = null; });
    }

    private void fillDialog() {
        if (dlgList == null) return;
        dlgList.removeAllViews();
        for (int i = 0; i < count(); i++) {
            JSONObject d = devs.optJSONObject(i);
            String n = d.optString("name");
            boolean on = d.optBoolean("on");
            Boolean want = busy.get(n);
            LinearLayout r = Ui.hbox(a);
            r.setGravity(Gravity.CENTER_VERTICAL);
            r.setPadding(0, Ui.dp(a, 8), 0, Ui.dp(a, 8));
            LinearLayout t = Ui.vbox(a);
            TextView nm = Ui.text(a, n, 16, Ui.TEXT);
            nm.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            t.addView(nm);
            t.addView(Ui.text(a, want != null ? (want ? "Connecting…" : "Disconnecting…") : on ? "Connected" : "Not connected", 12,
                    on ? Ui.ACCENT_LIGHT : Ui.MUTED));
            r.addView(t, new LinearLayout.LayoutParams(0, -2, 1));
            TextView b = pill("");
            styleButton(b, on, want != null);
            b.setOnClickListener(v -> { Ui.haptic(v); toggle(d); });
            r.addView(b, new LinearLayout.LayoutParams(-2, Ui.dp(a, 38)));
            dlgList.addView(r, Ui.lp(-1, -2));
        }
    }

    private TextView pill(String s) {
        TextView b = Ui.text(a, s, 14, Ui.WHITE);
        b.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        b.setGravity(Gravity.CENTER);
        b.setPadding(Ui.dp(a, 16), 0, Ui.dp(a, 16), 0);
        return b;
    }

    private void styleButton(TextView b, boolean on, boolean waiting) {
        b.setText(waiting ? "…" : on ? "Disconnect" : "Connect");
        b.setBackground(Ui.round(a, on ? (Ui.night ? 0xFF2A2A30 : 0xFFE2E8F0) : Ui.ACCENT, 20));
        b.setTextColor(on ? Ui.TEXT : Ui.WHITE);
    }
}
