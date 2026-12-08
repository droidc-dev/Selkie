export DEBIAN_FRONTEND=noninteractive
rm -rf /etc/apt/sources.list.d/*; echo "deb http://deb.debian.org/debian forky main" > /etc/apt/sources.list
apt-get update -qq && apt-get install -y -qq --no-install-recommends plasma-bigscreen kwin-wayland dbus-daemon dbus-user-session libgl1-mesa-dri > /tmp/apt.log 2>&1 || { tail -20 /tmp/apt.log; exit 1; }
ls /usr/share/plasma/shells/ /usr/bin/*bigscreen* 2>&1
setcap -r /usr/bin/kwin_wayland 2>/dev/null; id u >/dev/null 2>&1 || useradd -m u; mkdir -p /run/u; chown u /run/u; chmod 700 /run/u
cat > /tmp/s.sh <<'S'
export XDG_RUNTIME_DIR=/run/u LIBGL_ALWAYS_SOFTWARE=1 QT_QPA_PLATFORM=wayland XDG_CURRENT_DESKTOP=KDE KDE_FULL_SESSION=true KDE_SESSION_VERSION=6 PLASMA_PLATFORM=mediacenter
kwin_wayland --virtual --width 1920 --height 1080 --no-lockscreen --socket wayland-0 > /tmp/kwin.log 2>&1 &
sleep 8
export WAYLAND_DISPLAY=wayland-0
dbus-update-activation-environment WAYLAND_DISPLAY QT_QPA_PLATFORM XDG_RUNTIME_DIR XDG_CURRENT_DESKTOP KDE_FULL_SESSION KDE_SESSION_VERSION LIBGL_ALWAYS_SOFTWARE PLASMA_PLATFORM
plasmashell -p org.kde.plasma.bigscreen > /tmp/shell.log 2>&1 &
sleep 45
total=0
for d in /proc/[0-9]*; do
  [ "$(stat -c %U $d 2>/dev/null)" = u ] || continue
  p=$(awk '/^Pss:/{print $2}' $d/smaps_rollup 2>/dev/null); [ -n "$p" ] || continue
  total=$((total+p)); echo "$p $(cat $d/comm)"
done | sort -rn > /tmp/pss.txt
echo "--- kwin log"; head -8 /tmp/kwin.log; echo "--- pss"; head -14 /tmp/pss.txt; awk '{s+=$1} END {printf "TOTAL PSS MiB %.0f in %d processes\n", s/1024, NR}' /tmp/pss.txt
echo "--- shell log"; head -8 /tmp/shell.log
S
chmod 755 /tmp/s.sh; su u -c "dbus-run-session -- bash /tmp/s.sh"
