#!/usr/bin/env bash
# Build only the original fixed-path supervisor; retain the existing Next executor.
set -euo pipefail
cd "$(dirname "$0")/.."
manifest="$PWD/native/shizuku-supervisor/Cargo.toml"
export CARGO_TARGET_DIR="$PWD/native/shizuku-supervisor/target"
if [[ "${1:-}" == "--host-only" ]]; then
  cargo +1.85.1 fmt --manifest-path "$manifest" --check
  cargo +1.85.1 clippy --locked --release --all-targets --manifest-path "$manifest" -- -D warnings
  cargo +1.85.1 test --locked --release --manifest-path "$manifest"
  exit 0
fi
sdk="${ANDROID_SDK_ROOT:-${ANDROID_HOME:?Install pinned Android NDK}}"
ndk="$sdk/ndk/28.2.13676358"
bin="$ndk/toolchains/llvm/prebuilt/linux-x86_64/bin"
grep -Eq '^Pkg.Revision *= *28[.]2[.]13676358$' "$ndk/source.properties"
export CARGO_TARGET_AARCH64_LINUX_ANDROID_LINKER="$bin/aarch64-linux-android26-clang"
export CARGO_TARGET_ARMV7_LINUX_ANDROIDEABI_LINKER="$bin/armv7a-linux-androideabi26-clang"
export CARGO_TARGET_I686_LINUX_ANDROID_LINKER="$bin/i686-linux-android26-clang"
export CARGO_TARGET_X86_64_LINUX_ANDROID_LINKER="$bin/x86_64-linux-android26-clang"
export RUSTFLAGS='-C link-arg=-Wl,-z,max-page-size=16384'
out="${1:-$PWD/app/build/generated/shizuku-supervisor-assets}"
for pair in aarch64-linux-android:arm64-v8a armv7-linux-androideabi:armeabi-v7a i686-linux-android:x86 x86_64-linux-android:x86_64; do
  target="${pair%:*}"; abi="${pair#*:}"
  cargo +1.85.1 build --locked --release --manifest-path "$manifest" --target "$target"
  binary="$CARGO_TARGET_DIR/$target/release/localadb-shizuku-supervisor"
  "$bin/llvm-readelf" -lW "$binary" | awk '$1=="LOAD" {n++; if($NF!="0x4000") bad=1} END {exit(n==0 || bad)}'
  "$bin/llvm-readelf" -hW "$binary" | grep -E 'Type:[[:space:]]+DYN'
  mkdir -p "$out/shizuku-supervisor/$abi"
  cp "$binary" "$out/shizuku-supervisor/$abi/localadb-shizuku-supervisor"
done
python3 scripts/verify-shizuku-supervisor.py prepare "$out" app/src/main/assets/embedded-shizuku-server.apk
