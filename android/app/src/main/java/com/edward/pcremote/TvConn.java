package com.edward.pcremote;

import android.content.Context;
import android.net.Network;
import android.os.Handler;
import android.os.Looper;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.ConnectException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.NoRouteToHostException;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.security.cert.X509Certificate;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.BooleanSupplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import javax.net.ssl.KeyManager;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;

/**
 * Talks straight from the phone to a Hisense VIDAA TV over Wi-Fi (the PC isn't needed).
 * The TV runs an MQTT broker on port 36669; this is the same protocol Hisense's own remote app uses.
 */
final class TvConn {
    static final int IDLE = 0, CONNECTING = 1, CONNECTED = 2, NEED_PIN = 3;
    static final int PORT = 36669;

    interface Listener {
        void onTvState();
        /** kind: "pin", "badpin", "paired", "apps", "sources", "volume", "textbox" (a text box opened on the TV) */
        void onTvData(String kind, Object data);
    }

    private static TvConn inst;
    static synchronized TvConn get() { if (inst == null) inst = new TvConn(); return inst; }

    private Context ctx;
    private final ExecutorService exec = Executors.newSingleThreadExecutor();
    private final Handler main = new Handler(Looper.getMainLooper());
    private final List<Listener> listeners = new CopyOnWriteArrayList<>();
    private volatile VidaaMqtt mqtt;
    private Future<?> connecting;

    volatile int state = IDLE;
    volatile String status = "";
    volatile String watching = "";
    volatile int volume = -1;
    /** Last app and input lists the TV sent (used by the shortcut buttons). */
    volatile JSONArray apps, sources;
    /** Topic id the TV knows this phone by. */
    private String cid = "";
    private String method = "";
    private String user = "";
    private long gen = 0;

    // auth methods
    private static final String STATIC = "static", LEGACY = "legacy", MIDDLE = "middle", MODERN = "modern";
    private static final String PATTERN_C = "38D65DC30F45109A369A86FCE866A85B";
    private static final String SUFFIX_MODERN = "h!i@s#$v%i^d&a*a", SUFFIX_LEGACY = "h*i&s%e!r^v0i1c9";
    private static final long TIME_XOR = 0x569814772B03A968L;

    void init(Context c) { if (ctx == null) ctx = c.getApplicationContext(); }
    void addListener(Listener l) { if (!listeners.contains(l)) listeners.add(l); }
    void removeListener(Listener l) { listeners.remove(l); }
    boolean isConnected() { return state == CONNECTED || state == NEED_PIN; }

    // ------------------------------------------------------------------ saved TV

    static JSONObject tv(Context c) {
        try { return new JSONObject(Prefs.sp(c).getString("tv", "{}")); } catch (Exception e) { return new JSONObject(); }
    }

    static void saveTv(Context c, JSONObject o) { Prefs.put(c, "tv", o.toString()); }

    static boolean hasTv(Context c) { return !tv(c).optString("ip").isEmpty(); }

    static void setTvField(Context c, String k, Object v) {
        JSONObject o = tv(c);
        try { if (v == null) o.remove(k); else o.put(k, v); } catch (Exception ignored) {}
        saveTv(c, o);
    }

    /** This phone's made-up network id for the TV (looks like a MAC; stays the same forever). */
    static String uuid(Context c) {
        String u = Prefs.sp(c).getString("tv_uuid", null);
        if (u == null) {
            byte[] b = new byte[6];
            new SecureRandom().nextBytes(b);
            b[0] = (byte) ((b[0] & 0xFC) | 0x02); // locally administered, unicast
            StringBuilder s = new StringBuilder();
            for (int i = 0; i < 6; i++) s.append(i == 0 ? "" : ":").append(String.format(Locale.US, "%02x", b[i]));
            u = s.toString();
            Prefs.put(c, "tv_uuid", u);
        }
        return u;
    }

    // ------------------------------------------------------------------ connect

    void connect() {
        if (ctx == null || !hasTv(ctx)) return;
        if (state != IDLE) return;
        setState(CONNECTING, "Connecting to the TV…");
        final long myGen = ++gen;
        connecting = exec.submit(() -> doConnect(myGen));
    }

