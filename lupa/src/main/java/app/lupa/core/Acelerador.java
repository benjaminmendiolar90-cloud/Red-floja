package app.lupa.core;

import java.io.BufferedReader;
import java.io.FileReader;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Cambia la velocidad con que un juego de 64 bits ve pasar el tiempo. Copia Ganchos (ver nativo/ganchos.c) en el
 * relleno que queda al final del código de una biblioteca y desvía hacia ahí las funciones de libc que dicen la
 * hora. Todo queda en la memoria de ese proceso: no toca archivos, y al cerrar el juego no queda nada.
 */
final class Acelerador {
    static final double MINIMA = 0.1, MAXIMA = 20;

    private static final String[] FUNCIONES = {"clock_gettime", "gettimeofday", "pthread_cond_timedwait",
            "pthread_cond_timedwait_monotonic_np", "pthread_cond_clockwait", "sem_timedwait",
            "sem_timedwait_monotonic_np", "sem_clockwait", "clock_nanosleep"};
    private static final int CUAL = 8, VERSION = 12, OBRA = 16, TURNOS = 24, TRAMOS = 12, TURNO = 32 + TRAMOS * 16;
    private static final long MAGIA = 0x4C45564150554CL; // "LUPAVEL"
    private static final long NOP_BTI_C = 0xd503245fL, PACIASP = 0xd503233fL, ANTICIPO = 100_000_000;

    private static final class Mapa {
        long desde, hasta, enArchivo;
        String nombre;
    }

    private final Memoria memoria;
    private final ByteBuffer b = Memoria.buffer(8192);
    private final Mapa libc;
    private final Elf elf;
    private final boolean arm;
    private final int[] entradas, puentes;
    private long base; // dónde está Ganchos en el juego; 0 = todavía no
    private double factor = 1;
    private boolean todo;
    private long[] tramos = {};
    final List<String> sinDesviar = new ArrayList<>();

    Acelerador(Memoria memoria) throws IOException {
        this.memoria = memoria;
        Mapa m = null;
        for (Mapa x : mapas()) if (m == null && x.nombre.matches(".*/libc\\.so(\\.6)?")) m = x;
        if (m == null) throw new IllegalArgumentException("No se encontró libc en el juego");
        libc = m;
        elf = new Elf(archivo(m));
        if (!elf.de64) throw new IllegalArgumentException("Es un juego de 32 bits: la velocidad sólo funciona con los de 64");
        arm = elf.maquina == Elf.ARM64;
        if (!arm && elf.maquina != Elf.X86_64) throw new IllegalArgumentException("Procesador no compatible");
        entradas = arm ? Ganchos.ARM64_ENTRADAS : Ganchos.X86_64_ENTRADAS;
        puentes = arm ? Ganchos.ARM64_PUENTES : Ganchos.X86_64_PUENTES;
    }

    /** Se llama con el proceso detenido si falta(). */
    void poner(double f, boolean todo) throws IOException {
        if (!(f >= MINIMA && f <= MAXIMA)) throw new IllegalArgumentException("La velocidad va de 0,1 a 20");
        if (!todo) calcularTramos(false); // Si no hay qué acelerar, que lo diga antes de tocar nada.
        if (base == 0) instalar();
        // Recién ahora se sabe dónde quedaron los ganchos, que hay que dejar afuera.
        long[] t = calcularTramos(todo);
        cambiar(f, t);
        factor = f;
        this.todo = todo;
        tramos = t;
    }

    boolean falta() throws IOException {
        if (base == 0) base = buscarInstalado();
        return base == 0;
    }

    /** Un juego puede cargar bibliotecas más tarde: hay que incluirlas. */
    void actualizar() throws IOException {
        if (base == 0 || factor == 1) return;
        long[] t = calcularTramos(todo);
        if (Arrays.equals(t, tramos)) return;
        cambiar(factor, t);
        tramos = t;
    }

    /** Vuelve a la velocidad normal. Los desvíos quedan, porque un hilo podría estar usándolos. */
    void normal() throws IOException {
        if (base != 0 && factor != 1) cambiar(1, tramos);
        factor = 1;
    }

    // ---- Estado compartido con el juego

