#!/usr/bin/env python3
"""A Wayland client with nothing but Python's standard library, for trying Selkie's compositor
where no package can be installed (a watch, a read-only image).

It shows one fullscreen window: a ring at the edge (to see a round screen's fit), a dot wherever a
finger is or was, and a bar that the pointer's scroll axis (a watch's crown) moves. Every event it
gets is printed, one per line. As a container's session:

    droidc session set --renderer wayland --exec '["python3","/path/wl-probe.py"]' --name Probe --form-factors watch

Options: --seconds N stops after N seconds (default: runs until closed).
"""
import mmap
import os
import socket
import struct
import sys
import time


def log(*a):
    print(*a, flush=True)


class Conn:
    def __init__(self):
        path = os.environ.get("WAYLAND_DISPLAY", "wayland-0")
        if not path.startswith("/"):
            path = os.path.join(os.environ["XDG_RUNTIME_DIR"], path)
        self.s = socket.socket(socket.AF_UNIX, socket.SOCK_STREAM)
        self.s.connect(path)
        self.next = 2
        self.buf = b""

    def new(self):
        self.next += 1
        return self.next - 1

    def send(self, obj, op, payload=b"", fds=()):
        msg = struct.pack("<IHH", obj, op, 8 + len(payload)) + payload
        if fds:
            socket.send_fds(self.s, [msg], list(fds))
        else:
            self.s.sendall(msg)

    def events(self, timeout):
        """Yields (object, opcode, payload) for what arrives within `timeout` seconds."""
        self.s.settimeout(timeout)
        try:
            data = self.s.recv(65536)
        except socket.timeout:
            return
        if not data:
            raise SystemExit("the compositor closed the connection")
        self.buf += data
        while len(self.buf) >= 8:
            obj, op, size = struct.unpack_from("<IHH", self.buf)
            if len(self.buf) < size:
                break
            yield obj, op, self.buf[8:size]
            self.buf = self.buf[size:]


def string(s):
    b = s.encode() + b"\0"
    return struct.pack("<I", len(b)) + b + b"\0" * (-len(b) % 4)


def read_string(p, at):
    (n,) = struct.unpack_from("<I", p, at)
    return p[at + 4:at + 4 + n - 1].decode(), at + 4 + n + (-n % 4)


def fixed(v):
    return v / 256.0


