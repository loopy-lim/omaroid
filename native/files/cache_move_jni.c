#define _GNU_SOURCE
#include <jni.h>
#include <errno.h>
#include <fcntl.h>
#include <stdio.h>
#include <string.h>
#include <sys/stat.h>
#include <unistd.h>
#if !defined(__APPLE__)
#include <sys/syscall.h>
#endif

/* Publish an allowlisted generated file or initial HOME within its owned directory.
 * Zero means moved, one means destination exists, negative values are errno.
 * Holding the directory FD prevents a directory replacement during the move. */
static jint move_owned(JNIEnv *env, jstring temporary, jstring destination, int kind) {
    if (!temporary || !destination || kind < 0 || kind > 3) return -EINVAL;
    const char *source = (*env)->GetStringUTFChars(env, temporary, NULL);
    if (!source) return -ENOMEM;
    const char *target = (*env)->GetStringUTFChars(env, destination, NULL);
    if (!target) { (*env)->ReleaseStringUTFChars(env, temporary, source); return -ENOMEM; }
    int result = -EINVAL, directory = -1;
    size_t source_length = strlen(source), target_length = strlen(target);
    const char *source_name = strrchr(source, '/'), *target_name = strrchr(target, '/');
    if (source_length >= 4096 || target_length >= 4096 || source[0] != '/' || target[0] != '/'
            || !source_name || !target_name || source_name == source || target_name == target
            || source_name - source != target_name - target
            || memcmp(source, target, (size_t)(source_name - source)) != 0) goto finish;
    source_name++; target_name++;
    size_t name_length = strlen(source_name);
    if (kind == 0 && (name_length < 18 || name_length > 128 || strncmp(source_name, ".loopy-cache-", 13) != 0
            || strcmp(source_name + name_length - 4, ".tmp") != 0
            || (strcmp(target_name, "zcompdump-5.9.2") != 0 && strcmp(target_name, "zcompdump-5.9.2.zwc") != 0
                && strcmp(target_name, "zcompdump-5.9") != 0 && strcmp(target_name, "zcompdump-5.9.zwc") != 0))) goto finish;
    if (kind == 1) {
        if (name_length != 55 || strncmp(source_name, ".omarchy-home-init-", 19) != 0
                || strcmp(target_name, "omarchy-home") != 0) goto finish;
        for (size_t index = 19; index < 55; index++) {
            size_t offset = index - 19; char value = source_name[index];
            if (offset == 8 || offset == 13 || offset == 18 || offset == 23) {
                if (value != '-') goto finish;
            } else if (!((value >= '0' && value <= '9') || (value >= 'a' && value <= 'f'))) goto finish;
        }
    }
    if (kind == 2) {
        size_t prefix = 0;
        if (strncmp(target_name, "Hyprland-", 9) == 0) prefix = 9;
        else if (strncmp(target_name, "Hyprtoolkit-", 12) == 0) prefix = 12;
        else if (strncmp(target_name, "Aquamarine-", 11) == 0) prefix = 11;
        else if (strncmp(target_name, "HyprlandWatchdog-", 17) == 0) prefix = 17;
        if (name_length != 54 || strncmp(source_name, ".loopy-native-", 14) != 0
                || strcmp(source_name + 50, ".tmp") != 0 || prefix == 0
                || strlen(target_name) != prefix + 64) goto finish;
        for (size_t index = 14; index < 50; index++) {
            size_t offset = index - 14; char value = source_name[index];
            if (offset == 8 || offset == 13 || offset == 18 || offset == 23) {
                if (value != '-') goto finish;
            } else if (!((value >= '0' && value <= '9') || (value >= 'a' && value <= 'f'))) goto finish;
        }
        for (size_t index = prefix; index < prefix + 64; index++) {
            char value = target_name[index];
            if (!((value >= '0' && value <= '9') || (value >= 'a' && value <= 'f'))) goto finish;
        }
    }
    if (kind == 3) {
        if (name_length != 51 || strncmp(source_name, ".loopy-art-", 11) != 0
                || strcmp(source_name + 47, ".tmp") != 0
                || (strcmp(target_name, "screensaver.txt") != 0 && strcmp(target_name, "about.txt") != 0)) goto finish;
        for (size_t index = 11; index < 47; index++) {
            size_t offset = index - 11; char value = source_name[index];
            if (offset == 8 || offset == 13 || offset == 18 || offset == 23) {
                if (value != '-') goto finish;
            } else if (!((value >= '0' && value <= '9') || (value >= 'a' && value <= 'f'))) goto finish;
        }
    }
    char parent[4096];
    size_t parent_length = (size_t)((source_name - 1) - source);
    memcpy(parent, source, parent_length); parent[parent_length] = '\0';
    directory = open(parent, O_RDONLY | O_DIRECTORY | O_CLOEXEC | O_NOFOLLOW);
    if (directory < 0) { result = -errno; goto finish; }
    struct stat dir_stat, file_stat;
    if (fstat(directory, &dir_stat) != 0 || fstatat(directory, source_name, &file_stat, AT_SYMLINK_NOFOLLOW) != 0) {
        result = -errno; goto finish;
    }
    if (dir_stat.st_uid != getuid() || file_stat.st_uid != getuid()
            || (kind == 1 ? !S_ISDIR(file_stat.st_mode) : !S_ISREG(file_stat.st_mode))) {
        result = -EACCES; goto finish;
    }
#if defined(__ANDROID__)
    if (getuid() < 10000) { result = -EACCES; goto finish; }
#endif
#if defined(__APPLE__)
    int moved = renameatx_np(directory, source_name, directory, target_name, RENAME_EXCL);
#else
    int moved = (int)syscall(SYS_renameat2, directory, source_name, directory, target_name, 1 /* RENAME_NOREPLACE */);
#endif
    result = moved == 0 ? 0 : errno == EEXIST ? 1 : -errno;
finish:
    if (directory >= 0) close(directory);
    (*env)->ReleaseStringUTFChars(env, destination, target);
    (*env)->ReleaseStringUTFChars(env, temporary, source);
    return result;
}

JNIEXPORT jint JNICALL Java_dev_loopy_desktop_CacheFilePublisher_moveNoReplace(
    JNIEnv *env, jclass clazz, jstring temporary, jstring destination) {
    (void)clazz; return move_owned(env, temporary, destination, 0);
}

JNIEXPORT jint JNICALL Java_dev_loopy_desktop_HomeFilePublisher_moveNoReplace(
    JNIEnv *env, jclass clazz, jstring temporary, jstring destination) {
    (void)clazz; return move_owned(env, temporary, destination, 1);
}

JNIEXPORT jint JNICALL Java_dev_loopy_desktop_OmarchyNativeUpdate_moveNoReplace(
    JNIEnv *env, jclass clazz, jstring temporary, jstring destination) {
    (void)clazz; return move_owned(env, temporary, destination, 2);
}

JNIEXPORT jint JNICALL Java_dev_loopy_desktop_HomeFilePublisher_moveArtworkNoReplace(
    JNIEnv *env, jclass clazz, jstring temporary, jstring destination) {
    (void)clazz; return move_owned(env, temporary, destination, 3);
}
