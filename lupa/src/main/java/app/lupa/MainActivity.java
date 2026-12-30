package app.lupa;

import android.Manifest;
import android.app.Activity;
import android.app.ActivityManager;
import android.app.ApplicationExitInfo;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.text.DateFormat;
import java.util.Date;
import java.util.List;

/** Explica qué hace falta y abre el panel flotante. */
public final class MainActivity extends Activity {
    private Button boton;
    private TextView cierre;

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
        TextView ayuda = e.texto("Si la lupa desaparece al abrir un juego, permití que Lupa RAM siga en segundo plano: "
                + "tocá el botón y elegí Batería > Sin restricciones.", 14, Estilo.TENUE);
        ayuda.setPadding(0, e.dp(24), 0, e.dp(8));
        c.addView(ayuda);
        c.addView(e.boton("Abrir ajustes de Lupa RAM", () -> {
            try {
                startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + getPackageName())));
            } catch (ActivityNotFoundException x) {
                // Este teléfono no tiene esa pantalla.
            }
        }));
        cierre = e.texto("", 14, Estilo.TENUE);
        cierre.setTextIsSelectable(true);
        cierre.setPadding(0, e.dp(16), 0, 0);
        c.addView(cierre);
        ScrollView s = new ScrollView(this);
        s.setBackgroundColor(Estilo.FONDO);
        s.setFitsSystemWindows(true);
        s.addView(c);
        setContentView(s);
    }

    @Override protected void onResume() {
        super.onResume();
        boton.setText(Settings.canDrawOverlays(this) ? "Abrir panel flotante" : "Permitir mostrarse sobre otras apps");
        cierre.setText(ultimoCierre());
    }

    /** Por qué terminó la app la última vez, según Android. Sirve para saber qué pasó si la lupa desapareció. */
    private String ultimoCierre() {
        if (Build.VERSION.SDK_INT < 30) return "";
        List<ApplicationExitInfo> l = getSystemService(ActivityManager.class).getHistoricalProcessExitReasons(null, 0, 1);
        if (l.isEmpty()) return "";
        ApplicationExitInfo i = l.get(0);
        String m;
        switch (i.getReason()) {
            case ApplicationExitInfo.REASON_LOW_MEMORY: m = "faltaba memoria"; break;
            case ApplicationExitInfo.REASON_CRASH:
            case ApplicationExitInfo.REASON_CRASH_NATIVE: m = "error de Lupa RAM"; break;
            case ApplicationExitInfo.REASON_ANR: m = "Lupa RAM dejó de responder"; break;
            case ApplicationExitInfo.REASON_SIGNALED: m = "la cerró el sistema"; break;
            case ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE: m = "ahorro de batería"; break;
            case ApplicationExitInfo.REASON_USER_REQUESTED: m = "la cerraste vos o el limpiador del teléfono"; break;
            case ApplicationExitInfo.REASON_PERMISSION_CHANGE: m = "cambió un permiso"; break;
            default: m = "otro motivo";
        }
        return "Último cierre: " + m + " (" + DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(new Date(i.getTimestamp()))
                + ", código " + i.getReason() + "/" + i.getStatus() + (i.getDescription() == null ? "" : ", " + i.getDescription()) + ")";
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