    void disconnect() {
        gen++;
        VidaaMqtt m = mqtt;
        mqtt = null;
        if (m != null) m.close();
        setState(IDLE, "Disconnected");
    }

    private void doConnect(long myGen) {
        // the router may have given the TV a new address (common after a TV update or restart): look for it again
        if (!reachable(tv(ctx).optString("ip"), 2500) && !reachable(tv(ctx).optString("ip"), 2500)) {
            if (myGen != gen) return;
            setState(CONNECTING, "Looking for the TV…");
            String problem = relocate(myGen);
            if (myGen != gen) return;
            if (problem != null) { fail(myGen, problem); return; }
        }
        JSONObject tv = tv(ctx);
        String ip = tv.optString("ip");
        // learn name + protocol version from the TV's description page (also tells us it's awake)
        if (tv.optInt("proto", 0) == 0 || tv.optString("name").isEmpty()) {
            Desc d = describe(ctx, ip);
            if (d != null) {
                clockSkew = d.skew;
                if (d.proto > 0) setTvField(ctx, "proto", d.proto);
                if (!d.name.isEmpty() && tv.optString("name").isEmpty()) setTvField(ctx, "name", d.name);
                tv = tv(ctx);
            }
        }
        int proto = tv.optInt("proto", 0);
        JSONObject pairing = tv.optJSONObject("pairing");

        List<String> transports = new ArrayList<>();
        String known = tv.optString("transport");
        if (!known.isEmpty()) transports.add(known);
        if (TvCert.have(ctx) && !transports.contains("cert")) transports.add("cert");
        if (!transports.contains("tls")) transports.add("tls");
        if (!transports.contains("plain")) transports.add("plain");

        String lastError = null;
        boolean triedFindingCert = false, refused = false, rechecked = false;
        for (int ti = 0; ti < transports.size(); ti++) {
            String tr = transports.get(ti);
            if (myGen != gen) return;
            List<String> methods = methodOrder(proto, pairing);
            for (String m : methods) {
                if (myGen != gen) return;
                Creds cr = creds(m, pairing);
                try {
                    Socket s = open(ip, tr);
                    VidaaMqtt q = VidaaMqtt.connect(s, cr.mqttId, cr.user, cr.pass, 6000);
                    if (myGen != gen) { q.close(); return; }
                    if (!tr.equals(known)) setTvField(ctx, "transport", tr);
                    onConnected(q, cr, pairing, myGen);
                    return;
                } catch (VidaaMqtt.Refused r) {
                    lastError = "code " + r.code;
                    refused = true;
                    if (cr.access && pairing != null && pairing.optLong("refreshExp") > System.currentTimeMillis() / 1000 + 600) {
                        // only the short-lived token is dead: renew it instead of asking for a new code
                        try { pairing.put("accessExp", 0); } catch (Exception ignored) {}
                        ti--;
                        break;
                    }
                    if (!rechecked) {
                        // a TV update can change its login version, and the login depends on the TV's clock: read both again
                        rechecked = true;
                        Desc d = describe(ctx, ip);
                        if (d != null) {
                            clockSkew = d.skew;
                            if (d.proto > 0) { proto = d.proto; setTvField(ctx, "proto", proto); }
                        }
                        if (pairing == null) { ti--; break; }
                    }
                    if (pairing != null) {
                        // the TV forgot us (or the token expired): pair again from scratch
                        setTvField(ctx, "pairing", null);
                        pairing = null;
                        // restart this transport with fresh methods
                        ti--;
                        break;
                    }
                } catch (ConnectException | NoRouteToHostException e) {
                    fail(myGen, "Can't reach the TV. Is it on and on the same Wi-Fi?");
                    return;
                } catch (SocketTimeoutException e) {
                    if ("connect".equals(e.getMessage())) {
                        fail(myGen, "Can't reach the TV. Is it on and on the same Wi-Fi?");
                        return;
                    }
                    lastError = "The TV didn't answer";
                    break; // try the next transport
                } catch (IOException e) {
                    lastError = e.getMessage();
                    // TLS handshake failed: most likely the TV wants Hisense's certificate
                    if (tr.equals("tls") && !TvCert.have(ctx) && !triedFindingCert) {
                        triedFindingCert = true;
                        if (TvCert.findInInstalledApps(ctx) != null) transports.add(ti + 1, "cert");
                    }
                    break; // next transport
                }
            }
        }
        if (refused)
            fail(myGen, "Found the TV, but it refused the login (" + lastError + ", TV version " + (proto > 0 ? proto : "unknown")
                    + "). Try ⋮ → TV settings → Pair again");
        else if (!TvCert.have(ctx))
            fail(myGen, "This TV needs Hisense's security certificate. Tap ⚙ TV settings → Security certificate.");
        else
            fail(myGen, "Couldn't log in to the TV" + (lastError == null ? "" : " (" + lastError + ")"));
    }

