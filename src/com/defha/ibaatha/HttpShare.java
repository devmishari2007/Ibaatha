package com.defha.ibaatha;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Browser mode: a small embedded HTTP server so any phone/iPhone/computer
 * on the same network can download shared files and upload files back,
 * without installing the app. Pure Java, host-testable.
 *
 * Honest limit: plain HTTP is NOT encrypted. The URL carries a random
 * token; use only on trusted networks. The UI says this plainly.
 */
public class HttpShare {

    public interface UploadTarget {
        OutputStream stream() throws IOException;
        void commit() throws IOException;
        void abort();
        String displayPath();
    }

    public interface UploadSink {
        UploadTarget begin(String filename, String mime) throws IOException;
    }

    public interface Events {
        void onDownload(String name);
        void onUpload(String name, long size, String path);
        void onError(String detail);
    }

    public static final class Shared {
        public String name; public long size; public String mime; public Model.Source source;
        public Shared(String name, long size, String mime, Model.Source source) {
            this.name = name; this.size = size; this.mime = mime; this.source = source;
        }
    }

    private final int requestedPort;
    private final String token;
    private final List<Shared> shared;
    private final UploadSink sink;
    private final Events events;
    private final boolean arabic;
    private final String deviceName;
    private ServerSocket server;
    private Thread thread;
    private volatile boolean running = false;

    public HttpShare(int port, String token, List<Shared> shared, UploadSink sink,
                     Events events, boolean arabic, String deviceName) {
        this.requestedPort = port;
        this.token = token;
        this.shared = shared == null ? new ArrayList<Shared>() : shared;
        this.sink = sink;
        this.events = events;
        this.arabic = arabic;
        this.deviceName = deviceName;
    }

    public synchronized void start() throws IOException {
        server = new ServerSocket(requestedPort, 16, InetAddress.getByName("0.0.0.0"));
        running = true;
        thread = new Thread(new Runnable() {
            public void run() {
                while (running) {
                    try {
                        final Socket s = server.accept();
                        Thread t = new Thread(new Runnable() {
                            public void run() { handle(s); }
                        }, "ibaatha-http-conn");
                        t.setDaemon(true);
                        t.start();
                    } catch (IOException e) {
                        if (running && events != null) events.onError(String.valueOf(e));
                    }
                }
            }
        }, "ibaatha-http");
        thread.setDaemon(true);
        thread.start();
    }

    public int port() { return server != null ? server.getLocalPort() : requestedPort; }
    public String token() { return token; }

    public synchronized void stop() {
        running = false;
        try { if (server != null) server.close(); } catch (Exception ignored) {}
    }

    private void handle(Socket socket) {
        try {
            socket.setSoTimeout(120000);
            InputStream in = new BufferedInputStream(socket.getInputStream(), 64 * 1024);
            OutputStream out = socket.getOutputStream();
            String requestLine = readLine(in);
            if (requestLine == null) { socket.close(); return; }
            String[] parts = requestLine.split(" ");
            String method = parts.length > 0 ? parts[0] : "";
            String path = parts.length > 1 ? parts[1] : "/";
            Map<String, String> headers = new HashMap<>();
            String line;
            while ((line = readLine(in)) != null && !line.isEmpty()) {
                int colon = line.indexOf(':');
                if (colon > 0) headers.put(line.substring(0, colon).trim().toLowerCase(),
                        line.substring(colon + 1).trim());
            }
            String base = "/t/" + token;
            if (!path.startsWith(base)) {
                sendHtml(out, 403, page(arabic ? "رابط غير صالح" : "Invalid link",
                        arabic ? "افتح الرابط الكامل من رمز QR في تطبيق «ابعتها»."
                               : "Open the full link from the QR code in the Ibaatha app."));
            } else if ("GET".equals(method) && (path.equals(base) || path.equals(base + "/"))) {
                sendHtml(out, 200, indexPage());
            } else if ("GET".equals(method) && path.startsWith(base + "/file/")) {
                int idx = Integer.parseInt(path.substring((base + "/file/").length()).split("[/?]")[0]);
                download(out, idx, headers.get("range"));
            } else if ("POST".equals(method) && path.startsWith(base + "/upload")) {
                upload(in, out, headers);
            } else {
                sendHtml(out, 404, page("404", arabic ? "غير موجود" : "Not found"));
            }
            out.flush();
        } catch (Exception e) {
            if (events != null) events.onError(String.valueOf(e));
        } finally {
            try { socket.close(); } catch (Exception ignored) {}
        }
    }

