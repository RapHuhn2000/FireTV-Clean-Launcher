package de.lumen.launcher;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.drawable.Drawable;
import android.net.Uri;
import android.os.Bundle;
import android.os.ParcelFileDescriptor;
import android.util.Base64;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Schnittstelle fuer das PC-Programm ueber "adb shell content". Verlangt die Berechtigung DUMP,
 * die nur die ADB-Shell besitzt, keine normale App. Alle Dateien bleiben im privaten App-Speicher.
 *
 * read  /state          Kacheln und installierte Apps als JSON (erzeugt auch die App-Banner)
 * read  /banner/NAME    Banner einer App
 * read  /tile/NAME      eigenes Kachelbild
 * write /tile/NAME      eigenes Kachelbild speichern
 * read  /background     eigener Hintergrund
 * write /background     eigenen Hintergrund speichern
 * write /config         neue Anordnung ablegen, danach call "apply"
 *
 * Aeltere Android-Versionen (Fire OS 6, Android 7) kennen "content read/write/call" nicht, nur
 * insert und query. Dafuer gibt es einen gleichwertigen Weg in kleinen Stuecken (Base64):
 * query  /get/PFAD?off=N&len=M   Stueck lesen: Spalten data (Base64) und total (Dateigroesse)
 * query  /sha/PFAD               SHA-256 der Datei zum Gegenpruefen
 * query  /result                 Ausgang des letzten "apply"
 * insert /put/PFAD  off:l:N data:s:BASE64   Stueck schreiben (off 0 leert die Datei zuerst)
 * insert /apply                  wie call "apply"
 */
public final class ConfigProvider extends ContentProvider {
    static final String PREFS = "tiles";
    static final String KEY_VISIBLE = "visible";
    static final String KEY_HIDDEN = "hidden";
    static final String KEY_REVISION = "revision";
    static final String TITLE_PREFIX = "title:";
    static final String KEY_DIM = "motion_dim";
    private static final String PERMISSION = "android.permission.DUMP";
    private static final Pattern SAFE_NAME = Pattern.compile("[A-Za-z0-9_.-]+\\.png");

    /** Eigenes Kachelbild, falls das PC-Programm eines uebertragen hat. */
    static File tileImage(Context context, String id) {
        return new File(folder(context, "tiles"), fileName(id));
    }

    /** Eigener Hintergrund; fehlt die Datei, gilt das Original. */
    static File background(Context context) {
        return new File(context.getFilesDir(), "background.jpg");
    }

    private static String fileName(String id) {
        return id.replace(':', '_') + ".png";
    }

    private static File folder(Context context, String name) {
        File folder = new File(context.getFilesDir(), name);
        folder.mkdirs();
        return folder;
    }

