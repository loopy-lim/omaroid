/* Allocate exportable Vulkan device memory on Turnip/kgsl and report
 * whether /dev/dma_heap (or dmabuf) appears in /proc/self/fd.
 * No display surface required. */
#define VK_USE_PLATFORM_ANDROID_KHR
#include <errno.h>
#include <fcntl.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <unistd.h>
#include <dirent.h>
#include <vulkan/vulkan.h>

static void die(const char *msg) {
    fprintf(stderr, "FAIL %s\n", msg);
    exit(1);
}

static void die_vk(const char *msg, VkResult r) {
    fprintf(stderr, "FAIL %s vk=%d\n", msg, (int)r);
    exit(1);
}

static int has_ext(const VkExtensionProperties *exts, uint32_t n, const char *name) {
    for (uint32_t i = 0; i < n; i++)
        if (strcmp(exts[i].extensionName, name) == 0)
            return 1;
    return 0;
}

static void dump_fds(const char *tag) {
    char path[64];
    DIR *d = opendir("/proc/self/fd");
    int dma_heap = 0, dmabuf = 0, ion = 0, kgsl = 0, other = 0;
    if (!d) {
        fprintf(stderr, "WARN opendir /proc/self/fd errno=%d\n", errno);
        return;
    }
    printf("FDS %s\n", tag);
    struct dirent *ent;
    while ((ent = readdir(d))) {
        if (ent->d_name[0] == '.')
            continue;
        char link[256];
        snprintf(path, sizeof(path), "/proc/self/fd/%s", ent->d_name);
        ssize_t n = readlink(path, link, sizeof(link) - 1);
        if (n < 0)
            continue;
        link[n] = 0;
        if (strstr(link, "dma_heap")) {
            dma_heap++;
            printf("  fd %s -> %s\n", ent->d_name, link);
        } else if (strstr(link, "dmabuf") || strstr(link, "/dmabuf:")) {
            dmabuf++;
            printf("  fd %s -> %s\n", ent->d_name, link);
        } else if (strstr(link, "ion") || strstr(link, "/dev/ion")) {
            ion++;
            printf("  fd %s -> %s\n", ent->d_name, link);
        } else if (strstr(link, "kgsl")) {
            kgsl++;
            printf("  fd %s -> %s\n", ent->d_name, link);
        } else {
            other++;
        }
    }
    closedir(d);
    printf("SUMMARY %s dma_heap=%d dmabuf=%d ion=%d kgsl=%d other=%d\n",
           tag, dma_heap, dmabuf, ion, kgsl, other);
}

