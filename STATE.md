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
- Сборка `./build.sh` → `bin/NothingLayer.apk`; `build_env/` в `.gitignore`.

## Следующие шаги
- Этап 4 аудита: вынос общих `HookUtils`/`AnimUtils`, очистка шумных `Log.e` в `XposedInit.java` и декомпозиция монолита.

## Грабли
- `build_env` — локальный симлинк на тулчейн, не коммитить.
- В `bin/` лежат рабочие png/xml (игнорируются git) — не удалять без нужды.
