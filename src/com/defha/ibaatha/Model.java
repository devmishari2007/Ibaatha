package com.defha.ibaatha;

import java.io.IOException;
import java.io.InputStream;
import java.util.List;

/** Pure-Java model shared by the Android app and host tests. No Android imports. */
public final class Model {
    private Model() {}

    public static final int KIND_FILE = 0;
    public static final int KIND_IMAGE = 1;
    public static final int KIND_VIDEO = 2;
    public static final int KIND_AUDIO = 3;
    public static final int KIND_APP = 4;
    public static final int KIND_CONTACT = 5;
    public static final int KIND_TEXT = 6;
    public static final int KIND_DOC = 7;

    public static final int CONFLICT_KEEP_BOTH = 0;
    public static final int CONFLICT_REPLACE = 1;
    public static final int CONFLICT_SKIP = 2;

    public interface Source {
        InputStream open() throws IOException;
    }

    /** One item the sender wants to send. relPath preserves folder structure. */
    public static final class SendItem {
        public String name;
        public String relPath;
        public long size;
        public String mime = "application/octet-stream";
        public int kind = KIND_FILE;
        public String groupId = "";       // e.g. app package name for APK+splits
        public long mtime = 0;
        public byte[] quickHash;          // optional fingerprint, may be null
        public Source source;
        public String sourceUri = "";     // persisted for history resend (Android layer)
        public SendItem(String name, long size, Source source) {
            this.name = name; this.relPath = name; this.size = size; this.source = source;
        }
    }

    /** One file as described in an OFFER (receiver side view). */
    public static final class OfferFile {
        public int index;
        public String name;
        public String relPath;
        public long size;
        public String mime = "application/octet-stream";
        public int kind = KIND_FILE;
        public String groupId = "";
        public long mtime = 0;
        public byte[] quickHash;
    }

    public static final class Offer {
        public String batchId;
        public String senderDeviceId;
        public String senderName;
        public List<OfferFile> files;
        public long totalSize;
    }

    public static final int ACTION_SEND = 0;
    public static final int ACTION_SKIP_DONE = 1;    // already complete at receiver
    public static final int ACTION_SKIP_POLICY = 2;  // conflict policy = skip

    public static final class FilePlan {
        public int action = ACTION_SEND;
        public long offset = 0;           // bytes already at receiver (.part length)
        public FilePlan() {}
        public FilePlan(int action, long offset) { this.action = action; this.offset = offset; }
    }

    /** Destination storage abstraction: file-system or MediaStore implementation. */
    public interface DestStore {
        /** Decide what to do with an offered file (resume offset / skip). */
        FilePlan plan(OfferFile f, String senderDeviceId, int conflictPolicy) throws IOException;
        /** Open (creating if needed) the .part sink for a file being received. */
        PartHandle openPart(OfferFile f, String senderDeviceId, int conflictPolicy) throws IOException;
        long freeSpace();
        /** Human readable base path shown to the user. */
        String displayBasePath();
    }

    public interface PartHandle {
        long existingOffset();
        void write(byte[] buf, int off, int len) throws IOException;
        /** Feed the already-received prefix into digest (for final SHA-256). */
        void hashPrefix(java.security.MessageDigest digest) throws IOException;
        /** Rename .part to its final name. Returns display path of final file. */
        String commit() throws IOException;
        /** Drop all received bytes (only after SHA mismatch proves prefix is wrong). */
        void truncate() throws IOException;
        void close();
    }

    public interface Listener {
        void onState(String state, String detail);
        void onOffer(Offer offer);                       // receiver: approval requested via callback below
        void onFileProgress(int index, long done, long total);
        void onOverall(long done, long total, long bytesPerSec, long etaSec);
        void onFileDone(int index, boolean ok, String detail);
        void onFinished(boolean ok, String detail);
        void onPeer(String deviceId, String name, boolean encrypted);
    }

    public static Listener noopListener() {
        return new Listener() {
            public void onState(String s, String d) {}
            public void onOffer(Offer o) {}
            public void onFileProgress(int i, long d, long t) {}
            public void onOverall(long d, long t, long b, long e) {}
            public void onFileDone(int i, boolean ok, String d) {}
            public void onFinished(boolean ok, String d) {}
            public void onPeer(String id, String n, boolean enc) {}
        };
    }

    public static String sanitizeRelPath(String rel) {
        if (rel == null) return "file";
        String[] parts = rel.replace('\\', '/').split("/");
        StringBuilder sb = new StringBuilder();
        for (String p : parts) {
            String s = sanitizeName(p);
            if (s.isEmpty() || s.equals(".") || s.equals("..")) continue;
            if (sb.length() > 0) sb.append('/');
            sb.append(s);
        }
        return sb.length() == 0 ? "file" : sb.toString();
    }

    public static String sanitizeName(String name) {
        if (name == null) return "";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < name.length(); i++) {
            char c = name.charAt(i);
            if (c < 0x20 || c == '/' || c == '\\' || c == ':' || c == '*' || c == '?'
                    || c == '"' || c == '<' || c == '>' || c == '|') sb.append('_');
            else sb.append(c);
        }
        String s = sb.toString().trim();
        while (s.startsWith(".")) s = s.substring(1);
        if (s.length() > 180) {
            int dot = s.lastIndexOf('.');
            if (dot > 0 && s.length() - dot <= 12) s = s.substring(0, 180 - (s.length() - dot)) + s.substring(dot);
            else s = s.substring(0, 180);
        }
        return s;
    }

    public static String typeFolderKey(int kind, String mime) {
        if (kind == KIND_VIDEO || (mime != null && mime.startsWith("video/"))) return "video";
        if (kind == KIND_IMAGE || (mime != null && mime.startsWith("image/"))) return "image";
        if (kind == KIND_AUDIO || (mime != null && mime.startsWith("audio/"))) return "audio";
        if (kind == KIND_APP || "application/vnd.android.package-archive".equals(mime)) return "app";
        return "file";
    }

    public static String humanSize(long bytes) {
        if (bytes < 1024) return bytes + " B";
        String[] u = {"KB", "MB", "GB", "TB"};
        double v = bytes;
        int i = -1;
        while (v >= 1024 && i < u.length - 1) { v /= 1024; i++; }
        return String.format(java.util.Locale.US, v >= 100 ? "%.0f %s" : "%.1f %s", v, u[i]);
    }
}
