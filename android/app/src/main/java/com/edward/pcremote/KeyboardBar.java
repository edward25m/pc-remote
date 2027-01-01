package com.edward.pcremote;

import android.app.Activity;
import android.content.Context;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * Keyboard for the PC, in two parts:
 *  - inputView: the text you've typed (put it near the top of the screen). It keeps everything you type.
 *  - keysView:  a row of special keys (Ctrl, Alt, Win, arrows, F-keys…) that sits above the phone keyboard.
 */
public class KeyboardBar {
    public final LinearLayout inputView;
    public final HorizontalScrollView keysView;
    private final CaretEditText input;
    private final Activity a;
    private boolean suppress, shown;
    /** Told when the keyboard opens or closes, so the screen can make room for the touchpad. */
    public interface OnShown { void changed(boolean shown); }
    private OnShown onShown;
    public void setOnShown(OnShown l) { onShown = l; }

    /** A text box that tells us when its cursor moves (a tap, or sliding on the space bar). */
    static final class CaretEditText extends EditText {
        Runnable onCaret;
        CaretEditText(Context c) { super(c); }
        @Override protected void onSelectionChanged(int start, int end) {
            super.onSelectionChanged(start, end);
            if (onCaret != null) onCaret.run(); // null while the box is being created
        }
    }

