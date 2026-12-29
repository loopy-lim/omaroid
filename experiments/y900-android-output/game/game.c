#define _GNU_SOURCE
#define VK_USE_PLATFORM_WAYLAND_KHR
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/mman.h>
#include <time.h>
#include <unistd.h>
#include <wayland-client.h>
#include <vulkan/vulkan.h>
#include "xdg-shell.h"
#include "relay.h"

#define CHECK(call) do { VkResult r_ = (call); if (r_ != VK_SUCCESS) { fprintf(stderr, "%s: VkResult %d\n", #call, r_); exit(1); } } while (0)
#define SECOND INT64_C(1000000000)

struct frame {
    int32_t width, height;
    float time, phase;
    int32_t lane, target, mine, score, beat;
};

static struct wl_display *display;
static struct wl_compositor *compositor;
static struct wl_surface *surface;
static struct wl_shm *shm;
static struct xdg_wm_base *shell;
static struct wl_keyboard *keyboard;
static int configured, quit, test, reset, ready, lane = 0;
static int width = 960, height = 640;

static int64_t now(void) {
    struct timespec ts;
    if (clock_gettime(CLOCK_MONOTONIC, &ts)) exit(1);
    return ts.tv_sec * SECOND + ts.tv_nsec;
}

static void keymap(void *d, struct wl_keyboard *k, uint32_t fmt, int fd, uint32_t size) { close(fd); }
static void enter(void *d, struct wl_keyboard *k, uint32_t s, struct wl_surface *w, struct wl_array *keys) {}
static void leave(void *d, struct wl_keyboard *k, uint32_t s, struct wl_surface *w) {}
static void modifiers(void *d, struct wl_keyboard *k, uint32_t s, uint32_t a, uint32_t b, uint32_t c, uint32_t g) {}
static void key(void *d, struct wl_keyboard *k, uint32_t serial, uint32_t time, uint32_t code, uint32_t state) {
    if (state != WL_KEYBOARD_KEY_STATE_PRESSED) return;
    if (code == 1) quit = 1;
    if (test) return;
    if ((code == 30 || code == 105) && lane > -2) lane--;
    if ((code == 32 || code == 106) && lane < 2) lane++;
    if (code == 19) reset = 1;
}

static void capabilities(void *d, struct wl_seat *seat, uint32_t caps) {
    static const struct wl_keyboard_listener listener = {keymap, enter, leave, key, modifiers};
    if (!keyboard && (caps & WL_SEAT_CAPABILITY_KEYBOARD)) {
        keyboard = wl_seat_get_keyboard(seat);
        wl_keyboard_add_listener(keyboard, &listener, NULL);
    } else if (keyboard && !(caps & WL_SEAT_CAPABILITY_KEYBOARD)) {
        wl_keyboard_destroy(keyboard);
        keyboard = NULL;
    }
}

static void global(void *d, struct wl_registry *r, uint32_t id, const char *name, uint32_t version) {
    static const struct wl_seat_listener devices = {capabilities};
    if (!strcmp(name, "wl_compositor") && version >= 4)
        compositor = wl_registry_bind(r, id, &wl_compositor_interface, 4);
    if (!strcmp(name, "wl_shm")) shm = wl_registry_bind(r, id, &wl_shm_interface, 1);
    if (!strcmp(name, "xdg_wm_base")) shell = wl_registry_bind(r, id, &xdg_wm_base_interface, 1);
    if (!strcmp(name, "wl_seat")) wl_seat_add_listener(wl_registry_bind(r, id, &wl_seat_interface, 1), &devices, NULL);
}

