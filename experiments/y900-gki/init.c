#include <errno.h>
#include <fcntl.h>
#include <linux/filter.h>
#include <linux/seccomp.h>
#include <stddef.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/mount.h>
#include <sys/prctl.h>
#include <sys/ptrace.h>
#include <sys/reboot.h>
#include <sys/syscall.h>
#include <sys/wait.h>
#include <unistd.h>

static int serial;

static void check(int ok, const char *step) {
    if (!ok) {
        dprintf(serial, "OMAROID FAIL %s errno=%d\n", step, errno);
        _exit(1);
    }
}

static void control(const char *path, const char *value) {
    int fd = open(path, O_WRONLY);
    check(fd >= 0, path);
    check(write(fd, value, strlen(value)) == (ssize_t)strlen(value), path);
    close(fd);
}

static void trace_getppid(void) {
    struct sock_filter filter[] = {
        BPF_STMT(BPF_LD | BPF_W | BPF_ABS, offsetof(struct seccomp_data, nr)),
        BPF_JUMP(BPF_JMP | BPF_JEQ | BPF_K, SYS_getppid, 0, 1),
        BPF_STMT(BPF_RET | BPF_K, SECCOMP_RET_TRACE),
        BPF_STMT(BPF_RET | BPF_K, SECCOMP_RET_ALLOW),
    };
    struct sock_fprog program = {.len = sizeof(filter) / sizeof(*filter), .filter = filter};
    pid_t child = fork();
    check(child >= 0, "fork");
    if (!child) {
        check(ptrace(PTRACE_TRACEME, 0, 0, 0) == 0, "traceme");
        raise(SIGSTOP);
        check(prctl(PR_SET_NO_NEW_PRIVS, 1, 0, 0, 0) == 0, "no_new_privs");
        check(prctl(PR_SET_SECCOMP, SECCOMP_MODE_FILTER, &program, 0, 0) == 0, "filter");
        _exit(syscall(SYS_getppid) == 1 ? 0 : 2);
    }
    int status;
    check(waitpid(child, &status, 0) == child && WIFSTOPPED(status) && WSTOPSIG(status) == SIGSTOP, "stop");
    check(ptrace(PTRACE_SETOPTIONS, child, 0, PTRACE_O_TRACESECCOMP) == 0, "options");
    check(ptrace(PTRACE_CONT, child, 0, 0) == 0, "continue");
    check(waitpid(child, &status, 0) == child && WIFSTOPPED(status) &&
              (status >> 16) == PTRACE_EVENT_SECCOMP, "seccomp stop");
    check(ptrace(PTRACE_CONT, child, 0, 0) == 0, "resume");
    check(waitpid(child, &status, 0) == child && WIFEXITED(status) && !WEXITSTATUS(status), "getppid result");
}

static void run_proot(const char *mode) {
    const char *event = "/trace/events/seccomp/seccomp_ptrace_wait/enable";
    int reset = open("/trace/trace", O_WRONLY | O_TRUNC);
    check(reset >= 0, "trace reset");
    close(reset);
    control(event, "1");
    int probes[2];
    check(pipe(probes) == 0, "probe pipe");
    pid_t child = fork();
    check(child >= 0, "proot fork");
    if (!child) {
        close(probes[0]);
        check(dup2(probes[1], STDOUT_FILENO) == STDOUT_FILENO, "probe output");
        close(probes[1]);
        dup2(serial, STDERR_FILENO);
        setenv("PROOT_Y900_FAST_PATHS", mode, 1);
        setenv("PROOT_TMP_DIR", "/tmp", 1);
        setenv("PROOT_LOADER", "/loader", 1);
        setenv("PROOT_EXITKILL", "1", 1);
        execl("/proot", "proot", "-r", "/", "-b", "/payload:/mount", "-w", "/mount", "/init", "probe", NULL);
        _exit(127);
    }
    close(probes[1]);
    int count = 0, status;
    char marker;
    ssize_t got;
    while ((got = read(probes[0], &marker, 1)) > 0) {
        check(marker == '+', "lstat marker");
        count++;
    }
    check(got == 0, "probe read");
    close(probes[0]);
    check(waitpid(child, &status, 0) == child && WIFEXITED(status) && !WEXITSTATUS(status), "proot result");
    control(event, "0");
    FILE *trace = fopen("/trace/trace", "r");
    check(trace != NULL, "trace open");
    char line[1024];
    int links = 0;
    while (fgets(line, sizeof(line), trace)) {
        char *event_line = strstr(line, "seccomp_ptrace_wait: ");
        int nr;
        unsigned long long ns;
        if (event_line && sscanf(event_line, "seccomp_ptrace_wait: nr=%d elapsed_ns=%llu", &nr, &ns) == 2 &&
            nr == SYS_readlinkat && ns > 0)
            links++;
    }
    check(!ferror(trace) && links == 9, "readlinkat events");
    fclose(trace);
    check(count == (mode[0] == '1' ? 8 : 16), "tracer lstat count");
    dprintf(serial, "OMAROID PASS proot fast=%s readlinkat=%d tracer_lstat=%d\n", mode, links, count);
}

static int guest_probe(void) {
    char target[16];
    for (int i = 0; i < 8; i++) {
        if (readlink("/mount/link", target, sizeof(target)) != 4 || memcmp(target, "data", 4))
            return 3;
        int fd = open("link", O_RDONLY);
        if (fd < 0 || read(fd, target, 4) != 4 || memcmp(target, "test", 4))
            return 4;
        close(fd);
    }
    return readlink("/mount/missing", target, sizeof(target)) == -1 && errno == ENOENT ? 0 : 5;
}

int main(int argc, char **argv) {
    if (argc == 2 && !strcmp(argv[1], "probe"))
        return guest_probe();
    if (getpid() != 1)
        return 2;
    serial = open("/dev/ttyAMA0", O_WRONLY | O_NOCTTY);
    check(serial >= 0, "serial");
    check(mount("tracefs", "/trace", "tracefs", 0, NULL) == 0, "tracefs");
    const char *event = "/trace/events/seccomp/seccomp_ptrace_wait/enable";
    control("/trace/tracing_on", "1");
    trace_getppid();
    control(event, "1");
    trace_getppid();
    control(event, "0");
    trace_getppid();
    int fd = open("/trace/trace", O_RDONLY);
    check(fd >= 0, "trace");
    char buf[16384] = {0};
    size_t size = 0;
    ssize_t n;
    while ((n = read(fd, buf + size, sizeof(buf) - 1 - size)) > 0)
        size += n;
    check(n == 0 && size < sizeof(buf) - 1, "read");
    char *match = strstr(buf, "seccomp_ptrace_wait: ");
    int nr = -1;
    unsigned long long ns = 0;
    check(match && !strstr(match + 1, "seccomp_ptrace_wait: ") &&
              sscanf(match, "seccomp_ptrace_wait: nr=%d elapsed_ns=%llu", &nr, &ns) == 2 &&
              nr == SYS_getppid && ns > 0, "off/on/off");
    dprintf(serial, "OMAROID PASS seccomp_ptrace_wait nr=%d events=1 calls=3\n", nr);
    if (access("/proot", X_OK) == 0) {
        check(mount("proc", "/proc", "proc", 0, NULL) == 0, "proc");
        run_proot("0");
        run_proot("1");
    }
    reboot(RB_POWER_OFF);
    return 1;
}
