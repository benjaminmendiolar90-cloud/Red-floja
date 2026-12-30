#!/usr/bin/env python3
"""Prueba Lupa RAM en un Android virtual con root. Uso: python3 android.py lupa.apk victima CARPETA_CAPTURAS

El su de las imágenes de prueba no acepta pedidos de las apps, así que se lo tapa con un puente hacia una
consola root que recibe la misma orden. Por eso acá se desactiva SELinux: sólo sirve en un emulador."""
import os, re, subprocess, sys, time

APK, VICTIMA, SALIDA = sys.argv[1:4]
P, T = "app.lupa", "/data/local/tmp"
os.makedirs(SALIDA, exist_ok=True)


def adb(*a, t=60): return subprocess.run(["adb", *a], capture_output=True, text=True, timeout=t)
def sh(c, t=60): return adb("shell", c, t=t).stdout.strip()


def foto(n):
    with open(f"{SALIDA}/{n}.png", "wb") as f:
        f.write(subprocess.run(["adb", "exec-out", "screencap", "-p"], capture_output=True, timeout=60).stdout)


def pantalla(): return sh(f"rm -f {T}/u.xml; uiautomator dump {T}/u.xml >/dev/null; cat {T}/u.xml")


def centro(patron, intentos=8):
    for _ in range(intentos):
        # El último: antes pueden estar la solapa o el campo con el mismo texto.
        m = re.findall(patron + r'[^>]*bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', pantalla())
        if m:
            a = list(map(int, m[-1]))
            return (a[0] + a[2]) // 2, (a[1] + a[3]) // 2
        time.sleep(1)
    foto("no-aparece")
    print("VEO", re.findall(r' text="([^"]+)"', pantalla()))
    print(sh("logcat -d -b crash; logcat -d -s LupaRAM | head -40"))
    raise SystemExit(f"FALLA: no aparece {patron}")


def tocar(texto, exacto=True):
    x, y = centro(f' text="{re.escape(texto)}' + ('"' if exacto else ""))
    sh(f"input tap {x} {y}"); time.sleep(1.5)


def escribir(valor):
    x, y = centro(r'class="android.widget.EditText"')
    sh(f"input tap {x} {y}"); time.sleep(1)
    sh("input keycombination 113 29"); sh(f"input text '{valor}'"); time.sleep(.5)


def bien(que, ok, detalle=""):
    print("OK   " if ok else "FALLA", que, detalle, flush=True)
    if not ok: foto("falla"); raise SystemExit(1)


adb("root"); time.sleep(3); adb("wait-for-device")
sh("setenforce 0; settings put global hide_error_dialogs 1; input keyevent 82")
r = adb("install", "-g", APK, t=180); bien("se instala", r.returncode == 0, r.stderr[-300:])
sh(f"appops set {P} SYSTEM_ALERT_WINDOW allow; logcat -c")
adb("push", VICTIMA, f"{T}/victima")
with open("/tmp/su", "w") as f: f.write(f'#!/system/bin/sh\n{{ echo "$2"; cat; }} | nc -U {T}/s.sock\n')
with open("/tmp/puente", "w") as f:
    f.write(f"while true; do rm -f {T}/s.sock; (sleep 1; chmod 777 {T}/s.sock) & "
            f"nc -s {T}/s.sock -U -l sh -c 'read -r c; eval \"$c\"'; done\n")
for f in ("su", "puente"): adb("push", f"/tmp/{f}", f"{T}/{f}")
sh(f"mkdir -p {T}/bin; mv {T}/su {T}/bin/su; chmod 755 {T}/victima {T}/bin {T}/bin/su")
juego = subprocess.Popen(["adb", "shell", f"su 10999 {T}/victima"], stdin=subprocess.PIPE, stdout=subprocess.PIPE, text=True, bufsize=1)
print("direcciones", juego.stdout.readline().strip())
puente = subprocess.Popen(["adb", "shell", f"sh {T}/puente"], stdin=subprocess.DEVNULL)
time.sleep(2)


def vida(orden="ver"):
    juego.stdin.write(orden + "\n"); juego.stdin.flush()
    return int(juego.stdout.readline().split()[0])


sh(f"am start -W -n {P}/.MainActivity"); time.sleep(2); foto("1-inicio")
# En estas imágenes las apps no pueden entrar en /system/xbin. Se la tapa con otra carpeta, sólo para la nuestra.
with open("/tmp/montar", "w") as f: f.write(f"mount --bind {T}/bin /system/xbin\n")
adb("push", "/tmp/montar", f"{T}/montar")
r = adb("shell", f"nsenter -t $(pidof {P}) -m sh {T}/montar"); bien("pone el su de prueba", r.returncode == 0, r.stderr)
tocar("Abrir panel flotante"); sh("input keyevent HOME"); time.sleep(2); foto("2-lupa")


