package app.redfloja.core;

/** Lectura y armado de paquetes IPv4 / TCP / UDP. */
final class Ip {
    static final int TCP = 6, UDP = 17;
    static final int FIN = 1, SYN = 2, RST = 4, PSH = 8, ACK = 16;

    private static int ident;

    private Ip() {}

    static int u8(byte[] b, int i) { return b[i] & 0xff; }
    static int u16(byte[] b, int i) { return (b[i] & 0xff) << 8 | (b[i + 1] & 0xff); }
    static int i32(byte[] b, int i) { return u16(b, i) << 16 | u16(b, i + 2); }

    static void put16(byte[] b, int i, int v) { b[i] = (byte) (v >> 8); b[i + 1] = (byte) v; }
    static void put32(byte[] b, int i, int v) { put16(b, i, v >>> 16); put16(b, i + 2, v); }

    static String text(int ip) {
        return (ip >>> 24) + "." + (ip >> 16 & 255) + "." + (ip >> 8 & 255) + "." + (ip & 255);
    }

    static byte[] bytes(int ip) {
        byte[] b = new byte[4];
        put32(b, 0, ip);
        return b;
    }

    /** IPv4 entero, sin fragmentar y con largo coherente. */
    static boolean valid(byte[] p) {
        if (p.length < 20 || u8(p, 0) >> 4 != 4) return false;
        int ihl = (u8(p, 0) & 15) * 4;
        int total = u16(p, 2);
        if (ihl < 20 || total < ihl || total > p.length) return false;
        if ((u16(p, 6) & 0x3fff) != 0) return false; // fragmentos
        int proto = u8(p, 9);
        if (proto == TCP) {
            if (total < ihl + 20) return false;
            int off = (u8(p, ihl + 12) >> 4) * 4;
            return off >= 20 && ihl + off <= total;
        }
        if (proto == UDP) {
            if (total < ihl + 8) return false;
            int len = u16(p, ihl + 4);
            return len >= 8 && ihl + len <= total;
        }
        return false;
    }

    private static long sum(byte[] b, int from, int to, long s) {
        int i = from;
        for (; i + 1 < to; i += 2) s += u16(b, i);
        if (i < to) s += u8(b, i) << 8;
        return s;
    }

    private static int fold(long s) {
        while (s >> 16 != 0) s = (s & 0xffff) + (s >> 16);
        return (int) (~s & 0xffff);
    }

    private static void finish(byte[] p, int proto, int src, int dst, int csumAt) {
        p[0] = 0x45;
        put16(p, 2, p.length);
        put16(p, 4, ident++);
        put16(p, 6, 0x4000);
        p[8] = 64;
        p[9] = (byte) proto;
        put32(p, 12, src);
        put32(p, 16, dst);
        put16(p, 10, fold(sum(p, 0, 20, 0)));
        long s = sum(p, 12, 20, 0) + proto + (p.length - 20);
        int c = fold(sum(p, 20, p.length, s));
        if (c == 0 && proto == UDP) c = 0xffff;
        put16(p, csumAt, c);
    }

    static byte[] udp(int src, int sport, int dst, int dport, byte[] data, int len) {
        byte[] p = new byte[28 + len];
        put16(p, 20, sport);
        put16(p, 22, dport);
        put16(p, 24, 8 + len);
        System.arraycopy(data, 0, p, 28, len);
        finish(p, UDP, src, dst, 26);
        return p;
    }

    /** Segmento TCP vacío con lugar para len bytes de datos a partir de 40 + options.length. */
    static byte[] tcp(int src, int sport, int dst, int dport, int seq, int ack, int flags,
                      int window, byte[] options, Ring data, int dataOff, int len) {
        int h = 40 + options.length;
        byte[] p = new byte[h + len];
        put16(p, 20, sport);
        put16(p, 22, dport);
        put32(p, 24, seq);
        put32(p, 28, ack);
        p[32] = (byte) ((20 + options.length) / 4 << 4);
        p[33] = (byte) flags;
        put16(p, 34, window);
        System.arraycopy(options, 0, p, 40, options.length);
        if (len > 0) data.copy(dataOff, p, h, len);
        finish(p, TCP, src, dst, 36);
        return p;
    }
}
