package com.defha.ibaatha;

import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothServerSocket;
import android.bluetooth.BluetoothSocket;
import android.content.ContentValues;
import android.content.Context;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.provider.MediaStore;
import java.io.Closeable;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * Owns live transfer state: receiving listener (TCP + Bluetooth + NSD),
 * sender sessions with automatic reconnect/resume, browser mode, history.
 * UI observes via Callback.onUpdate() on the main thread.
 */
public final class TransferManager {
    private static TransferManager instance;
    public static synchronized TransferManager get(Context ctx) {
        if (instance == null) instance = new TransferManager(ctx.getApplicationContext());
        return instance;
    }

    public interface Callback { void onUpdate(); }

    public static final int ST_IDLE = 0, ST_RECEIVING = 1, ST_CONNECTING = 2,
            ST_WAITING_APPROVAL = 3, ST_TRANSFERRING = 4, ST_PAUSED = 5,
            ST_DONE_OK = 6, ST_DONE_FAIL = 7, ST_BROWSER = 8, ST_RECONNECTING = 9;

    public static final class FileRow {
        public String name; public long size; public long done;
        public int kind; public String status = ""; // "", ok, already, skipped, fail
        public String path = ""; public String uri = ""; public String groupId = "";
        public String mime = "";
    }

    private final Context ctx;
    private final Handler main = new Handler(Looper.getMainLooper());
    private Callback callback;

    public volatile int state = ST_IDLE;
    public volatile String peerName = "";
    public volatile String method = "";
    public volatile boolean encrypted = false;
    public volatile long overallDone = 0, overallTotal = 0, speedBps = 0, etaSec = -1;
    public final List<FileRow> rows = new ArrayList<>();
    public volatile String errorKey = "";
    public volatile String errorDetail = "";
    public volatile boolean sending = false;

    // receiving
    public volatile String pairingCode = "";
    public volatile int receivePort = NetLayers.TCP_PORT;
    private ServerSocket tcpServer;
    private BluetoothServerSocket btServer;
    private NetLayers.NsdAdvertiser nsd;
    private volatile boolean receiving = false;
    public final NetLayers.WifiDirect wifiDirect;
    public final NetLayers.Hotspot hotspot = new NetLayers.Hotspot();
    public volatile String hotspotSsid = "", hotspotPass = "", hotspotIp = "";

    // incoming approval
    public volatile Model.Offer incomingOffer;
    public volatile long incomingFreeSpace = 0;
    private CountDownLatch approvalLatch;
    private volatile boolean approvalDecision = false;
    private volatile boolean approvalTrust = false;

    // browser
    private HttpShare httpShare;
    public volatile String browserUrl = "";
    public volatile String browserNote = "";

    // active session control
    private volatile Protocol.Session activeSession;
    private volatile boolean cancelRequested = false;
    private List<Model.SendItem> currentItems;
    private Model.DestStore destStore;

    private TransferManager(Context ctx) {
        this.ctx = ctx;
        this.wifiDirect = new NetLayers.WifiDirect(ctx);
    }

    public void setCallback(Callback cb) { callback = cb; }
    private void notifyUi() {
        main.post(new Runnable() { public void run() { if (callback != null) callback.onUpdate(); } });
    }

    public Model.DestStore destStore() {
        if (destStore == null) {
            if (MediaDestStore.supported()) {
                destStore = new MediaDestStore(ctx, I18n.arabic);
            } else {
                File base = new File(Environment.getExternalStoragePublicDirectory(
                        Environment.DIRECTORY_DOWNLOADS), "ابعتها");
                destStore = new FileDestStore(base, FileDestStore.folders(I18n.arabic));
            }
        }
        return destStore;
    }

    public void refreshDestStore() { destStore = null; }

    private String newCode() {
        return String.format("%06d", new SecureRandom().nextInt(1000000));
    }

    // ================= receiving =================
    public synchronized void startReceiving() {
        if (receiving) return;
        receiving = true;
        sending = false;
        state = ST_RECEIVING;
        errorKey = ""; errorDetail = "";
        pairingCode = newCode();
        TransferService.start(ctx);
        Thread t = new Thread(new Runnable() {
            public void run() { receiveLoop(); }
        }, "ibaatha-receive");
        t.setDaemon(true);
        t.start();
        startBluetoothListener();
        // Wi-Fi Direct: discover so peers can find us; if a group forms and we
        // are not group owner, we dial the owner and receive over that socket.
        resetDirectReceiverCallback();
        wifiDirect.discover();
        notifyUi();
    }

