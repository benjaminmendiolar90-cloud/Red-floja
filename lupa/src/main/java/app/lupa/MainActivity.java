package app.lupa;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/** Explica qué hace falta y abre el panel flotante. */
public final class MainActivity extends Activity {
    private Button boton;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        Estilo e = new Estilo(this);
        LinearLayout c = e.columna();
        c.setPadding(e.dp(24), e.dp(48), e.dp(24), e.dp(24));
        TextView titulo = e.texto(getString(R.string.app_name), 28, Estilo.CLARO);
        c.addView(titulo);
        TextView que = e.texto("Busca, edita y congela valores en la memoria de otra app.\n\n"
                + "• Necesita un teléfono con root.\n"
                + "• Usala con tus propias apps o con juegos sin conexión. En los juegos en línea, "
                + "los valores importantes están en el servidor y podrías perder la cuenta.\n"
                + "• Un valor mal cambiado puede cerrar la app o dañar su partida: guardá una copia antes.\n\n"
                + "Cómo se usa: abrí el panel, elegí la app, buscá el número que ves en pantalla, hacé que cambie "
                + "y tocá Refinar con el número nuevo hasta que queden pocos.", 16, Estilo.CLARO);
        que.setPadding(0, e.dp(16), 0, e.dp(24));
        c.addView(que);
        boton = e.boton("", this::seguir);
        c.addView(boton);
        ScrollView s = new ScrollView(this);
        s.setBackgroundColor(Estilo.FONDO);
        s.setFitsSystemWindows(true);
        s.addView(c);
        setContentView(s);
    }

    @Override protected void onResume() {
        super.onResume();
        boton.setText(Settings.canDrawOverlays(this) ? "Abrir panel flotante" : "Permitir mostrarse sobre otras apps");
    }

    private void seguir() {
        if (!Settings.canDrawOverlays(this)) {
            startActivity(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:" + getPackageName())));
            return;
        }
        if (Build.VERSION.SDK_INT >= 33) requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 1);
        startForegroundService(new Intent(this, PanelService.class));
    }
}
