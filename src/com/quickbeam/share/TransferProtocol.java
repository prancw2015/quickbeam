package com.quickbeam.share;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Pure Java high-speed TCP streaming protocol for QuickBeam v1.1.0.
 * Supports:
 *  - Explicit 4-digit PIN pairing handshake (QB_PAIR) returning a session token
 *  - Instant Ping/reachability check (QB_PING) returning latency in ms
 *  - High-speed 256 KB buffered file transfer (QB02) with streaming SHA-256 verification
 *    and trusted paired session-token support.
 */
public final class TransferProtocol {

    public static final int DEFAULT_PORT = 45454;
    private static final String MAGIC_PAIR = "QB_P";
    private static final String MAGIC_PING = "QB_I";
    private static final String MAGIC_SEND_V2 = "QB02";
    private static final int IO_BUFFER_BYTES = 256 * 1024;
    private static final int SOCKET_BUF_BYTES = 1024 * 1024;

    private TransferProtocol() {}

    public static final class FileMeta {
        public final String name;
        public final long sizeBytes;
        public final String mimeType;

        public FileMeta(String name, long sizeBytes, String mimeType) {
            this.name = name;
            this.sizeBytes = sizeBytes;
            this.mimeType = mimeType;
        }
    }

    public static final class PairResult {
        public final boolean ok;
        public final String peerDeviceId;
        public final String peerName;
        public final int peerPort;
        public final String sessionToken;
        public final String error;

        public PairResult(boolean ok, String peerDeviceId, String peerName, int peerPort, String sessionToken, String error) {
            this.ok = ok;
            this.peerDeviceId = peerDeviceId;
            this.peerName = peerName;
            this.peerPort = peerPort;
            this.sessionToken = sessionToken;
            this.error = error;
        }
    }

    public static final class PingResult {
        public final boolean ok;
        public final long latencyMs;
        public final String peerName;

        public PingResult(boolean ok, long latencyMs, String peerName) {
            this.ok = ok;
            this.latencyMs = latencyMs;
            this.peerName = peerName;
        }
    }

    public static final class Offer {
        public final String senderName;
        public final String senderIp;
        public final String sessionToken;
        public final List<FileMeta> files;
        public final long totalBytes;

        public Offer(String senderName, String senderIp, String sessionToken, List<FileMeta> files, long totalBytes) {
            this.senderName = senderName;
            this.senderIp = senderIp;
            this.sessionToken = sessionToken != null ? sessionToken : "";
            this.files = files;
            this.totalBytes = totalBytes;
        }
    }

    public interface StreamOpener {
        InputStream open(int index) throws IOException;
    }

    public interface SinkOpener {
        OutputStream open(FileMeta meta, int index) throws IOException;
        void onFileCompleted(FileMeta meta, int index, boolean verified);
        void onFileFailed(FileMeta meta, int index);
    }

    public interface AcceptCallback {
        boolean shouldAccept(Offer offer);
    }

    public interface PairHandler {
        /**
         * Validates sender's 4-digit PIN. Returns PairResult with ok=true and generated
         * sessionToken on success, or ok=false with error message on failure.
         */
        PairResult onPairRequest(String senderId, String senderName, String senderIp, int senderPort, String pin);
        String getMyName();
        String getMyDeviceId();
        int getMyPort();
    }

    public interface ProgressListener {
        void onProgress(String currentFileName, int fileIndex, int fileCount, long totalBytesDone, long totalBytes, double speedBytesPerSec);
    }

    public static final class TransferSummary {
        public final boolean accepted;
        public final int completedFiles;
        public final int verifiedFiles;
        public final long totalBytesTransferred;
        public final double avgBytesPerSec;
        public final String error;

        public TransferSummary(boolean accepted, int completedFiles, int verifiedFiles,
                               long totalBytesTransferred, double avgBytesPerSec, String error) {
            this.accepted = accepted;
            this.completedFiles = completedFiles;
            this.verifiedFiles = verifiedFiles;
            this.totalBytesTransferred = totalBytesTransferred;
            this.avgBytesPerSec = avgBytesPerSec;
            this.error = error;
        }
    }

    public static void tuneSocket(Socket s) {
        try { s.setTcpNoDelay(true); } catch (Exception ignored) {}
        try { s.setSendBufferSize(SOCKET_BUF_BYTES); } catch (Exception ignored) {}
        try { s.setReceiveBufferSize(SOCKET_BUF_BYTES); } catch (Exception ignored) {}
        try { s.setSoTimeout(30000); } catch (Exception ignored) {}
    }

    // ==================== CLIENT: PAIR & PING ====================

