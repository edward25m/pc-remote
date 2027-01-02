package com.edward.pcremote;

import android.app.AlertDialog;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.text.InputType;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;

import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/** Pick the TV, sort out the security certificate and the "turn on" address. */
public class TvSetupActivity extends BaseActivity {
    private static final int PICK_CERT = 41;
    private LinearLayout box;
    private List<TvConn.Desc> found = new ArrayList<>();
    private boolean scanning;

    @Override protected void onCreate(Bundle b) {
        needsConnection = false;
        super.onCreate(b);
        TvConn.get().init(this);
        box = Ui.screen(this, "TV settings", true);
        Ui.barButton(this, "Refresh", v -> scan());
        render();
        scan();
    }

    private void scan() {
        if (scanning) return;
        scanning = true;
        render();
        TvConn.scan(this, list -> { scanning = false; found = list; render(); });
    }

    private void render() {
        box.removeAllViews();
        JSONObject tv = TvConn.tv(this);
        boolean has = TvConn.hasTv(this);

        if (has) {
            box.addView(Ui.section(this, "Your TV"));
            JSONObject pairing = tv.optJSONObject("pairing");
            box.addView(item("📺", tv.optString("name", "Hisense TV").isEmpty() ? "Hisense TV" : tv.optString("name"),
                    tv.optString("ip") + (pairing != null ? " · paired" : " · not paired yet"), null));
            LinearLayout r = Ui.hbox(this);
            TextView again = Ui.button(this, "Pair again", Ui.CARD2, v -> { TvConn.get().pairAgain(); finish(); });
            TextView forget = Ui.button(this, "Forget TV", Ui.CARD2, v -> {
                TvConn.get().disconnect();
                Prefs.put(this, "tv", "{}");
                render();
            });
            LinearLayout.LayoutParams l1 = new LinearLayout.LayoutParams(0, -2, 1);
            l1.setMarginEnd(Ui.dp(this, 10));
            r.addView(again, l1);
            r.addView(forget, new LinearLayout.LayoutParams(0, -2, 1));
            box.addView(r, Ui.lp(-1, -2));
        }

        box.addView(Ui.section(this, "TVs on this Wi-Fi"));
        if (scanning) box.addView(note("Looking for TVs… (takes a few seconds)"));
        else if (found.isEmpty()) box.addView(note("No TV found. Make sure the TV is on and on the same Wi-Fi as this phone, then tap Refresh."));
        for (TvConn.Desc d : found) {
            boolean cur = d.ip.equals(tv.optString("ip"));
            box.addView(item("📺", d.name, d.ip + (d.remoteOff ? " · on, but its remote control isn't answering" : cur ? " · chosen" : " · tap to use this TV"), cur ? null : () -> choose(d.ip, d.name, d.proto)));
        }
        TextView manual = Ui.button(this, "Type the TV's IP address", Ui.CARD2, v -> manualIp());
        LinearLayout.LayoutParams ml = Ui.lp(-1, -2);
        ml.topMargin = Ui.dp(this, 8);
        box.addView(manual, ml);
        box.addView(note("You'll find it on the TV under Settings → Network → Network information."));

        box.addView(Ui.section(this, "Security certificate"));
        if (TvCert.have(this)) {
            box.addView(note("✓ Saved. Newer VIDAA TVs need this to accept the phone."));
            box.addView(Ui.button(this, "Remove certificate", Ui.CARD2, v -> { TvCert.forget(this); render(); }), Ui.lp(-1, -2));
        } else {
            box.addView(note("Older TVs don't need one. Newer VIDAA TVs only accept phones that show Hisense's certificate. "
                    + "Install the free \"VIDAA\" app from the Play Store, then tap the button below; PC Remote copies the certificate from it "
                    + "(you can uninstall the VIDAA app afterwards)."));
            box.addView(Ui.button(this, "Get it from the VIDAA app", Ui.ACCENT, v -> fromApp()), Ui.lp(-1, -2));
            TextView pick = Ui.button(this, "Choose certificate file(s)…", Ui.CARD2, v -> pickFiles());
            LinearLayout.LayoutParams pl = Ui.lp(-1, -2);
            pl.topMargin = Ui.dp(this, 8);
            box.addView(pick, pl);
        }

        box.addView(Ui.section(this, "Turning the TV on from the phone"));
        String mac = tv.optString("mac");
        box.addView(note((mac.isEmpty() ? "The TV's MAC address isn't known yet (it's usually learned automatically once connected)."
                : "TV's MAC address: " + mac)
                + " Also turn on \"Wake on LAN\" / \"Wake on Wireless Network\" in the TV's network or power settings."));
        box.addView(Ui.button(this, mac.isEmpty() ? "Type the TV's MAC address" : "Change MAC address", Ui.CARD2, v -> editMac()), Ui.lp(-1, -2));
    }

