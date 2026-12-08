. /work/.cargo/env
export PATH=/work/zig:$PATH
TC=/sdk/ndk/28.2.13676358/toolchains/llvm/prebuilt/linux-x86_64/bin
export CARGO_TARGET_ARMV7_LINUX_ANDROIDEABI_LINKER=$TC/armv7a-linux-androideabi29-clang
export CC_armv7_linux_androideabi=$TC/armv7a-linux-androideabi29-clang AR_armv7_linux_androideabi=$TC/llvm-ar
b() { name=$1; shift; echo "=== $name"; if "$@" > /work/$name.log 2>&1; then echo OK; grep -c "^warning" /work/$name.log; else echo FAIL; grep -E "^error" -A12 /work/$name.log | head -60; fi; }
cargo install -q cargo-zigbuild --locked 2>&1 | tail -3
cd /work/droidc
b engine-android cargo build --release --target armv7-linux-androideabi --bin droidc
b engine-guest cargo zigbuild --release --target armv7-unknown-linux-musleabihf --bin droidc
for c in cgshim ifshim usbshim; do b $c cargo zigbuild --release --target armv7-unknown-linux-gnueabihf.2.28 -p $c; done
cd /work/compositor && b compositor cargo build --release --target armv7-linux-androideabi --lib
ls -l /work/droidc/target/armv7*/release/droidc /work/droidc/target/armv7-unknown-linux-gnueabihf/release/*.so /work/compositor/target/armv7*/release/*.so 2>&1
