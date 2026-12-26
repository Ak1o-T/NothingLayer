# Состояние: NothingLayer

Обновлено: 2026-12-26

## Что это
Xposed/LSPosed-модуль визуальных/анимационных улучшений Nothing OS 5.0 (Android 17) + компаньон. Package `com.nothing.blurshortcuts`, репо `Ak1o-T/NothingLayer`.

## Что работает
- Версия `v2.1.1` (`versionCode 53`), ветка `master`, сборка `./build.sh` → `bin/NothingLayer.apk` (R8, SHA-256 `34a1a6a244be…4af3fe9f22`).
- **Безопасность и надёжность (P0):** валидация APK + потоковый лимит 50 МиБ и реальный 60с таймаут `su` (отдельный reader-поток) в `UpdateChecker`; `sPrefIconGenEnabled`-гард; `SYNC_PREFS` (проверен на `registerReceiver`); `PrefsProvider` (`exported="true"`) защищён `isCallerAllowed()` (UID 2000 → `SecurityException`, подтверждено); актуальные `DisplayMetrics` при повороте в `NavigationHooks`, `BouncerHooks` (`getHalfScreenDp`/`gapPx`), `MotionHooks` (`shadowPx`); main-looper гард `refreshLive()` и `Collections.synchronizedSet` для всех 9 `WeakHashMap`-сетов в `AppDrawerGlassHooks`; `reapplyVolumeCapsuleBlur()` и `registerNotifBgView()` в `XposedInit`; защита от дублей `OnAttachStateChangeListener` в `SystemGlassHooks`; `WeakReference` + отмена отложенных `Handler`-таймеров в `MotionHooks`, `LockscreenHooks`, `LockscreenAnimHooks`.
- **Пресеты и плоский блюр (6 групп / 10 ключей):** «Настройка стекла» сгруппирована в 6 карточек (Уведомления, Рабочий стол и виджеты, Меню приложений, Фоновые приложения, Меню громкости, Системные панели и жесты; ползунки синхронно обновляют все 10 базовых зон, 202/202 ключа в 10 языках); 4 встроенных пресета выровнены (`35/25`, `58/58`, `78/75`, `100/90`) и не трогают `border`/`tint`; `DEFAULT_GLASS_BORDER = false`; тёмный Material You акцент переведён на `system_accent1_700` (`mix 0.34f`, оверлей `0x4C`); базовая плотность стекла выровнена во всех зонах (`0x6618181B`/`0x5CF2F3F7` в `SystemGlassHooks`/`NavigationHooks`, снят двойной тинт в `LauncherUxHooks`); убран `1.18×` буст Recents и AGSL-шейдер `HUN_FROSTED_AGSL`.
- **Калибровка и миграция (`BlurPrefs.java`, `XposedInit.java`, `PrefsProvider.java`):**
  - Идемпотентная V2+V3 миграция в `BlurPrefs.openPrefs()` + in-memory fallback: `normalizePrefsMap()` и `PrefsProvider` сохраняют `_internal_glass_blur_pct_v2/v3`; fallback в `applyPrefsMap()` зеркалит дисковую миграцию (V2 dp→pct в диапазоне, затем V3 gamma).
  - После перезапуска SystemUI и Launcher на устройстве в их `nothing_layer_prefs_cache.xml` присутствуют V2=true/V3=true, значения в `blur_prefs.xml` остаются `63/58/49/57/58/58/58/63`, opacity `63`; повторной миграции нет (`32/28/22/15 dp` для HUN/Volume/Recents/Widget).
