#include <stddef.h>
#include <stdint.h>

uint64_t total_us(const uint32_t *samples, size_t count) {
    uint64_t total = 0;
    for (size_t i = 0; i < count; ++i) total += samples[i];
    return total;
}
