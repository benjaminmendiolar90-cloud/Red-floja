package app.lupa.core;

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.PrintStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.LinkedBlockingQueue;

/**
 * La única parte que corre como root. La app la inicia con su y le habla por entrada y salida estándar:
 * un pedido por línea, con los datos separados por tabuladores. Cada respuesta son líneas "- dato" o
 * "% avance" y termina en "OK dato" o "ERR motivo". Cuando la app se cierra, esto también termina.
 *
 * Uso: Servidor CARPETA_TEMPORAL [--todos]
 */
public final class Servidor {
    private static final int PRIMERA_APP = 10000, CADA_MS = 50;
    private static final String FIN = "\u0000";

    private static final class Fijo {
        final Tipo tipo;
        final long valor;
        Fijo(Tipo tipo, long valor) { this.tipo = tipo; this.valor = valor; }
    }

    private final File carpeta;
    private final boolean todos;
    private final PrintStream salida;
    private final Map<Long, Fijo> fijos = new ConcurrentHashMap<>();
    private final ByteBuffer chico = Memoria.buffer(8);
    private final Object candado = new Object();
    private volatile boolean cancelar;
    private Memoria memoria; // se cambia sólo con el candado
    private Busqueda busqueda;
    private Acelerador acelerador; // también con el candado
    private boolean pausado;
    private final Reloj reloj = new Reloj();
    private double factorActual = 1;

    private Servidor(File carpeta, boolean todos, PrintStream salida) {
        this.carpeta = carpeta;
        this.todos = todos;
        this.salida = salida;
    }

    public static void main(String[] a) throws Exception {
        PrintStream salida = new PrintStream(new java.io.FileOutputStream(java.io.FileDescriptor.out), false, "UTF-8");
        new Servidor(new File(a[0]), a.length > 1 && a[1].equals("--todos"), salida).correr();
        System.exit(0);
    }