    /** Finds the saved TV at a new address and remembers it. Returns null if found, otherwise what to tell the user. */
    private String relocate(long myGen) {
        String want = tv(ctx).optString("name");
        boolean wantAny = want.isEmpty() || want.equals(GENERIC_NAME);
        List<Desc> ready = new ArrayList<>();
        Desc off = null;
        for (Desc d : scanNow(ctx, () -> myGen != gen)) { if (d.remoteOff) off = d; else ready.add(d); }
        Desc hit = null;
        int matches = 0;
        for (Desc d : ready) if (!wantAny && d.name.equals(want)) { hit = d; matches++; }
        // no name to go by: only safe when there's a single TV
        if (matches == 0 && ready.size() == 1 && (wantAny || ready.get(0).name.equals(GENERIC_NAME))) { hit = ready.get(0); matches = 1; }
        if (matches == 1 && myGen == gen) { setTvField(ctx, "ip", hit.ip); return null; }
        if (!ready.isEmpty()) return "Your TV may have a new name or address. Tap ⋮ → TV settings and choose it";
        if (off != null) return "The TV is on the Wi-Fi, but its remote control isn't answering. Unplug it for a minute, then try again";
        return "Can't find the TV. Is it on and on the same Wi-Fi?";
    }

    private void fail(long myGen, String msg) {
        if (myGen != gen) return;
        setState(IDLE, msg);
    }

    private void onConnected(VidaaMqtt q, Creds cr, JSONObject pairing, long myGen) throws IOException {
        mqtt = q;
        cid = cr.topicId;
        method = cr.method;
        user = cr.user;
        q.start(new VidaaMqtt.Handler() {
            @Override public void onMessage(String topic, String payload) { handle(topic, payload); }
            @Override public void onClosed(Exception why) {
                if (mqtt == q) { mqtt = null; main.post(() -> setState(IDLE, "The TV disconnected (it may be off)")); }
            }
        });
        String b = "/remoteapp/mobile/" + cid;
        q.subscribe(
                "/remoteapp/mobile/broadcast/ui_service/state",
                "/remoteapp/mobile/broadcast/platform_service/actions/tvsleep",
                "/remoteapp/mobile/broadcast/ui_service/volume",
                "/remoteapp/mobile/broadcast/platform_service/actions/volumechange",
                b + "/ui_service/data/state",
                b + "/ui_service/data/sourcelist",
                b + "/ui_service/data/applist",
                b + "/ui_service/data/authentication",
                b + "/ui_service/data/authenticationcode",
                b + "/ui_service/data/tokenissuance",
                b + "/platform_service/data/tokenissuance",
                b + "/platform_service/data/getdeviceinfo",
                b + "/ui_service/data/vidaa_app_connect");
        // the TV announces these when a text box / browser address bar wants typing
        q.subscribe(
                "/remoteapp/mobile/broadcast/platform_service/actions/txtinputdata",
                "/remoteapp/mobile/broadcast/platform_service/actions/bwsinputdata",
                "/remoteapp/mobile/broadcast/platform_service/data/txtinputdata",
                "/remoteapp/mobile/broadcast/platform_service/data/bwsinputdata",
                b + "/platform_service/data/txtinputdata",
                b + "/platform_service/data/bwsinputdata");
        setState(CONNECTED, "Connected");
        if (pairing == null) {
            startPairing();
        } else if (cr.refreshing) {
            pub("platform_service", "data", "gettoken", "{\"refreshtoken\":" + JSONObject.quote(pairing.optString("refresh")) + "}");
        }
        pub("ui_service", "actions", "gettvstate", "");
        pub("platform_service", "actions", "getvolume", "");
        if (tv(ctx).optString("mac").isEmpty()) pub("platform_service", "actions", "getdeviceinfo", "");
    }

