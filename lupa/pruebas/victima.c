/* Un "juego" de mentira para probar el motor. Obedece pedidos por la entrada estándar. */
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/mman.h>

int main(void) {
    char l[128], que[32];
    double v;
    size_t n = 8 << 20;
    char *z = mmap(0, n + 4096, PROT_READ | PROT_WRITE, MAP_PRIVATE | MAP_ANONYMOUS, -1, 0);
    mprotect(z + n, 4096, PROT_NONE);
    int32_t *vida = (int32_t *)(z + 40000);
    float *mana = (float *)(z + 50000);
    int64_t *oro = (int64_t *)(z + 60000);
    /* Este grupo cruza el límite de 1 MB en el que el motor corta la lectura. */
    int32_t *grupo = (int32_t *)(z + (1 << 20) - 8);
    *vida = 987654; *mana = 12.3f; *oro = 5000000000123LL;
    for (int i = 0; i < 5; i++) grupo[i] = 710001 + i;
    *(float *)(z + 70000) = 3e9f; /* enorme y fijo: no "sube" aunque el redondeo sea grande */
    *(int32_t *)(z + (3 << 20)) = 710001; /* suelto: no forma grupo */
    /* Un valor rodeado de datos propios, para reconocerlo al volver a abrir. */
    int32_t *marcado = (int32_t *)(z + (5 << 20));
    for (int i = -16; i <= 16; i++) marcado[i] = 0x5eed0000 + 7 * i;
    *marcado = 31;
    printf("%p %p %p %p %p\n", (void *)vida, (void *)mana, (void *)oro, (void *)grupo, (void *)marcado);
    fflush(stdout);
    while (fgets(l, sizeof l, stdin)) {
        if (sscanf(l, "%31s %lf", que, &v) == 2) {
            if (!strcmp(que, "vida")) *vida = (int32_t)v;
            if (!strcmp(que, "mana")) *mana = (float)v;
        }
        printf("%d %.4f %lld\n", *vida, *mana, (long long)*oro);
        fflush(stdout);
    }
    return 0;
}