    /** Restore Wi-Fi Direct callback to receiver behaviour (after a direct send). */
    public void resetDirectReceiverCallback() {
        wifiDirect.setCallback(new NetLayers.DirectCallback() {
            public void onPeers(List<android.net.wifi.p2p.WifiP2pDevice> peers) {}
            public void onConnected(String groupOwnerIp, boolean isGroupOwner) {
                if (receiving && !isGroupOwner) {
                    dialAndReceive(groupOwnerIp, NetLayers.TCP_PORT, "direct");
                }
            }
            public void onError(String detail) {}
        });
    }

    private void receiveLoop() {
        ServerSocket server = null;
        for (int port = NetLayers.TCP_PORT; port < NetLayers.TCP_PORT + 10 && server == null; port++) {
            try {
                server = new ServerSocket(port);
                receivePort = port;
            } catch (IOException ignored) {}
        }
        if (server == null) {
            fail("err_generic", "cannot bind receive port");
            receiving = false;
            return;
        }
        tcpServer = server;
        nsd = new NetLayers.NsdAdvertiser();
        nsd.start(ctx, Store.deviceName(), receivePort);
        notifyUi();
        while (receiving) {
            Socket socket = null;
            try {
                socket = server.accept();
                socket.setTcpNoDelay(false);
                // dead sender (Wi-Fi off) must not block reconnect/resume forever;
                // live senders ping every 10s, so 45s silence means gone.
                try { socket.setSoTimeout(45000); } catch (Exception ignored) {}
                try { socket.setReceiveBufferSize(1024 * 1024); } catch (Exception ignored) {}
                handleIncoming(socket.getInputStream(), socket.getOutputStream(), "lan");
            } catch (IOException e) {
                if (receiving) {
                    // one bad connection must not kill receiving
                    errorDetail = String.valueOf(e);
                }
            } finally {
                try { if (socket != null) socket.close(); } catch (Exception ignored) {}
                if (receiving && state != ST_RECEIVING && state != ST_BROWSER) {
                    // back to waiting after a transfer finished/failed
                    if (state == ST_DONE_OK || state == ST_DONE_FAIL) {
                        // keep result visible; UI returns to receive screen manually
                    }
                }
            }
        }
    }

    private void dialAndReceive(final String host, final int port, final String methodLabel) {
        Thread t = new Thread(new Runnable() {
            public void run() {
                Socket socket = null;
                try {
                    socket = new Socket();
                    socket.connect(new InetSocketAddress(host, port), 10000);
                    try { socket.setSoTimeout(45000); } catch (Exception ignored) {}
                    handleIncoming(socket.getInputStream(), socket.getOutputStream(), methodLabel);
                } catch (Exception e) {
                    errorDetail = String.valueOf(e);
                } finally {
                    try { if (socket != null) socket.close(); } catch (Exception ignored) {}
                }
            }
        }, "ibaatha-direct-receive");
        t.setDaemon(true);
        t.start();
    }

    private void startBluetoothListener() {
        Thread t = new Thread(new Runnable() {
            public void run() {
                BluetoothServerSocket server = null;
                try {
                    server = NetLayers.btListen();
                    btServer = server;
                    while (receiving) {
                        BluetoothSocket socket = server.accept();
                        try {
                            handleIncoming(socket.getInputStream(), socket.getOutputStream(), "bluetooth");
                        } finally {
                            try { socket.close(); } catch (Exception ignored) {}
                        }
                    }
                } catch (Exception e) {
                    // Bluetooth off / no permission: other layers keep working.
                    errorDetail = "bluetooth listener: " + e;
                } finally {
                    try { if (server != null) server.close(); } catch (Exception ignored) {}
                }
            }
        }, "ibaatha-bt-receive");
        t.setDaemon(true);
        t.start();
    }

    private final Object incomingLock = new Object();