class Probe:
    def __init__(self):
        self.c = Conn()
        self.registry = self.c.new()
        self.c.send(1, 1, struct.pack("<I", self.registry))  # wl_display.get_registry
        self.ids = {}
        self.size = (0, 0)
        self.map = None
        self.buffer = None
        self.touches = {}
        self.marks = []
        self.scroll = 0.0
        self.pointer_at = None
        self.dirty = False
        self.configured = False

    def bind(self, name, interface, version):
        obj = self.c.new()
        self.c.send(self.registry, 0, struct.pack("<I", name) + string(interface) + struct.pack("<II", version, obj))
        self.ids[interface] = obj
        return obj

    def start(self):
        deadline = time.time() + 5
        want = {"wl_compositor": 4, "wl_shm": 1, "xdg_wm_base": 1, "wl_seat": 5}
        sync = self.c.new()
        self.c.send(1, 0, struct.pack("<I", sync))  # wl_display.sync
        done = False
        while not done and time.time() < deadline:
            for obj, op, p in self.c.events(1):
                if obj == self.registry and op == 0:
                    (name,) = struct.unpack_from("<I", p)
                    interface, at = read_string(p, 4)
                    (version,) = struct.unpack_from("<I", p, at)
                    if interface in want and interface not in self.ids:
                        self.bind(name, interface, min(version, want[interface]))
                elif obj == sync:
                    done = True
        missing = [i for i in want if i not in self.ids and i != "wl_seat"]
        if missing:
            raise SystemExit("the compositor has no " + ", ".join(missing))
        c = self.c
        self.surface = c.new()
        c.send(self.ids["wl_compositor"], 0, struct.pack("<I", self.surface))
        self.xdg_surface = c.new()
        c.send(self.ids["xdg_wm_base"], 2, struct.pack("<II", self.xdg_surface, self.surface))
        self.toplevel = c.new()
        c.send(self.xdg_surface, 1, struct.pack("<I", self.toplevel))
        c.send(self.toplevel, 2, string("Selkie probe"))  # set_title
        c.send(self.toplevel, 11, struct.pack("<I", 0))  # set_fullscreen, on any output
        self.pointer = self.touch = None
        if "wl_seat" in self.ids:
            self.pointer = c.new()
            c.send(self.ids["wl_seat"], 0, struct.pack("<I", self.pointer))
            self.touch = c.new()
            c.send(self.ids["wl_seat"], 2, struct.pack("<I", self.touch))
        else:
            log("no wl_seat: no input")
        c.send(self.surface, 6)  # commit: ask for the first configure

    def resize(self, w, h):
        if (w, h) == self.size or w <= 0 or h <= 0:
            return
        self.size = (w, h)
        length = w * h * 4
        fd = os.memfd_create("wl-probe")
        os.ftruncate(fd, length)
        self.map = mmap.mmap(fd, length)
        pool = self.c.new()
        self.c.send(self.ids["wl_shm"], 0, struct.pack("<Ii", pool, length), fds=[fd])
        os.close(fd)
        self.buffer = self.c.new()
        self.c.send(pool, 0, struct.pack("<Iiiiii", self.buffer, 0, w, h, w * 4, 1))  # xrgb8888
        log("size", w, h)

    def draw(self):
        w, h = self.size
        if not self.map:
            return
        px = bytearray(struct.pack("<I", 0x10202A) * (w * h))
        def rect(x0, y0, x1, y1, colour):
            x0, y0, x1, y1 = max(0, int(x0)), max(0, int(y0)), min(w, int(x1)), min(h, int(y1))
            if x1 <= x0:
                return
            row = struct.pack("<I", colour) * (x1 - x0)
            for y in range(y0, y1):
                px[(y * w + x0) * 4:(y * w + x1) * 4] = row
        # A ring three pixels inside the largest circle: on a round screen all of it should show.
        r = min(w, h) / 2 - 3
        cx, cy = w / 2, h / 2
        for y in range(h):
            d = r * r - (y - cy) ** 2
            if d < 0:
                continue
            half = d ** 0.5
            rect(cx - half - 2, y, cx - half + 2, y + 1, 0x4FD1C5)
            rect(cx + half - 2, y, cx + half + 2, y + 1, 0x4FD1C5)
        # Quadrant marks, so a frame is never one flat colour and its orientation shows.
        rect(cx - 30, cy - 2, cx + 30, cy + 2, 0xE8E8E8)
        rect(cx - 2, cy - 30, cx + 2, cy + 30, 0xE8E8E8)
        rect(cx - 8, 20, cx + 8, 36, 0xE05252)        # red: top
        rect(w - 36, cy - 8, w - 20, cy + 8, 0x52E07A)  # green: right
        # The scroll bar: the crown moves it down for positive axis values.
        bar = cy + max(-cy + 12, min(cy - 12, self.scroll * 2))
        rect(cx + 44, bar - 10, cx + 56, bar + 10, 0xF2C94C)
        for x, y in self.marks[-200:]:
            rect(x - 3, y - 3, x + 3, y + 3, 0x8A8FA3)
        for x, y in self.touches.values():
            rect(x - 9, y - 9, x + 9, y + 9, 0xFFFFFF)
        if self.pointer_at:
            x, y = self.pointer_at
            rect(x - 4, y - 4, x + 4, y + 4, 0xB07CFF)
        self.map.seek(0)
        self.map.write(bytes(px))
        self.c.send(self.surface, 1, struct.pack("<Iii", self.buffer, 0, 0))  # attach
        self.c.send(self.surface, 2, struct.pack("<iiii", 0, 0, w, h))  # damage
        self.c.send(self.surface, 6)  # commit
        self.dirty = False

    def handle(self, obj, op, p):
        c = self.c
        if obj == 1 and op == 0:  # wl_display.error
            _, code = struct.unpack_from("<II", p)
            message, _ = read_string(p, 8)
            raise SystemExit(f"protocol error {code}: {message}")
        if obj == self.ids.get("xdg_wm_base") and op == 0:
            c.send(obj, 3, p[:4])  # pong
        elif obj == self.toplevel and op == 0:
            w, h = struct.unpack_from("<ii", p)
            self.resize(w or 384, h or 384)
        elif obj == self.toplevel and op == 1:
            log("closed")
            raise SystemExit(0)
        elif obj == self.xdg_surface and op == 0:
            if not self.size[0]:
                self.resize(384, 384)
            c.send(obj, 4, p[:4])  # ack_configure
            self.configured = True
            self.dirty = True
        elif obj == self.touch:
            if op == 0:
                _, _, _, tid, x, y = struct.unpack_from("<IIIiii", p)
                self.touches[tid] = (fixed(x), fixed(y))
                self.marks.append(self.touches[tid])
                log("touch down", tid, round(fixed(x), 1), round(fixed(y), 1))
            elif op == 1:
                _, _, tid = struct.unpack_from("<IIi", p)
                self.touches.pop(tid, None)
                log("touch up", tid)
            elif op == 2:
                _, tid, x, y = struct.unpack_from("<Iiii", p)
                self.touches[tid] = (fixed(x), fixed(y))
                self.marks.append(self.touches[tid])
                log("touch motion", tid, round(fixed(x), 1), round(fixed(y), 1))
            elif op == 4:
                self.touches.clear()
                log("touch cancel")
            self.dirty = True
        elif obj == self.pointer:
            if op == 0:
                _, _, x, y = struct.unpack_from("<IIii", p)
                self.pointer_at = (fixed(x), fixed(y))
                log("pointer enter", round(fixed(x), 1), round(fixed(y), 1))
            elif op == 1:
                self.pointer_at = None
                log("pointer leave")
            elif op == 2:
                _, x, y = struct.unpack_from("<Iii", p)
                self.pointer_at = (fixed(x), fixed(y))
                log("pointer motion", round(fixed(x), 1), round(fixed(y), 1))
            elif op == 3:
                _, _, button, state = struct.unpack_from("<IIII", p)
                log("pointer button", button, state)
            elif op == 4:
                _, axis, value = struct.unpack_from("<IIi", p)
                if axis == 0:
                    self.scroll += fixed(value)
                log("pointer axis", "vertical" if axis == 0 else "horizontal", fixed(value), "total", round(self.scroll, 1))
            else:
                return
            self.dirty = True

    def run(self, seconds):
        self.start()
        end = time.time() + seconds if seconds else None
        while end is None or time.time() < end:
            for obj, op, p in self.c.events(0.05):
                self.handle(obj, op, p)
            if self.dirty and self.configured:
                self.draw()
        log("done")


if __name__ == "__main__":
    secs = 0.0
    if "--seconds" in sys.argv:
        secs = float(sys.argv[sys.argv.index("--seconds") + 1])
    Probe().run(secs)
