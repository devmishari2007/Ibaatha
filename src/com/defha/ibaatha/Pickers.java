package com.defha.ibaatha;

import android.app.PendingIntent;
import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageInstaller;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.net.Uri;
import android.os.Build;
import android.os.ParcelFileDescriptor;
import android.provider.ContactsContract;
import android.provider.MediaStore;
import android.provider.OpenableColumns;
import android.util.Size;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.channels.FileChannel;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;

/** Content sources: MediaStore, installed apps (+splits), contacts as VCF. */
public final class Pickers {
    private Pickers() {}

    public static final class Entry {
        public String name;
        public long size;
        public String mime;
        public int kind;
        public Uri uri;               // media / SAF
        public String detail = "";    // package name, duration, phone count...
        public List<String> apkPaths; // apps: base + splits
        public String packageName = "";
        public long contactId = -1;
    }

    // ---------- media ----------
    public static List<Entry> media(Context ctx, int kind) {
        List<Entry> out = new ArrayList<>();
        Uri collection;
        String[] proj;
        if (kind == Model.KIND_IMAGE) {
            collection = MediaStore.Images.Media.EXTERNAL_CONTENT_URI;
            proj = new String[]{MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DISPLAY_NAME,
                    MediaStore.MediaColumns.SIZE, MediaStore.MediaColumns.MIME_TYPE};
        } else if (kind == Model.KIND_VIDEO) {
            collection = MediaStore.Video.Media.EXTERNAL_CONTENT_URI;
            proj = new String[]{MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DISPLAY_NAME,
                    MediaStore.MediaColumns.SIZE, MediaStore.MediaColumns.MIME_TYPE};
        } else {
            collection = MediaStore.Audio.Media.EXTERNAL_CONTENT_URI;
            proj = new String[]{MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DISPLAY_NAME,
                    MediaStore.MediaColumns.SIZE, MediaStore.MediaColumns.MIME_TYPE};
        }
        Cursor c = null;
        try {
            c = ctx.getContentResolver().query(collection, proj, null, null,
                    MediaStore.MediaColumns.DATE_MODIFIED + " DESC");
            if (c != null) {
                while (c.moveToNext() && out.size() < 2000) {
                    Entry e = new Entry();
                    long id = c.getLong(0);
                    e.uri = Uri.withAppendedPath(collection, String.valueOf(id));
                    e.name = c.getString(1);
                    e.size = c.isNull(2) ? 0 : c.getLong(2);
                    e.mime = c.getString(3);
                    e.kind = kind;
                    if (e.name != null) out.add(e);
                }
            }
        } catch (Exception ignored) {
        } finally { if (c != null) c.close(); }
        return out;
    }

    public static Bitmap thumbnail(Context ctx, Entry e) {
        try {
            if (Build.VERSION.SDK_INT >= 29 && e.uri != null) {
                return ctx.getContentResolver().loadThumbnail(e.uri, new Size(160, 160), null);
            }
        } catch (Exception ignored) {}
        return null;
    }

    // ---------- apps ----------
    public static List<Entry> apps(Context ctx, boolean includeSystem) {
        List<Entry> out = new ArrayList<>();
        PackageManager pm = ctx.getPackageManager();
        List<PackageInfo> pkgs;
        try {
            pkgs = pm.getInstalledPackages(0);
        } catch (Exception e) { return out; }
        for (PackageInfo pi : pkgs) {
            ApplicationInfo ai = pi.applicationInfo;
            if (ai == null) continue;
            boolean system = (ai.flags & ApplicationInfo.FLAG_SYSTEM) != 0;
            if (system && !includeSystem) continue;
            if (ai.sourceDir == null) continue;
            Entry e = new Entry();
            e.name = String.valueOf(ai.loadLabel(pm));
            e.packageName = pi.packageName;
            e.kind = Model.KIND_APP;
            e.mime = "application/vnd.android.package-archive";
            e.apkPaths = new ArrayList<>();
            e.apkPaths.add(ai.sourceDir);
            if (ai.splitSourceDirs != null) {
                for (String s : ai.splitSourceDirs) e.apkPaths.add(s);
            }
            long total = 0;
            for (String p : e.apkPaths) total += new File(p).length();
            e.size = total;
            e.detail = pi.packageName + (e.apkPaths.size() > 1
                    ? " • " + e.apkPaths.size() + (I18n.arabic ? " أجزاء" : " parts") : "");
            out.add(e);
        }
        Collections.sort(out, new Comparator<Entry>() {
            public int compare(Entry a, Entry b) { return a.name.compareToIgnoreCase(b.name); }
        });
        return out;
    }

