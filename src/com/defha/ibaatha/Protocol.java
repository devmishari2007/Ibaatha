package com.defha.ibaatha;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.zip.CRC32;

/**
 * «ابعتها» transfer protocol v1. Pure Java over any duplex stream
 * (TCP socket or Bluetooth RFCOMM). Host-testable.
 *
 * Frame: [type 1B][payload length 4B BE][payload]
 * After HELLO/HELLO_ACK every payload is AES-GCM encrypted when both sides
 * offered ECDH keys; otherwise plaintext and the UI must say so.
 *
 * Resume invariant: received bytes live in a visible .part file and are
 * never deleted on failure/retry. On reconnect the receiver answers each
 * file's already-received offset and the sender continues from there.
 */
public final class Protocol {
    private Protocol() {}

    public static final int VERSION = 1;
    public static final int CHUNK = 256 * 1024;
    public static final int MAX_PARALLEL_FILES = 3;
    private static final int MAX_FRAME = 8 * 1024 * 1024;

    static final int T_HELLO = 1, T_HELLO_ACK = 2, T_OFFER = 3, T_OFFER_ACK = 4,
            T_DATA = 5, T_FILE_END = 6, T_FILE_ACK = 7, T_PAUSE = 8, T_RESUME = 9,
            T_CANCEL = 10, T_DONE = 11, T_DONE_ACK = 12, T_REJECT = 13,
            T_PROGRESS = 14, T_PING = 15, T_PONG = 16;

    public static final String REJECT_BAD_CODE = "BAD_CODE";
    public static final String REJECT_USER = "USER_REJECTED";
    public static final String REJECT_NO_SPACE = "NO_SPACE";
    public static final String REJECT_VERSION = "VERSION";

    // ---------- wire encoding helpers ----------
    static final class W {
        final ByteArrayOutputStream bos = new ByteArrayOutputStream();
        final DataOutputStream out = new DataOutputStream(bos);
        W i(int v) throws IOException { out.writeInt(v); return this; }
        W l(long v) throws IOException { out.writeLong(v); return this; }
        W b(boolean v) throws IOException { out.writeBoolean(v); return this; }
        W s(String v) throws IOException {
            byte[] d = (v == null ? "" : v).getBytes(StandardCharsets.UTF_8);
            out.writeInt(d.length); out.write(d); return this;
        }
        W bytes(byte[] v) throws IOException {
            if (v == null) { out.writeInt(-1); return this; }
            out.writeInt(v.length); out.write(v); return this;
        }
        W raw(byte[] v, int off, int len) throws IOException { out.write(v, off, len); return this; }
        byte[] done() throws IOException { out.flush(); return bos.toByteArray(); }
    }

    static final class R {
        final DataInputStream in;
        R(byte[] data) { in = new DataInputStream(new ByteArrayInputStream(data)); }
        int i() throws IOException { return in.readInt(); }
        long l() throws IOException { return in.readLong(); }
        boolean b() throws IOException { return in.readBoolean(); }
        String s() throws IOException {
            int n = in.readInt();
            if (n < 0 || n > 1024 * 1024) throw new IOException("bad string len " + n);
            byte[] d = new byte[n]; in.readFully(d);
            return new String(d, StandardCharsets.UTF_8);
        }
        byte[] bytes() throws IOException {
            int n = in.readInt();
            if (n < 0) return null;
            if (n > MAX_FRAME) throw new IOException("bad bytes len " + n);
            byte[] d = new byte[n]; in.readFully(d); return d;
        }
        byte[] rest() throws IOException {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[8192]; int n;
            while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
            return bos.toByteArray();
        }
    }

    /** Framed, optionally encrypted channel over a stream pair. */
    static final class Channel {
        final InputStream in;
        final OutputStream out;
        Crypto.Session crypto;   // set after handshake when both sides support it
        private final Object writeLock = new Object();

