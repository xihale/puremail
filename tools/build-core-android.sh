#!/usr/bin/env bash
# Builds the Rust mail-ffi shared library for Android (arm64-v8a, x86_64) via NDK 27
# and generates UniFFI 0.31 Kotlin bindings into core-bridge/src/main/java.
# Usage: tools/build-core-android.sh [--debug] [--test-ca]
set -euo pipefail

root="$(cd "$(dirname "$0")/.." && pwd)"
profile="release"
cargo_profile_flag="--release"
extra_features=()

for arg in "$@"; do
  case "$arg" in
    --debug)
      profile="debug"
      cargo_profile_flag=""
      ;;
    --release)
      profile="release"
      cargo_profile_flag="--release"
      ;;
    --test-ca)
      extra_features+=(--features test-ca)
      if [[ -z ${OPENMAILBOX_TEST_CA:-} ]]; then
        OPENMAILBOX_TEST_CA="$(<"$root/tools/mail-server/.certificates/ca.pem")"
        export OPENMAILBOX_TEST_CA
      fi
      ;;
    *)
      echo "Unknown argument: $arg" >&2
      exit 1
      ;;
  esac
done

export ANDROID_HOME="${ANDROID_HOME:-$HOME/Android/Sdk}"
if [[ -z ${ANDROID_NDK_HOME:-} ]]; then
  ANDROID_NDK_HOME="$(ls -d "$ANDROID_HOME"/ndk/27.* 2>/dev/null | sort -V | tail -1)"
  export ANDROID_NDK_HOME
fi

if [[ -z ${ANDROID_NDK_HOME:-} || ! -d "$ANDROID_NDK_HOME" ]]; then
  echo "ERROR: Android NDK 27 not found under $ANDROID_HOME/ndk" >&2
  exit 1
fi

toolchain="$(sed -n 's/^channel = "\(.*\)"/\1/p' "$root/core/rust-toolchain.toml")"
targets="$(sed -n 's/^targets = \[\(.*\)\]/\1/p' "$root/core/rust-toolchain.toml" | tr -d '",')"
rustup target add --toolchain "$toolchain" $targets
export RUSTUP_TOOLCHAIN="$toolchain"

host_os="$(uname -s | tr '[:upper:]' '[:lower:]')"
host_tag="${host_os}-x86_64"
ndk_bin="$ANDROID_NDK_HOME/toolchains/llvm/prebuilt/$host_tag/bin"

export CARGO_TARGET_AARCH64_LINUX_ANDROID_LINKER="$ndk_bin/aarch64-linux-android26-clang"
export CARGO_TARGET_X86_64_LINUX_ANDROID_LINKER="$ndk_bin/x86_64-linux-android26-clang"
export CC_aarch64_linux_android="$ndk_bin/aarch64-linux-android26-clang"
export AR_aarch64_linux_android="$ndk_bin/llvm-ar"
export CC_x86_64_linux_android="$ndk_bin/x86_64-linux-android26-clang"
export AR_x86_64_linux_android="$ndk_bin/llvm-ar"
export RANLIB_aarch64_linux_android="$ndk_bin/llvm-ranlib"
export RANLIB_x86_64_linux_android="$ndk_bin/llvm-ranlib"

jni_dir="$root/core-bridge/src/main/jniLibs"
kotlin_out="$root/core-bridge/src/main/java"
mkdir -p "$jni_dir/arm64-v8a" "$jni_dir/x86_64" "$kotlin_out"

cd "$root/core"

echo "==> Building mail-ffi ($profile) for aarch64-linux-android..."
cargo build -p mail-ffi --lib --target aarch64-linux-android $cargo_profile_flag "${extra_features[@]}"
cp "target/aarch64-linux-android/$profile/libmail_ffi.so" "$jni_dir/arm64-v8a/libmail_ffi.so"
"$ndk_bin/llvm-strip" --strip-debug "$jni_dir/arm64-v8a/libmail_ffi.so"

echo "==> Building mail-ffi ($profile) for x86_64-linux-android..."
cargo build -p mail-ffi --lib --target x86_64-linux-android $cargo_profile_flag "${extra_features[@]}"
cp "target/x86_64-linux-android/$profile/libmail_ffi.so" "$jni_dir/x86_64/libmail_ffi.so"
"$ndk_bin/llvm-strip" --strip-debug "$jni_dir/x86_64/libmail_ffi.so"

echo "==> Generating UniFFI Kotlin bindings..."
rm -rf "$kotlin_out/uniffi/mail_ffi"
cargo run -p mail-ffi --bin uniffi-bindgen -- generate \
  --library "target/aarch64-linux-android/$profile/libmail_ffi.so" \
  --language kotlin \
  --out-dir "$kotlin_out"

echo "==> Done:"
ls -lh "$jni_dir/arm64-v8a/libmail_ffi.so" "$jni_dir/x86_64/libmail_ffi.so" "$kotlin_out/uniffi/mail_ffi/"
