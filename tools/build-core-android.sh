#!/usr/bin/env bash
# Builds the Rust mail-ffi shared library for Android (arm64-v8a only) via NDK 27
# and generates UniFFI 0.31 Kotlin bindings into core-bridge/src/main/java.
# Usage: tools/build-core-android.sh [--release|--debug] [--test-ca] [--skip-bindgen|--force-bindgen] [--nightly-build-std]
set -euo pipefail

root="$(cd "$(dirname "$0")/.." && pwd)"
profile="release"
cargo_profile_flag="--release"
extra_features=()
skip_bindgen=false
force_bindgen=false
nightly_build_std=false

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
    --nightly-build-std)
      nightly_build_std=true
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
if [[ "$nightly_build_std" == true ]]; then
  if [[ "$profile" != "release" ]]; then
    echo "ERROR: --nightly-build-std can only be combined with --release" >&2
    exit 1
  fi
  toolchain="nightly"
fi
installed_targets="$(rustup target list --installed --toolchain "$toolchain")"
for t in $targets; do
  if ! grep -qx "$t" <<<"$installed_targets"; then
    rustup target add --toolchain "$toolchain" "$t"
  fi
done
if [[ "$nightly_build_std" == true ]]; then
  if ! rustup component list --installed --toolchain "$toolchain" | grep -qx 'rust-src'; then
    rustup component add --toolchain "$toolchain" rust-src
  fi
fi
export RUSTUP_TOOLCHAIN="$toolchain"

host_os="$(uname -s | tr '[:upper:]' '[:lower:]')"
host_tag="${host_os}-x86_64"
ndk_bin="$ANDROID_NDK_HOME/toolchains/llvm/prebuilt/$host_tag/bin"

tmp_dir="$(mktemp -d)"
trap 'rm -rf "$tmp_dir"' EXIT

ndk_clang="$ndk_bin/aarch64-linux-android26-clang"
ndk_clangxx="$ndk_bin/aarch64-linux-android26-clang++"
export CARGO_TARGET_AARCH64_LINUX_ANDROID_LINKER="$ndk_clang"
if [[ -z ${CC_aarch64_linux_android:-} ]] && command -v ccache >/dev/null 2>&1; then
  # Use a stable wrapper path so cc-rs/cargo does not invalidate build scripts on every run.
  ccache_wrapper_dir="${XDG_CACHE_HOME:-$HOME/.cache}/puremail"
  mkdir -p "$ccache_wrapper_dir"
  ccache_wrapper="$ccache_wrapper_dir/aarch64-linux-android26-clang-ccache"
  wrapper_body="$(printf '#!/usr/bin/env bash\nexec ccache %q "$@"\n' "$ndk_clang")"
  if [[ ! -f "$ccache_wrapper" ]] || [[ "$(<"$ccache_wrapper")" != "$wrapper_body" ]]; then
    printf '%s\n' "$wrapper_body" >"$ccache_wrapper"
    chmod +x "$ccache_wrapper"
  fi
  export CC_aarch64_linux_android="$ccache_wrapper"
  echo "==> Using ccache wrapper for CC_aarch64_linux_android"
else
  export CC_aarch64_linux_android="${CC_aarch64_linux_android:-$ndk_clang}"
fi
export CXX_aarch64_linux_android="${CXX_aarch64_linux_android:-$ndk_clangxx}"
export AR_aarch64_linux_android="$ndk_bin/llvm-ar"
export RANLIB_aarch64_linux_android="$ndk_bin/llvm-ranlib"
export ANDROID_NDK_ROOT="${ANDROID_NDK_ROOT:-$ANDROID_NDK_HOME}"
export ANDROID_NDK="${ANDROID_NDK:-$ANDROID_NDK_HOME}"
export CMAKE_C_COMPILER_aarch64_linux_android="${CMAKE_C_COMPILER_aarch64_linux_android:-$ndk_clang}"
export CMAKE_CXX_COMPILER_aarch64_linux_android="${CMAKE_CXX_COMPILER_aarch64_linux_android:-$ndk_clangxx}"
export CMAKE_ASM_COMPILER_aarch64_linux_android="${CMAKE_ASM_COMPILER_aarch64_linux_android:-$ndk_clang}"
export CMAKE_AR_aarch64_linux_android="${CMAKE_AR_aarch64_linux_android:-$ndk_bin/llvm-ar}"
export CMAKE_RANLIB_aarch64_linux_android="${CMAKE_RANLIB_aarch64_linux_android:-$ndk_bin/llvm-ranlib}"

if [[ "$profile" == "release" ]]; then
  # Setting CARGO_TARGET_<triple>_RUSTFLAGS replaces .cargo/config.toml rustflags,
  # so preserve the configured linker/alignment flags alongside release-only flags.
  base_rustflags="$(
    python3 - "$root/core/.cargo/config.toml" <<'PY'
import sys, tomllib
with open(sys.argv[1], "rb") as f:
    cfg = tomllib.load(f)
