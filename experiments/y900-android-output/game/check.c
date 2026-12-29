#define main relay_client
#include "game.c"
#undef main
#include <assert.h>

static uint32_t sample(int x, int y) {
    return pixels[y * width + x];
}

int main(void) {
    width = 963;
    height = 643;
    init_gpu(1);
    init_shader();
    init_output();
    struct frame f = {.width = width, .height = height};
    update(&f, 0);
    render(&f, VK_NULL_HANDLE);
    assert(sample(width / 2, height / 10) == 0xff18e4bc);
    assert(sample(width / 2, height * 84 / 100) == 0xff21386e);
    int left = width / 2 - (int)(.4 * (.60 + .47 * .23) * height);
    assert(sample(left, height * 23 / 100) == 0xfffff7bf);
    key(NULL, NULL, 0, 0, 30, 1);
    key(NULL, NULL, 0, 0, 105, 1);
    update(&f, SECOND);
    render(&f, VK_NULL_HANDLE);
    assert(sample(width / 2, height / 10) == 0xffff6048);
    assert(sample(width / 2, height * 84 / 100) != 0xff21386e);
    assert(f.score == 10 && f.lane == -2);
    update(&f, SECOND + 1);
    assert(f.score == 10);
    key(NULL, NULL, 0, 0, 19, 1);
    update(&f, 0);
    assert(f.score == 0 && f.lane == 0);
    test = 1;
    for (int i = 0; i < 420; i++) {
        update(&f, SECOND * i / 60);
        assert(f.mine != f.target && f.mine >= -2 && f.mine <= 2);
    }
    assert(f.score == 50);
    shutdown_gpu();
    puts("Photon Relay: marker, ship, gold, controls and score passed");
}
