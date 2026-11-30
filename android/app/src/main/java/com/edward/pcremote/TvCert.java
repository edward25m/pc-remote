package com.edward.pcremote;

import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.util.Base64;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.Key;
import java.security.KeyFactory;
import java.security.KeyStore;
import java.security.PrivateKey;
import java.security.cert.Certificate;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.security.spec.PKCS8EncodedKeySpec;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.List;
import java.util.Locale;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipInputStream;

import javax.net.ssl.KeyManager;
import javax.net.ssl.KeyManagerFactory;

/**
 * Newer VIDAA TVs only accept remotes that show the client certificate built into Hisense's own
 * phone apps. PC Remote doesn't ship it: it borrows it from the VIDAA / RemoteNOW app if that is
 * installed on the phone, or from a file the user picks. Older TVs don't need it at all.
 */
final class TvCert {
    private TvCert() {}

    /** Keystore passwords used by Hisense's apps (published by people who documented the protocol). */
    private static final String[] P12_PASSWORDS = {"186e990688070325a1c4b0ce275d2388", "multiscreen123", ""};

    private static File certFile(Context c) { return new File(c.getFilesDir(), "tv_cert.der"); }
    private static File keyFile(Context c) { return new File(c.getFilesDir(), "tv_key.der"); }

    static boolean have(Context c) { return certFile(c).exists() && keyFile(c).exists(); }

    static void forget(Context c) { certFile(c).delete(); keyFile(c).delete(); }

    /** Key managers for the TLS handshake, or null when no certificate is saved. */
    static KeyManager[] keyManagers(Context c) {
        if (!have(c)) return null;
        try {
            byte[] cb = Files.readAllBytes(certFile(c).toPath());
            byte[] kb = Files.readAllBytes(keyFile(c).toPath());
            X509Certificate cert = (X509Certificate) CertificateFactory.getInstance("X.509").generateCertificate(new ByteArrayInputStream(cb));
            PrivateKey key = parseKey(kb);
            KeyStore ks = KeyStore.getInstance(KeyStore.getDefaultType());
            ks.load(null, null);
            char[] pw = "pcremote".toCharArray();
            ks.setKeyEntry("tv", key, pw, new Certificate[]{cert});
            KeyManagerFactory kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
            kmf.init(ks, pw);
            return kmf.getKeyManagers();
        } catch (Exception e) {
            return null;
        }
    }

    /** Looks inside Hisense apps installed on this phone. Returns the app's name if a certificate was found. */
    static String findInInstalledApps(Context c) {
        PackageManager pm = c.getPackageManager();
        List<ApplicationInfo> apps;
        try { apps = pm.getInstalledApplications(0); } catch (Exception e) { return null; }
        for (ApplicationInfo ai : apps) {
            String pkg = ai.packageName.toLowerCase(Locale.US);
            String label = String.valueOf(pm.getApplicationLabel(ai)).toLowerCase(Locale.US);
            if (!(pkg.contains("vidaa") || pkg.contains("hisense") || pkg.contains("remotenow") || pkg.contains("universal.remote")
                    || pkg.contains("multiscreen") || label.contains("vidaa") || label.contains("remotenow") || label.contains("hisense")))
                continue;
            List<String> apks = new ArrayList<>();
            if (ai.sourceDir != null) apks.add(ai.sourceDir);
            if (ai.splitSourceDirs != null) for (String s : ai.splitSourceDirs) apks.add(s);
            for (String apk : apks) {
                try (ZipFile z = new ZipFile(apk)) {
                    List<Item> items = new ArrayList<>();
                    Enumeration<? extends ZipEntry> en = z.entries();
                    while (en.hasMoreElements()) {
                        ZipEntry e = en.nextElement();
                        if (e.isDirectory() || e.getSize() > 64 * 1024 || !interesting(e.getName())) continue;
                        try (InputStream is = z.getInputStream(e)) { items.add(new Item(e.getName(), readAll(is))); }
                    }
                    if (useItems(c, items)) return String.valueOf(pm.getApplicationLabel(ai));
                } catch (Exception ignored) {}
            }
        }
        return null;
    }

    /** Imports from files the user picked: a .p12, a .zip, or a certificate + key pair. */
    static boolean importFiles(Context c, List<Uri> uris) {
        List<Item> items = new ArrayList<>();
        for (Uri u : uris) {
            String name = u.getLastPathSegment() == null ? "" : u.getLastPathSegment();
            try (InputStream is = c.getContentResolver().openInputStream(u)) {
                byte[] data = readAll(is);
                if (data.length > 4 && data[0] == 'P' && data[1] == 'K') { // zip
                    try (ZipInputStream zi = new ZipInputStream(new ByteArrayInputStream(data))) {
                        ZipEntry e;
                        while ((e = zi.getNextEntry()) != null)
                            if (!e.isDirectory() && interesting(e.getName())) items.add(new Item(e.getName(), readAll(zi)));
                    }
                } else items.add(new Item(name, data));
            } catch (Exception ignored) {}
        }
        return useItems(c, items);
    }

