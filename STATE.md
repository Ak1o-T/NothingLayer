# Состояние: NothingLayer

Обновлено: 2026-12-22

## Что это
Xposed/LSPosed-модуль визуальных и анимационных улучшений Nothing OS 5.0 (Android 17) + приложение-компаньон. Package `com.nothing.blurshortcuts`, репозиторий Ak1o-T/NothingLayer.

## Сейчас
- Версия v2.1.0 (versionCode 52), ветка `master`.
- Завершён и проверен на устройстве (`00019156O000893`) этап 1 аудита (`a1c0bfa`): HTTPS-защита и фикс deadlock в `UpdateChecker`, синхронизированные кэши в `IconsBlurHook`, перезагрузка из `XSharedPreferences` без доверия к extras, live-синк в `system_server`, `commit()` при импорте бэкапа.
- Завершён и проверен на устройстве этап 2 аудита (18/18 SystemUI-хуков активны, 0 ошибок):
  - `MotionHooks`: исправлены пакеты `HeadsUpAnimator` (`headsup.HeadsUpAnimator`) и `HeadsUpTouchHelperEx` (`phone.HeadsUpTouchHelperEx`) с fallback — заработали ранее пропущенные `HUN fly` и `Notification -> pop-up window`.
  - `BouncerHooks`, `LockscreenHooks`, `LockscreenAnimHooks`: структурный поиск Compose-методов/лямбд по префиксам и сигнатурам вместо жёстких хэшей.
  - `DexScanner`: добавлена fallback-загрузка `libdexkit.so` из `nativeLibraryDir` модуля.
- Завершён и проверен на устройстве этап 3 аудита:
  - `build.sh` переведён с `D8` на `R8` (`--release`, `-dontobfuscate`) с [proguard-rules.pro](proguard-rules.pro).
  - Размер `bin/NothingLayer.apk` уменьшен с **1.41 MiB → 0.66 MiB (-53%)**, DEX ужался ~в 3 раза за счёт удаления неиспользуемого `kotlin-stdlib`; подпись совместима с установленным APK.
- Завершён и проверен на устройстве этап 4 аудита:
  - Общие утилиты рефлексии (`findClassSafe`, `findFieldSafe`, `findMethodSafe`, `getStaticFieldSafe`, `findPrefixedMethod`) и нормализованные кривые `easeOutExpo`/`easeInExpo` вынесены в [HookUtils.java](src/com/nothing/blurshortcuts/HookUtils.java); дубли удалены из 7 классов хуков (~270 строк дубликатов).
  - Убран частый `Log.e`-спам bouncer-событий в `XposedInit.java`.
- Починен сброс настроек до дефолтов после перезагрузки/обновления модуля под `VectorLegacyBridge` (где отсутствует класс `de.robv.android.xposed.XSharedPreferences`):
  - Добавлен read-only `PrefsProvider` (`directBootAware="true"`, `content://com.nothing.blurshortcuts.prefs`).
  - В `XposedInit.java` внедрена 3-уровневая загрузка `loadPrefsSmart()`: `XSharedPreferences` → `PrefsProvider` → device-protected локальный кэш (`nothing_layer_prefs_cache`) + подписка на `ACTION_USER_UNLOCKED`. Проверено по ADB: все 66 пользовательских настроек (`tint=material, hunBlur=20`) загружаются мгновенно при старте.
- Добавлена настраиваемая окантовка стекла (specular border) для всех 7 зон Glass Customizer:
  - Добавлена окантовка для `FrostedBackdropDrawable` (виджеты, иконки/папки рабочего стола, ярлыки экрана блокировки) и уведомлений экрана блокировки, включая динамический хук `CardClassLoader` системных виджетов (`NothingSoundRecorder`, `weather`, `hearthstone`, `SystemUI`, `smartcenter`) через `LauncherCardWidgetHostView`.
  - Добавлен отдельный переключатель «Окантовка стекла» в каждую из 7 карточек Glass Customizer с live-синхронизацией, сбросом, бэкапом и переводом на 10 языков.
- Починен оттенок стекла Material You (`sTintMode`) для всех поверхностей: добавлен адаптивный Material You tint-слой прямо в `FrostedBackdropDrawable.draw` и `renderLockscreenCard` (работает даже при R8-обфускации `tintPaint`/`buildColorFilter`), переведены `RemoteInputView`, кнопки оверлея скриншота и fallback-ветки экрана блокировки на `adjustTintColor`, добавлено live-обновление `BlurredCapsuleDrawable` громкости.
- Сборка `./build.sh` → `bin/NothingLayer.apk` (0.66 MiB, R8); `build_env/` в `.gitignore`.

## Следующие шаги
- Все 4 этапа аудита завершены и проверены на устройстве. При необходимости — подготовить релиз (поднять `versionCode`/`versionName`, обновить README/changelog).

## Грабли
- `build_env` — локальный симлинк на тулчейн, не коммитить.
- В `bin/` лежат рабочие png/xml (игнорируются git) — не удалять без нужды.
