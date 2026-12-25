package com.quickbeam.share;

import android.content.Context;
import android.net.wifi.WifiManager;

import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Lightweight UDP broadcast discovery service so nearby phones running QuickBeam
 * find each other automatically on Wi-Fi or Hotspot without any internet.
 */
public class DiscoveryService {

    public static final int DISCOVERY_PORT = 45455;
    private static final String PREFIX = "QB_BEACON_1\t";
    private static final long STALE_MS = 6500L;

    public interface PeersListener {
        void onPeersUpdated(List<PeerDevice> peers);
    }

    private final String deviceId;
    private volatile String deviceName;
    private final int transferPort;
    private final PeersListener listener;
    private final WifiManager.MulticastLock multicastLock;

    private volatile boolean running;
    private DatagramSocket listenSocket;
    private Thread listenThread;
    private Thread beaconThread;

    private final Map<String, PeerDevice> peers = new ConcurrentHashMap<>();

    public DiscoveryService(Context ctx, String deviceId, String deviceName, int transferPort, PeersListener listener) {
        this.deviceId = deviceId;
        this.deviceName = deviceName;
        this.transferPort = transferPort;
        this.listener = listener;
        WifiManager wm = (WifiManager) ctx.getApplicationContext().getSystemService(Context.WIFI_SERVICE);
        this.multicastLock = wm != null ? wm.createMulticastLock("quickbeam_discovery") : null;
        if (this.multicastLock != null) this.multicastLock.setReferenceCounted(false);
    }

    public void setDeviceName(String name) {
        this.deviceName = name;
    }

    public synchronized void start() {
        if (running) return;
        running = true;
        try {
            if (multicastLock != null && !multicastLock.isHeld()) {
                multicastLock.acquire();
            }
        } catch (Exception ignored) {
        }

        listenThread = new Thread(this::listenLoop, "qb-udp-listen");
        beaconThread = new Thread(this::beaconLoop, "qb-udp-beacon");
        listenThread.start();
        beaconThread.start();
    }

    public synchronized void stop() {
        running = false;
        if (listenSocket != null) {
            try { listenSocket.close(); } catch (Exception ignored) {}
            listenSocket = null;
        }
        try {
            if (multicastLock != null && multicastLock.isHeld()) {
                multicastLock.release();
            }
        } catch (Exception ignored) {
        }
    }

    private void listenLoop() {
        try {
            listenSocket = new DatagramSocket(null);
            listenSocket.setReuseAddress(true);
            listenSocket.setBroadcast(true);
            listenSocket.bind(new InetSocketAddress(DISCOVERY_PORT));
            byte[] buf = new byte[1024];

            while (running) {
                DatagramPacket pkt = new DatagramPacket(buf, buf.length);
                listenSocket.receive(pkt);
                String msg = new String(pkt.getData(), 0, pkt.getLength(), StandardCharsets.UTF_8).trim();
                if (!msg.startsWith(PREFIX)) continue;

                String[] parts = msg.substring(PREFIX.length()).split("\t");
                if (parts.length < 3) continue;

                String id = parts[0];
                if (deviceId.equals(id)) continue; // ignore own beacon

                String name = parts[1].isEmpty() ? "جهاز قريب" : parts[1];
                int port;
                try { port = Integer.parseInt(parts[2]); } catch (NumberFormatException e) { continue; }
                String ip = pkt.getAddress().getHostAddress();
                if (ip == null || ip.isEmpty()) continue;

                long now = System.currentTimeMillis();
                PeerDevice existing = peers.get(id);
                if (existing == null) {
                    peers.put(id, new PeerDevice(id, name, ip, port, now));
                } else {
                    existing.name = name;
                    existing.ip = ip;
                    existing.port = port;
                    existing.lastSeenMs = now;
                }
                emitPeers();
            }
        } catch (Exception ignored) {
        }
    }

    private void beaconLoop() {
        DatagramSocket sendSocket = null;
        try {
            sendSocket = new DatagramSocket();
            sendSocket.setBroadcast(true);
            while (running) {
                String safeName = (deviceName != null ? deviceName : "Android")
                        .replace('\t', ' ').replace('\n', ' ').trim();
                String payload = PREFIX + deviceId + "\t" + safeName + "\t" + transferPort;
                byte[] data = payload.getBytes(StandardCharsets.UTF_8);

                List<InetAddress> bcasts = NetworkUtils.getBroadcastAddresses();
                for (InetAddress b : bcasts) {
                    try {
                        DatagramPacket pkt = new DatagramPacket(data, data.length, b, DISCOVERY_PORT);
                        sendSocket.send(pkt);
                    } catch (Exception ignored) {
                    }
                }

                // Prune stale peers
                long now = System.currentTimeMillis();
                boolean changed = false;
                Iterator<Map.Entry<String, PeerDevice>> it = peers.entrySet().iterator();
                while (it.hasNext()) {
                    if (now - it.next().getValue().lastSeenMs > STALE_MS) {
                        it.remove();
                        changed = true;
                    }
                }
                if (changed) emitPeers();

                Thread.sleep(1300L);
            }
        } catch (Exception ignored) {
        } finally {
            if (sendSocket != null) {
                try { sendSocket.close(); } catch (Exception ignored) {}
            }
        }
    }

    private void emitPeers() {
        if (listener == null) return;
        List<PeerDevice> list = new ArrayList<>(peers.values());
        Collections.sort(list, new Comparator<PeerDevice>() {
            @Override
            public int compare(PeerDevice a, PeerDevice b) {
                return a.name.compareToIgnoreCase(b.name);
            }
        });
        listener.onPeersUpdated(list);
    }
}
