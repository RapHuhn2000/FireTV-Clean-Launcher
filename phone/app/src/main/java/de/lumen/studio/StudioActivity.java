package de.lumen.studio;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.DialogInterface;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.InputFilter;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.CompoundButton;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Lumen Studio fuers Handy: gestaltet die Fire-TV-Startseite und schickt sie per WLAN auf den Stick. */
public class StudioActivity extends Activity implements TvPreview.Host {
    static final int REQ_TILE = 1, REQ_BG = 2, REQ_MOTION = 3, REQ_APK = 4, REQ_DIAG = 5, REQ_LAYOUT_SAVE = 6, REQ_LAYOUT_LOAD = 7;
    static final long MOTION_LIMIT = 30L * 1024 * 1024;
    static final int BG = 0xFF15101E, PANEL = 0xFF1F1931, FIELD = 0xFF2B2342, TEXT = 0xFFF5EFE8, MUTED = 0xFFB8ABC4, ACCENT = 0xFFF2A65A, ROSE = 0xFFE88FB0;

    interface Job { void run() throws Exception; }

    interface Picked { void accept(String hex); }

    private Model model;
    private File designFile, imagesDir, stickDir;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final Map<String, String> installed = new LinkedHashMap<String, String>(); // Paket -> Name
    private final Map<String, String> banners = new HashMap<String, String>();        // Paket -> Datei
    private final List<String> removable = new ArrayList<String>();
    private final Map<String, Bitmap> bitmaps = new HashMap<String, Bitmap>();
    private boolean loadedFromStick, busy, updating;
    private String loadedIp;
    private Model.Tile selected;
    private String shownBackground;
    private String pendingDiagnose;

    private EditText ipBox, titleBox;
    private Button scanButton;
    private boolean scanning;
    private LinearLayout scanList;
    private Switch appsOnlySwitch, homeSwitch, raphlexSwitch, dimSwitch;
    private TvPreview preview;
    private RadioButton modeOriginal, modeImage, modeColor;
    private Button removeButton;
    private LinearLayout designBox;
    private TextView status;
    private ProgressBar progress;
    private final List<Button> actionButtons = new ArrayList<Button>();
    private Button layoutButton;
    private Updater updater;
    private Button sendButton, addButton;
    private Section editorSection;

    /** Einklappbarer Bereich: nur die Ueberschrift ist sichtbar, bis man darauf tippt. */
    private final class Section {
        final LinearLayout root;
        final LinearLayout body;
        final TextView head;
        final String title;

