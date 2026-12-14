#!/usr/bin/env python3
"""Send keyboard input to the guest desktop through Mutter's RemoteDesktop API.

  keys.py text:'echo hello' key:ff0d sleep:2

  text:STR   type ASCII text
  key:HEX    press and release one keysym (ff0d Return, ff1b Escape, ffeb Super, ff09 Tab)
  sleep:SEC  wait

This is the same path the bridge uses for Android's keyboard, so it also gives the seat a
keyboard device. Limits: no modifier chords, and characters outside the current layout are
dropped by Mutter (that is a real limitation of keysym injection, not a guest bug).
"""
import sys, time
import gi
gi.require_version('Gio', '2.0')
from gi.repository import Gio, GLib

if len(sys.argv) < 2: sys.exit(__doc__)
bus = Gio.bus_get_sync(Gio.BusType.SESSION)
RD = 'org.gnome.Mutter.RemoteDesktop'; S = RD + '.Session'
def call(path, iface, meth, args=None):
    return bus.call_sync(RD, path, iface, meth, args, None, 0, 5000, None)
def tap(ks, hold=0.03):
    call(sess, S, 'NotifyKeyboardKeysym', GLib.Variant('(ub)', (ks, True))); time.sleep(hold)
    call(sess, S, 'NotifyKeyboardKeysym', GLib.Variant('(ub)', (ks, False))); time.sleep(0.02)

sess = call('/org/gnome/Mutter/RemoteDesktop', RD, 'CreateSession').unpack()[0]
call(sess, S, 'Start')
try:
    for a in sys.argv[1:]:
        k, v = a.split(':', 1)
        if k == 'key': tap(int(v, 16))
        elif k == 'text':
            for ch in v: tap(ord(ch))
        elif k == 'sleep': time.sleep(float(v))
        else: sys.exit('unknown action ' + k)
        time.sleep(0.2)
finally:
    call(sess, S, 'Stop')
