#include <android/hardware_buffer_jni.h>
#include <EGL/egl.h>
#include <EGL/eglext.h>
#include <GLES2/gl2.h>
#include <GLES2/gl2ext.h>
#include <stdio.h>
#include <string.h>

static void fail(JNIEnv *env, const char *stage) {
    char error[1024];
    snprintf(error, sizeof(error), "%s (EGL=%#x GL=%#x)", stage, eglGetError(), glGetError());
    (*env)->ThrowNew(env, (*env)->FindClass(env, "java/lang/IllegalStateException"), error);
}

static GLuint shader(JNIEnv *env, GLenum type, const char *src) {
    GLuint id = glCreateShader(type);
    glShaderSource(id, 1, &src, NULL);
    glCompileShader(id);
    GLint ok = 0;
    glGetShaderiv(id, GL_COMPILE_STATUS, &ok);
    if (!ok) {
        char log[768] = "shader compile";
        glGetShaderInfoLog(id, sizeof(log), NULL, log);
        fail(env, log);
        return 0;
    }
    return id;
}

static int width, height;

JNIEXPORT jstring JNICALL Java_Video02_begin(JNIEnv *env, jclass cls, jboolean full) {
    (void)cls;
    EGLDisplay d = eglGetDisplay(EGL_DEFAULT_DISPLAY);
    EGLConfig config;
    EGLint count;
    const EGLint attrs[] = {EGL_SURFACE_TYPE, EGL_PBUFFER_BIT, EGL_RENDERABLE_TYPE, EGL_OPENGL_ES2_BIT,
                            EGL_RED_SIZE, 8, EGL_GREEN_SIZE, 8, EGL_BLUE_SIZE, 8, EGL_ALPHA_SIZE, 8, EGL_NONE};
    width = full ? 320 : 4;
    height = full ? 192 : 3;
    const EGLint size[] = {EGL_WIDTH, width, EGL_HEIGHT, height, EGL_NONE};
    const EGLint version[] = {EGL_CONTEXT_CLIENT_VERSION, 2, EGL_NONE};
    if (!eglInitialize(d, NULL, NULL) || !eglChooseConfig(d, attrs, &config, 1, &count) || count < 1) {
        fail(env, "eglInitialize/eglChooseConfig");
        return NULL;
    }
    EGLSurface surface = eglCreatePbufferSurface(d, config, size);
    EGLContext context = eglCreateContext(d, config, EGL_NO_CONTEXT, version);
    if (!surface || !context || !eglMakeCurrent(d, surface, surface, context)) {
        fail(env, "eglMakeCurrent");
        return NULL;
    }
    const char *renderer = (const char *)glGetString(GL_RENDERER);
    if (!renderer || !strstr(renderer, "Adreno")) {
        fail(env, renderer ? renderer : "no renderer");
        return NULL;
    }
    GLuint vs = shader(env, GL_VERTEX_SHADER,
        "attribute vec2 pos; varying mediump vec2 uv; void main(){ uv=(pos+1.0)*0.5; gl_Position=vec4(pos,0.,1.); }");
    if (!vs) return NULL;
    GLuint fs = shader(env, GL_FRAGMENT_SHADER,
        "#extension GL_OES_EGL_image_external : require\n"
        "precision mediump float; varying vec2 uv; uniform samplerExternalOES frame;"
        "void main(){ gl_FragColor=texture2D(frame,uv); }");
    if (!fs) return NULL;
    GLuint program = glCreateProgram();
    glAttachShader(program, vs);
    glAttachShader(program, fs);
    glBindAttribLocation(program, 0, "pos");
    glLinkProgram(program);
    glDeleteShader(vs);
    glDeleteShader(fs);
    GLint ok = 0;
    glGetProgramiv(program, GL_LINK_STATUS, &ok);
    if (!ok) {
        char log[768] = "program link";
        glGetProgramInfoLog(program, sizeof(log), NULL, log);
        fail(env, log);
        return NULL;
    }
    glUseProgram(program);
    glUniform1i(glGetUniformLocation(program, "frame"), 0);
    glViewport(0, 0, width, height);
    return (*env)->NewStringUTF(env, renderer);
}

