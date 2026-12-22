# Состояние: NothingLayer

Обновлено: 2026-12-22

## Что это
Xposed/LSPosed-модуль визуальных/анимационных улучшений Nothing OS 5.0 (Android 17) + компаньон. Package `com.nothing.blurshortcuts`, репо `Ak1o-T/NothingLayer`.

## Что работает
- Версия `v2.1.1` (`versionCode 53`), ветка `master`, сборка `./build.sh` → `bin/NothingLayer.apk` (0.67 MiB, R8).
- Завершены и проверены на устройстве (`00019156O000893`) 4 этапа аудита: безопасность/live-синк, 18/18 SystemUI-хуков, R8, `HookUtils.java`.
- Нет сброса настроек под `VectorLegacyBridge`: `XSharedPreferences` → `PrefsProvider` (`directBootAware`) → DE-кэш.
- **Glass Customizer (8 зон):** все 15 переключателей блюра/стекла (мастер-тумблеры в шапках 6 одиночных зон + под-тумблеры в Недавних и Виджетах/Иконках/Локскрине), блюр, плотность, оттенок (Nothing / Material You) и окантовка стекла (10 языков, сброс, бэкап); в 7 категориях на главном экране остались только твики (30 шт.). Включает **меню приложений (App Drawer)** — задний блюр как в Recents (`depth = 1.0`, лёгкий scrim), нативный `FrostedBackdropDrawable` на карточках `SmartFolderIcon`, «Скрытые» (`SmartEntranceIcon`), `PredictionRowView`, большой карточке обычного списка (выровнена по ширине `PredictionRowView`, `bottomMargin` перенесён в `paddingBottom` + `clipToPadding=false` для бесшовного ухода до низа экрана, верхний край плавно уходит при скролле по `scrollY`), динамический 120 FPS GPU-блюр (`RenderNode` + `RenderEffect` с усилением насыщенности + specular-окантовка) на плавающей Compose-пилюле поиска (`app:id/drawer_search_bar`) с живым просвечиванием прокручиваемых иконок под ней, плюс иконки 1-в-1 как в открытой папке и мгновенный возврат к стоку при выключении. Проверено визуально через `screencap` на устройстве.
- Окантовка и Material You работают везде: виджеты (`CardClassLoader` + `WeakHashMap`), иконки/папки, экран блокировки, `RemoteInputView`, кнопки скриншота, live-громкость.
- **Оптимизирована анимация wake/sleep на локскрине:** для `notification_stack_scroller` анимируется только `translationY` (без борьбы с `NotificationWakeUpCoordinator` за `alpha`), `handleWakingUp` делает мягкий refresh блюра без сноса `FrostedBackdropDrawable`, убран `LAYER_TYPE_HARDWARE`, закэшированы `doze_always_on` (`ContentObserver`) и view ID, старт wake с дедупликацией по `dispatchScreenTurningOn`/`dispatchStartedWakingUp`, сброс по `ScreenLifecycle.dispatchScreenTurnedOff`, защита от wake-and-unlock (30 мс задержка, 340 мс wake / 180 мс sleep).

## Следующие шаги
- Проверить визуально на устройстве (`00019156O000893`) меню приложений (блюр, плотность, оттенок, окантовка строки поиска, возврат к стоку при выключении тумблера) и плавность wake/sleep на экране блокировки.
- При желании — подготовить релиз (поднять `versionCode`/`versionName`, обновить README/changelog).

## Грабли
- `build_env` — локальный симлинк на тулчейн, не коммитить.
- В `bin/` лежат рабочие png/xml (игнорируются git) — не удалять.
