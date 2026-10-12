#define _POSIX_C_SOURCE 200809L
#ifdef __APPLE__
#define _DARWIN_C_SOURCE
#endif
#include <errno.h>
#include <fcntl.h>
#include <limits.h>
#include <dirent.h>
#include <signal.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/types.h>
#include <sys/wait.h>
#include <time.h>
#include <unistd.h>
#ifdef __linux__
#include <sys/prctl.h>
#elif defined(__APPLE__)
#include <libproc.h>
#include <sys/proc.h>
#endif

/* Java owns this supervisor. Only its child process group receives signals. */
static volatile sig_atomic_t stop_requested;

static void request_stop(int signal_number) {
    (void) signal_number;
    stop_requested = 1;
}

static void pause_briefly(void) {
    struct timespec pause = {0, 2000000};
    nanosleep(&pause, NULL);
}

#ifdef __linux__
static int kill_owned_child(pid_t pid) {
    int status;
    pid_t checked;
    do { checked = waitpid(pid, &status, WNOHANG); } while (checked < 0 && errno == EINTR);
    if (checked == 0 && kill(pid, SIGKILL) != 0 && errno != ESRCH) return -1;
    return 0;
}

/* CONFIG_PROC_CHILDREN is optional (including on Android emulator kernels).
 * stat PPID is only a candidate: waitpid verifies actual ownership before kill. */
static int scan_owned_children(void) {
    DIR *processes = opendir("/proc");
    if (processes == NULL) return -1;
    struct dirent *entry;
    int result = 0;
    while ((entry = readdir(processes)) != NULL) {
        char *end;
        long pid = strtol(entry->d_name, &end, 10);
        if (*entry->d_name == 0 || *end != 0 || pid <= 1 || pid > INT_MAX) continue;
        char path[64], line[4096];
        snprintf(path, sizeof(path), "/proc/%ld/stat", pid);
        FILE *stat = fopen(path, "r");
        if (stat == NULL) continue;
        char *read = fgets(line, sizeof(line), stat);
        fclose(stat);
        if (read == NULL) continue;
        char *fields = strrchr(line, ')');
        char state;
        long parent;
        if (fields != NULL && sscanf(fields + 1, " %c %ld", &state, &parent) == 2
            && parent == (long) getpid() && kill_owned_child((pid_t) pid) != 0) {
            result = -1;
            break;
        }
    }
    closedir(processes);
    return result;
}

/* Every listed process is our direct child, including subreaper adoptions.
 * waitpid(..., WNOHANG)==0 pins its ownership until we reap it, so a reused
 * unrelated PID cannot receive our signal. Repeat as deeper children orphan. */
static int cleanup_descendants(void) {
    char path[96];
    snprintf(path, sizeof(path), "/proc/self/task/%ld/children", (long) getpid());
    for (int attempt = 0; attempt < 1000; ++attempt) {
        FILE *children = fopen(path, "r");
        if (children != NULL) {
            long listed;
            while (fscanf(children, "%ld", &listed) == 1) {
                if (listed > 1 && listed <= INT_MAX && kill_owned_child((pid_t) listed) != 0) {
                    fclose(children);
                    perror("runtime descendant kill");
                    return -1;
                }
            }
            fclose(children);
        } else if (scan_owned_children() != 0) {
            perror("runtime owned children scan");
            return -1;
        }
        int status;
        pid_t reaped;
        do { reaped = waitpid(-1, &status, WNOHANG); } while (reaped > 0);
        if (reaped < 0 && errno == ECHILD) return 0;
        if (reaped < 0 && errno != EINTR) { perror("runtime descendant wait"); return -1; }
        pause_briefly();
    }
    fputs("runtime descendants did not exit\n", stderr);
    return -1;
}
#elif defined(__APPLE__)
/* Host-test fallback: snapshot known descendants and guard their birth times.
 * Android uses the stronger direct-child/subreaper ownership above. */
struct owned_child { pid_t pid; uint64_t seconds, micros; int live; };
static struct owned_child owned[4096];
static size_t owned_count;
static int still_owned(struct owned_child *child) {
    struct proc_bsdinfo info;
    if (proc_pidinfo(child->pid, PROC_PIDTBSDINFO, 0, &info, sizeof(info)) != sizeof(info)
        || info.pbi_start_tvsec != child->seconds || info.pbi_start_tvusec != child->micros
        || info.pbi_status == SZOMB) child->live = 0;
    return child->live;
}

