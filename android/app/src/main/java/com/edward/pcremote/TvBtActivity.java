package com.edward.pcremote;

import android.app.AlertDialog;
import android.graphics.Typeface;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.NumberPicker;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Settings → TV Bluetooth steps. Record the keys you press to switch the TV's Bluetooth on or off, then fix
 * them in the list. The Bluetooth button on the Mouse page (TV side) replays them.
 */
public class TvBtActivity extends BaseActivity implements TvConn.Listener {
    private TvConn tv;
    private TextView status, recBtn, testBtn;
    private LinearLayout list, recorder;

    @Override protected void onCreate(Bundle b) {
        needsConnection = false;
        super.onCreate(b);
        tv = TvConn.get();
        tv.init(this);
        LinearLayout c = Ui.screen(this, "TV Bluetooth", true);

        TextView intro = Ui.text(this, "There's no Wi-Fi command for the TV's Bluetooth, so the app presses the same keys you do.\n\n"
                + "1. Tap Record.\n2. Press the keys below as you normally would (e.g. Menu, Right a few times, Up).\n"
                + "3. Tap Stop once Bluetooth has switched.\n\nThe same steps switch it on and off. Fix any step by tapping it.", 14, Ui.TEXT);
        intro.setLineSpacing(0, 1.15f);
        c.addView(intro, Ui.lp(-1, -2));

        status = Ui.text(this, "", 13, Ui.MUTED);
        status.setPadding(0, Ui.dp(this, 10), 0, 0);
        c.addView(status, Ui.lp(-1, -2));

        LinearLayout btns = Ui.hbox(this);
        btns.setPadding(0, Ui.dp(this, 12), 0, 0);
        recBtn = Ui.button(this, "●  Record", Ui.CARD2, v -> toggleRecord());
        testBtn = Ui.button(this, "▶  Test", Ui.CARD2, v -> test());
        TextView clear = Ui.button(this, "Clear", Ui.CARD2, v -> confirmClear());
        LinearLayout.LayoutParams l1 = new LinearLayout.LayoutParams(0, -2, 1.3f);
        l1.setMarginEnd(Ui.dp(this, 8));
        LinearLayout.LayoutParams l2 = new LinearLayout.LayoutParams(0, -2, 1);
        l2.setMarginEnd(Ui.dp(this, 8));
        btns.addView(recBtn, l1);
        btns.addView(testBtn, l2);
        btns.addView(clear, new LinearLayout.LayoutParams(0, -2, 1));
        c.addView(btns, Ui.lp(-1, -2));

        // the keys to press while recording
        recorder = Ui.vbox(this);
        recorder.setGravity(Gravity.CENTER_HORIZONTAL);
        recorder.setBackground(Ui.round(this, TvViews.body(), 24));
        int p = Ui.dp(this, 14);
        recorder.setPadding(p, p, p, p);
        LinearLayout keys = Ui.hbox(this);
        String[][] ks = {{"menu", "KEY_MENU", "Menu"}, {"home", "KEY_HOME", "Home"}, {"back", "KEY_RETURNS", "Back"}, {"exit", "KEY_EXIT", "Exit"}};
        for (String[] k : ks) {
            LinearLayout cell = Ui.vbox(this);
            cell.setGravity(Gravity.CENTER_HORIZONTAL);
            TvViews.Key key = new TvViews.Key(this, k[0], null, k[1], false, tv::key);
            cell.addView(key, new LinearLayout.LayoutParams(Ui.dp(this, 52), Ui.dp(this, 52)));
            TextView t = Ui.text(this, k[2], 11, Ui.MUTED);
            t.setPadding(0, Ui.dp(this, 4), 0, 0);
            cell.addView(t);
            keys.addView(cell, new LinearLayout.LayoutParams(0, -2, 1));
        }
        recorder.addView(keys, Ui.lp(-1, -2));
        TvViews.DPad dpad = new TvViews.DPad(this, tv::key);
        LinearLayout.LayoutParams dl = new LinearLayout.LayoutParams(Ui.dp(this, 210), Ui.dp(this, 210));
        dl.topMargin = Ui.dp(this, 14);
        recorder.addView(dpad, dl);
        LinearLayout.LayoutParams rl = Ui.lp(-1, -2);
        rl.topMargin = Ui.dp(this, 12);
        c.addView(recorder, rl);

        c.addView(Ui.section(this, "Steps"));
        list = Ui.vbox(this);
        c.addView(list, Ui.lp(-1, -2));

        c.addView(Ui.section(this, "Speed"));
        TextView speed = Ui.text(this, "", 15, Ui.TEXT);
        speed.setPadding(Ui.dp(this, 4), Ui.dp(this, 4), Ui.dp(this, 4), Ui.dp(this, 16));
        speed.setOnClickListener(v -> {
            Prefs.put(this, "tv_bt_slow", !TvBt.slow(this));
            speedLabel(speed);
        });
        speedLabel(speed);
        c.addView(speed, Ui.lp(-1, -2));

        TvBt.onRecorded = this::render;
        render();
    }