    private void handleIncoming(InputStream in, OutputStream out, final String methodLabel) {
        synchronized (incomingLock) {
            method = methodLabel;
            sending = false;
            final Model.Offer[] offerRef = new Model.Offer[1];
            Protocol.Approver approver = new Protocol.Approver() {
                public boolean approve(Model.Offer offer, long free) {
                    incomingOffer = offer;
                    incomingFreeSpace = free;
                    approvalDecision = false;
                    approvalTrust = false;
                    approvalLatch = new CountDownLatch(1);
                    state = ST_WAITING_APPROVAL;
                    notifyUi();
                    TransferService.update(ctx, I18n.t("incoming"),
                            offer.senderName + " • " + offer.files.size() + " " + I18n.t("files_count")
                                    + " • " + Model.humanSize(offer.totalSize), -1);
                    try {
                        approvalLatch.await(5, TimeUnit.MINUTES);
                    } catch (InterruptedException ignored) {}
                    incomingOffer = null;
                    if (approvalDecision && approvalTrust) {
                        Store.addTrusted(offer.senderDeviceId, offer.senderName);
                    }
                    return approvalDecision;
                }
                public boolean isTrusted(String deviceId) { return Store.isTrusted(deviceId); }
                public int conflictPolicy() { return Store.conflictPolicy(); }
                public String expectedCode() { return pairingCode; }
                public boolean wantCrypto() { return Store.encryptionOn(); }
            };
            Model.Listener listener = new Model.Listener() {
                public void onState(String s, String d) { onSessionState(s); }
                public void onOffer(Model.Offer offer) {
                    offerRef[0] = offer;
                    buildRowsFromOffer(offer);
                    overallTotal = offer.totalSize;
                    overallDone = 0;
                    notifyUi();
                }
                public void onFileProgress(int i, long done, long total) {
                    synchronized (rows) { if (i < rows.size()) rows.get(i).done = done; }
                    notifyUiThrottled();
                }
                public void onOverall(long done, long total, long bps, long eta) {
                    overallDone = done; overallTotal = total; speedBps = bps; etaSec = eta;
                    if (state != ST_PAUSED) state = ST_TRANSFERRING;
                    updateNotification();
                    notifyUiThrottled();
                }
                public void onFileDone(int i, boolean ok, String detail) {
                    FileRow row;
                    synchronized (rows) { row = i < rows.size() ? rows.get(i) : null; }
                    if (row != null) {
                        row.done = row.size;
                        if ("already_at_receiver".equals(detail)) row.status = "already";
                        else if ("skipped_conflict".equals(detail)) row.status = "skipped";
                        else row.status = ok ? "ok" : "fail";
                        if (ok && detail != null && detail.contains("/")) row.path = detail;
                        if (destStore instanceof MediaDestStore && row.path != null) {
                            String uri = ((MediaDestStore) destStore).uriForPath(row.path);
                            if (uri != null) row.uri = uri;
                        }
                        if (ok) recordHistory("received", row, peerName, methodLabel);
                    }
                    notifyUi();
                }
                public void onFinished(boolean ok, String detail) {}
                public void onPeer(String id, String name, boolean enc) {
                    peerName = name; encrypted = enc;
                    notifyUi();
                }
            };
            Protocol.Receiver receiver = new Protocol.Receiver(
                    Store.deviceId(), Store.deviceName(), destStore(), approver, listener);
            activeSession = receiver;
            try {
                receiver.run(in, out);
                if (receiver.cancelled) {
                    state = ST_DONE_FAIL;
                    errorKey = "err_disconnected";
                    errorDetail = "cancelled";
                } else if (state == ST_WAITING_APPROVAL) {
                    // rejected by user: back to waiting, not an error screen
                    state = ST_RECEIVING;
                } else {
                    state = ST_DONE_OK;
                    errorKey = "";
                    pairingCode = newCode(); // fresh code for next sender
                }
            } catch (Protocol.RejectException e) {
                if (Protocol.REJECT_BAD_CODE.equals(e.reason)) {
                    // someone typed a wrong code; keep receiving quietly
                    state = ST_RECEIVING;
                    errorDetail = e.getMessage();
                } else if (Protocol.REJECT_NO_SPACE.equals(e.reason)) {
                    state = ST_DONE_FAIL;
                    errorKey = "err_no_space";
                    errorDetail = e.getMessage();
                } else {
                    state = ST_RECEIVING;
                    errorDetail = e.getMessage();
                }
            } catch (IOException e) {
                if (receiving) {
                    state = ST_DONE_FAIL;
                    errorKey = String.valueOf(e).contains("CRC") || String.valueOf(e).contains("sha")
                            ? "err_verify" : "err_disconnected";
                    errorDetail = String.valueOf(e);
                }
            } finally {
                activeSession = null;
                incomingOffer = null;
                updateNotificationFinal();
                notifyUi();
            }
        }
    }

