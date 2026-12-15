package de.lumen.launcher;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.AccessibilityServiceInfo;
import android.animation.ValueAnimator;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.PixelFormat;
import android.graphics.drawable.BitmapDrawable;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.util.Log;
import android.view.KeyEvent;
import android.view.View;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityEvent;

/**
 * Legt Lumen ueber die Amazon-Startseite, sobald diese erscheint. Fire OS erlaubt keinen anderen
 * Home-Launcher und gibt die Home-Taste nicht an Apps weiter; man kann erst danach reagieren.
 * Damit dabei moeglichst wenig vom Uebergang zu sehen ist, deckt ein Bild im Lumen-Hintergrund
 * den Bildschirm ab, bis Lumen steht.
 * Der Dienst erfaehrt nur, welches Fenster aufgeht, und liest keine Inhalte.
 */
public final class HomeService extends AccessibilityService {
    private static final String AMAZON_PACKAGE = "com.amazon.tv.launcher";
    /** Nur die Startseite: Einstellungen stecken im selben Paket und muessen erreichbar bleiben. */
    static final String AMAZON_HOME = "com.amazon.tv.launcher.ui.HomeActivity";

    /** So lange nach dem Einschalten des Geraets gilt ein Verbinden des Dienstes als Systemstart. */
    private static final long BOOT_WINDOW_MS = 3 * 60 * 1000;

    /** Nach dem Erscheinen der Amazon-Seite wird mehrmals nachgesehen, ob Lumen wirklich vorne ist. */
    private static final long[] CHECKS_MS = {350, 900, 1800, 3000};

    /** Spaetestens dann verschwindet die Abdeckung, egal was passiert. */
    /**
     * Bis Android 9 haelt das System nach Home jeden App-Start rund 5 Sekunden zurueck (etwa beim
     * Fire TV Cube). Dort bleibt die Abdeckung so lange stehen und versucht, die Taste abzufangen.
     */
    private static final boolean DELAYS_STARTS = Build.VERSION.SDK_INT < Build.VERSION_CODES.Q;
    private static final long COVER_LIMIT_MS = DELAYS_STARTS ? 6500 : 1500;
    /** Lumen braucht nach onResume noch einen Moment, bis das Bild steht. */
    private static final long COVER_LINGER_MS = 350;

    /**
     * Steht die Amazon-Seite schon vorne, meldet Fire OS bei Home nichts mehr. Darum sieht ein
     * Waechter nach: Amazon-Seite oben und Lumen so lange weg, dann wird Lumen zurueckgeholt.
     */
    private static final long WATCH_EVERY_MS = 1000;
    private static final long HIDDEN_LIMIT_MS = 2000;
    private static volatile long hiddenSince;

    /** Ist Lumen gerade im Vordergrund? */
    private static volatile boolean visible;

    /** Solange wird die Amazon-Seite geduldet, weil Fire OS auf dem Weg zu einem Ziel durch sie laeuft. */
    private static volatile long quietUntil;

    private static HomeService instance;
    private static final Handler HANDLER = new Handler(Looper.getMainLooper());
    private static final Object RETRY = new Object();

    /** Gehoert das zuletzt gemeldete Fenster zur Amazon-Startseite? Nur dann wird nachgefasst. */
    private boolean amazonOnTop;

    private View cover;
    private WindowManager.LayoutParams coverParams;
    private long coverPicture = -1;
    /** Die Abdeckung blendet sanft aus, damit die Kacheln nicht hart dazuspringen. */
    private static final long FADE_OUT_MS = 220;
    private ValueAnimator fade;

    private final Runnable hideCover = new Runnable() {
        @Override
        public void run() {
            setCover(false);
        }
    };

    private final Runnable watch = new Runnable() {
        @Override
        public void run() {
            long now = SystemClock.elapsedRealtime();
            if (amazonOnTop && !visible && now >= quietUntil && now - hiddenSince >= HIDDEN_LIMIT_MS
                    && getSystemService(PowerManager.class).isInteractive()) {
                Log.i("Lumen", "Waechter holt Lumen zurueck");
                hiddenSince = now;
                showLauncher();
            }
            HANDLER.postDelayed(this, WATCH_EVERY_MS);
        }
    };

    /** Lumen oeffnet selbst etwas: nichts mehr nachholen und nichts verdecken. */
    static void quiet(long milliseconds) {
        quietUntil = SystemClock.elapsedRealtime() + milliseconds;
        HANDLER.removeCallbacksAndMessages(RETRY);
        if (instance != null) {
            instance.setCover(false);
        }
    }

    /** Laeuft die Bedienungshilfe? Dann braucht es die Home-Wache nicht. */
    static boolean active() {
        return instance != null;
    }

    static boolean isVisible() {
        return visible;
    }

    static boolean isQuiet() {
        return SystemClock.elapsedRealtime() < quietUntil;
    }

    static void endQuiet() {
        quietUntil = 0;
    }

    static void setVisible(boolean now) {
        visible = now;
        if (now) {
            HomeWatch.lumenVisible();
        }
        if (!now) {
            hiddenSince = SystemClock.elapsedRealtime();
        }
        if (now) {
            // Ziel erreicht: nicht mehr nachfassen, sonst wuerde eine gleich danach gestartete App verdraengt.
            HANDLER.removeCallbacksAndMessages(RETRY);
        }
        HomeService service = instance;
        if (now && service != null) {
            HANDLER.removeCallbacks(service.hideCover);
            HANDLER.postDelayed(service.hideCover, COVER_LINGER_MS);
        }
    }