static void removed(void *d, struct wl_registry *r, uint32_t id) {}
static void ping(void *d, struct xdg_wm_base *base, uint32_t serial) { xdg_wm_base_pong(base, serial); }
static void close_window(void *d, struct xdg_toplevel *window) { quit = 1; }
static void size(void *d, struct xdg_toplevel *w, int32_t x, int32_t y, struct wl_array *states) {
    if (x > 0 && y > 0) { width = x; height = y; }
}
static void configure(void *d, struct xdg_surface *s, uint32_t serial) {
    xdg_surface_ack_configure(s, serial);
    configured = 1;
}
static void done(void *d, struct wl_callback *cb, uint32_t stamp) {
    wl_callback_destroy(cb);
    ready = 1;
}
static void dispatch(void) {
    if (wl_display_dispatch(display) < 0) { perror("Wayland dispatch"); exit(1); }
}
static void open_window(void) {
    static const struct wl_registry_listener globals = {global, removed};
    static const struct xdg_wm_base_listener pings = {ping};
    static const struct xdg_surface_listener configs = {configure};
    static const struct xdg_toplevel_listener events = {size, close_window};
    display = wl_display_connect(NULL);
    if (!display) { perror("Wayland connect"); exit(1); }
    wl_registry_add_listener(wl_display_get_registry(display), &globals, NULL);
    if (wl_display_roundtrip(display) < 0 || !compositor || !shell || !shm) exit(1);
    xdg_wm_base_add_listener(shell, &pings, NULL);
    surface = wl_compositor_create_surface(compositor);
    struct xdg_surface *xdg = xdg_wm_base_get_xdg_surface(shell, surface);
    xdg_surface_add_listener(xdg, &configs, NULL);
    struct xdg_toplevel *window = xdg_surface_get_toplevel(xdg);
    xdg_toplevel_add_listener(window, &events, NULL);
    xdg_toplevel_set_app_id(window, "org.omaroid.relay");
    xdg_toplevel_set_title(window, "Photon Relay — collect gold, avoid red · A/D, ←/→ · R restart · Esc quit");
    xdg_toplevel_set_fullscreen(window, NULL);
    wl_surface_commit(surface);
    while (!configured && !quit) dispatch();
}

static VkInstance instance;
static VkPhysicalDevice physical;
static VkDevice device;
static VkQueue queue;
static uint32_t family;
static VkSurfaceKHR window_surface;
static VkSwapchainKHR swapchain;
static VkImage *images;
static VkFence acquired;
static VkCommandPool commands;
static VkCommandBuffer cmd;
static VkDescriptorSetLayout bindings;
static VkDescriptorPool descriptors;
static VkDescriptorSet set;
static VkPipelineLayout layout;
static VkPipeline pipeline;
static VkBuffer output;
static VkDeviceMemory memory;
static uint32_t *pixels;
static int bytes;

static int has_swapchain(void) {
    uint32_t n = 0;
    CHECK(vkEnumerateDeviceExtensionProperties(physical, NULL, &n, NULL));
    VkExtensionProperties *extensions = calloc(n, sizeof(*extensions));
    CHECK(vkEnumerateDeviceExtensionProperties(physical, NULL, &n, extensions));
    int found = 0;
    for (uint32_t i = 0; i < n; i++)
        if (!strcmp(extensions[i].extensionName, VK_KHR_SWAPCHAIN_EXTENSION_NAME)) found = 1;
    free(extensions);
    return found;
}