    private void download(OutputStream out, int idx, String range) throws IOException {
        if (idx < 0 || idx >= shared.size()) {
            sendHtml(out, 404, page("404", arabic ? "الملف غير موجود" : "File not found"));
            return;
        }
        Shared f = shared.get(idx);
        long start = 0, end = f.size - 1;
        boolean partial = false;
        if (range != null && range.startsWith("bytes=") && f.size > 0) {
            try {
                String spec = range.substring(6).split(",")[0];
                int dash = spec.indexOf('-');
                if (dash > 0) start = Long.parseLong(spec.substring(0, dash));
                if (dash >= 0 && dash < spec.length() - 1) end = Long.parseLong(spec.substring(dash + 1));
                if (start < 0) start = 0;
                if (end >= f.size) end = f.size - 1;
                partial = start > 0 || end < f.size - 1;
            } catch (Exception ignored) { start = 0; end = f.size - 1; partial = false; }
        }
        long length = f.size == 0 ? 0 : (end - start + 1);
        StringBuilder h = new StringBuilder();
        h.append(partial ? "HTTP/1.1 206 Partial Content\r\n" : "HTTP/1.1 200 OK\r\n");
        h.append("Content-Type: ").append(f.mime == null ? "application/octet-stream" : f.mime).append("\r\n");
        h.append("Content-Length: ").append(length).append("\r\n");
        h.append("Accept-Ranges: bytes\r\n");
        if (partial) h.append("Content-Range: bytes ").append(start).append('-').append(end)
                .append('/').append(f.size).append("\r\n");
        h.append("Content-Disposition: attachment; filename*=UTF-8''")
         .append(urlEncode(f.name)).append("\r\n");
        h.append("Connection: close\r\n\r\n");
        out.write(h.toString().getBytes(StandardCharsets.UTF_8));
        InputStream src = f.source.open();
        try {
            skipFully(src, start);
            byte[] buf = new byte[128 * 1024];
            long remaining = length;
            int n;
            while (remaining > 0 && (n = src.read(buf, 0, (int) Math.min(buf.length, remaining))) > 0) {
                out.write(buf, 0, n);
                remaining -= n;
            }
        } finally { src.close(); }
        if (events != null) events.onDownload(f.name);
    }

    private void upload(InputStream in, OutputStream out, Map<String, String> headers) throws IOException {
        String ctype = headers.get("content-type");
        String boundary = null;
        if (ctype != null) {
            for (String p : ctype.split(";")) {
                p = p.trim();
                if (p.startsWith("boundary=")) boundary = p.substring(9).replace("\"", "");
            }
        }
        if (boundary == null || sink == null) {
            sendHtml(out, 400, page(arabic ? "خطأ" : "Error",
                    arabic ? "طلب رفع غير صالح." : "Invalid upload request."));
            return;
        }
        long contentLength = -1;
        try { contentLength = Long.parseLong(headers.get("content-length")); } catch (Exception ignored) {}
        MultipartReader reader = new MultipartReader(in, boundary, contentLength);
        int received = 0;
        StringBuilder names = new StringBuilder();
        MultipartReader.Part part;
        while ((part = reader.nextPart()) != null) {
            if (part.filename == null || part.filename.isEmpty()) {
                part.drain();
                continue;
            }
            String filename = Model.sanitizeName(part.filename);
            if (filename.isEmpty()) filename = "file";
            UploadTarget target = sink.begin(filename, part.contentType);
            long size = 0;
            try {
                OutputStream ts = target.stream();
                size = part.copyTo(ts);
                ts.flush();
                target.commit();
                received++;
                names.append("<li>").append(esc(filename)).append(" (")
                     .append(Model.humanSize(size)).append(")</li>");
                if (events != null) events.onUpload(filename, size, target.displayPath());
            } catch (IOException e) {
                target.abort();
                throw e;
            }
        }
        String title = arabic ? "تم الاستلام" : "Received";
        String body = (arabic ? "<p>وصل " + received + " ملف إلى " + esc(deviceName) + ":</p>"
                              : "<p>" + received + " file(s) received by " + esc(deviceName) + ":</p>")
                + "<ul>" + names + "</ul>"
                + "<p><a href=\"/t/" + token + "/\">" + (arabic ? "رجوع" : "Back") + "</a></p>";
        sendHtml(out, 200, page(title, body));
    }

