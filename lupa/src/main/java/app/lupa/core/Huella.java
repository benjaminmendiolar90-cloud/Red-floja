package app.lupa.core;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.function.BiConsumer;

/**
 * Para volver a encontrar un valor cuando el juego se abre otra vez: se anotan los datos que lo rodean y después se
 * buscan. Las direcciones cambian en cada arranque, así que no se comparan los punteros (ni los ceros, que están
 * en todos lados). Si hay dos lugares que coinciden, no se elige ninguno.
 *
 * Formato: CLASE|posición en su zona|bytes antes|bytes en hexadecimal|1 o 0 por cada 4 bytes|nombre de la zona
 */
final class Huella {
    private static final int LADO = 64, MINIMO = 6, BLOQUE = 1 << 20;

    /** "" si alrededor no hay suficientes datos para reconocer el lugar. */
    static String crear(Memoria m, long dir, int largo) throws IOException {
        for (Region r : Region.de(m.pid)) {
            if (dir < r.desde || dir + largo > r.hasta) continue;
            long desde = Math.max(r.desde, (dir - LADO) & ~7L), hasta = Math.min(r.hasta, (dir + largo + LADO + 7) & ~7L);
            int n = (int) (hasta - desde);
            ByteBuffer b = Memoria.buffer(n);
            if (!m.leer(desde, b, 0, n)) return "";
            StringBuilder hex = new StringBuilder(), usar = new StringBuilder();
            int utiles = 0;
            for (int i = 0; i + 4 <= n; i += 4) {
                int v = b.getInt(i);
                hex.append(String.format("%08x", v));
                long par = b.getLong(i & ~7) & 0x00FFFFFFFFFFFFFFL;
                boolean puntero = (par >>> 32) >= 0x40 && (par >>> 48) == 0;
                boolean propio = desde + i + 4 > dir && desde + i < dir + largo;
                boolean sirve = v != 0 && !puntero && !propio;
                if (sirve) utiles++;
                usar.append(sirve ? '1' : '0');
            }
            if (utiles < MINIMO) return "";
            return r.clase + "|" + (dir - r.desde) + "|" + (dir - desde) + "|" + hex + "|" + usar + "|" + r.nombre;
        }
        return "";
    }

    /** La dirección actual, o -1 si no aparece o si hay más de una posible. */
    static long ubicar(Memoria m, String huella, BiConsumer<Long, Long> avance) throws IOException {
        String[] p = huella.split("\\|", 6);
        if (p.length != 6) throw new IllegalArgumentException("El perfil está dañado");
        Region.Clase clase = Region.Clase.valueOf(p[0]);
        long posicion = Long.parseLong(p[1]);
        int antes = Integer.parseInt(p[2]);
        int[] v = new int[p[4].length()];
        boolean[] usar = new boolean[v.length];
        int utiles = 0;
        for (int i = 0; i < v.length; i++) {
            v[i] = (int) Long.parseLong(p[3].substring(8 * i, 8 * i + 8), 16);
            usar[i] = p[4].charAt(i) == '1';
            if (usar[i]) utiles++;
        }
        if (utiles < MINIMO) throw new IllegalArgumentException("El perfil está dañado");

        List<Region> regiones = Region.de(m.pid);
        ByteBuffer chico = Memoria.buffer(4 * v.length);
        // En los datos de una biblioteca la posición suele ser fija.
        if (clase == Region.Clase.DATOS) {
            for (Region r : regiones) {
                long d = r.desde + posicion;
                if (r.clase == clase && r.nombre.equals(p[5]) && d - antes >= r.desde && d < r.hasta
                        && coincide(m, d - antes, chico, v, usar, utiles)) return d;
            }
        }

        // Tres palabras de referencia: alcanza con que una no haya cambiado.
        int[] ancla = new int[3];
        for (int i = 0, k = 0; i < v.length; i++) {
            if (!usar[i]) continue;
            if (k == 0) ancla[0] = i;
            if (k == utiles / 2) ancla[1] = i;
            if (k == utiles - 1) ancla[2] = i;
            k++;
        }
        long total = 0, hechos = 0;
        for (Region r : regiones) if (r.clase == clase) total += r.hasta - r.desde;
        Set<Long> hallados = new LinkedHashSet<>();
        ByteBuffer b = Memoria.buffer(BLOQUE);
        boolean[] fallo = new boolean[BLOQUE / Memoria.PAGINA];
        for (Region r : regiones) {
            if (r.clase != clase) continue;
            for (long d = r.desde; d < r.hasta; d += BLOQUE) {
                int n = (int) Math.min(BLOQUE, r.hasta - d);
                avance.accept(hechos, total);
                hechos += n;
                if (!m.leerPaginas(d, b, n, fallo)) continue;
                for (int i = 0; i + 4 <= n; i += 4) {
                    if (fallo[i / Memoria.PAGINA]) continue;
                    int x = b.getInt(i);
                    for (int a : ancla) {
                        if (x != v[a]) continue;
                        long inicio = d + i - 4L * a;
                        if (inicio >= r.desde && inicio + antes < r.hasta && coincide(m, inicio, chico, v, usar, utiles)) {
                            hallados.add(inicio + antes);
                            if (hallados.size() > 1) return -1;
                        }
                    }
                }
            }
        }
        return hallados.isEmpty() ? -1 : hallados.iterator().next();
    }

    /** Se tolera que cambie hasta un 15 % de los datos de alrededor. */
    private static boolean coincide(Memoria m, long inicio, ByteBuffer b, int[] v, boolean[] usar, int utiles) {
        if (!m.leer(inicio, b, 0, 4 * v.length)) return false;
        int bien = 0;
        for (int i = 0; i < v.length; i++) if (usar[i] && b.getInt(4 * i) == v[i]) bien++;
        return bien * 100 >= utiles * 85;
    }
}
