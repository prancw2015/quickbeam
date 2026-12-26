package com.quickbeam.share;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Lightweight local HTTP server allowing any iPhone, Android, Windows PC, or Mac
 * on the same Wi-Fi/Hotspot to download queued files AND upload files back right
 * from the web browser — no app install needed on the other device!
 */
public class WebShareServer {

    public static final int DEFAULT_PORT = 8080;

    public interface FileProvider {
        List<TransferProtocol.FileMeta> getFiles();
        InputStream openFile(int index) throws IOException;
        TransferProtocol.FileMeta getSelfApkMeta();
        InputStream openSelfApk() throws IOException;
        OutputStream openUploadSink(String fileName, String mimeType) throws IOException;
        void onUploadDone(String fileName, long bytes, boolean success);
        void onDownloadEvent(String fileName, long bytes);
        String getDeviceName();
    }

    private final FileProvider provider;
    private volatile int port = DEFAULT_PORT;
    private volatile boolean running;
    private volatile String sharedText = "";
    private ServerSocket serverSocket;
    private ExecutorService pool;
    private Thread acceptThread;

    public WebShareServer(FileProvider provider) {
        this.provider = provider;
    }

    public int getPort() {
        return port;
    }

    public boolean isRunning() {
        return running;
    }

    public synchronized boolean start() {
        if (running) return true;
        int[] candidates = new int[]{DEFAULT_PORT, 8081, 8888, 0};
        for (int p : candidates) {
            try {
                ServerSocket ss = new ServerSocket();
                ss.setReuseAddress(true);
                ss.bind(new InetSocketAddress(p));
                serverSocket = ss;
                port = ss.getLocalPort();
                running = true;
                break;
            } catch (IOException ignored) {
            }
        }
        if (!running) return false;

        pool = Executors.newFixedThreadPool(4);
        acceptThread = new Thread(this::acceptLoop, "qb-http-accept");
        acceptThread.start();
        return true;
    }

    public synchronized void stop() {
        running = false;
        if (serverSocket != null) {
            try { serverSocket.close(); } catch (Exception ignored) {}
            serverSocket = null;
        }
        if (pool != null) {
            pool.shutdownNow();
            pool = null;
        }
    }

    private void acceptLoop() {
        while (running) {
            try {
                final Socket s = serverSocket.accept();
                if (pool != null) {
                    pool.execute(() -> handleClient(s));
                }
            } catch (Exception e) {
                if (!running) break;
            }
        }
    }

    private void handleClient(Socket socket) {
        try {
            TransferProtocol.tuneSocket(socket);
            BufferedInputStream in = new BufferedInputStream(socket.getInputStream(), 64 * 1024);
            BufferedOutputStream out = new BufferedOutputStream(socket.getOutputStream(), 128 * 1024);

            String requestLine = readLine(in);
            if (requestLine == null || requestLine.isEmpty()) return;

            String[] reqParts = requestLine.split(" ");
            if (reqParts.length < 2) return;
            String method = reqParts[0].toUpperCase(Locale.US);
            String fullPath = reqParts[1];

            long contentLength = -1;
            String contentType = "application/octet-stream";
            String rangeHeader = null;
            String headerLine;
            while ((headerLine = readLine(in)) != null && !headerLine.isEmpty()) {
                String lower = headerLine.toLowerCase(Locale.US);
                if (lower.startsWith("content-length:")) {
                    try { contentLength = Long.parseLong(headerLine.substring(15).trim()); } catch (NumberFormatException ignored) {}
                } else if (lower.startsWith("content-type:")) {
                    contentType = headerLine.substring(13).trim();
                } else if (lower.startsWith("range:")) {
                    rangeHeader = headerLine.substring(6).trim();
                }
            }

            String path = fullPath;
            String query = "";
            int qIdx = fullPath.indexOf('?');
            if (qIdx >= 0) {
                path = fullPath.substring(0, qIdx);
                query = fullPath.substring(qIdx + 1);
            }

            if ("GET".equals(method) && "/".equals(path)) {
                serveHomePage(out);
            } else if ("GET".equals(method) && "/app.apk".equals(path)) {
                serveSelfApk(out);
            } else if ("GET".equals(method) && "/text".equals(path)) {
                sendText(out, 200, "OK", "text/plain; charset=utf-8", sharedText);
            } else if ("POST".equals(method) && "/text".equals(path)) {
                handleSharedTextUpload(in, out, contentLength);
            } else if ("GET".equals(method) && path.startsWith("/file/")) {
                int idx = -1;
                try { idx = Integer.parseInt(path.substring(6)); } catch (NumberFormatException ignored) {}
                serveFileDownload(out, idx, rangeHeader);
            } else if ("POST".equals(method) && "/upload".equals(path)) {
                String fileName = extractQueryParam(query, "name");
                if (fileName == null || fileName.isEmpty()) fileName = "upload_" + System.currentTimeMillis();
                fileName = TransferProtocol.sanitizeFileName(fileName);
                handleUpload(in, out, fileName, contentType, contentLength);
            } else {
                sendText(out, 404, "Not Found", "text/plain; charset=utf-8", "Not Found");
            }
        } catch (Exception ignored) {
        } finally {
            try { socket.close(); } catch (Exception ignored) {}
        }
    }

