#!/usr/bin/env python3
"""Show or temporarily change the guest monitor's scale and rotation.

  display.py                 print mode, scale, transform and supported scales
  display.py SCALE [TRANSFORM]   apply (temporary config; TRANSFORM 0 normal, 1 = 90 degrees)

Record the current values first and put them back when the test is done: the change is
live on the user's screen.
"""
import sys
import gi
gi.require_version('Gio', '2.0')
from gi.repository import Gio, GLib

bus = Gio.bus_get_sync(Gio.BusType.SESSION)
N = 'org.gnome.Mutter.DisplayConfig'; O = '/org/gnome/Mutter/DisplayConfig'
serial, monitors, logical, _ = bus.call_sync(N, O, N, 'GetCurrentState', None, None, 0, 5000, None).unpack()
mon = monitors[0]; conn = mon[0][0]
mode = [m for m in mon[1] if m[6].get('is-current')][0]
print('mode', mode[0], 'scale', logical[0][2], 'transform', logical[0][3], 'supported', [round(s, 3) for s in mode[5]])
if len(sys.argv) > 1:
    want = float(sys.argv[1]); scale = min(mode[5], key=lambda s: abs(s - want))
    transform = int(sys.argv[2]) if len(sys.argv) > 2 else 0
    cfg = [(0, 0, scale, transform, True, [(conn, mode[0], {})])]
    bus.call_sync(N, O, N, 'ApplyMonitorsConfig', GLib.Variant('(uua(iiduba(ssa{sv}))a{sv})', (serial, 1, cfg, {})), None, 0, 8000, None)
    print('applied scale', scale, 'transform', transform)