    private void cambiar(double f, long[] t) throws IOException {
        leer(base, TURNOS + 2 * TURNO);
        int cual = b.getInt(CUAL) & 1, viejo = TURNOS + cual * TURNO, nuevo = TURNOS + (cual ^ 1) * TURNO;
        long t0 = b.getLong(viejo), e0 = b.getLong(viejo + 8), k = b.getLong(viejo + 16);
        // El turno que se va a pisar se usa hasta t0: hay que esperar a que pase.
        while (System.nanoTime() < t0 + 1_000_000) dormir(5);
        ByteBuffer n = Memoria.buffer(TURNO);
        n.putLong(0, b.getLong(OBRA) + 1);
        escribir(base + OBRA, n, 8);
        // Si el cambio llegara después de su hora de inicio, el juego vería un salto hacia atrás. Con el
        // teléfono muy cargado puede pasar: se comprueba justo antes y, si queda poco margen, se vuelve a preparar.
        for (long anticipo = ANTICIPO; ; anticipo = Math.min(anticipo * 2, 1_000_000_000)) {
            long inicio = System.nanoTime() + anticipo, d = inicio - t0;
            n.putLong(0, inicio);
            n.putLong(8, e0 + (d >> 16) * k + ((d & 0xffff) * k >> 16));
            n.putLong(16, Math.round((f - 1) * 65536));
            n.putLong(24, t.length / 2);
            for (int i = 0; i < t.length; i++) n.putLong(32 + 8 * i, t[i]);
            escribir(base + nuevo, n, TURNO);
            if (inicio - System.nanoTime() > anticipo / 2) break;
        }
        n.putInt(0, cual ^ 1);
        escribir(base + CUAL, n, 4);
    }

    /** Pares {desde, largo} de direcciones que ven la hora cambiada. */
    private long[] calcularTramos(boolean todo) throws IOException {
        List<long[]> r = new ArrayList<>();
        if (todo) {
            // Todo menos libc y los propios ganchos: si no, se corregiría dos veces.
            long[][] fuera = {{libc.desde, libc.hasta}, {base, base == 0 ? 0 : base + largo()}};
            Arrays.sort(fuera, (x, y) -> Long.compare(x[0], y[0]));
            long desde = 0;
            for (long[] x : fuera) {
                if (x[0] > desde) r.add(new long[]{desde, x[0]});
                desde = Math.max(desde, x[1]);
            }
            r.add(new long[]{desde, Long.MAX_VALUE});
        } else {
            String proceso = new String(Files.readAllBytes(Paths.get("/proc/" + memoria.pid + "/cmdline")), StandardCharsets.UTF_8);
            String paquete = proceso.split("[\0:]", 2)[0], exe = "";
            try {
                exe = Files.readSymbolicLink(Paths.get("/proc/" + memoria.pid + "/exe")).toString();
            } catch (IOException e) {
                // Alcanza con el paquete.
            }
            boolean seguido = false;
            for (Mapa m : mapas()) {
                boolean propio = m.nombre.contains("/" + paquete + "-") || m.nombre.contains("/" + paquete + "/")
                        || m.nombre.equals(exe) && !exe.contains("app_process");
                if (propio && seguido) r.get(r.size() - 1)[1] = m.hasta;
                else if (propio) r.add(new long[]{m.desde, m.hasta});
                seguido = propio;
            }
            if (r.isEmpty()) throw new IllegalArgumentException("Este juego no tiene código nativo propio: probá con «Toda la app»");
            if (r.size() > TRAMOS) {
                r.sort((x, y) -> Long.compare(y[1] - y[0], x[1] - x[0]));
                r = new ArrayList<>(r.subList(0, TRAMOS));
                r.sort((x, y) -> Long.compare(x[0], y[0]));
            }
        }
        long[] t = new long[r.size() * 2];
        for (int i = 0; i < r.size(); i++) {
            t[2 * i] = r.get(i)[0];
            t[2 * i + 1] = r.get(i)[1] - r.get(i)[0];
        }
        return t;
    }

    // ---- Instalación

    private int largo() { return (arm ? Ganchos.ARM64 : Ganchos.X86_64).length() / 2; }

    private Map<String, Long> direcciones() throws IOException {
        Set<String> n = new HashSet<>(Arrays.asList(FUNCIONES));
        Map<String, Long> r = elf.funciones(n);
        r.values().removeIf(p -> p < libc.enArchivo || p >= libc.enArchivo + libc.hasta - libc.desde);
        r.replaceAll((k, p) -> p - libc.enArchivo + libc.desde);
        if (!r.containsKey(FUNCIONES[0])) throw new IllegalArgumentException("Esta versión de Android no es compatible con la velocidad");
        return r;
    }

