#!/usr/bin/env bash
# Rebuild libmizarquickjs.so (QuickJS-NG 0.10.1 + JNI bridge) on macOS / Linux.
#
# Companion to build-quickjs.ps1. Normal `:app:assembleDebug` uses the prebuilt
# `.so` files checked into `src/main/jniLibs/<abi>/` and does not need the NDK.
# Run this script only after editing `src/main/cpp/**`.
#
# Usage:
#   bash localagent/scripts/build-quickjs.sh [--abi x86_64|arm64-v8a] [--ndk <path>]
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "$0")" && pwd)"
MODULE_ROOT="$(cd "$SCRIPT_DIR/.." && pwd)"
REPO_ROOT="$(cd "$MODULE_ROOT/.." && pwd)"

ABI=""
NDK_DIR=""
while [ $# -gt 0 ]; do
  case "$1" in
    --abi) ABI="$2"; shift 2 ;;
    --ndk) NDK_DIR="$2"; shift 2 ;;
    *)
      echo "Unknown option: $1" >&2
      echo "Usage: $0 [--abi x86_64|arm64-v8a] [--ndk <path>]" >&2
      exit 2
      ;;
  esac
done

resolve_sdk() {
  if [ -n "${ANDROID_SDK_ROOT:-}" ]; then echo "$ANDROID_SDK_ROOT"; return; fi
  if [ -n "${ANDROID_HOME:-}" ]; then echo "$ANDROID_HOME"; return; fi
  if [ -f "$REPO_ROOT/local.properties" ]; then
    local dir
    dir="$(grep '^sdk\.dir=' "$REPO_ROOT/local.properties" | head -n 1 | sed 's/^sdk\.dir=//')"
    if [ -n "$dir" ]; then echo "$dir"; return; fi
  fi
  if [ -d "$HOME/Library/Android/sdk" ]; then echo "$HOME/Library/Android/sdk"; return; fi
  echo "ANDROID_SDK_ROOT / ANDROID_HOME is not set and local.properties has no sdk.dir" >&2
  exit 1
}

if [ -z "$NDK_DIR" ]; then
  if [ -n "${ANDROID_NDK_HOME:-}" ]; then
    NDK_DIR="$ANDROID_NDK_HOME"
  elif [ -n "${ANDROID_NDK_ROOT:-}" ]; then
    NDK_DIR="$ANDROID_NDK_ROOT"
  else
    SDK_DIR="$(resolve_sdk)"
    NDK_ROOT="$SDK_DIR/ndk"
    if [ -d "$NDK_ROOT" ]; then
      NDK_DIR="$(find "$NDK_ROOT" -maxdepth 1 -mindepth 1 -type d | sort -V | tail -n 1 || true)"
    fi
    if [ -z "$NDK_DIR" ] || [ ! -x "$NDK_DIR/ndk-build" ]; then
      echo "No NDK found under $NDK_ROOT. Install one with: sdkmanager \"ndk;28.2.13676358\"" >&2
      exit 1
    fi
  fi
fi

NDK_BUILD="$NDK_DIR/ndk-build"
if [ ! -x "$NDK_BUILD" ]; then
  echo "ndk-build not found or not executable at $NDK_BUILD" >&2
  exit 1
fi

CPP_DIR="$MODULE_ROOT/src/main/cpp"
ARGS=(
  -C "$CPP_DIR"
  "NDK_PROJECT_PATH=$CPP_DIR"
  "APP_BUILD_SCRIPT=Android.mk"
  "NDK_APPLICATION_MK=Application.mk"
  "NDK_OUT=$MODULE_ROOT/build/ndk-obj"
  "NDK_LIBS_OUT=$MODULE_ROOT/src/main/jniLibs"
)
if [ -n "$ABI" ]; then
  ARGS+=("APP_ABI=$ABI")
fi

echo "build-quickjs: ndk-build via $NDK_DIR"
"$NDK_BUILD" "${ARGS[@]}"

echo "build-quickjs: outputs"
ls -lh "$MODULE_ROOT"/src/main/jniLibs/*/libmizarquickjs.so

if command -v python3 >/dev/null 2>&1; then
  python3 - "$MODULE_ROOT/src/main/jniLibs" <<'PY'
import os, struct, sys

def load_align(path):
    with open(path, "rb") as f:
        data = f.read()
    is64 = data[4] == 2
    phoff = struct.unpack_from("<Q" if is64 else "<I", data, 0x20 if is64 else 0x1c)[0]
    phentsize, phnum = struct.unpack_from("<HH", data, 0x36 if is64 else 0x2a)
    aligns = []
    for i in range(phnum):
        off = phoff + i * phentsize
        if struct.unpack_from("<I", data, off)[0] != 1:
            continue
        aligns.append(
            struct.unpack_from("<QQQQQQ", data, off + 8)[5]
            if is64
            else struct.unpack_from("<IIIIIII", data, off + 4)[6]
        )
    return min(aligns)

base = sys.argv[1]
failed = False
for abi in sorted(os.listdir(base)):
    path = os.path.join(base, abi, "libmizarquickjs.so")
    if not os.path.isfile(path):
        continue
    align = load_align(path)
    ok = align >= 16384
    if not ok:
        failed = True
    print(("OK  " if ok else "FAIL") + f" {abi} min_align=0x{align:x}")
sys.exit(1 if failed else 0)
PY
fi
