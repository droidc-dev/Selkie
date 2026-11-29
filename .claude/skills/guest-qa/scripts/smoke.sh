#!/bin/bash
# Quick regression pass for a freshly installed build: one line per check, no root needed.
# Each check is something that has been broken before. Read the output; it does not judge.
. "$(dirname "$0")/session-env.sh"
# Output goes to a file, not a pipe: some commands (bwrap, wl-copy) leave a helper holding the
# pipe open, and a command substitution would then wait for it long after the timeout fired.
tmp=$(mktemp)
t() { timeout -k 2 "${T:-15}" "$@" >"$tmp" 2>&1 </dev/null; local rc=$?; cat "$tmp"; [ $rc -ge 124 ] && echo "(timed out or killed, rc=$rc)"; return $rc; }
desktop=$(pgrep -x gnome-shell | head -1)
line() { printf '%-22s %s\n' "$1" "$(echo "$2" | tr '\n' ' ' | cut -c1-150)"; }

line "droidc" "$(droidc --version)"
line "desktop session" "$([ -n "$desktop" ] && echo "running since $(stat -c %y /proc/$desktop | cut -c1-19)" || echo "not running: desktop checks below will be empty")"
d=$(mktemp -d "$HOME/.qa-hl.XXXX"); echo data > "$d/a"; ln "$d/a" "$d/b" 2>/dev/null
line "hard link read" "$(cat "$d/b" 2>&1) (nlink $(stat -c %h "$d/a" 2>/dev/null))"; rm -rf "$d"
line "bwrap" "$(t bwrap --ro-bind / / echo ok | tail -1)"
line "flatpak run" "$(a=$(flatpak list --app --columns=application 2>/dev/null | head -1); [ -n "$a" ] && T=40 t flatpak run --command=true "$a" | tail -1; echo "app=$a")"
line "oneshot unit x4" "$(for i in 1 2 3 4; do T=12 t systemd-run --user --wait --collect -q -p Type=oneshot true >/dev/null; printf '%s ' $?; done) (0 = ok, 124 = hung)"
line "portal from service" "$(T=30 t systemd-run --user --wait --pipe --collect -q gdbus call --session -d org.freedesktop.portal.Desktop -o /org/freedesktop/portal/desktop -m org.freedesktop.portal.Settings.ReadOne org.freedesktop.appearance color-scheme | tail -1)"
line "user manager" "$(systemctl --user is-system-running) failed: $(systemctl --user --failed --no-legend | awk '{print $2}' | tr '\n' ' ')"
line "audio graph" "wireplumber=$(pgrep -c -x wireplumber) pulse=$(pgrep -c -x pipewire-pulse) sinks: $(t wpctl status | sed -n '/Sinks:/,/Sources:/p' | grep -c '[0-9]\. ')"
line "scale" "$(t python3 "$(dirname "$0")/display.py" | head -1)"
line "battery" "$(t upower -i "$(upower -e 2>/dev/null | grep -m1 -i bat)" | grep -E 'state|percentage' | awk '{print $2}')"
line "network manager" "$(t nmcli -t -f STATE general | head -1)"
line "bus stand-ins" "$(for n in hostname1 timedate1 locale1 login1 UPower NetworkManager PolicyKit1; do gdbus call --system -d org.freedesktop.DBus -o /org/freedesktop/DBus -m org.freedesktop.DBus.NameHasOwner org.freedesktop.$n 2>/dev/null | grep -q true && printf '+%s ' $n || printf -- '-%s ' $n; done)"
line "locale / clock" "LANG=$LANG $(gsettings get org.gnome.desktop.interface clock-format 2>/dev/null)"
line "hostname" "$(hostname) / $(cat /etc/hostname 2>/dev/null)"
line "umask, id" "$(umask) $(id -Gn >/dev/null 2>&1 && echo groups-ok || echo groups-unnamed)"
line "/var" "$(for p in /var/opt /var/log /var/lib/flatpak; do [ -e $p ] && printf '+%s ' $p || printf -- '-%s ' $p; done)"
line "xdg dirs" "DOWNLOAD=$(xdg-user-dir DOWNLOAD 2>/dev/null)"
line "cpus" "$(nproc) of $(grep -c ^processor /proc/cpuinfo) (cpuset $(cat /proc/self/cpuset 2>/dev/null))"
line "net" "$(t curl -4 -s -o /dev/null -w 'v4 %{http_code}' https://example.com) BROWSER=${BROWSER:-unset}"
rm -f "$tmp"
