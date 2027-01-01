package app.lupa;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.PixelFormat;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.util.DisplayMetrics;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.view.inputmethod.InputMethodManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** La lupa flotante y el panel que abre. Todo corre en el hilo principal; el trabajo lo hace el motor. */
final class Panel {
    private static final int POR_PAGINA = 100, CADA_MS = 1000, FILAS_MEMORIA = 32;
    private static final String[] TIPOS = {"DWORD", "FLOAT", "DOUBLE", "QWORD", "WORD", "BYTE"};
    private static final String[] TIPOS_TEXTO = {
            "Dword · entero de 4 bytes (lo más común)", "Float · decimal de 4 bytes", "Double · decimal de 8 bytes",
            "Qword · entero de 8 bytes", "Word · entero de 2 bytes", "Byte · entero de 1 byte"};
    private static final String[] ZONAS = {"NATIVA", "DATOS", "ANONIMA", "JAVA", "PILA", "COMPARTIDA", "OTRA"};
    private static final String[] ZONAS_TEXTO = {
            "Montón nativo (C/C++)", "Datos de bibliotecas", "Anónima (Unity y otros)", "Montón de Java",
            "Pilas", "Compartida", "Otras"};

    private static final class Guardado {
        String tipo, dir, valor;
        boolean congelado;
        String nombre = "";
    }

    private final Context contexto;
    private final Runnable salir;
    private final Estilo e;
    private final Motor motor;
    private final WindowManager ventanas;
    private final Handler reloj = new Handler(Looper.getMainLooper());
    private final FrameLayout marcoLupa;
    private final WindowManager.LayoutParams lugarLupa, lugarPanel;
    private final FrameLayout panel;
    private final Button app, pausa, solapaBuscar, solapaGuardados, solapaMemoria, solapaSpeed;
    private final TextView estado;
    private final Button cancelar;
    private final FrameLayout cuerpo;

    private boolean abierto, pausado, ocupado, cerrado;
    private Runnable volver; // a dónde lleva Atrás; null = cerrar el panel
    private int solapa;

    private String tipo = TIPOS[0], tipoBusqueda = TIPOS[0], textoValor = "";
    private final Set<String> zonas = new LinkedHashSet<>(Arrays.asList("NATIVA", "DATOS", "ANONIMA", "JAVA"));
    private String nombreApp, proceso;
    private long total = -1, desde;
    private final Map<String, Guardado> guardados = new LinkedHashMap<>();
    private String dirMemoria = "";
    private String velocidad = "1";
    private boolean todaLaApp;

    /** Los valores que se ven ahora; se vuelven a leer cada segundo. */
    private final List<String> visibles = new ArrayList<>();
    private final List<TextView> visiblesTexto = new ArrayList<>();
    private int version;

