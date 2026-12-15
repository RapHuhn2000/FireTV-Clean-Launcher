package de.lumen.launcher;

import android.app.AppOpsManager;
import android.app.Service;
import android.app.usage.UsageEvents;
import android.app.usage.UsageStatsManager;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.PixelFormat;
import android.graphics.drawable.BitmapDrawable;
import android.view.View;
import android.view.WindowManager;
import android.os.Build;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.SystemClock;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.os.Process;
import android.util.Log;

/**
 * Zweiter Weg fuer die Home-Taste auf aelteren Fire-OS-Versionen (Android 7), auf denen die
 * Bedienungshilfe nicht dauerhaft eingeschaltet bleibt. Der Dienst sieht ueber die Nutzungsdaten
 * nach, welche Seite gerade nach vorne kam, und holt Lumen zurueck, sobald es die Amazon-Startseite ist.
 * Er liest keine Inhalte. Er laeuft nur, solange die Nutzungszugriff-Freigabe (per ADB) erteilt ist.
 */
public final class HomeWatch extends Service {
    private static final long EVERY_MS = 30;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private long lastEvent;
    private HandlerThread pollThread;
    private Handler pollHandler;
    /** So lange nach dem Hochfahren wird Lumen aktiv nach vorne geholt, bevor die Amazon-Seite sich aufbaut. */
    private static final long BOOT_WINDOW_MS = 3 * 60 * 1000;
    private static final long[] BOOT_TRIES_MS = {0, 1500, 3500, 6500, 10000, 15000};
    private static HomeWatch instance;
    private View cover;
    /** Fire OS haelt Lumen nach Home einige Sekunden zurueck; so lange deckt ein Bild die Amazon-Seite ab. */
    private static final long COVER_LIMIT_MS = 7000;
    private static final long COVER_LINGER_MS = 350;
    private final Runnable hideCover = new Runnable() {
        @Override
        public void run() {
            showCover(false);
        }
    };

    /** Lumen steht vorne: Abdeckung kurz danach weg. */
    static void lumenVisible() {
        HomeWatch w = instance;
        if (w != null) {
            w.handler.removeCallbacks(w.hideCover);
            w.handler.postDelayed(w.hideCover, COVER_LINGER_MS);
        }
    }

    private WindowManager.LayoutParams coverParams;
    private long coverPicture = -1;

