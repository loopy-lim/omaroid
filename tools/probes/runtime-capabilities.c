#define _GNU_SOURCE
#include <errno.h>
#include <fcntl.h>
#include <linux/memfd.h>
#include <linux/uinput.h>
#include <sched.h>
#include <signal.h>
#include <stddef.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/mman.h>
#include <sys/ioctl.h>
#include <sys/prctl.h>
#include <sys/ptrace.h>
#include <sys/socket.h>
#include <sys/stat.h>
#include <sys/syscall.h>
#include <sys/types.h>
#include <sys/utsname.h>
#include <sys/wait.h>
#include <unistd.h>

static int critical_failures;

static void guard_child(pid_t parent) {
    if (prctl(PR_SET_PDEATHSIG, SIGKILL) < 0 || getppid() != parent) _exit(1);
}

static void result(const char *name, int ok, int error, int critical) {
    printf("%s=%s errno=%d\n", name, ok ? "PASS" : "UNAVAILABLE", error);
    fflush(stdout);
    if (!ok && critical) critical_failures++;
}

static int send_fd(int socket, int fd) {
    char byte = 'F';
    struct iovec iov = {.iov_base = &byte, .iov_len = 1};
    char control[CMSG_SPACE(sizeof(int))] = {0};
    struct msghdr msg = {.msg_iov = &iov, .msg_iovlen = 1,
                         .msg_control = control, .msg_controllen = sizeof(control)};
    struct cmsghdr *header = CMSG_FIRSTHDR(&msg);
    header->cmsg_level = SOL_SOCKET;
    header->cmsg_type = SCM_RIGHTS;
    header->cmsg_len = CMSG_LEN(sizeof(int));
    memcpy(CMSG_DATA(header), &fd, sizeof(fd));
    return sendmsg(socket, &msg, 0) == 1 ? 0 : -1;
}

static int receive_fd(int socket) {
    char byte;
    struct iovec iov = {.iov_base = &byte, .iov_len = 1};
    char control[CMSG_SPACE(sizeof(int))] = {0};
    struct msghdr msg = {.msg_iov = &iov, .msg_iovlen = 1,
                         .msg_control = control, .msg_controllen = sizeof(control)};
    if (recvmsg(socket, &msg, 0) != 1 || (msg.msg_flags & MSG_CTRUNC)) return -1;
    struct cmsghdr *header = CMSG_FIRSTHDR(&msg);
    if (!header || header->cmsg_level != SOL_SOCKET || header->cmsg_type != SCM_RIGHTS ||
        header->cmsg_len != CMSG_LEN(sizeof(int))) return -1;
    int fd;
    memcpy(&fd, CMSG_DATA(header), sizeof(fd));
    return fd;
}

static void check_memfd_ipc(void) {
    const char payload[] = "loopy-runtime-ipc";
    int fd = syscall(__NR_memfd_create, "loopy-runtime-probe", MFD_CLOEXEC);
    if (fd < 0) {
        result("memfd_shared_mmap", 0, errno, 1);
        result("scm_rights_independent_map", 0, errno, 1);
        return;
    }
    int error = 0;
    if (ftruncate(fd, sizeof(payload)) < 0) error = errno;
    void *mapping = MAP_FAILED;
    if (!error) {
        mapping = mmap(NULL, sizeof(payload), PROT_READ | PROT_WRITE, MAP_SHARED, fd, 0);
        if (mapping == MAP_FAILED) error = errno;
    }
    if (!error) memcpy(mapping, payload, sizeof(payload));
    int sockets[2] = {-1, -1};
    if (!error && socketpair(AF_UNIX, SOCK_DGRAM | SOCK_CLOEXEC, 0, sockets) < 0)
        error = errno;
    if (error) {
        result("memfd_shared_mmap", 0, error, 1);
        result("scm_rights_independent_map", 0, error, 1);
        if (sockets[0] >= 0) close(sockets[0]);
        if (sockets[1] >= 0) close(sockets[1]);
        if (mapping != MAP_FAILED) munmap(mapping, sizeof(payload));
        close(fd);
        return;
    }
    pid_t parent = getpid();
    pid_t child = fork();
    if (child == 0) {
        guard_child(parent);
        close(sockets[0]);
        close(fd);
        munmap(mapping, sizeof(payload));
        int received = receive_fd(sockets[1]);
        if (received < 0) _exit(1);
        void *independent = mmap(NULL, sizeof(payload), PROT_READ | PROT_WRITE,
                                 MAP_SHARED, received, 0);
        close(received);
        if (independent == MAP_FAILED) _exit(2);
        int matches = memcmp(independent, payload, sizeof(payload)) == 0;
        if (matches) ((char *)independent)[0] = 'L';
        munmap(independent, sizeof(payload));
        close(sockets[1]);
        _exit(matches ? 0 : 3);
    }
    close(sockets[1]);
    if (child < 0) error = errno;
    else if (send_fd(sockets[0], fd) < 0) error = errno;
    close(sockets[0]);
    int status = 0;
    if (child > 0 && waitpid(child, &status, 0) < 0 && !error) error = errno;
    int ipc_ok = !error && WIFEXITED(status) && WEXITSTATUS(status) == 0;
    int shared_ok = ipc_ok && ((char *)mapping)[0] == 'L';
    result("scm_rights_independent_map", ipc_ok, error ? error : (ipc_ok ? 0 : EIO), 1);
    result("memfd_shared_mmap", shared_ok, error ? error : (shared_ok ? 0 : EIO), 1);
    munmap(mapping, sizeof(payload));
    close(fd);
}