    Panel(Context contexto, Runnable salir) {
        this.contexto = contexto;
        this.salir = salir;
        e = new Estilo(contexto);
        motor = new Motor(contexto);
        ventanas = contexto.getSystemService(WindowManager.class);

        ImageView lupa = new ImageView(contexto);
        lupa.setImageResource(R.drawable.ic_lupa);
        lupa.setScaleX(1.3f);
        lupa.setScaleY(1.3f);
        marcoLupa = new FrameLayout(contexto);
        GradientDrawable g = e.fondo(0xE62B1B4D, 28);
        g.setStroke(e.dp(2), Estilo.ACENTO);
        marcoLupa.setBackground(g);
        marcoLupa.setClipToOutline(true);
        marcoLupa.setContentDescription("Abrir Lupa RAM");
        marcoLupa.addView(lupa, new FrameLayout.LayoutParams(-1, -1));
        marcoLupa.setOnClickListener(v -> abrir());
        lugarLupa = lugar(e.dp(56), e.dp(56), WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE, "LupaBoton");
        lugarLupa.gravity = Gravity.TOP | Gravity.START;
        lugarLupa.x = e.dp(8);
        lugarLupa.y = e.dp(140);
        marcoLupa.setOnTouchListener(new Arrastre());

        lugarPanel = lugar(0, 0, WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL, "LupaPanel");
        lugarPanel.gravity = Gravity.CENTER;
        lugarPanel.softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE;

        panel = new FrameLayout(contexto) {
            @Override public boolean dispatchKeyEvent(KeyEvent k) {
                if (k.getKeyCode() != KeyEvent.KEYCODE_BACK) return super.dispatchKeyEvent(k);
                if (k.getAction() == KeyEvent.ACTION_UP) atras();
                return true;
            }
        };
        panel.setBackground(e.fondo(0xF51A1230, 16));
        panel.setPadding(e.dp(8), e.dp(8), e.dp(8), e.dp(8));

        app = e.boton("Elegir app", this::elegirApp);
        pausa = e.boton("Pausar", this::pausar);
        Button ocultar = e.boton("Ocultar", this::ocultar);
        Button fin = e.boton("Salir", salir);
        solapaBuscar = e.boton("Buscar", () -> mostrar(0));
        solapaGuardados = e.boton("Guardados", () -> mostrar(1));
        solapaMemoria = e.boton("Memoria", () -> mostrar(2));
        solapaSpeed = e.boton("Speed", () -> mostrar(3));
        estado = e.texto("Elegí una app para empezar", 13, Estilo.TENUE);
        estado.setPadding(e.dp(4), e.dp(4), e.dp(4), e.dp(4));
        cancelar = e.boton("Cancelar", motor::cancelar);
        cancelar.setVisibility(View.GONE);
        cuerpo = new FrameLayout(contexto);

        LinearLayout c = e.columna();
        c.addView(e.fila(app, pausa, ocultar, fin));
        ((LinearLayout.LayoutParams) app.getLayoutParams()).weight = 2;
        app.setSingleLine(true);
        c.addView(e.fila(solapaBuscar, solapaGuardados, solapaMemoria, solapaSpeed));
        LinearLayout linea = e.fila(estado, cancelar);
        ((LinearLayout.LayoutParams) estado.getLayoutParams()).weight = 3;
        c.addView(linea);
        c.addView(cuerpo, new LinearLayout.LayoutParams(-1, 0, 1));
        panel.addView(c);

        ventanas.addView(marcoLupa, lugarLupa);
        mostrar(0);
        reloj.postDelayed(this::latido, CADA_MS);
    }

    private static WindowManager.LayoutParams lugar(int ancho, int alto, int marcas, String titulo) {
        WindowManager.LayoutParams p = new WindowManager.LayoutParams(ancho, alto,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, marcas, PixelFormat.TRANSLUCENT);
        p.setTitle(titulo);
        return p;
    }

    // ---- Ventanas

    private void medir() {
        DisplayMetrics m = contexto.getResources().getDisplayMetrics();
        lugarPanel.width = Math.min(e.dp(460), m.widthPixels - e.dp(16));
        lugarPanel.height = Math.min(e.dp(640), m.heightPixels - e.dp(48));
        lugarLupa.x = Math.max(0, Math.min(lugarLupa.x, m.widthPixels - lugarLupa.width));
        lugarLupa.y = Math.max(0, Math.min(lugarLupa.y, m.heightPixels - lugarLupa.height));
    }

    void girar() {
        medir();
        if (abierto) ventanas.updateViewLayout(panel, lugarPanel);
        else ventanas.updateViewLayout(marcoLupa, lugarLupa);
    }

    private void abrir() {
        if (abierto) return;
        medir();
        ventanas.removeView(marcoLupa);
        ventanas.addView(panel, lugarPanel);
        abierto = true;
        if (nombreApp == null && !ocupado) elegirApp();
    }

    private void ocultar() {
        if (!abierto) return;
        medir();
        ventanas.removeView(panel);
        ventanas.addView(marcoLupa, lugarLupa);
        abierto = false;
    }

    private void atras() {
        if (volver != null) volver.run();
        else ocultar();
    }

    void cerrar() {
        cerrado = true;
        reloj.removeCallbacksAndMessages(null);
        motor.cerrar();
        ventanas.removeView(abierto ? panel : marcoLupa);
    }

    private void esconderTeclado() {
        contexto.getSystemService(InputMethodManager.class).hideSoftInputFromWindow(panel.getWindowToken(), 0);
    }

    // ---- Pedidos

    private interface Bien { void llego(String fin, List<String[]> datos); }

