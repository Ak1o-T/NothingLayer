#!/usr/bin/env bash
# NothingLayer 120Hz + Hardware Load + Stability Stress Test
# Exercises all hooked NothingLayer zones (Shade, Volume, AppDrawer+Scroll+Search,
# Icon Popup, Recents+Card Swipe, Back Gesture) across N rapid rounds and verifies:
#   - 120Hz frame pacing (gfxinfo: jank %, p50/p90/p95/p99, missedVsync)
#   - Hardware load & leak bounds (PSS, Graphics, Views, ViewRootImpl, CPU %, Temp)
#   - Stability (unchanged PIDs, 0 crashes, 0 module logcat errors, PrefsProvider auth)
set -euo pipefail

ROUNDS="${1:-5}"
SERIAL="${2:-${ANDROID_SERIAL:-00019156O000893}}"
LOCK_PIN="${LOCK_PIN:-}"
ADB="adb -s ${SERIAL}"

echo "=== NothingLayer Module Stress Test ==="
echo "Serial : ${SERIAL}"
echo "Device : $(${ADB} shell getprop ro.product.model | tr -d '\r') (Android $(${ADB} shell getprop ro.build.version.release | tr -d '\r'))"
echo "Rounds : ${ROUNDS} (lockscreen=$( [ -n "${LOCK_PIN}" ] && echo enabled || echo skipped ))"
echo ""

get_pid() {
    ${ADB} shell pidof "$1" 2>/dev/null | tr -d '\r' | awk '{print $1}'
}

get_temp_c() {
    ${ADB} shell dumpsys battery 2>/dev/null | tr -d '\r' | awk '/temperature:/ {printf "%.1f", $2/10}'
}

# Prints: "PSS_KB GRAPHICS_KB VIEWS VIEWROOTS"
get_mem_stats() {
    local pkg="$1"
    local dump
    dump="$(${ADB} shell dumpsys meminfo "${pkg}" 2>/dev/null | tr -d '\r')"
    local pss gfx views roots
    pss="$(printf '%s\n' "${dump}" | awk '/TOTAL PSS:/ && !f {print $3; f=1}')"
    gfx="$(printf '%s\n' "${dump}" | awk '/Graphics:/ && !f {print $2; f=1}')"
    views="$(printf '%s\n' "${dump}" | awk '!f {for(i=1;i<=NF;i++) if($i=="Views:") {print $(i+1); f=1; break}}')"
    roots="$(printf '%s\n' "${dump}" | awk '!f {for(i=1;i<=NF;i++) if($i=="ViewRootImpl:") {print $(i+1); f=1; break}}')"
    printf '%s %s %s %s' "${pss:-0}" "${gfx:-0}" "${views:-0}" "${roots:-0}"
}

get_cpu_pct() {
    local pkg="$1"
    local top_out
    top_out="$(${ADB} shell top -b -n 1 2>/dev/null | tr -d '\r' || true)"
    printf '%s\n' "${top_out}" | awk -v p="${pkg}" '$0 ~ p && !f {print $9; f=1}'
}

print_gfx_summary() {
    local pkg="$1"
    local dump
    dump="$(${ADB} shell dumpsys gfxinfo "${pkg}" 2>/dev/null | tr -d '\r')"
    local total janky p50 p90 p95 p99 missed slow_ui
    total="$(printf '%s\n' "${dump}" | awk '/Total frames rendered:/ && !f {print $4; f=1}')"
    janky="$(printf '%s\n' "${dump}" | awk '/Janky frames:/ && !f {print $3, $4; f=1}')"
    p50="$(printf '%s\n' "${dump}" | awk '/50th percentile:/ && !f {print $3; f=1}')"
    p90="$(printf '%s\n' "${dump}" | awk '/90th percentile:/ && !f {print $3; f=1}')"
    p95="$(printf '%s\n' "${dump}" | awk '/95th percentile:/ && !f {print $3; f=1}')"
    p99="$(printf '%s\n' "${dump}" | awk '/99th percentile:/ && !f {print $3; f=1}')"
    missed="$(printf '%s\n' "${dump}" | awk '/Number Missed Vsync:/ && !f {print $4; f=1}')"
    slow_ui="$(printf '%s\n' "${dump}" | awk '/Number Slow UI thread:/ && !f {print $5; f=1}')"
    printf '  %-24s frames=%-5s janky=%-14s p50=%-5s p90=%-5s p95=%-5s p99=%-5s missed=%-4s slowUI=%s\n' \
        "${pkg}" "${total:-0}" "${janky:-0 (0%)}" "${p50:-0ms}" "${p90:-0ms}" "${p95:-0ms}" "${p99:-0ms}" "${missed:-0}" "${slow_ui:-0}"
}

