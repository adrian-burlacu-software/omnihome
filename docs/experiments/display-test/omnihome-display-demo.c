// omnihome-display-demo: the desktop half of Omnihome's direct display, stage 1 (MIT).
//
// Draws an animation with the desktop's own Vulkan driver straight into buffers that Android
// lends it (Settings > Experiments > Direct display), with no X server and no copy. Protocol
// (direct-display/src/main/cpp/direct_display.c in the app carries the same definitions):
//
//   app  -> desktop  HELLO (size, buffer count), then each buffer as sent by
//                    AHardwareBuffer_sendHandleToUnixSocket (a flattened GraphicBuffer + fds)
//   app  -> desktop  REQUEST: draw into buffer i once its attached release fence signals
//   desktop -> app   DONE: buffer i, readable once the attached acquire fence signals
//
// Fences travel as sync_files: Android's release fence is imported into a semaphore the GPU
// waits on, and the GPU's finish is exported from a semaphore. The CPU never waits for either.
// Each frame shows a slowly changing background, a square bouncing at constant speed and a bar
// sweeping across the screen, so dropped or late frames show as jumps. It waits for the app and
// keeps going across sessions; Ctrl-C ends it.
#define VK_NO_PROTOTYPES
#include <vulkan/vulkan.h>
#include <dlfcn.h>
#include <errno.h>
#include <math.h>
#include <signal.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/socket.h>
#include <sys/un.h>
#include <time.h>
#include <unistd.h>

#define OHD_MAGIC 0x4f484431u /* "OHD1" */
#define OHD_VERSION 1
struct ohd_hello { uint32_t magic, version, width, height, nbuf, reserved; };
enum { OHD_REQUEST = 1, OHD_DONE = 2 };
#define OHD_HAS_FENCE 1u
struct ohd_msg { uint32_t type, seq, idx, flags; int64_t t_ns; };

#define MAXBUF 8
#define SPRITE 256 // the bouncing square
#define BAR 48     // the sweeping bar's width

#define CK(x) do { VkResult r_ = (x); if (r_ != VK_SUCCESS) { printf("Vulkan: %s failed (%d)\n", #x, r_); exit(1); } } while (0)

static PFN_vkGetInstanceProcAddr gipa;
static VkInstance inst;
static VkPhysicalDevice pd;
static VkDevice dev;
static VkQueue queue;
static uint32_t qfam;
static int have_mod, have_foreign;
#define G(name) static PFN_##name name;
G(vkCreateInstance) G(vkEnumeratePhysicalDevices) G(vkGetPhysicalDeviceProperties) G(vkEnumerateDeviceExtensionProperties)
G(vkGetPhysicalDeviceQueueFamilyProperties) G(vkCreateDevice) G(vkGetDeviceProcAddr) G(vkGetPhysicalDeviceMemoryProperties)
G(vkGetDeviceQueue) G(vkCreateImage) G(vkDestroyImage) G(vkGetImageMemoryRequirements) G(vkAllocateMemory) G(vkFreeMemory)
G(vkBindImageMemory) G(vkGetMemoryFdPropertiesKHR) G(vkCreateBuffer) G(vkGetBufferMemoryRequirements) G(vkBindBufferMemory)
G(vkMapMemory) G(vkCreateCommandPool) G(vkAllocateCommandBuffers) G(vkFreeCommandBuffers) G(vkBeginCommandBuffer)
G(vkEndCommandBuffer) G(vkCmdPipelineBarrier) G(vkCmdCopyBufferToImage) G(vkCmdClearColorImage) G(vkQueueSubmit)
G(vkDeviceWaitIdle) G(vkCreateSemaphore) G(vkDestroySemaphore) G(vkGetSemaphoreFdKHR) G(vkImportSemaphoreFdKHR)
G(vkCreateFence) G(vkDestroyFence) G(vkWaitForFences) G(vkResetFences) G(vkResetCommandBuffer)
G(vkCmdFillBuffer) G(vkCmdCopyBuffer) G(vkDestroyBuffer)

static int has_ext(VkExtensionProperties *e, uint32_t n, const char *name) {
  for (uint32_t i = 0; i < n; i++) if (!strcmp(e[i].extensionName, name)) return 1;
  return 0;
}

static double now_s(void) { struct timespec t; clock_gettime(CLOCK_MONOTONIC, &t); return t.tv_sec + t.tv_nsec / 1e9; }