def ventana():
    """Lo que dice Android de la ventana de la lupa; vacío si no existe."""
    d = sh("dumpsys window windows"); i = d.find("LupaBoton}")
    return d[i:].split("Window #")[0] if i >= 0 else ""


def lupa():
    """¿Está la lupa en pantalla?"""
    v = ventana(); return "isOnScreen=true" in v and "isVisible=true" in v


def esperar_lupa(s):
    for _ in range(s):
        if lupa(): return True
        time.sleep(1)
    return False


def detalle():
    return f"proceso {sh(f'pidof {P}') or 'ninguno'}; " + "; ".join(
        l.strip() for l in ventana().splitlines() if re.search(r"isOnScreen|isVisible|Hidden|mHasSurface|frame=|mViewVisibility", l))


# Como al abrir un juego: otra app encima, pantalla girada y Android cerrando la nuestra para liberar memoria.
sh("settings put system accelerometer_rotation 0")
bien("la lupa aparece", esperar_lupa(5), detalle())
sh("monkey -p com.google.android.documentsui -c android.intent.category.LAUNCHER 1"); time.sleep(4); foto("2-otra-app")
bien("sigue con otra app encima", esperar_lupa(5), detalle())
sh("cmd window user-rotation lock 1"); time.sleep(3)
print("     pantalla:", re.findall(r"cur=\S+", sh("dumpsys window displays"))[:1], flush=True); foto("2-girada")
bien("sigue con la pantalla girada", esperar_lupa(5), detalle())
sh("am start -W -a android.settings.SETTINGS"); time.sleep(3); foto("2-ajustes")
print("     sobre Ajustes (puede ocultarla):", lupa(), detalle(), flush=True)
sh("monkey -p com.google.android.documentsui -c android.intent.category.LAUNCHER 1"); time.sleep(3)
bien("después de Ajustes, vuelve a verse", esperar_lupa(5), detalle())
viejo = sh(f"pidof {P}"); sh(f"kill -9 {viejo}"); time.sleep(1)
bien("si el sistema la cierra, vuelve sola", esperar_lupa(40) and sh(f"pidof {P}") not in ("", viejo))
sh(f"cmd window user-rotation lock 0; am start -W -n {P}/.MainActivity"); time.sleep(2); foto("2-cierre")
bien("muestra el motivo del cierre", "Último cierre" in pantalla())
r = adb("shell", f"nsenter -t $(pidof {P}) -m sh {T}/montar"); bien("repone el su de prueba", r.returncode == 0, r.stderr)
sh("input keyevent HOME"); time.sleep(2)
d = sh("dumpsys window windows"); d = d[d.index("LupaBoton}"):]
a = list(map(int, re.search(r"frame=\[(\d+),(\d+)\]\[(\d+),(\d+)\]", d).groups()))
sh(f"input tap {(a[0] + a[2]) // 2} {(a[1] + a[3]) // 2}"); time.sleep(4); foto("3-apps")
for _ in range(15):
    if f"{T}/victima" in pantalla(): break
    sh("input swipe 540 1700 540 700 300"); time.sleep(.5)
tocar(f"{T}/victima"); foto("4-buscar")
escribir(vida()); tocar("Buscar"); time.sleep(3)
foto("5-resultados")
bien("busca", "resultados" in pantalla())
vida("vida 986123"); escribir(986123); tocar("Refinar"); time.sleep(2); foto("6-refinado")
bien("queda uno solo", '"1 resultados' in pantalla())
tocar("986123"); escribir(555); foto("7-editar"); tocar("Cambiar"); time.sleep(2)
bien("cambia el valor", vida() == 555, str(vida()))
tocar("555"); escribir(777); tocar("Congelar"); time.sleep(1); vida("vida 3"); time.sleep(1)
bien("congela", vida() == 777, str(vida()))
tocar("Guardados"); time.sleep(1); foto("8-guardados")
tocar("Descongelar"); vida("vida 3"); time.sleep(1); bien("descongela", vida() == 3)
x, y = centro(r' text="3"'); sh(f"input tap {x} {y}"); time.sleep(1.5); tocar("Ver memoria"); time.sleep(1); foto("9-memoria")
bien("muestra la memoria", "Tocá una fila" in pantalla())
tocar("Speed"); tocar("3x"); time.sleep(1); foto("10-speed")
bien("cambia la velocidad", "Velocidad: 3x" in pantalla())
tocar("1x"); bien("vuelve a la normal", "Velocidad: 1x" in pantalla() and vida() == 3)
tocar("Pausar"); time.sleep(1)
def dormido(): return sh("grep State /proc/$(pidof victima)/status")
bien("pausa", "stopped" in dormido(), dormido())
tocar("Salir"); time.sleep(3)
bien("al salir, la app pausada sigue", "stopped" not in dormido(), dormido())
bien("no queda el motor como root", "app.lupa.core" not in sh("ps -A -o ARGS"))
log = sh("logcat -d -b crash"); bien("ningún cierre inesperado", P not in log, log[-1500:])
puente.kill(); juego.kill()
