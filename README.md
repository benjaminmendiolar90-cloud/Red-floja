# Red Floja

App de Android para probar otras apps con mala conexión: retraso, variación, pérdida de paquetes,
límite de velocidad y cortes. Todo pasa dentro del teléfono: no hay servidores, cuentas, publicidad,
estadísticas ni código de terceros.

**Estado:** el motor de red está probado con tráfico real en Linux. La app se prueba en un Android
virtual antes de publicar cada versión (`pruebas/android.py`).

## Cómo obtener el APK

**Con una computadora:** abrí esta carpeta con Android Studio, conectá el teléfono y tocá Run.

**Con GitHub:** cada vez que cambia el código en `main`, GitHub compila la app y publica
`red-floja.apk` en la sección Releases del repositorio.

Cada compilación en GitHub usa una firma nueva, así que para actualizar hay que desinstalar la anterior.

## Botón flotante

Activalo en la pantalla principal. Tocar prende (ON) o apaga (OFF) la simulación, arrastrar lo mueve y
mantenerlo apretado abre Red Floja. Aparece mientras la simulación está en marcha.

## Cómo comprobar que no roba datos

1. **Conexiones.** Sólo `Engine.java` y `TcpConn.java` abren conexiones, y siempre hacia `target()`, que
   devuelve la dirección que pidió la app. Para buscarlas:
   `grep -rnE "\.connect\(|\.send\(|\.open\(" app/src/main/java`
2. **Dependencias.** `app/build.gradle` no tiene ninguna.
3. **Permisos.** Son cinco: internet, dos para seguir en segundo plano, notificaciones y mostrarse sobre
   otras apps. Los dos últimos son opcionales; el de mostrarse sobre otras apps es sólo para el botón
   flotante. No pide contactos, archivos, ubicación ni accesibilidad.
4. **En uso.** "Ver a dónde se conectaron las apps" lista cada dirección. Queda en memoria y se borra
   al volver a empezar.

Compilá siempre desde este código. Un APK que te pase otra persona puede no ser el mismo.

Red Floja no cifra ni oculta tu tráfico: no es una VPN de privacidad.

## Límites

- Las apps elegidas usan sólo IPv4 mientras está activa.
- No simula el comando `ping` (ICMP): esos paquetes se descartan.
- La búsqueda de nombres (DNS) usa la red normal, sin retraso.
- Al empezar o detener, las apps elegidas pueden reconectarse. Pausar y reanudar no corta nada.

Usala con apps y juegos propios o en pruebas. En partidas online contra otras personas puede
considerarse trampa.

## Pruebas del motor

En Linux, con Java 11 o posterior, Python 3.8 o posterior y permisos de root:

    javac -d /tmp/clases app/src/main/java/app/redfloja/core/*.java pruebas/Banco.java
    sudo python3 pruebas/probar.py /tmp/clases
