/* Direct /dev/dma_heap open+alloc baseline (Mesa bo_init_new_dmaheap path). */
#include <errno.h>
#include <fcntl.h>
#include <linux/dma-heap.h>
#include <stdio.h>
#include <string.h>
#include <sys/ioctl.h>
#include <unistd.h>

static const char *candidates[] = {
    "/dev/dma_heap/system",
    "/dev/dma_heap/qcom,system",
    NULL,
};

int main(void) {
    for (int i = 0; candidates[i]; i++) {
        const char *path = candidates[i];
        int fd = open(path, O_RDONLY | O_CLOEXEC);
        if (fd < 0) {
            printf("OPEN %s FAIL errno=%d (%s)\n", path, errno, strerror(errno));
            continue;
        }
        printf("OPEN %s OK fd=%d\n", path, fd);
        struct dma_heap_allocation_data alloc = {
            .len = 4096,
            .fd_flags = O_RDWR | O_CLOEXEC,
        };
        if (ioctl(fd, DMA_HEAP_IOCTL_ALLOC, &alloc) != 0) {
            printf("ALLOC %s FAIL errno=%d (%s)\n", path, errno, strerror(errno));
            close(fd);
            continue;
        }
        printf("ALLOC %s OK heap_fd=%d buf_fd=%d len=%llu\n",
               path, fd, alloc.fd, (unsigned long long)alloc.len);
        char link[256], proc[64];
        snprintf(proc, sizeof(proc), "/proc/self/fd/%d", alloc.fd);
        ssize_t n = readlink(proc, link, sizeof(link) - 1);
        if (n > 0) {
            link[n] = 0;
            printf("BUF_LINK %s\n", link);
        }
        close(alloc.fd);
        close(fd);
        printf("OK\n");
        return 0;
    }
    printf("FAIL no heap worked\n");
    return 1;
}
