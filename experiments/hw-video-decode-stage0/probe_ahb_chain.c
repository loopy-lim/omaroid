/*
 * Stage 0 contract probe — HW video decode zero-copy (GitHub issue #5).
 *
 * Chain under test (device-native Termux, read-only for the system):
 *   S2  AImageReader_newWithUsage(AHARDWAREBUFFER_FORMAT_PRIVATE,
 *                                 GPU_SAMPLED_IMAGE) — reader creation
 *   S3  MediaCodec "video/avc" surface-mode decode of 1 IDR frame into the
 *       reader's ANativeWindow (AMediaCodec_configure with the window)
 *   S4  AImageReader_acquireLatestImage -> AImage_getHardwareBuffer
 *   S5  eglCreateImageKHR(EGL_NATIVE_BUFFER_ANDROID) on the AHardwareBuffer
 *   S6  glEGLImageTargetTexture2DOES + external-texture sample + readPixels
 *
 * Every entry point is dlsym'd so the probe never links against Termux
 * android stub libraries (see experiments/termux-x11-ahb-wsi/README.md —
 * Termux stubs cannot supply the AHB API). System libraries are opened by
 * absolute path; Termux mesa EGL/GLES by soname via LD_LIBRARY_PATH.
 *
 * Output: "STAGE S<n> <name> -> PASS/FAIL: detail" lines. Exit 0 only when
 * S2..S6 all pass.
 */
#include <dlfcn.h>
#include <inttypes.h>
#include <stdarg.h>
#include <stdbool.h>
#include <stddef.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <unistd.h>

#include "h264_fixture.h"

/* Video dimensions — keep in sync with gen_fixture.py (QCIF is a safe
 * minimum for vendor decoders that reject tiny resolutions). */
#define W 176
#define H 144

/* ------------------------------------------------------------------ */
/* Minimal NDK ABI declarations (opaque handles; signatures from NDK r27
 * headers; see NdkImageReader.h / NdkMediaCodec.h / hardware_buffer.h). */
typedef struct AImageReader AImageReader;
typedef struct AImage AImage;
typedef struct ANativeWindow ANativeWindow;
typedef struct AHardwareBuffer AHardwareBuffer;
typedef struct AMediaCodec AMediaCodec;
typedef struct AMediaFormat AMediaFormat;
typedef int media_status_t;

typedef struct AMediaCodecBufferInfo {
    int32_t offset;
    int32_t size;
    uint32_t flags;
    int64_t presentationTimeUs;
} AMediaCodecBufferInfo;

#define AMEDIA_OK 0
#define AMEDIACODEC_BUFFER_FLAG_CODEC_CONFIG 2u
#define AMEDIACODEC_BUFFER_FLAG_END_OF_STREAM 4u
#define AMEDIACODEC_INFO_OUTPUT_FORMAT_CHANGED (-2)
#define AMEDIACODEC_INFO_TRY_AGAIN_LATER (-1)

/* android/hardware_buffer.h: AHARDWAREBUFFER_USAGE_GPU_SAMPLED_IMAGE */
#define AHARDWAREBUFFER_USAGE_GPU_SAMPLED_IMAGE_ (1ULL << 8)
/* Not exported by NDK hardware_buffer.h; this is AOSP PIXEL_FORMAT_PRIVATE
 * (system/window.h WINDOW_FORMAT_PRIVATE), the vendor gralloc format that
 * MediaCodec decoders allocate for GPU-consumable output. */
#define AHARDWAREBUFFER_FORMAT_PRIVATE_ 0x22

static media_status_t (*p_newWithUsage)(int32_t, int32_t, int32_t, uint64_t,
                                        int32_t, AImageReader **);
static media_status_t (*p_getWindow)(AImageReader *, ANativeWindow **);
static media_status_t (*p_acquireLatest)(AImageReader *, AImage **);
static media_status_t (*p_getHardwareBuffer)(const AImage *, AHardwareBuffer **);
static void (*p_imageDelete)(AImage *);
static void (*p_readerDelete)(AImageReader *);

/* AHardwareBuffer_Desc layout from android/hardware_buffer.h (NDK r27):
 * width, height, layers, format, usage, then (API 29+) stride/etc which we
 * leave zero. Only the first five fields are inputs to _allocate. */
typedef struct AHardwareBuffer_Desc_min {
    uint32_t width;
    uint32_t height;
    uint32_t layers;
    uint32_t format; /* offset 12, PixelFormat (uint32 per NDK header) */
    uint64_t usage;  /* offset 16 */
    uint32_t stride; /* offset 24, output written by _allocate */
    uint32_t rfu0;
    uint64_t rfu1;
    uint64_t rfu2;
} AHardwareBuffer_Desc_min;
#define AHARDWAREBUFFER_FORMAT_R8G8B8A8_UNORM 1
static int (*p_ahbAllocate)(const AHardwareBuffer_Desc_min *, AHardwareBuffer **);
static void (*p_ahbRelease)(AHardwareBuffer *);
static void (*p_ahbDescribe)(const AHardwareBuffer *, AHardwareBuffer_Desc_min *);
static int (*p_ahbLock)(AHardwareBuffer *, uint64_t, int32_t, const void *, void **);
static int (*p_ahbUnlock)(AHardwareBuffer *, int32_t *);

static AMediaFormat *(*p_fmtNew)(void);
static void (*p_fmtSetString)(AMediaFormat *, const char *, const char *);
static void (*p_fmtSetInt32)(AMediaFormat *, const char *, int32_t);
static void (*p_fmtSetBuffer)(AMediaFormat *, const char *, void *, size_t);
static void (*p_fmtDelete)(AMediaFormat *);
static AMediaCodec *(*p_createDecoderByType)(const char *);
static AMediaCodec *(*p_createCodecByName)(const char *);
static media_status_t (*p_configure)(AMediaCodec *, const AMediaFormat *,
                                     ANativeWindow *, void *, uint32_t);
