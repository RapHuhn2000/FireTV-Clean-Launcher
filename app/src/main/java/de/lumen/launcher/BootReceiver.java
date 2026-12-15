package de.lumen.launcher;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** Startet nach dem Hochfahren die Home-Wache, falls sie freigegeben ist. */
public final class BootReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        HomeWatch.ensureRunning(context);
    }
}
