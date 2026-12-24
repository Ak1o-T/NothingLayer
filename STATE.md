# Состояние: NothingLayer

Обновлено: 2026-12-24

## Что это
Xposed/LSPosed-модуль визуальных/анимационных улучшений Nothing OS 5.0 (Android 17) + компаньон. Package `com.nothing.blurshortcuts`, репо `Ak1o-T/NothingLayer`.

## Что работает
- Версия `v2.1.1` (`versionCode 53`), ветка `master`, сборка `./build.sh` → `bin/NothingLayer.apk` (0.70 MiB, R8).
- Нет сброса настроек под `VectorLegacyBridge`: `XSharedPreferences` → `PrefsProvider` (`directBootAware`, allowlist по `Binder.getCallingUid()`) → DE-кэш.
- **Glass Customizer (8 зон):** 15 переключателей блюра/стекла, блюр, плотность, оттенок (Nothing / Material You) и окантовка стекла (10 языков, сброс, бэкап); в 7 категориях на главном экране 30 твиков. Включает **App Drawer** (блюр, `SmartFolderIcon`, `SmartEntranceIcon`, `SmartFullSheet`, `PredictionRowView`, поиск + Compose-пилюля `drawer_search_bar`, живые часы, возврат к стоку).
- **Аудит 2026-12-24 (Волны 1–4 завершены и проверены на `00019156O000893`):**
  - **Волна 1 (P0):** проверка APK (`packageName`, `versionCode`, подпись) + 60с таймаут `su` в `UpdateChecker`; `sPrefIconGenEnabled`-гард и сохранение размеров `buildPlate` в `IconsBlurHook`; `ACTION_PREFS_CHANGED` под `signature`-правом `SYNC_PREFS` (+ `ACTION_USER_UNLOCKED` на `RECEIVER_NOT_EXPORTED`); allowlist в `PrefsProvider`.
  - **Волна 2 (P1, лаунчер):** dirty-флаг + 16 мс троттлинг `sSearchBlurNode`, `TAG_APPLIED_GEN`, возврат `mHeaderPaint`/navbar scrim, вынос `setLayoutParams` из `dispatchDraw`, учёт `isPowerSaveMode`; diff в `IconsBlurHook.updatePrefs`, `WeakReference` для `activeLauncher`/`providerInstance`, вынос `handleThemeTransition` из `onDraw`, кэш `getWorkspace`/`getHotseat`/`Folder.getOpen`/`ApplicationContext`, dirty-подписка `updateWallpaperCache`.
  - **Волна 3 (P1, SystemUI/Recents):** вынос мутаций из `KeyguardSecurityContainer.dispatchDraw`, pref-guard в `handleBouncerTransitionProgress`, снят лок в `refreshLockscreenFrostedDrawables`, кэш `mDialog` и сигнатура `TAG_KEY_VOL_STYLE_SIG` в Volume, безопасное скрытие Captions; в Recents исправлена обрезка нижних 35% в `getOrRecordSnapshotBlurNode`, убран глобальный хук `View.setBackgroundDrawable`, кэш `TaskCornerRadius.get`/`Path` и `mEffAlpha` во всех ветках.
  - **Волна 4 (P2/P3 + дожим):** глобальный `ConcurrentHashMap`-кэш в `HookUtils`, кэш `XSharedPreferences` и diff в `loadPrefsSmart`/`saveLocalPrefsCache`, кэш `ApplicationContext` в `SystemGlassHooks`, fast-path `isRowHun` на локскрине и `effAlpha` в `ensureRecentsPreDraw`, `sPrefDragBlur`-гард и очистка `monoPaint` в `IconsBlurHook`, защита анимаций детей в `applySmartEntranceCardGlass`, 40 мс debounce слайдеров, асинхронный per-app диалог (с 100 мс debounce поиска), валидация бэкапа и щадящий рестарт SystemUI без `screenshot` в `SettingsActivity`.

## Следующие шаги
- При желании — подготовить релиз (`v2.2.0`: поднять `versionCode`/`versionName`, обновить README/changelog).

## Грабли
- `build_env` — локальный симлинк на тулчейн, не коммитить.
- В `bin/` лежат рабочие png/xml (игнорируются git) — не удалять.