    private void correr() throws Exception {
        BlockingQueue<String> cola = new LinkedBlockingQueue<>();
        Thread lector = new Thread(() -> {
            try (BufferedReader r = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8))) {
                for (String l; (l = r.readLine()) != null; ) {
                    if (l.equals("CANCELAR")) cancelar = true;
                    else cola.add(l);
                }
            } catch (IOException e) {
                // Se cortó: es lo mismo que terminar.
            }
            cancelar = true;
            cola.add(FIN);
        });
        lector.setDaemon(true);
        lector.start();
        Thread congelador = new Thread(this::congelar);
        congelador.setDaemon(true);
        congelador.start();

        salida.println("OK LISTO");
        salida.flush();
        for (String l; !(l = cola.take()).equals(FIN); ) {
            String fin;
            try {
                fin = "OK " + atender(l.split("\t", -1));
            } catch (Busqueda.Cancelada | IllegalArgumentException e) {
                fin = "ERR " + e.getMessage();
            } catch (IOException e) {
                fin = "ERR " + (e.getMessage() == null ? "Error de lectura" : e.getMessage());
            } catch (OutOfMemoryError e) {
                fin = "ERR No alcanza la memoria: elegí menos zonas";
            } catch (ArrayIndexOutOfBoundsException e) {
                fin = "ERR Pedido incompleto";
            }
            salida.println(fin.replace('\n', ' '));
            salida.flush();
        }
        cerrar();
    }

    private String atender(String[] p) throws IOException {
        switch (p[0]) {
            case "PROCESOS": return procesos();
            case "ABRIR": return abrir(Integer.parseInt(p[1]));
            case "CERRAR": cerrar(); return "";
            case "HORA": // 1 = mover la hora del teléfono, 0 = restaurarla
                if (p[1].equals("1")) reloj.activar(factorActual);
                else reloj.restaurar();
                return "";
        }
        if (memoria == null) throw new IllegalArgumentException("Primero elegí una app");
        if (!new File("/proc/" + memoria.pid + "/mem").exists()) {
            cerrar();
            throw new IllegalArgumentException("La app se cerró");
        }
        switch (p[0]) {
            case "BUSCAR": {
                cancelar = false;
                Tipo t = Tipo.valueOf(p[1]);
                EnumSet<Region.Clase> clases = EnumSet.noneOf(Region.Clase.class);
                for (String c : p[2].split(",")) clases.add(Region.Clase.valueOf(c));
                Condicion c = p[3].equals("?") ? null : Condicion.deTexto(t, p[3]);
                List<Region> regiones = new ArrayList<>();
                for (Region r : Region.de(memoria.pid)) if (clases.contains(r.clase)) regiones.add(r);
                // La anterior ya no sirve: se suelta antes para no ocupar el doble de disco.
                soltarBusqueda();
                busqueda = Busqueda.nueva(memoria, regiones, t, c, carpeta, this::avance);
                return Long.toString(busqueda.total);
            }
            case "REFINAR": {
                cancelar = false;
                hayBusqueda();
                Condicion c = p[1].equals("VALOR") ? Condicion.deTexto(busqueda.tipo, p[2])
                        : Condicion.relativa(busqueda.tipo, Condicion.Op.valueOf(p[1]), p.length > 2 ? p[2] : "");
                Busqueda nueva = busqueda.refinar(memoria, c, carpeta, this::avance);
                soltarBusqueda();
                busqueda = nueva;
                return Long.toString(busqueda.total);
            }
            case "LISTAR": {
                hayBusqueda();
                int[] quedan = {Math.min(1000, Integer.parseInt(p[2]))};
                if (quedan[0] > 0) busqueda.recorrer(Long.parseLong(p[1]), (dir, v) -> {
                    salida.println("- " + Long.toHexString(dir) + "\t" + valor(busqueda.tipo, dir));
                    return --quedan[0] > 0;
                });
                return Long.toString(busqueda.total);
            }
            case "LEER": // TIPO DIR [TIPO DIR]...
                for (int i = 1; i < p.length; i += 2) {
                    salida.println("- " + valor(Tipo.valueOf(p[i]), direccion(p[i + 1])));
                }
                return "";
            case "ESCRIBIR": {
                Tipo t = Tipo.valueOf(p[1]);
                long dir = direccion(p[2]), v = t.leer(p[3]);
                // Si estaba congelada, pasa a congelarse en el valor nuevo.
                fijos.computeIfPresent(dir, (k, f) -> new Fijo(t, v));
                if (!escribir(chico, t, dir, v)) throw new IllegalArgumentException("No se pudo escribir ahí");
                return valor(t, dir);
            }
            case "ESCRIBIRTODO": {
                cancelar = false;
                hayBusqueda();
                long v = busqueda.tipo.leer(p[1]);
                long[] n = new long[2];
                busqueda.recorrer(0, (dir, antes) -> {
                    if ((n[1]++ & 1023) == 0) avance(n[1], busqueda.total);
                    if (escribir(chico, busqueda.tipo, dir, v)) n[0]++;
                    return true;
                });
                return Long.toString(n[0]);
            }
            case "CONGELAR": {
                Tipo t = Tipo.valueOf(p[1]);
                long dir = direccion(p[2]), v = t.leer(p[3]);
                if (!escribir(chico, t, dir, v)) throw new IllegalArgumentException("No se pudo escribir ahí");
                fijos.put(dir, new Fijo(t, v));
                return "";
            }
            case "SOLTAR":
                synchronized (candado) { fijos.remove(direccion(p[1])); }
                return "";
            case "VOLCAR": {
                long dir = direccion(p[1]);
                int n = Math.max(1, Math.min(4096, Integer.parseInt(p[2])));
                ByteBuffer b = Memoria.buffer(16);
                for (int i = 0; i < n; i += 16) {
                    StringBuilder s = new StringBuilder("- ").append(Long.toHexString(dir + i)).append('\t');
                    if (memoria.leer(dir + i, b, 0, 16)) {
                        for (int k = 0; k < 16; k++) s.append(String.format("%02X", b.get(k)));
                    }
                    salida.println(s);
                }
                return "";
            }
            case "VELOCIDAD": { // FACTOR JUEGO|TODO
                double f;
                try {
                    f = Double.parseDouble(p[1].trim().replace(',', '.'));
                } catch (NumberFormatException e) {
                    throw new IllegalArgumentException("No es una velocidad válida: " + p[1]);
                }
                return velocidad(f, p[2].equals("TODO"));
            }
            case "PAUSA": senal("-STOP"); pausado = true; return "";
            case "SEGUIR": senal("-CONT"); pausado = false; return "";
            case "LIMPIAR": soltarBusqueda(); return "";
            default: throw new IllegalArgumentException("Pedido desconocido: " + p[0]);
        }
    }

    private void avance(long hechos, long total) {
        if (cancelar) throw new Busqueda.Cancelada();
        salida.println("% " + (total == 0 ? 100 : hechos * 100 / total));
        salida.flush();
    }

    private void hayBusqueda() {
        if (busqueda == null) throw new IllegalArgumentException("Primero hacé una búsqueda");
    }

    private static long direccion(String hex) {
        long d = Long.parseUnsignedLong(hex.trim(), 16);
        if (d < 0) throw new IllegalArgumentException("Dirección inválida");
        return d;
    }

    private String valor(Tipo t, long dir) {
        return memoria.leer(dir, chico, 0, t.bytes) ? t.texto(t.crudo(chico, 0)) : "?";
    }

    private boolean escribir(ByteBuffer b, Tipo t, long dir, long v) {
        t.poner(b, 0, v);
        return memoria.escribir(dir, b, t.bytes);
    }

    private String velocidad(double f, boolean todo) throws IOException {
        synchronized (candado) {
            if (acelerador == null) acelerador = new Acelerador(memoria);
            boolean detener = acelerador.falta() && !pausado;
            // La primera vez se cambia código: mejor con el juego quieto.
            if (detener) {
                senal("-STOP");
                Acelerador.dormir(40);
            }
            try {
                acelerador.poner(f, todo);
                factorActual = f;
                reloj.velocidad(f);
            } finally {
                if (detener) senal("-CONT");
            }
            return String.join(", ", acelerador.sinDesviar);
        }
    }

    private void congelar() {
        ByteBuffer b = Memoria.buffer(8);
        for (int vuelta = 1; ; vuelta++) {
            if (vuelta % 20 == 0) {
                try {
                    reloj.avanzar();
                } catch (IOException e) {
                    // Se vuelve a intentar en un segundo.
                }
            }
            synchronized (candado) {
                if (memoria != null) {
                    for (Map.Entry<Long, Fijo> e : fijos.entrySet()) {
                        escribir(b, e.getValue().tipo, e.getKey(), e.getValue().valor);
                    }
                    if (acelerador != null && vuelta % 40 == 0) {
                        try {
                            acelerador.actualizar();
                        } catch (IOException | IllegalArgumentException e) {
                            // Se está cerrando; el próximo pedido lo va a informar.
                        }
                    }
                }
            }
            try {
                Thread.sleep(CADA_MS);
            } catch (InterruptedException e) {
                return;
            }
        }
    }

    private static int uid(int pid) throws IOException {
        for (String l : Files.readAllLines(Paths.get("/proc/" + pid + "/status"), StandardCharsets.ISO_8859_1)) {
            if (l.startsWith("Uid:")) return Integer.parseInt(l.split("\\s+")[1]);
        }
        return -1;
    }

    private String procesos() {
        String[] nombres = new File("/proc").list();
        if (nombres == null) return "";
        for (String n : nombres) {
            if (!n.matches("\\d+")) continue;
            try {
                int uid = uid(Integer.parseInt(n));
                if (!todos && uid < PRIMERA_APP) continue;
                String cmd = new String(Files.readAllBytes(Paths.get("/proc/" + n + "/cmdline")), StandardCharsets.UTF_8);
                int fin = cmd.indexOf(0);
                if (fin >= 0) cmd = cmd.substring(0, fin);
                cmd = cmd.replaceAll("\\s", " ").trim();
                if (!cmd.isEmpty()) salida.println("- " + n + "\t" + uid + "\t" + cmd);
            } catch (IOException | RuntimeException e) {
                // Terminó mientras se armaba la lista.
            }
        }
        return "";
    }

    private String abrir(int pid) throws IOException {
        // Tocar un proceso del sistema puede reiniciar el teléfono.
        if (!todos && uid(pid) < PRIMERA_APP) throw new IllegalArgumentException("Es un proceso del sistema");
        Memoria m = new Memoria(pid); // Si falla, sigue abierta la anterior.
        cerrar();
        synchronized (candado) { memoria = m; }
        return Integer.toString(pid);
    }

    private void cerrar() throws IOException {
        reloj.restaurar();
        factorActual = 1;
        if (memoria == null) return;
        if (pausado) {
            try {
                senal("-CONT");
            } catch (IOException | IllegalArgumentException e) {
                // Ya no existe.
            }
        }
        pausado = false;
        synchronized (candado) {
            fijos.clear();
            try {
                if (acelerador != null) acelerador.normal();
            } catch (IOException e) {
                // Ya no existe.
            }
            acelerador = null;
            memoria.close();
            memoria = null;
        }
        soltarBusqueda();
    }

    private void soltarBusqueda() throws IOException {
        if (busqueda != null) busqueda.close();
        busqueda = null;
    }

    private void senal(String cual) throws IOException {
        try {
            int r = new ProcessBuilder("kill", cual, Integer.toString(memoria.pid)).redirectErrorStream(true).start().waitFor();
            if (r != 0) throw new IllegalArgumentException("La app no respondió");
        } catch (InterruptedException e) {
            throw new IOException("Interrumpido");
        }
    }
}
