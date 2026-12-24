package app.redfloja;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.net.Uri;
import android.net.VpnService;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.Spinner;
import android.widget.Switch;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

import app.redfloja.core.Engine;

public final class MainActivity extends Activity {
    private static final int PEDIR_VPN = 1, PEDIR_AVISOS = 2;
    private static final String[] NOMBRES = {
            "Retraso agregado al ping", "Variación del retraso", "Paquetes perdidos en cada sentido",
            "Velocidad de bajada", "Velocidad de subida", "Corte de red cada " + Ajustes.CICLO_CORTES + " s"};
    /** Tope y paso de cada barra. */
    private static final int[] TOPES = {2000, 1000, 100, Ajustes.VELOCIDADES.length - 1,
            Ajustes.VELOCIDADES.length - 1, Ajustes.CICLO_CORTES};
    private static final int[] PASOS = {10, 10, 1, 1, 1, 1};

    private final Handler reloj = new Handler(Looper.getMainLooper());
    private final Runnable latido = new Runnable() {
        @Override public void run() {
            refrescar();
            reloj.postDelayed(this, 1000);
        }
    };

    private Ajustes ajustes;
    private int[] valores;
    private LinearLayout columna;
    private Spinner perfiles;
    private final SeekBar[] barras = new SeekBar[NOMBRES.length];
    private final TextView[] rotulos = new TextView[NOMBRES.length];
    private TextView estado, datos;
    private Button apps, empezar, pausar;
    private Switch flotante;

