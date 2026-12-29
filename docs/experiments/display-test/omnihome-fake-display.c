// omnihome-fake-display: stands in for the Omnihome app's side of direct display ("OHD1"), so the
// compositor backend can be tried inside the desktop with no new APK. It allocates the ring from
// the Linux dma-heap instead of Android, sends it the way AHardwareBuffer_sendHandleToUnixSocket
// does ('GB01'), lends buffers, waits for each frame's fence, and saves frame N as a PPM.
//
//   omnihome-fake-display SOCKET WIDTH HEIGHT [FRAMES [OUT.ppm]]
#define _GNU_SOURCE
#include <errno.h>
#include <fcntl.h>
#include <linux/dma-heap.h>
#include <poll.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/ioctl.h>
#include <sys/mman.h>
#include <sys/socket.h>
#include <sys/un.h>
#include <time.h>
#include <unistd.h>

struct ohd_hello { uint32_t magic, version, width, height, nbuf, reserved; };
struct ohd_msg { uint32_t type, seq, idx, flags; int64_t t_ns; };
enum { OHD_REQUEST = 1, OHD_DONE = 2, NBUF = 4, IN_FLIGHT = 2 };

static int send_fd(int s, const void *data, size_t len, int fd) {
  struct iovec iov = { .iov_base = (void *)data, .iov_len = len };
  char cbuf[CMSG_SPACE(sizeof(int))] = {0};
  struct msghdr m = { .msg_iov = &iov, .msg_iovlen = 1 };
  if (fd >= 0) {
    m.msg_control = cbuf; m.msg_controllen = sizeof cbuf;
    struct cmsghdr *c = CMSG_FIRSTHDR(&m);
    c->cmsg_level = SOL_SOCKET; c->cmsg_type = SCM_RIGHTS; c->cmsg_len = CMSG_LEN(sizeof(int));
    memcpy(CMSG_DATA(c), &fd, sizeof(int));
  }
  return sendmsg(s, &m, MSG_NOSIGNAL) == (ssize_t)len ? 0 : -1;
}

static double now_ms(void) {
  struct timespec t; clock_gettime(CLOCK_MONOTONIC, &t);
  return t.tv_sec * 1e3 + t.tv_nsec / 1e6;
}