    /** Expand an app entry into send items: base.apk + splits under a folder. */
    public static List<Model.SendItem> appItems(final Entry e) {
        List<Model.SendItem> items = new ArrayList<>();
        String folder = Model.sanitizeName(e.name) + " (" + e.packageName + ")";
        for (int i = 0; i < e.apkPaths.size(); i++) {
            final File apk = new File(e.apkPaths.get(i));
            String fileName = i == 0 ? "base.apk" : apk.getName();
            Model.SendItem it = new Model.SendItem(fileName, apk.length(), new Model.Source() {
                public InputStream open() throws IOException { return new FileInputStream(apk); }
            });
            it.relPath = folder + "/" + fileName;
            it.mime = "application/vnd.android.package-archive";
            it.kind = Model.KIND_APP;
            it.groupId = e.packageName;
            it.quickHash = Protocol.quickHash(apk);
            items.add(it);
        }
        return items;
    }

    // ---------- contacts ----------
    public static List<Entry> contacts(Context ctx) {
        List<Entry> out = new ArrayList<>();
        Cursor c = null;
        try {
            c = ctx.getContentResolver().query(
                    ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                    new String[]{ContactsContract.CommonDataKinds.Phone.CONTACT_ID,
                            ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
                            ContactsContract.CommonDataKinds.Phone.NUMBER},
                    null, null, ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME + " ASC");
            java.util.Map<Long, Entry> byId = new java.util.LinkedHashMap<>();
            if (c != null) {
                while (c.moveToNext()) {
                    long id = c.getLong(0);
                    String name = c.getString(1);
                    String number = c.getString(2);
                    Entry e = byId.get(id);
                    if (e == null) {
                        e = new Entry();
                        e.contactId = id;
                        e.name = name == null ? "?" : name;
                        e.kind = Model.KIND_CONTACT;
                        e.mime = "text/x-vcard";
                        e.detail = number == null ? "" : number;
                        byId.put(id, e);
                    } else if (number != null && !e.detail.contains(number)) {
                        e.detail += " • " + number;
                    }
                }
            }
            out.addAll(byId.values());
        } catch (Exception ignored) {
        } finally { if (c != null) c.close(); }
        return out;
    }

    /** Build one VCF containing all selected contacts (phones + emails). */
    public static byte[] buildVcf(Context ctx, List<Entry> selected) {
        StringBuilder sb = new StringBuilder();
        ContentResolver cr = ctx.getContentResolver();
        for (Entry e : selected) {
            sb.append("BEGIN:VCARD\r\nVERSION:3.0\r\n");
            sb.append("FN:").append(vcfEscape(e.name)).append("\r\n");
            Cursor c = null;
            try {
                c = cr.query(ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                        new String[]{ContactsContract.CommonDataKinds.Phone.NUMBER},
                        ContactsContract.CommonDataKinds.Phone.CONTACT_ID + "=?",
                        new String[]{String.valueOf(e.contactId)}, null);
                if (c != null) while (c.moveToNext()) {
                    String num = c.getString(0);
                    if (num != null) sb.append("TEL;TYPE=CELL:").append(vcfEscape(num)).append("\r\n");
                }
            } catch (Exception ignored) {
            } finally { if (c != null) c.close(); }
            c = null;
            try {
                c = cr.query(ContactsContract.CommonDataKinds.Email.CONTENT_URI,
                        new String[]{ContactsContract.CommonDataKinds.Email.ADDRESS},
                        ContactsContract.CommonDataKinds.Email.CONTACT_ID + "=?",
                        new String[]{String.valueOf(e.contactId)}, null);
                if (c != null) while (c.moveToNext()) {
                    String mail = c.getString(0);
                    if (mail != null) sb.append("EMAIL:").append(vcfEscape(mail)).append("\r\n");
                }
            } catch (Exception ignored) {
            } finally { if (c != null) c.close(); }
            sb.append("END:VCARD\r\n");
        }
        try { return sb.toString().getBytes("UTF-8"); }
        catch (Exception ex) { return new byte[0]; }
    }

    private static String vcfEscape(String s) {
        return s == null ? "" : s.replace("\\", "\\\\").replace("\n", "\\n")
                .replace(",", "\\,").replace(";", "\\;");
    }

    // ---------- uri helpers ----------
    public static String uriName(Context ctx, Uri uri) {
        Cursor c = null;
        try {
            c = ctx.getContentResolver().query(uri,
                    new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null);
            if (c != null && c.moveToFirst()) {
                String n = c.getString(0);
                if (n != null) return n;
            }
        } catch (Exception ignored) {
        } finally { if (c != null) c.close(); }
        String last = uri.getLastPathSegment();
        return last == null ? "file" : last;
    }

