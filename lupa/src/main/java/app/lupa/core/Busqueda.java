package app.lupa.core;

import java.io.Closeable;
import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.util.ArrayList;
import java.util.List;

/**
 * El resultado de una búsqueda. La memoria se divide en bloques; de cada bloque con resultados se guarda
 * una copia en un archivo temporal y un bit por valor. Así no hay límite de resultados: en RAM quedan sólo
 * los bits y en disco, como mucho, lo que ocupa la memoria revisada.
 */
final class Busqueda implements Closeable {
    static final int BLOQUE = 16384;
    private static final int TRAMO = 1 << 20;

    interface Avance {
        /** Tira {@link Cancelada} si hay que parar. */
        void van(long hechos, long total);
    }

    static final class Cancelada extends RuntimeException {
        Cancelada() { super("Cancelada"); }
    }

    interface Visita {
        /** Devuelve false para terminar. */
        boolean valor(long dir, long guardado);
    }

    private static final class Bloque {
        long dir, enArchivo;
        int largo, cuantos;
        long[] bits; // null = todos

        boolean tiene(int i) { return bits == null || (bits[i >> 6] >>> i & 1) != 0; }
    }

    final Tipo tipo;
    long total;
    private final List<Bloque> bloques = new ArrayList<>();
    private final RandomAccessFile archivo;
    private final FileChannel canal;
    private long escrito;

    private Busqueda(Tipo tipo, File carpeta) throws IOException {
        this.tipo = tipo;
        File f = File.createTempFile("lupa", ".tmp", carpeta);
        try {
            archivo = new RandomAccessFile(f, "rw");
        } finally {
            f.delete(); // Sigue existiendo mientras esté abierto y se borra solo al cerrarlo.
        }
        canal = archivo.getChannel();
    }

    /** Con c == null guarda todo, para buscar un valor que todavía no se conoce. */
    static Busqueda nueva(Memoria m, List<Region> regiones, Tipo tipo, Condicion c, File carpeta, Avance avance)
            throws IOException {
        long todo = 0, van = 0;
        for (Region r : regiones) todo += r.hasta - r.desde;
        Busqueda b = new Busqueda(tipo, carpeta);
        boolean bien = false;
        try {
            // Un grupo puede empezar en un tramo y terminar en el siguiente: se lee un bloque de más.
            ByteBuffer buf = Memoria.buffer(TRAMO + BLOQUE);
            boolean[] fallo = new boolean[(TRAMO + BLOQUE) / Memoria.PAGINA];
            int porBloque = BLOQUE / tipo.bytes;
            for (Region r : regiones) {
                long[] deAntes = null;
                for (long dir = r.desde; dir < r.hasta; dir += TRAMO) {
                    avance.van(van, todo);
                    int n = (int) Math.min(TRAMO, r.hasta - dir);
                    van += n;
                    boolean grupo = c != null && c.grupo != null;
                    int leidos = grupo ? (int) Math.min(TRAMO + BLOQUE, r.hasta - dir) : n;
                    if (!m.leerPaginas(dir, buf, leidos, fallo)) {
                        deAntes = null;
                        continue;
                    }
                    long[] bits = new long[(leidos / tipo.bytes + 63) / 64];
                    if (grupo) {
                        if (deAntes != null) System.arraycopy(deAntes, 0, bits, 0, Math.min(deAntes.length, bits.length));
                        agrupar(buf, n, leidos, tipo, c, bits, fallo);
                        deAntes = leidos > n ? java.util.Arrays.copyOfRange(bits, TRAMO / tipo.bytes / 64, bits.length) : null;
                    } else {
                        for (int i = 0, p = 0; p + tipo.bytes <= n; i++, p += tipo.bytes) {
                            if (fallo[p / Memoria.PAGINA]) continue;
                            if (c == null || c.cumple(tipo.crudo(buf, p), 0)) bits[i >> 6] |= 1L << i;
                        }
                    }
                    for (int p = 0; p < n; p += BLOQUE) {
                        int largo = Math.min(BLOQUE, n - p);
                        int primera = p / tipo.bytes / 64;
                        int hasta = Math.min(primera + porBloque / 64, bits.length);
                        b.agregar(dir + p, buf, p, largo, java.util.Arrays.copyOfRange(bits, primera, hasta));
                    }
                }
            }
            bien = true;
            return b;
        } finally {
            if (!bien) b.close();
        }
    }

