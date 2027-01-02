#!/usr/bin/env bash
# One AppImage in one-app/base (droidc-dev/droidc#412, step 7): it installs, starts under `droidc supervise`, and draws
# a window on a Wayland compositor with no GPU, which is what an APK that carries it has.
#
# Usage: one-app/test-base.sh DROIDC IMAGE URL SHA256 [PICTURE [SAYS]]
#   DROIDC   a droidc binary the guest can run (the static musl build)
#   IMAGE    one-app/base, built
#   URL      the AppImage, for this machine's architecture
#   PICTURE  where to put a picture of the window
#   SAYS     words the window has to have
#
# Needs docker.
set -euo pipefail

[[ $# -ge 4 ]] || { sed -n '5,10p' "$0"; exit 2; }
D=$(readlink -f "$1") IMAGE=$2 URL=$3 SUM=$4 PICTURE=${5:-} SAYS=${6:-}
NAME=droidc-app-base-test
WAIT=${WAIT:-90}
trap 'docker rm -f "$NAME" >/dev/null 2>&1 || true' EXIT

# The compositor is the phone's in an APK, and weston here. Not a part of the image.
read -ra more <<<"${APP_BASE_BUILD_ARGS:-}"
docker build -q --provenance=false "${more[@]}" -t "$NAME" --build-arg "IMAGE=$IMAGE" - >/dev/null <<'END'
ARG IMAGE
FROM $IMAGE
RUN --mount=type=secret,id=ca,mode=0444 \
  if [ -s /run/secrets/ca ]; then \
    echo 'Acquire::https::CAInfo "/run/secrets/ca";' >/etc/apt/apt.conf.d/99ca; \
    sed -i 's|http://|https://|' /etc/apt/sources.list.d/*; fi; \
  apt-get update -q && apt-get install -yq --no-install-recommends weston imagemagick tesseract-ocr
RUN useradd -mu 1000 app
END

docker rm -f "$NAME" >/dev/null 2>&1 || true
docker run -d --name "$NAME" --network host --security-opt seccomp=unconfined --security-opt apparmor=unconfined \
  --tmpfs /run:mode=1777,exec -v "$D:/usr/bin/droidc:ro" "$NAME" sleep infinity >/dev/null
guest() { docker exec -i -u 1000 -e HOME=/home/app -e XDG_RUNTIME_DIR=/run/app -e WAYLAND_DISPLAY=wayland-0 "$NAME" "$@"; }

guest mkdir -pm 0700 /run/app
id=$(guest /usr/libexec/droidc/install-appimage "$URL" "$SUM")
echo "ok: installed $id"
guest grep -E '^(Name|Exec|Icon)=' "/home/app/.local/share/applications/$id"

docker exec -d -u 1000 -e XDG_RUNTIME_DIR=/run/app "$NAME" sh -c \
  'exec weston --backend=headless --renderer=pixman --width=1280 --height=800 --shell=kiosk-shell.so --socket=wayland-0 --idle-time=0 --debug >/run/app/weston.log 2>&1'
for _ in $(seq 50); do guest test -S /run/app/wayland-0 && break; sleep 0.2; done

exec=$(guest sed -n 's/^Exec="\([^"]*\)".*/\1/p' "/home/app/.local/share/applications/$id")
docker exec -d -u 1000 -e HOME=/home/app -e XDG_RUNTIME_DIR=/run/app -e WAYLAND_DISPLAY=wayland-0 -e GDK_BACKEND=wayland \
  -e LIBGL_ALWAYS_SOFTWARE=1 "$NAME" sh -c 'droidc supervise -- "$0" >/run/app/app.log 2>&1; echo "exited with $?" >>/run/app/app.log' "$exec"

# Drawn: more than a few colours, which an empty window or weston's own background doesn't have.
colours=0 said=
for _ in $(seq "$WAIT"); do
  sleep 1
  guest sh -c 'cd /run/app && rm -f wayland-screenshot*.png && weston-screenshooter >/dev/null 2>&1' || continue
  colours=$(guest sh -c 'identify -format %k /run/app/wayland-screenshot*.png' 2>/dev/null || echo 0)
  [[ $colours -gt 64 ]] && break
done
if [[ -n $PICTURE ]]; then
  # A little longer, so the picture shows the app rather than how it starts.
  sleep 10
  guest sh -c 'cd /run/app && rm -f wayland-screenshot*.png && weston-screenshooter && cat wayland-screenshot*.png' >"$PICTURE"
  echo "--- the window says"
  said=$(guest sh -c 'tesseract /run/app/wayland-screenshot*.png - 2>/dev/null' | grep -v '^[[:space:]]*$' || true)
  echo "$said"
fi
echo "--- the app says"
guest tail -n 40 /run/app/app.log
if guest grep -q '^exited with' /run/app/app.log; then echo "FAIL: the app is gone" >&2; exit 1; fi
[[ $colours -gt 64 ]] || { echo "FAIL: nothing drawn in $WAIT s ($colours colours)" >&2; exit 1; }
[[ -z $SAYS || $said == *"$SAYS"* ]] || { echo "FAIL: the window doesn't say '$SAYS'" >&2; exit 1; }
echo "ok: $id draws a window ($colours colours)"
