#include <EGL/egl.h>
#include <GLES2/gl2.h>
#include <android/native_window.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

typedef struct {
    EGLDisplay display;
    EGLContext context;
    EGLSurface surface;
    GLuint program,texture;
    GLint position,uv,opaque,max_texture;
    int fragment_highp;
    int width,height,texture_width,texture_height;
    char info[320];
} LoopyGles;

static const char *vertex_high_source=
    "attribute highp vec2 position;attribute highp vec2 uv;varying highp vec2 texcoord;"
    "void main(){gl_Position=vec4(position,0.0,1.0);texcoord=uv;}";
static const char *vertex_low_source=
    "attribute highp vec2 position;attribute highp vec2 uv;varying mediump vec2 texcoord;"
    "void main(){gl_Position=vec4(position,0.0,1.0);texcoord=uv;}";
static const char *fragment_source=
    "#ifdef GL_FRAGMENT_PRECISION_HIGH\n"
    "precision highp float;varying highp vec2 texcoord;\n"
    "#else\n"
    "precision mediump float;varying mediump vec2 texcoord;\n"
    "#endif\n"
    "uniform sampler2D image;uniform float opaque;"
    "void main(){vec4 c=texture2D(image,texcoord);gl_FragColor=vec4(c.b,c.g,c.r,mix(c.a,1.0,opaque));}";

void loopy_gles_destroy(void *renderer) {
    LoopyGles *r=renderer;
    if (!r) return;
    if (r->display!=EGL_NO_DISPLAY) {
        /* All successful presentations unbind. A failed render may still be current here. */
        if (eglGetCurrentContext()==r->context)
            eglMakeCurrent(r->display,EGL_NO_SURFACE,EGL_NO_SURFACE,EGL_NO_CONTEXT);
        if (r->surface!=EGL_NO_SURFACE) eglDestroySurface(r->display,r->surface);
        if (r->context!=EGL_NO_CONTEXT) eglDestroyContext(r->display,r->context);
        eglTerminate(r->display);
    }
    free(r);
}
static GLuint compile_shader(GLenum kind,const char *source) {
    GLuint shader=glCreateShader(kind);
    glShaderSource(shader,1,&source,NULL);glCompileShader(shader);
    GLint compiled=0;glGetShaderiv(shader,GL_COMPILE_STATUS,&compiled);
    if (!compiled) { glDeleteShader(shader);return 0; }
    return shader;
}
static int create_program(LoopyGles *r) {
    GLint range[2]={0},precision=0;
    glGetShaderPrecisionFormat(GL_FRAGMENT_SHADER,GL_HIGH_FLOAT,range,&precision);
    r->fragment_highp=precision>0;
    GLuint vertex=compile_shader(GL_VERTEX_SHADER,r->fragment_highp?vertex_high_source:vertex_low_source);
    GLuint fragment=compile_shader(GL_FRAGMENT_SHADER,fragment_source);
    if (!vertex || !fragment) { glDeleteShader(vertex);glDeleteShader(fragment);return 0; }
    r->program=glCreateProgram();
    glAttachShader(r->program,vertex);glAttachShader(r->program,fragment);glLinkProgram(r->program);
    glDeleteShader(vertex);glDeleteShader(fragment);
    GLint linked=0;glGetProgramiv(r->program,GL_LINK_STATUS,&linked);
    if (!linked) return 0;
    r->position=glGetAttribLocation(r->program,"position");r->uv=glGetAttribLocation(r->program,"uv");
    r->opaque=glGetUniformLocation(r->program,"opaque");
    glGenTextures(1,&r->texture);glBindTexture(GL_TEXTURE_2D,r->texture);
    glTexParameteri(GL_TEXTURE_2D,GL_TEXTURE_MIN_FILTER,GL_NEAREST);
    glTexParameteri(GL_TEXTURE_2D,GL_TEXTURE_MAG_FILTER,GL_NEAREST);
    glTexParameteri(GL_TEXTURE_2D,GL_TEXTURE_WRAP_S,GL_CLAMP_TO_EDGE);
    glTexParameteri(GL_TEXTURE_2D,GL_TEXTURE_WRAP_T,GL_CLAMP_TO_EDGE);
    glGetIntegerv(GL_MAX_TEXTURE_SIZE,&r->max_texture);
    const char *vendor=(const char *)glGetString(GL_VENDOR);
    const char *device=(const char *)glGetString(GL_RENDERER);
    snprintf(r->info,sizeof(r->info),"renderer=gles glVendor=%.64s glRenderer=%.128s",
        vendor?vendor:"unknown",device?device:"unknown");
    return glGetError()==GL_NO_ERROR && r->position>=0 && r->uv>=0 && r->opaque>=0;
}

