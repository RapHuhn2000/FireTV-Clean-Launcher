package de.lumen.studio;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

/**
 * Layout als Vorlage: eine ZIP-Datei mit layout.json und allen Bildern.
 * Enthaelt Kacheln, Reihenfolge, Namen, Bilder und Hintergrund. Nicht enthalten: IP-Adresse und Schalter.
 */
final class LayoutFile {
    private static final String JSON = "layout.json";
    private static final long MAX_TOTAL = 200L * 1024 * 1024;
    private static final long MAX_JSON = 2L * 1024 * 1024;

    private LayoutFile() {}

    static void write(Model m, OutputStream target) throws Exception {
        final Map<String, String> names = new LinkedHashMap<String, String>();
        JSONObject o = new JSONObject();
        o.put("format", "firetv-clean-launcher-layout").put("version", 1);
        o.put("background", m.background).put("backgroundColor", m.backgroundColor).put("backgroundBright", m.backgroundBright);

        String bgImage = entry(names, m.backgroundImage), bgMotion = entry(names, m.backgroundMotion);
        if (bgImage != null) o.put("backgroundImage", bgImage);
        if (bgMotion != null) o.put("backgroundMotion", bgMotion);
        if ("image".equals(m.background) && bgImage == null) o.put("background", "original");
        if ("motion".equals(m.background) && bgMotion == null) o.put("background", "original");

        JSONArray tiles = new JSONArray(), designs = new JSONArray();
        for (Model.Tile t : m.tiles) tiles.put(tile(names, t));
        for (Model.Tile t : m.designs.values()) designs.put(tile(names, t));
        o.put("tiles", tiles).put("designs", designs);

        try (ZipOutputStream zip = new ZipOutputStream(target)) {
            zip.putNextEntry(new ZipEntry(JSON));
            zip.write(o.toString(2).getBytes(StandardCharsets.UTF_8));
            zip.closeEntry();
            byte[] buffer = new byte[64 * 1024];
            for (Map.Entry<String, String> e : names.entrySet()) {
                zip.putNextEntry(new ZipEntry(e.getValue()));
                try (InputStream in = new FileInputStream(e.getKey())) {
                    int n;
                    while ((n = in.read(buffer)) > 0) zip.write(buffer, 0, n);
                }
                zip.closeEntry();
            }
        }
    }

    private static JSONObject tile(Map<String, String> names, Model.Tile t) throws Exception {
        JSONObject o = t.toJson();
        if (o.has("image")) {
            String e = entry(names, o.optString("image"));
            if (e == null) {
                o.remove("image");
                if ("image".equals(o.optString("mode"))) o.put("mode", "original");
            } else {
                o.put("image", e);
            }
        }
        return o;
    }

    private static String entry(Map<String, String> names, String path) {
        if (path == null) return null;
        File f = new File(path);
        if (!f.isFile()) return null;
        String known = names.get(path);
        if (known == null) {
            known = "images/" + names.size() + "-" + f.getName();
            names.put(path, known);
        }
        return known;
    }

    /** Liest eine Vorlage und ersetzt Kacheln und Hintergrund im Modell. Bei einem Fehler bleibt das Modell unveraendert. */
    static void read(Model m, InputStream source, File imagesDir) throws Exception {
        JSONObject o = null;
        Map<String, String> files = new HashMap<String, String>();
        List<File> created = new ArrayList<File>();
        long total = 0;
        try (ZipInputStream zip = new ZipInputStream(source)) {
            ZipEntry e;
            byte[] buffer = new byte[64 * 1024];
            while ((e = zip.getNextEntry()) != null) {
                if (e.isDirectory()) continue;
                String name = e.getName();
                if (JSON.equals(name)) {
                    ByteArrayOutputStream bytes = new ByteArrayOutputStream();
                    int n;
                    while ((n = zip.read(buffer)) > 0) {
                        total += n;
                        if (bytes.size() + n > MAX_JSON) throw new IOException("Die Datei ist keine gültige Vorlage.");
                        bytes.write(buffer, 0, n);
                    }
                    o = new JSONObject(new String(bytes.toByteArray(), StandardCharsets.UTF_8));
                } else if (name.startsWith("images/")) {
                    String ext = extension(name);
                    if (ext == null) continue;
                    File out = new File(imagesDir, UUID.randomUUID().toString().replace("-", "") + ext);
                    created.add(out);
                    try (OutputStream os = new FileOutputStream(out)) {
                        int n;
                        while ((n = zip.read(buffer)) > 0) {
                            total += n;
                            if (total > MAX_TOTAL) throw new IOException("Die Vorlage ist zu groß.");
                            os.write(buffer, 0, n);
                        }
                    }
                    files.put(name, out.getPath());
                }
            }
            if (o == null || !"firetv-clean-launcher-layout".equals(o.optString("format")) || o.optJSONArray("tiles") == null) {
                throw new IOException("Das ist keine Layout-Vorlage von FireTV Clean Launcher.");
            }

            List<Model.Tile> tiles = new ArrayList<Model.Tile>();
            JSONArray ta = o.getJSONArray("tiles");
            for (int i = 0; i < ta.length(); i++) tiles.add(restore(ta.getJSONObject(i), files));
            if (tiles.isEmpty()) throw new IOException("Die Vorlage enthält keine Kacheln.");
            Map<String, Model.Tile> designs = new LinkedHashMap<String, Model.Tile>();
            JSONArray da = o.optJSONArray("designs");
            if (da != null) for (int i = 0; i < da.length(); i++) {
                Model.Tile t = restore(da.getJSONObject(i), files);
                designs.put(t.id, t);
            }

            String background = o.optString("background", "original");
            String image = files.get(o.optString("backgroundImage"));
            String motion = files.get(o.optString("backgroundMotion"));
            if ("image".equals(background) && image == null) background = "original";
            if ("motion".equals(background) && motion == null) background = "original";

            m.tiles = tiles;
            m.designs.clear();
            m.designs.putAll(designs);
            m.background = background;
            m.backgroundImage = image;
            m.backgroundMotion = motion;
            m.backgroundColor = o.optString("backgroundColor", Model.PALETTE[0]);
            m.backgroundBright = o.optBoolean("backgroundBright");
            created.clear(); // wird benutzt, nicht aufraeumen
        } finally {
            for (File f : created) f.delete();
        }
    }

    private static Model.Tile restore(JSONObject json, Map<String, String> files) {
        Model.Tile t = Model.Tile.fromJson(json);
        if (t.image != null) {
            t.image = files.get(t.image);
            if (t.image == null && "image".equals(t.mode)) t.mode = "original";
        }
        return t;
    }

    private static String extension(String name) {
        String n = name.toLowerCase(Locale.ROOT);
        if (n.endsWith(".png")) return ".png";
        if (n.endsWith(".jpg") || n.endsWith(".jpeg")) return ".jpg";
        if (n.endsWith(".gif")) return ".gif";
        if (n.endsWith(".webp")) return ".webp";
        if (n.endsWith(".mp4")) return ".mp4";
        return null;
    }
}