    private void choose(String ip, String name, int proto) {
        TvConn.get().disconnect();
        JSONObject o = new JSONObject();
        try {
            o.put("ip", ip);
            o.put("name", name == null ? "" : name);
            if (proto > 0) o.put("proto", proto);
            JSONObject old = TvConn.tv(this);
            if (old.optString("ip").equals(ip) && !old.optString("mac").isEmpty()) o.put("mac", old.optString("mac"));
        } catch (Exception ignored) {}
        TvConn.saveTv(this, o);
        Ui.toast(this, "Connecting… accept on the TV if it asks");
        if (getIntent().getBooleanExtra("first", false)) finish();
        else { startActivity(new Intent(this, TvActivity.class).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP)); finish(); }
    }

    private void manualIp() {
        EditText e = new EditText(this);
        e.setInputType(InputType.TYPE_CLASS_PHONE);
        e.setHint("e.g. 192.168.1.40");
        e.setText(TvConn.tv(this).optString("ip"));
        new AlertDialog.Builder(this).setTitle("TV's IP address").setView(pad(e))
                .setPositiveButton("Use", (d, w) -> {
                    String ip = e.getText().toString().trim();
                    if (!ip.matches("\\d{1,3}(\\.\\d{1,3}){3}")) { Ui.toast(this, "That doesn't look like an IP address"); return; }
                    choose(ip, "", 0);
                })
                .setNegativeButton("Cancel", null).show();
    }

    private void editMac() {
        EditText e = new EditText(this);
        e.setHint("e.g. 1C:30:08:AB:CD:EF");
        e.setText(TvConn.tv(this).optString("mac"));
        new AlertDialog.Builder(this).setTitle("TV's MAC address").setView(pad(e))
                .setMessage("On the TV: Settings → Network → Network information (use the Wi-Fi one if the TV is on Wi-Fi).")
                .setPositiveButton("Save", (d, w) -> {
                    String hex = e.getText().toString().replaceAll("[^0-9A-Fa-f]", "").toUpperCase();
                    if (hex.isEmpty()) { TvConn.setTvField(this, "mac", null); render(); return; }
                    if (hex.length() != 12) { Ui.toast(this, "A MAC address has 12 letters/digits"); return; }
                    TvConn.setTvField(this, "mac", hex.replaceAll("(..)(?!$)", "$1:"));
                    render();
                })
                .setNegativeButton("Cancel", null).show();
    }

    private void fromApp() {
        Ui.toast(this, "Looking…");
        new Thread(() -> {
            String app = TvCert.findInInstalledApps(this);
            runOnUiThread(() -> {
                if (app != null) {
                    Ui.toast(this, "Certificate copied from " + app);
                    TvConn.get().disconnect();
                    render();
                } else {
                    new AlertDialog.Builder(this).setTitle("Not found")
                            .setMessage("Couldn't find the certificate. Install the \"VIDAA\" app (by Hisense) from the Play Store and try again, "
                                    + "or choose the certificate files yourself.")
                            .setPositiveButton("Open Play Store", (d, w) -> {
                                try { startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse("market://search?q=VIDAA%20Hisense&c=apps"))); }
                                catch (Exception ex) { Ui.toast(this, "Play Store not available"); }
                            })
                            .setNegativeButton("Close", null).show();
                }
            });
        }).start();
    }

    private void pickFiles() {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType("*/*");
        i.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
        try { startActivityForResult(i, PICK_CERT); } catch (Exception e) { Ui.toast(this, "No file picker on this phone"); }
    }

    @Override protected void onActivityResult(int rc, int res, Intent data) {
        super.onActivityResult(rc, res, data);
        if (rc != PICK_CERT || res != RESULT_OK || data == null) return;
        List<Uri> uris = new ArrayList<>();
        if (data.getClipData() != null)
            for (int i = 0; i < data.getClipData().getItemCount(); i++) uris.add(data.getClipData().getItemAt(i).getUri());
        else if (data.getData() != null) uris.add(data.getData());
        new Thread(() -> {
            boolean ok = TvCert.importFiles(this, uris);
            runOnUiThread(() -> {
                Ui.toast(this, ok ? "Certificate saved" : "Those files don't contain a usable certificate and key");
                if (ok) TvConn.get().disconnect();
                render();
            });
        }).start();
    }

    // ------------------------------------------------------------------ small views

    private LinearLayout item(String icon, String title, String sub, Runnable onTap) {
        LinearLayout r = Ui.hbox(this);
        Ui.setBg(r, Ui.CARD, 16);
        int p = Ui.dp(this, 14);
        r.setPadding(p, p, p, p);
        TextView i = Ui.text(this, icon, 24, Ui.TEXT);
        i.setPadding(0, 0, Ui.dp(this, 12), 0);
        r.addView(i);
        LinearLayout t = Ui.vbox(this);
        TextView a = Ui.text(this, title, 16, Ui.TEXT);
        a.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        t.addView(a);
        t.addView(Ui.text(this, sub, 13, Ui.MUTED));
        r.addView(t, new LinearLayout.LayoutParams(0, -2, 1));
        if (onTap != null) r.setOnClickListener(v -> { Ui.haptic(v); onTap.run(); });
        LinearLayout.LayoutParams lp = Ui.lp(-1, -2);
        lp.bottomMargin = Ui.dp(this, 8);
        r.setLayoutParams(lp);
        return r;
    }

    private TextView note(String s) {
        TextView t = Ui.text(this, s, 13, Ui.MUTED);
        t.setPadding(Ui.dp(this, 4), 0, Ui.dp(this, 4), Ui.dp(this, 8));
        return t;
    }

    private LinearLayout pad(EditText e) {
        LinearLayout l = Ui.vbox(this);
        int p = Ui.dp(this, 20);
        l.setPadding(p, Ui.dp(this, 8), p, 0);
        l.addView(e);
        return l;
    }
}
