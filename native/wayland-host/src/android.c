#include <jni.h>
#include <android/native_window.h>
#include <android/native_window_jni.h>
#include <stdint.h>
#include <string.h>
typedef struct { void *bits; int32_t width,height,stride; } LoopyFrame;
void *loopy_window_from_surface(JNIEnv *env,jobject surface) {
    ANativeWindow *window=ANativeWindow_fromSurface(env,surface);
    if (window && ANativeWindow_setBuffersGeometry(window,0,0,WINDOW_FORMAT_RGBA_8888)!=0) {
        ANativeWindow_release(window); return NULL;
    }
    return window;
}
void loopy_window_release(void *window) { ANativeWindow_release(window); }
int32_t loopy_window_width(void *window) { return ANativeWindow_getWidth(window); }
int32_t loopy_window_height(void *window) { return ANativeWindow_getHeight(window); }
int loopy_window_lock(void *window,LoopyFrame *frame) {
    ANativeWindow_Buffer buffer;
    int rc=ANativeWindow_lock(window,&buffer,NULL);
    if (rc) return rc;
    frame->bits=buffer.bits;frame->width=buffer.width;frame->height=buffer.height;frame->stride=buffer.stride;
    if (buffer.format!=WINDOW_FORMAT_RGBA_8888) { ANativeWindow_unlockAndPost(window);return -1; }
    return 0;
}
int loopy_window_post(void *window) { return ANativeWindow_unlockAndPost(window); }
int loopy_jni_path(JNIEnv *env,jstring string,char *output,int capacity) {
    if (!string) return 0;
    const char *text=(*env)->GetStringUTFChars(env,string,NULL);
    if (!text) return 0;
    size_t length=strlen(text);int valid=length>0 && length<(size_t)capacity;
    if (valid) memcpy(output,text,length+1);
    (*env)->ReleaseStringUTFChars(env,string,text);return valid;
}
jstring loopy_jni_string(JNIEnv *env,const char *text) { return (*env)->NewStringUTF(env,text); }
int loopy_jni_utf16_length(JNIEnv *env,jstring string) {
    return string ? (*env)->GetStringLength(env,string) : -1;
}
int loopy_jni_utf16_copy(JNIEnv *env,jstring string,uint16_t *output,int length) {
    (*env)->GetStringRegion(env,string,0,length,output);
    return !(*env)->ExceptionCheck(env);
}
jstring loopy_jni_utf16_string(JNIEnv *env,const uint16_t *text,int length) {
    return (*env)->NewString(env,text,length);
}