int main(int argc, char **argv) {
    int hold_sec = 3;
    if (argc >= 2)
        hold_sec = atoi(argv[1]);
    if (hold_sec < 0)
        hold_sec = 0;

    const char *inst_exts[] = {
        VK_KHR_GET_PHYSICAL_DEVICE_PROPERTIES_2_EXTENSION_NAME,
        VK_KHR_EXTERNAL_MEMORY_CAPABILITIES_EXTENSION_NAME,
    };
    VkApplicationInfo app = {
        .sType = VK_STRUCTURE_TYPE_APPLICATION_INFO,
        .pApplicationName = "dma-heap-turnip-probe",
        .applicationVersion = 1,
        .apiVersion = VK_API_VERSION_1_1,
    };
    VkInstanceCreateInfo ici = {
        .sType = VK_STRUCTURE_TYPE_INSTANCE_CREATE_INFO,
        .pApplicationInfo = &app,
        .enabledExtensionCount = 2,
        .ppEnabledExtensionNames = inst_exts,
    };
    VkInstance instance;
    VkResult r = vkCreateInstance(&ici, NULL, &instance);
    if (r != VK_SUCCESS)
        die_vk("vkCreateInstance", r);

    uint32_t pd_count = 0;
    vkEnumeratePhysicalDevices(instance, &pd_count, NULL);
    if (!pd_count)
        die("no physical devices");
    VkPhysicalDevice *pds = calloc(pd_count, sizeof(*pds));
    if (!pds)
        die("oom");
    vkEnumeratePhysicalDevices(instance, &pd_count, pds);

    VkPhysicalDevice pd = VK_NULL_HANDLE;
    VkPhysicalDeviceProperties props;
    for (uint32_t i = 0; i < pd_count; i++) {
        vkGetPhysicalDeviceProperties(pds[i], &props);
        printf("GPU[%u] name=%s vendor=0x%x device=0x%x\n",
               i, props.deviceName, props.vendorID, props.deviceID);
        if (props.vendorID == 0x5143)
            pd = pds[i];
    }
    free(pds);
    if (pd == VK_NULL_HANDLE)
        die("no Adreno (0x5143) device");
    vkGetPhysicalDeviceProperties(pd, &props);
    printf("SELECTED %s\n", props.deviceName);

    uint32_t ext_count = 0;
    vkEnumerateDeviceExtensionProperties(pd, NULL, &ext_count, NULL);
    VkExtensionProperties *exts = calloc(ext_count, sizeof(*exts));
    if (!exts)
        die("oom");
    vkEnumerateDeviceExtensionProperties(pd, NULL, &ext_count, exts);
    int have_fd = has_ext(exts, ext_count, VK_KHR_EXTERNAL_MEMORY_FD_EXTENSION_NAME);
    int have_dma = has_ext(exts, ext_count, VK_EXT_EXTERNAL_MEMORY_DMA_BUF_EXTENSION_NAME);
    int have_extmem = has_ext(exts, ext_count, VK_KHR_EXTERNAL_MEMORY_EXTENSION_NAME);
    printf("EXTS external_memory=%d external_memory_fd=%d dma_buf=%d\n",
           have_extmem, have_fd, have_dma);
    free(exts);
    if (!have_fd || !have_extmem)
        die("missing VK_KHR_external_memory(_fd)");

    const char *dev_exts[3];
    uint32_t n_ext = 0;
    dev_exts[n_ext++] = VK_KHR_EXTERNAL_MEMORY_EXTENSION_NAME;
    dev_exts[n_ext++] = VK_KHR_EXTERNAL_MEMORY_FD_EXTENSION_NAME;
    if (have_dma)
        dev_exts[n_ext++] = VK_EXT_EXTERNAL_MEMORY_DMA_BUF_EXTENSION_NAME;

    float prio = 1.0f;
    VkDeviceQueueCreateInfo qci = {
        .sType = VK_STRUCTURE_TYPE_DEVICE_QUEUE_CREATE_INFO,
        .queueFamilyIndex = 0,
        .queueCount = 1,
        .pQueuePriorities = &prio,
    };
    VkDeviceCreateInfo dci = {
        .sType = VK_STRUCTURE_TYPE_DEVICE_CREATE_INFO,
        .queueCreateInfoCount = 1,
        .pQueueCreateInfos = &qci,
        .enabledExtensionCount = n_ext,
        .ppEnabledExtensionNames = dev_exts,
    };
    VkDevice device;
    r = vkCreateDevice(pd, &dci, NULL, &device);
    if (r != VK_SUCCESS)
        die_vk("vkCreateDevice", r);

    PFN_vkGetMemoryFdKHR get_fd =
        (PFN_vkGetMemoryFdKHR)vkGetDeviceProcAddr(device, "vkGetMemoryFdKHR");
    if (!get_fd)
        die("vkGetMemoryFdKHR missing");

    VkExternalMemoryHandleTypeFlagBits handle_type =
        have_dma ? VK_EXTERNAL_MEMORY_HANDLE_TYPE_DMA_BUF_BIT_EXT
                 : VK_EXTERNAL_MEMORY_HANDLE_TYPE_OPAQUE_FD_BIT;

    VkPhysicalDeviceExternalBufferInfo ebi = {
        .sType = VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_EXTERNAL_BUFFER_INFO,
        .usage = VK_BUFFER_USAGE_TRANSFER_SRC_BIT | VK_BUFFER_USAGE_TRANSFER_DST_BIT,
        .handleType = handle_type,
    };
    VkExternalBufferProperties ebp = {
        .sType = VK_STRUCTURE_TYPE_EXTERNAL_BUFFER_PROPERTIES,
    };
    vkGetPhysicalDeviceExternalBufferProperties(pd, &ebi, &ebp);
    printf("EXTBUF handle=0x%x export=%u import=%u compatible=0x%x\n",
           (unsigned)handle_type,
           (ebp.externalMemoryProperties.externalMemoryFeatures &
            VK_EXTERNAL_MEMORY_FEATURE_EXPORTABLE_BIT) != 0,
           (ebp.externalMemoryProperties.externalMemoryFeatures &
            VK_EXTERNAL_MEMORY_FEATURE_IMPORTABLE_BIT) != 0,
           (unsigned)ebp.externalMemoryProperties.compatibleHandleTypes);
    if (!(ebp.externalMemoryProperties.externalMemoryFeatures &
          VK_EXTERNAL_MEMORY_FEATURE_EXPORTABLE_BIT))
        die("buffer memory not exportable for chosen handle type");

    dump_fds("before-alloc");

    VkExternalMemoryBufferCreateInfo emb = {
        .sType = VK_STRUCTURE_TYPE_EXTERNAL_MEMORY_BUFFER_CREATE_INFO,
        .handleTypes = handle_type,
    };
    VkBufferCreateInfo bci = {
        .sType = VK_STRUCTURE_TYPE_BUFFER_CREATE_INFO,
        .pNext = &emb,
        .size = 1024 * 1024,
        .usage = VK_BUFFER_USAGE_TRANSFER_SRC_BIT | VK_BUFFER_USAGE_TRANSFER_DST_BIT,
        .sharingMode = VK_SHARING_MODE_EXCLUSIVE,
    };
    VkBuffer buffer;
    r = vkCreateBuffer(device, &bci, NULL, &buffer);
    if (r != VK_SUCCESS)
        die_vk("vkCreateBuffer", r);

    VkMemoryRequirements req;
    vkGetBufferMemoryRequirements(device, buffer, &req);
    printf("BUF size=%llu align=%llu bits=0x%x\n",
           (unsigned long long)req.size,
           (unsigned long long)req.alignment,
           req.memoryTypeBits);

    VkPhysicalDeviceMemoryProperties mp;
    vkGetPhysicalDeviceMemoryProperties(pd, &mp);
    uint32_t type_index = UINT32_MAX;
    for (uint32_t i = 0; i < mp.memoryTypeCount; i++) {
        if ((req.memoryTypeBits & (1u << i)) == 0)
            continue;
        type_index = i;
        break;
    }
    if (type_index == UINT32_MAX)
        die("no memory type");

    VkExportMemoryAllocateInfo eai = {
        .sType = VK_STRUCTURE_TYPE_EXPORT_MEMORY_ALLOCATE_INFO,
        .handleTypes = handle_type,
    };
    VkMemoryAllocateInfo mai = {
        .sType = VK_STRUCTURE_TYPE_MEMORY_ALLOCATE_INFO,
        .pNext = &eai,
        .allocationSize = req.size,
        .memoryTypeIndex = type_index,
    };
    VkDeviceMemory memory;
    r = vkAllocateMemory(device, &mai, NULL, &memory);
    if (r != VK_SUCCESS)
        die_vk("vkAllocateMemory(exportable)", r);

    r = vkBindBufferMemory(device, buffer, memory, 0);
    if (r != VK_SUCCESS)
        die_vk("vkBindBufferMemory", r);

    dump_fds("after-alloc");

    VkMemoryGetFdInfoKHR gfi = {
        .sType = VK_STRUCTURE_TYPE_MEMORY_GET_FD_INFO_KHR,
        .memory = memory,
        .handleType = handle_type,
    };
    int export_fd = -1;
    r = get_fd(device, &gfi, &export_fd);
    if (r != VK_SUCCESS)
        die_vk("vkGetMemoryFdKHR", r);
    printf("EXPORT_FD %d handle=0x%x\n", export_fd, (unsigned)handle_type);

    char link[256];
    char path[64];
    snprintf(path, sizeof(path), "/proc/self/fd/%d", export_fd);
    ssize_t n = readlink(path, link, sizeof(link) - 1);
    if (n > 0) {
        link[n] = 0;
        printf("EXPORT_LINK %s\n", link);
    } else {
        printf("EXPORT_LINK errno=%d\n", errno);
    }

    dump_fds("after-export");
    printf("READY hold=%ds\n", hold_sec);
    fflush(stdout);
    if (hold_sec > 0)
        sleep((unsigned)hold_sec);

    close(export_fd);
    vkDestroyBuffer(device, buffer, NULL);
    vkFreeMemory(device, memory, NULL);
    vkDestroyDevice(device, NULL);
    vkDestroyInstance(instance, NULL);
    printf("OK\n");
    return 0;
}