        Channel(InputStream in, OutputStream out) { this.in = in; this.out = out; }

        void send(int type, byte[] payload) throws IOException {
            byte[] body = payload;
            if (crypto != null && crypto.ready()) {
                try { body = crypto.encrypt(payload); }
                catch (Exception e) { throw new IOException("encrypt failed", e); }
            }
            synchronized (writeLock) {
                out.write(type);
                out.write((body.length >>> 24) & 0xff);
                out.write((body.length >>> 16) & 0xff);
                out.write((body.length >>> 8) & 0xff);
                out.write(body.length & 0xff);
                out.write(body);
                out.flush();
            }
        }

        static final class Frame { int type; byte[] payload; }

        Frame recv() throws IOException {
            int type = in.read();
            if (type < 0) throw new EOFException("stream closed");
            byte[] lenB = new byte[4];
            readFully(lenB, 0, 4);
            int len = ((lenB[0] & 0xff) << 24) | ((lenB[1] & 0xff) << 16)
                    | ((lenB[2] & 0xff) << 8) | (lenB[3] & 0xff);
            if (len < 0 || len > MAX_FRAME) throw new IOException("bad frame len " + len);
            byte[] body = new byte[len];
            readFully(body, 0, len);
            if (crypto != null && crypto.ready()) {
                try { body = crypto.decrypt(body); }
                catch (Exception e) { throw new IOException("decrypt failed (wrong code or tampered)", e); }
            }
            Frame f = new Frame(); f.type = type; f.payload = body;
            return f;
        }

        private void readFully(byte[] buf, int off, int len) throws IOException {
            int got = 0;
            while (got < len) {
                int n = in.read(buf, off + got, len - got);
                if (n < 0) throw new EOFException("stream closed mid-frame");
                got += n;
            }
        }
    }

    public static final class RejectException extends IOException {
        public final String reason;
        RejectException(String reason, String msg) { super(msg); this.reason = reason; }
    }

    // ---------- shared session state ----------
    public static abstract class Session {
        protected Channel ch;
        protected final Model.Listener listener;
        public volatile boolean pausedByPeer = false;
        public volatile boolean pausedLocally = false;
        public volatile boolean cancelled = false;
        public volatile boolean encrypted = false;
        public volatile String peerDeviceId = "";
        public volatile String peerName = "";
        protected volatile boolean closed = false;

        Session(Model.Listener l) { listener = l == null ? Model.noopListener() : l; }

        public void pause() {
            pausedLocally = true;
            sendQuiet(T_PAUSE);
            listener.onState("paused", "");
        }
        public void resume() {
            pausedLocally = false;
            sendQuiet(T_RESUME);
            listener.onState("resumed", "");
        }
        public void cancel() {
            cancelled = true;
            sendQuiet(T_CANCEL);
        }
        void sendQuiet(int type) {
            try { if (ch != null && !closed) ch.send(type, new byte[0]); } catch (Exception ignored) {}
        }
        public boolean isPaused() { return pausedLocally || pausedByPeer; }

        protected void waitWhilePaused() throws IOException {
            while (isPaused() && !cancelled && !closed) {
                try { Thread.sleep(120); } catch (InterruptedException e) { throw new IOException("interrupted"); }
            }
            if (cancelled) throw new IOException("cancelled");
        }
    }

    // ---------- sender ----------
    public static final class Sender extends Session {
        private final String deviceId, deviceName, pairingCode;
        private final boolean wantCrypto;
        private final ConcurrentLinkedQueue<Channel.Frame> inbox = new ConcurrentLinkedQueue<>();
        private volatile IOException readerError;
        public volatile long confirmedBytes = 0;
        public String batchId = UUID.randomUUID().toString();

        public Sender(String deviceId, String deviceName, String pairingCode,
                      boolean wantCrypto, Model.Listener l) {
            super(l);
            this.deviceId = deviceId; this.deviceName = deviceName;
            this.pairingCode = pairingCode == null ? "" : pairingCode;
            this.wantCrypto = wantCrypto;
        }

