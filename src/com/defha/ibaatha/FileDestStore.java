package com.defha.ibaatha;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HashMap;
import java.util.Map;

/**
 * File-system destination store (host tests + Android API <= 28 direct path).
 * Received bytes live in a visible "<name>.<hash8>.part" file inside the
 * type folder until SHA-256 verifies, then it is renamed to the final name.
 * The hash encodes sender+relPath+size so resume works across restarts.
 */
public class FileDestStore implements Model.DestStore {
    protected final File baseDir;
    protected final Map<String, String> folderNames; // key -> localized folder

    public FileDestStore(File baseDir, Map<String, String> folderNames) {
        this.baseDir = baseDir;
        this.folderNames = folderNames;
    }

    public static Map<String, String> folders(boolean arabic) {
        Map<String, String> m = new HashMap<>();
        if (arabic) {
            m.put("video", "فيديوهات"); m.put("image", "صور"); m.put("audio", "صوت");
            m.put("app", "تطبيقات"); m.put("file", "ملفات");
        } else {
            m.put("video", "Videos"); m.put("image", "Images"); m.put("audio", "Audio");
            m.put("app", "Apps"); m.put("file", "Files");
        }
        return m;
    }

    public static String partHash(String senderDeviceId, String relPath, long size) {
        String h = Crypto.sha256Hex((senderDeviceId + "|" + relPath + "|" + size)
                .getBytes(StandardCharsets.UTF_8));
        return h.substring(0, 8);
    }

    public static String partName(String finalName, String senderDeviceId, String relPath, long size) {
        return finalName + "." + partHash(senderDeviceId, relPath, size) + ".part";
    }

    protected File dirFor(Model.OfferFile f) {
        String key = Model.typeFolderKey(f.kind, f.mime);
        String folder = folderNames.containsKey(key) ? folderNames.get(key) : folderNames.get("file");
        File dir = new File(baseDir, folder);
        // preserve sub-structure below the type folder (folder sends / app splits)
        String rel = Model.sanitizeRelPath(f.relPath);
        int slash = rel.lastIndexOf('/');
        if (slash > 0) dir = new File(dir, rel.substring(0, slash));
        return dir;
    }

    protected File finalFile(Model.OfferFile f) {
        return new File(dirFor(f), Model.sanitizeName(f.name));
    }

    protected File partFile(Model.OfferFile f, String senderDeviceId) {
        return new File(dirFor(f),
                partName(Model.sanitizeName(f.name), senderDeviceId, f.relPath, f.size));
    }

    @Override
    public Model.FilePlan plan(Model.OfferFile f, String senderDeviceId, int conflictPolicy)
            throws IOException {
        File fin = finalFile(f);
        if (fin.isFile() && fin.length() == f.size) {
            boolean same = false;
            if (f.quickHash != null) {
                byte[] local = Protocol.quickHash(fin);
                same = local != null && MessageDigest.isEqual(local, f.quickHash);
            } else if (f.size == 0) {
                same = true;
            }
            if (same) return new Model.FilePlan(Model.ACTION_SKIP_DONE, f.size);
            if (conflictPolicy == Model.CONFLICT_SKIP) {
                return new Model.FilePlan(Model.ACTION_SKIP_POLICY, 0);
            }
        } else if (fin.isFile() && conflictPolicy == Model.CONFLICT_SKIP) {
            return new Model.FilePlan(Model.ACTION_SKIP_POLICY, 0);
        }
        File part = partFile(f, senderDeviceId);
        long offset = part.isFile() ? Math.min(part.length(), f.size) : 0;
        if (part.isFile() && part.length() > f.size) {
            // stale oversized part cannot be trusted; restart this file only
            truncateFile(part);
            offset = 0;
        }
        return new Model.FilePlan(Model.ACTION_SEND, offset);
    }

    @Override
    public Model.PartHandle openPart(final Model.OfferFile f, final String senderDeviceId,
                                     final int conflictPolicy) throws IOException {
        final File dir = dirFor(f);
        if (!dir.exists() && !dir.mkdirs()) throw new IOException("cannot create " + dir);
        final File part = partFile(f, senderDeviceId);
        if (!part.exists()) {
            if (!part.createNewFile()) throw new IOException("cannot create " + part);
        }
        final long existing = Math.min(part.length(), f.size);
        final FileOutputStream fos = new FileOutputStream(part, true);
        return new Model.PartHandle() {
            boolean closed = false;
            public long existingOffset() { return existing; }
            public void write(byte[] buf, int off, int len) throws IOException {
                fos.write(buf, off, len);
            }
            public void hashPrefix(MessageDigest digest) throws IOException {
                fos.flush();
                FileInputStream fis = new FileInputStream(part);
                try {
                    byte[] buf = new byte[64 * 1024];
                    long remaining = existing;
                    int n;
                    while (remaining > 0 && (n = fis.read(buf, 0,
                            (int) Math.min(buf.length, remaining))) > 0) {
                        digest.update(buf, 0, n);
                        remaining -= n;
                    }
                } finally { fis.close(); }
            }
            public String commit() throws IOException {
                fos.flush();
                fos.close();
                closed = true;
                File target = finalFile(f);
                if (target.exists()) {
                    if (conflictPolicy == Model.CONFLICT_REPLACE) {
                        if (!target.delete()) throw new IOException("cannot replace " + target);
                    } else {
                        target = uniqueName(target);
                    }
                }
                if (!part.renameTo(target)) {
                    copyFile(part, target);
                    if (!part.delete()) { /* leave part; final exists */ }
                }
                if (f.mtime > 0) target.setLastModified(f.mtime);
                return target.getAbsolutePath();
            }
            public void truncate() throws IOException {
                fos.flush();
                truncateFile(part);
            }
            public void close() {
                if (!closed) {
                    try { fos.flush(); fos.close(); } catch (Exception ignored) {}
                    closed = true;
                }
            }
        };
    }

    static File uniqueName(File target) {
        String name = target.getName();
        int dot = name.lastIndexOf('.');
        String stem = dot > 0 ? name.substring(0, dot) : name;
        String ext = dot > 0 ? name.substring(dot) : "";
        for (int i = 1; i < 10000; i++) {
            File cand = new File(target.getParentFile(), stem + " (" + i + ")" + ext);
            if (!cand.exists()) return cand;
        }
        return new File(target.getParentFile(), stem + " (" + System.currentTimeMillis() + ")" + ext);
    }

    static void truncateFile(File f) throws IOException {
        RandomAccessFile raf = new RandomAccessFile(f, "rw");
        try { raf.setLength(0); } finally { raf.close(); }
    }

    static void copyFile(File src, File dst) throws IOException {
        FileInputStream in = new FileInputStream(src);
        FileOutputStream out = new FileOutputStream(dst);
        try {
            byte[] buf = new byte[128 * 1024];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            out.flush();
        } finally { in.close(); out.close(); }
    }

    @Override
    public long freeSpace() {
        try {
            if (!baseDir.exists()) baseDir.mkdirs();
            return baseDir.getUsableSpace();
        } catch (Exception e) { return 0; }
    }

    @Override
    public String displayBasePath() { return baseDir.getAbsolutePath(); }
}