    private void speedLabel(TextView t) {
        t.setText(TvBt.slow(this) ? "Slow (tap for normal): for when the TV is slow to open its menu"
                : "Normal (tap for slow): use slow if the TV misses steps");
    }

    @Override protected void onResume() {
        super.onResume();
        tv.addListener(this);
        if (TvConn.hasTv(this) && tv.state == TvConn.IDLE) tv.connect();
        render();
    }

    @Override protected void onPause() {
        tv.removeListener(this);
        super.onPause();
    }

    @Override protected void onDestroy() {
        if (TvBt.recording) TvBt.stopRecording(this);
        TvBt.onRecorded = null;
        super.onDestroy();
    }

    @Override public void onTvState() { render(); }
    @Override public void onTvData(String kind, Object data) { }

    private void toggleRecord() {
        if (TvBt.recording) {
            JSONArray a = TvBt.stopRecording(this);
            Ui.toast(this, a.length() == 0 ? "Nothing was recorded" : "Saved " + a.length() + " steps");
        } else {
            if (!TvConn.hasTv(this)) { startActivity(new android.content.Intent(this, TvSetupActivity.class)); return; }
            TvBt.startRecording();
        }
        render();
    }

    private void test() {
        if (TvBt.recording) { Ui.toast(this, "Stop recording first"); return; }
        if (!TvBt.has(this)) { Ui.toast(this, "Record the steps first"); return; }
        if (!tv.isConnected()) { Ui.toast(this, "Not connected to the TV"); return; }
        if (TvBt.run(this)) Ui.toast(this, "Pressing the steps on the TV…");
    }

    private void confirmClear() {
        if (!TvBt.has(this)) return;
        new AlertDialog.Builder(this).setMessage("Remove all the steps?")
                .setPositiveButton("Remove", (d, w) -> { TvBt.save(this, new JSONArray()); render(); })
                .setNegativeButton("Cancel", null).show();
    }