    public void decideOffer(boolean accept, boolean trust) {
        approvalDecision = accept;
        approvalTrust = trust;
        if (approvalLatch != null) approvalLatch.countDown();
    }

    public synchronized void stopReceiving() {
        receiving = false;
        try { if (tcpServer != null) tcpServer.close(); } catch (Exception ignored) {}
        try { if (btServer != null) btServer.close(); } catch (Exception ignored) {}
        if (nsd != null) nsd.stop();
        hotspot.stop();
        hotspotSsid = ""; hotspotPass = ""; hotspotIp = "";
        wifiDirect.stopDiscovery();
        wifiDirect.disconnect();
        if (state == ST_RECEIVING || state == ST_WAITING_APPROVAL) state = ST_IDLE;
        if (httpShare == null) TransferService.stop(ctx);
        notifyUi();
    }

    public boolean isReceiving() { return receiving; }

    // ================= sending =================
    public interface ConnectionFactory {
        /** Open a fresh connection (called again on auto-reconnect). */
        Closeable open() throws IOException;
        InputStream input(Closeable c) throws IOException;
        OutputStream output(Closeable c) throws IOException;
        String label();
    }

    public static ConnectionFactory tcpFactory(final String host, final int port) {
        return new ConnectionFactory() {
            public Closeable open() throws IOException {
                Socket s = new Socket();
                s.connect(new InetSocketAddress(host, port), 8000);
                try { s.setSendBufferSize(1024 * 1024); } catch (Exception ignored) {}
                return s;
            }
            public InputStream input(Closeable c) throws IOException { return ((Socket) c).getInputStream(); }
            public OutputStream output(Closeable c) throws IOException { return ((Socket) c).getOutputStream(); }
            public String label() { return host + ":" + port; }
        };
    }

    public static ConnectionFactory bluetoothFactory(final BluetoothDevice device) {
        return new ConnectionFactory() {
            public Closeable open() throws IOException { return NetLayers.btConnect(device); }
            public InputStream input(Closeable c) throws IOException { return ((BluetoothSocket) c).getInputStream(); }
            public OutputStream output(Closeable c) throws IOException { return ((BluetoothSocket) c).getOutputStream(); }
            public String label() {
                try { return device.getName(); } catch (Exception e) { return "bluetooth"; }
            }
        };
    }

    /** Wi-Fi Direct when we are group owner: receiver dials us, we accept. */
    public static ConnectionFactory acceptFactory(final int port) {
        return new ConnectionFactory() {
            private ServerSocket server;
            public Closeable open() throws IOException {
                if (server == null) server = new ServerSocket(port);
                server.setSoTimeout(120000);
                return server.accept();
            }
            public InputStream input(Closeable c) throws IOException { return ((Socket) c).getInputStream(); }
            public OutputStream output(Closeable c) throws IOException { return ((Socket) c).getOutputStream(); }
            public String label() { return "wifi-direct"; }
        };
    }

    public void startSend(final List<Model.SendItem> items, final ConnectionFactory factory,
                          final String code, final String methodLabel,
                          final String recentHost, final int recentPort) {
        cancelRequested = false;
        sending = true;
        method = methodLabel;
        currentItems = items;
        errorKey = ""; errorDetail = "";
        buildRowsFromItems(items);
        overallTotal = 0;
        for (Model.SendItem it : items) overallTotal += it.size;
        overallDone = 0; speedBps = 0; etaSec = -1;
        state = ST_CONNECTING;
        TransferService.start(ctx);
        notifyUi();
        Thread t = new Thread(new Runnable() {
            public void run() { sendLoop(items, factory, code, methodLabel, recentHost, recentPort); }
        }, "ibaatha-send");
        t.setDaemon(true);
        t.start();
    }

