# Состояние: NothingLayer

Обновлено: 2026-12-25

## Что это
Xposed/LSPosed-модуль визуальных/анимационных улучшений Nothing OS 5.0 (Android 17) + компаньон. Package `com.nothing.blurshortcuts`, репо `Ak1o-T/NothingLayer`.

## Что работает
- Версия `v2.1.1` (`versionCode 53`), ветка `master`, сборка `./build.sh` → `bin/NothingLayer.apk` (R8, SHA-256 `9ce3b9fb019b…10e7a341`).
- **Безопасность и надёжность (P0):** валидация APK + потоковый лимит 50 МиБ и реальный 60с таймаут `su` (отдельный reader-поток) в `UpdateChecker`; `sPrefIconGenEnabled`-гард; `SYNC_PREFS`; `PrefsProvider` (`exported="true"`) защищён `isCallerAllowed()` (UID 2000 → `SecurityException`, подтверждено); актуальные `DisplayMetrics` при повороте в `NavigationHooks`; main-looper гард `refreshLive()` в `AppDrawerGlassHooks`.
- **Пресеты и плоский блюр (10 зон):** 4 встроенных пресета выровнены по всем 10 зонам (`35/25`, `58/58`, `78/75`, `100/90`) и не трогают `border`/`tint`; `DEFAULT_GLASS_BORDER = false`; убран `1.18×` буст Recents и AGSL-шейдер `HUN_FROSTED_AGSL`; добавлены отдельные зоны в «Кастомизации стекла» для капсулы «Назад» (`BackgroundBlurDrawable` в `NavigationHooks`) и «Меню рабочего стола» (2 тумблера: `OptionsPopupView` + `PopupContainerWithArrow` на нативном HWUI `FrostedBackdropDrawable` в `LauncherUxHooks`, 10 языков, 199/199 ключей).
- **Калибровка и миграция (`BlurPrefs.java`, `XposedInit.java`, `PrefsProvider.java`):**
  - Идемпотентная V2+V3 миграция в `BlurPrefs.openPrefs()` + in-memory fallback: `normalizePrefsMap()` и `PrefsProvider` сохраняют `_internal_glass_blur_pct_v2/v3`; fallback в `applyPrefsMap()` зеркалит дисковую миграцию (V2 dp→pct в диапазоне, затем V3 gamma).
  - После перезапуска SystemUI и Launcher на устройстве в их `nothing_layer_prefs_cache.xml` присутствуют V2=true/V3=true, значения в `blur_prefs.xml` остаются `63/58/49/57/58/58/58/63`, opacity `63`; повторной миграции нет (`32/28/22/15 dp` для HUN/Volume/Recents/Widget).
- **Оптимизации (P1):** `LockscreenHooks` кэширует `navigation_mode` через `ContentObserver`; `HookUtils` кэширует промахи (`NOT_FOUND`); в `LauncherPerfAndAnimHooks` убран лишний `synchronized` вокруг `ConcurrentHashMap`; в `IconsBlurHook` удалён мёртвый `cleanedBitmapsLight`.
- **SurfaceLumaSampler / Volume / App Drawer / IconsBlurHook:**
  - `SurfaceLumaSampler`: `registerGen++` в `unregisterInternal()` + проверка `state.listener == this` в callback.
  - `XposedInit.triggerVisualPrefsRefresh()`: слайдеры Volume без своего сэмплера наследуют `mainVolHasSample` от `sIdVolumeBg`.
  - `IconsBlurHook`: при отказе очереди `CleanBitmapTask` перепланируется без жёсткого лимита (backoff 150→800 мс); `clearIconCaches()` увеличивает `sThemeTransitionGen`, а записи кэшей проверяют поколение под `sThemeTransitionLock`.
  - `AppDrawerGlassHooks` / `IconsBlurHook`: `listRelMoved` проверяет X и Y; пилюля поиска использует `extractNodeScreenPos()`; в `SmartFullSheet` подавлены `title_container` (фон), `scroll_mask` и `maskView` при скролле, `appsView`/поиск синхронно гаснут по `setTranslationShift` (`shift²`, без мигания и призрачных рамок), иконки сохраняют `folderPlateHighlightPaint` и синхронизируют оффсет обоев по `setTranslationShift` + `SCROLL_STATE_IDLE`.
- **QA-скрипт (`tools/qa_gfxinfo.sh`):** жёсткие state-гейты `NotificationShade`, `VolumeDialog`, `StateManager:AllApps/Overview/Normal`; проверка `launcher_home` до открытия и после закрытия, `drawer_open` до и после скролла; ожидание скрытия `VolumeDialog` до/после; лог-проверка по всем 12 тегам модуля + `AndroidRuntime`.

## Свежие замеры `./tools/qa_gfxinfo.sh` (2 полных прогона, invalid=0, retries=0)
- **Volume (≤2%/≤24мс/0):** прогон 1 `3.28%/21мс/0` FAIL, прогон 2 `1.64%/13мс/0` PASS (1/2).
- **AppDrawer Open (≤1.5%/≤24мс/0):** jank `1.59–3.25%`, p99 `38–81мс`, missed `1–2` — FAIL.
- **AppDrawer Scroll (≤1.5%/≤24мс/0):** jank `0.76–1.14%`, p99 `16–34мс`, missed `1–2` — FAIL (jank в норме, но missed > 0).
- **Shade (3×, ≤2%/≤24мс/0):** jank `3.04–4.83%`, p99 `42–61мс`, missed `3–7` — FAIL.
- **Recents (3×, ≤2%/≤24мс/0):** jank `3.91–9.30%`, p99 `22–27мс`, missed `0–2` — FAIL.
- **PrefsProvider / CrashLog / Logcat (все теги модуля):** PASS (0 крашей, 0 ошибок).

## Грабли
- `build_env` — локальный симлинк на тулчейн, не коммитить.
- В `bin/` лежат рабочие png/xml (игнорируются git) — не удалять.
- На устройстве `XSharedPreferences` недоступен (`ClassNotFoundException`): реальные prefs идут через `PrefsProvider`, поэтому фильтрация `_internal_*` в нём ломала определение уже выполненной V3-миграции.
