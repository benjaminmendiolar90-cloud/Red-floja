package app.lupa;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.IntConsumer;

/** Inicia el Servidor como root y le manda pedidos, de a uno. Las respuestas llegan en el hilo principal. */
final class Motor {
    interface Respuesta {
        /** Si error no es null, lo demás está vacío. */
        void llego(String fin, List<String[]> datos, String error);
    }

    private final Context contexto;
    private final Handler principal = new Handler(Looper.getMainLooper());
    private final ExecutorService hilo = Executors.newSingleThreadExecutor();
    private final Object candado = new Object();
    private Process proceso;
    private Writer escribir;
    private BufferedReader leer;
    private boolean cerrado;

    Motor(Context contexto) { this.contexto = contexto; }

    void pedir(Respuesta r, IntConsumer avance, String... partes) {
        if (hilo.isShutdown()) return;
        hilo.execute(() -> {
            List<String[]> datos = new ArrayList<>();
            String fin = "", error = null;
            try {
                if (proceso == null) iniciar();
                mandar(String.join("\t", partes).replace('\n', ' '));
                fin = esperar(datos, avance);
            } catch (Negado e) {
                error = e.getMessage();
            } catch (IOException e) {
                soltar();
                error = e.getMessage() == null ? "Se cortó la conexión con el motor" : e.getMessage();
            }
            String f = fin, x = error;
            if (x != null) datos.clear();
            principal.post(() -> { if (!hilo.isShutdown()) r.llego(f, datos, x); });
        });
    }

    void cancelar() {
        // Fuera del hilo principal, porque escribir en el tubo podría esperar.
        new Thread(() -> {
            try {
                mandar("CANCELAR");
            } catch (IOException e) {
                // Ya no estaba.
            }
        }).start();
    }

    /** Al cerrarle la entrada, el motor suelta todo, despierta a la app pausada y termina. */
    void cerrar() {
        hilo.shutdownNow();
        new Thread(() -> {
            synchronized (candado) { cerrado = true; }
            soltar();
        }).start();
    }

    private void iniciar() throws IOException {
        String apk = contexto.getApplicationInfo().sourceDir, tmp = contexto.getCacheDir().getPath();
        String orden = "CLASSPATH='" + apk + "' exec app_process /system/bin app.lupa.core.Servidor '" + tmp + "'";
        Process p;
        try {
            p = new ProcessBuilder("su", "-c", orden).start();
        } catch (IOException e) {
            android.util.Log.w("LupaRAM", "No se pudo ejecutar su", e);
            throw new IOException("No se pudo usar root: el teléfono no lo tiene o no lo permite");
        }
        // Se descarta lo que escriba por error, para que no se llene el tubo.
        Thread t = new Thread(() -> {
            byte[] b = new byte[1024];
            try {
                while (p.getErrorStream().read(b) >= 0) { }
            } catch (IOException e) {
                // Terminó.
            }
        });
        t.setDaemon(true);
        t.start();
        synchronized (candado) {
            if (cerrado) {
                p.destroy();
                throw new IOException("Cerrado");
            }
            proceso = p;
            escribir = new OutputStreamWriter(p.getOutputStream(), StandardCharsets.UTF_8);
        }
        leer = new BufferedReader(new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8));
        try {
            esperar(new ArrayList<>(), null);
        } catch (Negado | IOException e) {
            throw new IOException("No se obtuvo permiso de root");
        }
    }

    private void mandar(String linea) throws IOException {
        synchronized (candado) {
            if (escribir == null) throw new IOException("El motor no está en marcha");
            escribir.write(linea + "\n");
            escribir.flush();
        }
    }

    private String esperar(List<String[]> datos, IntConsumer avance) throws IOException, Negado {
        for (String l; (l = leer.readLine()) != null; ) {
            if (l.startsWith("- ")) {
                datos.add(l.substring(2).split("\t", -1));
            } else if (l.startsWith("% ")) {
                int n = Integer.parseInt(l.substring(2));
                if (avance != null) principal.post(() -> avance.accept(n));
            } else if (l.startsWith("OK")) {
                return l.substring(2).trim();
            } else if (l.startsWith("ERR")) {
                throw new Negado(l.substring(3).trim());
            }
        }
        throw new IOException("El motor se cerró");
    }

    private void soltar() {
        synchronized (candado) {
            if (escribir != null) {
                try {
                    escribir.close();
                } catch (IOException e) {
                    // Ya estaba cerrado.
                }
            }
            escribir = null;
            proceso = null;
        }
    }

    /** El motor contestó que no; sigue funcionando. */
    private static final class Negado extends Exception {
        Negado(String m) { super(m); }
    }
}
