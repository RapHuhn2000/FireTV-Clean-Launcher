package de.lumen.launcher;

import java.util.Arrays;
import java.util.List;

/** Tests der Reihenfolge-Logik; laufen ohne Android mit einem normalen JDK. */
public final class TileOrderTest {
    private static final List<String> DEFAULTS = Arrays.asList("a", "b", "c", "settings");

    public static void main(String[] args) {
        check(TileOrder.restore(null, null, DEFAULTS).visible, "a,b,c,settings");

        TileOrder order = TileOrder.restore(null, null, DEFAULTS);
        order.move("c", -2);
        check(order.visible, "c,a,b,settings");
        order.move("c", -5);
        check(order.visible, "c,a,b,settings");
        order.move("c", 99);
        check(order.visible, "a,b,settings,c");

        order.hide("b");
        check(order.visible, "a,settings,c");
        check(order.hidden, "b");
        order.hide("settings");
        check(order.visible, "a,settings,c");

        TileOrder reloaded = TileOrder.restore(TileOrder.serialize(order.visible),
                TileOrder.serialize(order.hidden), DEFAULTS);
        check(reloaded.visible, "a,settings,c");
        check(reloaded.hidden, "b");
        reloaded.show("b");
        check(reloaded.visible, "a,settings,c,b");
        check(reloaded.hidden, "");

        reloaded.show("pkg:x.y");
        reloaded.hide("pkg:x.y");
        check(reloaded.hidden, "");

        // Unbekannte und doppelte IDs verschwinden, fehlende Standards werden ergaenzt.
        check(TileOrder.restore("b,b,zzz,pkg:x.y", "settings", DEFAULTS).visible,
                "b,pkg:x.y,a,c,settings");

        System.out.println("TileOrderTest: alle Pruefungen bestanden");
    }

    private static void check(List<String> actual, String expected) {
        String got = TileOrder.serialize(actual);
        if (!got.equals(expected)) {
            throw new AssertionError("erwartet " + expected + ", erhalten " + got);
        }
    }
}