    private volatile boolean pinAsked;

    private void startPairing() {
        pinAsked = false;
        if (method.equals(STATIC) || method.equals(LEGACY)) {
            pub("ui_service", "actions", "gettvstate", ""); // older TVs show the code on any command
        } else {
            pub("ui_service", "actions", "vidaa_app_connect", "{\"app_version\":2,\"connect_result\":0,\"device_type\":\"Mobile App\"}");
        }
        // If no code appears, the TV already trusts this phone: remember that.
        final long myGen = gen;
        main.postDelayed(() -> {
            if (myGen == gen && !pinAsked && isConnected() && tv(ctx).optJSONObject("pairing") == null) {
                pub("platform_service", "data", "gettoken", "{\"refreshtoken\":\"\"}");
                savePairing(null, null, 0, 0);
            }
        }, 4000);
    }

    /** Ask the TV to show its code again (Pair again). */
    void pairAgain() {
        setTvField(ctx, "pairing", null);
        disconnect();
        connect();
    }

    void sendPin(String pin) {
        int n;
        try { n = Integer.parseInt(pin.trim()); } catch (Exception e) { emit("badpin", null); return; }
        pub("ui_service", "actions", "authenticationcode", "{\"authNum\":" + n + "}");
    }

    // ------------------------------------------------------------------ messages from the TV

    private void handle(String topic, String payload) {
        Object json = null;
        try {
            String p = payload.trim();
            if (p.startsWith("{")) json = new JSONObject(p);
            else if (p.startsWith("[")) json = new JSONArray(p);
        } catch (Exception ignored) {}
        JSONObject o = json instanceof JSONObject ? (JSONObject) json : null;

        if (topic.endsWith("/ui_service/data/authentication")) {
            askPin();
        } else if (topic.endsWith("/ui_service/data/authenticationcode")) {
            if (o != null && o.optInt("result", 0) == 1) {
                pub("platform_service", "data", "gettoken", "{\"refreshtoken\":\"\"}");
                pub("ui_service", "actions", "authenticationcodeclose", "");
                savePairing(null, null, 0, 0);
                main.post(() -> { setState(CONNECTED, "Connected"); emit("paired", null); });
            } else {
                emit("badpin", null);
            }
        } else if (topic.endsWith("tokenissuance")) {
            if (o != null && !o.optString("accesstoken").isEmpty()) {
                long now = System.currentTimeMillis() / 1000;
                savePairing(o.optString("accesstoken"), o.optString("refreshtoken"),
                        now + o.optLong("accesstoken_duration_day", 7) * 86400,
                        now + o.optLong("refreshtoken_duration_day", 30) * 86400);
            }
        } else if (topic.endsWith("/ui_service/data/vidaa_app_connect")) {
            // accepted; the code (if any) is announced separately
        } else if (topic.endsWith("/state")) {
            if (o == null) return;
            String st = o.optString("statetype");
            if (st.startsWith("authentication")) { askPin(); return; }
            String w = "";
            if (st.contains("sleep")) w = "TV is in standby";
            else if (!o.optString("name").isEmpty()) w = o.optString("name");
            else if (!o.optString("displayname").isEmpty()) w = o.optString("displayname");
            else if (!o.optString("sourcename").isEmpty()) w = o.optString("sourcename");
            watching = w;
            main.post(this::notifyState);
        } else if (topic.endsWith("tvsleep")) {
            watching = "TV is going to standby";
            main.post(this::notifyState);
        } else if (topic.contains("volume")) {
            if (o == null) return;
            if (o.optInt("volume_type", 0) == 0) {
                volume = o.optInt("volume_value", o.optInt("volume", volume));
                emit("volume", volume);
            }
        } else if (topic.endsWith("/sourcelist")) {
            sources = listOf(json, "sourcelist", "sources", "list");
            emit("sources", json);
        } else if (topic.endsWith("/applist")) {
            apps = listOf(json, "applist", "apps", "list");
            emit("apps", json);
        } else if (topic.endsWith("inputdata")) {
            // a text box opened (or changed) on the TV: offer the phone keyboard
            if (System.currentTimeMillis() - lastTextSent < 1500) return; // our own typing echoing back
            String cur = o != null ? o.optString("text", o.optString("content", "")) : "";
            boolean closing = o != null && (o.optString("action").toLowerCase(Locale.US).contains("close")
                    || o.optString("action").toLowerCase(Locale.US).contains("hide") || o.optInt("show", 1) == 0);
            emit("textbox", closing ? null : cur);
        } else if (topic.endsWith("/getdeviceinfo")) {
            if (o == null) return;
            String mac = findMac(o);
            if (mac != null) setTvField(ctx, "mac", mac);
        }
    }

