package com.defha.ibaatha;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.os.ParcelFileDescriptor;
import android.os.StatFs;
import android.provider.MediaStore;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.channels.FileChannel;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Destination store for Android 10+ (API 29+): files land in
 * Download/ابعتها/<type folder>/ via MediaStore, .part files are visible
 * there during transfer and renamed in place after SHA-256 verifies.
 */
public class MediaDestStore implements Model.DestStore {
    private final Context ctx;
    private final Map<String, String> folderNames;
    private final Map<String, String> uriByPath = new HashMap<>();

    public MediaDestStore(Context ctx, boolean arabic) {
        this.ctx = ctx.getApplicationContext();
        this.folderNames = FileDestStore.folders(arabic);
    }

    public String uriForPath(String path) { return uriByPath.get(path); }
    public void uriByPathPut(String path, String uri) { uriByPath.put(path, uri); }

    private String relDir(Model.OfferFile f) {
        String key = Model.typeFolderKey(f.kind, f.mime);
        String folder = folderNames.containsKey(key) ? folderNames.get(key) : folderNames.get("file");
        StringBuilder sb = new StringBuilder();
        sb.append(Environment.DIRECTORY_DOWNLOADS).append("/ابعتها/").append(folder);
        String rel = Model.sanitizeRelPath(f.relPath);
        int slash = rel.lastIndexOf('/');
        if (slash > 0) sb.append('/').append(rel.substring(0, slash));
        return sb.toString();
    }

    private static final class Found {
        Uri uri; long size;
    }

    private Found find(String relDir, String displayName) {
        ContentResolver cr = ctx.getContentResolver();
        Uri collection = MediaStore.Downloads.EXTERNAL_CONTENT_URI;
        String[] proj = {MediaStore.MediaColumns._ID, MediaStore.MediaColumns.SIZE};
        String sel = MediaStore.MediaColumns.RELATIVE_PATH + "=? AND "
                + MediaStore.MediaColumns.DISPLAY_NAME + "=?";
        // RELATIVE_PATH is stored with a trailing slash on most devices
        for (String candidate : new String[]{relDir + "/", relDir}) {
            Cursor c = null;
            try {
                c = cr.query(collection, proj, sel, new String[]{candidate, displayName}, null);
                if (c != null && c.moveToFirst()) {
                    Found f = new Found();
                    long id = c.getLong(0);
                    f.uri = Uri.withAppendedPath(collection, String.valueOf(id));
                    f.size = c.isNull(1) ? 0 : c.getLong(1);
                    return f;
                }
            } catch (Exception ignored) {
            } finally {
                if (c != null) c.close();
            }
        }
        return null;
    }

    private byte[] quickHashOf(Uri uri, long size) {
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

    @Override
    public Model.FilePlan plan(Model.OfferFile f, String senderDeviceId, int conflictPolicy) {
        String dir = relDir(f);
        String finalName = Model.sanitizeName(f.name);
        Found fin = find(dir, finalName);
        if (fin != null && fin.size == f.size) {
            boolean same = false;
            if (f.quickHash != null) {
                byte[] local = quickHashOf(fin.uri, f.size);
                same = local != null && MessageDigest.isEqual(local, f.quickHash);
            } else if (f.size == 0) same = true;
            if (same) {
                uriByPath.put(dir + "/" + finalName, fin.uri.toString());
                return new Model.FilePlan(Model.ACTION_SKIP_DONE, f.size);
            }
            if (conflictPolicy == Model.CONFLICT_SKIP) {
                return new Model.FilePlan(Model.ACTION_SKIP_POLICY, 0);
            }
        } else if (fin != null && conflictPolicy == Model.CONFLICT_SKIP) {
            return new Model.FilePlan(Model.ACTION_SKIP_POLICY, 0);
        }
        String partName = FileDestStore.partName(finalName, senderDeviceId, f.relPath, f.size);
        Found part = find(dir, partName);
        long offset = 0;
        if (part != null) {
            if (part.size > f.size) {
                truncateUri(part.uri);
                offset = 0;
            } else {
                offset = part.size;
            }
        }
        return new Model.FilePlan(Model.ACTION_SEND, offset);
    }

    private void truncateUri(Uri uri) {
        try {
            OutputStream os = ctx.getContentResolver().openOutputStream(uri, "wt");
            if (os != null) os.close();
        } catch (Exception ignored) {}
    }

    @Override
    public Model.PartHandle openPart(final Model.OfferFile f, final String senderDeviceId,
                                     final int conflictPolicy) throws IOException {
        final String dir = relDir(f);
        final String finalName = Model.sanitizeName(f.name);
        final String partName = FileDestStore.partName(finalName, senderDeviceId, f.relPath, f.size);
        Found found = find(dir, partName);
        final Uri uri;
        final long existing;
        ContentResolver cr = ctx.getContentResolver();
        if (found != null) {
            uri = found.uri;
            existing = Math.min(found.size, f.size);
        } else {
            ContentValues v = new ContentValues();
            v.put(MediaStore.MediaColumns.DISPLAY_NAME, partName);
            v.put(MediaStore.MediaColumns.MIME_TYPE, "application/octet-stream");
            v.put(MediaStore.MediaColumns.RELATIVE_PATH, dir);
            v.put(MediaStore.MediaColumns.IS_PENDING, 0);
            Uri inserted = cr.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v);
            if (inserted == null) throw new IOException("MediaStore insert failed for " + partName);
            uri = inserted;
            existing = 0;
        }
        Store.putPartMeta(FileDestStore.partHash(senderDeviceId, f.relPath, f.size),
                f.name, f.size, "");
        final OutputStream[] outRef = new OutputStream[1];
        outRef[0] = cr.openOutputStream(uri, "wa");
        if (outRef[0] == null) throw new IOException("cannot open .part for append");
        return new Model.PartHandle() {
            boolean closed = false;
            public long existingOffset() { return existing; }
            public void write(byte[] buf, int off, int len) throws IOException {
                outRef[0].write(buf, off, len);
            }
            public void hashPrefix(MessageDigest digest) throws IOException {
                outRef[0].flush();
                InputStream is = ctx.getContentResolver().openInputStream(uri);
                if (is == null) throw new IOException("cannot read .part prefix");
                try {
                    byte[] buf = new byte[64 * 1024];
                    long remaining = existing;
                    int n;
                    while (remaining > 0 && (n = is.read(buf, 0,
                            (int) Math.min(buf.length, remaining))) > 0) {
                        digest.update(buf, 0, n);
                        remaining -= n;
                    }
                } finally { is.close(); }
            }
            public String commit() throws IOException {
                outRef[0].flush();
                outRef[0].close();
                closed = true;
                String targetName = finalName;
                Found clash = find(dir, targetName);
                if (clash != null && !clash.uri.equals(uri)) {
                    if (conflictPolicy == Model.CONFLICT_REPLACE) {
                        try { ctx.getContentResolver().delete(clash.uri, null, null); }
                        catch (Exception ignored) {}
                    } else {
                        targetName = uniqueDisplayName(dir, targetName);
                    }
                }
                ContentValues v = new ContentValues();
                v.put(MediaStore.MediaColumns.DISPLAY_NAME, targetName);
                v.put(MediaStore.MediaColumns.MIME_TYPE,
                        f.mime == null ? "application/octet-stream" : f.mime);
                v.put(MediaStore.MediaColumns.IS_PENDING, 0);
                int updated = ctx.getContentResolver().update(uri, v, null, null);
                if (updated <= 0) throw new IOException("rename .part failed");
                String path = dir + "/" + targetName;
                uriByPath.put(path, uri.toString());
                Store.removePartMeta(FileDestStore.partHash(senderDeviceId, f.relPath, f.size));
                return path;
            }
            public void truncate() throws IOException {
                outRef[0].flush();
                outRef[0].close();
                truncateUri(uri);
                outRef[0] = ctx.getContentResolver().openOutputStream(uri, "wa");
                if (outRef[0] == null) throw new IOException("cannot reopen .part");
            }
            public void close() {
                if (!closed) {
                    try { outRef[0].flush(); outRef[0].close(); } catch (Exception ignored) {}
                    closed = true;
                }
            }
        };
    }