static void init_vulkan(void) {
  void *lib = dlopen("libvulkan.so.1", RTLD_NOW);
  if (!lib) { printf("dlopen libvulkan.so.1: %s\n", dlerror()); exit(1); }
  gipa = (PFN_vkGetInstanceProcAddr)dlsym(lib, "vkGetInstanceProcAddr");
#define IL(name) name = (PFN_##name)gipa(inst, #name)
  IL(vkCreateInstance);
  VkApplicationInfo app = { .sType = VK_STRUCTURE_TYPE_APPLICATION_INFO, .pApplicationName = "omnihome-display-demo", .apiVersion = VK_API_VERSION_1_1 };
  VkInstanceCreateInfo ici = { .sType = VK_STRUCTURE_TYPE_INSTANCE_CREATE_INFO, .pApplicationInfo = &app };
  CK(vkCreateInstance(&ici, NULL, &inst));
  IL(vkEnumeratePhysicalDevices); IL(vkGetPhysicalDeviceProperties); IL(vkEnumerateDeviceExtensionProperties);
  IL(vkGetPhysicalDeviceQueueFamilyProperties); IL(vkCreateDevice); IL(vkGetDeviceProcAddr); IL(vkGetPhysicalDeviceMemoryProperties);
  uint32_t n = 1;
  VkResult r = vkEnumeratePhysicalDevices(inst, &n, &pd);
  if ((r != VK_SUCCESS && r != VK_INCOMPLETE) || !n) { printf("no Vulkan device\n"); exit(1); }
  VkPhysicalDeviceProperties pp; vkGetPhysicalDeviceProperties(pd, &pp);
  printf("GPU: %s\n", pp.deviceName);
  uint32_t ne = 0; vkEnumerateDeviceExtensionProperties(pd, NULL, &ne, NULL);
  VkExtensionProperties *ex = calloc(ne, sizeof *ex); vkEnumerateDeviceExtensionProperties(pd, NULL, &ne, ex);
  const char *need[] = {"VK_KHR_external_memory_fd", "VK_EXT_external_memory_dma_buf", "VK_KHR_external_semaphore_fd", NULL};
  const char *on[8]; uint32_t non = 0;
  for (int i = 0; need[i]; i++) {
    if (!has_ext(ex, ne, need[i])) { printf("the driver lacks %s\n", need[i]); exit(1); }
    on[non++] = need[i];
  }
  if ((have_mod = has_ext(ex, ne, "VK_EXT_image_drm_format_modifier"))) on[non++] = "VK_EXT_image_drm_format_modifier";
  if ((have_foreign = has_ext(ex, ne, "VK_EXT_queue_family_foreign"))) on[non++] = "VK_EXT_queue_family_foreign";
  uint32_t nq = 8; VkQueueFamilyProperties qf[8]; vkGetPhysicalDeviceQueueFamilyProperties(pd, &nq, qf);
  while (qfam < nq && !(qf[qfam].queueFlags & VK_QUEUE_GRAPHICS_BIT)) qfam++;
  float prio = 1;
  VkDeviceQueueCreateInfo qci = { .sType = VK_STRUCTURE_TYPE_DEVICE_QUEUE_CREATE_INFO, .queueFamilyIndex = qfam, .queueCount = 1, .pQueuePriorities = &prio };
  VkDeviceCreateInfo dci = { .sType = VK_STRUCTURE_TYPE_DEVICE_CREATE_INFO, .queueCreateInfoCount = 1, .pQueueCreateInfos = &qci, .enabledExtensionCount = non, .ppEnabledExtensionNames = on };
  CK(vkCreateDevice(pd, &dci, NULL, &dev));
#define DL(name) name = (PFN_##name)vkGetDeviceProcAddr(dev, #name)
  DL(vkGetDeviceQueue); DL(vkCreateImage); DL(vkDestroyImage); DL(vkGetImageMemoryRequirements); DL(vkAllocateMemory); DL(vkFreeMemory);
  DL(vkBindImageMemory); DL(vkGetMemoryFdPropertiesKHR); DL(vkCreateBuffer); DL(vkGetBufferMemoryRequirements); DL(vkBindBufferMemory);
  DL(vkMapMemory); DL(vkCreateCommandPool); DL(vkAllocateCommandBuffers); DL(vkFreeCommandBuffers); DL(vkBeginCommandBuffer);
  DL(vkEndCommandBuffer); DL(vkCmdPipelineBarrier); DL(vkCmdCopyBufferToImage); DL(vkCmdClearColorImage); DL(vkQueueSubmit);
  DL(vkDeviceWaitIdle); DL(vkCreateSemaphore); DL(vkDestroySemaphore); DL(vkGetSemaphoreFdKHR); DL(vkImportSemaphoreFdKHR);
  DL(vkCreateFence); DL(vkDestroyFence); DL(vkWaitForFences); DL(vkResetFences); DL(vkResetCommandBuffer);
  DL(vkCmdFillBuffer); DL(vkCmdCopyBuffer); DL(vkDestroyBuffer);
  vkGetDeviceQueue(dev, qfam, 0, &queue);
}

