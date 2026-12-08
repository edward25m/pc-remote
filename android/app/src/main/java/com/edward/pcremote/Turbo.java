package com.edward.pcremote;

import android.content.Context;
import android.content.pm.PackageManager;
import android.net.wifi.SoftApConfiguration;
import android.net.wifi.WifiConfiguration;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;

import org.json.JSONObject;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

/**
 * Turbo transfer: for big files the phone opens a private hotspot (no internet sharing, so it never uses mobile data)
 * and the PC briefly leaves its home Wi-Fi to join it. Files then go straight between the two, often on 5 GHz,
 * instead of through the router twice. The PC connects to us; we ask it for files over a control connection.
 * When the last transfer ends (plus a few seconds' grace for the next file), the PC goes back to its Wi-Fi.
 */
final class Turbo {
    private static final Object lock = new Object();
    private static final Handler bg;
    static {
        HandlerThread t = new HandlerThread("turbo");
        t.start();
        bg = new Handler(t.getLooper());
    }

    private static WifiManager.LocalOnlyHotspotReservation reservation;
    private static ServerSocket server;
    private static Socket ctl;
    private static DataOutputStream ctlOut;
    private static DataInputStream ctlIn;
    private static final Object callLock = new Object();
    private static final LinkedBlockingQueue<Socket> dataQ = new LinkedBlockingQueue<>();
    private static String key;
    private static int users;
    static volatile boolean active;
    private static boolean toldPermission;
    /** Set while we wait for the PC to join; the PC's "turbo_fail" message ends the wait early. */
    private static volatile CountDownLatch waiting;
    private static volatile String failWhy;
    /** After a failure, don't try again for a while (a batch of files would otherwise retry for each file). */
    private static long failedAt;

    private Turbo() {}

    /** Should a transfer of this many bytes use Turbo? (Settings: keep internet, size limit; Wi-Fi only.) */
    static boolean wanted(Context c, long bytes) {
        return !Prefs.keepInternet(c) && Conn.get().isWifi() && bytes >= Prefs.turboMin(c);
    }