    /** Un pedido que hizo la persona: mientras dura no se aceptan otros. */
    private void pedir(String haciendo, Bien bien, String... partes) {
        if (ocupado) return;
        ocupado = true;
        esconderTeclado();
        estado.setText(haciendo);
        cancelar.setVisibility(partes[0].equals("BUSCAR") || partes[0].equals("REFINAR") || partes[0].equals("UBICAR") || partes[0].equals("ESCRIBIRTODO")
                ? View.VISIBLE : View.GONE);
        motor.pedir((fin, datos, error) -> {
            ocupado = false;
            cancelar.setVisibility(View.GONE);
            if (error != null) {
                estado.setText(error);
                if (partes[0].equals("BUSCAR")) {
                    total = -1; // El motor ya soltó la búsqueda anterior.
                    if (solapa == 0 && volver == null) mostrar(0);
                }
            } else {
                estado.setText("");
                bien.llego(fin, datos);
            }
        }, n -> estado.setText(haciendo + " " + n + " %"), partes);
    }

    private void latido() {
        if (cerrado) return;
        reloj.postDelayed(this::latido, CADA_MS);
        if (!abierto || ocupado || visibles.isEmpty()) return;
        int v = version;
        List<TextView> textos = new ArrayList<>(visiblesTexto);
        String[] p = new String[visibles.size() + 1];
        p[0] = "LEER";
        for (int i = 0; i < visibles.size(); i++) p[i + 1] = visibles.get(i);
        motor.pedir((fin, datos, error) -> {
            if (v != version || error != null) return;
            for (int i = 0; i < Math.min(textos.size(), datos.size()); i++) textos.get(i).setText(datos.get(i)[0]);
        }, null, p);
    }

    // ---- Pantallas

    private LinearLayout pantalla(Runnable alVolver) {
        version++;
        visibles.clear();
        visiblesTexto.clear();
        volver = alVolver;
        cuerpo.removeAllViews();
        LinearLayout c = e.columna();
        ScrollView s = new ScrollView(contexto);
        s.addView(c);
        cuerpo.addView(s);
        return c;
    }

    private void mostrar(int cual) {
        solapa = cual;
        e.resaltar(solapaBuscar, cual == 0);
        e.resaltar(solapaGuardados, cual == 1);
        e.resaltar(solapaMemoria, cual == 2);
        e.resaltar(solapaSpeed, cual == 3);
        if (cual == 0) pantallaBuscar(new ArrayList<>());
        else if (cual == 1) pantallaGuardados();
        else if (cual == 2) pantallaMemoria(new ArrayList<>());
        else pantallaSpeed();
        if (cual == 0 && total > 0 && !ocupado) cargarResultados();
    }

    private void nota(LinearLayout c, String t) {
        TextView v = e.texto(t, 13, Estilo.TENUE);
        v.setPadding(e.dp(4), e.dp(8), e.dp(4), e.dp(8));
        c.addView(v);
    }

    private void opcion(LinearLayout c, String t, Runnable alTocar) {
        Button b = e.boton(t, alTocar);
        b.setGravity(Gravity.CENTER_VERTICAL | Gravity.START);
        c.addView(e.fila(b));
    }

    private void elegirApp() {
        pedir("Buscando apps abiertas (aceptá el permiso de root)…", (fin, datos) -> {
            LinearLayout c = pantalla(() -> mostrar(solapa));
            nota(c, datos.isEmpty() ? "No hay apps abiertas. Abrí primero la que querés revisar." : "¿Qué app querés revisar?");
            PackageManager pm = contexto.getPackageManager();
            List<String[]> filas = new ArrayList<>();
            for (String[] d : datos) {
                if (d.length < 3) continue;
                String proceso = d[2], paquete = proceso.split(":", 2)[0];
                if (paquete.equals(contexto.getPackageName())) continue;
                String nombre = null;
                try {
                    nombre = pm.getApplicationLabel(pm.getApplicationInfo(paquete, 0)).toString();
                } catch (PackageManager.NameNotFoundException x) {
                    // No es visible para esta app: se muestra el nombre del proceso.
                }
                // Primero las que se abren desde el inicio; después los servicios.
                filas.add(new String[]{d[0], nombre == null ? proceso : nombre, proceso,
                        pm.getLaunchIntentForPackage(paquete) != null ? "0" : nombre != null ? "1" : "2"});
            }
            filas.sort((a, b) -> a[3].equals(b[3]) ? a[1].compareToIgnoreCase(b[1]) : a[3].compareTo(b[3]));
            for (String[] f : filas) {
                opcion(c, f[1].equals(f[2]) ? f[1] : f[1] + "\n" + f[2], () -> abrirApp(f[0], f[1], f[2]));
            }
        }, "PROCESOS");
    }

