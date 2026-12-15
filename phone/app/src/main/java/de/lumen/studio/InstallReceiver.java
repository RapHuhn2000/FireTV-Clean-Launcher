package de.lumen.studio;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInstaller;
import android.net.Uri;
import android.widget.Toast;

/** Antwort des Android-Installers: zeigt die Rueckfrage oder meldet einen Fehler. */
public class InstallReceiver extends BroadcastReceiver {
    @Override
    @SuppressWarnings("deprecation")
    public void onReceive(Context context, Intent intent) {
        int status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE);
        if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            Intent confirm = intent.getParcelableExtra(Intent.EXTRA_INTENT);
            if (confirm != null) {
                confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                context.startActivity(confirm);
            }
        } else if (status != PackageInstaller.STATUS_SUCCESS) {
            String message = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE);
            // Manche Handys (z. B. Samsung) blockieren die Selbst-Aktualisierung ueber diese Schnittstelle.
            // Dann bekommt der normale Android-Installer die Datei und fragt selbst nach.
            try {
                Intent view = new Intent(Intent.ACTION_VIEW)
                        .setDataAndType(Uri.parse("content://de.lumen.studio.files/" + Updater.ASSET), "application/vnd.android.package-archive")
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_GRANT_READ_URI_PERMISSION);
                context.startActivity(view);
                Toast.makeText(context, "Direkt-Update nicht möglich, öffne den normalen Android-Installer.", Toast.LENGTH_LONG).show();
                return;
            } catch (Exception ignored) {
            }
            Toast.makeText(context, "Update nicht installiert: " + message, Toast.LENGTH_LONG).show();
        }
    }
}