    /** Das Fenster liegt unsichtbar bereit: erst beim Ereignis anlegen und Bild laden waere zu langsam. */
    private void prepareCover() {
        try {
            cover = new View(this);
            coverParams = new WindowManager.LayoutParams(
                    WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT,
                    WindowManager.LayoutParams.TYPE_PHONE,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                            | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                    PixelFormat.TRANSLUCENT);
            coverParams.alpha = 0f;
            coverParams.windowAnimations = 0;
            loadCoverPicture();
            getSystemService(WindowManager.class).addView(cover, coverParams);
        } catch (RuntimeException e) {
            // Ohne Freigabe fuer Einblendungen geht es auch ohne Abdeckung.
            Log.w("Lumen", "Keine Abdeckung: " + e);
            cover = null;
        }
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

    private void showCover(boolean show) {
        handler.removeCallbacks(hideCover);
        if (cover == null && show) {
            prepareCover();
        }
        if (cover == null) {
            return;
        }
        float alpha = show ? 1f : 0f;
        if (coverParams.alpha == alpha) {
            if (show) {
                handler.postDelayed(hideCover, COVER_LIMIT_MS);
            }
            return;
        }
        if (show) {
            loadCoverPicture();
            handler.postDelayed(hideCover, COVER_LIMIT_MS);
        }
        coverParams.alpha = alpha;
        try {
            getSystemService(WindowManager.class).updateViewLayout(cover, coverParams);
        } catch (RuntimeException ignored) {
            cover = null;
        }
    }

    /** Nur auf Geraeten ohne dauerhaft nutzbare Bedienungshilfe gedacht. */
    static boolean supported() {
        return Build.VERSION.SDK_INT < Build.VERSION_CODES.O;
    }

    static boolean allowed(Context c) {
        AppOpsManager ops = (AppOpsManager) c.getSystemService(Context.APP_OPS_SERVICE);
        return ops.checkOpNoThrow("android:get_usage_stats", Process.myUid(), c.getPackageName())
                == AppOpsManager.MODE_ALLOWED;
    }

    /** Startet den Dienst, wenn er gebraucht wird und freigegeben ist. */
    static void ensureRunning(Context c) {
        if (supported() && allowed(c) && !HomeService.active()) {
            c.startService(new Intent(c, HomeWatch.class));
        }
    }

    private final Runnable poll = new Runnable() {
        @Override
        public void run() {
            if (!allowed(HomeWatch.this)) {
                stopSelf();
                return;
            }
            try {
                check();
            } catch (RuntimeException e) {
                Log.w("Lumen", "Home-Wache: " + e);
            }
            pollHandler.postDelayed(this, EVERY_MS);
        }
    };

    private void check() {
        if (HomeService.active() || !getSystemService(PowerManager.class).isInteractive()) {
            return;
        }
        UsageStatsManager usage = (UsageStatsManager) getSystemService(Context.USAGE_STATS_SERVICE);
        long now = System.currentTimeMillis();
        UsageEvents events = usage.queryEvents(now - 3000, now);
        UsageEvents.Event e = new UsageEvents.Event();
        String window = null;
        long when = 0;
        while (events.hasNextEvent()) {
            events.getNextEvent(e);
            if (e.getEventType() == UsageEvents.Event.MOVE_TO_FOREGROUND) {
                window = e.getClassName();
                when = e.getTimeStamp();
            }
        }
        // Gleiches Ereignis nicht doppelt behandeln; nach Uhr-Spruengen (Zeit-Abgleich nach dem
        // Hochfahren) darf eine kleinere Zeit nicht dazu fuehren, dass Home ueberhoert wird.
        if (window == null || when == lastEvent) {
            return;
        }
        lastEvent = when;
        if (now - when > 2500) {
            return;
        }
        if (window.startsWith(HomeService.AMAZON_HOME)) {
            if (!HomeService.isQuiet()) {
                Log.i("Lumen", "Home-Wache holt Lumen zurueck");
                handler.post(new Runnable() {
                    @Override
                    public void run() {
                        showCover(true);
                    }
                });
                HomeService.showLauncher(this);
            }
        } else if (!window.startsWith(getPackageName())) {
            // Eine andere Seite ist offen: ab jetzt fuehrt ein Home sofort wieder zu Lumen.
            HomeService.endQuiet();
            handler.post(hideCover);
        }
    }

    @Override
    public void onCreate() {
        instance = this;
        // Das Fenster erst anlegen, wenn das System nach dem Hochfahren bereit ist.
        handler.postDelayed(new Runnable() {
            @Override
            public void run() {
                if (cover == null && instance == HomeWatch.this) {
                    prepareCover();
                }
            }
        }, 15000);
        lastEvent = System.currentTimeMillis();
        pollThread = new HandlerThread("HomeWatch");
        pollThread.start();
        pollHandler = new Handler(pollThread.getLooper());
        pollHandler.post(poll);
        if (SystemClock.elapsedRealtime() < BOOT_WINDOW_MS) {
            for (long delay : BOOT_TRIES_MS) {
                handler.postDelayed(new Runnable() {
                    @Override
                    public void run() {
                        if (!HomeService.isVisible() && !HomeService.active()) {
                            Log.i("Lumen", "Start nach dem Hochfahren: Lumen nach vorne");
                            HomeService.showLauncher(HomeWatch.this);
                        }
                    }
                }, delay);
            }
        }
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        return START_STICKY;
    }

    @Override
    public void onDestroy() {
        if (cover != null) {
            try {
                getSystemService(WindowManager.class).removeView(cover);
            } catch (RuntimeException ignored) {
                // schon entfernt
            }
            cover = null;
        }
        instance = null;
        pollHandler.removeCallbacks(poll);
        pollThread.quit();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
