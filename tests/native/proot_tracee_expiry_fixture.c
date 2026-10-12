/* Standalone PRoot tracee probe; self-expires and writes no files. */
#include <signal.h>
#include <stdio.h>
#include <unistd.h>

int main(void) {
    if (signal(SIGALRM, SIG_DFL) == SIG_ERR) return 70;
    alarm(4);
    printf("READY %ld\n", (long)getpid());
    if (fflush(stdout)) return 71;
    for (;;) pause();
}