    private String uniqueDisplayName(String dir, String name) {
        int dot = name.lastIndexOf('.');
        String stem = dot > 0 ? name.substring(0, dot) : name;
        String ext = dot > 0 ? name.substring(dot) : "";
        for (int i = 1; i < 10000; i++) {
            String cand = stem + " (" + i + ")" + ext;
            if (find(dir, cand) == null) return cand;
        }
        return stem + " (" + System.currentTimeMillis() + ")" + ext;
    }

    @Override
    public long freeSpace() {
        try {
            StatFs fs = new StatFs(Environment.getExternalStorageDirectory().getPath());
            return fs.getAvailableBytes();
        } catch (Exception e) { return 0; }
    }

    @Override
    public String displayBasePath() { return "Download/ابعتها"; }

    // ---- incomplete listing ----
    public static final class PartInfo {
        public String displayName;
        public String relPath;
        public long size;
        public Uri uri;
        public String partKey;   // hash8 from filename
        public String cleanName; // name without .hash.part
    }

    public List<PartInfo> listParts() {
        List<PartInfo> out = new ArrayList<>();
        ContentResolver cr = ctx.getContentResolver();
        String[] proj = {MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DISPLAY_NAME,
                MediaStore.MediaColumns.RELATIVE_PATH, MediaStore.MediaColumns.SIZE};
        Cursor c = null;
        try {
            c = cr.query(MediaStore.Downloads.EXTERNAL_CONTENT_URI, proj,
                    MediaStore.MediaColumns.RELATIVE_PATH + " LIKE ? AND "
                            + MediaStore.MediaColumns.DISPLAY_NAME + " LIKE ?",
                    new String[]{Environment.DIRECTORY_DOWNLOADS + "/ابعتها/%", "%.part"}, null);
            if (c != null) {
                while (c.moveToNext()) {
                    PartInfo p = new PartInfo();
                    p.uri = Uri.withAppendedPath(MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                            String.valueOf(c.getLong(0)));
                    p.displayName = c.getString(1);
                    p.relPath = c.getString(2);
                    p.size = c.isNull(3) ? 0 : c.getLong(3);
                    parsePartName(p);
                    out.add(p);
                }
            }
        } catch (Exception ignored) {
        } finally { if (c != null) c.close(); }
        return out;
    }

    static void parsePartName(PartInfo p) {
        String n = p.displayName;
        p.cleanName = n;
        p.partKey = "";
        if (n != null && n.endsWith(".part")) {
            String stem = n.substring(0, n.length() - 5);
            int dot = stem.lastIndexOf('.');
            if (dot > 0 && stem.length() - dot == 9) {
                p.partKey = stem.substring(dot + 1);
                p.cleanName = stem.substring(0, dot);
            } else {
                p.cleanName = stem;
            }
        }
    }

    public boolean deletePart(PartInfo p) {
        try {
            int n = ctx.getContentResolver().delete(p.uri, null, null);
            if (n > 0 && !p.partKey.isEmpty()) Store.removePartMeta(p.partKey);
            return n > 0;
        } catch (Exception e) { return false; }
    }

    public static boolean supported() { return Build.VERSION.SDK_INT >= 29; }
}