    /** Cuántos bytes del principio hay que conservar: las marcas de protección del procesador. */
    private int marca(int pos) {
        long i = b.getInt(pos) & 0xffffffffL;
        return (arm ? i == NOP_BTI_C || i == PACIASP : i == 0xfa1e0ff3L) ? 4 : 0;
    }

    private long buscarInstalado() throws IOException {
        long f = direcciones().get(FUNCIONES[0]);
        leer(f, 16);
        int m = marca(0);
        long destino;
        int entrada = entradas[0];
        if (arm) {
            int i = b.getInt(m);
            if (i >>> 26 != 5) return 0;
            destino = f + m + ((long) (i << 6 >> 6) << 2);
            if ((b.getInt(0) & 0xffffffffL) != PACIASP) entrada += 4;
        } else {
            if (b.get(m) != (byte) 0xe9) return 0;
            destino = f + m + 5 + b.getInt(m + 1);
        }
        long d = destino - entrada;
        if (d <= 0 || !memoria.leer(d, b, 0, 16) || b.getLong(0) != MAGIA) return 0;
        if (b.getInt(VERSION) != 3) throw new IllegalArgumentException("Cerrá el juego y volvé a abrirlo");
        return d;
    }

    private void instalar() throws IOException {
        Map<String, Long> dirs = direcciones();
        long lugar = buscarLugar();
        String hex = arm ? Ganchos.ARM64 : Ganchos.X86_64;
        ByteBuffer g = Memoria.buffer(largo());
        for (int i = 0; i < largo(); i++) g.put(i, (byte) Integer.parseInt(hex.substring(2 * i, 2 * i + 2), 16));

        // Primero se arma todo; recién cuando los ganchos están completos se desvían las funciones.
        List<long[]> saltos = new ArrayList<>();
        Set<Long> vistas = new HashSet<>();
        sinDesviar.clear();
        // Las esperas van antes que la hora, para que nunca reciban un plazo que no saben traducir.
        for (int i = FUNCIONES.length - 1; i >= 0; i--) {
            Long f = dirs.get(FUNCIONES[i]);
            if (f == null || !vistas.add(f)) continue;
            leer(f, 32);
            int m = marca(0);
            boolean firmada = arm && (b.getInt(0) & 0xffffffffL) == PACIASP;
            if (i >= 2 && !puente(g, puentes[i], lugar + puentes[i], f, m, firmada)) {
                sinDesviar.add(FUNCIONES[i]);
                continue;
            }
            long desde = f + m, hasta = lugar + entradas[i] + (firmada || !arm ? 0 : 4);
            saltos.add(new long[]{desde, hasta});
        }
        escribir(lugar, g, largo());
        ByteBuffer s = Memoria.buffer(8);
        for (long[] x : saltos) {
            if (arm) {
                s.putInt(0, saltoArm(x[0], x[1]));
                escribir(x[0], s, 4);
            } else {
                s.put(0, (byte) 0xe9).putInt(1, (int) (x[1] - x[0] - 5));
                escribir(x[0], s, 5);
            }
        }
        base = lugar;
    }

    private static int saltoArm(long desde, long hasta) { return 0x14000000 | (int) (hasta - desde >> 2) & 0x3ffffff; }

    /** Copia lo que tapa el salto, para poder seguir con la función original. Falso si no se puede mover. */
    private boolean puente(ByteBuffer g, int pos, long dir, long f, int m, boolean firmada) {
        if (arm) {
            int i = b.getInt(m);
            boolean fijo = (i & 0x1f000000) == 0x10000000 || (i & 0x7c000000) == 0x14000000 || (i & 0x7c000000) == 0x34000000
                    || (i & 0xfe000000) == 0x54000000 || (i & 0x3b000000) == 0x18000000 || (i & 0xfe000000) == 0xd6000000;
            if (fijo) return false;
            g.putInt(pos, (int) (firmada ? PACIASP : NOP_BTI_C));
            g.putInt(pos + 4, i);
            g.putInt(pos + 8, saltoArm(dir + 8, f + m + 4));
            return true;
        }
        int n = 0;
        while (n < 5) {
            int l = largoX86(m + n);
            if (l == 0) return false;
            n += l;
        }
        for (int i = 0; i < n; i++) g.put(pos + i, b.get(m + i));
        g.put(pos + n, (byte) 0xe9);
        g.putInt(pos + n + 1, (int) (f + m + n - (dir + n + 5)));
        return true;
    }

