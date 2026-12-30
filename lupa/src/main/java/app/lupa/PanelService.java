package app.lupa;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.content.res.Configuration;
import android.os.Build;
import android.os.IBinder;
import android.provider.Settings;

/** Mantiene vivos el panel y el motor mientras se usa la otra app. */
public final class PanelService extends Service {
    private static final String CANAL = "panel", CERRAR = "app.lupa.CERRAR";

    private Panel panel;

    @Override public IBinder onBind(Intent i) { return null; }

    @Override public int onStartCommand(Intent i, int marcas, int id) {
        getSystemService(NotificationManager.class).createNotificationChannel(
                new NotificationChannel(CANAL, "Panel flotante", NotificationManager.IMPORTANCE_LOW));
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(1, aviso(), ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
        } else {
            startForeground(1, aviso());
        }
        if (i != null && CERRAR.equals(i.getAction()) || !Settings.canDrawOverlays(this)) {
            stopSelf();
            return START_NOT_STICKY;
        }
        if (panel == null) panel = new Panel(this, this::stopSelf);
        // Al abrir un juego pesado, Android puede cerrar esta app para liberar memoria: que la vuelva a abrir.
        return START_STICKY;
    }

    @Override public void onConfigurationChanged(Configuration c) {
        super.onConfigurationChanged(c);
        if (panel != null) panel.girar();
    }

    @Override public void onDestroy() {
        if (panel != null) panel.cerrar();
        panel = null;
        super.onDestroy();
    }

    private Notification aviso() {
        PendingIntent abrir = PendingIntent.getActivity(this, 0,
                new Intent(this, MainActivity.class), PendingIntent.FLAG_IMMUTABLE);
        PendingIntent cerrar = PendingIntent.getService(this, 1,
                new Intent(this, PanelService.class).setAction(CERRAR), PendingIntent.FLAG_IMMUTABLE);
        return new Notification.Builder(this, CANAL)
                .setSmallIcon(R.drawable.ic_estado)
                .setContentTitle("Lupa RAM en marcha")
                .setContentText("Tocá la lupa flotante para abrir el panel")
                .setContentIntent(abrir)
                .setOngoing(true)
                .addAction(new Notification.Action.Builder(null, "Cerrar", cerrar).build())
                .build();
    }
}