    private void sendLoop(List<Model.SendItem> items, ConnectionFactory factory, String code,
                          String methodLabel, String recentHost, int recentPort) {
        long[] backoff = {2000, 4000, 8000, 15000, 30000, 30000, 30000, 30000, 30000, 30000};
        boolean everConnected = false;
        int attempt = 0;
        while (true) {
            attempt++;
            Closeable conn = null;
            final boolean[] connectedFlag = {false};
            try {
                state = attempt == 1 ? ST_CONNECTING : ST_RECONNECTING;
                notifyUi();
                conn = factory.open();
                Model.Listener listener = new Model.Listener() {
                    public void onState(String s, String d) {
                        if ("connected".equals(s)) connectedFlag[0] = true;
                        onSessionState(s);
                    }
                    public void onOffer(Model.Offer o) {}
                    public void onFileProgress(int i, long done, long total) {
                        synchronized (rows) { if (i < rows.size()) rows.get(i).done = done; }
                        notifyUiThrottled();
                    }
                    public void onOverall(long done, long total, long bps, long eta) {
                        overallDone = done; overallTotal = total; speedBps = bps; etaSec = eta;
                        if (state != ST_PAUSED) state = ST_TRANSFERRING;
                        updateNotification();
                        notifyUiThrottled();
                    }
                    public void onFileDone(int i, boolean ok, String detail) {
                        FileRow row;
                        synchronized (rows) { row = i < rows.size() ? rows.get(i) : null; }
                        if (row != null) {
                            row.done = row.size;
                            if ("already_at_receiver".equals(detail)) row.status = "already";
                            else if ("skipped_conflict".equals(detail)) row.status = "skipped";
                            else row.status = ok ? "ok" : "fail";
                            if (ok) recordHistory("sent", row, peerName, methodLabel);
                        }
                        notifyUi();
                    }
                    public void onFinished(boolean ok, String detail) {}
                    public void onPeer(String id, String name, boolean enc) {
                        peerName = name; encrypted = enc;
                        notifyUi();
                    }
                };
                Protocol.Sender sender = new Protocol.Sender(
                        Store.deviceId(), Store.deviceName(), code, Store.encryptionOn(), listener);
                activeSession = sender;
                sender.run(factory.input(conn), factory.output(conn), items);
                everConnected = true;
                state = ST_DONE_OK;
                errorKey = "";
                if (recentHost != null) {
                    Store.addRecent("", peerName, recentHost, recentPort, methodLabel);
                }
                break;
            } catch (Protocol.RejectException e) {
                state = ST_DONE_FAIL;
                errorDetail = e.getMessage();
                if (Protocol.REJECT_BAD_CODE.equals(e.reason)) errorKey = "err_bad_code";
                else if (Protocol.REJECT_NO_SPACE.equals(e.reason)) errorKey = "err_no_space";
                else errorKey = "err_rejected";
                break;
            } catch (IOException e) {
                errorDetail = String.valueOf(e);
                if (connectedFlag[0]) everConnected = true;
                if (cancelRequested) {
                    state = ST_DONE_FAIL;
                    errorKey = "err_disconnected";
                    break;
                }
                // Auto-reconnect + resume: only when we had a live session or
                // bytes already moved; a first connect failure fails fast with
                // a clear card suggesting the next layer.
                boolean canRetry = everConnected && attempt <= backoff.length;
                if (!canRetry) {
                    state = ST_DONE_FAIL;
                    errorKey = everConnected ? "err_disconnected" : "err_connect";
                    break;
                }
                state = ST_RECONNECTING;
                notifyUi();
                updateNotification();
                try { Thread.sleep(backoff[attempt - 1]); } catch (InterruptedException ignored) {}
                if (cancelRequested) {
                    state = ST_DONE_FAIL;
                    errorKey = "err_disconnected";
                    break;
                }
            } finally {
                activeSession = null;
                try { if (conn != null) conn.close(); } catch (Exception ignored) {}
            }
        }
        sending = false;
        if ("hotspot".equals(methodLabel)) NetLayers.leaveHotspot(ctx);
        if (!receiving && httpShare == null) {
            // keep final notification briefly; service stops, notification stays
            TransferService.update(ctx, I18n.t("app_name"),
                    state == ST_DONE_OK ? I18n.t("done_ok") : I18n.t("done_fail"),
                    state == ST_DONE_OK ? 100 : -1);
            try { ctx.stopService(new android.content.Intent(ctx, TransferService.class)); }
            catch (Exception ignored) {}
        }
        notifyUi();
    }

    public void pause() { if (activeSession != null) activeSession.pause(); }
    public void resume() { if (activeSession != null) activeSession.resume(); }
    public void cancelTransfer() {
        cancelRequested = true;
        if (activeSession != null) activeSession.cancel();
    }
    public boolean isPaused() {
        return activeSession != null && activeSession.isPaused();
    }

