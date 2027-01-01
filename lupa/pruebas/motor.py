#!/usr/bin/env python3
"""Prueba el motor en Linux contra un proceso real. Uso (como root): python3 lupa/pruebas/motor.py"""
import os, subprocess, tempfile, time

RAIZ = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
ZONAS = "NATIVA,ANONIMA,DATOS,OTRA"


class Charla:
    def __init__(self, *orden):
        self.p = subprocess.Popen(orden, stdin=subprocess.PIPE, stdout=subprocess.PIPE, text=True, bufsize=1)

    def linea(self): return self.p.stdout.readline().rstrip("\n")
    def decir(self, t): self.p.stdin.write(t + "\n"); self.p.stdin.flush()
    def preguntar(self, t): self.decir(t); return self.linea()


class Motor(Charla):
    def respuesta(self):
        datos = []
        while True:
            l = self.linea()
            if l.startswith("- "): datos.append(l[2:].split("\t"))
            elif l.startswith("OK"): return l[3:], datos
            elif not l.startswith("%"): raise RuntimeError(l or "el motor se cerró")

    def pedir(self, *p): self.decir("\t".join(map(str, p))); return self.respuesta()
    def cuantos(self, *p): return int(self.pedir(*p)[0])
    def dirs(self): return [int(d[0], 16) for d in self.pedir("LISTAR", 0, 1000)[1]]

    def falla(self, *p):
        try: self.pedir(*p)
        except RuntimeError as e: return str(e)
        raise AssertionError(f"{p} tenía que fallar")


def estado(pid):
    with open(f"/proc/{pid}/stat") as f: return f.read().rsplit(")", 1)[1].split()[0]


def compilar(t):
    fuentes = [os.path.join(d, f) for d, _, fs in os.walk(f"{RAIZ}/src/main/java/app/lupa/core") for f in fs]
    subprocess.run(["javac", "-encoding", "UTF-8", "-Xlint:all,-serial", "-Werror", "--release", "11", "-d", f"{t}/clases", *fuentes], check=True)
    return f"{t}/clases"