    private void abrirApp(String pid, String nombre, String cual) {
        // Las direcciones guardadas son de la app anterior, y el motor suelta lo congelado al cambiar.
        pedir("Abriendo…", (fin, datos) -> {
            nombreApp = nombre;
            proceso = cual;
            app.setText(nombre);
            guardados.clear();
            total = -1;
            dirMemoria = "";
            velocidad = "1";
            marcarPausa(false);
            mostrar(0);
        }, "ABRIR", pid);
    }

    private void marcarPausa(boolean si) {
        pausado = si;
        pausa.setText(si ? "Seguir" : "Pausar");
        e.resaltar(pausa, si);
    }

    private void pausar() {
        boolean si = !pausado;
        pedir(si ? "Pausando…" : "Siguiendo…", (fin, datos) -> marcarPausa(si), si ? "PAUSA" : "SEGUIR");
    }

    // ---- Buscar

    private void pantallaBuscar(List<String[]> filas) {
        LinearLayout c = pantalla(null);
        boolean hay = total >= 0;
        EditText valor = e.campo("Valor: 100   90~110   100;200:512", textoValor);
        valor.setContentDescription("Valor a buscar");
        if (!hay) {
            c.addView(e.fila(e.boton("Tipo: " + tipo, this::elegirTipo),
                    e.boton("Zonas: " + zonas.size() + " de " + ZONAS.length, this::elegirZonas)));
        }
        c.addView(e.fila(valor));
        if (!hay) {
            Button b = e.boton("Buscar", () -> buscar(textoValor = valor.getText().toString()));
            e.resaltar(b, true);
            c.addView(e.fila(b, e.boton("No sé el valor", () -> buscar("?"))));
            nota(c, "90~110 busca un rango; !5, todo menos 5; 100;200:512, varios valores a menos de 512 bytes. "
                    + "Si no sabés el valor, guardá todo y después decí si subió o bajó.");
            return;
        }

        Button b = e.boton("Refinar", () -> refinar("VALOR", textoValor = valor.getText().toString()));
        e.resaltar(b, true);
        c.addView(e.fila(b, e.boton("Nueva búsqueda", this::nueva)));
        c.addView(e.fila(e.boton("Subió", () -> refinar("SUBIO", "")), e.boton("Bajó", () -> refinar("BAJO", "")),
                e.boton("Cambió", () -> refinar("CAMBIO", "")), e.boton("Igual", () -> refinar("SIGUE", ""))));
        c.addView(e.fila(e.boton("Subió ese valor", () -> refinar("SUBIO_POR", textoValor = valor.getText().toString())),
                e.boton("Bajó ese valor", () -> refinar("BAJO_POR", textoValor = valor.getText().toString()))));
        TextView cuantos = e.texto(String.format(Locale.getDefault(), "%,d resultados · %s", total, tipoBusqueda), 15, Estilo.ACENTO);
        cuantos.setPadding(e.dp(4), e.dp(8), e.dp(4), e.dp(4));
        c.addView(cuantos);
        if (total > 0) c.addView(e.fila(e.boton("Editar todos", this::editarTodos)));
        for (String[] f : filas) {
            if (f.length > 1) filaValor(c, tipoBusqueda, f[0], f[1], null, () -> editar(tipoBusqueda, f[0], () -> mostrar(0)));
        }
        if (total > POR_PAGINA) {
            c.addView(e.fila(e.boton("‹ Anteriores", () -> pagina(-POR_PAGINA)), e.boton("Siguientes ›", () -> pagina(POR_PAGINA))));
        }
    }

