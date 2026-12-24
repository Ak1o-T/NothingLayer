# Состояние: NothingLayer

Обновлено: 2026-12-24

## Что это
Xposed/LSPosed-модуль визуальных/анимационных улучшений Nothing OS 5.0 (Android 17) + компаньон. Package `com.nothing.blurshortcuts`, репо `Ak1o-T/NothingLayer`.

## Что работает
- Версия `v2.1.1` (`versionCode 53`), ветка `master`, сборка `./build.sh` → `bin/NothingLayer.apk` (0.70 MiB, R8).
- **Безопасность (P0):** валидация APK (`packageName`, `versionCode`, подпись) + 60с таймаут `su` в `UpdateChecker`; `sPrefIconGenEnabled`-гард и сохранение размеров `buildPlate` в `IconsBlurHook`; `ACTION_PREFS_CHANGED` под `signature`-правом `SYNC_PREFS` (+ `ACTION_USER_UNLOCKED` на `RECEIVER_NOT_EXPORTED`); `PrefsProvider` (`exported="true"` для cross-UID) защищён `isCallerAllowed()` во всех методах (`call`/`query`/`getType`/`insert`/`delete`/`update`, проверено: shell UID 2000 получает `SecurityException`).
- **SystemUI / Recents (`XposedInit.java`):** событийный кэш `isRowHun` (без TTL), кэш `isChildInGroup`/`isGroupExpanded`/`mBackgroundNormal`/`showNoBg`/`isShadeExpanded`, чанкинг (по 12) `sClearAllNotificationBlursRunnable`, одноразовый post в `KeyguardSecurityContainer.dispatchDraw`, `inProgress/done` в `initSystemUI`/`initLauncher`/`TaskCornerRadius`, динамический `closingBox[0]` в `syncTaskMenuRevealAnimator`, полная высота `getOrRecordSnapshotBlurNode` + кэш `Path` + `mEffAlpha`.
- **Лаунчер (`AppDrawerGlassHooks.java`, `IconsBlurHook.java`):** `ThreadLocal` для `sRecordingSearchBlur`/`sTmpPanelRect`/`sDrawnCardStateTl`/`sPixelScratchBuf`, `LruCache(64)` для `compositePlateCacheLight/Dark`, сериализация `handleThemeTransition` через `sThemeTransitionGen` и очистка кэшей, `TAG_APPLIED_GEN`, возврат `mHeaderPaint`/navbar.
- **Настройки и гигиена (`SettingsActivity.java`, `GlassStyleConfig.java`, `AppStrings.java`, `tools/qa_gfxinfo.sh`):** единая оптическая шкала **`0..100%`** для размытия и плотности во всех 8 зонах стекла (с разовой миграцией `_internal_glass_blur_pct_v2`, 1:1 калибровкой Volume без спец-случая `26dp`, пилюли поиска `AppDrawer` 1:1 и float `0..35f` для `FrostedBackdropConfig`); 2 пула (`mBgExecutor` + `mIoExecutor`, `shutdownNow()` в `onDestroy`), убраны raw `new Thread`, таймауты на `waitFor` и `pkill -TERM`, фоновый экспорт/импорт со строгим `ALLOWED_BACKUP_KEYS` и проверкой `ed.commit()`, удалены 27 неиспользуемых ключей `AppStrings` (−270 строк), добавлен `./tools/qa_gfxinfo.sh`.

## Что ещё открыто
- По `./tools/qa_gfxinfo.sh`: `com.android.systemui` ~6.7% janky / 99th 48 мс, `com.nothing.launcher` ~3.7% janky / 99th 36 мс (остались вложенный `appsView.draw(rc)` при скролле, `sGetActualHeightMethod.invoke` в `notifDrawHook`, `DEBUG`-гейт логов и проверка `ClearAllButton` хука).
- Релиз `v2.2.0` — после прохождения целевых порогов QA.

## Грабли
- `build_env` — локальный симлинк на тулчейн, не коммитить.
- В `bin/` лежат рабочие png/xml (игнорируются git) — не удалять.
