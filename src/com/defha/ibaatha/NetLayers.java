package com.defha.ibaatha;

import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothServerSocket;
import android.bluetooth.BluetoothSocket;
import android.content.Context;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkRequest;
import android.net.nsd.NsdManager;
import android.net.nsd.NsdServiceInfo;
import android.net.wifi.WifiConfiguration;
import android.net.wifi.WifiManager;
import android.net.wifi.WifiNetworkSpecifier;
import android.net.wifi.p2p.WifiP2pConfig;
import android.net.wifi.p2p.WifiP2pDevice;
import android.net.wifi.p2p.WifiP2pInfo;
import android.net.wifi.p2p.WifiP2pManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import java.io.IOException;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Connection layers: LAN discovery (NSD), Wi-Fi Direct, local-only hotspot,
 * Bluetooth RFCOMM, plus QR payload build/parse. All fallbacks are explicit
 * in the UI; nothing here silently pretends a layer worked.
 */
public final class NetLayers {
    private NetLayers() {}

    public static final int TCP_PORT = 47821;
    public static final int HTTP_PORT = 47822;
    public static final UUID BT_UUID = UUID.fromString("8f3a2c10-4b6d-4e21-9a77-1baa7a000001");
    public static final String NSD_TYPE = "_ibaatha._tcp";

    // ---------- addresses ----------
    public static String localIp() {
        try {
            List<NetworkInterface> ifaces = Collections.list(NetworkInterface.getNetworkInterfaces());
            String fallback = null;
            for (NetworkInterface ni : ifaces) {
                if (!ni.isUp() || ni.isLoopback()) continue;
                for (InetAddress addr : Collections.list(ni.getInetAddresses())) {
                    if (addr instanceof Inet4Address && addr.isSiteLocalAddress()) {
                        String name = ni.getName();
                        if (name.startsWith("wlan") || name.startsWith("ap") || name.startsWith("swlan")) {
                            return addr.getHostAddress();
                        }
                        if (fallback == null) fallback = addr.getHostAddress();
                    }
                }
            }
            return fallback;
        } catch (Exception e) { return null; }
    }

    /** IP of the hotspot (AP) interface, when this phone is the hotspot. */
    public static String apIp() {
        try {
            for (NetworkInterface ni : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if (!ni.isUp()) continue;
                String name = ni.getName();
                if (!(name.contains("ap") || name.startsWith("swlan") || name.startsWith("wlan1"))) continue;
                for (InetAddress addr : Collections.list(ni.getInetAddresses())) {
                    if (addr instanceof Inet4Address) return addr.getHostAddress();
                }
            }
        } catch (Exception ignored) {}
        String ip = localIp();
        return ip != null ? ip : "192.168.43.1";
    }

    // ---------- QR payloads ----------
    public static String connectPayload(String host, int port, String code, String name) {
        return "ibaatha://connect?host=" + enc(host) + "&port=" + port
                + "&code=" + enc(code) + "&name=" + enc(name);
    }

    public static String hotspotPayload(String ssid, String pass, String host, int port, String code) {
        return "ibaatha://hotspot?ssid=" + enc(ssid) + "&pass=" + enc(pass)
                + "&host=" + enc(host) + "&port=" + port + "&code=" + enc(code);
    }

    public static final class Payload {
        public String kind; // connect / hotspot / browser / wifi
        public String host; public int port = TCP_PORT; public String code = "";
        public String name = ""; public String ssid = ""; public String pass = "";
        public String url = "";
    }

    public static Payload parsePayload(String raw) {
        if (raw == null) return null;
        String s = raw.trim();
        Payload p = new Payload();
        try {
            if (s.startsWith("ibaatha://connect")) {
                p.kind = "connect";
                Map<String, String> q = query(s);
                p.host = q.get("host"); p.code = orEmpty(q.get("code"));
                p.name = orEmpty(q.get("name"));
                if (q.containsKey("port")) p.port = Integer.parseInt(q.get("port"));
                return p.host == null ? null : p;
            }
            if (s.startsWith("ibaatha://hotspot")) {
                p.kind = "hotspot";
                Map<String, String> q = query(s);
                p.ssid = orEmpty(q.get("ssid")); p.pass = orEmpty(q.get("pass"));
                p.host = q.get("host"); p.code = orEmpty(q.get("code"));
                if (q.containsKey("port")) p.port = Integer.parseInt(q.get("port"));
                return p;
            }
            if (s.startsWith("http://") || s.startsWith("https://")) {
                p.kind = "browser"; p.url = s;
                return p;
            }
            if (s.toUpperCase().startsWith("WIFI:")) {
                p.kind = "wifi";
                for (String part : s.substring(5).split(";")) {
                    if (part.startsWith("S:")) p.ssid = part.substring(2);
                    if (part.startsWith("P:")) p.pass = part.substring(2);
                }
                return p;
            }
            // bare "ip" or "ip:port" or 6-digit code
            if (s.matches("\\d{1,3}(\\.\\d{1,3}){3}(:\\d+)?")) {
                p.kind = "connect";
                int colon = s.indexOf(':');
                if (colon > 0) { p.host = s.substring(0, colon); p.port = Integer.parseInt(s.substring(colon + 1)); }
                else p.host = s;
                return p;
            }
        } catch (Exception ignored) {}
        return null;
    }

