# Lupa RAM

Editor de memoria para Android con panel flotante: busca, edita y congela valores de otra app. Es un proyecto
original, con código, nombre, icono e interfaz propios; no está basado en el código de GameGuardian ni de otro editor.

**Necesita root.** Android no deja que una app lea la memoria de otra de ninguna otra forma. Desde Android 9.

## Qué hace

- **Buscar** por valor (`100`), rango (`90~110`), distinto (`!5`) o grupo (`100;200;300:512`: todos a menos de
  512 bytes). Acepta hexadecimal (`0x64`). Tipos: byte, word, dword, qword, float y double.
- **Valor desconocido:** guarda todo y después filtra por subió, bajó, cambió, igual, o subió/bajó una cantidad.
- **Editar** uno o todos los resultados, y **congelar** un valor (se reescribe cada 50 ms).
- **Speed:** cambia la velocidad del juego de 0,1x a 20x, en juegos de 64 bits (ver abajo).
- **Guardados**, **visor de memoria** en hexadecimal, elección de **zonas** y **pausa** de la app.

## Qué no hace

- No tiene scripts ni modo sin root.
- No se esconde de los sistemas antitrampas. En los juegos en línea los valores importantes están en el servidor.
- En float y double, la búsqueda es exacta: si en pantalla dice 100 pero por dentro es 100,3, usá `100~101`.
- Sólo encuentra valores alineados a su tamaño y que no estén cifrados.
- Las direcciones guardadas dejan de servir al cerrar la app.

## Speed: cómo funciona y a qué juegos sirve

El juego le pregunta la hora al sistema para saber cuánto avanzar. Speed le responde una hora que corre más rápido o
más lento, y corrige los plazos de las esperas para que no se trabe. Modos: «Sólo el juego» afecta al código nativo del
juego (Unity, Unreal, Cocos, Godot…); «Toda la app» también a los hechos en Java, con más riesgo de trabas.

No sirve para todos: no acelera juegos de 32 bits, los que llevan el tiempo en su servidor, los que avanzan un paso fijo
por cuadro ni los que toman el tiempo de los cuadros de la pantalla. Un juego que revisa su propio código puede cerrarse.

El código que entra en el juego está en `nativo/ganchos.c`. Si lo cambiás, corré `python3 lupa/nativo/generar.py`.

## Cómo está hecho

`app.lupa.core` es el motor y lo único que corre como root. La app lo inicia con `su` y le habla por entrada y
salida estándar. Lee y escribe `/proc/PID/mem`, sólo de apps (nunca de procesos del sistema) y no usa internet:
la app ni siquiera pide ese permiso.

## Compilar y probar

```
./gradlew :lupa:assembleRelease        # lupa/build/outputs/apk/release/lupa-release.apk
sudo python3 lupa/pruebas/motor.py     # el motor, contra un proceso real de Linux
sudo python3 lupa/pruebas/velocidad.py # speed, igual; en x86_64 o ARM de 64 bits
```

GitHub compila el APK y lo prueba en un Android virtual con `pruebas/android.py` (`.github/workflows/lupa.yml`).
