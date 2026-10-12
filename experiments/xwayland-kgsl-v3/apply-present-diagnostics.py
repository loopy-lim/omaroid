"""Add opt-in Present counters/no-direct-flip probe after apply.py (Xwayland 24.1.13).

Does not alter synchronization, buffer ownership, or default presentation behavior.
Usage: python3 apply-present-diagnostics.py /path/to/separate/source
"""
from pathlib import Path
import sys

root = Path(sys.argv[1]) / 'hw/xwayland'
path = root / 'xwayland-present.c'
source = path.read_text()
assert 'xwl_glamor_kgsl_v3_requested' in (root / 'xwayland-glamor.h').read_text(), 'apply base KGSL patch first'
assert 'LOOPY_KGSL_PRESENT_DIAGNOSTICS' not in source, 'diagnostic patch already applied'


def replace(old, new):
    global source
    assert source.count(old) == 1, ('preimage mismatch', old[:100])
    source = source.replace(old, new)


replace('#include <xwayland-config.h>', '''#include <xwayland-config.h>
#include <stdlib.h>
#include <string.h>
#include <inttypes.h>''')
replace('#include "xwayland-pixmap.h"', '''#include "xwayland-pixmap.h"
#ifdef XWL_HAS_GLAMOR
#include "xwayland-glamor.h"
#endif''')
replace('static DevPrivateKeyRec xwl_present_window_private_key;', '''/* Private diagnostic: no behavior change without explicit opt-in. */
static Bool
loopy_kgsl_present_probe(struct xwl_screen *screen, Bool no_flip)
{
#ifdef XWL_HAS_GLAMOR
    static int diagnostics = -1, disable_flip = -1;
    if (diagnostics < 0) {
        const char *d = getenv("LOOPY_KGSL_PRESENT_DIAGNOSTICS");
        const char *f = getenv("LOOPY_KGSL_NO_DIRECT_FLIP");
        diagnostics = d && strcmp(d, "1") == 0;
        disable_flip = f && strcmp(f, "1") == 0;
    }
    return diagnostics && (!no_flip || disable_flip) &&
           xwl_glamor_kgsl_v3_requested(screen);
#else
    return FALSE;
#endif
}

enum loopy_present_stage {
    LOOPY_REQUEST, LOOPY_NO_FLIP, LOOPY_COMMIT,
    LOOPY_FLIP_COMPLETE, LOOPY_RELEASE, LOOPY_COPY, LOOPY_STAGE_COUNT
};

static void
loopy_present_count(WindowPtr window, enum loopy_present_stage stage)
{
    static uint64_t counts[LOOPY_STAGE_COUNT];
    static const char *names[] = {
        "request", "no-flip", "commit", "flip-complete", "release", "copy"
    };
    uint64_t count;
    if (!window || !loopy_kgsl_present_probe(xwl_screen_get(window->drawable.pScreen), FALSE))
        return;
    count = ++counts[stage];
    /* At most 19 records per stage; no per-frame log growth. Counts are server-wide. */
    if (count <= 4 || (count <= 65536 && (count & (count - 1)) == 0))
        ErrorF("Loopy Present: %s=%" PRIu64 " window=%08" PRIx32
               " totals(request,no-flip,commit,flip-complete,release,copy)="
               "%" PRIu64 ",%" PRIu64 ",%" PRIu64 ",%" PRIu64 ",%" PRIu64 ",%" PRIu64 "\\n",
               names[stage], count, (uint32_t) window->drawable.id,
               counts[0], counts[1], counts[2], counts[3], counts[4], counts[5]);
}

static DevPrivateKeyRec xwl_present_window_private_key;''')
# Place the experimental rejection after xwl_window validation; use the normal copy fallback.
replace('''    xwl_present_maybe_set_reason(xwl_window, reason);

    if (!crtc)''', '''    xwl_present_maybe_set_reason(xwl_window, reason);

    if (loopy_kgsl_present_probe(xwl_window->xwl_screen, TRUE)) {
        loopy_present_count(present_window, LOOPY_NO_FLIP);
        return FALSE;
    }

    if (!crtc)''')
replace('''    wl_surface_commit(xwl_window->surface);

    if (!vblank->sync_flip)''', '''    wl_surface_commit(xwl_window->surface);
    loopy_present_count(present_window, LOOPY_COMMIT);

    if (!vblank->sync_flip)''')
replace('''    uint8_t mode = PresentCompleteModeFlip;

    DebugPresent''', '''    uint8_t mode = PresentCompleteModeFlip;

    loopy_present_count(window, LOOPY_FLIP_COMPLETE);
    DebugPresent''')
# Scope this edit to release callback, avoiding other vblank assignments.
a = source.index('static void\nxwl_present_buffer_release(void *data)')
b = source.index('\nstatic void\nxwl_present_msc_bump', a)
part = source[a:b]
old = '    vblank = &event->vblank;'
assert part.count(old) == 1
part = part.replace(old, old + '\n    loopy_present_count(vblank->window, LOOPY_RELEASE);')
source = source[:a] + part + source[b:]
replace('''        present_execute_copy(vblank, crtc_msc);
        assert(!vblank->queued);''', '''        present_execute_copy(vblank, crtc_msc);
        loopy_present_count(window, LOOPY_COPY);
        assert(!vblank->queued);''')
replace('''    uint32_t                    caps = xwl_screen->present_capabilities;
    struct xwl_present_event *event;

    if (!window_priv)''', '''    uint32_t                    caps = xwl_screen->present_capabilities;
    struct xwl_present_event *event;

    loopy_present_count(window, LOOPY_REQUEST);
    if (!window_priv)''')
path.write_text(source)
print('Applied bounded Present diagnostics; default behavior unchanged')
