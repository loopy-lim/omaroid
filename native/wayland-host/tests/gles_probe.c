/* Real EGL/GLES pixel test. Include the production renderer, never a shader copy. */
#include "../src/gles.c"
#include <stdio.h>

static int expect_pixel(const uint8_t *pixels,int x,int y,const uint8_t expected[4]) {
    const uint8_t *got=pixels+((1-y)*2+x)*4; /* GL readback has bottom-left origin. */
    for (int c=0;c<4;c++) if (abs((int)got[c]-expected[c])>1) {
        fprintf(stderr,"pixel (%d,%d) got=%d,%d,%d,%d expected=%d,%d,%d,%d\n",x,y,
            got[0],got[1],got[2],got[3],expected[0],expected[1],expected[2],expected[3]);
        return 0;
    }
    return 1;
}
static int high_resolution_and_error_cleanup(void) {
    const int width=4096;
    char error[256]={0};
    LoopyGles *r=loopy_gles_create(NULL,width,1,error,sizeof(error));
    if (!r) { fprintf(stderr,"high-res EGL init: %s\n",error);return 0; }
    uint8_t source[4096*4],pixels[4096*4];
    for (int x=0;x<width;x++) {
        source[x*4]=source[x*4+1]=source[x*4+2]=(x%2)?255:0;
        source[x*4+3]=0;
    }
    int ok=r->fragment_highp && loopy_gles_begin(r,width,1)==0
        && loopy_gles_layer(r,source,width,1,width*4,1,0,0)==0;
    if (ok) {
        glReadPixels(0,0,width,1,GL_RGBA,GL_UNSIGNED_BYTE,pixels);
        ok=glGetError()==GL_NO_ERROR;
        for (int x=0;x<width && ok;x++) for (int c=0;c<4;c++) {
            const uint8_t expected=(c==3 || x%2)?255:0;
            if (pixels[x*4+c]!=expected) {
                fprintf(stderr,"4096px stripe column=%d channel=%d got=%u expected=%u\n",
                    x,c,pixels[x*4+c],expected);ok=0;break;
            }
        }
        ok=loopy_gles_end(r)==0 && ok;
    }
    /* Exercise the real policy for a device without fragment highp on this highp VM. */
    r->fragment_highp=0;
    ok=loopy_gles_begin(r,width,1)==-2 && eglGetCurrentContext()==EGL_NO_CONTEXT && ok;
    ok=loopy_gles_begin(r,2,1)==0 && ok;
    ok=loopy_gles_layer(r,source,width,1,width*4,1,0,0)==-2 && ok;
    /* Window's CPU fallback destroys a renderer after a layer error without swapping. */
    loopy_gles_destroy(r);
    ok=eglGetCurrentContext()==EGL_NO_CONTEXT && ok;
    printf("columns4096=%s low_precision_fallback=%s error_context_unbound=%s\n",
        ok?"pass":"fail",ok?"pass":"fail",eglGetCurrentContext()==EGL_NO_CONTEXT?"yes":"no");
    return ok;
}
int main(void) {
    char error[256]={0};
    LoopyGles *r=loopy_gles_create(NULL,2,2,error,sizeof(error));
    if (!r) { fprintf(stderr,"EGL init: %s\n",error);return 1; }
    const uint8_t background[]={20,40,80,0,20,40,80,0,9,9,9,9,20,40,80,0,20,40,80,0};
    const uint8_t clipped[]={90,0,0,255,0,50,0,128};
    const uint8_t corner[]={0,0,30,255};
    int ok=loopy_gles_begin(r,2,2)==0
        && loopy_gles_layer(r,background,2,2,12,1,0,0)==0
        && loopy_gles_layer(r,clipped,2,1,8,0,-1,0)==0
        && loopy_gles_layer(r,corner,1,1,4,0,1,1)==0;
    uint8_t pixels[16]={0};
    glReadPixels(0,0,2,2,GL_RGBA,GL_UNSIGNED_BYTE,pixels);
    const uint8_t p00[]={40,70,10,255}, p10[]={80,40,20,255}, p11[]={30,0,0,255};
    ok=ok && glGetError()==GL_NO_ERROR && expect_pixel(pixels,0,0,p00)
        && expect_pixel(pixels,1,0,p10) && expect_pixel(pixels,1,1,p11);
    ok=ok && loopy_gles_end(r)==0;
    if (eglGetCurrentContext()!=EGL_NO_CONTEXT) { fprintf(stderr,"context remained current\n");ok=0; }
    printf("%s pixels=%s context_unbound=%s\n",loopy_gles_info(r),ok?"pass":"fail",
        eglGetCurrentContext()==EGL_NO_CONTEXT?"yes":"no");
    loopy_gles_destroy(r);
    ok=high_resolution_and_error_cleanup() && ok;
    return ok?0:1;
}