int main(int argc, char **argv) {
  if (argc < 4) { fprintf(stderr, "usage: %s SOCKET WIDTH HEIGHT [FRAMES [OUT.ppm]]\n", argv[0]); return 2; }
  const char *path = argv[1];
  uint32_t W = atoi(argv[2]), H = atoi(argv[3]);
  int frames = argc > 4 ? atoi(argv[4]) : 600;
  const char *out = argc > 5 ? argv[5] : NULL;
  uint32_t stride = (W + 63) & ~63u; // what Omnihome pads to
  size_t bytes = (size_t)stride * 4 * H;

  int heap = open("/dev/dma_heap/system", O_RDONLY | O_CLOEXEC);
  if (heap < 0) { perror("dma heap"); return 1; }
  int fd[NBUF];
  for (int i = 0; i < NBUF; i++) {
    struct dma_heap_allocation_data a = { .len = (bytes + 4095) & ~4095ul, .fd_flags = O_RDWR | O_CLOEXEC };
    if (ioctl(heap, DMA_HEAP_IOCTL_ALLOC, &a) < 0) { perror("dma heap alloc"); return 1; }
    fd[i] = a.fd;
  }

  int l = socket(AF_UNIX, SOCK_SEQPACKET | SOCK_CLOEXEC, 0);
  struct sockaddr_un addr = { .sun_family = AF_UNIX };
  snprintf(addr.sun_path, sizeof addr.sun_path, "%s", path);
  unlink(path);
  if (bind(l, (struct sockaddr *)&addr, sizeof addr) || listen(l, 1)) { perror("listen"); return 1; }
  printf("fake display %ux%u (rows of %u px) at %s: start the compositor with AQ_ANDROID_DISPLAY=%s\n", W, H, stride, path, path);
  fflush(stdout);
  int s = accept4(l, NULL, NULL, SOCK_CLOEXEC);
  if (s < 0) { perror("accept"); return 1; }

  struct ohd_hello h = { 0x4f484431u, 1, W, H, NBUF, 0 };
  if (send_fd(s, &h, sizeof h, -1)) { perror("hello"); return 1; }
  for (int i = 0; i < NBUF; i++) {
    int32_t gb[13] = { 0x47423031, (int32_t)stride, (int32_t)H, (int32_t)stride, 1 /* RGBA8888 */, 1, 0xb02, 0, i, 0, 1, 0, 0 };
    if (send_fd(s, gb, sizeof gb, fd[i])) { perror("buffer"); return 1; }
  }
  printf("connected\n"); fflush(stdout);

  int lent[NBUF] = {0}, nlent = 0, done = 0, fenced = 0; uint32_t seq = 0;
  double start = now_ms(), last = start;
  int next = 0;
  while (done < frames) {
    while (nlent < IN_FLIGHT) {
      while (lent[next]) next = (next + 1) % NBUF;
      struct ohd_msg m = { OHD_REQUEST, ++seq, (uint32_t)next, 0, 0 };
      if (send_fd(s, &m, sizeof m, -1)) { printf("compositor went away\n"); return 1; }
      lent[next] = 1; nlent++; next = (next + 1) % NBUF;
    }
    struct pollfd p = { .fd = s, .events = POLLIN };
    int pr = poll(&p, 1, 10000);
    if (pr == 0) { printf("no frame for 10 s (%d so far): the compositor draws only on damage, move something\n", done); continue; }
    struct ohd_msg m; char cbuf[CMSG_SPACE(sizeof(int) * 4)];
    struct iovec iov = { .iov_base = &m, .iov_len = sizeof m };
    struct msghdr mh = { .msg_iov = &iov, .msg_iovlen = 1, .msg_control = cbuf, .msg_controllen = sizeof cbuf };
    ssize_t n = recvmsg(s, &mh, MSG_CMSG_CLOEXEC);
    if (n <= 0) { printf("compositor went away after %d frames\n", done); return 1; }
    int fence = -1;
    for (struct cmsghdr *c = CMSG_FIRSTHDR(&mh); c; c = CMSG_NXTHDR(&mh, c))
      if (c->cmsg_type == SCM_RIGHTS) memcpy(&fence, CMSG_DATA(c), sizeof(int));
    if (n != sizeof m || m.type != OHD_DONE || m.idx >= NBUF || !lent[m.idx]) { printf("bad message\n"); return 1; }
    if (fence >= 0) { struct pollfd fp = { .fd = fence, .events = POLLIN }; poll(&fp, 1, 1000); close(fence); fenced++; }
    lent[m.idx] = 0; nlent--; done++;
    if (out && done == frames) {
      uint8_t *px = mmap(NULL, bytes, PROT_READ, MAP_SHARED, fd[m.idx], 0);
      FILE *f = fopen(out, "wb");
      if (px != MAP_FAILED && f) {
        fprintf(f, "P6\n%u %u\n255\n", W, H);
        for (uint32_t y = 0; y < H; y++)
          for (uint32_t x = 0; x < W; x++) fwrite(px + ((size_t)y * stride + x) * 4, 1, 3, f);
        fclose(f);
        printf("saved frame %d to %s\n", done, out);
      }
    }
    double t = now_ms();
    if (t - last >= 2000) { printf("%.1f fps, %d frames, %d with a GPU fence\n", (done) * 1000.0 / (t - start), done, fenced); fflush(stdout); last = t; }
  }
  printf("%d frames in %.1f s, %d with a GPU fence\n", done, (now_ms() - start) / 1000, fenced);
  return 0;
}
