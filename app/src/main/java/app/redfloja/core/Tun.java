package app.redfloja.core;

import java.io.IOException;

/** La interfaz por donde el sistema entrega los paquetes de las apps elegidas. */
public interface Tun {
    /** Devuelve los bytes leídos, 0 si por ahora no hay nada, o -1 si se cerró. */
    int read(byte[] buffer) throws IOException;

    void write(byte[] packet) throws IOException;
}
