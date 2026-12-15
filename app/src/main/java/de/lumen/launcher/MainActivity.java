package de.lumen.launcher;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Typeface;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.os.Bundle;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.GridLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextClock;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

public final class MainActivity extends Activity {
    private static final int COLUMNS = 4;

    private final Map<String, TileView> tiles = new HashMap<>();
    private TileOrder order;
    private GridLayout grid;
    private Motion motion;
    private TextView hint;
    private String movingId;
    private String orderBeforeMove;
    private String focusedId;
    private boolean menuPressed;
    private String installedSignature = "";

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        loadOrder();
        showBackground();
        FrameLayout frame = new FrameLayout(this);
        motion = new Motion(frame);
        frame.addView(buildLayout());
        setContentView(frame);
    }

    @Override
    protected void onResume() {
        HomeWatch.ensureRunning(this);
        super.onResume();
        HomeService.setVisible(true);
        motion.start(getSharedPreferences(ConfigProvider.PREFS, MODE_PRIVATE)
                .getBoolean(ConfigProvider.KEY_DIM, false));
        // Nur neu aufbauen, wenn sich Apps geaendert haben oder der PC etwas uebertragen hat.
        loadOrder();
        String signature = installedSignature();
        if (tiles.isEmpty() || !signature.equals(installedSignature)) {
            installedSignature = signature;
            showBackground();
            rebuild(focusedId);
        }
    }

    /** Eigener Hintergrund vom PC, sonst das Original (Lichtnetz). */
    private void showBackground() {
        Bitmap picture = BitmapFactory.decodeFile(ConfigProvider.background(this).getAbsolutePath());
        if (picture == null) {
            picture = Backdrop.render(getResources().getDisplayMetrics());
        }
        getWindow().setBackgroundDrawable(new BitmapDrawable(getResources(), picture));
    }

    @Override
    protected void onPause() {
        HomeService.setVisible(false);
        motion.stop();
        if (movingId != null) {
            finishMove(true);
        }
        super.onPause();
    }

    /** Home-Taste, waehrend der Launcher offen ist: zurueck zur ersten Kachel. */
    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        if (intent.hasCategory(Intent.CATEGORY_HOME) && !order.visible.isEmpty()) {
            focusTile(order.visible.get(0));
        }
    }

    @Override
    public void onBackPressed() {
        // Startseite: Zurueck schliesst sie nicht, sonst kaeme die Amazon-Oberflaeche zum Vorschein.
    }

    // ---------------------------------------------------------------- Aufbau

    private boolean compact;

    private View buildLayout() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(48), dp(28), dp(48), dp(20));
        root.setClipChildren(false);
        root.setClipToPadding(false);

        // Kopfzeile: nur Uhr und Datum, rechtsbuendig.
        LinearLayout header = new LinearLayout(this);
        header.setGravity(Gravity.END);

        LinearLayout time = new LinearLayout(this);
        time.setOrientation(LinearLayout.VERTICAL);
        time.setGravity(Gravity.END);
        time.addView(clock("HH:mm", "h:mm a", 30, 0xFFFFFFFF, "sans-serif-light"));
        time.addView(clock("EEEE, d. MMMM", "EEEE, d. MMMM", 13, 0xFF8D93A1, "sans-serif"));
        header.addView(time);
        root.addView(header);

        grid = new GridLayout(this);
        grid.setColumnCount(COLUMNS);
        grid.setClipChildren(false);
        grid.setClipToPadding(false);

        ScrollView scroll = new ScrollView(this);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.setClipChildren(false);
        scroll.setFillViewport(true);
        // Weicher Uebergang statt harter Kante, sobald eine dritte Reihe scrollt.
        scroll.setVerticalFadingEdgeEnabled(true);
        scroll.setFadingEdgeLength(dp(40));
        // Innenabstand, damit vergroesserte Kacheln nicht abgeschnitten werden.
        scroll.setPadding(0, dp(12), 0, dp(12));
        LinearLayout center = new LinearLayout(this);
        center.setGravity(Gravity.CENTER);
        center.setClipChildren(false);
        center.setPadding(0, 0, 0, 0);
        center.addView(grid);
        scroll.addView(center, new ScrollView.LayoutParams(-1, -2));
        LinearLayout.LayoutParams scrollParams = new LinearLayout.LayoutParams(-1, 0, 1);
        scrollParams.topMargin = dp(4);
        // Etwas breiter als der Rand, damit der Schatten der Fokus-Kachel Platz hat.
        scrollParams.leftMargin = -dp(20);
        scrollParams.rightMargin = -dp(20);
        root.addView(scroll, scrollParams);

        hint = text("", 13, 0xFF6F7585, "sans-serif");
        hint.setGravity(Gravity.CENTER);
        root.addView(hint, new LinearLayout.LayoutParams(-1, -2));
        updateHint();
        return root;
    }

    private void rebuild(String focusId) {
        grid.removeAllViews();
        tiles.clear();
        int gap = dp(20);
        // Ab der dritten Reihe kleinere Kacheln, damit alle drei ohne Scrollen sichtbar sind.
        compact = order.visible.size() > 2 * COLUMNS;
        int width = compact ? dp(164)
                : (getResources().getDisplayMetrics().widthPixels - 2 * dp(48)) / COLUMNS - gap;
        for (String id : order.visible) {
            TileView tile = createTile(id, width);
            tiles.put(id, tile);
            addToGrid(tile);
        }
        String target = focusId != null && tiles.containsKey(focusId)
                ? focusId : order.visible.get(0);
        focusTile(target);
    }

    private void addToGrid(TileView tile) {
        GridLayout.LayoutParams params = new GridLayout.LayoutParams();
        int vertical = dp(compact ? 6 : 12);
        params.setMargins(dp(10), vertical, dp(10), vertical);
        grid.addView(tile, params);
    }

    private TileView createTile(final String id, int width) {
        final TileView tile;
        String title = prefs().getString(ConfigProvider.TITLE_PREFIX + id, null);
        // Eigenes Bild vom PC hat Vorrang vor dem Banner der App.
        Drawable custom = Drawable.createFromPath(
                ConfigProvider.tileImage(this, id).getAbsolutePath());
        if (TileOrder.SETTINGS.equals(id)) {
            String label = title != null ? title : getString(R.string.settings);
            tile = new TileView(this, id, label, width);
            if (custom != null) {
                tile.showBanner(custom);
            } else {
                tile.showPlain(0xFF3A4152, getDrawable(R.drawable.ic_settings), label, false);
            }
        } else {
            Catalog.Entry entry = Catalog.find(id);
            String[] candidates = entry != null ? entry.packages
                    : new String[] {id.substring(TileOrder.CUSTOM_PREFIX.length())};
            String installed = Apps.installedPackage(this, candidates);
            String label = title != null ? title
                    : entry != null ? entry.label : Apps.label(this, candidates[0]);
            int color = entry != null ? entry.color : 0xFF343A48;
            tile = new TileView(this, id, label, width);
            if (installed == null) {
                tile.showPlain(color, null, label + "\n" + getString(R.string.not_installed), true);
            } else {
                Drawable banner = custom != null ? custom : Apps.banner(this, installed);
                if (banner != null) {
                    tile.showBanner(banner);
                } else {
                    tile.showPlain(color, Apps.icon(this, installed), label, false);
                }
            }
        }
        tile.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View view) {
                HomeService.quiet(2500);
                open(id);
            }
        });
        tile.setOnLongClickListener(new View.OnLongClickListener() {
            @Override
            public boolean onLongClick(View view) {
                showMenu(id);
                return true;
            }
        });
        tile.setOnFocusChangeListener(new View.OnFocusChangeListener() {
            @Override
            public void onFocusChange(View view, boolean hasFocus) {
                if (hasFocus) {
                    focusedId = id;
                }
            }
        });
        return tile;
    }

    private void loadOrder() {
        SharedPreferences prefs = prefs();
        order = TileOrder.restore(prefs.getString(ConfigProvider.KEY_VISIBLE, null),
                prefs.getString(ConfigProvider.KEY_HIDDEN, null), Catalog.defaultIds());
    }

    private SharedPreferences prefs() {
        return getSharedPreferences(ConfigProvider.PREFS, MODE_PRIVATE);
    }

    private String installedSignature() {
        StringBuilder out = new StringBuilder();
        out.append(prefs().getLong(ConfigProvider.KEY_REVISION, 0))
                .append(TileOrder.serialize(order.visible));
        for (String id : order.visible) {
            Catalog.Entry entry = Catalog.find(id);
            if (entry != null) {
                out.append(Apps.installedPackage(this, entry.packages));
            } else if (id.startsWith(TileOrder.CUSTOM_PREFIX)) {
                out.append(Apps.launchIntent(this,
                        id.substring(TileOrder.CUSTOM_PREFIX.length())) != null);
            }
            out.append(';');
        }
        return out.toString();
    }

    private void focusTile(String id) {
        final TileView tile = tiles.get(id);
        if (tile == null) {
            return;
        }
        focusedId = id;
        tile.post(new Runnable() {
            @Override
            public void run() {
                tile.requestFocus();
            }
        });
    }

    // ---------------------------------------------------------------- Aktionen

    private void open(String id) {
        if (TileOrder.SETTINGS.equals(id)) {
            if (!Apps.openSettings(this)) {
                toast(getString(R.string.settings_failed));
            }
            return;
        }
        Catalog.Entry entry = Catalog.find(id);
        String[] candidates = entry != null ? entry.packages
                : new String[] {id.substring(TileOrder.CUSTOM_PREFIX.length())};
        String installed = Apps.installedPackage(this, candidates);
        if (installed == null) {
            showMissing(entry, candidates[0]);
        } else if (!Apps.start(this, Apps.launchIntent(this, installed))) {
            toast(getString(R.string.launch_failed));
        }
    }

    private void showMissing(Catalog.Entry entry, final String packageName) {
        String label = entry != null ? entry.label : packageName;
        boolean sideload = entry != null && "raphlex".equals(entry.id);
        AlertDialog.Builder dialog = new AlertDialog.Builder(this)
                .setTitle(getString(R.string.missing_title, label))
                .setMessage(sideload ? getString(R.string.missing_raphlex)
                        : getString(R.string.missing_store, label))
                .setNegativeButton(R.string.close, null);
        if (!sideload) {
            dialog.setPositiveButton(R.string.open_store, new DialogInterface.OnClickListener() {
                @Override
                public void onClick(DialogInterface d, int which) {
                    if (!Apps.openStore(MainActivity.this, packageName)) {
                        toast(getString(R.string.launch_failed));
                    }
                }
            });
        }
        dialog.show();
    }

    private void showMenu(final String id) {
        final List<String> labels = new ArrayList<>();
        final List<Runnable> actions = new ArrayList<>();

        labels.add(getString(R.string.move));
        actions.add(new Runnable() {
            @Override
            public void run() {
                startMove(id);
            }
        });
        if (!TileOrder.SETTINGS.equals(id)) {
            labels.add(getString(R.string.hide));
            actions.add(new Runnable() {
                @Override
                public void run() {
                    hideTile(id);
                }
            });
        }
        labels.add(getString(R.string.add));
        actions.add(new Runnable() {
            @Override
            public void run() {
                showAddDialog();
            }
        });
        labels.add(getString(R.string.reset));
        actions.add(new Runnable() {
            @Override
            public void run() {
                confirmReset();
            }
        });

        new AlertDialog.Builder(this)
                .setTitle(tiles.get(id).getContentDescription())
                .setItems(labels.toArray(new String[0]), new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        actions.get(which).run();
                    }
                })
                .show();
    }

    private void hideTile(String id) {
        int index = order.visible.indexOf(id);
        order.hide(id);
        save();
        installedSignature = installedSignature();
        rebuild(order.visible.get(Math.min(index, order.visible.size() - 1)));
    }

    private void showAddDialog() {
        final List<String> ids = new ArrayList<>();
        final List<String> labels = new ArrayList<>();
        List<String> covered = new ArrayList<>();
        for (String id : order.hidden) {
            ids.add(id);
            labels.add(Catalog.find(id).label);
        }
        for (Catalog.Entry entry : Catalog.ENTRIES) {
            for (String packageName : entry.packages) {
                covered.add(packageName);
            }
        }
        for (Map.Entry<String, String> app : Apps.launchable(this).entrySet()) {
            String id = TileOrder.CUSTOM_PREFIX + app.getKey();
            if (!covered.contains(app.getKey()) && !order.visible.contains(id)) {
                ids.add(id);
                labels.add(app.getValue());
            }
        }
        if (ids.isEmpty()) {
            toast(getString(R.string.nothing_to_add));
            return;
        }
        new AlertDialog.Builder(this)
                .setTitle(R.string.add)
                .setItems(labels.toArray(new String[0]), new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        order.show(ids.get(which));
                        save();
                        installedSignature = installedSignature();
                        rebuild(ids.get(which));
                    }
                })
                .show();
    }

    private void confirmReset() {
        new AlertDialog.Builder(this)
                .setTitle(R.string.reset)
                .setMessage(R.string.reset_message)
                .setNegativeButton(R.string.cancel, null)
                .setPositiveButton(R.string.reset_confirm, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        order = TileOrder.restore(null, null, Catalog.defaultIds());
                        save();
                        ConfigProvider.background(MainActivity.this).delete();
                        Motion.file(MainActivity.this).delete();
                        motion.stop();
                        showBackground();
                        installedSignature = installedSignature();
                        rebuild(null);
                    }
                })
                .show();
    }

    // ---------------------------------------------------------------- Verschieben

    private void startMove(String id) {
        movingId = id;
        menuPressed = false;
        orderBeforeMove = TileOrder.serialize(order.visible);
        updateHint();
        tiles.get(id).setMoving(true);
        focusTile(id);
    }

    private void moveBy(int delta) {
        order.move(movingId, delta);
        TileView moving = tiles.get(movingId);
        // Alle Kacheln in neuer Reihenfolge einsetzen; die Views bleiben erhalten.
        grid.removeAllViews();
        for (String id : order.visible) {
            addToGrid(tiles.get(id));
        }
        moving.requestFocus();
        moving.setMoving(true);
        focusTile(movingId);
    }

    private void finishMove(boolean keep) {
        String id = movingId;
        movingId = null;
        tiles.get(id).setMoving(false);
        if (keep) {
            save();
            installedSignature = installedSignature();
        } else {
            order = TileOrder.restore(orderBeforeMove, TileOrder.serialize(order.hidden),
                    Catalog.defaultIds());
            rebuild(id);
        }
        updateHint();
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        int code = event.getKeyCode();
        if (movingId != null && handleMoveKey(event)) {
            return true;
        }
        if (code == KeyEvent.KEYCODE_MENU) {
            // Nur oeffnen, wenn auch das Druecken hier ankam (nicht nach dem Verschieben).
            if (event.getAction() == KeyEvent.ACTION_DOWN) {
                menuPressed = true;
            } else if (menuPressed && focusedId != null) {
                menuPressed = false;
                showMenu(focusedId);
            }
            return true;
        }
        return super.dispatchKeyEvent(event);
    }

    /** Im Verschiebe-Modus steuert das D-Pad die Kachel statt den Fokus. */
    private boolean handleMoveKey(KeyEvent event) {
        boolean down = event.getAction() == KeyEvent.ACTION_DOWN;
        // Bestaetigen erst bei frischem Tastendruck, nicht beim Loslassen des langen Drucks.
        boolean press = down && event.getRepeatCount() == 0;
        switch (event.getKeyCode()) {
            case KeyEvent.KEYCODE_DPAD_LEFT:
                if (down) {
                    moveBy(-1);
                }
                return true;
            case KeyEvent.KEYCODE_DPAD_RIGHT:
                if (down) {
                    moveBy(1);
                }
                return true;
            case KeyEvent.KEYCODE_DPAD_UP:
                if (down) {
                    moveBy(-COLUMNS);
                }
                return true;
            case KeyEvent.KEYCODE_DPAD_DOWN:
                if (down) {
                    moveBy(COLUMNS);
                }
                return true;
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
            case KeyEvent.KEYCODE_MENU:
                if (press) {
                    finishMove(true);
                }
                return true;
            case KeyEvent.KEYCODE_BACK:
                if (press) {
                    finishMove(false);
                }
                return true;
            default:
                return false;
        }
    }

    // ---------------------------------------------------------------- Hilfen

    private void save() {
        prefs().edit()
                .putString(ConfigProvider.KEY_VISIBLE, TileOrder.serialize(order.visible))
                .putString(ConfigProvider.KEY_HIDDEN, TileOrder.serialize(order.hidden))
                .apply();
    }

    private void updateHint() {
        // Im Normalbetrieb bleibt die Zeile leer; der Hinweis erscheint nur beim Verschieben.
        if (movingId == null) {
            hint.setText("");
        } else {
            hint.setText(R.string.hint_move);
        }
        hint.setTextColor(movingId == null ? 0xFF6F7585 : 0xFFFFC857);
    }

    private void toast(String message) {
        Toast.makeText(this, message, Toast.LENGTH_LONG).show();
    }

    private TextView text(String value, int sp, int color, String font) {
        TextView view = new TextView(this);
        view.setText(value);
        view.setTextSize(sp);
        view.setTextColor(color);
        view.setTypeface(Typeface.create(font, Typeface.NORMAL));
        return view;
    }

    private TextClock clock(String format24, String format12, int sp, int color, String font) {
        TextClock view = new TextClock(this);
        view.setFormat24Hour(format24);
        view.setFormat12Hour(format12);
        view.setTextSize(sp);
        view.setTextColor(color);
        view.setTypeface(Typeface.create(font, Typeface.NORMAL));
        view.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return view;
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }
}