    public static PairResult requestPair(
            String host,
            int port,
            String myId,
            String myName,
            String myIp,
            int myPort,
            String pin) {
        Socket s = null;
        try {
            s = new Socket();
            s.connect(new InetSocketAddress(host, port), 6000);
            tuneSocket(s);
            s.setSoTimeout(10000);

            DataOutputStream out = new DataOutputStream(new BufferedOutputStream(s.getOutputStream(), 4096));
            DataInputStream in = new DataInputStream(new BufferedInputStream(s.getInputStream(), 4096));

            out.writeUTF(MAGIC_PAIR);
            out.writeUTF(myId != null ? myId : "");
            out.writeUTF(myName != null ? myName : "Android");
            out.writeUTF(myIp != null ? myIp : "");
            out.writeInt(myPort);
            out.writeUTF(pin != null ? pin.trim() : "");
            out.flush();

            boolean ok = in.readBoolean();
            if (ok) {
                String peerId = in.readUTF();
                String peerName = in.readUTF();
                int peerPort = in.readInt();
                String token = in.readUTF();
                return new PairResult(true, peerId, peerName, peerPort, token, null);
            } else {
                String err = in.readUTF();
                return new PairResult(false, "", "", port, "", err);
            }
        } catch (Exception e) {
            return new PairResult(false, "", "", port, "",
                    "تعذر الاتصال بالجهاز: " + (e.getMessage() != null ? e.getMessage() : "تأكد من الـ IP والشبكة"));
        } finally {
            if (s != null) try { s.close(); } catch (Exception ignored) {}
        }
    }

    public static PingResult pingPeer(String host, int port, String sessionToken) {
        Socket s = null;
        long t0 = System.nanoTime();
        try {
            s = new Socket();
            s.connect(new InetSocketAddress(host, port), 3500);
            s.setTcpNoDelay(true);
            s.setSoTimeout(3500);

            DataOutputStream out = new DataOutputStream(new BufferedOutputStream(s.getOutputStream(), 1024));
            DataInputStream in = new DataInputStream(new BufferedInputStream(s.getInputStream(), 1024));

            out.writeUTF(MAGIC_PING);
            out.writeUTF(sessionToken != null ? sessionToken : "");
            out.flush();

            boolean ok = in.readBoolean();
            String peerName = in.readUTF();
            long ms = Math.max(1L, Math.round((System.nanoTime() - t0) / 1_000_000.0));
            return new PingResult(ok, ms, peerName);
        } catch (Exception e) {
            return new PingResult(false, -1L, "");
        } finally {
            if (s != null) try { s.close(); } catch (Exception ignored) {}
        }
    }

    // ==================== CLIENT: SEND FILES ====================

