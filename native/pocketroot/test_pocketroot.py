#!/usr/bin/env python3
import os
import pathlib
import shutil
import stat
import subprocess
import sys
import tempfile
import time
import unittest


HERE = pathlib.Path(__file__).resolve().parent
BUILD_DIR = pathlib.Path(os.environ.get("POCKETROOT_BUILD_DIR", "/tmp/pocketroot-build"))
BIN = BUILD_DIR / "pocketroot"


def make_rootfs(base: pathlib.Path) -> dict[str, pathlib.Path]:
    root = base / "rootfs"
    home = base / "home"
    rt = base / "rt"
    tmp = base / "tmp"
    for d in (
        root / "etc",
        root / "home" / "omarchy",
        root / "run" / "user" / "1000",
        root / "tmp",
        root / "usr",
        root / "proc",
        root / "dev",
        home,
        rt,
        tmp,
    ):
        d.mkdir(parents=True, exist_ok=True)
    resolv = base / "resolv.conf"
    resolv.write_text("nameserver 1.1.1.1\n", encoding="utf-8")
    machine = base / "machine-id"
    machine.write_text("0123456789abcdef0123456789abcdef\n", encoding="utf-8")
    os.symlink("usr/bin", root / "bin")
    os.symlink("usr/lib", root / "lib")
    if pathlib.Path("/lib64").exists():
        os.symlink("usr/lib", root / "lib64")
    return {
        "root": root,
        "home": home,
        "rt": rt,
        "tmp": tmp,
        "resolv": resolv,
        "machine": machine,
    }


def pocket_args(layout: dict[str, pathlib.Path], extra: list[str] | None = None) -> list[str]:
    args = [
        str(BIN),
        "-r", str(layout["root"]),
        "--kill-on-exit",
        "--link2symlink",
        "--sysvipc",
        "-k", "6.17.0-PocketRoot-Omaroid",
        "-b", "/usr",
        "-b", "/dev",
        "-b", "/proc",
        "-b", f"{layout['tmp']}:/tmp",
        "-b", f"{layout['rt']}:/run/user/1000",
        "-b", f"{layout['home']}:/home/omarchy",
        "-b", f"{layout['resolv']}:/etc/resolv.conf",
        "-b", f"{layout['machine']}:/etc/machine-id",
        "-w", "/home/omarchy",
    ]
    if extra:
        args.extend(extra)
    return args


class PocketRootTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls) -> None:
        if not BIN.is_file():
            subprocess.run(["bash", str(HERE / "build.sh"), "host", str(BUILD_DIR)], check=True)

    def test_01_rootfs_isolation_binds_symlinks_and_proc_detranslation(self) -> None:
        with tempfile.TemporaryDirectory(prefix="pr-t1-") as td:
            base = pathlib.Path(td)
            layout = make_rootfs(base)
            (layout["home"] / "note.txt").write_text("omarchy-secret\n", encoding="utf-8")
            os.symlink("/home/omarchy/note.txt", layout["root"] / "etc" / "secret_link")

            script = r"""
import os, pathlib
assert pathlib.Path("/etc/resolv.conf").read_text().strip() == "nameserver 1.1.1.1"
assert pathlib.Path("/etc/machine-id").read_text().strip() == "0123456789abcdef0123456789abcdef"
assert pathlib.Path("/../../../etc/machine-id").read_text().strip() == "0123456789abcdef0123456789abcdef"
assert pathlib.Path("/etc/secret_link").read_text().strip() == "omarchy-secret"
assert os.readlink("/etc/secret_link") == "/home/omarchy/note.txt"
assert os.getcwd() == "/home/omarchy"
assert os.readlink("/proc/self/cwd") == "/home/omarchy"
assert os.readlink("/proc/self/exe").endswith("python3") or "python" in os.readlink("/proc/self/exe")
fd = os.open("/home/omarchy/created.txt", os.O_CREAT | os.O_RDWR | os.O_TRUNC, 0o644)
os.write(fd, b"hello-host")
assert os.readlink(f"/proc/self/fd/{fd}") == "/home/omarchy/created.txt"
os.close(fd)
print("ISOLATION_OK")
"""
            res = subprocess.run(
                pocket_args(layout) + ["/usr/bin/python3", "-c", script],
                capture_output=True,
                text=True,
                timeout=20,
            )
            self.assertEqual(res.returncode, 0, msg=res.stderr + res.stdout)
            self.assertIn("ISOLATION_OK", res.stdout)
            self.assertEqual((layout["home"] / "created.txt").read_text(), "hello-host")

    def test_02_shebang_scripts_and_exec_chain(self) -> None:
        with tempfile.TemporaryDirectory(prefix="pr-t2-") as td:
            base = pathlib.Path(td)
            layout = make_rootfs(base)
            sh_script = layout["home"] / "run.sh"
            sh_script.write_text("#!/bin/bash\nexec /home/omarchy/inner.py \"$1\" extra\n", encoding="utf-8")
            sh_script.chmod(0o755)

            py_script = layout["home"] / "inner.py"
            py_script.write_text(
                "#!/usr/bin/env python3\nimport sys, os\nprint('ARGS', sys.argv[1:], os.readlink('/proc/self/exe'))\n",
                encoding="utf-8",
            )
            py_script.chmod(0o755)

            res = subprocess.run(
                pocket_args(layout) + ["/home/omarchy/run.sh", "alpha"],
                capture_output=True,
                text=True,
                timeout=20,
            )
            self.assertEqual(res.returncode, 0, msg=res.stderr + res.stdout)
            self.assertIn("ARGS ['alpha', 'extra']", res.stdout)

    def test_03_vfork_posix_spawn_and_cloexec(self) -> None:
        with tempfile.TemporaryDirectory(prefix="pr-t3-") as td:
            base = pathlib.Path(td)
            layout = make_rootfs(base)
            src = base / "spawn_test.c"
            exe = layout["home"] / "spawn_test"
            src.write_text(
                r"""
#define _GNU_SOURCE
#include <errno.h>
#include <fcntl.h>
#include <spawn.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/wait.h>
#include <unistd.h>

extern char **environ;

int main(void) {
    volatile int parent_guard = 0x13572468;
    int clo = open("/etc/machine-id", O_RDONLY | O_CLOEXEC);
    int keep = open("/etc/machine-id", O_RDONLY);
    if (clo < 0 || keep < 0) return 10;

    pid_t vp = vfork();
    if (vp < 0) return 11;
    if (vp == 0) {
        char *argv[] = {"/bin/bash", "-c", "test ! -e /proc/self/fd/3 || true", NULL};
        execve("/bin/bash", argv, environ);
        _exit(127);
    }
    int st = 0;
    if (waitpid(vp, &st, 0) != vp || !WIFEXITED(st) || WEXITSTATUS(st) != 0) return 12;
    if (parent_guard != 0x13572468) return 13;

    char cmd[256];
    snprintf(cmd, sizeof(cmd),
             "if [ -e /proc/self/fd/%d ]; then exit 21; fi; if [ ! -e /proc/self/fd/%d ]; then exit 22; fi",
             clo, keep);
    char *sargv[] = {"/bin/bash", "-c", cmd, NULL};
    pid_t sp = 0;
    if (posix_spawn(&sp, "/bin/bash", NULL, NULL, sargv, environ) != 0) return 14;
    if (waitpid(sp, &st, 0) != sp || !WIFEXITED(st) || WEXITSTATUS(st) != 0) return 15;
    if (parent_guard != 0x13572468) return 16;

    puts("SPAWN_VFORK_CLOEXEC_OK");
    return 0;
}
""",
                encoding="utf-8",
            )
            subprocess.run(["gcc", "-O2", str(src), "-o", str(exe)], check=True)
            res = subprocess.run(
                pocket_args(layout) + ["/home/omarchy/spawn_test"],
                capture_output=True,
                text=True,
                timeout=20,
            )
            self.assertEqual(res.returncode, 0, msg=res.stderr + res.stdout)
            self.assertIn("SPAWN_VFORK_CLOEXEC_OK", res.stdout)

    def test_04_multithreaded_parallel_syscalls(self) -> None:
        with tempfile.TemporaryDirectory(prefix="pr-t4-") as td:
            base = pathlib.Path(td)
            layout = make_rootfs(base)
            src = base / "mt_test.c"
            exe = layout["home"] / "mt_test"
            src.write_text(
                r"""
#define _GNU_SOURCE
#include <fcntl.h>
#include <pthread.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/stat.h>
#include <unistd.h>

static void *worker(void *arg) {
    int id = *(int *)arg;
    char p1[128], p2[128], buf[64], cwd[256];
    for (int i = 0; i < 150; i++) {
        snprintf(p1, sizeof(p1), "/tmp/mt_%d_%d.tmp", id, i);
        snprintf(p2, sizeof(p2), "/tmp/mt_%d_%d.done", id, i);
        int fd = open(p1, O_CREAT | O_RDWR | O_TRUNC, 0644);
        if (fd < 0) return (void *)1;
        int n = snprintf(buf, sizeof(buf), "t=%d,i=%d", id, i);
        if (write(fd, buf, (size_t)n) != n) return (void *)2;
        close(fd);
        if (rename(p1, p2) != 0) return (void *)3;
        struct stat st;
        if (stat(p2, &st) != 0 || st.st_size != n) return (void *)4;
        if (!getcwd(cwd, sizeof(cwd)) || strcmp(cwd, "/home/omarchy") != 0) return (void *)5;
        if (unlink(p2) != 0) return (void *)6;
    }
    return NULL;
}

int main(void) {
    pthread_t th[8];
    int ids[8];
    for (int i = 0; i < 8; i++) {
        ids[i] = i;
        if (pthread_create(&th[i], NULL, worker, &ids[i]) != 0) return 10;
    }
    for (int i = 0; i < 8; i++) {
        void *ret = NULL;
        if (pthread_join(th[i], &ret) != 0 || ret != NULL) return 20 + i;
    }
    puts("MT_PARALLEL_OK");
    return 0;
}
""",
                encoding="utf-8",
            )
            subprocess.run(["gcc", "-O2", "-pthread", str(src), "-o", str(exe)], check=True)
            res = subprocess.run(
                pocket_args(layout) + ["/home/omarchy/mt_test"],
                capture_output=True,
                text=True,
                timeout=30,
            )
            self.assertEqual(res.returncode, 0, msg=res.stderr + res.stdout)
            self.assertIn("MT_PARALLEL_OK", res.stdout)

    def test_05_af_unix_wayland_socket_ipc(self) -> None:
        with tempfile.TemporaryDirectory(prefix="pr-t5-") as td:
            base = pathlib.Path(td)
            layout = make_rootfs(base)
            script = r"""
import os, socket, threading
path = "/run/user/1000/wayland-1"
srv = socket.socket(socket.AF_UNIX, socket.SOCK_STREAM)
srv.bind(path)
srv.listen(1)

def accept_once():
    conn, _ = srv.accept()
    data = conn.recv(64)
    conn.sendall(b"PONG:" + data)
    conn.close()

t = threading.Thread(target=accept_once)
t.start()
cli = socket.socket(socket.AF_UNIX, socket.SOCK_STREAM)
cli.connect(path)
cli.sendall(b"WAYLAND")
reply = cli.recv(64)
cli.close()
t.join()
srv.close()
assert reply == b"PONG:WAYLAND", reply
print("AF_UNIX_OK")
"""
            res = subprocess.run(
                pocket_args(layout) + ["/usr/bin/python3", "-c", script],
                capture_output=True,
                text=True,
                timeout=20,
            )
            self.assertEqual(res.returncode, 0, msg=res.stderr + res.stdout)
            self.assertIn("AF_UNIX_OK", res.stdout)
            self.assertTrue((layout["rt"] / "wayland-1").is_socket())

    def test_06_fake_id_stat_ownership_and_uname(self) -> None:
        with tempfile.TemporaryDirectory(prefix="pr-t6-") as td:
            base = pathlib.Path(td)
            layout = make_rootfs(base)
            script = r"""
import os, platform
assert os.getuid() == 0 and os.geteuid() == 0
assert os.getgid() == 0 and os.getegid() == 0
st = os.stat("/run/user/1000")
assert st.st_uid == 0 and st.st_gid == 0, (st.st_uid, st.st_gid)
fd = os.open("/home/omarchy/owned", os.O_CREAT | os.O_RDWR, 0o600)
fst = os.fstat(fd)
assert fst.st_uid == 0 and fst.st_gid == 0
os.fchown(fd, 0, 0)
os.close(fd)
os.setuid(0)
os.setgid(0)
assert platform.release() == "6.17.0-PocketRoot-Omaroid"
print("FAKE_ID_UNAME_OK")
"""
            res = subprocess.run(
                pocket_args(layout, ["-0"]) + ["/usr/bin/python3", "-c", script],
                capture_output=True,
                text=True,
                timeout=20,
            )
            self.assertEqual(res.returncode, 0, msg=res.stderr + res.stdout)
            self.assertIn("FAKE_ID_UNAME_OK", res.stdout)

    def test_07_guest_seccomp_sandbox_sigsys_chaining(self) -> None:
        with tempfile.TemporaryDirectory(prefix="pr-t7-") as td:
            base = pathlib.Path(td)
            layout = make_rootfs(base)
            src = base / "sandbox_chain.c"
            exe = layout["home"] / "sandbox_chain"
            src.write_text(
                r"""
#define _GNU_SOURCE
#include <fcntl.h>
#include <linux/filter.h>
#include <linux/seccomp.h>
#include <signal.h>
#include <stddef.h>
#include <stdio.h>
#include <string.h>
#include <sys/prctl.h>
#include <sys/syscall.h>
#include <ucontext.h>
#include <unistd.h>

static volatile int guest_trap_hits = 0;

static void guest_sigsys(int sig, siginfo_t *info, void *uctx) {
    (void)sig;
    if (info && info->si_code == SYS_SECCOMP && info->si_errno == 7) {
        guest_trap_hits++;
        ucontext_t *uc = (ucontext_t *)uctx;
#if defined(__x86_64__)
        uc->uc_mcontext.gregs[REG_RAX] = 424242;
#elif defined(__aarch64__)
        uc->uc_mcontext.regs[0] = 424242;
#endif
    }
}

int main(void) {
    struct sigaction sa;
    memset(&sa, 0, sizeof(sa));
    sa.sa_sigaction = guest_sigsys;
    sa.sa_flags = SA_SIGINFO;
    if (sigaction(SIGSYS, &sa, NULL) != 0) return 10;

    sigset_t mask;
    sigemptyset(&mask);
    sigaddset(&mask, SIGSYS);
    if (sigprocmask(SIG_BLOCK, &mask, NULL) != 0) return 11;

    struct sock_filter filter[] = {
        BPF_STMT(BPF_LD | BPF_W | BPF_ABS, (unsigned int)offsetof(struct seccomp_data, nr)),
        BPF_JUMP(BPF_JMP | BPF_JEQ | BPF_K, __NR_getppid, 0, 1),
        BPF_STMT(BPF_RET | BPF_K, SECCOMP_RET_TRAP | 7),
        BPF_STMT(BPF_RET | BPF_K, SECCOMP_RET_ALLOW),
    };
    struct sock_fprog prog = { .len = 4, .filter = filter };
    if (prctl(PR_SET_NO_NEW_PRIVS, 1, 0, 0, 0) != 0) return 12;
    if (syscall(__NR_seccomp, SECCOMP_SET_MODE_FILTER, 0, &prog) != 0) return 13;

    long ppid = syscall(__NR_getppid);
    if (ppid != 424242 || guest_trap_hits != 1) return 14;

    int fd = open("/etc/machine-id", O_RDONLY);
    if (fd < 0) return 15;
    char buf[64] = {0};
    ssize_t n = read(fd, buf, sizeof(buf) - 1);
    close(fd);
    if (n <= 0 || strncmp(buf, "0123456789abcdef", 16) != 0) return 16;

    puts("SANDBOX_CHAIN_OK");
    return 0;
}
""",
                encoding="utf-8",
            )
            subprocess.run(["gcc", "-O2", str(src), "-o", str(exe)], check=True)
            res = subprocess.run(
                pocket_args(layout) + ["/home/omarchy/sandbox_chain"],
                capture_output=True,
                text=True,
                timeout=20,
            )
            self.assertEqual(res.returncode, 0, msg=res.stderr + res.stdout)
            self.assertIn("SANDBOX_CHAIN_OK", res.stdout)

    def test_08_android_noexec_anonymous_rx_fallback(self) -> None:
        with tempfile.TemporaryDirectory(prefix="pr-t8-") as td:
            base = pathlib.Path(td)
            layout = make_rootfs(base)
            res = subprocess.run(
                pocket_args(layout, ["--force-noexec", "-i", "1000:1000"])
                + ["/bin/bash", "-c", "/usr/bin/python3 -c 'import os; print(\"NOEXEC_OK\", os.getuid())'"],
                capture_output=True,
                text=True,
                timeout=20,
            )
            self.assertEqual(res.returncode, 0, msg=res.stderr + res.stdout)
            self.assertIn("NOEXEC_OK 1000", res.stdout)

    def test_09_dirfd_relative_and_at_empty_path(self) -> None:
        with tempfile.TemporaryDirectory(prefix="pr-t9-") as td:
            base = pathlib.Path(td)
            layout = make_rootfs(base)
            src = base / "dirfd_test.c"
            exe = layout["home"] / "dirfd_test"
            src.write_text(
                r"""
#define _GNU_SOURCE
#include <fcntl.h>
#include <stdio.h>
#include <string.h>
#include <sys/stat.h>
#include <unistd.h>

int main(void) {
    int dfd = open("/home/omarchy", O_RDONLY | O_DIRECTORY);
    if (dfd < 0) return 10;
    int fd = openat(dfd, "rel.txt", O_CREAT | O_RDWR | O_TRUNC, 0644);
    if (fd < 0) return 11;
    if (write(fd, "rel-ok", 6) != 6) return 12;
    struct stat st;
    if (fstatat(fd, "", &st, AT_EMPTY_PATH) != 0 || st.st_size != 6) return 13;
    if (renameat2(dfd, "rel.txt", dfd, "rel2.txt", 0) != 0) return 14;
    if (fstatat(dfd, "rel2.txt", &st, 0) != 0 || st.st_size != 6) return 15;
    close(fd);
    close(dfd);
    puts("DIRFD_EMPTY_PATH_OK");
    return 0;
}
""",
                encoding="utf-8",
            )
            subprocess.run(["gcc", "-O2", str(src), "-o", str(exe)], check=True)
            res = subprocess.run(
                pocket_args(layout) + ["/home/omarchy/dirfd_test"],
                capture_output=True,
                text=True,
                timeout=20,
            )
            self.assertEqual(res.returncode, 0, msg=res.stderr + res.stdout)
            self.assertIn("DIRFD_EMPTY_PATH_OK", res.stdout)
            self.assertEqual((layout["home"] / "rel2.txt").read_text(), "rel-ok")

    def test_10_proc_root_cwd_mem_escape_blocked(self) -> None:
        with tempfile.TemporaryDirectory(prefix="pr-t10-") as td:
            base = pathlib.Path(td)
            layout = make_rootfs(base)
            host_secret = base / "secret-host.txt"
            host_secret.write_text("HOST-SECRET\n", encoding="utf-8")
            host_target = base / "pwn-target.txt"
            script = f"""
import errno, os, pathlib
assert os.readlink("/proc/self/root") == "/"
assert pathlib.Path("/proc/self/root/etc/machine-id").read_text().strip() == "0123456789abcdef0123456789abcdef"
for p in ("/proc/self/root{host_secret}", "/proc/self/cwd/../../../{host_secret}"):
    try:
        open(p, "r")
        raise AssertionError("escaped via " + p)
    except FileNotFoundError:
        pass
try:
    open("/proc/self/root{host_target}", "w")
    raise AssertionError("wrote host outside rootfs")
except OSError:
    pass
task_mem = f"/proc/self/task/{os.getpid()}/mem"
for p in ("/proc/self/mem", task_mem):
    try:
        open(p, "rb")
        raise AssertionError("opened " + p)
    except PermissionError:
        pass
assert os.readlink(f"/proc/self/task/{os.getpid()}/root") == "/"
print("PROC_ESCAPE_BLOCKED_OK")
"""
            res = subprocess.run(
                pocket_args(layout) + ["/usr/bin/python3", "-c", script],
                capture_output=True,
                text=True,
                timeout=20,
            )
            self.assertEqual(res.returncode, 0, msg=res.stderr + res.stdout)
            self.assertIn("PROC_ESCAPE_BLOCKED_OK", res.stdout)
            self.assertFalse(host_target.exists())

    def test_11_arch_mismatch_x32_and_io_uring_blocked(self) -> None:
        with tempfile.TemporaryDirectory(prefix="pr-t11-") as td:
            base = pathlib.Path(td)
            layout = make_rootfs(base)
            src = base / "seccomp_hardening.c"
            exe = layout["home"] / "seccomp_hardening"
            src.write_text(
                r"""
#define _GNU_SOURCE
#include <errno.h>
#include <stdio.h>
#include <sys/syscall.h>
#include <unistd.h>

int main(void) {
#ifdef __NR_io_uring_setup
    errno = 0;
    long ur = syscall(__NR_io_uring_setup, 1, (void *)0);
    if (ur != -1 || errno != ENOSYS) return 10;
#endif
#if defined(__x86_64__)
    long x32_r = syscall(0x40000000 | __NR_getuid);
    if (x32_r != -1 || errno != ENOSYS) return 11;
    long int80_ret = -1;
    __asm__ volatile("mov $24, %%rax\n\tint $0x80\n\t" : "=a"(int80_ret) :: "memory");
    if (int80_ret != -ENOSYS) return 12;
#endif
    puts("SECCOMP_HARDENING_OK");
    return 0;
}
""",
                encoding="utf-8",
            )
            subprocess.run(["gcc", "-O2", str(src), "-o", str(exe)], check=True)
            res = subprocess.run(
                pocket_args(layout, ["-0"]) + ["/home/omarchy/seccomp_hardening"],
                capture_output=True,
                text=True,
                timeout=20,
            )
            self.assertEqual(res.returncode, 0, msg=res.stderr + res.stdout)
            self.assertIn("SECCOMP_HARDENING_OK", res.stdout)

    def test_12_sigaltstack_isolation_and_small_stack_pthread(self) -> None:
        with tempfile.TemporaryDirectory(prefix="pr-t12-") as td:
            base = pathlib.Path(td)
            layout = make_rootfs(base)
            src = base / "altstack_test.c"
            exe = layout["home"] / "altstack_test"
            src.write_text(
                r"""
#define _GNU_SOURCE
#include <fcntl.h>
#include <pthread.h>
#include <signal.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/stat.h>
#include <unistd.h>

static void *tiny_worker(void *arg) {
    (void)arg;
    struct stat st;
    int fd = open("/etc/machine-id", O_RDONLY);
    if (fd < 0) return (void *)1;
    if (fstat(fd, &st) != 0 || st.st_size <= 0) {
        close(fd);
        return (void *)2;
    }
    close(fd);
    return NULL;
}

static void *deep_worker(void *arg) {
    (void)arg;
    volatile char pad[8192];
    pad[0] = 1;
    pad[8191] = 2;
    struct stat st;
    int fd = open("/etc/machine-id", O_RDONLY);
    if (fd < 0) return (void *)3;
    if (fstat(fd, &st) != 0 || st.st_size <= 0) {
        close(fd);
        return (void *)4;
    }
    close(fd);
    return (pad[0] == 1 && pad[8191] == 2) ? NULL : (void *)5;
}

int main(void) {
    stack_t cur;
    memset(&cur, 0, sizeof(cur));
    if (sigaltstack(NULL, &cur) != 0) return 10;
    if (!(cur.ss_flags & SS_DISABLE) || cur.ss_sp != NULL) return 11;

    char small_buf[8192];
    stack_t req = { .ss_sp = small_buf, .ss_flags = 0, .ss_size = sizeof(small_buf) };
    if (sigaltstack(&req, NULL) != 0) return 12;

    int fd = open("/etc/machine-id", O_RDONLY);
    if (fd < 0) return 13;
    close(fd);

    pthread_attr_t attr;
    pthread_attr_init(&attr);
    pthread_attr_setstacksize(&attr, 16384);
    pthread_t th;
    if (pthread_create(&th, &attr, tiny_worker, NULL) != 0) return 14;
    void *ret = NULL;
    if (pthread_join(th, &ret) != 0 || ret != NULL) return 15;
    if (pthread_create(&th, &attr, deep_worker, NULL) != 0) return 16;
    if (pthread_join(th, &ret) != 0 || ret != NULL) return 17;
    pthread_attr_destroy(&attr);

    puts("ALTSTACK_SMALL_PTHREAD_OK");
    return 0;
}
""",
                encoding="utf-8",
            )
            subprocess.run(["gcc", "-O2", "-pthread", str(src), "-o", str(exe)], check=True)
            res = subprocess.run(
                pocket_args(layout) + ["/home/omarchy/altstack_test"],
                capture_output=True,
                text=True,
                timeout=20,
            )
            self.assertEqual(res.returncode, 0, msg=res.stderr + res.stdout)
            self.assertIn("ALTSTACK_SMALL_PTHREAD_OK", res.stdout)

    def test_13_multithreaded_direct_execve(self) -> None:
        with tempfile.TemporaryDirectory(prefix="pr-t13-") as td:
            base = pathlib.Path(td)
            layout = make_rootfs(base)
            src = base / "mt_exec.c"
            exe = layout["home"] / "mt_exec"
            src.write_text(
                r"""
#define _GNU_SOURCE
#include <pthread.h>
#include <stdio.h>
#include <unistd.h>

extern char **environ;

static void *spinner(void *arg) {
    (void)arg;
    for (;;) {
        usleep(1000);
    }
    return NULL;
}

int main(void) {
    pthread_t th[3];
    for (int i = 0; i < 3; i++) {
        if (pthread_create(&th[i], NULL, spinner, NULL) != 0) return 10;
    }
    usleep(20000);
    char *argv[] = {"/bin/bash", "-c", "echo MT_EXEC_SURVIVED", NULL};
    execve("/bin/bash", argv, environ);
    return 99;
}
""",
                encoding="utf-8",
            )
            subprocess.run(["gcc", "-O2", "-pthread", str(src), "-o", str(exe)], check=True)
            for _ in range(5):
                res = subprocess.run(
                    pocket_args(layout) + ["/home/omarchy/mt_exec"],
                    capture_output=True,
                    text=True,
                    timeout=20,
                )
                self.assertEqual(res.returncode, 0, msg=res.stderr + res.stdout)
                self.assertIn("MT_EXEC_SURVIVED", res.stdout)

    def test_14_failed_execve_preserves_caller_errno(self) -> None:
        with tempfile.TemporaryDirectory(prefix="pr-t14-") as td:
            base = pathlib.Path(td)
            layout = make_rootfs(base)
            bad_elf = layout["home"] / "pt_null_only"
            ehdr = bytearray(64)
            ehdr[0:4] = b"\x7fELF"
            ehdr[4] = 2
            ehdr[5] = 1
            ehdr[6] = 1
            ehdr[16:18] = (3).to_bytes(2, "little")
            ehdr[18:20] = (62).to_bytes(2, "little")
            ehdr[20:24] = (1).to_bytes(4, "little")
            ehdr[32:40] = (64).to_bytes(8, "little")
            ehdr[52:54] = (64).to_bytes(2, "little")
            ehdr[54:56] = (56).to_bytes(2, "little")
            ehdr[56:58] = (1).to_bytes(2, "little")
            bad_elf.write_bytes(bytes(ehdr) + bytes(56))
            bad_elf.chmod(0o755)

            miss_interp = layout["home"] / "missing_interp"
            shutil.copy("/usr/bin/true", miss_interp)
            data = bytearray(miss_interp.read_bytes())
            idx = data.find(b"/lib64/ld-linux-x86-64.so.2")
            if idx != -1:
                data[idx:idx + 27] = b"/lib64/no-such-loader-00000"
                miss_interp.write_bytes(bytes(data))
                miss_interp.chmod(0o755)

            script = r"""
import errno, os
try:
    os.execv("/home/omarchy/pt_null_only", ["bad"])
except OSError as e:
    assert e.errno == errno.ENOEXEC, e.errno
if os.path.exists("/home/omarchy/missing_interp"):
    try:
        os.execv("/home/omarchy/missing_interp", ["miss"])
    except OSError as e:
        assert e.errno == errno.ENOENT, e.errno
print("EXEC_ERRNO_PRESERVED_OK")
"""
            res = subprocess.run(
                pocket_args(layout) + ["/usr/bin/python3", "-c", script],
                capture_output=True,
                text=True,
                timeout=20,
            )
            self.assertEqual(res.returncode, 0, msg=res.stderr + res.stdout)
            self.assertIn("EXEC_ERRNO_PRESERVED_OK", res.stdout)

    def test_15_openat2_nofollow_and_resolve_no_symlinks(self) -> None:
        with tempfile.TemporaryDirectory(prefix="pr-t15-") as td:
            base = pathlib.Path(td)
            layout = make_rootfs(base)
            os.symlink("/etc/machine-id", layout["home"] / "link_id")
            src = base / "openat2_test.c"
            exe = layout["home"] / "openat2_test"
            src.write_text(
                r"""
#define _GNU_SOURCE
#include <errno.h>
#include <fcntl.h>
#include <stdint.h>
#include <stdio.h>
#include <sys/syscall.h>
#include <unistd.h>

struct open_how_local {
    uint64_t flags;
    uint64_t mode;
    uint64_t resolve;
};

int main(void) {
#ifdef __NR_openat2
    struct open_how_local h1 = { .flags = O_RDONLY | O_NOFOLLOW, .mode = 0, .resolve = 0 };
    errno = 0;
    if (syscall(__NR_openat2, AT_FDCWD, "/home/omarchy/link_id", &h1, sizeof(h1)) != -1 || errno != ELOOP) return 10;

    struct open_how_local h2 = { .flags = O_RDONLY, .mode = 0, .resolve = 0x04 };
    errno = 0;
    if (syscall(__NR_openat2, AT_FDCWD, "/home/omarchy/link_id", &h2, sizeof(h2)) != -1 || errno != ELOOP) return 11;

    struct open_how_local h3 = { .flags = O_RDONLY, .mode = 0, .resolve = 0 };
    int fd = (int)syscall(__NR_openat2, AT_FDCWD, "/home/omarchy/link_id", &h3, sizeof(h3));
    if (fd < 0) return 12;
    close(fd);
#endif
    puts("OPENAT2_OK");
    return 0;
}
""",
                encoding="utf-8",
            )
            subprocess.run(["gcc", "-O2", str(src), "-o", str(exe)], check=True)
            res = subprocess.run(
                pocket_args(layout) + ["/home/omarchy/openat2_test"],
                capture_output=True,
                text=True,
                timeout=20,
            )
            self.assertEqual(res.returncode, 0, msg=res.stderr + res.stdout)
            self.assertIn("OPENAT2_OK", res.stdout)

    def test_16_no_stale_heap_and_efault_on_bad_ptrs(self) -> None:
        with tempfile.TemporaryDirectory(prefix="pr-t16-") as td:
            base = pathlib.Path(td)
            layout = make_rootfs(base)
            src = base / "efault_heap.c"
            exe = layout["home"] / "efault_heap"
            src.write_text(
                r"""
#define _GNU_SOURCE
#include <errno.h>
#include <fcntl.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/syscall.h>
#include <unistd.h>

extern char **environ;

int main(int argc, char **argv) {
    if (argc == 1) {
        errno = 0;
        if (syscall(__NR_openat, AT_FDCWD, (const char *)0x1000, O_RDONLY, 0) != -1 || errno != EFAULT) return 10;
        errno = 0;
        if (syscall(__NR_getresuid, (void *)0x1000, (void *)0x1000, (void *)0x1000) != -1 || errno != EFAULT) return 11;
        void *p = malloc(4 * 1024 * 1024);
        if (!p) return 12;
        memset(p, 0x42, 4 * 1024 * 1024);
        char *next_argv[] = {argv[0], "after", NULL};
        execve(argv[0], next_argv, environ);
        return 13;
    }
    FILE *f = fopen("/proc/self/maps", "r");
    if (!f) return 14;
    char line[512];
    int heaps = 0;
    while (fgets(line, sizeof(line), f)) {
        if (strstr(line, "[heap]")) heaps++;
    }
    fclose(f);
    if (heaps > 1) return 15;
    puts("EFAULT_HEAP_OK");
    return 0;
}
""",
                encoding="utf-8",
            )
            subprocess.run(["gcc", "-O2", str(src), "-o", str(exe)], check=True)
            res = subprocess.run(
                pocket_args(layout, ["-0"]) + ["/home/omarchy/efault_heap"],
                capture_output=True,
                text=True,
                timeout=20,
            )
            self.assertEqual(res.returncode, 0, msg=res.stderr + res.stdout)
            self.assertIn("EFAULT_HEAP_OK", res.stdout)


    def test_17_signal_mask_preserved_across_exec(self) -> None:
        with tempfile.TemporaryDirectory(prefix="pr-t17-") as td:
            base = pathlib.Path(td)
            layout = make_rootfs(base)
            src = base / "sigmask_test.c"
            exe = layout["home"] / "sigmask_test"
            src.write_text(
                r"""
#define _GNU_SOURCE
#include <signal.h>
#include <stdio.h>
#include <unistd.h>

extern char **environ;

int main(int argc, char **argv) {
    if (argc == 1) {
        sigset_t set;
        sigemptyset(&set);
        sigaddset(&set, SIGUSR1);
        if (sigprocmask(SIG_BLOCK, &set, NULL) != 0) return 10;
        char *next_argv[] = {argv[0], "after", NULL};
        execve(argv[0], next_argv, environ);
        return 11;
    }
    sigset_t cur;
    if (sigprocmask(SIG_BLOCK, NULL, &cur) != 0) return 12;
    if (!sigismember(&cur, SIGUSR1)) return 13;
    puts("SIGNAL_MASK_PRESERVED_OK");
    return 0;
}
""",
                encoding="utf-8",
            )
            subprocess.run(["gcc", "-O2", str(src), "-o", str(exe)], check=True)
            res = subprocess.run(
                pocket_args(layout) + ["/home/omarchy/sigmask_test"],
                capture_output=True,
                text=True,
                timeout=20,
            )
            self.assertEqual(res.returncode, 0, msg=res.stderr + res.stdout)
            self.assertIn("SIGNAL_MASK_PRESERVED_OK", res.stdout)

    def test_18_exec_unmaps_all_old_vmas(self) -> None:
        with tempfile.TemporaryDirectory(prefix="pr-t18-") as td:
            base = pathlib.Path(td)
            layout = make_rootfs(base)
            src = base / "many_vmas.c"
            exe = layout["home"] / "many_vmas"
            src.write_text(
                r"""
#define _GNU_SOURCE
#include <errno.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/mman.h>
#include <unistd.h>

extern char **environ;

#ifndef MAP_FIXED_NOREPLACE
#define MAP_FIXED_NOREPLACE 0x100000
#endif

int main(int argc, char **argv) {
    if (argc == 1) {
        uintptr_t base = 0x1000000000ULL;
        for (int i = 0; i < 4200; i++) {
            void *p = mmap((void *)(base + (uint64_t)i * 0x2000), 4096, PROT_READ | PROT_WRITE,
                           MAP_PRIVATE | MAP_ANONYMOUS | MAP_FIXED_NOREPLACE, -1, 0);
            if (p == MAP_FAILED) return 20;
            *(volatile char *)p = 0x7b;
        }
        char *heap = malloc(64 * 1024);
        if (!heap) return 21;
        memset(heap, 0x5a, 64 * 1024);
        char *next_argv[] = {argv[0], "after", NULL};
        execve(argv[0], next_argv, environ);
        return 22;
    }
    unsigned char vec = 0;
    int alive = 0;
    for (int i = 0; i < 4200; i++) {
        uintptr_t a = 0x1000000000ULL + (uint64_t)i * 0x2000;
        if (mincore((void *)a, 4096, &vec) == 0) alive++;
    }
    if (alive != 0) return 30;
    int heaps = 0;
    FILE *f = fopen("/proc/self/maps", "r");
    if (!f) return 31;
    char line[512];
    while (fgets(line, sizeof(line), f)) {
        if (strstr(line, "[heap]")) heaps++;
    }
    fclose(f);
    if (heaps > 1) return 32;
    puts("MANY_VMAS_CLEAN_OK");
    return 0;
}
""",
                encoding="utf-8",
            )
            subprocess.run(["gcc", "-O2", str(src), "-o", str(exe)], check=True)
            res = subprocess.run(
                pocket_args(layout) + ["/home/omarchy/many_vmas"],
                capture_output=True,
                text=True,
                timeout=30,
            )
            self.assertEqual(res.returncode, 0, msg=res.stderr + res.stdout)
            self.assertIn("MANY_VMAS_CLEAN_OK", res.stdout)

    def test_19_invalid_low_pointers_return_efault(self) -> None:
        with tempfile.TemporaryDirectory(prefix="pr-t19-") as td:
            base = pathlib.Path(td)
            layout = make_rootfs(base)
            src = base / "efault_ptrs.c"
            exe = layout["home"] / "efault_ptrs"
            src.write_text(
                r"""
#define _GNU_SOURCE
#include <errno.h>
#include <fcntl.h>
#include <signal.h>
#include <stdio.h>
#include <string.h>
#include <sys/socket.h>
#include <sys/stat.h>
#include <sys/syscall.h>
#include <sys/utsname.h>
#include <unistd.h>

extern char **environ;

static int bad(long r) {
    return r == -1 && errno == EFAULT;
}

int main(void) {
    errno = 0;
    if (!bad(syscall(SYS_openat, AT_FDCWD, (const char *)0x10000, O_RDONLY, 0))) return 10;
    errno = 0;
    if (!bad(syscall(SYS_newfstatat, AT_FDCWD, (const char *)0x10000, (void *)0x10000, 0))) return 11;
    errno = 0;
    if (!bad(syscall(SYS_faccessat, AT_FDCWD, (const char *)0x10000, F_OK, 0))) return 12;
    errno = 0;
    if (!bad(syscall(SYS_uname, (void *)0x10000))) return 13;
    char cwd[64];
    errno = 0;
    if (!bad(syscall(SYS_getcwd, (void *)0x10000, sizeof(cwd)))) return 14;
    errno = 0;
    if (!bad(syscall(SYS_readlinkat, AT_FDCWD, (const char *)0x10000, cwd, sizeof(cwd)))) return 15;
    errno = 0;
    if (!bad(syscall(SYS_readlinkat, AT_FDCWD, "/bin", (char *)0x10000, 16))) return 16;
    errno = 0;
    if (!bad(syscall(SYS_getresuid, (void *)0x10000, (void *)0x10000, (void *)0x10000))) return 17;
    errno = 0;
    if (!bad(syscall(SYS_rt_sigprocmask, SIG_BLOCK, (void *)0x10000, NULL, 8))) return 18;
    errno = 0;
    if (!bad(syscall(SYS_sigaltstack, (void *)0x10000, NULL))) return 19;
    errno = 0;
    if (!bad(syscall(SYS_sigaltstack, NULL, (void *)0x10000))) return 20;
    errno = 0;
    if (!bad(syscall(SYS_rt_sigaction, SIGSYS, (void *)0x10000, NULL, 8))) return 21;
    errno = 0;
    if (!bad(syscall(SYS_rt_sigaction, SIGSYS, NULL, (void *)0x10000, 8))) return 22;
    errno = 0;
    if (!bad(syscall(SYS_execve, (const char *)0x10000, NULL, environ))) return 23;
    char *good_argv[] = {"/bin/true", NULL};
    errno = 0;
    if (!bad(syscall(SYS_execve, "/bin/true", (char **)0x10000, environ))) return 24;
    (void)good_argv;
    errno = 0;
    if (!bad(syscall(SYS_connect, -1, (void *)0x10000, 16))) return 25;
#ifdef SYS_openat2
    errno = 0;
    if (!bad(syscall(SYS_openat2, AT_FDCWD, "/etc/machine-id", (void *)0x10000, 24))) return 26;
#endif
    errno = 0;
    if (!bad(syscall(SYS_newfstatat, AT_FDCWD, "/etc/machine-id", (void *)0x10000, 0))) return 27;
    puts("EFAULT_POINTERS_OK");
    return 0;
}
""",
                encoding="utf-8",
            )
            subprocess.run(["gcc", "-O2", str(src), "-o", str(exe)], check=True)
            res = subprocess.run(
                pocket_args(layout, ["-0"]) + ["/home/omarchy/efault_ptrs"],
                capture_output=True,
                text=True,
                timeout=20,
            )
            self.assertEqual(res.returncode, 0, msg=res.stderr + res.stdout)
            self.assertIn("EFAULT_POINTERS_OK", res.stdout)

    def test_20_huge_elf_exec_returns_error(self) -> None:
        with tempfile.TemporaryDirectory(prefix="pr-t20-") as td:
            base = pathlib.Path(td)
            layout = make_rootfs(base)
            bad_elf = layout["home"] / "huge_memsz"
            ehdr = bytearray(64)
            ehdr[0:4] = b"\x7fELF"
            ehdr[4] = 2
            ehdr[5] = 1
            ehdr[6] = 1
            ehdr[16:18] = (3).to_bytes(2, "little")
            ehdr[18:20] = (62).to_bytes(2, "little")
            ehdr[20:24] = (1).to_bytes(4, "little")
            ehdr[32:40] = (64).to_bytes(8, "little")
            ehdr[52:54] = (64).to_bytes(2, "little")
            ehdr[54:56] = (56).to_bytes(2, "little")
            ehdr[56:58] = (1).to_bytes(2, "little")
            phdr = bytearray(56)
            phdr[0:4] = (1).to_bytes(4, "little")
            phdr[4:8] = (5).to_bytes(4, "little")
            phdr[8:16] = (0).to_bytes(8, "little")
            phdr[16:24] = (0).to_bytes(8, "little")
            phdr[24:32] = (0).to_bytes(8, "little")
            phdr[32:40] = (0x1000).to_bytes(8, "little")
            phdr[40:48] = (0x7FFFFFFFFFF0).to_bytes(8, "little")
            bad_elf.write_bytes(bytes(ehdr) + bytes(phdr) + bytes(0x1000))
            bad_elf.chmod(0o755)
            script = r"""
import errno, os
try:
    os.execv("/home/omarchy/huge_memsz", ["bad"])
    raise AssertionError("unreachable")
except OSError as e:
    assert e.errno in (errno.ENOMEM, errno.ENOEXEC), e.errno
print("HUGE_ELF_ERRNO_OK")
"""
            res = subprocess.run(
                pocket_args(layout) + ["/usr/bin/python3", "-c", script],
                capture_output=True,
                text=True,
                timeout=20,
            )
            self.assertEqual(res.returncode, 0, msg=res.stderr + res.stdout)
            self.assertIn("HUGE_ELF_ERRNO_OK", res.stdout)

    def test_21_user_copy_fallback_when_process_vm_blocked(self) -> None:
        with tempfile.TemporaryDirectory(prefix="pr-t21-") as td:
            base = pathlib.Path(td)
            layout = make_rootfs(base)
            src = base / "fallback_test.c"
            exe = layout["home"] / "fallback_test"
            src.write_text(
                r"""
#define _GNU_SOURCE
#include <errno.h>
#include <fcntl.h>
#include <linux/filter.h>
#include <linux/seccomp.h>
#include <signal.h>
#include <stddef.h>
#include <stdio.h>
#include <string.h>
#include <sys/prctl.h>
#include <sys/syscall.h>
#include <sys/utsname.h>
#include <unistd.h>

static int install_block(void) {
    struct sock_filter f[8];
    int i = 0;
    f[i++] = (struct sock_filter)BPF_STMT(BPF_LD | BPF_W | BPF_ABS, (unsigned int)offsetof(struct seccomp_data, nr));
#ifdef SYS_process_vm_readv
    f[i++] = (struct sock_filter)BPF_JUMP(BPF_JMP | BPF_JEQ | BPF_K, SYS_process_vm_readv, 0, 1);
    f[i++] = (struct sock_filter)BPF_STMT(BPF_RET | BPF_K, SECCOMP_RET_ERRNO | EPERM);
#endif
#ifdef SYS_process_vm_writev
    f[i++] = (struct sock_filter)BPF_JUMP(BPF_JMP | BPF_JEQ | BPF_K, SYS_process_vm_writev, 0, 1);
    f[i++] = (struct sock_filter)BPF_STMT(BPF_RET | BPF_K, SECCOMP_RET_ERRNO | EPERM);
#endif
    f[i++] = (struct sock_filter)BPF_STMT(BPF_RET | BPF_K, SECCOMP_RET_ALLOW);
    struct sock_fprog prog = { .len = (unsigned short)i, .filter = f };
    if (prctl(PR_SET_NO_NEW_PRIVS, 1, 0, 0, 0) != 0) return -1;
    return (int)syscall(SYS_seccomp, SECCOMP_SET_MODE_FILTER, 0, &prog);
}

int main(void) {
    if (install_block() != 0) return 10;
    errno = 0;
    if (syscall(SYS_openat, AT_FDCWD, (const char *)0x10000, O_RDONLY, 0) != -1 || errno != EFAULT) return 11;
    int fd = open("/etc/machine-id", O_RDONLY);
    if (fd < 0) return 12;
    char buf[64] = {0};
    if (read(fd, buf, 16) != 16) return 13;
    close(fd);
    if (strncmp(buf, "0123456789abcdef", 16) != 0) return 14;
    char cwd[64];
    if (!getcwd(cwd, sizeof(cwd)) || strcmp(cwd, "/home/omarchy") != 0) return 15;
    char lb[64];
    ssize_t n = readlink("/proc/self/root", lb, sizeof(lb));
    if (n != 1 || lb[0] != '/') return 16;
    struct utsname u;
    if (uname(&u) != 0) return 17;
    errno = 0;
    if (syscall(SYS_readlinkat, AT_FDCWD, "/proc/self/root", (char *)0x10000, 16) != -1 || errno != EFAULT) return 18;
    errno = 0;
    if (syscall(SYS_uname, (void *)0x10000) != -1 || errno != EFAULT) return 19;
    errno = 0;
    if (syscall(SYS_getcwd, (char *)0x10000, 32) != -1 || errno != EFAULT) return 20;
    puts("FALLBACK_OK");
    return 0;
}
""",
                encoding="utf-8",
            )
            subprocess.run(["gcc", "-O2", str(src), "-o", str(exe)], check=True)
            res = subprocess.run(
                pocket_args(layout) + ["/home/omarchy/fallback_test"],
                capture_output=True,
                text=True,
                timeout=20,
            )
            self.assertEqual(res.returncode, 0, msg=res.stderr + res.stdout)
            self.assertIn("FALLBACK_OK", res.stdout)

    def test_22_thread_churn_reuses_altstacks(self) -> None:
        with tempfile.TemporaryDirectory(prefix="pr-t22-") as td:
            base = pathlib.Path(td)
            layout = make_rootfs(base)
            src = base / "thread_churn.c"
            exe = layout["home"] / "thread_churn"
            src.write_text(
                r"""
#define _GNU_SOURCE
#include <fcntl.h>
#include <pthread.h>
#include <stdio.h>
#include <sys/stat.h>
#include <unistd.h>

static void *worker(void *arg) {
    (void)arg;
    struct stat st;
    int fd = open("/etc/machine-id", O_RDONLY);
    if (fd < 0) return (void *)1;
    int r = fstat(fd, &st);
    close(fd);
    return (r == 0 && st.st_size > 0) ? NULL : (void *)2;
}

int main(void) {
    pthread_attr_t attr;
    pthread_attr_init(&attr);
    pthread_attr_setstacksize(&attr, 16384);
    for (int i = 0; i < 600; i++) {
        pthread_t t;
        void *ret = NULL;
        if (pthread_create(&t, &attr, worker, NULL) != 0) return 10;
        if (pthread_join(t, &ret) != 0 || ret != NULL) return 11;
    }
    pthread_attr_destroy(&attr);
    puts("THREAD_CHURN_OK");
    return 0;
}
""",
                encoding="utf-8",
            )
            subprocess.run(["gcc", "-O2", "-pthread", str(src), "-o", str(exe)], check=True)
            res = subprocess.run(
                pocket_args(layout) + ["/home/omarchy/thread_churn"],
                capture_output=True,
                text=True,
                timeout=30,
            )
            self.assertEqual(res.returncode, 0, msg=res.stderr + res.stdout)
            self.assertIn("THREAD_CHURN_OK", res.stdout)

    def test_23_execve_from_worker_thread(self) -> None:
        with tempfile.TemporaryDirectory(prefix="pr-t23-") as td:
            base = pathlib.Path(td)
            layout = make_rootfs(base)
            src = base / "thread_exec.c"
            exe = layout["home"] / "thread_exec"
            src.write_text(
                r"""
#define _GNU_SOURCE
#include <pthread.h>
#include <stdio.h>
#include <unistd.h>

extern char **environ;

static void *worker(void *arg) {
    (void)arg;
    char *argv[] = {"/bin/bash", "-c", "echo WORKER_EXEC_OK", NULL};
    execve("/bin/bash", argv, environ);
    return (void *)1;
}

int main(void) {
    pthread_t t;
    if (pthread_create(&t, NULL, worker, NULL) != 0) return 10;
    for (;;) usleep(1000);
    return 11;
}
""",
                encoding="utf-8",
            )
            subprocess.run(["gcc", "-O2", "-pthread", str(src), "-o", str(exe)], check=True)
            res = subprocess.run(
                pocket_args(layout) + ["/home/omarchy/thread_exec"],
                capture_output=True,
                text=True,
                timeout=20,
            )
            self.assertEqual(res.returncode, 0, msg=res.stderr + res.stdout)
            self.assertIn("WORKER_EXEC_OK", res.stdout)

    def test_24_scratch_pool_many_concurrent_threads(self) -> None:
        with tempfile.TemporaryDirectory(prefix="pr-t24-") as td:
            base = pathlib.Path(td)
            layout = make_rootfs(base)
            src = base / "pool_stress.c"
            exe = layout["home"] / "pool_stress"
            src.write_text(
                r"""
#define _GNU_SOURCE
#include <fcntl.h>
#include <pthread.h>
#include <stdio.h>
#include <sys/stat.h>
#include <unistd.h>

static void *worker(void *arg) {
    int id = (int)(long)arg;
    char p1[64];
    for (int i = 0; i < 150; i++) {
        snprintf(p1, sizeof(p1), "/tmp/ps_%d_%d.tmp", id, i);
        int fd = open(p1, O_CREAT | O_RDWR | O_TRUNC, 0644);
        if (fd < 0) return (void *)1;
        close(fd);
        struct stat st;
        if (stat(p1, &st) != 0) return (void *)2;
        if (unlink(p1) != 0) return (void *)3;
    }
    return NULL;
}

int main(void) {
    pthread_t th[64];
    for (long i = 0; i < 64; i++) {
        if (pthread_create(&th[i], NULL, worker, (void *)i) != 0) return 10;
    }
    for (int i = 0; i < 64; i++) {
        void *ret = NULL;
        if (pthread_join(th[i], &ret) != 0 || ret != NULL) return 11;
    }
    puts("POOL_STRESS_OK");
    return 0;
}
""",
                encoding="utf-8",
            )
            subprocess.run(["gcc", "-O2", "-pthread", str(src), "-o", str(exe)], check=True)
            res = subprocess.run(
                pocket_args(layout) + ["/home/omarchy/pool_stress"],
                capture_output=True,
                text=True,
                timeout=30,
            )
            self.assertEqual(res.returncode, 0, msg=res.stderr + res.stdout)
            self.assertIn("POOL_STRESS_OK", res.stdout)

    def test_25_forked_child_user_copies_isolated(self) -> None:
        with tempfile.TemporaryDirectory(prefix="pr-t25-") as td:
            base = pathlib.Path(td)
            layout = make_rootfs(base)
            src = base / "fork_copy.c"
            exe = layout["home"] / "fork_copy"
            src.write_text(
                r"""
#define _GNU_SOURCE
#include <fcntl.h>
#include <stdio.h>
#include <string.h>
#include <sys/utsname.h>
#include <sys/wait.h>
#include <unistd.h>

static char buf[256];

int main(void) {
    strcpy(buf, "PARENT_SENTINEL");
    pid_t pid = fork();
    if (pid < 0) return 10;
    if (pid == 0) {
        strcpy(buf, "UNINIT");
        if (!getcwd(buf, sizeof(buf)) || strcmp(buf, "/home/omarchy") != 0) _exit(11);
        char lb[64];
        ssize_t n = readlink("/proc/self/root", lb, sizeof(lb));
        if (n != 1 || lb[0] != '/') _exit(12);
        struct utsname u;
        if (uname(&u) != 0) _exit(13);
        int fd = open("/etc/machine-id", O_RDONLY);
        if (fd < 0) _exit(14);
        close(fd);
        _exit(0);
    }
    int st = 0;
    if (waitpid(pid, &st, 0) != pid) return 20;
    if (!WIFEXITED(st) || WEXITSTATUS(st) != 0) return 21;
    if (strcmp(buf, "PARENT_SENTINEL") != 0) return 22;
    puts("FORK_COPY_ISOLATED_OK");
    return 0;
}
""",
                encoding="utf-8",
            )
            subprocess.run(["gcc", "-O2", str(src), "-o", str(exe)], check=True)
            cmd = pocket_args(layout) + ["/home/omarchy/fork_copy"]
            res = subprocess.run(cmd, capture_output=True, text=True, timeout=20)
            self.assertEqual(res.returncode, 0, msg=res.stderr + res.stdout)
            self.assertIn("FORK_COPY_ISOLATED_OK", res.stdout)
            unshare = shutil.which("unshare")
            if unshare:
                probe = subprocess.run([unshare, "-Ur", "true"], capture_output=True, timeout=5)
                if probe.returncode == 0:
                    res2 = subprocess.run([unshare, "-Ur"] + cmd, capture_output=True, text=True, timeout=20)
                    self.assertEqual(res2.returncode, 0, msg=res2.stderr + res2.stdout)
                    self.assertIn("FORK_COPY_ISOLATED_OK", res2.stdout)

    def test_26_residual_elf_prefetch_failures_return_errno(self) -> None:
        with tempfile.TemporaryDirectory(prefix="pr-t26-") as td:
            base = pathlib.Path(td)
            layout = make_rootfs(base)

            def make_elf(path: pathlib.Path, e_type: int, machine: int, flags: int, filesz: int, memsz: int, vaddr: int) -> None:
                ehdr = bytearray(64)
                ehdr[0:4] = b"\x7fELF"
                ehdr[4] = 2
                ehdr[5] = 1
                ehdr[6] = 1
                ehdr[16:18] = e_type.to_bytes(2, "little")
                ehdr[18:20] = machine.to_bytes(2, "little")
                ehdr[20:24] = (1).to_bytes(4, "little")
                ehdr[32:40] = (64).to_bytes(8, "little")
                ehdr[52:54] = (64).to_bytes(2, "little")
                ehdr[54:56] = (56).to_bytes(2, "little")
                ehdr[56:58] = (1).to_bytes(2, "little")
                phdr = bytearray(56)
                phdr[0:4] = (1).to_bytes(4, "little")
                phdr[4:8] = flags.to_bytes(4, "little")
                phdr[8:16] = (0).to_bytes(8, "little")
                phdr[16:24] = vaddr.to_bytes(8, "little")
                phdr[24:32] = (0).to_bytes(8, "little")
                phdr[32:40] = filesz.to_bytes(8, "little")
                phdr[40:48] = memsz.to_bytes(8, "little")
                path.write_bytes(bytes(ehdr) + bytes(phdr) + bytes(max(filesz, 1)))
                path.chmod(0o755)

            make_elf(layout["home"] / "et_exec_high", 2, 62, 5, 0x1000, 0x1000, 0x800000000000)
            make_elf(layout["home"] / "et_exec_higher", 2, 62, 5, 0x1000, 0x1000, 0xFFFF800000000000)
            make_elf(layout["home"] / "et_dyn_big_rw", 3, 62, 6, 0, 0x8000000000, 0)
            script = r"""
import errno, os
for name in ("et_exec_high", "et_exec_higher", "et_dyn_big_rw"):
    try:
        os.execv("/home/omarchy/" + name, ["bad"])
        raise AssertionError("unreachable")
    except OSError as e:
        assert e.errno in (errno.ENOMEM, errno.ENOEXEC, errno.EINVAL, errno.EPERM), (name, e.errno)
print("RESIDUAL_ELF_ERRNO_OK")
"""
            res = subprocess.run(
                pocket_args(layout) + ["/usr/bin/python3", "-c", script],
                capture_output=True,
                text=True,
                timeout=20,
            )
            self.assertEqual(res.returncode, 0, msg=res.stderr + res.stdout)
            self.assertIn("RESIDUAL_ELF_ERRNO_OK", res.stdout)

    def test_27_many_concurrent_live_threads(self) -> None:
        with tempfile.TemporaryDirectory(prefix="pr-t27-") as td:
            base = pathlib.Path(td)
            layout = make_rootfs(base)
            src = base / "live_threads.c"
            exe = layout["home"] / "live_threads"
            src.write_text(
                r"""
#define _GNU_SOURCE
#include <fcntl.h>
#include <pthread.h>
#include <stdio.h>
#include <sys/stat.h>
#include <unistd.h>

static void *worker(void *arg) {
    int id = (int)(long)arg;
    char path[64];
    for (int i = 0; i < 20; i++) {
        snprintf(path, sizeof(path), "/tmp/lt_%d_%d.tmp", id, i);
        int fd = open(path, O_CREAT | O_RDONLY, 0644);
        if (fd >= 0) close(fd);
        struct stat st;
        stat("/etc/machine-id", &st);
        unlink(path);
    }
    return NULL;
}

int main(void) {
    enum { N = 600 };
    static pthread_t th[N];
    pthread_attr_t attr;
    pthread_attr_init(&attr);
    pthread_attr_setstacksize(&attr, 32768);
    for (long i = 0; i < N; i++) {
        if (pthread_create(&th[i], &attr, worker, (void *)i) != 0) return 10;
    }
    for (int i = 0; i < N; i++) {
        void *ret = NULL;
        if (pthread_join(th[i], &ret) != 0 || ret != NULL) return 11;
    }
    pthread_attr_destroy(&attr);
    puts("MANY_LIVE_THREADS_OK");
    return 0;
}
""",
                encoding="utf-8",
            )
            subprocess.run(["gcc", "-O2", "-pthread", str(src), "-o", str(exe)], check=True)
            res = subprocess.run(
                pocket_args(layout) + ["/home/omarchy/live_threads"],
                capture_output=True,
                text=True,
                timeout=40,
            )
            self.assertEqual(res.returncode, 0, msg=res.stderr + res.stdout)
            self.assertIn("MANY_LIVE_THREADS_OK", res.stdout)

if __name__ == "__main__":
    unittest.main(verbosity=2)