    private void serveHomePage(OutputStream out) throws IOException {
        List<TransferProtocol.FileMeta> files = provider.getFiles();
        String devName = esc(provider.getDeviceName());

        StringBuilder html = new StringBuilder(8192);
        html.append("<!DOCTYPE html><html lang=\"ar\" dir=\"rtl\"><head><meta charset=\"utf-8\">")
                .append("<meta name=\"viewport\" content=\"width=device-width,initial-scale=1\">")
                .append("<title>نقل سريع - ").append(devName).append("</title>")
                .append("<style>")
                .append("body{font-family:system-ui,-apple-system,sans-serif;background:#0b1220;color:#f8fafc;margin:0;padding:18px;line-height:1.5}")
                .append(".wrap{max-width:680px;margin:auto}")
                .append(".hero{background:linear-gradient(135deg,#059669,#0d9488);padding:20px;border-radius:18px;margin-bottom:16px}")
                .append(".hero h1{margin:0 0 4px;font-size:22px}.hero p{margin:0;font-size:13px;opacity:.92}")
                .append(".card{background:#131f33;border:1px solid #243550;border-radius:16px;padding:16px;margin-bottom:14px}")
                .append("h2{margin:0 0 12px;font-size:16px}")
                .append(".item{display:flex;align-items:center;justify-content:space-between;gap:10px;padding:11px;background:#1a2942;border-radius:12px;margin-bottom:8px}")
                .append(".meta{min-width:0;flex:1}.name{font-weight:700;font-size:14px;overflow:hidden;text-overflow:ellipsis;white-space:nowrap}")
                .append(".sz{font-size:12px;color:#94a3b8}")
                .append("a.btn,button.btn{background:#10b981;color:#fff;text-decoration:none;border:0;border-radius:10px;padding:9px 14px;font-weight:700;font-size:13px;cursor:pointer;white-space:nowrap}")
                .append("button.btn2{background:#2563eb;width:100%;padding:12px;margin-top:8px}")
                .append("input[type=file]{width:100%;color:#cbd5e1;background:#1a2942;padding:10px;border-radius:10px;box-sizing:border-box}")
                .append("#st{margin-top:10px;font-size:13px;color:#6ee7b7}")
                .append(".bar{height:8px;background:#1e293b;border-radius:99px;overflow:hidden;margin-top:8px;display:none}")
                .append(".fill{height:100%;background:#10b981;width:0%}")
                .append("</style></head><body><div class=\"wrap\">");

        html.append("<div class=\"hero\"><h1>⚡ نقل سريع (QuickBeam)</h1>")
                .append("<p>متصل مباشرة مع: <b>").append(devName).append("</b> • سرعة الشبكة المحلية بدون إنترنت</p></div>");

        if (NetworkUtils.isVpnActive()) {
            html.append("<div class=\"card\" style=\"border-color:#f59e0b;background:#3b2606\">")
                    .append("<b>⚠️ تم اكتشاف VPN نشط</b><div class=\"sz\" style=\"color:#fde68a;margin-top:4px\">")
                    .append("قد يمنع الـ VPN ظهور الأجهزة في البحث التلقائي. يمكنك استخدام هذا الرابط المباشر أو إيقاف الـ VPN مؤقتاً.</div></div>");
        }

        TransferProtocol.FileMeta selfApk = provider.getSelfApkMeta();
        if (selfApk != null && selfApk.sizeBytes > 0) {
            html.append("<div class=\"card\" style=\"border-color:#059669;background:#0d2622\">")
                    .append("<div class=\"item\" style=\"background:transparent;padding:0;margin:0\">")
                    .append("<div class=\"meta\"><div class=\"name\">📲 تطبيق نقل سريع للأندرويد (APK)</div>")
                    .append("<div class=\"sz\">").append(esc(selfApk.name)).append(" • ")
                    .append(esc(TransferFile.formatBytes(selfApk.sizeBytes))).append("</div></div>")
                    .append("<a class=\"btn\" href=\"/app.apk\">تحميل التطبيق</a></div></div>");
        }

        html.append("<div class=\"card\"><h2>📥 الملفات الجاهزة للتحميل (").append(files.size()).append(")</h2>");
        if (files.isEmpty()) {
            html.append("<p style=\"color:#94a3b8;font-size:13px;margin:0\">لا توجد ملفات محددة للإرسال حاليًا على الهاتف. يمكنك رفع ملفات من هذا الجهاز إلى الهاتف بالأسفل.</p>");
        } else {
            for (int i = 0; i < files.size(); i++) {
                TransferProtocol.FileMeta m = files.get(i);
                html.append("<div class=\"item\"><div class=\"meta\"><div class=\"name\">")
                        .append(esc(m.name)).append("</div><div class=\"sz\">")
                        .append(esc(TransferFile.formatBytes(m.sizeBytes))).append(" • يدعم الاستكمال</div></div>")
                        .append("<a class=\"btn\" href=\"/file/").append(i).append("\">تحميل</a></div>");
            }
        }
        html.append("</div>");

        html.append("<div class=\"card\"><h2>📤 إرسال ملفات إلى الهاتف</h2>")
                .append("<input id=\"f\" type=\"file\" multiple>")
                .append("<button class=\"btn btn2\" onclick=\"sendFiles()\">إرسال الملفات الآن</button>")
                .append("<div class=\"bar\" id=\"bar\"><div class=\"fill\" id=\"fill\"></div></div>")
                .append("<div id=\"st\"></div></div>");

        html.append("<div class=\"card\"><h2>📋 مشاركة نص أو رابط سريع (Clipboard Sync)</h2>")
                .append("<textarea id=\"txt\" rows=\"3\" placeholder=\"اكتب نصاً أو رابطاً لمشاركته فوراً بين الأجهزة...\" style=\"width:100%;box-sizing:border-box;background:#1a2942;color:#f8fafc;border:1px solid #243550;border-radius:10px;padding:10px;font-family:inherit;resize:vertical\">")
                .append(esc(sharedText)).append("</textarea>")
                .append("<div style=\"display:flex;gap:8px;margin-top:8px\">")
                .append("<button class=\"btn\" style=\"flex:1\" onclick=\"saveText()\">حفظ / إرسال النص</button>")
                .append("<button class=\"btn\" style=\"flex:1;background:#334155\" onclick=\"copyText()\">نسخ</button>")
                .append("<button class=\"btn\" style=\"background:#334155\" onclick=\"refreshText()\">تحديث</button>")
                .append("</div><div id=\"tst\" class=\"sz\" style=\"margin-top:6px;color:#6ee7b7\"></div></div></div>");

        html.append("<script>")
                .append("async function sendFiles(){")
                .append("const inp=document.getElementById('f');const st=document.getElementById('st');")
                .append("const bar=document.getElementById('bar');const fill=document.getElementById('fill');")
                .append("if(!inp.files.length){st.textContent='اختر ملفًا واحدًا على الأقل.';return;}")
                .append("bar.style.display='block';")
                .append("for(let i=0;i<inp.files.length;i++){")
                .append("const file=inp.files[i];st.textContent='جارٍ إرسال '+(i+1)+'/'+inp.files.length+': '+file.name;")
                .append("await new Promise((res,rej)=>{")
                .append("const xhr=new XMLHttpRequest();xhr.open('POST','/upload?name='+encodeURIComponent(file.name),true);")
                .append("xhr.setRequestHeader('Content-Type',file.type||'application/octet-stream');")
                .append("xhr.upload.onprogress=e=>{if(e.lengthComputable){fill.style.width=Math.round(e.loaded*100/e.total)+'%';}};")
                .append("xhr.onload=()=>{if(xhr.status===200)res();else rej(new Error(xhr.statusText));};")
                .append("xhr.onerror=()=>rej(new Error('network'));xhr.send(file);});}")
                .append("fill.style.width='100%';st.textContent='✅ تم إرسال كل الملفات وحفظها في Downloads/QuickBeam!';inp.value='';}")
                .append("async function saveText(){const t=document.getElementById('txt').value;const st=document.getElementById('tst');")
                .append("const r=await fetch('/text',{method:'POST',headers:{'Content-Type':'text/plain; charset=utf-8'},body:t});")
                .append("st.textContent=r.ok?'✅ تم حفظ النص ومتاح على كل الأجهزة!':'تعذر الحفظ';}")
                .append("async function refreshText(){const r=await fetch('/text');if(r.ok){document.getElementById('txt').value=await r.text();document.getElementById('tst').textContent='تم التحديث';}}")
                .append("async function copyText(){const el=document.getElementById('txt');el.select();try{await navigator.clipboard.writeText(el.value);}catch(e){document.execCommand('copy');}document.getElementById('tst').textContent='تم النسخ';}")
                .append("</script></body></html>");

        sendText(out, 200, "OK", "text/html; charset=utf-8", html.toString());
    }