        Section(String title, LinearLayout body, boolean open) {
            this.title = title;
            this.body = body;
            root = card();
            head = label("", 16, TEXT);
            head.setPadding(0, dp(2), 0, dp(2));
            head.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) { set(Section.this.body.getVisibility() != View.VISIBLE); }
            });
            body.setPadding(0, dp(12), 0, 0);
            root.addView(head, new LinearLayout.LayoutParams(-1, -2));
            root.addView(body, new LinearLayout.LayoutParams(-1, -2));
            set(open);
        }

        void set(boolean open) {
            body.setVisibility(open ? View.VISIBLE : View.GONE);
            head.setText(title + (open ? "  ▴" : "  ▾"));
        }
    }

    private LinearLayout vbox() {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.VERTICAL);
        return l;
    }

    private Section collapsible(String title, LinearLayout body, boolean open) { return new Section(title, body, open); }

    // ------------------------------------------------------------------ Start

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        designFile = new File(getFilesDir(), "design.json");
        imagesDir = new File(getFilesDir(), "images");
        stickDir = new File(getFilesDir(), "stick");
        imagesDir.mkdirs();
        model = Model.load(designFile);
        selected = model.tiles.get(0);
        updater = new Updater(this, ui, worker);
        build();
        loadCachedApps();
        refresh();
        showMode();
        if (!model.noUpdateCheck) updater.check(false);
    }

    @Override
    protected void onPause() {
        super.onPause();
        saveSettings();
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        worker.shutdown();
    }

    // ------------------------------------------------------------------ Aufbau der Oberflaeche

    private int dp(float v) { return Math.round(v * getResources().getDisplayMetrics().density); }

    private GradientDrawable rounded(int color, float radius) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(dp(radius));
        return d;
    }

    private TextView label(String text, float size, int color) {
        TextView t = new TextView(this);
        t.setText(text);
        t.setTextSize(size);
        t.setTextColor(color);
        return t;
    }

    private TextView heading(String text) {
        TextView t = label(text, 11, MUTED);
        t.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        t.setLetterSpacing(0.08f);
        t.setPadding(0, 0, 0, dp(8));
        return t;
    }

    private Button button(String text, boolean primary) {
        Button b = new Button(this);
        b.setText(text);
        b.setAllCaps(false);
        b.setTextColor(TEXT);
        b.setTextSize(14);
        b.setStateListAnimator(null);
        if (primary) {
            GradientDrawable g = new GradientDrawable(GradientDrawable.Orientation.TL_BR, new int[] {ACCENT, ROSE});
            g.setCornerRadius(dp(14));
            b.setBackground(g);
            b.setTextColor(0xFF2A1608);
            b.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        } else {
            b.setBackground(rounded(FIELD, 12));
        }
        b.setMinHeight(dp(46));
        b.setMinimumHeight(dp(46));
        b.setPadding(dp(14), dp(8), dp(14), dp(8));
        // Weiche Bewegung beim Antippen.
        b.setOnTouchListener(new View.OnTouchListener() {
            @Override public boolean onTouch(View v, android.view.MotionEvent e) {
                int a = e.getActionMasked();
                if (a == android.view.MotionEvent.ACTION_DOWN) {
                    v.animate().scaleX(0.96f).scaleY(0.96f).setDuration(90).start();
                } else if (a == android.view.MotionEvent.ACTION_UP || a == android.view.MotionEvent.ACTION_CANCEL) {
                    v.animate().scaleX(1f).scaleY(1f).setDuration(180)
                            .setInterpolator(new android.view.animation.OvershootInterpolator(2f)).start();
                }
                return false;
            }
        });
        return b;
    }

    private LinearLayout.LayoutParams full(int top) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-1, -2);
        p.topMargin = dp(top);
        return p;
    }

    private LinearLayout card() {
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setBackground(rounded(PANEL, 16));
        c.setPadding(dp(16), dp(16), dp(16), dp(16));
        return c;
    }

    private Switch toggle(String text, boolean on) {
        Switch s = new Switch(this);
        s.setText(text);
        s.setTextColor(TEXT);
        s.setTextSize(14);
        s.setChecked(on);
        s.setPadding(0, dp(6), 0, dp(6));
        return s;
    }

    private LinearLayout swatchRow(final Picked picked) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setPadding(0, dp(4), 0, dp(4));
        for (final String hex : Model.PALETTE) {
            View dot = new View(this);
            GradientDrawable g = new GradientDrawable();
            g.setShape(GradientDrawable.OVAL);
            g.setColor(Color.parseColor(hex));
            g.setStroke(dp(1), 0x55E8C9B0);
            dot.setBackground(g);
            LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(0, dp(28), 1f);
            p.rightMargin = dp(6);
            dot.setLayoutParams(p);
            dot.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) { picked.accept(hex); }
            });
            row.addView(dot);
        }
        return row;
    }

    private LinearLayout.LayoutParams weight(float w, int left) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(0, -2, w);
        p.leftMargin = dp(left);
        return p;
    }

    private void build() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, new int[] {0xFF1B1328, 0xFF15101E, 0xFF110D1C}));

        ScrollView scroll = new ScrollView(this);
        FrameLayout holder = new FrameLayout(this);
        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(dp(14), dp(18), dp(14), dp(24));
        content.setAlpha(0f);
        content.setTranslationY(dp(12));
        content.animate().alpha(1f).translationY(0f).setDuration(420)
                .setInterpolator(new android.view.animation.DecelerateInterpolator()).start();
        int screenWidth = getResources().getDisplayMetrics().widthPixels;
        holder.addView(content, new FrameLayout.LayoutParams(Math.min(dp(640), screenWidth), -2, Gravity.CENTER_HORIZONTAL));
        scroll.addView(holder);
        root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1f));

        TextView title = label("FireTV Clean Launcher", 24, TEXT);
        title.setTypeface(Typeface.create("sans-serif-light", Typeface.NORMAL));
        content.addView(title);
        content.addView(label("Startseite für deinen Fire TV", 14, MUTED));

        // Verbindung
        LinearLayout connect = card();
        connect.addView(heading("IP-ADRESSE DES STICKS"));
        ipBox = new EditText(this);
        ipBox.setText(model.ip);
        ipBox.setHint("192.168.178.50");
        ipBox.setHintTextColor(0x66F5EFE8);
        ipBox.setTextColor(TEXT);
        // Normale Tastatur (mit Punkt-Taste), ohne Autokorrektur; die Zahlentastatur mancher Handys hat nur ein Komma.
        ipBox.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        ipBox.setSingleLine();
        ipBox.setBackground(rounded(FIELD, 10));
        ipBox.setPadding(dp(12), dp(10), dp(12), dp(10));
        connect.addView(ipBox, full(0));
        scanButton = button("Netzwerk scannen", false);
        connect.addView(scanButton, full(8));
        scanList = new LinearLayout(this);
        scanList.setOrientation(LinearLayout.VERTICAL);
        connect.addView(scanList, full(0));
        Button connectButton = button("Verbinden", false);
        actionButtons.add(connectButton);
        connect.addView(connectButton, full(10));
        appsOnlySwitch = toggle("Nur Apps verwalten (Fire TV bleibt original)", model.appsOnly);
        connect.addView(appsOnlySwitch, full(8));
        final TextView hint = label("So richtest du den Stick einmal ein:\n"
                + "1. Am Fernseher: Einstellungen → Mein Fire TV → Info, 7-mal OK auf den Gerätenamen.\n"
                + "2. Zurück in Entwickleroptionen: ADB-Debugging einschalten.\n"
                + "3. Hier „Verbinden“ tippen und am Fernseher „Immer zulassen“ wählen. Die Einstellungen am Fernseher dabei geöffnet lassen.\n\n"
                + "Klappt es nicht? ADB-Debugging einmal aus- und wieder einschalten, erneut verbinden und „Immer zulassen“ wählen.\n"
                + "Handy und Stick müssen im selben WLAN sein.", 12.5f, MUTED);
        hint.setLineSpacing(0, 1.15f);
        hint.setVisibility(View.GONE);
        final TextView helpLink = label("Hilfe zur Verbindung ▾", 12.5f, ACCENT);
        helpLink.setPadding(0, dp(10), 0, dp(4));
        helpLink.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                boolean open = hint.getVisibility() != View.VISIBLE;
                hint.setVisibility(open ? View.VISIBLE : View.GONE);
                helpLink.setText(open ? "Hilfe zur Verbindung ▴" : "Hilfe zur Verbindung ▾");
            }
        });
        connect.addView(helpLink);
        connect.addView(hint, full(4));
        content.addView(connect, full(16));

        designBox = new LinearLayout(this);
        designBox.setOrientation(LinearLayout.VERTICAL);
        content.addView(designBox, full(0));

        // Vorschau
        LinearLayout previewCard = card();
        previewCard.addView(label("Vorschau", 17, TEXT));
        previewCard.addView(label("Antippen zum Gestalten, lange drücken und ziehen zum Verschieben", 12, MUTED));
        preview = new TvPreview(this, this);
        previewCard.addView(preview, full(12));
        addButton = button("＋ App hinzufügen", false);
        addButton.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { showAddDialog(); } });
        previewCard.addView(addButton, full(12));
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        Button store = button("Apps holen…", false), apps = button("Apps löschen…", false);
        actionButtons.add(store);
        actionButtons.add(apps);
        row.addView(store, weight(1f, 0));
        row.addView(apps, weight(1f, 8));
        previewCard.addView(row, full(8));
        sendButton = button("Auf den Stick übertragen", true);
        content.removeView(designBox);
        content.addView(previewCard, full(16));
        content.addView(designBox, full(0));

        // Gewaehlte Kachel
        LinearLayout editor = vbox();
        titleBox = new EditText(this);
        titleBox.setTextColor(TEXT);
        titleBox.setSingleLine();
        titleBox.setFilters(new InputFilter[] {new InputFilter.LengthFilter(24)});
        titleBox.setImeOptions(EditorInfo.IME_ACTION_DONE);
        titleBox.setBackground(rounded(FIELD, 10));
        titleBox.setPadding(dp(12), dp(10), dp(12), dp(10));
        titleBox.setOnEditorActionListener(new TextView.OnEditorActionListener() {
            @Override public boolean onEditorAction(TextView v, int action, android.view.KeyEvent e) { applyTitle(); return false; }
        });
        titleBox.setOnFocusChangeListener(new View.OnFocusChangeListener() {
            @Override public void onFocusChange(View v, boolean focus) { if (!focus) applyTitle(); }
        });
        editor.addView(titleBox, full(0));
        RadioGroup modes = new RadioGroup(this);
        modeOriginal = radio("Originalbild der App");
        modeImage = radio("Eigenes Bild");
        modeColor = radio("Farbe mit Text");
        modes.addView(modeOriginal);
        modes.addView(modeImage);
        modes.addView(modeColor);
        editor.addView(modes, full(10));
        modeOriginal.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            @Override public void onCheckedChanged(CompoundButton b, boolean on) { if (on) setMode("original"); }
        });
        modeColor.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            @Override public void onCheckedChanged(CompoundButton b, boolean on) { if (on) setMode("color"); }
        });
        modeImage.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            @Override public void onCheckedChanged(CompoundButton b, boolean on) {
                if (!on || updating) return;
                if (selected.image == null) pick("image/*", REQ_TILE, false); else setMode("image");
            }
        });
        Button imageButton = button("Bild vom Handy wählen…", false);
        imageButton.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { pick("image/*", REQ_TILE, false); } });
        editor.addView(imageButton, full(4));
        editor.addView(swatchRow(new Picked() {
            @Override public void accept(String hex) { applyTitle(); selected.color = hex; selected.mode = "color"; refresh(); }
        }), full(8));
        LinearLayout moveRow = new LinearLayout(this);
        moveRow.setOrientation(LinearLayout.HORIZONTAL);
        Button left = button("◀", false), right = button("▶", false);
        removeButton = button("Kachel entfernen", false);
        left.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { move(-1); } });
        right.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { move(1); } });
        removeButton.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { removeSelected(); } });
        moveRow.addView(left, weight(1f, 0));
        moveRow.addView(right, weight(1f, 8));
        moveRow.addView(removeButton, weight(2.6f, 8));
        editor.addView(moveRow, full(10));
        editorSection = collapsible("Kachel gestalten", editor, true);
        designBox.addView(editorSection.root, full(12));

        // Hintergrund
        LinearLayout back = vbox();
        LinearLayout backRow = new LinearLayout(this);
        backRow.setOrientation(LinearLayout.HORIZONTAL);
        Button original = button("Original", false), image = button("Bild…", false), motion = button("GIF / Video…", false);
        original.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { model.background = "original"; showBackground(); }
        });
        image.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { pick("image/*", REQ_BG, false); } });
        motion.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { pick("*/*", REQ_MOTION, false, "image/gif", "video/mp4"); }
        });
        backRow.addView(original, weight(1f, 0));
        backRow.addView(image, weight(1f, 8));
        backRow.addView(motion, weight(1.4f, 8));
        back.addView(backRow);
        back.addView(swatchRow(new Picked() {
            @Override public void accept(String hex) { model.background = "color"; model.backgroundColor = hex; showBackground(); }
        }), full(8));
        dimSwitch = toggle("Eigenes Bild oder Video abdunkeln, damit die Kacheln gut lesbar bleiben", true);
        dimSwitch.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            @Override public void onCheckedChanged(CompoundButton b, boolean on) {
                if (updating) return;
                model.backgroundBright = !on;
                showBackground();
            }
        });
        back.addView(dimSwitch, full(6));
        designBox.addView(collapsible("Hintergrund", back, false).root, full(12));

        // Beim Uebertragen
        LinearLayout options = vbox();
        homeSwitch = toggle("Home-Taste und Autostart", model.home);
        raphlexSwitch = toggle("Raphlex (Xtream Browser) mitinstallieren, falls es fehlt", model.raphlex);
        options.addView(homeSwitch);
        options.addView(raphlexSwitch);
        Switch compatSwitch = toggle("Kompatibilitätsmodus erzwingen (nur zum Testen; ältere Geräte erkennt die App selbst)", Stick.forceCompat);
        compatSwitch.setOnCheckedChangeListener(new android.widget.CompoundButton.OnCheckedChangeListener() {
            @Override public void onCheckedChanged(android.widget.CompoundButton button, boolean on) { Stick.forceCompat = on; }
        });
        options.addView(compatSwitch);
        
        // Aktionen
        LinearLayout actions = vbox();
        actions.addView(options, full(0));
        Button restore = button("Original wiederherstellen", false);
        Button diag = button("Diagnose speichern…", false);
        layoutButton = button("Layout als Vorlage…", false);
        actionButtons.add(restore);
        actionButtons.add(diag);
        actions.addView(restore, full(12));
        actions.addView(diag, full(8));
        actions.addView(layoutButton, full(8));
        LinearLayout more = card();
        more.addView(actions);
        content.addView(more, full(12));
        content.addView(sendButton, full(16));

        // Fussbereich
        LinearLayout foot = new LinearLayout(this);
        foot.setOrientation(LinearLayout.VERTICAL);
        foot.setPadding(0, dp(18), 0, 0);
        final CheckBox auto = new CheckBox(this);
        auto.setText("Beim Start nach Updates suchen");
        auto.setTextColor(MUTED);
        auto.setTextSize(12);
        auto.setChecked(!model.noUpdateCheck);
        auto.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { model.noUpdateCheck = !auto.isChecked(); saveSettings(); }
        });
        TextView check = label("Jetzt nach Updates suchen", 12, ACCENT);
        check.setPadding(0, dp(6), 0, dp(6));
        check.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { updater.check(true); } });
        foot.addView(auto);
        foot.addView(check);
        foot.addView(label("Version " + updater.version() + " · © 2026 RapHuhn2000", 12, MUTED));
        content.addView(foot);

        // Statuszeile
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.VERTICAL);
        bar.setBackgroundColor(0xFF110D1C);
        bar.setPadding(dp(16), dp(10), dp(16), dp(10));
        progress = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        progress.setIndeterminate(true);
        progress.setVisibility(View.GONE);
        bar.addView(progress, new LinearLayout.LayoutParams(-1, dp(4)));
        status = label("IP-Adresse eingeben und auf „Verbinden“ tippen.", 13.5f, TEXT);
        bar.addView(status);
        root.addView(bar, new LinearLayout.LayoutParams(-1, -2));
        setContentView(root);

        connectButton.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { connect(); } });
        scanButton.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { scanNetwork(); } });
        sendButton.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { applyTitle(); send(); } });
        store.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { showStore(); } });
        apps.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { showApps(); } });
        restore.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { askRestore(); } });
        diag.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { askDiagnose(); } });
        layoutButton.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { askLayout(); } });
        appsOnlySwitch.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            @Override public void onCheckedChanged(CompoundButton b, boolean on) {
                model.appsOnly = on;
                loadedFromStick = false; // nach dem Umschalten neu verbinden
                showMode();
                say(on ? "Nur Apps verwalten: Es wird nichts an der Startseite geändert." : "Gestalten: Bitte neu verbinden.");
            }
        });
    }

    private RadioButton radio(String text) {
        RadioButton r = new RadioButton(this);
        r.setText(text);
        r.setTextColor(TEXT);
        r.setTextSize(14);
        return r;
    }

    /** Im Modus "Nur Apps verwalten" ist die ganze Gestaltung ausgeschaltet. */
    private void showMode() {
        boolean design = !model.appsOnly;
        designBox.setAlpha(design ? 1f : 0.3f);
        setEnabledDeep(designBox, design);
        for (Button b : actionButtons) b.setEnabled(!busy);
        layoutButton.setEnabled(design && !busy);
        sendButton.setEnabled(design && !busy);
        addButton.setEnabled(design);
        preview.setAlpha(design ? 1f : 0.35f);
    }

    private void setEnabledDeep(View v, boolean on) {
        v.setEnabled(on);
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) setEnabledDeep(g.getChildAt(i), on);
        }
    }

    // ------------------------------------------------------------------ Anzeige

    private String defaultName(String id) {
        Model.App app = Model.APPS.get(id);
        if (app != null) return app.label;
        String pkg = id.substring(Model.CUSTOM.length());
        return installed.containsKey(pkg) ? installed.get(pkg) : pkg;
    }

    private String installedPackage(String id) {
        Model.App app = Model.APPS.get(id);
        String[] candidates = app != null ? app.packages : new String[] {id.substring(Model.CUSTOM.length())};
        for (String c : candidates) if (installed.containsKey(c)) return c;
        return null;
    }

    private Bitmap bitmap(String path) {
        if (path == null) return null;
        Bitmap b = bitmaps.get(path);
        if (b == null && new File(path).exists()) {
            b = Art.load(path, 640);
            if (b != null) bitmaps.put(path, b);
        }
        return b;
    }

    @Override public List<Model.Tile> tiles() { return model.tiles; }
    @Override public Model.Tile selected() { return selected; }
    @Override public String name(Model.Tile t) { return t.title == null || t.title.trim().isEmpty() ? defaultName(t.id) : t.title; }

    @Override
    public Bitmap picture(Model.Tile t) {
        if ("image".equals(t.mode)) return bitmap(t.image);
        if ("original".equals(t.mode) && !Model.SETTINGS.equals(t.id)) {
            String pkg = installedPackage(t.id);
            if (pkg != null && banners.containsKey(pkg)) return bitmap(banners.get(pkg));
        }
        return null;
    }

    @Override
    public boolean missing(Model.Tile t) {
        return loadedFromStick && !Model.SETTINGS.equals(t.id) && installedPackage(t.id) == null && "original".equals(t.mode);
    }

    @Override public void selectTile(Model.Tile t) { applyTitle(); selected = t; refreshEditor(); editorSection.set(true); }
    @Override public void moved() { saveSettings(); }

    private void refresh() {
        if (model.tiles.isEmpty()) model.defaultTiles();
        if (selected == null || !model.tiles.contains(selected)) selected = model.tiles.get(0);
        refreshEditor();
        showBackground();
        preview.invalidate();
    }

    private void refreshEditor() {
        updating = true;
        titleBox.setText(name(selected));
        modeOriginal.setChecked("original".equals(selected.mode));
        modeImage.setChecked("image".equals(selected.mode));
        modeColor.setChecked("color".equals(selected.mode));
        modeOriginal.setText(Model.SETTINGS.equals(selected.id) ? "Standard-Symbol" : "Originalbild der App");
        removeButton.setEnabled(!busy && !Model.SETTINGS.equals(selected.id) && !model.appsOnly);
        updating = false;
        preview.invalidate();
    }

    private void applyTitle() {
        if (selected == null) return;
        String value = titleBox.getText().toString().trim();
        String title = value.isEmpty() || value.equals(defaultName(selected.id)) ? null : value;
        if (title == null ? selected.title == null : title.equals(selected.title)) return;
        selected.title = title;
        preview.invalidate();
    }

    private void setMode(String mode) {
        if (updating || selected.mode.equals(mode)) return;
        selected.mode = mode;
        refresh();
    }

    private void move(int delta) {
        int from = model.tiles.indexOf(selected);
        int to = Math.max(0, Math.min(model.tiles.size() - 1, from + delta));
        model.tiles.remove(from);
        model.tiles.add(to, selected);
        preview.invalidate();
    }

    private void removeSelected() {
        if (Model.SETTINGS.equals(selected.id)) return;
        applyTitle();
        model.designs.put(selected.id, selected);
        model.tiles.remove(selected);
        refresh();
    }

    private final Comparator<String> byLabel = new Comparator<String>() {
        @Override public int compare(String a, String b) { return installed.get(a).compareToIgnoreCase(installed.get(b)); }
    };

    private List<String> available() {
        Set<String> covered = new HashSet<String>();
        for (Model.App a : Model.APPS.values()) Collections.addAll(covered, a.packages);
        Set<String> onHome = new HashSet<String>();
        for (Model.Tile t : model.tiles) onHome.add(t.id);
        List<String> ids = new ArrayList<String>();
        for (String id : Model.IDS) if (!onHome.contains(id)) ids.add(id);
        List<String> pkgs = new ArrayList<String>(installed.keySet());
        Collections.sort(pkgs, byLabel);
        for (String p : pkgs) if (!covered.contains(p) && !onHome.contains(Model.CUSTOM + p)) ids.add(Model.CUSTOM + p);
        return ids;
    }

    private void showAddDialog() {
        final List<String> ids = available();
        if (ids.isEmpty()) {
            say(loadedFromStick ? "Alle Apps liegen schon auf der Startseite." : "Erst verbinden, dann erscheinen alle deine Apps.");
            return;
        }
        String[] names = new String[ids.size()];
        for (int i = 0; i < names.length; i++) names[i] = defaultName(ids.get(i));
        new AlertDialog.Builder(this).setTitle(loadedFromStick ? "App hinzufügen" : "App hinzufügen (erst verbinden für alle Apps)")
                .setItems(names, new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int which) {
                        applyTitle();
                        selected = model.newTile(ids.get(which));
                        model.tiles.add(selected);
                        refresh();
                    }
                }).show();
    }

    // ------------------------------------------------------------------ Hintergrund

    private boolean customBackground() {
        return "color".equals(model.background) || ("image".equals(model.background) && Art.load(model.backgroundImage, 1920) != null);
    }

    private boolean motionBackground() {
        return "motion".equals(model.background) && model.backgroundMotion != null && new File(model.backgroundMotion).exists();
    }

    /** Erstes Bild der Animation (GIF) oder eines Videos fuer die Vorschau. */
    private Bitmap motionStill() {
        try {
            if (model.backgroundMotion.toLowerCase(Locale.ROOT).endsWith(".gif")) return Art.load(model.backgroundMotion, 1920);
            android.media.MediaMetadataRetriever r = new android.media.MediaMetadataRetriever();
            try {
                r.setDataSource(model.backgroundMotion);
                return r.getFrameAtTime(0);
            } finally {
                r.release();
            }
        } catch (Throwable t) {
            return null;
        }
    }

    private void showBackground() {
        boolean image = "image".equals(model.background) || "motion".equals(model.background);
        updating = true;
        dimSwitch.setEnabled(image && !model.appsOnly);
        dimSwitch.setChecked(!model.backgroundBright);
        updating = false;
        String key = model.background + "|" + model.backgroundImage + "|" + model.backgroundColor + "|" + model.backgroundBright + "|" + model.backgroundMotion;
        if (key.equals(shownBackground)) return;
        shownBackground = key;
        Bitmap full;
        if (motionBackground()) {
            Bitmap still = motionStill();
            full = still != null ? Art.customBackground(model, still) : Art.backdrop(960, 540);
        } else if (customBackground()) {
            full = Art.customBackground(model, "image".equals(model.background) ? Art.load(model.backgroundImage, 1920) : null);
        } else {
            full = Art.backdrop(960, 540);
        }
        preview.setBackground(Bitmap.createScaledBitmap(full, 960, 540, true));
    }

    // ------------------------------------------------------------------ Dateien waehlen

    private void pick(String type, int request, boolean multiple, String... mimes) {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType(type);
        if (mimes.length > 0) intent.putExtra(Intent.EXTRA_MIME_TYPES, mimes);
        if (multiple) intent.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
        startActivityForResult(intent, request);
    }

    private File copyIn(Uri uri, File dir, String name) throws IOException {
        File target = new File(dir, name);
        try (InputStream in = getContentResolver().openInputStream(uri); OutputStream out = new FileOutputStream(target)) {
            byte[] buffer = new byte[64 * 1024];
            int n;
            while ((n = in.read(buffer)) > 0) out.write(buffer, 0, n);
        }
        return target;
    }

    private String extension(Uri uri, String fallback) {
        String type = getContentResolver().getType(uri);
        if ("image/png".equals(type)) return ".png";
        if ("image/jpeg".equals(type)) return ".jpg";
        if ("image/gif".equals(type)) return ".gif";
        if ("video/mp4".equals(type)) return ".mp4";
        if ("image/webp".equals(type)) return ".webp";
        String name = displayName(uri).toLowerCase(Locale.ROOT);
        if (name.endsWith(".gif")) return ".gif";
        if (name.endsWith(".mp4")) return ".mp4";
        return fallback;
    }

    private static String unique() { return UUID.randomUUID().toString().replace("-", ""); }

    @Override
    protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (result != RESULT_OK || data == null) return;
        try {
            if (request == REQ_TILE) {
                File copy = copyIn(data.getData(), imagesDir, unique() + extension(data.getData(), ".png"));
                if (Art.load(copy.getPath(), 640) == null) { say("⚠ Dieses Bild kann nicht gelesen werden."); return; }
                selected.image = copy.getPath();
                selected.mode = "image";
                refresh();
            } else if (request == REQ_BG) {
                File copy = copyIn(data.getData(), imagesDir, "bg-" + unique() + extension(data.getData(), ".jpg"));
                if (Art.load(copy.getPath(), 1920) == null) { say("⚠ Dieses Bild kann nicht gelesen werden."); return; }
                model.background = "image";
                model.backgroundImage = copy.getPath();
                model.backgroundBright = false;
                showBackground();
            } else if (request == REQ_MOTION) {
                String ext = extension(data.getData(), "");
                if (!ext.equals(".gif") && !ext.equals(".mp4")) { say("⚠ Bitte ein GIF oder ein MP4-Video wählen."); return; }
                File copy = copyIn(data.getData(), imagesDir, "motion-" + unique() + ext);
                if (copy.length() > MOTION_LIMIT) { copy.delete(); say("⚠ Die Datei ist größer als 30 MB und würde ruckeln. Bitte eine kleinere wählen."); return; }
                model.background = "motion";
                model.backgroundMotion = copy.getPath();
                model.backgroundBright = false;
                showBackground();
            } else if (request == REQ_APK) {
                List<Uri> uris = new ArrayList<Uri>();
                if (data.getClipData() != null) {
                    ClipData clip = data.getClipData();
                    for (int i = 0; i < clip.getItemCount(); i++) uris.add(clip.getItemAt(i).getUri());
                } else if (data.getData() != null) {
                    uris.add(data.getData());
                }
                confirmInstall(uris);
            } else if (request == REQ_LAYOUT_SAVE) {
                try (OutputStream out = getContentResolver().openOutputStream(data.getData())) {
                    LayoutFile.write(model, out);
                }
                say("✓ Layout gespeichert. Mit „Layout als Vorlage… → Layout laden“ kannst du es auf einem anderen Handy wieder öffnen.");
            } else if (request == REQ_LAYOUT_LOAD) {
                confirmLayoutLoad(data.getData());
            } else if (request == REQ_DIAG && pendingDiagnose != null) {
                try (OutputStream out = getContentResolver().openOutputStream(data.getData())) {
                    out.write(pendingDiagnose.getBytes(StandardCharsets.UTF_8));
                }
                pendingDiagnose = null;
                say("✓ Diagnose gespeichert.");
            }
        } catch (Exception e) {
            say("⚠ Datei-Fehler: " + e.getMessage());
        }
    }

    // ------------------------------------------------------------------ Einstellungen

    private void saveSettings() {
        model.ip = ip();
        model.home = homeSwitch.isChecked();
        model.raphlex = raphlexSwitch.isChecked();
        model.save(designFile);
    }

    private void loadCachedApps() {
        File file = new File(stickDir, "state.json");
        if (!file.exists()) return;
        try {
            readApps(new JSONObject(new String(java.nio.file.Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8)), new HashSet<String>());
        } catch (Exception e) {
            installed.clear();
            banners.clear();
        }
    }

    // ------------------------------------------------------------------ Arbeit am Stick

    private AdbClient.Key key;

    private synchronized AdbClient.Key adbKey() throws Exception {
        if (key == null) {
            File f = new File(getFilesDir(), "adbkey.pk8");
            if (!f.exists()) java.nio.file.Files.write(f.toPath(), AdbClient.Key.generate());
            key = new AdbClient.Key(java.nio.file.Files.readAllBytes(f.toPath()));
        }
        return key;
    }

    private final Stick.Status statusSink = new Stick.Status() {
        @Override public void say(final String m) {
            ui.post(new Runnable() { @Override public void run() { status.setText(m); } });
        }
    };

    private void say(String message) { status.setText(message); }

    private Stick open(String ip) throws Exception { return Stick.open(ip, adbKey(), statusSink); }

    /** Fuehrt job im Hintergrund aus; then laeuft danach auf der Oberflaeche, wenn alles geklappt hat. */
    private void run(final Job job, final Runnable then) {
        if (busy) return;
        busy = true;
        saveSettings();
        progress.setVisibility(View.VISIBLE);
        showMode();
        refreshEditor();
        worker.execute(new Runnable() {
            @Override public void run() {
                boolean ok = false;
                try {
                    job.run();
                    ok = true;
                } catch (AdbClient.AdbException e) {
                    statusSink.say("⚠ " + e.getMessage());
                } catch (IOException e) {
                    statusSink.say("⚠ Verbindungsproblem: " + e.getMessage());
                } catch (Exception e) {
                    statusSink.say("⚠ Unerwarteter Fehler: " + e);
                }
                final boolean success = ok;
                ui.post(new Runnable() {
                    @Override public void run() {
                        busy = false;
                        progress.setVisibility(View.GONE);
                        showMode();
                        refreshEditor();
                        if (success && then != null) then.run();
                    }
                });
            }
        });
    }

    private String ip() { return ipBox.getText().toString().trim().replace(',', '.').replace(" ", ""); }

    private File launcherApk() throws IOException {
        File apk = new File(getCacheDir(), "lumen.apk");
        try (InputStream in = getAssets().open("lumen.apk"); OutputStream out = new FileOutputStream(apk)) {
            byte[] buffer = new byte[32 * 1024];
            int n;
            while ((n = in.read(buffer)) > 0) out.write(buffer, 0, n);
        }
        return apk;
    }

    @SuppressWarnings("deprecation")
    private int launcherApkVersion(File apk) {
        android.content.pm.PackageInfo info = getPackageManager().getPackageArchiveInfo(apk.getPath(), 0);
        return info == null ? Integer.MAX_VALUE : info.versionCode;
    }

    private void installLauncher(Stick s) throws IOException {
        File apk = launcherApk();
        s.installLauncher(apk, launcherApkVersion(apk));
    }

    /** Daten der Verbindung, die im Hintergrund gelesen und danach angezeigt werden. */
    private static final class Fetched {
        JSONObject state;
        Set<String> own;
        boolean home;
        String device;
        boolean compat;
    }

    private Fetched fetchState(Stick s, boolean appsOnly) throws Exception {
        Fetched f = new Fetched();
        if (appsOnly) {
            JSONArray apps = new JSONArray();
            for (Map.Entry<String, String> e : s.plainApps().entrySet())
                apps.put(new JSONObject().put("package", e.getKey()).put("label", e.getValue()).put("banner", false));
            f.state = new JSONObject().put("apps", apps);
            f.own = s.userPackages();
            f.device = s.device();
            f.compat = s.compat();
            return f;
        }
        deleteTree(stickDir);
        new File(stickDir, "tiles").mkdirs();
        new File(stickDir, "banners").mkdirs();
        f.state = s.state();
        writeFile(new File(stickDir, "state.json"), f.state.toString().getBytes(StandardCharsets.UTF_8));
        JSONArray apps = f.state.getJSONArray("apps");
        for (int i = 0; i < apps.length(); i++) {
            JSONObject app = apps.getJSONObject(i);
            if (app.optBoolean("banner")) {
                String pkg = app.getString("package");
                writeFile(new File(stickDir, "banners/" + pkg + ".png"), s.fetch("/banner/" + pkg + ".png"));
            }
        }
        for (String id : Stick.strings(f.state, "images"))
            writeFile(new File(stickDir, "tiles/" + Stick.fileName(id)), s.fetch("/tile/" + Stick.fileName(id)));
        if (f.state.optBoolean("background")) writeFile(new File(stickDir, "background.jpg"), s.fetch("/background"));
        if (f.state.optBoolean("motion") && (model.backgroundMotion == null || !new File(model.backgroundMotion).exists())) {
            try (OutputStream out = new FileOutputStream(new File(stickDir, "background.motion"))) {
                s.fetchTo("/motion", out);
            }
        }
        f.home = s.homeServiceOn();
        f.own = s.userPackages();
        f.device = s.device();
        f.compat = s.compat();
        return f;
    }

    private static void deleteTree(File f) {
        File[] kids = f.listFiles();
        if (kids != null) for (File k : kids) deleteTree(k);
        f.delete();
    }

    private static void writeFile(File f, byte[] data) throws IOException {
        f.getParentFile().mkdirs();
        try (OutputStream out = new FileOutputStream(f)) { out.write(data); }
    }

    private void readApps(JSONObject state, Set<String> own) throws Exception {
        installed.clear();
        banners.clear();
        JSONArray apps = state.getJSONArray("apps");
        for (int i = 0; i < apps.length(); i++) {
            JSONObject app = apps.getJSONObject(i);
            String pkg = app.getString("package");
            installed.put(pkg, app.getString("label"));
            if (app.optBoolean("banner")) banners.put(pkg, new File(stickDir, "banners/" + pkg + ".png").getPath());
        }
        bitmaps.clear();
        removable.clear();
        for (String p : installed.keySet()) if (own.contains(p) && !p.equals(Stick.PACKAGE)) removable.add(p);
        Collections.sort(removable, byLabel);
    }

    private String copyFile(File from, String name) throws IOException {
        File to = new File(imagesDir, name);
        try (InputStream in = new java.io.FileInputStream(from); OutputStream out = new FileOutputStream(to)) {
            byte[] buffer = new byte[64 * 1024];
            int n;
            while ((n = in.read(buffer)) > 0) out.write(buffer, 0, n);
        }
        return to.getPath();
    }

    /** Uebernimmt Hintergrund und Kacheln vom Stick (Gegenstueck zu ReadState am PC). */
    private void readState(JSONObject state, boolean home) throws Exception {
        if (state.optBoolean("motion")) {
            if (model.backgroundMotion == null || !new File(model.backgroundMotion).exists()) {
                File pulled = new File(stickDir, "background.motion");
                byte[] head = new byte[3];
                try (InputStream in = new java.io.FileInputStream(pulled)) { in.read(head); }
                model.backgroundMotion = copyFile(pulled, "motion-stick-" + unique() + (head[0] == 'G' ? ".gif" : ".mp4"));
            }
            model.background = "motion";
            model.backgroundBright = !state.optBoolean("dim");
        } else if (!state.optBoolean("background")) {
            model.background = "original";
        } else if (!customBackground()) {
            model.background = "image";
            model.backgroundImage = copyFile(new File(stickDir, "background.jpg"), "bg-stick-" + unique() + ".jpg");
            model.backgroundBright = true;
        }
        for (Model.Tile t : model.tiles) model.designs.put(t.id, t);
        JSONObject titles = state.optJSONObject("titles");
        Set<String> images = new HashSet<String>(Stick.strings(state, "images"));
        List<Model.Tile> tiles = new ArrayList<Model.Tile>();
        for (String id : Stick.strings(state, "visible")) tiles.add(model.newTile(id));
        for (Model.Tile t : tiles) {
            t.title = titles != null && titles.has(t.id) ? titles.optString(t.id) : null;
            if (!images.contains(t.id)) {
                t.mode = "original"; // auf dem Stick ohne eigenes Bild: hier ebenfalls Original zeigen
            } else if ("original".equals(t.mode) || ("image".equals(t.mode) && (t.image == null || !new File(t.image).exists()))) {
                File pulled = new File(stickDir, "tiles/" + Stick.fileName(t.id));
                if (pulled.exists()) {
                    t.image = copyFile(pulled, "stick-" + unique() + ".png");
                    t.mode = "image";
                }
            }
        }
        if (!tiles.isEmpty()) model.tiles = tiles;
        if (home) homeSwitch.setChecked(true);
        selected = null;
    }

    // ------------------------------------------------------------------ Netzwerk scannen

    private void scanNetwork() {
        if (busy || scanning) return;
        scanning = true;
        scanButton.setEnabled(false);
        scanButton.setText("Scanne …");
        scanList.removeAllViews();
        say("Suche Fire-TV-Sticks im Netzwerk …");
        new Thread(new Runnable() {
            @Override public void run() {
                List<NetScan.Found> found = null;
                String error = null;
                try { found = NetScan.scan(); } catch (Exception e) { error = "⚠ Scan fehlgeschlagen: " + e.getMessage(); }
                final List<NetScan.Found> result = found;
                final String err = error;
                ui.post(new Runnable() {
                    @Override public void run() {
                        scanning = false;
                        scanButton.setEnabled(true);
                        scanButton.setText("Netzwerk scannen");
                        if (err != null) { say(err); return; }
                        if (result.isEmpty()) {
                            say("Kein Gerät gefunden. Ist der Stick an, im selben WLAN und ADB-Debugging eingeschaltet?");
                            return;
                        }
                        say(result.size() + (result.size() == 1 ? " Gerät gefunden. Zum Verbinden antippen." : " Geräte gefunden. Zum Verbinden antippen."));
                        for (final NetScan.Found f : result) {
                            Button b = button(f.name + "  ·  " + f.ip, false);
                            b.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
                            b.setOnClickListener(new View.OnClickListener() {
                                @Override public void onClick(View v) { ipBox.setText(f.ip); connect(); }
                            });
                            scanList.addView(b, full(6));
                        }
                    }
                });
            }
        }, "netscan").start();
    }

    // ------------------------------------------------------------------ Verbinden

    private void connect() {
        final String ip = ip();
        final boolean appsOnly = model.appsOnly;
        final Fetched[] result = new Fetched[1];
        run(new Job() {
            @Override public void run() throws Exception {
                try (Stick s = open(ip)) {
                    if (!appsOnly) {
                        installLauncher(s);
                        statusSink.say("Lese Apps und Kacheln vom Stick …");
                    }
                    result[0] = fetchState(s, appsOnly);
                }
            }
        }, new Runnable() {
            @Override public void run() {
                try {
                    readApps(result[0].state, result[0].own);
                    if (!appsOnly) readState(result[0].state, result[0].home);
                    loadedFromStick = true;
                    loadedIp = ip;
                    refresh();
                    String note = result[0].device == null ? "" : "\nGerät: " + result[0].device
                            + (result[0].compat ? " – Kompatibilitätsmodus, die Übertragung dauert etwas länger." : ".");
                    say((appsOnly
                            ? "✓ Verbunden. " + removable.size() + " selbst installierte Apps. Fire TV bleibt unverändert."
                            : "✓ Verbunden. " + installed.size() + " Apps gefunden. Gestalte die Kacheln und tippe auf „Auf den Stick übertragen“.") + note);
                } catch (Exception e) {
                    say("⚠ Die Daten vom Stick konnten nicht gelesen werden: " + e.getMessage());
                }
            }
        });
    }

    /** Vor dem ersten Zugriff auf diesen Stick dessen Apps lesen; danach geht es mit next weiter. */
    private void ensureLoaded(final Runnable next) {
        if (loadedFromStick && ip().equals(loadedIp)) { next.run(); return; }
        final String ip = ip();
        final boolean appsOnly = model.appsOnly;
        final Fetched[] result = new Fetched[1];
        run(new Job() {
            @Override public void run() throws Exception {
                try (Stick s = open(ip)) {
                    if (!appsOnly) installLauncher(s);
                    result[0] = fetchState(s, appsOnly);
                }
            }
        }, new Runnable() {
            @Override public void run() {
                try {
                    readApps(result[0].state, result[0].own);
                    loadedFromStick = true;
                    loadedIp = ip;
                    refresh();
                    ui.post(next);
                } catch (Exception e) {
                    say("⚠ Die Daten vom Stick konnten nicht gelesen werden: " + e.getMessage());
                }
            }
        });
    }

    private void refreshInstalled() {
        final String ip = loadedIp != null ? loadedIp : ip();
        final boolean appsOnly = model.appsOnly;
        final Fetched[] result = new Fetched[1];
        run(new Job() {
            @Override public void run() throws Exception {
                try (Stick s = open(ip)) {
                    statusSink.say("Lese die App-Liste neu …");
                    result[0] = fetchState(s, appsOnly);
                }
            }
        }, new Runnable() {
            @Override public void run() {
                try {
                    readApps(result[0].state, result[0].own);
                    refresh();
                    say("✓ App-Liste aktualisiert.");
                } catch (Exception e) {
                    say("⚠ " + e.getMessage());
                }
            }
        });
    }

    // ------------------------------------------------------------------ Uebertragen

    private void send() {
        ensureLoaded(new Runnable() { @Override public void run() { doSend(); } });
    }

    private void doSend() {
        final String ip = ip();
        final boolean home = homeSwitch.isChecked(), raphlex = raphlexSwitch.isChecked();
        final List<Model.Tile> tiles = new ArrayList<Model.Tile>();
        for (Model.Tile t : model.tiles) tiles.add(t.copy());
        final String background = model.background;
        run(new Job() {
            @Override public void run() throws Exception {
                File outbox = new File(getCacheDir(), "outbox");
                deleteTree(outbox);
                outbox.mkdirs();
                statusSink.say("Bereite die Kacheln vor …");
                List<String> images = new ArrayList<String>();
                for (Model.Tile t : tiles) {
                    boolean own = "color".equals(t.mode) || ("image".equals(t.mode) && Art.load(t.image, 640) != null);
                    if (!own) continue;
                    Bitmap picture = "image".equals(t.mode) ? Art.load(t.image, 1280) : null;
                    ByteArrayOutputStream png = new ByteArrayOutputStream();
                    Art.exportTile(t, picture, name(t)).compress(Bitmap.CompressFormat.PNG, 100, png);
                    writeFile(new File(outbox, Stick.fileName(t.id)), png.toByteArray());
                    images.add(t.id);
                }
                File backgroundFile = null;
                if (customBackground()) {
                    backgroundFile = new File(outbox, "background.jpg");
                    Bitmap picture = "image".equals(background) ? Art.load(model.backgroundImage, 1920) : null;
                    ByteArrayOutputStream jpg = new ByteArrayOutputStream();
                    Art.customBackground(model, picture).compress(Bitmap.CompressFormat.JPEG, 92, jpg);
                    writeFile(backgroundFile, jpg.toByteArray());
                }
                boolean motion = motionBackground();
                JSONObject config = new JSONObject();
                config.put("background", backgroundFile != null);
                config.put("motion", motion);
                config.put("dim", !model.backgroundBright);
                JSONArray visible = new JSONArray(), hidden = new JSONArray(), imageIds = new JSONArray();
                JSONObject titles = new JSONObject();
                Set<String> onHome = new HashSet<String>();
                for (Model.Tile t : tiles) {
                    visible.put(t.id);
                    onHome.add(t.id);
                    if (t.title != null && !t.title.trim().isEmpty()) titles.put(t.id, t.title);
                }
                for (String id : Model.IDS) if (!id.equals(Model.SETTINGS) && !onHome.contains(id)) hidden.put(id);
                for (String id : images) imageIds.put(id);
                config.put("visible", visible).put("hidden", hidden).put("titles", titles).put("images", imageIds);
                File configFile = new File(outbox, "config.json");
                writeFile(configFile, config.toString().getBytes(StandardCharsets.UTF_8));

                try (Stick s = open(ip)) {
                    installLauncher(s);
                    if (raphlex && !s.shell("pm list packages " + Stick.RAPHLEX).contains(Stick.RAPHLEX)) installRaphlex(s);
                    statusSink.say("Übertrage die Startseite …");
                    for (String id : images) s.store(new File(outbox, Stick.fileName(id)), "/tile/" + Stick.fileName(id));
                    if (backgroundFile != null) s.store(backgroundFile, "/background");
                    if (motion) s.store(new File(model.backgroundMotion), "/motion");
                    s.store(configFile, "/config");
                    String applied = s.apply();
                    if (!applied.equals("ok")) throw new AdbClient.AdbException("Der Stick hat die Startseite nicht übernommen: " + applied);
                    s.setHomeService(home);
                    s.shell("am start -n " + Stick.PACKAGE + "/.MainActivity");
                }
            }
        }, new Runnable() {
            @Override public void run() {
                say("✓ Fertig! Die Startseite ist auf dem Fernseher" + (home ? " und übernimmt Home-Taste und Start." : "."));
            }
        });
    }

    private void installRaphlex(Stick s) throws Exception {
        String abi = s.shell("getprop ro.product.cpu.abi");
        if (!abi.equals("arm64-v8a") && !abi.equals("armeabi-v7a")) abi = "universal";
        String name = "Raphlex-android-" + abi + ".apk";
        String release = "https://github.com/RapHuhn2000/Raphlex/releases/latest/download/";
        statusSink.say("Lade Raphlex herunter (ca. 40 MB) …");
        File target = new File(getCacheDir(), name);
        String sums = new String(Updater.download(release + "SHA256SUMS.txt"), StandardCharsets.UTF_8).toLowerCase(Locale.ROOT);
        Updater.downloadTo(release + name, target);
        if (!sums.contains(Updater.sha256(target))) throw new AdbClient.AdbException("Die Prüfsumme von Raphlex stimmt nicht, nicht installiert.");
        statusSink.say("Installiere Raphlex …");
        String result = s.installApk(target);
        target.delete();
        if (!result.contains("Success")) throw new AdbClient.AdbException("Raphlex konnte nicht installiert werden: " + result);
    }

    // ------------------------------------------------------------------ Original, Standard, Diagnose

    private void confirm(String title, String message, final Runnable yes) {
        new AlertDialog.Builder(this).setTitle(title).setMessage(message)
                .setPositiveButton("Ja", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int w) { yes.run(); }
                }).setNegativeButton("Abbrechen", null).show();
    }

    private void askRestore() {
        confirm("Original wiederherstellen?", "Lumen wird vom Stick entfernt, Home-Taste und Start gehören wieder Amazon. "
                + "Kein Werksreset: deine Apps und Anmeldungen bleiben. Deine Kacheln bleiben hier in der App gespeichert.",
                new Runnable() { @Override public void run() { restore(); } });
    }

    private void restore() {
        final String ip = ip();
        say("Entferne Lumen …");
        run(new Job() {
            @Override public void run() throws Exception {
                try (Stick s = open(ip)) {
                    s.setHomeService(false);
                    String result = s.uninstall(Stick.PACKAGE);
                    if (!result.contains("Success")) throw new AdbClient.AdbException("Entfernen fehlgeschlagen: " + result);
                }
            }
        }, new Runnable() {
            @Override public void run() {
                loadedFromStick = false;
                say("✓ Original wiederhergestellt. Lumen ist entfernt, die Home-Taste führt wieder zur Amazon-Seite.");
            }
        });
    }

    private void askLayout() {
        new AlertDialog.Builder(this).setTitle("Layout als Vorlage")
                .setItems(new String[] {
                        "Layout speichern…\nKacheln, Bilder und Hintergrund als Datei sichern",
                        "Layout laden…\nEine gespeicherte Vorlage hier öffnen"},
                        new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int which) {
                        if (which == 0) saveLayout(); else pick("*/*", REQ_LAYOUT_LOAD, false);
                    }
                }).setNegativeButton("Abbrechen", null).show();
    }

    private void saveLayout() {
        applyTitle();
        Intent intent = new Intent(Intent.ACTION_CREATE_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("application/zip");
        intent.putExtra(Intent.EXTRA_TITLE, "FireTV-Layout.zip");
        startActivityForResult(intent, REQ_LAYOUT_SAVE);
    }

    private void confirmLayoutLoad(final Uri uri) {
        confirm("Layout laden?", "Deine aktuellen Kacheln und der Hintergrund werden durch die Vorlage ersetzt. "
                + "IP-Adresse und Schalter bleiben. Auf dem Stick ändert sich erst etwas, wenn du „Auf den Stick übertragen“ tippst.",
                new Runnable() {
                    @Override public void run() {
                        try (InputStream in = getContentResolver().openInputStream(uri)) {
                            LayoutFile.read(model, in, imagesDir);
                            selected = null;
                            saveSettings();
                            refresh();
                            showBackground();
                            say("✓ Layout geladen. Zum Übernehmen auf „Auf den Stick übertragen“ tippen.");
                        } catch (Exception e) {
                            say("⚠ Layout konnte nicht geladen werden: " + e.getMessage());
                        }
                    }
                });
    }

    private void askDiagnose() {
        confirm("Diagnose aufzeichnen?", "Nach „Ja“ hast du 30 Sekunden: Drücke am Fernseher die Home-Taste und warte, bis der Fehler passiert.\n\n"
                + "Gespeichert werden Gerätemodell, Fire-OS-Version und welche Fenster in dieser Zeit aufgehen (also auch App-Namen). Keine Kontodaten.",
                new Runnable() { @Override public void run() { diagnose(); } });
    }

    private void diagnose() {
        final String ip = ip();
        final StringBuilder report = new StringBuilder();
        run(new Job() {
            @Override public void run() throws Exception {
                try (Stick s = open(ip)) {
                    if (s.shell("pm list packages " + Stick.PACKAGE).contains(Stick.PACKAGE)) {
                        installLauncher(s);
                        s.shell("am start -n " + Stick.PACKAGE + "/.MainActivity");
                    }
                    report.append("Lumen-Diagnose ").append(new SimpleDateFormat("dd.MM.yyyy HH:mm", Locale.GERMANY).format(new Date())).append('\n');
                    for (String p : new String[] {"ro.product.model", "ro.build.version.sdk", "ro.build.version.name"})
                        report.append(p).append(" = ").append(s.shell("getprop " + p).trim()).append('\n');
                    Matcher v = Pattern.compile("versionCode=\\d+").matcher(s.shell("dumpsys package " + Stick.PACKAGE));
                    report.append("Lumen ").append(v.find() ? v.group() : "nicht installiert").append('\n');
                    report.append("Dienste: ").append(s.shell("settings get secure enabled_accessibility_services").trim())
                            .append(" | aktiv: ").append(s.shell("settings get secure accessibility_enabled").trim()).append('\n');
                    s.shell("logcat -c");
                    s.shell("input keyevent KEYCODE_WAKEUP");
                    Pattern focusPattern = Pattern.compile("mCurrentFocus=.*?u0 ([^}\\s]+)");
                    SimpleDateFormat clock = new SimpleDateFormat("HH:mm:ss", Locale.GERMANY);
                    for (int left = 30; left > 0; left -= 2) {
                        statusSink.say("Aufzeichnung läuft, noch " + left + " Sekunden: jetzt am Fernseher Home drücken.");
                        Matcher m = focusPattern.matcher(s.shell("dumpsys window"));
                        report.append(clock.format(new Date())).append(" vorne: ").append(m.find() ? m.group(1) : "").append('\n');
                        Thread.sleep(1500);
                    }
                    report.append("--- Protokoll ---\n");
                    Pattern keep = Pattern.compile("START u0|I/Lumen\\b|am_resume_activity|am_focused|wm_set_resumed|HOME_PRESSED|Background activity|delaying|Lumen.*(Exception|Error)");
                    for (String line : s.shell("logcat -d -v time").split("\n"))
                        if (keep.matcher(line).find()) report.append(line.replaceAll(" dat=\\S+", "").trim()).append('\n');
                }
            }
        }, new Runnable() {
            @Override public void run() {
                pendingDiagnose = report.toString();
                say("Diagnose fertig. Bitte einen Speicherort wählen.");
                Intent intent = new Intent(Intent.ACTION_CREATE_DOCUMENT);
                intent.addCategory(Intent.CATEGORY_OPENABLE);
                intent.setType("text/plain");
                intent.putExtra(Intent.EXTRA_TITLE, "Lumen-Diagnose.txt");
                startActivityForResult(intent, REQ_DIAG);
            }
        });
    }

    // ------------------------------------------------------------------ Apps holen

    private static String storeLink(String input) {
        Matcher asin = Pattern.compile("/(?:dp|product)/([A-Z0-9]{10})").matcher(input);
        if (asin.find()) return "amzn://apps/android?asin=" + asin.group(1);
        return input.matches("^[A-Za-z0-9_]+(\\.[A-Za-z0-9_]+)+$") ? "amzn://apps/android?p=" + input : null;
    }

    private void showStore() {
        ensureLoaded(new Runnable() { @Override public void run() { openStoreDialog(); } });
    }

    private void openStoreDialog() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(18), dp(8), dp(18), 0);
        box.addView(label("App wählen, dann öffnet sich ihre Appstore-Seite auf dem Fernseher. Dort „Herunterladen“ drücken.", 13, 0xFFB0B0B0));
        final android.widget.Spinner spinner = new android.widget.Spinner(this);
        String[] labels = new String[Model.STORE_APPS.length];
        for (int i = 0; i < labels.length; i++)
            labels[i] = Model.STORE_APPS[i][0] + (installed.containsKey(Model.STORE_APPS[i][1]) ? "   ✓ installiert" : "");
        spinner.setAdapter(new android.widget.ArrayAdapter<String>(this, android.R.layout.simple_spinner_dropdown_item, labels));
        box.addView(spinner, full(8));
        Button open = new Button(this), browse = new Button(this), file = new Button(this), load = new Button(this);
        open.setText("Auf dem Fernseher öffnen");
        box.addView(open, full(6));
        final EditText other = new EditText(this);
        other.setHint("Link zu einer APK-Datei, Amazon-Link oder Paketname");
        other.setSingleLine();
        box.addView(other, full(14));
        load.setText("Laden und installieren");
        browse.setText("Im Appstore stöbern (Lumen pausiert)");
        file.setText("APK-Datei vom Handy installieren…");
        for (Button b : new Button[] {open, load, browse, file}) {
            b.setAllCaps(false);
            if (b != open) box.addView(b, full(6));
        }
        final AlertDialog dialog = new AlertDialog.Builder(this).setTitle("Apps holen").setView(box).setNegativeButton("Schließen", null).create();
        open.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                dialog.dismiss();
                openStorePage(storeLink(Model.STORE_APPS[spinner.getSelectedItemPosition()][1]));
            }
        });
        load.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                String input = other.getText().toString().trim();
                String link = storeLink(input);
                if (link != null) { dialog.dismiss(); openStorePage(link); }
                else if (input.toLowerCase(Locale.ROOT).startsWith("https://")) { dialog.dismiss(); confirmUrl(input); }
                else say("⚠ Bitte einen Link mit https:// zu einer APK-Datei, einen Amazon-Link oder einen Paketnamen eingeben.");
            }
        });
        browse.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { dialog.dismiss(); browse(); } });
        file.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                dialog.dismiss();
                pick("*/*", REQ_APK, true, "application/vnd.android.package-archive", "application/octet-stream");
            }
        });
        dialog.show();
    }

    private void openStorePage(final String link) {
        final String ip = loadedIp;
        run(new Job() {
            @Override public void run() throws Exception {
                try (Stick s = open(ip)) {
                    s.shell("input keyevent KEYCODE_WAKEUP");
                    s.shell("am start -a android.intent.action.VIEW -d '" + link + "'");
                }
            }
        }, new Runnable() {
            @Override public void run() {
                say("✓ Die Appstore-Seite ist auf dem Fernseher. Dort mit der Fernbedienung „Herunterladen“ drücken.");
                new AlertDialog.Builder(StudioActivity.this).setTitle("Apps holen")
                        .setMessage("Wenn die App fertig geladen ist, tippe auf „Fertig“. Dann wird die App-Liste neu gelesen.")
                        .setPositiveButton("Fertig", new DialogInterface.OnClickListener() {
                            @Override public void onClick(DialogInterface d, int w) { refreshInstalled(); }
                        }).setNegativeButton("Später", null).show();
            }
        });
    }

    /** Lumen kurz abschalten, damit die Amazon-Oberflaeche samt Appstore bedienbar ist. */
    private void browse() {
        final String ip = loadedIp;
        final boolean[] was = new boolean[1];
        run(new Job() {
            @Override public void run() throws Exception {
                try (Stick s = open(ip)) {
                    was[0] = s.homeServiceOn();
                    s.setHomeService(false);
                    s.shell("input keyevent KEYCODE_WAKEUP");
                    s.shell("input keyevent KEYCODE_HOME");
                }
            }
        }, new Runnable() {
            @Override public void run() {
                new AlertDialog.Builder(StudioActivity.this).setTitle("Stöbern").setCancelable(false)
                        .setMessage("Lumen ist pausiert: Am Fernseher kannst du jetzt ganz normal im Appstore suchen und installieren.\n\n"
                                + "Tippe auf „Fertig“, wenn du fertig bist. Dann übernimmt Lumen wieder.")
                        .setPositiveButton("Fertig", new DialogInterface.OnClickListener() {
                            @Override public void onClick(DialogInterface d, int w) { endBrowse(ip, was[0]); }
                        }).show();
            }
        });
    }

    private void endBrowse(final String ip, final boolean was) {
        run(new Job() {
            @Override public void run() throws Exception {
                try (Stick s = open(ip)) {
                    s.setHomeService(was);
                    s.shell("am start -n " + Stick.PACKAGE + "/.MainActivity");
                }
            }
        }, new Runnable() {
            @Override public void run() {
                say("✓ Lumen ist wieder aktiv.");
                refreshInstalled();
            }
        });
    }

    private void confirmUrl(final String url) {
        final String host = Uri.parse(url).getHost();
        if (host == null) { say("⚠ Das ist kein gültiger Link."); return; }
        confirm("APK laden und installieren?", "Die Datei wird von " + host + " geladen und auf dem Stick installiert.\n\n"
                + "Installiere nur Apps aus Quellen, denen du vertraust.", new Runnable() {
            @Override public void run() {
                ensureLoaded(new Runnable() { @Override public void run() { installUrl(url); } });
            }
        });
    }

    private void installUrl(final String url) {
        final String ip = loadedIp;
        final boolean appsOnly = model.appsOnly;
        final String[] name = {"Die App"};
        final Fetched[] result = new Fetched[1];
        run(new Job() {
            @Override public void run() throws Exception {
                statusSink.say("Lade die App herunter …");
                File apk = new File(getCacheDir(), "download.apk");
                try {
                    Updater.downloadTo(url, apk);
                    byte[] head = new byte[2];
                    try (InputStream in = new java.io.FileInputStream(apk)) { if (in.read(head) < 2) head[0] = 0; }
                    android.content.pm.PackageInfo info = head[0] == 'P' && head[1] == 'K'
                            ? getPackageManager().getPackageArchiveInfo(apk.getPath(), 0) : null;
                    if (info == null) throw new AdbClient.AdbException("Das ist keine gültige APK-Datei.");
                    name[0] = info.packageName;
                    try {
                        info.applicationInfo.sourceDir = apk.getPath();
                        info.applicationInfo.publicSourceDir = apk.getPath();
                        name[0] = String.valueOf(info.applicationInfo.loadLabel(getPackageManager()));
                    } catch (Exception ignored) {
                    }
                    try (Stick s = open(ip)) {
                        statusSink.say("Installiere " + name[0] + " …");
                        String out = s.installApk(apk);
                        if (!out.contains("Success")) throw new AdbClient.AdbException(name[0] + " konnte nicht installiert werden (" + Stick.reason(out) + ").");
                        statusSink.say("Lese die App-Liste neu …");
                        result[0] = fetchState(s, appsOnly);
                    }
                } finally {
                    apk.delete();
                }
            }
        }, new Runnable() {
            @Override public void run() {
                try {
                    readApps(result[0].state, result[0].own);
                    refresh();
                } catch (Exception ignored) {
                }
                say("✓ " + name[0] + " ist installiert. Neue Apps stehen unter „＋ App hinzufügen“.");
            }
        });
    }

    private void confirmInstall(final List<Uri> uris) {
        if (uris.isEmpty()) return;
        StringBuilder names = new StringBuilder();
        for (Uri u : uris) names.append("• ").append(displayName(u)).append('\n');
        confirm("Auf dem Stick installieren?", names + "\nInstalliere nur Apps aus Quellen, denen du vertraust.", new Runnable() {
            @Override public void run() {
                ensureLoaded(new Runnable() { @Override public void run() { installFiles(uris); } });
            }
        });
    }

    private String displayName(Uri uri) {
        try (android.database.Cursor c = getContentResolver().query(uri, new String[] {android.provider.OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (c != null && c.moveToFirst()) return c.getString(0);
        } catch (Exception ignored) {
        }
        return String.valueOf(uri.getLastPathSegment());
    }

    private void installFiles(final List<Uri> uris) {
        final String ip = loadedIp;
        final boolean appsOnly = model.appsOnly;
        final List<String> done = new ArrayList<String>(), failed = new ArrayList<String>();
        final Fetched[] result = new Fetched[1];
        run(new Job() {
            @Override public void run() throws Exception {
                try (Stick s = open(ip)) {
                    for (Uri uri : uris) {
                        String name = displayName(uri);
                        statusSink.say("Installiere " + name + " …");
                        File copy = copyIn(uri, getCacheDir(), "install.apk");
                        String out = s.installApk(copy);
                        copy.delete();
                        if (out.contains("Success")) done.add(name); else failed.add(name + " (" + Stick.reason(out) + ")");
                    }
                    statusSink.say("Lese die App-Liste neu …");
                    result[0] = fetchState(s, appsOnly);
                }
            }
        }, new Runnable() {
            @Override public void run() {
                try {
                    readApps(result[0].state, result[0].own);
                    refresh();
                } catch (Exception ignored) {
                }
                String message = done.isEmpty() ? "" : "✓ Installiert: " + Stick.join(", ", done) + ". Neue Apps stehen unter „＋ App hinzufügen“.";
                if (!failed.isEmpty()) message += " ⚠ Nicht installiert: " + Stick.join(", ", failed);
                say(message.trim());
            }
        });
    }

    // ------------------------------------------------------------------ Apps loeschen

    private void showApps() {
        ensureLoaded(new Runnable() { @Override public void run() { openRemoveDialog(); } });
    }

    private void openRemoveDialog() {
        if (removable.isEmpty()) {
            say("Keine selbst installierten Apps gefunden. Die System-Apps von Amazon bleiben geschützt.");
            return;
        }
        String[] labels = new String[removable.size()];
        for (int i = 0; i < labels.length; i++) labels[i] = installed.get(removable.get(i)) + "\n" + removable.get(i);
        new AlertDialog.Builder(this).setTitle("Apps vom Stick deinstallieren")
                .setItems(labels, new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int which) {
                        final String pkg = removable.get(which);
                        confirm("Deinstallieren", "„" + installed.get(pkg) + "“ wirklich vom Stick deinstallieren?\n\n"
                                + "Anmeldung und Daten der App werden gelöscht. Das lässt sich nicht rückgängig machen; die App müsste neu installiert werden.",
                                new Runnable() { @Override public void run() { removeApp(pkg); } });
                    }
                }).setNegativeButton("Schließen", null).show();
    }

    private void removeApp(final String pkg) {
        if (!removable.contains(pkg)) { say("⚠ Diese App darf nicht deinstalliert werden."); return; }
        final String label = installed.get(pkg), ip = loadedIp;
        say("Deinstalliere " + label + " …");
        run(new Job() {
            @Override public void run() throws Exception {
                try (Stick s = open(ip)) {
                    String result = s.uninstall(pkg);
                    if (!result.contains("Success")) throw new AdbClient.AdbException(label + " konnte nicht deinstalliert werden: " + result);
                }
            }
        }, new Runnable() {
            @Override public void run() {
                removable.remove(pkg);
                installed.remove(pkg);
                banners.remove(pkg);
                for (Iterator<Model.Tile> it = model.tiles.iterator(); it.hasNext();) if (it.next().id.equals(Model.CUSTOM + pkg)) it.remove();
                model.designs.remove(Model.CUSTOM + pkg);
                refresh();
                say("✓ " + label + " wurde deinstalliert. Mit „Auf den Stick übertragen“ wird die Startseite angepasst.");
            }
        });
    }
}