    @Override protected void onCreate(Bundle guardado) {
        super.onCreate(guardado);
        ajustes = new Ajustes(this);
        valores = ajustes.valores();

        columna = new LinearLayout(this);
        columna.setOrientation(LinearLayout.VERTICAL);
        int m = dp(20);
        columna.setPadding(m, m, m, m);
        ScrollView scroll = new ScrollView(this);
        scroll.addView(columna);
        setContentView(scroll);

        estado = texto(20);
        apps = boton("", v -> elegirApps());
        empezar = boton("", v -> {
            if (RedService.motor != null) RedService.mandar(this, RedService.DETENER);
            else pedirPermisos();
        });
        pausar = boton("", v -> RedService.mandar(this,
                RedService.pausado ? RedService.REANUDAR : RedService.PAUSAR));

        flotante = new Switch(this);
        flotante.setText("Botón flotante para prender y apagar");
        flotante.setTextSize(16);
        flotante.setMinHeight(dp(52));
        flotante.setOnClickListener(v -> cambiarFlotante(flotante.isChecked()));
        columna.addView(flotante);

        texto(16).setText("Tipo de conexión");
        perfiles = new Spinner(this);
        ArrayAdapter<String> lista = new ArrayAdapter<>(this, android.R.layout.simple_spinner_item, Ajustes.PERFILES);
        lista.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        perfiles.setAdapter(lista);
        perfiles.setMinimumHeight(dp(48));
        columna.addView(perfiles);

        for (int i = 0; i < NOMBRES.length; i++) agregarBarra(i);

        datos = texto(14);
        boton("Ver a dónde se conectaron las apps", v -> verDestinos());

        mostrarValores();
        perfiles.setSelection(perfilActual());
        perfiles.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override public void onItemSelected(AdapterView<?> a, View v, int pos, long id) {
                if (Ajustes.VALORES[pos] == null || pos == perfilActual()) return;
                valores = Ajustes.VALORES[pos].clone();
                mostrarValores();
                aplicar();
            }
            @Override public void onNothingSelected(AdapterView<?> a) { }
        });
    }

    @Override protected void onResume() {
        super.onResume();
        // Al volver de los ajustes del teléfono puede haber cambiado el permiso.
        flotante.setChecked(ajustes.flotante() && Settings.canDrawOverlays(this));
        if (RedService.motor != null) RedService.mandar(this, RedService.BOTON);
        latido.run();
    }

    @Override protected void onPause() {
        reloj.removeCallbacks(latido);
        super.onPause();
    }

    // ---- Pantalla ----

    private int dp(int v) { return Math.round(v * getResources().getDisplayMetrics().density); }

    private TextView texto(int sp) {
        TextView t = new TextView(this);
        t.setTextSize(sp);
        t.setPadding(0, dp(12), 0, dp(4));
        columna.addView(t);
        return t;
    }

    private Button boton(String texto, View.OnClickListener accion) {
        Button b = new Button(this);
        b.setText(texto);
        b.setAllCaps(false);
        b.setMinHeight(dp(52));
        b.setOnClickListener(accion);
        columna.addView(b, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return b;
    }

    private void agregarBarra(int i) {
        rotulos[i] = texto(14);
        SeekBar b = new SeekBar(this);
        b.setMax(TOPES[i] / PASOS[i]);
        b.setPadding(dp(16), dp(12), dp(16), dp(12));
        b.setContentDescription(NOMBRES[i]);
        b.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar s, int p, boolean usuario) {
                if (!usuario) return;
                valores[i] = esVelocidad(i) ? Ajustes.VELOCIDADES[p] : p * PASOS[i];
                rotulos[i].setText(rotulo(i));
            }
            @Override public void onStartTrackingTouch(SeekBar s) { }
            @Override public void onStopTrackingTouch(SeekBar s) {
                perfiles.setSelection(perfilActual());
                aplicar();
            }
        });
        barras[i] = b;
        columna.addView(b);
    }

    private static boolean esVelocidad(int i) { return i == Ajustes.BAJADA || i == Ajustes.SUBIDA; }

    private String rotulo(int i) {
        int v = valores[i];
        String t;
        if (esVelocidad(i)) t = v == 0 ? "sin límite" : v < 1000 ? v + " kbit/s" : v / 1000 + " Mbit/s";
        else if (i == Ajustes.PERDIDA) t = v + " %";
        else if (i == Ajustes.CORTES) t = v == 0 ? "sin cortes" : v + " s";
        else t = v + " ms";
        return NOMBRES[i] + ": " + t;
    }

    private void mostrarValores() {
        for (int i = 0; i < barras.length; i++) {
            int p = esVelocidad(i) ? Math.max(0, Arrays.binarySearch(Ajustes.VELOCIDADES, valores[i]))
                    : valores[i] / PASOS[i];
            barras[i].setProgress(p);
            rotulos[i].setText(rotulo(i));
        }
    }

    private int perfilActual() {
        for (int i = 1; i < Ajustes.VALORES.length; i++) {
            if (Arrays.equals(Ajustes.VALORES[i], valores)) return i;
        }
        return 0;
    }

    private void aplicar() {
        ajustes.guardar(valores);
        RedService.actualizar(valores);
    }

    private void refrescar() {
        Engine m = RedService.motor;
        boolean activo = m != null;
        String error = RedService.error;
        poner(estado, !activo ? (error != null ? error : "Detenido")
                : RedService.pausado ? "En pausa: red normal" : "Simulando mala conexión");
        int n = ajustes.apps().size();
        poner(apps, n == 0 ? "Elegir apps a probar" : n == 1 ? "1 app elegida" : n + " apps elegidas");
        apps.setEnabled(!activo);
        poner(empezar, activo ? "Detener" : "Empezar");
        empezar.setEnabled(activo || n > 0);
        poner(pausar, RedService.pausado ? "Reanudar" : "Pausar");
        pausar.setVisibility(activo ? View.VISIBLE : View.GONE);
        poner(datos, !activo ? "" : String.format(Locale.getDefault(),
                "Conexiones abiertas: %d\nPaquetes descartados: %d\nBajada: %.1f MB   Subida: %.1f MB",
                m.activeConnections(), m.dropped(), m.bytesDown() / 1e6, m.bytesUp() / 1e6));
    }

    /** Sólo toca la pantalla si algo cambió. */
    private static void poner(TextView t, String nuevo) {
        if (!nuevo.contentEquals(t.getText())) t.setText(nuevo);
    }

    // ---- Acciones ----

    private void elegirApps() {
        PackageManager pm = getPackageManager();
        apps.setEnabled(false);
        new Thread(() -> {
            Intent conIcono = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER);
            Map<String, String> porNombre = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
            for (ResolveInfo r : pm.queryIntentActivities(conIcono, 0)) {
                String paquete = r.activityInfo.packageName;
                if (paquete.equals(getPackageName())) continue;
                String nombre = r.loadLabel(pm).toString();
                String otro = porNombre.get(nombre);
                if (otro != null && !otro.equals(paquete)) nombre += " (" + paquete + ")";
                porNombre.put(nombre, paquete);
            }
            runOnUiThread(() -> mostrarApps(porNombre));
        }).start();
    }

    private void mostrarApps(Map<String, String> porNombre) {
        if (isFinishing() || isDestroyed()) return;
        String[] nombres = porNombre.keySet().toArray(new String[0]);
        List<String> paquetes = new ArrayList<>(porNombre.values());
        Set<String> elegidas = ajustes.apps();
        elegidas.retainAll(paquetes);
        boolean[] marcadas = new boolean[nombres.length];
        for (int i = 0; i < marcadas.length; i++) marcadas[i] = elegidas.contains(paquetes.get(i));
        new AlertDialog.Builder(this)
                .setTitle("Apps a probar")
                .setMultiChoiceItems(nombres, marcadas, (d, i, si) -> {
                    if (si) elegidas.add(paquetes.get(i));
                    else elegidas.remove(paquetes.get(i));
                })
                .setPositiveButton("Listo", (d, i) -> ajustes.guardarApps(elegidas))
                .setNegativeButton("Cancelar", null)
                .setOnDismissListener(d -> refrescar())
                .show();
    }

    private void cambiarFlotante(boolean si) {
        ajustes.guardarFlotante(si);
        if (RedService.motor != null) RedService.mandar(this, RedService.BOTON);
        if (!si || Settings.canDrawOverlays(this)) return;
        flotante.setChecked(false);
        new AlertDialog.Builder(this)
                .setTitle("Falta un permiso")
                .setMessage("Para mostrar el botón, activá \"Mostrar sobre otras apps\" para Red Floja.\n\n"
                        + "Si aparece bloqueado: abrí Ajustes > Apps > Red Floja, tocá los tres puntos de arriba "
                        + "y elegí \"Permitir ajustes restringidos\".")
                .setPositiveButton("Abrir ajustes", (d, i) -> startActivity(new Intent(
                        Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:" + getPackageName()))))
                .setNegativeButton("Ahora no", (d, i) -> ajustes.guardarFlotante(false))
                .show();
    }

    private void verDestinos() {
        List<String> d = RedService.destinos();
        AlertDialog.Builder b = new AlertDialog.Builder(this).setNegativeButton("Cerrar", null);
        if (d.isEmpty()) {
            b.setTitle("Sin conexiones todavía")
                    .setMessage("Empezá la simulación y usá la app elegida. Acá vas a ver cada dirección que pidió.");
        } else {
            b.setTitle("Direcciones que pidieron tus apps").setItems(d.toArray(new String[0]), null);
        }
        b.show();
    }

    private void pedirPermisos() {
        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
                && !getPreferences(MODE_PRIVATE).getBoolean("avisos", false)) {
            getPreferences(MODE_PRIVATE).edit().putBoolean("avisos", true).apply();
            requestPermissions(new String[] {Manifest.permission.POST_NOTIFICATIONS}, PEDIR_AVISOS);
            return;
        }
        Intent permiso = VpnService.prepare(this);
        if (permiso == null) RedService.mandar(this, RedService.INICIAR);
        else startActivityForResult(permiso, PEDIR_VPN);
    }

    @Override public void onRequestPermissionsResult(int pedido, String[] permisos, int[] respuestas) {
        // Con o sin notificación, la app funciona igual.
        if (pedido == PEDIR_AVISOS) pedirPermisos();
    }

    @Override protected void onActivityResult(int pedido, int resultado, Intent datos) {
        super.onActivityResult(pedido, resultado, datos);
        if (pedido == PEDIR_VPN && resultado == RESULT_OK) RedService.mandar(this, RedService.INICIAR);
    }
}