// The sprite and the bar, drawn once into host memory and copied into each frame by the GPU.
static VkBuffer art;
static void make_art(void) {
  VkDeviceSize size = (VkDeviceSize)(SPRITE * SPRITE + BAR * SPRITE) * 4;
  VkBufferCreateInfo bci = { .sType = VK_STRUCTURE_TYPE_BUFFER_CREATE_INFO, .size = size, .usage = VK_BUFFER_USAGE_TRANSFER_SRC_BIT };
  CK(vkCreateBuffer(dev, &bci, NULL, &art));
  VkMemoryRequirements br; vkGetBufferMemoryRequirements(dev, art, &br);
  VkPhysicalDeviceMemoryProperties mp; vkGetPhysicalDeviceMemoryProperties(pd, &mp);
  VkMemoryPropertyFlags want = VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT | VK_MEMORY_PROPERTY_HOST_COHERENT_BIT;
  uint32_t t = 0; while (t < mp.memoryTypeCount && !((br.memoryTypeBits & (1u << t)) && (mp.memoryTypes[t].propertyFlags & want) == want)) t++;
  VkMemoryAllocateInfo ai = { .sType = VK_STRUCTURE_TYPE_MEMORY_ALLOCATE_INFO, .allocationSize = br.size, .memoryTypeIndex = t };
  VkDeviceMemory m; CK(vkAllocateMemory(dev, &ai, NULL, &m)); CK(vkBindBufferMemory(dev, art, m, 0));
  uint8_t *p; CK(vkMapMemory(dev, m, 0, size, 0, (void **)&p));
  for (int y = 0; y < SPRITE; y++) for (int x = 0; x < SPRITE; x++) { // a ringed target with a white frame
    uint8_t *px = p + ((size_t)y * SPRITE + x) * 4;
    int edge = x < 8 || y < 8 || x >= SPRITE - 8 || y >= SPRITE - 8;
    double d = hypot(x - SPRITE / 2.0, y - SPRITE / 2.0);
    int ring = ((int)(d / 16)) & 1;
    px[0] = edge ? 255 : ring ? 255 : 30; px[1] = edge ? 255 : ring ? 190 : 30; px[2] = edge ? 255 : ring ? 40 : 60; px[3] = 255;
  }
  uint8_t *bar = p + (size_t)SPRITE * SPRITE * 4;
  for (int i = 0; i < BAR * SPRITE; i++) { bar[i * 4] = 240; bar[i * 4 + 1] = 240; bar[i * 4 + 2] = 255; bar[i * 4 + 3] = 255; }
}

struct frame {
  VkImage img; VkDeviceMemory mem; VkCommandBuffer cb; VkFence done;
  // Buffer mode: when the driver refuses Android's row spacing for an image, the dma-buf is
  // imported as plain GPU memory and drawn with fill and copy commands (still no CPU copy).
  VkBuffer mem_buf; uint32_t stride;
  VkSemaphore finished; // exported to Android as the acquire fence
  VkSemaphore released; // Android's release fence, imported
};

// AHardwareBuffer_sendHandleToUnixSocket's message: a flattened GraphicBuffer ('GB01', width,
// height, stride, format, layers, usage low, id high, id low, generation, fd count, int count,
// usage high, then the handle's ints) with the handle's fds attached.
static int recv_msg(int s, void *data, size_t len, int *fds, int *nfds) {
  char cbuf[CMSG_SPACE(sizeof(int) * 16)];
  struct iovec iov = { .iov_base = data, .iov_len = len };
  struct msghdr msg = { .msg_iov = &iov, .msg_iovlen = 1, .msg_control = cbuf, .msg_controllen = sizeof cbuf };
  ssize_t k = recvmsg(s, &msg, MSG_CMSG_CLOEXEC);
  *nfds = 0;
  for (struct cmsghdr *c = CMSG_FIRSTHDR(&msg); c; c = CMSG_NXTHDR(&msg, c))
    if (c->cmsg_level == SOL_SOCKET && c->cmsg_type == SCM_RIGHTS) {
      int n = (int)((c->cmsg_len - CMSG_LEN(0)) / sizeof(int));
      memcpy(fds + *nfds, CMSG_DATA(c), n * sizeof(int)); *nfds += n;
    }
  return (int)k;
}