        /** Runs the whole batch on the calling thread. Throws RejectException / IOException. */
        public void run(InputStream in, OutputStream out, List<Model.SendItem> items) throws IOException {
            ch = new Channel(in, out);
            Crypto.Session crypto = wantCrypto ? Crypto.newSession() : null;
            byte[] myPub = crypto != null ? crypto.publicKeyBytes : new byte[0];

            ch.send(T_HELLO, new W().i(VERSION).s(deviceId).s(deviceName)
                    .bytes(myPub).bytes(Crypto.hmac(pairingCode, myPub)).done());

            // handshake reply is still plaintext (keys not derived yet)
            Channel.Frame f = ch.recv();
            if (f.type == T_REJECT) {
                R r = new R(f.payload);
                throw new RejectException(r.s(), r.s());
            }
            if (f.type != T_HELLO_ACK) throw new IOException("expected HELLO_ACK, got " + f.type);
            R hr = new R(f.payload);
            peerDeviceId = hr.s(); peerName = hr.s();
            byte[] peerPub = hr.bytes();
            byte[] peerHmac = hr.bytes();
            long peerFree = hr.l();
            if (crypto != null && peerPub != null && peerPub.length > 0) {
                if (!pairingCode.isEmpty()
                        && !Crypto.hmacEquals(peerHmac, Crypto.hmac(pairingCode, peerPub, myPub))) {
                    throw new RejectException(REJECT_BAD_CODE, "pairing code mismatch");
                }
                if (Crypto.derive(crypto, peerPub, myPub, peerPub)) {
                    ch.crypto = crypto;
                    encrypted = true;
                }
            }
            listener.onPeer(peerDeviceId, peerName, encrypted);
            listener.onState("connected", peerName);

            Thread reader = new Thread(new Runnable() {
                public void run() {
                    try {
                        while (!closed) {
                            Channel.Frame fr = ch.recv();
                            switch (fr.type) {
                                case T_PAUSE: pausedByPeer = true; listener.onState("paused_by_peer", ""); break;
                                case T_RESUME: pausedByPeer = false; listener.onState("resumed", ""); break;
                                case T_CANCEL: cancelled = true; break;
                                case T_PING: sendQuiet(T_PONG); break;
                                case T_PONG: break;
                                case T_PROGRESS:
                                    try { confirmedBytes = new R(fr.payload).l(); } catch (Exception ignored) {}
                                    break;
                                default: inbox.add(fr);
                            }
                        }
                    } catch (IOException e) {
                        if (!closed) readerError = e;
                    }
                }
            }, "ibaatha-sender-reader");
            reader.setDaemon(true);
            reader.start();
            // Keepalive: lets the receiver detect a dead sender (socket timeout)
            // and keeps paused / waiting-approval sessions alive.
            Thread pinger = new Thread(new Runnable() {
                public void run() {
                    while (!closed && !cancelled) {
                        try { Thread.sleep(10000); } catch (InterruptedException e) { return; }
                        if (closed || cancelled) return;
                        try { ch.send(T_PING, new byte[0]); }
                        catch (IOException e) { if (readerError == null) readerError = e; return; }
                    }
                }
            }, "ibaatha-sender-ping");
            pinger.setDaemon(true);
            pinger.start();

            try {
                sendBatch(items, peerFree);
            } finally {
                closed = true;
            }
        }

        private Channel.Frame waitFrame(long timeoutMs) throws IOException {
            long deadline = System.currentTimeMillis() + timeoutMs;
            while (System.currentTimeMillis() < deadline) {
                Channel.Frame f = inbox.poll();
                if (f != null) return f;
                if (cancelled) throw new IOException("cancelled by peer");
                if (readerError != null) throw readerError;
                try { Thread.sleep(25); } catch (InterruptedException e) { throw new IOException("interrupted"); }
            }
            throw new IOException("timeout waiting for receiver");
        }

