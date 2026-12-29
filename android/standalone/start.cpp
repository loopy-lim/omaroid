#include "wire.hpp"
#include <poll.h>
#include <signal.h>
#include <sys/file.h>
#include <sys/prctl.h>
#include <sys/wait.h>
#include <cstdlib>

using namespace bridge;

static int connectHost(pid_t app, unsigned id) {
    Fd fd;
    fd.n = socket(AF_UNIX, SOCK_SEQPACKET | SOCK_CLOEXEC, 0);
    sockaddr_un addr{};
    auto size = address(addr, getuid(), id);
    if (fd.n < 0 || connect(fd.n, reinterpret_cast<sockaddr*>(&addr), size)) return -1;
    ucred cred{};
    socklen_t len = sizeof(cred);
    if (getsockopt(fd.n, SOL_SOCKET, SO_PEERCRED, &cred, &len) || cred.uid != getuid() || cred.pid != app) return -1;
    pollfd ready{fd.n,POLLIN,0};
    if (poll(&ready,1,5000)!=1 || ready.revents!=POLLIN) return -1;
    return fcntl(fd.n,F_DUPFD_CLOEXEC,10);
}

static bool handoff(int channel, int id, pid_t app) {
    Fd fd;
    fd.n = connectHost(app, id);
    char tag = id ? 'E' : 'R';
    std::array<int,1> descriptors{fd.n};
    return fd.n >= 0 && transfer(channel,tag,descriptors,true);
}

int main(int argc, char** argv) {
    if (argc<4) return 90;
    const pid_t app = getppid();
    if (app != atoi(argv[1]) || prctl(PR_SET_PDEATHSIG,SIGKILL) || getppid()!=app) return 91;
    Fd first;
    first.n = connectHost(app,0);
    if (first.n < 0) return 92;
    int control[2], extra[2];
    if (socketpair(AF_UNIX,SOCK_SEQPACKET|SOCK_CLOEXEC,0,control) || socketpair(AF_UNIX,SOCK_SEQPACKET|SOCK_CLOEXEC,0,extra)) return 93;
    pid_t owner = getpid(), child = fork();
    if (child < 0) return 94;
    if (!child) {
        if (prctl(PR_SET_PDEATHSIG,SIGKILL) || getppid()!=owner || setpgid(0,0)) _exit(95);
        if (dup2(first.n,30)<0 || dup2(control[1],31)<0 || dup2(extra[1],32)<0) _exit(96);
        int input = open("/dev/null",O_RDONLY);
        if (input<0 || dup2(input,0)<0) _exit(97);
        close(input);
        execv(argv[2],argv+2);
        perror("PRoot");
        _exit(98);
    }
    close(control[1]);
    close(extra[1]);
    first.clear();
    bool lost=false, external=false;
    int status=0;
    for (;;) {
        pid_t done=waitpid(child,&status,WNOHANG);
        if (done==child) break;
        if (done<0 && errno!=EINTR) return 99;
        if (lost && handoff(control[0],0,app)) lost=false;
        if (!external && !lost && handoff(extra[0],1,app)) external=true;
        pollfd events[]={{0,POLLIN,0},{control[0],POLLIN,0},{extra[0],POLLIN,0}};
        if (poll(events,3,lost ? 200 : 1000)<0 && errno==EINTR) continue;
        if (events[0].revents) {
            kill(-child,SIGTERM);
            for (int i=0;i<40;i++) {
                if (waitpid(child,&status,WNOHANG)==child) return 0;
                usleep(50000);
            }
            kill(-child,SIGKILL);
            while (waitpid(child,&status,0)<0 && errno==EINTR) {}
            return 0;
        }
        char tag;
        if (events[1].revents) {
            if (recv(control[0],&tag,1,MSG_DONTWAIT)==1 && tag=='L') lost=true;
            else { close(control[0]); control[0]=-1; lost=false; }
        }
        if (events[2].revents) {
            if (recv(extra[0],&tag,1,MSG_DONTWAIT)==1 && tag=='D') external=false;
            else { close(extra[0]); extra[0]=-1; external=true; }
        }
    }
    return WIFEXITED(status) ? WEXITSTATUS(status) : 128+WTERMSIG(status);
}
