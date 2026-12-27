#include <errno.h>
#include <string.h>
#include <sys/stat.h>
#include <unistd.h>

int __real_lstat(const char *, struct stat *);

int __wrap_lstat(const char *path, struct stat *st) {
    if (strcmp(path, "/payload/link") == 0) {
        int saved = errno;
        if (write(STDOUT_FILENO, "+", 1) != 1)
            _exit(125);
        errno = saved;
    }
    return __real_lstat(path, st);
}