JNIEXPORT jbyteArray JNICALL Java_Video02_sample(JNIEnv *env, jclass cls, jobject buffer) {
    (void)cls;
    PFNEGLGETNATIVECLIENTBUFFERANDROIDPROC client = (PFNEGLGETNATIVECLIENTBUFFERANDROIDPROC)eglGetProcAddress("eglGetNativeClientBufferANDROID");
    PFNEGLCREATEIMAGEKHRPROC create = (PFNEGLCREATEIMAGEKHRPROC)eglGetProcAddress("eglCreateImageKHR");
    PFNEGLDESTROYIMAGEKHRPROC destroy = (PFNEGLDESTROYIMAGEKHRPROC)eglGetProcAddress("eglDestroyImageKHR");
    PFNGLEGLIMAGETARGETTEXTURE2DOESPROC bind = (PFNGLEGLIMAGETARGETTEXTURE2DOESPROC)eglGetProcAddress("glEGLImageTargetTexture2DOES");
    AHardwareBuffer *ahb = AHardwareBuffer_fromHardwareBuffer(env, buffer);
    if (!client || !create || !destroy || !bind || !ahb) {
        fail(env, "missing EGL/GL entry point or AHB");
        return NULL;
    }
    EGLDisplay d = eglGetCurrentDisplay();
    const EGLint attrs[] = {EGL_IMAGE_PRESERVED_KHR, EGL_TRUE, EGL_NONE};
    EGLImageKHR image = create(d, EGL_NO_CONTEXT, EGL_NATIVE_BUFFER_ANDROID, client(ahb), attrs);
    if (image == EGL_NO_IMAGE_KHR) {
        fail(env, "eglCreateImageKHR");
        return NULL;
    }
    GLuint tex;
    glGenTextures(1, &tex);
    glBindTexture(GL_TEXTURE_EXTERNAL_OES, tex);
    glTexParameteri(GL_TEXTURE_EXTERNAL_OES, GL_TEXTURE_MIN_FILTER, GL_NEAREST);
    glTexParameteri(GL_TEXTURE_EXTERNAL_OES, GL_TEXTURE_MAG_FILTER, GL_NEAREST);
    bind(GL_TEXTURE_EXTERNAL_OES, image);
    const GLfloat triangle[] = {-1, -1, 3, -1, -1, 3};
    glEnableVertexAttribArray(0);
    glVertexAttribPointer(0, 2, GL_FLOAT, GL_FALSE, 0, triangle);
    glClearColor(0, 0, 0, 1);
    glClear(GL_COLOR_BUFFER_BIT);
    glDrawArrays(GL_TRIANGLES, 0, 3);
    static jbyte rgba[320 * 192 * 4];
    glReadPixels(0, 0, width, height, GL_RGBA, GL_UNSIGNED_BYTE, rgba);
    glFinish();
    glDisableVertexAttribArray(0);
    glDeleteTextures(1, &tex);
    GLenum error = glGetError();
    if (!destroy(d, image) || error != GL_NO_ERROR) {
        char stage[128];
        snprintf(stage, sizeof(stage), "external texture draw/readback GL=%#x or EGLImage cleanup", error);
        fail(env, stage);
        return NULL;
    }
    jsize bytes = width * height * 4;
    jbyteArray out = (*env)->NewByteArray(env, bytes);
    if (out) (*env)->SetByteArrayRegion(env, out, 0, bytes, rgba);
    return out;
}

JNIEXPORT void JNICALL Java_Video02_end(JNIEnv *env, jclass cls) {
    (void)env;
    (void)cls;
    EGLDisplay d = eglGetCurrentDisplay();
    EGLContext ctx = eglGetCurrentContext();
    EGLSurface surface = eglGetCurrentSurface(EGL_DRAW);
    eglMakeCurrent(d, EGL_NO_SURFACE, EGL_NO_SURFACE, EGL_NO_CONTEXT);
    eglDestroySurface(d, surface);
    eglDestroyContext(d, ctx);
    eglTerminate(d);
    eglReleaseThread();
}