    // ---------------------------------------------------------------------------------------

    private static final class Item {
        final String name; final byte[] data;
        Item(String n, byte[] d) { name = n.toLowerCase(Locale.US); data = d; }
    }

    private static boolean interesting(String n) {
        n = n.toLowerCase(Locale.US);
        return n.endsWith(".p12") || n.endsWith(".pfx") || n.endsWith(".cer") || n.endsWith(".crt") || n.endsWith(".pem")
                || n.endsWith(".pkcs8") || n.endsWith(".key") || n.contains("privkey") || n.contains("certchain");
    }

    private static boolean useItems(Context c, List<Item> items) {
        // 1) PKCS#12 keystores (cert + key in one file); unknown files are tried too
        for (Item it : items) {
            if (!(it.name.endsWith(".p12") || it.name.endsWith(".pfx") || !looksPem(it.data))) continue;
            for (String pw : P12_PASSWORDS) {
                try {
                    KeyStore ks = KeyStore.getInstance("PKCS12");
                    ks.load(new ByteArrayInputStream(it.data), pw.toCharArray());
                    for (String alias : java.util.Collections.list(ks.aliases())) {
                        if (!ks.isKeyEntry(alias)) continue;
                        Key k = ks.getKey(alias, pw.toCharArray());
                        Certificate cert = ks.getCertificate(alias);
                        if (k instanceof PrivateKey && cert != null && isClientCert(cert)) {
                            save(c, cert.getEncoded(), k.getEncoded());
                            return true;
                        }
                    }
                } catch (Exception ignored) {}
            }
        }
        // 2) separate certificate + private key (PEM or DER)
        X509Certificate cert = null;
        PrivateKey key = null;
        for (Item it : items) {
            if (cert == null) {
                try {
                    Certificate x = CertificateFactory.getInstance("X.509").generateCertificate(new ByteArrayInputStream(it.data));
                    if (isClientCert(x)) cert = (X509Certificate) x;
                } catch (Exception ignored) {}
            }
            if (key == null) {
                try { key = parseKey(it.data); } catch (Exception ignored) {}
            }
        }
        if (cert != null && key != null) {
            try { save(c, cert.getEncoded(), key.getEncoded()); return true; } catch (Exception ignored) {}
        }
        return false;
    }

    /** Skip CA / server certificates: we want the one issued to the phone app. */
    private static boolean isClientCert(Certificate c) {
        if (!(c instanceof X509Certificate)) return false;
        X509Certificate x = (X509Certificate) c;
        return !x.getSubjectX500Principal().equals(x.getIssuerX500Principal());
    }

    private static boolean looksPem(byte[] d) {
        String s = new String(d, 0, Math.min(d.length, 64), StandardCharsets.US_ASCII);
        return s.contains("-----BEGIN");
    }

    private static PrivateKey parseKey(byte[] data) throws Exception {
        byte[] der = data;
        if (looksPem(data)) {
            String s = new String(data, StandardCharsets.US_ASCII);
            if (s.contains("ENCRYPTED")) throw new Exception("encrypted key");
            if (s.contains("BEGIN RSA PRIVATE KEY")) throw new Exception("PKCS#1 key not supported");
            int a = s.indexOf("PRIVATE KEY-----");
            if (a < 0) throw new Exception("no key");
            int start = a + "PRIVATE KEY-----".length();
            int e = s.indexOf("-----END", start);
            if (e < 0) throw new Exception("no key");
            der = Base64.decode(s.substring(start, e).replaceAll("\\s", ""), Base64.DEFAULT);
        }
        PKCS8EncodedKeySpec spec = new PKCS8EncodedKeySpec(der);
        try { return KeyFactory.getInstance("RSA").generatePrivate(spec); }
        catch (Exception e) { return KeyFactory.getInstance("EC").generatePrivate(spec); }
    }

    private static void save(Context c, byte[] cert, byte[] key) throws Exception {
        try (FileOutputStream o = new FileOutputStream(certFile(c))) { o.write(cert); }
        try (FileOutputStream o = new FileOutputStream(keyFile(c))) { o.write(key); }
    }

    private static byte[] readAll(InputStream is) throws Exception {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = is.read(buf)) > 0) b.write(buf, 0, n);
        return b.toByteArray();
    }
}
