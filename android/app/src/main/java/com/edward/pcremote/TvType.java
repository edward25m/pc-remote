package com.edward.pcremote;

import android.app.Activity;
import android.app.AlertDialog;
import android.os.Handler;
import android.os.Looper;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;

/** "Type on the TV": a text box on the phone whose text goes into the text box that's open on the TV. */
final class TvType {
    private TvType() {}

    private static AlertDialog dlg;
    private static long closedAt;
    private static final Handler h = new Handler(Looper.getMainLooper());

    static boolean showing() { return dlg != null && dlg.isShowing(); }

    /** The TV said a text box opened (search, browser address bar…): bring up the phone keyboard. */
    static void onTextbox(Activity a, Object data) {
        if (data != null && !showing() && System.currentTimeMillis() - closedAt > 4000) show(a);
    }

    static void show(Activity a) {
        TvConn tv = TvConn.get();
        if (a.isFinishing()) return;
        if (!tv.isConnected()) {
            Ui.toast(a, tv.state == TvConn.CONNECTING ? "Still connecting to the TV…" : "Not connected to the TV");
            if (tv.state == TvConn.IDLE && TvConn.hasTv(a)) tv.connect();
            return;
        }
        if (showing()) return;
        EditText e = new EditText(a);
        e.setHint("Type here, then Send");
        e.setTextSize(18);
        e.setSingleLine(true);
        e.setImeOptions(EditorInfo.IME_ACTION_SEND);
        LinearLayout box = Ui.vbox(a);
        int p = Ui.dp(a, 20);
        box.setPadding(p, Ui.dp(a, 8), p, 0);
        box.addView(e);
        TextView tip = Ui.text(a, "Opens by itself when a search bar or text box is selected on the TV. Type here and tap Send.", 12, Ui.MUTED);
        tip.setPadding(0, Ui.dp(a, 6), 0, 0);
        box.addView(tip);
        AlertDialog d = new AlertDialog.Builder(a)
                .setTitle("Type on the TV")
                .setView(box)
                .setPositiveButton("Send", (x, w) -> send(e, false))
                .setNeutralButton("Send + OK", (x, w) -> send(e, true))
                .setNegativeButton("Close", null)
                .create();
        d.setOnDismissListener(x -> { closedAt = System.currentTimeMillis(); if (dlg == d) dlg = null; });
        e.setOnEditorActionListener((v, id, ev) -> { send(e, false); d.dismiss(); return true; });
        d.getWindow().setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE);
        dlg = d;
        d.show();
        e.requestFocus();
    }

    private static void send(EditText e, boolean thenOk) {
        TvConn tv = TvConn.get();
        String s = e.getText().toString();
        if (!s.isEmpty() && tv.isConnected()) tv.text(s);
        if (thenOk) h.postDelayed(() -> { if (tv.isConnected()) tv.key("KEY_OK"); }, 400);
    }
}