    static JSONArray listOf(Object data, String... keys) {
        if (data instanceof JSONArray) return (JSONArray) data;
        if (data instanceof JSONObject) {
            JSONObject o = (JSONObject) data;
            for (String k : keys) if (o.optJSONArray(k) != null) return o.optJSONArray(k);
            java.util.Iterator<String> it = o.keys();
            while (it.hasNext()) { JSONArray a = o.optJSONArray(it.next()); if (a != null) return a; }
        }
        return new JSONArray();
    }

    /** Sends the TV's "mouse keys" button: in the TV browser this switches the arrows to moving its cursor. */
    void cursorMode() { key("KEY_LEFTMOUSEKEYS"); }

    private void askPin() {
        if (pinAsked && state == NEED_PIN) return;
        pinAsked = true;
        main.post(() -> { setState(NEED_PIN, "Type the code shown on the TV"); emit("pin", null); });
    }

    private void savePairing(String access, String refresh, long accessExp, long refreshExp) {
        JSONObject old = tv(ctx).optJSONObject("pairing");
        JSONObject p = new JSONObject();
        try {
            p.put("method", method);
            p.put("cid", cid);
            p.put("user", user);
            if (access != null) {
                p.put("access", access); p.put("refresh", refresh);
                p.put("accessExp", accessExp); p.put("refreshExp", refreshExp);
            } else if (old != null && old.has("access") && old.optString("cid").equals(cid)) {
                p = old; // keep the token we already have
            }
        } catch (Exception ignored) {}
        setTvField(ctx, "pairing", p);
    }

    private static String findMac(JSONObject o) {
        Pattern mac = Pattern.compile("([0-9A-Fa-f]{2}[:-]){5}[0-9A-Fa-f]{2}");
        java.util.Iterator<String> it = o.keys();
        String any = null;
        while (it.hasNext()) {
            String k = it.next();
            String v = o.optString(k);
            Matcher m = mac.matcher(v);
            if (m.find()) {
                String found = m.group().replace('-', ':').toUpperCase(Locale.US);
                if (any == null) any = found;
            }
        }
        return any;
    }

    // ------------------------------------------------------------------ commands

    void key(String k) { if (TvBt.recording) TvBt.recorded(k); pub("remote_service", "actions", "sendkey", k); }

    private volatile long lastTextSent;

    /** Types text into whatever text box is open on the TV (search bars, the browser…). */
    void text(String s) {
        lastTextSent = System.currentTimeMillis();
        JSONObject p = new JSONObject();
        try { p.put("text", s); p.put("action", "insert"); } catch (Exception ignored) {}
        pub("platform_service", "actions", "txtinputdata", p.toString());
        pub("platform_service", "actions", "bwsinputdata", p.toString());
    }

    /** Opens a website on the TV (the same way the home-screen web shortcuts do). */
    void openWeb(String name, String url) {
        JSONObject p = new JSONObject();
        try {
            p.put("appId", "");
            p.put("name", name);
            p.put("url", url);
            p.put("urlType", 37);
            p.put("storeType", 0);
            p.put("appName", name);
            p.put("appUrl", url);
        } catch (Exception ignored) {}
        pub("ui_service", "actions", "launchapp", p.toString());
    }
    void requestApps() { pub("ui_service", "actions", "applist", ""); }
    void requestSources() { pub("ui_service", "actions", "sourcelist", ""); }
    void launch(JSONObject app) { pub("ui_service", "actions", "launchapp", app.toString()); }
    void setVolume(int v) { pub("platform_service", "actions", "changevolume", String.valueOf(v)); }

