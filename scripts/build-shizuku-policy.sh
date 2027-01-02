#!/usr/bin/env bash
# Original LocalADB portable policy and command-ranking kernels; not a privileged broker.
set -euo pipefail
cd "$(dirname "$0")/.."
manifest="$PWD/native/shizuku-lifecycle/Cargo.toml"
export CARGO_TARGET_DIR="$PWD/native/shizuku-lifecycle/target"
if [[ "${1:-}" == "--host-only" ]]; then
  cargo +1.85.1 fmt --manifest-path "$manifest" --check
  cargo +1.85.1 clippy --locked --release --all-targets --manifest-path "$manifest" -- -D warnings
  cargo +1.85.1 test --locked --release --manifest-path "$manifest"
  cargo +1.85.1 build --locked --release --manifest-path "$manifest"
  exit 0
fi
sdk="${ANDROID_SDK_ROOT:-${ANDROID_HOME:?Install Android SDK and NDK 28.2.13676358}}"
ndk="$sdk/ndk/28.2.13676358"
bin="$ndk/toolchains/llvm/prebuilt/linux-x86_64/bin"
test -x "$bin/llvm-readelf"
grep -Eq '^Pkg.Revision *= *28[.]2[.]13676358$' "$ndk/source.properties"
out="${1:-$PWD/app/build/generated/shizuku-policy-jni}"
export CARGO_TARGET_AARCH64_LINUX_ANDROID_LINKER="$bin/aarch64-linux-android26-clang"
export CARGO_TARGET_ARMV7_LINUX_ANDROIDEABI_LINKER="$bin/armv7a-linux-androideabi26-clang"
export CARGO_TARGET_I686_LINUX_ANDROID_LINKER="$bin/i686-linux-android26-clang"
export CARGO_TARGET_X86_64_LINUX_ANDROID_LINKER="$bin/x86_64-linux-android26-clang"
export RUSTFLAGS="-C link-arg=-Wl,-z,max-page-size=16384"
for pair in aarch64-linux-android:arm64-v8a armv7-linux-androideabi:armeabi-v7a i686-linux-android:x86 x86_64-linux-android:x86_64; do
  target="${pair%:*}"; abi="${pair#*:}"
  cargo +1.85.1 build --locked --release --manifest-path "$manifest" --target "$target"
  lib="$CARGO_TARGET_DIR/$target/release/liblocaladb_shizuku_lifecycle.so"
  mkdir -p "$out/$abi"
  cp "$lib" "$out/$abi/liblocaladb_shizuku_lifecycle.so"
  "$bin/llvm-readelf" -lW "$lib" | awk '$1=="LOAD" {n++; if($NF!="0x4000") bad=1} END {exit(n==0 || bad)}'
  "$bin/llvm-readelf" -dW "$lib" | grep -F 'Shared library: [libc.so]'
  "$bin/llvm-readelf" -sW "$lib" | grep -F 'Java_dev_n2k02_localadb_NativeShizukuLifecycle_nativeEvaluate'
  "$bin/llvm-readelf" -sW "$lib" | grep -F 'Java_dev_n2k02_localadb_NativeCommandRank_nativeRank'
  sha256sum "$lib"
done
