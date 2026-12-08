package com.edward.pcremote;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.database.Cursor;
import android.net.Uri;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.os.PowerManager;
import android.provider.MediaStore;
import android.provider.OpenableColumns;

import org.json.JSONObject;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.Closeable;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Sends files phone -> PC and receives files PC -> phone (only over the local link, never mobile data).
 * Over Wi-Fi / hotspot, a newer PC program moves the file over several connections at once (much faster);
 * over Bluetooth, or with an older PC program, it uses the main connection like before.
 */
public final class Transfers {
    public static final String FOLDER = "PC Remote";
    private static final String CHANNEL = "transfers";
    static final String CANCEL_ACTION = "xfer_cancel";
    private static final AtomicInteger NEXT_ID = new AtomicInteger((int) (System.currentTimeMillis() % 100000) * 10);
    private static final Map<Integer, Job> jobs = new ConcurrentHashMap<>();
    private static final Map<Integer, CountDownLatch> waits = new ConcurrentHashMap<>();
    private static final Map<Integer, JSONObject> replies = new ConcurrentHashMap<>();
    private static final ExecutorService uploader = Executors.newSingleThreadExecutor();
    private static final Handler main = new Handler(Looper.getMainLooper());
    private static final CopyOnWriteArrayList<Runnable> listeners = new CopyOnWriteArrayList<>();
    private static Context app;

    private Transfers() {}