    /** Marca los valores de cada grupo que empieza en los primeros n bytes. */
    private static void agrupar(ByteBuffer buf, int n, int leidos, Tipo tipo, Condicion c, long[] bits, boolean[] fallo) {
        int cuantos = c.grupo.size();
        int[] lugar = new int[cuantos];
        for (int inicio = 0; inicio < n; inicio += tipo.bytes) {
            if (inicio + tipo.bytes > leidos || fallo[inicio / Memoria.PAGINA]) continue;
            if (!c.cumple(tipo.crudo(buf, inicio), 0)) continue;
            java.util.Arrays.fill(lugar, -1);
            int faltan = cuantos;
            int fin = Math.min(leidos, inicio + c.ventana);
            for (int p = inicio; faltan > 0 && p + tipo.bytes <= fin; p += tipo.bytes) {
                if (fallo[p / Memoria.PAGINA]) continue;
                long v = tipo.crudo(buf, p);
                for (int k = 0; k < cuantos; k++) {
                    if (lugar[k] < 0 && c.grupo.get(k).cumple(v, 0)) {
                        lugar[k] = p / tipo.bytes;
                        faltan--;
                        break;
                    }
                }
            }
            if (faltan == 0) for (int i : lugar) bits[i >> 6] |= 1L << i;
        }
    }

    /** Deja sólo los que cumplen, comparando la memoria de ahora con la guardada. No modifica a ésta. */
    Busqueda refinar(Memoria m, Condicion c, File carpeta, Avance avance) throws IOException {
        Busqueda b = new Busqueda(tipo, carpeta);
        boolean bien = false;
        try {
            ByteBuffer ahora = Memoria.buffer(BLOQUE), antes = Memoria.buffer(BLOQUE);
            boolean[] fallo = new boolean[BLOQUE / Memoria.PAGINA];
            int van = 0;
            for (Bloque q : bloques) {
                if ((van++ & 63) == 0) avance.van(van, bloques.size());
                if (!m.leerPaginas(q.dir, ahora, q.largo, fallo)) continue;
                cargar(q, antes);
                int n = q.largo / tipo.bytes;
                long[] bits = new long[(n + 63) / 64];
                for (int i = 0, p = 0; i < n; i++, p += tipo.bytes) {
                    if (q.tiene(i) && !fallo[p / Memoria.PAGINA]
                            && c.cumple(tipo.crudo(ahora, p), tipo.crudo(antes, p))) bits[i >> 6] |= 1L << i;
                }
                b.agregar(q.dir, ahora, 0, q.largo, bits);
            }
            bien = true;
            return b;
        } finally {
            if (!bien) b.close();
        }
    }

    private void agregar(long dir, ByteBuffer buf, int pos, int largo, long[] bits) throws IOException {
        int n = 0;
        for (long w : bits) n += Long.bitCount(w);
        if (n == 0) return;
        Bloque q = new Bloque();
        q.dir = dir;
        q.largo = largo;
        q.cuantos = n;
        q.bits = n == largo / tipo.bytes ? null : bits;
        q.enArchivo = escrito;
        ByteBuffer d = buf.duplicate();
        d.limit(pos + largo).position(pos);
        while (d.hasRemaining()) escrito += canal.write(d, escrito);
        bloques.add(q);
        total += n;
    }

    private void cargar(Bloque q, ByteBuffer b) throws IOException {
        b.clear().limit(q.largo);
        while (b.hasRemaining()) {
            if (canal.read(b, q.enArchivo + b.position()) < 0) throw new IOException("Archivo temporal incompleto");
        }
        b.clear();
    }

    void recorrer(long saltear, Visita v) throws IOException {
        ByteBuffer b = Memoria.buffer(BLOQUE);
        for (Bloque q : bloques) {
            if (saltear >= q.cuantos) {
                saltear -= q.cuantos;
                continue;
            }
            cargar(q, b);
            for (int i = 0, n = q.largo / tipo.bytes; i < n; i++) {
                if (!q.tiene(i) || saltear-- > 0) continue;
                if (!v.valor(q.dir + (long) i * tipo.bytes, tipo.crudo(b, i * tipo.bytes))) return;
            }
            saltear = 0;
        }
    }

    @Override public void close() throws IOException { archivo.close(); }
}