    public static TransferSummary sendFiles(
            String host,
            int port,
            String senderName,
            String senderIp,
            String sessionToken,
            List<FileMeta> metas,
            StreamOpener opener,
            ProgressListener progress,
            CancelToken cancelToken) {

        long totalBytes = 0;
        for (FileMeta m : metas) totalBytes += Math.max(0L, m.sizeBytes);

        Socket socket = null;
        long startNs = System.nanoTime();
        long totalSent = 0;
        int completed = 0;
        int verified = 0;

        try {
            socket = new Socket();
            socket.connect(new InetSocketAddress(host, port), 8000);
            tuneSocket(socket);
            if (cancelToken != null) cancelToken.bindSocket(socket);

            DataOutputStream out = new DataOutputStream(new BufferedOutputStream(socket.getOutputStream(), IO_BUFFER_BYTES));
            DataInputStream in = new DataInputStream(new BufferedInputStream(socket.getInputStream(), 16 * 1024));

            out.writeUTF(MAGIC_SEND_V2);
            out.writeUTF(senderName != null ? senderName : "Android");
            out.writeUTF(senderIp != null ? senderIp : "");
            out.writeUTF(sessionToken != null ? sessionToken : "");
            out.writeInt(metas.size());
            out.writeLong(totalBytes);
            for (FileMeta m : metas) {
                out.writeUTF(m.name);
                out.writeLong(m.sizeBytes);
                out.writeUTF(m.mimeType != null ? m.mimeType : "application/octet-stream");
            }
            out.flush();

            socket.setSoTimeout(60000);
            boolean accepted = in.readBoolean();
            if (!accepted) {
                return new TransferSummary(false, 0, 0, 0, 0, "تم رفض الطلب من الجهاز المستقبِل");
            }
            socket.setSoTimeout(30000);

            startNs = System.nanoTime();
            byte[] buf = new byte[IO_BUFFER_BYTES];
            long lastEmitMs = 0;

            for (int i = 0; i < metas.size(); i++) {
                if (cancelToken != null && cancelToken.isCancelled()) {
                    throw new IOException("تم إلغاء الإرسال");
                }
                FileMeta m = metas.get(i);
                MessageDigest md = MessageDigest.getInstance("SHA-256");
                long remaining = m.sizeBytes;
                try (InputStream fis = opener.open(i)) {
                    while (remaining > 0) {
                        if (cancelToken != null && cancelToken.isCancelled()) {
                            throw new IOException("تم إلغاء الإرسال");
                        }
                        int toRead = (int) Math.min(buf.length, remaining);
                        int n = fis.read(buf, 0, toRead);
                        if (n == -1) {
                            throw new IOException("انتهى الملف قبل الحجم المتوقع: " + m.name);
                        }
                        out.write(buf, 0, n);
                        md.update(buf, 0, n);
                        remaining -= n;
                        totalSent += n;

                        long nowMs = System.currentTimeMillis();
                        if (progress != null && (nowMs - lastEmitMs >= 100 || remaining == 0)) {
                            lastEmitMs = nowMs;
                            double elapsedSec = Math.max(0.05, (System.nanoTime() - startNs) / 1e9);
                            progress.onProgress(m.name, i + 1, metas.size(), totalSent, totalBytes, totalSent / elapsedSec);
                        }
                    }
                }
                byte[] digest = md.digest();
                out.writeInt(digest.length);
                out.write(digest);
                out.flush();

                boolean ok = in.readBoolean();
                completed++;
                if (ok) verified++;
            }

            double elapsed = Math.max(0.01, (System.nanoTime() - startNs) / 1e9);
            return new TransferSummary(true, completed, verified, totalSent, totalSent / elapsed, null);
        } catch (Exception e) {
            double elapsed = Math.max(0.01, (System.nanoTime() - startNs) / 1e9);
            return new TransferSummary(true, completed, verified, totalSent, totalSent / elapsed,
                    e.getMessage() != null ? e.getMessage() : "انقطع الاتصال");
        } finally {
            if (socket != null) try { socket.close(); } catch (Exception ignored) {}
        }
    }

    // ==================== SERVER: DISPATCH PAIR / PING / TRANSFER ====================