static int import_buffer(int s, struct frame *f, uint32_t want_w, uint32_t want_h, int *stride_out) {
  int32_t w[1024]; int fds[16], nf = 0;
  int k = recv_msg(s, w, sizeof w, fds, &nf);
  int ok = k >= 13 * 4 && w[0] == 0x47423031 /* 'GB01' */ && nf >= 1 && w[4] == 1 /* RGBA8888 */ &&
           (uint32_t)w[1] >= want_w && (uint32_t)w[2] >= want_h; // wider buffers are shown cropped
  if (!ok) { printf("unexpected buffer from Android (%d bytes, %d fds)\n", k, nf); for (int i = 0; i < nf; i++) close(fds[i]); return -1; }
  int W = w[1], H = w[2], stride = w[3]; *stride_out = stride;
  static int described;
  if (!described++) { // the first buffer's full description, for working out its layout
    unsigned long long usage = (unsigned)w[6] | ((unsigned long long)(unsigned)w[12] << 32);
    printf("buffer: %dx%d stride %d format %d usage 0x%llx, %d fds, %d handle ints\n", W, H, stride, w[4], usage, nf, w[11]);
    for (int i = 0; i < nf; i++) printf("  fd %d: %lld bytes\n", i, (long long)lseek(fds[i], 0, SEEK_END));
    printf("  ints:");
    for (int i = 0; i < w[11] && 13 + i < k / 4; i++) if (w[13 + i] != -1 && w[13 + i] != 0) printf(" [%d]=0x%x", i, (unsigned)w[13 + i]);
    printf("\n");
  }
  off_t len = lseek(fds[0], 0, SEEK_END);
  VkSubresourceLayout plane = { .offset = 0, .size = (VkDeviceSize)stride * 4 * H, .rowPitch = (VkDeviceSize)stride * 4 };
  VkImageDrmFormatModifierExplicitCreateInfoEXT explicit = { .sType = VK_STRUCTURE_TYPE_IMAGE_DRM_FORMAT_MODIFIER_EXPLICIT_CREATE_INFO_EXT,
    .drmFormatModifier = 0 /* LINEAR */, .drmFormatModifierPlaneCount = 1, .pPlaneLayouts = &plane };
  VkExternalMemoryImageCreateInfo emi = { .sType = VK_STRUCTURE_TYPE_EXTERNAL_MEMORY_IMAGE_CREATE_INFO,
    .pNext = have_mod ? &explicit : NULL, .handleTypes = VK_EXTERNAL_MEMORY_HANDLE_TYPE_DMA_BUF_BIT_EXT };
  VkImageCreateInfo ii = { .sType = VK_STRUCTURE_TYPE_IMAGE_CREATE_INFO, .pNext = &emi, .imageType = VK_IMAGE_TYPE_2D,
    .format = VK_FORMAT_R8G8B8A8_UNORM, .extent = {(uint32_t)W, (uint32_t)H, 1}, .mipLevels = 1, .arrayLayers = 1, .samples = VK_SAMPLE_COUNT_1_BIT,
    .tiling = have_mod ? VK_IMAGE_TILING_DRM_FORMAT_MODIFIER_EXT : VK_IMAGE_TILING_LINEAR,
    .usage = VK_IMAGE_USAGE_TRANSFER_DST_BIT | VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT, .initialLayout = VK_IMAGE_LAYOUT_UNDEFINED };
  f->stride = (uint32_t)stride;
  VkResult ir = vkCreateImage(dev, &ii, NULL, &f->img);
  VkMemoryFdPropertiesKHR fdp = { .sType = VK_STRUCTURE_TYPE_MEMORY_FD_PROPERTIES_KHR };
  CK(vkGetMemoryFdPropertiesKHR(dev, VK_EXTERNAL_MEMORY_HANDLE_TYPE_DMA_BUF_BIT_EXT, fds[0], &fdp));
  VkMemoryRequirements mr;
  if (ir != VK_SUCCESS) {
    static int said;
    if (!said) printf("the driver refuses this row spacing for an image (%d px = %d bytes per row, error %d): drawing in buffer mode\n", stride, stride * 4, ir);
    said = 1;
    f->img = VK_NULL_HANDLE;
    VkExternalMemoryBufferCreateInfo emb = { .sType = VK_STRUCTURE_TYPE_EXTERNAL_MEMORY_BUFFER_CREATE_INFO, .handleTypes = VK_EXTERNAL_MEMORY_HANDLE_TYPE_DMA_BUF_BIT_EXT };
    VkBufferCreateInfo bci = { .sType = VK_STRUCTURE_TYPE_BUFFER_CREATE_INFO, .pNext = &emb, .size = (VkDeviceSize)stride * 4 * H,
      .usage = VK_BUFFER_USAGE_TRANSFER_DST_BIT };
    CK(vkCreateBuffer(dev, &bci, NULL, &f->mem_buf));
    vkGetBufferMemoryRequirements(dev, f->mem_buf, &mr);
  } else vkGetImageMemoryRequirements(dev, f->img, &mr);
  uint32_t bits = fdp.memoryTypeBits & mr.memoryTypeBits, mt = 0;
  if (!bits) { printf("no memory type fits Android's buffer\n"); exit(1); }
  while (!(bits & (1u << mt))) mt++;
  // Vulkan takes this fd; the others (gralloc metadata) are not needed here.
  VkImportMemoryFdInfoKHR imp = { .sType = VK_STRUCTURE_TYPE_IMPORT_MEMORY_FD_INFO_KHR, .handleType = VK_EXTERNAL_MEMORY_HANDLE_TYPE_DMA_BUF_BIT_EXT, .fd = fds[0] };
  VkMemoryDedicatedAllocateInfo ded = { .sType = VK_STRUCTURE_TYPE_MEMORY_DEDICATED_ALLOCATE_INFO, .pNext = &imp, .image = f->img, .buffer = f->mem_buf };
  VkMemoryAllocateInfo mai = { .sType = VK_STRUCTURE_TYPE_MEMORY_ALLOCATE_INFO, .pNext = &ded,
    .allocationSize = mr.size > (VkDeviceSize)len ? mr.size : (VkDeviceSize)len, .memoryTypeIndex = mt };
  CK(vkAllocateMemory(dev, &mai, NULL, &f->mem));
  if (f->img) CK(vkBindImageMemory(dev, f->img, f->mem, 0));
  else CK(vkBindBufferMemory(dev, f->mem_buf, f->mem, 0));
  for (int i = 1; i < nf; i++) close(fds[i]);
  VkExportSemaphoreCreateInfo exs = { .sType = VK_STRUCTURE_TYPE_EXPORT_SEMAPHORE_CREATE_INFO, .handleTypes = VK_EXTERNAL_SEMAPHORE_HANDLE_TYPE_SYNC_FD_BIT };
  VkSemaphoreCreateInfo sx = { .sType = VK_STRUCTURE_TYPE_SEMAPHORE_CREATE_INFO, .pNext = &exs }, sp = { .sType = VK_STRUCTURE_TYPE_SEMAPHORE_CREATE_INFO };
  CK(vkCreateSemaphore(dev, &sx, NULL, &f->finished));
  CK(vkCreateSemaphore(dev, &sp, NULL, &f->released));
  VkFenceCreateInfo fci = { .sType = VK_STRUCTURE_TYPE_FENCE_CREATE_INFO, .flags = VK_FENCE_CREATE_SIGNALED_BIT };
  CK(vkCreateFence(dev, &fci, NULL, &f->done));
  return 0;
}