    void source(JSONObject src) {
        JSONObject p = new JSONObject();
        try {
            p.put("sourceid", src.optString("sourceid"));
            p.put("sourcename", src.optString("sourcename"));
        } catch (Exception ignored) {}
        pub("ui_service", "actions", "changesource", p.toString());
    }

    private void pub(String service, String kind, String action, String payload) {
        VidaaMqtt q = mqtt;
        if (q == null) return;
        String topic = "/remoteapp/tv/" + service + "/" + cid + "/" + kind + "/" + action;
        exec.execute(() -> { try { q.publish(topic, payload); } catch (Exception ignored) {} });
    }

    // ------------------------------------------------------------------ power on

    /** Wake-on-LAN, then keep trying to connect for a while. */
    void powerOn() {
        String mac = tv(ctx).optString("mac");
        if (!mac.isEmpty()) new Thread(() -> wake(ctx, mac)).start();
        setState(CONNECTING, mac.isEmpty() ? "Trying to reach the TV…" : "Waking the TV…");
        final long myGen = ++gen;
        exec.execute(() -> {
            long until = System.currentTimeMillis() + 30000, lookAt = System.currentTimeMillis() + 12000;
            while (System.currentTimeMillis() < until && myGen == gen) {
                if (reachable(tv(ctx).optString("ip"), 1500)) {
                    main.post(() -> { if (myGen == gen) { state = IDLE; connect(); } });
                    return;
                }
                if (!mac.isEmpty()) wake(ctx, mac);
                if (System.currentTimeMillis() > lookAt) { // awake but at a new address?
                    lookAt = Long.MAX_VALUE;
                    if (relocate(myGen) == null) continue;
                }
                try { Thread.sleep(2000); } catch (InterruptedException e) { return; }
            }
            if (myGen == gen) main.post(() -> setState(IDLE, mac.isEmpty()
                    ? "Can't reach the TV. To turn it on from the phone, add its MAC address in ⚙ TV settings."
                    : "The TV didn't wake up. Check that Wake on LAN is on in the TV's network settings."));
        });
    }

    private boolean reachable(String ip, int ms) {
        try (Socket s = new Socket()) {
            Net.bind(ctx, s);
            s.connect(new InetSocketAddress(ip, PORT), ms);
            return true;
        } catch (Exception e) {
            if (ms > 0) try { Thread.sleep(300); } catch (InterruptedException ignored) {}
            return false;
        }
    }

    static void wake(Context c, String mac) {
        try {
            String hex = mac.replaceAll("[^0-9A-Fa-f]", "");
            if (hex.length() != 12) return;
            byte[] m = new byte[6];
            for (int i = 0; i < 6; i++) m[i] = (byte) Integer.parseInt(hex.substring(i * 2, i * 2 + 2), 16);
            byte[] pkt = new byte[102];
            for (int i = 0; i < 6; i++) pkt[i] = (byte) 0xFF;
            for (int i = 6; i < 102; i++) pkt[i] = m[(i - 6) % 6];
            try (DatagramSocket ds = new DatagramSocket()) {
                Net.bind(c, ds);
                ds.setBroadcast(true);
                java.util.Set<InetAddress> targets = Discovery.broadcasts(c, "auto");
                targets.add(InetAddress.getByName("255.255.255.255"));
                for (InetAddress a : targets)
                    for (int port : new int[]{9, 7}) ds.send(new DatagramPacket(pkt, pkt.length, a, port));
            }
        } catch (Exception ignored) {}
    }

    // ------------------------------------------------------------------ helpers

    private void setState(int s, String msg) {
        state = s;
        status = msg;
        if (Looper.myLooper() == Looper.getMainLooper()) notifyState(); else main.post(this::notifyState);
    }

    private void notifyState() { for (Listener l : listeners) l.onTvState(); }

    private void emit(String kind, Object data) { main.post(() -> { for (Listener l : listeners) l.onTvData(kind, data); }); }

