package com.defha.ibaatha;

import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.*;
import java.util.concurrent.*;

/** Host tests for protocol + HTTP share. Run: tests/run-tests.sh */
public class TestMain {
    static int checks = 0;
    static void check(boolean cond, String name) {
        checks++;
        if (!cond) throw new AssertionError("FAIL: " + name);
        System.out.println("  ok " + checks + " - " + name);
    }

    static byte[] randomBytes(int n, long seed) {
        byte[] b = new byte[n];
        new Random(seed).nextBytes(b);
        return b;
    }

    static Model.SendItem item(String name, String rel, byte[] data, int kind) {
        Model.SendItem it = new Model.SendItem(name, data.length, new Model.Source() {
            public InputStream open() { return new ByteArrayInputStream(data); }
        });
        it.relPath = rel;
        it.kind = kind;
        it.mime = kind == Model.KIND_VIDEO ? "video/mp4" : "application/octet-stream";
        // quick hash like a real file
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            md.update(data, 0, Math.min(data.length, 65536));
            if (data.length > 65536) md.update(data, data.length - 65536, 65536);
            md.update(java.nio.ByteBuffer.allocate(8).putLong(data.length).array());
            it.quickHash = md.digest();
        } catch (Exception e) { throw new RuntimeException(e); }
        return it;
    }

    static Protocol.Approver approver(final String code, final boolean accept) {
        return new Protocol.Approver() {
            public boolean approve(Model.Offer o, long free) { return accept; }
            public boolean isTrusted(String id) { return false; }
            public int conflictPolicy() { return Model.CONFLICT_KEEP_BOTH; }
            public String expectedCode() { return code; }
            public boolean wantCrypto() { return true; }
        };
    }

    /** Runs one sender+receiver pair over loopback TCP. Returns sender error or null. */
    static Throwable transfer(List<Model.SendItem> items, FileDestStore store,
                              String senderCode, String receiverCode, boolean accept,
                              final List<String> events) throws Exception {
        final ServerSocket ss = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"));
        final Throwable[] recvErr = new Throwable[1];
        Thread rt = new Thread(new Runnable() {
            public void run() {
                try {
                    Socket s = ss.accept();
                    Model.Listener l = new Model.Listener() {
                        public void onState(String st, String d) { events.add("recv:" + st); }
                        public void onOffer(Model.Offer o) { events.add("recv:offer:" + o.files.size()); }
                        public void onFileProgress(int i, long d, long t) {}
                        public void onOverall(long d, long t, long b, long e) {}
                        public void onFileDone(int i, boolean ok, String d) { events.add("recv:done:" + i + ":" + ok + ":" + d); }
                        public void onFinished(boolean ok, String d) { events.add("recv:finished:" + ok); }
                        public void onPeer(String id, String n, boolean enc) { events.add("recv:peer:enc=" + enc); }
                    };
                    new Protocol.Receiver("recv-device", "هاتف الاستقبال", store,
                            approver(receiverCode, accept), l)
                            .run(s.getInputStream(), s.getOutputStream());
                    s.close();
                } catch (Throwable e) { recvErr[0] = e; }
            }
        });
        rt.start();
        Throwable sendErr = null;
        Socket sock = new Socket("127.0.0.1", ss.getLocalPort());
        try {
            Model.Listener l = new Model.Listener() {
                public void onState(String st, String d) { events.add("send:" + st); }
                public void onOffer(Model.Offer o) {}
                public void onFileProgress(int i, long d, long t) {}
                public void onOverall(long d, long t, long b, long e) {}
                public void onFileDone(int i, boolean ok, String d) { events.add("send:done:" + i + ":" + ok); }
                public void onFinished(boolean ok, String d) { events.add("send:finished:" + ok); }
                public void onPeer(String id, String n, boolean enc) { events.add("send:peer:enc=" + enc); }
            };
            new Protocol.Sender("send-device", "هاتف الإرسال", senderCode, true, l)
                    .run(sock.getInputStream(), sock.getOutputStream(), items);
        } catch (Throwable e) { sendErr = e; }
        sock.close();
        rt.join(10000);
        ss.close();
        if (sendErr != null || recvErr[0] != null) { System.out.println("sendErr="+sendErr+" recvErr="+recvErr[0]+" events="+events); if(recvErr[0]!=null) recvErr[0].printStackTrace(); if(sendErr!=null) sendErr.printStackTrace(); }
        if (sendErr == null && recvErr[0] != null) return recvErr[0];
        return sendErr;
    }

    static File findFile(File dir, String name) {
        File[] kids = dir.listFiles();
        if (kids == null) return null;
        for (File k : kids) {
            if (k.isDirectory()) { File r = findFile(k, name); if (r != null) return r; }
            else if (k.getName().equals(name)) return k;
        }
        return null;
    }

    static List<File> findParts(File dir) {
        List<File> out = new ArrayList<>();
        File[] kids = dir.listFiles();
        if (kids == null) return out;
        for (File k : kids) {
            if (k.isDirectory()) out.addAll(findParts(k));
            else if (k.getName().endsWith(".part")) out.add(k);
        }
        return out;
    }

    public static void main(String[] args) throws Exception {
        Path tmp = Files.createTempDirectory("ibaatha-test");
        System.out.println("tmp=" + tmp);

        // 1) full transfer: multiple files, arabic name, folder structure, zero-byte
        {
            File base = new File(tmp.toFile(), "t1");
            FileDestStore store = new FileDestStore(base, FileDestStore.folders(true));
            byte[] a = randomBytes(700_000, 1);
            byte[] b = "مرحبا بالعالم".getBytes(StandardCharsets.UTF_8);
            byte[] c = new byte[0];
            byte[] d = randomBytes(150_000, 2);
            List<Model.SendItem> items = Arrays.asList(
                    item("فيديو العائلة.mp4", "فيديو العائلة.mp4", a, Model.KIND_VIDEO),
                    item("ملاحظة.txt", "مجلد/فرعي/ملاحظة.txt", b, Model.KIND_FILE),
                    item("فارغ.bin", "فارغ.bin", c, Model.KIND_FILE),
                    item("صورة.jpg", "صورة.jpg", d, Model.KIND_IMAGE));
            List<String> events = Collections.synchronizedList(new ArrayList<String>());
            Throwable err = transfer(items, store, "123456", "123456", true, events);
            check(err == null, "full transfer no error " + err);
            File fa = findFile(base, "فيديو العائلة.mp4");
            check(fa != null && Arrays.equals(Files.readAllBytes(fa.toPath()), a), "video bytes identical + arabic name");
            check(fa.getPath().contains("فيديوهات"), "video in type folder: " + fa.getPath());
            File fb = findFile(base, "ملاحظة.txt");
            check(fb != null && fb.getPath().contains("مجلد"), "folder structure preserved: " + fb.getPath());
            check(findFile(base, "فارغ.bin") != null, "zero-byte file received");
            check(findParts(base).isEmpty(), "no .part left after success");
            check(events.contains("send:peer:enc=true"), "encryption negotiated on");
            check(events.contains("recv:finished:true"), "receiver finished ok");
        }

        // 2) wrong pairing code rejected
        {
            File base = new File(tmp.toFile(), "t2");
            FileDestStore store = new FileDestStore(base, FileDestStore.folders(true));
            List<String> events = Collections.synchronizedList(new ArrayList<String>());
            Throwable err = transfer(Arrays.asList(item("x.bin", "x.bin", randomBytes(1000, 3), 0)),
                    store, "000000", "123456", true, events);
            check(err instanceof Protocol.RejectException
                    && Protocol.REJECT_BAD_CODE.equals(((Protocol.RejectException) err).reason),
                    "wrong code rejected: " + err);
        }

        // 3) user rejects the batch: no bytes written
        {
            File base = new File(tmp.toFile(), "t3");
            FileDestStore store = new FileDestStore(base, FileDestStore.folders(true));
            List<String> events = Collections.synchronizedList(new ArrayList<String>());
            Throwable err = transfer(Arrays.asList(item("x.bin", "x.bin", randomBytes(5000, 4), 0)),
                    store, "123456", "123456", false, events);
            check(err instanceof Protocol.RejectException, "batch rejection propagated: " + err);
            check(findFile(base, "x.bin") == null && findParts(base).isEmpty(), "nothing written on reject");
        }

        // 4) interrupt mid-transfer, then resume from offset (not from zero)
        {
            final File base = new File(tmp.toFile(), "t4");
            final FileDestStore store = new FileDestStore(base, FileDestStore.folders(true));
            final byte[] big = randomBytes(3_000_000, 5);
            final List<Model.SendItem> items = Arrays.asList(item("big.bin", "big.bin", big, 0));

            // first attempt: kill the socket after some bytes flow
            final ServerSocket ss = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"));
            Thread rt = new Thread(new Runnable() {
                public void run() {
                    try {
                        Socket s = ss.accept();
                        new Protocol.Receiver("recv-device", "R", store, approver("123456", true),
                                Model.noopListener()).run(s.getInputStream(), s.getOutputStream());
                        s.close();
                    } catch (Throwable ignored) {}
                }
            });
            rt.start();
            final Socket sock = new Socket("127.0.0.1", ss.getLocalPort());
            final Throwable[] sendErr = new Throwable[1];
            Thread st = new Thread(new Runnable() {
                public void run() {
                    try {
                        // slow source so we can cut mid-way
                        Model.SendItem slow = item("big.bin", "big.bin", big, 0);
                        slow.source = new Model.Source() {
                            public InputStream open() {
                                return new FilterInputStream(new ByteArrayInputStream(big)) {
                                    public int read(byte[] b, int off, int len) throws IOException {
                                        try { Thread.sleep(15); } catch (InterruptedException ignored) {}
                                        return super.read(b, off, Math.min(len, 65536));
                                    }
                                };
                            }
                        };
                        new Protocol.Sender("send-device", "S", "123456", true, Model.noopListener())
                                .run(sock.getInputStream(), sock.getOutputStream(), Arrays.asList(slow));
                    } catch (Throwable e) { sendErr[0] = e; }
                }
            });
            st.start();
            // wait until a .part with real bytes exists, then cut the connection hard
            long partLen = 0;
            for (int i = 0; i < 200; i++) {
                List<File> parts = findParts(base);
                if (!parts.isEmpty() && parts.get(0).length() > 400_000) { partLen = parts.get(0).length(); break; }
                Thread.sleep(50);
            }
            check(partLen > 400_000, "partial bytes on disk before cut: " + partLen);
            sock.setSoLinger(true, 0);
            sock.close();
            st.join(10000); rt.join(10000); ss.close();
            check(sendErr[0] != null, "interrupted sender reported error, not success");
            List<File> partsAfter = findParts(base);
            check(partsAfter.size() == 1 && partsAfter.get(0).length() >= partLen,
                    ".part kept after interruption: " + (partsAfter.isEmpty() ? -1 : partsAfter.get(0).length()));
            long kept = partsAfter.get(0).length();

            // second attempt: must resume, receiver offset == kept bytes
            final long[] resumeOffset = {-1};
            FileDestStore spy = new FileDestStore(base, FileDestStore.folders(true)) {
                @Override public Model.FilePlan plan(Model.OfferFile f, String sender, int policy)
                        throws IOException {
                    Model.FilePlan p = super.plan(f, sender, policy);
                    resumeOffset[0] = p.offset;
                    return p;
                }
            };
            List<String> events = Collections.synchronizedList(new ArrayList<String>());
            Throwable err = transfer(items, spy, "123456", "123456", true, events);
            check(err == null, "resume transfer succeeds " + err);
            check(resumeOffset[0] == kept, "resumed exactly from kept offset " + kept + " (got " + resumeOffset[0] + ")");
            File fin = findFile(base, "big.bin");
            check(fin != null && Arrays.equals(Files.readAllBytes(fin.toPath()), big),
                    "resumed file bytes identical (SHA verified)");
            check(findParts(base).isEmpty(), "no .part after resumed success");
        }

        // 5) already-complete file is skipped on re-send (no duplicate)
        {
            File base = new File(tmp.toFile(), "t5");
            FileDestStore store = new FileDestStore(base, FileDestStore.folders(true));
            byte[] data = randomBytes(200_000, 6);
            List<Model.SendItem> items = Arrays.asList(item("dup.bin", "dup.bin", data, 0));
            List<String> ev1 = Collections.synchronizedList(new ArrayList<String>());
            check(transfer(items, store, "123456", "123456", true, ev1) == null, "first send ok");
            List<String> ev2 = Collections.synchronizedList(new ArrayList<String>());
            check(transfer(items, store, "123456", "123456", true, ev2) == null, "second send ok");
            check(ev2.toString().contains("already_at_receiver"), "second send skipped as already present");
            check(findFile(base, "dup (1).bin") == null, "no duplicate copy created");
        }

        // 6) corrupt chunk is detected (CRC) and .part kept, no false success
        {
            File base = new File(tmp.toFile(), "t6");
            FileDestStore store = new FileDestStore(base, FileDestStore.folders(true));
            byte[] data = randomBytes(600_000, 7);
            // plaintext mode + corrupting proxy stream: flip a byte inside first DATA payload.
            // Simpler: hand-craft via sender with crypto off and a stream wrapper that
            // corrupts bytes after the offer ack. We approximate by corrupting the
            // receiver-side stream after N bytes.
            final ServerSocket ss = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"));
            final Throwable[] recvErr = new Throwable[1];
            Thread rt = new Thread(new Runnable() {
                public void run() {
                    try {
                        Socket s = ss.accept();
                        InputStream corrupting = new FilterInputStream(s.getInputStream()) {
                            long count = 0;
                            public int read(byte[] b, int off, int len) throws IOException {
                                int n = super.read(b, off, len);
                                for (int i = 0; i < n; i++) {
                                    count++;
                                    if (count == 300_000) b[off + i] ^= 0xFF; // inside DATA payload
                                }
                                return n;
                            }
                        };
                        Protocol.Approver ap = new Protocol.Approver() {
                            public boolean approve(Model.Offer o, long free) { return true; }
                            public boolean isTrusted(String id) { return false; }
                            public int conflictPolicy() { return Model.CONFLICT_KEEP_BOTH; }
                            public String expectedCode() { return "123456"; }
                            public boolean wantCrypto() { return false; }
                        };
                        new Protocol.Receiver("recv-device", "R", store, ap, Model.noopListener())
                                .run(corrupting, s.getOutputStream());
                        s.close();
                    } catch (Throwable e) { recvErr[0] = e; }
                }
            });
            rt.start();
            Socket sock = new Socket("127.0.0.1", ss.getLocalPort());
            Throwable sendErr = null;
            try {
                new Protocol.Sender("send-device", "S", "123456", false, Model.noopListener())
                        .run(sock.getInputStream(), sock.getOutputStream(),
                                Arrays.asList(item("c.bin", "c.bin", data, 0)));
            } catch (Throwable e) { sendErr = e; }
            sock.close(); rt.join(10000); ss.close();
            check(recvErr[0] != null && String.valueOf(recvErr[0]).contains("CRC"),
                    "corrupt chunk detected by CRC: " + recvErr[0]);
            check(sendErr != null, "sender did not claim success on corruption");
            check(findFile(base, "c.bin") == null, "corrupt file not committed as final");
        }

        // 7) SHA mismatch from stale prefix -> resend from zero in same session
        {
            File base = new File(tmp.toFile(), "t7");
            FileDestStore store = new FileDestStore(base, FileDestStore.folders(true));
            byte[] data = randomBytes(400_000, 8);
            // plant a wrong prefix .part with the right resume hash name
            Model.OfferFile of = new Model.OfferFile();
            of.name = "s.bin"; of.relPath = "s.bin"; of.size = data.length; of.kind = 0;
            File dir = new File(base, "ملفات");
            dir.mkdirs();
            File part = new File(dir, FileDestStore.partName("s.bin", "send-device", "s.bin", data.length));
            Files.write(part.toPath(), randomBytes(200_000, 99)); // wrong content prefix
            List<String> events = Collections.synchronizedList(new ArrayList<String>());
            Throwable err = transfer(Arrays.asList(item("s.bin", "s.bin", data, 0)),
                    store, "123456", "123456", true, events);
            check(err == null, "stale-prefix transfer eventually succeeds " + err);
            check(events.toString().contains("sha_mismatch") || events.toString().contains("resend_from_zero"),
                    "SHA mismatch detected and resent from zero");
            File fin = findFile(base, "s.bin");
            check(fin != null && Arrays.equals(Files.readAllBytes(fin.toPath()), data),
                    "final bytes correct after resend");
        }

        // 8) pause/resume control messages
        {
            File base = new File(tmp.toFile(), "t8");
            FileDestStore store = new FileDestStore(base, FileDestStore.folders(true));
            byte[] data = randomBytes(6_000_000, 9);
            final ServerSocket ss = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"));
            Thread rt = new Thread(new Runnable() {
                public void run() {
                    try {
                        Socket s = ss.accept();
                        new Protocol.Receiver("recv-device", "R", store, approver("123456", true),
                                Model.noopListener()).run(s.getInputStream(), s.getOutputStream());
                        s.close();
                    } catch (Throwable ignored) {}
                }
            });
            rt.start();
            Socket sock = new Socket("127.0.0.1", ss.getLocalPort());
            final Protocol.Sender sender = new Protocol.Sender("send-device", "S", "123456", true,
                    Model.noopListener());
            final Throwable[] err = new Throwable[1];
            Thread st = new Thread(new Runnable() {
                public void run() {
                    try {
                        Model.SendItem slow = item("p.bin", "p.bin", data, 0);
                        slow.source = new Model.Source() {
                            public InputStream open() {
                                return new FilterInputStream(new ByteArrayInputStream(data)) {
                                    public int read(byte[] b, int off, int len) throws IOException {
                                        try { Thread.sleep(10); } catch (InterruptedException ignored) {}
                                        return super.read(b, off, Math.min(len, 65536));
                                    }
                                };
                            }
                        };
                        sender.run(sock.getInputStream(), sock.getOutputStream(), Arrays.asList(slow));
                    } catch (Throwable e) { err[0] = e; }
                }
            });
            st.start();
            Thread.sleep(600);
            sender.pause();
            Thread.sleep(300);
            long lenAtPause = findParts(base).isEmpty() ? 0 : findParts(base).get(0).length();
            Thread.sleep(500);
            long lenLater = findParts(base).isEmpty() ? lenAtPause : findParts(base).get(0).length();
            check(lenLater - lenAtPause <= Protocol.CHUNK, "pause actually stops bytes (" + lenAtPause + " -> " + lenLater + ")");
            sender.resume();
            st.join(15000); rt.join(10000); ss.close(); sock.close();
            check(err[0] == null, "pause/resume transfer completes " + err[0]);
            File fin = findFile(base, "p.bin");
            check(fin != null && Arrays.equals(Files.readAllBytes(fin.toPath()), data), "pause/resume bytes identical");
        }

        // 9) HTTP share: page, download (with range), multipart upload
        {
            final File upDir = new File(tmp.toFile(), "http-up");
            upDir.mkdirs();
            final byte[] sharedData = randomBytes(300_000, 10);
            List<HttpShare.Shared> shared = Arrays.asList(new HttpShare.Shared(
                    "مشترك.bin", sharedData.length, "application/octet-stream",
                    new Model.Source() { public InputStream open() { return new ByteArrayInputStream(sharedData); } }));
            final List<String> httpEvents = Collections.synchronizedList(new ArrayList<String>());
            HttpShare http = new HttpShare(0, "tok123", shared, new HttpShare.UploadSink() {
                public HttpShare.UploadTarget begin(final String filename, String mime) throws IOException {
                    final File target = new File(upDir, filename);
                    final FileOutputStream fos = new FileOutputStream(target);
                    return new HttpShare.UploadTarget() {
                        public OutputStream stream() { return fos; }
                        public void commit() throws IOException { fos.close(); }
                        public void abort() { try { fos.close(); } catch (Exception ignored) {} target.delete(); }
                        public String displayPath() { return target.getAbsolutePath(); }
                    };
                }
            }, new HttpShare.Events() {
                public void onDownload(String name) { httpEvents.add("dl:" + name); }
                public void onUpload(String name, long size, String path) { httpEvents.add("up:" + name + ":" + size); }
                public void onError(String d) { httpEvents.add("err:" + d); }
            }, true, "هاتف تجريبي");
            http.start();
            int port = http.port();
            try {
                String page = httpGet(port, "/t/tok123/", null);
                check(page.contains("مشترك.bin") && page.contains("تنزيل"), "HTTP index page lists shared file (Arabic)");
                String forbidden = httpGet(port, "/t/wrong/", null);
                check(forbidden.contains("403") || forbidden.contains("غير صالح"), "HTTP wrong token rejected");
                byte[] dl = httpGetBytes(port, "/t/tok123/file/0", null);
                check(Arrays.equals(dl, sharedData), "HTTP download bytes identical");
                byte[] range = httpGetBytes(port, "/t/tok123/file/0", "bytes=1000-1999");
                check(range.length == 1000 && range[0] == sharedData[1000], "HTTP range download works");

                byte[] upData = randomBytes(500_000, 11);
                String boundary = "----IbaathaTestBoundary";
                ByteArrayOutputStream body = new ByteArrayOutputStream();
                body.write(("--" + boundary + "\r\n").getBytes(StandardCharsets.UTF_8));
                body.write(("Content-Disposition: form-data; name=\"files\"; filename=\"مرفوع.bin\"\r\n")
                        .getBytes(StandardCharsets.UTF_8));
                body.write("Content-Type: application/octet-stream\r\n\r\n".getBytes(StandardCharsets.UTF_8));
                body.write(upData);
                body.write(("\r\n--" + boundary + "--\r\n").getBytes(StandardCharsets.UTF_8));
                String resp = httpPost(port, "/t/tok123/upload", boundary, body.toByteArray());
                check(resp.contains("تم الاستلام"), "HTTP upload accepted page");
                File up = new File(upDir, "مرفوع.bin");
                check(up.isFile() && Arrays.equals(Files.readAllBytes(up.toPath()), upData),
                        "HTTP multipart upload bytes identical (streaming)");
                check(httpEvents.toString().contains("up:مرفوع.bin:500000"), "HTTP upload event fired");
            } finally { http.stop(); }
        }

        // 10) crypto roundtrip + HMAC binding
        {
            Crypto.Session a = Crypto.newSession();
            Crypto.Session b = Crypto.newSession();
            check(a != null && b != null, "ECDH sessions created");
            check(Crypto.derive(a, b.publicKeyBytes, a.publicKeyBytes, b.publicKeyBytes), "derive A");
            check(Crypto.derive(b, a.publicKeyBytes, a.publicKeyBytes, b.publicKeyBytes), "derive B");
            byte[] msg = "سرّي".getBytes(StandardCharsets.UTF_8);
            check(Arrays.equals(b.decrypt(a.encrypt(msg)), msg), "AES-GCM roundtrip");
            check(!Crypto.hmacEquals(Crypto.hmac("123456", a.publicKeyBytes),
                    Crypto.hmac("654321", a.publicKeyBytes)), "HMAC differs by code");
        }

        System.out.println("\nALL " + checks + " CHECKS PASSED");
    }

    static String httpGet(int port, String path, String range) throws IOException {
        return new String(httpRaw(port, "GET", path, null, null, range), StandardCharsets.UTF_8);
    }
    static byte[] httpGetBytes(int port, String path, String range) throws IOException {
        byte[] raw = httpRaw(port, "GET", path, null, null, range);
        int idx = indexOfHeaderEnd(raw);
        return Arrays.copyOfRange(raw, idx, raw.length);
    }
    static String httpPost(int port, String path, String boundary, byte[] body) throws IOException {
        return new String(httpRaw(port, "POST", path, boundary, body, null), StandardCharsets.UTF_8);
    }
    static byte[] httpRaw(int port, String method, String path, String boundary,
                          byte[] body, String range) throws IOException {
        Socket s = new Socket("127.0.0.1", port);
        OutputStream out = s.getOutputStream();
        StringBuilder h = new StringBuilder();
        h.append(method).append(' ').append(path).append(" HTTP/1.1\r\nHost: 127.0.0.1\r\n");
        if (range != null) h.append("Range: ").append(range).append("\r\n");
        if (body != null) {
            h.append("Content-Type: multipart/form-data; boundary=").append(boundary).append("\r\n");
            h.append("Content-Length: ").append(body.length).append("\r\n");
        }
        h.append("Connection: close\r\n\r\n");
        out.write(h.toString().getBytes(StandardCharsets.UTF_8));
        if (body != null) out.write(body);
        out.flush();
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        InputStream in = s.getInputStream();
        byte[] buf = new byte[65536];
        int n;
        while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
        s.close();
        return bos.toByteArray();
    }
    static int indexOfHeaderEnd(byte[] raw) {
        for (int i = 0; i + 3 < raw.length; i++) {
            if (raw[i] == '\r' && raw[i + 1] == '\n' && raw[i + 2] == '\r' && raw[i + 3] == '\n') return i + 4;
        }
        return 0;
    }
}
