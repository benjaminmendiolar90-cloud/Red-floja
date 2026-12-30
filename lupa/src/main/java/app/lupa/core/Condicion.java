package app.lupa.core;

import java.util.ArrayList;
import java.util.List;

/** Lo que tiene que cumplir un valor para seguir en la lista. */
final class Condicion {
    enum Op { ENTRE, DISTINTO, CAMBIO, SIGUE, SUBIO, BAJO, SUBIO_POR, BAJO_POR }

    static final int VENTANA = 512, VENTANA_MAX = Busqueda.BLOQUE;

    final Op op;
    private final Tipo tipo;
    private final boolean decimal;
    private long desde, hasta;
    private double dDesde, dHasta;

    /** Si no es null, es una búsqueda en grupo: varios valores a menos de {@link #ventana} bytes. */
    List<Condicion> grupo;
    int ventana;

    private Condicion(Op op, Tipo tipo) {
        this.op = op;
        this.tipo = tipo;
        decimal = tipo.decimal();
    }

    /** "100", "!100", "90~110" o "100;200;300:512". */
    static Condicion deTexto(Tipo tipo, String texto) {
        String t = texto.trim();
        if (t.isEmpty()) throw new IllegalArgumentException("Falta el valor");
        if (t.indexOf(';') < 0) return simple(tipo, t);

        Condicion c = new Condicion(Op.ENTRE, tipo);
        c.ventana = VENTANA;
        int dos = t.indexOf(':');
        if (dos >= 0) {
            try {
                c.ventana = Integer.parseInt(t.substring(dos + 1).trim());
            } catch (NumberFormatException e) {
                throw new IllegalArgumentException("Distancia inválida: " + t.substring(dos + 1));
            }
            t = t.substring(0, dos);
        }
        c.grupo = new ArrayList<>();
        for (String parte : t.split(";")) if (!parte.trim().isEmpty()) c.grupo.add(exacta(tipo, parte));
        if (c.grupo.size() < 2 || c.grupo.size() > 32) {
            throw new IllegalArgumentException("Un grupo lleva entre 2 y 32 valores");
        }
        if (c.ventana < tipo.bytes * c.grupo.size() || c.ventana > VENTANA_MAX) {
            throw new IllegalArgumentException("La distancia va de " + tipo.bytes * c.grupo.size() + " a " + VENTANA_MAX);
        }
        return c;
    }

    private static Condicion simple(Tipo tipo, String t) {
        int sep = t.indexOf('~');
        if (sep >= 0) {
            Condicion c = new Condicion(Op.ENTRE, tipo);
            c.rango(tipo.leer(t.substring(0, sep)), tipo.leer(t.substring(sep + 1)));
            return c;
        }
        if (t.startsWith("!")) {
            Condicion c = new Condicion(Op.DISTINTO, tipo);
            c.rango(tipo.leer(t.substring(1)), tipo.leer(t.substring(1)));
            return c;
        }
        return exacta(tipo, t);
    }

    private static Condicion exacta(Tipo tipo, String t) {
        Condicion c = new Condicion(Op.ENTRE, tipo);
        c.rango(tipo.leer(t), tipo.leer(t));
        return c;
    }

    static Condicion relativa(Tipo tipo, Op op, String cuanto) {
        Condicion c = new Condicion(op, tipo);
        if (op == Op.SUBIO_POR || op == Op.BAJO_POR) {
            long v = tipo.leer(cuanto);
            c.rango(v, v);
        }
        return c;
    }

    private void rango(long a, long b) {
        desde = a;
        hasta = b;
        if (decimal) {
            dDesde = tipo.real(a);
            dHasta = tipo.real(b);
        }
        if (decimal ? !(dDesde <= dHasta) : a > b) {
            throw new IllegalArgumentException("El rango va de menor a mayor");
        }
    }

    boolean cumple(long ahora, long antes) {
        if (grupo != null) {
            for (Condicion c : grupo) if (c.cumple(ahora, antes)) return true;
            return false;
        }
        if (op == Op.CAMBIO) return ahora != antes;
        if (op == Op.SIGUE) return ahora == antes;
        if (decimal) {
            double a = tipo.real(ahora);
            switch (op) {
                case ENTRE: return a >= dDesde && a <= dHasta;
                case DISTINTO: return a != dDesde;
                case SUBIO: return a > tipo.real(antes);
                case BAJO: return a < tipo.real(antes);
                default:
                    // Una resta de decimales casi nunca da exacta: se acepta el redondeo del tipo.
                    double b = tipo.real(antes), d = op == Op.SUBIO_POR ? a - b : b - a;
                    double error = (Math.abs(a) + Math.abs(b)) * (tipo == Tipo.FLOAT ? 1.2e-7 : 2.3e-16);
                    return ahora != antes && Math.abs(d - dDesde) <= error;
            }
        }
        switch (op) {
            case ENTRE: return ahora >= desde && ahora <= hasta;
            case DISTINTO: return ahora != desde;
            case SUBIO: return ahora > antes;
            case BAJO: return ahora < antes;
            case SUBIO_POR: return ahora - antes == desde;
            default: return antes - ahora == desde;
        }
    }
}