static media_status_t (*p_start)(AMediaCodec *);
static ssize_t (*p_dequeueInputBuffer)(AMediaCodec *, int64_t);
static uint8_t *(*p_getInputBuffer)(AMediaCodec *, size_t, size_t *);
static media_status_t (*p_queueInputBuffer)(AMediaCodec *, size_t, long,
                                            size_t, uint64_t, uint32_t);
static ssize_t (*p_dequeueOutputBuffer)(AMediaCodec *, AMediaCodecBufferInfo *,
                                        int64_t);
static media_status_t (*p_releaseOutputBuffer)(AMediaCodec *, size_t, bool);
static media_status_t (*p_stop)(AMediaCodec *);
static media_status_t (*p_codecDelete)(AMediaCodec *);

/* ------------------------------------------------------------------ */
/* Minimal EGL/GLES ABI. EGLDisplay & friends are opaque handles; every
 * function is dlsym'd (libEGL) or fetched via eglGetProcAddress. */
typedef void *EGLDisplay;
typedef void *EGLConfig;
typedef void *EGLContext;
typedef void *EGLSurface;
typedef void *EGLImage;
typedef int32_t EGLint;
typedef uint32_t EGLBoolean;

#define EGL_FALSE 0u
#define EGL_TRUE 1u
#define EGL_NONE 0x3038
#define EGL_WIDTH 0x3057
#define EGL_HEIGHT 0x3056
#define EGL_EXTENSIONS 0x3055
#define EGL_CLIENT_EXTENSIONS 0x3085
#define EGL_VENDOR 0x3053
#define EGL_VERSION 0x3054
#define EGL_SURFACE_TYPE 0x3033
#define EGL_PBUFFER_BIT 0x0001
#define EGL_RED_SIZE 0x3024
#define EGL_GREEN_SIZE 0x3023
#define EGL_BLUE_SIZE 0x3022
#define EGL_ALPHA_SIZE 0x3021
#define EGL_RENDERABLE_TYPE 0x3040
#define EGL_OPENGL_ES3_BIT 0x0040
#define EGL_OPENGL_ES_API 0x30A0
#define EGL_CONTEXT_CLIENT_VERSION 0x3098
#define EGL_NATIVE_BUFFER_ANDROID 0x3140
#define EGL_PLATFORM_SURFACELESS_MESA 0x31DD
#define EGL_SUCCESS 0x3000
#define EGL_DEFAULT_DISPLAY ((void *)0)
#define EGL_NO_CONTEXT ((EGLContext)0)
#define EGL_NO_SURFACE ((EGLSurface)0)
#define EGL_NO_IMAGE ((EGLImage)0)

static EGLDisplay (*p_eglGetDisplay)(void *);
static EGLDisplay (*p_eglGetPlatformDisplayEXT)(EGLint, void *, const EGLint *);
static EGLBoolean (*p_eglInitialize)(EGLDisplay, EGLint *, EGLint *);
static const char *(*p_eglQueryString)(EGLDisplay, EGLint);
static EGLBoolean (*p_eglChooseConfig)(EGLDisplay, const EGLint *, EGLConfig *,
                                      EGLint, EGLint *);
static EGLBoolean (*p_eglBindAPI)(EGLint);
static EGLSurface (*p_eglCreatePbufferSurface)(EGLDisplay, EGLConfig,
                                               const EGLint *);
static EGLContext (*p_eglCreateContext)(EGLDisplay, EGLConfig, EGLContext,
                                        const EGLint *);
static EGLBoolean (*p_eglMakeCurrent)(EGLDisplay, EGLSurface, EGLSurface,
                                      EGLContext);
static EGLBoolean (*p_eglDestroySurface)(EGLDisplay, EGLSurface);
static EGLBoolean (*p_eglDestroyContext)(EGLDisplay, EGLContext);
static EGLBoolean (*p_eglTerminate)(EGLDisplay);
static EGLint (*p_eglGetError)(void);
static void *(*p_eglGetProcAddress)(const char *);

static EGLImage (*p_eglCreateImageKHR)(EGLDisplay, EGLContext, EGLint, void *,
                                       const EGLint *);
static EGLBoolean (*p_eglDestroyImageKHR)(EGLDisplay, EGLImage);

/* GL constants */
#define GL_FALSE 0
#define GL_TRUE 1
#define GL_NO_ERROR 0
#define GL_TEXTURE0 0x84C0
#define GL_TEXTURE_2D 0x0DE1
#define GL_TEXTURE_EXTERNAL_OES 0x8D65
#define GL_TEXTURE_MIN_FILTER 0x2801
#define GL_TEXTURE_MAG_FILTER 0x2800
#define GL_TEXTURE_WRAP_S 0x2802
#define GL_TEXTURE_WRAP_T 0x2803
#define GL_LINEAR 0x2601
#define GL_CLAMP_TO_EDGE 0x812F
#define GL_VERTEX_SHADER 0x8B31
#define GL_FRAGMENT_SHADER 0x8B30
#define GL_COMPILE_STATUS 0x8B81
#define GL_LINK_STATUS 0x8B82
#define GL_ARRAY_BUFFER 0x8892
#define GL_STATIC_DRAW 0x88E4
#define GL_FLOAT 0x1406
#define GL_TRIANGLES 0x0004
#define GL_RGBA 0x1908
#define GL_UNSIGNED_BYTE 0x1401
#define GL_EXTENSIONS 0x1F03

