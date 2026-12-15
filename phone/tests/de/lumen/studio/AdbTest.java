package de.lumen.studio;

import java.io.File;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.Base64;
import java.util.Random;

/** Prueft den ADB-Kern am PC: args = [IP]. Liest den vorhandenen PC-Schluessel nur, kopiert ihn nicht. */
public class AdbTest {
    public static void main(String[] args) throws Exception {
        File dir = new File(System.getProperty("user.home"), ".android");
        String pem = new String(Files.readAllBytes(new File(dir, "adbkey").toPath()), "US-ASCII");
        byte[] der = Base64.getMimeDecoder().decode(pem.replaceAll("-----[A-Z ]+-----", "").trim());
        AdbClient.Key key = new AdbClient.Key(der);

        // 1. Offline: unser Schluessel-Format gegen die vom echten adb erzeugte Datei
        String expected = new String(Files.readAllBytes(new File(dir, "adbkey.pub").toPath()), "US-ASCII").trim().split(" ")[0];
        String ours = new String(key.publicKey("x"), "US-ASCII").split(" ")[0];
        System.out.println("Schluesselformat identisch: " + expected.equals(ours));
        if (!expected.equals(ours)) System.exit(1);
        if (args.length == 0) return;

        // 2. Verbindung: ohne neue Abfrage am TV, wenn die Signatur stimmt
        long start = System.currentTimeMillis();
        try (AdbClient adb = AdbClient.connect(args[0], key, "pctest@lumen")) {
            System.out.println("Angemeldet nach " + (System.currentTimeMillis() - start) + " ms, Stick: " + adb.banner);
            System.out.println("Modell: " + adb.shell("getprop ro.product.model"));
            System.out.println("Mehrzeilig: " + adb.shell("echo a; echo b").replace("\n", "|"));
            byte[] state = adb.exec("content read --uri content://de.lumen.launcher.config/state");
            System.out.println("state: " + state.length + " Bytes, beginnt mit " + new String(state, 0, Math.min(40, state.length), "UTF-8"));

            // 3. Hochladen und binaer zuruecklesen (300 KB, mit allen Bytewerten)
            byte[] data = new byte[300 * 1024 + 17];
            new Random(5).nextBytes(data);
            adb.push(data, "/data/local/tmp/lumen-selftest.bin");
            byte[] back = adb.exec("cat /data/local/tmp/lumen-selftest.bin");
            System.out.println("Hochladen und Zuruecklesen identisch: " + Arrays.equals(data, back) + " (" + back.length + " Bytes)");
            adb.shell("rm -f /data/local/tmp/lumen-selftest.bin");
            System.out.println("Zweiter Aufruf nach Dateiuebertragung: " + adb.shell("echo ok"));
        }
    }
}
