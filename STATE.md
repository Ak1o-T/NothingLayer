# Состояние: NothingLayer

Обновлено: 2026-12-25

## Что это
Xposed/LSPosed-модуль визуальных/анимационных улучшений Nothing OS 5.0 (Android 17) + компаньон. Package `com.nothing.blurshortcuts`, репо `Ak1o-T/NothingLayer`.

## Что работает
- Версия `v2.1.1` (`versionCode 53`), ветка `master`, сборка `./build.sh` → `bin/NothingLayer.apk` (0.71 MiB, R8, SHA-256 `87999d7d…c60e071`).
- **Безопасность (P0):** валидация APK + 60с таймаут `su` в `UpdateChecker`; `sPrefIconGenEnabled`-гард; `SYNC_PREFS`; `PrefsProvider` (`exported="true"`) защищён `isCallerAllowed()` (UID 2000 → `SecurityException`).
- **SurfaceLumaSampler / SystemUI / Recents (`SurfaceLumaSampler.java`, `XposedInit.java`, `SystemGlassHooks.java`, `GlassStyleConfig.java`):**
  - `attachOrUpdate()` снова вызывается в draw-путях HUN/Volume/Toast с `null`-callback после `hasState()` (0 аллокаций, кэш `SurfaceControl`), обновляет rect (>48px, 120мс + `postDelayed`-дорегистрация), отключает сэмплер после 3 подряд ошибок регистрации.
  - `applyLightReadabilityBoost` переведён на per-view fallback (`SurfaceLumaSampler.hasValidSample(view)`) со снятием буста при первом валидном сэмпле.
  - Шторка: `sActualHeightField` приоритетнее `invoke`, прямые поля outline/appear/shelfIcons (`mActualWidth` + кэш тега `TAG_KEY_SHELF_ICONS_WIDTH`), `isShadeExpanded` обновляется в `setIsExpanded`/`setStatusBarState` + 500мс сверка.
  - Recents: ранний выход в `applyAdaptiveColorIfNeeded` при неизменных `isDarkBg`/`fgColor`, кэш `sRecentsArrowId`, `tintRecentsSubtree` для plain `View` ограничен `icon/shortcut/arrow/chevron` + `!bg.isStateful()`.
- **Лаунчер и настройки (`AppDrawerGlassHooks.java`, `IconsBlurHook.java`, `BlurPrefs.java`, `SettingsActivity.java`):**
  - V3-миграция (`_internal_glass_blur_pct_v3`): реальные prefs на устройстве переведены `50→63` (32 dp / 1.0×), пользовательский пресет «Серидина» `40/40→54/55`.
  - `AppDrawerGlassHooks`: перезапись `sSearchBlurNode` по относительному смещению `relMoved`/скроллу, без ре-записи на кадрах открытия App Drawer.
  - `IconsBlurHook`: `handleThemeTransition` перенесён на `sMainHandler` (не конкурирует с `DiscardOldestPolicy`), байтовый `LruCache(12 MiB)` + проверка `sThemeTransitionGen` в `getCleanedBitmap`, инвалидация workspace+hotseat+folders+AllApps.

## Замеры `./tools/qa_gfxinfo.sh` (2 прогона, Nothing Phone 3, 120 Гц, V3 prefs=63)
- **App Drawer Scroll:** `0.71%/15–18мс` и `1.08%/17мс`, `0.36%/18мс` — **PASS** (`≤1.5%/≤24мс`)
- **Volume:** прогон 1 `4.92%/30мс/1` (**FAIL**), прогон 2 `1.64%/15мс/0` (**PASS**, `≤2%/≤24мс/0`)
- **App Drawer Open:** `1.50–2.27%`, p99 `30–40мс`, missed `0` — **FAIL** (по p99 `≤24мс`)
- **Shade (3×):** `2.42–4.76%`, p99 `30–48мс`, missed `1–8` — **FAIL** (`≤2%/≤24мс/0`). По `framestats` на кадрах >24мс: `draw=0.1мс`, задержка в нативном SystemUI `vsyncDelay=33–50мс` и `layout=23.3мс`.
- **Recents (3×):** `3.97–7.14%`, p99 `24–32мс`, missed `0–3` — **FAIL** (`≤2%/≤24мс/0`)
- **PrefsProvider / CrashLog / Logcat:** **PASS** (0 крашей, 0 ошибок)

## Грабли
- `build_env` — локальный симлинк на тулчейн, не коммитить.
- В `bin/` лежат рабочие png/xml (игнорируются git) — не удалять.