    @Override
    public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
        Context context = getContext();
        context.enforceCallingOrSelfPermission(PERMISSION, null);
        List<String> path = uri.getPathSegments();
        File file;
        try {
            file = resolve(context, path);
        } catch (IOException | JSONException e) {
            throw new FileNotFoundException(e.getMessage());
        }
        if (file == null) {
            throw new FileNotFoundException(uri.toString());
        }
        int flags = mode.contains("w")
                ? ParcelFileDescriptor.MODE_WRITE_ONLY | ParcelFileDescriptor.MODE_CREATE
                        | ParcelFileDescriptor.MODE_TRUNCATE
                : ParcelFileDescriptor.MODE_READ_ONLY;
        return ParcelFileDescriptor.open(file, flags);
    }

    /** Welche Datei gehoert zu /kind/name? null bei unbekannten oder unsicheren Namen. */
    private static File resolve(Context context, List<String> path) throws IOException, JSONException {
        String kind = path.isEmpty() ? "" : path.get(0);
        String name = path.size() > 1 ? path.get(1) : "";
        if ("state".equals(kind)) {
            return writeState(context);
        } else if ("background".equals(kind)) {
            return background(context);
        } else if ("motion".equals(kind)) {
            return Motion.file(context);
        } else if ("config".equals(kind)) {
            return new File(context.getFilesDir(), "config.json");
        } else if (("tile".equals(kind) || "banner".equals(kind)) && SAFE_NAME.matcher(name).matches()) {
            return new File(folder(context, "tile".equals(kind) ? "tiles" : "banners"), name);
        }
        return null;
    }

    /** Ausgang des letzten "apply" ueber insert, damit ihn der Aufrufer per query lesen kann. */
    private static volatile String lastResult = "";

    /** Android prueft bei call() keine Berechtigung selbst, deshalb ausdruecklich. */
    @Override
    public Bundle call(String method, String arg, Bundle extras) {
        getContext().enforceCallingOrSelfPermission(PERMISSION, null);
        Bundle result = new Bundle();
        if ("apply".equals(method)) {
            try {
                apply(getContext());
                result.putString("result", "ok");
            } catch (IOException | JSONException e) {
                result.putString("result", "error: " + e.getMessage());
            }
        }
        return result;
    }

    private static void apply(Context context) throws IOException, JSONException {
        File source = new File(context.getFilesDir(), "config.json");
        JSONObject config = new JSONObject(read(source));
        TileOrder order = TileOrder.restore(TileOrder.serialize(strings(config, "visible")),
                TileOrder.serialize(strings(config, "hidden")), Catalog.defaultIds());

        SharedPreferences prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        SharedPreferences.Editor editor = prefs.edit();
        for (String key : prefs.getAll().keySet()) {
            if (key.startsWith(TITLE_PREFIX)) {
                editor.remove(key);
            }
        }
        JSONObject titles = config.optJSONObject("titles");
        if (titles != null) {
            JSONArray ids = titles.names();
            for (int i = 0; ids != null && i < ids.length(); i++) {
                editor.putString(TITLE_PREFIX + ids.getString(i), titles.getString(ids.getString(i)));
            }
        }
        editor.putString(KEY_VISIBLE, TileOrder.serialize(order.visible))
                .putString(KEY_HIDDEN, TileOrder.serialize(order.hidden))
                .putLong(KEY_REVISION, System.currentTimeMillis())
                .commit();

        // Bilder entfernen, die nicht mehr gewuenscht sind.
        List<String> keep = new ArrayList<>();
        for (String id : strings(config, "images")) {
            keep.add(fileName(id));
        }
        File[] images = folder(context, "tiles").listFiles();
        for (int i = 0; images != null && i < images.length; i++) {
            if (!keep.contains(images[i].getName())) {
                images[i].delete();
            }
        }
        if (config.optBoolean("motion")) {
            boolean dim = config.optBoolean("dim");
            prefs.edit().putBoolean(KEY_DIM, dim).commit();
            Motion.saveStill(context, dim, background(context));
        } else {
            Motion.file(context).delete();
            if (!config.optBoolean("background")) {
                background(context).delete();
            }
        }
        source.delete();
    }

    private static File writeState(Context context) throws IOException, JSONException {
        SharedPreferences prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        TileOrder order = TileOrder.restore(prefs.getString(KEY_VISIBLE, null),
                prefs.getString(KEY_HIDDEN, null), Catalog.defaultIds());

        JSONObject titles = new JSONObject();
        for (Map.Entry<String, ?> entry : prefs.getAll().entrySet()) {
            if (entry.getKey().startsWith(TITLE_PREFIX)) {
                titles.put(entry.getKey().substring(TITLE_PREFIX.length()), entry.getValue());
            }
        }
        JSONArray images = new JSONArray();
        for (String id : order.visible) {
            if (tileImage(context, id).isFile()) {
                images.put(id);
            }
        }
        JSONArray apps = new JSONArray();
        File banners = folder(context, "banners");
        for (Map.Entry<String, String> app : Apps.launchable(context).entrySet()) {
            Drawable banner = Apps.banner(context, app.getKey());
            if (banner != null) {
                save(banner, new File(banners, app.getKey() + ".png"));
            }
            apps.put(new JSONObject().put("package", app.getKey())
                    .put("label", app.getValue()).put("banner", banner != null));
        }

        JSONObject state = new JSONObject()
                .put("visible", new JSONArray(order.visible))
                .put("hidden", new JSONArray(order.hidden))
                .put("titles", titles)
                .put("images", images)
                .put("apps", apps)
                .put("background", background(context).isFile())
                .put("motion", Motion.file(context).isFile())
                .put("dim", prefs.getBoolean(KEY_DIM, false));
        File target = new File(context.getFilesDir(), "state.json");
        try (FileOutputStream out = new FileOutputStream(target)) {
            out.write(state.toString().getBytes("UTF-8"));
        }
        return target;
    }

    private static void save(Drawable drawable, File target) throws IOException {
        Bitmap bitmap = Bitmap.createBitmap(320, 180, Bitmap.Config.ARGB_8888);
        drawable.setBounds(0, 0, 320, 180);
        drawable.draw(new Canvas(bitmap));
        try (FileOutputStream out = new FileOutputStream(target)) {
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, out);
        }
        bitmap.recycle();
    }

    private static String read(File file) throws IOException {
        byte[] data = new byte[(int) file.length()];
        try (FileInputStream in = new FileInputStream(file)) {
            int offset = 0;
            while (offset < data.length) {
                int count = in.read(data, offset, data.length - offset);
                if (count < 0) {
                    break;
                }
                offset += count;
            }
        }
        return new String(data, "UTF-8");
    }

    private static List<String> strings(JSONObject object, String key) throws JSONException {
        List<String> result = new ArrayList<>();
        JSONArray array = object.optJSONArray(key);
        for (int i = 0; array != null && i < array.length(); i++) {
            result.add(array.getString(i));
        }
        return result;
    }

    // Kein Datenbank-Zugriff: die uebrigen Methoden eines ContentProviders bleiben leer.

    @Override
    public boolean onCreate() {
        return true;
    }

    @Override
    public Cursor query(Uri uri, String[] projection, String selection, String[] args, String sort) {
        Context context = getContext();
        context.enforceCallingOrSelfPermission(PERMISSION, null);
        List<String> path = uri.getPathSegments();
        String op = path.isEmpty() ? "" : path.get(0);
        MatrixCursor cursor = new MatrixCursor(new String[] {"data", "total"});
        if ("result".equals(op)) {
            cursor.addRow(new Object[] {lastResult, 0});
            return cursor;
        }
        try {
            File file = resolve(context, path.subList(Math.min(1, path.size()), path.size()));
            if (file == null || !file.isFile()) {
                cursor.addRow(new Object[] {"", -1});
                return cursor;
            }
            if ("sha".equals(op)) {
                MessageDigest digest = MessageDigest.getInstance("SHA-256");
                try (FileInputStream in = new FileInputStream(file)) {
                    byte[] buffer = new byte[65536];
                    int count;
                    while ((count = in.read(buffer)) > 0) {
                        digest.update(buffer, 0, count);
                    }
                }
                StringBuilder hex = new StringBuilder();
                for (byte b : digest.digest()) {
                    hex.append(String.format("%02x", b & 0xff));
                }
                cursor.addRow(new Object[] {hex.toString(), file.length()});
            } else if ("get".equals(op)) {
                long offset = Long.parseLong(String.valueOf(uri.getQueryParameter("off")));
                int length = Math.min(Integer.parseInt(String.valueOf(uri.getQueryParameter("len"))), 131072);
                byte[] data = new byte[(int) Math.max(0, Math.min(length, file.length() - offset))];
                try (RandomAccessFile in = new RandomAccessFile(file, "r")) {
                    in.seek(offset);
                    in.readFully(data);
                }
                cursor.addRow(new Object[] {Base64.encodeToString(data, Base64.NO_WRAP), file.length()});
            }
        } catch (Exception e) {
            cursor.addRow(new Object[] {"error: " + e.getMessage(), -1});
        }
        return cursor;
    }

    @Override
    public String getType(Uri uri) {
        return null;
    }

    @Override
    public Uri insert(Uri uri, ContentValues values) {
        Context context = getContext();
        context.enforceCallingOrSelfPermission(PERMISSION, null);
        List<String> path = uri.getPathSegments();
        String op = path.isEmpty() ? "" : path.get(0);
        if ("apply".equals(op)) {
            try {
                apply(context);
                lastResult = "ok";
            } catch (IOException | JSONException e) {
                lastResult = "error: " + e.getMessage();
            }
            return null;
        }
        if (!"put".equals(op) || values == null || path.size() < 2 || "state".equals(path.get(1))) {
            throw new IllegalArgumentException(uri.toString());
        }
        try {
            File file = resolve(context, path.subList(1, path.size()));
            Long offset = values.getAsLong("off");
            String data = values.getAsString("data");
            if (file == null || offset == null || data == null) {
                throw new IllegalArgumentException(uri.toString());
            }
            byte[] bytes = Base64.decode(data, Base64.DEFAULT);
            try (RandomAccessFile out = new RandomAccessFile(file, "rw")) {
                if (offset == 0) {
                    out.setLength(0);
                }
                out.seek(offset);
                out.write(bytes);
            }
        } catch (IOException | JSONException e) {
            throw new IllegalStateException(e.getMessage());
        }
        return null;
    }

    @Override
    public int delete(Uri uri, String selection, String[] args) {
        return 0;
    }

    @Override
    public int update(Uri uri, ContentValues values, String selection, String[] args) {
        return 0;
    }
}
