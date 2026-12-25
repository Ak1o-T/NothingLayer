# Состояние: NothingLayer

Обновлено: 2026-12-25

## Что это
Xposed/LSPosed-модуль визуальных/анимационных улучшений Nothing OS 5.0 (Android 17) + компаньон. Package `com.nothing.blurshortcuts`, репо `Ak1o-T/NothingLayer`.

## Что работает
- Версия `v2.1.1` (`versionCode 53`), ветка `master`, сборка `./build.sh` → `bin/NothingLayer.apk` (0.71 MiB, R8, SHA-256 `2dba509e…5b378a9`).
- **Безопасность (P0):** валидация APK + 60с таймаут `su` в `UpdateChecker`; `sPrefIconGenEnabled`-гард; `SYNC_PREFS`; `PrefsProvider` (`exported="true"`) защищён `isCallerAllowed()` (UID 2000 → `SecurityException`).
- **Калибровка и V3-миграция (`BlurPrefs.java`, `SettingsActivity.java`, `XposedInit.java`):**
  - Идемпотентная V2+V3 миграция перенесена в `BlurPrefs.openPrefs()` (срабатывает headless через `PrefsProvider` и в `SettingsActivity`) + in-memory V3 fallback в `XposedInit.applyPrefsMap()`. Поправлен `migrateLinearOpacityPctToGamma(100)→92`.
  - Встроенные пресеты переведены на per-zone векторы («Баланс» = дефолты `63/58/49/57/58/58/58/63`, opacity `63`). На устройстве в `blur_prefs.xml` подтверждены именно эти per-zone значения и пресет «Серидина» `54/55`.
- **SurfaceLumaSampler / Volume / HUN (`SurfaceLumaSampler.java`, `GlassStyleConfig.java`, `XposedInit.java`):**
  - `registerGen`/`lastSampleGen` + сброс `lastRawLuma`/`lastDarkBg` в `unregisterInternal()` (исключён устаревший сэмпл после сдвига >48px); backoff при `getSurfaceControl()==null`; per-view счётчик ошибок `consecutiveFailures`.
  - Убран 4-арг overload `applyLightReadabilityBoost`; слайдеры `a11yView`/`assistantView` получают тот же `sharedVolTint` и снимают буст вместе с основной капсулой.
- **App Drawer / Recents / IconsBlurHook / Shelf:**
  - `AppDrawerGlassHooks`: `baseD` вынесен из `sSearchBlurNode` на `nativeCanvas` (живой offset без фриза на открытии), учтён `activeSearchList` `listRelMoved`, fallback-инвалидация в `invalidateSearchBarCoordinatorOnly()`.
  - `XposedInit`: ранний выход `applyAdaptiveColorIfNeeded` ограничен `KIND_CLEAR_ALL` / `!forceReapply` (при смене задачи PILL/MENU перекрашиваются заново); shelf fallback `if (iw <= 0 && sShelfIconsGetActualWidthMethod != null)`.
  - `IconsBlurHook`: `CleanBitmapTask` + `RejectedExecutionHandler` снимает `sCleaningInFlight` при отказе; `sAlreadyCleanedBitmaps` для O(1) возврата уже очищенных битмапов.

## Замеры `./tools/qa_gfxinfo.sh` (2 прогона, Nothing Phone 3, 120 Гц, per-zone prefs `63/58/49/57/58/58/58/63`)
- **Shade (3×, порог ≤2%/≤24мс/0):** прогон 1 med `3.82% / 53мс / 4`, прогон 2 med `3.69% / 40мс / 3` — **FAIL**. По `atrace` (3698 сэмплов): главные пики в нативном SystemUI `animation` (max `33.6мс`), `traversal` (`27.6мс`), полноэкранном Vulkan `Drawing 1260×2800` (`24.2мс`), `flush commands` (`22.8мс`); `Record View#draw()` всего `79.7мс` суммарно (max `11.4мс`).
- **AppDrawer Open (2×, ≤1.5%/≤24мс/0):** прогон 1 med `2.43% / 82мс / 1`, прогон 2 med `2.40% / 107мс / 2` — **FAIL**.
- **AppDrawer Scroll (2×, ≤1.5%/≤24мс/0):** прогон 1 `1/2 PASS` (med `1.36% / 20мс / 0`), прогон 2 `0/2 PASS` (med `1.98% / 31мс / 1`) — **FAIL**.
- **Volume (≤2%/≤24мс/0):** `2.17% / 14мс / 0` и `2.38% / 13мс / 0` — **FAIL** (по jank; p99 `13–14мс`, missed `0`).
- **Recents (3×, ≤2%/≤24мс/0):** прогон 1 med `4.69% / 21мс / 0`, прогон 2 med `5.47% / 21мс / 0` — **FAIL** (по jank; p99 `20–24мс`, missed `0` в 5 из 6).
- **PrefsProvider / CrashLog / Logcat:** **PASS** (0 крашей, 0 ошибок в обоих прогонах).

## Грабли
- `build_env` — локальный симлинк на тулчейн, не коммитить.
- В `bin/` лежат рабочие png/xml (игнорируются git) — не удалять.
