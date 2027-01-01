package com.edward.pcremote;

import android.app.Activity;
import android.app.AlertDialog;
import android.view.Gravity;
import android.view.View;

import java.util.ArrayList;
import java.util.List;

/** The laptop's power choices, shared by the Power page and the power button on the Mouse page. */
final class PowerMenu {
    private PowerMenu() {}

    static final class Item {
        final String icon, label, action;
        final boolean confirm;
        Item(String icon, String label, String action, boolean confirm) {
            this.icon = icon; this.label = label; this.action = action; this.confirm = confirm;
        }
    }

    static final Item[] ITEMS = {
            new Item("power", "Shut down", "shutdown", true),
            new Item("restart", "Restart", "restart", true),
            new Item("moon", "Sleep", "sleep", true),
            new Item("snow", "Hibernate", "hibernate", true),
            new Item("lock", "Lock", "lock", false),
            new Item("signout", "Sign out", "signout", true),
            new Item("screen_off", "Screen off", "screen_off", false),
            new Item("cancel", "Cancel shutdown", "cancel", false),
    };

    static void run(Activity a, Item it) {
        Conn conn = Conn.get();
        if (!conn.isConnected()) { Ui.toast(a, "Not connected to the laptop"); return; }
        if (!it.confirm) { conn.power(it.action); Ui.toast(a, it.label); return; }
        new AlertDialog.Builder(a)
                .setTitle(it.label + "?")
                .setMessage(conn.pcName() + " will " + it.label.toLowerCase() + " now. Unsaved work may be lost.")
                .setPositiveButton(it.label, (d, w) -> conn.power(it.action))
                .setNegativeButton("Cancel", null)
                .show();
    }

    static void show(Activity a, View anchor) {
        List<Popup.Row> rows = new ArrayList<>();
        for (Item it : ITEMS) rows.add(new Popup.Row(it.icon, it.label, () -> run(a, it)));
        Popup.list(a, anchor, Gravity.START, rows);
    }
}
