package app.lupa.core;

import java.io.Closeable;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.channels.FileChannel;

/**
 * La memoria de otro proceso, a través de /proc/PID/mem.
 * El archivo queda atado a ese proceso: si se cierra y otro reutiliza el número, no se toca al nuevo.
 */
final class Memoria implements Closeable {
    static final int PAGINA = 4096;

    final int pid;
    private final RandomAccessFile archivo;
    private final FileChannel canal;

    Memoria(int pid) throws IOException {
        this.pid = pid;
        archivo = new RandomAccessFile("/proc/" + pid + "/mem", "rw");
        canal = archivo.getChannel();
    }

    static ByteBuffer buffer(int n) {
        return ByteBuffer.allocateDirect(n).order(ByteOrder.LITTLE_ENDIAN);
    }

    /** Lee n bytes o nada. */
    boolean leer(long dir, ByteBuffer b, int pos, int n) {
        ByteBuffer d = b.duplicate();
        d.limit(pos + n).position(pos);
        try {
            while (d.hasRemaining()) {
                if (canal.read(d, dir + d.position() - pos) <= 0) return false;
            }
            return true;
        } catch (IOException | IllegalArgumentException e) {
            return false;
        }
    }

    /** Lee lo que se pueda y marca las páginas que fallaron. Devuelve false si no se leyó ninguna. */
    boolean leerPaginas(long dir, ByteBuffer b, int n, boolean[] fallo) {
        java.util.Arrays.fill(fallo, false);
        if (leer(dir, b, 0, n)) return true;
        boolean alguna = false;
        for (int p = 0; p < n; p += PAGINA) {
            boolean bien = leer(dir + p, b, p, Math.min(PAGINA, n - p));
            fallo[p / PAGINA] = !bien;
            alguna |= bien;
        }
        return alguna;
    }

    boolean escribir(long dir, ByteBuffer b, int n) {
        ByteBuffer d = b.duplicate();
        d.limit(n).position(0);
        try {
            return canal.write(d, dir) == n;
        } catch (IOException | IllegalArgumentException e) {
            return false;
        }
    }

    @Override public void close() throws IOException { archivo.close(); }
}