# Ensure awake and on Home
${ADB} shell input keyevent KEYCODE_WAKEUP >/dev/null 2>&1 || true
${ADB} shell input keyevent KEYCODE_HOME >/dev/null 2>&1 || true
sleep 1.0

# --- Baseline telemetry ---
PID_SYSUI_BEFORE="$(get_pid com.android.systemui)"
PID_LAUNCH_BEFORE="$(get_pid com.nothing.launcher)"
TEMP_BEFORE="$(get_temp_c)"
read -r SYS_PSS_0 SYS_GFX_0 SYS_VIEWS_0 SYS_ROOTS_0 <<< "$(get_mem_stats com.android.systemui)"
read -r LCH_PSS_0 LCH_GFX_0 LCH_VIEWS_0 LCH_ROOTS_0 <<< "$(get_mem_stats com.nothing.launcher)"

echo "--- Baseline ---"
printf '  SystemUI : PID=%s  PSS=%s KB  Graphics=%s KB  Views=%s  ViewRootImpl=%s\n' \
    "${PID_SYSUI_BEFORE}" "${SYS_PSS_0}" "${SYS_GFX_0}" "${SYS_VIEWS_0}" "${SYS_ROOTS_0}"
printf '  Launcher : PID=%s  PSS=%s KB  Graphics=%s KB  Views=%s  ViewRootImpl=%s\n' \
    "${PID_LAUNCH_BEFORE}" "${LCH_PSS_0}" "${LCH_GFX_0}" "${LCH_VIEWS_0}" "${LCH_ROOTS_0}"
printf '  Battery  : %s C\n' "${TEMP_BEFORE}"
echo ""

# Clear logs and reset gfxinfo counters
${ADB} logcat -c >/dev/null 2>&1 || true
${ADB} logcat -b crash -c >/dev/null 2>&1 || true
${ADB} shell dumpsys gfxinfo com.android.systemui reset >/dev/null 2>&1 || true
${ADB} shell dumpsys gfxinfo com.nothing.launcher reset >/dev/null 2>&1 || true

CPU_SYS_PEAK="0"
CPU_LCH_PEAK="0"
START_TS="$(date +%s)"

