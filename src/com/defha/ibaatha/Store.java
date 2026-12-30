package com.defha.ibaatha;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;
import org.json.JSONArray;
import org.json.JSONObject;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/** Settings, history, trusted/recent devices. All on-device only. */
public final class Store {
    private Store() {}
    private static SharedPreferences prefs;

    public static void init(Context ctx) {
        prefs = ctx.getSharedPreferences("ibaatha", Context.MODE_PRIVATE);
        I18n.arabic = !"en".equals(prefs.getString("lang", "ar"));
    }

    public static boolean firstRun() { return !prefs.contains("lang"); }
    public static void setLang(String lang) {
        prefs.edit().putString("lang", lang).apply();
        I18n.arabic = !"en".equals(lang);
    }
    public static String lang() { return prefs.getString("lang", "ar"); }

    public static String deviceId() {
        String id = prefs.getString("device_id", null);
        if (id == null) {
            id = UUID.randomUUID().toString();
            prefs.edit().putString("device_id", id).apply();
        }
        return id;
    }

    public static String deviceName() {
        String n = prefs.getString("device_name", null);
        if (n == null || n.trim().isEmpty()) {
            n = Build.MANUFACTURER + " " + Build.MODEL;
        }
        return n;
    }
    public static void setDeviceName(String n) { prefs.edit().putString("device_name", n.trim()).apply(); }

    public static int theme() { return prefs.getInt("theme", 0); } // 0 system 1 light 2 dark
    public static void setTheme(int t) { prefs.edit().putInt("theme", t).apply(); }

    public static int conflictPolicy() { return prefs.getInt("conflict", Model.CONFLICT_KEEP_BOTH); }
    public static void setConflictPolicy(int p) { prefs.edit().putInt("conflict", p).apply(); }

    public static boolean trustedEnabled() { return prefs.getBoolean("trusted_on", false); }
    public static void setTrustedEnabled(boolean on) { prefs.edit().putBoolean("trusted_on", on).apply(); }
    public static boolean encryptionOn() { return prefs.getBoolean("encryption", true); }
    public static void setEncryptionOn(boolean on) { prefs.edit().putBoolean("encryption", on).apply(); }

    // ---- trusted devices ----
    public static boolean isTrusted(String deviceId) {
        if (!trustedEnabled() || deviceId == null) return false;
        return prefs.getStringSet("trusted_ids", new java.util.HashSet<String>()).contains(deviceId);
    }
    public static void addTrusted(String deviceId, String name) {
        java.util.Set<String> ids = new java.util.HashSet<>(
                prefs.getStringSet("trusted_ids", new java.util.HashSet<String>()));
        ids.add(deviceId);
        prefs.edit().putStringSet("trusted_ids", ids)
                .putString("trusted_name_" + deviceId, name).apply();
    }
    public static List<String[]> trustedList() {
        List<String[]> out = new ArrayList<>();
        for (String id : prefs.getStringSet("trusted_ids", new java.util.HashSet<String>())) {
            out.add(new String[]{id, prefs.getString("trusted_name_" + id, id)});
        }
        return out;
    }
    public static void removeTrusted(String deviceId) {
        java.util.Set<String> ids = new java.util.HashSet<>(
                prefs.getStringSet("trusted_ids", new java.util.HashSet<String>()));
        ids.remove(deviceId);
        prefs.edit().putStringSet("trusted_ids", ids).apply();
    }

    // ---- recent devices ----
    public static final class Recent {
        public String deviceId, name, host, method;
        public int port;
        public boolean favorite;
        public long lastUsed;
    }