    /** Largo de las instrucciones con que suele empezar una función; 0 si es otra. */
    private int largoX86(int p) {
        int i = p, rex = b.get(i) & 0xff;
        if (rex >= 0x40 && rex < 0x50) i++;
        int op = b.get(i) & 0xff, mod = b.get(i + 1) & 0xff;
        if (op >= 0x50 && op < 0x58) return i + 1 - p; // push
        if ((op == 0x89 || op == 0x8b || op == 0x31 || op == 0x85) && mod >= 0xc0) return i + 2 - p;
        if (op == 0x83 && mod >= 0xc0) return i + 3 - p;
        if (op == 0x81 && mod >= 0xc0) return i + 6 - p;
        if (op >= 0xb8 && op < 0xc0 && (rex & 0xf8) != 0x48) return i + 5 - p;
        return 0;
    }

    /**
     * El código de una biblioteca casi nunca llena su última página. Lo que sobra es ejecutable y nadie lo usa.
     * Tiene que estar cerca de libc, para llegar con un solo salto.
     */
    private long buscarLugar() throws IOException {
        long alcance = arm ? 120L << 20 : 2000L << 20;
        List<Mapa> l = mapas();
        l.removeIf(m -> !m.nombre.startsWith("/") || !m.nombre.contains(".so")
                || Math.max(Math.abs(m.hasta - libc.desde), Math.abs(m.hasta - libc.hasta)) > alcance);
        l.sort((x, y) -> Long.compare(Math.abs(x.desde - libc.desde), Math.abs(y.desde - libc.desde)));
        for (Mapa m : l) {
            long fin = -1, tope = m.hasta;
            try {
                Elf e = new Elf(archivo(m));
                fin = e.finDelCodigo(m.enArchivo);
                // Más allá del archivo no hay memoria, aunque figure en el mapa.
                tope = Math.min(tope, m.desde + (e.largo + 4095 & -4096L) - m.enArchivo);
            } catch (IOException | RuntimeException e) {
                continue;
            }
            if (fin < 0) continue;
            long desde = m.desde + fin - m.enArchivo + 15 & -16L;
            if (desde < m.desde || tope - desde < largo()) continue;
            if (memoria.leer(desde, b, 0, largo())) return desde;
        }
        throw new IllegalArgumentException("No se encontró lugar para el control de velocidad en este juego");
    }

    // ---- Utilidades

    private String archivo(Mapa m) {
        String r = "/proc/" + memoria.pid + "/root" + m.nombre;
        return Files.isReadable(Paths.get(r)) ? r : m.nombre;
    }

    /** Sólo los tramos con código que vienen de un archivo. */
    private List<Mapa> mapas() throws IOException {
        List<Mapa> r = new ArrayList<>();
        try (BufferedReader f = new BufferedReader(new FileReader("/proc/" + memoria.pid + "/maps"))) {
            for (String l; (l = f.readLine()) != null; ) {
                String[] p = l.split(" +", 6);
                if (p.length < 6 || !p[1].startsWith("r-xp") && !p[1].startsWith("--xp") || !p[5].startsWith("/")) continue;
                Mapa m = new Mapa();
                int g = p[0].indexOf('-');
                m.desde = Long.parseUnsignedLong(p[0].substring(0, g), 16);
                m.hasta = Long.parseUnsignedLong(p[0].substring(g + 1), 16);
                m.enArchivo = Long.parseLong(p[2], 16);
                m.nombre = p[5].trim();
                r.add(m);
            }
        }
        return r;
    }

    private void leer(long dir, int n) throws IOException {
        if (!memoria.leer(dir, b, 0, n)) throw new IOException("No se pudo leer el código del juego");
    }

    private void escribir(long dir, ByteBuffer d, int n) throws IOException {
        if (!memoria.escribir(dir, d, n)) throw new IOException("El sistema no deja modificar el código del juego");
    }

    static void dormir(int ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