    // ---------- pages ----------
    private String indexPage() {
        StringBuilder rows = new StringBuilder();
        for (int i = 0; i < shared.size(); i++) {
            Shared f = shared.get(i);
            rows.append("<div class=\"row\"><div class=\"info\"><div class=\"name\">")
                .append(esc(f.name)).append("</div><div class=\"size\">")
                .append(Model.humanSize(f.size)).append("</div></div>")
                .append("<a class=\"btn\" href=\"/t/").append(token).append("/file/").append(i)
                .append("\">").append(arabic ? "تنزيل" : "Download").append("</a></div>");
        }
        if (shared.isEmpty()) {
            rows.append("<p class=\"muted\">")
                .append(arabic ? "لا ملفات مشتركة للتنزيل الآن. ارفع ملفاتك من الأسفل."
                               : "No files shared for download right now. Upload below.")
                .append("</p>");
        }
        String body = "<p class=\"muted\">"
                + (arabic ? "متصل بـ " + esc(deviceName) + " بدون إنترنت عبر الشبكة المحلية."
                          : "Connected to " + esc(deviceName) + " over the local network, no internet.")
                + "</p>" + rows
                + "<h2>" + (arabic ? "رفع ملفات إلى الهاتف" : "Upload files to the phone") + "</h2>"
                + "<form method=\"post\" enctype=\"multipart/form-data\" action=\"/t/" + token + "/upload\">"
                + "<input type=\"file\" name=\"files\" multiple required>"
                + "<button class=\"btn big\" type=\"submit\">" + (arabic ? "رفع" : "Upload") + "</button></form>"
                + "<p class=\"warn\">"
                + (arabic ? "تنبيه: هذا الاتصال داخل الشبكة المحلية وغير مشفّر (HTTP). استخدمه على شبكة تثق بها فقط."
                          : "Note: this local connection is not encrypted (HTTP). Use it only on a network you trust.")
                + "</p>";
        return page(arabic ? "ابعتها" : "Ibaatha", body);
    }

    private String page(String title, String bodyHtml) {
        String dir = arabic ? "rtl" : "ltr";
        String lang = arabic ? "ar" : "en";
        return "<!DOCTYPE html><html lang=\"" + lang + "\" dir=\"" + dir + "\"><head>"
                + "<meta charset=\"utf-8\"><meta name=\"viewport\" content=\"width=device-width,initial-scale=1\">"
                + "<title>" + esc(title) + " — " + (arabic ? "ابعتها" : "Ibaatha") + "</title><style>"
                + "body{font-family:system-ui,sans-serif;background:#0f1220;color:#eef1ff;margin:0;padding:20px}"
                + ".card{max-width:640px;margin:24px auto;background:#1a1f36;border-radius:20px;padding:24px}"
                + "h1{margin:0 0 8px;font-size:28px}h2{font-size:19px;margin:26px 0 10px}"
                + ".muted{color:#a7aed1}.warn{color:#ffcf87;font-size:14px;line-height:1.7}"
                + ".row{display:flex;align-items:center;gap:12px;background:#232949;border-radius:14px;padding:14px;margin:10px 0}"
                + ".info{flex:1;min-width:0}.name{font-weight:700;word-break:break-all}.size{color:#a7aed1;font-size:13px;margin-top:2px}"
                + ".btn{background:#6c5cff;color:#fff;border:0;border-radius:12px;padding:10px 18px;text-decoration:none;font-weight:700;cursor:pointer}"
                + ".big{width:100%;padding:14px;margin-top:12px;font-size:17px}"
                + "input[type=file]{width:100%;background:#232949;border-radius:12px;padding:14px;box-sizing:border-box;color:#eef1ff}"
                + "a{color:#9d8fff}li{margin:6px 0}"
                + "</style></head><body><div class=\"card\"><h1>" + esc(title) + "</h1>"
                + bodyHtml + "</div></body></html>";
    }