    public static TransferSummary handleIncoming(
            Socket socket,
            PairHandler pairHandler,
            AcceptCallback acceptCallback,
            SinkOpener sinkOpener,
            ProgressListener progress,
            CancelToken cancelToken) {

        long startNs = System.nanoTime();
        long totalRecv = 0;
        int completed = 0;
        int verified = 0;

        try {
            tuneSocket(socket);
            if (cancelToken != null) cancelToken.bindSocket(socket);

            DataInputStream in = new DataInputStream(new BufferedInputStream(socket.getInputStream(), IO_BUFFER_BYTES));
            DataOutputStream out = new DataOutputStream(new BufferedOutputStream(socket.getOutputStream(), 16 * 1024));

            String magic = in.readUTF();

            if (MAGIC_PING.equals(magic)) {
                in.readUTF(); // token (reserved)
                out.writeBoolean(true);
                out.writeUTF(pairHandler != null ? pairHandler.getMyName() : "QuickBeam");
                out.flush();
                return null; // control packet, not a file transfer
            }

            if (MAGIC_PAIR.equals(magic)) {
                String senderId = in.readUTF();
                String senderName = in.readUTF();
                String senderIp = in.readUTF();
                int senderPort = in.readInt();
                String pin = in.readUTF();
                if (senderIp == null || senderIp.isEmpty()) {
                    senderIp = socket.getInetAddress().getHostAddress();
                }

                if (pairHandler == null) {
                    out.writeBoolean(false);
                    out.writeUTF("الإقران غير متاح");
                    out.flush();
                    return null;
                }
                PairResult res = pairHandler.onPairRequest(senderId, senderName, senderIp, senderPort, pin);
                out.writeBoolean(res.ok);
                if (res.ok) {
                    out.writeUTF(pairHandler.getMyDeviceId());
                    out.writeUTF(pairHandler.getMyName());
                    out.writeInt(pairHandler.getMyPort());
                    out.writeUTF(res.sessionToken);
                } else {
                    out.writeUTF(res.error != null ? res.error : "رمز الإقران غير صحيح");
                }
                out.flush();
                return null;
            }

            if (!MAGIC_SEND_V2.equals(magic)) {
                return new TransferSummary(false, 0, 0, 0, 0, "بروتوكول غير متوافق");
            }

            String senderName = in.readUTF();
            String senderIp = in.readUTF();
            String sessionToken = in.readUTF();
            if (senderIp == null || senderIp.isEmpty()) {
                senderIp = socket.getInetAddress().getHostAddress();
            }
            int fileCount = in.readInt();
            long totalBytes = in.readLong();
            if (fileCount <= 0 || fileCount > 10000) {
                out.writeBoolean(false);
                out.flush();
                return new TransferSummary(false, 0, 0, 0, 0, "عدد ملفات غير صالح");
            }

            List<FileMeta> metas = new ArrayList<>(fileCount);
            for (int i = 0; i < fileCount; i++) {
                String name = sanitizeFileName(in.readUTF());
                long size = Math.max(0L, in.readLong());
                String mime = in.readUTF();
                metas.add(new FileMeta(name, size, mime));
            }

            Offer offer = new Offer(senderName, senderIp, sessionToken, metas, totalBytes);
            boolean accepted = acceptCallback == null || acceptCallback.shouldAccept(offer);
            out.writeBoolean(accepted);
            out.flush();
            if (!accepted) {
                return new TransferSummary(false, 0, 0, 0, 0, "تم رفض الملفات");
            }

            startNs = System.nanoTime();
            byte[] buf = new byte[IO_BUFFER_BYTES];
            long lastEmitMs = 0;

            for (int i = 0; i < metas.size(); i++) {
                if (cancelToken != null && cancelToken.isCancelled()) {
                    throw new IOException("تم إلغاء الاستقبال");
                }
                FileMeta m = metas.get(i);
                MessageDigest md = MessageDigest.getInstance("SHA-256");
                long remaining = m.sizeBytes;
                boolean opened = false;

                try (OutputStream fos = sinkOpener.open(m, i)) {
                    opened = true;
                    while (remaining > 0) {
                        if (cancelToken != null && cancelToken.isCancelled()) {
                            throw new IOException("تم إلغاء الاستقبال");
                        }
                        int toRead = (int) Math.min(buf.length, remaining);
                        int n = in.read(buf, 0, toRead);
                        if (n == -1) {
                            throw new IOException("انقطع الإرسال أثناء استلام: " + m.name);
                        }
                        fos.write(buf, 0, n);
                        md.update(buf, 0, n);
                        remaining -= n;
                        totalRecv += n;

                        long nowMs = System.currentTimeMillis();
                        if (progress != null && (nowMs - lastEmitMs >= 100 || remaining == 0)) {
                            lastEmitMs = nowMs;
                            double elapsedSec = Math.max(0.05, (System.nanoTime() - startNs) / 1e9);
                            progress.onProgress(m.name, i + 1, metas.size(), totalRecv, totalBytes, totalRecv / elapsedSec);
                        }
                    }
                    fos.flush();
                } catch (IOException ioe) {
                    if (opened) sinkOpener.onFileFailed(m, i);
                    throw ioe;
                }

                int digestLen = in.readInt();
                byte[] senderDigest = new byte[Math.max(0, Math.min(64, digestLen))];
                in.readFully(senderDigest);
                boolean ok = Arrays.equals(senderDigest, md.digest());

                sinkOpener.onFileCompleted(m, i, ok);
                completed++;
                if (ok) verified++;

                out.writeBoolean(ok);
                out.flush();
            }

            double elapsed = Math.max(0.01, (System.nanoTime() - startNs) / 1e9);
            return new TransferSummary(true, completed, verified, totalRecv, totalRecv / elapsed, null);
        } catch (Exception e) {
            double elapsed = Math.max(0.01, (System.nanoTime() - startNs) / 1e9);
            return new TransferSummary(true, completed, verified, totalRecv, totalRecv / elapsed,
                    e.getMessage() != null ? e.getMessage() : "انقطع الاتصال");
        } finally {
            try { socket.close(); } catch (Exception ignored) {}
        }
    }

    public static String sanitizeFileName(String raw) {
        if (raw == null || raw.trim().isEmpty()) return "file";
        String cleaned = raw.replace('\\', '_').replace('/', '_').replace('\0', '_').trim();
        if (cleaned.equals(".") || cleaned.equals("..")) return "file";
        return cleaned;
    }

    public static final class CancelToken {
        private volatile boolean cancelled;
        private volatile Socket boundSocket;

        public void bindSocket(Socket s) {
            this.boundSocket = s;
            if (cancelled && s != null) {
                try { s.close(); } catch (Exception ignored) {}
            }
        }

        public void cancel() {
            cancelled = true;
            Socket s = boundSocket;
            if (s != null) {
                try { s.close(); } catch (Exception ignored) {}
            }
        }

        public boolean isCancelled() {
            return cancelled;
        }
    }
}
