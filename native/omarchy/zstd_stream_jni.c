/* BSD-3-Clause Zstandard decoder; Java owns lifetime and serializes read/close. */
#include <jni.h>
#include <stdint.h>
#include <zstd.h>

static void fail(JNIEnv *env, const char *message) {
    if ((*env)->ExceptionCheck(env)) return;
    jclass type = (*env)->FindClass(env, "java/io/IOException");
    if (type) (*env)->ThrowNew(env, type, message);
}

JNIEXPORT jlong JNICALL Java_dev_loopy_desktop_ZstdInputStream_create(
        JNIEnv *env, jclass type, jint window_log_max) {
    (void)type;
    if (window_log_max < 10 || window_log_max > 27) {
        fail(env, "Zstandard window budget is invalid"); return 0;
    }
    ZSTD_DStream *stream = ZSTD_createDStream();
    if (!stream) { fail(env, "Zstandard decoder allocation failed"); return 0; }
    size_t result = ZSTD_initDStream(stream);
    if (!ZSTD_isError(result)) result = ZSTD_DCtx_setParameter(stream, ZSTD_d_windowLogMax, window_log_max);
    if (ZSTD_isError(result)) {
        ZSTD_freeDStream(stream);
        fail(env, ZSTD_getErrorName(result)); return 0;
    }
    return (jlong)(intptr_t)stream;
}

JNIEXPORT jlong JNICALL Java_dev_loopy_desktop_ZstdInputStream_decode(
        JNIEnv *env, jclass type, jlong handle, jbyteArray input,
        jint offset, jint length, jbyteArray output) {
    (void)type;
    if (!handle || !input || !output || offset < 0 || length < 0 || length > 65536) {
        fail(env, "Zstandard decoder arguments are invalid"); return 0;
    }
    jsize input_size = (*env)->GetArrayLength(env, input);
    jsize output_size = (*env)->GetArrayLength(env, output);
    if (offset > input_size - length || output_size != 65536) {
        fail(env, "Zstandard decoder buffer bounds are invalid"); return 0;
    }
    jbyte *in = (*env)->GetByteArrayElements(env, input, NULL);
    if (!in) return 0;
    jbyte *out = (*env)->GetByteArrayElements(env, output, NULL);
    if (!out) { (*env)->ReleaseByteArrayElements(env, input, in, JNI_ABORT); return 0; }
    ZSTD_inBuffer compressed = {(const void *)(in + offset), (size_t)length, 0};
    ZSTD_outBuffer decoded = {(void *)out, (size_t)output_size, 0};
    size_t result = ZSTD_decompressStream((ZSTD_DStream *)(intptr_t)handle, &decoded, &compressed);
    (*env)->ReleaseByteArrayElements(env, output, out, 0);
    (*env)->ReleaseByteArrayElements(env, input, in, JNI_ABORT);
    if (ZSTD_isError(result)) { fail(env, ZSTD_getErrorName(result)); return 0; }
    uint64_t state = ((uint64_t)compressed.pos << 32) | (uint64_t)decoded.pos;
    if (result == 0) state |= UINT64_C(1) << 63;
    return (jlong)state;
}

JNIEXPORT void JNICALL Java_dev_loopy_desktop_ZstdInputStream_release(
        JNIEnv *env, jclass type, jlong handle) {
    (void)env; (void)type;
    if (handle) ZSTD_freeDStream((ZSTD_DStream *)(intptr_t)handle);
}
