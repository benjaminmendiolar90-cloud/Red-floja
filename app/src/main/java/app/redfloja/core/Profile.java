package app.redfloja.core;

/** Condiciones de red a simular. Es inmutable: para cambiarlas se crea otro. */
public final class Profile {
    /** Milisegundos que se suman al ping (mitad de ida, mitad de vuelta). */
    public final int delayMs;
    /** Variación aleatoria máxima que se suma al ping. */
    public final int jitterMs;
    /** Porcentaje de paquetes perdidos en cada sentido (0 a 100). */
    public final int lossPct;
    /** Límites de velocidad en kbit/s. 0 = sin límite. */
    public final int upKbps, downKbps;
    /** Cada cuántos segundos hay un corte, y cuánto dura. 0 = sin cortes. */
    public final int outageEverySec, outageForSec;

    public static final Profile NONE = new Profile(0, 0, 0, 0, 0, 0, 0);

    public Profile(int delayMs, int jitterMs, int lossPct, int upKbps, int downKbps,
                   int outageEverySec, int outageForSec) {
        this.delayMs = clamp(delayMs, 0, 10000);
        this.jitterMs = clamp(jitterMs, 0, 10000);
        this.lossPct = clamp(lossPct, 0, 100);
        this.upKbps = Math.max(0, upKbps);
        this.downKbps = Math.max(0, downKbps);
        this.outageEverySec = Math.max(0, outageEverySec);
        this.outageForSec = Math.max(0, outageForSec);
    }

    private static int clamp(int v, int lo, int hi) {
        return Math.max(lo, Math.min(hi, v));
    }
}
