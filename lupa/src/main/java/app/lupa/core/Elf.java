package app.lupa.core;

import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;

/** Lo justo para ubicar funciones en una biblioteca de 64 bits. */
final class Elf {
    static final int ARM64 = 183, X86_64 = 62;

    final boolean de64;
    final int maquina;
    final long largo;
    private final String ruta;
    private long[][] tramos = {}; // {en el archivo, dirección, largo en el archivo, permisos}

    Elf(String ruta) throws IOException {
        this.ruta = ruta;
        try (RandomAccessFile f = new RandomAccessFile(ruta, "r")) {
            largo = f.length();
            ByteBuffer c = leer(f, 0, 64);
            if (c.getInt(0) != 0x464C457F) throw new IOException("No es una biblioteca");
            de64 = c.get(4) == 2;
            maquina = c.getShort(18);
            if (!de64) return;
            int n = c.getShort(56);
            ByteBuffer p = leer(f, c.getLong(32), n * 56);
            tramos = new long[n][];
            int k = 0;
            for (int i = 0; i < n; i++) {
                int b = i * 56;
                if (p.getInt(b) == 1) {
                    tramos[k++] = new long[]{p.getLong(b + 8), p.getLong(b + 16), p.getLong(b + 32), p.getInt(b + 4)};
                }
            }
            tramos = java.util.Arrays.copyOf(tramos, k);
        }
    }

    private static ByteBuffer leer(RandomAccessFile f, long pos, int n) throws IOException {
        if (n < 0 || n > 1 << 25) throw new IOException("Biblioteca con un formato desconocido");
        byte[] b = new byte[n];
        f.seek(pos);
        f.readFully(b);
        return ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN);
    }

    /** Dónde termina, en el archivo, el código que incluye esa posición; -1 si no hay. */
    long finDelCodigo(long enArchivo) {
        for (long[] t : tramos) {
            if ((t[3] & 1) != 0 && (t[0] & -4096L) <= enArchivo && enArchivo < t[0] + t[2]) return t[0] + t[2];
        }
        return -1;
    }

    /** Posición en el archivo de cada función pedida que exista. */
    Map<String, Long> funciones(Set<String> nombres) throws IOException {
        Map<String, Long> r = new HashMap<>();
        try (RandomAccessFile f = new RandomAccessFile(ruta, "r")) {
            ByteBuffer c = leer(f, 0, 64);
            int n = c.getShort(60);
            ByteBuffer s = leer(f, c.getLong(40), n * 64);
            ByteBuffer versiones = null;
            for (int i = 0; i < n; i++) {
                if (s.getInt(i * 64 + 4) == 0x6fffffff) versiones = leer(f, s.getLong(i * 64 + 24), (int) s.getLong(i * 64 + 32));
            }
            for (int i = 0; i < n; i++) {
                if (s.getInt(i * 64 + 4) != 11) continue; // .dynsym
                ByteBuffer d = leer(f, s.getLong(i * 64 + 24), (int) s.getLong(i * 64 + 32));
                int t = s.getInt(i * 64 + 40) * 64;
                byte[] textos = leer(f, s.getLong(t + 24), (int) s.getLong(t + 32)).array();
                for (int k = 0; k + 24 <= d.capacity(); k += 24) {
                    long valor = d.getLong(k + 8);
                    if ((d.get(k + 4) & 15) != 2 || valor == 0) continue;
                    if (versiones != null && versiones.getShort(k / 24 * 2) < 0) continue; // versión vieja
                    int a = d.getInt(k), b = a;
                    while (textos[b] != 0) b++;
                    String nombre = new String(textos, a, b - a, StandardCharsets.ISO_8859_1);
                    if (!nombres.contains(nombre)) continue;
                    for (long[] x : tramos) if (valor >= x[1] && valor < x[1] + x[2]) r.put(nombre, valor - x[1] + x[0]);
                }
            }
        }
        return r;
    }
}
