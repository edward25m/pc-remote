package com.edward.pcremote;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/**
 * The TV's Bluetooth on/off, done the way you do it by hand: the app replays the remote keys you recorded
 * (e.g. Menu, Right ×4, Up). There is no Wi-Fi command for it, so these steps are the only way.
 * Steps are saved as [{"k":"KEY_MENU","n":1}, {"k":"KEY_RIGHT","n":4}, …].
 */
final class TvBt {
    private TvBt() {}

    static volatile boolean recording;
    private static final List<String> rec = new ArrayList<>();
    private static final Handler h = new Handler(Looper.getMainLooper());
    /** Called on the main thread each time a key is recorded. */
    static Runnable onRecorded;
    private static boolean running;

    /** Keys offered when adding a step by hand (and their names). */
    static final String[][] KEYS = {
            {"KEY_MENU", "Menu (quick menu)"}, {"KEY_UP", "Up"}, {"KEY_DOWN", "Down"}, {"KEY_LEFT", "Left"}, {"KEY_RIGHT", "Right"},
            {"KEY_OK", "OK"}, {"KEY_RETURNS", "Back"}, {"KEY_HOME", "Home"}, {"KEY_EXIT", "Exit"}, {"KEY_INFO", "Info"}};

    static String name(String k) {
        for (String[] p : KEYS) if (p[0].equals(k)) return p[1];
        return k.startsWith("KEY_") ? k.substring(4).charAt(0) + k.substring(5).toLowerCase(java.util.Locale.US) : k;
    }

    // ---------------- recording ----------------

    static void startRecording() { synchronized (rec) { rec.clear(); } recording = true; }

    static void recorded(String k) {
        synchronized (rec) { rec.add(k); }
        Runnable r = onRecorded;
        if (r != null) h.post(r);
    }

    /** What has been recorded so far, with repeats merged (Right, Right, Right → Right ×3). */
    static JSONArray recordedSteps() {
        List<String> copy;
        synchronized (rec) { copy = new ArrayList<>(rec); }
        JSONArray a = new JSONArray();
        JSONObject last = null;
        for (String k : copy) {
            if (last != null && last.optString("k").equals(k)) {
                try { last.put("n", last.optInt("n", 1) + 1); } catch (Exception ignored) {}
            } else {
                last = step(k, 1);
                a.put(last);
            }
        }
        return a;
    }

    static JSONArray stopRecording(Context c) {
        recording = false;
        JSONArray a = recordedSteps();
        if (a.length() > 0) save(c, a);
        return a;
    }

    static JSONObject step(String k, int n) {
        JSONObject o = new JSONObject();
        try { o.put("k", k); o.put("n", n); } catch (Exception ignored) {}
        return o;
    }

    // ---------------- saved steps ----------------

    static JSONArray load(Context c) {
        try { return new JSONArray(Prefs.sp(c).getString("tv_bt_steps", "[]")); } catch (Exception e) { return new JSONArray(); }
    }

    static void save(Context c, JSONArray a) { Prefs.put(c, "tv_bt_steps", a.toString()); }

    static boolean has(Context c) { return load(c).length() > 0; }

    static boolean slow(Context c) { return Prefs.sp(c).getBoolean("tv_bt_slow", false); }

    // ---------------- replay ----------------

    /** Presses the saved keys one after another, with a pause after each so the TV keeps up. */
    static boolean run(Context c) {
        TvConn tv = TvConn.get();
        if (running || !tv.isConnected()) return false;
        JSONArray a = load(c);
        List<String> keys = new ArrayList<>();
        for (int i = 0; i < a.length(); i++) {
            JSONObject o = a.optJSONObject(i);
            if (o == null) continue;
            for (int n = 0; n < Math.max(1, o.optInt("n", 1)); n++) keys.add(o.optString("k"));
        }
        if (keys.isEmpty()) return false;
        running = true;
        float f = slow(c) ? 1.8f : 1f;
        long t = 0;
        for (int i = 0; i < keys.size(); i++) {
            String k = keys.get(i);
            h.postDelayed(() -> tv.key(k), t);
            // menus need a moment to open; plain moves are quicker
            boolean opens = k.equals("KEY_MENU") || k.equals("KEY_HOME") || k.equals("KEY_OK");
            t += Math.round((opens ? 1300 : 450) * f);
        }
        h.postDelayed(() -> running = false, t);
        return true;
    }

    static boolean running() { return running; }
}
