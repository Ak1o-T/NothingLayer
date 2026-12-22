# Состояние: NothingLayer

Обновлено: 2026-12-22

## Что это
Xposed/LSPosed-модуль визуальных/анимационных улучшений Nothing OS 5.0 (Android 17) + компаньон. Package `com.nothing.blurshortcuts`, репо `Ak1o-T/NothingLayer`.

## Что работает
- Версия `v2.1.0` (`versionCode 52`), ветка `master`, сборка `./build.sh` → `bin/NothingLayer.apk` (0.66 MiB, R8).
- Завершены и проверены на устройстве (`00019156O000893`) 4 этапа аудита: безопасность/live-синк, 18/18 SystemUI-хуков, R8, `HookUtils.java`.
- Нет сброса настроек под `VectorLegacyBridge`: `XSharedPreferences` → `PrefsProvider` (`directBootAware`) → DE-кэш.
- **Glass Customizer (7 зон):** блюр, плотность, оттенок (Nothing / Material You) и окантовка стекла (тумблер на каждую зону, 10 языков, сброс, бэкап).
- Окантовка и Material You работают везде: виджеты (`CardClassLoader` + `WeakHashMap`), иконки/папки, экран блокировки, `RemoteInputView`, кнопки скриншота, live-громкость.

## Следующие шаги
- При желании — подготовить релиз (поднять `versionCode`/`versionName`, обновить README/changelog).

## Грабли
- `build_env` — локальный симлинк на тулчейн, не коммитить.
- В `bin/` лежат рабочие png/xml (игнорируются git) — не удалять.
