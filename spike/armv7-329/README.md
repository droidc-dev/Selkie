# armv7 spike (droidc-dev/Selkie#329)

Throwaway; not for merge. `build-apk.sh` builds a test app that runs `run.sh` in the app sandbox. It expects
`lib/libproot*.so` (from `third_party/proot/build.sh <out> armeabi-v7a`) and `assets/spike/{run.sh,alpine.tar.gz,debian.tar.gz}`.
