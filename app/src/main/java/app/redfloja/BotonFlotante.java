package app.redfloja;

import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.provider.Settings;
import android.util.DisplayMetrics;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.WindowManager;
import android.widget.TextView;

/**
 * Botón que queda por encima de las demás apps. Tocar: prende o apaga la simulación.
 * Arrastrar: lo mueve. Mantener apretado: abre Red Floja.
 * Sólo dibuja este círculo: no puede ver ni leer lo que hay debajo.
 */
final class BotonFlotante {
    private static final int LADO_DP = 56, MANTENER_MS = 600;

    private final Context contexto;
    private final Ajustes ajustes;
    private final Runnable alTocar;
    private final WindowManager ventanas;
    private TextView vista;
    private WindowManager.LayoutParams lugar;

    BotonFlotante(Context contexto, Runnable alTocar) {
        this.contexto = contexto;
        this.alTocar = alTocar;
        ajustes = new Ajustes(contexto);
        ventanas = contexto.getSystemService(WindowManager.class);
    }

    /** Lo muestra, lo actualiza o lo saca según el ajuste, el permiso y el estado. */
    void actualizar(boolean activo, boolean pausado) {
        if (!activo || !ajustes.flotante() || !Settings.canDrawOverlays(contexto)) {
            quitar();
            return;
        }
        if (vista == null) mostrar();
        if (vista == null) return;
        vista.setText(pausado ? "OFF" : "ON");
        vista.setTextColor(pausado ? Color.WHITE : 0xFF2A1206);
        vista.setContentDescription(pausado ? "Prender mala conexión" : "Apagar mala conexión");
        GradientDrawable fondo = new GradientDrawable();
        fondo.setShape(GradientDrawable.OVAL);
        fondo.setColor(pausado ? 0xE63A3F3D : 0xF2FF8A5B);
        fondo.setStroke(dp(2), pausado ? 0xFF9AA5A1 : Color.WHITE);
        vista.setBackground(fondo);
    }

    void quitar() {
        if (vista == null) return;
        ventanas.removeView(vista);
        vista = null;
    }

    private int dp(int v) { return Math.round(v * contexto.getResources().getDisplayMetrics().density); }

    private void mostrar() {
        TextView v = new TextView(contexto);
        v.setGravity(Gravity.CENTER);
        v.setTextSize(15);
        v.setTypeface(Typeface.DEFAULT_BOLD);
        v.setOnClickListener(x -> alTocar.run());
        v.setOnLongClickListener(x -> {
            contexto.startActivity(new Intent(contexto, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            return true;
        });
        v.setOnTouchListener(new Arrastre());

        lugar = new WindowManager.LayoutParams(dp(LADO_DP), dp(LADO_DP),
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE, PixelFormat.TRANSLUCENT);
        lugar.gravity = Gravity.TOP | Gravity.START;
        lugar.setTitle("BotonRedFloja");
        lugar.x = ajustes.flotanteX(dp(12));
        lugar.y = ajustes.flotanteY(dp(160));
        limitar();
        try {
            ventanas.addView(v, lugar);
            vista = v;
        } catch (RuntimeException e) {
            // Quitaron el permiso justo ahora: se sigue sin botón.
        }
    }

    private void limitar() {
        DisplayMetrics m = contexto.getResources().getDisplayMetrics();
        lugar.x = Math.max(0, Math.min(lugar.x, m.widthPixels - lugar.width));
        lugar.y = Math.max(0, Math.min(lugar.y, m.heightPixels - lugar.height));
    }

    private final class Arrastre implements View.OnTouchListener {
        private final int margen = ViewConfiguration.get(contexto).getScaledTouchSlop();
        private float dedoX, dedoY;
        private int inicioX, inicioY;
        private boolean moviendo;

        @Override public boolean onTouch(View v, MotionEvent e) {
            float dx = e.getRawX() - dedoX, dy = e.getRawY() - dedoY;
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    dedoX = e.getRawX();
                    dedoY = e.getRawY();
                    inicioX = lugar.x;
                    inicioY = lugar.y;
                    moviendo = false;
                    return true;
                case MotionEvent.ACTION_MOVE:
                    if (!moviendo && Math.hypot(dx, dy) < margen) return true;
                    moviendo = true;
                    lugar.x = inicioX + Math.round(dx);
                    lugar.y = inicioY + Math.round(dy);
                    limitar();
                    if (vista != null) ventanas.updateViewLayout(vista, lugar);
                    return true;
                case MotionEvent.ACTION_UP:
                    if (moviendo) ajustes.guardarFlotante(lugar.x, lugar.y);
                    else if (e.getEventTime() - e.getDownTime() >= MANTENER_MS) v.performLongClick();
                    else v.performClick();
                    return true;
                default:
                    return true;
            }
        }
    }
}