- **Оптимизации (P1):** `LockscreenHooks` кэширует `navigation_mode` через `ContentObserver`; `HookUtils` кэширует промахи (`NOT_FOUND`); в `LauncherPerfAndAnimHooks` убран лишний `synchronized` вокруг `ConcurrentHashMap`; в `IconsBlurHook` удалён мёртвый `cleanedBitmapsLight`, в `TextView.onDraw` пропущены `extractComponent/Package` без оверрайдов, `disableForceDark` перенесён в init `BackdropState`, при скролле оставлен 1 рефлексивный вызов (`updateOffset`), а `invalidateIconsDrawOnly` проверяет `VISIBLE` + `sBubbleTextClass.isInstance` без `getCompoundDrawables()`; в `AppDrawerGlassHooks` троттлинг `setProgress`/`onScrolled` (16 мс), `isShown()`-гейты в `setProgress`, 4× даунскейл `sSearchBlurNode` (`0.25f`) и 32 мс кэш; в `MotionHooks` объединена проверка состояний `BaseDepthControllerImpl` (`classifyControllerState`); в `SystemGlassHooks` `getLocationOnScreen` вызывается только для `KIND_OVERLAY`; в `NavigationHooks` кэшируется `blurPx` для `BackPanel`; в `LauncherUxHooks` отменяется отложенный `restoreThumbReach`; в `XposedInit` добавлены ранний выход `BlurredCapsuleDrawable.setSyncAlpha`, быстрые гейты в `LockscreenPreDrawListener`/`HunPreDrawListener`, `needsPositionInvalidation()` + `mWasVisible`/`mLastEffAlpha` в `ensureRecentsPreDraw`, убран лишний `saveLayerAlpha` в `RecentsFrostedDrawable`.
- **SurfaceLumaSampler / Volume / App Drawer / IconsBlurHook:**
  - `SurfaceLumaSampler`: `registerGen++` в `unregisterInternal()` + проверка `state.listener == this` в callback; при ре-регистрации на сдвиге сохраняется последний сэмпл (без мерцания в светлой теме); порог secondary-текста переведён с `34px` на `13sp`.
  - `XposedInit.triggerVisualPrefsRefresh()`: слайдеры Volume без своего сэмплера наследуют `mainVolHasSample` от `sIdVolumeBg`.
  - `IconsBlurHook`: при отказе очереди `CleanBitmapTask` перепланируется без жёсткого лимита (backoff 150→800 мс); `clearIconCaches()` увеличивает `sThemeTransitionGen`, а записи кэшей проверяют поколение под `sThemeTransitionLock`.
  - `AppDrawerGlassHooks` / `IconsBlurHook`: `listRelMoved` проверяет X и Y; пилюля поиска использует `extractNodeScreenPos()`; в `SmartFullSheet` подавлены `title_container` (фон), `scroll_mask` и `maskView` при скролле, `appsView`/поиск синхронно гаснут по `setTranslationShift` (`shift²`, без мигания и призрачных рамок), иконки сохраняют `folderPlateHighlightPaint` и синхронизируют оффсет обоев по `setTranslationShift` + `SCROLL_STATE_IDLE`.
- **QA-скрипты (`tools/qa_gfxinfo.sh`, `tools/stress_test.sh`):** жёсткие state-гейты `NotificationShade`, `VolumeDialog`, `StateManager:AllApps/Overview/Normal`; 10-раундовый стресс-тест `tools/stress_test.sh` с экраном блокировки/Bouncer (`LOCK_PIN=...`, 11 934 кадра за 134 с): `Launcher` `2.33%` jank / p50 `8мс` / p99 `21мс` / missed `2` (0.045%) / Views `+0` / Roots `2→2` / PSS `−57.7 МБ`; `SystemUI` p50 `7мс` / p90 `16мс` / PSS `−9.9 МБ` / Views `−46` / Roots `7→7`; батарея `31.0→32.0 °C`; 0 рестартов PID, `PrefsProvider` PASS, 0 крашей и ошибок по всем 12 тегам.

## Свежие замеры `./tools/qa_gfxinfo.sh` (invalid=0, retries=0)
- **Volume (≤2%/≤24мс/0):** `1.61%`, p99 `13мс`, missed `0` — **PASS**.
- **Recents (3×, ≤2%/≤24мс/0):** jank med `3.12%` (`2.26–4.65%`), p99 med `16мс` (`16–21мс`, в норме), missed `0/0/0` (в норме) — FAIL только по jank.
- **AppDrawer Scroll (2×, ≤1.5%/≤24мс/0):** jank `1.09–2.25%`, p99 `19–44мс`, missed `2` — FAIL.
- **AppDrawer Open (2×, ≤1.5%/≤24мс/0):** jank `2.04–2.76%`, p99 `81–105мс`, missed `1` — FAIL.
- **Shade (3×, ≤2%/≤24мс/0):** jank `3.52–5.78%`, p99 `38–53мс`, missed `4–9` — FAIL.
- **PrefsProvider / CrashLog / Logcat (все теги модуля):** PASS (0 крашей, 0 ошибок).

## Грабли
- `build_env` — локальный симлинк на тулчейн, не коммитить.
- В `bin/` лежат рабочие png/xml (игнорируются git) — не удалять.
- На устройстве `XSharedPreferences` недоступен (`ClassNotFoundException`): реальные prefs идут через `PrefsProvider`, поэтому фильтрация `_internal_*` в нём ломала определение уже выполненной V3-миграции.
