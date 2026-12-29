// Omnihome feasibility test, part C: can the desktop's Vulkan driver hand Android a "the GPU
// is done" fence (a sync_file), and take one back? Android's BufferQueue wants one with every
// frame (the acquire fence) and gives one back with every buffer (the release fence).
// Written for Omnihome (MIT). Runs inside the desktop (glibc), loads libvulkan.so.1.
//
// It times a long GPU job on a buffer from Android's dma-buf heap and checks four ways out:
//  1. a Vulkan semaphore exported as a sync_file
//  2. a Vulkan fence exported as a sync_file
//  3. the dma-buf's own implicit fence (DMA_BUF_IOCTL_EXPORT_SYNC_FILE): does the kernel know
//     the GPU is still writing the buffer?
//  4. the way back: a sync_file imported into a semaphore that a second job waits on
#define VK_NO_PROTOTYPES
#include <vulkan/vulkan.h>
#include <dlfcn.h>
#include <fcntl.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <unistd.h>
#include <dirent.h>
#include <sys/ioctl.h>
#include <sys/mman.h>
#include <linux/dma-heap.h>
#include <linux/dma-buf.h>
#include <linux/sync_file.h>
#include <poll.h>
#include <time.h>

#define W 2048
#define H 2048
#define REPEAT 40
#define CK(x) do { VkResult r_ = (x); if (r_ != VK_SUCCESS) { printf("FAIL %s = %d\n", #x, r_); return fail(); } } while (0)
static int fail(void) { printf("RESULT: FAIL\n"); return 1; }
static double now_ms(void) { struct timespec t; clock_gettime(CLOCK_MONOTONIC, &t); return t.tv_sec * 1e3 + t.tv_nsec / 1e6; }
// A sync_file's state: 1 signalled, 0 pending, <0 error; also its timeline name and fence count.
static int sync_state(int fd, char *name, size_t nlen, int *nfences) {
  struct sync_file_info info; memset(&info, 0, sizeof info);
  if (ioctl(fd, SYNC_IOC_FILE_INFO, &info) != 0) return -1;
  snprintf(name, nlen, "%s", info.name); *nfences = (int)info.num_fences;
  return info.status;
}
// Reports one sync_file: its state right now, then how long until it signals.
static void report_sync(const char *what, int fd, double t0) {
  if (fd < 0) { printf("%s: no fd (%d): the driver says it already signalled\n", what, fd); return; }
  char name[64]; int nf = 0; int st = sync_state(fd, name, sizeof name, &nf);
  printf("%s: sync_file fd %d, %s, timeline \"%s\", %d fence(s)\n", what, fd,
         st == 1 ? "already signalled" : st == 0 ? "pending" : "not a sync_file (SYNC_IOC_FILE_INFO failed)", name, nf);
  struct pollfd p = { .fd = fd, .events = POLLIN };
  int r = poll(&p, 1, 5000);
  printf("%s: %s %.1f ms after submit\n", what, r == 1 ? "signalled" : r == 0 ? "STILL PENDING after 5 s at" : "poll failed at", now_ms() - t0);
}

static PFN_vkGetInstanceProcAddr gipa;
#define IFN(name) PFN_##name name = (PFN_##name)gipa(inst, #name)

static int has_ext(VkExtensionProperties *e, uint32_t n, const char *name) {
  for (uint32_t i = 0; i < n; i++) if (!strcmp(e[i].extensionName, name)) return 1;
  return 0;
}

static int heap_alloc(size_t len, const char **used) {
  static const char *heaps[] = {"/dev/dma_heap/system", "/dev/dma_heap/system-uncached", NULL};
  DIR *d = opendir("/dev/dma_heap");
  if (d) { struct dirent *e; printf("dma heaps:"); while ((e = readdir(d))) if (e->d_name[0] != '.') printf(" %s", e->d_name); printf("\n"); closedir(d); }
  else printf("dma heaps: /dev/dma_heap not readable\n");
  for (int i = 0; heaps[i]; i++) {
    int h = open(heaps[i], O_RDONLY | O_CLOEXEC);
    if (h < 0) { printf("open %s: %m\n", heaps[i]); continue; }
    struct dma_heap_allocation_data a = { .len = len, .fd_flags = O_RDWR | O_CLOEXEC };
    int r = ioctl(h, DMA_HEAP_IOCTL_ALLOC, &a);
    close(h);
    if (r < 0) { printf("alloc from %s: %m\n", heaps[i]); continue; }
    *used = heaps[i];
    return (int)a.fd;
  }
  return -1;
}

