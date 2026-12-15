package de.lumen.launcher;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.drawable.Drawable;
import android.net.Uri;
import android.provider.Settings;

import java.text.Collator;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Zugriff auf installierte Apps und Systemeinstellungen. */
final class Apps {

    static Intent launchIntent(Context context, String packageName) {
        PackageManager pm = context.getPackageManager();
        Intent intent = pm.getLeanbackLaunchIntentForPackage(packageName);
        return intent != null ? intent : pm.getLaunchIntentForPackage(packageName);
    }

    /** Erstes startbare Paket oder null, wenn keines installiert ist. */
    static String installedPackage(Context context, String[] candidates) {
        for (String candidate : candidates) {
            if (launchIntent(context, candidate) != null) {
                return candidate;
            }
        }
        return null;
    }

    static boolean start(Context context, Intent intent) {
        try {
            context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            return true;
        } catch (RuntimeException e) {
            // ActivityNotFoundException oder SecurityException: Aufrufer zeigt eine Meldung.
            return false;
        }
    }

    static boolean openSettings(Context context) {
        // Direkt ins Amazon-Menue: der Android-Weg laeuft erst ueber die alte Startseite.
        HomeService.quiet(2500);
        Intent direct = new Intent("amazon.intent.action.MAINSETTINGS")
                .addCategory("android.intent.category.MAINSETTINGS")
                .setComponent(new ComponentName("com.amazon.tv.launcher",
                        "com.amazon.tv.launcher.ui.MainSettingsActivity"));
        if (start(context, direct)) {
            return true;
        }
        if (start(context, new Intent(Settings.ACTION_SETTINGS))) {
            return true;
        }
        Intent amazon = new Intent().setComponent(new ComponentName(
                "com.amazon.tv.launcher", "com.amazon.tv.launcher.ui.SettingsActivity"));
        if (start(context, amazon)) {
            return true;
        }
        return start(context, new Intent(Settings.ACTION_APPLICATION_SETTINGS));
    }

    static boolean openStore(Context context, String packageName) {
        Uri uri = Uri.parse("amzn://apps/android?p=" + packageName);
        return start(context, new Intent(Intent.ACTION_VIEW, uri));
    }

    /** TV-Banner der App, sofern vorhanden. */
    static Drawable banner(Context context, String packageName) {
        PackageManager pm = context.getPackageManager();
        try {
            Intent intent = launchIntent(context, packageName);
            if (intent != null && intent.getComponent() != null) {
                Drawable activityBanner = pm.getActivityBanner(intent.getComponent());
                if (activityBanner != null) {
                    return activityBanner;
                }
            }
            return pm.getApplicationBanner(packageName);
        } catch (PackageManager.NameNotFoundException e) {
            return null;
        }
    }

    static Drawable icon(Context context, String packageName) {
        try {
            return context.getPackageManager().getApplicationIcon(packageName);
        } catch (PackageManager.NameNotFoundException e) {
            return null;
        }
    }

    static String label(Context context, String packageName) {
        PackageManager pm = context.getPackageManager();
        try {
            return pm.getApplicationLabel(pm.getApplicationInfo(packageName, 0)).toString();
        } catch (PackageManager.NameNotFoundException e) {
            return packageName;
        }
    }

    /** Alle startbaren Apps als Paket -> Name, alphabetisch. */
    static Map<String, String> launchable(Context context) {
        PackageManager pm = context.getPackageManager();
        Map<String, String> found = new LinkedHashMap<>();
        String[] categories = {Intent.CATEGORY_LEANBACK_LAUNCHER, Intent.CATEGORY_LAUNCHER};
        for (String category : categories) {
            Intent query = new Intent(Intent.ACTION_MAIN).addCategory(category);
            for (ResolveInfo info : pm.queryIntentActivities(query, 0)) {
                String name = info.activityInfo.packageName;
                if (!name.equals(context.getPackageName()) && !found.containsKey(name)) {
                    found.put(name, info.loadLabel(pm).toString());
                }
            }
        }
        List<Map.Entry<String, String>> sorted = new ArrayList<>(found.entrySet());
        final Collator collator = Collator.getInstance();
        Collections.sort(sorted, new Comparator<Map.Entry<String, String>>() {
            @Override
            public int compare(Map.Entry<String, String> a, Map.Entry<String, String> b) {
                return collator.compare(a.getValue(), b.getValue());
            }
        });
        Map<String, String> result = new LinkedHashMap<>();
        for (Map.Entry<String, String> entry : sorted) {
            result.put(entry.getKey(), entry.getValue());
        }
        return result;
    }

    private Apps() {
    }
}
