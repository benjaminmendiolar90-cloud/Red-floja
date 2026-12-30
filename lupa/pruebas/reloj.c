/* Un "juego" que mide el tiempo, para probar la velocidad. Responde por cada línea que recibe. */
#define _GNU_SOURCE
#include <errno.h>
#include <pthread.h>
#include <semaphore.h>
#include <stdio.h>
#include <string.h>
#include <sys/syscall.h>
#include <sys/time.h>
#include <time.h>
#include <unistd.h>

static long real(void) { struct timespec t; syscall(SYS_clock_gettime, CLOCK_MONOTONIC, &t); return t.tv_sec * 1000000000 + t.tv_nsec; }
/* Aparte, para que guarde a dónde volver en la pila de protección (x18) cuando se compila con ella. */
__attribute__((noinline)) static long juego(int c) { struct timespec t; clock_gettime(c, &t); return t.tv_sec * 1000000000 + t.tv_nsec; }
static long us(void) { struct timeval t; gettimeofday(&t, 0); return t.tv_sec * 1000000 + t.tv_usec; }
static struct timespec en(int c, long ms) {
    long n = juego(c) + ms * 1000000;
    return (struct timespec){ n / 1000000000, n % 1000000000 };
}
static volatile long atras, vueltas;

/* Llama sin parar mientras se instala y se cambia la velocidad: la hora nunca tiene que retroceder. */
static void *mirar(void *x) {
    long a = juego(CLOCK_MONOTONIC);
    for (;;) {
        long b = juego(CLOCK_MONOTONIC);
        if (b < a) { atras++; }
        a = b;
        vueltas++;
    }
    return x;
}

int main(void) {
    char l[64];
    pthread_t h;
    pthread_mutex_t m = PTHREAD_MUTEX_INITIALIZER;
    pthread_cond_t c = PTHREAD_COND_INITIALIZER, cm;
    pthread_condattr_t a;
    sem_t s;
    pthread_condattr_init(&a); pthread_condattr_setclock(&a, CLOCK_MONOTONIC); pthread_cond_init(&cm, &a);
    sem_init(&s, 0, 0);
    pthread_create(&h, 0, mirar, 0); pthread_create(&h, 0, mirar, 0);
    puts("listo"); fflush(stdout);
    while (fgets(l, sizeof l, stdin)) {
        long r = real();
        if (!strncmp(l, "medir", 5)) {
            long x = juego(CLOCK_MONOTONIC), y = juego(CLOCK_REALTIME), z = us(), w = juego(CLOCK_BOOTTIME);
            usleep(200000);
            double d = real() - r;
            printf("%.3f %.3f %.3f %.3f %ld %ld\n", (juego(CLOCK_MONOTONIC) - x) / d, (juego(CLOCK_REALTIME) - y) / d,
                   (us() - z) * 1000 / d, (juego(CLOCK_BOOTTIME) - w) / d, atras, vueltas);
        } else {
            /* Esperas de 400 ms en hora del juego: cuánto tardan de verdad. */
            struct timespec t;
            int e = 0;
            pthread_mutex_lock(&m);
            t = en(CLOCK_REALTIME, 400); e += pthread_cond_timedwait(&c, &m, &t) == ETIMEDOUT; long r1 = real();
            t = en(CLOCK_MONOTONIC, 400); e += pthread_cond_timedwait(&cm, &m, &t) == ETIMEDOUT; long r2 = real();
            pthread_mutex_unlock(&m);
            if (strstr(l, "dormir")) { t = en(CLOCK_MONOTONIC, 400); e += clock_nanosleep(CLOCK_MONOTONIC, TIMER_ABSTIME, &t, 0) == 0; }
            long r3 = real();
            long r4 = r3;
            if (strstr(l, "sem")) { t = en(CLOCK_REALTIME, 400); e += sem_timedwait(&s, &t) == -1 && errno == ETIMEDOUT; r4 = real(); }
            printf("%ld %ld %ld %ld %d\n", (r1 - r) / 1000000, (r2 - r1) / 1000000, (r3 - r2) / 1000000, (r4 - r3) / 1000000, e);
        }
        fflush(stdout);
    }
    return 0;
}
