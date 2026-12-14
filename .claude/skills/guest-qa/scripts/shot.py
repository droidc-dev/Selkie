#!/usr/bin/env python3
"""Capture the guest desktop to a PNG, or count frames to estimate frame rate.

  shot.py OUT.png            one frame
  shot.py --frames N         time N frames (prints frames, seconds, fps); no file written

Uses Mutter's ScreenCast API, so it sees exactly what the bridge sends to Android and
never captures anything outside the guest. Needs the session env (session-env.sh).

Two things make this harder than `gst-launch pipewiresrc`:
- WirePlumber may be missing or unable to link streams, so the stream is linked by hand
  with pw-link.
- A static desktop produces no frames. ShowOSD is called a few times to force damage.
  It is called through the gdbus CLI because the shell rejects it from other clients.
"""
import re, subprocess, sys, time
import gi
gi.require_version('Gio', '2.0')
from gi.repository import Gio, GLib

frames = None
if len(sys.argv) == 3 and sys.argv[1] == '--frames':
    frames = int(sys.argv[2])
elif len(sys.argv) != 2:
    sys.exit(__doc__)
out = None if frames else sys.argv[1]

bus = Gio.bus_get_sync(Gio.BusType.SESSION)
SC = 'org.gnome.Mutter.ScreenCast'
def call(path, iface, meth, args=None):
    return bus.call_sync(SC, path, iface, meth, args, None, 0, 5000, None)

def connector():
    st = bus.call_sync('org.gnome.Mutter.DisplayConfig', '/org/gnome/Mutter/DisplayConfig',
                       'org.gnome.Mutter.DisplayConfig', 'GetCurrentState', None, None, 0, 5000, None).unpack()
    return st[1][0][0][0]

sess = call('/org/gnome/Mutter/ScreenCast', SC, 'CreateSession', GLib.Variant('(a{sv})', ({},))).unpack()[0]
try:
    stream = call(sess, SC + '.Session', 'RecordMonitor',
                  GLib.Variant('(sa{sv})', (connector(), {'cursor-mode': GLib.Variant('u', 1)}))).unpack()[0]
    node = [None]; loop = GLib.MainLoop()
    def added(c, s, p, i, sig, params): node[0] = params.unpack()[0]; loop.quit()
    bus.signal_subscribe(SC, SC + '.Stream', 'PipeWireStreamAdded', stream, None, 0, added)
    call(sess, SC + '.Session', 'Start')
    GLib.timeout_add(4000, loop.quit); loop.run()
    if node[0] is None:
        sys.exit('no PipeWire stream from Mutter')
    name = 'qa-shot-%d' % int(time.time())
    sink = ['fakesink', 'sync=false'] if frames else ['videoconvert', '!', 'pngenc', 'snapshot=false', '!', 'multifilesink', 'location=' + out]
    p = subprocess.Popen(['gst-launch-1.0', '-q', 'pipewiresrc', 'autoconnect=false', 'always-copy=true',
                          'num-buffers=%d' % (frames or 1), 'stream-properties=props,node.name=' + name, '!'] + sink,
                         stderr=subprocess.PIPE, text=True)
    t0 = None
    for _ in range(120):
        time.sleep(0.25)
        if p.poll() is not None: break
        if t0 is None:
            ins = subprocess.run(['pw-link', '-I', '-i'], capture_output=True, text=True).stdout
            m = re.search(r'^\s*(\d+)\s+%s:' % re.escape(name), ins, re.M)
            if not m: continue
            ports = subprocess.run(['pw-cli', 'ls', 'Port'], capture_output=True, text=True).stdout
            src = None
            for blk in ports.split('\tid ')[1:]:
                if 'node.id = "%d"' % node[0] in blk and 'port.direction = "out"' in blk:
                    src = blk.split(',')[0].strip()
            if src is None: continue
            r = subprocess.run(['pw-link', src, m.group(1)], capture_output=True, text=True)
            if r.returncode: sys.exit('pw-link failed: ' + r.stderr.strip())
            t0 = time.time()
            if not frames:
                for _ in range(3):
                    subprocess.run(['gdbus', 'call', '--session', '-d', 'org.gnome.Shell', '-o', '/org/gnome/Shell',
                                    '-m', 'org.gnome.Shell.ShowOSD',
                                    "{'icon': <'dialog-information-symbolic'>, 'label': <'capture'>}"], capture_output=True)
                    time.sleep(0.7)
                    if p.poll() is not None: break
    if p.poll() is None:
        p.kill(); sys.exit('timed out waiting for frames (is anything on screen changing?)')
    if p.returncode:
        sys.exit('gst-launch failed: ' + (p.stderr.read() or '')[-300:])
    if frames:
        dt = time.time() - t0
        print('frames %d seconds %.1f fps %.1f' % (frames, dt, frames / dt))
    else:
        print(out)
finally:
    try: call(sess, SC + '.Session', 'Stop')
    except Exception: pass
