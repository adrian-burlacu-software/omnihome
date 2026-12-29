// Omnihome feasibility test, part A: can the guest's Vulkan driver render into a dma-buf
// that Android's kernel allocator made, so the result lands in that shared memory?
// Written for Omnihome (MIT). Runs inside the desktop (glibc), loads libvulkan.so.1.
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

#define W 256
#define H 256
#define CK(x) do { VkResult r_ = (x); if (r_ != VK_SUCCESS) { printf("FAIL %s = %d\n", #x, r_); return fail(); } } while (0)
static int fail(void) { printf("RESULT: FAIL\n"); return 1; }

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
  VkBufferImageCopy reg = { .imageSubresource = {VK_IMAGE_ASPECT_COLOR_BIT, 0, 0, 1}, .imageExtent = {W, H, 1} };
  vkCmdCopyBufferToImage(cb, sb, img, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, 1, &reg);
  VkImageMemoryBarrier b2 = b1; b2.srcAccessMask = VK_ACCESS_TRANSFER_WRITE_BIT; b2.dstAccessMask = VK_ACCESS_HOST_READ_BIT | VK_ACCESS_MEMORY_READ_BIT;
  b2.oldLayout = VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL; b2.newLayout = VK_IMAGE_LAYOUT_GENERAL;
  vkCmdPipelineBarrier(cb, VK_PIPELINE_STAGE_TRANSFER_BIT, VK_PIPELINE_STAGE_HOST_BIT | VK_PIPELINE_STAGE_BOTTOM_OF_PIPE_BIT, 0, 0, NULL, 0, NULL, 1, &b2);
  CK(vkEndCommandBuffer(cb));
  VkSubmitInfo si = { .sType = VK_STRUCTURE_TYPE_SUBMIT_INFO, .commandBufferCount = 1, .pCommandBuffers = &cb };
  CK(vkQueueSubmit(queue, 1, &si, VK_NULL_HANDLE));
  CK(vkQueueWaitIdle(queue));
  printf("the GPU wrote the pattern into the image\n");

  // Read the dma-buf through its own mapping, as Android's side would see it.
  uint8_t *m = mmap(NULL, len, PROT_READ, MAP_SHARED, buf, 0);
  if (m == MAP_FAILED) { printf("mmap dma-buf: %m\n"); return fail(); }
  struct dma_buf_sync sy = { .flags = DMA_BUF_SYNC_START | DMA_BUF_SYNC_READ }; ioctl(buf, DMA_BUF_IOCTL_SYNC, &sy);
  long bad = 0, zero = 0; int fx = -1, fy = -1;
  for (int y = 0; y < H; y++) for (int x = 0; x < W; x++) {
    uint8_t *p = m + (y * W + x) * 4;
    if (!p[0] && !p[1] && !p[2] && !p[3]) zero++;
    if (p[0] != (uint8_t)x || p[1] != (uint8_t)y || p[2] != (uint8_t)(x ^ y) || p[3] != 255) { if (fx < 0) { fx = x; fy = y; } bad++; }
  }
  sy.flags = DMA_BUF_SYNC_END | DMA_BUF_SYNC_READ; ioctl(buf, DMA_BUF_IOCTL_SYNC, &sy);
  printf("pixels checked %d, wrong %ld, still zero %ld\n", W * H, bad, zero);
  if (bad) { uint8_t *p = m + (fy * W + fx) * 4; printf("first wrong pixel (%d,%d) = %u %u %u %u\n", fx, fy, p[0], p[1], p[2], p[3]); }
  printf("RESULT: %s\n", bad ? (zero == W * H ? "FAIL (nothing reached the dma-buf)" : "PARTIAL (data arrived in another layout)") : "PASS");
  return bad ? 1 : 0;
}
