"""Execute the generated EGL guards against a controllable real C API seam."""
import importlib.util
from pathlib import Path
import shutil
import subprocess
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[1]
MODULE = ROOT / 'tools/virgl_egl_overlay.py'

# Minimal pinned 1.3.0 source fragments retain the exact integration sites.
EGL_SOURCE = r'''#include "stub.h"
#include "virgl_util.h"
struct virgl_egl {
   EGLDisplay egl_display;
   EGLConfig egl_conf;
   EGLContext egl_ctx;
   unsigned extension_bits;
   EGLSyncKHR signaled_fence;
};
static bool virgl_egl_check_extensions(struct virgl_egl *egl)
{
   if (!has_bits(egl->extension_bits, EGL_KHR_SURFACELESS_CONTEXT | EGL_KHR_CREATE_CONTEXT)) {
      virgl_error("Missing EGL_KHR_surfaceless_context or EGL_KHR_create_context\n");
      return false;
   }

   return true;
}
struct virgl_egl *virgl_egl_init(void)
{
   EGLBoolean success;
   EGLenum api;
   EGLint major, minor;
   struct virgl_egl *egl = calloc(1, sizeof(*egl));
   egl->egl_display = (void *)1;
   success = eglInitialize(egl->egl_display, &major, &minor);
   if (!success)
      goto fail;

   api = 1;
   (void)api;
   if (!virgl_egl_check_extensions(egl)) goto fail;
   const EGLint *ctx_att = NULL;
   egl->egl_ctx = eglCreateContext(egl->egl_display, egl->egl_conf, EGL_NO_CONTEXT,
                                   ctx_att);
   if (!egl->egl_ctx) goto fail;
   eglMakeCurrent(egl->egl_display, EGL_NO_SURFACE, EGL_NO_SURFACE,
                  egl->egl_ctx);

   return egl;

 fail:
   free(egl);
   return NULL;
}

void virgl_egl_destroy(struct virgl_egl *egl)
{
   eglMakeCurrent(egl->egl_display, EGL_NO_SURFACE, EGL_NO_SURFACE,
                  EGL_NO_CONTEXT);
   eglDestroyContext(egl->egl_display, egl->egl_ctx);
   eglTerminate(egl->egl_display);
   free(egl);
}
struct virgl_egl *virgl_egl_init_external(EGLDisplay egl_display)
{
   struct virgl_egl *egl = calloc(1, sizeof(*egl));
   egl->egl_display = egl_display;
   if (!virgl_egl_check_extensions(egl)) goto fail;
   return egl;
fail:
   free(egl);
   return NULL;
}
int virgl_egl_make_context_current(struct virgl_egl *egl, void *virglctx)
{
   EGLContext egl_ctx = (EGLContext)virglctx;

   return eglMakeCurrent(egl->egl_display, EGL_NO_SURFACE, EGL_NO_SURFACE,
                         egl_ctx) ? 0 : -1;
}
void *virgl_egl_create_context(struct virgl_egl *egl, struct virgl_gl_ctx_param *vparams)
{
   EGLContext egl_ctx;
   const EGLint *ctx_att=NULL;
   egl_ctx = eglCreateContext(egl->egl_display,
                             egl->egl_conf,
                             vparams->shared ? eglGetCurrentContext() : EGL_NO_CONTEXT,
                             ctx_att);
   return egl_ctx;
}
void virgl_egl_destroy_context(struct virgl_egl *egl, void *context)
{
   EGLContext egl_ctx=context;
   eglDestroyContext(egl->egl_display, egl_ctx);
}
'''
RENDERER_SOURCE = r'''#include "stub.h"
static int make_current(void *ctx) { (void)ctx; return bind_ok ? 0 : -1; }
static void destroy_context(void *ctx) { (void)ctx; destroyed++; }
static struct { int (*make_current)(void *); void (*destroy_gl_context)(void *); }
callbacks = {make_current, destroy_context}, *vrend_clicbs = &callbacks;
int renderer_init(void)
{
   void *gl_context = (void *)2;
   int gl_ver;
   vrend_clicbs->make_current(gl_context);
   gl_ver = epoxy_gl_version();
   return gl_ver;
fail:
   return 22;
}
'''
STUB_HEADER = r'''#ifndef STUB_H
#define STUB_H
#include <stdbool.h>
#include <stdarg.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
typedef void *EGLDisplay;
typedef void *EGLContext;
typedef void *EGLConfig;
typedef void *EGLSurface;
typedef void *EGLSyncKHR;
typedef int EGLint;
typedef unsigned EGLenum;
typedef int EGLBoolean;
typedef unsigned char GLubyte;
struct virgl_gl_ctx_param { bool shared; int major_ver, minor_ver; };
#define EGL_OPENGL_ES_API 0x30A0
#define EGL_OPENGL_API 0x30A2
#define EGL_NO_CONTEXT NULL
#define EGL_NO_SURFACE NULL
#define EGL_EXTENSIONS 1
#define EGL_VERSION 2
#define EGL_VENDOR 3
#define EGL_CLIENT_APIS 4
#define GL_VERSION 5
#define GL_VENDOR 6
#define GL_RENDERER 7
#define EGL_KHR_SURFACELESS_CONTEXT 1
#define EGL_KHR_CREATE_CONTEXT 2
#define EGL_WIDTH 0x3057
#define EGL_HEIGHT 0x3056
#define EGL_NONE 0x3038
#define has_bits(x,y) (((x)&(y))==(y))
extern int initialized_major, initialized_minor, initialize_ok, bind_ok;
extern int gl_queries, destroyed, terminated, unbound, actual_gl_version;
extern int surfaces_created, surfaces_destroyed, surface_ok;
extern int contexts_created;
extern EGLenum bound_api;
extern _Thread_local EGLSurface last_surface;
extern const char *extension_text, *version_text, *vendor_text, *api_text;
EGLBoolean eglInitialize(EGLDisplay, EGLint *, EGLint *);
const char *eglQueryString(EGLDisplay, EGLint);
EGLenum eglQueryAPI(void);
EGLContext eglCreateContext(EGLDisplay, EGLConfig, EGLContext, const EGLint *);
EGLSurface eglCreatePbufferSurface(EGLDisplay, EGLConfig, const EGLint *);
EGLBoolean eglDestroySurface(EGLDisplay, EGLSurface);
EGLBoolean eglMakeCurrent(EGLDisplay, EGLSurface, EGLSurface, EGLContext);
EGLContext eglGetCurrentContext(void);
EGLBoolean eglDestroyContext(EGLDisplay, EGLContext);
EGLBoolean eglTerminate(EGLDisplay);
EGLBoolean eglDestroySyncKHR(EGLDisplay, EGLSyncKHR);
EGLint eglGetError(void);
const GLubyte *glGetString(unsigned);
int epoxy_gl_version(void);
void virgl_error(const char *, ...);
void virgl_info(const char *, ...);
#endif
'''
STUB_IMPL = r'''#include "stub.h"
int initialized_major=1, initialized_minor=5, initialize_ok=1, bind_ok=1;
int gl_queries=0, destroyed=0, terminated=0, unbound=0, actual_gl_version=32;
int surfaces_created=0, surfaces_destroyed=0, surface_ok=1;
int contexts_created=0;
EGLenum bound_api=EGL_OPENGL_ES_API;
_Thread_local EGLSurface last_surface;
const char *extension_text="", *version_text="1.5 actual", *vendor_text="Vendor", *api_text="OpenGL_ES";
static _Thread_local EGLContext current_context;
EGLBoolean eglInitialize(EGLDisplay d, EGLint *major, EGLint *minor) {
 (void)d; *major=initialized_major; *minor=initialized_minor; return initialize_ok;
}
const char *eglQueryString(EGLDisplay d, EGLint name) {
 (void)d; switch(name) { case EGL_EXTENSIONS:return extension_text; case EGL_VERSION:return version_text;
 case EGL_VENDOR:return vendor_text; case EGL_CLIENT_APIS:return api_text; default:return NULL; }
}
EGLContext eglCreateContext(EGLDisplay d, EGLConfig c, EGLContext shared, const EGLint *a) {
 (void)d;(void)c;(void)shared;(void)a; return (void *)(long)(1+(++contexts_created));
}
EGLenum eglQueryAPI(void) {return bound_api;}
EGLBoolean eglMakeCurrent(EGLDisplay d, EGLSurface draw, EGLSurface read, EGLContext ctx) {
 (void)d;(void)read;last_surface=draw; if (!ctx) {unbound++;current_context=NULL;return 1;}
 if (!bind_ok) return 0; current_context=ctx; return 1;
}
EGLContext eglGetCurrentContext(void) { return current_context; }
EGLBoolean eglDestroyContext(EGLDisplay d,EGLContext c) {(void)d;(void)c;destroyed++;return 1;}
EGLBoolean eglTerminate(EGLDisplay d) {(void)d;terminated++;return 1;}
EGLBoolean eglDestroySyncKHR(EGLDisplay d,EGLSyncKHR s) {(void)d;(void)s;return 1;}
EGLSurface eglCreatePbufferSurface(EGLDisplay d,EGLConfig c,const EGLint *a) {
 (void)d;(void)c;if(a[0]!=EGL_WIDTH||a[1]!=1||a[2]!=EGL_HEIGHT||a[3]!=1||a[4]!=EGL_NONE)abort();
 if(!surface_ok)return NULL;surfaces_created++;return (void *)(long)(100+surfaces_created);
}
EGLBoolean eglDestroySurface(EGLDisplay d,EGLSurface s) {(void)d;if(!s)abort();surfaces_destroyed++;return 1;}
EGLint eglGetError(void) {return 0x3009;}
const GLubyte *glGetString(unsigned name) {
 gl_queries++;return (const GLubyte *)(name==GL_RENDERER?"Actual Renderer":name==GL_VERSION?"OpenGL ES 3.2":"GL Vendor");
}
int epoxy_gl_version(void) {gl_queries++; return actual_gl_version;}
void virgl_error(const char *format,...) {va_list a;va_start(a,format);vfprintf(stderr,format,a);va_end(a);}
void virgl_info(const char *format,...) {va_list a;va_start(a,format);vfprintf(stderr,format,a);va_end(a);}
'''


