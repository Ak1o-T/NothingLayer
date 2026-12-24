# Состояние: NothingLayer

Обновлено: 2026-12-24

## Что это
Xposed/LSPosed-модуль визуальных/анимационных улучшений Nothing OS 5.0 (Android 17) + компаньон. Package `com.nothing.blurshortcuts`, репо `Ak1o-T/NothingLayer`.

## Что работает
- Версия `v2.1.1` (`versionCode 53`), ветка `master`, сборка `./build.sh` → `bin/NothingLayer.apk` (0.67 MiB, R8).
- Завершены и проверены на устройстве (`00019156O000893`) 6 этапов аудита (включая 120 Гц оптимизацию App Drawer, иконок и локскрина — `0.52%` janky frames, `0` missed Vsync по `gfxinfo`), разделение `sDrawerOpacity`/`sDrawerBorder` для карточек App Drawer, очистку кэшей/`RenderNode`, потокобезопасность `WeakHashMap` и чистку логов.
- Нет сброса настроек под `VectorLegacyBridge`: `XSharedPreferences` → `PrefsProvider` (`directBootAware`) → DE-кэш.
- **Glass Customizer (8 зон):** все 15 переключателей блюра/стекла (мастер-тумблеры в шапках 6 одиночных зон + под-тумблеры в Недавних и Виджетах/Иконках/Локскрине), блюр, плотность, оттенок (Nothing / Material You) и окантовка стекла (10 языков, сброс, бэкап); в 7 категориях на главном экране остались только твики (30 шт.). Включает **меню приложений (App Drawer)** — задний блюр как в Recents (`depth = 1.0`, лёгкий scrim), нативный `FrostedBackdropDrawable` на карточках `SmartFolderIcon`, «Скрытые» (`SmartEntranceIcon`), открытой Smart-папке / скрытых приложениях (`SmartFullSheet` — полноэкранный матовый блюр без рамки с `RenderEffect`-блюром и затуханием заднего списка), `PredictionRowView`, большой карточке обычного списка, режиме поиска (`drawer_search_list` с фильтрацией `BackgroundNode` по `alpha >= 180`, 120 FPS динамическим блюром через `NodeCoordinator.localToScreen` + `invalidateLayer`, адаптивной тёмной/светлой подсветкой первого совпадения и 2×4 `SuggestItemView`), динамический 120 FPS GPU-блюр (`RenderNode` + `RenderEffect` + specular-окантовка) на плавающей Compose-пилюле поиска (`app:id/drawer_search_bar`) с подавлением нижней `#1c1b1c` подложки (`CacheDrawModifierNodeImpl.draw`), плюс живые часы (`ClockDrawableWrapper$ClockDrawableDelegate` — рисуются только живые стрелки поверх стекла без сплошного круга циферблата, включая `PredictedAppIcon`) и мгновенный возврат к стоку при выключении. Проверено визуально через `screencap` на устройстве.
- Окантовка и Material You работают везде: виджеты (`CardClassLoader` + `WeakHashMap`), иконки/папки, экран блокировки, `RemoteInputView`, кнопки скриншота, live-громкость.
- **Волна 1 аудита (P0):** закрыты все 4 пункта (`UpdateChecker.validateDownloadedApk` + 60с таймаут `su`, `IconsBlurHook.hookIconGen` с `sPrefIconGenEnabled` и сохранением размеров `buildPlate`, `ACTION_PREFS_CHANGED` под `signature`-правом `SYNC_PREFS`, `PrefsProvider` с allowlist `Binder.getCallingUid()`).
- **Волна 2 аудита (P1, 120 Гц лаунчер):** оптимизированы `AppDrawerGlassHooks` (dirty-флаг и 16 мс троттлинг для `sSearchBlurNode`, `TAG_APPLIED_GEN` в `applyContainerGlass`/`applyRecyclerViewPanelGlass`, восстановление `mHeaderPaint`/navbar scrim, вынос `setLayoutParams` из `dispatchDraw`, кэш `isAllAppsBlurActive`/`NTFrostedRelativeLayout`, учёт `PowerManager.isPowerSaveMode`, coalesce `refreshLive`, 0 аллокаций `int[2]` в draw, идемпотентный `setAppsViewBackdropBlur`) и `IconsBlurHook` (diff в `updatePrefs`, `WeakReference` для `activeLauncher`/`providerInstance`, кэш `getWorkspace`/`getHotseat`/`Folder.getOpen`/`ApplicationContext`, `handleThemeTransition` вынесен из `onDraw`, подписка `sWallpaperCacheDirty`, лимит 128 в `compositePlateCache*`, TTL 3с в `populateAppIconCacheOnDemand`, убраны `postDelayed(80)` и `swBitmap.recycle()`). Проверено на устройстве: 0 missed Vsync, 0 пиков >60 мс, 0 ошибок в logcat.

- **Оптимизирована анимация wake/sleep на локскрине:** только `translationY` для NSSL, мягкий refresh в `handleWakingUp`, кэш `doze_always_on` и защита от wake-and-unlock.

## Следующие шаги
- Волна 3 аудита (P1, 120 Гц SystemUI и Recents в `XposedInit.java`), затем Волна 4 (кэш рефлексии в `HookUtils`, логи, UI настроек, гигиена).
- При желании — подготовить релиз (поднять `versionCode`/`versionName`, обновить README/changelog).

## Грабли
- `build_env` — локальный симлинк на тулчейн, не коммитить.
- В `bin/` лежат рабочие png/xml (игнорируются git) — не удалять.