    private void handleSharedTextUpload(InputStream in, OutputStream out, long contentLength) throws IOException {
        if (contentLength < 0 || contentLength > 128 * 1024) {
            sendText(out, 400, "Bad Request", "text/plain; charset=utf-8", "Invalid text length");
            return;
        }
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        byte[] buf = new byte[4096];
        long remaining = contentLength;
        while (remaining > 0) {
            int n = in.read(buf, 0, (int) Math.min(buf.length, remaining));
            if (n == -1) break;
            baos.write(buf, 0, n);
            remaining -= n;
        }
        sharedText = new String(baos.toByteArray(), StandardCharsets.UTF_8);
        sendText(out, 200, "OK", "text/plain; charset=utf-8", "OK");
    }

    private void serveFileDownload(OutputStream out, int index, String rangeHeader) throws IOException {
        List<TransferProtocol.FileMeta> files = provider.getFiles();
        if (index < 0 || index >= files.size()) {
            sendText(out, 404, "Not Found", "text/plain; charset=utf-8", "File not found");
            return;
        }
        TransferProtocol.FileMeta m = files.get(index);
        String encodedName = URLEncoder.encode(m.name, "UTF-8").replace("+", "%20");
        String asciiFallback = m.name.replaceAll("[^\\x20-\\x7E]", "_").replace("\"", "");

        long total = m.sizeBytes;
        long start = 0;
        long end = total - 1;
        boolean partial = false;

        if (rangeHeader != null && rangeHeader.toLowerCase(Locale.US).startsWith("bytes=") && total > 0) {
            String spec = rangeHeader.substring(6).trim();
            int comma = spec.indexOf(',');
            if (comma > 0) spec = spec.substring(0, comma).trim();
            int dash = spec.indexOf('-');
            if (dash >= 0) {
                try {
                    String sPart = spec.substring(0, dash).trim();
                    String ePart = spec.substring(dash + 1).trim();
                    if (!sPart.isEmpty()) {
                        start = Long.parseLong(sPart);
                        end = ePart.isEmpty() ? (total - 1) : Long.parseLong(ePart);
                    } else if (!ePart.isEmpty()) {
                        long suffix = Long.parseLong(ePart);
                        start = Math.max(0, total - suffix);
                        end = total - 1;
                    }
                    if (start >= 0 && start < total && end >= start) {
                        end = Math.min(end, total - 1);
                        partial = true;
                    } else {
                        String err = "HTTP/1.1 416 Range Not Satisfiable\r\n"
                                + "Content-Range: bytes */" + total + "\r\n"
                                + "Connection: close\r\n\r\n";
                        out.write(err.getBytes(StandardCharsets.US_ASCII));
                        out.flush();
                        return;
                    }
                } catch (NumberFormatException ignored) {
                    start = 0;
                    end = total - 1;
                    partial = false;
                }
            }
        }

        long lengthToSend = total > 0 ? (end - start + 1) : 0;
        StringBuilder headers = new StringBuilder();
        headers.append(partial ? "HTTP/1.1 206 Partial Content\r\n" : "HTTP/1.1 200 OK\r\n")
                .append("Content-Type: ").append(m.mimeType).append("\r\n")
                .append("Accept-Ranges: bytes\r\n")
                .append("Content-Length: ").append(lengthToSend).append("\r\n");
        if (partial) {
            headers.append("Content-Range: bytes ").append(start).append("-").append(end).append("/").append(total).append("\r\n");
        }
        headers.append("Content-Disposition: attachment; filename=\"").append(asciiFallback)
                .append("\"; filename*=UTF-8''").append(encodedName).append("\r\n")
                .append("Connection: close\r\n\r\n");
        out.write(headers.toString().getBytes(StandardCharsets.US_ASCII));

        long sent = 0;
        long remaining = lengthToSend;
        byte[] buf = new byte[128 * 1024];
        try (InputStream is = provider.openFile(index)) {
            if (start > 0) {
                long toSkip = start;
                while (toSkip > 0) {
                    long s = is.skip(toSkip);
                    if (s <= 0) {
                        if (is.read() == -1) break;
                        s = 1;
                    }
                    toSkip -= s;
                }
            }
            while (remaining > 0) {
                int toRead = (int) Math.min(buf.length, remaining);
                int n = is.read(buf, 0, toRead);
                if (n == -1) break;
                out.write(buf, 0, n);
                sent += n;
                remaining -= n;
            }
        }
        out.flush();
        provider.onDownloadEvent(m.name, sent);
    }