    private void filaValor(LinearLayout c, String t, String dir, String valor, String marca, Runnable alTocar) {
        TextView d = e.texto(dir.toUpperCase(Locale.ROOT) + (marca == null ? "" : "\n" + marca), 13, Estilo.TENUE);
        d.setTypeface(Typeface.MONOSPACE);
        TextView v = e.texto(valor, 16, Estilo.CLARO);
        v.setGravity(Gravity.END);
        LinearLayout f = e.fila(d, v);
        f.setPadding(e.dp(8), e.dp(8), e.dp(8), e.dp(8));
        f.setBackground(e.fondo(0x2233245A, 8));
        f.setOnClickListener(x -> alTocar.run());
        c.addView(f, new LinearLayout.LayoutParams(-1, ViewGroup.LayoutParams.WRAP_CONTENT));
        visibles.add(t + "\t" + dir);
        visiblesTexto.add(v);
    }

    private void buscar(String que) {
        if (zonas.isEmpty()) {
            estado.setText("Elegí al menos una zona");
            return;
        }
        String t = tipo;
        pedir("Buscando…", (fin, datos) -> encontrados(t, fin), "BUSCAR", t, String.join(",", zonas), que.replace('\t', ' '));
    }

    private void refinar(String como, String que) {
        String t = tipoBusqueda;
        pedir("Refinando…", (fin, datos) -> encontrados(t, fin), "REFINAR", como, que.replace('\t', ' '));
    }

    private void encontrados(String t, String fin) {
        tipoBusqueda = t;
        total = Long.parseLong(fin);
        desde = 0;
        if (solapa == 0) mostrar(0);
    }

    private void nueva() {
        pedir("Limpiando…", (fin, datos) -> {
            total = -1;
            mostrar(0);
        }, "LIMPIAR");
    }

    private void pagina(int cuanto) {
        if (ocupado || desde + cuanto < 0 || desde + cuanto >= total) return;
        desde += cuanto;
        cargarResultados();
    }

    private void cargarResultados() {
        pedir("Leyendo…", (fin, datos) -> {
            if (solapa != 0) return;
            pantallaBuscar(datos);
            if (total > POR_PAGINA) estado.setText("Del " + (desde + 1) + " al " + (desde + datos.size()));
        }, "LISTAR", Long.toString(desde), Integer.toString(POR_PAGINA));
    }

    private void elegirTipo() {
        LinearLayout c = pantalla(() -> mostrar(0));
        nota(c, "Tipo de valor. Si no aparece como Dword, probá con Float y después con Double.");
        for (int i = 0; i < TIPOS.length; i++) {
            String t = TIPOS[i];
            opcion(c, TIPOS_TEXTO[i], () -> {
                tipo = t;
                mostrar(0);
            });
        }
    }

    private void elegirZonas() {
        LinearLayout c = pantalla(() -> mostrar(0));
        nota(c, "Zonas de memoria donde buscar. Menos zonas es más rápido.");
        for (int i = 0; i < ZONAS.length; i++) {
            String z = ZONAS[i];
            opcion(c, (zonas.contains(z) ? "☑  " : "☐  ") + ZONAS_TEXTO[i], () -> {
                if (!zonas.remove(z)) zonas.add(z);
                elegirZonas();
            });
        }
        Button b = e.boton("Listo", () -> mostrar(0));
        e.resaltar(b, true);
        c.addView(e.fila(b));
    }

    // ---- Editar

    private void editar(String t, String dir, Runnable alVolver) {
        LinearLayout c = pantalla(alVolver);
        Guardado g = guardados.get(dir);
        filaValor(c, t, dir, "…", t, () -> { });
        EditText valor = e.campo("Valor nuevo", "");
        c.addView(e.fila(valor));
        Button b = e.boton("Cambiar", () -> {
            String v = valor.getText().toString();
            pedir("Cambiando…", (fin, datos) -> {
                Guardado h = guardados.get(dir);
                if (h != null) h.valor = fin;
                alVolver.run();
            }, "ESCRIBIR", t, dir, v);
        });
        e.resaltar(b, true);
        c.addView(e.fila(b, e.boton("Congelar", () -> {
            String v = valor.getText().toString().trim();
            // Sin valor nuevo, se congela en el que tiene ahora.
            if (v.isEmpty() && !visiblesTexto.isEmpty()) v = visiblesTexto.get(0).getText().toString();
            congelar(t, dir, v, alVolver);
        })));
        c.addView(e.fila(e.boton(g == null ? "Guardar" : "Quitar de guardados", () -> {
            if (g == null) {
                guardar(t, dir, "");
                alVolver.run();
            } else {
                soltar(g, () -> {
                    guardados.remove(dir);
                    alVolver.run();
                });
            }
        }), e.boton("Ver memoria", () -> {
            dirMemoria = dir;
            mostrar(2);
            verMemoria(0);
        })));
        if (g != null) {
            EditText nombre = e.campo("Nombre (ej: Goles rival)", g.nombre);
            c.addView(e.fila(nombre, e.boton("Poner nombre", () -> {
                g.nombre = nombre.getText().toString().replace('\t', ' ').replace('\n', ' ').trim();
                alVolver.run();
            })));
        }
        c.addView(e.fila(e.boton("Volver", alVolver)));
    }

