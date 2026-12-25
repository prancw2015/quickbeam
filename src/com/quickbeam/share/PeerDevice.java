package com.quickbeam.share;

public class PeerDevice {
    public final String deviceId;
    public String name;
    public String ip;
    public int port;
    public long lastSeenMs;

    public PeerDevice(String deviceId, String name, String ip, int port, long lastSeenMs) {
        this.deviceId = deviceId;
        this.name = name;
        this.ip = ip;
        this.port = port;
        this.lastSeenMs = lastSeenMs;
    }
}