    private void serveSelfApk(OutputStream out) throws IOException {
        TransferProtocol.FileMeta m = provider.getSelfApkMeta();
        if (m == null || m.sizeBytes <= 0) {
            sendText(out, 404, "Not Found", "text/plain; charset=utf-8", "APK not available");
            return;
        }
        String headers = "HTTP/1.1 200 OK\r\n"
                + "Content-Type: application/vnd.android.package-archive\r\n"
                + "Content-Length: " + m.sizeBytes + "\r\n"
                + "Content-Disposition: attachment; filename=\"" + m.name + "\"\r\n"
                + "Cache-Control: no-store\r\n"
                + "Connection: close\r\n\r\n";
        out.write(headers.getBytes(StandardCharsets.US_ASCII));

        long sent = 0;
        byte[] buf = new byte[128 * 1024];
        try (InputStream is = provider.openSelfApk()) {
            int n;
            while ((n = is.read(buf)) != -1) {
                out.write(buf, 0, n);
                sent += n;
            }
        }
        out.flush();
        provider.onDownloadEvent(m.name, sent);
    }

    private void handleUpload(InputStream in, OutputStream out, String fileName, String mime, long contentLength) throws IOException {
        if (contentLength <= 0) {
            sendText(out, 400, "Bad Request", "text/plain; charset=utf-8", "Missing Content-Length");
            return;
        }
        long remaining = contentLength;
        long written = 0;
        boolean ok = false;
        byte[] buf = new byte[128 * 1024];

        try (OutputStream sink = provider.openUploadSink(fileName, mime)) {
            while (remaining > 0) {
                int toRead = (int) Math.min(buf.length, remaining);
                int n = in.read(buf, 0, toRead);
                if (n == -1) break;
                sink.write(buf, 0, n);
                remaining -= n;
                written += n;
            }
            sink.flush();
            ok = (remaining == 0);
        } finally {
            provider.onUploadDone(fileName, written, ok);
        }

        if (ok) {
            sendText(out, 200, "OK", "application/json; charset=utf-8", "{\"ok\":true}");
        } else {
            sendText(out, 500, "Error", "application/json; charset=utf-8", "{\"ok\":false}");
        }
    }

