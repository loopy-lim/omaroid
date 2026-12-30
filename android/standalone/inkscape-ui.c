#include <stddef.h>

extern void *dlsym(void *, const char *);
extern char *getenv(const char *);
extern int unsetenv(const char *);
extern int strcmp(const char *, const char *);
extern int strncmp(const char *, const char *, size_t);
extern size_t strlen(const char *);
extern void *fopen(const char *, const char *);
extern size_t fread(void *, size_t, size_t, void *);
extern int fclose(void *);
extern void *g_malloc(size_t);
extern void g_free(void *);
extern char *g_compute_checksum_for_data(int, const unsigned char *, size_t);
extern void *cairo_image_surface_create_from_png_stream(int (*)(void *, unsigned char *, unsigned), void *);
extern void cairo_surface_destroy(void *);
extern int cairo_image_surface_get_width(void *);
extern int cairo_image_surface_get_height(void *);
extern void *gdk_pixbuf_get_from_surface(void *, int, int, int, int);

static const struct { const char *file, *sha256; } assets[] = {
    {"resources/remove-color.png", "46ae9a9361a052feb9b4ba3e7f5c1091bd57ac684e8f0c965861573e389ec21f"},
    {"resources/canvas_ad.png", "597d90b3b8824b06519058766340d30e50666274b09e6b49139dfbf8d81833cb"},
    {"resources/canvas_aw.png", "eb2b1711ee188bbbb45779bbb7c56997b7b48ad3e309a814d79d4d92e308822d"},
    {"resources/canvas_cd.png", "393325a138e366164909541a5b60b24e36e002a6b98bb9d240e2eadd44f56788"},
    {"resources/canvas_cw.png", "574e90ba370e6853277df875545e0c6b445d1c44fb4b9dff10410f43d01dd3a3"},
    {"resources/canvas_sw.png", "3c037530aa9bb7a02f8d7de6188d0618146d5603cca2c0d38979f242c8719c3a"},
    {"../screens/start-splash.png", "ddae420a46631f2ee3d51836c7abf62e1d539dce269a086ffd0a646ab9e63ced"},
    {"../screens/start-support.png", "7fd05f92b4b17316977a87ef6a55936c89ae0977677610f74b1a79a02e24f726"},
    {"../screens/start-support-money.png", "647f2d838856fab86cd392c91b7baaa534b3f36054f8f2426a92c41bee5efde5"},
    {"../screens/start-support-time.png", "f86bce593f26b0e135f371a10f2379422f5ef9b44973895f573e741dea90fe2d"},
    {"../screens/start-welcome.png", "76152596a11b3f5209efecdb73ea4138cd0892b839f529a86401647284bbd620"},
};

typedef struct { const unsigned char *cursor; size_t remaining; } Source;

static int read_png(void *context, unsigned char *dst, unsigned count) {
    Source *src = context;
    if (count > src->remaining) return 10;
    __builtin_memcpy(dst, src->cursor, count);
    src->cursor += count;
    src->remaining -= count;
    return 0;
}

static void *load_asset(const char *path, const char *expected) {
    void *file = fopen(path, "rb");
    if (!file) return NULL;
    size_t limit = 256 * 1024;
    unsigned char *data = g_malloc(limit);
    Source src = {data, fread(data, 1, limit, file)};
    fclose(file);
    char *digest = g_compute_checksum_for_data(2, data, src.remaining);
    void *image = NULL;
    if (digest && !strcmp(digest, expected)) {
        void *surface = cairo_image_surface_create_from_png_stream(read_png, &src);
        image = gdk_pixbuf_get_from_surface(surface, 0, 0, cairo_image_surface_get_width(surface), cairo_image_surface_get_height(surface));
        cairo_surface_destroy(surface);
    }
    g_free(digest);
    g_free(data);
    return image;
}

__attribute__((constructor)) static void scope_to_editor(void) {
    unsetenv("LD_PRELOAD");
}

void *gdk_pixbuf_new_from_file(const char *path, void *error) {
    const char *root = getenv("OMAROID_INKSCAPE_UI");
    if (path && root && !strncmp(path, root, strlen(root))) {
        const char *file = path + strlen(root);
        for (size_t i = 0; i < sizeof(assets) / sizeof(assets[0]); i++) {
            if (strcmp(file, assets[i].file)) continue;
            void *image = load_asset(path, assets[i].sha256);
            if (image) return image;
            break;
        }
    }
    void *(*original)(const char *, void *) = dlsym((void *)-1, "gdk_pixbuf_new_from_file");
    return original(path, error);
}