/* A null window creates an offscreen output for the standalone native pixel probe. */
void *loopy_gles_create(void *window,int width,int height,char *error,size_t capacity) {
    LoopyGles *r=calloc(1,sizeof(*r));
    const char *step="allocation";
    if (!r) goto fail;
    r->display=eglGetDisplay(EGL_DEFAULT_DISPLAY);
    step="eglInitialize";
    if (r->display==EGL_NO_DISPLAY || !eglInitialize(r->display,NULL,NULL)) goto fail;
    step="eglBindAPI";
    if (!eglBindAPI(EGL_OPENGL_ES_API)) goto fail;
    const EGLint attributes[]={EGL_SURFACE_TYPE,window?EGL_WINDOW_BIT:EGL_PBUFFER_BIT,
        EGL_RENDERABLE_TYPE,EGL_OPENGL_ES2_BIT,EGL_RED_SIZE,8,EGL_GREEN_SIZE,8,EGL_BLUE_SIZE,8,
        EGL_ALPHA_SIZE,8,EGL_NONE};
    EGLConfig config;EGLint count=0;
    step="eglChooseConfig";
    if (!eglChooseConfig(r->display,attributes,&config,1,&count) || count!=1) goto fail;
    const EGLint context_attributes[]={EGL_CONTEXT_CLIENT_VERSION,2,EGL_NONE};
    step="eglCreateContext";
    r->context=eglCreateContext(r->display,config,EGL_NO_CONTEXT,context_attributes);
    if (r->context==EGL_NO_CONTEXT) goto fail;
    step="eglCreateSurface";
    if (window) {
        EGLint visual=0;
        if (!eglGetConfigAttrib(r->display,config,EGL_NATIVE_VISUAL_ID,&visual)
            || ANativeWindow_setBuffersGeometry(window,0,0,visual)!=0) goto fail;
        r->surface=eglCreateWindowSurface(r->display,config,window,NULL);
    } else {
        const EGLint pbuffer_attributes[]={EGL_WIDTH,width,EGL_HEIGHT,height,EGL_NONE};
        r->surface=eglCreatePbufferSurface(r->display,config,pbuffer_attributes);
    }
    if (r->surface==EGL_NO_SURFACE) goto fail;
    step="eglMakeCurrent";
    if (!eglMakeCurrent(r->display,r->surface,r->surface,r->context)) goto fail;
    step="GLES shader setup";
    if (!create_program(r)) goto fail;
    step="eglUnbind";
    if (!eglMakeCurrent(r->display,EGL_NO_SURFACE,EGL_NO_SURFACE,EGL_NO_CONTEXT)) goto fail;
    return r;
fail:
    snprintf(error,capacity,"%s EGL=0x%x",step,eglGetError());
    loopy_gles_destroy(r);
    return NULL;
}
int loopy_gles_begin(void *renderer,int width,int height) {
    LoopyGles *r=renderer;
    if (width<=0 || height<=0) return -1;
    /* mediump cannot safely distinguish high-DPI one-pixel glyph columns. */
    if (!r->fragment_highp && (width>1024 || height>1024)) return -2;
    if (!eglMakeCurrent(r->display,r->surface,r->surface,r->context)) return eglGetError();
    r->width=width;r->height=height;
    glViewport(0,0,width,height);glClearColor(0,0,0,0);glClear(GL_COLOR_BUFFER_BIT);
    glUseProgram(r->program);glActiveTexture(GL_TEXTURE0);glBindTexture(GL_TEXTURE_2D,r->texture);
    glUniform1i(glGetUniformLocation(r->program,"image"),0);
    glEnable(GL_BLEND);glBlendFunc(GL_ONE,GL_ONE_MINUS_SRC_ALPHA);
    glEnableVertexAttribArray((GLuint)r->position);glEnableVertexAttribArray((GLuint)r->uv);
    glPixelStorei(GL_UNPACK_ALIGNMENT,1);
    return (int)glGetError();
}
int loopy_gles_layer(void *renderer,const uint8_t *pixels,int width,int height,int stride,
                     int format,int x,int y) {
    LoopyGles *r=renderer;
    if (!pixels || width<=0 || height<=0 || width>r->max_texture || height>r->max_texture
        || (int64_t)stride<(int64_t)width*4 || format<0 || format>1) return -1;
    if (!r->fragment_highp && (width>1024 || height>1024)) return -2;
    if (r->texture_width!=width || r->texture_height!=height) {
        glTexImage2D(GL_TEXTURE_2D,0,GL_RGBA,width,height,0,GL_RGBA,GL_UNSIGNED_BYTE,NULL);
        r->texture_width=width;r->texture_height=height;
    }
    if (stride==width*4) {
        glTexSubImage2D(GL_TEXTURE_2D,0,0,0,width,height,GL_RGBA,GL_UNSIGNED_BYTE,pixels);
    } else {
        for (int row=0;row<height;row++)
            glTexSubImage2D(GL_TEXTURE_2D,0,0,row,width,1,GL_RGBA,GL_UNSIGNED_BYTE,
                pixels+(size_t)row*(size_t)stride);
    }
    float left=-1.f+2.f*(float)x/(float)r->width,top=1.f-2.f*(float)y/(float)r->height;
    float right=left+2.f*(float)width/(float)r->width,bottom=top-2.f*(float)height/(float)r->height;
    const GLfloat vertices[]={left,top,0,0,left,bottom,0,1,right,top,1,0,right,bottom,1,1};
    glVertexAttribPointer((GLuint)r->position,2,GL_FLOAT,GL_FALSE,4*sizeof(GLfloat),vertices);
    glVertexAttribPointer((GLuint)r->uv,2,GL_FLOAT,GL_FALSE,4*sizeof(GLfloat),vertices+2);
    glUniform1f(r->opaque,format==1?1.f:0.f);
    glDrawArrays(GL_TRIANGLE_STRIP,0,4);
    return (int)glGetError();
}
int loopy_gles_end(void *renderer) {
    LoopyGles *r=renderer;
    int result=eglSwapBuffers(r->display,r->surface)?0:eglGetError();
    /* Android detach/replacement can destroy this unbound renderer on the UI thread. */
    if (!eglMakeCurrent(r->display,EGL_NO_SURFACE,EGL_NO_SURFACE,EGL_NO_CONTEXT) && !result)
        result=eglGetError();
    return result;
}
const char *loopy_gles_info(void *renderer) { return ((LoopyGles *)renderer)->info; }
