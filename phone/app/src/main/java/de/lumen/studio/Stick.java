package de.lumen.studio;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.security.MessageDigest;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Die Handgriffe am Fire TV, in derselben Reihenfolge wie in Lumen Studio am PC. Ohne Android-Klassen. */
final class Stick implements java.io.Closeable {
    static final String PACKAGE = "de.lumen.launcher";
    static final String SERVICE = PACKAGE + "/" + PACKAGE + ".HomeService";
    static final String PROVIDER = "content://de.lumen.launcher.config";
    static final String RAPHLEX = "dev.raphuhn2000.raphlex";

    interface Status { void say(String message); }

    final AdbClient adb;
    final Status status;

    private Stick(AdbClient adb, Status status) { this.adb = adb; this.status = status; }

    static Stick open(String ip, AdbClient.Key key, Status status) throws Exception {
        if (!ip.matches("\\d{1,3}(\\.\\d{1,3}){3}"))
            throw new AdbClient.AdbException("Bitte eine IP-Adresse wie 192.168.178.50 eingeben.");
        status.say("Verbinde mit " + ip + " \u2026 Beim ersten Mal am Fernseher \u201eImmer zulassen\u201c bestätigen.");
        return new Stick(AdbClient.connect(ip, key, "FireTV Clean Launcher Handy"), status);
    }

    String shell(String command) throws IOException { return adb.shell(command); }

    @Override public void close() { adb.close(); }

    // ---- Apps installieren

    /** Installierte versionCode von Lumen auf dem Stick, -1 wenn nicht installiert. */
    int launcherVersion() throws IOException {
        Matcher m = Pattern.compile("versionCode=(\\d+)").matcher(shell("dumpsys package " + PACKAGE));
        return m.find() ? Integer.parseInt(m.group(1)) : -1;
    }

    void installLauncher(File apk, int apkVersion) throws IOException {
        if (launcherVersion() >= apkVersion) return;
        status.say("Installiere Lumen auf dem Stick \u2026");
        String result = installApk(apk);
        if (result.contains("INSTALL_FAILED_UPDATE_INCOMPATIBLE"))
            throw new AdbClient.AdbException("Auf dem Stick ist ein anders signiertes Lumen. Bitte zuerst \u201eOriginal wiederherstellen\u201c.");
        if (!result.contains("Success")) throw new AdbClient.AdbException("Installation fehlgeschlagen: " + result);
    }

    /** APK auf den Stick kopieren und mit pm installieren; liefert die Ausgabe von pm. */
    String installApk(File apk) throws IOException {
        final String temp = "/data/local/tmp/lumen-install.apk";
        adb.push(apk, temp);
        try {
            return shell("pm install -r " + temp);
        } finally {
            shell("rm -f " + temp);
        }
    }

    String uninstall(String pkg) throws IOException { return shell("pm uninstall " + pkg); }

    static String reason(String result) {
        if (result.contains("NO_MATCHING_ABIS")) return "passt nicht zum Prozessor des Sticks, \u201earmeabi-v7a\u201c wählen";
        if (result.contains("OLDER_SDK")) return "braucht eine neuere Android-Version";
        if (result.contains("UPDATE_INCOMPATIBLE")) return "schon in anderer Signatur installiert";
        if (result.contains("VERSION_DOWNGRADE")) return "eine neuere Version ist schon installiert";
        if (result.contains("INSUFFICIENT_STORAGE")) return "zu wenig Speicher";
        if (result.contains("MISSING_SPLIT")) return "Teil eines App-Pakets, keine vollständige APK";
        Matcher m = Pattern.compile("INSTALL_[A-Z_]+").matcher(result);
        return m.find() ? m.group() : "keine gültige APK";
    }

    // ---- Austausch mit Lumen (ContentProvider)

    /**
     * Fire OS 6 (Android 7) kennt "content read/write/call" nicht, nur insert und query. Die App erkennt
     * das nach dem Verbinden selbst und uebertraegt dann in kleinen Stuecken. Zum Ausprobieren auf neuen
     * Geraeten laesst sich der Weg erzwingen.
     */
    static volatile boolean forceCompat;
    private Boolean compat;
    private String device;

    boolean compat() throws IOException {
        if (compat == null) {
            String help = shell("content 2>&1");
            compat = forceCompat || !(help.contains("content read") && help.contains("content write") && help.contains("content call"));
        }
        return compat;
    }

    /** Modell und Android-Version fuer die Anzeige, etwa "AFTMM, Android 7.1.2". */
    String device() throws IOException {
        if (device == null) {
            device = shell("getprop ro.product.model").trim() + ", Android " + shell("getprop ro.build.version.release").trim();
        }
        return device;
    }

    private static final int READ_CHUNK = 96 * 1024;   // Rohbytes je query, Base64 daraus bleibt unter 128 KB
    private static final int WRITE_CHUNK = 72 * 1024;  // je insert eine Befehlszeile unter 128 KB

    byte[] fetch(String path) throws IOException {
        if (!compat()) return adb.exec("content read --uri " + PROVIDER + path);
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        fetchTo(path, out);
        return out.toByteArray();
    }

