#!/usr/bin/env python3
"""Prueba el control de velocidad.
  En Linux (x86_64 o ARM de 64 bits, como root):  python3 lupa/pruebas/velocidad.py
  Con la libc de Android en un Linux ARM:        python3 lupa/pruebas/velocidad.py --raiz CARPETA   (con CARPETA/reloj)
  En un Android con adb root:                     python3 lupa/pruebas/velocidad.py lupa.apk reloj"""
import os, platform, random, signal, subprocess, sys, tempfile, threading, time
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import motor
from motor import Charla, Motor, RAIZ


def cerca(v, f): return abs(v - f) < .08 * f + .02


def probar(juego, abrir, pid, android):
    def medir(f, que="juego"):
        v = list(map(float, juego.preguntar("medir").split())); print("  ", que, f, v, flush=True)
        # En glibc, gettimeofday no pasa por libc: ahí no se mide.
        assert all(cerca(x, f) for i, x in enumerate(v[:4]) if android or i != 2), v
        assert v[4] == 0, "la hora retrocedió"

    def esperas(f, avisos):
        # En x86 puede quedar alguna sin desviar (depende de cómo empiece la función): ésa no se mide.
        hay = [True, True, "clock_nanosleep" not in avisos, "sem_timedwait" not in avisos]
        orden = "esperar" + " dormir" * hay[2] + " sem" * hay[3]
        v = list(map(int, juego.preguntar(orden).split())); print("   esperas", f, v, flush=True)
        assert v[4] == sum(hay) and all(abs(x - 400 / f) < 60 for x, h in zip(v, hay) if h), v

    m = abrir(); m.pedir("ABRIR", pid); medir(1)
    avisos = m.pedir("VELOCIDAD", 3, "JUEGO")[0]; print("   sin desviar:", avisos or "ninguna")
    assert "pthread_cond" not in avisos and (platform.machine() != "aarch64" or not avisos)
    time.sleep(.15); medir(3); esperas(3, avisos)
    m.pedir("VELOCIDAD", "0,5", "JUEGO"); time.sleep(.15); medir(.5); esperas(.5, avisos)
    m.pedir("VELOCIDAD", 10, "TODO"); time.sleep(.15); medir(10, "todo"); esperas(10, avisos)
    for i in range(40): m.pedir("VELOCIDAD", 1 + i % 5, "TODO" if i % 2 else "JUEGO")
    m.pedir("VELOCIDAD", 2, "JUEGO"); time.sleep(.15); medir(2)
    for malo in ("0", "8001", "-1", "NaN", "hola"): m.falla("VELOCIDAD", malo, "JUEGO")
    medir(2)
    # Al cerrar la app el juego vuelve a su velocidad; al reabrirla se reutiliza lo instalado.
    m.p.stdin.close(); m.p.wait(15); time.sleep(.15); medir(1); esperas(1, avisos)
    m = abrir(); m.pedir("ABRIR", pid); m.pedir("PAUSA"); m.pedir("VELOCIDAD", 4, "JUEGO"); m.pedir("SEGUIR")
    time.sleep(.15); medir(4); m.p.stdin.close(); m.p.wait(15)


def sobrecarga(juego, abrir, pid):
    """Cambios seguidos mientras el motor y el juego se detienen al azar, como en un teléfono muy cargado."""
    m = abrir(); m.pedir("ABRIR", pid); m.pedir("VELOCIDAD", 2, "JUEGO")
    fin = time.time() + 12

    def molestar(p):
        while time.time() < fin:
            time.sleep(random.uniform(0, .03)); os.kill(p, signal.SIGSTOP)
            time.sleep(random.uniform(.005, .05)); os.kill(p, signal.SIGCONT)
    hilos = [threading.Thread(target=molestar, args=(p,)) for p in (m.p.pid, pid)]
    for h in hilos: h.start()
    n = 0
    while time.time() < fin: m.pedir("VELOCIDAD", random.choice((.1, 1, 5, 20)), "JUEGO"); n += 1
    for h in hilos: h.join()
    v = juego.preguntar("medir").split(); print("   sobrecarga:", n, "cambios,", v[4], "retrocesos", flush=True)
    assert n > 20 and v[4] == "0", "la hora retrocedió"
    m.p.stdin.close(); m.p.wait(15)


def linux(raiz=None):
    with tempfile.TemporaryDirectory() as t:
        clases = motor.compilar(t)
        if not raiz: subprocess.run(["gcc", "-O2", "-o", f"{t}/reloj", f"{RAIZ}/pruebas/reloj.c", "-Wl,--no-as-needed", "-lpthread", "-lm", "-lstdc++", "-lgcc_s", "-lz"], check=True)
        juego = Charla("chroot", raiz, "/reloj") if raiz else Charla(f"{t}/reloj"); assert juego.linea() == "listo"

        def abrir():
            m = Motor("java", "-cp", clases, "app.lupa.core.Servidor", t, "--todos"); m.respuesta(); return m
        probar(juego, abrir, juego.p.pid, bool(raiz))
        sobrecarga(juego, abrir, juego.p.pid)
        juego.p.kill()


def android(apk, reloj):
    T = "/data/local/tmp"
    sh = lambda c: subprocess.run(["adb", "shell", c], capture_output=True, text=True).stdout.strip()
    subprocess.run(["adb", "push", apk, f"{T}/v.apk"], check=True, stdout=subprocess.DEVNULL)
    subprocess.run(["adb", "push", reloj, f"{T}/reloj"], check=True, stdout=subprocess.DEVNULL)
    sh(f"chmod 755 {T}/reloj")
    juego = Charla("adb", "shell", f"su 10998 {T}/reloj"); assert juego.linea() == "listo"

    def abrir():
        m = Motor("adb", "shell", f"CLASSPATH={T}/v.apk exec app_process /system/bin app.lupa.core.Servidor {T}"); m.respuesta(); return m
    probar(juego, abrir, sh("pidof reloj"), True)
    sh("pkill reloj")

    # Una app de verdad: tiene que seguir viva y respondiendo con todo su proceso acelerado.
    A = "com.google.android.documentsui"
    sh(f"am force-stop {A}; logcat -c; monkey -p {A} -c android.intent.category.LAUNCHER 1"); time.sleep(5)
    pid = sh(f"pidof {A}"); assert pid, "no abrió la app de prueba"
    m = abrir(); m.pedir("ABRIR", pid)
    for v, modo in ((3, "TODO"), (0.5, "TODO"), (5, "TODO")):
        print("   app real", v, "sin desviar:", m.pedir("VELOCIDAD", v, modo)[0] or "ninguna", flush=True)
        for _ in range(4): sh("input swipe 540 1600 540 600 200; input swipe 540 600 540 1600 200")
        time.sleep(2)
    m.p.stdin.close(); m.p.wait(15); sh("input tap 540 1200"); time.sleep(6)
    assert sh(f"pidof {A}") == pid, "la app se cerró: " + sh("logcat -d -b crash | tail -40")
    assert "ANR in" not in sh("logcat -d -s ActivityManager"), "la app dejó de responder"


raiz = sys.argv[2] if sys.argv[1:2] == ["--raiz"] else None
if raiz or len(sys.argv) == 1: linux(raiz)
else: android(*sys.argv[1:])
print("velocidad:", platform.machine(), " ".join(sys.argv[1:]), "bien")
