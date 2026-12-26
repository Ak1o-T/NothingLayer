#!/usr/bin/env bash
# NothingLayer 120Hz QA benchmark script (hard-gated UI state detectors, warm-up, min-frame validation)
set -euo pipefail

SERIAL="${1:-${ANDROID_SERIAL:-00019156O000893}}"
ADB="adb -s ${SERIAL}"
FAIL_COUNT=0
INVALID_COUNT=0
RETRY_COUNT=0
RESULTS_FILE="$(mktemp)"
trap 'rm -f "${RESULTS_FILE}"' EXIT

echo "=== NothingLayer 120Hz QA Benchmark ==="
echo "Serial: ${SERIAL}"
echo "Device: $(${ADB} shell getprop ro.product.model | tr -d '\r') (Android $(${ADB} shell getprop ro.build.version.release | tr -d '\r'))"

is_shade_open() {
    ${ADB} shell dumpsys window | grep -q "mCurrentFocus=Window{.*NotificationShade}"
}

is_volume_visible() {
    ${ADB} shell dumpsys window | grep -q "WindowStateAnimator{.*VolumeDialog}"
}

is_launcher_focused() {
    ${ADB} shell dumpsys window | grep -q "mCurrentFocus=Window{.*com.nothing.launcher"
}

is_drawer_open() {
    is_launcher_focused && ${ADB} shell dumpsys activity com.nothing.launcher | grep -qE "mCurrentStableState:AllApps|mState:AllApps"
}

is_recents_open() {
    is_launcher_focused && ${ADB} shell dumpsys activity com.nothing.launcher | grep -qE "mCurrentStableState:Overview|mState:Overview"
}

is_launcher_home() {
    is_launcher_focused && ${ADB} shell dumpsys activity com.nothing.launcher | grep -qE "mCurrentStableState:Normal|mState:Normal"
}

wait_volume_hidden() {
    local tries="${1:-6}"
    local k
    for k in $(seq 1 "${tries}"); do
        if ! is_volume_visible; then
            return 0
        fi
        if [ "${k}" -eq 1 ]; then
            ${ADB} shell input keyevent KEYCODE_BACK >/dev/null 2>&1 || true
        fi
        sleep 1.0
    done
    ! is_volume_visible
}

