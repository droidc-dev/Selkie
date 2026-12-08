echo "== shell-spec"; "$D" --root "$FILES/droidc" --json shell-spec 2>&1 | head -c 3500; echo
R=$("$D" --root "$FILES/droidc" --json shell-spec 2>/dev/null | sed -n 's/.*"rootfs":"\([^"]*\)".*/\1/p'); echo "rootfs=$R"
mkdir -p g/tmp g/run g/shm l2s; echo "nameserver 1.1.1.1" > g/resolv.conf
export PROOT_L2S_DIR="$FILES/l2s"
mkdir -p "$R/usr/lib/droidc"; touch "$R/usr/bin/droidc" "$R/usr/lib/droidc/cgshim.so" "$R/usr/lib/droidc/ifshim.so" "$R/usr/lib/droidc/usbshim.so"
run() { "$NATIVE/libproot.so" --link2symlink --kill-on-exit -0 -r "$R" -b /dev -b /proc -b /sys -b g/tmp:/tmp -b g/run:/run -b g/shm:/dev/shm -b "$FILES/l2s:$FILES/l2s" -b g/resolv.conf:/etc/resolv.conf -b "$NATIVE/libdroidc-guest.so:/usr/bin/droidc" -b "$NATIVE/libcgshim.so:/usr/lib/droidc/cgshim.so" -b "$NATIVE/libifshim.so:/usr/lib/droidc/ifshim.so" -b "$NATIVE/libusbshim.so:/usr/lib/droidc/usbshim.so" -w /root /usr/bin/env -i HOME=/root PATH=/usr/sbin:/usr/bin:/sbin:/bin "$@" 2>&1; echo "run exit=$?"; }
echo "== guest engine"; run /usr/bin/droidc --version
echo "== supervise"; run /usr/bin/droidc supervise -- /bin/bash -lc 'echo user=$(id -un) arch=$(uname -m); env | grep -E "^(LD_PRELOAD|XDG_RUNTIME_DIR)"; hostname -I; echo supervised-ok'
