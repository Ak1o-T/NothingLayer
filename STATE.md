# Состояние: NothingLayer

Обновлено: 2026-12-25

## Что это
Xposed/LSPosed-модуль визуальных/анимационных улучшений Nothing OS 5.0 (Android 17) + компаньон. Package `com.nothing.blurshortcuts`, репо `Ak1o-T/NothingLayer`.

## Что работает
- Версия `v2.1.1` (`versionCode 53`), ветка `master`, сборка `./build.sh` → `bin/NothingLayer.apk` (0.70 MiB, R8).
- **Безопасность (P0):** валидация APK (`packageName`, `versionCode`, подпись) + 60с таймаут `su` в `UpdateChecker`; `sPrefIconGenEnabled`-гард и сохранение размеров `buildPlate` в `IconsBlurHook`; `ACTION_PREFS_CHANGED` под `signature`-правом `SYNC_PREFS` (+ `ACTION_USER_UNLOCKED` на `RECEIVER_NOT_EXPORTED`); `PrefsProvider` (`exported="true"` для cross-UID) защищён `isCallerAllowed()` во всех методах (`call`/`query`/`getType`/`insert`/`delete`/`update`, проверено: shell UID 2000 получает `SecurityException`).
- **SystemUI / Recents (`XposedInit.java`, `SystemGlassHooks.java`, `SurfaceLumaSampler.java`):** событийный кэш `isRowHun` (с ранним выходом при `isShadeExpanded()` и хуком `NotificationStackScrollLayout.setIsExpanded` — исключает утечку HUN-блюра в раскрытой шторке), кэш `isChildInGroup`/`isGroupExpanded`/`mBackgroundNormal`/`showNoBg`/`isShadeExpanded`, чанкинг (по 12) `sClearAllNotificationBlursRunnable`, одноразовый post в `KeyguardSecurityContainer.dispatchDraw`, `inProgress/done` в `initSystemUI`/`initLauncher`/`TaskCornerRadius`, динамический `closingBox[0]` в `syncTaskMenuRevealAnimator`, полная высота `getOrRecordSnapshotBlurNode` + кэш `Path` + `mEffAlpha`, стабильная пилюля `ClearAllButton` (сохранение `OnAttachStateChangeListener` + fallback `mEffAlpha`), **адаптивный контраст текста и иконок** (чистый белый на тёмном стекле / тёмный на светлом с учётом тинта): в Recents (`IconAppChipView` + `TaskMenuView` по фоновому кэшированному сэмплингу снапшота, `ClearAllButton` по `WallpaperColors`) и в SystemUI (**Volume**, **HUN** с возвратом исходных цветов в `cleanupBlur`, **Toast**) через SurfaceFlinger `CompositionSamplingListener`.
- **Лаунчер (`AppDrawerGlassHooks.java`, `IconsBlurHook.java`):** `ThreadLocal` для `sRecordingSearchBlur`/`sTmpPanelRect`/`sDrawnCardStateTl`/`sPixelScratchBuf`, `LruCache(64)` для `compositePlateCacheLight/Dark`, сериализация `handleThemeTransition` через `sThemeTransitionGen` и очистка кэшей, `TAG_APPLIED_GEN`, возврат `mHeaderPaint`/navbar.
- **Настройки и гигиена (`SettingsActivity.java`, `GlassStyleConfig.java`, `AppStrings.java`, `tools/qa_gfxinfo.sh`):** единая нелинейная перцептивная шкала **`0..100%`** (`p^1.5` блюр + `p^1.6` плотность + плавный светлый буст читаемости `applyLightReadabilityBoost` для HUN `+44` и Volume `+38`) для всех 8 зон стекла (с разовой миграцией `_internal_glass_blur_pct_v2`, 1:1 калибровкой Volume, пилюли поиска `AppDrawer` и float `0..35f` для `FrostedBackdropConfig`), **пресеты стекла** (4 встроенных: `15/12`, `50/50`, `75/70`, `100/90` + неограниченные пользовательские в `glass_custom_presets` с сохранением снимка всех 8 зон, именем и удалением по долгому тапу) и **мастер-блок «Для всех элементов сразу»** (размытие, плотность, окантовка) с сохранением всех 8 индивидуальных карточек; 2 пула (`mBgExecutor` + `mIoExecutor`), таймауты `waitFor`, фоновый экспорт/импорт со строгим `ALLOWED_BACKUP_KEYS`, 10 языков, `./tools/qa_gfxinfo.sh`.

## Что ещё открыто
- По `./tools/qa_gfxinfo.sh`: `com.android.systemui` ~6.7% janky / 99th 48 мс, `com.nothing.launcher` ~3.7% janky / 99th 36 мс (остались вложенный `appsView.draw(rc)` при скролле, `sGetActualHeightMethod.invoke` в `notifDrawHook` и `DEBUG`-гейт логов).
- Релиз `v2.2.0` — после прохождения целевых порогов QA.

## Грабли
- `build_env` — локальный симлинк на тулчейн, не коммитить.
- В `bin/` лежат рабочие png/xml (игнорируются git) — не удалять.