    public KeyboardBar(Activity a) {
        this.a = a;

        // ---- typed text (top) ----
        inputView = Ui.hbox(a);
        inputView.setBackgroundColor(Ui.BAR);
        int p = Ui.dp(a, 8);
        inputView.setPadding(p, p, p, p);
        input = new CaretEditText(a);
        input.onCaret = this::caretSoon;
        input.setHint("Type here: it goes straight to the PC");
        input.setHorizontallyScrolling(false);
        input.setHintTextColor(Ui.MUTED);
        input.setTextColor(Ui.TEXT);
        input.setTextSize(16);
        input.setBackground(Ui.round(a, Ui.CARD, 12));
        input.setPadding(Ui.dp(a, 12), Ui.dp(a, 10), Ui.dp(a, 12), Ui.dp(a, 10));
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE
                | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS); // not "visible password": that made the keyboard show its passwords bar
        input.setImeOptions(EditorInfo.IME_FLAG_NO_EXTRACT_UI | EditorInfo.IME_FLAG_NO_FULLSCREEN);
        input.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO); // not a password box: no password-manager pop-ups
        input.setMaxLines(2);
        input.setVerticalScrollBarEnabled(true);
        input.setGravity(Gravity.TOP | Gravity.START);
        inputView.addView(input, new LinearLayout.LayoutParams(0, -2, 1));
        TextView clear = Ui.text(a, "Clear", 14, Ui.ACCENT_LIGHT);
        clear.setPadding(Ui.dp(a, 12), Ui.dp(a, 10), Ui.dp(a, 6), Ui.dp(a, 10));
        clear.setOnClickListener(v -> clearField()); // only clears this box, not the PC
        inputView.addView(clear);
        inputView.setVisibility(View.GONE);

        input.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int st, int c, int af) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {
                if (suppress) return;
                sync(s.toString());
            }
            @Override public void afterTextChanged(Editable e) {}
        });
        input.setOnKeyListener((v, code, ev) -> {
            if (ev.getAction() != KeyEvent.ACTION_DOWN) return false;
            boolean oneSpot = input.getSelectionStart() == input.getSelectionEnd();
            int at = input.getSelectionStart();
            if (code == KeyEvent.KEYCODE_DEL && oneSpot && at == 0) { press(Keys.BACK); return true; }
            // past the edge of this box: keep going through the text that's already on the PC
            if (code == KeyEvent.KEYCODE_DPAD_LEFT && oneSpot && at == 0) { rowKey(Keys.LEFT); return true; }
            if (code == KeyEvent.KEYCODE_DPAD_RIGHT && oneSpot && at == input.length()) { rowKey(Keys.RIGHT); return true; }
            if (input.length() == 0 && code == KeyEvent.KEYCODE_DPAD_UP) { rowKey(Keys.UP); return true; }
            if (input.length() == 0 && code == KeyEvent.KEYCODE_DPAD_DOWN) { rowKey(Keys.DOWN); return true; }
            return false;
        });
        input.setOnEditorActionListener((v, id, ev) -> { enter(); return true; });

        // ---- special keys (bottom) ----
        keysView = new HorizontalScrollView(a);
        keysView.setHorizontalScrollBarEnabled(false);
        keysView.setBackgroundColor(Ui.BAR);
        LinearLayout keys = Ui.hbox(a);
        keys.setPadding(Ui.dp(a, 6), Ui.dp(a, 6), Ui.dp(a, 6), Ui.dp(a, 6));
        keysView.addView(keys);
        TextView close = keyView(keys, "⌄");
        close.setTextColor(Ui.ACCENT_LIGHT);
        close.setOnClickListener(v -> { Ui.haptic(v); hide(); });
        mod(keys, "Ctrl", Keys.CTRL);
        mod(keys, "Alt", Keys.ALT);
        mod(keys, "Shift", Keys.SHIFT);
        mod(keys, "Win", Keys.WIN);
        key(keys, "Esc", Keys.ESC);
        key(keys, "Tab", Keys.TAB);
        key(keys, "Bksp", Keys.BACK);
        key(keys, "Del", Keys.DEL);
        keyView(keys, "Enter").setOnClickListener(v -> { Ui.haptic(v); enter(); });
        key(keys, "←", Keys.LEFT);
        key(keys, "↑", Keys.UP);
        key(keys, "↓", Keys.DOWN);
        key(keys, "→", Keys.RIGHT);
        key(keys, "Home", Keys.HOME);
        key(keys, "End", Keys.END);
        key(keys, "PgUp", Keys.PGUP);
        key(keys, "PgDn", Keys.PGDN);
        for (int i = 1; i <= 12; i++) key(keys, "F" + i, Keys.F1 + i - 1);
        key(keys, "PrtSc", Keys.PRTSC);
        key(keys, "Ins", Keys.INS);
        key(keys, "Menu", Keys.APPS);
        keysView.setVisibility(View.GONE);

        // When the phone keyboard closes (Back or the down-arrow), close ours too and clear the text box.
        if (android.os.Build.VERSION.SDK_INT >= 30) {
            View decor = a.getWindow().getDecorView();
            decor.setOnApplyWindowInsetsListener((v, ins) -> {
                boolean ime = ins.isVisible(android.view.WindowInsets.Type.ime());
                if (shown && imeWasVisible && !ime) hide();
                imeWasVisible = ime;
                return v.onApplyWindowInsets(ins);
            });
        }
    }

    private boolean imeWasVisible;

    /** What the PC has been sent so far from the box, and where the PC's text cursor is in it. */
    private String sent = "";
    private int pcAt;

    private final Runnable caret = this::syncCaret;

    /** The cursor moved in the box. Waits a moment, so a slide on the space bar goes out as a few bigger steps. */
    private void caretSoon() {
        if (suppress) return;
        input.removeCallbacks(caret);
        input.postDelayed(caret, 30);
    }

    /** Puts the PC's text cursor where it is in the box. */
    private void syncCaret() {
        input.removeCallbacks(caret);
        int s = input.getSelectionStart();
        if (s < 0 || s != input.getSelectionEnd() || s > sent.length()) return;
        moveTo(s);
    }

    private void moveTo(int to) {
        if (to == pcAt) return;
        int n = letters(sent, Math.min(to, pcAt), Math.max(to, pcAt));
        Conn.get().repeat(to < pcAt ? Keys.LEFT : Keys.RIGHT, n);
        pcAt = to;
    }

    /** How many arrow presses it takes to get from one place to another (an emoji is one). */
    static int letters(String s, int from, int to) {
        java.text.BreakIterator it = java.text.BreakIterator.getCharacterInstance();
        it.setText(s);
        int n = 0;
        for (int i = from; i < to && i != java.text.BreakIterator.DONE; i = it.following(i)) n++;
        return n;
    }

    /** The PC's cursor was put somewhere else (a click): start afresh here. */
    public void cursorMoved() { if (shown && input.length() > 0) clearField(); }

    private void enter() {
        if (input.length() == 0 || Conn.get().anyHeld()) { press(Keys.ENTER); entered(); return; }
        replace(input.getSelectionStart(), input.getSelectionEnd(), "\n");
    }

    /** Changes the box; the change then goes to the PC like typing does. */
    private void replace(int from, int to, String s) { input.getText().replace(Math.min(from, to), Math.max(from, to), s); }

    /** A key from the row above the phone keyboard. Arrows and deleting work in the box while it has text. */
    private void rowKey(int vk) {
        int s = Math.min(input.getSelectionStart(), input.getSelectionEnd()), e = Math.max(input.getSelectionStart(), input.getSelectionEnd());
        String t = input.getText().toString();
        if (!Conn.get().anyHeld() && s >= 0 && !t.isEmpty()) {
            java.text.BreakIterator it = java.text.BreakIterator.getCharacterInstance();
            it.setText(t);
            int prev = s > 0 ? it.preceding(s) : -1, next = e < t.length() ? it.following(e) : -1;
            if (vk == Keys.LEFT && (s != e || prev >= 0)) { input.setSelection(s != e ? s : prev); return; }
            if (vk == Keys.RIGHT && (s != e || next >= 0)) { input.setSelection(s != e ? e : next); return; }
            if (vk == Keys.BACK && (s != e || prev >= 0)) { replace(s != e ? s : prev, e, ""); return; }
            if (vk == Keys.DEL && (s != e || next >= 0)) { replace(s, s != e ? e : next, ""); return; }
        }
        boolean moves = vk == Keys.LEFT || vk == Keys.RIGHT || vk == Keys.UP || vk == Keys.DOWN || vk == Keys.HOME || vk == Keys.END
                || vk == Keys.PGUP || vk == Keys.PGDN || vk == Keys.TAB || Conn.get().anyHeld();
        press(vk);
        if (moves) clearField(); // we no longer know where the PC's cursor is in this text
    }

    /**
     * Sends what changed. Keyboards often replace the whole word for each letter (and when they correct it),
     * so only the part that's really different is deleted and typed again.
     */
    private void sync(String now) {
        int[] d = diff(sent, now, pcAt);
        int same = d[0], end = d[1];
        String add = now.substring(same, now.length() - (sent.length() - end));
        if (same == end && add.isEmpty()) return;
        boolean combo = Conn.get().anyHeld();
        if (combo && add.isEmpty()) { Conn.get().keys(Keys.BACK); input.post(this::clearField); return; } // Ctrl+Backspace…
        moveTo(end);
        Conn.get().repeat(Keys.BACK, sent.codePointCount(same, end));
        sent = now;
        pcAt = same + add.length();
        if (add.equals("\n") && combo) press(Keys.ENTER);
        else if (!add.isEmpty()) typed(add);
        if (combo) input.post(this::clearField); // that was a shortcut (Ctrl+A…), not text
        else caretSoon();
        if (add.contains("\n")) entered();
    }

    /** Which part of the old text was replaced: {start, end}. Prefers a change right at the cursor. */
    static int[] diff(String old, String now, int at) {
        int max = Math.min(old.length(), now.length()), same = 0, tail = 0;
        while (same < max && same < at && old.charAt(same) == now.charAt(same)) same++;
        if (same > 0 && Character.isHighSurrogate(now.charAt(same - 1))) same--; // never split an emoji
        while (tail < max - same && old.charAt(old.length() - 1 - tail) == now.charAt(now.length() - 1 - tail)) tail++;
        if (tail > 0 && Character.isLowSurrogate(now.charAt(now.length() - tail))) tail--;
        return new int[]{same, old.length() - tail};
    }

    // ---- opened by itself (a tap landed in a text box on the PC) ----
    private boolean auto, autoMulti;

    /** A tap landed in a text box. multi: a document, where Enter is just a new line. */
    public void openFor(boolean multi) {
        if (shown) {
            if (auto) autoMulti = multi;
            clearField(); // the cursor moved, so start a fresh line here
            return;
        }
        show();
        auto = true;
        autoMulti = multi;
    }

    /** A tap landed outside any text box: closes the keyboard, unless you opened it yourself. */
    public void closeIfAuto() { if (shown && auto) hide(); }

    /** Enter was pressed: done with this box. */
    private void entered() { if (auto && !autoMulti) input.post(this::closeIfAuto); }

    /** Typed text goes to the PC; a held Win / Alt / Ctrl / Shift is pressed with the first letter (Win+R…). */
    private void typed(String s) { Conn.get().text(s); }

    /** Presses a key together with any held Win / Alt / Ctrl / Shift (which are then let go). */
    private void press(int vk) { syncCaret(); Conn.get().keys(vk); }

    private void clearField() { suppress = true; input.setText(""); sent = ""; pcAt = 0; suppress = false; }

    private TextView keyView(LinearLayout row, String label) {
        TextView t = Ui.text(a, label, 15, Ui.TEXT);
        t.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        t.setGravity(Gravity.CENTER);
        t.setMinWidth(Ui.dp(a, 46));
        t.setPadding(Ui.dp(a, 10), Ui.dp(a, 10), Ui.dp(a, 10), Ui.dp(a, 10));
        Ui.setBg(t, Ui.CARD2, 10);
        LinearLayout.LayoutParams lp = Ui.lp(-2, -2);
        lp.setMarginEnd(Ui.dp(a, 6));
        row.addView(t, lp);
        return t;
    }

    private void key(LinearLayout row, String label, int vk) {
        TextView t = keyView(row, label);
        t.setOnClickListener(v -> { Ui.haptic(v); rowKey(vk); });
        if (vk == Keys.LEFT || vk == Keys.RIGHT || vk == Keys.UP || vk == Keys.DOWN || vk == Keys.BACK || vk == Keys.DEL)
            t.setOnLongClickListener(v -> { // keeps going while held
                Ui.haptic(v);
                v.post(new Runnable() { @Override public void run() { if (v.isPressed()) { rowKey(vk); v.postDelayed(this, 70); } } });
                return true;
            });
    }

    /** Ctrl / Alt / Shift / Win: tap (or hold) to keep it down for the next key; tap again to let go. */
    private void mod(LinearLayout row, String label, int vk) {
        TextView t = keyView(row, label);
        Hold.modifier(t, vk, 10, () -> Conn.get().hold(vk, true));
    }

    public void show() {
        shown = true;
        auto = false;
        inputView.setVisibility(View.VISIBLE);
        keysView.setVisibility(View.VISIBLE);
        Ui.paintMods(keysView);
        input.requestFocus();
        input.postDelayed(() -> {
            InputMethodManager imm = (InputMethodManager) a.getSystemService(Context.INPUT_METHOD_SERVICE);
            imm.showSoftInput(input, InputMethodManager.SHOW_IMPLICIT);
        }, 150);
        if (onShown != null) onShown.changed(true);
    }

    public void hide() {
        shown = false;
        auto = false;
        InputMethodManager imm = (InputMethodManager) a.getSystemService(Context.INPUT_METHOD_SERVICE);
        imm.hideSoftInputFromWindow(input.getWindowToken(), 0);
        inputView.setVisibility(View.GONE);
        keysView.setVisibility(View.GONE);
        clearField(); // the box keeps your text while you type, and starts empty next time
        if (onShown != null) onShown.changed(false);
    }

    public void toggle() { if (shown) hide(); else show(); }

    public boolean isShown() { return shown; }
}
