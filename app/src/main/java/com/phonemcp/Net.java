package com.phonemcp;

import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

final class Net {
    private Net() {
    }

    /** IPv4 addresses of this phone on its networks (Wi-Fi first when possible). */
    static List<String> addresses() {
        List<String> wifi = new ArrayList<String>();
        List<String> other = new ArrayList<String>();
        try {
            for (NetworkInterface ni : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if (!ni.isUp() || ni.isLoopback()) continue;
                for (InetAddress a : Collections.list(ni.getInetAddresses())) {
                    if (!(a instanceof Inet4Address) || a.isLoopbackAddress()) continue;
                    String name = ni.getName();
                    if (name.startsWith("wlan") || name.startsWith("ap") || name.startsWith("swlan")) wifi.add(a.getHostAddress());
                    else other.add(a.getHostAddress());
                }
            }
        } catch (Exception ignored) {
        }
        wifi.addAll(other);
        return wifi;
    }

    static String firstAddress() {
        List<String> a = addresses();
        return a.isEmpty() ? null : a.get(0);
    }
}
