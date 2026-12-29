// omnihome-display-test, the desktop half of Omnihome's GPU display test (MIT).
// Settings > Experiments > GPU display test serves one buffer from Android's display allocator
// on $XDG_RUNTIME_DIR/omnihome-display-test.sock; this imports it with the desktop's Vulkan
// driver, draws a test pattern into it and answers one line, which Settings shows with the buffer.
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
#include <sys/socket.h>
#include <sys/un.h>

#define CK(x) do { VkResult r_ = (x); if (r_ != VK_SUCCESS) { printf("FAIL %s = %d\n", #x, r_); return fail(); } } while (0)
static int conn_fd = -1;
static int fail(void) { printf("RESULT: FAIL\n"); if (conn_fd >= 0) { dprintf(conn_fd, "FAILED (see the terminal)\n"); } return 1; }

static PFN_vkGetInstanceProcAddr gipa;
#define IFN(name) PFN_##name name = (PFN_##name)gipa(inst, #name)

static int has_ext(VkExtensionProperties *e, uint32_t n, const char *name) {
  for (uint32_t i = 0; i < n; i++) if (!strcmp(e[i].extensionName, name)) return 1;
  return 0;
}

// AHardwareBuffer_sendHandleToUnixSocket's message: a flattened GraphicBuffer ('GB01', width,
// height, stride, format, layers, usage low, id high, id low, generation, fd count, int count,
// usage high, then the handle's ints) with the handle's fds attached.
static int recv_buffer(int s, int32_t *words, int *nwords, int *fds, int *nfds) {
  char cbuf[CMSG_SPACE(sizeof(int) * 128)];
  struct iovec iov = { .iov_base = words, .iov_len = sizeof(int32_t) * 1024 };
  struct msghdr msg = { .msg_iov = &iov, .msg_iovlen = 1, .msg_control = cbuf, .msg_controllen = sizeof cbuf };
  ssize_t k = recvmsg(s, &msg, MSG_CMSG_CLOEXEC);
  if (k <= 0) return -1;
  *nwords = (int)(k / 4); *nfds = 0;
  for (struct cmsghdr *c = CMSG_FIRSTHDR(&msg); c; c = CMSG_NXTHDR(&msg, c))
    if (c->cmsg_level == SOL_SOCKET && c->cmsg_type == SCM_RIGHTS) {
      int n = (int)((c->cmsg_len - CMSG_LEN(0)) / sizeof(int));
      memcpy(fds + *nfds, CMSG_DATA(c), n * sizeof(int)); *nfds += n;
    }
  return 0;
}