// Where the moving parts are at time t (shared by both drawing modes).
static void layout_at(uint32_t W, uint32_t H, double t, uint32_t *bx, double *px, double *py) {
  *bx = (uint32_t)(fmod(t / 2.0, 1.0) * (W - BAR));
  double span_x = W - SPRITE, span_y = H - SPRITE;
  *px = fmod(t * 600, 2 * span_x); *py = fmod(t * 450, 2 * span_y);
  if (*px > span_x) *px = 2 * span_x - *px;
  if (*py > span_y) *py = 2 * span_y - *py;
}

// Buffer mode: the same picture with a fill (background) and row copies (bar, square).
static void record_buffer(struct frame *f, uint32_t W, uint32_t H, double t) {
  VkCommandBuffer cb = f->cb;
  VkDeviceSize pitch = (VkDeviceSize)f->stride * 4;
  uint8_t c[4] = { (uint8_t)(255 * (0.10 + 0.08 * sin(t * 0.7))), (uint8_t)(255 * (0.12 + 0.08 * sin(t * 0.9 + 2))),
                   (uint8_t)(255 * (0.22 + 0.10 * sin(t * 0.5 + 4))), 255 };
  uint32_t word; memcpy(&word, c, 4);
  vkCmdFillBuffer(cb, f->mem_buf, 0, pitch * H, word);
  VkBufferMemoryBarrier bb = { .sType = VK_STRUCTURE_TYPE_BUFFER_MEMORY_BARRIER, .srcAccessMask = VK_ACCESS_TRANSFER_WRITE_BIT,
    .dstAccessMask = VK_ACCESS_TRANSFER_WRITE_BIT, .srcQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED, .dstQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED,
    .buffer = f->mem_buf, .size = VK_WHOLE_SIZE };
  vkCmdPipelineBarrier(cb, VK_PIPELINE_STAGE_TRANSFER_BIT, VK_PIPELINE_STAGE_TRANSFER_BIT, 0, 0, NULL, 1, &bb, 0, NULL);
  uint32_t bx; double px, py; layout_at(W, H, t, &bx, &px, &py);
  static VkBufferCopy regs[4096];
  uint32_t n = 0;
  for (uint32_t y = 0; y < H && n < 4096; y++)
    regs[n++] = (VkBufferCopy){ .srcOffset = (VkDeviceSize)SPRITE * SPRITE * 4, .dstOffset = y * pitch + (VkDeviceSize)bx * 4, .size = BAR * 4 };
  vkCmdCopyBuffer(cb, art, f->mem_buf, n, regs);
  vkCmdPipelineBarrier(cb, VK_PIPELINE_STAGE_TRANSFER_BIT, VK_PIPELINE_STAGE_TRANSFER_BIT, 0, 0, NULL, 1, &bb, 0, NULL);
  n = 0;
  for (uint32_t y = 0; y < SPRITE; y++)
    regs[n++] = (VkBufferCopy){ .srcOffset = (VkDeviceSize)y * SPRITE * 4, .dstOffset = ((VkDeviceSize)py + y) * pitch + (VkDeviceSize)px * 4, .size = SPRITE * 4 };
  vkCmdCopyBuffer(cb, art, f->mem_buf, n, regs);
  VkBufferMemoryBarrier out = bb; out.dstAccessMask = 0;
  if (have_foreign) { out.srcQueueFamilyIndex = qfam; out.dstQueueFamilyIndex = VK_QUEUE_FAMILY_FOREIGN_EXT; }
  vkCmdPipelineBarrier(cb, VK_PIPELINE_STAGE_TRANSFER_BIT, VK_PIPELINE_STAGE_BOTTOM_OF_PIPE_BIT, 0, 0, NULL, 1, &out, 0, NULL);
}