    private void onSessionState(String s) {
        if ("waiting_approval".equals(s)) state = ST_WAITING_APPROVAL;
        else if ("approved".equals(s) || "connected".equals(s)) {
            if (state == ST_WAITING_APPROVAL || state == ST_CONNECTING || state == ST_RECONNECTING) {
                state = ST_TRANSFERRING;
            }
        } else if ("paused".equals(s) || "paused_by_peer".equals(s)) state = ST_PAUSED;
        else if ("resumed".equals(s)) state = ST_TRANSFERRING;
        notifyUi();
    }

    // ================= browser mode =================
    public void startBrowser(final List<Model.SendItem> sharedItems) {
        stopBrowser();
        String token = Crypto.sha256Hex((System.nanoTime() + Store.deviceId()).getBytes())
                .substring(0, 16);
        List<HttpShare.Shared> shared = new ArrayList<>();
        if (sharedItems != null) {
            for (Model.SendItem it : sharedItems) {
                shared.add(new HttpShare.Shared(it.name, it.size, it.mime, it.source));
            }
        }
        HttpShare http = new HttpShare(NetLayers.HTTP_PORT, token, shared,
                new HttpShare.UploadSink() {
                    public HttpShare.UploadTarget begin(String filename, String mime) throws IOException {
                        return browserUploadTarget(filename, mime);
                    }
                },
                new HttpShare.Events() {
                    public void onDownload(String name) { browserNote = "↓ " + name; notifyUi(); }
                    public void onUpload(String name, long size, String path) {
                        browserNote = "↑ " + name + " (" + Model.humanSize(size) + ")";
                        FileRow row = new FileRow();
                        row.name = name; row.size = size; row.done = size;
                        row.kind = Pickers.kindForMime(null);
                        row.path = path; row.status = "ok";
                        if (destStore instanceof MediaDestStore) {
                            String uri = ((MediaDestStore) destStore).uriForPath(path);
                            if (uri != null) row.uri = uri;
                        }
                        recordHistory("received", row, I18n.t("method_label_browser"), "browser");
                        notifyUi();
                    }
                    public void onError(String detail) { errorDetail = detail; }
                },
                I18n.arabic, Store.deviceName());
        try {
            http.start();
            httpShare = http;
            String ip = NetLayers.localIp();
            browserUrl = "http://" + (ip == null ? "?" : ip) + ":" + http.port() + "/t/" + token + "/";
            state = ST_BROWSER;
            method = "browser";
            TransferService.start(ctx);
            TransferService.update(ctx, I18n.t("method_browser"), browserUrl, -1);
        } catch (IOException e) {
            errorKey = "err_generic";
            errorDetail = String.valueOf(e);
            state = ST_DONE_FAIL;
        }
        notifyUi();
    }

    public void stopBrowser() {
        if (httpShare != null) { httpShare.stop(); httpShare = null; }
        browserUrl = "";
        if (state == ST_BROWSER) state = receiving ? ST_RECEIVING : ST_IDLE;
        if (!receiving && !sending) TransferService.stop(ctx);
        notifyUi();
    }

    public boolean browserActive() { return httpShare != null; }

