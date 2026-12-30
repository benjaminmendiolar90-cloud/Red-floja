#!/usr/bin/env python3
"""Compila ganchos.c y guarda el resultado en Ganchos.java. Necesita clang, lld y llvm."""
import os, re, subprocess, sys, tempfile

AQUI = os.path.dirname(os.path.abspath(__file__))
JAVA = f"{AQUI}/../src/main/java/app/lupa/core/Ganchos.java"
NOMBRES = ["hora", "hora_us", "cond", "cond_mono", "cond_reloj", "sem", "sem_mono", "sem_reloj", "dormir"]


def compilar(arq, extra):
    with tempfile.TemporaryDirectory() as t:
        with open(f"{t}/x.ld", "w") as f:
            f.write("SECTIONS { . = 0; .todo : { *(.estado) *(.text*) *(.rodata*) } /DISCARD/ : { *(.comment) *(.note*) *(.eh_frame*) *(.llvm*) } }")
        subprocess.run(["clang", f"--target={arq}-linux-gnu", "-Oz", "-ffreestanding", "-fno-builtin", "-fPIC", "-fomit-frame-pointer",
                        "-fno-stack-protector", "-fno-asynchronous-unwind-tables", "-fcf-protection=none" if arq == "x86_64" else "-mbranch-protection=none",
                        "-Wall", "-Wextra", "-Werror", *extra, "-c", f"{AQUI}/ganchos.c", "-o", f"{t}/x.o"], check=True)
        subprocess.run(["ld.lld", "-T", f"{t}/x.ld", "-e", "0", f"{t}/x.o", "-o", f"{t}/x.elf"], check=True)
        subprocess.run(["llvm-objcopy", "-O", "binary", f"{t}/x.elf", f"{t}/x.bin"], check=True)
        with open(f"{t}/x.bin", "rb") as f: datos = f.read()
        s = dict((n, int(d, 16)) for d, _, n in (l.split() for l in subprocess.run(
            ["llvm-nm", f"{t}/x.elf"], capture_output=True, text=True, check=True).stdout.splitlines()))
        assert s["estado"] == 0
        codigo = subprocess.run(["llvm-objdump", "-d", f"{t}/x.elf"], capture_output=True, text=True, check=True).stdout
        # Android reserva x18: ahí está la pila de protección de muchas bibliotecas. Pisarlo cierra el juego.
        assert arq != "aarch64" or not re.search(r"\b[xw]18\b", codigo), "el código usa x18"
        if "-v" in sys.argv: print(codigo)
    return datos, [s["ent_" + n] for n in NOMBRES], [s.get("puente_" + n, 0) for n in NOMBRES]


def main():
    s = ("package app.lupa.core;\n\n/** Generado por lupa/nativo/generar.py a partir de ganchos.c. No editar a mano. */\n"
         "final class Ganchos {\n    private Ganchos() { }\n")
    for nombre, arq, extra in (("ARM64", "aarch64", ["-ffixed-x18", "-mcmodel=tiny", "-mno-outline-atomics", "-mno-outline"]), ("X86_64", "x86_64", [])):
        datos, ent, pue = compilar(arq, extra)
        h = datos.hex(); print(nombre, len(datos), "bytes")
        lineas = " +\n".join(f'            "{h[i:i + 100]}"' for i in range(0, len(h), 100))
        s += (f"\n    static final int[] {nombre}_ENTRADAS = {{{', '.join(map(str, ent))}}};\n"
              f"    static final int[] {nombre}_PUENTES = {{{', '.join(map(str, pue))}}};\n"
              f"    static final String {nombre} =\n{lineas};\n")
    s += "}\n"
    with open(JAVA, "w") as f: f.write(s)


main()