static void record(struct frame *f, uint32_t W, uint32_t H, double t) {
  VkCommandBuffer cb = f->cb;
  CK(vkResetCommandBuffer(cb, 0));
  VkCommandBufferBeginInfo bi = { .sType = VK_STRUCTURE_TYPE_COMMAND_BUFFER_BEGIN_INFO, .flags = VK_COMMAND_BUFFER_USAGE_ONE_TIME_SUBMIT_BIT };
  CK(vkBeginCommandBuffer(cb, &bi));
  if (!f->img) { record_buffer(f, W, H, t); CK(vkEndCommandBuffer(cb)); return; }
  VkImageSubresourceRange rng = { VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1 };
  // Everything is redrawn, so the old contents may be discarded (UNDEFINED).
  VkImageMemoryBarrier in = { .sType = VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER, .dstAccessMask = VK_ACCESS_TRANSFER_WRITE_BIT,
    .oldLayout = VK_IMAGE_LAYOUT_UNDEFINED, .newLayout = VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,
    .srcQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED, .dstQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED, .image = f->img, .subresourceRange = rng };
  vkCmdPipelineBarrier(cb, VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT, VK_PIPELINE_STAGE_TRANSFER_BIT, 0, 0, NULL, 0, NULL, 1, &in);
  VkClearColorValue bg = { .float32 = { 0.10f + 0.08f * (float)sin(t * 0.7), 0.12f + 0.08f * (float)sin(t * 0.9 + 2), 0.22f + 0.10f * (float)sin(t * 0.5 + 4), 1 } };
  vkCmdClearColorImage(cb, f->img, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, &bg, 1, &rng);
  VkImageMemoryBarrier ww = in; ww.srcAccessMask = VK_ACCESS_TRANSFER_WRITE_BIT; ww.oldLayout = ww.newLayout;
  vkCmdPipelineBarrier(cb, VK_PIPELINE_STAGE_TRANSFER_BIT, VK_PIPELINE_STAGE_TRANSFER_BIT, 0, 0, NULL, 0, NULL, 1, &ww);
  // The bar crosses the screen every 2 s; the square bounces at 600 px/s.
  uint32_t bx; double px, py; layout_at(W, H, t, &bx, &px, &py);
  VkBufferImageCopy regs[64]; uint32_t nr = 0;
  for (uint32_t y = 0; y < H && nr < 63; y += SPRITE) {
    uint32_t h = H - y < SPRITE ? H - y : SPRITE;
    regs[nr++] = (VkBufferImageCopy){ .bufferOffset = (VkDeviceSize)SPRITE * SPRITE * 4, .bufferRowLength = BAR,
      .imageSubresource = {VK_IMAGE_ASPECT_COLOR_BIT, 0, 0, 1}, .imageOffset = {(int32_t)bx, (int32_t)y, 0}, .imageExtent = {BAR, h, 1} };
  }
  vkCmdCopyBufferToImage(cb, art, f->img, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, nr, regs);
  vkCmdPipelineBarrier(cb, VK_PIPELINE_STAGE_TRANSFER_BIT, VK_PIPELINE_STAGE_TRANSFER_BIT, 0, 0, NULL, 0, NULL, 1, &ww);
  VkBufferImageCopy sprite = { .bufferRowLength = SPRITE, .imageSubresource = {VK_IMAGE_ASPECT_COLOR_BIT, 0, 0, 1},
    .imageOffset = {(int32_t)px, (int32_t)py, 0}, .imageExtent = {SPRITE, SPRITE, 1} };
  vkCmdCopyBufferToImage(cb, art, f->img, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, 1, &sprite);
  // Hand the image to Android (the "foreign" queue family) for reading.
  VkImageMemoryBarrier out = ww; out.dstAccessMask = 0; out.newLayout = VK_IMAGE_LAYOUT_GENERAL;
  if (have_foreign) { out.srcQueueFamilyIndex = qfam; out.dstQueueFamilyIndex = VK_QUEUE_FAMILY_FOREIGN_EXT; }
  vkCmdPipelineBarrier(cb, VK_PIPELINE_STAGE_TRANSFER_BIT, VK_PIPELINE_STAGE_BOTTOM_OF_PIPE_BIT, 0, 0, NULL, 0, NULL, 1, &out);
  CK(vkEndCommandBuffer(cb));
}

