#!/usr/bin/env bash
# Confirm the vendored Android Mizar-Core libraries and Kotlin binding match
# the sibling Mizar-Core checkout when present, and that a lone checkout still
# carries the 16 KB-aligned artifacts. No Rust toolchain is needed on CI.
set -euo pipefail

root="$(cd "$(dirname "$0")/.." && pwd)"
stamp="$root/mizar-core-stamp.txt"
core="$(cd "$root/../Mizar-Core" 2>/dev/null && pwd || true)"
binding="$root/mizarkit/src/main/kotlin/uniffi/mizar_ffi/mizar_ffi.kt"

fail() {
    echo "check-mizar-core: $*" >&2
    exit 1
}

[ -f "$stamp" ] || fail "mizar-core-stamp.txt is missing"
[ -f "$binding" ] || fail "the generated Kotlin binding is missing"
for abi in arm64-v8a x86_64; do
    [ -f "$root/app/src/main/jniLibs/$abi/libmizar_ffi.so" ] \
        || fail "missing libmizar_ffi.so for $abi"
done

if [ -n "$core" ] && [ -x "$core/scripts/build-android.sh" ]; then
    expected="$("$core/scripts/build-android.sh" --stamp)"
    actual="$(awk '/^source / { print $2; exit }' "$stamp")"
    [ -n "$actual" ] || fail "stamp has no source line"
    [ "$expected" = "$actual" ] \
        || fail "vendored Android artifacts do not match Mizar-Core ($actual != $expected). Re-run scripts/build-android.sh and copy the artifacts."
fi

ndk="${ANDROID_NDK_HOME:-$(ls -d "${ANDROID_HOME:-$HOME/Library/Android/sdk}"/ndk/* 2>/dev/null | tail -1 || true)}"
readelf=""
if [ -n "$ndk" ]; then
    readelf="$(find "$ndk/toolchains/llvm/prebuilt" -name llvm-readelf -print -quit 2>/dev/null || true)"
fi
if [ -n "$readelf" ]; then
    for abi in arm64-v8a x86_64; do
        so="$root/app/src/main/jniLibs/$abi/libmizar_ffi.so"
        while read -r align; do
            [ "$align" = "0x4000" ] \
                || fail "$abi libmizar_ffi.so has a LOAD segment aligned $align"
        done < <("$readelf" -lW "$so" | awk '$1 == "LOAD" { print $NF }')
    done
fi

grep -q 'net.java.dev.jna' "$root/mizarkit/build.gradle.kts" \
    || fail "mizarkit does not compile against JNA"
grep -q 'net.java.dev.jna' "$root/app/build.gradle.kts" \
    || fail "the app does not ship the JNA runtime"

echo "check-mizar-core: ok"