    /** Wie fetch, schreibt aber laufend in sink (fuer grosse Dateien wie den bewegten Hintergrund). */
    void fetchTo(String path, OutputStream sink) throws IOException {
        if (!compat()) {
            adb.exec("content read --uri " + PROVIDER + path, sink);
            return;
        }
        long offset = 0;
        long total;
        do {
            String reply = shell("content query --uri '" + PROVIDER + "/get" + path + "?off=" + offset + "&len=" + READ_CHUNK + "'");
            Matcher m = Pattern.compile("data=(.*), total=(-?\\d+)\\s*$", Pattern.DOTALL).matcher(reply);
            if (!m.find() || Long.parseLong(m.group(2)) < 0)
                throw new AdbClient.AdbException("Die Datei " + path + " konnte nicht gelesen werden: " + reply);
            total = Long.parseLong(m.group(2));
            byte[] part = java.util.Base64.getDecoder().decode(m.group(1).trim());
            sink.write(part);
            offset += part.length;
            if (part.length == 0) break;
        } while (offset < total);
    }

    /**
     * Erst die ganze Datei auf den Stick kopieren, dann dort an Lumen uebergeben und zur Sicherheit
     * zuruecklesen (wie am PC).
     */
    void store(File file, String path) throws Exception {
        if (compat()) {
            storeInPieces(file, path);
            return;
        }
        final String temp = "/data/local/tmp/lumen-upload";
        String result = "";
        for (int attempt = 0; attempt < 3; attempt++) {
            adb.push(file, temp);
            result = shell("content write --uri " + PROVIDER + path + " < " + temp);
            for (int look = 0; look < 10; look++) {
                if (same(path, file)) {
                    shell("rm -f " + temp);
                    return;
                }
                Thread.sleep(500);
            }
        }
        throw new AdbClient.AdbException("Übertragen fehlgeschlagen (" + path.substring(1) + "). Bitte Stick und WLAN prüfen und noch einmal versuchen. " + result);
    }

    /** Fuer aeltere Geraete: Stueck fuer Stueck per "content insert", am Ende mit SHA-256 gegengeprueft. */
    private void storeInPieces(File file, String path) throws Exception {
        String want = sha256(file);
        String last = "";
        for (int attempt = 0; attempt < 3; attempt++) {
            last = "";
            try (java.io.InputStream in = new java.io.BufferedInputStream(new java.io.FileInputStream(file))) {
                byte[] buffer = new byte[WRITE_CHUNK];
                long offset = 0;
                int n;
                while ((n = readFully(in, buffer)) > 0) {
                    status.say("Übertrage " + path.substring(1) + " … " + (file.length() == 0 ? 100 : offset * 100 / file.length()) + " %");
                    String b64 = java.util.Base64.getEncoder().encodeToString(Arrays.copyOf(buffer, n));
                    last = shell("content insert --uri '" + PROVIDER + "/put" + path + "' --bind off:l:" + offset + " --bind data:s:" + b64);
                    if (!last.isEmpty()) break;
                    offset += n;
                }
            }
            if (last.isEmpty()) {
                Matcher m = Pattern.compile("data=([0-9a-f]+),").matcher(shell("content query --uri '" + PROVIDER + "/sha" + path + "'"));
                if (m.find() && m.group(1).equals(want)) return;
                last = "Prüfsumme stimmt nicht";
            }
        }
        throw new AdbClient.AdbException("Übertragen fehlgeschlagen (" + path.substring(1) + "). Bitte Stick und WLAN prüfen und noch einmal versuchen. " + last);
    }

    private static int readFully(java.io.InputStream in, byte[] buffer) throws IOException {
        int done = 0;
        while (done < buffer.length) {
            int n = in.read(buffer, done, buffer.length - done);
            if (n < 0) break;
            done += n;
        }
        return done;
    }