static void init_gpu(int force_shm) {
    const char *extensions[] = {VK_KHR_SURFACE_EXTENSION_NAME, VK_KHR_WAYLAND_SURFACE_EXTENSION_NAME};
    VkInstanceCreateInfo info = {VK_STRUCTURE_TYPE_INSTANCE_CREATE_INFO, .enabledExtensionCount = force_shm ? 0 : 2, .ppEnabledExtensionNames = extensions};
    VkResult result = vkCreateInstance(&info, NULL, &instance);
    if (!force_shm && result != VK_SUCCESS) {
        info.enabledExtensionCount = 0;
        CHECK(vkCreateInstance(&info, NULL, &instance));
    }
    uint32_t n = 0;
    CHECK(vkEnumeratePhysicalDevices(instance, &n, NULL));
    if (!n) { fprintf(stderr, "No Vulkan device\n"); exit(1); }
    VkPhysicalDevice *list = calloc(n, sizeof(*list));
    CHECK(vkEnumeratePhysicalDevices(instance, &n, list));
    physical = list[0];
    free(list);
    VkPhysicalDeviceProperties props;
    vkGetPhysicalDeviceProperties(physical, &props);
    printf("GAME device=%s\n", props.deviceName);
    vkGetPhysicalDeviceQueueFamilyProperties(physical, &n, NULL);
    VkQueueFamilyProperties *families = calloc(n, sizeof(*families));
    vkGetPhysicalDeviceQueueFamilyProperties(physical, &n, families);
    for (family = 0; family < n; family++) if (families[family].queueFlags & VK_QUEUE_COMPUTE_BIT) break;
    free(families);
    if (family == n) exit(1);
    if (info.enabledExtensionCount && props.deviceType != VK_PHYSICAL_DEVICE_TYPE_CPU && has_swapchain() &&
        vkGetPhysicalDeviceWaylandPresentationSupportKHR(physical, family, display)) {
        VkWaylandSurfaceCreateInfoKHR create = {VK_STRUCTURE_TYPE_WAYLAND_SURFACE_CREATE_INFO_KHR, .display = display, .surface = surface};
        VkBool32 supported = 0;
        if (vkCreateWaylandSurfaceKHR(instance, &create, NULL, &window_surface) == VK_SUCCESS &&
            (vkGetPhysicalDeviceSurfaceSupportKHR(physical, family, window_surface, &supported) != VK_SUCCESS || !supported)) {
            vkDestroySurfaceKHR(instance, window_surface, NULL);
            window_surface = VK_NULL_HANDLE;
        }
    }
    const char *ext = VK_KHR_SWAPCHAIN_EXTENSION_NAME;
    float priority = 1;
    VkDeviceQueueCreateInfo q = {VK_STRUCTURE_TYPE_DEVICE_QUEUE_CREATE_INFO, .queueFamilyIndex = family, .queueCount = 1, .pQueuePriorities = &priority};
    VkDeviceCreateInfo dev = {VK_STRUCTURE_TYPE_DEVICE_CREATE_INFO, .queueCreateInfoCount = 1, .pQueueCreateInfos = &q,
        .enabledExtensionCount = window_surface ? 1 : 0, .ppEnabledExtensionNames = &ext};
    CHECK(vkCreateDevice(physical, &dev, NULL, &device));
    vkGetDeviceQueue(device, family, 0, &queue);
    CHECK(vkCreateFence(device, &(VkFenceCreateInfo){VK_STRUCTURE_TYPE_FENCE_CREATE_INFO}, NULL, &acquired));
    CHECK(vkCreateCommandPool(device, &(VkCommandPoolCreateInfo){VK_STRUCTURE_TYPE_COMMAND_POOL_CREATE_INFO,
        .queueFamilyIndex = family, .flags = VK_COMMAND_POOL_CREATE_RESET_COMMAND_BUFFER_BIT}, NULL, &commands));
    CHECK(vkAllocateCommandBuffers(device, &(VkCommandBufferAllocateInfo){VK_STRUCTURE_TYPE_COMMAND_BUFFER_ALLOCATE_INFO,
        .commandPool = commands, .commandBufferCount = 1}, &cmd));
}

static void init_shader(void) {
    VkDescriptorSetLayoutBinding binding = {0, VK_DESCRIPTOR_TYPE_STORAGE_BUFFER, 1, VK_SHADER_STAGE_COMPUTE_BIT};
    CHECK(vkCreateDescriptorSetLayout(device, &(VkDescriptorSetLayoutCreateInfo){VK_STRUCTURE_TYPE_DESCRIPTOR_SET_LAYOUT_CREATE_INFO,
        .bindingCount = 1, .pBindings = &binding}, NULL, &bindings));
    VkDescriptorPoolSize count = {VK_DESCRIPTOR_TYPE_STORAGE_BUFFER, 1};
    CHECK(vkCreateDescriptorPool(device, &(VkDescriptorPoolCreateInfo){VK_STRUCTURE_TYPE_DESCRIPTOR_POOL_CREATE_INFO,
        .maxSets = 1, .poolSizeCount = 1, .pPoolSizes = &count}, NULL, &descriptors));
    CHECK(vkAllocateDescriptorSets(device, &(VkDescriptorSetAllocateInfo){VK_STRUCTURE_TYPE_DESCRIPTOR_SET_ALLOCATE_INFO,
        .descriptorPool = descriptors, .descriptorSetCount = 1, .pSetLayouts = &bindings}, &set));
    VkPushConstantRange range = {VK_SHADER_STAGE_COMPUTE_BIT, 0, sizeof(struct frame)};
    CHECK(vkCreatePipelineLayout(device, &(VkPipelineLayoutCreateInfo){VK_STRUCTURE_TYPE_PIPELINE_LAYOUT_CREATE_INFO,
        .setLayoutCount = 1, .pSetLayouts = &bindings, .pushConstantRangeCount = 1, .pPushConstantRanges = &range}, NULL, &layout));
    VkShaderModule module;
    CHECK(vkCreateShaderModule(device, &(VkShaderModuleCreateInfo){VK_STRUCTURE_TYPE_SHADER_MODULE_CREATE_INFO,
        .codeSize = sizeof(shader), .pCode = shader}, NULL, &module));
    VkComputePipelineCreateInfo compute = {VK_STRUCTURE_TYPE_COMPUTE_PIPELINE_CREATE_INFO, .layout = layout,
        .stage = {VK_STRUCTURE_TYPE_PIPELINE_SHADER_STAGE_CREATE_INFO, .stage = VK_SHADER_STAGE_COMPUTE_BIT, .module = module, .pName = "main"}};
    CHECK(vkCreateComputePipelines(device, VK_NULL_HANDLE, 1, &compute, NULL, &pipeline));
    vkDestroyShaderModule(device, module, NULL);
}

