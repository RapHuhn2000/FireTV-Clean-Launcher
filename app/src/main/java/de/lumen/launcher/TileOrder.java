package de.lumen.launcher;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Reihenfolge und Sichtbarkeit der Kacheln als reine Logik ohne Android-Abhaengigkeiten.
 * IDs sind Katalog-IDs ("netflix") oder selbst hinzugefuegte Apps ("pkg:com.example").
 */
final class TileOrder {
    static final String SETTINGS = "settings";
    static final String CUSTOM_PREFIX = "pkg:";

    final List<String> visible;
    final List<String> hidden;

    private TileOrder(List<String> visible, List<String> hidden) {
        this.visible = visible;
        this.hidden = hidden;
    }

    /** Stellt den gespeicherten Stand her; neue Standard-Apps eines Updates werden angehaengt. */
    static TileOrder restore(String savedVisible, String savedHidden, List<String> defaults) {
        List<String> visible = parse(savedVisible, defaults);
        List<String> hidden = parse(savedHidden, defaults);
        hidden.remove(SETTINGS);
        hidden.removeAll(visible);
        for (String id : defaults) {
            if (!visible.contains(id) && !hidden.contains(id)) {
                visible.add(id);
            }
        }
        return new TileOrder(visible, hidden);
    }

    private static List<String> parse(String saved, List<String> defaults) {
        List<String> result = new ArrayList<>();
        if (saved == null || saved.isEmpty()) {
            return result;
        }
        for (String id : Arrays.asList(saved.split(","))) {
            boolean known = defaults.contains(id) || id.startsWith(CUSTOM_PREFIX);
            if (known && !result.contains(id)) {
                result.add(id);
            }
        }
        return result;
    }

    static String serialize(List<String> ids) {
        StringBuilder out = new StringBuilder();
        for (String id : ids) {
            if (out.length() > 0) {
                out.append(',');
            }
            out.append(id);
        }
        return out.toString();
    }

    /** Verschiebt eine Kachel und liefert ihre neue Position. */
    int move(String id, int delta) {
        int from = visible.indexOf(id);
        if (from < 0) {
            return -1;
        }
        int to = Math.max(0, Math.min(visible.size() - 1, from + delta));
        visible.remove(from);
        visible.add(to, id);
        return to;
    }

    void hide(String id) {
        if (SETTINGS.equals(id) || !visible.remove(id)) {
            return;
        }
        // Selbst hinzugefuegte Apps werden entfernt, Standard-Apps nur ausgeblendet.
        if (!id.startsWith(CUSTOM_PREFIX)) {
            hidden.add(id);
        }
    }

    void show(String id) {
        hidden.remove(id);
        if (!visible.contains(id)) {
            visible.add(id);
        }
    }
}