static void check_ptrace(void) {
    int pipefd[2];
    if (pipe(pipefd) < 0) {
        result("ptrace_traceme_cont", 0, errno, 0);
        return;
    }
    pid_t parent = getpid();
    pid_t child = fork();
    if (child == 0) {
        guard_child(parent);
        close(pipefd[0]);
        if (ptrace(PTRACE_TRACEME, 0, NULL, NULL) < 0) {
            int error = errno;
            (void)write(pipefd[1], &error, sizeof(error));
            _exit(1);
        }
        close(pipefd[1]);
        raise(SIGSTOP);
        _exit(0);
    }
    close(pipefd[1]);
    if (child < 0) {
        result("ptrace_traceme_cont", 0, errno, 0);
        close(pipefd[0]);
        return;
    }
    int status = 0;
    int error = 0;
    if (waitpid(child, &status, WUNTRACED) < 0) {
        error = errno;
        kill(child, SIGKILL);
        (void)waitpid(child, &status, 0);
    }
    int stopped = !error && WIFSTOPPED(status) && WSTOPSIG(status) == SIGSTOP;
    if (stopped && ptrace(PTRACE_CONT, child, NULL, NULL) < 0) error = errno;
    if (WIFSTOPPED(status) && (!stopped || error)) kill(child, SIGKILL);
    int final_status = status;
    if (WIFSTOPPED(status) && waitpid(child, &final_status, 0) < 0 && !error) error = errno;
    if (!stopped && !error) {
        int child_error;
        if (read(pipefd[0], &child_error, sizeof(child_error)) == sizeof(child_error))
            error = child_error;
    }
    close(pipefd[0]);
    int ok = stopped && !error && WIFEXITED(final_status) && WEXITSTATUS(final_status) == 0;
    result("ptrace_traceme_cont", ok, error ? error : (ok ? 0 : EIO), 0);
}

typedef int (*child_check)(void);

static int do_unshare(void) { return unshare(CLONE_NEWNS); }
static int do_chroot(void) { return chroot("/"); }

static void check_disposable_child(const char *name, child_check check) {
    int pipefd[2];
    if (pipe(pipefd) < 0) {
        result(name, 0, errno, 0);
        return;
    }
    pid_t parent = getpid();
    pid_t child = fork();
    if (child == 0) {
        guard_child(parent);
        close(pipefd[0]);
        int error = check() == 0 ? 0 : errno;
        (void)write(pipefd[1], &error, sizeof(error));
        close(pipefd[1]);
        _exit(0);
    }
    close(pipefd[1]);
    if (child < 0) {
        result(name, 0, errno, 0);
        close(pipefd[0]);
        return;
    }
    int error = EIO;
    ssize_t bytes = read(pipefd[0], &error, sizeof(error));
    close(pipefd[0]);
    int status = 0;
    if (waitpid(child, &status, 0) < 0) error = errno;
    if (bytes != sizeof(error) && error == 0) error = EIO;
    int ok = bytes == sizeof(error) && error == 0 && WIFEXITED(status) && WEXITSTATUS(status) == 0;
    result(name, ok, ok ? 0 : error, 0);
}

static void check_context(void) {
    struct utsname info;
    if (uname(&info) == 0)
        printf("context_uname=PASS sysname=%s release=%s machine=%s\n",
               info.sysname, info.release, info.machine);
    else result("context_uname", 0, errno, 0);
    printf("context_uid=PASS uid=%ld euid=%ld\n", (long)getuid(), (long)geteuid());
    int fd = open("/proc/self/attr/current", O_RDONLY | O_CLOEXEC);
    if (fd < 0) {
        result("context_selinux", 0, errno, 0);
        return;
    }
    char context[256];
    ssize_t count = read(fd, context, sizeof(context) - 1);
    int error = errno;
    close(fd);
    if (count <= 0) {
        result("context_selinux", 0, count == 0 ? EIO : error, 0);
        return;
    }
    context[count] = 0;
    context[strcspn(context, "\n")] = 0;
    printf("context_selinux=PASS value=%s\n", context);
}

static void check_uinput(void) {
    int fd = open("/dev/uinput", O_WRONLY | O_NONBLOCK | O_CLOEXEC);
    if (fd < 0) {
        result("uinput_open", 0, errno, 0);
        result("uinput_create_destroy", 0, errno, 0);
        return;
    }
    result("uinput_open", 1, 0, 0);
    struct uinput_setup setup = {0};
    setup.id.bustype = BUS_VIRTUAL;
    setup.id.vendor = 0x1;
    setup.id.product = 0x1;
    snprintf(setup.name, sizeof(setup.name), "loopy-audit-transient-%ld", (long)getpid());
    int error = 0;
    if (ioctl(fd, UI_SET_EVBIT, EV_KEY) < 0 ||
        ioctl(fd, UI_SET_KEYBIT, KEY_F24) < 0 ||
        ioctl(fd, UI_DEV_SETUP, &setup) < 0 ||
        ioctl(fd, UI_DEV_CREATE) < 0) error = errno;
    if (!error && ioctl(fd, UI_DEV_DESTROY) < 0) error = errno;
    result("uinput_create_destroy", error == 0, error, 0);
    close(fd);
}

int main(void) {
    alarm(10);
    check_context();
    check_memfd_ipc();
    check_ptrace();
    check_uinput();
    check_disposable_child("unshare_mount_namespace", do_unshare);
    check_disposable_child("chroot_root", do_chroot);
    printf("critical_ipc=%s failures=%d\n", critical_failures ? "FAIL" : "PASS", critical_failures);
    return critical_failures ? 1 : 0;
}