    static boolean permitted(Context c) {
        if (Build.VERSION.SDK_INT >= 33)
            return c.checkSelfPermission(android.Manifest.permission.NEARBY_WIFI_DEVICES) == PackageManager.PERMISSION_GRANTED;
        return c.checkSelfPermission(android.Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED;
    }

    static String permissionName() {
        return Build.VERSION.SDK_INT >= 33 ? android.Manifest.permission.NEARBY_WIFI_DEVICES : android.Manifest.permission.ACCESS_FINE_LOCATION;
    }

    /**
     * Blocks until the PC is on the phone's private hotspot and connected to us (up to about a minute).
     * Every successful call must be matched by {@link #release()}. Returns false if Turbo can't be used now.
     */
    static boolean ensure(Context app) {
        synchronized (lock) {
            bg.removeCallbacksAndMessages(null); // a pending "leave" is no longer needed
            if (active) { users++; return true; }
            if (!permitted(app)) {
                if (!toldPermission) {
                    toldPermission = true;
                    new Handler(Looper.getMainLooper()).post(() -> Ui.toast(app, "Turbo transfer needs the \"Nearby devices\" permission. Open the Files page to allow it."));
                }
                return false;
            }
            Conn conn = Conn.get();
            if (!conn.isConnected() || !conn.isWifi()) return false;
            if (System.currentTimeMillis() - failedAt < 90_000) return false;
            failWhy = null;
            try {
                String[] ap = startHotspot(app);
                server = new ServerSocket();
                server.setReuseAddress(true);
                server.bind(new InetSocketAddress(0));
                int port = server.getLocalPort();
                byte[] r = new byte[16];
                new SecureRandom().nextBytes(r);
                StringBuilder sb = new StringBuilder();
                for (byte b : r) sb.append(String.format("%02x", b));
                key = sb.toString();
                dataQ.clear();

                CountDownLatch up = new CountDownLatch(1);
                waiting = up;
                ServerSocket srv = server;
                String k = key;
                new Thread(() -> acceptLoop(srv, k, up), "turbo-accept").start();

                conn.send(Conn.msg("turbo_join", "ssid", ap[0], "pass", ap[1], "sec", Integer.parseInt(ap[2]), "port", port, "key", key));
                boolean joined = up.await(60, TimeUnit.SECONDS);
                waiting = null;
                if (failWhy != null) throw new IOException(failWhy);
                if (!joined || ctl == null) throw new IOException("the laptop didn't join the phone's Wi-Fi (update PC Remote on the laptop, then check its log)");
                active = true;
                users++;
                startPings();
                return true;
            } catch (Exception e) {
                waiting = null;
                android.util.Log.w("PCRemote", "turbo: " + e);
                failedAt = System.currentTimeMillis();
                String why = e.getMessage() == null ? e.toString() : e.getMessage();
                new Handler(Looper.getMainLooper()).post(() ->
                        Ui.toast(app, "Turbo didn't start: " + why + ". Sending over normal Wi-Fi."));
                shutdown();
                return false;
            }
        }
    }

    /** The PC says it can't join (e.g. Windows Location is off). */
    static void onFail(String why) {
        failWhy = why == null || why.isEmpty() ? "the laptop couldn't switch Wi-Fi" : why;
        CountDownLatch w = waiting;
        if (w != null) w.countDown();
    }

    /** One transfer is done with the link. When none are left, the PC goes back to its Wi-Fi after a short grace. */
    static void release() {
        synchronized (lock) {
            if (users > 0) users--;
            if (users > 0 || !active) return;
            bg.postDelayed(() -> {
                synchronized (lock) {
                    if (users > 0) return;
                    try { send(Conn.msg("leave")); } catch (Exception ignored) {}
                    shutdown();
                }
            }, 4000);
        }
    }

    private static String[] startHotspot(Context app) throws Exception {
        WifiManager wm = (WifiManager) app.getApplicationContext().getSystemService(Context.WIFI_SERVICE);
        CountDownLatch l = new CountDownLatch(1);
        final String[] err = {null};
        wm.startLocalOnlyHotspot(new WifiManager.LocalOnlyHotspotCallback() {
            @Override public void onStarted(WifiManager.LocalOnlyHotspotReservation r) { reservation = r; l.countDown(); }
            @Override public void onFailed(int reason) {
                err[0] = reason == ERROR_INCOMPATIBLE_MODE ? "turn off the phone's normal hotspot first" : "the phone couldn't start its Wi-Fi (" + reason + ")";
                l.countDown();
            }
        }, new Handler(Looper.getMainLooper()));
        if (!l.await(15, TimeUnit.SECONDS)) throw new IOException("the phone's Wi-Fi didn't start");
        if (reservation == null) throw new IOException(err[0] == null ? "the phone's Wi-Fi didn't start" : err[0]);

        String ssid, pass;
        int sec;
        if (Build.VERSION.SDK_INT >= 30) {
            SoftApConfiguration c = reservation.getSoftApConfiguration();
            if (Build.VERSION.SDK_INT >= 33 && c.getWifiSsid() != null) ssid = c.getWifiSsid().toString();
            else ssid = c.getSsid();
            pass = c.getPassphrase();
            int t = c.getSecurityType();
            sec = t == SoftApConfiguration.SECURITY_TYPE_OPEN ? 0
                    : t == SoftApConfiguration.SECURITY_TYPE_WPA3_SAE ? 3 : 1; // WPA2 and WPA2/WPA3 mixed → WPA2
        } else {
            @SuppressWarnings("deprecation") WifiConfiguration c = reservation.getWifiConfiguration();
            ssid = c.SSID;
            pass = c.preSharedKey;
            sec = pass == null || pass.isEmpty() ? 0 : 1;
        }
        ssid = unquote(ssid);
        pass = unquote(pass == null ? "" : pass);
        if (ssid == null || ssid.isEmpty()) throw new IOException("the phone's Wi-Fi has no name");
        return new String[]{ssid, pass, String.valueOf(sec)};
    }

    private static String unquote(String s) {
        if (s != null && s.length() >= 2 && s.startsWith("\"") && s.endsWith("\"")) return s.substring(1, s.length() - 1);
        return s;
    }

    private static void acceptLoop(ServerSocket srv, String k, CountDownLatch up) {
        while (!srv.isClosed()) {
            Socket s;
            try { s = srv.accept(); } catch (IOException e) { return; }
            try {
                s.setSoTimeout(10000);
                s.setReceiveBufferSize(2 * 1024 * 1024);
                s.setSendBufferSize(2 * 1024 * 1024);
                DataInputStream in = new DataInputStream(s.getInputStream());
                JSONObject tag = readFrame(in);
                if (!k.equals(tag.optString("k"))) { s.close(); continue; }
                if (tag.optBoolean("ctl")) {
                    s.setTcpNoDelay(true);
                    s.setSoTimeout(60000);
                    synchronized (callLock) {
                        ctl = s;
                        ctlIn = in;
                        ctlOut = new DataOutputStream(s.getOutputStream());
                    }
                    up.countDown();
                } else {
                    s.setSoTimeout(30000);
                    dataQ.offer(s);
                }
            } catch (Exception e) {
                try { s.close(); } catch (Exception ignored) {}
            }
        }
    }

    /** Keeps the control link alive (the PC gives up after 30 s of silence and goes back to its Wi-Fi). */
    private static void startPings() {
        new Thread(() -> {
            while (active) {
                try { Thread.sleep(5000); if (active) send(Conn.msg("ping")); } catch (Exception e) { return; }
            }
        }, "turbo-ping").start();
    }

    // ------------------------------------------------------------ talking to the PC

    private static void writeFrame(DataOutputStream o, JSONObject m) throws IOException {
        byte[] b = m.toString().getBytes(StandardCharsets.UTF_8);
        o.writeInt(b.length);
        o.write(b);
        o.flush();
    }

    private static JSONObject readFrame(DataInputStream in) throws Exception {
        int len = in.readInt();
        if (len <= 0 || len > 1024 * 1024) throw new IOException("bad data");
        byte[] b = new byte[len];
        in.readFully(b);
        return new JSONObject(new String(b, StandardCharsets.UTF_8));
    }

    private static final Object writeLock = new Object();

    private static void send(JSONObject m) throws IOException {
        DataOutputStream o = ctlOut;
        if (o == null) throw new IOException("Turbo link is closed");
        synchronized (writeLock) { writeFrame(o, m); }
    }

    /** Sends a request and waits for the PC's answer. */
    static JSONObject call(JSONObject m) throws Exception {
        synchronized (callLock) {
            DataInputStream in = ctlIn;
            if (in == null) throw new IOException("Turbo link is closed");
            send(m);
            return readFrame(in);
        }
    }

    /** Asks the PC for n data connections to us and returns the ones that arrived. */
    static List<Socket> open(int n) {
        List<Socket> l = new ArrayList<>();
        try {
            send(Conn.msg("open", "n", n));
            for (int i = 0; i < n; i++) {
                Socket s = dataQ.poll(10, TimeUnit.SECONDS);
                if (s == null) break;
                l.add(s);
            }
        } catch (Exception e) { android.util.Log.w("PCRemote", "turbo open: " + e); }
        return l;
    }

    private static void shutdown() {
        active = false;
        users = 0;
        synchronized (callLock) {
            try { if (ctl != null) ctl.close(); } catch (Exception ignored) {}
            ctl = null; ctlIn = null; ctlOut = null;
        }
        try { if (server != null) server.close(); } catch (Exception ignored) {}
        server = null;
        Socket s;
        while ((s = dataQ.poll()) != null) { try { s.close(); } catch (Exception ignored) {} }
        try { if (reservation != null) reservation.close(); } catch (Exception ignored) {}
        reservation = null;
        // the PC is heading back to the home Wi-Fi: look for it there
        new Handler(Looper.getMainLooper()).post(Watcher::expectReconnect);
    }
}