        private void sendBatch(List<Model.SendItem> items, long peerFree) throws IOException {
            long total = 0;
            for (Model.SendItem it : items) total += it.size;
            W ow = new W().s(batchId).i(items.size()).l(total);
            for (Model.SendItem it : items) {
                ow.s(Model.sanitizeRelPath(it.relPath)).s(Model.sanitizeName(it.name))
                  .l(it.size).s(it.mime).i(it.kind).s(it.groupId).l(it.mtime).bytes(it.quickHash);
            }
            ch.send(T_OFFER, ow.done());
            listener.onState("waiting_approval", peerName);

            Channel.Frame f = waitFrame(10 * 60 * 1000L);
            if (f.type == T_REJECT) {
                R r = new R(f.payload);
                throw new RejectException(r.s(), r.s());
            }
            if (f.type != T_OFFER_ACK) throw new IOException("expected OFFER_ACK, got " + f.type);
            R ar = new R(f.payload);
            boolean accepted = ar.b();
            String reason = ar.s();
            if (!accepted) throw new RejectException(reason.isEmpty() ? REJECT_USER : reason, reason);
            int n = ar.i();
            int[] actions = new int[n];
            long[] offsets = new long[n];
            for (int i = 0; i < n; i++) { actions[i] = ar.i(); offsets[i] = ar.l(); }
            listener.onState("approved", "");

            long alreadyDone = 0;
            List<Integer> queue = new ArrayList<>();
            for (int i = 0; i < items.size(); i++) {
                if (actions[i] == Model.ACTION_SKIP_DONE || actions[i] == Model.ACTION_SKIP_POLICY) {
                    alreadyDone += items.get(i).size;
                    listener.onFileProgress(i, items.get(i).size, items.get(i).size);
                    listener.onFileDone(i, true,
                            actions[i] == Model.ACTION_SKIP_DONE ? "already_at_receiver" : "skipped_conflict");
                } else {
                    alreadyDone += Math.min(offsets[i], items.get(i).size);
                    queue.add(i);
                }
            }

            SpeedMeter meter = new SpeedMeter();
            long sentThisSession = 0;
            int resends = 0;

            while (!queue.isEmpty()) {
                if (cancelled) throw new IOException("cancelled");
                // open up to MAX_PARALLEL_FILES active files, round-robin chunks
                List<ActiveFile> active = new ArrayList<>();
                while (active.size() < MAX_PARALLEL_FILES && !queue.isEmpty()) {
                    int idx = queue.remove(0);
                    active.add(new ActiveFile(idx, items.get(idx), offsets[idx]));
                }
                try {
                    while (!active.isEmpty()) {
                        waitWhilePaused();
                        if (cancelled) throw new IOException("cancelled");
                        if (readerError != null) throw readerError;
                        for (int a = active.size() - 1; a >= 0; a--) {
                            ActiveFile af = active.get(a);
                            int read = af.readChunk();
                            if (read > 0) {
                                CRC32 crc = new CRC32();
                                crc.update(af.buf, 0, read);
                                ch.send(T_DATA, new W().i(af.index).l(af.pos - read)
                                        .i((int) crc.getValue()).raw(af.buf, 0, read).done());
                                sentThisSession += read;
                                meter.add(read);
                                listener.onFileProgress(af.index, af.pos, af.item.size);
                                long doneAll = alreadyDone + sentThisSession;
                                listener.onOverall(Math.min(doneAll, total), total,
                                        meter.bytesPerSec(), meter.etaSec(total - doneAll));
                            }
                            if (af.eof) {
                                ch.send(T_FILE_END, new W().i(af.index).l(af.item.size)
                                        .bytes(af.sha.digest()).done());
                                af.close();
                                active.remove(a);
                                // wait FILE_ACK before counting it done
                                Channel.Frame ack = waitFrame(5 * 60 * 1000L);
                                if (ack.type == T_REJECT) {
                                    R rr = new R(ack.payload);
                                    throw new RejectException(rr.s(), rr.s());
                                }
                                if (ack.type != T_FILE_ACK) throw new IOException("expected FILE_ACK got " + ack.type);
                                R kr = new R(ack.payload);
                                int kIdx = kr.i(); int status = kr.i(); String detail = kr.s();
                                if (status == 0) {
                                    listener.onFileDone(kIdx, true, detail);
                                } else if (status == 2 && resends < 2) {
                                    // receiver prefix was wrong; resend whole file from zero
                                    resends++;
                                    offsets[kIdx] = 0;
                                    alreadyDone -= Math.min(items.get(kIdx).size, sentThisSession);
                                    queue.add(0, kIdx);
                                    listener.onState("resend_from_zero", items.get(kIdx).name);
                                } else {
                                    listener.onFileDone(kIdx, false, detail);
                                    throw new IOException("receiver verification failed for "
                                            + items.get(kIdx).name + ": " + detail);
                                }
                            }
                        }
                    }
                } finally {
                    for (ActiveFile af : active) af.close();
                }
            }

            ch.send(T_DONE, new W().s(batchId).done());
            Channel.Frame doneAck = waitFrame(60 * 1000L);
            if (doneAck.type != T_DONE_ACK) throw new IOException("expected DONE_ACK got " + doneAck.type);
            listener.onOverall(total, total, meter.bytesPerSec(), 0);
            listener.onFinished(true, peerName);
        }