    public static void init(Context c) {
        if (app != null) return;
        app = c.getApplicationContext();
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationChannel ch = new NotificationChannel(CHANNEL, "File transfers", NotificationManager.IMPORTANCE_LOW);
            app.getSystemService(NotificationManager.class).createNotificationChannel(ch);
        }
    }

    /** One file on its way (either direction). Screens read these to draw the progress line. */
    public static final class Job {
        public final int id;
        public final boolean upload;
        public final String name;
        public volatile long size = -1;
        public final AtomicLong done = new AtomicLong();
        /** Bytes per second, smoothed. */
        public volatile double speed;
        volatile boolean cancelled;
        final long started = System.currentTimeMillis();
        final List<Closeable> socks = new CopyOnWriteArrayList<>();
        // speed sampling
        long sampleT = System.currentTimeMillis(), sampleB;
        // downloads
        String pcPath, label, tok;
        /** Uses the Turbo link (survives the main connection dropping while the PC is on the phone's hotspot). */
        volatile boolean turbo;
        final AtomicBoolean turboHeld = new AtomicBoolean();
        OutputStream os;
        FileChannel ch;
        RandomAccessFile raf;
        FileOutputStream fos;
        ParcelFileDescriptor pfd;
        Uri uri;
        File file;

        Job(int id, boolean upload, String name) { this.id = id; this.upload = upload; this.name = name; }

        public int percent() { return size > 0 ? (int) Math.min(100, done.get() * 100 / size) : 0; }
    }

    /** Called (on the main thread) a few times a second while anything is transferring, and once when it ends. */
    public static void addListener(Runnable r) { listeners.addIfAbsent(r); }
    public static void removeListener(Runnable r) { listeners.remove(r); }

    /** Transfers in progress, oldest first. */
    public static List<Job> active() {
        List<Job> l = new ArrayList<>(jobs.values());
        l.sort((a, b) -> Long.compare(a.started, b.started));
        return l;
    }

    // ------------------------------------------------------------ where received files go

    public static boolean hasAllFilesAccess() {
        return Build.VERSION.SDK_INT >= 30 ? Environment.isExternalStorageManager() : true;
    }

    public static File rootFolder() {
        return new File(Environment.getExternalStorageDirectory(), FOLDER);
    }

    private static boolean direct() { return Build.VERSION.SDK_INT < 29 || hasAllFilesAccess(); }

    private static Uri insertPending(Job d) throws Exception {
        ContentValues v = new ContentValues();
        v.put(MediaStore.Downloads.DISPLAY_NAME, d.name);
        v.put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/" + FOLDER);
        v.put(MediaStore.Downloads.IS_PENDING, 1);
        Uri u = app.getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v);
        if (u == null) throw new Exception("Can't save the file");
        d.label = "Download/" + FOLDER + "/" + d.name;
        return u;
    }

    private static File newFile(Job d) throws Exception {
        File dir = rootFolder();
        if (!dir.exists() && !dir.mkdirs()) throw new Exception("Can't create the PC Remote folder");
        File f = unique(dir, d.name);
        d.label = FOLDER + "/" + f.getName();
        return f;
    }

    /** Output for the one-connection way: written in order. */
    private static void openStream(Job d) throws Exception {
        if (direct()) {
            d.file = newFile(d);
            d.os = new FileOutputStream(d.file);
        } else {
            d.uri = insertPending(d);
            d.os = app.getContentResolver().openOutputStream(d.uri);
        }
    }

    /** Output for the fast way: blocks land wherever they belong, in any order. */
    private static void openChannel(Job d) throws Exception {
        if (direct()) {
            d.file = newFile(d);
            d.raf = new RandomAccessFile(d.file, "rw");
            try { if (d.size > 0) d.raf.setLength(d.size); } catch (Exception ignored) {}
            d.ch = d.raf.getChannel();
        } else {
            d.uri = insertPending(d);
            d.pfd = app.getContentResolver().openFileDescriptor(d.uri, "rw");
            if (d.pfd == null) throw new Exception("Can't save the file");
            d.fos = new FileOutputStream(d.pfd.getFileDescriptor());
            d.ch = d.fos.getChannel();
        }
    }

    private static File unique(File dir, String name) {
        File f = new File(dir, name);
        if (!f.exists()) return f;
        int dot = name.lastIndexOf('.');
        String base = dot > 0 ? name.substring(0, dot) : name, ext = dot > 0 ? name.substring(dot) : "";
        for (int i = 2; ; i++) {
            f = new File(dir, base + " (" + i + ")" + ext);
            if (!f.exists()) return f;
        }
    }

    private static void closeOutput(Job d) {
        try { if (d.os != null) d.os.close(); } catch (Exception ignored) {}
        try { if (d.ch != null) d.ch.close(); } catch (Exception ignored) {}
        try { if (d.raf != null) d.raf.close(); } catch (Exception ignored) {}
        try { if (d.fos != null) d.fos.close(); } catch (Exception ignored) {}
        try { if (d.pfd != null) d.pfd.close(); } catch (Exception ignored) {}
        d.os = null; d.ch = null; d.raf = null; d.fos = null; d.pfd = null;
    }

    private static void cleanup(Job d) {
        closeOutput(d);
        try { if (d.file != null) d.file.delete(); } catch (Exception ignored) {}
        try { if (d.uri != null) app.getContentResolver().delete(d.uri, null, null); } catch (Exception ignored) {}
    }

    private static void closeSocks(Job j) {
        for (Closeable c : j.socks) { try { c.close(); } catch (Exception ignored) {} }
        j.socks.clear();
    }

    // ------------------------------------------------------------ PC -> phone

    public static void download(String pcPath, String name) { download(pcPath, name, -1); }

    /** size = the file's size from the PC's file list (decides Turbo), or -1 if unknown. */
    public static void download(String pcPath, String name, long size) {
        Conn conn = Conn.get();
        toast("Downloading " + name + "…");
        if (size > 0 && Turbo.wanted(app, size)) {
            Job d = new Job(NEXT_ID.incrementAndGet(), false, name);
            d.pcPath = pcPath;
            d.size = size;
            d.turbo = true;
            add(d);
            new Thread(() -> turboDownload(d), "turbo-get").start();
            return;
        }
        start(pcPath, name, conn.isWifi());
    }

    /** Big file: bring up the Turbo link, then fetch the file over it. Falls back to normal Wi-Fi if Turbo can't start. */
    private static void turboDownload(Job d) {
        if (!Turbo.ensure(app)) {
            if (d.cancelled) return;
            d.turbo = false;
            remove(d);
            if (waitConnected(40)) start(d.pcPath, d.name, Conn.get().isWifi());
            else toast("Download failed: not connected to the PC");
            return;
        }
        d.turboHeld.set(true);
        try {
            if (d.cancelled) { releaseTurbo(d); return; }
            JSONObject r = Turbo.call(Conn.msg("get", "id", d.id, "path", d.pcPath));
            if (!"file_start".equals(r.optString("t"))) throw new Exception(r.optString("err", "the PC couldn't open the file"));
            d.size = r.optLong("size");
            d.tok = r.optString("tok");
            fastDownload(d, r, Turbo::open);
        } catch (Exception e) {
            if (d.cancelled) return;
            remove(d);
            cleanup(d);
            releaseTurbo(d);
            toast("Download failed: " + e.getMessage());
        }
    }

    /** Waits (on a background thread) until the main connection is back, e.g. after the PC returned from Turbo. */
    private static boolean waitConnected(int seconds) {
        for (int i = 0; i < seconds * 2 && !Conn.get().isConnected(); i++) {
            try { Thread.sleep(500); } catch (InterruptedException e) { return false; }
        }
        return Conn.get().isConnected();
    }

    private static void releaseTurbo(Job j) {
        if (j.turboHeld.compareAndSet(true, false)) Turbo.release();
    }

    private static void start(String pcPath, String name, boolean fast) {
        int id = NEXT_ID.incrementAndGet();
        Job d = new Job(id, false, name);
        d.pcPath = pcPath;
        add(d);
        Conn.get().send(Conn.msg("get", "path", pcPath, "id", id, "fast", fast));
    }

    /** Called on the connection's reader thread. */
    static void onJson(String t, JSONObject m) {
        int id = m.optInt("id");
        switch (t) {
            case "file_start": {
                Job d = jobs.get(id);
                if (d == null || d.upload) return;
                d.size = m.optLong("size");
                if (m.has("tok")) {
                    Conn conn = Conn.get();
                    int dport = m.optInt("dport");
                    new Thread(() -> fastDownload(d, m, n -> openParallel(conn, n, dport)), "fast-get").start();
                    return;
                }
                try { openStream(d); }
                catch (Exception e) {
                    remove(d);
                    Conn.get().send(Conn.msg("cancel", "id", id));
                    toast("Couldn't save " + d.name + ": " + e.getMessage());
                }
                break;
            }
            case "file_end": {
                Job d = jobs.get(id);
                if (d == null || d.os == null) return;
                finishDownload(d);
                break;
            }
            case "file_error":
            case "file_cancelled": {
                Job d = jobs.get(id);
                if (d != null && !d.upload) {
                    remove(d);
                    cleanup(d);
                    if (t.equals("file_error")) toast("Download failed: " + m.optString("err"));
                }
                break;
            }
            case "put_ready":
            case "put_done": {
                if (t.equals("put_ready")) replies.put(id, m);
                CountDownLatch l = waits.get(id * 2 + (t.equals("put_done") ? 1 : 0));
                if (l != null) l.countDown();
                break;
            }
        }
    }

    /** Called on the reader thread with [4-byte id][bytes] (the one-connection way). */
    static void onData(byte[] p) {
        if (p.length < 4) return;
        int id = ((p[0] & 0xFF) << 24) | ((p[1] & 0xFF) << 16) | ((p[2] & 0xFF) << 8) | (p[3] & 0xFF);
        Job d = jobs.get(id);
        if (d == null || d.os == null || d.cancelled) return;
        try {
            d.os.write(p, 4, p.length - 4);
            d.done.addAndGet(p.length - 4);
        } catch (Exception e) {
            remove(d);
            cleanup(d);
            Conn.get().send(Conn.msg("cancel", "id", id));
            toast("Couldn't save " + d.name);
        }
    }

    private static void finishDownload(Job d) {
        if (!remove(d)) return;
        closeOutput(d);
        if (d.uri != null) {
            try {
                ContentValues v = new ContentValues();
                v.put(MediaStore.Downloads.IS_PENDING, 0);
                app.getContentResolver().update(d.uri, v, null, null);
            } catch (Exception ignored) {}
        }
        String text = "In " + d.label + "  ·  " + avgSpeed(d);
        main.post(() -> note(d.id, "Saved " + d.name, text, -1, false)); // after remove() clears the progress one
        toast("Saved to " + d.label);
    }

    /** Gives connected sockets for a fast transfer: extra connections to the PC, or ones the PC makes over Turbo. */
    private interface Opener { List<Socket> open(int n); }

    private static List<Socket> openParallel(Conn conn, int n, int dport) {
        List<Socket> l = new ArrayList<>();
        List<Thread> ts = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            Thread t = new Thread(() -> {
                try { Socket s = conn.openExtra(dport); synchronized (l) { l.add(s); } }
                catch (Exception e) { android.util.Log.w("PCRemote", "fast connection: " + e); }
            }, "fast-open");
            t.start();
            ts.add(t);
        }
        for (Thread t : ts) { try { t.join(8000); } catch (InterruptedException ignored) {} }
        synchronized (l) { return new ArrayList<>(l); }
    }

    /** Sends each socket the transfer's token; returns the ones that took it. */
    private static List<Socket> greet(List<Socket> socks, String tok) {
        List<Socket> ok = new ArrayList<>();
        for (Socket s : socks) {
            try { hello(s, tok); ok.add(s); }
            catch (Exception e) { try { s.close(); } catch (Exception ignored) {} }
        }
        return ok;
    }

    /** The fast way: several connections each fetch 1 MB blocks and write them straight to their place in the file. */
    private static void fastDownload(Job d, JSONObject m, Opener opener) {
        int block = m.optInt("block", 1024 * 1024);
        String tok = m.optString("tok");
        d.tok = tok;
        int parts = (int) Math.max(1, Math.min(m.optInt("parts", 4), (d.size + block - 1) / block));
        try { openChannel(d); }
        catch (Exception e) {
            remove(d);
            abort(d);
            toast("Couldn't save " + d.name + ": " + e.getMessage());
            return;
        }
        if (d.size == 0) { fastDownloadEnded(d, true, null); return; }

        List<Socket> socks = d.cancelled ? new ArrayList<>() : greet(opener.open(parts), tok);
        d.socks.addAll(socks);
        if (d.cancelled) return;
        if (socks.isEmpty()) { fastDownloadEnded(d, false, "couldn't connect"); return; }

        AtomicInteger left = new AtomicInteger(socks.size());
        AtomicReference<String> err = new AtomicReference<>();
        for (Socket s : socks) {
            new Thread(() -> {
                try {
                    DataInputStream in = new DataInputStream(new BufferedInputStream(s.getInputStream(), 256 * 1024));
                    byte[] buf = new byte[block];
                    while (!d.cancelled) {
                        long off = in.readLong();
                        int len = in.readInt();
                        if (len == 0) break;
                        if (len < 0 || len > block || off < 0) throw new IOException("bad data from the PC");
                        in.readFully(buf, 0, len);
                        ByteBuffer bb = ByteBuffer.wrap(buf, 0, len);
                        long pos = off;
                        while (bb.hasRemaining()) pos += d.ch.write(bb, pos);
                        d.done.addAndGet(len);
                    }
                } catch (Exception e) {
                    if (!d.cancelled) err.compareAndSet(null, e.getMessage() == null ? e.toString() : e.getMessage());
                } finally {
                    try { s.close(); } catch (Exception ignored) {}
                    if (left.decrementAndGet() == 0) fastDownloadEnded(d, true, err.get());
                }
            }, "fast-part").start();
        }
    }

    /** Tells the PC to stop a download (over Turbo or the main connection). */
    private static void abort(Job d) {
        if (d.turbo) {
            String tok = d.tok;
            new Thread(() -> {
                try { if (tok != null && Turbo.active) Turbo.call(Conn.msg("cancel", "tok", tok)); } catch (Exception ignored) {}
                releaseTurbo(d);
            }, "turbo-cancel").start();
        } else Conn.get().send(Conn.msg("cancel", "id", d.id));
    }

    private static void fastDownloadEnded(Job d, boolean anyReached, String err) {
        Conn conn = Conn.get();
        if (d.cancelled) return;
        if (d.done.get() >= d.size) {
            if (d.turbo) {
                try { Turbo.call(Conn.msg("fin", "tok", d.tok, "len", -1)); } catch (Exception ignored) {}
                releaseTurbo(d);
            } else conn.send(Conn.msg("file_done", "id", d.id));
            finishDownload(d);
            return;
        }
        remove(d);
        cleanup(d);
        abort(d);
        if (!d.turbo && !anyReached && conn.isConnected()) {
            // the extra connections couldn't get through (a firewall?): use the main connection instead
            android.util.Log.w("PCRemote", "fast download unavailable: " + err);
            start(d.pcPath, d.name, false);
            return;
        }
        toast("Download failed" + (err != null ? ": " + err : ""));
    }

    private static void hello(Socket s, String tok) throws IOException {
        byte[] h = Conn.msg("data", "tok", tok).toString().getBytes(StandardCharsets.UTF_8);
        DataOutputStream o = new DataOutputStream(s.getOutputStream());
        o.writeInt(h.length);
        o.write(h);
        o.flush();
    }

    static void onDisconnected() {
        for (Job j : new ArrayList<>(jobs.values())) {
            if (j.turbo) continue; // goes over the phone's own hotspot, not this connection
            j.cancelled = true;
            closeSocks(j);
            remove(j);
            if (!j.upload) cleanup(j);
        }
        for (CountDownLatch l : waits.values()) l.countDown();
    }

    // ------------------------------------------------------------ cancelling

    /** Stops a transfer (from the progress line's ✕ or the notification's Cancel button). */
    public static void cancel(int id) {
        Job j = jobs.get(id);
        if (j == null) { cancelNote(id); return; }
        j.cancelled = true;
        remove(j);
        closeSocks(j);
        abort(j);
        if (!j.upload) cleanup(j);
        CountDownLatch l = waits.get(id * 2);
        if (l != null) l.countDown();
        toast("Cancelled " + j.name);
    }

    // ------------------------------------------------------------ phone -> PC

    /** Sends a file to the PC. dir = folder on the PC, or "" for the Desktop. */
    public static void upload(Uri uri, String dir) {
        List<Uri> l = new ArrayList<>();
        l.add(uri);
        uploadAll(l, dir);
    }

    /** Sends several files; Turbo is used when they add up to the Turbo size (Settings), even if each is small. */
    public static void uploadAll(List<Uri> uris, String dir) {
        List<Object[]> files = new ArrayList<>();
        long total = 0;
        for (Uri uri : uris) {
            // Open the file right away: access granted by other apps (share menu) can end once our screen closes.
            String name = "file";
            long size = -1;
            try (Cursor c = app.getContentResolver().query(uri, null, null, null, null)) {
                if (c != null && c.moveToFirst()) {
                    int ni = c.getColumnIndex(OpenableColumns.DISPLAY_NAME), si = c.getColumnIndex(OpenableColumns.SIZE);
                    if (ni >= 0) name = c.getString(ni);
                    if (si >= 0 && !c.isNull(si)) size = c.getLong(si);
                }
            } catch (Exception ignored) {}
            InputStream in;
            try { in = app.getContentResolver().openInputStream(uri); }
            catch (Exception e) { toast("Can't read " + name); continue; }
            files.add(new Object[]{in, name, size});
            if (size > 0) total += size;
        }
        boolean turbo = Turbo.wanted(app, total);
        for (Object[] f : files) {
            InputStream in = (InputStream) f[0];
            String name = (String) f[1];
            long size = (Long) f[2];
            uploader.execute(() -> doUpload(in, name, size, dir, true, turbo && size > 0));
        }
    }

    private static void doUpload(InputStream source, String name, long size, String dir, boolean tryFast, boolean turbo) {
        Conn conn = Conn.get();
        int id = NEXT_ID.incrementAndGet();
        Job j = new Job(id, true, name);
        j.size = size;
        j.turbo = turbo;
        add(j);
        if (turbo) {
            if (Turbo.ensure(app)) j.turboHeld.set(true);
            else { j.turbo = false; waitConnected(40); }
        }
        if (!j.turbo && !conn.isConnected()) {
            remove(j);
            toast("Not connected to a PC.");
            try { source.close(); } catch (Exception ignored) {}
            return;
        }
        if (j.turbo) { turboUpload(j, source, dir); return; }

        CountDownLatch ready = new CountDownLatch(1), done = new CountDownLatch(1);
        waits.put(id * 2, ready);
        waits.put(id * 2 + 1, done);
        boolean handedOver = false;
        try {
            if (source == null) throw new Exception("can't read the file");
            boolean fast = tryFast && conn.isWifi() && size > 0;
            conn.send(Conn.msg("put_start", "id", id, "name", name, "size", size, "dir", dir == null ? "" : dir, "fast", fast));
            if (!ready.await(15, TimeUnit.SECONDS) || !conn.isConnected()) throw new Exception("the PC didn't answer");
            if (j.cancelled) return;
            JSONObject r = replies.remove(id);

            if (r != null && r.has("tok")) {
                j.tok = r.optString("tok");
                int dport = r.optInt("dport");
                int res = fastUpload(j, source, r, n -> openParallel(conn, n, dport));
                if (res == FAST_UNREACHABLE) {
                    // the extra connections couldn't get through: start again the one-connection way
                    conn.send(Conn.msg("cancel", "id", id));
                    remove(j);
                    handedOver = true;
                    doUpload(source, name, size, dir, false, false);
                    return;
                }
                if (j.cancelled) return;
                conn.send(Conn.msg("put_end", "id", id, "len", j.done.get()));
            } else {
                byte[] buf = new byte[conn.isWifi() ? 256 * 1024 : 16 * 1024];
                byte[] frame = new byte[buf.length + 4];
                frame[0] = (byte) (id >> 24); frame[1] = (byte) (id >> 16); frame[2] = (byte) (id >> 8); frame[3] = (byte) id;
                int n;
                while ((n = readFull(source, buf, buf.length)) > 0) {
                    if (j.cancelled) return;
                    byte[] f = n == buf.length ? frame : new byte[n + 4];
                    System.arraycopy(frame, 0, f, 0, 4);
                    System.arraycopy(buf, 0, f, 4, n);
                    if (!conn.writeFrame(Conn.DATA, f)) throw new Exception("connection lost");
                    j.done.addAndGet(n);
                }
                conn.send(Conn.msg("put_end", "id", id));
            }
            done.await(15, TimeUnit.SECONDS);
            if (!remove(j)) return;
            String text = "Saved on " + conn.pcName() + "  ·  " + avgSpeed(j);
            main.post(() -> note(id, "Sent " + name, text, -1, false)); // after remove() clears the progress one
            toast("Sent " + name + " to " + conn.pcName());
        } catch (Exception e) {
            if (j.cancelled) return;
            remove(j);
            conn.send(Conn.msg("cancel", "id", id));
            toast("Couldn't send " + name + ": " + e.getMessage());
        } finally {
            waits.remove(id * 2);
            waits.remove(id * 2 + 1);
            replies.remove(id);
            closeSocks(j);
            if (!handedOver) { try { if (source != null) source.close(); } catch (Exception ignored) {} }
        }
    }

    /** Big file over the Turbo link (the PC is on the phone's private hotspot). */
    private static void turboUpload(Job j, InputStream source, String dir) {
        String pc = Conn.get().pcName();
        try (InputStream in = source) {
            if (in == null) throw new Exception("can't read the file");
            JSONObject r = Turbo.call(Conn.msg("put_start", "id", j.id, "name", j.name, "size", j.size, "dir", dir == null ? "" : dir));
            if (!"put_ready".equals(r.optString("t"))) throw new Exception(r.optString("err", "the PC couldn't create the file"));
            j.tok = r.optString("tok");
            if (j.cancelled) return;
            if (fastUpload(j, in, r, Turbo::open) == FAST_UNREACHABLE) throw new Exception("couldn't connect over Turbo");
            if (j.cancelled) return;
            Turbo.call(Conn.msg("fin", "tok", j.tok, "len", j.done.get()));
            if (!remove(j)) return;
            String text = "Saved on " + pc + "  ·  " + avgSpeed(j);
            main.post(() -> note(j.id, "Sent " + j.name, text, -1, false));
            toast("Sent " + j.name + " to " + pc);
        } catch (Exception e) {
            if (j.cancelled) return;
            remove(j);
            String tok = j.tok;
            try { if (tok != null && Turbo.active) Turbo.call(Conn.msg("cancel", "tok", tok)); } catch (Exception ignored) {}
            toast("Couldn't send " + j.name + ": " + e.getMessage());
        } finally {
            closeSocks(j);
            releaseTurbo(j);
        }
    }

    private static final int FAST_OK = 0, FAST_UNREACHABLE = 1;
    private static final byte[] END = new byte[0];

    private static final class Blk {
        final long off; final byte[] b; final int len;
        Blk(long off, byte[] b, int len) { this.off = off; this.b = b; this.len = len; }
    }

    /**
     * The fast way: this thread reads the file in 1 MB blocks while several connections send them at once.
     * Returns FAST_UNREACHABLE (before reading anything) if no extra connection could be opened.
     */
    private static int fastUpload(Job j, InputStream in, JSONObject r, Opener opener) throws Exception {
        int block = r.optInt("block", 1024 * 1024);
        String tok = r.optString("tok");
        int parts = (int) Math.max(1, Math.min(r.optInt("parts", 4), (j.size + block - 1) / block));

        // 1. get the connections
        List<Socket> ok = greet(opener.open(parts), tok);
        j.socks.addAll(ok);
        if (j.cancelled) return FAST_OK;
        if (ok.isEmpty()) return FAST_UNREACHABLE;

        // 2. senders take blocks from the queue; this thread fills it
        ArrayBlockingQueue<Blk> queue = new ArrayBlockingQueue<>(ok.size() * 2);
        ArrayBlockingQueue<byte[]> free = new ArrayBlockingQueue<>(ok.size() * 2 + 2);
        for (int i = 0; i < ok.size() * 2 + 2; i++) free.add(new byte[block]);
        AtomicBoolean failed = new AtomicBoolean();
        AtomicReference<String> err = new AtomicReference<>();
        List<Thread> senders = new ArrayList<>();
        for (Socket s : ok) {
            Thread t = new Thread(() -> {
                try {
                    DataOutputStream o = new DataOutputStream(new BufferedOutputStream(s.getOutputStream(), 64 * 1024));
                    while (true) {
                        Blk b = queue.poll(500, TimeUnit.MILLISECONDS);
                        if (j.cancelled || failed.get()) return;
                        if (b == null) continue;
                        if (b.b == END) {
                            o.writeLong(0); o.writeInt(0); o.flush();
                            if (s.getInputStream().read() != 1) throw new IOException("the PC didn't confirm");
                            return;
                        }
                        o.writeLong(b.off); o.writeInt(b.len);
                        o.write(b.b, 0, b.len);
                        o.flush();
                        j.done.addAndGet(b.len);
                        free.offer(b.b);
                    }
                } catch (Exception e) {
                    if (!j.cancelled) { err.compareAndSet(null, e.getMessage() == null ? e.toString() : e.getMessage()); failed.set(true); }
                }
            }, "fast-put");
            t.start();
            senders.add(t);
        }

        long off = 0;
        while (!j.cancelled && !failed.get()) {
            byte[] b = free.poll(500, TimeUnit.MILLISECONDS);
            if (b == null) continue;
            int n = readFull(in, b, block);
            if (n <= 0) break;
            Blk blk = new Blk(off, b, n);
            off += n;
            while (!queue.offer(blk, 500, TimeUnit.MILLISECONDS)) if (j.cancelled || failed.get()) break;
        }
        for (int i = 0; i < senders.size(); i++) {
            Blk end = new Blk(0, END, 0);
            while (!j.cancelled && !failed.get() && !queue.offer(end, 500, TimeUnit.MILLISECONDS)) { }
        }
        for (Thread t : senders) t.join();
        if (j.cancelled) return FAST_OK;
        if (failed.get()) throw new Exception(err.get() == null ? "connection lost" : err.get());
        return FAST_OK;
    }

    private static int readFull(InputStream in, byte[] b, int len) throws IOException {
        int got = 0;
        while (got < len) {
            int n = in.read(b, got, len - got);
            if (n < 0) break;
            got += n;
        }
        return got;
    }

    // ------------------------------------------------------------ progress, speed, notifications

    private static PowerManager.WakeLock wake;
    private static WifiManager.WifiLock wifi;

    private static void add(Job j) {
        jobs.put(j.id, j);
        main.post(() -> {
            hold(true);
            main.removeCallbacks(TICK);
            TICK.run();
        });
    }

    /** Removes the job; false if it was already gone (finished or cancelled elsewhere). */
    private static boolean remove(Job j) {
        boolean was = jobs.remove(j.id) != null;
        if (was) main.post(() -> {
            cancelNote(j.id);
            if (jobs.isEmpty()) hold(false);
            for (Runnable r : listeners) r.run();
        });
        return was;
    }

    /** Keeps the phone's CPU and Wi-Fi at full speed while files move, even with the screen off. */
    @SuppressWarnings("deprecation")
    private static void hold(boolean on) {
        if (app == null) return;
        try {
            if (on) {
                if (wake == null) {
                    wake = ((PowerManager) app.getSystemService(Context.POWER_SERVICE)).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "PCRemote:transfer");
                    wake.setReferenceCounted(false);
                }
                if (!wake.isHeld()) wake.acquire(6 * 60 * 60 * 1000L);
                if (wifi == null) {
                    WifiManager wm = (WifiManager) app.getSystemService(Context.WIFI_SERVICE);
                    wifi = wm.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "PCRemote:transfer");
                    wifi.setReferenceCounted(false);
                }
                if (!wifi.isHeld()) wifi.acquire();
            } else {
                if (wake != null && wake.isHeld()) wake.release();
                if (wifi != null && wifi.isHeld()) wifi.release();
            }
        } catch (Exception ignored) {}
    }

    private static final Runnable TICK = new Runnable() {
        @Override public void run() {
            long now = System.currentTimeMillis();
            for (Job j : jobs.values()) {
                long b = j.done.get();
                long dt = now - j.sampleT;
                if (dt >= 400) {
                    double inst = (b - j.sampleB) * 1000.0 / dt;
                    j.speed = j.speed == 0 ? inst : j.speed * 0.6 + inst * 0.4;
                    j.sampleT = now;
                    j.sampleB = b;
                }
                note(j.id, (j.upload ? "Sending " : "Receiving ") + j.name, progressText(j), j.percent(), true);
            }
            for (Runnable r : listeners) r.run();
            if (!jobs.isEmpty()) main.postDelayed(this, 500);
        }
    };

    /** "45.2 MB of 1.40 GB · 8.3 MB/s" */
    public static String progressText(Job j) {
        String s = Ui.size(j.done.get()) + (j.size > 0 ? " of " + Ui.size(j.size) : "");
        if (j.speed > 0) s += "  ·  " + Ui.size((long) j.speed) + "/s";
        if (j.turbo) s += Turbo.active ? "  ·  Turbo" : "  ·  starting Turbo…";
        return s;
    }

    private static String avgSpeed(Job j) {
        double secs = Math.max(0.001, (System.currentTimeMillis() - j.started) / 1000.0);
        return String.format(Locale.US, "%s/s average", Ui.size((long) (j.done.get() / secs)));
    }

    private static void note(int id, String title, String text, int progress, boolean ongoing) {
        if (app == null) return;
        try {
            Notification.Builder b = Build.VERSION.SDK_INT >= 26 ? new Notification.Builder(app, CHANNEL) : new Notification.Builder(app);
            b.setSmallIcon(R.drawable.ic_stat).setContentTitle(title).setContentText(text).setOnlyAlertOnce(true);
            Intent open = new Intent(app, FilesActivity.class);
            b.setContentIntent(PendingIntent.getActivity(app, 0, open, PendingIntent.FLAG_IMMUTABLE));
            if (ongoing) {
                b.setProgress(100, Math.max(0, progress), false).setOngoing(true);
                Intent c = new Intent(app, ActionReceiver.class).setAction(CANCEL_ACTION + ":" + id);
                PendingIntent pc = PendingIntent.getBroadcast(app, id, c, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
                b.addAction(new Notification.Action.Builder(null, "Cancel", pc).build());
            } else {
                b.setAutoCancel(true);
            }
            app.getSystemService(NotificationManager.class).notify(1000 + (id % 100000), b.build());
        } catch (Exception ignored) {}
    }

    private static void cancelNote(int id) {
        try { app.getSystemService(NotificationManager.class).cancel(1000 + (id % 100000)); } catch (Exception ignored) {}
    }

    private static void toast(String s) {
        main.post(() -> { if (app != null) Ui.toast(app, s); });
    }
}
