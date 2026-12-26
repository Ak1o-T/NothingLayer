# Состояние: NothingLayer

Обновлено: 2026-12-26

## Что это
Xposed/LSPosed-модуль визуальных/анимационных улучшений Nothing OS 5.0 (Android 17) + компаньон. Package `com.nothing.blurshortcuts`, репо `Ak1o-T/NothingLayer`.

## Что работает
- Версия `v2.1.1` (`versionCode 53`), ветка `master`, сборка `./build.sh` → `bin/NothingLayer.apk` (R8, SHA-256 `1a9c8f16083f…669f34f`).
- **Безопасность и надёжность (P0):** валидация APK + потоковый лимит 50 МиБ и реальный 60с таймаут `su` (отдельный reader-поток) в `UpdateChecker`; `sPrefIconGenEnabled`-гард; `SYNC_PREFS` (проверен на `registerReceiver`); `PrefsProvider` (`exported="true"`) защищён `isCallerAllowed()` (UID 2000 → `SecurityException`, подтверждено); актуальные `DisplayMetrics` при повороте в `NavigationHooks`, `BouncerHooks` (`getHalfScreenDp`/`gapPx`), `MotionHooks` (`shadowPx`); main-looper гард `refreshLive()` и `Collections.synchronizedSet` для всех 9 `WeakHashMap`-сетов в `AppDrawerGlassHooks`; `reapplyVolumeCapsuleBlur()` и `registerNotifBgView()` в `XposedInit`; защита от дублей `OnAttachStateChangeListener` в `SystemGlassHooks`; `WeakReference` + отмена отложенных `Handler`-таймеров в `MotionHooks`, `LockscreenHooks`, `LockscreenAnimHooks`.
- **Пресеты и плоский блюр (6 групп / 10 ключей):** «Настройка стекла» сгруппирована в 6 карточек (Уведомления, Рабочий стол и виджеты, Меню приложений, Фоновые приложения, Меню громкости, Системные панели и жесты; ползунки синхронно обновляют все 10 базовых зон, 202/202 ключа в 10 языках); 4 встроенных пресета выровнены (`35/25`, `58/58`, `78/75`, `100/90`) и не трогают `border`/`tint`; `DEFAULT_GLASS_BORDER = false`; тёмный Material You акцент переведён на `system_accent1_700` (`mix 0.34f`, оверлей `0x4C`); базовая плотность стекла выровнена во всех зонах (`0x6618181B`/`0x5CF2F3F7` в `SystemGlassHooks`/`NavigationHooks`, снят двойной тинт в `LauncherUxHooks`); убран `1.18×` буст Recents и AGSL-шейдер `HUN_FROSTED_AGSL`.
- **Калибровка и миграция (`BlurPrefs.java`, `XposedInit.java`, `PrefsProvider.java`):**
  - Идемпотентная V2+V3 миграция в `BlurPrefs.openPrefs()` + in-memory fallback: `normalizePrefsMap()` и `PrefsProvider` сохраняют `_internal_glass_blur_pct_v2/v3`; fallback в `applyPrefsMap()` зеркалит дисковую миграцию (V2 dp→pct в диапазоне, затем V3 gamma).
  - После перезапуска SystemUI и Launcher на устройстве в их `nothing_layer_prefs_cache.xml` присутствуют V2=true/V3=true, значения в `blur_prefs.xml` остаются `63/58/49/57/58/58/58/63`, opacity `63`; повторной миграции нет (`32/28/22/15 dp` для HUN/Volume/Recents/Widget).