static void init_output(void) {
    bytes = width * height * 4;
    CHECK(vkCreateBuffer(device, &(VkBufferCreateInfo){VK_STRUCTURE_TYPE_BUFFER_CREATE_INFO, .size = bytes,
        .usage = VK_BUFFER_USAGE_STORAGE_BUFFER_BIT | VK_BUFFER_USAGE_TRANSFER_SRC_BIT}, NULL, &output));
    VkMemoryRequirements req;
    vkGetBufferMemoryRequirements(device, output, &req);
    VkPhysicalDeviceMemoryProperties types;
    vkGetPhysicalDeviceMemoryProperties(physical, &types);
    uint32_t mask = VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT | VK_MEMORY_PROPERTY_HOST_COHERENT_BIT;
    int type = -1;
    for (uint32_t i = 0; i < types.memoryTypeCount; i++) {
        uint32_t flags = types.memoryTypes[i].propertyFlags;
        if ((req.memoryTypeBits & (1u << i)) && (flags & mask) == mask) {
            type = i;
            if (flags & VK_MEMORY_PROPERTY_HOST_CACHED_BIT) break;
        }
    }
    if (type < 0) { fprintf(stderr, "No coherent Vulkan output memory\n"); exit(1); }
    CHECK(vkAllocateMemory(device, &(VkMemoryAllocateInfo){VK_STRUCTURE_TYPE_MEMORY_ALLOCATE_INFO,
        .allocationSize = req.size, .memoryTypeIndex = type}, NULL, &memory));
    CHECK(vkBindBufferMemory(device, output, memory, 0));
    CHECK(vkMapMemory(device, memory, 0, bytes, 0, (void **)&pixels));
    VkDescriptorBufferInfo buffer = {output, 0, bytes};
    VkWriteDescriptorSet write = {VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET, .dstSet = set, .descriptorCount = 1,
        .descriptorType = VK_DESCRIPTOR_TYPE_STORAGE_BUFFER, .pBufferInfo = &buffer};
    vkUpdateDescriptorSets(device, 1, &write, 0, NULL);
}