    public static long uriSize(Context ctx, Uri uri) {
        Cursor c = null;
        try {
            c = ctx.getContentResolver().query(uri,
                    new String[]{OpenableColumns.SIZE}, null, null, null);
            if (c != null && c.moveToFirst() && !c.isNull(0)) return c.getLong(0);
        } catch (Exception ignored) {
        } finally { if (c != null) c.close(); }
        try {
            ParcelFileDescriptor pfd = ctx.getContentResolver().openFileDescriptor(uri, "r");
            if (pfd != null) {
                long size = pfd.getStatSize();
                pfd.close();
                return size;
            }
        } catch (Exception ignored) {}
        return 0;
    }

    public static byte[] uriQuickHash(Context ctx, Uri uri, long size) {
        try {
            ParcelFileDescriptor pfd = ctx.getContentResolver().openFileDescriptor(uri, "r");
            if (pfd == null) return null;
            try {
                FileInputStream fis = new FileInputStream(pfd.getFileDescriptor());
                FileChannel ch = fis.getChannel();
                MessageDigest md = MessageDigest.getInstance("SHA-256");
                byte[] buf = new byte[64 * 1024];
                int n = fis.read(buf);
                if (n > 0) md.update(buf, 0, n);
                if (size > buf.length) {
                    ch.position(size - buf.length);
                    n = fis.read(buf);
                    if (n > 0) md.update(buf, 0, n);
                }
                md.update(java.nio.ByteBuffer.allocate(8).putLong(size).array());
                return md.digest();
            } finally { pfd.close(); }
        } catch (Exception e) { return null; }
    }

    public static Model.SendItem uriItem(final Context ctx, final Uri uri, String relPath, int kind) {
        String name = uriName(ctx, uri);
        long size = uriSize(ctx, uri);
        String mime = ctx.getContentResolver().getType(uri);
        Model.SendItem it = new Model.SendItem(name, size, new Model.Source() {
            public InputStream open() throws IOException {
                InputStream is = ctx.getContentResolver().openInputStream(uri);
                if (is == null) throw new IOException("cannot open " + uri);
                return is;
            }
        });
        it.relPath = relPath == null ? name : relPath;
        it.mime = mime == null ? "application/octet-stream" : mime;
        it.kind = kind;
        it.sourceUri = uri.toString();
        it.quickHash = uriQuickHash(ctx, uri, size);
        return it;
    }

    public static int kindForMime(String mime) {
        if (mime == null) return Model.KIND_FILE;
        if (mime.startsWith("image/")) return Model.KIND_IMAGE;
        if (mime.startsWith("video/")) return Model.KIND_VIDEO;
        if (mime.startsWith("audio/")) return Model.KIND_AUDIO;
        if (mime.equals("application/vnd.android.package-archive")) return Model.KIND_APP;
        if (mime.startsWith("text/") || mime.contains("pdf") || mime.contains("document")
                || mime.contains("sheet") || mime.contains("presentation")) return Model.KIND_DOC;
        return Model.KIND_FILE;
    }

    // ---------- install received APK(s) ----------
    /** Installs base+splits via PackageInstaller session. Returns error or null. */
    public static String installApks(Context ctx, List<Uri> apkUris) {
        try {
            PackageInstaller installer = ctx.getPackageManager().getPackageInstaller();
            PackageInstaller.SessionParams params = new PackageInstaller.SessionParams(
                    PackageInstaller.SessionParams.MODE_FULL_INSTALL);
            int sessionId = installer.createSession(params);
            PackageInstaller.Session session = installer.openSession(sessionId);
            try {
                for (int i = 0; i < apkUris.size(); i++) {
                    Uri uri = apkUris.get(i);
                    long size = uriSize(ctx, uri);
                    OutputStream os = session.openWrite("apk" + i + ".apk", 0, size);
                    InputStream is = ctx.getContentResolver().openInputStream(uri);
                    if (is == null) throw new IOException("cannot read apk");
                    try {
                        byte[] buf = new byte[128 * 1024];
                        int n;
                        while ((n = is.read(buf)) > 0) os.write(buf, 0, n);
                        session.fsync(os);
                    } finally { is.close(); os.close(); }
                }
                Intent intent = new Intent(ctx, InstallResultReceiver.class);
                intent.setAction("com.defha.ibaatha.INSTALL_RESULT");
                int flags = PendingIntent.FLAG_UPDATE_CURRENT;
                if (Build.VERSION.SDK_INT >= 31) flags |= PendingIntent.FLAG_MUTABLE;
                PendingIntent pi = PendingIntent.getBroadcast(ctx, sessionId, intent, flags);
                session.commit(pi.getIntentSender());
            } finally {
                session.close();
            }
            return null;
        } catch (Exception e) {
            return String.valueOf(e);
        }
    }
}
