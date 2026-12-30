package app.lupa.core;

import java.io.BufferedReader;
import java.io.FileReader;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/** Un tramo de memoria que el proceso puede leer y escribir. */
final class Region {
    enum Clase { JAVA, NATIVA, DATOS, ANONIMA, PILA, COMPARTIDA, OTRA }

    final long desde, hasta;
    final Clase clase;
    final String nombre;

    private Region(long desde, long hasta, Clase clase, String nombre) {
        this.desde = desde;
        this.hasta = hasta;
        this.clase = clase;
        this.nombre = nombre;
    }

    static List<Region> de(int pid) throws IOException {
        List<Region> r = new ArrayList<>();
        try (BufferedReader f = new BufferedReader(new FileReader("/proc/" + pid + "/maps"))) {
            for (String l; (l = f.readLine()) != null; ) {
                String[] p = l.split(" +", 6);
                String nombre = p.length > 5 ? p[5].trim() : "";
                int guion = p[0].indexOf('-');
                long desde = Long.parseUnsignedLong(p[0].substring(0, guion), 16);
                long hasta = Long.parseUnsignedLong(p[0].substring(guion + 1), 16);
                // Leer la memoria de un dispositivo (la placa de video, por ejemplo) puede colgar la app.
                boolean dispositivo = nombre.startsWith("/dev/") && !nombre.startsWith("/dev/ashmem")
                        && !nombre.startsWith("/dev/zero");
                if (p[1].startsWith("rw") && desde >= 0 && hasta > desde && !dispositivo && !nombre.startsWith("[v")) {
                    r.add(new Region(desde, hasta, clasificar(nombre), nombre));
                }
            }
        }
        return r;
    }

    private static Clase clasificar(String n) {
        if (n.contains("dalvik-")) return Clase.JAVA;
        if (n.equals("[heap]") || n.contains("libc_malloc") || n.contains("scudo") || n.contains("GWP-ASan")
                || n.contains("jemalloc")) return Clase.NATIVA;
        if (n.startsWith("[stack") || n.contains("stack_and_tls")) return Clase.PILA;
        if (n.contains(".bss")) return Clase.DATOS;
        if (n.isEmpty() || n.startsWith("[anon:")) return Clase.ANONIMA;
        if (n.startsWith("/dev/ashmem") || n.startsWith("/memfd:") || n.startsWith("/dev/zero")) return Clase.COMPARTIDA;
        if (n.startsWith("/data/")) return Clase.DATOS;
        return Clase.OTRA;
    }
}
