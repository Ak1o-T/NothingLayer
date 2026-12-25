# Состояние: NothingLayer

Обновлено: 2026-12-25

## Что это
Xposed/LSPosed-модуль визуальных/анимационных улучшений Nothing OS 5.0 (Android 17) + компаньон. Package `com.nothing.blurshortcuts`, репо `Ak1o-T/NothingLayer`.

## Что работает
- Версия `v2.1.1` (`versionCode 53`), ветка `master`, сборка `./build.sh` → `bin/NothingLayer.apk` (0.71 MiB, R8, SHA-256 `daa353c9…1682fe`).
- **Безопасность (P0):** валидация APK + 60с таймаут `su` в `UpdateChecker`; `sPrefIconGenEnabled`-гард; `SYNC_PREFS`; `PrefsProvider` (`exported="true"`) защищён `isCallerAllowed()` (UID 2000 → `SecurityException`).
- **Калибровка и миграция (`BlurPrefs.java`, `XposedInit.java`, `SettingsActivity.java`):**
  - Идемпотентная V2+V3 миграция в `BlurPrefs.openPrefs()` + in-memory fallback для `!V2 && !V3` и `V2 && !V3` в `XposedInit.applyPrefsMap()` (проверено на бэкапе XML: `32/28/22/15/28/28/28/32` → `63/58/49/57/58/58/58/63`, opacity `50→63`, бэкап восстановлен).
  - На устройстве в `blur_prefs.xml`: `63/58/49/57/58/58/58/63`, opacity `63`, V2=true, V3=true, пресет «Серидина» `54/55`.
- **SurfaceLumaSampler / Volume / App Drawer / IconsBlurHook:**
  - `SurfaceLumaSampler`: `registerGen++` в `unregisterInternal()` + проверка `state.listener == this` в callback (устаревшие сэмплы гарантированно отбрасываются).
  - `XposedInit.triggerVisualPrefsRefresh()`: слайдеры Volume без своего сэмплера наследуют `mainVolHasSample` от `sIdVolumeBg`.
  - `IconsBlurHook`: при отказе очереди `CleanBitmapTask` перепланируется с задержкой 150 мс (до 2 попыток); `clearIconCaches()` чистит `sCleanedBitmapLru` и `sAlreadyCleanedBitmaps`.
  - `AppDrawerGlassHooks`: `listRelMoved` проверяет и X, и Y (`sLastSearchListRelX/Y`).
- **QA-скрипт (`tools/qa_gfxinfo.sh`):** жёсткие state-детекторы `StateManager:AllApps` / `StateManager:Overview` / `NotificationShade` / `VolumeDialog` (проверено на HOME: `drawer=false recents=false`; открыты: `true`), прогрев, мин. число кадров, учёт INVALID/retries.

## Замеры `./tools/qa_gfxinfo.sh` (2 прогона, per-zone prefs `63/58/49/57/58/58/58/63`, invalid=0, retries=0)
- **Volume (≤2%/≤24мс/0):** `1.67%/18мс/0` и `1.64%/17мс/0` — **PASS** (2/2)
- **AppDrawer Scroll (≤1.5%/≤24мс/0):** jank `0.38–1.16%`, p99 `15–19мс`, missed `1` — **FAIL** (только по `missed=1`)
- **AppDrawer Open (≤1.5%/≤24мс/0):** jank `2.10–2.79%`, p99 `42–125мс`, missed `1` — **FAIL**
- **Shade (3×, ≤2%/≤24мс/0):** med `3.36–3.77%`, p99 `44мс`, missed `4–6` — **FAIL**. По пофреймовому `atrace` (ТОП-5 `38.5–56.3мс`): нативный `traversal` `18.8–28.8мс` + `animation` `12.1–20.5мс` + `trimMemory` `5.8–12.1мс` (`Record View#draw()` 0–6.4мс).
- **Recents (3×, ≤2%/≤24мс/0):** med `4.72–5.56%`, p99 `25–27мс`, missed `1` — **FAIL**. По пофреймовому `atrace` (428 кадров, >24мс только 1 кадр `26.4мс`): `postAndWait` `18.2мс` на `RT Drawing 1260×2800` (`19.7мс`, `copyImageInto` `10.4мс`).
- **PrefsProvider / CrashLog / Logcat:** **PASS** (0 крашей, 0 ошибок в обоих прогонах).

## Грабли
- `build_env` — локальный симлинк на тулчейн, не коммитить.
- В `bin/` лежат рабочие png/xml (игнорируются git) — не удалять.