    private void sendHtml(OutputStream out, int code, String html) throws IOException {
        byte[] body = html.getBytes(StandardCharsets.UTF_8);
        String h = "HTTP/1.1 " + code + " \r\nContent-Type: text/html; charset=utf-8\r\n"
                + "Content-Length: " + body.length + "\r\nConnection: close\r\n\r\n";
        out.write(h.getBytes(StandardCharsets.UTF_8));
        out.write(body);
    }

    static String esc(String s) {
        if (s == null) return "";
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
                .replace("\"", "&quot;");
    }

    static String urlEncode(String s) {
        try {
            return java.net.URLEncoder.encode(s, "UTF-8").replace("+", "%20");
        } catch (Exception e) { return "file"; }
    }

    static String readLine(InputStream in) throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        int c;
        boolean any = false;
        while ((c = in.read()) >= 0) {
            any = true;
            if (c == '\n') break;
            if (c != '\r') bos.write(c);
            if (bos.size() > 16384) throw new IOException("line too long");
        }
        if (!any && bos.size() == 0) return null;
        return new String(bos.toByteArray(), StandardCharsets.UTF_8);
    }

    static void skipFully(InputStream in, long n) throws IOException {
        long remaining = n;
        byte[] buf = new byte[8192];
        while (remaining > 0) {
            long skipped = in.skip(remaining);
            if (skipped <= 0) {
                int r = in.read(buf, 0, (int) Math.min(buf.length, remaining));
                if (r < 0) break;
                skipped = r;
            }
            remaining -= skipped;
        }
    }

    /** Streaming multipart/form-data reader; never holds a whole file in memory. */
    static final class MultipartReader {
        private final InputStream in;
        private final byte[] delimiter;      // "\r\n--boundary"
        private final byte[] firstDelimiter; // "--boundary"
        private long remaining;              // content-length budget, -1 unknown
        private final ByteArrayOutputStream pending = new ByteArrayOutputStream();
        private boolean started = false;
        private boolean finished = false;

        MultipartReader(InputStream in, String boundary, long contentLength) {
            this.in = in;
            this.delimiter = ("\r\n--" + boundary).getBytes(StandardCharsets.UTF_8);
            this.firstDelimiter = ("--" + boundary).getBytes(StandardCharsets.UTF_8);
            this.remaining = contentLength;
        }

        final class Part {
            String filename;
            String contentType = "application/octet-stream";
            long copyTo(OutputStream out) throws IOException {
                return streamBody(out);
            }
            void drain() throws IOException { streamBody(null); }
        }

        Part nextPart() throws IOException {
            if (finished) return null;
            if (!started) {
                // skip preamble up to first "--boundary"
                if (!skipUntil(firstDelimiter)) { finished = true; return null; }
                started = true;
            }
            // after a delimiter: either "--" (end) or "\r\n" then part headers
            int b1 = readByte(), b2 = readByte();
            if (b1 == '-' && b2 == '-') { finished = true; return null; }
            if (b1 == '\r' && b2 == '\n') {
                // headers follow
            } else if (b1 < 0) {
                finished = true; return null;
            } else {
                // tolerate missing CRLF: push back conceptually by treating as header start
                pending.write(b1);
                if (b2 >= 0) pending.write(b2);
            }
            Part part = new Part();
            String line;
            while ((line = readHeaderLine()) != null && !line.isEmpty()) {
                String lower = line.toLowerCase();
                if (lower.startsWith("content-disposition:")) {
                    part.filename = extractParam(line, "filename");
                } else if (lower.startsWith("content-type:")) {
                    part.contentType = line.substring(line.indexOf(':') + 1).trim();
                }
            }
            if (part.filename != null) {
                try { part.filename = URLDecoder.decode(part.filename, "UTF-8"); }
                catch (Exception ignored) {}
                // browsers may send full paths; keep base name only
                int slash = Math.max(part.filename.lastIndexOf('/'), part.filename.lastIndexOf('\\'));
                if (slash >= 0) part.filename = part.filename.substring(slash + 1);
            }
            return part;
        }

        private String extractParam(String line, String key) {
            String needle = key + "=\"";
            int i = line.indexOf(needle);
            if (i < 0) {
                needle = key + "=";
                i = line.indexOf(needle);
                if (i < 0) return null;
                int start = i + needle.length();
                int end = line.indexOf(';', start);
                return (end < 0 ? line.substring(start) : line.substring(start, end)).trim();
            }
            int start = i + needle.length();
            int end = line.indexOf('"', start);
            return end < 0 ? line.substring(start) : line.substring(start, end);
        }

        private int readByte() throws IOException {
            if (pending.size() > 0) {
                byte[] p = pending.toByteArray();
                pending.reset();
                if (p.length > 1) pending.write(p, 1, p.length - 1);
                return p[0] & 0xff;
            }
            if (remaining == 0) return -1;
            int c = in.read();
            if (c >= 0 && remaining > 0) remaining--;
            return c;
        }

        private String readHeaderLine() throws IOException {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            int c;
            boolean any = false;
            while ((c = readByte()) >= 0) {
                any = true;
                if (c == '\n') break;
                if (c != '\r') bos.write(c);
                if (bos.size() > 16384) throw new IOException("part header too long");
            }
            if (!any && bos.size() == 0) return null;
            return new String(bos.toByteArray(), StandardCharsets.UTF_8);
        }

        private boolean skipUntil(byte[] needle) throws IOException {
            int matched = 0;
            int c;
            while ((c = readByte()) >= 0) {
                if (c == (needle[matched] & 0xff)) {
                    matched++;
                    if (matched == needle.length) return true;
                } else {
                    matched = (c == (needle[0] & 0xff)) ? 1 : 0;
                }
            }
            return false;
        }

        /** Streams part body to out (or discards) until "\r\n--boundary". Returns bytes written. */
        private long streamBody(OutputStream out) throws IOException {
            long written = 0;
            byte[] buf = new byte[64 * 1024];
            ByteArrayOutputStream carry = new ByteArrayOutputStream();
            if (pending.size() > 0) {
                carry.write(pending.toByteArray());
                pending.reset();
            }
            while (true) {
                int want = buf.length;
                if (remaining >= 0) {
                    if (remaining == 0 && carry.size() == 0) return written;
                    want = (int) Math.min(want, Math.max(remaining, 0));
                }
                int n = want == 0 ? -1 : in.read(buf, 0, want);
                if (n > 0 && remaining > 0) remaining -= n;
                if (n < 0) {
                    // stream ended; flush carry minus possible partial delimiter tail
                    byte[] data = carry.toByteArray();
                    int idx = indexOf(data, delimiter);
                    int emit = idx >= 0 ? idx : data.length;
                    if (out != null && emit > 0) { out.write(data, 0, emit); written += emit; }
                    finished = true;
                    return written;
                }
                carry.write(buf, 0, n);
                byte[] data = carry.toByteArray();
                int idx = indexOf(data, delimiter);
                if (idx >= 0) {
                    if (out != null && idx > 0) { out.write(data, 0, idx); written += idx; }
                    // keep bytes after delimiter for nextPart()
                    pending.reset();
                    int after = idx + delimiter.length;
                    if (after < data.length) pending.write(data, after, data.length - after);
                    return written;
                }
                // emit everything except a tail that could be a partial delimiter
                int safe = data.length - delimiter.length;
                if (safe > 0) {
                    if (out != null) { out.write(data, 0, safe); written += safe; }
                    carry.reset();
                    carry.write(data, safe, data.length - safe);
                }
            }
        }

        private static int indexOf(byte[] hay, byte[] needle) {
            outer:
            for (int i = 0; i + needle.length <= hay.length; i++) {
                for (int j = 0; j < needle.length; j++) {
                    if (hay[i + j] != needle[j]) continue outer;
                }
                return i;
            }
            return -1;
        }
    }
}
