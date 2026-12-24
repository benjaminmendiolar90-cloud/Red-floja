package app.redfloja.core;

/** Cola circular de bytes que crece hasta un máximo. */
final class Ring {
    private final int max;
    private byte[] b = new byte[4096];
    private int head, size;

    Ring(int max) { this.max = max; }

    int size() { return size; }
    int free() { return max - size; }

    void add(byte[] src, int off, int len) {
        if (size + len > b.length) grow(size + len);
        int tail = (head + size) % b.length;
        int n = Math.min(len, b.length - tail);
        System.arraycopy(src, off, b, tail, n);
        System.arraycopy(src, off + n, b, 0, len - n);
        size += len;
    }

    private void grow(int need) {
        int cap = b.length;
        while (cap < need) cap *= 2;
        byte[] nb = new byte[cap];
        copy(0, nb, 0, size);
        b = nb;
        head = 0;
    }

    void copy(int off, byte[] dst, int dstOff, int len) {
        int from = (head + off) % b.length;
        int n = Math.min(len, b.length - from);
        System.arraycopy(b, from, dst, dstOff, n);
        System.arraycopy(b, 0, dst, dstOff + n, len - n);
    }

    void drop(int n) {
        head = (head + n) % b.length;
        size -= n;
        if (size == 0) {
            head = 0;
            if (b.length > 65536) b = new byte[4096];
        }
    }
}