    private static Map<String, String> query(String s) throws Exception {
        Map<String, String> map = new HashMap<>();
        int q = s.indexOf('?');
        if (q < 0) return map;
        for (String pair : s.substring(q + 1).split("&")) {
            int eq = pair.indexOf('=');
            if (eq > 0) map.put(pair.substring(0, eq),
                    URLDecoder.decode(pair.substring(eq + 1), "UTF-8"));
        }
        return map;
    }

    private static String enc(String s) {
        try { return URLEncoder.encode(s == null ? "" : s, "UTF-8"); }
        catch (Exception e) { return ""; }
    }
    private static String orEmpty(String s) { return s == null ? "" : s; }

    // ---------- NSD (LAN discovery) ----------
    public static final class NsdAdvertiser {
        private NsdManager manager;
        private NsdManager.RegistrationListener listener;

        public void start(Context ctx, String deviceName, int port) {
            stop();
            try {
                manager = (NsdManager) ctx.getSystemService(Context.NSD_SERVICE);
                NsdServiceInfo info = new NsdServiceInfo();
                info.setServiceName(deviceName);
                info.setServiceType(NSD_TYPE);
                info.setPort(port);
                if (Build.VERSION.SDK_INT >= 21) {
                    info.setAttribute("app", "ibaatha");
                    info.setAttribute("ver", "1");
                }
                listener = new NsdManager.RegistrationListener() {
                    public void onServiceRegistered(NsdServiceInfo i) {}
                    public void onRegistrationFailed(NsdServiceInfo i, int e) {}
                    public void onServiceUnregistered(NsdServiceInfo i) {}
                    public void onUnregistrationFailed(NsdServiceInfo i, int e) {}
                };
                manager.registerService(info, NsdManager.PROTOCOL_DNS_SD, listener);
            } catch (Exception ignored) {}
        }

        public void stop() {
            try {
                if (manager != null && listener != null) manager.unregisterService(listener);
            } catch (Exception ignored) {}
            listener = null;
        }
    }

    public static final class NearbyDevice {
        public String name; public String host; public int port;
    }

    public interface NearbyCallback { void onDevices(List<NearbyDevice> devices); }

    public static final class NsdBrowser {
        private NsdManager manager;
        private NsdManager.DiscoveryListener listener;
        private final Map<String, NearbyDevice> found = new HashMap<>();
        private NearbyCallback callback;
        private final Handler main = new Handler(Looper.getMainLooper());

        public void start(Context ctx, NearbyCallback cb) {
            stop();
            callback = cb;
            found.clear();
            try {
                manager = (NsdManager) ctx.getSystemService(Context.NSD_SERVICE);
                listener = new NsdManager.DiscoveryListener() {
                    public void onDiscoveryStarted(String t) {}
                    public void onDiscoveryStopped(String t) {}
                    public void onStartDiscoveryFailed(String t, int e) {}
                    public void onStopDiscoveryFailed(String t, int e) {}
                    public void onServiceLost(NsdServiceInfo info) {
                        synchronized (found) { found.remove(info.getServiceName()); }
                        emit();
                    }
                    public void onServiceFound(NsdServiceInfo info) {
                        if (info.getServiceName().equals(Store.deviceName())) return; // ourselves
                        try {
                            manager.resolveService(info, new NsdManager.ResolveListener() {
                                public void onResolveFailed(NsdServiceInfo i, int e) {}
                                public void onServiceResolved(NsdServiceInfo i) {
                                    NearbyDevice d = new NearbyDevice();
                                    d.name = i.getServiceName();
                                    d.port = i.getPort();
                                    InetAddress host = Build.VERSION.SDK_INT >= 34
                                            ? firstHost(i) : i.getHost();
                                    if (host == null) return;
                                    d.host = host.getHostAddress();
                                    synchronized (found) { found.put(d.name, d); }
                                    emit();
                                }
                            });
                        } catch (Exception ignored) {}
                    }
                };
                manager.discoverServices(NSD_TYPE, NsdManager.PROTOCOL_DNS_SD, listener);
            } catch (Exception ignored) {}
        }

