/* Exercise the real public renderer API and GLES pixels, without mock GL calls. */
#include <errno.h>
#include <stdio.h>
#include <stdint.h>
#include <stdlib.h>
#include <string.h>
#include <sys/uio.h>
#include <epoxy/gl.h>
#include "virglrenderer.h"
#include "virgl_hw.h"
#include "virgl_protocol.h"
#include "pipe/p_defines.h"

static void fence(void *cookie, uint32_t id) { (void)cookie; (void)id; }
static uint32_t bits(float value) { uint32_t result; memcpy(&result, &value, 4); return result; }

static int clear(uint32_t context, float red, float green, float blue)
{
   uint32_t command[] = {VIRGL_CMD0(VIRGL_CCMD_CLEAR, 0, VIRGL_OBJ_CLEAR_SIZE),
                        PIPE_CLEAR_COLOR0, bits(red), bits(green), bits(blue), bits(1), 0, 0, 0};
   return virgl_renderer_submit_cmd(command, context, sizeof(command) / 4);
}

static int target(uint32_t context, uint32_t resource)
{
   struct virgl_renderer_resource_create_args args = {
      .handle = resource, .target = PIPE_TEXTURE_2D, .format = VIRGL_FORMAT_R8G8B8A8_UNORM,
      .bind = VIRGL_BIND_RENDER_TARGET | VIRGL_BIND_SAMPLER_VIEW,
      .width = 16, .height = 16, .depth = 1, .array_size = 1
   };
   int result = virgl_renderer_resource_create(&args, NULL, 0);
   if (result) return result;
   virgl_renderer_ctx_attach_resource(context, resource);
   uint32_t command[] = {
      VIRGL_CMD0(VIRGL_CCMD_CREATE_OBJECT, VIRGL_OBJECT_SURFACE, VIRGL_OBJ_SURFACE_SIZE),
      1, resource, VIRGL_FORMAT_R8G8B8A8_UNORM, 0, 0,
      VIRGL_CMD0(VIRGL_CCMD_SET_FRAMEBUFFER_STATE, 0, VIRGL_SET_FRAMEBUFFER_STATE_SIZE(1)),
      1, 0, 1
   };
   return virgl_renderer_submit_cmd(command, context, sizeof(command) / 4);
}

static int pixels(uint32_t context, uint32_t resource)
{
   unsigned char rgba[4] = {0};
   struct iovec iov = {.iov_base = rgba, .iov_len = sizeof(rgba)};
   struct virgl_box box = {.x = 0, .y = 0, .z = 0, .w = 1, .h = 1, .d = 1};
   int result = virgl_renderer_transfer_read_iov(resource, context, 0, 4, 0, &box, 0, &iov, 1);
   if (result || memcmp(rgba, (unsigned char[]){51, 102, 153, 255}, 4)) {
      fprintf(stderr, "readback result=%d rgba=%u,%u,%u,%u\n", result, rgba[0], rgba[1], rgba[2], rgba[3]);
      return 1;
   }
   return 0;
}

int main(int argc, char **argv)
{
   if (argc != 2) return 2;
   struct virgl_renderer_callbacks callbacks = {.version = 1, .write_fence = fence};
   int result = virgl_renderer_init(&callbacks, VIRGL_RENDERER_USE_EGL |
       VIRGL_RENDERER_USE_SURFACELESS | VIRGL_RENDERER_USE_GLES, &callbacks);
   if (result) { fprintf(stderr, "renderer init=%d\n", result); return 2; }
   printf("host renderer=%s version=%s\n", glGetString(GL_RENDERER), glGetString(GL_VERSION));
   if (virgl_renderer_context_create(1, 1, "A") || target(1, 1) || clear(1, 0, 1, 0)) return 2;
   GLint before, after;
   glGetIntegerv(GL_DRAW_FRAMEBUFFER_BINDING, &before);
   if (!strcmp(argv[1], "caps")) {
      union virgl_caps caps;
      virgl_renderer_fill_caps(2, 1, &caps);
   } else if (!strcmp(argv[1], "create")) {
      if (virgl_renderer_context_create(2, 1, "B")) return 2;
   } else if (!strcmp(argv[1], "repeat")) {
      for (uint32_t id = 2; id < 10; ++id) {
         union virgl_caps caps;
         virgl_renderer_fill_caps(2, 1, &caps);
         if (virgl_renderer_context_create(id, 1, "B") || target(id, id) || clear(id, .2f, .4f, .6f) || pixels(id, id)) return 1;
         virgl_renderer_context_destroy(id);
         virgl_renderer_resource_unref(id);
         if (clear(1, .2f, .4f, .6f) || pixels(1, 1)) return 1;
      }
   } else return 2;
   glGetIntegerv(GL_DRAW_FRAMEBUFFER_BINDING, &after);
   result = clear(1, .2f, .4f, .6f);
   printf("case=%s framebuffer-before=%d after-boundary=%d clear-result=%d\n", argv[1], before, after, result);
   int failed = result != 0 || pixels(1, 1);
   if (!strcmp(argv[1], "create")) virgl_renderer_context_destroy(2);
   virgl_renderer_context_destroy(1);
   virgl_renderer_resource_unref(1);
   virgl_renderer_cleanup(&callbacks);
   printf("case=%s pixels=%s\n", argv[1], failed ? "FAIL" : "51,102,153,255 PASS");
   return failed ? 1 : 0;
}