static int collect_children(pid_t parent) {
    pid_t pids[4096];
    int count = proc_listchildpids(parent, pids, sizeof(pids));
    if (count < 0) return -1;
    for (int i = 0; i < count; ++i) {
        struct proc_bsdinfo info;
        if (proc_pidinfo(pids[i], PROC_PIDTBSDINFO, 0, &info, sizeof(info)) != sizeof(info)
            || info.pbi_ppid != (uint32_t) parent || info.pbi_status == SZOMB) continue;
        int known = 0;
        for (size_t j = 0; j < owned_count; ++j) {
            if (owned[j].pid == pids[i] && owned[j].seconds == info.pbi_start_tvsec
                && owned[j].micros == info.pbi_start_tvusec) known = 1;
        }
        if (known) continue;
        if (owned_count == sizeof(owned) / sizeof(owned[0])) return -1;
        owned[owned_count++] = (struct owned_child) {pids[i], info.pbi_start_tvsec, info.pbi_start_tvusec, 1};
    }
    return 0;
}

static int collect_descendants(pid_t root_child) {
    if (collect_children(root_child) != 0) return -1;
    for (size_t i = 0; i < owned_count; ++i) {
        if (still_owned(&owned[i]) && collect_children(owned[i].pid) != 0) return -1;
    }
    return 0;
}

static int cleanup_descendants(void) {
    for (int attempt = 0; attempt < 1000; ++attempt) {
        int live = 0;
        for (size_t i = 0; i < owned_count; ++i) {
            if (!still_owned(&owned[i])) continue;
            live = 1;
            if (kill(owned[i].pid, SIGKILL) != 0 && errno != ESRCH) return -1;
        }
        if (!live) return 0;
        pause_briefly();
    }
    return -1;
}
#endif

int main(int argc, char **argv) {
    if (argc < 2 || argv[1][0] != '/') {
        fputs("runtime supervisor requires an absolute executable\n", stderr);
        return 64;
    }
    struct sigaction action = {0};
    action.sa_handler = request_stop;
    sigemptyset(&action.sa_mask);
    sigaction(SIGTERM, &action, NULL);
    sigaction(SIGINT, &action, NULL);
    sigaction(SIGHUP, &action, NULL);
    sigset_t blocked, previous;
    sigemptyset(&blocked);
    sigaddset(&blocked, SIGTERM);
    sigaddset(&blocked, SIGINT);
    sigaddset(&blocked, SIGHUP);
    sigprocmask(SIG_BLOCK, &blocked, &previous);
#ifdef __linux__
    /* Adopt orphaned descendants so ordinary same-group children are reaped. */
    if (prctl(PR_SET_CHILD_SUBREAPER, 1, 0, 0, 0) != 0) {
        perror("runtime subreaper");
        return 70;
    }
#endif
    pid_t parent = getpid();
    pid_t child = fork();
    if (child < 0) { perror("runtime fork"); return 70; }
    if (child == 0) {
        if (setpgid(0, 0) != 0) _exit(70);
#ifdef __linux__
        if (prctl(PR_SET_PDEATHSIG, SIGKILL) != 0 || getppid() != parent) _exit(70);
#else
        (void) parent;
#endif
        sigprocmask(SIG_SETMASK, &previous, NULL);
        execv(argv[1], argv + 1);
        perror("runtime exec");
        _exit(127);
    }
    /* Resolve the fork/setpgid race before cancellation signals are unblocked. */
    if (setpgid(child, child) != 0 && errno != EACCES && errno != ESRCH) {
        perror("runtime process group");
        kill(child, SIGKILL);
    }
    sigprocmask(SIG_SETMASK, &previous, NULL);
    int status = 0;
    for (;;) {
#ifdef __APPLE__
        if (collect_descendants(child) != 0) stop_requested = 1;
        /* Keep the group leader unreaped while terminating its remaining group;
         * its PID therefore cannot be recycled into an unrelated process group. */
        siginfo_t exited = {0};
        if (waitid(P_PID, (id_t) child, &exited, WEXITED | WNOHANG | WNOWAIT) == 0 && exited.si_pid == child) {
            kill(-child, SIGKILL);
        }
#endif
        if (stop_requested) {
            kill(-child, SIGKILL);
            kill(child, SIGKILL);
        }
        /* While the leader stays alive, adopted daemon exits are still ours
         * to reap. Only the leader's own status ends the session below. */
        pid_t reaped = waitpid(
#ifdef __linux__
                              -1,
#else
                              child,
#endif
                              &status,
#ifdef __APPLE__
                              WNOHANG
#else
                              0
#endif
        );
        if (reaped == child) break;
        if (reaped == 0) { pause_briefly(); continue; }
        if (reaped < 0 && errno == EINTR) continue;
        if (reaped < 0) { perror("runtime wait"); return 70; }
    }
#ifdef __linux__
    if (cleanup_descendants() != 0) return 70;
#elif defined(__APPLE__)
    int cleaned = cleanup_descendants();
    if (cleaned != 0) return 70;
#endif
    if (WIFEXITED(status)) return WEXITSTATUS(status);
    if (WIFSIGNALED(status)) return 128 + WTERMSIG(status);
    return 70;
}
