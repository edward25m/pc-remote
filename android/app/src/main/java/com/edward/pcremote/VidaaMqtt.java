package com.edward.pcremote;

import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.Socket;
import java.nio.charset.StandardCharsets;

/**
 * A tiny MQTT 3.1.1 client (QoS 0 only) — just enough to talk to the broker inside a Hisense VIDAA TV.
 * One reader thread; writes are synchronized.
 */
final class VidaaMqtt {
    interface Handler {
        void onMessage(String topic, String payload);
        void onClosed(Exception why);
    }

    /** Thrown when the TV answers CONNECT with a refusal (4 = bad user/password, 5 = not authorised). */
    static final class Refused extends IOException {
        final int code;
        Refused(int code) { super("TV refused the login (code " + code + ")"); this.code = code; }
    }

    private final Socket sock;
    private final OutputStream out;
    private final DataInputStream in;
    private volatile boolean open = true;
    private int packetId = 1;
    private Thread reader, pinger;

    private VidaaMqtt(Socket s) throws IOException {
        sock = s;
        out = s.getOutputStream();
        in = new DataInputStream(s.getInputStream());
    }

    /** Sends CONNECT and waits for CONNACK. The socket must already be connected (plain or TLS). */
    static VidaaMqtt connect(Socket s, String clientId, String user, String pass, int timeoutMs) throws IOException {
        VidaaMqtt m = new VidaaMqtt(s);
        s.setSoTimeout(timeoutMs);
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        str(b, "MQTT");
        b.write(4); // protocol level 3.1.1
        int flags = 0x02; // clean session
        if (user != null) flags |= 0x80;
        if (pass != null) flags |= 0x40;
        b.write(flags);
        b.write(0); b.write(20); // keep-alive 20 s
        str(b, clientId);
        if (user != null) str(b, user);
        if (pass != null) str(b, pass);
        m.send(0x10, b.toByteArray());

        int type = m.in.readUnsignedByte();
        int len = m.readLen();
        byte[] body = new byte[len];
        m.in.readFully(body);
        if ((type >> 4) != 2 || len < 2) { m.close(); throw new IOException("Not an MQTT broker"); }
        if (body[1] != 0) { m.close(); throw new Refused(body[1]); }
        s.setSoTimeout(0);
        return m;
    }

    void start(Handler h) {
        reader = new Thread(() -> {
            Exception why = null;
            try {
                while (open) {
                    int type = in.readUnsignedByte();
                    int len = readLen();
                    byte[] body = new byte[len];
                    in.readFully(body);
                    if ((type >> 4) == 3) { // PUBLISH
                        int tl = ((body[0] & 0xFF) << 8) | (body[1] & 0xFF);
                        String topic = new String(body, 2, tl, StandardCharsets.UTF_8);
                        int pos = 2 + tl;
                        int qos = (type >> 1) & 3;
                        if (qos > 0) {
                            int id = ((body[pos] & 0xFF) << 8) | (body[pos + 1] & 0xFF);
                            pos += 2;
                            if (qos == 1) send(0x40, new byte[]{(byte) (id >> 8), (byte) id}); // PUBACK
                        }
                        String payload = new String(body, pos, len - pos, StandardCharsets.UTF_8);
                        try { h.onMessage(topic, payload); } catch (Exception ignored) {}
                    }
                    // SUBACK, PINGRESP, etc. need nothing
                }
            } catch (Exception e) { why = e; }
            boolean wasOpen = open;
            close();
            if (wasOpen) h.onClosed(why);
        }, "tv-mqtt");
        reader.setDaemon(true);
        reader.start();
        pinger = new Thread(() -> {
            try {
                while (open) {
                    Thread.sleep(15000);
                    if (open) send(0xC0, new byte[0]); // PINGREQ
                }
            } catch (Exception ignored) {}
        }, "tv-ping");
        pinger.setDaemon(true);
        pinger.start();
    }

    void subscribe(String... topics) throws IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        int id = nextId();
        b.write(id >> 8); b.write(id);
        for (String t : topics) { str(b, t); b.write(0); }
        send(0x82, b.toByteArray());
    }

    void publish(String topic, String payload) throws IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        str(b, topic);
        byte[] p = payload.getBytes(StandardCharsets.UTF_8);
        b.write(p, 0, p.length);
        send(0x30, b.toByteArray());
    }

    boolean isOpen() { return open; }

    void close() {
        if (!open) return;
        open = false;
        try { synchronized (this) { out.write(new byte[]{(byte) 0xE0, 0}); out.flush(); } } catch (Exception ignored) {}
        try { sock.close(); } catch (Exception ignored) {}
        if (pinger != null) pinger.interrupt();
    }

    private synchronized int nextId() { packetId = packetId % 65535 + 1; return packetId; }

    private synchronized void send(int header, byte[] body) throws IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream(body.length + 5);
        b.write(header);
        int len = body.length;
        do {
            int d = len % 128;
            len /= 128;
            if (len > 0) d |= 0x80;
            b.write(d);
        } while (len > 0);
        b.write(body, 0, body.length);
        out.write(b.toByteArray());
        out.flush();
    }

    private int readLen() throws IOException {
        int mult = 1, value = 0, d;
        do {
            d = in.readUnsignedByte();
            value += (d & 127) * mult;
            mult *= 128;
            if (mult > 128 * 128 * 128 * 128) throw new IOException("Bad packet");
        } while ((d & 128) != 0);
        return value;
    }

    private static void str(ByteArrayOutputStream b, String s) {
        byte[] x = s.getBytes(StandardCharsets.UTF_8);
        b.write(x.length >> 8);
        b.write(x.length);
        b.write(x, 0, x.length);
    }
}
