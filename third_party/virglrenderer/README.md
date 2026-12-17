# GPU render server for Selkie (virglrenderer, Venus)

The guest's Mesa has a Vulkan driver, Venus, that sends every Vulkan call over a socket to be run somewhere
else. This directory builds the other end for Android: [virglrenderer](https://gitlab.freedesktop.org/virgl/virglrenderer)'s
`virgl_test_server` (the "vtest" socket) and `virgl_render_server` (the process that calls the device's
Vulkan driver). The app starts them (`gpu/VenusServer`); see "GPU" in [`docs/architecture.md`](../../docs/architecture.md)
for how a session uses them.

**Experimental.** It has run on the Android emulator and not on a phone or tablet; see "What has run" below.

## License: MIT

virglrenderer is MIT-licensed ([`COPYING`](COPYING)), as is libepoxy ([`COPYING.libepoxy`](COPYING.libepoxy)),
which is linked statically because virglrenderer's build asks for it (its OpenGL renderer, which Selkie turns
off with `--no-virgl`). Both binaries are separate programs the app starts; no Selkie code is linked with them.

## What is built

`build.sh <outdir> <arm64-v8a|x86_64>` (NDK r27c, API 29; needs meson, ninja, pkg-config, git, curl):

| Output | Is |
|--------|----|
| `libvirgl_test_server.so` | `virgl_test_server`: listens on the socket the guest's Mesa connects to |
| `libvirgl_render_server.so` | `virgl_render_server`: started by the former (path in `RENDER_SERVER_EXEC_PATH`), one worker process per guest Vulkan client |

Named `lib*.so` so Android unpacks them into the app's native library directory, the one place an app may
execute files from; they are executables. Built with `-Dvenus=true -Dvulkan-dload=true` (Android's own
`libvulkan.so`, loaded at run time) and everything else static.

## Provenance (pinned in `source.env`)

| Input | Source | Pin |
|-------|--------|-----|
| virglrenderer 1.3.0 | the release tarball, from freedesktop.org's GitLab, or the copy Ubuntu's archive keeps (`virglrenderer_1.3.0.orig.tar.bz2`) | sha256 over the unpacked files (`tree_digest` in `build.sh`), so every mirror is held to the same content |
| libepoxy 1.5.10 | `https://github.com/anholt/libepoxy` | commit `c84bc9459357a40e46e2fec0408d04fbdde2c973` |
| Selkie patches | [`patches/`](patches) | this repository |

## Patches

| Patch | Why |
|-------|-----|
| `0001` | Builds with the NDK outside an Android source tree (`<android/log.h>` and the system-property calls the NDK has; links `liblog`), and the render server's log also goes to stderr, which is where Selkie collects it. |
| `0002` | Destroying a device locked a mutex it had just destroyed. glibc lets that pass; Android's libc aborts the process ("pthread_mutex_lock called on a destroyed mutex"), so every guest program that destroyed a `VkDevice` took its render process down. A bug upstream too. |
| `0003` | Memory the guest maps. Venus gives the guest a file descriptor for each host-visible `VkDeviceMemory` and the guest maps it; on Linux the descriptor comes from `VK_KHR_external_memory_fd` (a dma-buf or an opaque fd the driver exports). Android's drivers do not have that extension. They have `VK_ANDROID_external_memory_android_hardware_buffer`, so the patch allocates a `BLOB` AHardwareBuffer of the size asked, imports it as the memory, and exports the buffer's own dma-buf (taken from the handle AHardwareBuffer sends over a socket, the one public way to it). Used only when the driver says it imports AHardwareBuffers as buffer memory. The import uses the memory type the driver names for the buffer, which need not be the one the client asked for: Mali has one type for AHardwareBuffers and does not call it host-visible, and the client maps the buffer's fd, never through Vulkan. |
| `0004` | An experiment, off unless turned on. On the Tab S11 the guest's mapping of such a buffer is CPU-cached and nothing syncs it with the GPU: a GPU write to memory the CPU has touched is seen only in part. With a `1` in the file `SELKIE_VENUS_SYNC_FILE` names (the guest's `/run/selkie-gpu/cache-sync`), the renderer cleans and invalidates the cache lines of every exported buffer before each submit and after each successful wait. Patch `0003` has the other knob for the same problem: a number in `SELKIE_AHB_USAGE_FILE` (`/run/selkie-gpu/ahb-usage`) replaces the buffers' usage flags, since some allocators map a buffer uncached when it is not asked for CPU reads. Whichever works becomes the default and the knobs go. |

## What has run

- `tests/vkmem.c` is a small Vulkan program for the guest: it maps host-visible memory, round-trips a pattern
  buffer to image to buffer on the GPU, and reads back a clear. `--no-map` does only GPU work that needs no
  mapped memory.
- Against stock virglrenderer on a Linux PC (the same guest, Mesa 25 Venus): all of it passes, and gamescope with
  a Vulkan client presents through Selkie's compositor (see the architecture notes).
- On the Android emulator (API 34, x86_64, SELinux enforcing), with the server started by the app and the guest
  run under the app's proot as the app's user: the guest's `vulkaninfo` lists
  `Virtio-GPU Venus (SwiftShader ...)`, and `vkmem --no-map` passes, so the server, its worker processes and
  the command stream work inside an app's sandbox. The emulator's Vulkan driver does not import AHardwareBuffers
  as buffer memory, so patch 0003's path cannot run there.
- On a Galaxy Tab S11 (Mali-G925, Android 16), from a guest under Selkie: the device is listed as
  `Virtio-GPU Venus (Mali-G925-Immortalis MC12)` and created. Mapping memory failed in the first build that
  ran there, because Mali imports an AHardwareBuffer only as its memory type 1 and the guest asks for type 0;
  the patch now imports under the driver's type. Whether a map then works on that tablet is recorded in
  `docs/architecture.md` once someone has seen it.

## Not there

- Mapped memory on drivers that neither export fds nor import AHardwareBuffers as buffers: nothing a real
  program does works there (every staging buffer is mapped memory).
- Presenting without a copy. A Venus client cannot give its images to a Wayland compositor here, so it presents
  through X11 with `MESA_VK_WSI_DEBUG=sw` (pixels read back and copied); that costs a readback per frame.
- OpenGL: virglrenderer's GL renderer is off. The guest's GL can go through Zink on Venus, or stays on llvmpipe.
