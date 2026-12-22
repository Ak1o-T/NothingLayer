# Состояние: NothingLayer

Обновлено: 2026-12-22

## Что это
Xposed/LSPosed-модуль визуальных и анимационных улучшений Nothing OS 5.0 (Android 17) + приложение-компаньон. Package `com.nothing.blurshortcuts`, репозиторий Ak1o-T/NothingLayer.

## Сейчас
- Версия v2.1.0 (versionCode 52), ветка `master`.
- Завершён и проверен на устройстве (`00019156O000893`) этап 1 аудита:
  - `UpdateChecker`: защита HTTPS-редиректов, устранён потенциальный deadlock в `installViaRoot` (`ProcessBuilder.redirectErrorStream(true)`).
  - `IconsBlurHook`: все `WeakHashMap`-кэши обёрнуты в `Collections.synchronizedMap`/`synchronizedSet`.
  - `BlurPrefs` + `XposedInit`: `ACTION_PREFS_CHANGED` больше не доверяет extras — ресивер перечитывает `XSharedPreferences` напрямую; добавлен live-синк настроек в `system_server` (`ActivityManagerService.systemReady`); часть шумных `Log.e` переведена в `Log.i`/`Log.w`.
  - `SettingsActivity`: `commit()` вместо `apply()` при импорте JSON-бэкапа.
- Сборка `./build.sh` → `bin/NothingLayer.apk`; `build_env/` в `.gitignore`.

## Следующие шаги
- Этап 2 аудита: OTA-устойчивость SystemUI-хуков (убрать хрупкие синтетические имена Compose-лямбд в `BouncerHooks`/`LockscreenHooks`/`LockscreenAnimHooks` + проверить пропущенные `HUN fly` и `Pop-up window` классы из logcat).
- Этап 3 аудита: R8-шринкинг и релизная подпись в `build.sh`.
- Этап 4 аудита: вынос общих `HookUtils`/`AnimUtils` и декомпозиция `XposedInit.java`.

## Грабли
- `build_env` — локальный симлинк на тулчейн, не коммитить.
- В `bin/` лежат рабочие png/xml (игнорируются git) — не удалять без нужды.
