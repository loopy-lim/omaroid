"""Apply the opt-in KGSL / linux-dmabuf v3 compatibility experiment to Xwayland24.1.13."""
from pathlib import Path
import sys
root=Path(sys.argv[1])/'hw/xwayland'
def replace(name,old,new):
 p=root/name;s=p.read_text();assert s.count(old)==1,(name,'preimage mismatch');p.write_text(s.replace(old,new))
replace('xwayland-glamor.h','Bool xwl_glamor_init(struct xwl_screen *xwl_screen);','Bool xwl_glamor_init(struct xwl_screen *xwl_screen);\nBool xwl_glamor_kgsl_v3_requested(struct xwl_screen *xwl_screen);')
replace('xwayland-glamor.c','static Bool\nxwl_glamor_has_wl_interfaces(struct xwl_screen *xwl_screen)\n{', '''/* Android's patched compositor imports DMA-BUF v3 but has no wl_drm node.
 * This mode requires the scoped KGSL GBM/libdrm compatibility runtime. */
Bool
xwl_glamor_kgsl_v3_requested(struct xwl_screen *xwl_screen)
{
    const char *enabled = getenv("LOOPY_XWAYLAND_KGSL_V3");
    return enabled && strcmp(enabled, "1") == 0 &&
           !xwl_glamor_has_wl_drm(xwl_screen) && xwl_screen->dmabuf &&
           xwl_screen->dmabuf_protocol_version == 3;
}

static Bool
xwl_glamor_has_wl_interfaces(struct xwl_screen *xwl_screen)
{
    if (xwl_glamor_kgsl_v3_requested(xwl_screen))
        return TRUE;''')
replace('xwayland-glamor-gbm.c','static Bool\nxwl_glamor_gbm_init_main_dev(struct xwl_screen *xwl_screen)', '''static Bool
xwl_glamor_gbm_init_kgsl(struct xwl_screen *xwl_screen)
{
    struct xwl_gbm_private *xwl_gbm = xwl_gbm_get(xwl_screen);
    const char *path = "/dev/kgsl-3d0";
    struct stat st;
    drmDevice *device = NULL;
    char *name = NULL;
    int fd = open(path, O_RDWR | O_CLOEXEC);

    if (fd < 0 || fstat(fd, &st) < 0 || !S_ISCHR(st.st_mode) ||
        drmGetNodeTypeFromFd(fd) != DRM_NODE_RENDER ||
        drmGetDevice2(fd, 0, &device) != 0 || !device ||
        !(device->available_nodes & (1 << DRM_NODE_RENDER)) ||
        !device->nodes[DRM_NODE_RENDER] ||
        strcmp(device->nodes[DRM_NODE_RENDER], path) != 0 ||
        !(name = strdup(path))) {
        if (device)
            drmFreeDevice(&device);
        if (fd >= 0)
            close(fd);
        ErrorF("Loopy KGSL v3: verified KGSL GBM runtime unavailable\\n");
        return FALSE;
    }

    xwl_gbm->drm_fd = fd;
    xwl_gbm->device = device;
    xwl_gbm->device_name = name;
    xwl_gbm->fd_render_node = TRUE;
    ErrorF("Loopy KGSL v3: using checked KGSL device; EGL import and fences retained\\n");
    return TRUE;
}

static Bool
xwl_glamor_gbm_init_main_dev(struct xwl_screen *xwl_screen)''')
replace('xwayland-glamor-gbm.c','    drmDevice *main_dev;\n\n    while (!xwl_screen->default_feedback.feedback_done)', '''    drmDevice *main_dev;

    /* v3 has no feedback event. Never wait for one, including on failure. */
    if (xwl_glamor_kgsl_v3_requested(xwl_screen))
        return xwl_glamor_gbm_init_kgsl(xwl_screen);

    while (!xwl_screen->default_feedback.feedback_done)''')
# Bounded receipts identify real DRI3 imports without logging per video frame.
p=root/'xwayland-glamor-gbm.c';s=p.read_text();a=s.index('glamor_pixmap_from_fds(ScreenPtr');b=s.index('\nint\nglamor_egl_fds_from_pixmap',a);part=s[a:b];old='    return pixmap;';assert part.count(old)==1
part=part.replace(old,'''    if (xwl_glamor_kgsl_v3_requested(xwl_screen)) {
        static unsigned int receipts;
        if (receipts++ < 3)
            ErrorF("Loopy KGSL v3: DRI3 imported %ux%u modifier=%llu planes=%u\\n",
                   width, height, (unsigned long long)modifier, num_fds);
    }
    return pixmap;''');p.write_text(s[:a]+part+s[b:])
