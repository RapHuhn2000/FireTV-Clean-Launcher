package de.lumen.launcher;

import java.util.ArrayList;
import java.util.List;

/** Standard-Kacheln. Hier neue Apps ergaenzen (und im Manifest unter queries). */
final class Catalog {

    static final class Entry {
        final String id;
        final String label;
        /** Akzentfarbe fuer Kacheln ohne eigenes TV-Banner. */
        final int color;
        /** Kandidaten in dieser Reihenfolge; das erste installierte Paket gewinnt. */
        final String[] packages;

        Entry(String id, String label, int color, String... packages) {
            this.id = id;
            this.label = label;
            this.color = color;
            this.packages = packages;
        }
    }

    static final Entry[] ENTRIES = {
        new Entry("youtube", "YouTube", 0xFFB3261E,
                "com.amazon.firetv.youtube", "com.google.android.youtube.tv"),
        new Entry("twitch", "Twitch", 0xFF6441A5,
                "tv.twitch.android.viewer", "tv.twitch.android.app"),
        new Entry("disney", "Disney+", 0xFF11457E,
                "com.disney.disneyplus"),
        new Entry("netflix", "Netflix", 0xFF8C1018,
                "com.netflix.ninja", "com.netflix.mediaclient"),
        new Entry("spotify", "Spotify", 0xFF156B37,
                "com.spotify.tv.android", "com.spotify.music"),
        new Entry("prime", "Prime Video", 0xFF12587A,
                "com.amazon.firebat", "com.amazon.avod.thirdpartyclient",
                "com.amazon.amazonvideo.livingroom"),
        new Entry("raphlex", "Raphlex", 0xFF3B3F8F,
                "dev.raphuhn2000.raphlex"),
    };

    static List<String> defaultIds() {
        List<String> ids = new ArrayList<>();
        for (Entry entry : ENTRIES) {
            ids.add(entry.id);
        }
        ids.add(TileOrder.SETTINGS);
        return ids;
    }

    static Entry find(String id) {
        for (Entry entry : ENTRIES) {
            if (entry.id.equals(id)) {
                return entry;
            }
        }
        return null;
    }

    private Catalog() {
    }
}
