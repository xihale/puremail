#!/usr/bin/env bash
# Builds the Rust mail-ffi shared library for Android (arm64-v8a only) via NDK 27
# and generates UniFFI 0.31 Kotlin bindings into core-bridge/src/main/java.
# Usage: tools/build-core-android.sh [--release|--debug] [--test-ca] [--skip-bindgen|--force-bindgen]
set -euo pipefail

root="$(cd "$(dirname "$0")/.." && pwd)"
profile="release"
cargo_profile_flag="--release"
extra_features=()
skip_bindgen=false
force_bindgen=false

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
    --skip-bindgen)
      skip_bindgen=true
      ;;
    --force-bindgen)
      force_bindgen=true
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

if [[ -z ${RUSTC_WRAPPER:-} ]] && command -v sccache >/dev/null 2>&1; then
  export RUSTC_WRAPPER="$(command -v sccache)"
  echo "==> Using RUSTC_WRAPPER=$RUSTC_WRAPPER"
fi

toolchain="$(sed -n 's/^channel = "\(.*\)"/\1/p' "$root/core/rust-toolchain.toml")"
targets="$(sed -n 's/^targets = \[\(.*\)\]/\1/p' "$root/core/rust-toolchain.toml" | tr -d '",')"
installed_targets="$(rustup target list --installed --toolchain "$toolchain")"
for t in $targets; do
  if ! grep -qx "$t" <<<"$installed_targets"; then
    rustup target add --toolchain "$toolchain" "$t"
  fi
done
export RUSTUP_TOOLCHAIN="$toolchain"

host_os="$(uname -s | tr '[:upper:]' '[:lower:]')"
host_tag="${host_os}-x86_64"
ndk_bin="$ANDROID_NDK_HOME/toolchains/llvm/prebuilt/$host_tag/bin"

export CARGO_TARGET_AARCH64_LINUX_ANDROID_LINKER="$ndk_bin/aarch64-linux-android26-clang"
export CC_aarch64_linux_android="$ndk_bin/aarch64-linux-android26-clang"
export AR_aarch64_linux_android="$ndk_bin/llvm-ar"
export RANLIB_aarch64_linux_android="$ndk_bin/llvm-ranlib"

if [[ "$profile" == "release" ]]; then
  export CARGO_TARGET_AARCH64_LINUX_ANDROID_RUSTFLAGS="${CARGO_TARGET_AARCH64_LINUX_ANDROID_RUSTFLAGS:-} -C force-unwind-tables=no -C link-arg=-Wl,--pack-dyn-relocs=android"
  export CFLAGS_aarch64_linux_android="${CFLAGS_aarch64_linux_android:-} -fno-unwind-tables -fno-asynchronous-unwind-tables"
fi

jni_dir="$root/core-bridge/src/main/jniLibs"
kotlin_out="$root/core-bridge/src/main/java"
bindings_file="$kotlin_out/uniffi/mail_ffi/mail_ffi.kt"
rm -rf "$jni_dir/x86_64"
mkdir -p "$jni_dir/arm64-v8a" "$kotlin_out"

cd "$root/core"

echo "==> Building mail-ffi ($profile) for aarch64-linux-android..."
cargo build -p mail-ffi --lib --target aarch64-linux-android $cargo_profile_flag "${extra_features[@]}"
cp "target/aarch64-linux-android/$profile/libmail_ffi.so" "$jni_dir/arm64-v8a/libmail_ffi.so"
"$ndk_bin/llvm-strip" --strip-all "$jni_dir/arm64-v8a/libmail_ffi.so"

need_bindgen=true
if [[ "$skip_bindgen" == true ]]; then
  need_bindgen=false
  echo "==> Skipping UniFFI Kotlin bindings (--skip-bindgen)"
elif [[ "$force_bindgen" == false && -f "$bindings_file" ]]; then
  if [[ -z "$(find "$root/core/crates" -name '*.rs' -newer "$bindings_file" -print -quit)" ]] \
    && [[ ! "$root/core/Cargo.toml" -nt "$bindings_file" ]]; then
    need_bindgen=false
    echo "==> UniFFI Kotlin bindings up to date; skipping host rebuild (use --force-bindgen to regenerate)"
  fi
fi

if [[ "$need_bindgen" == true ]]; then
  echo "==> Generating UniFFI Kotlin bindings..."
  rm -rf "$kotlin_out/uniffi/mail_ffi"
  # Build unstripped host cdylib for uniffi-bindgen metadata extraction (release .so has strip = true)
  cargo build -p mail-ffi --lib "${extra_features[@]}"
  cargo run -p mail-ffi --features bindgen-cli --bin uniffi-bindgen -- generate \
    --library "target/debug/libmail_ffi.so" \
    --language kotlin \
    --out-dir "$kotlin_out"
fi

echo "==> Done:"
ls -lh "$jni_dir/arm64-v8a/libmail_ffi.so" "$kotlin_out/uniffi/mail_ffi/"