        private InetAddress firstHost(NsdServiceInfo info) {
            try {
                List<InetAddress> hosts = info.getHostAddresses();
                for (InetAddress h : hosts) if (h instanceof Inet4Address) return h;
                return hosts.isEmpty() ? null : hosts.get(0);
            } catch (Exception e) { return info.getHost(); }
        }

        private void emit() {
            final List<NearbyDevice> snapshot;
            synchronized (found) { snapshot = new ArrayList<>(found.values()); }
            main.post(new Runnable() {
                public void run() { if (callback != null) callback.onDevices(snapshot); }
            });
        }

        public void stop() {
            try {
                if (manager != null && listener != null) manager.stopServiceDiscovery(listener);
            } catch (Exception ignored) {}
            listener = null;
        }
    }

    // ---------- Wi-Fi Direct ----------
    public interface DirectCallback {
        void onPeers(List<WifiP2pDevice> peers);
        void onConnected(String groupOwnerIp, boolean isGroupOwner);
        void onError(String detail);
    }

    public static final class WifiDirect {
        private final Context ctx;
        private WifiP2pManager manager;
        private WifiP2pManager.Channel channel;
        private DirectCallback callback;
        private final Handler main = new Handler(Looper.getMainLooper());

        public WifiDirect(Context ctx) { this.ctx = ctx.getApplicationContext(); }

        public boolean init() {
            try {
                manager = (WifiP2pManager) ctx.getSystemService(Context.WIFI_P2P_SERVICE);
                if (manager == null) return false;
                channel = manager.initialize(ctx, Looper.getMainLooper(), null);
                return channel != null;
            } catch (Exception e) { return false; }
        }

        public void setCallback(DirectCallback cb) { callback = cb; }

        public void discover() {
            if (manager == null && !init()) { error("wifi direct unavailable"); return; }
            try {
                manager.discoverPeers(channel, new WifiP2pManager.ActionListener() {
                    public void onSuccess() { requestPeers(); }
                    public void onFailure(int reason) { error("discover failed " + reason); }
                });
            } catch (SecurityException e) { error("permission: " + e.getMessage()); }
        }

        public void requestPeers() {
            if (manager == null) return;
            try {
                manager.requestPeers(channel, new WifiP2pManager.PeerListListener() {
                    public void onPeersAvailable(android.net.wifi.p2p.WifiP2pDeviceList list) {
                        final List<WifiP2pDevice> peers = new ArrayList<>(list.getDeviceList());
                        main.post(new Runnable() {
                            public void run() { if (callback != null) callback.onPeers(peers); }
                        });
                    }
                });
            } catch (SecurityException e) { error("permission: " + e.getMessage()); }
        }

        public void connect(WifiP2pDevice device) {
            if (manager == null && !init()) { error("wifi direct unavailable"); return; }
            WifiP2pConfig config = new WifiP2pConfig();
            config.deviceAddress = device.deviceAddress;
            try {
                manager.connect(channel, config, new WifiP2pManager.ActionListener() {
                    public void onSuccess() { pollConnectionInfo(0); }
                    public void onFailure(int reason) { error("connect failed " + reason); }
                });
            } catch (SecurityException e) { error("permission: " + e.getMessage()); }
        }

        /** After group formation (either side), report group owner address. */
        public void pollConnectionInfo(final int attempt) {
            if (manager == null) return;
            try {
                manager.requestConnectionInfo(channel, new WifiP2pManager.ConnectionInfoListener() {
                    public void onConnectionInfoAvailable(WifiP2pInfo info) {
                        if (info != null && info.groupFormed && info.groupOwnerAddress != null) {
                            final String ip = info.groupOwnerAddress.getHostAddress();
                            final boolean owner = info.isGroupOwner;
                            main.post(new Runnable() {
                                public void run() {
                                    if (callback != null) callback.onConnected(ip, owner);
                                }
                            });
                        } else if (attempt < 20) {
                            main.postDelayed(new Runnable() {
                                public void run() { pollConnectionInfo(attempt + 1); }
                            }, 1000);
                        }
                    }
                });
            } catch (SecurityException e) { error("permission: " + e.getMessage()); }
        }

        public void stopDiscovery() {
            try { if (manager != null) manager.stopPeerDiscovery(channel, null); }
            catch (Exception ignored) {}
        }

        public void disconnect() {
            try { if (manager != null) manager.removeGroup(channel, null); }
            catch (Exception ignored) {}
        }

        private void error(final String detail) {
            main.post(new Runnable() {
                public void run() { if (callback != null) callback.onError(detail); }
            });
        }
    }

    // ---------- Local-only hotspot (receiver creates) ----------
    public interface HotspotCallback {
        void onStarted(String ssid, String password, String ip);
        void onFailed(String detail);
    }

    public static final class Hotspot {
        private WifiManager.LocalOnlyHotspotReservation reservation;