    private Socket open(String ip, String transport) throws IOException {
        Socket raw = new Socket();
        Net.bind(ctx, raw);
        try {
            raw.connect(new InetSocketAddress(ip, PORT), 4000);
        } catch (SocketTimeoutException e) {
            try { raw.close(); } catch (Exception ignored) {}
            throw new SocketTimeoutException("connect");
        }
        if (transport.equals("plain")) return raw;
        try {
            KeyManager[] km = transport.equals("cert") ? TvCert.keyManagers(ctx) : null;
            if (transport.equals("cert") && km == null) throw new IOException("Certificate unreadable");
            SSLContext sc = SSLContext.getInstance("TLS");
            sc.init(km, new TrustManager[]{TRUST_TV}, new SecureRandom());
            SSLSocket ss = (SSLSocket) sc.getSocketFactory().createSocket(raw, ip, PORT, true);
            ss.setSoTimeout(6000);
            ss.startHandshake();
            return ss;
        } catch (IOException e) {
            try { raw.close(); } catch (Exception ignored) {}
            throw e;
        } catch (Exception e) {
            try { raw.close(); } catch (Exception ignored) {}
            throw new IOException(e.getMessage());
        }
    }

    /** The TV's certificate is self-signed by Hisense; on a home network we accept it like their app does. */
    private static final X509TrustManager TRUST_TV = new X509TrustManager() {
        @Override public void checkClientTrusted(X509Certificate[] c, String a) {}
        @Override public void checkServerTrusted(X509Certificate[] c, String a) {}
        @Override public X509Certificate[] getAcceptedIssuers() { return new X509Certificate[0]; }
    };

    private static final class Creds {
        String method, mqttId, topicId, user, pass;
        boolean refreshing, access;
    }

    private static List<String> methodOrder(int proto, JSONObject pairing) {
        List<String> l = new ArrayList<>();
        if (pairing != null && !pairing.optString("method").isEmpty()) { l.add(pairing.optString("method")); return l; }
        if (proto > 0 && proto < 3000) { l.add(STATIC); l.add(LEGACY); l.add(MIDDLE); l.add(MODERN); }
        else if (proto > 0 && proto < 3290) { l.add(MIDDLE); l.add(MODERN); l.add(LEGACY); l.add(STATIC); }
        else { l.add(MODERN); l.add(MIDDLE); l.add(LEGACY); l.add(STATIC); }
        return l;
    }

    private Creds creds(String m, JSONObject pairing) {
        Creds c = new Creds();
        c.method = m;
        long now = System.currentTimeMillis() / 1000;
        if (m.equals(STATIC)) {
            c.topicId = pairing != null && !pairing.optString("cid").isEmpty() ? pairing.optString("cid")
                    : "pcremote" + Prefs.deviceId(ctx).substring(0, 6);
            c.mqttId = c.topicId + "_" + Long.toHexString(now & 0xFFFFF);
            c.user = "hisenseservice";
            c.pass = "multimqttservice";
            return c;
        }
        String uuid = uuid(ctx);
        String race = md5(PATTERN_C + "$" + uuid).substring(0, 6);
        c.topicId = uuid + "$his$" + race + "_vidaacommon_001";
        c.mqttId = c.topicId;
        if (pairing != null && pairing.optString("cid").equals(c.topicId) && !pairing.optString("access").isEmpty()) {
            if (pairing.optLong("accessExp") > now + 3600) {
                c.user = pairing.optString("user");
                c.pass = pairing.optString("access");
                c.access = true;
                return c;
            }
            if (pairing.optLong("refreshExp") > now + 600) {
                c.user = pairing.optString("user");
                c.pass = pairing.optString("refresh");
                c.refreshing = true;
                return c;
            }
        }
        now += clockSkew; // the TV checks this against its own clock
        c.user = m.equals(LEGACY) ? "his$" + now : "his$" + (now ^ TIME_XOR);
        int rem = sumDigits(now) % 10;
        String value = "his" + rem + (m.equals(MODERN) ? SUFFIX_MODERN : SUFFIX_LEGACY);
        c.pass = md5(now + "$" + md5(value).substring(0, 6));
        return c;
    }

    static String md5(String s) {
        try {
            byte[] d = MessageDigest.getInstance("MD5").digest(s.getBytes(StandardCharsets.UTF_8));
            StringBuilder b = new StringBuilder();
            for (byte x : d) b.append(String.format(Locale.US, "%02X", x));
            return b.toString();
        } catch (Exception e) { return ""; }
    }

    private static int sumDigits(long n) {
        int s = 0;
        for (char ch : Long.toString(Math.abs(n)).toCharArray()) s += ch - '0';
        return s;
    }

