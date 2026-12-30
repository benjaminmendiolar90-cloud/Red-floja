package app.lupa.core;

import java.nio.ByteBuffer;

/** Cómo se interpretan los bytes de un valor. Los enteros llevan signo. */
public enum Tipo {
    BYTE(1), WORD(2), DWORD(4), QWORD(8), FLOAT(4), DOUBLE(8);

    public final int bytes;

    Tipo(int bytes) { this.bytes = bytes; }

    boolean decimal() { return this == FLOAT || this == DOUBLE; }

    /** Bits tal como están en memoria, extendidos con signo. */
    long crudo(ByteBuffer b, int pos) {
        switch (bytes) {
            case 1: return b.get(pos);
            case 2: return b.getShort(pos);
            case 4: return b.getInt(pos);
            default: return b.getLong(pos);
        }
    }

    double real(long crudo) {
        return this == FLOAT ? Float.intBitsToFloat((int) crudo) : Double.longBitsToDouble(crudo);
    }

    void poner(ByteBuffer b, int pos, long crudo) {
        switch (bytes) {
            case 1: b.put(pos, (byte) crudo); break;
            case 2: b.putShort(pos, (short) crudo); break;
            case 4: b.putInt(pos, (int) crudo); break;
            default: b.putLong(pos, crudo);
        }
    }

    String texto(long crudo) {
        if (this == FLOAT) return Float.toString(Float.intBitsToFloat((int) crudo));
        if (this == DOUBLE) return Double.toString(Double.longBitsToDouble(crudo));
        return Long.toString(crudo);
    }

    /** Acepta decimal, hexadecimal con 0x y, en los enteros, también la forma sin signo. */
    long leer(String texto) {
        String t = texto.trim().replace(',', '.');
        try {
            if (this == FLOAT) return Float.floatToRawIntBits(Float.parseFloat(t));
            if (this == DOUBLE) return Double.doubleToRawLongBits(Double.parseDouble(t));
            boolean negativo = t.startsWith("-");
            String s = negativo ? t.substring(1) : t;
            int base = 10;
            if (s.startsWith("0x") || s.startsWith("0X")) {
                base = 16;
                s = s.substring(2);
            }
            if (s.startsWith("-") || s.startsWith("+")) throw new NumberFormatException();
            java.math.BigInteger v = new java.math.BigInteger(s, base);
            if (negativo) v = v.negate();
            int bits = bytes * 8;
            if (v.signum() < 0 ? v.bitLength() >= bits : v.bitLength() > bits) {
                throw new IllegalArgumentException(texto.trim() + " no entra en " + this);
            }
            long l = v.longValue();
            return bits == 64 ? l : l << (64 - bits) >> (64 - bits);
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("No es un número válido: " + texto.trim());
        }
    }
}