- **Оптимизации (P1):** `LockscreenHooks` кэширует `navigation_mode` через `ContentObserver`; `HookUtils` кэширует промахи (`NOT_FOUND`); в `LauncherPerfAndAnimHooks` убран лишний `synchronized` вокруг `ConcurrentHashMap`; в `IconsBlurHook` удалён мёртвый `cleanedBitmapsLight`; в `AppDrawerGlassHooks` добавлены троттлинг `setProgress`/`onScrolled` (16 мс), 32 мс кэш `sSearchBlurNode` и пропуск `appsView.draw(rc)` во время анимации открытия/закрытия; в `XposedInit` добавлены ранний выход `BlurredCapsuleDrawable.setSyncAlpha`, быстрые гейты в `LockscreenPreDrawListener`/`HunPreDrawListener`, `needsPositionInvalidation()` в `ensureRecentsPreDraw`, убран лишний `saveLayerAlpha` в `RecentsFrostedDrawable` и лишний `sNsslView.invalidate()` в `clearAllNotificationBlurs`.
- **SurfaceLumaSampler / Volume / App Drawer / IconsBlurHook:**
  - `SurfaceLumaSampler`: `registerGen++` в `unregisterInternal()` + проверка `state.listener == this` в callback.
  - `XposedInit.triggerVisualPrefsRefresh()`: слайдеры Volume без своего сэмплера наследуют `mainVolHasSample` от `sIdVolumeBg`.
  - `IconsBlurHook`: при отказе очереди `CleanBitmapTask` перепланируется без жёсткого лимита (backoff 150→800 мс); `clearIconCaches()` увеличивает `sThemeTransitionGen`, а записи кэшей проверяют поколение под `sThemeTransitionLock`.
  - `AppDrawerGlassHooks` / `IconsBlurHook`: `listRelMoved` проверяет X и Y; пилюля поиска использует `extractNodeScreenPos()`; в `SmartFullSheet` подавлены `title_container` (фон), `scroll_mask` и `maskView` при скролле, `appsView`/поиск синхронно гаснут по `setTranslationShift` (`shift²`, без мигания и призрачных рамок), иконки сохраняют `folderPlateHighlightPaint` и синхронизируют оффсет обоев по `setTranslationShift` + `SCROLL_STATE_IDLE`.
- **QA-скрипт (`tools/qa_gfxinfo.sh`):** жёсткие state-гейты `NotificationShade`, `VolumeDialog`, `StateManager:AllApps/Overview/Normal`; проверка `launcher_home` до открытия и после закрытия, `drawer_open` до и после скролла; ожидание скрытия `VolumeDialog` до/после; лог-проверка по всем 12 тегам модуля + `AndroidRuntime`.

## Свежие замеры `./tools/qa_gfxinfo.sh` (invalid=0, retries=0)
- **Recents (3×, ≤2%/≤24мс/0):** jank `2.33–4.65%` (было `3.91–9.30%`), p99 `21–22мс` (в норме), missed med `0` (`0–1`) — FAIL по jank.
- **AppDrawer Scroll (2×, ≤1.5%/≤24мс/0):** jank `1.14–1.51%`, p99 `15–20мс` (было до `34мс`), missed `2` — FAIL.
- **AppDrawer Open (2×, ≤1.5%/≤24мс/0):** jank `2.02–2.47%` (было до `3.25%`), p99 `73–77мс`, missed `1` — FAIL.
- **Shade (3×, ≤2%/≤24мс/0):** jank `3.06–3.94%` (было до `4.83%`), p99 `34–42мс` (105мс в #1 сразу после рестарта), missed `4–8` — FAIL.
- **Volume (≤2%/≤24мс/0):** jank `2.20%` (2/91 кадра), p99 `18мс`, missed `0` — FAIL (на грани порога).
- **PrefsProvider / CrashLog / Logcat (все теги модуля):** PASS (0 крашей, 0 ошибок).

## Грабли
- `build_env` — локальный симлинк на тулчейн, не коммитить.
- В `bin/` лежат рабочие png/xml (игнорируются git) — не удалять.
- На устройстве `XSharedPreferences` недоступен (`ClassNotFoundException`): реальные prefs идут через `PrefsProvider`, поэтому фильтрация `_internal_*` в нём ломала определение уже выполненной V3-миграции.
