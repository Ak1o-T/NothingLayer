#!/usr/bin/env bash
# NothingLayer 120Hz QA benchmark script (SystemUI shade/volume + Launcher App Drawer/Recents)
set -euo pipefail

SERIAL="${1:-${ANDROID_SERIAL:-00019156O000893}}"
ADB="adb -s ${SERIAL}"
FAIL_COUNT=0

echo "=== NothingLayer 120Hz QA Benchmark ==="
echo "Serial: ${SERIAL}"
echo "Device: $(${ADB} shell getprop ro.product.model | tr -d '\r') (Android $(${ADB} shell getprop ro.build.version.release | tr -d '\r'))"

check_run() {
    local label="$1"
    local pkg="$2"
    local max_jank="$3"
    local max_p99="$4"
    local max_missed="$5"
    local tmpf
    tmpf="$(mktemp)"
    ${ADB} shell dumpsys gfxinfo "${pkg}" > "${tmpf}"
    if ! python3 - "${label}" "${max_jank}" "${max_p99}" "${max_missed}" "${tmpf}" <<'PY'
import re, sys
label, max_jank, max_p99, max_missed, path = (
    sys.argv[1], float(sys.argv[2]), int(sys.argv[3]), int(sys.argv[4]), sys.argv[5]
)
with open(path, "r", encoding="utf-8", errors="replace") as f:
    txt = f.read()
tot = re.search(r"Total frames rendered:\s*(\d+)", txt)
jank = re.search(r"Janky frames:\s*\d+\s*\(([\d.]+)%\)", txt)
p90 = re.search(r"90th percentile:\s*(\d+)ms", txt)
p95 = re.search(r"95th percentile:\s*(\d+)ms", txt)
p99 = re.search(r"99th percentile:\s*(\d+)ms", txt)
miss = re.search(r"Number Missed Vsync:\s*(\d+)", txt)
if not (tot and jank and p99 and miss):
    print(f"[{label}] FAIL: incomplete gfxinfo output")
    sys.exit(1)
j, p99v, mv = float(jank.group(1)), int(p99.group(1)), int(miss.group(1))
jank_ok = (max_jank < 0) or (j <= max_jank)
p99_ok = (max_p99 < 0) or (p99v <= max_p99)
miss_ok = (max_missed < 0) or (mv <= max_missed)
ok = jank_ok and p99_ok and miss_ok
status = "PASS" if ok else "FAIL"
limits = []
if max_jank >= 0:
    limits.append(f"jank<={max_jank}%")
if max_p99 >= 0:
    limits.append(f"p99<={max_p99}ms")
if max_missed >= 0:
    limits.append(f"missed<={max_missed}")
lim_str = ", ".join(limits)
print(
    f"[{label}] {status}: frames={tot.group(1)} janky={j:.2f}% "
    f"90th={p90.group(1) if p90 else '?'}ms 95th={p95.group(1) if p95 else '?'}ms "
    f"99th={p99v}ms missedVsync={mv} ({lim_str})"
)
sys.exit(0 if ok else 1)
PY
    then
        FAIL_COUNT=$((FAIL_COUNT + 1))
    fi
    rm -f "${tmpf}"
}

# Wake and return home
${ADB} shell input keyevent KEYCODE_WAKEUP >/dev/null 2>&1 || true
${ADB} shell input keyevent KEYCODE_HOME >/dev/null 2>&1 || true
sleep 1.2

# 1. SystemUI Shade (3 separate runs, reset before each, 2.0s settle)
for i in 1 2 3; do
    ${ADB} shell dumpsys gfxinfo com.android.systemui reset >/dev/null
    ${ADB} shell input swipe 630 60 630 1800 280
    sleep 2.0
    ${ADB} shell input swipe 630 2000 630 300 250
    sleep 2.0
    check_run "Shade #${i}" com.android.systemui 2.0 24 0
done

# 2. App Drawer Open & Scroll (2 separate runs each, reset before each, 2.0s settle)
for i in 1 2; do
    ${ADB} shell input keyevent KEYCODE_HOME
    sleep 1.2
    ${ADB} shell dumpsys gfxinfo com.nothing.launcher reset >/dev/null
    ${ADB} shell input swipe 630 2200 630 700 250
    sleep 2.0
    check_run "AppDrawer Open #${i}" com.nothing.launcher 1.5 24 -1

    ${ADB} shell dumpsys gfxinfo com.nothing.launcher reset >/dev/null
    ${ADB} shell input swipe 630 1800 630 500 220
    sleep 2.0
    check_run "AppDrawer Scroll #${i}" com.nothing.launcher 1.5 24 -1

    ${ADB} shell input keyevent KEYCODE_HOME
    sleep 1.8
done

# 3. Volume panel (jank <= 2.0%, p99 <= 24ms, missedVsync == 0)
${ADB} shell dumpsys gfxinfo com.android.systemui reset >/dev/null
${ADB} shell input keyevent KEYCODE_VOLUME_UP
sleep 1.0
${ADB} shell input keyevent KEYCODE_VOLUME_DOWN
sleep 2.2
check_run "Volume" com.android.systemui 2.0 24 0

# 4. Recents (3 separate runs, jank <= 2.0%, p99 <= 24ms, missedVsync == 0)
for i in 1 2 3; do
    ${ADB} shell input keyevent KEYCODE_HOME
    sleep 1.2
    ${ADB} shell dumpsys gfxinfo com.nothing.launcher reset >/dev/null
    ${ADB} shell input keyevent KEYCODE_APP_SWITCH
    sleep 2.0
    ${ADB} shell input keyevent KEYCODE_HOME
    sleep 1.8
    check_run "Recents #${i}" com.nothing.launcher 2.0 24 0
done

# 5. PrefsProvider UID 2000 rejection check
if ${ADB} shell su 2000 content call --uri content://com.nothing.blurshortcuts.prefs --method get_prefs 2>&1 | grep -q "SecurityException"; then
    echo "[PrefsProvider] PASS: shell UID 2000 rejected with SecurityException"
else
    echo "[PrefsProvider] FAIL: shell UID 2000 was not rejected!"
    FAIL_COUNT=$((FAIL_COUNT + 1))
fi

# 6. Crash buffer check
crashes="$(${ADB} shell logcat -b crash -d | tr -d '\r')"
if [ -z "${crashes}" ]; then
    echo "[CrashLog] PASS: logcat -b crash is empty"
else
    echo "[CrashLog] FAIL: crashes detected:"
    echo "${crashes}"
    FAIL_COUNT=$((FAIL_COUNT + 1))
fi

# 7. Logcat error check
errs="$(${ADB} logcat -d -s NothingBlur:E NothingLayerDrawer:E NothingBlurIcons:E AndroidRuntime:E | grep -v "^--------- beginning of" || true)"
if [ -z "${errs}" ]; then
    echo "[Logcat] PASS: 0 errors"
else
    echo "[Logcat] FAIL: errors detected:"
    echo "${errs}"
    FAIL_COUNT=$((FAIL_COUNT + 1))
fi

echo "=== Summary ==="
if [ "${FAIL_COUNT}" -eq 0 ]; then
    echo "OVERALL: PASS"
    exit 0
else
    echo "OVERALL: FAIL (${FAIL_COUNT} check(s) failed)"
    exit 1
fi
