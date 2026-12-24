package app.redfloja;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;
import android.net.VpnService;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelFileDescriptor;

import java.io.IOException;
import java.net.DatagramSocket;
import java.net.Socket;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;

import app.redfloja.core.Engine;
import app.redfloja.core.Profile;

/**
 * VPN local: Android le entrega el tráfico de las apps elegidas y el motor lo reenvía desde el mismo
 * teléfono. No hay ningún servidor del otro lado.
 */
public final class RedService extends VpnService {
    static final String INICIAR = "app.redfloja.INICIAR", PAUSAR = "app.redfloja.PAUSAR",
            REANUDAR = "app.redfloja.REANUDAR", BOTON = "app.redfloja.BOTON", DETENER = "app.redfloja.DETENER";
    private static final String CANAL = "simulacion";
    private static final int AVISO = 1, MAX_DESTINOS = 500;

    // Estado para la pantalla. Vive en memoria y se pierde al cerrar.
    static volatile Engine motor;
    static volatile boolean pausado;
    static volatile String error;
    private static final LinkedHashSet<String> destinos = new LinkedHashSet<>();

    private BotonFlotante boton;

    static List<String> destinos() {
        synchronized (destinos) { return new ArrayList<>(destinos); }
    }

    /** Aplica los valores nuevos sin cortar las conexiones. */
    static void actualizar(int[] valores) {
        Engine m = motor;
        if (m != null && !pausado) m.setProfile(Ajustes.perfil(valores));
    }

    static void mandar(Context c, String accion) {
        Intent i = new Intent(c, RedService.class).setAction(accion);
        if (INICIAR.equals(accion)) c.startForegroundService(i);
        else c.startService(i);
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        String accion = intent == null ? null : intent.getAction();
        if (INICIAR.equals(accion)) {
            iniciar();
        } else if (motor != null && (PAUSAR.equals(accion) || REANUDAR.equals(accion))) {
            pausar(PAUSAR.equals(accion));
        } else if (BOTON.equals(accion)) {
            if (motor == null) stopSelf();
            else actualizarBoton();
        } else {
            detener();
        }
        return START_NOT_STICKY;
    }

    private void pausar(boolean si) {
        Engine m = motor;
        if (m == null) return;
        pausado = si;
        m.setProfile(si ? Profile.NONE : Ajustes.perfil(new Ajustes(this).valores()));
        getSystemService(NotificationManager.class).notify(AVISO, aviso());
        actualizarBoton();
    }

    private void actualizarBoton() {
        if (boton == null) boton = new BotonFlotante(this, () -> pausar(!pausado));
        boton.actualizar(motor != null, pausado);
    }

    private void iniciar() {
        pausado = false;
        error = null;
        crearCanal();
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(AVISO, aviso(), ServiceInfo.FOREGROUND_SERVICE_TYPE_SYSTEM_EXEMPTED);
        } else {
            startForeground(AVISO, aviso());
        }
        if (motor != null) return;

        Ajustes ajustes = new Ajustes(this);
        Builder b = new Builder()
                .setSession(getString(R.string.app_name))
                .setMtu(1500)
                .addAddress("10.111.222.1", 32)
                .addRoute("0.0.0.0", 0);
        int elegidas = 0;
        for (String paquete : ajustes.apps()) {
            try {
                b.addAllowedApplication(paquete);
                elegidas++;
            } catch (PackageManager.NameNotFoundException e) {
                // Se desinstaló.
            }
        }
        // Sin apps elegidas, Android metería a todas: mejor no arrancar.
        if (elegidas == 0) {
            fallar("Elegí al menos una app instalada.");
            return;
        }
        if (Build.VERSION.SDK_INT >= 29) b.setMetered(false);
        try {
            ParcelFileDescriptor tunel = b.establish();
            if (tunel == null) {
                fallar("Falta el permiso de VPN.");
                return;
            }
            arrancar(tunel, Ajustes.perfil(ajustes.valores()));
            actualizarBoton();
        } catch (IOException | RuntimeException e) {
            fallar("No se pudo crear la VPN local: " + e.getMessage());
        }
    }

    private void arrancar(ParcelFileDescriptor tunel, Profile perfil) throws IOException {
        synchronized (destinos) { destinos.clear(); }
        final Engine m;
        try {
            m = new Engine(new AndroidTun(tunel.getFileDescriptor()), perfil, RedService::anotar) {
                @Override protected boolean protect(Socket s) { return RedService.this.protect(s); }
                @Override protected boolean protect(DatagramSocket s) { return RedService.this.protect(s); }
            };
        } catch (IOException e) {
            tunel.close();
            throw e;
        }
        motor = m;
        Thread lector = new Thread(m::readLoop, "red-floja-lector");
        lector.start();
        new Thread(() -> {
            m.run();
            try {
                lector.join();
                tunel.close();
            } catch (InterruptedException | IOException e) {
                // Ya estaba cerrado.
            }
            if (motor == m) {
                motor = null;
                stopSelf();
            }
        }, "red-floja-motor").start();
    }

    private static void anotar(String protocolo, String ip, int puerto) {
        synchronized (destinos) {
            if (destinos.size() < MAX_DESTINOS) destinos.add(ip + ":" + puerto + "  " + protocolo);
        }
    }

    private void fallar(String mensaje) {
        error = mensaje;
        detener();
    }

    private void detener() {
        Engine m = motor;
        motor = null;
        pausado = false;
        if (m != null) m.stop();
        if (boton != null) boton.quitar();
        stopForeground(STOP_FOREGROUND_REMOVE);
        stopSelf();
    }

    /** El usuario quitó el permiso o activó otra VPN. */
    @Override public void onRevoke() {
        // Android puede avisar desde otro hilo, y el botón sólo se toca desde el principal.
        new Handler(Looper.getMainLooper()).post(this::detener);
    }

    @Override public void onDestroy() {
        Engine m = motor;
        motor = null;
        if (m != null) m.stop();
        if (boton != null) boton.quitar();
        super.onDestroy();
    }

    // ---- Notificación ----

    private void crearCanal() {
        getSystemService(NotificationManager.class).createNotificationChannel(
                new NotificationChannel(CANAL, "Simulación activa", NotificationManager.IMPORTANCE_LOW));
    }

    private Notification aviso() {
        PendingIntent abrir = PendingIntent.getActivity(this, 0,
                new Intent(this, MainActivity.class), PendingIntent.FLAG_IMMUTABLE);
        return new Notification.Builder(this, CANAL)
                .setSmallIcon(R.drawable.ic_estado)
                .setContentTitle(pausado ? "Simulación en pausa" : "Simulando mala conexión")
                .setContentText(pausado ? "Las apps elegidas usan tu red normal" : "Sólo en las apps que elegiste")
                .setContentIntent(abrir)
                .setOngoing(true)
                .addAction(pausado ? boton("Reanudar", REANUDAR) : boton("Pausar", PAUSAR))
                .addAction(boton("Detener", DETENER))
                .build();
    }

    private Notification.Action boton(String texto, String accion) {
        PendingIntent p = PendingIntent.getService(this, accion.hashCode(),
                new Intent(this, RedService.class).setAction(accion), PendingIntent.FLAG_IMMUTABLE);
        return new Notification.Action.Builder(null, texto, p).build();
    }
}