def main():
    with tempfile.TemporaryDirectory() as t:
        subprocess.run(["gcc", "-O1", "-o", f"{t}/victima", f"{RAIZ}/pruebas/victima.c"], check=True)
        compilar(t)
        os.mkdir(f"{t}/tmp")
        juego = Charla(f"{t}/victima")

        def quieto(t):
            """Pide y espera a que el juego vuelva a dormirse: mientras tanto cambian sus datos de entrada y salida."""
            r = Charla.preguntar(juego, t)
            while not leyendo(): time.sleep(.002)
            return r

        def leyendo():
            # La primera columna es la llamada en curso: 0 en x86_64 y 63 en ARM son read().
            with open(f"/proc/{juego.p.pid}/syscall") as f: return f.read().split()[0] in ("0", "63")
        juego.preguntar = quieto
        vida, mana, oro, grupo, marcado = (int(x, 16) for x in juego.linea().split())
        m = Motor("java", "-Xmx256m", "-cp", f"{t}/clases", "app.lupa.core.Servidor", f"{t}/tmp", "--todos")
        m.respuesta()
        pid = juego.p.pid
        assert any(d[0] == str(pid) for d in m.pedir("PROCESOS")[1])
        assert "elegí una app" in m.falla("BUSCAR", "DWORD", ZONAS, "1")
        m.pedir("ABRIR", pid)

        # Perfiles: la huella sirve en otra ejecución del juego, y sin datos alrededor no se guarda.
        huella = m.pedir("HUELLA", "DWORD", f"{marcado:x}")[0]
        assert huella and m.pedir("HUELLA", "DWORD", f"{vida:x}")[0] == ""
        otro = Charla(f"{t}/victima")
        nuevo = int(otro.linea().split()[4], 16)
        m.pedir("ABRIR", otro.p.pid)
        assert int(m.pedir("UBICAR", huella)[0], 16) == nuevo
        otro.p.kill(); otro.p.wait()
        m.pedir("ABRIR", pid)

        # Exacta, edición y refinado.
        assert m.cuantos("BUSCAR", "DWORD", ZONAS, 987654) >= 1 and vida in m.dirs()
        juego.preguntar("vida 987000")
        assert m.cuantos("REFINAR", "VALOR", 987000) == 1 and m.dirs() == [vida]
        assert m.pedir("ESCRIBIR", "DWORD", f"{vida:x}", 4242)[0] == "4242"
        assert juego.preguntar("ver").startswith("4242 ")
        print("exacta, refinar y editar: bien")

        # Rango, qword, decimales, distinto.
        assert m.cuantos("BUSCAR", "DWORD", ZONAS, "4240~4244") >= 1 and vida in m.dirs()
        assert m.cuantos("REFINAR", "VALOR", "!4242") == len(m.dirs()) and vida not in m.dirs()
        m.pedir("BUSCAR", "QWORD", ZONAS, 5000000000123); assert oro in m.dirs()
        m.pedir("BUSCAR", "FLOAT", ZONAS, "12.3"); assert mana in m.dirs()
        juego.preguntar("mana 14.8")
        m.pedir("REFINAR", "SUBIO_POR", "2,5"); assert m.dirs() == [mana]
        assert m.cuantos("BUSCAR", "FLOAT", ZONAS, "3e9") == 1
        assert m.cuantos("REFINAR", "SUBIO_POR", "2,5") == 0, "un valor que no cambió no puede haber subido"
        print("rango, distinto, qword y float: bien")

        # Grupo a caballo de dos tramos; el valor suelto no entra.
        assert m.cuantos("BUSCAR", "DWORD", ZONAS, "710005;710001;710003:32") == 3
        assert m.dirs() == [grupo, grupo + 8, grupo + 16], m.dirs()
        assert m.cuantos("BUSCAR", "DWORD", ZONAS, "710001;710005:16") == 0
        assert m.cuantos("BUSCAR", "DWORD", ZONAS, "710001;710001:64") == 0
        print("grupo: bien")

        # Valor desconocido, sin límite de resultados.
        todos = m.cuantos("BUSCAR", "DWORD", ZONAS, "?")
        assert todos > (8 << 20) // 4
        assert m.cuantos("REFINAR", "SIGUE") > (8 << 20) // 4 - 100
        juego.preguntar("vida 4300"); m.pedir("REFINAR", "SUBIO"); assert vida in m.dirs()
        juego.preguntar("vida 4100"); m.pedir("REFINAR", "BAJO"); assert vida in m.dirs()
        m.pedir("REFINAR", "SIGUE"); assert vida in m.dirs()
        juego.preguntar("vida 4101"); m.pedir("REFINAR", "CAMBIO"); assert m.dirs() == [vida]
        print(f"desconocido ({todos} valores): bien")

        # Congelar y soltar.
        m.pedir("CONGELAR", "DWORD", f"{vida:x}", 999)
        juego.preguntar("vida 1"); time.sleep(.3)
        assert juego.preguntar("ver").startswith("999 ")
        m.pedir("SOLTAR", f"{vida:x}")
        juego.preguntar("vida 1"); time.sleep(.3)
        assert juego.preguntar("ver").startswith("1 ")
        print("congelar: bien")

        m.pedir("BUSCAR", "DWORD", ZONAS, "710001;710002;710003;710004;710005")
        assert m.pedir("ESCRIBIRTODO", 77)[0] == "5"
        assert [d[0] for d in m.pedir("LEER", *sum((["DWORD", f"{grupo + 4 * i:x}"] for i in range(5)), []))[1]] == ["77"] * 5
        assert m.pedir("VOLCAR", f"{grupo:x}", 16)[1][0][1] == "4D000000" * 4
        assert m.pedir("LEER", "DWORD", "10")[1] == [["?"]]
        print("editar todos y ver memoria: bien")

        for malo in (["BUSCAR", "BYTE", ZONAS, "256"], ["BUSCAR", "DWORD", ZONAS, "hola"], ["BUSCAR", "DWORD", ZONAS, "5~1"],
                     ["BUSCAR", "DWORD", ZONAS, "1;2:99999999"], ["BUSCAR", "FLOAT", ZONAS, "NaN"], ["LEER", "DWORD"], ["NADA"]):
            m.falla(*malo)
        assert m.cuantos("BUSCAR", "BYTE", ZONAS, "255") >= 0
        # Una cancelación a mitad de camino conserva la lista anterior.
        antes = m.cuantos("BUSCAR", "BYTE", ZONAS, "?")
        m.decir("REFINAR\tSIGUE"); assert m.linea().startswith("%"); m.decir("CANCELAR")
        try: m.respuesta(); print("  (terminó antes de cancelar)")
        except RuntimeError as e: assert "Cancelada" in str(e); assert int(m.pedir("LISTAR", 0, 1)[0]) == antes
        print("errores y cancelar: bien")

        # Si la app se cierra con el juego en pausa, el juego tiene que seguir.
        m.pedir("PAUSA"); time.sleep(.1); assert estado(pid) == "T"
        m.p.stdin.close(); m.p.wait(10); time.sleep(.1); assert estado(pid) != "T"
        assert not os.listdir(f"{t}/tmp")

        m = Motor("java", "-cp", f"{t}/clases", "app.lupa.core.Servidor", f"{t}/tmp")
        m.respuesta()
        if os.getuid() == 0: assert "sistema" in m.falla("ABRIR", pid)
        m.p.stdin.close()
        m = Motor("java", "-cp", f"{t}/clases", "app.lupa.core.Servidor", f"{t}/tmp", "--todos")
        m.respuesta(); m.pedir("ABRIR", pid)
        juego.p.kill(); juego.p.wait()
        assert "se cerró" in m.falla("BUSCAR", "DWORD", ZONAS, "1")
        m.p.stdin.close()
        print("pausa, cierre y procesos del sistema: bien")


if __name__ == "__main__": main()