typedef unsigned int GLuint;
typedef int GLint;
typedef int GLsizei;
typedef unsigned int GLenum;
typedef unsigned char GLboolean;
typedef unsigned char GLubyte;

static void (*p_glActiveTexture)(GLenum);
static void (*p_glGenTextures)(GLsizei, GLuint *);
static void (*p_glBindTexture)(GLenum, GLuint);
static void (*p_glTexParameteri)(GLenum, GLenum, GLint);
static void (*p_glEGLImageTargetTexture2DOES)(GLenum, void *);
static GLuint (*p_glCreateShader)(GLenum);
static void (*p_glShaderSource)(GLuint, GLsizei, const char *const *, const GLint *);
static void (*p_glCompileShader)(GLuint);
static void (*p_glGetShaderiv)(GLuint, GLenum, GLint *);
static void (*p_glGetShaderInfoLog)(GLuint, GLsizei, GLsizei *, char *);
static GLuint (*p_glCreateProgram)(void);
static void (*p_glAttachShader)(GLuint, GLuint);
static void (*p_glLinkProgram)(GLuint);
static void (*p_glGetProgramiv)(GLuint, GLenum, GLint *);
static void (*p_glGetProgramInfoLog)(GLuint, GLsizei, GLsizei *, char *);
static void (*p_glUseProgram)(GLuint);
static GLint (*p_glGetUniformLocation)(GLuint, const char *);
static void (*p_glUniform1i)(GLint, GLint);
static void (*p_glEnableVertexAttribArray)(GLuint);
static void (*p_glVertexAttribPointer)(GLuint, GLint, GLenum, GLboolean, GLsizei,
                                       const void *);
static void (*p_glDrawArrays)(GLenum, GLint, GLsizei);
static void (*p_glFinish)(void);
static void (*p_glReadPixels)(GLint, GLint, GLsizei, GLsizei, GLenum, GLenum,
                              void *);
static void (*p_glViewport)(GLint, GLint, GLsizei, GLsizei);
static const GLubyte *(*p_glGetString)(GLenum); /* GLubyte = unsigned char */

/* ------------------------------------------------------------------ */

static void *g_libandroid, *g_libmediandk, *g_libegl;

static void *sym(void *lib, const char *name) {
    void *fn = dlsym(lib, name);
    if (!fn)
        fprintf(stderr, "WARN dlsym miss %s\n", name);
    return fn;
}

static int stage_pass[7]; /* index 2..6 */

static void mark(int stage, int ok) { stage_pass[stage] = ok; }

#define DETAIL_BUF 512
static void report(int stage, const char *name, int ok, const char *fmt, ...) {
    char detail[DETAIL_BUF];
    va_list ap;
    va_start(ap, fmt);
    vsnprintf(detail, sizeof(detail), fmt, ap);
    va_end(ap);
    printf("STAGE S%d %s -> %s: %s\n", stage, name, ok ? "PASS" : "FAIL",
           detail);
    mark(stage, ok);
}