        private final class ActiveFile {
            final int index;
            final Model.SendItem item;
            final InputStream src;
            final MessageDigest sha;
            final byte[] buf = new byte[CHUNK];
            long pos;
            boolean eof = false;

            ActiveFile(int index, Model.SendItem item, long offset) throws IOException {
                this.index = index; this.item = item;
                this.sha = newSha();
                this.src = item.source.open();
                // hash the already-received prefix so final SHA covers the whole file
                long remaining = offset;
                byte[] skipBuf = new byte[64 * 1024];
                while (remaining > 0) {
                    int n = src.read(skipBuf, 0, (int) Math.min(skipBuf.length, remaining));
                    if (n < 0) throw new IOException("source shorter than resume offset: " + item.name);
                    sha.update(skipBuf, 0, n);
                    remaining -= n;
                }
                this.pos = offset;
                if (item.size == 0) eof = true;
            }

            int readChunk() throws IOException {
                if (eof) return 0;
                int want = (int) Math.min(CHUNK, item.size - pos);
                if (want <= 0) { eof = true; return 0; }
                int got = 0;
                while (got < want) {
                    int n = src.read(buf, got, want - got);
                    if (n < 0) break;
                    got += n;
                }
                if (got == 0) { eof = true; return 0; }
                sha.update(buf, 0, got);
                pos += got;
                if (pos >= item.size) eof = true;
                return got;
            }

            void close() { try { src.close(); } catch (Exception ignored) {} }
        }
    }

    // ---------- receiver ----------
    public interface Approver {
        /** Called with the offer; return true to accept. Block until user decides. */
        boolean approve(Model.Offer offer, long freeSpace);
        boolean isTrusted(String deviceId);
        int conflictPolicy();
        String expectedCode();
        boolean wantCrypto();
    }

    public static final class Receiver extends Session {
        private final String deviceId, deviceName;
        private final Model.DestStore store;
        private final Approver approver;

        public Receiver(String deviceId, String deviceName, Model.DestStore store,
                        Approver approver, Model.Listener l) {
            super(l);
            this.deviceId = deviceId; this.deviceName = deviceName;
            this.store = store; this.approver = approver;
        }

