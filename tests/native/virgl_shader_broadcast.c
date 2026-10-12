/* Run the real TGSI -> GLSL translator without a GPU context. */
#include <stdarg.h>
#include <stdio.h>
#include <string.h>
#include "tgsi/tgsi_text.h"
#include "vrend_shader.h"

/* Only diagnostics are replaced; parsing and translation remain upstream. */
void virgl_logv(enum virgl_log_level_flags level, const char *fmt, va_list args)
{
   (void)level;
   vfprintf(stderr, fmt, args);
}

static int check_fragment(bool gles, bool broadcast, bool dual, int buffers)
{
   char text[512];
   snprintf(text, sizeof(text),
            "FRAG\n%sDCL OUT[0], COLOR\n%sDCL CONST[0]\n"
            "DCL TEMP[0..3]\nMOV OUT[0], CONST[0]\n%sEND\n",
            broadcast ? "PROPERTY FS_COLOR0_WRITES_ALL_CBUFS 1\n" : "",
            dual && !broadcast ? "DCL OUT[1], COLOR[1]\n" : "",
            dual && !broadcast ? "MOV OUT[1], CONST[0]\n" : "");
   struct tgsi_token tokens[128] = {0};
   struct vrend_shader_cfg cfg = {.use_gles = gles, .glsl_version = gles ? 320 : 430,
                                  .has_dual_src_blend = dual, .max_draw_buffers = buffers};
   struct vrend_shader_key key = {0};
   struct vrend_shader_info info = {0};
   struct vrend_variable_shader_info variable = {0};
   struct vrend_strarray result = {0};
   if (!strarray_alloc(&result, SHADER_MAX_STRINGS) ||
       !tgsi_text_translate(text, tokens, 128) ||
       !vrend_convert_shader(NULL, &cfg, tokens, 0, &key, &info, &variable, &result)) {
      fprintf(stderr, "FAIL: TGSI conversion\n");
      return 1;
   }
   const char *extension = "#extension GL_EXT_blend_func_extended : require";
   bool enabled = false;
   int declarations = 0;
   for (int i = 0; i < result.num_strings; i++) {
      const char *glsl = result.strings[i].buf;
      enabled |= strstr(glsl, extension) != NULL;
      if (gles && broadcast) {
         for (int location = 0; location < buffers; location++) {
            char declaration[80];
            snprintf(declaration, sizeof(declaration),
                     "layout (location=%d) out vec4 fsout_c%d;", location, location);
            declarations += strstr(glsl, declaration) != NULL;
         }
      }
   }
   bool expected = gles && dual && !broadcast;
   int failed = enabled != expected || (gles && broadcast && declarations != buffers);
   if (failed)
      fprintf(stderr, "FAIL: GLES=%d broadcast=%d dual=%d buffers=%d extension=%d "
                      "expected=%d declarations=%d\n", gles, broadcast, dual, buffers,
                      enabled, expected, declarations);
   strarray_free(&result, true);
   free(info.sampler_arrays);
   free(info.image_arrays);
   free(info.so_names);
   return failed;
}

int main(void)
{
   int failures = 0;
   int cases = 0;
   for (int gles = 0; gles <= 1; gles++)
      for (int broadcast = 0; broadcast <= 1; broadcast++)
         for (int dual = 0; dual <= 1; dual++)
            for (int buffers = 1; buffers <= 8; buffers *= 2) {
               failures += check_fragment(gles, broadcast, dual, buffers);
               cases++;
            }
   printf("TGSI translation: %d cases, %d failures\n", cases, failures);
   return failures ? 1 : 0;
}
