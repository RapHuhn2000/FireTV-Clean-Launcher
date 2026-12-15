package de.lumen.studio;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Daten der Gestaltung: Kacheln, Hintergrund, Einstellungen. Gleiche Bedeutung wie in Lumen Studio am PC. */
final class Model {
    static final String SETTINGS = "settings";
    static final String CUSTOM = "pkg:";
    static final String[] IDS = {"youtube", "twitch", "disney", "netflix", "spotify", "prime", "raphlex", SETTINGS};
    static final String[] PALETTE = {"#3B3F8F", "#5B5FE0", "#12587A", "#0F766E", "#156B37", "#8C1018", "#B3261E", "#9A5B00", "#6441A5", "#2A2F3B"};

    static final class App {
        final String label, color;
        final String[] packages;
        App(String label, String color, String... packages) { this.label = label; this.color = color; this.packages = packages; }
    }

    static final Map<String, App> APPS = new LinkedHashMap<String, App>();
    static {
        APPS.put("youtube", new App("YouTube", "#B3261E", "com.amazon.firetv.youtube", "com.google.android.youtube.tv"));
        APPS.put("twitch", new App("Twitch", "#6441A5", "tv.twitch.android.viewer", "tv.twitch.android.app"));
        APPS.put("disney", new App("Disney+", "#11457E", "com.disney.disneyplus"));
        APPS.put("netflix", new App("Netflix", "#8C1018", "com.netflix.ninja", "com.netflix.mediaclient"));
        APPS.put("spotify", new App("Spotify", "#156B37", "com.spotify.tv.android", "com.spotify.music"));
        APPS.put("prime", new App("Prime Video", "#12587A", "com.amazon.firebat", "com.amazon.avod.thirdpartyclient", "com.amazon.amazonvideo.livingroom"));
        APPS.put("raphlex", new App("Raphlex", "#3B3F8F", "dev.raphuhn2000.raphlex"));
        APPS.put(SETTINGS, new App("Einstellungen", "#3A4152"));
    }

    /** Name, Paketname: fuehrt auf dem Fernseher direkt zur Appstore-Seite. */
    static final String[][] STORE_APPS = {
        {"Twitch", "tv.twitch.android.viewer"}, {"Netflix", "com.netflix.ninja"},
        {"YouTube", "com.amazon.firetv.youtube"}, {"Disney+", "com.disney.disneyplus"},
        {"Spotify", "com.spotify.tv.android"}, {"ARD Mediathek", "de.swr.ard.avp.mobile.android.amazon"},
        {"ZDFmediathek", "com.zdf.android.mediathek"}, {"ServusTV On", "com.mautilus.servus.amazonfiretv"},
        {"Plex", "com.plexapp.android"}, {"Pluto TV", "tv.pluto.android"},
        {"VLC", "org.videolan.vlc"}, {"Downloader", "com.esaba.downloader"}
    };

    static final class Tile {
        String id, title, mode = "original", color, image;

        Tile(String id) {
            this.id = id;
            App app = APPS.get(id);
            color = app != null ? app.color : "#2A2F3B";
        }

        Tile copy() {
            Tile t = new Tile(id);
            t.title = title; t.mode = mode; t.color = color; t.image = image;
            return t;
        }

        JSONObject toJson() throws JSONException {
            JSONObject o = new JSONObject();
            o.put("id", id).put("mode", mode).put("color", color);
            if (title != null) o.put("title", title);
            if (image != null) o.put("image", image);
            return o;
        }

        static Tile fromJson(JSONObject o) {
            Tile t = new Tile(o.optString("id"));
            t.title = o.has("title") && !o.isNull("title") ? o.optString("title") : null;
            t.mode = o.optString("mode", "original");
            t.color = o.optString("color", t.color);
            t.image = o.has("image") && !o.isNull("image") ? o.optString("image") : null;
            return t;
        }
    }

    String ip = "";
    boolean home = true, raphlex, appsOnly, noUpdateCheck;
    String background = "original"; // original | image | color | motion
    String backgroundImage, backgroundMotion, backgroundColor = PALETTE[0];
    boolean backgroundBright;
    List<Tile> tiles = new ArrayList<Tile>();
    /** Gestaltung auch von Kacheln merken, die gerade nicht auf der Startseite liegen. */
    final Map<String, Tile> designs = new LinkedHashMap<String, Tile>();

    Tile newTile(String id) {
        Tile known = designs.get(id);
        return known != null ? known : new Tile(id);
    }

    void defaultTiles() {
        tiles = new ArrayList<Tile>();
        for (String id : IDS) tiles.add(newTile(id));
    }

    static Model load(File file) {
        Model m = new Model();
        try {
            if (file.exists()) {
                JSONObject o = new JSONObject(new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8));
                m.ip = o.optString("ip", "");
                m.home = o.optBoolean("home", true);
                m.raphlex = o.optBoolean("raphlex");
                m.appsOnly = o.optBoolean("appsOnly");
                m.noUpdateCheck = o.optBoolean("noUpdateCheck");
                m.background = o.optString("background", "original");
                m.backgroundImage = o.has("backgroundImage") ? o.optString("backgroundImage") : null;
                m.backgroundMotion = o.has("backgroundMotion") ? o.optString("backgroundMotion") : null;
                m.backgroundColor = o.optString("backgroundColor", PALETTE[0]);
                m.backgroundBright = o.optBoolean("backgroundBright");
                JSONArray designs = o.optJSONArray("designs");
                if (designs != null) for (int i = 0; i < designs.length(); i++) {
                    Tile t = Tile.fromJson(designs.getJSONObject(i));
                    m.designs.put(t.id, t);
                }
                JSONArray tiles = o.optJSONArray("tiles");
                if (tiles != null) for (int i = 0; i < tiles.length(); i++) {
                    Tile t = Tile.fromJson(tiles.getJSONObject(i));
                    m.tiles.add(t);
                }
            }
        } catch (Exception e) {
            m = new Model(); // beschaedigte Datei: neu anfangen
        }
        if (m.tiles.isEmpty()) m.defaultTiles();
        return m;
    }

    void save(File file) {
        try {
            for (Tile t : tiles) designs.put(t.id, t);
            JSONObject o = new JSONObject();
            o.put("ip", ip).put("home", home).put("raphlex", raphlex).put("appsOnly", appsOnly).put("noUpdateCheck", noUpdateCheck);
            o.put("background", background).put("backgroundColor", backgroundColor).put("backgroundBright", backgroundBright);
            if (backgroundImage != null) o.put("backgroundImage", backgroundImage);
            if (backgroundMotion != null) o.put("backgroundMotion", backgroundMotion);
            JSONArray t = new JSONArray(), d = new JSONArray();
            for (Tile tile : tiles) t.put(tile.toJson());
            for (Tile tile : designs.values()) d.put(tile.toJson());
            o.put("tiles", t).put("designs", d);
            Files.write(file.toPath(), o.toString().getBytes(StandardCharsets.UTF_8));
        } catch (JSONException | IOException ignored) {
        }
    }
}
