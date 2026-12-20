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
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

/** Sucht im lokalen Netz nach Geraeten mit offenem ADB-Port (5555), also Fire-TV-Sticks. */
final class NetScan {
    static final class Found {
        final String ip, name;
        final boolean likelyFire;
        Found(String ip, String name, boolean likelyFire) { this.ip = ip; this.name = name; this.likelyFire = likelyFire; }
    }

    private NetScan() {}

    static List<Found> scan() throws Exception {
        Set<String> prefixes = new LinkedHashSet<>();
        Enumeration<NetworkInterface> nis = NetworkInterface.getNetworkInterfaces();
        while (nis != null && nis.hasMoreElements()) {
            NetworkInterface ni = nis.nextElement();
            if (!ni.isUp() || ni.isLoopback()) continue;
            Enumeration<InetAddress> addrs = ni.getInetAddresses();
            while (addrs.hasMoreElements()) {
                InetAddress a = addrs.nextElement();
                if (!(a instanceof Inet4Address) || !a.isSiteLocalAddress()) continue;
                String[] p = a.getHostAddress().split("\\.");
                prefixes.add(p[0] + "." + p[1] + "." + p[2] + ".");
            }
        }
        ExecutorService pool = Executors.newFixedThreadPool(64);
        try {
            List<Future<String>> probes = new ArrayList<>();
            for (String prefix : prefixes) {
                for (int i = 1; i <= 254; i++) {
                    final String ip = prefix + i;
                    probes.add(pool.submit(new Callable<String>() {
                        @Override public String call() {
                            try (Socket s = new Socket()) {
                                s.connect(new InetSocketAddress(ip, 5555), 700);
                                return ip;
                            } catch (Exception e) {
                                return null;
                            }
                        }
                    }));
                }
            }
            List<String> open = new ArrayList<>();
            for (Future<String> f : probes) {
                String ip = f.get();
                if (ip != null) open.add(ip);
            }
            List<Future<String>> names = new ArrayList<>();
            for (final String ip : open) {
                names.add(pool.submit(new Callable<String>() {
                    @Override public String call() throws Exception { return InetAddress.getByName(ip).getCanonicalHostName(); }
                }));
            }
            List<Found> result = new ArrayList<>();
            for (int i = 0; i < open.size(); i++) {
                String ip = open.get(i), name = "";
                try { name = names.get(i).get(2000, TimeUnit.MILLISECONDS); } catch (Exception ignored) { }
                if (name == null || name.equals(ip)) name = "";
                int dot = name.indexOf('.');
                if (dot > 0) name = name.substring(0, dot);
                String low = name.toLowerCase(Locale.ROOT);
                boolean fire = low.contains("amazon") || low.contains("fire") || low.startsWith("aft");
                result.add(new Found(ip, name.isEmpty() ? "Unbekanntes Gerät" : name, fire));
            }
            Collections.sort(result, new Comparator<Found>() {
                @Override public int compare(Found a, Found b) {
                    if (a.likelyFire != b.likelyFire) return a.likelyFire ? -1 : 1;
                    return Long.compare(num(a.ip), num(b.ip));
                }
            });
            return result;
        } finally {
            pool.shutdownNow();
        }
    }

    private static long num(String ip) {
        long n = 0;
        for (String part : ip.split("\\.")) n = n * 256 + Integer.parseInt(part);
        return n;
    }
}
