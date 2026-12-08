package com.edward.pcremote;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.os.Bundle;
import android.view.KeyEvent;
import android.view.View;
import android.widget.LinearLayout;

import org.json.JSONObject;

/** Shared behaviour: volume keys, clipboard sync, and leaving the screen if the PC disconnects. */
public abstract class BaseActivity extends Activity implements Conn.Listener {
    protected Conn conn;
    /** Screens that need a connection close themselves when it drops. */
    protected boolean needsConnection = true;
    private static long lastClipTs = -1;

    /** Full-screen views (screen, player) keep their black theme. */
    protected boolean keepTheme = false;

    @Override protected void onCreate(Bundle b) {
        if (keepTheme) Ui.loadColors(this); else Ui.apply(this);
        super.onCreate(b);
        // No password-manager pop-ups ("Save password?") for the typing boxes: they're for the PC, not logins.
        getWindow().getDecorView().setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS);
        conn = Conn.get();
        conn.init(this);
        Transfers.init(this);
    }

    private TransferBar transferBar;

    /** Every screen gets the slim file-transfer strip on top (hidden unless a file is moving). */
    @Override public void setContentView(View v) {
        if (keepTheme) { super.setContentView(v); return; }
        if (transferBar != null) transferBar.detach(); // screen rebuilt
        LinearLayout wrap = new LinearLayout(this);
        wrap.setOrientation(LinearLayout.VERTICAL);
        transferBar = new TransferBar(this);
        wrap.addView(transferBar, new LinearLayout.LayoutParams(-1, -2));
        wrap.addView(v, new LinearLayout.LayoutParams(-1, 0, 1));
        super.setContentView(wrap);
        transferBar.attach();
    }

    @Override protected void onDestroy() {
        if (transferBar != null) transferBar.detach();
        super.onDestroy();
    }

    @Override protected void onResume() {
        super.onResume();
        conn.addListener(this);
        Watcher.screenShown(this);
        if (needsConnection && conn.state == Conn.IDLE && !Watcher.reconnecting()) finish();
    }

    @Override protected void onPause() {
        conn.clearHeld(); // a held Win/Alt/Ctrl/Shift doesn't follow you out of the screen
        cancelAutofill();
        conn.removeListener(this);
        Watcher.screenHidden();
        super.onPause();
    }

    @Override public void onState(int s) {
        if (needsConnection && s == Conn.IDLE) {
            if (Watcher.reconnecting()) {
                // stay on this screen: it works again as soon as the connection is back
                if (!toldReconnecting) { toldReconnecting = true; Ui.toast(this, "Connection dropped. Reconnecting…"); }
            } else {
                Ui.toast(this, conn.error.isEmpty() ? "Disconnected from the PC" : conn.error);
                finish();
            }
        }
        if (s == Conn.CONNECTED && toldReconnecting) { toldReconnecting = false; Ui.toast(this, "Reconnected"); onReconnected(); }
    }

    private boolean toldReconnecting;
    private static boolean blockedShown;

    /** Lights up held Win / Alt / Ctrl / Shift buttons wherever they are on this screen. */
    @Override public void onMods() { Ui.paintMods(getWindow().getDecorView()); }

    private void cancelAutofill() {
        try {
            android.view.autofill.AutofillManager af = getSystemService(android.view.autofill.AutofillManager.class);
            if (af != null) af.cancel();
        } catch (Exception ignored) {}
    }

    /** Screens that stream something (screen view, file list) restart it here. */
    protected void onReconnected() {}

    @Override public void onMessage(String t, JSONObject m) {
        if (t.equals("error")) Ui.toast(this, m.optString("msg"));
        if (t.equals("blocked") && !isFinishing() && !blockedShown) {
            blockedShown = true;
            new android.app.AlertDialog.Builder(this).setTitle("The PC is ignoring the mouse")
                    .setMessage(m.optString("msg")).setPositiveButton("OK", null).show();
        }
    }

    @Override public boolean dispatchKeyEvent(KeyEvent e) {
        int k = e.getKeyCode();
        if ((k == KeyEvent.KEYCODE_VOLUME_UP || k == KeyEvent.KEYCODE_VOLUME_DOWN)
                && !"off".equals(Prefs.volMode(this)) && conn.isConnected()) {
            if (e.getAction() == KeyEvent.ACTION_DOWN)
                conn.keysPlain(k == KeyEvent.KEYCODE_VOLUME_UP ? Keys.VOLUP : Keys.VOLDOWN);
            return true;
        }
        return super.dispatchKeyEvent(e);
    }

    @Override public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        // Android only lets apps read the clipboard while they're on screen, so sync it then.
        if (hasFocus && conn.isConnected() && Prefs.clipSync(this)) {
            try {
                ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
                // only read when something new was copied (reading shows Android's "pasted" message)
                android.content.ClipDescription desc = cm.getPrimaryClipDescription();
                if (desc == null) return;
                long ts = android.os.Build.VERSION.SDK_INT >= 26 ? desc.getTimestamp() : 0;
                if (ts != 0 && ts == lastClipTs) return;
                lastClipTs = ts;
                if (!desc.hasMimeType("text/*")) return;
                ClipData cd = cm.getPrimaryClip();
                if (cd != null && cd.getItemCount() > 0) {
                    CharSequence s = cd.getItemAt(0).coerceToText(this);
                    if (s != null && s.length() > 0 && s.length() < 200000) conn.sendClipboard(s.toString());
                }
            } catch (Exception ignored) {}
        }
    }
}