print(" ".join(cfg.get("target", {}).get("aarch64-linux-android", {}).get("rustflags", [])))
PY
  )"
  export CARGO_TARGET_AARCH64_LINUX_ANDROID_RUSTFLAGS="${base_rustflags} ${CARGO_TARGET_AARCH64_LINUX_ANDROID_RUSTFLAGS:-} -C force-unwind-tables=no -C link-arg=-Wl,--pack-dyn-relocs=android"
  if [[ "$nightly_build_std" == true ]]; then
    CARGO_TARGET_AARCH64_LINUX_ANDROID_RUSTFLAGS="${CARGO_TARGET_AARCH64_LINUX_ANDROID_RUSTFLAGS} -Zunstable-options -Cpanic=immediate-abort"
  fi
  export CFLAGS_aarch64_linux_android="${CFLAGS_aarch64_linux_android:-} -fno-unwind-tables -fno-asynchronous-unwind-tables"
fi

cargo_artifact_path() {
  local target_name="$1"
  local target_kind="$2"
  local suffix="$3"
  python3 - "$target_name" "$target_kind" "$suffix" <<'PY'
import json, sys
target_name, target_kind, suffix = sys.argv[1:4]
found = ""
for line in sys.stdin:
    try:
        msg = json.loads(line)
    except ValueError:
        continue
    if msg.get("reason") != "compiler-artifact":
        continue
    target = msg.get("target", {})
    if target.get("name") == target_name and target_kind in target.get("kind", []):
        for filename in msg.get("filenames", []):
            if filename.endswith(suffix):
                found = filename
if found:
    print(found)
PY
}

jni_dir="$root/core-bridge/src/main/jniLibs"
kotlin_out="$root/core-bridge/src/main/java"
bindings_file="$kotlin_out/uniffi/mail_ffi/mail_ffi.kt"
rm -rf "$jni_dir/x86_64"
mkdir -p "$jni_dir/arm64-v8a" "$kotlin_out"

cd "$root/core"

echo "==> Building mail-ffi ($profile) for aarch64-linux-android..."
android_build_json="$tmp_dir/android-build.json"
cargo_build_std_flags=()
if [[ "$nightly_build_std" == true ]]; then
  cargo_build_std_flags=(-Z build-std=std,panic_abort)
fi
cargo build --locked "${cargo_build_std_flags[@]}" -p mail-ffi --lib --target aarch64-linux-android $cargo_profile_flag "${extra_features[@]}" --message-format=json-render-diagnostics >"$android_build_json"
android_so="$(cargo_artifact_path mail_ffi cdylib libmail_ffi.so <"$android_build_json")"
android_so="${android_so:-target/aarch64-linux-android/$profile/libmail_ffi.so}"
cp "$android_so" "$jni_dir/arm64-v8a/libmail_ffi.so"
"$ndk_bin/llvm-strip" --strip-all "$jni_dir/arm64-v8a/libmail_ffi.so"

need_bindgen=true
if [[ "$skip_bindgen" == true ]]; then
  need_bindgen=false
  echo "==> Skipping UniFFI Kotlin bindings (--skip-bindgen)"
elif [[ "$force_bindgen" == false && -f "$bindings_file" ]]; then
  if [[ -z "$(find "$root/core/crates" \( -name '*.rs' -o -name 'Cargo.toml' \) -newer "$bindings_file" -print -quit)" ]] \
    && [[ ! "$root/core/Cargo.toml" -nt "$bindings_file" ]] \
    && [[ ! "$root/core/Cargo.lock" -nt "$bindings_file" ]]; then
    need_bindgen=false
    echo "==> UniFFI Kotlin bindings up to date; skipping host rebuild (use --force-bindgen to regenerate)"
  fi
fi

if [[ "$need_bindgen" == true ]]; then
  echo "==> Generating UniFFI Kotlin bindings..."
  rm -rf "$kotlin_out/uniffi/mail_ffi"
  # Build unstripped host cdylib and uniffi-bindgen together so mail-ffi/uniffi
  # are not compiled twice under differing feature sets.
  host_build_json="$tmp_dir/host-build.json"
  cargo build --locked -p mail-ffi --lib --bin uniffi-bindgen --features bindgen-cli "${extra_features[@]}" --message-format=json-render-diagnostics >"$host_build_json"
  host_so="$(cargo_artifact_path mail_ffi cdylib libmail_ffi.so <"$host_build_json")"
  host_so="${host_so:-target/debug/libmail_ffi.so}"
  bindgen_bin="$(cargo_artifact_path uniffi-bindgen bin uniffi-bindgen <"$host_build_json")"
  bindgen_bin="${bindgen_bin:-target/debug/uniffi-bindgen}"
  "$bindgen_bin" generate \
    --library "$host_so" \
    --language kotlin \
    --out-dir "$kotlin_out"
  # Ensure libmail_ffi.so is not older than the bindings just generated from the same sources.
  touch "$jni_dir/arm64-v8a/libmail_ffi.so"
fi

echo "==> Done:"
ls -lh "$jni_dir/arm64-v8a/libmail_ffi.so" "$kotlin_out/uniffi/mail_ffi/"
