#!/usr/bin/env bash
#
# Isolated end-to-end exercise of the Android client's protocol path.
#
# Everything here runs against loopback fixtures under a throwaway HOME and
# MIZAR_DATA_DIR: the account mock (`scripts/account-mock.mjs`) and the Mizar v1
# mock host (`test/mock-host/mock-host.mjs`). It never contacts the production
# relay, never reads ~/.agi-mizar, and never records or rewrites a snapshot.
#
# Two layers:
#
#   1. Host-side protocol walkthrough (always): both fixtures' own `--selftest`
#      modes run under the isolated HOME/MIZAR_DATA_DIR. The mock host selftest
#      pairs, says hello over the WebSocket, calls session.list, pushes state
#      frames and narrative updates/answers, and checks the control endpoints.
#   2. Device pairing (default on when an emulator is available): boots one AVD,
#      builds with `-PmizarAccountBase=http://10.0.2.2:<port>/account/v1`, installs
#      the debug APK, launches it, sends the `mizar://pair` deep link and waits for
#      the mock host log to record the pairing handshake. Set E2E_EMULATOR=0 to run
#      only layer 1.
#
# Serialization rule: the device layer refuses to start while another xcodebuild
# or booted iOS simulator is active, and refuses to boot a second AVD. API 35 and
# API 36 never run at the same time.
#
# Environment overrides:
#   E2E_EMULATOR=0|1        default 1
#   E2E_AVD=<name>          default DSH-Mizar_API36_google_apis_arm64
#   E2E_SERIAL=emulator-5558
#   E2E_HOST_PORT=<free port>    default: an ephemeral loopback port
#   E2E_ACCOUNT_PORT=<free port> default: an ephemeral loopback port
#   E2E_SKIP_GRADLE=1       reuse the already-built debug APK
set -euo pipefail

root="$(cd "$(dirname "$0")/.." && pwd)"
cd "$root"

export ANDROID_HOME="${ANDROID_HOME:-$HOME/Library/Android/sdk}"
export ANDROID_SDK_ROOT="${ANDROID_SDK_ROOT:-$ANDROID_HOME}"
export ANDROID_NDK_HOME="${ANDROID_NDK_HOME:-$ANDROID_HOME/ndk/29.0.14206865}"
export GRADLE_USER_HOME="${GRADLE_USER_HOME:-$root/.gradle-home}"
export PATH="$ANDROID_HOME/platform-tools:$ANDROID_HOME/emulator:$PATH"

run_emulator="${E2E_EMULATOR:-1}"
avd="${E2E_AVD:-DSH-Mizar_API36_google_apis_arm64}"
serial="${E2E_SERIAL:-emulator-5558}"
free_port() {
    python3 -c 'import socket; s=socket.socket(); s.bind(("127.0.0.1", 0)); print(s.getsockname()[1]); s.close()'
}
host_port="${E2E_HOST_PORT:-$(free_port)}"
account_port="${E2E_ACCOUNT_PORT:-$(free_port)}"
[ "$host_port" != "$account_port" ] || account_port="$(free_port)"
host_url="http://127.0.0.1:$host_port"
account_url="http://127.0.0.1:$account_port"

fail() {
    echo "e2e-isolated: $*" >&2
    exit 1
}

# Never let a fixture point at anything but loopback. A stray production value in
# the caller's environment is refused rather than trusted.
for name in MIZAR_BASE MIZAR_WEB_BASE MIZAR_RELAY MIZAR_ACCOUNT_BASE_URL; do
    if [ -n "${!name:-}" ]; then
        fail "$name is set in the environment; isolated E2E refuses inherited endpoints"
    fi
done

tmp="$(mktemp -d "${TMPDIR:-/tmp}/mizar-android-e2e.XXXXXX")"
mkdir -p "$tmp/home" "$tmp/data" "$tmp/workspace"
host_pid=""
account_pid=""
booted_serial=""

cleanup() {
    status=$?
    if [ -n "$booted_serial" ]; then
        adb -s "$booted_serial" emu kill >/dev/null 2>&1 || true
        for _ in $(seq 1 60); do
            adb devices | grep -q "$booted_serial[[:space:]]*device" || break
            sleep 1
        done
    fi
    [ -n "$host_pid" ] && kill "$host_pid" >/dev/null 2>&1 || true
    [ -n "$account_pid" ] && kill "$account_pid" >/dev/null 2>&1 || true
    wait >/dev/null 2>&1 || true
    if [ "$status" -eq 0 ]; then
        rm -rf "$tmp"
    else
        echo "e2e-isolated: artefacts kept at $tmp (host.log, account.log, instrument.log)" >&2
    fi
    exit "$status"
}
trap cleanup EXIT

wait_for_http() {
    local url=$1 name=$2
    for _ in $(seq 1 50); do
        if curl -fsS --max-time 1 "$url" >/dev/null 2>&1; then
            return 0
        fi
        sleep 0.2
    done
    fail "$name did not answer at $url"
}

echo "== isolated fixtures (HOME=$tmp/home MIZAR_DATA_DIR=$tmp/data)"
HOME="$tmp/home" MIZAR_DATA_DIR="$tmp/data" \
    node scripts/account-mock.mjs --host 127.0.0.1 --port "$account_port" \
    --public "http://10.0.2.2:$account_port" >"$tmp/account.log" 2>&1 &