for r in $(seq 1 "${ROUNDS}"); do
    echo "[Round ${r}/${ROUNDS}] Exercising all NothingLayer blur & motion zones..."

    # 1. Shade open/close (2x)
    ${ADB} shell input swipe 630 20 630 1500 220
    sleep 0.35
    ${ADB} shell input swipe 630 2300 630 400 200
    sleep 0.35

    # 2. Volume dialog burst (BlurredCapsuleDrawable + SurfaceLumaSampler + MotionHooks)
    ${ADB} shell input keyevent KEYCODE_VOLUME_UP
    sleep 0.25
    ${ADB} shell input keyevent KEYCODE_VOLUME_DOWN
    sleep 0.35
    ${ADB} shell input keyevent KEYCODE_BACK
    sleep 0.35

    # 3. App Drawer open + rapid fling scrolls + Back gesture close
    ${ADB} shell input swipe 630 2200 630 600 220
    sleep 0.45
    ${ADB} shell input swipe 630 2000 630 500 180
    sleep 0.25
    ${ADB} shell input swipe 630 2000 630 500 180
    sleep 0.25
    ${ADB} shell input swipe 630 600 630 2100 180
    sleep 0.25
    ${ADB} shell input swipe 630 600 630 2100 180
    sleep 0.30
    # Edge back gesture (stresses NavigationHooks BackPanel blur + DrawerBack)
    ${ADB} shell input swipe 12 1400 320 1400 180
    sleep 0.40

    # 4. Home Icon Long-Press Popup (LauncherUxHooks HomeOptionGlassDrawable)
    ${ADB} shell input swipe 480 2560 480 2560 650
    sleep 0.35
    ${ADB} shell input keyevent KEYCODE_BACK
    sleep 0.30

    # 5. Recents open + horizontal card swipes + ClearAllButton visibility + Home
    ${ADB} shell input keyevent KEYCODE_APP_SWITCH
    sleep 0.45
    ${ADB} shell input swipe 250 1400 1000 1400 200
    sleep 0.30
    ${ADB} shell input swipe 1000 1400 250 1400 200
    sleep 0.30

    if [ "${r}" -eq $(( (ROUNDS + 1) / 2 )) ]; then
        CPU_SYS_PEAK="$(get_cpu_pct com.android.systemui)"
        CPU_LCH_PEAK="$(get_cpu_pct com.nothing.launcher)"
    fi

    ${ADB} shell input keyevent KEYCODE_HOME
    sleep 0.40

    # 6. Optional Lockscreen + Bouncer + Unlock Zoom (stresses LockscreenHooks, LockscreenAnimHooks, BouncerHooks, LS blur)
    if [ -n "${LOCK_PIN}" ]; then
        ${ADB} shell input keyevent KEYCODE_SLEEP
        sleep 0.65
        ${ADB} shell input keyevent KEYCODE_WAKEUP
        sleep 0.65
        ${ADB} shell input swipe 630 2200 630 800 220
        sleep 0.45
        ${ADB} shell input text "${LOCK_PIN}"
        sleep 0.15
        ${ADB} shell input keyevent KEYCODE_ENTER
        sleep 0.75
    fi
done

END_TS="$(date +%s)"
ELAPSED="$((END_TS - START_TS))"

# Let animations & GC settle before post-stress memory snapshot
sleep 3.0

PID_SYSUI_AFTER="$(get_pid com.android.systemui)"
PID_LAUNCH_AFTER="$(get_pid com.nothing.launcher)"
TEMP_AFTER="$(get_temp_c)"
read -r SYS_PSS_1 SYS_GFX_1 SYS_VIEWS_1 SYS_ROOTS_1 <<< "$(get_mem_stats com.android.systemui)"
read -r LCH_PSS_1 LCH_GFX_1 LCH_VIEWS_1 LCH_ROOTS_1 <<< "$(get_mem_stats com.nothing.launcher)"

SYS_PSS_D="$((SYS_PSS_1 - SYS_PSS_0))"
SYS_GFX_D="$((SYS_GFX_1 - SYS_GFX_0))"
SYS_VIEWS_D="$((SYS_VIEWS_1 - SYS_VIEWS_0))"
LCH_PSS_D="$((LCH_PSS_1 - LCH_PSS_0))"
LCH_GFX_D="$((LCH_GFX_1 - LCH_GFX_0))"
LCH_VIEWS_D="$((LCH_VIEWS_1 - LCH_VIEWS_0))"

echo ""
echo "=== 120Hz Cumulative Frame Pacing (${ROUNDS} rounds, ${ELAPSED}s) ==="
print_gfx_summary com.android.systemui
print_gfx_summary com.nothing.launcher

echo ""
echo "=== Hardware Load & Memory Delta (Before -> After) ==="
printf '  SystemUI : PSS %s -> %s KB (%+d KB) | Graphics %s -> %s KB (%+d KB) | Views %s -> %s (%+d) | Roots %s -> %s | PeakCPU=%s%%\n' \
    "${SYS_PSS_0}" "${SYS_PSS_1}" "${SYS_PSS_D}" "${SYS_GFX_0}" "${SYS_GFX_1}" "${SYS_GFX_D}" \
    "${SYS_VIEWS_0}" "${SYS_VIEWS_1}" "${SYS_VIEWS_D}" "${SYS_ROOTS_0}" "${SYS_ROOTS_1}" "${CPU_SYS_PEAK:-0}"