static int load_libraries(void) {
    /* STAGE0_SONAME=1 loads by soname (public.libraries.txt route, the way
     * app-linked code gets these) instead of absolute /system/lib64 paths
     * (which resolve DT_NEEDED entries in this namespace and drag in
     * private deps like libhwui). */
    const char *soname_mode = getenv("STAGE0_SONAME");
    const char *libandroid_path =
        (soname_mode && soname_mode[0] == '1') ? "libandroid.so" : "/system/lib64/libandroid.so";
    const char *libmediandk_path =
        (soname_mode && soname_mode[0] == '1') ? "libmediandk.so" : "/system/lib64/libmediandk.so";
    g_libandroid = dlopen(libandroid_path, RTLD_NOW | RTLD_LOCAL);
    if (!g_libandroid) {
        printf("FATAL dlopen libandroid (%s): %s\n", libandroid_path, dlerror());
        return -1;
    }
    g_libmediandk = dlopen(libmediandk_path, RTLD_NOW | RTLD_LOCAL);
    if (!g_libmediandk) {
        printf("FATAL dlopen libmediandk: %s\n", dlerror());
        return -1;
    }
    /* EGL backend knob: "mesa" (default, Termux libEGL.so.1) or "system"
     * (Android /system/lib64/libEGL.so, the Adreno-backed stack). */
    const char *egl_mode = getenv("STAGE0_EGL");
    if (egl_mode && strcmp(egl_mode, "system") == 0) {
        g_libegl = dlopen("/system/lib64/libEGL.so", RTLD_NOW | RTLD_LOCAL);
    } else {
        g_libegl = dlopen("libEGL.so.1", RTLD_NOW | RTLD_LOCAL);
    }
    if (!g_libegl) {
        printf("FATAL dlopen EGL (STAGE0_EGL=%s): %s\n",
               egl_mode ? egl_mode : "mesa", dlerror());
        return -1;
    }

    p_newWithUsage = (void *)sym(g_libandroid, "AImageReader_newWithUsage");
    p_getWindow = (void *)sym(g_libandroid, "AImageReader_getWindow");
    p_acquireLatest = (void *)sym(g_libandroid, "AImageReader_acquireLatestImage");
    p_getHardwareBuffer = (void *)sym(g_libandroid, "AImage_getHardwareBuffer");
    p_imageDelete = (void *)sym(g_libandroid, "AImage_delete");
    p_readerDelete = (void *)sym(g_libandroid, "AImageReader_delete");
    p_ahbAllocate = (void *)sym(g_libandroid, "AHardwareBuffer_allocate");
    p_ahbRelease = (void *)sym(g_libandroid, "AHardwareBuffer_release");
    p_ahbDescribe = (void *)sym(g_libandroid, "AHardwareBuffer_describe");
    p_ahbLock = (void *)sym(g_libandroid, "AHardwareBuffer_lock");
    p_ahbUnlock = (void *)sym(g_libandroid, "AHardwareBuffer_unlock");

    p_fmtNew = (void *)sym(g_libmediandk, "AMediaFormat_new");
    p_fmtSetString = (void *)sym(g_libmediandk, "AMediaFormat_setString");
    p_fmtSetInt32 = (void *)sym(g_libmediandk, "AMediaFormat_setInt32");
    p_fmtSetBuffer = (void *)sym(g_libmediandk, "AMediaFormat_setBuffer");
    p_fmtDelete = (void *)sym(g_libmediandk, "AMediaFormat_delete");
    p_createDecoderByType = (void *)sym(g_libmediandk, "AMediaCodec_createDecoderByType");
    p_createCodecByName = (void *)sym(g_libmediandk, "AMediaCodec_createCodecByName");
    p_configure = (void *)sym(g_libmediandk, "AMediaCodec_configure");
    p_start = (void *)sym(g_libmediandk, "AMediaCodec_start");
    p_dequeueInputBuffer = (void *)sym(g_libmediandk, "AMediaCodec_dequeueInputBuffer");
    p_getInputBuffer = (void *)sym(g_libmediandk, "AMediaCodec_getInputBuffer");
    p_queueInputBuffer = (void *)sym(g_libmediandk, "AMediaCodec_queueInputBuffer");
    p_dequeueOutputBuffer = (void *)sym(g_libmediandk, "AMediaCodec_dequeueOutputBuffer");
    p_releaseOutputBuffer = (void *)sym(g_libmediandk, "AMediaCodec_releaseOutputBuffer");
    p_stop = (void *)sym(g_libmediandk, "AMediaCodec_stop");
    p_codecDelete = (void *)sym(g_libmediandk, "AMediaCodec_delete");

    p_eglGetDisplay = (void *)dlsym(g_libegl, "eglGetDisplay");
    p_eglGetProcAddress = (void *)dlsym(g_libegl, "eglGetProcAddress");
    p_eglGetError = (void *)dlsym(g_libegl, "eglGetError");
    if (!p_eglGetDisplay || !p_eglGetProcAddress || !p_eglGetError)
        return -1;
    p_eglInitialize = (void *)dlsym(g_libegl, "eglInitialize");
    p_eglQueryString = (void *)dlsym(g_libegl, "eglQueryString");
    p_eglChooseConfig = (void *)dlsym(g_libegl, "eglChooseConfig");
    p_eglBindAPI = (void *)dlsym(g_libegl, "eglBindAPI");
    p_eglCreatePbufferSurface = (void *)dlsym(g_libegl, "eglCreatePbufferSurface");
    p_eglCreateContext = (void *)dlsym(g_libegl, "eglCreateContext");
    p_eglMakeCurrent = (void *)dlsym(g_libegl, "eglMakeCurrent");
    p_eglDestroySurface = (void *)dlsym(g_libegl, "eglDestroySurface");
    p_eglDestroyContext = (void *)dlsym(g_libegl, "eglDestroyContext");
    p_eglTerminate = (void *)dlsym(g_libegl, "eglTerminate");
    return 0;
}

static const char *kVertexSrc =
    "attribute vec2 aPos;\n"
    "varying vec2 vUV;\n"
    "void main() { vUV = aPos * 0.5 + 0.5; gl_Position = vec4(aPos, 0.0, 1.0); }\n";

static const char *kFragmentSrc =
    "#extension GL_OES_EGL_image_external : require\n"
    "precision mediump float;\n"
    "varying vec2 vUV;\n"
    "uniform samplerExternalOES uTex;\n"
    "void main() { gl_FragColor = texture2D(uTex, vUV); }\n";

