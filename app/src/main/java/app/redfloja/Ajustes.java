package app.redfloja;

import android.content.Context;
import android.content.SharedPreferences;

import java.util.HashSet;
import java.util.Set;

import app.redfloja.core.Profile;

/** Lo que el usuario eligió. Se guarda sólo en este teléfono. */
final class Ajustes {
    static final int CICLO_CORTES = 20;
    static final int[] VELOCIDADES = {0, 50, 100, 250, 500, 750, 1000, 2000, 5000, 10000, 20000, 50000};

    // Índices de los valores
    static final int RETRASO = 0, VARIACION = 1, PERDIDA = 2, BAJADA = 3, SUBIDA = 4, CORTES = 5;
    private static final String[] CLAVES = {"retraso", "variacion", "perdida", "bajada", "subida", "cortes"};

    static final String[] PERFILES = {
            "Personalizado", "3G lento", "Wi-Fi congestionado", "Enlace satelital",
            "Ping alto", "Subida limitada", "Cortes intermitentes", "Sin conexión"};
    /** retraso ms, variación ms, pérdida %, bajada y subida kbit/s, segundos de corte cada 20 s */
    static final int[][] VALORES = {
            null,
            {300, 100, 2, 750, 250, 0},
            {80, 150, 4, 5000, 2000, 0},
            {600, 40, 1, 20000, 2000, 0},
            {250, 30, 0, 0, 0, 0},
            {20, 0, 0, 0, 100, 0},
            {40, 20, 0, 0, 0, 4},
            {0, 0, 100, 0, 0, 0}};

    private final SharedPreferences prefs;

    Ajustes(Context c) { prefs = c.getSharedPreferences("ajustes", Context.MODE_PRIVATE); }

    int[] valores() {
        int[] v = new int[CLAVES.length];
        for (int i = 0; i < v.length; i++) v[i] = prefs.getInt(CLAVES[i], VALORES[1][i]);
        return v;
    }

    void guardar(int[] v) {
        SharedPreferences.Editor e = prefs.edit();
        for (int i = 0; i < v.length; i++) e.putInt(CLAVES[i], v[i]);
        e.apply();
    }

    Set<String> apps() { return new HashSet<>(prefs.getStringSet("apps", new HashSet<>())); }

    void guardarApps(Set<String> apps) { prefs.edit().putStringSet("apps", new HashSet<>(apps)).apply(); }

    boolean flotante() { return prefs.getBoolean("flotante", false); }
    void guardarFlotante(boolean si) { prefs.edit().putBoolean("flotante", si).apply(); }
    int flotanteX(int inicial) { return prefs.getInt("flotante_x", inicial); }
    int flotanteY(int inicial) { return prefs.getInt("flotante_y", inicial); }
    void guardarFlotante(int x, int y) { prefs.edit().putInt("flotante_x", x).putInt("flotante_y", y).apply(); }

    static Profile perfil(int[] v) {
        return new Profile(v[RETRASO], v[VARIACION], v[PERDIDA], v[SUBIDA], v[BAJADA],
                v[CORTES] > 0 ? CICLO_CORTES : 0, v[CORTES]);
    }
}
