package de.lumen.studio;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.PendingIntent;
import android.content.ComponentName;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.pm.PackageInstaller;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.provider.Settings;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.concurrent.ExecutorService;

/**
 * Sucht bei GitHub nach einer neueren Version, laedt sie, prueft die SHA-256-Summe und uebergibt sie dem
 * Android-Installer. Der Installer fragt dann selbst nach (das laesst sich nicht umgehen).
 */
final class Updater {
    static final String REPO = "RapHuhn2000/FireTV-Clean-Launcher";
    static final String ASSET = "LumenStudio.apk";
    static final String SUMS = "SHA256SUMS.txt";

    private final Activity activity;
    private final Handler ui;
    private final ExecutorService worker;
    private boolean busy;

    Updater(Activity activity, Handler ui, ExecutorService worker) {
        this.activity = activity;
        this.ui = ui;
        this.worker = worker;
    }

    String version() {
        try {
            return activity.getPackageManager().getPackageInfo(activity.getPackageName(), 0).versionName;
        } catch (Exception e) {
            return "0";
        }
    }

    /** true, wenn tag (z. B. "v2.5") neuer ist als current ("2.4"). */
    static boolean newer(String tag, String current) {
        int[] a = numbers(tag), b = numbers(current);
        for (int i = 0; i < Math.max(a.length, b.length); i++) {
            int x = i < a.length ? a[i] : 0, y = i < b.length ? b[i] : 0;
            if (x != y) return x > y;
        }
        return false;
    }

    private static int[] numbers(String text) {
        String[] parts = text.replaceAll("^[vV]", "").split("\\.");
        int[] result = new int[parts.length];
        for (int i = 0; i < parts.length; i++) {
            try { result[i] = Integer.parseInt(parts[i].replaceAll("\\D.*$", "")); } catch (NumberFormatException e) { result[i] = 0; }
        }
        return result;
    }

    void check(final boolean manual) {
        if (busy) return;
        busy = true;
        worker.execute(new Runnable() {
            @Override public void run() {
                String tag = null, apkUrl = null, sumsUrl = null;
                boolean failed = false;
                try {
                    JSONObject release = new JSONObject(new String(download("https://api.github.com/repos/" + REPO + "/releases/latest"), StandardCharsets.UTF_8));
                    tag = release.optString("tag_name");
                    JSONArray assets = release.optJSONArray("assets");
                    for (int i = 0; assets != null && i < assets.length(); i++) {
                        JSONObject a = assets.getJSONObject(i);
                        if (ASSET.equals(a.optString("name"))) apkUrl = a.optString("browser_download_url");
                        if (SUMS.equals(a.optString("name"))) sumsUrl = a.optString("browser_download_url");
                    }
                } catch (Exception e) {
                    failed = true;
                }
                final String version = tag, apk = apkUrl, sums = sumsUrl;
                final boolean error = failed;
                ui.post(new Runnable() {
                    @Override public void run() {
                        busy = false;
                        if (error) { if (manual) toast("Die Update-Suche ist fehlgeschlagen. Ist das Handy online?"); return; }
                        if (version == null || !newer(version, version())) { if (manual) toast("Du hast die neueste Version (" + version() + ")."); return; }
                        String prefix = "https://github.com/" + REPO + "/";
                        if (apk == null || sums == null || !apk.startsWith(prefix) || !sums.startsWith(prefix)) {
                            if (manual) toast("Version " + version + " ist da, lässt sich aber nicht automatisch laden. Bitte auf GitHub herunterladen.");
                            return;
                        }
                        ask(version, apk, sums);
                    }
                });
            }
        });
    }