static int init_wsi(void) {
    if (!window_surface) return 0;
    VkSurfaceCapabilitiesKHR caps;
    if (vkGetPhysicalDeviceSurfaceCapabilitiesKHR(physical, window_surface, &caps) != VK_SUCCESS ||
        !(caps.supportedUsageFlags & VK_IMAGE_USAGE_TRANSFER_DST_BIT)) return 0;
    uint32_t n = 0;
    if (vkGetPhysicalDeviceSurfaceFormatsKHR(physical, window_surface, &n, NULL) != VK_SUCCESS || !n) return 0;
    VkSurfaceFormatKHR *formats = calloc(n, sizeof(*formats));
    VkResult result = vkGetPhysicalDeviceSurfaceFormatsKHR(physical, window_surface, &n, formats);
    VkFormat format = VK_FORMAT_UNDEFINED;
    if (result == VK_SUCCESS) for (uint32_t i = 0; i < n; i++) {
        if (formats[i].colorSpace == VK_COLOR_SPACE_SRGB_NONLINEAR_KHR &&
            (formats[i].format == VK_FORMAT_B8G8R8A8_UNORM || formats[i].format == VK_FORMAT_B8G8R8A8_SRGB)) format = formats[i].format;
    }
    free(formats);
    if (format == VK_FORMAT_UNDEFINED) return 0;
    VkSwapchainCreateInfoKHR create = {VK_STRUCTURE_TYPE_SWAPCHAIN_CREATE_INFO_KHR, .surface = window_surface,
        .minImageCount = caps.minImageCount, .imageFormat = format, .imageColorSpace = VK_COLOR_SPACE_SRGB_NONLINEAR_KHR,
        .imageExtent = {width, height}, .imageArrayLayers = 1, .imageUsage = VK_IMAGE_USAGE_TRANSFER_DST_BIT,
        .preTransform = caps.currentTransform, .compositeAlpha = caps.supportedCompositeAlpha & -caps.supportedCompositeAlpha,
        .presentMode = VK_PRESENT_MODE_FIFO_KHR, .clipped = VK_TRUE};
    if (vkCreateSwapchainKHR(device, &create, NULL, &swapchain) != VK_SUCCESS) return 0;
    CHECK(vkGetSwapchainImagesKHR(device, swapchain, &n, NULL));
    images = calloc(n, sizeof(*images));
    CHECK(vkGetSwapchainImagesKHR(device, swapchain, &n, images));
    return 1;
}

struct page { struct wl_buffer *buffer; void *data; int busy; };
static struct page pages[3];
static void released(void *d, struct wl_buffer *buffer) { ((struct page *)d)->busy = 0; }
static void init_shm(void) {
    static const struct wl_buffer_listener listener = {released};
    int fd = memfd_create("relay", MFD_CLOEXEC);
    if (fd < 0 || ftruncate(fd, 3 * bytes)) { perror("memfd"); exit(1); }
    uint8_t *data = mmap(NULL, 3 * bytes, PROT_READ | PROT_WRITE, MAP_SHARED, fd, 0);
    if (data == MAP_FAILED) { perror("mmap"); exit(1); }
    struct wl_shm_pool *pool = wl_shm_create_pool(shm, fd, 3 * bytes);
    close(fd);
    for (int i = 0; i < 3; i++) {
        pages[i].data = data + i * bytes;
        pages[i].buffer = wl_shm_pool_create_buffer(pool, i * bytes, width, height, width * 4, WL_SHM_FORMAT_XRGB8888);
        wl_buffer_add_listener(pages[i].buffer, &listener, &pages[i]);
    }
    wl_shm_pool_destroy(pool);
}

static void render(const struct frame *f, VkImage image) {
    CHECK(vkBeginCommandBuffer(cmd, &(VkCommandBufferBeginInfo){VK_STRUCTURE_TYPE_COMMAND_BUFFER_BEGIN_INFO}));
    vkCmdBindPipeline(cmd, VK_PIPELINE_BIND_POINT_COMPUTE, pipeline);
    vkCmdBindDescriptorSets(cmd, VK_PIPELINE_BIND_POINT_COMPUTE, layout, 0, 1, &set, 0, NULL);
    vkCmdPushConstants(cmd, layout, VK_SHADER_STAGE_COMPUTE_BIT, 0, sizeof(*f), f);
    vkCmdDispatch(cmd, (f->width + 15) / 16, (f->height + 7) / 8, 1);
    VkMemoryBarrier visible = {VK_STRUCTURE_TYPE_MEMORY_BARRIER, .srcAccessMask = VK_ACCESS_SHADER_WRITE_BIT,
        .dstAccessMask = VK_ACCESS_HOST_READ_BIT | VK_ACCESS_TRANSFER_READ_BIT};
    vkCmdPipelineBarrier(cmd, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, VK_PIPELINE_STAGE_HOST_BIT | VK_PIPELINE_STAGE_TRANSFER_BIT,
        0, 1, &visible, 0, NULL, 0, NULL);
    if (image) {
        VkImageMemoryBarrier barrier = {VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER, .dstAccessMask = VK_ACCESS_TRANSFER_WRITE_BIT,
            .oldLayout = VK_IMAGE_LAYOUT_UNDEFINED, .newLayout = VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,
            .srcQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED, .dstQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED,
            .image = image, .subresourceRange = {VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1}};
        vkCmdPipelineBarrier(cmd, VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT, VK_PIPELINE_STAGE_TRANSFER_BIT, 0, 0, NULL, 0, NULL, 1, &barrier);
        VkBufferImageCopy region = {.imageSubresource = {VK_IMAGE_ASPECT_COLOR_BIT, 0, 0, 1}, .imageExtent = {f->width, f->height, 1}};
        vkCmdCopyBufferToImage(cmd, output, image, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, 1, &region);
        barrier.oldLayout = VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL;
        barrier.newLayout = VK_IMAGE_LAYOUT_PRESENT_SRC_KHR;
        barrier.srcAccessMask = VK_ACCESS_TRANSFER_WRITE_BIT;
        barrier.dstAccessMask = 0;
        vkCmdPipelineBarrier(cmd, VK_PIPELINE_STAGE_TRANSFER_BIT, VK_PIPELINE_STAGE_BOTTOM_OF_PIPE_BIT, 0, 0, NULL, 0, NULL, 1, &barrier);
    }
    CHECK(vkEndCommandBuffer(cmd));
    CHECK(vkQueueSubmit(queue, 1, &(VkSubmitInfo){VK_STRUCTURE_TYPE_SUBMIT_INFO, .commandBufferCount = 1, .pCommandBuffers = &cmd}, VK_NULL_HANDLE));
    CHECK(vkQueueWaitIdle(queue));
}