        /** Handles one incoming connection on the calling thread. */
        public void run(InputStream in, OutputStream out) throws IOException {
            ch = new Channel(in, out);
            Channel.Frame f = ch.recv();
            if (f.type != T_HELLO) throw new IOException("expected HELLO got " + f.type);
            R hr = new R(f.payload);
            int ver = hr.i();
            peerDeviceId = hr.s(); peerName = hr.s();
            byte[] peerPub = hr.bytes();
            byte[] peerHmac = hr.bytes();
            if (ver != VERSION) {
                ch.send(T_REJECT, new W().s(REJECT_VERSION).s("protocol " + ver).done());
                throw new RejectException(REJECT_VERSION, "protocol version " + ver);
            }
            String code = approver.expectedCode();
            boolean trusted = approver.isTrusted(peerDeviceId);
            boolean codeOk = code == null || code.isEmpty()
                    || Crypto.hmacEquals(peerHmac, Crypto.hmac(code, peerPub));
            if (!codeOk && !trusted) {
                ch.send(T_REJECT, new W().s(REJECT_BAD_CODE).s("wrong pairing code").done());
                throw new RejectException(REJECT_BAD_CODE, "wrong pairing code");
            }

            Crypto.Session crypto = (approver.wantCrypto() && peerPub != null && peerPub.length > 0)
                    ? Crypto.newSession() : null;
            byte[] myPub = crypto != null ? crypto.publicKeyBytes : new byte[0];
            long free = 0;
            try { free = store.freeSpace(); } catch (Exception ignored) {}
            ch.send(T_HELLO_ACK, new W().s(deviceId).s(deviceName).bytes(myPub)
                    .bytes(Crypto.hmac(code == null ? "" : code, myPub, peerPub)).l(free).done());
            if (crypto != null && Crypto.derive(crypto, peerPub, peerPub, myPub)) {
                ch.crypto = crypto;
                encrypted = true;
            }
            listener.onPeer(peerDeviceId, peerName, encrypted);
            listener.onState("connected", peerName);

            try {
                receiveBatch(trusted);
            } finally {
                closed = true;
            }
        }

