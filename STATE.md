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
- Сборка `./build.sh` → `bin/NothingLayer.apk`; `build_env/` в `.gitignore`.

## Следующие шаги
- Этап 3 аудита: R8-шринкинг и релизная подпись в `build.sh`.
- Этап 4 аудита: вынос общих `HookUtils`/`AnimUtils` и декомпозиция `XposedInit.java`.

## Грабли
- `build_env` — локальный симлинк на тулчейн, не коммитить.
- В `bin/` лежат рабочие png/xml (игнорируются git) — не удалять без нужды.