int main(void) {
  setvbuf(stdout, NULL, _IONBF, 0);
  void *lib = dlopen("libvulkan.so.1", RTLD_NOW);
  if (!lib) { printf("dlopen libvulkan.so.1: %s\n", dlerror()); return fail(); }
  gipa = (PFN_vkGetInstanceProcAddr)dlsym(lib, "vkGetInstanceProcAddr");
  VkInstance inst = VK_NULL_HANDLE;
  IFN(vkCreateInstance);
  VkApplicationInfo app = { .sType = VK_STRUCTURE_TYPE_APPLICATION_INFO, .pApplicationName = "omnihome-fence-test", .apiVersion = VK_API_VERSION_1_1 };
  VkInstanceCreateInfo ici = { .sType = VK_STRUCTURE_TYPE_INSTANCE_CREATE_INFO, .pApplicationInfo = &app };
  CK(vkCreateInstance(&ici, NULL, &inst));
  IFN(vkEnumeratePhysicalDevices); IFN(vkGetPhysicalDeviceProperties); IFN(vkEnumerateDeviceExtensionProperties);
  IFN(vkGetPhysicalDeviceQueueFamilyProperties); IFN(vkCreateDevice); IFN(vkGetDeviceProcAddr);
  IFN(vkGetPhysicalDeviceMemoryProperties);
  uint32_t n = 4; VkPhysicalDevice pds[4];
  CK(vkEnumeratePhysicalDevices(inst, &n, pds));
  if (!n) { printf("no Vulkan device\n"); return fail(); }
  VkPhysicalDevice pd = pds[0];
  VkPhysicalDeviceProperties pp; vkGetPhysicalDeviceProperties(pd, &pp);
  printf("device: %s (vendor 0x%x, driver version 0x%x)\n", pp.deviceName, pp.vendorID, pp.driverVersion);
  uint32_t ne = 0; vkEnumerateDeviceExtensionProperties(pd, NULL, &ne, NULL);
  VkExtensionProperties *ex = calloc(ne, sizeof *ex); vkEnumerateDeviceExtensionProperties(pd, NULL, &ne, ex);
  const char *want[] = {"VK_KHR_external_memory_fd", "VK_EXT_external_memory_dma_buf", "VK_EXT_image_drm_format_modifier",
                        "VK_EXT_queue_family_foreign", "VK_KHR_external_semaphore_fd", "VK_KHR_external_fence_fd", NULL};
  const char *on[8]; uint32_t non = 0;
  for (int i = 0; want[i]; i++) { int h = has_ext(ex, ne, want[i]); printf("ext %-36s %s\n", want[i], h ? "yes" : "no"); if (h) on[non++] = want[i]; }
  if (!has_ext(ex, ne, "VK_KHR_external_memory_fd") || !has_ext(ex, ne, "VK_EXT_external_memory_dma_buf")) {
    printf("the driver cannot import dma-bufs at all\n"); return fail();
  }
  int mod = has_ext(ex, ne, "VK_EXT_image_drm_format_modifier");

  uint32_t nq = 8; VkQueueFamilyProperties qf[8]; vkGetPhysicalDeviceQueueFamilyProperties(pd, &nq, qf);
  uint32_t q = 0; while (q < nq && !(qf[q].queueFlags & VK_QUEUE_GRAPHICS_BIT)) q++;
  float prio = 1;
  VkDeviceQueueCreateInfo qci = { .sType = VK_STRUCTURE_TYPE_DEVICE_QUEUE_CREATE_INFO, .queueFamilyIndex = q, .queueCount = 1, .pQueuePriorities = &prio };
  VkDeviceCreateInfo dci = { .sType = VK_STRUCTURE_TYPE_DEVICE_CREATE_INFO, .queueCreateInfoCount = 1, .pQueueCreateInfos = &qci, .enabledExtensionCount = non, .ppEnabledExtensionNames = on };
  VkDevice dev; CK(vkCreateDevice(pd, &dci, NULL, &dev));
#define DFN(name) PFN_##name name = (PFN_##name)vkGetDeviceProcAddr(dev, #name)
  DFN(vkGetDeviceQueue); DFN(vkCreateImage); DFN(vkGetImageMemoryRequirements); DFN(vkAllocateMemory); DFN(vkBindImageMemory);
  DFN(vkGetMemoryFdPropertiesKHR); DFN(vkCreateBuffer); DFN(vkGetBufferMemoryRequirements); DFN(vkBindBufferMemory);
  DFN(vkMapMemory); DFN(vkCreateCommandPool); DFN(vkAllocateCommandBuffers); DFN(vkBeginCommandBuffer); DFN(vkEndCommandBuffer);
  DFN(vkCmdPipelineBarrier); DFN(vkCmdCopyBufferToImage); DFN(vkCmdClearColorImage); DFN(vkQueueSubmit); DFN(vkQueueWaitIdle);
  VkQueue queue; vkGetDeviceQueue(dev, q, 0, &queue);

  size_t len = (size_t)W * H * 4;
  const char *heap = NULL;
  int buf = heap_alloc(len, &heap);
  if (buf < 0) { printf("no dma-buf from Android's heaps\n"); return fail(); }
  printf("dma-buf %d from %s, %zu bytes\n", buf, heap, len);

  VkSubresourceLayout plane = { .offset = 0, .size = len, .rowPitch = W * 4 };
  VkImageDrmFormatModifierExplicitCreateInfoEXT explicit = { .sType = VK_STRUCTURE_TYPE_IMAGE_DRM_FORMAT_MODIFIER_EXPLICIT_CREATE_INFO_EXT,
    .drmFormatModifier = 0 /* DRM_FORMAT_MOD_LINEAR */, .drmFormatModifierPlaneCount = 1, .pPlaneLayouts = &plane };
  VkExternalMemoryImageCreateInfo emi = { .sType = VK_STRUCTURE_TYPE_EXTERNAL_MEMORY_IMAGE_CREATE_INFO,
    .pNext = mod ? &explicit : NULL, .handleTypes = VK_EXTERNAL_MEMORY_HANDLE_TYPE_DMA_BUF_BIT_EXT };
  VkImageCreateInfo ii = { .sType = VK_STRUCTURE_TYPE_IMAGE_CREATE_INFO, .pNext = &emi, .imageType = VK_IMAGE_TYPE_2D,
    .format = VK_FORMAT_R8G8B8A8_UNORM, .extent = {W, H, 1}, .mipLevels = 1, .arrayLayers = 1, .samples = VK_SAMPLE_COUNT_1_BIT,
    .tiling = mod ? VK_IMAGE_TILING_DRM_FORMAT_MODIFIER_EXT : VK_IMAGE_TILING_LINEAR,
    .usage = VK_IMAGE_USAGE_TRANSFER_DST_BIT | VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT, .initialLayout = VK_IMAGE_LAYOUT_UNDEFINED };
  printf("image tiling: %s\n", mod ? "DRM modifier LINEAR, row pitch 1024" : "LINEAR");
  VkImage img; CK(vkCreateImage(dev, &ii, NULL, &img));

  VkMemoryFdPropertiesKHR fdp = { .sType = VK_STRUCTURE_TYPE_MEMORY_FD_PROPERTIES_KHR };
  CK(vkGetMemoryFdPropertiesKHR(dev, VK_EXTERNAL_MEMORY_HANDLE_TYPE_DMA_BUF_BIT_EXT, buf, &fdp));
  VkMemoryRequirements mr; vkGetImageMemoryRequirements(dev, img, &mr);
  printf("memory types: dma-buf 0x%x, image 0x%x, image needs %llu bytes\n", fdp.memoryTypeBits, mr.memoryTypeBits, (unsigned long long)mr.size);
  uint32_t bits = fdp.memoryTypeBits & mr.memoryTypeBits, mt = 0;
  if (!bits) { printf("no memory type fits both the dma-buf and the image\n"); return fail(); }
  while (!(bits & (1u << mt))) mt++;
  VkImportMemoryFdInfoKHR imp = { .sType = VK_STRUCTURE_TYPE_IMPORT_MEMORY_FD_INFO_KHR, .handleType = VK_EXTERNAL_MEMORY_HANDLE_TYPE_DMA_BUF_BIT_EXT, .fd = dup(buf) };
  VkMemoryDedicatedAllocateInfo ded = { .sType = VK_STRUCTURE_TYPE_MEMORY_DEDICATED_ALLOCATE_INFO, .pNext = &imp, .image = img };
  VkMemoryAllocateInfo mai = { .sType = VK_STRUCTURE_TYPE_MEMORY_ALLOCATE_INFO, .pNext = &ded, .allocationSize = mr.size > len ? mr.size : len, .memoryTypeIndex = mt };
  if (mr.size > len) printf("note: the image wants more memory than the dma-buf has\n");
  VkDeviceMemory mem; CK(vkAllocateMemory(dev, &mai, NULL, &mem));
  CK(vkBindImageMemory(dev, img, mem, 0));
  printf("imported the dma-buf as a Vulkan image\n");

  // A pattern the CPU can check, through a staging buffer.
  VkBufferCreateInfo bci = { .sType = VK_STRUCTURE_TYPE_BUFFER_CREATE_INFO, .size = len, .usage = VK_BUFFER_USAGE_TRANSFER_SRC_BIT };
  VkBuffer sb; CK(vkCreateBuffer(dev, &bci, NULL, &sb));
  VkMemoryRequirements br; vkGetBufferMemoryRequirements(dev, sb, &br);
  VkPhysicalDeviceMemoryProperties mp; vkGetPhysicalDeviceMemoryProperties(pd, &mp);
  uint32_t smt = 0; while (smt < mp.memoryTypeCount && !((br.memoryTypeBits & (1u << smt)) && (mp.memoryTypes[smt].propertyFlags & (VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT | VK_MEMORY_PROPERTY_HOST_COHERENT_BIT)) == (VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT | VK_MEMORY_PROPERTY_HOST_COHERENT_BIT))) smt++;
  VkMemoryAllocateInfo sai = { .sType = VK_STRUCTURE_TYPE_MEMORY_ALLOCATE_INFO, .allocationSize = br.size, .memoryTypeIndex = smt };
  VkDeviceMemory sm; CK(vkAllocateMemory(dev, &sai, NULL, &sm)); CK(vkBindBufferMemory(dev, sb, sm, 0));
  uint8_t *sp; CK(vkMapMemory(dev, sm, 0, len, 0, (void **)&sp));
  for (int y = 0; y < H; y++) for (int x = 0; x < W; x++) { uint8_t *p = sp + (y * W + x) * 4; p[0] = x; p[1] = y; p[2] = x ^ y; p[3] = 255; }

  // The extra entry points; fence export needs Vulkan 1.1's external semaphore/fence queries.
  IFN(vkGetPhysicalDeviceExternalSemaphoreProperties); IFN(vkGetPhysicalDeviceExternalFenceProperties);
  VkPhysicalDeviceExternalSemaphoreInfo esi = { .sType = VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_EXTERNAL_SEMAPHORE_INFO, .handleType = VK_EXTERNAL_SEMAPHORE_HANDLE_TYPE_SYNC_FD_BIT };
  VkExternalSemaphoreProperties esp = { .sType = VK_STRUCTURE_TYPE_EXTERNAL_SEMAPHORE_PROPERTIES };
  vkGetPhysicalDeviceExternalSemaphoreProperties(pd, &esi, &esp);
  VkPhysicalDeviceExternalFenceInfo efi = { .sType = VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_EXTERNAL_FENCE_INFO, .handleType = VK_EXTERNAL_FENCE_HANDLE_TYPE_SYNC_FD_BIT };
  VkExternalFenceProperties efp = { .sType = VK_STRUCTURE_TYPE_EXTERNAL_FENCE_PROPERTIES };
  vkGetPhysicalDeviceExternalFenceProperties(pd, &efi, &efp);
  int sem_ok = !!(esp.externalSemaphoreFeatures & VK_EXTERNAL_SEMAPHORE_FEATURE_EXPORTABLE_BIT), sem_in = !!(esp.externalSemaphoreFeatures & VK_EXTERNAL_SEMAPHORE_FEATURE_IMPORTABLE_BIT);
  int fence_ok = !!(efp.externalFenceFeatures & VK_EXTERNAL_FENCE_FEATURE_EXPORTABLE_BIT);
  printf("sync_file support: semaphore export %s, import %s; fence export %s\n", sem_ok ? "yes" : "no", sem_in ? "yes" : "no", fence_ok ? "yes" : "no");
  DFN(vkCreateSemaphore); DFN(vkGetSemaphoreFdKHR); DFN(vkImportSemaphoreFdKHR); DFN(vkCreateFence); DFN(vkGetFenceFdKHR);
  DFN(vkWaitForFences); DFN(vkResetFences); DFN(vkDeviceWaitIdle);

  // One long job: the pattern copied into the dma-buf image REPEAT times (REPEAT x 16 MB).
  VkCommandPoolCreateInfo cpi = { .sType = VK_STRUCTURE_TYPE_COMMAND_POOL_CREATE_INFO, .queueFamilyIndex = q };
  VkCommandPool pool; CK(vkCreateCommandPool(dev, &cpi, NULL, &pool));
  VkCommandBufferAllocateInfo cai = { .sType = VK_STRUCTURE_TYPE_COMMAND_BUFFER_ALLOCATE_INFO, .commandPool = pool, .level = VK_COMMAND_BUFFER_LEVEL_PRIMARY, .commandBufferCount = 2 };
  VkCommandBuffer cbs[2]; CK(vkAllocateCommandBuffers(dev, &cai, cbs));
  VkCommandBuffer cb = cbs[0], cb2 = cbs[1];
  VkCommandBufferBeginInfo cbi = { .sType = VK_STRUCTURE_TYPE_COMMAND_BUFFER_BEGIN_INFO };
  CK(vkBeginCommandBuffer(cb, &cbi));
  VkImageSubresourceRange rng = { VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1 };
  VkImageMemoryBarrier b1 = { .sType = VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER, .dstAccessMask = VK_ACCESS_TRANSFER_WRITE_BIT,
    .oldLayout = VK_IMAGE_LAYOUT_UNDEFINED, .newLayout = VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,
    .srcQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED, .dstQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED, .image = img, .subresourceRange = rng };
  vkCmdPipelineBarrier(cb, VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT, VK_PIPELINE_STAGE_TRANSFER_BIT, 0, 0, NULL, 0, NULL, 1, &b1);
  VkBufferImageCopy reg = { .imageSubresource = {VK_IMAGE_ASPECT_COLOR_BIT, 0, 0, 1}, .imageExtent = {W, H, 1} };
  VkImageMemoryBarrier bb = b1; bb.srcAccessMask = VK_ACCESS_TRANSFER_WRITE_BIT; bb.oldLayout = bb.newLayout = VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL;
  for (int i = 0; i < REPEAT; i++) {
    vkCmdCopyBufferToImage(cb, sb, img, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, 1, &reg);
    vkCmdPipelineBarrier(cb, VK_PIPELINE_STAGE_TRANSFER_BIT, VK_PIPELINE_STAGE_TRANSFER_BIT, 0, 0, NULL, 0, NULL, 1, &bb);
  }
  VkImageMemoryBarrier b2 = bb; b2.dstAccessMask = VK_ACCESS_MEMORY_READ_BIT; b2.newLayout = VK_IMAGE_LAYOUT_GENERAL;
  vkCmdPipelineBarrier(cb, VK_PIPELINE_STAGE_TRANSFER_BIT, VK_PIPELINE_STAGE_BOTTOM_OF_PIPE_BIT, 0, 0, NULL, 0, NULL, 1, &b2);
  CK(vkEndCommandBuffer(cb));
  // A tiny second job, only there to wait on an imported sync_file (test 4).
  CK(vkBeginCommandBuffer(cb2, &cbi)); CK(vkEndCommandBuffer(cb2));

  // Baseline: how long the job takes, waited for the plain way.
  VkSubmitInfo si = { .sType = VK_STRUCTURE_TYPE_SUBMIT_INFO, .commandBufferCount = 1, .pCommandBuffers = &cb };
  double t0 = now_ms();
  CK(vkQueueSubmit(queue, 1, &si, VK_NULL_HANDLE)); CK(vkQueueWaitIdle(queue));
  printf("baseline: the job (%d x %d MB copies into the dma-buf) takes %.1f ms\n", REPEAT, W * H * 4 >> 20, now_ms() - t0);

  int pass = 1, imp_ok = 0;
  // 1. Semaphore -> sync_file, and 3. the dma-buf's implicit fence, from the same submit.
  if (sem_ok) {
    VkExportSemaphoreCreateInfo exs = { .sType = VK_STRUCTURE_TYPE_EXPORT_SEMAPHORE_CREATE_INFO, .handleTypes = VK_EXTERNAL_SEMAPHORE_HANDLE_TYPE_SYNC_FD_BIT };
    VkSemaphoreCreateInfo sci = { .sType = VK_STRUCTURE_TYPE_SEMAPHORE_CREATE_INFO, .pNext = &exs };
    VkSemaphore sem; CK(vkCreateSemaphore(dev, &sci, NULL, &sem));
    VkSubmitInfo s1 = si; s1.signalSemaphoreCount = 1; s1.pSignalSemaphores = &sem;
    t0 = now_ms();
    CK(vkQueueSubmit(queue, 1, &s1, VK_NULL_HANDLE));
    VkSemaphoreGetFdInfoKHR gfi = { .sType = VK_STRUCTURE_TYPE_SEMAPHORE_GET_FD_INFO_KHR, .semaphore = sem, .handleType = VK_EXTERNAL_SEMAPHORE_HANDLE_TYPE_SYNC_FD_BIT };
    int sfd = -1; VkResult r = vkGetSemaphoreFdKHR(dev, &gfi, &sfd);
    printf("export took %.2f ms after submit (%s)\n", now_ms() - t0, r == VK_SUCCESS ? "ok" : "FAILED");
    // 3: ask the dma-buf itself, while the job runs, which fence a reader must wait for.
    struct dma_buf_export_sync_file ex = { .flags = DMA_BUF_SYNC_READ, .fd = -1 };
    int ir = ioctl(buf, DMA_BUF_IOCTL_EXPORT_SYNC_FILE, &ex);
    if (r != VK_SUCCESS) { pass = 0; } else report_sync("1. semaphore sync_file", sfd, t0);
    if (ir != 0) printf("3. dma-buf implicit fence: export ioctl failed: %m\n");
    else report_sync("3. dma-buf implicit fence", ex.fd, t0);
    CK(vkQueueWaitIdle(queue));
  } else { printf("1. semaphore sync_file: not supported\n"); pass = 0; }

  // 2. Fence -> sync_file.
  if (fence_ok) {
    VkExportFenceCreateInfo exf = { .sType = VK_STRUCTURE_TYPE_EXPORT_FENCE_CREATE_INFO, .handleTypes = VK_EXTERNAL_FENCE_HANDLE_TYPE_SYNC_FD_BIT };
    VkFenceCreateInfo fci = { .sType = VK_STRUCTURE_TYPE_FENCE_CREATE_INFO, .pNext = &exf };
    VkFence fence; CK(vkCreateFence(dev, &fci, NULL, &fence));
    t0 = now_ms();
    CK(vkQueueSubmit(queue, 1, &si, fence));
    VkFenceGetFdInfoKHR gfi = { .sType = VK_STRUCTURE_TYPE_FENCE_GET_FD_INFO_KHR, .fence = fence, .handleType = VK_EXTERNAL_FENCE_HANDLE_TYPE_SYNC_FD_BIT };
    int ffd = -1; VkResult r = vkGetFenceFdKHR(dev, &gfi, &ffd);
    if (r != VK_SUCCESS) { printf("2. fence sync_file: export FAILED (%d)\n", r); }
    else report_sync("2. fence sync_file", ffd, t0);
    CK(vkQueueWaitIdle(queue));
  } else printf("2. fence sync_file: not supported\n");

  // 4. The way back: Android's release fence would arrive as a sync_file; import one (a pending
  // one, from a fresh long job) and make a second job wait on it.
  if (sem_ok && sem_in) {
    VkExportSemaphoreCreateInfo exs = { .sType = VK_STRUCTURE_TYPE_EXPORT_SEMAPHORE_CREATE_INFO, .handleTypes = VK_EXTERNAL_SEMAPHORE_HANDLE_TYPE_SYNC_FD_BIT };
    VkSemaphoreCreateInfo sci = { .sType = VK_STRUCTURE_TYPE_SEMAPHORE_CREATE_INFO, .pNext = &exs };
    VkSemaphore out, in; CK(vkCreateSemaphore(dev, &sci, NULL, &out));
    VkSemaphoreCreateInfo plain = { .sType = VK_STRUCTURE_TYPE_SEMAPHORE_CREATE_INFO };
    CK(vkCreateSemaphore(dev, &plain, NULL, &in));
    VkSubmitInfo s1 = si; s1.signalSemaphoreCount = 1; s1.pSignalSemaphores = &out;
    t0 = now_ms();
    CK(vkQueueSubmit(queue, 1, &s1, VK_NULL_HANDLE));
    VkSemaphoreGetFdInfoKHR gfi = { .sType = VK_STRUCTURE_TYPE_SEMAPHORE_GET_FD_INFO_KHR, .semaphore = out, .handleType = VK_EXTERNAL_SEMAPHORE_HANDLE_TYPE_SYNC_FD_BIT };
    int sfd = -1; CK(vkGetSemaphoreFdKHR(dev, &gfi, &sfd));
    char name[64]; int nf = 0; int st = sfd >= 0 ? sync_state(sfd, name, sizeof name, &nf) : 1;
    VkImportSemaphoreFdInfoKHR isi = { .sType = VK_STRUCTURE_TYPE_IMPORT_SEMAPHORE_FD_INFO_KHR, .semaphore = in,
      .flags = VK_SEMAPHORE_IMPORT_TEMPORARY_BIT, .handleType = VK_EXTERNAL_SEMAPHORE_HANDLE_TYPE_SYNC_FD_BIT, .fd = sfd };
    VkResult r = vkImportSemaphoreFdKHR(dev, &isi);
    if (r != VK_SUCCESS) printf("4. import: FAILED (%d)\n", r);
    else {
      VkFenceCreateInfo fci = { .sType = VK_STRUCTURE_TYPE_FENCE_CREATE_INFO };
      VkFence done; CK(vkCreateFence(dev, &fci, NULL, &done));
      VkPipelineStageFlags ws = VK_PIPELINE_STAGE_ALL_COMMANDS_BIT;
      VkSubmitInfo s2 = { .sType = VK_STRUCTURE_TYPE_SUBMIT_INFO, .waitSemaphoreCount = 1, .pWaitSemaphores = &in, .pWaitDstStageMask = &ws,
        .commandBufferCount = 1, .pCommandBuffers = &cb2 };
      CK(vkQueueSubmit(queue, 1, &s2, done));
      CK(vkWaitForFences(dev, 1, &done, VK_TRUE, 5000000000ull));
      imp_ok = 1;
      printf("4. imported a %s sync_file into a semaphore; the job waiting on it finished %.1f ms after the first submit\n",
             st == 0 ? "pending" : "signalled", now_ms() - t0);
    }
    CK(vkQueueWaitIdle(queue));
  } else printf("4. import: not supported\n");

  printf("RESULT: %s\n", pass && imp_ok ? "PASS (sync_files go both ways)" : "FAIL");
  return pass && imp_ok ? 0 : 1;
}