        private void receiveBatch(boolean trusted) throws IOException {
            Channel.Frame f = ch.recv();
            if (f.type == T_CANCEL) { cancelled = true; listener.onFinished(false, "cancelled"); return; }
            if (f.type != T_OFFER) throw new IOException("expected OFFER got " + f.type);
            R or = new R(f.payload);
            Model.Offer offer = new Model.Offer();
            offer.batchId = or.s();
            int n = or.i();
            offer.totalSize = or.l();
            offer.senderDeviceId = peerDeviceId;
            offer.senderName = peerName;
            offer.files = new ArrayList<>();
            for (int i = 0; i < n; i++) {
                Model.OfferFile of = new Model.OfferFile();
                of.index = i;
                of.relPath = Model.sanitizeRelPath(or.s());
                of.name = Model.sanitizeName(or.s());
                if (of.name.isEmpty()) of.name = "file";
                of.size = or.l();
                of.mime = or.s();
                of.kind = or.i();
                of.groupId = or.s();
                of.mtime = or.l();
                of.quickHash = or.bytes();
                offer.files.add(of);
            }
            listener.onOffer(offer);

            int policy = approver.conflictPolicy();
            Model.FilePlan[] plans = new Model.FilePlan[n];
            long needBytes = 0;
            for (int i = 0; i < n; i++) {
                plans[i] = store.plan(offer.files.get(i), peerDeviceId, policy);
                if (plans[i].action == Model.ACTION_SEND) {
                    needBytes += Math.max(0, offer.files.get(i).size - plans[i].offset);
                }
            }
            long free = 0;
            try { free = store.freeSpace(); } catch (Exception ignored) {}
            if (free > 0 && needBytes > free) {
                ch.send(T_OFFER_ACK, new W().b(false).s(REJECT_NO_SPACE).i(0).done());
                throw new RejectException(REJECT_NO_SPACE,
                        "need " + needBytes + " free " + free);
            }
            boolean ok = trusted || approver.approve(offer, free);
            if (!ok) {
                ch.send(T_OFFER_ACK, new W().b(false).s(REJECT_USER).i(0).done());
                listener.onFinished(false, "rejected");
                return;
            }
            W aw = new W().b(true).s("").i(n);
            for (int i = 0; i < n; i++) aw.i(plans[i].action).l(plans[i].offset);
            ch.send(T_OFFER_ACK, aw.done());
            listener.onState("approved", "");

            // per-file receiving state
            class Recv {
                Model.OfferFile file;
                Model.PartHandle part;
                MessageDigest sha;
                long received;      // total incl. resumed prefix
                boolean done;
            }
            Recv[] recvs = new Recv[n];
            long doneBytes = 0;
            for (int i = 0; i < n; i++) {
                if (plans[i].action != Model.ACTION_SEND) {
                    doneBytes += offer.files.get(i).size;
                    listener.onFileProgress(i, offer.files.get(i).size, offer.files.get(i).size);
                    listener.onFileDone(i, true,
                            plans[i].action == Model.ACTION_SKIP_DONE ? "already_at_receiver" : "skipped_conflict");
                }
            }
            SpeedMeter meter = new SpeedMeter();
            long lastProgressSent = 0;
            int remaining = 0;
            for (int i = 0; i < n; i++) if (plans[i].action == Model.ACTION_SEND) remaining++;

            try {
                while (true) {
                    Channel.Frame fr = ch.recv();
                    switch (fr.type) {
                        case T_PAUSE:
                            pausedByPeer = true; listener.onState("paused_by_peer", ""); break;
                        case T_RESUME:
                            pausedByPeer = false; listener.onState("resumed", ""); break;
                        case T_CANCEL:
                            cancelled = true;
                            listener.onFinished(false, "cancelled");
                            return;
                        case T_PING:
                            sendQuiet(T_PONG); break;
                        case T_PONG:
                            break;
                        case T_DATA: {
                            R dr = new R(fr.payload);
                            int idx = dr.i(); long offset = dr.l(); int crcExpected = dr.i();
                            byte[] data = dr.rest();
                            CRC32 crc = new CRC32();
                            crc.update(data, 0, data.length);
                            if ((int) crc.getValue() != crcExpected) {
                                throw new IOException("corrupt chunk for file " + idx
                                        + " at " + offset + " (CRC mismatch); .part kept for resume");
                            }
                            Recv rv = recvs[idx];
                            if (rv == null) {
                                rv = new Recv();
                                rv.file = offer.files.get(idx);
                                rv.part = store.openPart(rv.file, peerDeviceId, policy);
                                rv.received = rv.part.existingOffset();
                                rv.sha = newSha();
                                rv.part.hashPrefix(rv.sha);
                                recvs[idx] = rv;
                            }
                            if (offset != rv.received) {
                                throw new IOException("out-of-order chunk file " + idx
                                        + " expected " + rv.received + " got " + offset);
                            }
                            rv.part.write(data, 0, data.length);
                            rv.sha.update(data, 0, data.length);
                            rv.received += data.length;
                            meter.add(data.length);
                            listener.onFileProgress(idx, rv.received, rv.file.size);
                            long totalDone = doneBytes;
                            for (Recv x : recvs) if (x != null && !x.done) totalDone += x.received;
                            listener.onOverall(Math.min(totalDone, offer.totalSize), offer.totalSize,
                                    meter.bytesPerSec(), meter.etaSec(offer.totalSize - totalDone));
                            long now = System.currentTimeMillis();
                            if (now - lastProgressSent > 700) {
                                lastProgressSent = now;
                                try { ch.send(T_PROGRESS, new W().l(totalDone).done()); }
                                catch (Exception ignored) {}
                            }
                            break;
                        }
                        case T_FILE_END: {
                            R er = new R(fr.payload);
                            int idx = er.i(); long size = er.l(); byte[] shaExpected = er.bytes();
                            Model.OfferFile of = offer.files.get(idx);
                            Recv rv = recvs[idx];
                            if (rv == null) {   // zero-byte file: no DATA frames
                                rv = new Recv();
                                rv.file = of;
                                rv.part = store.openPart(of, peerDeviceId, policy);
                                rv.received = rv.part.existingOffset();
                                rv.sha = newSha();
                                rv.part.hashPrefix(rv.sha);
                                recvs[idx] = rv;
                            }
                            byte[] shaActual = rv.sha.digest();
                            boolean shaOk = shaExpected != null
                                    && MessageDigest.isEqual(shaActual, shaExpected);
                            if (rv.received != size || !shaOk) {
                                // Prefix must have come from different content: drop it and
                                // ask sender to resend from zero. Never claim success.
                                rv.part.truncate();
                                rv.part.close();
                                recvs[idx] = null;
                                ch.send(T_FILE_ACK, new W().i(idx).i(2)
                                        .s("sha_mismatch_resend").done());
                                listener.onState("sha_mismatch", of.name);
                                break;
                            }
                            String finalPath = rv.part.commit();
                            rv.part.close();
                            rv.done = true;
                            doneBytes += of.size;
                            remaining--;
                            listener.onFileProgress(idx, of.size, of.size);
                            listener.onFileDone(idx, true, finalPath);
                            ch.send(T_FILE_ACK, new W().i(idx).i(0).s(finalPath).done());
                            break;
                        }
                        case T_DONE: {
                            ch.send(T_DONE_ACK, new W().s(offer.batchId).done());
                            listener.onOverall(offer.totalSize, offer.totalSize,
                                    meter.bytesPerSec(), 0);
                            listener.onFinished(remaining <= 0,
                                    remaining <= 0 ? peerName : "incomplete");
                            return;
                        }
                        default:
                            throw new IOException("unexpected frame " + fr.type);
                    }
                }
            } finally {
                for (Recv rv : recvs) {
                    if (rv != null && rv.part != null) rv.part.close();
                }
            }
        }
    }