    /**
     * Beim Hochfahren kann die Amazon-Seite schon offen sein, bevor der Dienst laeuft.
     * Spaeteres Neuverbinden (etwa nach einem Update) darf keine laufende App verdraengen.
     */
    @Override
    protected void onServiceConnected() {
        instance = this;
        if (DELAYS_STARTS) {
            // Kommt Home hier an, startet Amazon gar nicht erst und es gibt keine Wartezeit.
            AccessibilityServiceInfo info = getServiceInfo();
            info.flags |= AccessibilityServiceInfo.FLAG_REQUEST_FILTER_KEY_EVENTS;
            setServiceInfo(info);
        }
        addCover();
        HANDLER.postDelayed(watch, WATCH_EVERY_MS);
        if (SystemClock.elapsedRealtime() < BOOT_WINDOW_MS) {
            amazonOnTop = true;
            bringToFront();
        }
    }

    @Override
    public boolean onUnbind(Intent intent) {
        HANDLER.removeCallbacksAndMessages(RETRY);
        HANDLER.removeCallbacks(hideCover);
        HANDLER.removeCallbacks(watch);
        if (fade != null) {
            fade.cancel();
            fade = null;
        }
        if (cover != null) {
            getSystemService(WindowManager.class).removeView(cover);
            cover = null;
        }
        instance = null;
        return super.onUnbind(intent);
    }

    @Override
    protected boolean onKeyEvent(KeyEvent event) {
        if (event.getKeyCode() != KeyEvent.KEYCODE_HOME) {
            return false;
        }
        if (event.getAction() == KeyEvent.ACTION_UP) {
            Log.i("Lumen", "Home-Taste abgefangen");
            quietUntil = 0;
            showLauncher();
        }
        return true;
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        CharSequence window = event.getClassName();
        CharSequence owner = event.getPackageName();
        if (window == null || owner == null) {
            return;
        }
        // Nur fuer die Diagnose: welches Fenster ging auf, war Lumen vorne?
        Log.i("Lumen", "Fenster " + owner + " / " + window + " | Lumen vorne: " + visible);
        if (window.toString().startsWith(AMAZON_HOME)) {
            amazonOnTop = true;
            if (SystemClock.elapsedRealtime() >= quietUntil) {
                setCover(true);
                bringToFront();
            }
        } else if (!getPackageName().contentEquals(owner)
                && !"com.android.systemui".contentEquals(owner)) {
            // Eine andere Seite ist offen (App, Einstellungen): sofort in Ruhe lassen.
            amazonOnTop = false;
            // Ziel ist offen: ab jetzt fuehrt ein Home sofort wieder zu Lumen.
            quietUntil = 0;
            HANDLER.removeCallbacksAndMessages(RETRY);
            setCover(false);
        }
    }

    private void bringToFront() {
        HANDLER.removeCallbacksAndMessages(RETRY);
        showLauncher();
        long now = SystemClock.uptimeMillis();
        for (long delay : CHECKS_MS) {
            HANDLER.postAtTime(new Runnable() {
                @Override
                public void run() {
                    if (!visible && amazonOnTop) {
                        Log.i("Lumen", "Neuer Versuch");
                        showLauncher();
                    }
                }
            }, RETRY, now + delay);
        }
    }

    /** Das Fenster liegt unsichtbar bereit; erst beim Ereignis angelegt waere es zu langsam. */
    private void addCover() {
        cover = new View(this);
        coverParams = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT);
        coverParams.alpha = 0f;
        coverParams.windowAnimations = 0;
        loadCoverPicture();
        getSystemService(WindowManager.class).addView(cover, coverParams);
    }

    private void loadCoverPicture() {
        long changed = ConfigProvider.background(this).lastModified();
        if (changed == coverPicture) {
            return;
        }
        coverPicture = changed;
        Bitmap picture = BitmapFactory.decodeFile(ConfigProvider.background(this).getAbsolutePath());
        if (picture == null) {
            picture = Backdrop.render(getResources().getDisplayMetrics());
        }
        cover.setBackground(new BitmapDrawable(getResources(), picture));
    }

    private void setCover(boolean show) {
        if (cover == null) {
            return;
        }
        HANDLER.removeCallbacks(hideCover);
        if (fade != null) {
            fade.cancel();
            fade = null;
        }
        if (show) {
            loadCoverPicture();
            HANDLER.postDelayed(hideCover, COVER_LIMIT_MS);
            applyCoverAlpha(1f);
            return;
        }
        if (coverParams.alpha <= 0f) {
            return;
        }
        // Weich ausblenden; ein neues Anzeigen bricht das sofort ab.
        fade = ValueAnimator.ofFloat(coverParams.alpha, 0f);
        fade.setDuration(FADE_OUT_MS);
        fade.addUpdateListener(new ValueAnimator.AnimatorUpdateListener() {
            @Override
            public void onAnimationUpdate(ValueAnimator animation) {
                applyCoverAlpha((Float) animation.getAnimatedValue());
            }
        });
        fade.start();
    }

    private void applyCoverAlpha(float alpha) {
        if (cover == null || coverParams.alpha == alpha) {
            return;
        }
        coverParams.alpha = alpha;
        if (DELAYS_STARTS) {
            if (alpha > 0f) {
                coverParams.flags &= ~WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE;
            } else {
                coverParams.flags |= WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE;
            }
        }
        getSystemService(WindowManager.class).updateViewLayout(cover, coverParams);
    }

    private void showLauncher() {
        showLauncher(this);
    }

    static void showLauncher(android.content.Context c) {
        c.startActivity(new Intent(c, MainActivity.class)
                .setAction(Intent.ACTION_MAIN)
                .addCategory(Intent.CATEGORY_HOME)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_NO_ANIMATION));
    }

    @Override
    public void onInterrupt() {
        // Nichts zu unterbrechen.
    }
}
