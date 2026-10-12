/* Self-expiring ptrace fixture. Signals only forked fixture children;
 * never signals a device app or changes device policy. */
#define _GNU_SOURCE
#include <errno.h>
#include <signal.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/prctl.h>
#include <sys/ptrace.h>
#include <sys/types.h>
#include <sys/wait.h>
#include <time.h>
#include <unistd.h>

static unsigned long selected_options(void) {
#include "selected_options.h"
    return default_ptrace_options;
}

struct ready { pid_t child; int code; unsigned long options; };

static void tracer(int output) {
    alarm(3);
    pid_t child = fork();
    if (child < 0) _exit(70);
    if (child == 0) {
        close(output);
        alarm(4);
        if (ptrace(PTRACE_TRACEME, 0, NULL, NULL)) _exit(71);
        raise(SIGSTOP);
        for (;;) pause();
    }
    int status;
    struct ready row = {child, 0, selected_options()};
    if (waitpid(child, &status, 0) != child || !WIFSTOPPED(status)
        || ptrace(PTRACE_SETOPTIONS, child, NULL, (void *)row.options)
        || ptrace(PTRACE_CONT, child, NULL, NULL)) {
        row.code = 72;
        kill(child, SIGKILL);
        waitpid(child, NULL, 0);
    }
    if (write(output, &row, sizeof(row)) != sizeof(row)) {
        kill(child, SIGKILL); waitpid(child, NULL, 0); _exit(73);
    }
    close(output);
    if (row.code) _exit(row.code);
    for (;;) pause();
}

int main(void) {
    alarm(8);
    if (prctl(PR_SET_CHILD_SUBREAPER, 1, 0, 0, 0)) return 74;
    int pipefd[2];
    if (pipe(pipefd)) return 70;
    pid_t owner = fork();
    if (owner < 0) return 70;
    if (owner == 0) { close(pipefd[0]); tracer(pipefd[1]); }
    close(pipefd[1]);
    struct ready row = {-1, 70, 0};
    ssize_t bytes = read(pipefd[0], &row, sizeof(row)); close(pipefd[0]);
    kill(owner, SIGKILL);
    int owner_status;
    if (waitpid(owner, &owner_status, 0) != owner) return 75;
    if (bytes != sizeof(row) || row.code || row.child <= 1) return 76;
    int status = 0, died = 0;
    struct timespec delay = {0, 10000000};
    for (int i = 0; i < 50; i++) {
        pid_t result = waitpid(row.child, &status, WNOHANG);
        if (result == row.child) { died = 1; break; }
        if (result < 0 && errno != EINTR) return 77;
        nanosleep(&delay, NULL);
    }
    if (!died) {
        if (kill(row.child, SIGKILL) || waitpid(row.child, &status, 0) != row.child) return 78;
    }
    int leftover_status;
    pid_t leftover = waitpid(-1, &leftover_status, WNOHANG);
    int clean = leftover < 0 && errno == ECHILD;
    printf("{\"nativeUID\":%ld,\"ptraceOptions\":%lu,\"traceeKilledOnTracerExit\":%s,"
           "\"fixtureCleanupConfirmed\":%s,\"traceeSignal\":%d}\n", (long)getuid(),
           row.options, died ? "true" : "false", clean ? "true" : "false",
           WIFSIGNALED(status) ? WTERMSIG(status) : 0);
    return !clean ? 79 : died ? 0 : 42;
}
