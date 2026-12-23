# Состояние: NothingLayer

Обновлено: 2026-12-23

## Что это
Xposed/LSPosed-модуль визуальных/анимационных улучшений Nothing OS 5.0 (Android 17) + компаньон. Package `com.nothing.blurshortcuts`, репо `Ak1o-T/NothingLayer`.

## Что работает
- Версия `v2.1.1` (`versionCode 53`), ветка `master`, сборка `./build.sh` → `bin/NothingLayer.apk` (0.67 MiB, R8).
- Завершены и проверены на устройстве (`00019156O000893`) 5 этапов аудита: безопасность/live-синк, 18/18 SystemUI-хуков, R8, `HookUtils.java`, а также разделение `sDrawerOpacity`/`sDrawerBorder` для карточек App Drawer, очистка кэшей/`RenderNode`, возврат стокового `mColorScrim` в `SmartFullSheet`, потокобезопасность `WeakHashMap`, защита живых часов в `FloatingIconView` и чистка `Log.e`-спама.
- Нет сброса настроек под `VectorLegacyBridge`: `XSharedPreferences` → `PrefsProvider` (`directBootAware`) → DE-кэш.
- **Glass Customizer (8 зон):** все 15 переключателей блюра/стекла (мастер-тумблеры в шапках 6 одиночных зон + под-тумблеры в Недавних и Виджетах/Иконках/Локскрине), блюр, плотность, оттенок (Nothing / Material You) и окантовка стекла (10 языков, сброс, бэкап); в 7 категориях на главном экране остались только твики (30 шт.). Включает **меню приложений (App Drawer)** — задний блюр как в Recents (`depth = 1.0`, лёгкий scrim), нативный `FrostedBackdropDrawable` на карточках `SmartFolderIcon`, «Скрытые» (`SmartEntranceIcon`), открытой Smart-папке / скрытых приложениях (`SmartFullSheet` — полноэкранный матовый блюр без рамки с `RenderEffect`-блюром и затуханием заднего списка), `PredictionRowView`, большой карточке обычного списка, режиме поиска (`drawer_search_list` с фильтрацией `BackgroundNode` по `alpha >= 180`, 120 FPS динамическим блюром через `NodeCoordinator.localToScreen` + `invalidateLayer`, адаптивной тёмной/светлой подсветкой первого совпадения и 2×4 `SuggestItemView`), динамический 120 FPS GPU-блюр (`RenderNode` + `RenderEffect` + specular-окантовка) на плавающей Compose-пилюле поиска (`app:id/drawer_search_bar`) с подавлением нижней `#1c1b1c` подложки (`CacheDrawModifierNodeImpl.draw`), плюс живые часы (`ClockDrawableWrapper$ClockDrawableDelegate` — рисуются только живые стрелки поверх стекла без сплошного круга циферблата, включая `PredictedAppIcon`) и мгновенный возврат к стоку при выключении. Проверено визуально через `screencap` на устройстве.
- Окантовка и Material You работают везде: виджеты (`CardClassLoader` + `WeakHashMap`), иконки/папки, экран блокировки, `RemoteInputView`, кнопки скриншота, live-громкость.
- **Оптимизирована анимация wake/sleep на локскрине:** для `notification_stack_scroller` анимируется только `translationY` (без борьбы с `NotificationWakeUpCoordinator` за `alpha`), `handleWakingUp` делает мягкий refresh блюра без сноса `FrostedBackdropDrawable`, убран `LAYER_TYPE_HARDWARE`, закэшированы `doze_always_on` (`ContentObserver`) и view ID, старт wake с дедупликацией по `dispatchScreenTurningOn`/`dispatchStartedWakingUp`, сброс по `ScreenLifecycle.dispatchScreenTurnedOff`, защита от wake-and-unlock (30 мс задержка, 340 мс wake / 180 мс sleep).

## Следующие шаги
- Проверить визуально на устройстве (`00019156O000893`) меню приложений (блюр, плотность, оттенок, окантовка строки поиска, возврат к стоку при выключении тумблера) и плавность wake/sleep на экране блокировки.
- При желании — подготовить релиз (поднять `versionCode`/`versionName`, обновить README/changelog).

## Грабли
- `build_env` — локальный симлинк на тулчейн, не коммитить.
- В `bin/` лежат рабочие png/xml (игнорируются git) — не удалять.
