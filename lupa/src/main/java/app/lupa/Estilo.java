package app.lupa;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;

/** Los colores y las piezas que comparten la pantalla principal y el panel. */
final class Estilo {
    static final int FONDO = 0xFF1A1230, PIEZA = 0xFF33245A, CLARO = 0xFFF3EFFF, TENUE = 0xFFB3A8D1, ACENTO = 0xFFFFB454;

    private final Context contexto;

    Estilo(Context contexto) { this.contexto = contexto; }

    int dp(int v) { return Math.round(v * contexto.getResources().getDisplayMetrics().density); }

    GradientDrawable fondo(int color, int radio) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(dp(radio));
        return g;
    }

    TextView texto(String t, int sp, int color) {
        TextView v = new TextView(contexto);
        v.setText(t);
        v.setTextSize(sp);
        v.setTextColor(color);
        return v;
    }

    Button boton(String t, Runnable alTocar) {
        Button b = new Button(contexto);
        b.setText(t);
        b.setAllCaps(false);
        b.setTextSize(14);
        b.setTextColor(CLARO);
        b.setMinWidth(0);
        b.setMinimumWidth(0);
        b.setMinHeight(dp(44));
        b.setMinimumHeight(dp(44));
        b.setPadding(dp(8), 0, dp(8), 0);
        b.setStateListAnimator(null);
        b.setBackground(new RippleDrawable(ColorStateList.valueOf(0x40FFFFFF), fondo(PIEZA, 10), null));
        b.setOnClickListener(v -> alTocar.run());
        return b;
    }

    void resaltar(Button b, boolean si) {
        b.setBackground(new RippleDrawable(ColorStateList.valueOf(0x40FFFFFF), fondo(si ? ACENTO : PIEZA, 10), null));
        b.setTextColor(si ? FONDO : CLARO);
    }

    EditText campo(String ayuda, String valor) {
        EditText e = new EditText(contexto);
        e.setHint(ayuda);
        e.setText(valor);
        e.setTextColor(CLARO);
        e.setHintTextColor(TENUE);
        e.setTextSize(16);
        // Texto sin sugerencias: hacen falta ~ ; : ! y las letras del hexadecimal.
        e.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        // En horizontal, el teclado no tiene que tapar todo con su propio campo.
        e.setImeOptions(android.view.inputmethod.EditorInfo.IME_FLAG_NO_EXTRACT_UI
                | android.view.inputmethod.EditorInfo.IME_ACTION_DONE);
        e.setSingleLine(true);
        e.setSelectAllOnFocus(true);
        return e;
    }

    LinearLayout columna() {
        LinearLayout l = new LinearLayout(contexto);
        l.setOrientation(LinearLayout.VERTICAL);
        return l;
    }

    /** Reparte el ancho en partes iguales. */
    LinearLayout fila(View... vistas) {
        LinearLayout l = new LinearLayout(contexto);
        l.setGravity(Gravity.CENTER_VERTICAL);
        for (View v : vistas) {
            LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1);
            p.setMargins(dp(2), dp(2), dp(2), dp(2));
            l.addView(v, p);
        }
        return l;
    }
}