    private void render() {
        boolean rec = TvBt.recording;
        status.setText(!TvConn.hasTv(this) ? "No TV chosen yet. Set it up on the TV remote page first."
                : tv.isConnected() ? (rec ? "● Recording: press the keys below" : "Connected to the TV")
                : tv.state == TvConn.CONNECTING ? "Connecting to the TV…" : "Not connected to the TV");
        status.setTextColor(rec ? Ui.ACCENT_LIGHT : tv.isConnected() ? Ui.ON : Ui.MUTED);
        recBtn.setText(rec ? "■  Stop" : "●  Record");
        Ui.setBg(recBtn, rec ? Ui.ACCENT : Ui.CARD2, 14);
        recBtn.setTextColor(rec ? Ui.WHITE : Ui.TEXT);
        recorder.setVisibility(rec ? View.VISIBLE : View.GONE);

        list.removeAllViews();
        JSONArray a = rec ? TvBt.recordedSteps() : TvBt.load(this);
        for (int i = 0; i < a.length(); i++) {
            JSONObject o = a.optJSONObject(i);
            int n = o.optInt("n", 1);
            TextView row = Ui.text(this, (i + 1) + ".  " + TvBt.name(o.optString("k")) + (n > 1 ? "  ×" + n : ""), 16, Ui.TEXT);
            row.setPadding(Ui.dp(this, 14), Ui.dp(this, 12), Ui.dp(this, 14), Ui.dp(this, 12));
            Ui.setBg(row, Ui.CARD, 12);
            final int idx = i;
            if (!rec) row.setOnClickListener(v -> editStep(idx));
            LinearLayout.LayoutParams lp = Ui.lp(-1, -2);
            lp.bottomMargin = Ui.dp(this, 6);
            list.addView(row, lp);
        }
        if (a.length() == 0) {
            TextView none = Ui.text(this, rec ? "Press a key…" : "No steps yet.", 14, Ui.MUTED);
            none.setPadding(Ui.dp(this, 4), 0, 0, Ui.dp(this, 6));
            list.addView(none);
        }
        if (!rec) {
            TextView add = Ui.text(this, "+  Add a step", 15, Ui.ACCENT_LIGHT);
            add.setTypeface(Typeface.DEFAULT_BOLD);
            add.setPadding(Ui.dp(this, 4), Ui.dp(this, 8), 0, Ui.dp(this, 4));
            add.setOnClickListener(v -> pickKey(-1));
            list.addView(add);
        }
    }

    private void editStep(int i) {
        JSONArray a = TvBt.load(this);
        JSONObject o = a.optJSONObject(i);
        if (o == null) return;
        String[] items = {"How many times", "Change the key", "Move up", "Remove"};
        new AlertDialog.Builder(this).setTitle(TvBt.name(o.optString("k")))
                .setItems(items, (d, w) -> {
                    if (w == 0) pickCount(i, o.optString("k"), o.optInt("n", 1));
                    else if (w == 1) pickKey(i);
                    else if (w == 2 && i > 0) {
                        JSONArray out = new JSONArray();
                        for (int k = 0; k < a.length(); k++) {
                            if (k == i - 1) out.put(a.opt(i));
                            if (k != i) out.put(a.opt(k));
                        }
                        TvBt.save(this, out);
                        render();
                    } else if (w == 3) {
                        JSONArray out = new JSONArray();
                        for (int k = 0; k < a.length(); k++) if (k != i) out.put(a.opt(k));
                        TvBt.save(this, out);
                        render();
                    }
                }).show();
    }

    /** i = step to change, or -1 to add one at the end. */
    private void pickKey(int i) {
        String[] names = new String[TvBt.KEYS.length];
        for (int k = 0; k < names.length; k++) names[k] = TvBt.KEYS[k][1];
        new AlertDialog.Builder(this).setTitle(i < 0 ? "Add a step" : "Change the key")
                .setItems(names, (d, w) -> {
                    String key = TvBt.KEYS[w][0];
                    if (i < 0) pickCount(-1, key, 1);
                    else {
                        JSONArray a = TvBt.load(this);
                        try { a.getJSONObject(i).put("k", key); } catch (Exception ignored) {}
                        TvBt.save(this, a);
                        render();
                    }
                }).setNegativeButton("Cancel", null).show();
    }

    private void pickCount(int i, String key, int current) {
        NumberPicker np = new NumberPicker(this);
        np.setMinValue(1);
        np.setMaxValue(20);
        np.setValue(Math.max(1, Math.min(20, current)));
        new AlertDialog.Builder(this).setTitle(TvBt.name(key) + ": how many times?").setView(np)
                .setPositiveButton("OK", (d, w) -> {
                    JSONArray a = TvBt.load(this);
                    if (i < 0) a.put(TvBt.step(key, np.getValue()));
                    else try { a.getJSONObject(i).put("n", np.getValue()); } catch (Exception ignored) {}
                    TvBt.save(this, a);
                    render();
                }).setNegativeButton("Cancel", null).show();
    }
}
