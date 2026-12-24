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
- **Волна 1 аудита (P0 — безопасность и IconGen):** закрыты все 4 пункта: (1) `UpdateChecker.validateDownloadedApk` проверяет размер, `packageName`, `versionCode > текущего` и совпадение сертификата подписи перед `installViaRoot`/`PackageInstaller` (+ 60с таймаут `su`); (2) `IconsBlurHook.hookIconGen` уважает `sPrefIconGenEnabled` (с live-синхронизацией prefs в процессе IconGen) и очищает `buildPlate` без жёсткого 432×432, а `hookDynamicSearchIconClasses` проверяет тип возврата (`Bitmap`/`Drawable`) и добавляет класс в set после успешного хука; (3) `ACTION_PREFS_CHANGED` защищён `signature`-разрешением `com.nothing.blurshortcuts.permission.SYNC_PREFS`, `ACTION_USER_UNLOCKED` вынесен на `RECEIVER_NOT_EXPORTED`, снят вызов из `notifDrawHook`; (4) `PrefsProvider` проверяет `Binder.getCallingUid()` по белому списку (подтверждено на устройстве: UID 2000 получает `SecurityException`).

- **Оптимизирована анимация wake/sleep на локскрине:** только `translationY` для NSSL, мягкий refresh в `handleWakingUp`, кэш `doze_always_on` и защита от wake-and-unlock.

## Следующие шаги
- Волна 2 аудита (P1, 120 Гц лаунчер: `AppDrawerGlassHooks` и `IconsBlurHook`), затем Волна 3 (SystemUI/Recents) и Волна 4 (кэш рефлексии, логи, гигиена).
- При желании — подготовить релиз (поднять `versionCode`/`versionName`, обновить README/changelog).

## Грабли
- `build_env` — локальный симлинк на тулчейн, не коммитить.
- В `bin/` лежат рабочие png/xml (игнорируются git) — не удалять.