int main(void) {
  setvbuf(stdout, NULL, _IONBF, 0);
  void *lib = dlopen("libvulkan.so.1", RTLD_NOW);
  if (!lib) { printf("dlopen libvulkan.so.1: %s\n", dlerror()); return fail(); }
  gipa = (PFN_vkGetInstanceProcAddr)dlsym(lib, "vkGetInstanceProcAddr");
  VkInstance inst = VK_NULL_HANDLE;
  IFN(vkCreateInstance);
  VkApplicationInfo app = { .sType = VK_STRUCTURE_TYPE_APPLICATION_INFO, .pApplicationName = "omnihome-feas", .apiVersion = VK_API_VERSION_1_1 };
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

  // The buffer from Android.
  const char *rt = getenv("XDG_RUNTIME_DIR");
  char path[256]; snprintf(path, sizeof path, "%s/omnihome-display-test.sock", rt ? rt : "/run/user/1000");
  conn_fd = socket(AF_UNIX, SOCK_STREAM, 0);
  struct sockaddr_un sa = { .sun_family = AF_UNIX }; strncpy(sa.sun_path, path, sizeof sa.sun_path - 1);
  if (connect(conn_fd, (struct sockaddr *)&sa, sizeof sa) != 0) {
    printf("cannot reach Omnihome at %s: %m\nTap Settings > Experiments > GPU display test first.\n", path); conn_fd = -1; return fail();
  }
  int32_t words[1024]; int nw = 0, fds[128], nf = 0;
  if (recv_buffer(conn_fd, words, &nw, fds, &nf) != 0 || nw < 13 || words[0] != 0x47423031 /* 'GB01' */) {
    printf("unexpected message from Android (%d words, magic 0x%x)\n", nw, nw ? words[0] : 0); return fail();
  }
  int W = words[1], H = words[2], stride = words[3], fmt = words[4], nints = words[11];
  unsigned long long usage = (unsigned)words[6] | ((unsigned long long)(unsigned)words[12] << 32);
  printf("Android buffer: %dx%d stride %d px, format %d, usage 0x%llx, %d fds, %d handle ints\n", W, H, stride, fmt, usage, nf, nints);
  printf("handle ints:");
  for (int i = 0; i < nints && 13 + i < nw; i++) printf(" %x", (unsigned)words[13 + i]);
  printf("\n");
  for (int i = 0; i < nf; i++) { off_t sz = lseek(fds[i], 0, SEEK_END); printf("fd %d: %lld bytes\n", i, (long long)sz); }
  if (nf < 1 || fmt != 1 /* RGBA8888 */) { printf("no fd, or not RGBA8888\n"); return fail(); }
  int buf = fds[0];
  size_t len = (size_t)lseek(buf, 0, SEEK_END);
  if ((size_t)stride * 4 * H > len) { printf("the stride does not fit the first fd: a layout this test does not know\n"); return fail(); }

  VkSubresourceLayout plane = { .offset = 0, .size = (VkDeviceSize)stride * 4 * H, .rowPitch = (VkDeviceSize)stride * 4 };
  VkImageDrmFormatModifierExplicitCreateInfoEXT explicit = { .sType = VK_STRUCTURE_TYPE_IMAGE_DRM_FORMAT_MODIFIER_EXPLICIT_CREATE_INFO_EXT,
    .drmFormatModifier = 0 /* DRM_FORMAT_MOD_LINEAR */, .drmFormatModifierPlaneCount = 1, .pPlaneLayouts = &plane };
  VkExternalMemoryImageCreateInfo emi = { .sType = VK_STRUCTURE_TYPE_EXTERNAL_MEMORY_IMAGE_CREATE_INFO,
    .pNext = mod ? &explicit : NULL, .handleTypes = VK_EXTERNAL_MEMORY_HANDLE_TYPE_DMA_BUF_BIT_EXT };
  VkImageCreateInfo ii = { .sType = VK_STRUCTURE_TYPE_IMAGE_CREATE_INFO, .pNext = &emi, .imageType = VK_IMAGE_TYPE_2D,
    .format = VK_FORMAT_R8G8B8A8_UNORM, .extent = {(uint32_t)W, (uint32_t)H, 1}, .mipLevels = 1, .arrayLayers = 1, .samples = VK_SAMPLE_COUNT_1_BIT,
    .tiling = mod ? VK_IMAGE_TILING_DRM_FORMAT_MODIFIER_EXT : VK_IMAGE_TILING_LINEAR,
    .usage = VK_IMAGE_USAGE_TRANSFER_DST_BIT | VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT, .initialLayout = VK_IMAGE_LAYOUT_UNDEFINED };
  printf("importing as %s, row pitch %d\n", mod ? "DRM modifier LINEAR" : "LINEAR tiling", stride * 4);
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
  VkBufferCreateInfo bci = { .sType = VK_STRUCTURE_TYPE_BUFFER_CREATE_INFO, .size = (VkDeviceSize)W * H * 4, .usage = VK_BUFFER_USAGE_TRANSFER_SRC_BIT };
  VkBuffer sb; CK(vkCreateBuffer(dev, &bci, NULL, &sb));
  VkMemoryRequirements br; vkGetBufferMemoryRequirements(dev, sb, &br);
  VkPhysicalDeviceMemoryProperties mp; vkGetPhysicalDeviceMemoryProperties(pd, &mp);
  uint32_t smt = 0; while (smt < mp.memoryTypeCount && !((br.memoryTypeBits & (1u << smt)) && (mp.memoryTypes[smt].propertyFlags & (VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT | VK_MEMORY_PROPERTY_HOST_COHERENT_BIT)) == (VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT | VK_MEMORY_PROPERTY_HOST_COHERENT_BIT))) smt++;
  VkMemoryAllocateInfo sai = { .sType = VK_STRUCTURE_TYPE_MEMORY_ALLOCATE_INFO, .allocationSize = br.size, .memoryTypeIndex = smt };
  VkDeviceMemory sm; CK(vkAllocateMemory(dev, &sai, NULL, &sm)); CK(vkBindBufferMemory(dev, sb, sm, 0));
  uint8_t *sp; CK(vkMapMemory(dev, sm, 0, (VkDeviceSize)W * H * 4, 0, (void **)&sp));
  // Recognisable at a glance: a red-green gradient on blue, white lines every 64 px, a black
  // diagonal. A tiled buffer read as linear shows up as scrambled blocks instead.
  for (int y = 0; y < H; y++) for (int x = 0; x < W; x++) {
    uint8_t *p = sp + ((size_t)y * W + x) * 4;
    int line = (x % 64 == 0) || (y % 64 == 0), diag = (x - y < 3 && y - x < 3);
    p[0] = diag ? 0 : line ? 255 : (uint8_t)(x * 255 / (W - 1)); p[1] = diag ? 0 : line ? 255 : (uint8_t)(y * 255 / (H - 1));
    p[2] = diag ? 0 : line ? 255 : 160; p[3] = 255;
  }

  VkCommandPoolCreateInfo cpi = { .sType = VK_STRUCTURE_TYPE_COMMAND_POOL_CREATE_INFO, .queueFamilyIndex = q };
  VkCommandPool pool; CK(vkCreateCommandPool(dev, &cpi, NULL, &pool));
  VkCommandBufferAllocateInfo cai = { .sType = VK_STRUCTURE_TYPE_COMMAND_BUFFER_ALLOCATE_INFO, .commandPool = pool, .level = VK_COMMAND_BUFFER_LEVEL_PRIMARY, .commandBufferCount = 1 };
  VkCommandBuffer cb; CK(vkAllocateCommandBuffers(dev, &cai, &cb));
  VkCommandBufferBeginInfo cbi = { .sType = VK_STRUCTURE_TYPE_COMMAND_BUFFER_BEGIN_INFO };
  CK(vkBeginCommandBuffer(cb, &cbi));
  VkImageSubresourceRange rng = { VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1 };
  VkImageMemoryBarrier b1 = { .sType = VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER, .dstAccessMask = VK_ACCESS_TRANSFER_WRITE_BIT,
    .oldLayout = VK_IMAGE_LAYOUT_UNDEFINED, .newLayout = VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,
    .srcQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED, .dstQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED, .image = img, .subresourceRange = rng };
  vkCmdPipelineBarrier(cb, VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT, VK_PIPELINE_STAGE_TRANSFER_BIT, 0, 0, NULL, 0, NULL, 1, &b1);
  VkBufferImageCopy reg = { .imageSubresource = {VK_IMAGE_ASPECT_COLOR_BIT, 0, 0, 1}, .imageExtent = {(uint32_t)W, (uint32_t)H, 1} };
  vkCmdCopyBufferToImage(cb, sb, img, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, 1, &reg);
  VkImageMemoryBarrier b2 = b1; b2.srcAccessMask = VK_ACCESS_TRANSFER_WRITE_BIT; b2.dstAccessMask = VK_ACCESS_HOST_READ_BIT | VK_ACCESS_MEMORY_READ_BIT;
  b2.oldLayout = VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL; b2.newLayout = VK_IMAGE_LAYOUT_GENERAL;
  vkCmdPipelineBarrier(cb, VK_PIPELINE_STAGE_TRANSFER_BIT, VK_PIPELINE_STAGE_HOST_BIT | VK_PIPELINE_STAGE_BOTTOM_OF_PIPE_BIT, 0, 0, NULL, 0, NULL, 1, &b2);
  CK(vkEndCommandBuffer(cb));
  VkSubmitInfo si = { .sType = VK_STRUCTURE_TYPE_SUBMIT_INFO, .commandBufferCount = 1, .pCommandBuffers = &cb };
  CK(vkQueueSubmit(queue, 1, &si, VK_NULL_HANDLE));
  CK(vkQueueWaitIdle(queue));
  printf("the GPU wrote the pattern into the image\n");

  // Read it back through the buffer's own mapping where Android allows that (no CPU usage was
  // asked for, so it may not): the picture in Settings is the real check.
  long bad = -1;
  uint8_t *m = mmap(NULL, len, PROT_READ, MAP_SHARED, buf, 0);
  if (m != MAP_FAILED) {
    struct dma_buf_sync sy = { .flags = DMA_BUF_SYNC_START | DMA_BUF_SYNC_READ }; ioctl(buf, DMA_BUF_IOCTL_SYNC, &sy);
    bad = 0;
    for (int y = 0; y < H; y++) for (int x = 0; x < W; x++)
      if (memcmp(m + (size_t)y * stride * 4 + (size_t)x * 4, sp + ((size_t)y * W + x) * 4, 4)) bad++;
    sy.flags = DMA_BUF_SYNC_END | DMA_BUF_SYNC_READ; ioctl(buf, DMA_BUF_IOCTL_SYNC, &sy);
    printf("CPU readback: %ld of %d pixels differ\n", bad, W * H);
  } else printf("CPU readback: not mappable (%m)\n");
  printf("RESULT: DRAWN, check the picture in Omnihome's Settings\n");
  dprintf(conn_fd, "DRAWN by %s, linear row pitch %d, CPU readback %s\n", pp.deviceName, stride * 4,
          bad < 0 ? "not possible" : bad ? "differs" : "matches");
  close(conn_fd);
  return 0;
}