static int send_done(int s, const struct ohd_msg *m, int fd) {
  struct iovec iov = { .iov_base = (void *)m, .iov_len = sizeof *m };
  char cbuf[CMSG_SPACE(sizeof(int))];
  struct msghdr msg = { .msg_iov = &iov, .msg_iovlen = 1 };
  if (fd >= 0) {
    memset(cbuf, 0, sizeof cbuf); msg.msg_control = cbuf; msg.msg_controllen = sizeof cbuf;
    struct cmsghdr *c = CMSG_FIRSTHDR(&msg);
    c->cmsg_level = SOL_SOCKET; c->cmsg_type = SCM_RIGHTS; c->cmsg_len = CMSG_LEN(sizeof(int));
    memcpy(CMSG_DATA(c), &fd, sizeof(int));
  }
  return sendmsg(s, &msg, MSG_NOSIGNAL) == (ssize_t)sizeof *m ? 0 : -1;
}

static void session(int s, VkCommandPool pool) {
  struct ohd_hello h; int fds[16], nf = 0;
  if (recv_msg(s, &h, sizeof h, fds, &nf) != (int)sizeof h || h.magic != OHD_MAGIC || h.version != OHD_VERSION || h.nbuf < 2 || h.nbuf > MAXBUF) {
    printf("unexpected greeting from Omnihome (an older or newer app?)\n"); return;
  }
  struct frame f[MAXBUF]; memset(f, 0, sizeof f);
  int stride = 0;
  uint32_t n = 0;
  for (; n < h.nbuf; n++) if (import_buffer(s, &f[n], h.width, h.height, &stride) != 0) break;
  if (n == h.nbuf) {
    VkCommandBuffer cbs[MAXBUF];
    VkCommandBufferAllocateInfo cai = { .sType = VK_STRUCTURE_TYPE_COMMAND_BUFFER_ALLOCATE_INFO, .commandPool = pool, .level = VK_COMMAND_BUFFER_LEVEL_PRIMARY, .commandBufferCount = n };
    CK(vkAllocateCommandBuffers(dev, &cai, cbs));
    for (uint32_t i = 0; i < n; i++) f[i].cb = cbs[i];
    printf("connected: %ux%u, %u buffers from Android, row stride %d px, drawing %s.\n", h.width, h.height, n, stride,
           f[0].img ? "into images" : "in buffer mode");
    long frames = 0, window = 0; double t0 = now_s(), last = t0, gpu_wait = 0;
    for (;;) {
      struct ohd_msg m; nf = 0;
      int k = recv_msg(s, &m, sizeof m, fds, &nf);
      if (k != (int)sizeof m || m.type != OHD_REQUEST || m.idx >= n) { for (int i = 0; i < nf; i++) close(fds[i]); break; }
      struct frame *fr = &f[m.idx];
      double w0 = now_s();
      CK(vkWaitForFences(dev, 1, &fr->done, VK_TRUE, UINT64_MAX)); // long done: Android only returns it after
      gpu_wait += now_s() - w0;
      CK(vkResetFences(dev, 1, &fr->done));
      int wait = 0;
      if ((m.flags & OHD_HAS_FENCE) && nf >= 1) {
        VkImportSemaphoreFdInfoKHR isi = { .sType = VK_STRUCTURE_TYPE_IMPORT_SEMAPHORE_FD_INFO_KHR, .semaphore = fr->released,
          .flags = VK_SEMAPHORE_IMPORT_TEMPORARY_BIT, .handleType = VK_EXTERNAL_SEMAPHORE_HANDLE_TYPE_SYNC_FD_BIT, .fd = fds[0] };
        CK(vkImportSemaphoreFdKHR(dev, &isi)); // Vulkan owns the fd now
        wait = 1;
        for (int i = 1; i < nf; i++) close(fds[i]);
      } else for (int i = 0; i < nf; i++) close(fds[i]);
      record(fr, h.width, h.height, now_s());
      VkPipelineStageFlags stage = VK_PIPELINE_STAGE_TRANSFER_BIT;
      VkSubmitInfo si = { .sType = VK_STRUCTURE_TYPE_SUBMIT_INFO, .waitSemaphoreCount = (uint32_t)wait, .pWaitSemaphores = &fr->released,
        .pWaitDstStageMask = &stage, .commandBufferCount = 1, .pCommandBuffers = &fr->cb, .signalSemaphoreCount = 1, .pSignalSemaphores = &fr->finished };
      CK(vkQueueSubmit(queue, 1, &si, fr->done));
      VkSemaphoreGetFdInfoKHR gfi = { .sType = VK_STRUCTURE_TYPE_SEMAPHORE_GET_FD_INFO_KHR, .semaphore = fr->finished, .handleType = VK_EXTERNAL_SEMAPHORE_HANDLE_TYPE_SYNC_FD_BIT };
      int fence = -1; CK(vkGetSemaphoreFdKHR(dev, &gfi, &fence));
      struct ohd_msg d = { OHD_DONE, m.seq, m.idx, fence >= 0 ? OHD_HAS_FENCE : 0, 0 };
      int sent = send_done(s, &d, fence);
      if (fence >= 0) close(fence);
      if (sent != 0) break;
      frames++; window++;
      double now = now_s();
      if (now - last >= 5) {
        printf("%.1f fps, %ld frames, CPU waited %.2f ms per frame for the GPU\n", window / (now - last), frames, gpu_wait * 1000 / window);
        window = 0; gpu_wait = 0; last = now;
      }
    }
    printf("Omnihome closed the display after %ld frames (%.0f s).\n", frames, now_s() - t0);
    vkDeviceWaitIdle(dev);
    vkFreeCommandBuffers(dev, pool, n, cbs);
  }
  vkDeviceWaitIdle(dev);
  for (uint32_t i = 0; i < n; i++) {
    vkDestroyFence(dev, f[i].done, NULL); vkDestroySemaphore(dev, f[i].finished, NULL); vkDestroySemaphore(dev, f[i].released, NULL);
    vkDestroyImage(dev, f[i].img, NULL); vkDestroyBuffer(dev, f[i].mem_buf, NULL); vkFreeMemory(dev, f[i].mem, NULL); // drop Android's buffers: they are its memory
  }
}