account_pid=$!
HOME="$tmp/home" MIZAR_DATA_DIR="$tmp/data" \
    node test/mock-host/mock-host.mjs --host 0.0.0.0 --port "$host_port" \
    --fixtures app/src/androidTest/assets/mock-host/fixtures.json \
    >"$tmp/host.log" 2>&1 &
host_pid=$!
wait_for_http "$account_url/healthz" "account mock"
wait_for_http "$host_url/health" "mock host"

echo "== host-side protocol selftests"
HOME="$tmp/home" MIZAR_DATA_DIR="$tmp/data" node test/mock-host/mock-host.mjs --selftest \
    >"$tmp/mock-host-selftest.log" 2>&1
HOME="$tmp/home" MIZAR_DATA_DIR="$tmp/data" node scripts/account-mock.mjs --selftest \
    >"$tmp/account-selftest.log" 2>&1
grep -q 'mock-host selftest: PASS' "$tmp/mock-host-selftest.log" \
    || fail "mock-host selftest did not pass (see $tmp/mock-host-selftest.log)"
grep -q 'all checks passed' "$tmp/account-selftest.log" \
    || fail "account-mock selftest did not pass (see $tmp/account-selftest.log)"
echo "ok: mock-host selftest + account-mock selftest"

if [ "$run_emulator" != "1" ]; then
    echo "e2e-isolated: host-side protocol walkthrough passed (device layer skipped; E2E_EMULATOR=$run_emulator)"
    exit 0
fi

# The device leg is serialized with the iOS work and with other emulators.
if pgrep -x xcodebuild >/dev/null 2>&1; then
    fail "xcodebuild is running; wait until it finishes before booting an Android emulator"
fi
if xcrun simctl list devices booted 2>/dev/null | grep -q '(Booted)'; then
    fail "an iOS simulator is booted; shut it down before booting an Android emulator"
fi
if [ -n "$(adb devices | awk 'NR>1 && $2 == "device" { print $1 }')" ]; then
    fail "an Android emulator/device is already connected; the script boots its own AVD"
fi
if ! "$ANDROID_HOME/emulator/emulator" -list-avds | grep -qx "$avd"; then
    fail "AVD $avd is not installed"
fi

if [ "${E2E_SKIP_GRADLE:-0}" != "1" ] || [ ! -f app/build/outputs/apk/debug/app-debug.apk ]; then
    echo "== building debug APK against the local account mock"
    ./gradlew --no-daemon --console=plain \
        -PmizarAccountBase="http://10.0.2.2:$account_port/account/v1" \
        :app:assembleDebug >"$tmp/gradle.log" 2>&1 \
        || { tail -40 "$tmp/gradle.log" >&2; fail "assembleDebug failed"; }
fi

port="${serial#emulator-}"
echo "== booting $avd on $serial"
"$ANDROID_HOME/emulator/emulator" -avd "$avd" -port "$port" \
    -no-window -no-audio -no-boot-anim -no-snapshot \
    >"$tmp/emulator.log" 2>&1 &
booted_serial="$serial"
adb -s "$serial" wait-for-device
for _ in $(seq 1 180); do
    if [ "$(adb -s "$serial" shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')" = "1" ]; then
        break
    fi
    sleep 2
done
[ "$(adb -s "$serial" shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')" = "1" ] \
    || fail "emulator did not finish booting"

echo "== installing and launching"
adb -s "$serial" install -r app/build/outputs/apk/debug/app-debug.apk >"$tmp/install.log" 2>&1 \
    || { cat "$tmp/install.log" >&2; fail "install failed"; }
adb -s "$serial" shell am force-stop me.shirazu.dshmizar
adb -s "$serial" shell monkey -p me.shirazu.dshmizar -c android.intent.category.LAUNCHER 1 \
    >"$tmp/launch.log" 2>&1

# Pair over the mock host's HTTP route. The account gate may keep the shell on
# the sign-in screen, so this asserts the pairing handshake itself; the full
# connect/narrative walkthrough above runs on the same protocol code.
pair_link="mizar://pair?h=10.0.2.2:$host_port&c=MOCK-1234&n=Mock%20Studio&v=1"
adb -s "$serial" shell am start -a android.intent.action.VIEW -d "'$pair_link'" me.shirazu.dshmizar \
    >"$tmp/deeplink.log" 2>&1 || true

for _ in $(seq 1 30); do
    if grep -q 'paired a device' "$tmp/host.log"; then
        break
    fi
    sleep 1
done
grep -q 'paired a device' "$tmp/host.log" \
    || { tail -30 "$tmp/host.log" >&2; fail "the app did not reach the isolated mock host pairing route"; }
if grep -Eq 'dshmizar(-1)?\.shirazu-nagisa\.com' "$tmp/host.log"; then
    fail "mock host log mentions the production relay"
fi
echo "ok: device paired with isolated mock host $(grep -c 'paired a device' "$tmp/host.log") time(s)"

adb -s "$serial" emu kill >/dev/null 2>&1 || true
for _ in $(seq 1 60); do
    adb devices | grep -q "$serial[[:space:]]*device" || break
    sleep 1
done
booted_serial=""
echo "e2e-isolated: PASS (isolated HOME/MIZAR_DATA_DIR, loopback fixtures only)"