class VirglEglOverlayTests(unittest.TestCase):
    def setUp(self):
        self.assertTrue(MODULE.is_file(), 'guarded EGL overlay is not implemented')
        spec = importlib.util.spec_from_file_location('egl_overlay', MODULE)
        self.overlay = importlib.util.module_from_spec(spec)
        spec.loader.exec_module(self.overlay)
        self.directory = tempfile.TemporaryDirectory()
        self.addCleanup(self.directory.cleanup)
        self.root = Path(self.directory.name)
        self.source = self.root / 'source'
        self.vrend = self.source / 'src/vrend'
        self.vrend.mkdir(parents=True)
        (self.vrend / 'vrend_winsys_egl.c').write_text(EGL_SOURCE)
        (self.vrend / 'vrend_renderer.c').write_text(RENDERER_SOURCE)

    def execute(self, main, *, renderer=False):
        self.overlay.apply(self.source)
        (self.root / 'stub.h').write_text(STUB_HEADER)
        (self.vrend / 'virgl_util.h').write_text('')
        for name in ('egl', 'gl'):
            path = self.root / f'epoxy/{name}.h'
            path.parent.mkdir(exist_ok=True)
            path.write_text('#include "stub.h"\n')
        (self.root / 'stub.c').write_text(STUB_IMPL)
        unit = self.vrend / ('vrend_renderer.c' if renderer else 'vrend_winsys_egl.c')
        (self.root / 'main.c').write_text('#include "stub.h"\n#include "' + str(unit) + '"\n' + main)
        compiler = shutil.which('cc')
        self.assertIsNotNone(compiler, 'host C compiler required for executable EGL regression')
        compiled = subprocess.run([compiler, '-std=c11', '-Wall', '-Wextra', '-Werror',
                                   '-I', str(self.root), str(self.root / 'stub.c'),
                                   str(self.root / 'main.c'), '-o', str(self.root / 'test')],
                                  capture_output=True, text=True)
        self.assertEqual(compiled.returncode, 0, compiled.stderr)
        result = subprocess.run([str(self.root / 'test')], capture_output=True, text=True, timeout=3)
        self.assertEqual(result.returncode, 0, result.stderr)
        return result.stderr

    def test_core_15_without_khr_and_bounded_actual_diagnostics(self):
        output = self.execute(r'''int main(void) {
 char vendor[2000];memset(vendor,'V',sizeof(vendor));vendor[1999]=0;vendor_text=vendor;
 struct virgl_egl *e=virgl_egl_init();if(!e||gl_queries!=3)return 1;
 virgl_egl_destroy(e);return destroyed==1&&terminated==1?0:2;
}''')
        self.assertIn('initialized=1.5', output)
        self.assertIn('apis=OpenGL_ES', output)
        self.assertIn('renderer=Actual Renderer', output)
        self.assertNotIn('V' * 161, output)
        self.assertLess(len(output), 900)

    def test_14_requires_create_token_and_uses_pbuffer_without_surfaceless(self):
        self.execute(r'''int main(void) {
initialized_minor=4;version_text="1.4 actual";
 version_text="1.5 advertised";
 if(virgl_egl_init()!=NULL||gl_queries||terminated!=1)return 4;
 terminated=0;version_text="1.4 actual";
 extension_text="XEGL_KHR_create_context EGL_KHR_surfaceless_context";
 if(virgl_egl_init()!=NULL||destroyed||gl_queries||terminated!=1)return 1;
 extension_text="EGL_KHR_create_context EGL_KHR_surfaceless_context_extra";
 struct virgl_egl *p=virgl_egl_init();
 if(!p||surfaces_created!=1||!last_surface)return 2;
 virgl_egl_destroy(p);if(surfaces_destroyed!=1||destroyed!=1||terminated!=2)return 5;
 extension_text="EGL_KHR_create_context EGL_KHR_surfaceless_context";
 struct virgl_egl *e=virgl_egl_init();if(!e)return 3;virgl_egl_destroy(e);return 0;
}''')

    def test_pbuffer_creation_failure_destroys_context_without_querying_gl(self):
        self.execute(r'''int main(void) {
 initialized_minor=4;extension_text="EGL_KHR_create_context";surface_ok=0;
 if(virgl_egl_init()!=NULL)return 1;
 return destroyed==1&&surfaces_created==0&&surfaces_destroyed==0&&gl_queries==0&&terminated==1?0:2;
}''')

    def test_pbuffer_bind_failure_destroys_both_resources(self):
        self.execute(r'''int main(void) {
 initialized_minor=4;extension_text="EGL_KHR_create_context";bind_ok=0;
 if(virgl_egl_init()!=NULL)return 1;
 return destroyed==1&&surfaces_created==1&&surfaces_destroyed==1&&gl_queries==0&&terminated==1?0:2;
}''')

    def test_each_context_owns_a_different_surface_and_unbind_has_none(self):
        self.assertTrue(hasattr(self.overlay, 'PBUFFER_HEADER'), 'context-owned pbuffer backend is missing')
        self.execute(r'''int main(void) {
 struct loopy_egl_state state={0};state.pbuffer=true;
 EGLContext a=loopy_egl_create((void*)1,NULL,NULL,NULL,&state);
 if(!a||surfaces_created!=1)return 1;
 if(!loopy_egl_current((void*)1,a,&state,"a",false)||last_surface!=(void*)101)return 2;
 EGLContext b=loopy_egl_create((void*)1,NULL,NULL,NULL,&state);
 if(!b||a==b||!loopy_egl_current((void*)1,b,&state,"b",false)||last_surface!=(void*)102)return 3;
 if(!loopy_egl_current((void*)1,a,&state,"a again",false)||last_surface!=(void*)101)return 6;
 loopy_egl_destroy_context((void*)1,a,&state);
 if(destroyed!=1||surfaces_destroyed!=1||!state.contexts)return 7;
 if(!loopy_egl_current((void*)1,b,&state,"b survives",false)||last_surface!=(void*)102)return 8;
 if(!loopy_egl_current((void*)1,NULL,&state,"unbind",false)||last_surface)return 4;
 loopy_egl_destroy_context((void*)1,b,&state);
 return surfaces_created==2&&surfaces_destroyed==2&&destroyed==2&&state.contexts==NULL?0:5;
}''')

    def test_invalid_gles_versions_never_reach_the_driver(self):
        self.execute(r'''int main(void) {
 struct virgl_egl egl={0};struct virgl_gl_ctx_param p={.major_ver=4,.minor_ver=6};
 if(virgl_egl_create_context(&egl,&p)||contexts_created)return 1;
 p.major_ver=3;p.minor_ver=3;
 if(virgl_egl_create_context(&egl,&p)||contexts_created)return 2;
 p.minor_ver=2;void *c=virgl_egl_create_context(&egl,&p);
 if(!c||contexts_created!=1)return 3;virgl_egl_destroy_context(&egl,c);
 bound_api=EGL_OPENGL_API;p.major_ver=4;p.minor_ver=6;
 c=virgl_egl_create_context(&egl,&p);
 if(!c||contexts_created!=2)return 4;virgl_egl_destroy_context(&egl,c);return 0;
}''')

    def test_fence_thread_has_its_own_surface_and_cannot_unbind_renderer(self):
        self.execute(r'''static struct loopy_egl_state state={.pbuffer=true};
static void *fence(void *shared) {
 EGLContext c=loopy_egl_create((void*)1,NULL,shared,NULL,&state);
 if(!c||!loopy_egl_current((void*)1,c,&state,"fence",false)||last_surface!=(void*)102)
  return (void*)1;
 if(!loopy_egl_destroy_context((void*)1,c,&state)||eglGetCurrentContext())return (void*)2;
 return NULL;
}
int main(void) {
 EGLContext c=loopy_egl_create((void*)1,NULL,NULL,NULL,&state);pthread_t thread;void *result;
 if(!c||!loopy_egl_current((void*)1,c,&state,"renderer",false)||last_surface!=(void*)101)return 1;
 if(pthread_create(&thread,NULL,fence,c)||pthread_join(thread,&result)||result)return 2;
 if(eglGetCurrentContext()!=c||last_surface!=(void*)101||destroyed!=1||surfaces_destroyed!=1)return 3;
 loopy_egl_destroy_context((void*)1,c,&state);
 return destroyed==2&&surfaces_destroyed==2&&unbound==2&&!state.contexts?0:4;
}''')

    def test_failed_bootstrap_binds_no_gl_and_cleans_owned_resources(self):
        output = self.execute(r'''int main(void) {
 bind_ok=0;if(virgl_egl_init()!=NULL)return 1;
 return destroyed==1&&terminated==1&&gl_queries==0&&unbound==0?0:2;
}''')
        self.assertIn('bootstrap', output)
        self.assertIn('0x3009', output)
        self.assertNotIn('loopy GL', output)

    def test_failed_initialize_does_not_terminate_uninitialized_display(self):
        self.execute(r'''int main(void) {initialize_ok=0;return virgl_egl_init()==NULL&&destroyed==0&&terminated==0&&gl_queries==0?0:1;}''')

    def test_context_rebind_failure_is_propagated_without_extra_gl_queries(self):
        self.execute(r'''int main(void) {
 struct virgl_egl *e=virgl_egl_init();if(!e)return 1;bind_ok=0;
 int result=virgl_egl_make_context_current(e,(void*)2);virgl_egl_destroy(e);
 return result==-1&&gl_queries==3&&destroyed==1&&terminated==1?0:2;
}''')

    def test_failed_init_after_binding_unbinds_before_destroy(self):
        self.execute(r'''int main(void) {
 struct virgl_egl *e=virgl_egl_init();if(!e)return 1;
 loopy_egl_failed_init(e->egl_display,&e->loopy_state,true);free(e);
 return unbound==1&&destroyed==1&&terminated==1?0:2;
}''')

    def test_external_version_is_parsed_without_reinitializing(self):
        self.execute(r'''int main(void) {
 initialize_ok=0;struct virgl_egl *e=virgl_egl_init_external((void*)1);if(!e)return 1;free(e);
 version_text="nonsense";return virgl_egl_init_external((void*)1)==NULL?0:2;
}''')

    def test_external_display_and_foreign_current_context_remain_caller_owned(self):
        self.execute(r'''int main(void) {
 struct virgl_egl *e=virgl_egl_init_external((void*)1);if(!e)return 1;
 struct virgl_gl_ctx_param p={.major_ver=3,.minor_ver=0};
 void *own=virgl_egl_create_context(e,&p);if(!own)return 2;
 eglMakeCurrent((void*)1,NULL,NULL,(void*)42);
 virgl_egl_destroy(e);
 return terminated==0&&destroyed==1&&unbound==0&&eglGetCurrentContext()==(void*)42?0:3;
}''')

    def test_renderer_failed_bind_destroys_once_without_querying_gl(self):
        self.execute(r'''int main(void) {bind_ok=0;return renderer_init()==22&&destroyed==1&&gl_queries==0?0:1;}''', renderer=True)

    def test_renderer_rejects_actual_gl_below_three(self):
        self.execute(r'''int main(void) {actual_gl_version=20;return renderer_init()==22&&destroyed==1&&gl_queries==1?0:1;}''', renderer=True)

    def test_source_drift_and_duplicate_anchor_fail_without_partial_writes(self):
        egl = self.vrend / 'vrend_winsys_egl.c'
        renderer = self.vrend / 'vrend_renderer.c'
        for broken in (RENDERER_SOURCE.replace('   gl_ver = epoxy_gl_version();', ''), RENDERER_SOURCE * 2):
            renderer.write_text(broken)
            with self.assertRaises(RuntimeError): self.overlay.apply(self.source)
            self.assertEqual(egl.read_text(), EGL_SOURCE)
            self.assertEqual(renderer.read_text(), broken)
            self.assertFalse((self.vrend / 'loopy_egl_guard.h').exists())


if __name__ == '__main__': unittest.main()
