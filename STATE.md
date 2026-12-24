# Состояние: NothingLayer

Обновлено: 2026-12-24

## Что это
Xposed/LSPosed-модуль визуальных/анимационных улучшений Nothing OS 5.0 (Android 17) + компаньон. Package `com.nothing.blurshortcuts`, репо `Ak1o-T/NothingLayer`.

## Что работает
- Версия `v2.1.1` (`versionCode 53`), ветка `master`, сборка `./build.sh` → `bin/NothingLayer.apk` (0.70 MiB, R8).
- Нет сброса настроек под `VectorLegacyBridge`: `XSharedPreferences` → `PrefsProvider` (`directBootAware`, allowlist по `Binder.getCallingUid()`) → DE-кэш.
- **Glass Customizer (8 зон):** 15 переключателей блюра/стекла, блюр, плотность, оттенок (Nothing / Material You) и окантовка стекла (10 языков, сброс, бэкап); 30 твиков в 7 категориях. Включает **App Drawer** (блюр, Smart-папки, `SmartFullSheet`, поиск + Compose-пилюля `drawer_search_bar`, живые часы, возврат к стоку).
- **Аудит 2026-12-24 (проверено на `00019156O000893`, 0 ошибок в logcat):**
  - **P0:** валидация APK (`packageName`, `versionCode`, подпись) + 60с таймаут `su`; `sPrefIconGenEnabled`-гард и сохранение размеров `buildPlate` в `IconsBlurHook`; `ACTION_PREFS_CHANGED` под `signature`-правом `SYNC_PREFS` (+ `ACTION_USER_UNLOCKED` на `RECEIVER_NOT_EXPORTED`); allowlist в `PrefsProvider`.
  - **SystemUI / шторка / Bouncer / Recents:** событийный кэш `isRowHun` (без 24 мс TTL — инвалидация в `setPinned`/`setHeadsUp`/`setHeadsUpAnimatingAway` и `sHunStateGen`), кэш `isChildInGroup`/`isGroupExpanded`/`mBackgroundNormal`/`showNoBg`/`isShadeExpanded` в `notifDrawHook`, `sStatusBarStateResolved`, чтение `sActualHeightField` до `Method.invoke` в `HunPreDrawListener`/`LockscreenPreDrawListener`, чанкинг (по 12) в `sClearAllNotificationBlursRunnable`; одноразовый post в `KeyguardSecurityContainer.dispatchDraw`; флаги `inProgress/done` в `initSystemUI`/`initLauncher`/`TaskCornerRadius`; снятие `TAG_KEY_RECENTS_PREDRAW` в `onViewDetachedFromWindow`, дедупликация `syncTaskMenuRevealAnimator`, `mIdsResolved`, diff в `syncWindowBlurAlpha`, полная высота `getOrRecordSnapshotBlurNode` + кэш `Path` + `mEffAlpha`. Замер шторки (3×, 715 кадров): janky `4.60% → 3.78%`, 99th `48 → 36 мс`, missed Vsync `8 → 3`, max `117 → 62 мс`, 0 ошибок в logcat.
  - **Лаунчер:** `ThreadLocal` для `sRecordingSearchBlur`/`sTmpPanelRect`/`sPixelScratchBuf`, dirty-флаг + 16 мс троттлинг `sSearchBlurNode`, `TAG_APPLIED_GEN`, возврат `mHeaderPaint`/navbar; полный `restoreDelegate` (`colorFg` + `monoPaint`), очистка всех 7 кэшей в `handleThemeTransition` вне глобального лока, `WeakReference` для `activeLauncher`/`providerInstance`, diff в `updatePrefs`.
  - **Инфраструктура / UI:** нормализация `_internal_*` до diff в `saveLocalPrefsCache`/`loadPrefsSmart`; ограниченный (512) кэш без вечного `MISS_SENTINEL` в `HookUtils`; единый `mBgExecutor` + сброс `mPerAppLoadGen` в `onDismiss`/`onPause`/`onDestroy` + фоновая запись импорта бэкапа в `SettingsActivity`.

## Следующие шаги
- Опциональная гигиена: удалить 27 неиспользуемых ключей `AppStrings`, перевести `Log.i` под `DEBUG`-флаг, проверить `gfxinfo` шторки после перезапуска SystemUI.
- Подготовить релиз (`v2.2.0`: поднять `versionCode`/`versionName`, обновить README/changelog).

## Грабли
- `build_env` — локальный симлинк на тулчейн, не коммитить.
- В `bin/` лежат рабочие png/xml (игнорируются git) — не удалять.