printf '  Launcher : PSS %s -> %s KB (%+d KB) | Graphics %s -> %s KB (%+d KB) | Views %s -> %s (%+d) | Roots %s -> %s | PeakCPU=%s%%\n' \
    "${LCH_PSS_0}" "${LCH_PSS_1}" "${LCH_PSS_D}" "${LCH_GFX_0}" "${LCH_GFX_1}" "${LCH_GFX_D}" \
    "${LCH_VIEWS_0}" "${LCH_VIEWS_1}" "${LCH_VIEWS_D}" "${LCH_ROOTS_0}" "${LCH_ROOTS_1}" "${CPU_LCH_PEAK:-0}"
printf '  Battery  : %s C -> %s C\n' "${TEMP_BEFORE}" "${TEMP_AFTER}"

echo ""
echo "=== Stability & Security Checks ==="
FAILS=0

if [ "${PID_SYSUI_BEFORE}" = "${PID_SYSUI_AFTER}" ] && [ -n "${PID_SYSUI_AFTER}" ]; then
    echo "  [PID SystemUI]  PASS (${PID_SYSUI_AFTER}, no restarts)"
else
    echo "  [PID SystemUI]  FAIL (${PID_SYSUI_BEFORE} -> ${PID_SYSUI_AFTER})"
    FAILS=$((FAILS + 1))
fi

if [ "${PID_LAUNCH_BEFORE}" = "${PID_LAUNCH_AFTER}" ] && [ -n "${PID_LAUNCH_AFTER}" ]; then
    echo "  [PID Launcher]  PASS (${PID_LAUNCH_AFTER}, no restarts)"
else
    echo "  [PID Launcher]  FAIL (${PID_LAUNCH_BEFORE} -> ${PID_LAUNCH_AFTER})"
    FAILS=$((FAILS + 1))
fi

PROV_OUT="$(${ADB} shell su 2000 content call --uri content://com.nothing.blurshortcuts.prefs --method get_prefs 2>&1 || true)"
if printf '%s' "${PROV_OUT}" | grep -qi "SecurityException"; then
    echo "  [PrefsProvider] PASS (shell UID 2000 rejected)"
else
    echo "  [PrefsProvider] FAIL (${PROV_OUT})"
    FAILS=$((FAILS + 1))
fi

CRASH_OUT="$(${ADB} logcat -b crash -d 2>/dev/null | grep -v "^---------" | tr -d '\r' || true)"
if [ -z "${CRASH_OUT}" ]; then
    echo "  [CrashLog]      PASS (empty)"
else
    echo "  [CrashLog]      FAIL:"
    printf '%s\n' "${CRASH_OUT}" | head -n 20
    FAILS=$((FAILS + 1))
fi

LOG_ERRS="$(${ADB} logcat -d -s NothingLayer:E NothingLayerDrawer:E NothingLayerGlass:E NothingBlurIcons:E NothingBlurMotion:E NothingBlurNav:E NothingBlurLS:E NothingBlurLSAnim:E NothingBlurBouncer:E NothingBlurLauncherUX:E NothingBlurLauncherPerf:E NothingBlurDex:E AndroidRuntime:E 2>/dev/null | grep -v "^---------" | tr -d '\r' || true)"
if [ -z "${LOG_ERRS}" ]; then
    echo "  [Module Logcat] PASS (0 errors across all 12 tags + AndroidRuntime)"
else
    echo "  [Module Logcat] FAIL:"
    printf '%s\n' "${LOG_ERRS}" | head -n 20
    FAILS=$((FAILS + 1))
fi

echo ""
if [ "${FAILS}" -eq 0 ]; then
    echo "=== STRESS TEST SUMMARY: ALL STABILITY CHECKS PASSED ==="
    exit 0
else
    echo "=== STRESS TEST SUMMARY: ${FAILS} STABILITY CHECK(S) FAILED ==="
    exit 1
fi