    private void sendText(OutputStream out, int code, String status, String mime, String body) throws IOException {
        byte[] b = body.getBytes(StandardCharsets.UTF_8);
        String h = "HTTP/1.1 " + code + " " + status + "\r\n"
                + "Content-Type: " + mime + "\r\n"
                + "Content-Length: " + b.length + "\r\n"
                + "Cache-Control: no-store\r\n"
                + "Connection: close\r\n\r\n";
        out.write(h.getBytes(StandardCharsets.US_ASCII));
        out.write(b);
        out.flush();
    }

    private static String readLine(InputStream in) throws IOException {
        ByteArrayOutputStream baos = new ByteArrayOutputStream(128);
        int c;
        boolean gotAny = false;
        while ((c = in.read()) != -1) {
            gotAny = true;
            if (c == '\n') break;
            if (c != '\r') baos.write(c);
            if (baos.size() > 8192) break;
        }
        if (!gotAny) return null;
        return new String(baos.toByteArray(), StandardCharsets.US_ASCII);
    }

    private static String extractQueryParam(String query, String key) {
        if (query == null || query.isEmpty()) return null;
        String[] pairs = query.split("&");
        for (String pair : pairs) {
            int eq = pair.indexOf('=');
            if (eq > 0 && pair.substring(0, eq).equals(key)) {
                try {
                    return URLDecoder.decode(pair.substring(eq + 1), "UTF-8");
                } catch (Exception e) {
                    return pair.substring(eq + 1);
                }
            }
        }
        return null;
    }

    private static String esc(String s) {
        if (s == null) return "";
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;");
    }
}