int main(void) {
    setvbuf(stdout, NULL, _IOLBF, 0);
    if (load_libraries() != 0) {
        printf("VERDICT chain FAIL: library loading\n");
        return 2;
    }

    /* ---------------- S2: AImageReader(PRIVATE, GPU_SAMPLED_IMAGE) ------ */
    AImageReader *reader = NULL;
    media_status_t st = p_newWithUsage(W, H, AHARDWAREBUFFER_FORMAT_PRIVATE_,
                                       AHARDWAREBUFFER_USAGE_GPU_SAMPLED_IMAGE_,
                                       4, &reader);
    if (st != AMEDIA_OK || !reader) {
        report(2, "AImageReader_newWithUsage", 0, "status=%d", st);
        goto synthetic_baseline;
    }
    report(2, "AImageReader_newWithUsage", 1, "reader=%p fmt=0x22 usage=GPU_SAMPLED_IMAGE",
           (void *)reader);

    AHardwareBuffer *ahb = NULL;
    AImage *image = NULL;
    int synthetic_ahb = 0;

    /* ---------------- S3: MediaCodec surface decode -------------------- */
    ANativeWindow *window = NULL;
    st = p_getWindow(reader, &window);
    if (st != AMEDIA_OK || !window) {
        report(3, "AImageReader_getWindow", 0, "status=%d", st);
        p_readerDelete(reader);
        goto synthetic_baseline;
    }
    AMediaFormat *fmt = p_fmtNew();
    p_fmtSetString(fmt, "mime", "video/avc");
    p_fmtSetInt32(fmt, "width", W);
    p_fmtSetInt32(fmt, "height", H);
    p_fmtSetBuffer(fmt, "csd-0", (void *)kCsd0, kCsd0_len);
    /* Diagnostic knobs: STAGE0_CODEC=<name> selects createCodecByName,
     * STAGE0_SURFACE=0 configures byte-buffer mode (no window). */
    const char *codec_name = getenv("STAGE0_CODEC");
    int use_surface = !(getenv("STAGE0_SURFACE") && getenv("STAGE0_SURFACE")[0] == '0');
    AMediaCodec *codec = NULL;
    if (codec_name && p_createCodecByName) {
        codec = p_createCodecByName(codec_name);
        if (!codec) {
            report(3, "AMediaCodec_createCodecByName", 0, "name=%s", codec_name);
            p_fmtDelete(fmt);
            p_readerDelete(reader);
            goto synthetic_baseline;
        }
    } else {
        codec = p_createDecoderByType("video/avc");
        if (!codec) {
            report(3, "MediaCodec_createDecoderByType", 0, "no codec for video/avc");
            p_fmtDelete(fmt);
            p_readerDelete(reader);
            goto synthetic_baseline;
        }
    }
    st = p_configure(codec, fmt, use_surface ? window : NULL, NULL, 0);
    if (st != AMEDIA_OK) {
        report(3, use_surface ? "AMediaCodec_configure(surface=reader window)"
                              : "AMediaCodec_configure(byte-buffer mode)",
               0, "status=%d%s%s", st, codec_name ? " codec=" : "",
               codec_name ? codec_name : "");
        p_codecDelete(codec);
        p_fmtDelete(fmt);
        p_readerDelete(reader);
        goto synthetic_baseline;
    }
    st = p_start(codec);
    if (st != AMEDIA_OK) {
        report(3, "AMediaCodec_start", 0, "status=%d", st);
        p_codecDelete(codec);
        p_fmtDelete(fmt);
        p_readerDelete(reader);
        goto synthetic_baseline;
    }
    ssize_t inIdx = p_dequeueInputBuffer(codec, 5000000);
    if (inIdx < 0) {
        report(3, "dequeueInputBuffer", 0, "idx=%zd", inIdx);
        p_stop(codec);
        p_codecDelete(codec);
        p_fmtDelete(fmt);
        p_readerDelete(reader);
        goto synthetic_baseline;
    }
    size_t cap = 0;
    uint8_t *inBuf = p_getInputBuffer(codec, (size_t)inIdx, &cap);
    if (!inBuf || cap < kIdr_len) {
        report(3, "getInputBuffer", 0, "buf=%p cap=%zu need=%u", (void *)inBuf, cap,
               kIdr_len);
        p_stop(codec);
        p_codecDelete(codec);
        p_fmtDelete(fmt);
        p_readerDelete(reader);
        goto synthetic_baseline;
    }
    memcpy(inBuf, kIdr, kIdr_len);
    st = p_queueInputBuffer(codec, (size_t)inIdx, 0, kIdr_len, 0,
                            AMEDIACODEC_BUFFER_FLAG_END_OF_STREAM);
    if (st != AMEDIA_OK) {
        report(3, "queueInputBuffer(IDR+EOS)", 0, "status=%d", st);
        p_stop(codec);
        p_codecDelete(codec);
        p_fmtDelete(fmt);
        p_readerDelete(reader);
        goto synthetic_baseline;
    }
    int rendered = 0, sawFormatChange = 0, sawEos = 0;
    for (int spin = 0; spin < 50 && !sawEos; spin++) {
        AMediaCodecBufferInfo info;
        memset(&info, 0, sizeof(info));
        ssize_t outIdx = p_dequeueOutputBuffer(codec, &info, 100000);
        if (outIdx == AMEDIACODEC_INFO_TRY_AGAIN_LATER)
            continue;
        if (outIdx == AMEDIACODEC_INFO_OUTPUT_FORMAT_CHANGED) {
            sawFormatChange = 1;
            continue;
        }
        if (outIdx < 0)
            continue;
        p_releaseOutputBuffer(codec, (size_t)outIdx, true);
        rendered++;
        if (info.flags & AMEDIACODEC_BUFFER_FLAG_END_OF_STREAM)
            sawEos = 1;
    }
    if (!rendered) {
        report(3, "MediaCodec decode->render", 0,
               "no output buffer rendered (formatChange=%d eos=%d)", sawFormatChange,
               sawEos);
    } else {
        report(3, "MediaCodec decode->render", 1,
               "rendered=%d formatChange=%d eos=%d", rendered, sawFormatChange, sawEos);
    }
    if (rendered || !use_surface) {
        p_stop(codec);
        p_codecDelete(codec);
    } else {
        /* Stopping a surface-mode codec whose input BufferPool was corrupted
         * across the Binder boundary blocks in the driver; leak the codec and
         * let process exit reclaim it so the S5/S6 axis still gets measured. */
        printf("INFO skipping codec stop/delete (corrupt BufferPool teardown can block)\n");
    }
    p_fmtDelete(fmt);
    if (!use_surface) {
        printf("INFO byte-buffer diagnostic mode: stopping after S3\n");
        goto synthetic_baseline; /* byte-buffer diagnostic run */
    }
    if (!rendered) {
        /* Same hazard for the reader still attached to that codec. */
        printf("INFO leaking reader to avoid blocking teardown\n");
        reader = NULL;
        goto synthetic_baseline;
    }

    /* ---------------- S4: acquire image -> AHardwareBuffer ------------- */
    for (int attempt = 0; attempt < 20 && !image; attempt++) {
        st = p_acquireLatest(reader, &image);
        if (st != AMEDIA_OK || !image) {
            image = NULL;
            usleep(100000);
        }
    }
    if (!image) {
        report(4, "AImageReader_acquireLatestImage", 0,
               "no image after 2s (last status=%d)", st);
        p_readerDelete(reader);
        goto synthetic_baseline;
    }
    st = p_getHardwareBuffer(image, &ahb);
    if (st != AMEDIA_OK || !ahb) {
        report(4, "AImage_getHardwareBuffer", 0, "status=%d ahb=%p", st, (void *)ahb);
        p_imageDelete(image);
        p_readerDelete(reader);
        goto synthetic_baseline;
    }
    report(4, "acquire->AHardwareBuffer", 1, "ahb=%p", (void *)ahb);

synthetic_baseline:
    /* Reached when the MediaCodec chain did not produce a decoder AHB.
     * Fall back to a synthetic standard-format AHB so the S5/S6 GPU-import
     * axis is still measured independently of the codec IPC problem. */
    if (reader) {
        p_readerDelete(reader);
        reader = NULL;
    }
    if (!ahb && p_ahbAllocate) {
        /* GPU_SAMPLED_IMAGE | CPU_WRITE_RARELY (0x20) so the expected pixel
         * pattern can be written via AHardwareBuffer_lock. */
        AHardwareBuffer_Desc_min desc = {64, 64, 1,
                                         AHARDWAREBUFFER_FORMAT_R8G8B8A8_UNORM,
                                         AHARDWAREBUFFER_USAGE_GPU_SAMPLED_IMAGE_ |
                                             0x20,
                                         0, 0, 0, 0};
        int rc = p_ahbAllocate(&desc, &ahb);
        if (rc != 0 || !ahb) {
            printf("INFO synthetic baseline: AHardwareBuffer_allocate rc=%d failed\n", rc);
            printf("VERDICT chain FAIL (no AHB available for EGL test)\n");
            return 2;
        }
        synthetic_ahb = 1;
        printf("INFO synthetic baseline: AHardwareBuffer_allocate RGBA8888 GPU_SAMPLED_IMAGE OK\n");
        if (p_ahbDescribe && p_ahbLock && p_ahbUnlock) {
            AHardwareBuffer_Desc_min got = desc;
            p_ahbDescribe(ahb, &got);
            void *va = NULL;
            if (p_ahbLock(ahb, 0x20, -1, NULL, &va) == 0 && va) {
                for (uint32_t y = 0; y < got.height; y++) {
                    unsigned char *row = (unsigned char *)va + (size_t)y * got.stride * 4;
                    for (uint32_t x = 0; x < got.width; x++) {
                        row[x * 4 + 0] = 255;
                        row[x * 4 + 1] = 32;
                        row[x * 4 + 2] = 32;
                        row[x * 4 + 3] = 255;
                    }
                }
                int32_t fence = -1;
                p_ahbUnlock(ahb, &fence);
                printf("INFO synthetic baseline: pattern (255,32,32) written stride=%u\n",
                       got.stride);
            } else {
                printf("INFO synthetic baseline: AHardwareBuffer_lock failed; sampling will see zeros\n");
            }
        }
    }

    /* ---------------- S5: EGL image from AHB --------------------------- */
    EGLDisplay dpy = p_eglGetDisplay(EGL_DEFAULT_DISPLAY);
    EGLint major = 0, minor = 0;
    int egl_ok = 0;
    char egl_detail[DETAIL_BUF] = "";
    if (dpy && p_eglInitialize(dpy, &major, &minor)) {
        snprintf(egl_detail, sizeof(egl_detail), "default display EGL %d.%d", major,
                 minor);
        egl_ok = 1;
    } else {
        p_eglGetPlatformDisplayEXT = (void *)p_eglGetProcAddress(
            "eglGetPlatformDisplayEXT");
        if (p_eglGetPlatformDisplayEXT) {
            dpy = p_eglGetPlatformDisplayEXT(EGL_PLATFORM_SURFACELESS_MESA, NULL,
                                             NULL);
            if (dpy && p_eglInitialize(dpy, &major, &minor)) {
                snprintf(egl_detail, sizeof(egl_detail),
                         "surfaceless display EGL %d.%d", major, minor);
                egl_ok = 1;
            }
        }
    }
    if (!egl_ok) {
        report(5, "eglInitialize", 0, "eglError=0x%x", p_eglGetError());
        if (image) p_imageDelete(image);
        if (reader) p_readerDelete(reader);
        printf("VERDICT chain FAIL (EGL setup stage)\n");
        return 2;
    }
    const char *vendor = p_eglQueryString(dpy, EGL_VENDOR);
    const char *version = p_eglQueryString(dpy, EGL_VERSION);
    const char *dext = p_eglQueryString(dpy, EGL_EXTENSIONS);
    printf("INFO EGL vendor=%s version=%s\n", vendor ? vendor : "?",
           version ? version : "?");
    printf("INFO EGL display extensions: %s\n", dext ? dext : "(none)");
    int has_android_image = dext && strstr(dext, "EGL_ANDROID_image_native_buffer");
    printf("INFO EGL_ANDROID_image_native_buffer present=%d\n", has_android_image);

    p_eglBindAPI(EGL_OPENGL_ES_API);
    const EGLint cfg_attribs[] = {EGL_SURFACE_TYPE, EGL_PBUFFER_BIT,
                                  EGL_RENDERABLE_TYPE, EGL_OPENGL_ES3_BIT,
                                  EGL_RED_SIZE, 8, EGL_GREEN_SIZE, 8,
                                  EGL_BLUE_SIZE, 8, EGL_ALPHA_SIZE, 8,
                                  EGL_NONE};
    EGLConfig config;
    EGLint numConfigs = 0;
    if (!p_eglChooseConfig(dpy, cfg_attribs, &config, 1, &numConfigs) ||
        numConfigs < 1) {
        report(5, "eglChooseConfig(ES3 pbuffer)", 0, "eglError=0x%x",
               p_eglGetError());
        p_eglTerminate(dpy);
        if (image) p_imageDelete(image);
        if (reader) p_readerDelete(reader);
        printf("VERDICT chain FAIL (EGL setup stage)\n");
        return 2;
    }
    const EGLint pbattribs[] = {EGL_WIDTH, 64, EGL_HEIGHT, 64, EGL_NONE};
    EGLSurface surf = p_eglCreatePbufferSurface(dpy, config, pbattribs);
    const EGLint ctx_attribs[] = {EGL_CONTEXT_CLIENT_VERSION, 3, EGL_NONE};
    EGLContext ctx = surf ? p_eglCreateContext(dpy, config, EGL_NO_CONTEXT,
                                               ctx_attribs)
                          : EGL_NO_CONTEXT;
    if (!surf || !ctx || !p_eglMakeCurrent(dpy, surf, surf, ctx)) {
        report(5, "EGL context/pbuffer", 0, "surf=%p ctx=%p eglError=0x%x",
               (void *)surf, (void *)ctx, p_eglGetError());
        if (ctx) p_eglDestroyContext(dpy, ctx);
        if (surf) p_eglDestroySurface(dpy, surf);
        p_eglTerminate(dpy);
        if (image) p_imageDelete(image);
        if (reader) p_readerDelete(reader);
        printf("VERDICT chain FAIL (EGL setup stage)\n");
        return 2;
    }

    p_eglCreateImageKHR = (void *)p_eglGetProcAddress("eglCreateImageKHR");
    p_eglDestroyImageKHR = (void *)p_eglGetProcAddress("eglDestroyImageKHR");
    /* EGL_NATIVE_BUFFER_ANDROID expects an ANativeWindowBuffer* as the client
     * buffer; an AHardwareBuffer* must be converted via
     * eglGetNativeClientBufferANDROID (EGL_ANDROID_get_native_client_buffer). */
    void *(*p_getNativeClientBuffer)(const AHardwareBuffer *) =
        (void *)p_eglGetProcAddress("eglGetNativeClientBufferANDROID");
    if (!p_eglCreateImageKHR) {
        report(5, "eglCreateImageKHR entry point", 0, "eglGetProcAddress miss");
    } else {
        void *client = (void *)ahb;
        if (p_getNativeClientBuffer) {
            client = p_getNativeClientBuffer(ahb);
            printf("INFO eglGetNativeClientBufferANDROID -> %p\n", (void *)client);
        } else {
            printf("INFO eglGetNativeClientBufferANDROID absent; passing raw AHardwareBuffer\n");
        }
        p_eglGetError();
        EGLImage img = p_eglCreateImageKHR(dpy, EGL_NO_CONTEXT,
                                           EGL_NATIVE_BUFFER_ANDROID,
                                           (void *)client, NULL);
        EGLint err = p_eglGetError();
        if (!img) {
            char sub[DETAIL_BUF];
            snprintf(sub, sizeof(sub), "eglCreateImageKHR failed eglError=0x%x", err);
            report(5, "eglCreateImageKHR(NATIVE_BUFFER_ANDROID)", 0, "%s (%s)", sub,
                   egl_detail);
        } else {
            report(5, "eglCreateImageKHR(NATIVE_BUFFER_ANDROID)", 1,
                   "image=%p %s", (void *)img, egl_detail);

            /* ------------- S6: texture attach + sample + readPixels ----- */
            p_glActiveTexture = (void *)p_eglGetProcAddress("glActiveTexture");
            p_glGenTextures = (void *)p_eglGetProcAddress("glGenTextures");
            p_glBindTexture = (void *)p_eglGetProcAddress("glBindTexture");
            p_glTexParameteri = (void *)p_eglGetProcAddress("glTexParameteri");
            p_glEGLImageTargetTexture2DOES =
                (void *)p_eglGetProcAddress("glEGLImageTargetTexture2DOES");
            p_glCreateShader = (void *)p_eglGetProcAddress("glCreateShader");
            p_glShaderSource = (void *)p_eglGetProcAddress("glShaderSource");
            p_glCompileShader = (void *)p_eglGetProcAddress("glCompileShader");
            p_glGetShaderiv = (void *)p_eglGetProcAddress("glGetShaderiv");
            p_glGetShaderInfoLog = (void *)p_eglGetProcAddress("glGetShaderInfoLog");
            p_glCreateProgram = (void *)p_eglGetProcAddress("glCreateProgram");
            p_glAttachShader = (void *)p_eglGetProcAddress("glAttachShader");
            p_glLinkProgram = (void *)p_eglGetProcAddress("glLinkProgram");
            p_glGetProgramiv = (void *)p_eglGetProcAddress("glGetProgramiv");
            p_glGetProgramInfoLog =
                (void *)p_eglGetProcAddress("glGetProgramInfoLog");
            p_glUseProgram = (void *)p_eglGetProcAddress("glUseProgram");
            p_glGetUniformLocation =
                (void *)p_eglGetProcAddress("glGetUniformLocation");
            p_glUniform1i = (void *)p_eglGetProcAddress("glUniform1i");
            p_glEnableVertexAttribArray =
                (void *)p_eglGetProcAddress("glEnableVertexAttribArray");
            p_glVertexAttribPointer =
                (void *)p_eglGetProcAddress("glVertexAttribPointer");
            p_glDrawArrays = (void *)p_eglGetProcAddress("glDrawArrays");
            p_glFinish = (void *)p_eglGetProcAddress("glFinish");
            p_glReadPixels = (void *)p_eglGetProcAddress("glReadPixels");
            p_glViewport = (void *)p_eglGetProcAddress("glViewport");

            if (!p_glEGLImageTargetTexture2DOES) {
                report(6, "glEGLImageTargetTexture2DOES", 0,
                       "eglGetProcAddress miss");
            } else {
                GLuint tex = 0;
                p_glActiveTexture(GL_TEXTURE0);
                p_glGenTextures(1, &tex);
                p_glBindTexture(GL_TEXTURE_EXTERNAL_OES, tex);
                p_glTexParameteri(GL_TEXTURE_EXTERNAL_OES, GL_TEXTURE_MIN_FILTER,
                                  GL_LINEAR);
                p_glTexParameteri(GL_TEXTURE_EXTERNAL_OES, GL_TEXTURE_MAG_FILTER,
                                  GL_LINEAR);
                p_glTexParameteri(GL_TEXTURE_EXTERNAL_OES, GL_TEXTURE_WRAP_S,
                                  GL_CLAMP_TO_EDGE);
                p_glTexParameteri(GL_TEXTURE_EXTERNAL_OES, GL_TEXTURE_WRAP_T,
                                  GL_CLAMP_TO_EDGE);
                p_glEGLImageTargetTexture2DOES(GL_TEXTURE_EXTERNAL_OES, (void *)img);

                const char *vsrc = kVertexSrc, *fsrc = kFragmentSrc;
                GLuint vs = p_glCreateShader(GL_VERTEX_SHADER);
                p_glShaderSource(vs, 1, &vsrc, NULL);
                p_glCompileShader(vs);
                GLint vok = 0;
                p_glGetShaderiv(vs, GL_COMPILE_STATUS, &vok);
                GLuint fs = p_glCreateShader(GL_FRAGMENT_SHADER);
                p_glShaderSource(fs, 1, &fsrc, NULL);
                p_glCompileShader(fs);
                GLint fok = 0;
                p_glGetShaderiv(fs, GL_COMPILE_STATUS, &fok);
                if (!vok || !fok) {
                    char log[256] = "";
                    if (!vok) p_glGetShaderInfoLog(vs, sizeof(log), NULL, log);
                    else p_glGetShaderInfoLog(fs, sizeof(log), NULL, log);
                    report(6, "shaders", 0, "compile v=%d f=%d log=%s", vok, fok, log);
                } else {
                    GLuint prog = p_glCreateProgram();
                    p_glAttachShader(prog, vs);
                    p_glAttachShader(prog, fs);
                    p_glLinkProgram(prog);
                    GLint lok = 0;
                    p_glGetProgramiv(prog, GL_LINK_STATUS, &lok);
                    if (!lok) {
                        char log[256] = "";
                        p_glGetProgramInfoLog(prog, sizeof(log), NULL, log);
                        report(6, "link", 0, "log=%s", log);
                    } else {
                        p_glUseProgram(prog);
                        GLint uTex = p_glGetUniformLocation(prog, "uTex");
                        if (uTex >= 0) p_glUniform1i(uTex, 0);
                        GLint aPos = 0; /* attribute 0 by default layout */
                        const float quad[] = {-1.f, -1.f, 1.f, -1.f,
                                              -1.f, 1.f, 1.f, 1.f};
                        p_glViewport(0, 0, 64, 64);
                        p_glEnableVertexAttribArray((GLuint)aPos);
                        p_glVertexAttribPointer((GLuint)aPos, 2, GL_FLOAT, 0, 0, quad);
                        p_glDrawArrays(GL_TRIANGLES, 0, 3);
                        p_glDrawArrays(GL_TRIANGLES, 1, 3);
                        p_glFinish();
                        unsigned char px[8 * 8 * 4];
                        p_glReadPixels(28, 28, 8, 8, GL_RGBA, GL_UNSIGNED_BYTE, px);
                        long r = 0, g = 0, b = 0;
                        for (int i = 0; i < 64; i++) {
                            r += px[i * 4 + 0];
                            g += px[i * 4 + 1];
                            b += px[i * 4 + 2];
                        }
                        r /= 64; g /= 64; b /= 64;
                        int red_ok = (r > 150) && (r - g > 60) && (r - b > 60);
                        report(6, "external-texture sample (readPixels)", red_ok,
                               "center avg RGB=(%ld,%ld,%ld) expect red-dominant", r,
                               g, b);
                    }
                }
            }
            p_eglDestroyImageKHR(dpy, img);
        }
    }

    p_eglMakeCurrent(dpy, EGL_NO_SURFACE, EGL_NO_SURFACE, EGL_NO_CONTEXT);
    p_eglDestroyContext(dpy, ctx);
    p_eglDestroySurface(dpy, surf);
    p_eglTerminate(dpy);
    if (image) p_imageDelete(image);
    if (reader) p_readerDelete(reader);
    if (synthetic_ahb) p_ahbRelease(ahb);

    int all = 1;
    for (int s = 2; s <= 6; s++)
        if (!stage_pass[s]) all = 0;
    printf("VERDICT chain %s (S2=%d S3=%d S4=%d S5=%d S6=%d)\n", all ? "PASS" : "FAIL",
           stage_pass[2], stage_pass[3], stage_pass[4], stage_pass[5], stage_pass[6]);
    return all ? 0 : 2;
}
