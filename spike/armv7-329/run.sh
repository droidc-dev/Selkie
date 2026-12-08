cd "$FILES" || exit 1
mkdir -p tmp
export PROOT_LOADER="$NATIVE/libproot-loader.so" PROOT_TMP_DIR="$FILES/tmp"
P="$NATIVE/libproot.so"
echo "== app sandbox"; id; grep Seccomp /proc/self/status; uname -m; ls "$NATIVE"
"$P" --version 2>&1 | tail -3
guest() { "$P" --link2symlink -0 -r "$FILES/$r" -b /dev -b /proc -b /sys -b "$FILES:/mnt" -w /root /usr/bin/env -i HOME=/root PATH=/usr/sbin:/usr/bin:/sbin:/bin /bin/sh -c "$1" 2>&1; echo "guest exit=$?"; }
rm -rf alpine debian
echo "== extract alpine"; mkdir -p alpine/root
"$P" --link2symlink -0 /system/bin/tar -xzf alpine.tar.gz -C alpine 2>&1 | tail -3; rm alpine.tar.gz; du -sk alpine
echo "nameserver 1.1.1.1" > alpine/etc/resolv.conf
r=alpine
echo "== alpine guest"; guest 'uname -m; grep -E "^(ID|VERSION_ID)" /etc/os-release; id -u; head -3 /proc/meminfo'
echo "== 200 execs"; start=$(date +%s%N); guest 'i=0; while [ $i -lt 200 ]; do /bin/true; i=$((i+1)); done'; echo "ms=$(( ($(date +%s%N)-start)/1000000 ))"
echo "== apk"; guest 'apk update 2>&1 | tail -2; apk add python3 2>&1 | tail -3; python3 -c "import platform,struct,threading,ssl,zlib; print(platform.machine(), struct.calcsize(\"P\")*8, ssl.OPENSSL_VERSION)"'
du -sk alpine
echo "== debian extract (with alpine tar)"; mkdir -p debian
guest 'mkdir -p /mnt/debian && tar -xzf /mnt/debian.tar.gz -C /mnt/debian 2>&1 | tail -5; echo tar done'
rm debian.tar.gz; mkdir -p debian/root; rm -f debian/etc/resolv.conf; echo "nameserver 1.1.1.1" > debian/etc/resolv.conf; du -sk debian
r=debian
echo "== debian guest"; guest 'uname -m; grep -E "^(ID|VERSION_ID)" /etc/os-release; dpkg --print-architecture; ldd --version | head -1; stat -c "%i %s %n" /etc/os-release'
echo "== apt"; guest 'apt-get -o APT::Sandbox::User=root update 2>&1 | tail -3; DEBIAN_FRONTEND=noninteractive apt-get -o APT::Sandbox::User=root install -y --no-install-recommends python3-minimal 2>&1 | tail -4; python3 -c "import platform; print(platform.machine())"'
du -sk debian
[ -f extra.sh ] && . ./extra.sh
echo "== sizes"; du -sk . ; df /data | tail -1