    private HttpShare.UploadTarget browserUploadTarget(final String filename, final String mime)
            throws IOException {
        final int kind = Pickers.kindForMime(mime);
        if (MediaDestStore.supported()) {
            String key = Model.typeFolderKey(kind, mime);
            String folder = FileDestStore.folders(I18n.arabic).get(key);
            final String relDir = Environment.DIRECTORY_DOWNLOADS + "/ابعتها/" + folder;
            ContentValues v = new ContentValues();
            v.put(MediaStore.MediaColumns.DISPLAY_NAME, filename);
            v.put(MediaStore.MediaColumns.MIME_TYPE, mime == null ? "application/octet-stream" : mime);
            v.put(MediaStore.MediaColumns.RELATIVE_PATH, relDir);
            v.put(MediaStore.MediaColumns.IS_PENDING, 1);
            final Uri uri = ctx.getContentResolver().insert(
                    MediaStore.Downloads.EXTERNAL_CONTENT_URI, v);
            if (uri == null) throw new IOException("MediaStore insert failed");
            final OutputStream os = ctx.getContentResolver().openOutputStream(uri, "wt");
            if (os == null) throw new IOException("cannot open upload target");
            return new HttpShare.UploadTarget() {
                public OutputStream stream() { return os; }
                public void commit() throws IOException {
                    os.flush(); os.close();
                    ContentValues done = new ContentValues();
                    done.put(MediaStore.MediaColumns.IS_PENDING, 0);
                    ctx.getContentResolver().update(uri, done, null, null);
                    if (destStore() instanceof MediaDestStore) {
                        ((MediaDestStore) destStore()).uriByPathPut(relDir + "/" + filename, uri.toString());
                    }
                }
                public void abort() {
                    try { os.close(); } catch (Exception ignored) {}
                    try { ctx.getContentResolver().delete(uri, null, null); } catch (Exception ignored) {}
                }
                public String displayPath() { return relDir + "/" + filename; }
            };
        }
        // API <= 28: direct file with .part then rename
        File base = new File(Environment.getExternalStoragePublicDirectory(
                Environment.DIRECTORY_DOWNLOADS), "ابعتها");
        String key = Model.typeFolderKey(kind, mime);
        File dir = new File(base, FileDestStore.folders(I18n.arabic).get(key));
        if (!dir.exists()) dir.mkdirs();
        final File part = new File(dir, filename + ".upload.part");
        final FileOutputStream fos = new FileOutputStream(part);
        return new HttpShare.UploadTarget() {
            public OutputStream stream() { return fos; }
            public void commit() throws IOException {
                fos.flush(); fos.close();
                File target = new File(part.getParentFile(), filename);
                if (target.exists()) target = FileDestStore.uniqueName(target);
                if (!part.renameTo(target)) throw new IOException("rename upload failed");
            }
            public void abort() {
                try { fos.close(); } catch (Exception ignored) {}
                part.delete();
            }
            public String displayPath() { return new File(dir, filename).getAbsolutePath(); }
        };
    }

    // ================= helpers =================
    private void buildRowsFromItems(List<Model.SendItem> items) {
        synchronized (rows) {
            rows.clear();
            for (Model.SendItem it : items) {
                FileRow r = new FileRow();
                r.name = it.name; r.size = it.size; r.kind = it.kind;
                r.groupId = it.groupId; r.mime = it.mime;
                r.uri = it.sourceUri;
                rows.add(r);
            }
        }
    }

    private void buildRowsFromOffer(Model.Offer offer) {
        synchronized (rows) {
            rows.clear();
            for (Model.OfferFile f : offer.files) {
                FileRow r = new FileRow();
                r.name = f.name; r.size = f.size; r.kind = f.kind;
                r.groupId = f.groupId; r.mime = f.mime;
                rows.add(r);
            }
        }
    }

    private void recordHistory(String direction, FileRow row, String peer, String methodLabel) {
        Store.HistoryEntry e = new Store.HistoryEntry();
        e.direction = direction;
        e.name = row.name;
        e.path = row.path;
        e.uri = row.uri;
        e.size = row.size;
        e.mime = row.mime;
        e.kind = row.kind;
        e.peer = peer;
        e.method = methodLabel;
        e.ts = System.currentTimeMillis();
        e.ok = true;
        e.groupId = row.groupId;
        Store.addHistory(e);
    }

    private long lastNotify = 0;
    private void notifyUiThrottled() {
        long now = System.currentTimeMillis();
        if (now - lastNotify > 250) {
            lastNotify = now;
            notifyUi();
        }
    }

    private void updateNotification() {
        int percent = overallTotal > 0 ? (int) (overallDone * 100 / overallTotal) : -1;
        String text = Model.humanSize(overallDone) + " / " + Model.humanSize(overallTotal)
                + " • " + Model.humanSize(speedBps) + "/s";
        TransferService.update(ctx, I18n.t("transferring") + " — " + peerName, text, percent);
    }

    private void updateNotificationFinal() {
        if (state == ST_DONE_OK) {
            TransferService.update(ctx, I18n.t("app_name"), I18n.t("done_ok"), 100);
        } else if (state == ST_DONE_FAIL) {
            TransferService.update(ctx, I18n.t("app_name"), I18n.t("done_fail"), -1);
        }
    }

    private void fail(String key, String detail) {
        state = ST_DONE_FAIL;
        errorKey = key;
        errorDetail = detail;
        notifyUi();
    }

    public void resetToIdle() {
        if (state == ST_DONE_OK || state == ST_DONE_FAIL) {
            state = receiving ? ST_RECEIVING : ST_IDLE;
            errorKey = "";
            synchronized (rows) { rows.clear(); }
            overallDone = 0; overallTotal = 0;
            notifyUi();
        }
    }
}