    private Guardado guardar(String t, String dir, String valor) {
        Guardado g = new Guardado();
        Guardado antes = guardados.get(dir);
        if (antes != null) g.nombre = antes.nombre;
        g.tipo = t;
        g.dir = dir;
        g.valor = valor;
        guardados.put(dir, g);
        return g;
    }

    private void congelar(String t, String dir, String v, Runnable despues) {
        pedir("Congelando…", (fin, datos) -> {
            guardar(t, dir, v).congelado = true;
            despues.run();
        }, "CONGELAR", t, dir, v);
    }

    private void soltar(Guardado g, Runnable despues) {
        if (!g.congelado) {
            despues.run();
            return;
        }
        pedir("Soltando…", (fin, datos) -> {
            g.congelado = false;
            despues.run();
        }, "SOLTAR", g.dir);
    }

    private void editarTodos() {
        LinearLayout c = pantalla(() -> mostrar(0));
        nota(c, String.format(Locale.getDefault(), "Se va a cambiar el valor de los %,d resultados.%s", total,
                total > 50 ? " Son muchos: es probable que la app se cierre. Conviene refinar antes." : ""));
        EditText valor = e.campo("Valor nuevo", "");
        c.addView(e.fila(valor));
        Button b = e.boton("Cambiar todos", () -> pedir("Cambiando…", (fin, datos) -> {
            mostrar(0);
        }, "ESCRIBIRTODO", valor.getText().toString()));
        e.resaltar(b, true);
        c.addView(e.fila(b, e.boton("Volver", () -> mostrar(0))));
    }

    // ---- Guardados

    private void pantallaGuardados() {
        LinearLayout c = pantalla(null);
        if (proceso != null) {
            c.addView(e.fila(e.boton("Guardar perfil", () -> guardarPerfil(new ArrayList<>(guardados.values()), 0, new ArrayList<>())),
                    e.boton("Aplicar perfil", this::aplicarPerfil)));
        }
        if (guardados.isEmpty()) {
            nota(c, "Todavía no guardaste nada. Tocá un resultado y elegí Guardar o Congelar. "
                    + "Las direcciones dejan de servir cuando la app se cierra.");
            return;
        }
        for (Guardado g : new ArrayList<>(guardados.values())) {
            String marca = (g.nombre.isEmpty() ? "" : g.nombre + " · ") + g.tipo;
            filaValor(c, g.tipo, g.dir, "…", g.congelado ? marca + " · congelado en " + g.valor : marca,
                    () -> editar(g.tipo, g.dir, () -> mostrar(1)));
            if (g.congelado) c.addView(e.fila(e.boton("Descongelar", () -> soltar(g, () -> mostrar(1)))));
        }
    }

    // ---- Perfiles: lo guardado de cada juego, para volver a aplicarlo

    private SharedPreferences perfiles() {
        return contexto.getSharedPreferences("perfiles", Context.MODE_PRIVATE);
    }

