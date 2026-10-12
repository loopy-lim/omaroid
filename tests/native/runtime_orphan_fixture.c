/* Disposable real fork/setsid fixture. It never signals any PID or changes
 * global policy. Every process self-expires within eight seconds. */
#define _POSIX_C_SOURCE 200809L
#include <errno.h>
#include <fcntl.h>
#include <signal.h>
#include <stdio.h>
#include <string.h>
#include <sys/types.h>
#include <sys/wait.h>
#include <time.h>
#include <unistd.h>

static int await_gate(const char *path) {
    struct timespec begin, now, pause = {0, 2000000};
    if (clock_gettime(CLOCK_MONOTONIC, &begin)) return -1;
    do {
        if (access(path, F_OK) == 0) return 0;
        if (errno != ENOENT) return -1;
        nanosleep(&pause, NULL);
        if (clock_gettime(CLOCK_MONOTONIC, &now)) return -1;
    } while (now.tv_sec - begin.tv_sec < 8);
    return -1;
}

int main(int argc, char **argv) {
    if (argc == 3 && !strcmp(argv[1], "--sentinel")) return await_gate(argv[2]) ? 71 : 0;
    if (argc != 4 || argv[1][0] != '/' || argv[2][0] != '/' || argv[3][0] != '/') return 64;
    int pids[2];
    if (pipe(pids)) return 70;
    pid_t intermediate = fork();
    if (intermediate < 0) return 70;
    if (intermediate == 0) {
        close(pids[0]);
        pid_t daemon = fork();
        if (daemon < 0) _exit(70);
        if (daemon == 0) {
            close(pids[1]);
            if (setsid() < 0) _exit(70);
            signal(SIGTERM, SIG_IGN);
            _exit(await_gate(argv[2]) ? 71 : 42);
        }
        ssize_t sent = write(pids[1], &daemon, sizeof(daemon));
        close(pids[1]); _exit(sent == sizeof(daemon) ? 0 : 70);
    }
    close(pids[1]);
    pid_t daemon = -1;
    ssize_t received = read(pids[0], &daemon, sizeof(daemon)); close(pids[0]);
    int status;
    pid_t reaped;
    do { reaped = waitpid(intermediate, &status, 0); } while (reaped < 0 && errno == EINTR);
    if (received != sizeof(daemon) || reaped != intermediate || !WIFEXITED(status) || WEXITSTATUS(status)) return 70;
    int fd = open(argv[1], O_WRONLY | O_CREAT | O_EXCL | O_CLOEXEC, 0600);
    if (fd < 0) return 70;
    FILE *output = fdopen(fd, "w");
    if (output == NULL) { close(fd); return 70; }
    fprintf(output, "%ld %ld\n", (long)getpid(), (long)daemon);
    if (fclose(output)) return 70;
    return await_gate(argv[3]) ? 71 : 17;
}
