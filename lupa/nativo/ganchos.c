/*
 * Lo único que corre dentro del juego. Reemplaza a las funciones de libc que dicen la hora y corrige los
 * plazos de las que esperan hasta una hora. Sólo lee su estado; lo escribe el motor desde afuera
 * (Acelerador.java). No usa libc ni memoria propia. Después de cambiarlo: python3 lupa/nativo/generar.py
 *
 * hora para el juego = hora real + extra;  extra = e0 + (monotónica - t0) * k / 65536;  k = (velocidad - 1) * 65536
 */
typedef long L;
typedef unsigned long U;
struct ts { L s, n; };

#define TRAMOS 12
struct turno { L t0, e0, k, n; U r[TRAMOS * 2]; };
/* Hay dos turnos: se escribe el que no se usa y después se cambia "cual". El nuevo rige desde t0, así que
   la hora nunca salta ni retrocede. "obra" cambia antes de pisar un turno: si un hilo quedó detenido mientras
   lo leía, se da cuenta y empieza de nuevo. */
struct estado { char magia[8]; int cual, version; L obra; struct turno t[2]; };

__attribute__((section(".estado"), used, visibility("hidden")))
const volatile struct estado estado = { "LUPAVEL", 0, 3, 0, {{0}} };

#if defined(__aarch64__)
#define NR_GETTIME 113
#define NR_TOD 169
static inline L sys2(L nr, L a, L b) {
    register L x8 __asm__("x8") = nr;
    register L x0 __asm__("x0") = a;
    register L x1 __asm__("x1") = b;
    __asm__ volatile("svc #0" : "+r"(x0) : "r"(x8), "r"(x1) : "memory", "cc");
    return x0;
}
/* La función original empieza con paciasp o bti; se conserva esa instrucción y se salta en la siguiente.
   Si era paciasp hay que deshacer la firma: se entra por el principio. Si no, por ent + 4. */
#define ENTRADA(f) __asm__(".text\n.balign 8\n.globl ent_" #f "\nent_" #f ":\n.inst 0xd50323bf\nb " #f "\n");
#elif defined(__x86_64__)
#define NR_GETTIME 228
#define NR_TOD 96
static inline L sys2(L nr, L a, L b) {
    L r;
    __asm__ volatile("syscall" : "=a"(r) : "a"(nr), "D"(a), "S"(b) : "rcx", "r11", "memory");
    return r;
}
#define ENTRADA(f) __asm__(".text\n.balign 16\n.globl ent_" #f "\nent_" #f ":\n.byte 0x0f,0x1f,0x40,0\njmp " #f "\n");
#endif

static inline const volatile struct turno *vigente(L ahora) {
    int c = __atomic_load_n(&estado.cual, __ATOMIC_ACQUIRE);
    const volatile struct turno *t = &estado.t[c];
    return ahora < t->t0 ? &estado.t[c ^ 1] : t;
}

static inline L mono(void) {
    struct ts t;
    sys2(NR_GETTIME, 1, (L)&t);
    return t.s * 1000000000 + t.n;
}

/* Partida en dos para que no desborde aunque pasen semanas. */
static inline L extra(const volatile struct turno *t, L ahora) {
    L d = ahora - t->t0, k = t->k;
    return t->e0 + (d >> 16) * k + (((d & 0xffff) * k) >> 16);
}

struct lectura { L ahora, extra, k; int dentro; };

/* La hora de este momento y cuánto hay que sumarle; dentro = la llamada viene del juego. */
static __attribute__((noinline)) void mirar(struct lectura *r, U desde) {
    L obra;
    do {
        obra = __atomic_load_n(&estado.obra, __ATOMIC_ACQUIRE);
        L m = mono();
        const volatile struct turno *t = vigente(m);
        r->ahora = m;
        r->k = t->k;
        r->extra = extra(t, m);
        r->dentro = 0;
        for (L i = 0, n = t->n; i < n && i < TRAMOS; i++) if (desde - t->r[2 * i] < t->r[2 * i + 1]) r->dentro = 1;
        __atomic_thread_fence(__ATOMIC_ACQUIRE);
    } while (obra != __atomic_load_n(&estado.obra, __ATOMIC_RELAXED));
}

static inline void normalizar(struct ts *t, L ns) {
    L s = ns / 1000000000, n = ns % 1000000000;
    if (n < 0) { n += 1000000000; s--; }
    t->s = s;
    t->n = n;
}

#define GANCHO __attribute__((used, noinline, visibility("hidden")))
#define DESDE ((U)__builtin_return_address(0))

GANCHO int hora(int reloj, struct ts *t) {
    L r = sys2(NR_GETTIME, reloj, (L)t);
    if (r) return -1;
    /* Real, monotónico, crudo, los dos aproximados y el de encendido; los de procesador quedan igual. */
    if ((unsigned)reloj > 7 || !(0xf3 >> reloj & 1)) return 0;
    struct lectura v;
    mirar(&v, DESDE);
    if (v.dentro) normalizar(t, (reloj == 1 ? v.ahora : t->s * 1000000000 + t->n) + v.extra);
    return 0;
}
ENTRADA(hora)

GANCHO int hora_us(struct ts *t, void *zona) {
    L r = sys2(NR_TOD, (L)t, (L)zona);
    if (r) return -1;
    if (!t) return 0;
    struct lectura v;
    mirar(&v, DESDE);
    if (v.dentro) {
        normalizar(t, (t->s * 1000000 + t->n) * 1000 + v.extra);
        t->n /= 1000;
    }
    return 0;
}
ENTRADA(hora_us)

/* Pasa un plazo en hora del juego a hora real. El reloj se deduce: la hora real va por 1.700 millones de
   segundos y la monotónica cuenta desde que se encendió el teléfono. */
static __attribute__((noinline)) void plazo(struct ts *real, const struct ts *juego, U desde) {
    struct lectura v;
    mirar(&v, desde);
    L c = v.ahora, fin = juego->s * 1000000000 + juego->n;
    *real = *juego;
    if (juego->s < 0 || juego->s > 9000000000 || !v.dentro) return;
    if (juego->s > 1000000000) {
        struct ts t;
        sys2(NR_GETTIME, 0, (L)&t);
        c = t.s * 1000000000 + t.n;
    }
    L falta = fin - c - v.extra;
    if (falta > 0) {
        L vel = v.k + 65536;
        falta = falta / vel * 65536 + falta % vel * 65536 / vel;
    }
    L r = c + falta;
    normalizar(real, r > 0 ? r : 0);
}

/* Acá el motor copia las primeras instrucciones de la función original y un salto a su continuación. */
#define PUENTE(f) __asm__(".text\n.balign 16\n.globl puente_" #f "\npuente_" #f ":\n.space 32, 0\n"); \
    extern L puente_##f(L, L, L, L) __attribute__((visibility("hidden")));
#define ESPERA(f, cual, si) PUENTE(f) \
    GANCHO L f(L a, L b, L c, L d) { \
        struct ts t; \
        if (cual && (si)) { plazo(&t, (const struct ts *)cual, DESDE); cual = (L)&t; } \
        return puente_##f(a, b, c, d); \
    } ENTRADA(f)

ESPERA(cond, c, 1)
ESPERA(cond_mono, c, 1)
ESPERA(cond_reloj, d, 1)
ESPERA(sem, b, 1)
ESPERA(sem_mono, b, 1)
ESPERA(sem_reloj, c, 1)
ESPERA(dormir, c, b & 1)