    private void ask(final String version, final String apk, final String sums) {
        new AlertDialog.Builder(activity).setTitle("Update verfügbar")
                .setMessage("Version " + version.replaceAll("^[vV]", "") + " ist verfügbar (du hast " + version() + ").\n\nJetzt aktualisieren? Android fragt danach noch einmal zur Installation.")
                .setPositiveButton("Aktualisieren", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int w) { start(apk, sums); }
                }).setNegativeButton("Später", null).show();
    }

    private void start(final String apkUrl, final String sumsUrl) {
        if (Build.VERSION.SDK_INT >= 26 && !activity.getPackageManager().canRequestPackageInstalls()) {
            new AlertDialog.Builder(activity).setTitle("Installation erlauben")
                    .setMessage("Damit sich die App selbst aktualisieren darf, muss Android das einmal für „FireTV Clean Launcher“ erlauben. Danach noch einmal auf Update suchen tippen.")
                    .setPositiveButton("Einstellungen", new DialogInterface.OnClickListener() {
                        @Override public void onClick(DialogInterface d, int w) {
                            activity.startActivity(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + activity.getPackageName())));
                        }
                    }).setNegativeButton("Abbrechen", null).show();
            return;
        }
        toast("Lade das Update …");
        busy = true;
        worker.execute(new Runnable() {
            @Override public void run() {
                String problem = null;
                File file = new File(activity.getCacheDir(), ASSET);
                try {
                    String sums = new String(download(sumsUrl), StandardCharsets.UTF_8);
                    downloadTo(apkUrl, file);
                    String hash = sha256(file);
                    String line = null;
                    for (String l : sums.split("\n")) if (l.contains(ASSET)) line = l.trim().toLowerCase();
                    if (line == null || !line.startsWith(hash)) throw new IOException("Die Prüfsumme der Datei stimmt nicht. Das Update wurde nicht eingespielt.");
                    install(file);
                } catch (Exception e) {
                    problem = e.getMessage();
                }
                final String message = problem;
                ui.post(new Runnable() {
                    @Override public void run() {
                        busy = false;
                        if (message != null) toast("Update fehlgeschlagen: " + message);
                    }
                });
            }
        });
    }

    private void install(File file) throws IOException {
        PackageInstaller installer = activity.getPackageManager().getPackageInstaller();
        PackageInstaller.SessionParams params = new PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL);
        params.setAppPackageName(activity.getPackageName());
        int id = installer.createSession(params);
        try (PackageInstaller.Session session = installer.openSession(id)) {
            try (InputStream in = new FileInputStream(file); OutputStream out = session.openWrite(ASSET, 0, file.length())) {
                byte[] buffer = new byte[64 * 1024];
                int n;
                while ((n = in.read(buffer)) > 0) out.write(buffer, 0, n);
                session.fsync(out);
            }
            Intent intent = new Intent(activity, InstallReceiver.class);
            int flags = PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT >= 31 ? PendingIntent.FLAG_MUTABLE : 0);
            PendingIntent pending = PendingIntent.getBroadcast(activity, id, intent, flags);
            session.commit(pending.getIntentSender());
        }
    }

    private void toast(String text) { Toast.makeText(activity, text, Toast.LENGTH_LONG).show(); }

    // ---- Netzwerk (auch fuer Raphlex)

    private static HttpURLConnection connection(String url) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setRequestProperty("User-Agent", "LumenStudio-Phone");
        c.setConnectTimeout(15000);
        c.setReadTimeout(60000);
        if (c.getResponseCode() / 100 != 2) throw new IOException("Server antwortet mit " + c.getResponseCode());
        return c;
    }

    static byte[] download(String url) throws IOException {
        HttpURLConnection c = connection(url);
        try (InputStream in = c.getInputStream()) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buffer = new byte[32 * 1024];
            int n;
            while ((n = in.read(buffer)) > 0) out.write(buffer, 0, n);
            return out.toByteArray();
        }
    }

    static void downloadTo(String url, File target) throws IOException {
        HttpURLConnection c = connection(url);
        try (InputStream in = c.getInputStream(); OutputStream out = new FileOutputStream(target)) {
            byte[] buffer = new byte[64 * 1024];
            int n;
            while ((n = in.read(buffer)) > 0) out.write(buffer, 0, n);
        }
    }

    static String sha256(File file) throws IOException {
        try (InputStream in = new FileInputStream(file)) {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] buffer = new byte[64 * 1024];
            int n;
            while ((n = in.read(buffer)) > 0) digest.update(buffer, 0, n);
            StringBuilder hex = new StringBuilder();
            for (byte b : digest.digest()) hex.append(String.format("%02x", b));
            return hex.toString();
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IOException(e);
        }
    }
}
