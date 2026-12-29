#include <stddef.h>
#include <stdint.h>

size_t late_frames(const uint32_t *samples, size_t count, uint32_t budget) {
    size_t late = 0;
    for (size_t i = 0; i < count; ++i) late += samples[i] > budget;
    return late;
}