    private static String sha256(File file) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        try (java.io.InputStream in = new java.io.FileInputStream(file)) {
            byte[] buffer = new byte[65536];
            int n;
            while ((n = in.read(buffer)) > 0) digest.update(buffer, 0, n);
        }
        StringBuilder hex = new StringBuilder();
        for (byte b : digest.digest()) hex.append(String.format("%02x", b & 0xff));
        return hex.toString();
    }

    /** Neue Anordnung auf dem Stick uebernehmen lassen; liefert "ok" oder die Fehlermeldung. */
    String apply() throws IOException {
        if (!compat()) {
            String reply = shell("content call --uri " + PROVIDER + " --method apply");
            return reply.contains("result=ok") ? "ok" : reply;
        }
        shell("content insert --uri '" + PROVIDER + "/apply' --bind x:s:1");
        Matcher m = Pattern.compile("data=(.*), total=").matcher(shell("content query --uri '" + PROVIDER + "/result'"));
        return m.find() ? m.group(1).trim() : "keine Antwort vom Stick";
    }

    /** Liest die Datei von Lumen zurueck und vergleicht sie Stueck fuer Stueck mit der lokalen. */
    boolean same(String path, File file) throws IOException {
        try (java.io.InputStream expected = new java.io.BufferedInputStream(new java.io.FileInputStream(file))) {
            final boolean[] equal = {true};
            java.io.OutputStream compare = new java.io.OutputStream() {
                @Override public void write(int b) throws IOException { write(new byte[] {(byte) b}, 0, 1); }
                @Override public void write(byte[] buffer, int off, int len) throws IOException {
                    byte[] want = new byte[len];
                    int done = 0;
                    while (done < len) {
                        int n = expected.read(want, done, len - done);
                        if (n < 0) { equal[0] = false; return; }
                        done += n;
                    }
                    for (int i = 0; i < len; i++) if (want[i] != buffer[off + i]) { equal[0] = false; return; }
                }
            };
            adb.exec("content read --uri " + PROVIDER + path, compare);
            return equal[0] && expected.read() == -1;
        }
    }

    JSONObject state() throws Exception {
        String json = new String(fetch("/state"), StandardCharsets.UTF_8);
        if (!json.startsWith("{")) throw new AdbClient.AdbException("Die Daten vom Stick konnten nicht gelesen werden: " + json);
        return new JSONObject(json);
    }

    /** Ohne Lumen auf dem Stick: startbare Apps direkt ueber ADB erfragen. */
    Map<String, String> plainApps() throws IOException {
        Map<String, String> names = new LinkedHashMap<String, String>();
        for (Model.App app : Model.APPS.values()) for (String p : app.packages) names.put(p, app.label);
        for (String[] s : Model.STORE_APPS) names.put(s[1], s[0]);
        Set<String> found = new HashSet<String>();
        Pattern pattern = Pattern.compile("^\\s*([A-Za-z0-9_.]+)/", Pattern.MULTILINE);
        for (String category : new String[] {"LEANBACK_LAUNCHER", "LAUNCHER"}) {
            Matcher m = pattern.matcher(shell("cmd package query-activities --brief -a android.intent.action.MAIN -c android.intent.category." + category));
            while (m.find()) found.add(m.group(1));
        }
        Map<String, String> apps = new LinkedHashMap<String, String>();
        for (String p : found) apps.put(p, names.containsKey(p) ? names.get(p) : p);
        return apps;
    }

    Set<String> userPackages() throws IOException {
        Set<String> own = new HashSet<String>();
        for (String line : shell("pm list packages -3").split("\n")) own.add(line.trim().replace("package:", ""));
        return own;
    }

    /**
     * Schaltet den Home-Dienst ein oder aus, andere Bedienungshilfen bleiben erhalten. Auf Android 7
     * (Fire OS 6) wirft das System die Bedienungshilfe sofort wieder hinaus; dort uebernimmt die
     * Home-Wache des Launchers ueber Nutzungszugriff und Einblendungen.
     */
    void setHomeService(boolean enabled) throws IOException {
        String current = shell("settings get secure enabled_accessibility_services");
        List<String> services = new ArrayList<String>();
        for (String s : current.split(":")) if (s.length() > 0 && !s.equals("null")) services.add(s);
        if (!enabled) {
            shell("appops set " + PACKAGE + " GET_USAGE_STATS default");
            shell("appops set " + PACKAGE + " SYSTEM_ALERT_WINDOW default");
            shell("am stopservice -n " + PACKAGE + "/.HomeWatch");
        }
        if (services.contains(SERVICE) == enabled) return;
        if (enabled) services.add(SERVICE); else services.remove(SERVICE);
        if (services.isEmpty()) {
            shell("settings delete secure enabled_accessibility_services");
            shell("settings put secure accessibility_enabled 0");
        } else {
            shell("settings put secure enabled_accessibility_services " + join(":", services));
            shell("settings put secure accessibility_enabled 1");
        }
        if (!enabled) return;
        try { Thread.sleep(1500); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
        if (shell("settings get secure enabled_accessibility_services").contains(SERVICE)) return;
        int sdk = 0;
        try { sdk = Integer.parseInt(shell("getprop ro.build.version.sdk").trim()); } catch (NumberFormatException ignored) { }
        if (sdk > 0 && sdk < 26) {
            shell("appops set " + PACKAGE + " GET_USAGE_STATS allow");
            shell("appops set " + PACKAGE + " SYSTEM_ALERT_WINDOW allow");
            shell("am startservice -n " + PACKAGE + "/.HomeWatch");
        }
    }

    boolean homeServiceOn() throws IOException {
        return shell("settings get secure enabled_accessibility_services").contains(SERVICE)
                || shell("appops get " + PACKAGE + " GET_USAGE_STATS").contains("allow");
    }

    static String join(String sep, List<String> parts) {
        StringBuilder b = new StringBuilder();
        for (String p : parts) { if (b.length() > 0) b.append(sep); b.append(p); }
        return b.toString();
    }

    static List<String> strings(JSONObject o, String key) {
        List<String> list = new ArrayList<String>();
        JSONArray a = o.optJSONArray(key);
        if (a != null) for (int i = 0; i < a.length(); i++) list.add(a.optString(i));
        return list;
    }

    static String fileName(String id) { return id.replace(':', '_') + ".png"; }
}