        public boolean supported() { return Build.VERSION.SDK_INT >= 26; }

        public void start(Context ctx, final HotspotCallback cb) {
            if (!supported()) { cb.onFailed("needs Android 8+"); return; }
            try {
                WifiManager wm = (WifiManager) ctx.getApplicationContext()
                        .getSystemService(Context.WIFI_SERVICE);
                wm.startLocalOnlyHotspot(new WifiManager.LocalOnlyHotspotCallback() {
                    @Override
                    public void onStarted(WifiManager.LocalOnlyHotspotReservation res) {
                        reservation = res;
                        String ssid = "", pass = "";
                        try {
                            if (Build.VERSION.SDK_INT >= 30) {
                                android.net.wifi.SoftApConfiguration cfg = res.getSoftApConfiguration();
                                ssid = cfg.getSsid();
                                pass = cfg.getPassphrase();
                            } else {
                                WifiConfiguration cfg = res.getWifiConfiguration();
                                if (cfg != null) { ssid = cfg.SSID; pass = cfg.preSharedKey; }
                            }
                        } catch (Exception ignored) {}
                        // give the AP interface a moment to get its address
                        final String fSsid = ssid, fPass = pass;
                        new Handler(Looper.getMainLooper()).postDelayed(new Runnable() {
                            public void run() { cb.onStarted(fSsid, fPass, apIp()); }
                        }, 800);
                    }
                    @Override
                    public void onFailed(int reason) {
                        cb.onFailed("hotspot failed reason=" + reason);
                    }
                }, new Handler(Looper.getMainLooper()));
            } catch (Exception e) {
                cb.onFailed(String.valueOf(e));
            }
        }

        public void stop() {
            try { if (reservation != null) reservation.close(); } catch (Exception ignored) {}
            reservation = null;
        }
    }

    // ---------- Join hotspot (sender, API 29+ specifier) ----------
    public interface JoinCallback {
        void onJoined(Network network);
        void onFailed(String detail);
    }

    private static ConnectivityManager.NetworkCallback joinCallback;

    public static void joinHotspot(Context ctx, String ssid, String pass, final JoinCallback cb) {
        if (Build.VERSION.SDK_INT < 29) {
            cb.onFailed("needs Android 10+ for in-app join; join manually from Wi-Fi settings");
            return;
        }
        try {
            WifiNetworkSpecifier.Builder builder = new WifiNetworkSpecifier.Builder().setSsid(ssid);
            if (pass != null && !pass.isEmpty()) builder.setWpa2Passphrase(pass);
            NetworkRequest request = new NetworkRequest.Builder()
                    .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                    .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                    .setNetworkSpecifier(builder.build())
                    .build();
            final ConnectivityManager cm = (ConnectivityManager)
                    ctx.getSystemService(Context.CONNECTIVITY_SERVICE);
            joinCallback = new ConnectivityManager.NetworkCallback() {
                @Override
                public void onAvailable(Network network) {
                    try { cm.bindProcessToNetwork(network); } catch (Exception ignored) {}
                    cb.onJoined(network);
                }
                @Override
                public void onUnavailable() { cb.onFailed("network unavailable / user declined"); }
                @Override
                public void onLost(Network network) {
                    try { cm.bindProcessToNetwork(null); } catch (Exception ignored) {}
                }
            };
            cm.requestNetwork(request, joinCallback, 60000);
        } catch (Exception e) {
            cb.onFailed(String.valueOf(e));
        }
    }

    public static void leaveHotspot(Context ctx) {
        try {
            ConnectivityManager cm = (ConnectivityManager)
                    ctx.getSystemService(Context.CONNECTIVITY_SERVICE);
            if (joinCallback != null) cm.unregisterNetworkCallback(joinCallback);
            cm.bindProcessToNetwork(null);
        } catch (Exception ignored) {}
        joinCallback = null;
    }

    // ---------- Bluetooth RFCOMM ----------
    public static BluetoothAdapter bluetoothAdapter() {
        try { return BluetoothAdapter.getDefaultAdapter(); } catch (Exception e) { return null; }
    }

    public static BluetoothServerSocket btListen() throws IOException {
        BluetoothAdapter adapter = bluetoothAdapter();
        if (adapter == null) throw new IOException("no bluetooth");
        return adapter.listenUsingRfcommWithServiceRecord("Ibaatha", BT_UUID);
    }

    public static BluetoothSocket btConnect(BluetoothDevice device) throws IOException {
        BluetoothAdapter adapter = bluetoothAdapter();
        if (adapter != null) {
            try { adapter.cancelDiscovery(); } catch (Exception ignored) {}
        }
        BluetoothSocket socket = device.createRfcommSocketToServiceRecord(BT_UUID);
        socket.connect();
        return socket;
    }
}