    /** Una línea por valor: nombre, tipo, congelado, valor y huella. */
    private void guardarPerfil(List<Guardado> lista, int i, List<String> lineas) {
        if (lista.isEmpty()) {
            estado.setText("Primero guardá o congelá algún valor");
            return;
        }
        if (i == lista.size()) {
            // Si no se reconoció ninguno, se conserva el perfil anterior.
            if (!lineas.isEmpty()) perfiles().edit().putString(proceso, String.join("\n", lineas)).apply();
            estado.setText("Perfil: " + lineas.size() + " de " + lista.size() + " valores guardados"
                    + (lineas.size() < lista.size() ? ". Los demás no se pueden reconocer" : ""));
            return;
        }
        Guardado g = lista.get(i);
        pedir("Guardando perfil…", (fin, datos) -> {
            if (!fin.isEmpty()) {
                lineas.add(String.join("\t", g.nombre, g.tipo, g.congelado ? "1" : "0", g.valor, fin));
            }
            guardarPerfil(lista, i + 1, lineas);
        }, "HUELLA", g.tipo, g.dir);
    }

    private void aplicarPerfil() {
        String texto = perfiles().getString(proceso, "");
        if (texto.isEmpty()) {
            estado.setText("Este juego todavía no tiene perfil");
            return;
        }
        aplicar(texto.split("\n"), 0, 0);
    }

    private void aplicar(String[] lineas, int i, int hechos) {
        if (i == lineas.length) {
            mostrar(1);
            estado.setText("Perfil: " + hechos + " de " + lineas.length + " valores aplicados"
                    + (hechos < lineas.length ? ". Los demás no aparecieron o hay varios iguales" : ""));
            return;
        }
        String[] p = lineas[i].split("\t", -1);
        if (p.length != 5) {
            aplicar(lineas, i + 1, hechos);
            return;
        }
        pedir("Buscando " + (p[0].isEmpty() ? "valor " + (i + 1) : p[0]) + "…", (dir, datos) -> {
            if (dir.isEmpty()) {
                aplicar(lineas, i + 1, hechos);
                return;
            }
            Runnable listo = () -> {
                Guardado g = guardar(p[1], dir, p[3]);
                g.nombre = p[0];
                g.congelado = p[2].equals("1");
                aplicar(lineas, i + 1, hechos + 1);
            };
            if (p[3].isEmpty()) listo.run();
            else pedir("Aplicando…", (fin, d) -> listo.run(), p[2].equals("1") ? "CONGELAR" : "ESCRIBIR", p[1], dir, p[3]);
        }, "UBICAR", p[4]);
    }

    // ---- Memoria

    private void pantallaMemoria(List<String[]> filas) {
        LinearLayout c = pantalla(null);
        EditText dir = e.campo("Dirección en hexadecimal", dirMemoria);
        Button ir = e.boton("Ir", () -> {
            dirMemoria = dir.getText().toString().trim();
            verMemoria(0);
        });
        LinearLayout f = e.fila(dir, ir);
        ((LinearLayout.LayoutParams) dir.getLayoutParams()).weight = 4;
        c.addView(f);
        if (filas.isEmpty()) return;
        int salto = FILAS_MEMORIA * 16;
        c.addView(e.fila(e.boton("‹ Antes", () -> verMemoria(-salto)), e.boton("Después ›", () -> verMemoria(salto))));
        nota(c, "Tocá una fila para editarla como Dword.");
        for (String[] x : filas) {
            String hex = x.length > 1 ? x[1] : "";
            StringBuilder s = new StringBuilder(x[0].toUpperCase(Locale.ROOT)).append('\n');
            if (hex.isEmpty()) s.append("sin acceso");
            for (int i = 0; i + 8 <= hex.length(); i += 8) s.append(hex, i, i + 8).append(' ');
            s.append('\n');
            for (int i = 0; i + 8 <= hex.length(); i += 8) {
                int v = Integer.reverseBytes(Integer.parseUnsignedInt(hex.substring(i, i + 8), 16));
                s.append(v).append("  ");
            }
            TextView t = e.texto(s.toString(), 12, Estilo.CLARO);
            t.setTypeface(Typeface.MONOSPACE);
            t.setPadding(e.dp(4), e.dp(4), e.dp(4), e.dp(4));
            if (!hex.isEmpty()) t.setOnClickListener(v -> elegirCelda(x[0]));
            c.addView(t);
        }
    }

