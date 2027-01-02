#!/bin/sh
# Inside the image of the Containerfile beside this: the packages an AppImage needs under it.
set -eu
# Ubuntu keeps its archive as it was at any time. The image's own time is when its packages were last changed.
day=$(date -u -d "@$(stat -c %Y /var/lib/dpkg/status)" +%Y%m%dT%H%M%SZ)
cp -r /etc/apt/sources.list.d /sources
if [ -s /run/secrets/ca ]; then
  echo 'Acquire::https::CAInfo "/run/secrets/ca";' >/etc/apt/apt.conf.d/99ca
  sed -i 's|http://|https://|' /etc/apt/sources.list.d/*
fi
export DEBIAN_FRONTEND=noninteractive
apt-get update
apt-get install -y --no-install-recommends ca-certificates
apt-get --snapshot "$day" update
apt-get --snapshot "$day" install -y --no-install-recommends \
  curl dbus-daemon dbus-user-session xdg-desktop-portal xdg-utils desktop-file-utils shared-mime-info \
  libegl1 libgles2 libgl1 libgl1-mesa-dri libglx-mesa0 mesa-vulkan-drivers libgbm1 \
  fontconfig fonts-noto-core fonts-noto-color-emoji fonts-dejavu-core \
  adwaita-icon-theme gsettings-desktop-schemas libgtk-3-0t64 libwebkit2gtk-4.1-0 glib-networking librsvg2-common \
  gstreamer1.0-plugins-base gstreamer1.0-plugins-good gstreamer1.0-pipewire \
  pipewire wireplumber pipewire-pulse
# The person is whoever the host says; Ubuntu's own stand-in would take their number.
userdel -r ubuntu 2>/dev/null || true
apt-get clean
rm -rf /var/lib/apt/lists/* /etc/apt/apt.conf.d/99ca
cp /sources/* /etc/apt/sources.list.d/ && rm -r /sources
