package app.lupa.core;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;

/**
 * Hace avanzar la hora del teléfono a la velocidad elegida (como mucho MAXIMA) y la devuelve al apagarlo.
 * Sólo lo usa Servidor, como root y en Android. Las cuentas parten del tiempo desde el encendido, que no
 * cambia al mover la hora.
 */
final class Reloj {
    static final double MAXIMA = 60;

    private boolean activo;
    private String automatica = "1";
    private double horaReal, encendidoReal, hora, encendido, factor = 1;

    synchronized void activar(double f) throws IOException {
        if (activo) return;
        automatica = correr("settings", "get", "global", "auto_time");
        correr("settings", "put", "global", "auto_time", "0");
        horaReal = hora = System.currentTimeMillis() / 1000.0;
        encendidoReal = encendido = desdeEncendido();
        factor = Math.min(f, MAXIMA);
        activo = true;
    }

    synchronized void velocidad(double f) throws IOException {
        if (!activo) return;
        double ahora = desdeEncendido();
        hora += (ahora - encendido) * factor;
        encendido = ahora;
        factor = Math.min(f, MAXIMA);
    }

    synchronized void avanzar() throws IOException {
        if (activo && factor != 1) poner(hora + (desdeEncendido() - encendido) * factor);
    }

    synchronized void restaurar() throws IOException {
        if (!activo) return;
        poner(horaReal + desdeEncendido() - encendidoReal);
        correr("settings", "put", "global", "auto_time", automatica.equals("0") ? "0" : "1");
        activo = false;
    }

    private static void poner(double segundos) throws IOException {
        correr("date", "@" + (long) segundos);
    }

    private static double desdeEncendido() throws IOException {
        String s = new String(Files.readAllBytes(Paths.get("/proc/uptime")), StandardCharsets.US_ASCII);
        return Double.parseDouble(s.split(" ")[0]);
    }

    private static String correr(String... orden) throws IOException {
        Process p = new ProcessBuilder(orden).redirectErrorStream(true).start();
        try (BufferedReader r = new BufferedReader(new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8))) {
            String primera = r.readLine();
            while (r.readLine() != null) { }
            if (p.waitFor() != 0) throw new IOException("No se pudo cambiar la hora del teléfono");
            return primera == null ? "" : primera.trim();
        } catch (InterruptedException e) {
            throw new IOException("Interrumpido");
        }
    }
}