    private void elegirCelda(String fila) {
        LinearLayout c = pantalla(() -> mostrar(2));
        nota(c, "¿Cuál de los cuatro valores?");
        long base = Long.parseLong(fila, 16);
        for (int i = 0; i < 16; i += 4) {
            String d = Long.toHexString(base + i);
            filaValor(c, "DWORD", d, "…", null, () -> editar("DWORD", d, () -> verMemoria(0)));
        }
    }

    private void verMemoria(int mover) {
        long d;
        try {
            d = (Long.parseLong(dirMemoria, 16) & ~15L) + mover;
        } catch (NumberFormatException x) {
            estado.setText("Escribí una dirección en hexadecimal");
            return;
        }
        if (d < 0) return;
        pedir("Leyendo…", (fin, datos) -> {
            if (solapa != 2) return;
            dirMemoria = Long.toHexString(d);
            pantallaMemoria(datos);
        }, "VOLCAR", Long.toHexString(d), Integer.toString(FILAS_MEMORIA * 16));
    }

    // ---- Velocidad

    private void pantallaSpeed() {
        LinearLayout c = pantalla(null);
        TextView actual = e.texto("Velocidad: " + velocidad + "x", 20, Estilo.ACENTO);
        actual.setPadding(e.dp(4), e.dp(4), e.dp(4), e.dp(8));
        c.addView(actual);
        for (String[] f : new String[][]{{"0.3", "0.5", "0.7", "1", "1.5"}, {"2", "3", "4", "5", "10"}}) {
            Button[] b = new Button[f.length];
            for (int i = 0; i < f.length; i++) {
                String v = f[i];
                b[i] = e.boton(v + "x", () -> acelerar(v));
                e.resaltar(b[i], v.equals(velocidad));
            }
            c.addView(e.fila(b));
        }
        EditText otra = e.campo("Otra: de 0.1 a 8000", "");
        c.addView(e.fila(otra, e.boton("Aplicar", () -> acelerar(otra.getText().toString().trim().replace(',', '.')))));
        c.addView(e.fila(e.boton(todaLaApp ? "Modo: toda la app" : "Modo: sólo el juego", () -> {
            todaLaApp = !todaLaApp;
            if (velocidad.equals("1")) mostrar(3);
            else acelerar(velocidad);
        })));
        nota(c, "«Sólo el juego» sirve para la mayoría y es más estable. Si no cambia nada, probá «Toda la app»: "
                + "alcanza a los juegos hechos en Java, pero puede trabar animaciones o sonido.\n\n"
                + "No acelera los juegos de 32 bits, los que llevan el tiempo en su servidor ni los que avanzan un paso por cuadro. "
                + "Empezá con 2x: a más velocidad, algunos juegos fallan. Después de usarla, el juego conserva la hora "
                + "adelantada hasta que lo cierres.");
    }

    private void acelerar(String v) {
        pedir("Cambiando la velocidad…", (fin, datos) -> {
            velocidad = v;
            if (solapa == 3) mostrar(3);
            if (!fin.isEmpty()) estado.setText("Aplicada, pero el juego podría trabarse al esperar (" + fin + ")");
        }, "VELOCIDAD", v, todaLaApp ? "TODO" : "JUEGO");
    }

    // ---- Mover la lupa

    private final class Arrastre implements View.OnTouchListener {
        private final int margen = ViewConfiguration.get(contexto).getScaledTouchSlop();
        private float dedoX, dedoY;
        private int inicioX, inicioY;
        private boolean moviendo;

        @Override public boolean onTouch(View v, MotionEvent m) {
            float dx = m.getRawX() - dedoX, dy = m.getRawY() - dedoY;
            switch (m.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    dedoX = m.getRawX();
                    dedoY = m.getRawY();
                    inicioX = lugarLupa.x;
                    inicioY = lugarLupa.y;
                    moviendo = false;
                    return true;
                case MotionEvent.ACTION_MOVE:
                    if (!moviendo && Math.hypot(dx, dy) < margen) return true;
                    moviendo = true;
                    lugarLupa.x = inicioX + Math.round(dx);
                    lugarLupa.y = inicioY + Math.round(dy);
                    medir();
                    if (!abierto) ventanas.updateViewLayout(marcoLupa, lugarLupa);
                    return true;
                case MotionEvent.ACTION_UP:
                    if (!moviendo) v.performClick();
                    return true;
                default:
                    return true;
            }
        }
    }
}