parse_and_record() {
    local group="$1"
    local label="$2"
    local pkg="$3"
    local max_jank="$4"
    local max_p99="$5"
    local max_missed="$6"
    local min_frames="$7"
    local tmpf
    tmpf="$(mktemp)"
    ${ADB} shell dumpsys gfxinfo "${pkg}" > "${tmpf}"
    local rc=0
    python3 - "${group}" "${label}" "${max_jank}" "${max_p99}" "${max_missed}" "${min_frames}" "${tmpf}" "${RESULTS_FILE}" <<'PY' || rc=$?
import re, sys
group, label, max_jank, max_p99, max_missed, min_frames, path, res_path = (
    sys.argv[1], sys.argv[2], float(sys.argv[3]), int(sys.argv[4]), int(sys.argv[5]),
    int(sys.argv[6]), sys.argv[7], sys.argv[8]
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
    print(f"[{label}] INVALID: incomplete gfxinfo output")
    sys.exit(2)
frames = int(tot.group(1))
j = float(jank.group(1))
p90v = int(p90.group(1)) if p90 else -1
p95v = int(p95.group(1)) if p95 else -1
p99v = int(p99.group(1))
mv = int(miss.group(1))
if frames < min_frames:
    print(f"[{label}] INVALID: frames={frames} < min={min_frames} (janky={j:.2f}% 99th={p99v}ms missed={mv})")
    sys.exit(2)
ok = (j <= max_jank) and (p99v <= max_p99) and (mv <= max_missed)
status = "PASS" if ok else "FAIL"
print(
    f"[{label}] {status}: frames={frames} janky={j:.2f}% "
    f"90th={p90v}ms 95th={p95v}ms 99th={p99v}ms missedVsync={mv} "
    f"(jank<={max_jank}%, p99<={max_p99}ms, missed<={max_missed})"
)
with open(res_path, "a", encoding="utf-8") as rf:
    rf.write(f"{group}\t{label}\t{status}\t{frames}\t{j:.2f}\t{p90v}\t{p95v}\t{p99v}\t{mv}\n")
sys.exit(0 if ok else 1)
PY
    rm -f "${tmpf}"
    return "${rc}"
}

# 0. Warm-up (discarded) so caches/JIT/compositor are hot before measurements
echo "--- Warm-up (discarded) ---"
${ADB} shell input keyevent KEYCODE_WAKEUP >/dev/null 2>&1 || true
${ADB} shell input keyevent KEYCODE_HOME >/dev/null 2>&1 || true
sleep 1.0
for _ in 1 2; do
    ${ADB} shell input swipe 630 60 630 1800 280
    sleep 1.2
    ${ADB} shell input swipe 630 2000 630 300 250
    sleep 1.0
done
${ADB} shell input swipe 630 2200 630 700 250
sleep 1.0
${ADB} shell input swipe 630 1800 630 500 220
sleep 0.8
${ADB} shell input keyevent KEYCODE_HOME
sleep 0.8
${ADB} shell input keyevent KEYCODE_APP_SWITCH
sleep 1.0
${ADB} shell input keyevent KEYCODE_HOME
sleep 0.8
${ADB} shell input keyevent KEYCODE_VOLUME_UP
sleep 0.8
${ADB} shell input keyevent KEYCODE_VOLUME_DOWN
sleep 2.0

# 1. SystemUI Shade (3 separate runs, hard-gated open & close state, min 150 frames)
for i in 1 2 3; do
    run_rc=2
    for attempt in 1 2 3; do
        ${ADB} shell input keyevent KEYCODE_HOME
        sleep 1.0
        ${ADB} shell dumpsys gfxinfo com.android.systemui reset >/dev/null
        opened=0
        for sw in 1 2; do
            ${ADB} shell input swipe 630 60 630 1800 280
            sleep 1.8
            if is_shade_open; then
                opened=1
                break
            fi
            RETRY_COUNT=$((RETRY_COUNT + 1))
            echo "[Shade #${i} attempt ${attempt}] state: shade_open=false (swipe ${sw}/2)"
        done
        if [ "${opened}" -ne 1 ]; then
            INVALID_COUNT=$((INVALID_COUNT + 1))
            echo "[Shade #${i} attempt ${attempt}] INVALID: NotificationShade failed to open"
            continue
        fi
        closed=0
        for sw in 1 2; do
            ${ADB} shell input swipe 630 2000 630 300 250
            sleep 1.8
            if ! is_shade_open; then
                closed=1
                break
            fi
            RETRY_COUNT=$((RETRY_COUNT + 1))
            echo "[Shade #${i} attempt ${attempt}] state: shade_closed=false (swipe ${sw}/2)"
        done
        if [ "${closed}" -ne 1 ]; then
            ${ADB} shell input keyevent KEYCODE_HOME
            sleep 1.0
            INVALID_COUNT=$((INVALID_COUNT + 1))
            echo "[Shade #${i} attempt ${attempt}] INVALID: NotificationShade failed to close"
            continue
        fi
        echo "[Shade #${i} attempt ${attempt}] state: shade_open=true shade_closed=true"
        run_rc=0
        parse_and_record "Shade" "Shade #${i}" com.android.systemui 2.0 24 0 150 || run_rc=$?
        if [ "${run_rc}" -ne 2 ]; then
            break
        fi
        INVALID_COUNT=$((INVALID_COUNT + 1))
        RETRY_COUNT=$((RETRY_COUNT + 1))
    done
    if [ "${run_rc}" -ne 0 ]; then
        FAIL_COUNT=$((FAIL_COUNT + 1))
    fi
done

# 2. App Drawer Open & Scroll (2 separate runs each, hard-gated StateManager:AllApps, min 150 / 100 frames)
for i in 1 2; do
    open_rc=2
    for attempt in 1 2 3; do
        ${ADB} shell input keyevent KEYCODE_HOME
        sleep 1.2
        if ! is_launcher_home; then
            INVALID_COUNT=$((INVALID_COUNT + 1))
            RETRY_COUNT=$((RETRY_COUNT + 1))
            echo "[AppDrawer Open #${i} attempt ${attempt}] INVALID: launcher not in Normal before open"
            continue
        fi
        ${ADB} shell dumpsys gfxinfo com.nothing.launcher reset >/dev/null
        ${ADB} shell input swipe 630 2200 630 700 250
        sleep 1.8
        if ! is_drawer_open; then
            INVALID_COUNT=$((INVALID_COUNT + 1))
            RETRY_COUNT=$((RETRY_COUNT + 1))
            echo "[AppDrawer Open #${i} attempt ${attempt}] INVALID: state drawer_open=false"
            continue
        fi
        echo "[AppDrawer Open #${i} attempt ${attempt}] state: launcher_home=true drawer_open=true"
        open_rc=0
        parse_and_record "AppDrawerOpen" "AppDrawer Open #${i}" com.nothing.launcher 1.5 24 0 150 || open_rc=$?
        if [ "${open_rc}" -ne 2 ]; then
            break
        fi
        INVALID_COUNT=$((INVALID_COUNT + 1))
        RETRY_COUNT=$((RETRY_COUNT + 1))
    done
    if [ "${open_rc}" -ne 0 ]; then
        FAIL_COUNT=$((FAIL_COUNT + 1))
    fi

    scroll_rc=2
    for attempt in 1 2 3; do
        if ! is_drawer_open; then
            ${ADB} shell input swipe 630 2200 630 700 250
            sleep 1.5
            if ! is_drawer_open; then
                INVALID_COUNT=$((INVALID_COUNT + 1))
                RETRY_COUNT=$((RETRY_COUNT + 1))
                echo "[AppDrawer Scroll #${i} attempt ${attempt}] INVALID: state drawer_open=false before scroll"
                continue
            fi
        fi
        ${ADB} shell dumpsys gfxinfo com.nothing.launcher reset >/dev/null
        ${ADB} shell input swipe 630 1800 630 500 220
        sleep 1.8
        if ! is_drawer_open; then
            INVALID_COUNT=$((INVALID_COUNT + 1))
            RETRY_COUNT=$((RETRY_COUNT + 1))
            echo "[AppDrawer Scroll #${i} attempt ${attempt}] INVALID: state drawer_open=false after scroll"
            continue
        fi
        echo "[AppDrawer Scroll #${i} attempt ${attempt}] state: drawer_open=true (before+after)"
        scroll_rc=0
        parse_and_record "AppDrawerScroll" "AppDrawer Scroll #${i}" com.nothing.launcher 1.5 24 0 100 || scroll_rc=$?
        if [ "${scroll_rc}" -ne 2 ]; then
            break
        fi
        INVALID_COUNT=$((INVALID_COUNT + 1))
        RETRY_COUNT=$((RETRY_COUNT + 1))
    done
    if [ "${scroll_rc}" -ne 0 ]; then
        FAIL_COUNT=$((FAIL_COUNT + 1))
    fi

    ${ADB} shell input keyevent KEYCODE_HOME
    sleep 1.5
done

# 3. Volume panel (hard-gated VolumeDialog visible, min 30 frames)
vol_rc=2
for attempt in 1 2 3; do
    if ! wait_volume_hidden 6; then
        INVALID_COUNT=$((INVALID_COUNT + 1))
        RETRY_COUNT=$((RETRY_COUNT + 1))
        echo "[Volume attempt ${attempt}] INVALID: VolumeDialog did not hide before attempt"
        continue
    fi
    ${ADB} shell input keyevent KEYCODE_HOME
    sleep 0.6
    ${ADB} shell dumpsys gfxinfo com.android.systemui reset >/dev/null
    vol_shown=0
    for kp in 1 2; do
        ${ADB} shell input keyevent KEYCODE_VOLUME_UP
        sleep 0.6
        if is_volume_visible; then
            vol_shown=1
            break
        fi
        RETRY_COUNT=$((RETRY_COUNT + 1))
        echo "[Volume attempt ${attempt}] state: volume_visible=false (key ${kp}/2)"
    done
    if [ "${vol_shown}" -ne 1 ]; then
        INVALID_COUNT=$((INVALID_COUNT + 1))
        echo "[Volume attempt ${attempt}] INVALID: VolumeDialog not visible"
        sleep 1.0
        continue
    fi
    echo "[Volume attempt ${attempt}] state: volume_visible=true"
    sleep 0.4
    ${ADB} shell input keyevent KEYCODE_VOLUME_DOWN
    sleep 2.2
    vol_rc=0
    parse_and_record "Volume" "Volume" com.android.systemui 2.0 24 0 30 || vol_rc=$?
    if ! wait_volume_hidden 6; then
        RETRY_COUNT=$((RETRY_COUNT + 1))
        echo "[Volume attempt ${attempt}] WARN: VolumeDialog still present after hide timeout"
    fi
    if [ "${vol_rc}" -ne 2 ]; then
        break
    fi
    INVALID_COUNT=$((INVALID_COUNT + 1))
    RETRY_COUNT=$((RETRY_COUNT + 1))
done
if [ "${vol_rc}" -ne 0 ]; then
    FAIL_COUNT=$((FAIL_COUNT + 1))
fi

# 4. Recents (3 separate runs, hard-gated StateManager:Overview, min 100 frames)
for i in 1 2 3; do
    rec_rc=2
    for attempt in 1 2 3; do
        ${ADB} shell input keyevent KEYCODE_HOME
        sleep 1.2
        if ! is_launcher_home; then
            INVALID_COUNT=$((INVALID_COUNT + 1))
            RETRY_COUNT=$((RETRY_COUNT + 1))
            echo "[Recents #${i} attempt ${attempt}] INVALID: launcher not in Normal before open"
            continue
        fi
        ${ADB} shell dumpsys gfxinfo com.nothing.launcher reset >/dev/null
        ${ADB} shell input keyevent KEYCODE_APP_SWITCH
        sleep 1.8
        if ! is_recents_open; then
            INVALID_COUNT=$((INVALID_COUNT + 1))
            RETRY_COUNT=$((RETRY_COUNT + 1))
            echo "[Recents #${i} attempt ${attempt}] INVALID: state recents_open=false"
            continue
        fi
        echo "[Recents #${i} attempt ${attempt}] state: launcher_home=true recents_open=true"
        ${ADB} shell input keyevent KEYCODE_HOME
        sleep 1.8
        if ! is_launcher_home; then
            INVALID_COUNT=$((INVALID_COUNT + 1))
            RETRY_COUNT=$((RETRY_COUNT + 1))
            echo "[Recents #${i} attempt ${attempt}] INVALID: launcher not in Normal after close"
            continue
        fi
        rec_rc=0
        parse_and_record "Recents" "Recents #${i}" com.nothing.launcher 2.0 24 0 100 || rec_rc=$?
        if [ "${rec_rc}" -ne 2 ]; then
            break
        fi
        INVALID_COUNT=$((INVALID_COUNT + 1))
        RETRY_COUNT=$((RETRY_COUNT + 1))
    done
    if [ "${rec_rc}" -ne 0 ]; then
        FAIL_COUNT=$((FAIL_COUNT + 1))
    fi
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

# 7. Logcat error check (all module tags + AndroidRuntime)
errs="$(${ADB} logcat -d -s NothingBlurBouncer:E NothingBlurDex:E NothingBlurIcons:E NothingBlurLauncherPerf:E NothingBlurLauncherUX:E NothingBlurLS:E NothingBlurLSAnim:E NothingBlurMotion:E NothingBlurNav:E NothingLayer:E NothingLayerDrawer:E NothingLayerGlass:E AndroidRuntime:E | grep -v "^--------- beginning of" || true)"
if [ -z "${errs}" ]; then
    echo "[Logcat] PASS: 0 errors"
else
    echo "[Logcat] FAIL: errors detected:"
    echo "${errs}"
    FAIL_COUNT=$((FAIL_COUNT + 1))
fi

echo "=== Series Summary (median / worst) ==="
echo "Invalid attempts: ${INVALID_COUNT}, Retries: ${RETRY_COUNT}"
python3 - "${RESULTS_FILE}" <<'PY'
import statistics, sys
from collections import defaultdict
groups = defaultdict(list)
with open(sys.argv[1], "r", encoding="utf-8") as f:
    for line in f:
        parts = line.rstrip("\n").split("\t")
        if len(parts) < 9:
            continue
        g, lbl, st, fr, jk, p90, p95, p99, mv = parts
        groups[g].append((st, int(fr), float(jk), int(p99), int(mv)))
for g, rows in groups.items():
    jks = [r[2] for r in rows]
    p99s = [r[3] for r in rows]
    mvs = [r[4] for r in rows]
    passes = sum(1 for r in rows if r[0] == "PASS")
    print(
        f"  {g:16s}: {passes}/{len(rows)} PASS | "
        f"jank med={statistics.median(jks):.2f}% worst={max(jks):.2f}% | "
        f"p99 med={statistics.median(p99s):.0f}ms worst={max(p99s)}ms | "
        f"missed med={statistics.median(mvs):.0f} worst={max(mvs)}"
    )
PY

echo "=== Summary ==="
if [ "${FAIL_COUNT}" -eq 0 ]; then
    echo "OVERALL: PASS"
    exit 0
else
    echo "OVERALL: FAIL (${FAIL_COUNT} check(s) failed, invalid=${INVALID_COUNT}, retries=${RETRY_COUNT})"
    exit 1
fi