int main(void) {
  setvbuf(stdout, NULL, _IONBF, 0);
  signal(SIGPIPE, SIG_IGN);
  init_vulkan();
  make_art();
  VkCommandPoolCreateInfo cpi = { .sType = VK_STRUCTURE_TYPE_COMMAND_POOL_CREATE_INFO, .flags = VK_COMMAND_POOL_CREATE_RESET_COMMAND_BUFFER_BIT, .queueFamilyIndex = qfam };
  VkCommandPool pool; CK(vkCreateCommandPool(dev, &cpi, NULL, &pool));
  const char *rt = getenv("XDG_RUNTIME_DIR");
  struct sockaddr_un sa = { .sun_family = AF_UNIX };
  snprintf(sa.sun_path, sizeof sa.sun_path, "%s/direct-display.sock", rt ? rt : "/run/user/1000");
  int said = 0;
  for (;;) {
    int s = socket(AF_UNIX, SOCK_SEQPACKET | SOCK_CLOEXEC, 0);
    if (connect(s, (struct sockaddr *)&sa, sizeof sa) != 0) {
      close(s);
      if (!said) printf("Waiting for Omnihome: open Settings > Experiments > Direct display. Ctrl-C to quit.\n");
      said = 1;
      usleep(300000);
      continue;
    }
    said = 0;
    session(s, pool);
    close(s);
  }
}
