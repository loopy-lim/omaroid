#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <time.h>
#include <unistd.h>
#include <xcb/xcb.h>

int main(void) {
    xcb_connection_t *c = xcb_connect(NULL, NULL);
    if (xcb_connection_has_error(c)) { fprintf(stderr, "conn err\n"); return 1; }
    xcb_screen_t *s = xcb_setup_roots_iterator(xcb_get_setup(c)).data;
    xcb_window_t w = xcb_generate_id(c);
    uint32_t mask = XCB_CW_BACK_PIXEL | XCB_CW_EVENT_MASK;
    uint32_t vals[2] = { s->black_pixel,
        XCB_EVENT_MASK_EXPOSURE | XCB_EVENT_MASK_STRUCTURE_NOTIFY | XCB_EVENT_MASK_VISIBILITY_CHANGE };
    xcb_create_window(c, 0, w, s->root, 10, 10, 200, 200, 1,
                      XCB_WINDOW_CLASS_INPUT_OUTPUT, s->root_visual, mask, vals);
    xcb_map_window(c, w);
    xcb_flush(c);
    const char *out = getenv("OUT");
    FILE *f = fopen(out ? out : "/dev/null", "a");
    time_t t0 = time(NULL);
    fprintf(f, "START %ld\n", (long)t0); fflush(f);
    while (time(NULL) - t0 < 90) {
        xcb_generic_event_t *e = xcb_wait_for_event(c);
        if (!e) break;
        uint8_t rt = e->response_type & 0x7f;
        if (rt == XCB_VISIBILITY_NOTIFY) {
            xcb_visibility_notify_event_t *v = (void*)e;
            fprintf(f, "VISIBILITY state=%d at %ld\n", v->state, (long)time(NULL));
            fflush(f);
        } else if (rt == XCB_EXPOSE) {
            fprintf(f, "EXPOSE at %ld\n", (long)time(NULL)); fflush(f);
        } else if (rt == XCB_UNMAP_NOTIFY || rt == XCB_MAP_NOTIFY) {
            fprintf(f, "MAP/UNMAP type=%d at %ld\n", rt, (long)time(NULL)); fflush(f);
        }
        free(e);
    }
    fprintf(f, "END %ld\n", (long)time(NULL)); fclose(f);
    return 0;
}