static void drop_swapchain(void) {
    vkDestroySwapchainKHR(device, swapchain, NULL);
    swapchain = VK_NULL_HANDLE;
    free(images);
    images = NULL;
}
static void drop_output(void) {
    CHECK(vkDeviceWaitIdle(device));
    if (swapchain) drop_swapchain();
    if (pages[0].data) {
        for (int i = 0; i < 3; i++) wl_buffer_destroy(pages[i].buffer);
        munmap(pages[0].data, 3 * bytes);
        memset(pages, 0, sizeof(pages));
    }
    vkUnmapMemory(device, memory);
    vkDestroyBuffer(device, output, NULL);
    vkFreeMemory(device, memory, NULL);
}

static int present(const struct frame *f) {
    static const struct wl_callback_listener listener = {done};
    uint32_t index = 0;
    if (swapchain) {
        VkResult result = vkAcquireNextImageKHR(device, swapchain, SECOND, VK_NULL_HANDLE, acquired, &index);
        if (result == VK_SUCCESS || result == VK_SUBOPTIMAL_KHR) {
            CHECK(vkWaitForFences(device, 1, &acquired, VK_TRUE, SECOND));
            CHECK(vkResetFences(device, 1, &acquired));
        } else {
            fprintf(stderr, "WSI acquire %d, using SHM\n", result);
            CHECK(vkDeviceWaitIdle(device));
            drop_swapchain();
            init_shm();
        }
    }
    render(f, swapchain ? images[index] : VK_NULL_HANDLE);
    uint32_t marker = pixels[(f->height / 10) * f->width + f->width / 2];
    if (marker != ((f->beat & 1) ? 0xffff6048u : 0xff18e4bcu)) {
        fprintf(stderr, "Vulkan marker mismatch: %08x\n", marker);
        exit(1);
    }
    if (test) {
        float lane_width = f->width * .18f;
        if (lane_width > f->height * .20f) lane_width = f->height * .20f;
        int x = f->width * .5f + f->lane * lane_width * (.60f + .47f * .84f);
        uint32_t ship = pixels[(f->height * 84 / 100) * f->width + x];
        if ((ship & 0xfff0f0f0u) != 0xff203060u) {
            fprintf(stderr, "Vulkan cockpit mismatch at lane %d: %08x\n", f->lane, ship);
            exit(1);
        }
    }
    ready = 0;
    wl_callback_add_listener(wl_surface_frame(surface), &listener, NULL);
    if (swapchain) {
        VkPresentInfoKHR present = {VK_STRUCTURE_TYPE_PRESENT_INFO_KHR, .swapchainCount = 1, .pSwapchains = &swapchain, .pImageIndices = &index};
        VkResult result = vkQueuePresentKHR(queue, &present);
        if (result != VK_SUCCESS && result != VK_SUBOPTIMAL_KHR) {
            fprintf(stderr, "WSI present %d, using SHM\n", result);
            CHECK(vkDeviceWaitIdle(device));
            drop_swapchain();
            init_shm();
        }
    }
    if (!swapchain) {
        struct page *p = NULL;
        while (!p && !quit) {
            for (int i = 0; i < 3; i++) if (!pages[i].busy) { p = &pages[i]; break; }
            if (!p) dispatch();
        }
        if (!p) return 0;
        memcpy(p->data, pixels, bytes);
        p->busy = 1;
        wl_surface_attach(surface, p->buffer, 0, 0);
        wl_surface_damage_buffer(surface, 0, 0, f->width, f->height);
        wl_surface_commit(surface);
    }
    while (!ready && !quit) dispatch();
    return ready;
}