    static MessageDigest newSha() {
        try { return MessageDigest.getInstance("SHA-256"); }
        catch (Exception e) { throw new RuntimeException(e); }
    }

    /** Sliding-window speed meter. */
    static final class SpeedMeter {
        private long windowStart = System.currentTimeMillis();
        private long windowBytes = 0;
        private double ema = 0;
        synchronized void add(long bytes) {
            windowBytes += bytes;
            long now = System.currentTimeMillis();
            long dt = now - windowStart;
            if (dt >= 500) {
                double inst = windowBytes * 1000.0 / dt;
                ema = ema == 0 ? inst : ema * 0.6 + inst * 0.4;
                windowStart = now;
                windowBytes = 0;
            }
        }
        synchronized long bytesPerSec() { return (long) ema; }
        synchronized long etaSec(long remaining) {
            if (remaining <= 0) return 0;
            if (ema <= 0) return -1;
            return (long) Math.ceil(remaining / ema);
        }
    }

    /** Quick fingerprint: SHA-256(first 64KB || last 64KB || size). */
    public static byte[] quickHash(java.io.File file) {
        try {
            java.io.RandomAccessFile raf = new java.io.RandomAccessFile(file, "r");
            try {
                MessageDigest md = newSha();
                long size = raf.length();
                byte[] buf = new byte[64 * 1024];
                int n = raf.read(buf);
                if (n > 0) md.update(buf, 0, n);
                if (size > buf.length) {
                    raf.seek(size - buf.length);
                    n = raf.read(buf);
                    if (n > 0) md.update(buf, 0, n);
                }
                md.update(java.nio.ByteBuffer.allocate(8).putLong(size).array());
                return md.digest();
            } finally { raf.close(); }
        } catch (Exception e) { return null; }
    }
}