    // ------------------------------------------------------------------ finding TVs

    private static final String GENERIC_NAME = "Hisense TV";
    /** How many seconds the TV's clock is ahead of the phone's. */
    private static volatile long clockSkew = 0;

    static final class Desc {
        String ip = "", name = "";
        int proto;
        long skew;
        /** The TV is there, but its remote-control port is closed. */
        boolean remoteOff;
    }

    /** Reads the TV's UPnP description: its name and protocol version. */
    static Desc describe(Context c, String ip) {
        for (int port : new int[]{38400, 18400}) {
            try {
                URL u = new URL("http://" + ip + ":" + port + "/MediaServer/rendererdevicedesc.xml");
                Network n = Net.wifi(c);
                HttpURLConnection h = (HttpURLConnection) (n != null ? n.openConnection(u) : u.openConnection());
                h.setConnectTimeout(1500);
                h.setReadTimeout(2000);
                String xml;
                try (InputStream is = h.getInputStream()) {
                    ByteArrayOutputStream b = new ByteArrayOutputStream();
                    byte[] buf = new byte[4096];
                    int r;
                    while ((r = is.read(buf)) > 0 && b.size() < 200000) b.write(buf, 0, r);
                    xml = b.toString("UTF-8");
                }
                Desc d = new Desc();
                d.ip = ip;
                long date = h.getHeaderFieldDate("Date", 0);
                if (date > 0) {
                    long diff = (date - System.currentTimeMillis()) / 1000;
                    if (Math.abs(diff) > 5) d.skew = diff;
                }
                Matcher m = Pattern.compile("<friendlyName>([^<]*)</friendlyName>").matcher(xml);
                if (m.find()) d.name = m.group(1).trim();
                m = Pattern.compile("transport_protocol\\W{0,3}(\\d+)", Pattern.CASE_INSENSITIVE).matcher(xml);
                if (m.find()) d.proto = Integer.parseInt(m.group(1));
                return d;
            } catch (Exception ignored) {}
        }
        return null;
    }

    interface FoundCallback { void onFound(List<Desc> tvs); }

    /** Looks for TVs on the Wi-Fi: anything answering on the VIDAA remote port. */
    static void scan(Context c, FoundCallback cb) {
        Context app = c.getApplicationContext();
        new Thread(() -> {
            List<Desc> list = scanNow(app, () -> false);
            new Handler(Looper.getMainLooper()).post(() -> cb.onFound(list));
        }).start();
    }

    /** A quick look first; if nothing answers, a slower one (a TV saving Wi-Fi power can miss the first knock). */
    private static List<Desc> scanNow(Context app, BooleanSupplier stop) {
        List<Desc> l = sweepTvs(app, 700, false, stop);
        return l.isEmpty() && !stop.getAsBoolean() ? sweepTvs(app, 1800, true, stop) : l;
    }

    private static List<Desc> sweepTvs(Context app, int ms, boolean thorough, BooleanSupplier stop) {
        List<Desc> out = new CopyOnWriteArrayList<>();
        ExecutorService pool = Executors.newFixedThreadPool(96);
        List<Future<?>> jobs = new ArrayList<>();
        for (InetAddress a : Discovery.sweep(app, "auto")) {
            jobs.add(pool.submit(() -> {
                if (stop.getAsBoolean()) return;
                boolean remote = portOpen(app, a, PORT, ms);
                if (!remote && (!thorough || stop.getAsBoolean() || !portOpen(app, a, 38400, ms))) return;
                String ip = a.getHostAddress();
                Desc d = describe(app, ip);
                if (d == null) {
                    if (!remote) return; // some other device
                    d = new Desc();
                    d.ip = ip;
                }
                d.remoteOff = !remote;
                if (d.name.isEmpty()) d.name = GENERIC_NAME;
                out.add(d);
            }));
        }
        for (Future<?> f : jobs) try { f.get(); } catch (Exception ignored) {}
        pool.shutdown();
        return new ArrayList<>(out);
    }

    private static boolean portOpen(Context c, InetAddress a, int port, int ms) {
        try (Socket s = new Socket()) {
            Net.bind(c, s);
            s.connect(new InetSocketAddress(a, port), ms);
            return true;
        } catch (Exception e) { return false; }
    }
}