    public static List<Recent> recents() {
        List<Recent> out = new ArrayList<>();
        try {
            JSONArray arr = new JSONArray(prefs.getString("recents", "[]"));
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.getJSONObject(i);
                Recent r = new Recent();
                r.deviceId = o.optString("id"); r.name = o.optString("name");
                r.host = o.optString("host"); r.port = o.optInt("port");
                r.method = o.optString("method"); r.favorite = o.optBoolean("fav");
                r.lastUsed = o.optLong("ts");
                out.add(r);
            }
        } catch (Exception ignored) {}
        java.util.Collections.sort(out, new java.util.Comparator<Recent>() {
            public int compare(Recent a, Recent b) {
                if (a.favorite != b.favorite) return a.favorite ? -1 : 1;
                return Long.compare(b.lastUsed, a.lastUsed);
            }
        });
        return out;
    }

    public static void addRecent(String deviceId, String name, String host, int port, String method) {
        if (host == null || host.isEmpty()) return;
        List<Recent> list = recents();
        Recent found = null;
        for (Recent r : list) {
            if (r.host.equals(host) && r.port == port) { found = r; break; }
        }
        if (found == null) { found = new Recent(); list.add(0, found); }
        found.deviceId = deviceId == null ? "" : deviceId;
        found.name = name == null ? host : name;
        found.host = host; found.port = port; found.method = method;
        found.lastUsed = System.currentTimeMillis();
        while (list.size() > 20) list.remove(list.size() - 1);
        saveRecents(list);
    }

    public static void toggleFavorite(Recent target) {
        List<Recent> list = recents();
        for (Recent r : list) {
            if (r.host.equals(target.host) && r.port == target.port) r.favorite = !r.favorite;
        }
        saveRecents(list);
    }

    private static void saveRecents(List<Recent> list) {
        try {
            JSONArray arr = new JSONArray();
            for (Recent r : list) {
                JSONObject o = new JSONObject();
                o.put("id", r.deviceId); o.put("name", r.name); o.put("host", r.host);
                o.put("port", r.port); o.put("method", r.method);
                o.put("fav", r.favorite); o.put("ts", r.lastUsed);
                arr.put(o);
            }
            prefs.edit().putString("recents", arr.toString()).apply();
        } catch (Exception ignored) {}
    }

    // ---- history ----
    public static final class HistoryEntry {
        public long id;
        public String direction;   // sent / received
        public String name;
        public String path;        // display path or uri
        public String uri;         // content uri when known
        public long size;
        public String mime;
        public int kind;
        public String peer;
        public String method;
        public long ts;
        public boolean ok;
        public String groupId = "";
    }

    public static void addHistory(HistoryEntry e) {
        List<HistoryEntry> list = history();
        e.id = System.currentTimeMillis() * 1000 + (list.size() % 1000);
        list.add(0, e);
        while (list.size() > 300) list.remove(list.size() - 1);
        saveHistory(list);
    }

    public static List<HistoryEntry> history() {
        List<HistoryEntry> out = new ArrayList<>();
        try {
            JSONArray arr = new JSONArray(prefs.getString("history", "[]"));
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.getJSONObject(i);
                HistoryEntry e = new HistoryEntry();
                e.id = o.optLong("id"); e.direction = o.optString("dir");
                e.name = o.optString("name"); e.path = o.optString("path");
                e.uri = o.optString("uri"); e.size = o.optLong("size");
                e.mime = o.optString("mime"); e.kind = o.optInt("kind");
                e.peer = o.optString("peer"); e.method = o.optString("method");
                e.ts = o.optLong("ts"); e.ok = o.optBoolean("ok", true);
                e.groupId = o.optString("group");
                out.add(e);
            }
        } catch (Exception ignored) {}
        return out;
    }

    public static void deleteHistory(long id) {
        List<HistoryEntry> list = history();
        for (int i = list.size() - 1; i >= 0; i--) if (list.get(i).id == id) list.remove(i);
        saveHistory(list);
    }

    private static void saveHistory(List<HistoryEntry> list) {
        try {
            JSONArray arr = new JSONArray();
            for (HistoryEntry e : list) {
                JSONObject o = new JSONObject();
                o.put("id", e.id); o.put("dir", e.direction); o.put("name", e.name);
                o.put("path", e.path); o.put("uri", e.uri); o.put("size", e.size);
                o.put("mime", e.mime); o.put("kind", e.kind); o.put("peer", e.peer);
                o.put("method", e.method); o.put("ts", e.ts); o.put("ok", e.ok);
                o.put("group", e.groupId);
                arr.put(o);
            }
            prefs.edit().putString("history", arr.toString()).apply();
        } catch (Exception ignored) {}
    }

    // ---- incomplete (.part) display metadata ----
    public static void putPartMeta(String partKey, String name, long totalSize, String peer) {
        prefs.edit().putString("part_" + partKey, name + "\n" + totalSize + "\n" + peer).apply();
    }
    public static String[] partMeta(String partKey) {
        String v = prefs.getString("part_" + partKey, null);
        return v == null ? null : v.split("\n", -1);
    }
    public static void removePartMeta(String partKey) {
        prefs.edit().remove("part_" + partKey).apply();
    }
}
