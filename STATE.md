# Состояние: NothingLayer

Обновлено: 2026-12-25

## Что это
Xposed/LSPosed-модуль визуальных/анимационных улучшений Nothing OS 5.0 (Android 17) + компаньон. Package `com.nothing.blurshortcuts`, репо `Ak1o-T/NothingLayer`.

## Что работает
- Версия `v2.1.1` (`versionCode 53`), ветка `master`, сборка `./build.sh` → `bin/NothingLayer.apk` (0.71 MiB, R8).
- **Безопасность (P0):** валидация APK + 60с таймаут `su` в `UpdateChecker`; `sPrefIconGenEnabled`-гард в `IconsBlurHook`; `ACTION_PREFS_CHANGED` под `signature`-правом `SYNC_PREFS`; `PrefsProvider` (`exported="true"`) защищён `isCallerAllowed()` во всех методах (UID 2000 получает `SecurityException`).
- **SystemUI / Recents (`XposedInit.java`, `SystemGlassHooks.java`, `SurfaceLumaSampler.java`):**
  - `SurfaceLumaSampler`: `isAttached`/`updateTint`/`isAvailable`, кэш `SurfaceControl` и `ColorStateList`, ранний выход при неизменном `isDarkBg`, коалесинг `pending` (≤1 `applyToSubtree`/кадр), порог перерегистрации 48px / 120мс, `saveOriginal=true` + возврат цветов на detach для HUN, Volume и Toast.
  - Шторка: `sActualHeightField` приоритетнее `sGetActualHeightMethod.invoke` в `notifDrawHook`, прямые поля `mDrawingAppearAnimation`/`mCustomOutline`/`mShelfIcons`, кэш `isAlignedToRight` по `layoutDirection`, `sShadeExpandedHookActive` без 16мс поллинга при активном хуке `setIsExpanded`.
  - Recents: `tintRecentsSubtree` для plain `View` ограничен ресурсами `icon/shortcut/arrow/chevron` и `!bg.isStateful()`.
- **Лаунчер (`AppDrawerGlassHooks.java`, `IconsBlurHook.java`):** `rc.clipRect(0,0,iw,ih)`, кэш `RenderEffect`, 60 Гц троттлинг перезаписи `sSearchBlurNode`, убраны `synchronized`-блоки из draw-путей App Drawer; в `IconsBlurHook` — `sLauncherHooked` в конце `initLauncher` + `sLauncherInitializing`, фоновая очистка `getCleanedBitmap` (bounded executor + `LruCache(64)`), полные `PaintSnapshot`/`DelegateSnapshot` для `restoreDelegate`, фоновый `handleThemeTransition`.
- **Настройки и визуал (`AppStrings.java`, `SettingsActivity.java`, `BlurPrefs.java`, `GlassStyleConfig.java`):** восстановлен `lang_system` во всех 10 словарях; UI `.commit()` → `.apply()` (кроме фоновых на `mIoExecutor`); дефолты и пресеты откалиброваны под `p^1.5`/`p^1.6` (сток ~63%: `25/20`, `63/63`, `82/78`, `100/90`); `applyLightReadabilityBoost` переведён в fallback-only при недоступном `SurfaceLumaSampler`; единые `GLASS_STROKE_COLOR_*`.

## Замеры `./tools/qa_gfxinfo.sh` (Nothing Phone 3, 120 Гц, тёплый прогон)
- **App Drawer Scroll:** `0.35–0.71%` janky, 99th `16–20 мс` — **PASS**
- **App Drawer Open:** `1.46–2.23%` janky, 99th `32–34 мс` (было 69 мс), missed `0` — p99 выше цели `≤24 мс`
- **Shade (3×):** `3.04–3.25%` janky, 99th `32–42 мс`, missed `3–5` — выше цели `≤2% / ≤24 мс / missed 0`
- **Volume:** `1.67%` janky, 99th `26 мс`, missed `0` — **PASS**
- **Recents:** `6.35%` janky, 99th `21 мс`, missed `0` — **PASS**
- **PrefsProvider / CrashLog / Logcat:** **PASS** (0 крашей, 0 ошибок)

## Что ещё открыто
- Шторка (`3.04–3.25%`, p99 `32–42 мс`, missed `3–5`) и App Drawer Open (p99 `32–34 мс`) пока не укладываются в жёсткие пороги QA (нужен Perfetto-профиль шторки и оптимизация первого кадра открытия App Drawer / вложенного `appsView.draw(rc)`).
- В `XposedInit` сохраняются fallback-вызовы `sGetActualHeightMethod.invoke` / `sShelfIconsGetActualWidthMethod.invoke` при отсутствии/нуле прямых полей; `DEBUG`-гейт логов ещё не добавлен.
- Релиз `v2.2.0` — после дожатия порогов QA.

## Грабли
- `build_env` — локальный симлинк на тулчейн, не коммитить.
- В `bin/` лежат рабочие png/xml (игнорируются git) — не удалять.
