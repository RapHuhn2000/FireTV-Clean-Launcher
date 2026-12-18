package de.lumen.studio;

import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.NetworkInterface;
import java.net.Socket;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Enumeration;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

/** Sucht im eigenen WLAN (/24) nach Geraeten mit offenem ADB-Port 5555, also nach Fire-TV-Sticks mit ADB-Debugging. Ohne Android-Klassen. */
final class NetScan {
    static final int ADB_PORT = 5555;

    static final class Found {
        final String ip, name;
        Found(String ip, String name) { this.ip = ip; this.name = name; }
    }

    private NetScan() { }

    /** Eigene private IPv4-Adresse im WLAN/LAN, null wenn keine da ist (wlan bevorzugt). */
    static String ownAddress() {
        String best = null;
        try {
            Enumeration<NetworkInterface> nets = NetworkInterface.getNetworkInterfaces();
            while (nets != null && nets.hasMoreElements()) {
                NetworkInterface n = nets.nextElement();
                if (!n.isUp() || n.isLoopback()) continue;
                Enumeration<InetAddress> addrs = n.getInetAddresses();
                while (addrs.hasMoreElements()) {
                    InetAddress a = addrs.nextElement();
                    if (!(a instanceof Inet4Address) || !a.isSiteLocalAddress()) continue;
                    if (n.getName().startsWith("wlan")) return a.getHostAddress();
                    if (best == null) best = a.getHostAddress();
                }
            }
        } catch (Exception ignored) { }
        return best;
    }

    /** "192.168.178.23" -> "192.168.178." */
    static String prefix(String ip) {
        int i = ip.lastIndexOf('.');
        return i < 0 ? null : ip.substring(0, i + 1);
    }

    /** Prueft alle 254 Adressen des Netzes parallel; own wird uebersprungen. */
    static List<Found> scan(String own, final int timeoutMs) throws InterruptedException {
        final String prefix = prefix(own);
        List<Found> result = new ArrayList<Found>();
        if (prefix == null) return result;
        ExecutorService pool = Executors.newFixedThreadPool(64);
        try {
            List<Future<Found>> jobs = new ArrayList<Future<Found>>();
            for (int i = 1; i <= 254; i++) {
                final String ip = prefix + i;
                if (ip.equals(own)) continue;
                jobs.add(pool.submit(new Callable<Found>() {
                    @Override public Found call() { return probe(ip, timeoutMs); }
                }));
            }
            for (Future<Found> f : jobs) {
                try {
                    Found found = f.get(timeoutMs * 8L + 3000, TimeUnit.MILLISECONDS);
                    if (found != null) result.add(found);
                } catch (InterruptedException e) {
                    throw e;
                } catch (Exception ignored) { }
            }
        } finally {
            pool.shutdownNow();
        }
        Collections.sort(result, new Comparator<Found>() {
            @Override public int compare(Found a, Found b) { return Integer.compare(last(a.ip), last(b.ip)); }
        });
        return result;
    }

    private static int last(String ip) { return Integer.parseInt(ip.substring(ip.lastIndexOf('.') + 1)); }

    private static Found probe(String ip, int timeoutMs) {
        Socket s = new Socket();
        try {
            s.connect(new InetSocketAddress(ip, ADB_PORT), timeoutMs);
        } catch (Exception e) {
            return null;
        } finally {
            try { s.close(); } catch (Exception ignored) { }
        }
        String name = null;
        try {
            String host = InetAddress.getByName(ip).getCanonicalHostName();
            if (host != null && !host.equals(ip)) name = host.indexOf('.') > 0 ? host.substring(0, host.indexOf('.')) : host;
        } catch (Exception ignored) { }
        return new Found(ip, name);
    }
}
