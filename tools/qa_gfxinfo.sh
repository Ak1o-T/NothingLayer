#!/usr/bin/env bash
# NothingLayer 120Hz QA benchmark script (SystemUI shade + Launcher App Drawer)
set -euo pipefail

echo "=== NothingLayer 120Hz QA Benchmark ==="
echo "Device: $(adb shell getprop ro.product.model | tr -d '\r') (Android $(adb shell getprop ro.build.version.release | tr -d '\r'))"

check_pkg() {
    local pkg="$1"
    local max_jank="$2"
    local max_p99="$3"
    local tmpf
    tmpf="$(mktemp)"
    adb shell dumpsys gfxinfo "$pkg" > "$tmpf"
    python3 - "$pkg" "$max_jank" "$max_p99" "$tmpf" <<'PY'
import re, sys
pkg, max_jank, max_p99, path = sys.argv[1], float(sys.argv[2]), int(sys.argv[3]), sys.argv[4]
with open(path, "r", encoding="utf-8", errors="replace") as f:
    txt = f.read()
tot = re.search(r"Total frames rendered:\s*(\d+)", txt)
jank = re.search(r"Janky frames:\s*\d+\s*\(([\d.]+)%\)", txt)
p90 = re.search(r"90th percentile:\s*(\d+)ms", txt)
p95 = re.search(r"95th percentile:\s*(\d+)ms", txt)
p99 = re.search(r"99th percentile:\s*(\d+)ms", txt)
miss = re.search(r"Number Missed Vsync:\s*(\d+)", txt)
if not (tot and jank and p99 and miss):
    print(f"[{pkg}] FAIL: incomplete gfxinfo output")
    sys.exit(1)
j, p99v, mv = float(jank.group(1)), int(p99.group(1)), int(miss.group(1))
status = "PASS" if (j <= max_jank and p99v <= max_p99 and mv == 0) else "WARN"
print(f"[{pkg}] {status}: frames={tot.group(1)} janky={j:.2f}% (<= {max_jank}%) 90th={p90.group(1) if p90 else '?'}ms 95th={p95.group(1) if p95 else '?'}ms 99th={p99v}ms (<= {max_p99}ms) missedVsync={mv}")
PY
    rm -f "$tmpf"
}

# 1. Shade 3x
adb shell input keyevent KEYCODE_HOME
adb shell dumpsys gfxinfo com.android.systemui reset >/dev/null
for i in 1 2 3; do
    adb shell input swipe 630 60 630 1800 280
    sleep 0.4
    adb shell input swipe 630 2000 630 300 250
    sleep 0.4
done
check_pkg com.android.systemui 2.0 24

# 2. App Drawer 2x
adb shell dumpsys gfxinfo com.nothing.launcher reset >/dev/null
for i in 1 2; do
    adb shell input swipe 630 2200 630 700 250
    sleep 0.4
    adb shell input swipe 630 1800 630 600 200
    sleep 0.4
    adb shell input keyevent KEYCODE_HOME
    sleep 0.4
done
check_pkg com.nothing.launcher 1.5 24

# 3. PrefsProvider UID 2000 rejection check
if adb shell su 2000 content call --uri content://com.nothing.blurshortcuts.prefs --method get_prefs 2>&1 | grep -q "SecurityException"; then
    echo "[PrefsProvider] PASS: shell UID 2000 rejected with SecurityException"
else
    echo "[PrefsProvider] FAIL: shell UID 2000 was not rejected!"
fi

# 4. Logcat errors
errs="$(adb logcat -d -s NothingBlur:E NothingLayerDrawer:E NothingBlurIcons:E AndroidRuntime:E)"
if [ -z "$errs" ]; then
    echo "[Logcat] PASS: 0 errors/crashes"
else
    echo "[Logcat] WARN:"
    echo "$errs"
fi
