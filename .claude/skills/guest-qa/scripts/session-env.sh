# Source this to talk to the running desktop session from a Selkie terminal:
#   . scripts/session-env.sh
# A terminal session and the desktop session are separate proot trees that share /run,
# so the session bus and Wayland socket are reachable once these are set.
uid=$(id -u)
export XDG_RUNTIME_DIR=/run/user/$uid
export DBUS_SESSION_BUS_ADDRESS=unix:path=$XDG_RUNTIME_DIR/bus
export XDG_CURRENT_DESKTOP=GNOME
# The newest wayland-N socket is the live one; older ones are left over from earlier sessions.
export WAYLAND_DISPLAY=$(ls -t "$XDG_RUNTIME_DIR" 2>/dev/null | grep -E '^wayland-[0-9]+$' | head -1)
export DISPLAY=:0
export XAUTHORITY=$(ls -t "$XDG_RUNTIME_DIR"/.mutter-Xwaylandauth.* 2>/dev/null | head -1)
