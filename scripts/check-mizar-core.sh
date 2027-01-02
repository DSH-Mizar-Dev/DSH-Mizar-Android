#!/usr/bin/env bash
# Confirm the vendored Android Mizar-Core libraries and Kotlin binding match
# the sibling Mizar-Core checkout when present, and that a lone checkout still
# carries complete 16 KB-aligned artifacts. No Rust toolchain is needed on CI.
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
stamp_source="$(awk '/^source / { print $2; exit }' "$stamp")"
stamp_commit="$(awk '/^commit / { print $2; exit }' "$stamp")"
[ -n "$stamp_source" ] || fail "stamp has no source line"
[ -n "$stamp_commit" ] || fail "stamp has no commit line"
printf '%s' "$stamp_source" | grep -Eq '^[0-9a-f]{64}$' \
    || fail "stamp source is not a SHA-256 hex digest: $stamp_source"
printf '%s' "$stamp_commit" | grep -Eq '^[0-9a-f]{40}$' \
    || fail "stamp commit is not a 40-character git SHA: $stamp_commit"

[ -s "$binding" ] || fail "the generated Kotlin binding is missing or empty"
grep -Fq 'class CoreHandle' "$binding" \
    || fail "the generated Kotlin binding has no CoreHandle"
grep -Fq 'fun `pairingBuild`' "$binding" \
    || fail "the generated Kotlin binding has no pairingBuild method"
grep -Fq 'close_session' "$binding" \
    || fail "the generated Kotlin binding has no close_session symbol"

for abi in arm64-v8a x86_64; do
    so="$root/app/src/main/jniLibs/$abi/libmizar_ffi.so"
    [ -s "$so" ] || fail "missing or empty libmizar_ffi.so for $abi"
    magic="$(od -An -tx1 -N4 "$so" | tr -d ' \n')"
    [ "$magic" = "7f454c46" ] || fail "$abi libmizar_ffi.so is not an ELF binary"
done

if [ -n "$core" ]; then
    [ -f "$core/scripts/build-android.sh" ] \
        || fail "sibling Mizar-Core has no scripts/build-android.sh"
    sibling_head="$(git -C "$core" rev-parse HEAD 2>/dev/null || true)"
    [ -n "$sibling_head" ] || fail "cannot read sibling Mizar-Core HEAD"
    [ "$sibling_head" = "$stamp_commit" ] \
        || fail "vendored Android artifacts name commit $stamp_commit but Mizar-Core HEAD is $sibling_head. Re-run scripts/build-android.sh and copy the artifacts."
    expected="$(git -C "$core" ls-tree -r -z --name-only "$stamp_commit" \
        | grep -zE '(\.rs$|^Cargo\.(toml|lock)$)' \
        | sort -z \
        | while IFS= read -r -d '' file; do
            digest="$(git -C "$core" show "$stamp_commit:$file" | shasum -a 256 | awk '{print $1}')"
            printf '%s  %s\n' "$digest" "$file"
        done | shasum -a 256 | awk '{print $1}')"
    [ "$expected" = "$stamp_source" ] \
        || fail "vendored Android artifacts do not match Mizar-Core sources ($stamp_source != $expected). Re-run scripts/build-android.sh and copy the artifacts."
fi

ndk="${ANDROID_NDK_HOME:-$(ls -d "${ANDROID_HOME:-$HOME/Library/Android/sdk}"/ndk/* 2>/dev/null | tail -1 || true)}"
readelf=""
if [ -n "$ndk" ]; then
    readelf="$(find "$ndk/toolchains/llvm/prebuilt" -name llvm-readelf -print -quit 2>/dev/null || true)"
    [ -n "$readelf" ] || fail "NDK is present at $ndk but llvm-readelf was not found"
else
    readelf="$(command -v readelf 2>/dev/null || true)"
fi
if [ -n "$readelf" ]; then
    for abi in arm64-v8a x86_64; do
        so="$root/app/src/main/jniLibs/$abi/libmizar_ffi.so"
        found_load=0
        while read -r align; do
            found_load=1
            [ "$align" = "0x4000" ] \
                || fail "$abi libmizar_ffi.so has a LOAD segment aligned $align"
        done < <("$readelf" -lW "$so" | awk '$1 == "LOAD" { print $NF }')
        [ "$found_load" = "1" ] || fail "$abi libmizar_ffi.so has no LOAD segments"
    done
fi

grep -q 'net.java.dev.jna' "$root/mizarkit/build.gradle.kts" \
    || fail "mizarkit does not compile against JNA"
grep -q 'net.java.dev.jna' "$root/app/build.gradle.kts" \
    || fail "the app does not ship the JNA runtime"

echo "check-mizar-core: ok"