static void update(struct frame *f, int64_t elapsed) {
    static int last = -1;
    static const int pattern[] = {-2, 1, -1, 2, 0, 1, -2, 2, -1, 0, 2, -2};
    const int64_t period = 1250000000;
    int wave = elapsed / period;
    f->time = (float)(elapsed / 1e9);
    f->beat = elapsed / SECOND;
    f->phase = (float)(elapsed % period) / period;
    f->target = pattern[wave % 12];
    f->mine = (f->target + 4 + wave % 3) % 5 - 2;
    if (reset) { lane = 0; last = -1; f->score = 0; reset = 0; }
    if (test && f->phase > .25f) lane = f->target;
    f->lane = lane;
    if (f->phase >= .8f && last != wave) {
        last = wave;
        if (lane == f->target) f->score = (f->score + 10) % 1000;
        if (lane == f->mine) f->score = f->score > 20 ? f->score - 20 : 0;
    }
}

static void shutdown_gpu(void) {
    if (output) drop_output();
    vkDestroyPipeline(device, pipeline, NULL);
    vkDestroyPipelineLayout(device, layout, NULL);
    vkDestroyDescriptorPool(device, descriptors, NULL);
    vkDestroyDescriptorSetLayout(device, bindings, NULL);
    vkDestroyCommandPool(device, commands, NULL);
    vkDestroyFence(device, acquired, NULL);
    vkDestroyDevice(device, NULL);
    if (window_surface) vkDestroySurfaceKHR(instance, window_surface, NULL);
    vkDestroyInstance(instance, NULL);
}

int main(int argc, char **argv) {
    int force_shm = 0;
    for (int i = 1; i < argc; i++) {
        if (!strcmp(argv[i], "--test")) test = 1;
        else if (!strcmp(argv[i], "--shm")) force_shm = 1;
        else { fprintf(stderr, "usage: game [--test] [--shm]\n"); return 2; }
    }
    if (test) alarm(14);
    setvbuf(stdout, NULL, _IOLBF, 0);
    open_window();
    init_gpu(force_shm);
    init_shader();
    struct frame f = {0};
    int frames = 0, changes = 0, previous = -1;
    int64_t start = 0, begin = 0, end = 0;
    while (!quit) {
        if (width != f.width || height != f.height) {
            if (width < 120 || height < 100 || width > 4096 || height > 4096) return 1;
            if (output) drop_output();
            f.width = width;
            f.height = height;
            init_output();
            if (!init_wsi()) init_shm();
            printf("RELAY output=%s %dx%d\n", swapchain ? "wsi" : "shm", width, height);
        }
        int64_t stamp = now();
        if (!start || reset) start = stamp;
        if (!begin && stamp - start >= SECOND) begin = stamp;
        update(&f, stamp - start);
        if (!present(&f)) break;
        end = now();
        if (begin) {
            frames++;
            if (previous >= 0 && previous != (f.beat & 1)) changes++;
            previous = f.beat & 1;
            if (test && end - begin >= 6 * SECOND) break;
        }
    }
    if (test) printf("GAME path=%s size=%dx%d frames=%d elapsed_ns=%lld verified=%d changes=%d score=%d\n",
        swapchain ? "wsi" : "shm", f.width, f.height, frames, (long long)(begin ? end - begin : 0), frames, changes, f.score);
    shutdown_gpu();
    wl_display_disconnect(display);
    return test && (!begin || end - begin < 6 * SECOND || !frames || changes < 4 || !f.score);
}
