package com.quickbeam.share;

import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InterfaceAddress;
import java.net.NetworkInterface;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Enumeration;
import java.util.List;
import java.util.Locale;

/**
 * Discovers active local IPv4 address and subnet broadcast addresses, prioritizing
 * Wi-Fi (wlan*) and Hotspot (ap*, swlan*, softap*) interfaces so transfers work
 * seamlessly on both home routers and phone-to-phone hotspots.
 */
public final class NetworkUtils {

    private NetworkUtils() {}

    public static String getLocalIp() {
        String bestIp = null;
        int bestScore = -1;
        try {
            Enumeration<NetworkInterface> ifaces = NetworkInterface.getNetworkInterfaces();
            if (ifaces == null) return null;
            for (NetworkInterface nif : Collections.list(ifaces)) {
                if (!nif.isUp() || nif.isLoopback() || nif.isVirtual()) continue;
                String name = nif.getName().toLowerCase(Locale.US);
                int score = interfaceScore(name);
                if (score <= 0) continue;

                Enumeration<InetAddress> addrs = nif.getInetAddresses();
                for (InetAddress addr : Collections.list(addrs)) {
                    if (addr instanceof Inet4Address && !addr.isLoopbackAddress() && addr.isSiteLocalAddress()) {
                        if (score > bestScore) {
                            bestScore = score;
                            bestIp = addr.getHostAddress();
                        }
                    }
                }
            }
        } catch (Exception ignored) {
        }
        return bestIp;
    }

    public static List<InetAddress> getBroadcastAddresses() {
        List<InetAddress> out = new ArrayList<>();
        try {
            Enumeration<NetworkInterface> ifaces = NetworkInterface.getNetworkInterfaces();
            if (ifaces != null) {
                for (NetworkInterface nif : Collections.list(ifaces)) {
                    if (!nif.isUp() || nif.isLoopback()) continue;
                    String name = nif.getName().toLowerCase(Locale.US);
                    if (interfaceScore(name) <= 0) continue;
                    for (InterfaceAddress ia : nif.getInterfaceAddresses()) {
                        InetAddress b = ia.getBroadcast();
                        if (b instanceof Inet4Address && !out.contains(b)) {
                            out.add(b);
                        }
                    }
                }
            }
        } catch (Exception ignored) {
        }
        try {
            InetAddress global = InetAddress.getByName("255.255.255.255");
            if (!out.contains(global)) out.add(global);
        } catch (Exception ignored) {
        }
        return out;
    }

    private static int interfaceScore(String lowerName) {
        if (lowerName.startsWith("wlan")) return 100;
        if (lowerName.startsWith("ap") || lowerName.startsWith("swlan") || lowerName.startsWith("softap")) return 95;
        if (lowerName.startsWith("eth") || lowerName.startsWith("en")) return 80;
        if (lowerName.startsWith("rndis") || lowerName.startsWith("usb")) return 70;
        if (lowerName.startsWith("rmnet") || lowerName.startsWith("ccmni") || lowerName.startsWith("tun")) return 0;
        return 40;
    }

    public static boolean isVpnActive() {
        try {
            Enumeration<NetworkInterface> ifaces = NetworkInterface.getNetworkInterfaces();
            if (ifaces == null) return false;
            for (NetworkInterface nif : Collections.list(ifaces)) {
                if (!nif.isUp() || nif.isLoopback()) continue;
                String name = nif.getName().toLowerCase(Locale.US);
                if (name.startsWith("tun") || name.startsWith("ppp") || name.startsWith("tap") || name.startsWith("wg")) {
                    return true;
                }
            }
        } catch (Exception ignored) {
        }
        return false;
    }

    public static boolean isValidIpv4(String s) {
        if (s == null) return false;
        String[] parts = s.trim().split("\\.");
        if (parts.length != 4) return false;
        try {
            for (String p : parts) {
                int v = Integer.parseInt(p);
                if (v < 0 || v > 255) return false;
            }
            return true;
        } catch (NumberFormatException e) {
            return false;
        }
    }
}
