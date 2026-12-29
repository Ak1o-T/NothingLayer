package com.nothing.blurshortcuts;

import android.app.Activity;
import android.content.Context;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RecordingCanvas;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.RenderEffect;
import android.graphics.RenderNode;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.ImageView;
import android.widget.TextView;

import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;

import static com.nothing.blurshortcuts.HookUtils.findClassSafe;
import static com.nothing.blurshortcuts.HookUtils.findFieldSafe;
import static com.nothing.blurshortcuts.HookUtils.findMethodSafe;
import static com.nothing.blurshortcuts.HookUtils.getStaticFieldSafe;

/**
 * Frosted glass App Drawer (AllApps) for Nothing Launcher:
 *  - Live 120Hz SurfaceFlinger backdrop blur synced to swipe gesture via BaseDepthControllerImpl
 *  - Translucent frosted scrim (Nothing Neutral or Material You + Density slider 0..100%)
 *  - Frosted glass pill search bar with optional specular border (NTAppsSearchContainerLayout)
 *  - Softened header protection & transparent nav bar scrim over glass
 *  - Dedicated toggle: when disabled, restores stock Nothing Launcher appearance live
 */
public final class AppDrawerGlassHooks {

    private static final String TAG = "NothingLayerDrawer";
    private static final int TAG_ORIG_SEARCH_BG = 0x7e0b9201;
    private static final int TAG_ORIG_VIEW_BG = 0x7e0b9202;
    private static final int TAG_ORIG_RV_PAINT = 0x7e0b9203;
    private static final int TAG_ORIG_FG_PAINT = 0x7e0b9204;
    private static final int TAG_ORIG_PRED_PAINT = 0x7e0b9205;
    private static final int TAG_SMART_CORNER_RADIUS = 0x7e0b9206;
    private static final int TAG_ORIG_CLIP_PADDING = 0x7e0b9207;
    private static final int TAG_ORIG_CLIP_CHILDREN = 0x7e0b9208;
    private static final int TAG_ORIG_CHILD_ALPHA = 0x7e0b9209;
    private static final int TAG_ORIG_NAV_PAINT = 0x7e0b920a;
    private static final int TAG_ORIG_DRAW_BG_MASK = 0x7e0b920b;
    private static final int TAG_ORIG_RV_BOTTOM_MARGIN = 0x7e0b920c;
    private static final int TAG_ORIG_RV_PAD_BOTTOM = 0x7e0b920d;
    private static final int TAG_ORIG_SHEET_SCRIM_COLOR = 0x7e0b920e;
    private static final int TAG_APPLIED_GEN = 0x7e0b920f;
    private static final int TAG_ORIG_HEADER_ALPHA = 0x7e0b9210;
    private static final int TAG_TRACKED_CARD = 0x7e0b9211;
    private static final int TAG_ORIG_TEXT_COLOR = 0x7e0b9212;
    private static final int TAG_ORIG_HINT_COLOR = 0x7e0b9213;
    private static final int TAG_ORIG_IMG_TINT = 0x7e0b9214;
    private static final int TAG_INK_STATE = 0x7e0b9215;
    private static final Object DRAWER_NULL_TINT_SENTINEL = new Object();
    private static ColorStateList sCachedDrawerInkDark;
    private static ColorStateList sCachedDrawerInkLight;
    private static final float TARGET_ALL_APPS_DEPTH = 1.0f;

    /**
     * Drop-in transparent Paint that ignores setColor/setAlpha/setARGB so stock dispatchDraw
     * methods cannot re-paint opaque dark-gray cards on top of our FrostedBackdropDrawable.
     */
    private static final class SilentPaint extends Paint {
        SilentPaint() {
            super();
            super.setColor(Color.TRANSPARENT);
            super.setAlpha(0);
        }
        @Override public void setColor(int color) { super.setColor(Color.TRANSPARENT); }
        @Override public void setAlpha(int a) { super.setAlpha(0); }
        @Override public void setARGB(int a, int r, int g, int b) { super.setColor(Color.TRANSPARENT); }
    }
    private static final Paint sSilentPaint = new SilentPaint();

    private static volatile boolean sPrefEnabled = true;
    private static boolean sInstalled = false;

    private static volatile float sAllAppsTargetDepth = TARGET_ALL_APPS_DEPTH;
    private static volatile int sOrigMaxBlurRadius = -1;
    private static volatile int sStockScrimColorDark = 0xFF141416;
    private static volatile int sStockScrimColorLight = 0xFFF4F4F6;
    private static volatile int sStockScrimFgDark = Color.TRANSPARENT;
    private static volatile int sStockScrimFgLight = Color.TRANSPARENT;
    private static volatile boolean sStockDarkCaptured = false;
    private static volatile boolean sStockLightCaptured = false;

    // Weak references for instant live refresh without launcher restart
    private static volatile WeakReference<Object> sDepthControllerRef = new WeakReference<>(null);
    private static volatile WeakReference<Object> sLauncherRef = new WeakReference<>(null);
    private static volatile WeakReference<View> sScrimViewRef = new WeakReference<>(null);
    private static volatile WeakReference<View> sAppsViewRef = new WeakReference<>(null);
    private static final Set<View> sSearchLayouts =
            Collections.synchronizedSet(Collections.newSetFromMap(new WeakHashMap<View, Boolean>()));
    private static final Set<View> sRecyclerViews =
            Collections.synchronizedSet(Collections.newSetFromMap(new WeakHashMap<View, Boolean>()));
    private static final Set<View> sPredictionRows =
            Collections.synchronizedSet(Collections.newSetFromMap(new WeakHashMap<View, Boolean>()));
    private static final Set<View> sSmartFolderCards =
            Collections.synchronizedSet(Collections.newSetFromMap(new WeakHashMap<View, Boolean>()));
    private static final Set<View> sSmartEntranceCards =
            Collections.synchronizedSet(Collections.newSetFromMap(new WeakHashMap<View, Boolean>()));
    private static final Set<View> sSmartFullSheets =
            Collections.synchronizedSet(Collections.newSetFromMap(new WeakHashMap<View, Boolean>()));
    private static final Set<View> sSuggestItemViews =
            Collections.synchronizedSet(Collections.newSetFromMap(new WeakHashMap<View, Boolean>()));
    private static final Set<View> sSearchComposeViews =
            Collections.synchronizedSet(Collections.newSetFromMap(new WeakHashMap<View, Boolean>()));
    private static final Set<View> sSearchListComposeViews =
            Collections.synchronizedSet(Collections.newSetFromMap(new WeakHashMap<View, Boolean>()));
    private static final ThreadLocal<Boolean> sInDrawerSearchBarDraw = new ThreadLocal<>();
    private static final ThreadLocal<Boolean> sInDrawerSearchListDraw = new ThreadLocal<>();
    private static volatile View sCurrentSearchComposeView = null;
    private static volatile View sCurrentSearchListComposeView = null;
    private static volatile int sDrawerSearchBarId = -1;
    private static volatile int sDrawerSearchListId = -1;
    private static final class DrawnCardState {
        final float[] rects = new float[64]; // up to 16 cards * 4 (l,t,r,b)
        int count = 0;
        int cardIdx = 0;
    }
    private static final ThreadLocal<DrawnCardState> sDrawnCardStateTl = new ThreadLocal<DrawnCardState>() {
        @Override
        protected DrawnCardState initialValue() {
            return new DrawnCardState();
        }
    };
    private static volatile int sLastSearchListCardCount = 0;
    private static volatile long sLastSearchListDrawUptime = 0L;
    private static volatile long sLastDrawerRvDrawUptime = 0L;
    private static volatile boolean sWasInSearchMode = false;
    private static final Paint sSearchHighlightPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private static final Paint sSearchHighlightBorderPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    static {
        sSearchHighlightPaint.setStyle(Paint.Style.FILL);
        sSearchHighlightBorderPaint.setStyle(Paint.Style.STROKE);
    }
    private static final android.graphics.Matrix sComposeCanvasMatrix = new android.graphics.Matrix();
    private static final float[] sComposeMatrixValues = new float[9];
    private static Method sComposeGetDrawContext;
    private static Method sComposeGetCanvas;
    private static Method sComposeGetInternalCanvas;
    private static Field sComposeInternalCanvasField;
    private static Method sComposeGetSize;
    private static Method sComposeDrawContent;
    private static Field sBgNodeColorField;
    private static Field sBgNodeAlphaField;
    private static Field sBgNodeBrushField;
    private static Field sModNodeCoordinatorField;
    private static Method sCoordLocalToScreenMethod;
    private static Method sCoordInvalidateLayerMethod;
    private static Method sCoordIsAttachedMethod;
    private static final int TAG_KEY_SEARCH_PILL_STATE = 0x7e0b9510;
    private static final int TAG_KEY_RV_SCROLL_Y = 0x7e0b9511;
    private static volatile WeakReference<View> sActiveDrawerRvRef = new WeakReference<>(null);
    private static final Map<Object, Long> sSearchCardCoordPos = new WeakHashMap<>();
    private static volatile WeakReference<Object> sSearchBarCoordRef = new WeakReference<>(null);
    private static volatile int sLastSearchBarScreenY = Integer.MIN_VALUE;
    private static volatile boolean sSearchBarLayerDirty = false;
    private static final long SEARCH_NODE_FADE_MS = 140L;
    private static final Runnable sSearchFadeStepRunnable = new Runnable() {
        @Override
        public void run() {
            if (!sPrefEnabled) return;
            invalidateSearchBarCoordinatorOnly();
        }
    };
    private static boolean isRecordingSearchBlur() {
        return BackdropBlurLayer.isCapturingOnCurrentThread();
    }

    private static final BackdropBlurLayer.ContentRecorder sDrawerBlurRecorder =
            new BackdropBlurLayer.ContentRecorder() {
                @Override
                public void drawBase(RecordingCanvas rc, float originScreenX, float originScreenY,
                                     int capW, int capH, float downscale, boolean themeChanged) {
                }

                @Override
                public void drawGroupOverlay(ViewGroup group, RecordingCanvas rc) {
                    if (sPrefEnabled) drawFolderStylePanels(group, rc);
                }
            };

    /** Per-host search pill blur & paint state (no global RenderNode/Path/Rect/RenderEffect statics). */
    private static final class SearchPillBlurState {
        final BackdropBlurLayer layer;
        final Path clipPath = new Path();
        final RectF rectF = new RectF();
        final Paint tintPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        final Paint borderPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        final int[] anchorLoc = new int[2];
        LinearGradient borderGrad;
        float gradW = -1f;
        float gradH = -1f;
        boolean gradDark = false;
        float lastBaseX = Float.NaN;
        float lastBaseY = Float.NaN;
        long fadeStartUptime = 0L;
        boolean lastHadSearchList = false;
        View lastScrollRv = null;

        SearchPillBlurState(View host) {
            this.layer = BackdropBlurLayer.attach(
                    host, BackdropBlurLayer.Mode.CONTENT_CAPTURE, "NothingLayerSearchBlur");
            tintPaint.setStyle(Paint.Style.FILL);
            borderPaint.setStyle(Paint.Style.STROKE);
        }

        void discard() {
            if (layer != null) layer.discardDisplayList();
            fadeStartUptime = 0L;
        }
    }

    private static SearchPillBlurState getOrCreateSearchPillState(View acv) {
        if (acv == null) return null;
        Object tag = acv.getTag(TAG_KEY_SEARCH_PILL_STATE);
        if (tag instanceof SearchPillBlurState) {
            return (SearchPillBlurState) tag;
        }
        SearchPillBlurState state = new SearchPillBlurState(acv);
        acv.setTag(TAG_KEY_SEARCH_PILL_STATE, state);
        return state;
    }

    private static void invalidateAllSearchPillSources() {
        synchronized (sSearchComposeViews) {
            for (View cv : sSearchComposeViews) {
                if (cv == null) continue;
                Object tag = cv.getTag(TAG_KEY_SEARCH_PILL_STATE);
                if (tag instanceof SearchPillBlurState && ((SearchPillBlurState) tag).layer != null) {
                    ((SearchPillBlurState) tag).layer.invalidateSource();
                }
            }
        }
    }

    private static int getRvAccumScrollY(View rv) {
        if (rv == null) return 0;
        Object tag = rv.getTag(TAG_KEY_RV_SCROLL_Y);
        return (tag instanceof int[]) ? ((int[]) tag)[0] : 0;
    }

    private static void addRvAccumScrollY(View rv, int dy) {
        if (rv == null || dy == 0) return;
        Object tag = rv.getTag(TAG_KEY_RV_SCROLL_Y);
        int[] box;
        if (tag instanceof int[]) {
            box = (int[]) tag;
        } else {
            box = new int[1];
            rv.setTag(TAG_KEY_RV_SCROLL_Y, box);
        }
        box[0] += dy;
    }

    /**
     * Returns the accumulated consumed scroll dy of the all-apps RecyclerView. Avoids
     * computeVerticalScrollOffset(): its item-count estimate jumps by whole item heights when
     * children recycle, which desynchronizes the search-pill RenderNode sliding window.
     */
    private static int getRvScrollOffset(View rv) {
        if (rv == null) return 0;
        return getRvAccumScrollY(rv);
    }
    private static volatile boolean sComposeSearchBarDetected = false;
    private static volatile boolean sLegacySearchScanDone = false;
    private static volatile int sDrawerVisualGen = 1;
    private static volatile boolean sAppsViewBackdropBlurred = false;
    private static volatile int sOrigNavBarColor = Integer.MIN_VALUE;
    private static volatile Boolean sOrigNavBarContrastEnforced = null;
    private static volatile long sLastPowerSaveCheckUptime = 0L;
    private static volatile boolean sCachedPowerSaveMode = false;
    private static volatile long sLastAllAppsActiveUptime = 0L;
    private static volatile boolean sCachedAllAppsActive = false;
    private static volatile long sLastScrollInvalidateUptime = 0L;
    private static volatile long sLastProgressInvalidateUptime = 0L;
    private static volatile float sLastDrawerProgress = 1.0f;
    private static volatile boolean sLastSettledOpen = false;
    private static volatile boolean sDrawerOpening = false;
    private static volatile boolean sColdPrewarmScheduled = false;
    private static WeakReference<View> sLastTrackedSearchComposeRef = new WeakReference<>(null);
    private static WeakReference<View> sLastTrackedSearchListComposeRef = new WeakReference<>(null);
    private static final int[] sTmpPrLoc = new int[2];
    private static final int[] sTmpPillLoc = new int[2];
    private static Method sNtFrostedSetEnabled;
    private static Method sNtFrostedSetBackdrop;
    private static Method sNtFrostedUpdateOffset;
    private static Method sViewSetBgDrawable;
    private static boolean sNtFrostedMethodsResolved = false;
    private static final Handler sMainHandler = new Handler(Looper.getMainLooper());
    private static final Runnable sRefreshLiveRunnable = new Runnable() {
        @Override
        public void run() {
            refreshLive();
        }
    };
    private static final Map<View, List<Drawable>> sRvPanelDrawables = new WeakHashMap<>();
    private static final Map<View, Drawable> sSingleCardDrawables = new WeakHashMap<>();
    private static final Map<View, Integer> sCardLastUiMode = new WeakHashMap<>();
    private static final int[] sCardScreenLoc = new int[2];
    private static final ThreadLocal<RectF> sTmpPanelRectTl = new ThreadLocal<RectF>() {
        @Override
        protected RectF initialValue() {
            return new RectF();
        }
    };
    private static volatile boolean sLoggedUnknownPanelType = false;
    private static volatile boolean sLoggedSearchTree = false;

    private static volatile int sOrigSheetColorFallback = 0;
    private static volatile int sOrigSheetColorOverBlur = 0;
    private static volatile boolean sOrigSheetColorsCaptured = false;

    // Cached reflection handles
    private static Object sStateAllApps;
    private static Object sStateOverview;
    private static Field sDepthContainerField;
    private static Field sDepthMaxBlurField;
    private static Field sDepthPauseBlursField;
    private static Field sDepthCrossWindowField;
    private static Method sDepthApplyMethod;
    private static Method sGetStateManager;
    private static Method sGetState;
    private static Method sGetTargetState;
    private static Method sGetStableState;
    private static Field sSearchRelativeLayoutField;
    private static Field sSearchRippleViewField;
    private static Field sSearchEditTextField;
    private static Field sHeaderPaintField;
    private static Field sNavBarScrimPaintField;
    private static Field sBottomSheetBgField;
    private static Field sBottomSheetColorFallbackField;
    private static Field sBottomSheetColorOverBlurField;
    private static Field sNtForegroundPaintField;
    private static Field sNtDrawBgMaskField;
    private static Field sNtRvBgPaintField;
    private static Field sNtRvBgRadiusField;
    private static Field sNtRvPanelSizesField;
    private static Field sPredBgPaintField;
    private static Field sPredBgRadiusField;
    private static Field sIsDefaultDrawerField;
    private static Field sIsSearchingField;
    private static Field sEntranceContainerField;
    private static Class<?> sSmartFolderCardCls;
    private static Class<?> sSmartEntranceCardCls;
    private static Class<?> sSmartFullSheetCls;
    private static Field sSmartSheetMaskViewField;
    private static Field sSmartSheetColorScrimField;
    private static Field sSuggestBgRadiusField;
    private static Method sComputeVertScrollOffset;
    private static volatile float sRestDefaultCardTop = -1f;
    private static Method sScrimSetBgColorMethod;
    private static Method sScrimSetColorsMethod;
    private static Class<?> sScrimColorsCls;
    private static java.lang.reflect.Constructor<?> sScrimColorsCtor;
    private static Method sScrimColorsGetBg;
    private static Method sScrimColorsGetFg;

    private AppDrawerGlassHooks() {}

    public static boolean isEnabled() {
        return sPrefEnabled;
    }

    public static void updatePrefs(boolean enabled) {
        if (sPrefEnabled != enabled) {
            sPrefEnabled = enabled;
            sDrawerVisualGen++;
            invalidateAllSearchPillSources();
        }
    }

    public static void onVisualPrefsChanged() {
        sDrawerVisualGen++;
        invalidateAllSearchPillSources();
        try {
            sMainHandler.removeCallbacks(sRefreshLiveRunnable);
            sMainHandler.post(sRefreshLiveRunnable);
        } catch (Throwable ignored) {}
    }

    public static synchronized void initLauncher(ClassLoader cl) {
        if (sInstalled || cl == null) return;

        try {
            Class<?> launcherStateCls = findClassSafe("com.android.launcher3.LauncherState", cl);
            Class<?> allAppsStateCls = findClassSafe("com.android.launcher3.uioverrides.states.AllAppsState", cl);
            Class<?> depthCtrlCls = findClassSafe("com.android.quickstep.util.BaseDepthControllerImpl", cl);
            Class<?> launcherDepthCls = findClassSafe("com.android.launcher3.statehandlers.LauncherDepthController", cl);
            Class<?> statefulCls = findClassSafe("com.android.launcher3.statemanager.StatefulContainer", cl);
            Class<?> smCls = findClassSafe("com.android.launcher3.statemanager.StateManager", cl);
            Class<?> transCtrlCls = findClassSafe("com.android.launcher3.allapps.AllAppsTransitionController", cl);
            Class<?> scrimCls = findClassSafe("com.android.launcher3.views.ScrimView", cl);
            Class<?> appsContainerCls = findClassSafe("com.android.launcher3.allapps.ActivityAllAppsContainerView", cl);
            Class<?> launcherAppsContainerCls = findClassSafe("com.android.launcher3.allapps.LauncherAllAppsContainerView", cl);
            Class<?> ntAppsContainerCls = findClassSafe("com.nothing.launcher.allapps.search.NTLauncherAllAppsContainerView", cl);
            Class<?> ntAllAppsRvCls = findClassSafe("com.nothing.launcher.allapps.search.NTAllAppsRecyclerView", cl);
            Class<?> predRowCls = findClassSafe("com.android.launcher3.appprediction.PredictionRowView", cl);
            Class<?> smartFolderCardCls = findClassSafe("com.nothing.launcher.allapps.smart.SmartFolderIcon", cl);
            Class<?> smartEntranceCardCls = findClassSafe("com.nothing.launcher.hiddenapps.view.SmartEntranceIcon", cl);
            Class<?> smartFullSheetCls = findClassSafe("com.nothing.launcher.allapps.smart.SmartFullSheet", cl);
            Class<?> suggestItemCls = findClassSafe("com.nothing.launcher.search.ui.components.app.SuggestItemView", cl);
            Class<?> searchLayoutCls = findClassSafe("com.nothing.launcher.allapps.search.NTAppsSearchContainerLayout", cl);
            sSmartFolderCardCls = smartFolderCardCls;
            sSmartEntranceCardCls = smartEntranceCardCls;
            sSmartFullSheetCls = smartFullSheetCls;

            if (launcherStateCls != null) {
                sStateAllApps = getStaticFieldSafe(launcherStateCls, "ALL_APPS");
                sStateOverview = getStaticFieldSafe(launcherStateCls, "OVERVIEW");
            }
            if (statefulCls != null) {
                sGetStateManager = findMethodSafe(statefulCls, "getStateManager");
            }
            if (smCls != null) {
                sGetState = findMethodSafe(smCls, "getState");
                sGetTargetState = findMethodSafe(smCls, "getTargetState");
                sGetStableState = findMethodSafe(smCls, "getCurrentStableState");
            }
            if (scrimCls != null) {
                sScrimSetBgColorMethod = findMethodSafe(scrimCls, "setBackgroundColor", int.class);
                sScrimColorsCls = findClassSafe("com.android.launcher3.views.ScrimColors", cl);
                if (sScrimColorsCls != null) {
                    try {
                        sScrimColorsCtor = sScrimColorsCls.getConstructor(int.class, int.class);
                        sScrimColorsCtor.setAccessible(true);
                    } catch (Throwable ignored) {}
                    sScrimColorsGetBg = findMethodSafe(sScrimColorsCls, "getBackgroundColor");
                    sScrimColorsGetFg = findMethodSafe(sScrimColorsCls, "getForegroundColor");
                    sScrimSetColorsMethod = findMethodSafe(scrimCls, "setScrimColors", sScrimColorsCls);
                }
            }

            if (allAppsStateCls != null) {
                hookAllAppsState(allAppsStateCls);
            }
            if (depthCtrlCls != null) {
                hookDepthController(depthCtrlCls, launcherDepthCls);
            }
            if (transCtrlCls != null) {
                hookTransitionController(transCtrlCls);
            }
            if (appsContainerCls != null) {
                hookAppsContainer(appsContainerCls, launcherAppsContainerCls, ntAppsContainerCls);
            }
            if (ntAllAppsRvCls != null) {
                hookAllAppsRecyclerView(ntAllAppsRvCls);
            }
            if (predRowCls != null) {
                hookPredictionRowView(predRowCls);
            }
            if (smartFolderCardCls != null) {
                hookSmartFolderIcon(smartFolderCardCls);
            }
            if (smartEntranceCardCls != null) {
                hookSmartEntranceIcon(smartEntranceCardCls);
            }
            if (smartFullSheetCls != null) {
                hookSmartFullSheet(smartFullSheetCls);
            }
            if (suggestItemCls != null) {
                hookSuggestItemView(suggestItemCls);
            }
            if (searchLayoutCls != null) {
                hookSearchContainer(searchLayoutCls, cl);
            }
            hookComposeSearchBar(cl);

            sInstalled = true;
            Log.i(TAG, "App Drawer frosted glass hooks installed");
        } catch (Throwable t) {
            Log.e(TAG, "initLauncher failed: " + t.getMessage());
        }
    }

    private static boolean isPowerSaveActive(Context ctx) {
        long now = android.os.SystemClock.uptimeMillis();
        if (now - sLastPowerSaveCheckUptime < 1000L) {
            return sCachedPowerSaveMode;
        }
        sLastPowerSaveCheckUptime = now;
        try {
            if (ctx != null) {
                android.os.PowerManager pm = (android.os.PowerManager) ctx.getSystemService(Context.POWER_SERVICE);
                sCachedPowerSaveMode = (pm != null && pm.isPowerSaveMode());
            }
        } catch (Throwable ignored) {}
        return sCachedPowerSaveMode;
    }

    private static void hookAllAppsState(Class<?> allAppsStateCls) {
        // 1. Ensure ALL_APPS drives wallpaper/backdrop depth when enabled
        XposedBridge.hookAllMethods(allAppsStateCls, "getDepthUnchecked", new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                if (!sPrefEnabled) return;
                float orig = (param.getResult() instanceof Float) ? (Float) param.getResult() : 0f;
                float target = Math.max(orig, TARGET_ALL_APPS_DEPTH);
                sAllAppsTargetDepth = target;
                param.setResult(target);
            }
        });

        // 2. Allow smooth workspace blur during open/close transition when enabled (respect battery saver)
        XposedBridge.hookAllMethods(allAppsStateCls, "shouldBlurWorkspace", new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                if (!sPrefEnabled) return;
                if (GlassStyleConfig.sDrawerBlurDp > 0) {
                    View appsView = sAppsViewRef.get();
                    Context ctx = (appsView != null) ? appsView.getContext() : null;
                    if (isPowerSaveActive(ctx)) return;
                    param.setResult(true);
                }
            }
        });

        // 3. Replace opaque stock AllApps scrim with translucent frosted glass tint
        XposedBridge.hookAllMethods(allAppsStateCls, "getWorkspaceScrimColor", new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                Context ctx = (param.args != null && param.args.length > 0 && param.args[0] instanceof Context)
                        ? (Context) param.args[0]
                        : null;
                boolean isDark = isDarkMode(ctx);
                Object res = param.getResult();
                if (res instanceof Integer) {
                    int stock = (Integer) res;
                    if (isDark) {
                        sStockScrimColorDark = stock;
                        sStockDarkCaptured = true;
                    } else {
                        sStockScrimColorLight = stock;
                        sStockLightCaptured = true;
                    }
                    if (!sPrefEnabled) return;
                    param.setResult(computeDrawerScrimColor(ctx, isDark));
                } else if (res != null && sScrimColorsCls != null && sScrimColorsCls.isInstance(res)) {
                    try {
                        int origBg = (sScrimColorsGetBg != null) ? (Integer) sScrimColorsGetBg.invoke(res) : 0;
                        int origFg = (sScrimColorsGetFg != null) ? (Integer) sScrimColorsGetFg.invoke(res) : 0;
                        if (isDark) {
                            sStockScrimColorDark = origBg;
                            sStockScrimFgDark = origFg;
                            sStockDarkCaptured = true;
                        } else {
                            sStockScrimColorLight = origBg;
                            sStockScrimFgLight = origFg;
                            sStockLightCaptured = true;
                        }
                        if (!sPrefEnabled || sScrimColorsCtor == null) return;
                        int glassBg = computeDrawerScrimColor(ctx, isDark);
                        param.setResult(sScrimColorsCtor.newInstance(glassBg, origFg));
                    } catch (Throwable ignored) {}
                }
            }
        });
    }

    private static void hookDepthController(Class<?> depthCtrlCls, Class<?> launcherDepthCls) {
        sDepthContainerField = findFieldSafe(depthCtrlCls, "mContainer");
        sDepthMaxBlurField = findFieldSafe(depthCtrlCls, "mMaxBlurRadius");
        sDepthPauseBlursField = findFieldSafe(depthCtrlCls, "mPauseBlurs");
        sDepthCrossWindowField = findFieldSafe(depthCtrlCls, "mCrossWindowBlursEnabled");
        sDepthApplyMethod = findMethodSafe(depthCtrlCls, "applyDepthAndBlur");

        // Enable SurfaceFlinger blur in ALL_APPS when App Drawer glass is enabled
        XC_MethodHook shouldBlurHook = new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                if (!sPrefEnabled || GlassStyleConfig.sDrawerBlurDp <= 0) return;
                if (!isAllAppsBlurActive(param.thisObject)) return;
                try {
                    if (sDepthPauseBlursField != null && sDepthPauseBlursField.getBoolean(param.thisObject)) {
                        return;
                    }
                    if (sDepthCrossWindowField != null && !sDepthCrossWindowField.getBoolean(param.thisObject)) {
                        return;
                    }
                    param.setResult(true);
                } catch (Throwable ignored) {}
            }
        };
        XposedBridge.hookAllMethods(depthCtrlCls, "shouldBlur", shouldBlurHook);
        if (launcherDepthCls != null && launcherDepthCls != depthCtrlCls) {
            try {
                Method ldShouldBlur = launcherDepthCls.getDeclaredMethod("shouldBlur");
                XposedBridge.hookMethod(ldShouldBlur, shouldBlurHook);
            } catch (Throwable ignored) {}
        }

        // Map depth [0..sAllAppsTargetDepth] -> [0..1] smoothly for gesture-synced drawer blur
        Method mapDepthMethod = findMethodSafe(depthCtrlCls, "mapDepthToBlur", float.class);
        if (mapDepthMethod != null) {
            XposedBridge.hookMethod(mapDepthMethod, new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    if (!sPrefEnabled) return;
                    if (!isAllAppsBlurActive(param.thisObject)) return;
                    float depth = (Float) param.args[0];
                    float denom = Math.max(0.1f, sAllAppsTargetDepth);
                    float mapped = Math.max(0f, Math.min(1f, depth / denom));
                    param.setResult(mapped);
                }
            });
        }

        // Apply exact Glass Customizer blur radius (0..64 dp) during ALL_APPS without affecting Recents
        if (sDepthApplyMethod != null && sDepthMaxBlurField != null) {
            XposedBridge.hookMethod(sDepthApplyMethod, new XC_MethodHook() {
                private int savedMaxBlur = -1;
                private boolean overridden = false;

                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    sDepthControllerRef = new WeakReference<>(param.thisObject);
                    overridden = false;
                    try {
                        int curMax = sDepthMaxBlurField.getInt(param.thisObject);
                        if (sOrigMaxBlurRadius < 0 && curMax > 0) {
                            sOrigMaxBlurRadius = curMax;
                        }
                        if (!sPrefEnabled || !isAllAppsBlurActive(param.thisObject)) return;

                        Context ctx = getControllerContext(param.thisObject);
                        float density = (ctx != null && ctx.getResources() != null)
                                ? ctx.getResources().getDisplayMetrics().density
                                : 3.0f;
                        int desiredPx = Math.max(0, Math.round(GlassStyleConfig.sDrawerBlurDp * density));
                        savedMaxBlur = (sOrigMaxBlurRadius > 0) ? sOrigMaxBlurRadius : curMax;
                        sDepthMaxBlurField.setInt(param.thisObject, desiredPx);
                        overridden = true;
                    } catch (Throwable ignored) {}
                }

                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    if (overridden && savedMaxBlur >= 0) {
                        try {
                            sDepthMaxBlurField.setInt(param.thisObject, savedMaxBlur);
                        } catch (Throwable ignored) {}
                        overridden = false;
                    }
                }
            });
        }
    }

    private static void hookTransitionController(Class<?> transCtrlCls) {
        final Field scrimF = findFieldSafe(transCtrlCls, "mScrimView");
        final Field appsF = findFieldSafe(transCtrlCls, "mAppsView");
        final Field launcherF = findFieldSafe(transCtrlCls, "mLauncher");

        XposedBridge.hookAllMethods(transCtrlCls, "setupViews", new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                try {
                    if (scrimF != null) {
                        Object sv = scrimF.get(param.thisObject);
                        if (sv instanceof View) sScrimViewRef = new WeakReference<>((View) sv);
                    }
                    if (appsF != null) {
                        Object av = appsF.get(param.thisObject);
                        if (av instanceof View) sAppsViewRef = new WeakReference<>((View) av);
                    }
                    if (launcherF != null) {
                        Object l = launcherF.get(param.thisObject);
                        if (l != null) sLauncherRef = new WeakReference<>(l);
                    }
                } catch (Throwable ignored) {}
            }
        });

        // Dynamically update App Drawer icon & panel FrostedBackdropDrawable during swipe open/close
        XposedBridge.hookAllMethods(transCtrlCls, "setProgress", new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                if (!sPrefEnabled) return;
                float prevProg = sLastDrawerProgress;
                float prog = prevProg;
                if (param.args != null && param.args.length > 0 && param.args[0] instanceof Float) {
                    prog = (Float) param.args[0];
                    sLastDrawerProgress = prog;
                    if (prog <= 0.005f || prog >= 0.995f || prog > prevProg + 0.001f) {
                        sDrawerOpening = false;
                    } else if (prog < prevProg - 0.0005f) {
                        sDrawerOpening = true;
                    }
                }
                View appsView = sAppsViewRef.get();
                if (!(appsView instanceof ViewGroup) || appsView.getVisibility() != View.VISIBLE
                        || appsView.getAlpha() < 0.05f) {
                    sLastSettledOpen = false;
                    return;
                }
                boolean settledOpen = (prog <= 0.005f);
                if (settledOpen) {
                    if (sLastSettledOpen) return;
                    sLastSettledOpen = true;
                    sLastProgressInvalidateUptime = android.os.SystemClock.uptimeMillis();
                    invalidateAllSearchPillSources();
                    IconsBlurHook.invalidateDrawerIconsDrawOnly((ViewGroup) appsView);
                    invalidateShownViews(sRecyclerViews);
                    invalidateShownViews(sPredictionRows);
                    invalidateShownViews(sSmartFolderCards);
                    invalidateShownViews(sSmartEntranceCards);
                    invalidateShownViews(sSearchLayouts);
                    invalidateShownViews(sSearchComposeViews);
                    invalidateSearchBarCoordinatorOnly();
                    invalidateShownViews(sSearchListComposeViews);
                    invalidateShownViews(sSuggestItemViews);
                    return;
                }
                sLastSettledOpen = false;
                // Closing gesture (Home swipe up from nav bar) or fading out: let HWUI animate
                // existing layers at 120Hz with zero DisplayList rebuilds on the UI thread.
                if (prog >= 0.995f || prog > prevProg + 0.001f || appsView.getAlpha() < 0.85f) {
                    return;
                }
                long now = android.os.SystemClock.uptimeMillis();
                if ((now - sLastProgressInvalidateUptime) < 16L) {
                    return;
                }
                sLastProgressInvalidateUptime = now;
                IconsBlurHook.invalidateDrawerIconsDrawOnly((ViewGroup) appsView);
                invalidateShownViews(sPredictionRows);
                invalidateShownViews(sSmartFolderCards);
                invalidateShownViews(sSmartEntranceCards);
                invalidateSearchBarCoordinatorOnly();
            }
        });
    }

    private static void scheduleColdPrewarm() {
        if (sColdPrewarmScheduled || !sPrefEnabled) return;
        sColdPrewarmScheduled = true;
        // Start background LiveIconGenerator cache warm-up early (off UI thread, zero jank)
        sMainHandler.postDelayed(new Runnable() {
            @Override
            public void run() {
                if (!sPrefEnabled) return;
                View appsView = sAppsViewRef.get();
                if (appsView != null && appsView.getContext() != null) {
                    IconsBlurHook.prewarmLiveIconsAsync(appsView.getContext());
                }
            }
        }, 600L);
        sMainHandler.postDelayed(new Runnable() {
            @Override
            public void run() {
                if (!sPrefEnabled) return;
                View appsView = sAppsViewRef.get();
                if (!(appsView instanceof ViewGroup) || !appsView.isAttachedToWindow()) return;
                try {
                    Context ctx = appsView.getContext();
                    if (ctx == null) return;
                    if (Build.VERSION.SDK_INT >= 31 && ctx.getResources() != null) {
                        float density = ctx.getResources().getDisplayMetrics().density;
                        float ds = GlassStyleConfig.selectBlurDownscale(GlassStyleConfig.sDrawerBlurDp);
                        float blurPx = Math.max(0f, GlassStyleConfig.sDrawerBlurDp * density * ds);
                        if (blurPx >= 0.5f) {
                            GlassStyleConfig.createBackdropBlurEffect(blurPx);
                        }
                    }
                    IconsBlurHook.prewarmDrawerBackdrops((ViewGroup) appsView);
                    prewarmCardDrawables(sPredictionRows, ctx, false);
                    prewarmCardDrawables(sSmartFolderCards, ctx, false);
                    prewarmCardDrawables(sSmartEntranceCards, ctx, false);
                    prewarmCardDrawables(sSearchComposeViews, ctx, true);
                } catch (Throwable ignored) {}
            }
        }, 1500L);
    }

    private static void prewarmCardDrawables(Set<View> views, Context ctx, boolean noBorder) {
        List<View> snapshot;
        synchronized (views) {
            if (views.isEmpty()) return;
            snapshot = new ArrayList<>(views);
        }
        int limit = Math.min(snapshot.size(), 16);
        for (int i = 0; i < limit; i++) {
            View v = snapshot.get(i);
            if (v == null || sSingleCardDrawables.containsKey(v)) continue;
            Drawable d = IconsBlurHook.createDrawerFrostedDrawable(ctx, v.getClass().getClassLoader());
            if (d != null) {
                if (noBorder) {
                    XposedInit.registerNoBorderFrostedDrawable(d);
                }
                sSingleCardDrawables.put(v, d);
            }
        }
    }

    private static void invalidateShownViews(Set<View> views) {
        synchronized (views) {
            if (views.isEmpty()) return;
            for (View v : views) {
                if (v != null && v.isAttachedToWindow() && v.isShown()) v.invalidate();
            }
        }
    }

    private static void hookAppsContainer(Class<?> appsContainerCls, Class<?> launcherAppsContainerCls, Class<?> ntAppsContainerCls) {
        sHeaderPaintField = findFieldSafe(appsContainerCls, "mHeaderPaint");
        sNavBarScrimPaintField = findFieldSafe(appsContainerCls, "mNavBarScrimPaint");
        sBottomSheetBgField = findFieldSafe(appsContainerCls, "mBottomSheetBackground");
        sBottomSheetColorFallbackField = findFieldSafe(appsContainerCls, "mBottomSheetBackgroundColorBlurFallback");
        sBottomSheetColorOverBlurField = findFieldSafe(appsContainerCls, "mBottomSheetBackgroundColorOverBlur");
        sIsDefaultDrawerField = findFieldSafe(appsContainerCls, "mIsDefaultDrawer");
        sIsSearchingField = findFieldSafe(appsContainerCls, "mIsSearching");
        if (ntAppsContainerCls != null) {
            sNtForegroundPaintField = findFieldSafe(ntAppsContainerCls, "foregroundPaint");
            sNtDrawBgMaskField = findFieldSafe(ntAppsContainerCls, "drawBgMask");
        }

        XC_MethodHook scrimPaintHook = new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                if (param.thisObject instanceof View) {
                    View container = (View) param.thisObject;
                    sAppsViewRef = new WeakReference<>(container);
                    applyContainerGlass(container);
                    scheduleColdPrewarm();
                }
            }
        };
        XposedBridge.hookAllMethods(appsContainerCls, "applyHeaderProtection", scrimPaintHook);
        XposedBridge.hookAllMethods(appsContainerCls, "onFinishInflate", scrimPaintHook);
        XposedBridge.hookAllMethods(appsContainerCls, "animateToSearchState", new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                if (!sPrefEnabled) return;
                invalidateSearchBarLayer();
            }
        });
        XposedBridge.hookAllMethods(appsContainerCls, "dispatchDraw", new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) {
                if (!sPrefEnabled || isRecordingSearchBlur() || sComposeSearchBarDetected) return;
                if (!(param.thisObject instanceof View)) return;
                updateSearchPillBeforeDraw((View) param.thisObject);
            }
        });
        XposedBridge.hookAllMethods(appsContainerCls, "drawOnScrimWithScaleAndBottomOffset", new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) {
                if (param.thisObject instanceof View) {
                    applyContainerGlass((View) param.thisObject);
                }
            }
        });
        if (ntAppsContainerCls != null) {
            XposedBridge.hookAllMethods(ntAppsContainerCls, "onFinishInflate", scrimPaintHook);
            XposedBridge.hookAllMethods(ntAppsContainerCls, "onSkinChanged", scrimPaintHook);
            XposedBridge.hookAllMethods(ntAppsContainerCls, "onBauhausThemeChanged", scrimPaintHook);
            XposedBridge.hookAllMethods(ntAppsContainerCls, "drawOnScrimWithScale", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    if (param.thisObject instanceof View) {
                        applyContainerGlass((View) param.thisObject);
                    }
                }
            });
            XposedBridge.hookAllMethods(ntAppsContainerCls, "isNavBarScrimAvailable", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    if (!sPrefEnabled) return;
                    param.setResult(false);
                }
            });
        }
        XC_MethodHook zeroNavScrimHook = new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                if (!sPrefEnabled) return;
                param.setResult(0);
            }
        };
        XposedBridge.hookAllMethods(appsContainerCls, "computeNavBarScrimHeight", zeroNavScrimHook);
        if (launcherAppsContainerCls != null) {
            XposedBridge.hookAllMethods(launcherAppsContainerCls, "computeNavBarScrimHeight", zeroNavScrimHook);
        }
    }

    private static void hookAllAppsRecyclerView(final Class<?> ntAllAppsRvCls) {
        sNtRvBgPaintField = findFieldSafe(ntAllAppsRvCls, "backgroundPaint");
        sNtRvBgRadiusField = findFieldSafe(ntAllAppsRvCls, "backgroundRadius");
        sNtRvPanelSizesField = findFieldSafe(ntAllAppsRvCls, "panelBackgroundSizes");
        if (sNtRvBgPaintField == null) return;

        XposedBridge.hookAllMethods(ntAllAppsRvCls, "dispatchDraw", new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) {
                if (!(param.thisObject instanceof View)) return;
                View rv = (View) param.thisObject;
                if (!isRecordingSearchBlur()) {
                    Object appliedGen = rv.getTag(TAG_APPLIED_GEN);
                    if (sActiveDrawerRvRef.get() != rv) {
                        sActiveDrawerRvRef = new WeakReference<View>(rv);
                    }
                    if (!(appliedGen instanceof Integer) || (Integer) appliedGen != sDrawerVisualGen) {
                        sRecyclerViews.add(rv);
                        applyRecyclerViewPanelGlass(rv);
                        rv.setTag(TAG_APPLIED_GEN, sDrawerVisualGen);
                    }
                    if (!isInsideSmartFullSheet(rv) && rv.isShown() && rv.getAlpha() > 0.05f) {
                        sLastDrawerRvDrawUptime = android.os.SystemClock.uptimeMillis();
                        if (sWasInSearchMode) {
                            sWasInSearchMode = false;
                            sLastSearchListCardCount = 0;
                            invalidateSearchBarLayer();
                        }
                    }
                }
                if (sPrefEnabled && param.args != null && param.args.length > 0 && param.args[0] instanceof Canvas) {
                    drawFolderStylePanels(rv, (Canvas) param.args[0]);
                    if (!isRecordingSearchBlur() && !sComposeSearchBarDetected) {
                        updateSearchPillBeforeDraw(rv);
                    }
                }
            }
        });

        // Keep per-icon & per-panel FrostedBackdropDrawable wallpaper offsets anchored at 120 FPS during scroll
        try {
            Class<?> rvSuper = ntAllAppsRvCls.getSuperclass();
            while (rvSuper != null && !rvSuper.getName().endsWith("RecyclerView")) {
                rvSuper = rvSuper.getSuperclass();
            }
            if (rvSuper != null) {
                sComputeVertScrollOffset = findMethodSafe(rvSuper, "computeVerticalScrollOffset");
                XposedBridge.hookAllMethods(rvSuper, "onScrolled", new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        if (!sPrefEnabled || !(param.thisObject instanceof ViewGroup)) return;
                        ViewGroup vg = (ViewGroup) param.thisObject;
                        int dy = (param.args != null && param.args.length >= 2 && param.args[1] instanceof Integer)
                                ? (Integer) param.args[1] : 0;
                        if (!ntAllAppsRvCls.isInstance(vg)) {
                            // Non-primary RecyclerView (e.g. search results list): invalidate search pill when scrolling
                            if (dy != 0 && findVisibleSearchListHost() != null) {
                                long nowS = android.os.SystemClock.uptimeMillis();
                                if (nowS - sLastScrollInvalidateUptime >= 16L) {
                                    sLastScrollInvalidateUptime = nowS;
                                    invalidateAllSearchPillSources();
                                    invalidateSearchBarCoordinatorOnly();
                                }
                            }
                            return;
                        }
                        if (sActiveDrawerRvRef.get() != vg) {
                            sActiveDrawerRvRef = new WeakReference<View>(vg);
                        }
                        if (dy != 0) {
                            // Accumulate the exact consumed dy: computeVerticalScrollOffset() is an
                            // item-count estimate that jumps by whole item heights when children
                            // are recycled, which made the pill's sliding RenderNode sampling shift
                            // ("blur swimming" relative to the icons behind it) during drawer scroll.
                            addRvAccumScrollY(vg, dy);
                            // Keep the floating search pill's GPU RenderNode sliding at 120Hz with zero re-record
                            // while within the sliding-window margin (re-records automatically when margin exhausted).
                            invalidateSearchBarCoordinatorOnly();
                        }
                        long now = android.os.SystemClock.uptimeMillis();
                        if (now - sLastScrollInvalidateUptime < 16L) return;
                        sLastScrollInvalidateUptime = now;
                        IconsBlurHook.invalidateDrawerIconsDrawOnly(vg);
                        vg.invalidate();
                        synchronized (sSmartFolderCards) {
                            for (View sc : sSmartFolderCards) {
                                if (sc != null && sc.isAttachedToWindow() && sc.isShown()) sc.invalidate();
                            }
                        }
                        synchronized (sSmartEntranceCards) {
                            for (View se : sSmartEntranceCards) {
                                if (se != null && se.isAttachedToWindow() && se.isShown()) se.invalidate();
                            }
                        }
                        synchronized (sPredictionRows) {
                            for (View pr : sPredictionRows) {
                                if (pr != null && pr.isAttachedToWindow() && pr.isShown()) pr.invalidate();
                            }
                        }
                    }
                });
                XposedBridge.hookAllMethods(rvSuper, "onScrollStateChanged", new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        if (!sPrefEnabled || !(param.thisObject instanceof ViewGroup)) return;
                        if (!ntAllAppsRvCls.isInstance(param.thisObject)) return;
                        if (param.args == null || param.args.length == 0 || !(param.args[0] instanceof Integer)) return;
                        if ((Integer) param.args[0] == 0) { // SCROLL_STATE_IDLE
                            ViewGroup vg = (ViewGroup) param.thisObject;
                            IconsBlurHook.invalidateDrawerIconsDrawOnly(vg);
                            vg.invalidate();
                            invalidateAllSearchPillSources();
                            invalidateSearchBarCoordinatorOnly();
                        }
                    }
                });
            }
        } catch (Throwable ignored) {}
    }

    private static void applyRecyclerViewPanelGlass(View rv) {
        if (rv == null || sNtRvBgPaintField == null) return;
        try {
            Object paintObj = sNtRvBgPaintField.get(rv);
            if (paintObj instanceof Paint && !(paintObj instanceof SilentPaint)) {
                rv.setTag(TAG_ORIG_RV_PAINT, paintObj);
            }

            if (!sPrefEnabled) {
                Object origPaint = rv.getTag(TAG_ORIG_RV_PAINT);
                if (origPaint instanceof Paint && paintObj instanceof SilentPaint) {
                    sNtRvBgPaintField.set(rv, origPaint);
                }
                Object origBg = rv.getTag(TAG_ORIG_VIEW_BG);
                if (origBg instanceof Drawable && rv.getBackground() == null) {
                    rv.setBackground((Drawable) origBg);
                }
                restoreUnclip(rv);
                return;
            }

            // Swap backgroundPaint with SilentPaint so stock dispatchDraw cannot overwrite our FrostedBackdropDrawable
            if (!(paintObj instanceof SilentPaint)) {
                sNtRvBgPaintField.set(rv, sSilentPaint);
            }

            Drawable rvBg = rv.getBackground();
            if (rvBg != null) {
                if (rv.getTag(TAG_ORIG_VIEW_BG) == null) {
                    rv.setTag(TAG_ORIG_VIEW_BG, rvBg);
                }
                rv.setBackground(null);
            }

            // Let app list & frosted cards flow cleanly behind the floating bottom search pill
            unclipForFloatingSearch(rv);
        } catch (Throwable ignored) {}
    }

    private static final Map<Object, WeakReference<View>> sLayoutManagerToRv =
            Collections.synchronizedMap(new WeakHashMap<Object, WeakReference<View>>());
    private static final Set<Class<?>> sHookedLayoutManagerClasses =
            Collections.synchronizedSet(Collections.newSetFromMap(new WeakHashMap<Class<?>, Boolean>()));
    private static Method sGetLayoutManagerMethod;
    private static boolean sGetLayoutManagerChecked;

    private static void ensureLayoutManagerExtraSpaceHook(View rv) {
        if (rv == null) return;
        try {
            if (!sGetLayoutManagerChecked) {
                sGetLayoutManagerChecked = true;
                sGetLayoutManagerMethod = findMethodSafe(rv.getClass(), "getLayoutManager");
            }
            if (sGetLayoutManagerMethod == null) return;
            Object lm = sGetLayoutManagerMethod.invoke(rv);
            if (lm == null) return;
            sLayoutManagerToRv.put(lm, new WeakReference<>(rv));

            Class<?> lmCls = lm.getClass();
            if (sHookedLayoutManagerClasses.contains(lmCls)) return;

            Method calcExtra = null;
            Method getExtra = null;
            Class<?> cur = lmCls;
            while (cur != null && cur != Object.class) {
                for (Method m : cur.getDeclaredMethods()) {
                    String mn = m.getName();
                    Class<?>[] pts = m.getParameterTypes();
                    if (calcExtra == null && "calculateExtraLayoutSpace".equals(mn)
                            && pts.length == 2 && pts[1] == int[].class) {
                        calcExtra = m;
                    } else if (getExtra == null && "getExtraLayoutSpace".equals(mn)
                            && pts.length == 1 && m.getReturnType() == int.class) {
                        getExtra = m;
                    }
                }
                if (calcExtra != null) break;
                cur = cur.getSuperclass();
            }

            if (calcExtra != null) {
                Class<?> declCls = calcExtra.getDeclaringClass();
                if (sHookedLayoutManagerClasses.add(declCls)) {
                    XposedBridge.hookMethod(calcExtra, new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            if (!sPrefEnabled || param.args == null || param.args.length < 2
                                    || !(param.args[1] instanceof int[])) {
                                return;
                            }
                            WeakReference<View> rvRef = sLayoutManagerToRv.get(param.thisObject);
                            View targetRv = (rvRef != null) ? rvRef.get() : null;
                            if (targetRv == null) return;
                            int padB = targetRv.getPaddingBottom();
                            if (padB > 0) {
                                int[] space = (int[]) param.args[1];
                                int minExtra = padB + 16;
                                if (space.length >= 2 && space[1] < minExtra) {
                                    space[1] = minExtra;
                                }
                            }
                        }
                    });
                    Log.i(TAG, "Hooked " + declCls.getSimpleName() + ".calculateExtraLayoutSpace for bottom unclip");
                }
                sHookedLayoutManagerClasses.add(lmCls);
            } else if (getExtra != null) {
                Class<?> declCls = getExtra.getDeclaringClass();
                if (sHookedLayoutManagerClasses.add(declCls)) {
                    XposedBridge.hookMethod(getExtra, new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            if (!sPrefEnabled || !(param.getResult() instanceof Integer)) return;
                            WeakReference<View> rvRef = sLayoutManagerToRv.get(param.thisObject);
                            View targetRv = (rvRef != null) ? rvRef.get() : null;
                            if (targetRv == null) return;
                            int padB = targetRv.getPaddingBottom();
                            if (padB > 0) {
                                int curExtra = (Integer) param.getResult();
                                int minExtra = padB + 16;
                                if (curExtra < minExtra) {
                                    param.setResult(minExtra);
                                }
                            }
                        }
                    });
                    Log.i(TAG, "Hooked " + declCls.getSimpleName() + ".getExtraLayoutSpace for bottom unclip");
                }
                sHookedLayoutManagerClasses.add(lmCls);
            }
        } catch (Throwable ignored) {}
    }

    private static void unclipForFloatingSearch(View rv) {
        if (!(rv instanceof ViewGroup)) return;
        final ViewGroup vg = (ViewGroup) rv;
        if (vg.getTag(TAG_ORIG_CLIP_PADDING) == null) {
            vg.setTag(TAG_ORIG_CLIP_PADDING, vg.getClipToPadding());
        }
        // Only unclip padding (keeps top edge cleanly clipped below the status bar)
        vg.setClipToPadding(false);
        ensureLayoutManagerExtraSpaceHook(vg);

        // Move bottomMargin into paddingBottom so apps_list_view extends to the very bottom of the screen
        // behind the floating search pill (eliminating the horizontal seam under the pill) while keeping scroll room.
        // Post outside draw pass to avoid triggering a nested layout pass during dispatchDraw.
        ViewGroup.LayoutParams lp = vg.getLayoutParams();
        if (lp instanceof ViewGroup.MarginLayoutParams) {
            final ViewGroup.MarginLayoutParams mlp = (ViewGroup.MarginLayoutParams) lp;
            if (mlp.bottomMargin > 0) {
                if (vg.getTag(TAG_ORIG_RV_BOTTOM_MARGIN) == null) {
                    vg.setTag(TAG_ORIG_RV_BOTTOM_MARGIN, mlp.bottomMargin);
                    vg.setTag(TAG_ORIG_RV_PAD_BOTTOM, vg.getPaddingBottom());
                }
                final int origMargin = (Integer) vg.getTag(TAG_ORIG_RV_BOTTOM_MARGIN);
                final int origPadB = (Integer) vg.getTag(TAG_ORIG_RV_PAD_BOTTOM);
                vg.post(new Runnable() {
                    @Override
                    public void run() {
                        if (!sPrefEnabled) return;
                        ensureLayoutManagerExtraSpaceHook(vg);
                        ViewGroup.LayoutParams curLp = vg.getLayoutParams();
                        if (curLp instanceof ViewGroup.MarginLayoutParams) {
                            ViewGroup.MarginLayoutParams m = (ViewGroup.MarginLayoutParams) curLp;
                            if (m.bottomMargin != 0) {
                                m.bottomMargin = 0;
                                vg.setLayoutParams(m);
                                vg.setPadding(vg.getPaddingLeft(), vg.getPaddingTop(), vg.getPaddingRight(), origPadB + origMargin);
                            }
                        }
                    }
                });
            }
        }
    }

    private static void restoreUnclip(View rv) {
        if (!(rv instanceof ViewGroup)) return;
        ViewGroup vg = (ViewGroup) rv;
        Object cp = vg.getTag(TAG_ORIG_CLIP_PADDING);
        if (cp instanceof Boolean) vg.setClipToPadding((Boolean) cp);
        Object cc = vg.getTag(TAG_ORIG_CLIP_CHILDREN);
        if (cc instanceof Boolean) vg.setClipChildren((Boolean) cc);

        Object origMarginObj = vg.getTag(TAG_ORIG_RV_BOTTOM_MARGIN);
        Object origPadObj = vg.getTag(TAG_ORIG_RV_PAD_BOTTOM);
        if (origMarginObj instanceof Integer && origPadObj instanceof Integer) {
            ViewGroup.LayoutParams lp = vg.getLayoutParams();
            if (lp instanceof ViewGroup.MarginLayoutParams) {
                ViewGroup.MarginLayoutParams mlp = (ViewGroup.MarginLayoutParams) lp;
                if (mlp.bottomMargin != (Integer) origMarginObj) {
                    mlp.bottomMargin = (Integer) origMarginObj;
                    vg.setLayoutParams(mlp);
                    vg.setPadding(vg.getPaddingLeft(), vg.getPaddingTop(), vg.getPaddingRight(), (Integer) origPadObj);
                }
            }
        }

        if (vg.getParent() instanceof ViewGroup) {
            ViewGroup parent = (ViewGroup) vg.getParent();
            Object pcp = parent.getTag(TAG_ORIG_CLIP_PADDING);
            if (pcp instanceof Boolean) parent.setClipToPadding((Boolean) pcp);
            Object pcc = parent.getTag(TAG_ORIG_CLIP_CHILDREN);
            if (pcc instanceof Boolean) parent.setClipChildren((Boolean) pcc);
        }
    }

    private static boolean isDefaultListMode(View rv) {
        // 0. Never draw a card frame inside an opened SmartFullSheet (full-screen frameless blur)
        if (sSmartFullSheetCls != null) {
            android.view.ViewParent p = rv.getParent();
            while (p != null) {
                if (sSmartFullSheetCls.isInstance(p)) return false;
                p = p.getParent();
            }
        }
        // 1. If RecyclerView currently holds SmartFolderIcon or SmartEntranceIcon children, it's Smart Drawer
        if (rv instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) rv;
            int count = vg.getChildCount();
            for (int i = 0; i < count; i++) {
                View c = vg.getChildAt(i);
                if (c == null) continue;
                if ((sSmartFolderCardCls != null && sSmartFolderCardCls.isInstance(c))
                        || (sSmartEntranceCardCls != null && sSmartEntranceCardCls.isInstance(c))) {
                    return false;
                }
            }
        }
        // 2. Check ActivityAllAppsContainerView.mIsDefaultDrawer if available
        View appsView = sAppsViewRef.get();
        if (appsView != null && sIsDefaultDrawerField != null) {
            try {
                return sIsDefaultDrawerField.getBoolean(appsView);
            } catch (Throwable ignored) {}
        }
        return true;
    }

    private static void drawFolderStylePanels(View rv, Canvas canvas) {
        if (rv == null || canvas == null) return;
        Context ctx = rv.getContext();
        if (ctx == null || rv.getWidth() <= 0 || rv.getHeight() <= 0) return;

        try {
            List<?> panels = null;
            if (sNtRvPanelSizesField != null) {
                Object obj = sNtRvPanelSizesField.get(rv);
                if (obj instanceof List) panels = (List<?>) obj;
            }

            float density = (ctx.getResources() != null) ? ctx.getResources().getDisplayMetrics().density : 3.0f;
            float radius = 24f * density;
            if (sNtRvBgRadiusField != null) {
                int rPx = sNtRvBgRadiusField.getInt(rv);
                if (rPx > 0) radius = rPx;
            }

            int uiMode = (ctx.getResources() != null)
                    ? (ctx.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)
                    : Configuration.UI_MODE_NIGHT_YES;
            Integer prevUi = sCardLastUiMode.get(rv);
            boolean themeChanged = (prevUi != null && prevUi != uiMode);
            if (prevUi == null || themeChanged) {
                sCardLastUiMode.put(rv, uiMode);
            }

            rv.getLocationOnScreen(sCardScreenLoc);
            int rvX = sCardScreenLoc[0];
            int rvY = sCardScreenLoc[1];
            int rvW = rv.getWidth();
            int rvH = rv.getHeight();
            int padL = rv.getPaddingLeft();
            int padR = rv.getPaddingRight();

            List<Drawable> pool = sRvPanelDrawables.get(rv);
            if (pool == null) {
                pool = new ArrayList<>();
                sRvPanelDrawables.put(rv, pool);
            }

            int drawnCount = 0;
            if (panels != null && !panels.isEmpty()) {
                RectF tmpPanelRect = sTmpPanelRectTl.get();
                for (int i = 0; i < panels.size(); i++) {
                    Object item = panels.get(i);
                    if (!extractPanelRect(item, padL, rvW - padR, tmpPanelRect)) {
                        continue;
                    }
                    if (tmpPanelRect.bottom <= 0 || tmpPanelRect.top >= rvH) continue;
                    float w = tmpPanelRect.width();
                    float h = tmpPanelRect.height();
                    if (w < 8f || h < 8f) continue;

                    drawSingleFrostedPanel(rv, ctx, canvas, pool, drawnCount,
                            tmpPanelRect.left, tmpPanelRect.top, w, h,
                            rvX + tmpPanelRect.left, rvY + tmpPanelRect.top,
                            radius, themeChanged);
                    drawnCount++;
                }
            }

            // In default all-apps list mode (not Smart Drawer), draw the big frosted card behind the app grid
            if (drawnCount == 0 && isDefaultListMode(rv) && rv instanceof ViewGroup) {
                ViewGroup vg = (ViewGroup) rv;
                int childCount = vg.getChildCount();
                if (childCount > 0) {
                    int minTop = Integer.MAX_VALUE;
                    int maxBottom = Integer.MIN_VALUE;
                    for (int i = 0; i < childCount; i++) {
                        View c = vg.getChildAt(i);
                        if (c == null || c.getVisibility() != View.VISIBLE) continue;
                        if (c.getHeight() <= 0) continue;
                        String cn = c.getClass().getName();
                        if (cn.contains("FloatingHeader") || cn.contains("PredictionRow")) continue;
                        if (c.getTop() < minTop) minTop = c.getTop();
                        if (c.getBottom() > maxBottom) maxBottom = c.getBottom();
                    }
                    if (minTop != Integer.MAX_VALUE && maxBottom > minTop) {
                        float padTopExtra = 10f * density;
                        float padBotExtra = 14f * density;
                        int scrollY = 0;
                        if (sComputeVertScrollOffset != null) {
                            try {
                                Object sy = sComputeVertScrollOffset.invoke(rv);
                                if (sy instanceof Integer) scrollY = (Integer) sy;
                            } catch (Throwable ignored) {}
                        }

                        // Anchor resting cardTop when at scrollY == 0, then translate smoothly upward matching scrollY
                        // so the rounded top border scrolls cleanly off-screen instead of cutting across icons.
                        float cardTop;
                        if (scrollY <= 0) {
                            cardTop = Math.max(0f, minTop - padTopExtra);
                            sRestDefaultCardTop = cardTop;
                        } else {
                            float restTop = (sRestDefaultCardTop >= 0f) ? sRestDefaultCardTop : Math.max(0f, minTop - padTopExtra);
                            cardTop = Math.max(-radius - 16f, restTop - scrollY);
                        }

                        float cardBot = Math.max(maxBottom + padBotExtra, rvH);
                        if (maxBottom + padBotExtra < rvH) {
                            cardBot = maxBottom + padBotExtra;
                        }

                        // Match cardLeft & cardRight pixel-for-pixel to the top PredictionRowView card
                        float cardLeft = 10f * density;
                        float cardRight = rvW - 10f * density;
                        synchronized (sPredictionRows) {
                            for (View pr : sPredictionRows) {
                                if (pr != null && pr.isAttachedToWindow() && pr.getWidth() > 32) {
                                    pr.getLocationOnScreen(sTmpPrLoc);
                                    float pl = sTmpPrLoc[0] - rvX;
                                    float prRight = pl + pr.getWidth();
                                    if (pl >= -4f && prRight <= rvW + 4f && prRight > pl + 32f) {
                                        cardLeft = pl;
                                        cardRight = prRight;
                                        break;
                                    }
                                }
                            }
                        }

                        if (cardRight > cardLeft + 16f && cardBot > cardTop + 16f) {
                            drawSingleFrostedPanel(rv, ctx, canvas, pool, 0,
                                    cardLeft, cardTop, cardRight - cardLeft, cardBot - cardTop,
                                    rvX + cardLeft, rvY + cardTop,
                                    radius, themeChanged);
                        }
                    }
                }
            }
        } catch (Throwable ignored) {}
    }

    // Top 4-icon pinned/predicted card (PredictionRowView)
    private static void hookPredictionRowView(Class<?> predRowCls) {
        sPredBgPaintField = findFieldSafe(predRowCls, "mDefaultDrawerBGPaint");
        sPredBgRadiusField = findFieldSafe(predRowCls, "mDefaultBGRadius");

        XposedBridge.hookAllMethods(predRowCls, "dispatchDraw", new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) {
                if (!(param.thisObject instanceof View)) return;
                View v = (View) param.thisObject;
                if (!Boolean.TRUE.equals(v.getTag(TAG_TRACKED_CARD))) {
                    v.setTag(TAG_TRACKED_CARD, Boolean.TRUE);
                    synchronized (sPredictionRows) {
                        sPredictionRows.add(v);
                    }
                }
                applyPredictionRowGlass(v);
                if (sPrefEnabled && param.args != null && param.args.length > 0 && param.args[0] instanceof Canvas) {
                    float density = (v.getContext() != null && v.getContext().getResources() != null)
                            ? v.getContext().getResources().getDisplayMetrics().density : 3.0f;
                    float radius = 24f * density;
                    if (sPredBgRadiusField != null) {
                        try {
                            int rPx = sPredBgRadiusField.getInt(v);
                            if (rPx > 0) radius = rPx;
                        } catch (Throwable ignored) {}
                    }
                    drawSingleViewFrostedCard(v, (Canvas) param.args[0], radius);
                }
            }
        });
    }

    private static void applyPredictionRowGlass(View v) {
        if (v == null) return;
        try {
            if (sPredBgPaintField != null) {
                Object paintObj = sPredBgPaintField.get(v);
                if (paintObj instanceof Paint && !(paintObj instanceof SilentPaint)) {
                    v.setTag(TAG_ORIG_PRED_PAINT, paintObj);
                }
                if (sPrefEnabled) {
                    if (!(paintObj instanceof SilentPaint)) {
                        sPredBgPaintField.set(v, sSilentPaint);
                    }
                } else {
                    Object orig = v.getTag(TAG_ORIG_PRED_PAINT);
                    if (orig instanceof Paint && paintObj instanceof SilentPaint) {
                        sPredBgPaintField.set(v, orig);
                    }
                }
            }
            if (sPrefEnabled) {
                Drawable bg = v.getBackground();
                if (bg != null) {
                    if (v.getTag(TAG_ORIG_VIEW_BG) == null) v.setTag(TAG_ORIG_VIEW_BG, bg);
                    v.setBackground(null);
                }
            } else {
                Object origBg = v.getTag(TAG_ORIG_VIEW_BG);
                if (origBg instanceof Drawable && v.getBackground() == null) {
                    v.setBackground((Drawable) origBg);
                }
            }
        } catch (Throwable ignored) {}
    }

    // Smart Drawer category cards (SmartFolderIcon: "Соцсети", "Развлечения", ...)
    private static void hookSmartFolderIcon(Class<?> smartFolderCardCls) {
        XposedBridge.hookAllMethods(smartFolderCardCls, "dispatchDraw", new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) {
                if (!(param.thisObject instanceof View)) return;
                View v = (View) param.thisObject;
                if (!Boolean.TRUE.equals(v.getTag(TAG_TRACKED_CARD))) {
                    v.setTag(TAG_TRACKED_CARD, Boolean.TRUE);
                    synchronized (sSmartFolderCards) {
                        sSmartFolderCards.add(v);
                    }
                }
                applySmartFolderCardGlass(v);
                if (sPrefEnabled && param.args != null && param.args.length > 0 && param.args[0] instanceof Canvas) {
                    float density = (v.getContext() != null && v.getContext().getResources() != null)
                            ? v.getContext().getResources().getDisplayMetrics().density : 3.0f;
                    float radius = resolveSmartCardCornerRadius(v, 24f * density);
                    drawSingleViewFrostedCard(v, (Canvas) param.args[0], radius);
                }
            }
        });
    }

    private static final android.graphics.Outline sSmartTmpOutline = new android.graphics.Outline();
    private static boolean sLoggedSmartFolderRadius = false;

    private static float extractDrawableCornerRadius(Drawable d, int w, int h) {
        if (d == null) return 0f;
        try {
            if (d instanceof GradientDrawable) {
                GradientDrawable gd = (GradientDrawable) d;
                float r = gd.getCornerRadius();
                if (r > 0f) return r;
                try {
                    float[] radii = gd.getCornerRadii();
                    if (radii != null && radii.length > 0 && radii[0] > 0f) return radii[0];
                } catch (Throwable ignored) {}
            }
            if (d instanceof android.graphics.drawable.DrawableWrapper) {
                float r = extractDrawableCornerRadius(((android.graphics.drawable.DrawableWrapper) d).getDrawable(), w, h);
                if (r > 0f) return r;
            }
            if (d instanceof android.graphics.drawable.LayerDrawable) {
                android.graphics.drawable.LayerDrawable ld = (android.graphics.drawable.LayerDrawable) d;
                for (int i = 0; i < ld.getNumberOfLayers(); i++) {
                    float r = extractDrawableCornerRadius(ld.getDrawable(i), w, h);
                    if (r > 0f) return r;
                }
            }
            if (w > 0 && h > 0) {
                Rect prev = d.getBounds();
                boolean empty = (prev == null || prev.width() <= 0 || prev.height() <= 0);
                if (empty) d.setBounds(0, 0, w, h);
                sSmartTmpOutline.setEmpty();
                d.getOutline(sSmartTmpOutline);
                float or = sSmartTmpOutline.getRadius();
                if (or > 0f) return or;
            }
        } catch (Throwable ignored) {}
        return 0f;
    }

    private static float resolveSmartCardCornerRadius(View v, float fallback) {
        Object rTag = v.getTag(TAG_SMART_CORNER_RADIUS);
        if (rTag instanceof Float && (Float) rTag > 0f) {
            return (Float) rTag;
        }
        int w = v.getWidth();
        int h = v.getHeight();
        float found = 0f;
        // 1. Check original background drawable (GradientDrawable / LayerDrawable / RippleDrawable / Outline)
        Object origBg = v.getTag(TAG_ORIG_VIEW_BG);
        if (origBg instanceof Drawable) {
            found = extractDrawableCornerRadius((Drawable) origBg, w, h);
        }
        // 2. Check ViewOutlineProvider directly (captures custom clipToOutline rounded rects)
        if (found <= 0f && w > 0 && h > 0) {
            try {
                android.view.ViewOutlineProvider provider = v.getOutlineProvider();
                if (provider != null) {
                    sSmartTmpOutline.setEmpty();
                    provider.getOutline(v, sSmartTmpOutline);
                    float or = sSmartTmpOutline.getRadius();
                    if (or > 0f) found = or;
                }
            } catch (Throwable ignored) {}
        }
        if (found > 0f) {
            v.setTag(TAG_SMART_CORNER_RADIUS, found);
            if (!sLoggedSmartFolderRadius) {
                sLoggedSmartFolderRadius = true;
                float density = (v.getContext() != null && v.getContext().getResources() != null)
                        ? v.getContext().getResources().getDisplayMetrics().density : 3.0f;
                Log.i(TAG, "Resolved SmartFolderCard corner radius: " + found + "px (" + (found / density) + "dp)");
            }
            return found;
        }
        return fallback;
    }

    private static ColorStateList getDrawerInkCsl(boolean isDark) {
        if (isDark) {
            if (sCachedDrawerInkDark == null) {
                sCachedDrawerInkDark = ColorStateList.valueOf(GlassStyleConfig.DARK_GLYPH_COLOR);
            }
            return sCachedDrawerInkDark;
        }
        if (sCachedDrawerInkLight == null) {
            sCachedDrawerInkLight = ColorStateList.valueOf(GlassStyleConfig.LIGHT_GLYPH_COLOR);
        }
        return sCachedDrawerInkLight;
    }

    /**
     * Aligns drawer card/sheet/search-bar text & monochrome icons to Nothing OS Date-widget ink
     * (GlassStyleConfig.LIGHT_GLYPH_COLOR / DARK_GLYPH_COLOR), with O(1) state-tag fast-path.
     */
    private static void applyDrawerInkIfChanged(View root, boolean enabled, boolean tintImages) {
        if (root == null) return;
        Context ctx = root.getContext();
        if (ctx == null) return;
        boolean isDark = isDarkMode(ctx);
        int state = (enabled ? 4 : 0) | (isDark ? 2 : 0) | (tintImages ? 1 : 0);
        Object prev = root.getTag(TAG_INK_STATE);
        if (prev instanceof Integer && ((Integer) prev) == state) return;
        root.setTag(TAG_INK_STATE, state);
        int ink = isDark ? GlassStyleConfig.DARK_GLYPH_COLOR : GlassStyleConfig.LIGHT_GLYPH_COLOR;
        int secInk = GlassStyleConfig.getAdaptiveSecondaryColor(ctx, isDark);
        ColorStateList inkCsl = getDrawerInkCsl(isDark);
        applyDrawerInkRecursive(root, enabled, ink, secInk, inkCsl, tintImages, 0);
    }

    private static void applyDrawerInkRecursive(View v, boolean enabled, int ink, int secInk,
                                                ColorStateList inkCsl, boolean tintImages, int depth) {
        if (v == null || depth > 4) return;
        if (v instanceof TextView) {
            TextView tv = (TextView) v;
            if (enabled) {
                if (tv.getTag(TAG_ORIG_TEXT_COLOR) == null) {
                    ColorStateList orig = tv.getTextColors();
                    if (orig != null) tv.setTag(TAG_ORIG_TEXT_COLOR, orig);
                }
                if (tv.getCurrentTextColor() != ink) {
                    tv.setTextColor(ink);
                }
                if (tv.getHint() != null) {
                    if (tv.getTag(TAG_ORIG_HINT_COLOR) == null) {
                        ColorStateList origHint = tv.getHintTextColors();
                        if (origHint != null) tv.setTag(TAG_ORIG_HINT_COLOR, origHint);
                    }
                    if (tv.getCurrentHintTextColor() != secInk) {
                        tv.setHintTextColor(secInk);
                    }
                }
            } else {
                Object orig = tv.getTag(TAG_ORIG_TEXT_COLOR);
                if (orig instanceof ColorStateList) {
                    tv.setTextColor((ColorStateList) orig);
                }
                Object origHint = tv.getTag(TAG_ORIG_HINT_COLOR);
                if (origHint instanceof ColorStateList) {
                    tv.setHintTextColor((ColorStateList) origHint);
                }
            }
            return;
        }
        if (tintImages && v instanceof ImageView) {
            ImageView iv = (ImageView) v;
            if (enabled) {
                if (iv.getTag(TAG_ORIG_IMG_TINT) == null) {
                    ColorStateList orig = iv.getImageTintList();
                    iv.setTag(TAG_ORIG_IMG_TINT, orig != null ? orig : DRAWER_NULL_TINT_SENTINEL);
                }
                ColorStateList cur = iv.getImageTintList();
                if (cur != inkCsl && (cur == null || cur.getDefaultColor() != ink)) {
                    iv.setImageTintList(inkCsl);
                }
            } else {
                Object orig = iv.getTag(TAG_ORIG_IMG_TINT);
                if (orig != null) {
                    iv.setImageTintList(orig instanceof ColorStateList ? (ColorStateList) orig : null);
                }
            }
            return;
        }
        if (v instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) v;
            int n = vg.getChildCount();
            for (int i = 0; i < n; i++) {
                View ch = vg.getChildAt(i);
                if (ch == null || ch.getVisibility() == View.GONE) continue;
                applyDrawerInkRecursive(ch, enabled, ink, secInk, inkCsl, tintImages, depth + 1);
            }
        }
    }

    private static void applySmartFolderCardGlass(View v) {
        if (v == null) return;
        try {
            if (sPrefEnabled) {
                Drawable bg = v.getBackground();
                if (bg != null) {
                    if (v.getTag(TAG_ORIG_VIEW_BG) == null) {
                        v.setTag(TAG_ORIG_VIEW_BG, bg);
                        float cr = extractDrawableCornerRadius(bg, v.getWidth(), v.getHeight());
                        if (cr > 0f) v.setTag(TAG_SMART_CORNER_RADIUS, cr);
                    }
                    v.setBackground(null);
                }
            } else {
                Object origBg = v.getTag(TAG_ORIG_VIEW_BG);
                if (origBg instanceof Drawable && v.getBackground() == null) {
                    v.setBackground((Drawable) origBg);
                }
            }
            applyDrawerInkIfChanged(v, sPrefEnabled, false);
        } catch (Throwable ignored) {}
    }

    // Smart Drawer "Hidden Apps" card (SmartEntranceIcon: "Скрытые")
    private static void hookSmartEntranceIcon(Class<?> smartEntranceCardCls) {
        sEntranceContainerField = findFieldSafe(smartEntranceCardCls, "folderIconContainer");

        XposedBridge.hookAllMethods(smartEntranceCardCls, "dispatchDraw", new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) {
                if (!(param.thisObject instanceof View)) return;
                View v = (View) param.thisObject;
                if (!Boolean.TRUE.equals(v.getTag(TAG_TRACKED_CARD))) {
                    v.setTag(TAG_TRACKED_CARD, Boolean.TRUE);
                    synchronized (sSmartEntranceCards) {
                        sSmartEntranceCards.add(v);
                    }
                }
                applySmartEntranceCardGlass(v);
                if (sPrefEnabled && param.args != null && param.args.length > 0 && param.args[0] instanceof Canvas) {
                    float density = (v.getContext() != null && v.getContext().getResources() != null)
                            ? v.getContext().getResources().getDisplayMetrics().density : 3.0f;
                    float radius = resolveSmartCardCornerRadius(v, 24f * density);
                    drawSingleViewFrostedCard(v, (Canvas) param.args[0], radius);
                }
            }
        });
    }

    private static void applySmartEntranceCardGlass(View v) {
        if (v == null) return;
        try {
            applySmartFolderCardGlass(v);
            if (sEntranceContainerField != null) {
                Object contObj = sEntranceContainerField.get(v);
                if (contObj instanceof ViewGroup) {
                    ViewGroup cont = (ViewGroup) contObj;
                    int count = cont.getChildCount();
                    for (int i = 0; i < count; i++) {
                        View c = cont.getChildAt(i);
                        if (c == null) continue;
                        if (sPrefEnabled) {
                            if (c.getTag(TAG_ORIG_CHILD_ALPHA) == null) {
                                c.setTag(TAG_ORIG_CHILD_ALPHA, c.getAlpha());
                            }
                            if (c.getAnimation() == null && Math.abs(c.getAlpha() - 0.36f) > 0.01f) {
                                c.setAlpha(0.36f);
                            }
                        } else {
                            Object origA = c.getTag(TAG_ORIG_CHILD_ALPHA);
                            if (origA instanceof Float) {
                                c.setAlpha((Float) origA);
                            }
                        }
                    }
                }
            }
        } catch (Throwable ignored) {}
    }

    private static void drawSingleViewFrostedCard(View v, Canvas canvas, float radius) {
        if (v == null || canvas == null) return;
        Context ctx = v.getContext();
        int w = v.getWidth();
        int h = v.getHeight();
        if (ctx == null || w < 8 || h < 8) return;

        try {
            int uiMode = (ctx.getResources() != null)
                    ? (ctx.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)
                    : Configuration.UI_MODE_NIGHT_YES;
            Integer prevUi = sCardLastUiMode.get(v);
            boolean themeChanged = (prevUi != null && prevUi != uiMode);
            if (prevUi == null || themeChanged) {
                sCardLastUiMode.put(v, uiMode);
            }

            Drawable d = sSingleCardDrawables.get(v);
            if (d == null) {
                d = IconsBlurHook.createDrawerFrostedDrawable(ctx, v.getClass().getClassLoader());
                if (d == null) return;
                sSingleCardDrawables.put(v, d);
            }
            v.getLocationOnScreen(sCardScreenLoc);
            IconsBlurHook.updateDrawerFrostedDrawable(d, sCardScreenLoc[0], sCardScreenLoc[1], radius, themeChanged);
            d.setBounds(0, 0, w, h);
            d.draw(canvas);
        } catch (Throwable ignored) {}
    }

    private static void drawSingleFrostedPanel(
            View rv, Context ctx, Canvas canvas, List<Drawable> pool, int slot,
            float left, float top, float w, float h,
            float screenX, float screenY, float radius, boolean themeChanged
    ) {
        while (pool.size() <= slot) {
            pool.add(null);
        }
        Drawable d = pool.get(slot);
        if (d == null) {
            d = IconsBlurHook.createDrawerFrostedDrawable(ctx, rv.getClass().getClassLoader());
            if (d == null) return;
            pool.set(slot, d);
        }
        IconsBlurHook.updateDrawerFrostedDrawable(d, screenX, screenY, radius, themeChanged);
        canvas.save();
        canvas.translate(left, top);
        d.setBounds(0, 0, Math.round(w), Math.round(h));
        d.draw(canvas);
        canvas.restore();
    }

    private static Class<?> sCachedPanelItemClass;
    private static Field sCachedPanelFirstField;
    private static Field sCachedPanelSecondField;
    private static Field sCachedPanelLeftField;
    private static Field sCachedPanelTopField;
    private static Field sCachedPanelRightField;
    private static Field sCachedPanelBottomField;

    private static boolean extractPanelRect(Object item, float defaultLeft, float defaultRight, RectF out) {
        if (item == null) return false;
        if (item instanceof RectF) {
            out.set((RectF) item);
            return true;
        }
        if (item instanceof Rect) {
            out.set((Rect) item);
            return true;
        }
        if (item instanceof android.util.Pair) {
            android.util.Pair<?, ?> p = (android.util.Pair<?, ?>) item;
            if (p.first instanceof Number && p.second instanceof Number) {
                out.set(defaultLeft, ((Number) p.first).floatValue(),
                        defaultRight, ((Number) p.second).floatValue());
                return true;
            }
        }
        try {
            Class<?> c = item.getClass();
            Field fFirst, fSecond, fL, fT, fR, fB;
            if (c == sCachedPanelItemClass) {
                fFirst = sCachedPanelFirstField;
                fSecond = sCachedPanelSecondField;
                fL = sCachedPanelLeftField;
                fT = sCachedPanelTopField;
                fR = sCachedPanelRightField;
                fB = sCachedPanelBottomField;
            } else {
                fFirst = findFieldSafe(c, "first");
                fSecond = findFieldSafe(c, "second");
                fL = findFieldSafe(c, "left");
                fT = findFieldSafe(c, "top");
                fR = findFieldSafe(c, "right");
                fB = findFieldSafe(c, "bottom");
                sCachedPanelItemClass = c;
                sCachedPanelFirstField = fFirst;
                sCachedPanelSecondField = fSecond;
                sCachedPanelLeftField = fL;
                sCachedPanelTopField = fT;
                sCachedPanelRightField = fR;
                sCachedPanelBottomField = fB;
            }
            if (fFirst != null && fSecond != null) {
                Object a = fFirst.get(item);
                Object b = fSecond.get(item);
                if (a instanceof Number && b instanceof Number) {
                    out.set(defaultLeft, ((Number) a).floatValue(),
                            defaultRight, ((Number) b).floatValue());
                    return true;
                }
            }
            if (fT != null && fB != null) {
                float l = (fL != null) ? ((Number) fL.get(item)).floatValue() : defaultLeft;
                float r = (fR != null) ? ((Number) fR.get(item)).floatValue() : defaultRight;
                float t = ((Number) fT.get(item)).floatValue();
                float b = ((Number) fB.get(item)).floatValue();
                out.set(l, t, r, b);
                return true;
            }
            if (!sLoggedUnknownPanelType) {
                sLoggedUnknownPanelType = true;
                Log.w(TAG, "Unknown panelBackgroundSizes item class: " + c.getName());
            }
        } catch (Throwable ignored) {}
        return false;
    }

    private static void applyContainerGlass(View container) {
        if (container == null) return;
        Object appliedGen = container.getTag(TAG_APPLIED_GEN);
        if (appliedGen instanceof Integer && (Integer) appliedGen == sDrawerVisualGen) {
            return;
        }
        try {
            // 1. Bottom sheet background color ints (used by drawOnScrimWithScale)
            if (sBottomSheetColorFallbackField != null && sBottomSheetColorOverBlurField != null) {
                if (!sOrigSheetColorsCaptured) {
                    sOrigSheetColorFallback = sBottomSheetColorFallbackField.getInt(container);
                    sOrigSheetColorOverBlur = sBottomSheetColorOverBlurField.getInt(container);
                    sOrigSheetColorsCaptured = true;
                }
                if (sPrefEnabled) {
                    sBottomSheetColorFallbackField.setInt(container, Color.TRANSPARENT);
                    sBottomSheetColorOverBlurField.setInt(container, Color.TRANSPARENT);
                } else if (sOrigSheetColorsCaptured) {
                    sBottomSheetColorFallbackField.setInt(container, sOrigSheetColorFallback);
                    sBottomSheetColorOverBlurField.setInt(container, sOrigSheetColorOverBlur);
                }
            }

            // 2. mBottomSheetBackground View
            if (sBottomSheetBgField != null) {
                Object bsObj = sBottomSheetBgField.get(container);
                if (bsObj instanceof View) {
                    View bsView = (View) bsObj;
                    if (sPrefEnabled) {
                        Drawable bg = bsView.getBackground();
                        if (bg != null) {
                            if (bsView.getTag(TAG_ORIG_VIEW_BG) == null) {
                                bsView.setTag(TAG_ORIG_VIEW_BG, bg);
                            }
                            bsView.setBackground(null);
                        }
                    } else {
                        Object origBg = bsView.getTag(TAG_ORIG_VIEW_BG);
                        if (origBg instanceof Drawable && bsView.getBackground() == null) {
                            bsView.setBackground((Drawable) origBg);
                        }
                    }
                }
            }

            // 3. NTLauncherAllAppsContainerView foregroundPaint & drawBgMask (bottom/top opaque mask)
            if (sNtForegroundPaintField != null && sNtForegroundPaintField.getDeclaringClass().isInstance(container)) {
                Object fgObj = sNtForegroundPaintField.get(container);
                if (fgObj instanceof Paint && !(fgObj instanceof SilentPaint)) {
                    container.setTag(TAG_ORIG_FG_PAINT, fgObj);
                }
                if (sPrefEnabled) {
                    if (!(fgObj instanceof SilentPaint)) {
                        sNtForegroundPaintField.set(container, sSilentPaint);
                    }
                } else {
                    Object origFg = container.getTag(TAG_ORIG_FG_PAINT);
                    if (origFg instanceof Paint && fgObj instanceof SilentPaint) {
                        sNtForegroundPaintField.set(container, origFg);
                    }
                }
            }
            if (sNtDrawBgMaskField != null && sNtDrawBgMaskField.getDeclaringClass().isInstance(container)) {
                if (container.getTag(TAG_ORIG_DRAW_BG_MASK) == null) {
                    container.setTag(TAG_ORIG_DRAW_BG_MASK, sNtDrawBgMaskField.getBoolean(container));
                }
                if (sPrefEnabled) {
                    sNtDrawBgMaskField.setBoolean(container, false);
                } else {
                    Object origMask = container.getTag(TAG_ORIG_DRAW_BG_MASK);
                    if (origMask instanceof Boolean) {
                        sNtDrawBgMaskField.setBoolean(container, (Boolean) origMask);
                    }
                }
            }

            // 4. NavBar & Header protection paints
            if (sNavBarScrimPaintField != null) {
                Object p = sNavBarScrimPaintField.get(container);
                if (p instanceof Paint && !(p instanceof SilentPaint)) {
                    container.setTag(TAG_ORIG_NAV_PAINT, p);
                }
                if (sPrefEnabled) {
                    if (!(p instanceof SilentPaint)) {
                        sNavBarScrimPaintField.set(container, sSilentPaint);
                    }
                } else {
                    Object origNav = container.getTag(TAG_ORIG_NAV_PAINT);
                    if (origNav instanceof Paint && p instanceof SilentPaint) {
                        sNavBarScrimPaintField.set(container, origNav);
                    }
                }
            }
            if (sHeaderPaintField != null) {
                Object p = sHeaderPaintField.get(container);
                if (p instanceof Paint) {
                    Paint hp = (Paint) p;
                    if (container.getTag(TAG_ORIG_HEADER_ALPHA) == null) {
                        container.setTag(TAG_ORIG_HEADER_ALPHA, hp.getAlpha());
                    }
                    if (sPrefEnabled) {
                        int a = hp.getAlpha();
                        boolean isDark = isDarkMode(container.getContext());
                        int maxA = isDark ? 0x28 : 0x38;
                        if (a > maxA) {
                            hp.setAlpha(maxA);
                        }
                    } else {
                        Object origA = container.getTag(TAG_ORIG_HEADER_ALPHA);
                        if (origA instanceof Integer) {
                            hp.setAlpha((Integer) origA);
                        }
                    }
                }
            }

            // 5. Force transparent nav bar on Launcher Window (and restore stock when disabled)
            if (sPrefEnabled) {
                clearLauncherNavBarScrim(container.getContext());
            } else {
                restoreLauncherNavBarScrim(container.getContext());
            }
            container.setTag(TAG_APPLIED_GEN, sDrawerVisualGen);
        } catch (Throwable ignored) {}
    }

    @SuppressWarnings("deprecation")
    private static void clearLauncherNavBarScrim(Context ctx) {
        try {
            Activity act = (ctx instanceof Activity) ? (Activity) ctx
                    : (sLauncherRef.get() instanceof Activity ? (Activity) sLauncherRef.get() : null);
            if (act == null) return;
            Window w = act.getWindow();
            if (w == null) return;
            if (sOrigNavBarColor == Integer.MIN_VALUE) {
                sOrigNavBarColor = w.getNavigationBarColor();
            }
            if (Build.VERSION.SDK_INT >= 29 && sOrigNavBarContrastEnforced == null) {
                sOrigNavBarContrastEnforced = w.isNavigationBarContrastEnforced();
            }
            if (w.getNavigationBarColor() != Color.TRANSPARENT) {
                w.setNavigationBarColor(Color.TRANSPARENT);
            }
            if (Build.VERSION.SDK_INT >= 29 && w.isNavigationBarContrastEnforced()) {
                w.setNavigationBarContrastEnforced(false);
            }
        } catch (Throwable ignored) {}
    }

    @SuppressWarnings("deprecation")
    private static void restoreLauncherNavBarScrim(Context ctx) {
        try {
            if (sOrigNavBarColor == Integer.MIN_VALUE && sOrigNavBarContrastEnforced == null) return;
            Activity act = (ctx instanceof Activity) ? (Activity) ctx
                    : (sLauncherRef.get() instanceof Activity ? (Activity) sLauncherRef.get() : null);
            if (act == null) return;
            Window w = act.getWindow();
            if (w == null) return;
            if (sOrigNavBarColor != Integer.MIN_VALUE) {
                w.setNavigationBarColor(sOrigNavBarColor);
            }
            if (Build.VERSION.SDK_INT >= 29 && sOrigNavBarContrastEnforced != null) {
                w.setNavigationBarContrastEnforced(sOrigNavBarContrastEnforced);
            }
        } catch (Throwable ignored) {}
    }

    // Compose bottom search pill (app:id/drawer_search_bar -> AndroidComposeView + BackgroundNode)
    private static void hookComposeSearchBar(final ClassLoader cl) {
        try {
            Class<?> acvCls = findClassSafe("androidx.compose.ui.platform.AndroidComposeView", cl);
            Class<?> bgNodeCls = findClassSafe("androidx.compose.foundation.BackgroundNode", cl);
            if (acvCls == null || bgNodeCls == null) return;
            sBgNodeColorField = findFieldSafe(bgNodeCls, "color");
            sBgNodeAlphaField = findFieldSafe(bgNodeCls, "alpha");
            sBgNodeBrushField = findFieldSafe(bgNodeCls, "brush");
            sModNodeCoordinatorField = findFieldSafe(bgNodeCls, "coordinator");
            Class<?> coordCls = findClassSafe("androidx.compose.ui.node.NodeCoordinator", cl);
            if (coordCls != null) {
                for (Method m : coordCls.getMethods()) {
                    String mn = m.getName();
                    if (sCoordLocalToScreenMethod == null && mn.startsWith("localToScreen-")
                            && m.getParameterTypes().length == 1 && m.getParameterTypes()[0] == long.class
                            && m.getReturnType() == long.class) {
                        sCoordLocalToScreenMethod = m;
                        m.setAccessible(true);
                    } else if (sCoordInvalidateLayerMethod == null && "invalidateLayer".equals(mn)
                            && m.getParameterTypes().length == 0) {
                        sCoordInvalidateLayerMethod = m;
                        m.setAccessible(true);
                    } else if (sCoordIsAttachedMethod == null && "isAttached".equals(mn)
                            && m.getParameterTypes().length == 0) {
                        sCoordIsAttachedMethod = m;
                        m.setAccessible(true);
                    }
                }
            }

            XposedBridge.hookAllMethods(acvCls, "dispatchDraw", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    if (!sPrefEnabled || !(param.thisObject instanceof View)) return;
                    View acv = (View) param.thisObject;
                    if (isDrawerSearchBarComposeView(acv)) {
                        sComposeSearchBarDetected = true;
                        if (sLastTrackedSearchComposeRef.get() != acv) {
                            sLastTrackedSearchComposeRef = new WeakReference<>(acv);
                            sSearchComposeViews.add(acv);
                        }
                        if (!isRecordingSearchBlur()) {
                            acv.getLocationOnScreen(sCardScreenLoc);
                            if (sCardScreenLoc[1] != sLastSearchBarScreenY || sSearchBarLayerDirty) {
                                sLastSearchBarScreenY = sCardScreenLoc[1];
                                sSearchBarLayerDirty = false;
                                invalidateSearchBarCoordinatorOnly();
                            }
                        }
                        sCurrentSearchComposeView = acv;
                        sInDrawerSearchBarDraw.set(Boolean.TRUE);
                    } else if (isDrawerSearchListComposeView(acv)) {
                        if (sLastTrackedSearchListComposeRef.get() != acv) {
                            sLastTrackedSearchListComposeRef = new WeakReference<>(acv);
                            sSearchListComposeViews.add(acv);
                        }
                        if (!isRecordingSearchBlur()) {
                            if (syncMovedSearchCardLayers()) {
                                invalidateSearchBarLayer();
                            }
                        }
                        sCurrentSearchListComposeView = acv;
                        DrawnCardState dcs = sDrawnCardStateTl.get();
                        dcs.cardIdx = 0;
                        dcs.count = 0;
                        sInDrawerSearchListDraw.set(Boolean.TRUE);
                    }
                }

                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    if (Boolean.TRUE.equals(sInDrawerSearchBarDraw.get())) {
                        sInDrawerSearchBarDraw.set(Boolean.FALSE);
                        sCurrentSearchComposeView = null;
                    }
                    if (Boolean.TRUE.equals(sInDrawerSearchListDraw.get())) {
                        if (!isRecordingSearchBlur()) {
                            int drawnCount = sDrawnCardStateTl.get().count;
                            boolean countChanged = (drawnCount != sLastSearchListCardCount);
                            sLastSearchListCardCount = drawnCount;
                            if (drawnCount > 0) {
                                sLastSearchListDrawUptime = android.os.SystemClock.uptimeMillis();
                            }
                            if (countChanged) {
                                invalidateSearchBarLayer();
                            }
                        }
                        sInDrawerSearchListDraw.set(Boolean.FALSE);
                        sCurrentSearchListComposeView = null;
                    }
                }
            });

            XC_MethodHook bgDrawHook = new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    if (!sPrefEnabled) return;
                    boolean inBar = Boolean.TRUE.equals(sInDrawerSearchBarDraw.get());
                    boolean inList = !inBar && Boolean.TRUE.equals(sInDrawerSearchListDraw.get());
                    if (!inBar && !inList) return;
                    if (param.args == null || param.args.length == 0 || param.args[0] == null) return;
                    if (inList) {
                        handleSearchListBackgroundDraw(param, cl);
                        return;
                    }
                    View acv = sCurrentSearchComposeView;
                    if (acv == null) return;

                    try {
                        Object scope = param.args[0];
                        Canvas nativeCanvas = extractComposeNativeCanvas(scope);
                        if (nativeCanvas == null) return;

                        long sizeBits = extractComposeSize(scope);
                        if (sizeBits == 0L) return;
                        float w = Float.intBitsToFloat((int) (sizeBits >> 32));
                        float h = Float.intBitsToFloat((int) (sizeBits & 0xFFFFFFFFL));
                        if (w < 120f || h < 32f) return;

                        boolean isRectMethod = "drawRect".equals(param.method.getName());
                        if (isRectMethod && h > acv.getHeight() * 0.80f) {
                            // Suppress any full-bleed rectangular background behind the search pill
                            param.setResult(null);
                            return;
                        }

                        // Skip opaque circle fill on the small right action button (⋮) so the pill stays one unified glass bar
                        if (w < acv.getWidth() * 0.45f) {
                            param.setResult(null);
                            return;
                        }

                        Context ctx = acv.getContext();
                        if (ctx == null) return;
                        boolean isDark = isDarkMode(ctx);
                        float density = (ctx.getResources() != null)
                                ? ctx.getResources().getDisplayMetrics().density : 3.0f;
                        int uiMode = (ctx.getResources() != null)
                                ? (ctx.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)
                                : Configuration.UI_MODE_NIGHT_YES;
                        Integer prevUi = sCardLastUiMode.get(acv);
                        boolean themeChanged = (prevUi != null && prevUi != uiMode);
                        SearchPillBlurState pillState = getOrCreateSearchPillState(acv);
                        if (prevUi == null || themeChanged) {
                            sCardLastUiMode.put(acv, uiMode);
                            if (pillState != null && pillState.layer != null) {
                                pillState.layer.invalidateSource();
                            }
                        }

                        if (sModNodeCoordinatorField != null) {
                            try {
                                Object barCoord = sModNodeCoordinatorField.get(param.thisObject);
                                if (barCoord != null) {
                                    sSearchBarCoordRef = new WeakReference<>(barCoord);
                                }
                            } catch (Throwable ignored) {}
                        }
                        extractNodeScreenPos(param.thisObject, acv, nativeCanvas, sTmpScreenXY, false);
                        float screenX = sTmpScreenXY[0];
                        float screenY = sTmpScreenXY[1];
                        float pillRadius = h / 2.0f;
                        int iw = Math.round(w);
                        int ih = Math.round(h);

                        // Live 120Hz GPU backdrop blur of the scrolling app icons & cards directly behind the search pill,
                        // backed by per-host BackdropBlurLayer (CONTENT_CAPTURE with overscan + vertical sliding window).
                        boolean drewLiveBlur = false;
                        View appsView = sAppsViewRef.get();
                        if (Build.VERSION.SDK_INT >= 31 && nativeCanvas.isHardwareAccelerated()
                                && pillState != null && pillState.layer != null
                                && appsView instanceof ViewGroup && appsView.isAttachedToWindow()
                                && !pillState.layer.isRecording() && !isRecordingSearchBlur()) {
                            try {
                                ViewGroup appsGroup = (ViewGroup) appsView;
                                appsGroup.getLocationOnScreen(pillState.anchorLoc);
                                float panelLeftInAnchor = screenX - pillState.anchorLoc[0];
                                float panelTopInAnchor = screenY - pillState.anchorLoc[1];

                                View activeSearchList = findVisibleSearchListHost();
                                boolean searchListVisible = (activeSearchList != null
                                        && !HookUtils.isDescendantOf(activeSearchList, appsGroup)
                                        && activeSearchList.getAlpha() > 0.05f);
                                if (searchListVisible != pillState.lastHadSearchList) {
                                    pillState.lastHadSearchList = searchListVisible;
                                    pillState.layer.invalidateSource();
                                }

                                boolean appsFullyVisible = (appsGroup.getVisibility() == View.VISIBLE && appsGroup.getAlpha() >= 0.95f);
                                // Never overwrite the captured RenderNode while appsView is fading out (Home-gesture close
                                // drops appsView.alpha before sLastDrawerProgress updates).
                                boolean canRecordContent = appsFullyVisible || searchListVisible;
                                boolean inSettledOrLateOpen = (sLastDrawerProgress <= 0.005f)
                                        || (sDrawerOpening && sLastDrawerProgress <= 0.35f);
                                boolean allowRecord = canRecordContent && inSettledOrLateOpen;

                                View activeRv = sActiveDrawerRvRef.get();
                                if (activeRv != pillState.lastScrollRv) {
                                    // Scroll coordinate base changed (RV recreated/replaced): re-record at the new base.
                                    pillState.lastScrollRv = activeRv;
                                    pillState.layer.invalidateSource();
                                }
                                int curScrollY = (!searchListVisible && activeRv != null
                                        && activeRv.isAttachedToWindow() && activeRv.isShown())
                                        ? getRvScrollOffset(activeRv) : 0;
                                boolean wasEmpty = !pillState.layer.hasDisplayList();

                                pillState.layer.setBlurDp(GlassStyleConfig.sDrawerBlurDp, density);
                                pillState.layer.setExtraMarginPx(
                                        Math.round(12f * density),
                                        searchListVisible ? Math.round(12f * density) : Math.round(72f * density)
                                );
                                boolean ready = pillState.layer.ensureCaptured(
                                        appsGroup,
                                        searchListVisible ? activeSearchList : null,
                                        null,
                                        acv,
                                        panelLeftInAnchor,
                                        panelTopInAnchor,
                                        iw,
                                        ih,
                                        curScrollY,
                                        allowRecord,
                                        uiMode,
                                        density,
                                        sDrawerBlurRecorder
                                );
                                if (wasEmpty && ready) {
                                    pillState.fadeStartUptime = android.os.SystemClock.uptimeMillis();
                                }
                                pillState.rectF.set(0f, 0f, w, h);
                                pillState.clipPath.reset();
                                pillState.clipPath.addRoundRect(pillState.rectF, pillRadius, pillRadius, Path.Direction.CW);

                                nativeCanvas.save();
                                nativeCanvas.clipPath(pillState.clipPath);
                                // Live blurred wallpaper backdrop updated at exact screenX/screenY every frame (never freezes during open)
                                Drawable baseD = sSingleCardDrawables.get(acv);
                                boolean newBaseD = false;
                                if (baseD == null) {
                                    baseD = IconsBlurHook.createDrawerFrostedDrawable(ctx, cl);
                                    if (baseD != null) {
                                        XposedInit.registerNoBorderFrostedDrawable(baseD);
                                        sSingleCardDrawables.put(acv, baseD);
                                        newBaseD = true;
                                    }
                                }
                                if (baseD != null) {
                                    if (newBaseD || themeChanged
                                            || Math.abs(screenX - pillState.lastBaseX) > 0.5f
                                            || Math.abs(screenY - pillState.lastBaseY) > 0.5f) {
                                        IconsBlurHook.updateDrawerFrostedDrawable(baseD, screenX, screenY, 0f, themeChanged);
                                        pillState.lastBaseX = screenX;
                                        pillState.lastBaseY = screenY;
                                    }
                                    baseD.setBounds(0, 0, iw, ih);
                                    baseD.draw(nativeCanvas);
                                }
                                if (ready) {
                                    float nodeAlpha = 1f;
                                    if (pillState.fadeStartUptime > 0L) {
                                        long elapsed = android.os.SystemClock.uptimeMillis() - pillState.fadeStartUptime;
                                        if (elapsed < SEARCH_NODE_FADE_MS) {
                                            float t = Math.max(0f, Math.min(1f, elapsed / (float) SEARCH_NODE_FADE_MS));
                                            nodeAlpha = 1f - (1f - t) * (1f - t);
                                            sMainHandler.removeCallbacks(sSearchFadeStepRunnable);
                                            sMainHandler.postDelayed(sSearchFadeStepRunnable, 12L);
                                        } else {
                                            pillState.fadeStartUptime = 0L;
                                            nodeAlpha = 1f;
                                        }
                                    }
                                    pillState.layer.draw(nativeCanvas, panelLeftInAnchor, panelTopInAnchor,
                                            iw, ih, curScrollY, nodeAlpha, false);
                                }

                                // Translucent frosted glass tint (light enough in Light Theme so icons & photos shine through cleanly)
                                int baseTint = isDark ? 0x3416161C : 0x24FFFFFF;
                                pillState.tintPaint.setColor(
                                        GlassStyleConfig.adjustTintColor(ctx, baseTint, isDark, GlassStyleConfig.sDrawerOpacity));
                                nativeCanvas.drawRect(0f, 0f, w, h, pillState.tintPaint);
                                nativeCanvas.restore();

                                // directional specular glass border (cached per-host LinearGradient -> 0 allocs/frame at 120 FPS)
                                if (GlassStyleConfig.sDrawerBorder) {
                                    float strokeW = Math.max(2f, 1.1f * density);
                                    pillState.borderPaint.setStrokeWidth(strokeW);
                                    if (pillState.borderGrad == null
                                            || Math.abs(pillState.gradW - w) > 0.5f
                                            || Math.abs(pillState.gradH - h) > 0.5f
                                            || pillState.gradDark != isDark) {
                                        int[] gradColors = GlassStyleConfig.getBorderColors(isDark);
                                        pillState.borderGrad = new LinearGradient(
                                                0f, 0f, w, h, gradColors,
                                                GlassStyleConfig.BORDER_GRADIENT_STOPS, Shader.TileMode.CLAMP);
                                        pillState.gradW = w;
                                        pillState.gradH = h;
                                        pillState.gradDark = isDark;
                                    }
                                    pillState.borderPaint.setShader(pillState.borderGrad);
                                    float halfS = strokeW * 0.5f;
                                    pillState.rectF.set(halfS, halfS, w - halfS, h - halfS);
                                    nativeCanvas.drawRoundRect(pillState.rectF, pillRadius - halfS, pillRadius - halfS, pillState.borderPaint);
                                }
                                drewLiveBlur = true;
                            } catch (Throwable ignored) {}
                        }

                        if (!drewLiveBlur) {
                            Drawable d = sSingleCardDrawables.get(acv);
                            if (d == null) {
                                d = IconsBlurHook.createDrawerFrostedDrawable(ctx, cl);
                                if (d == null) return;
                                sSingleCardDrawables.put(acv, d);
                            }
                            IconsBlurHook.updateDrawerFrostedDrawable(d, screenX, screenY, pillRadius, themeChanged);
                            d.setBounds(0, 0, iw, ih);
                            d.draw(nativeCanvas);
                        }
                        param.setResult(null);
                    } catch (Throwable ignored) {}
                }
            };

            XposedBridge.hookAllMethods(bgNodeCls, "drawOutline", bgDrawHook);
            XposedBridge.hookAllMethods(bgNodeCls, "drawRect", bgDrawHook);

            // Suppress DrawerSearchBar's Modifier.fillMaxWidth().drawWithCache { onDrawBehind { drawRect(...) } }
            // which paints the opaque #1c1b1c bottom strip underneath the floating search pill.
            Class<?> cacheDrawNodeCls = findClassSafe("androidx.compose.ui.draw.CacheDrawModifierNodeImpl", cl);
            if (cacheDrawNodeCls != null) {
                XposedBridge.hookAllMethods(cacheDrawNodeCls, "draw", new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        if (!sPrefEnabled || !Boolean.TRUE.equals(sInDrawerSearchBarDraw.get())) return;
                        if (param.args == null || param.args.length == 0 || param.args[0] == null) return;
                        View acv = sCurrentSearchComposeView;
                        if (acv == null) return;
                        try {
                            Object scope = param.args[0];
                            long sizeBits = extractComposeSize(scope);
                            if (sizeBits == 0L) return;
                            float w = Float.intBitsToFloat((int) (sizeBits >> 32));
                            float h = Float.intBitsToFloat((int) (sizeBits & 0xFFFFFFFFL));
                            if (w >= acv.getWidth() * 0.85f && h >= acv.getHeight() * 0.45f) {
                                if (sComposeDrawContent == null) {
                                    sComposeDrawContent = scope.getClass().getMethod("drawContent");
                                    sComposeDrawContent.setAccessible(true);
                                }
                                sComposeDrawContent.invoke(scope);
                                param.setResult(null);
                            }
                        } catch (Throwable ignored) {}
                    }
                });
                Log.i(TAG, "Hooked Compose CacheDrawModifierNodeImpl.draw to suppress DrawerSearchBar bottom scrim");
            }
            Log.i(TAG, "Hooked Compose drawer_search_bar BackgroundNode for frosted pill");
        } catch (Throwable t) {
            Log.w(TAG, "hookComposeSearchBar skipped: " + t.getMessage());
        }
    }

    private static boolean isDrawerSearchListComposeView(View acv) {
        if (acv == null) return false;
        if (!(acv.getParent() instanceof View)) return false;
        View parent = (View) acv.getParent();
        if (sDrawerSearchListId <= 0) {
            try {
                Context ctx = parent.getContext();
                if (ctx != null && ctx.getResources() != null) {
                    int id = ctx.getResources().getIdentifier("drawer_search_list", "id", ctx.getPackageName());
                    if (id > 0) sDrawerSearchListId = id;
                }
            } catch (Throwable ignored) {}
        }
        return sDrawerSearchListId > 0 && parent.getId() == sDrawerSearchListId;
    }

    private static void invalidateSearchBarCoordinatorOnly() {
        boolean invoked = false;
        if (sCoordInvalidateLayerMethod != null) {
            try {
                Object coord = sSearchBarCoordRef.get();
                if (coord != null && (sCoordIsAttachedMethod == null
                        || Boolean.TRUE.equals(sCoordIsAttachedMethod.invoke(coord)))) {
                    sCoordInvalidateLayerMethod.invoke(coord);
                    invoked = true;
                }
            } catch (Throwable ignored) {}
        }
        if (!invoked) {
            for (View cv : sSearchComposeViews) {
                if (cv != null && cv.isAttachedToWindow()) cv.invalidate();
            }
        }
    }

    private static void invalidateSearchBarLayer() {
        sSearchBarLayerDirty = true;
        invalidateAllSearchPillSources();
        invalidateSearchBarCoordinatorOnly();
        for (View cv : sSearchComposeViews) {
            if (cv != null && cv.isAttachedToWindow()) cv.invalidate();
        }
    }

    static boolean isInsideSmartFullSheet(View v) {
        if (v == null || sSmartFullSheetCls == null) return false;
        android.view.ViewParent p = v.getParent();
        while (p != null) {
            if (sSmartFullSheetCls.isInstance(p)) return true;
            p = p.getParent();
        }
        return false;
    }

    private static View findVisibleSearchListHost() {
        for (View cv : sSearchListComposeViews) {
            if (cv == null || !cv.isAttachedToWindow()) continue;
            View host = (cv.getParent() instanceof View) ? (View) cv.getParent() : cv;
            if (host.getVisibility() == View.VISIBLE && cv.getVisibility() == View.VISIBLE
                    && host.getWidth() > 0 && host.getHeight() > 0
                    && host.getAlpha() > 0.05f && cv.getAlpha() > 0.05f) {
                return host;
            }
        }
        return null;
    }

    /**
     * Checks all active search card NodeCoordinators on every Compose dispatchDraw frame.
     * If a card moved on screen (scroll / keyboard slide / layout animation) inside a cached GraphicsLayer,
     * invalidates that coordinator's layer so FrostedBackdropDrawable re-samples the exact live screen offset
     * at 120 FPS (zero work when idle). Returns true if any card moved.
     */
    private static boolean syncMovedSearchCardLayers() {
        if (sCoordLocalToScreenMethod == null || sCoordInvalidateLayerMethod == null) return false;
        boolean anyMoved = false;
        try {
            List<Object> toInvalidate = null;
            for (Map.Entry<Object, Long> e : sSearchCardCoordPos.entrySet()) {
                Object coord = e.getKey();
                if (coord == null) continue;
                try {
                    if (sCoordIsAttachedMethod != null && !Boolean.TRUE.equals(sCoordIsAttachedMethod.invoke(coord))) {
                        continue;
                    }
                    Object res = sCoordLocalToScreenMethod.invoke(coord, 0L);
                    if (!(res instanceof Long)) continue;
                    long curBits = (Long) res;
                    Long prevBitsObj = e.getValue();
                    if (prevBitsObj != null) {
                        long prevBits = prevBitsObj;
                        float curX = Float.intBitsToFloat((int) (curBits >> 32));
                        float curY = Float.intBitsToFloat((int) (curBits & 0xFFFFFFFFL));
                        float prevX = Float.intBitsToFloat((int) (prevBits >> 32));
                        float prevY = Float.intBitsToFloat((int) (prevBits & 0xFFFFFFFFL));
                        if (Math.abs(curX - prevX) >= 0.5f || Math.abs(curY - prevY) >= 0.5f) {
                            if (toInvalidate == null) toInvalidate = new ArrayList<>(4);
                            toInvalidate.add(coord);
                            e.setValue(curBits);
                        }
                    } else {
                        e.setValue(curBits);
                    }
                } catch (Throwable ignored) {}
            }
            if (toInvalidate != null) {
                anyMoved = true;
                for (int i = 0; i < toInvalidate.size(); i++) {
                    try {
                        sCoordInvalidateLayerMethod.invoke(toInvalidate.get(i));
                    } catch (Throwable ignored) {}
                }
            }
        } catch (Throwable ignored) {}
        return anyMoved;
    }

    private static boolean extractNodeScreenPos(
            Object bgNode, View acv, Canvas nativeCanvas, float[] outXY, boolean trackForScroll) {
        if (bgNode != null && sModNodeCoordinatorField != null && sCoordLocalToScreenMethod != null) {
            try {
                Object coord = sModNodeCoordinatorField.get(bgNode);
                if (coord != null && (sCoordIsAttachedMethod == null
                        || Boolean.TRUE.equals(sCoordIsAttachedMethod.invoke(coord)))) {
                    Object res = sCoordLocalToScreenMethod.invoke(coord, 0L);
                    if (res instanceof Long) {
                        long bits = (Long) res;
                        float sx = Float.intBitsToFloat((int) (bits >> 32));
                        float sy = Float.intBitsToFloat((int) (bits & 0xFFFFFFFFL));
                        if (!Float.isNaN(sx) && !Float.isNaN(sy)) {
                            outXY[0] = sx;
                            outXY[1] = sy;
                            if (trackForScroll) {
                                sSearchCardCoordPos.put(coord, bits);
                            }
                            return true;
                        }
                    }
                }
            } catch (Throwable ignored) {}
        }
        acv.getLocationOnScreen(sCardScreenLoc);
        nativeCanvas.getMatrix(sComposeCanvasMatrix);
        sComposeCanvasMatrix.getValues(sComposeMatrixValues);
        outXY[0] = sCardScreenLoc[0] + sComposeMatrixValues[android.graphics.Matrix.MTRANS_X];
        outXY[1] = sCardScreenLoc[1] + sComposeMatrixValues[android.graphics.Matrix.MTRANS_Y];
        return false;
    }

    private static final float[] sTmpScreenXY = new float[2];

    private static int extractBgNodeEffectiveAlpha(Object bgNode) {
        if (bgNode == null || sBgNodeColorField == null) return 255;
        try {
            long colorBits = sBgNodeColorField.getLong(bgNode);
            float nodeAlpha = (sBgNodeAlphaField != null) ? sBgNodeAlphaField.getFloat(bgNode) : 1.0f;
            if (nodeAlpha <= 0.01f) return 0;
            // Color.Unspecified (16L): if brush is null nothing is drawn; if brush != null leave untouched
            if (colorBits == 16L) {
                Object brush = (sBgNodeBrushField != null) ? sBgNodeBrushField.get(bgNode) : null;
                return (brush == null) ? 0 : 128;
            }
            int colorAlpha;
            if ((colorBits & 0x3FL) == 0L) {
                // Standard sRGB Compose Color: top 32 bits are ARGB
                colorAlpha = (int) ((colorBits >>> 56) & 0xFFL);
            } else {
                // Non-sRGB Compose Color: bits 6..15 hold 10-bit alpha
                colorAlpha = Math.round((((colorBits >>> 6) & 0x3FFL) / 1023.0f) * 255.0f);
            }
            return Math.round(colorAlpha * Math.max(0f, Math.min(1f, nodeAlpha)));
        } catch (Throwable ignored) {
            return 255;
        }
    }

    /**
     * Renders Universal Search cards (Suggested Apps 2x4, Matched Apps, Messages/Contacts/Settings,
     * Search With) with the exact same live 120 FPS FrostedBackdropDrawable + specular border as
     * App Drawer cards, synced every frame to Compose scroll, keyboard, and query animations.
     */
    private static void handleSearchListBackgroundDraw(XC_MethodHook.MethodHookParam param, ClassLoader cl) {
        View acv = sCurrentSearchListComposeView;
        if (acv == null) return;
        try {
            int effectiveAlpha = extractBgNodeEffectiveAlpha(param.thisObject);
            if (effectiveAlpha < 64) {
                return;
            }

            Object scope = param.args[0];
            Canvas nativeCanvas = extractComposeNativeCanvas(scope);
            if (nativeCanvas == null) return;

            long sizeBits = extractComposeSize(scope);
            if (sizeBits == 0L) return;
            float w = Float.intBitsToFloat((int) (sizeBits >> 32));
            float h = Float.intBitsToFloat((int) (sizeBits & 0xFFFFFFFFL));
            if (w < 64f || h < 48f) return;

            Context ctx = acv.getContext();
            if (ctx == null || ctx.getResources() == null) return;
            float density = ctx.getResources().getDisplayMetrics().density;
            boolean isRectMethod = "drawRect".equals(param.method.getName());

            // 1. Suppress any full-bleed opaque scrim behind the search list
            if (isRectMethod && effectiveAlpha >= 180 && w >= acv.getWidth() * 0.92f && h >= acv.getHeight() * 0.80f) {
                param.setResult(null);
                return;
            }

            boolean isDark = isDarkMode(ctx);

            // 2. Main Universal Search section cards (Matched Apps, Messages, Settings, Search With...)
            // Only replace OPAQUE card backgrounds (effectiveAlpha >= 180); leave translucent touch/pressed/focus
            // row highlights untouched so tapping rows never spawns a second frosted box or border.
            if (effectiveAlpha >= 180 && w >= acv.getWidth() * 0.89f && h >= 44f * density) {
                extractNodeScreenPos(param.thisObject, acv, nativeCanvas, sTmpScreenXY, true);
                float screenX = sTmpScreenXY[0];
                float screenY = sTmpScreenXY[1];
                float right = screenX + w;
                float bottom = screenY + h;

                // Skip drawing a second frosted card/border for nested containers with identical bounds
                DrawnCardState dcs = sDrawnCardStateTl.get();
                for (int i = 0; i < dcs.count; i++) {
                    int base = i * 4;
                    if (screenX >= dcs.rects[base] - 2f
                            && screenY >= dcs.rects[base + 1] - 2f
                            && right <= dcs.rects[base + 2] + 2f
                            && bottom <= dcs.rects[base + 3] + 2f) {
                        param.setResult(null);
                        return;
                    }
                }

                int uiMode = ctx.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK;
                Integer prevUi = sCardLastUiMode.get(acv);
                boolean themeChanged = (prevUi != null && prevUi != uiMode);
                if (prevUi == null || themeChanged) {
                    sCardLastUiMode.put(acv, uiMode);
                }

                List<Drawable> pool = sRvPanelDrawables.get(acv);
                if (pool == null) {
                    pool = new ArrayList<>();
                    sRvPanelDrawables.put(acv, pool);
                }
                int idx = dcs.cardIdx++;
                while (pool.size() <= idx) {
                    Drawable created = IconsBlurHook.createDrawerFrostedDrawable(ctx, cl);
                    if (created == null) return;
                    pool.add(created);
                }
                Drawable d = pool.get(idx);
                if (d == null) return;

                float radius = Math.min(24f * density, Math.min(w, h) * 0.5f);

                IconsBlurHook.updateDrawerFrostedDrawable(d, screenX, screenY, radius, themeChanged);
                d.setBounds(0, 0, Math.round(w), Math.round(h));
                d.draw(nativeCanvas);

                if (dcs.count < 16) {
                    int base = dcs.count * 4;
                    dcs.rects[base] = screenX;
                    dcs.rects[base + 1] = screenY;
                    dcs.rects[base + 2] = right;
                    dcs.rects[base + 3] = bottom;
                    dcs.count++;
                }
                param.setResult(null);
                return;
            }

            // 2b. Suppress opaque nested row containers (72%..89% width) inside section cards so no double border appears
            if (effectiveAlpha >= 180 && w >= acv.getWidth() * 0.72f && h >= 40f * density) {
                param.setResult(null);
                return;
            }

            // 3. Elevated frosted glass highlight for the first-match app tile (e.g. "JBL Port...", "hh работа")
            // inside the Apps card - adapted for Dark & Light themes, Density slider, and Material You.
            if (w >= 60f * density && w < acv.getWidth() * 0.48f && h >= 72f * density) {
                int p = Math.max(0, Math.min(100, GlassStyleConfig.sDrawerOpacity));
                float scale = 0.70f + (p / 100.0f) * 0.60f;
                int fillColor;
                if (BlurPrefs.GLASS_TINT_MATERIAL.equals(GlassStyleConfig.sTintMode)) {
                    int matBase = isDark ? 0x38FFFFFF : 0x7AFFFFFF;
                    fillColor = GlassStyleConfig.adjustTintColor(ctx, matBase, isDark, GlassStyleConfig.sDrawerOpacity);
                } else if (isDark) {
                    int a = Math.max(0x18, Math.min(0x40, Math.round(0x28 * scale)));
                    fillColor = Color.argb(a, 255, 255, 255);
                } else {
                    int a = Math.max(0x58, Math.min(0xB8, Math.round(0x82 * scale)));
                    fillColor = Color.argb(a, 255, 255, 255);
                }
                sSearchHighlightPaint.setColor(fillColor);
                float r = Math.min(18f * density, Math.min(w, h) * 0.5f);
                RectF hlRect = sTmpPanelRectTl.get();
                hlRect.set(0f, 0f, w, h);
                nativeCanvas.drawRoundRect(hlRect, r, r, sSearchHighlightPaint);
                if (GlassStyleConfig.sDrawerBorder) {
                    float sw = Math.max(1.5f, 0.85f * density);
                    sSearchHighlightBorderPaint.setStrokeWidth(sw);
                    sSearchHighlightBorderPaint.setColor(isDark ? 0x38FFFFFF : 0x52FFFFFF);
                    float half = sw * 0.5f;
                    hlRect.set(half, half, w - half, h - half);
                    nativeCanvas.drawRoundRect(hlRect, Math.max(0f, r - half), Math.max(0f, r - half), sSearchHighlightBorderPaint);
                }
                param.setResult(null);
            }
        } catch (Throwable ignored) {}
    }

    private static boolean isDrawerSearchBarComposeView(View acv) {
        if (acv == null) return false;
        if (!(acv.getParent() instanceof View)) return false;
        View parent = (View) acv.getParent();
        if (sDrawerSearchBarId <= 0) {
            try {
                Context ctx = parent.getContext();
                if (ctx != null && ctx.getResources() != null) {
                    int id = ctx.getResources().getIdentifier("drawer_search_bar", "id", ctx.getPackageName());
                    if (id > 0) sDrawerSearchBarId = id;
                }
            } catch (Throwable ignored) {}
        }
        return sDrawerSearchBarId > 0 && parent.getId() == sDrawerSearchBarId;
    }

    private static Canvas extractComposeNativeCanvas(Object drawScope) {
        try {
            if (sComposeGetDrawContext == null) {
                sComposeGetDrawContext = drawScope.getClass().getMethod("getDrawContext");
                sComposeGetDrawContext.setAccessible(true);
            }
            Object dc = sComposeGetDrawContext.invoke(drawScope);
            if (dc == null) return null;
            if (sComposeGetCanvas == null) {
                sComposeGetCanvas = dc.getClass().getMethod("getCanvas");
                sComposeGetCanvas.setAccessible(true);
            }
            Object cCanvas = sComposeGetCanvas.invoke(dc);
            if (cCanvas == null) return null;
            if (sComposeGetInternalCanvas == null && sComposeInternalCanvasField == null) {
                try {
                    sComposeGetInternalCanvas = cCanvas.getClass().getMethod("getInternalCanvas");
                    sComposeGetInternalCanvas.setAccessible(true);
                } catch (Throwable ignored) {
                    sComposeInternalCanvasField = findFieldSafe(cCanvas.getClass(), "internalCanvas");
                }
            }
            Object res = (sComposeGetInternalCanvas != null)
                    ? sComposeGetInternalCanvas.invoke(cCanvas)
                    : (sComposeInternalCanvasField != null ? sComposeInternalCanvasField.get(cCanvas) : null);
            return (res instanceof Canvas) ? (Canvas) res : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static long extractComposeSize(Object drawScope) {
        try {
            if (sComposeGetSize == null) {
                for (Method m : drawScope.getClass().getMethods()) {
                    if (m.getName().startsWith("getSize-") && m.getParameterTypes().length == 0
                            && m.getReturnType() == long.class) {
                        sComposeGetSize = m;
                        sComposeGetSize.setAccessible(true);
                        break;
                    }
                }
            }
            if (sComposeGetSize != null) {
                Object res = sComposeGetSize.invoke(drawScope);
                if (res instanceof Long) return (Long) res;
            }
        } catch (Throwable ignored) {}
        return 0L;
    }

    private static void hookSearchContainer(Class<?> searchLayoutCls, ClassLoader cl) {
        sSearchRelativeLayoutField = findFieldSafe(searchLayoutCls, "searchRelativeLayout");
        sSearchRippleViewField = findFieldSafe(searchLayoutCls, "rippleView");
        sSearchEditTextField = findFieldSafe(searchLayoutCls, "searchEditText");

        XC_MethodHook styleHook = new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                if (param.thisObject instanceof View) {
                    View layout = (View) param.thisObject;
                    synchronized (sSearchLayouts) {
                        sSearchLayouts.add(layout);
                    }
                    applySearchBarGlass(layout);
                }
            }
        };

        XposedBridge.hookAllMethods(searchLayoutCls, "initWidgets", styleHook);
        XposedBridge.hookAllMethods(searchLayoutCls, "onFinishInflate", styleHook);
        XposedBridge.hookAllMethods(searchLayoutCls, "onAttachedToWindow", styleHook);
        XposedBridge.hookAllMethods(searchLayoutCls, "onEnterAllAppsFromNormalState", styleHook);
        XposedBridge.hookAllMethods(searchLayoutCls, "setBackgroundVisibility", styleHook);
        XposedBridge.hookAllMethods(searchLayoutCls, "setInsets", styleHook);
        XposedBridge.hookAllMethods(searchLayoutCls, "onSkinChanged", styleHook);
        XposedBridge.hookAllMethods(searchLayoutCls, "onBauhausThemeChanged", styleHook);

        // Short-circuit updateSearchBg when glass is ON so it never posts its delayed Runnable (g)
        // that would overwrite our FrostedPillBackgroundDrawable with stock flat gray GradientDrawable.
        XposedBridge.hookAllMethods(searchLayoutCls, "updateSearchBg", new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) {
                if (!sPrefEnabled || !(param.thisObject instanceof View)) return;
                View layout = (View) param.thisObject;
                sSearchLayouts.add(layout);
                applySearchBarGlass(layout);
                param.setResult(null);
            }
        });

        // Safety net: if a delayed updateSearchBg Runnable (g) was already queued, re-apply glass after it runs
        try {
            Class<?> delayedRunnableCls = findClassSafe("com.nothing.launcher.allapps.search.g", cl);
            if (delayedRunnableCls != null) {
                final Field layoutField = findFieldSafe(delayedRunnableCls, "a");
                XposedBridge.hookAllMethods(delayedRunnableCls, "run", new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        if (!sPrefEnabled || layoutField == null) return;
                        try {
                            Object obj = layoutField.get(param.thisObject);
                            if (obj instanceof View) {
                                applySearchBarGlass((View) obj);
                            }
                        } catch (Throwable ignored) {}
                    }
                });
            }
        } catch (Throwable ignored) {}
    }

    private static void findSearchLayoutsRecursive(View v, List<View> out) {
        if (v == null || v.getVisibility() != View.VISIBLE) return;
        String cn = v.getClass().getName();
        if (cn.endsWith("NTFrostedRelativeLayout")
                || cn.endsWith("NTAppsSearchContainerLayout")
                || cn.endsWith("AppsSearchContainerLayout")) {
            if (v.getWidth() >= 16 && v.getHeight() >= 16) {
                out.add(v);
                return;
            }
        }
        if (v instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) v;
            for (int i = 0; i < vg.getChildCount(); i++) {
                findSearchLayoutsRecursive(vg.getChildAt(i), out);
            }
        }
    }

    /**
     * Geometry-based fallback: finds the visible floating bottom search pill ViewGroup
     * (wide capsule at the bottom of the screen containing search icons/text) regardless of class name.
     */
    private static View findBottomSearchPill(View v, int screenW, int screenH, float density) {
        if (v == null || v.getVisibility() != View.VISIBLE) return null;
        if (v instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) v;
            int w = vg.getWidth();
            int h = vg.getHeight();
            if (w >= screenW * 0.65f && h >= Math.round(36f * density) && h <= Math.round(88f * density)) {
                vg.getLocationOnScreen(sTmpPillLoc);
                if (sTmpPillLoc[1] >= screenH * 0.82f && vg.getChildCount() >= 2) {
                    boolean hasTextOrEdit = false;
                    for (int i = 0; i < vg.getChildCount(); i++) {
                        View c = vg.getChildAt(i);
                        if (c instanceof android.widget.TextView) {
                            hasTextOrEdit = true;
                            break;
                        }
                    }
                    if (hasTextOrEdit) {
                        return vg;
                    }
                }
            }
            for (int i = 0; i < vg.getChildCount(); i++) {
                View found = findBottomSearchPill(vg.getChildAt(i), screenW, screenH, density);
                if (found != null) return found;
            }
        }
        return null;
    }

    private static void updateSearchPillBeforeDraw(View anchorView) {
        if (anchorView == null || isRecordingSearchBlur() || sComposeSearchBarDetected) return;
        if (sSearchLayouts.isEmpty() && sLegacySearchScanDone) return;
        try {
            Context ctx = anchorView.getContext();
            if (ctx == null || ctx.getResources() == null) return;
            ClassLoader cl = anchorView.getClass().getClassLoader();
            int uiMode = ctx.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK;

            if (sSearchLayouts.isEmpty()) {
                sLegacySearchScanDone = true;
                List<View> foundList = new ArrayList<>(2);
                View root = anchorView.getRootView();
                findSearchLayoutsRecursive(root, foundList);
                if (foundList.isEmpty() && root != null) {
                    android.util.DisplayMetrics dm = ctx.getResources().getDisplayMetrics();
                    View pill = findBottomSearchPill(root, dm.widthPixels, dm.heightPixels, dm.density);
                    if (pill != null) {
                        foundList.add(pill);
                        if (!sLoggedSearchTree) {
                            sLoggedSearchTree = true;
                            Log.i(TAG, "Found bottom search pill by geometry: " + pill.getClass().getName()
                                    + " " + pill.getWidth() + "x" + pill.getHeight()
                                    + " bg=" + pill.getBackground());
                        }
                    }
                }
                for (int i = 0; i < foundList.size(); i++) {
                    sSearchLayouts.add(foundList.get(i));
                }
                if (sSearchLayouts.isEmpty()) return;
            }

            for (View layout : sSearchLayouts) {
                if (layout == null || !layout.isAttachedToWindow() || layout.getVisibility() != View.VISIBLE
                        || layout.getWidth() < 16 || layout.getHeight() < 16) {
                    continue;
                }

                View target = layout;
                String lcn = layout.getClass().getName();
                if (lcn.endsWith("NTAppsSearchContainerLayout") && sSearchRelativeLayoutField != null) {
                    Object obj = sSearchRelativeLayoutField.get(layout);
                    if (obj instanceof View && ((View) obj).getWidth() >= 16 && ((View) obj).getHeight() >= 16) {
                        target = (View) obj;
                    }
                }
                if (target.getWidth() < 16 || target.getHeight() < 16) continue;

                // Silence any plain View child (like rippleView) that draws a gray pill over our frosted glass
                if (target instanceof ViewGroup) {
                    ViewGroup tvg = (ViewGroup) target;
                    for (int i = 0; i < tvg.getChildCount(); i++) {
                        View ch = tvg.getChildAt(i);
                        if (ch != null && ch.getClass() == View.class && ch.getBackground() != null) {
                            if (ch.getTag(TAG_ORIG_CHILD_ALPHA) == null) ch.setTag(TAG_ORIG_CHILD_ALPHA, ch.getAlpha());
                            if (ch.getAlpha() != 0f) ch.setAlpha(0f);
                        }
                    }
                }

                Integer prevUi = sCardLastUiMode.get(target);
                boolean themeChanged = (prevUi != null && prevUi != uiMode);
                sCardLastUiMode.put(target, uiMode);

                Drawable d = sSingleCardDrawables.get(target);
                if (d == null) {
                    d = IconsBlurHook.createDrawerFrostedDrawable(ctx, cl);
                    if (d == null) continue;
                    sSingleCardDrawables.put(target, d);
                }

                target.getLocationOnScreen(sCardScreenLoc);
                float pillRadius = target.getHeight() / 2.0f;
                IconsBlurHook.updateDrawerFrostedDrawable(d, sCardScreenLoc[0], sCardScreenLoc[1], pillRadius, themeChanged);

                Drawable curBg = target.getBackground();
                if (target.getClass().getName().endsWith("NTFrostedRelativeLayout")) {
                    if (!sNtFrostedMethodsResolved) {
                        sNtFrostedMethodsResolved = true;
                        sNtFrostedSetEnabled = findMethodSafe(target.getClass(), "setFrostedBackdropEnabled", boolean.class);
                        sNtFrostedUpdateOffset = findMethodSafe(target.getClass(), "updateFrostedBackdropOffset");
                        for (Method m : target.getClass().getDeclaredMethods()) {
                            if ("setFrostedBackdrop".equals(m.getName()) && m.getParameterTypes().length == 1) {
                                sNtFrostedSetBackdrop = m;
                                m.setAccessible(true);
                                break;
                            }
                        }
                        try {
                            sViewSetBgDrawable = View.class.getMethod("setBackgroundDrawable", Drawable.class);
                        } catch (Throwable ignored) {}
                    }
                    try {
                        if (sNtFrostedSetEnabled != null) sNtFrostedSetEnabled.invoke(target, true);
                    } catch (Throwable ignored) {}
                    try {
                        if (sNtFrostedSetBackdrop != null && curBg != d) {
                            sNtFrostedSetBackdrop.invoke(target, d);
                        }
                    } catch (Throwable ignored) {}
                    try {
                        if (sNtFrostedUpdateOffset != null) sNtFrostedUpdateOffset.invoke(target);
                    } catch (Throwable ignored) {}
                    if (curBg != d) {
                        if (curBg != null && target.getTag(TAG_ORIG_SEARCH_BG) == null) {
                            target.setTag(TAG_ORIG_SEARCH_BG, curBg);
                        }
                        try {
                            if (sViewSetBgDrawable != null) {
                                sViewSetBgDrawable.invoke(target, d);
                            } else {
                                target.setBackground(d);
                            }
                        } catch (Throwable ignored) {
                            target.setBackground(d);
                        }
                    }
                    if (!sLoggedSearchTree) {
                        sLoggedSearchTree = true;
                        Log.i(TAG, "Styled NTFrostedRelativeLayout search pill: " + target.getWidth() + "x" + target.getHeight()
                                + " bgAfter=" + target.getBackground());
                    }
                } else if (curBg != d) {
                    if (curBg != null && target.getTag(TAG_ORIG_SEARCH_BG) == null) {
                        target.setTag(TAG_ORIG_SEARCH_BG, curBg);
                    }
                    target.setBackgroundTintList(null);
                    target.setBackground(d);
                }
                GlassStyleConfig.disableForceDark(target);
                target.invalidate();
            }
        } catch (Throwable t) {
            Log.e(TAG, "updateSearchPillBeforeDraw err: " + t.getClass().getSimpleName() + ": " + t.getMessage());
        }
    }

    private static void applySearchBarGlass(View layout) {
        if (layout == null) return;
        try {
            clearOrRestoreBg(layout, sPrefEnabled);

            if (sSearchRippleViewField != null) {
                Object rvObj = sSearchRippleViewField.get(layout);
                if (rvObj instanceof View) {
                    View rv = (View) rvObj;
                    if (sPrefEnabled) {
                        if (rv.getTag(TAG_ORIG_CHILD_ALPHA) == null) rv.setTag(TAG_ORIG_CHILD_ALPHA, rv.getAlpha());
                        rv.setAlpha(0f);
                    } else {
                        Object origA = rv.getTag(TAG_ORIG_CHILD_ALPHA);
                        if (origA instanceof Float) rv.setAlpha((Float) origA);
                    }
                }
            }

            boolean isFrostedSearchBar = layout.getClass().getName().endsWith("NTFrostedRelativeLayout");
            View target;
            if (isFrostedSearchBar) {
                target = layout;
            } else {
                target = null;
                if (sSearchRelativeLayoutField != null && sSearchRelativeLayoutField.getDeclaringClass().isInstance(layout)) {
                    Object obj = sSearchRelativeLayoutField.get(layout);
                    if (obj instanceof View) target = (View) obj;
                }
                if (target == null && layout instanceof ViewGroup && ((ViewGroup) layout).getChildCount() > 0) {
                    target = ((ViewGroup) layout).getChildAt(0);
                }
            }
            if (target == null) return;

            if (!sPrefEnabled) {
                Object origBg = target.getTag(TAG_ORIG_SEARCH_BG);
                if (origBg instanceof Drawable) {
                    target.setBackground((Drawable) origBg);
                }
                applyDrawerInkIfChanged(target, false, true);
                target.invalidate();
                return;
            }

            applyDrawerInkIfChanged(target, true, true);
            GlassStyleConfig.disableForceDark(target);
            target.invalidate();
        } catch (Throwable ignored) {}
    }

    private static void clearOrRestoreBg(View v, boolean clear) {
        if (v == null) return;
        if (clear) {
            Drawable bg = v.getBackground();
            if (bg != null) {
                if (v.getTag(TAG_ORIG_VIEW_BG) == null) v.setTag(TAG_ORIG_VIEW_BG, bg);
                v.setBackground(null);
            }
        } else {
            Object orig = v.getTag(TAG_ORIG_VIEW_BG);
            if (orig instanceof Drawable && v.getBackground() == null) {
                v.setBackground((Drawable) orig);
            }
        }
    }

    // Empty-search 2x4 Suggested Apps card (SuggestItemView -> live FrostedBackdropDrawable)
    private static void hookSuggestItemView(Class<?> suggestItemCls) {
        sSuggestBgRadiusField = findFieldSafe(suggestItemCls, "bgRadius");

        XC_MethodHook styleHook = new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                if (param.thisObject instanceof View) {
                    View v = (View) param.thisObject;
                    synchronized (sSuggestItemViews) {
                        sSuggestItemViews.add(v);
                    }
                    applySuggestItemGlass(v);
                }
            }
        };
        XposedBridge.hookAllMethods(suggestItemCls, "setSuggestion", styleHook);
        XposedBridge.hookAllMethods(suggestItemCls, "onLayout", styleHook);
        XposedBridge.hookAllMethods(suggestItemCls, "buildAnimation", styleHook);
        XposedBridge.hookAllMethods(suggestItemCls, "snapToEndState", styleHook);
        Log.i(TAG, "Hooked SuggestItemView for frosted glass empty-search suggestions card");
    }

    private static void applySuggestItemGlass(View v) {
        if (v == null) return;
        try {
            if (!sPrefEnabled) {
                Object orig = v.getTag(TAG_ORIG_VIEW_BG);
                if (orig instanceof Drawable && v.getBackground() != orig) {
                    v.setBackground((Drawable) orig);
                }
                if (v instanceof ViewGroup) {
                    ViewGroup vg = (ViewGroup) v;
                    for (int i = 0; i < vg.getChildCount(); i++) {
                        View ch = vg.getChildAt(i);
                        if (ch instanceof ViewGroup) clearOrRestoreBg(ch, false);
                    }
                }
                applyDrawerInkIfChanged(v, false, false);
                return;
            }

            Context ctx = v.getContext();
            if (ctx == null || ctx.getResources() == null) return;

            Drawable d = sSingleCardDrawables.get(v);
            if (d == null) {
                d = IconsBlurHook.createDrawerFrostedDrawable(ctx, v.getClass().getClassLoader());
                if (d == null) return;
                sSingleCardDrawables.put(v, d);
            }

            Drawable curBg = v.getBackground();
            if (curBg != d) {
                if (curBg != null && v.getTag(TAG_ORIG_VIEW_BG) == null) {
                    v.setTag(TAG_ORIG_VIEW_BG, curBg);
                }
                v.setBackground(d);
            }

            int uiMode = ctx.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK;
            Integer prevUi = sCardLastUiMode.get(v);
            boolean themeChanged = (prevUi != null && prevUi != uiMode);
            if (prevUi == null || themeChanged) {
                sCardLastUiMode.put(v, uiMode);
            }

            float density = ctx.getResources().getDisplayMetrics().density;
            float radius = 24f * density;
            if (sSuggestBgRadiusField != null) {
                float r = sSuggestBgRadiusField.getFloat(v);
                if (r > 0f) radius = r;
            }
            v.getLocationOnScreen(sCardScreenLoc);
            IconsBlurHook.updateDrawerFrostedDrawable(d, sCardScreenLoc[0], sCardScreenLoc[1], radius, themeChanged);

            if (v instanceof ViewGroup) {
                ViewGroup vg = (ViewGroup) v;
                for (int i = 0; i < vg.getChildCount(); i++) {
                    View ch = vg.getChildAt(i);
                    if (ch instanceof ViewGroup) clearOrRestoreBg(ch, true);
                }
            }
            applyDrawerInkIfChanged(v, true, false);
            v.invalidate();
        } catch (Throwable ignored) {}
    }

    // Opened Smart Folder / Hidden Apps sheet (SmartFullSheet -> full-screen frosted blur)
    private static void hookSmartFullSheet(Class<?> smartFullSheetCls) {
        sSmartSheetMaskViewField = findFieldSafe(smartFullSheetCls, "maskView");
        sSmartSheetColorScrimField = findFieldSafe(smartFullSheetCls, "mColorScrim");

        XposedBridge.hookAllMethods(smartFullSheetCls, "getScrimColor", new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                if (!sPrefEnabled) return;
                Context ctx = (param.args != null && param.args.length > 0 && param.args[0] instanceof Context)
                        ? (Context) param.args[0]
                        : (param.thisObject instanceof View ? ((View) param.thisObject).getContext() : null);
                boolean isDark = isDarkMode(ctx);
                param.setResult(computeSmartSheetScrimColor(ctx, isDark));
            }
        });

        final boolean[] shiftHooked = new boolean[]{false};

        XC_MethodHook styleSheetHook = new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                if (param.thisObject instanceof View) {
                    View sheet = (View) param.thisObject;
                    synchronized (sSmartFullSheets) {
                        sSmartFullSheets.add(sheet);
                    }
                    applySmartFullSheetGlass(sheet, false);
                }
            }
        };
        XC_MethodHook openSheetHook = new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) {
                if (sPrefEnabled && param.thisObject instanceof View) {
                    captureSmartSheetBackdrop((View) param.thisObject);
                }
            }

            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                if (param.thisObject instanceof View) {
                    View sheet = (View) param.thisObject;
                    synchronized (sSmartFullSheets) {
                        sSmartFullSheets.add(sheet);
                    }
                    if (sPrefEnabled) {
                        captureSmartSheetBackdrop(sheet);
                    }
                    applySmartFullSheetGlass(sheet, !shiftHooked[0]);
                    if (sPrefEnabled && sheet instanceof ViewGroup) {
                        final ViewGroup sheetVg = (ViewGroup) sheet;
                        sheetVg.postDelayed(new Runnable() {
                            @Override
                            public void run() {
                                if (sPrefEnabled && sheetVg.isAttachedToWindow()) {
                                    IconsBlurHook.invalidateDrawerIconsDrawOnly(sheetVg);
                                }
                            }
                        }, 320L);
                    }
                }
            }
        };
        XposedBridge.hookAllMethods(smartFullSheetCls, "onFinishInflate", styleSheetHook);
        XposedBridge.hookAllMethods(smartFullSheetCls, "onAttachedToWindow", styleSheetHook);
        XposedBridge.hookAllMethods(smartFullSheetCls, "open", openSheetHook);
        XposedBridge.hookAllMethods(smartFullSheetCls, "setupSheet", styleSheetHook);

        XC_MethodHook closeSheetHook = new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                if (param.thisObject instanceof View) {
                    View sheet = (View) param.thisObject;
                    releaseSmartSheetBackdrop(sheet);
                    synchronized (sSmartFullSheets) {
                        sSmartFullSheets.remove(sheet);
                    }
                }
                setAppsViewBackdropBlur(false);
            }
        };
        XposedBridge.hookAllMethods(smartFullSheetCls, "onCloseComplete", closeSheetHook);
        XposedBridge.hookAllMethods(smartFullSheetCls, "onDetachedFromWindow", closeSheetHook);

        // Keep maskView, scroll_mask & title_container background suppressed during scroll/open animations
        // and draw the captured blurred App Drawer backdrop underneath the opened folder's content
        Class<?> drawCls = smartFullSheetCls;
        while (drawCls != null && !drawCls.getName().startsWith("android.")) {
            try {
                Method dd = drawCls.getDeclaredMethod("dispatchDraw", Canvas.class);
                XposedBridge.hookMethod(dd, new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        if (!sPrefEnabled || !smartFullSheetCls.isInstance(param.thisObject)) return;
                        View sheet = (View) param.thisObject;
                        if (param.args != null && param.args.length > 0 && param.args[0] instanceof Canvas) {
                            drawSmartSheetBackdrop(sheet, (Canvas) param.args[0], !shiftHooked[0]);
                        }
                        if (sSmartSheetMaskViewField != null) {
                            try {
                                Object mvObj = sSmartSheetMaskViewField.get(sheet);
                                if (mvObj instanceof View) {
                                    suppressMaskView((View) mvObj, true);
                                }
                            } catch (Throwable ignored) {}
                        }
                        Object smTag = sheet.getTag(TAG_SHEET_SCROLL_MASK);
                        if (smTag instanceof View) {
                            suppressMaskView((View) smTag, true);
                        }
                        Object tcTag = sheet.getTag(TAG_SHEET_TITLE_CONTAINER);
                        if (tcTag instanceof View) {
                            View tc = (View) tcTag;
                            if (tc.getBackground() != null) {
                                clearOrRestoreBg(tc, true);
                            }
                        }
                    }
                });
                break;
            } catch (NoSuchMethodException ignored) {
                drawCls = drawCls.getSuperclass();
            } catch (Throwable ignored) {
                break;
            }
        }
        // Re-anchor icon FrostedBackdropDrawable wallpaper offsets & frame-lock appsView fade during SmartFullSheet open/close
        Class<?> shiftCls = smartFullSheetCls;
        while (shiftCls != null && !shiftCls.getName().startsWith("android.")) {
            try {
                Method setShift = shiftCls.getDeclaredMethod("setTranslationShift", float.class);
                XposedBridge.hookMethod(setShift, new XC_MethodHook() {
                    private long lastShiftInvalidateMs = 0L;

                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        if (!sPrefEnabled || !smartFullSheetCls.isInstance(param.thisObject)) return;
                        View sheet = (View) param.thisObject;
                        float shift = (param.args != null && param.args.length > 0 && param.args[0] instanceof Float)
                                ? (Float) param.args[0] : 1f;
                        float clamped = Math.max(0f, Math.min(1f, shift));
                        SmartSheetBackdropState st = getSmartSheetState(sheet);
                        if (st == null || !st.captured) {
                            st = captureSmartSheetBackdrop(sheet);
                        }
                        if (st != null) {
                            st.backdropAlpha = 1.0f - clamped * clamped;
                        }
                    }

                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        if (!sPrefEnabled || !smartFullSheetCls.isInstance(param.thisObject)) return;
                        if (!(param.thisObject instanceof ViewGroup)) return;
                        float shift = (param.args != null && param.args.length > 0 && param.args[0] instanceof Float)
                                ? (Float) param.args[0] : 1f;
                        float clamped = Math.max(0f, Math.min(1f, shift));
                        setAppsViewBackdropAlpha(clamped * clamped);
                        long now = android.os.SystemClock.uptimeMillis();
                        if (shift > 0.01f && (now - lastShiftInvalidateMs) < 8L) return;
                        lastShiftInvalidateMs = now;
                        ((View) param.thisObject).invalidate();
                        IconsBlurHook.invalidateDrawerIconsDrawOnly((ViewGroup) param.thisObject);
                    }
                });
                shiftHooked[0] = true;
                break;
            } catch (NoSuchMethodException ignored) {
                shiftCls = shiftCls.getSuperclass();
            } catch (Throwable ignored) {
                break;
            }
        }
        Log.i(TAG, "Hooked SmartFullSheet for full-screen frosted glass blur");
    }

    private static final int TAG_ORIG_MASK_VIS = 0x7e0b8215;
    private static final int TAG_SHEET_TITLE_CONTAINER = 0x7e0b8216;
    private static final int TAG_SHEET_SCROLL_MASK = 0x7e0b8217;
    private static final int TAG_SHEET_BACKDROP_STATE = 0x7e0b8218;
    private static int sIdTitleContainer = -1;
    private static int sIdScrollMask = -1;

    /** Per-sheet blurred App Drawer snapshot state (no global RenderNode/Path/Rect statics). */
    private static final class SmartSheetBackdropState {
        final BackdropBlurLayer layer;
        final int[] sheetLoc = new int[2];
        final int[] appsLoc = new int[2];
        boolean captured = false;
        int capturedUiMode = -1;
        int capturedAppsW = -1;
        int capturedAppsH = -1;
        float backdropAlpha = 0f;

        SmartSheetBackdropState(View sheet) {
            this.layer = BackdropBlurLayer.attach(
                    sheet, BackdropBlurLayer.Mode.CONTENT_CAPTURE, "NothingLayerSmartSheetBlur");
        }

        void discard() {
            captured = false;
            if (layer != null) layer.discardDisplayList();
        }

        void release() {
            captured = false;
            if (layer != null) layer.release();
        }
    }

    private static SmartSheetBackdropState getSmartSheetState(View sheet) {
        if (sheet == null) return null;
        Object tag = sheet.getTag(TAG_SHEET_BACKDROP_STATE);
        return (tag instanceof SmartSheetBackdropState) ? (SmartSheetBackdropState) tag : null;
    }

    private static View findVisibleSearchBarHostForSheet(ViewGroup appsGroup) {
        synchronized (sSearchComposeViews) {
            for (View cv : sSearchComposeViews) {
                if (cv == null || !cv.isAttachedToWindow()) continue;
                View host = (cv.getParent() instanceof View) ? (View) cv.getParent() : cv;
                if (host != appsGroup && !HookUtils.isDescendantOf(host, appsGroup)
                        && host.getVisibility() == View.VISIBLE && cv.getVisibility() == View.VISIBLE
                        && host.getWidth() > 0 && host.getHeight() > 0
                        && host.getAlpha() >= 0.90f && cv.getAlpha() >= 0.90f) {
                    return host;
                }
            }
        }
        return null;
    }

    private static SmartSheetBackdropState captureSmartSheetBackdrop(View sheet) {
        if (!sPrefEnabled || sheet == null || Build.VERSION.SDK_INT < 31) return null;
        if (BackdropBlurLayer.isCapturingOnCurrentThread()) return null;
        View appsView = sAppsViewRef.get();
        if (!(appsView instanceof ViewGroup) || !appsView.isAttachedToWindow()) return null;
        if (appsView.getVisibility() != View.VISIBLE || appsView.getAlpha() < 0.95f) return null;
        ViewGroup appsGroup = (ViewGroup) appsView;
        int aw = appsGroup.getWidth();
        int ah = appsGroup.getHeight();
        if (aw <= 2 || ah <= 2) return null;
        Context ctx = sheet.getContext();
        if (ctx == null || ctx.getResources() == null) return null;
        if (HookUtils.isPowerSaveMode(ctx)) return null;

        SmartSheetBackdropState st = getSmartSheetState(sheet);
        if (st == null) {
            st = new SmartSheetBackdropState(sheet);
            sheet.setTag(TAG_SHEET_BACKDROP_STATE, st);
        }
        if (st.layer == null || st.layer.isRecording()) return st;

        int uiMode = ctx.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK;
        if (st.captured && st.capturedUiMode == uiMode && st.capturedAppsW == aw && st.capturedAppsH == ah
                && st.layer.hasDisplayList()) {
            return st;
        }
        try {
            float density = ctx.getResources().getDisplayMetrics().density;
            float blurDp = Math.max(0f, GlassStyleConfig.sDrawerBlurDp);
            st.layer.setBlurDp(blurDp, density);
            st.layer.setExtraMarginPx(0, 0);
            st.layer.invalidateSource();
            View searchBarHost = findVisibleSearchBarHostForSheet(appsGroup);
            boolean ok = st.layer.ensureCaptured(
                    appsGroup,
                    searchBarHost,
                    null,
                    sheet,
                    0f,
                    0f,
                    aw,
                    ah,
                    0,
                    true,
                    uiMode,
                    density,
                    sDrawerBlurRecorder
            );
            if (ok) {
                st.captured = true;
                st.capturedUiMode = uiMode;
                st.capturedAppsW = aw;
                st.capturedAppsH = ah;
            }
        } catch (Throwable ignored) {
            st.discard();
        }
        return st;
    }

    private static void drawSmartSheetBackdrop(View sheet, Canvas canvas, boolean fullAlphaFallback) {
        if (!sPrefEnabled || sheet == null || canvas == null || Build.VERSION.SDK_INT < 31) return;
        if (!canvas.isHardwareAccelerated() || BackdropBlurLayer.isCapturingOnCurrentThread()) return;
        SmartSheetBackdropState st = getSmartSheetState(sheet);
        if (st == null || !st.captured || st.layer == null || !st.layer.hasDisplayList()) return;
        Context ctx = sheet.getContext();
        if (ctx == null || ctx.getResources() == null) return;
        View appsView = sAppsViewRef.get();
        if (!(appsView instanceof ViewGroup) || !appsView.isAttachedToWindow()) {
            st.discard();
            return;
        }
        int uiMode = ctx.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK;
        int aw = appsView.getWidth();
        int ah = appsView.getHeight();
        if (uiMode != st.capturedUiMode || aw != st.capturedAppsW || ah != st.capturedAppsH) {
            // Theme or orientation changed while appsView is hidden: fall back cleanly to wallpaper + scrim
            st.discard();
            return;
        }
        int sw = sheet.getWidth();
        int sh = sheet.getHeight();
        if (sw <= 2 || sh <= 2) return;
        float alpha = fullAlphaFallback ? 1.0f : st.backdropAlpha;
        if (alpha <= 0.005f) return;

        sheet.getLocationOnScreen(st.sheetLoc);
        appsView.getLocationOnScreen(st.appsLoc);
        float sliceLeft = st.sheetLoc[0] - st.appsLoc[0];
        float sliceTop = st.sheetLoc[1] - st.appsLoc[1];
        st.layer.draw(canvas, sliceLeft, sliceTop, sw, sh, 0, alpha, false);
    }

    private static void releaseSmartSheetBackdrop(View sheet) {
        if (sheet == null) return;
        SmartSheetBackdropState st = getSmartSheetState(sheet);
        if (st != null) {
            st.release();
            sheet.setTag(TAG_SHEET_BACKDROP_STATE, null);
        }
    }

    private static void ensureSmartSheetIds(View sheet) {
        if (sIdTitleContainer != -1 && sIdScrollMask != -1) return;
        try {
            android.content.res.Resources res = sheet.getResources();
            String pkg = sheet.getContext().getPackageName();
            if (sIdTitleContainer == -1) {
                sIdTitleContainer = res.getIdentifier("title_container", "id", pkg);
            }
            if (sIdScrollMask == -1) {
                sIdScrollMask = res.getIdentifier("scroll_mask", "id", pkg);
            }
        } catch (Throwable ignored) {
            if (sIdTitleContainer == -1) sIdTitleContainer = 0;
            if (sIdScrollMask == -1) sIdScrollMask = 0;
        }
    }

    private static void suppressSmartSheetMask(View sheet, boolean suppress) {
        if (sheet == null) return;
        ensureSmartSheetIds(sheet);
        if (sIdTitleContainer > 0) {
            View tc = sheet.findViewById(sIdTitleContainer);
            if (tc != null) {
                sheet.setTag(TAG_SHEET_TITLE_CONTAINER, tc);
                clearOrRestoreBg(tc, suppress);
            }
        }
        if (sIdScrollMask > 0) {
            View sm = sheet.findViewById(sIdScrollMask);
            if (sm != null) {
                sheet.setTag(TAG_SHEET_SCROLL_MASK, sm);
                suppressMaskView(sm, suppress);
            }
        }
        if (sSmartSheetMaskViewField != null) {
            try {
                Object mvObj = sSmartSheetMaskViewField.get(sheet);
                if (mvObj instanceof View) {
                    suppressMaskView((View) mvObj, suppress);
                }
            } catch (Throwable ignored) {}
        }
        // Also suppress any dedicated top fade/mask overlay child (e.g. GradientDrawable / *mask* view)
        if (sheet instanceof ViewGroup) {
            suppressMaskOverlayChildren((ViewGroup) sheet, suppress, 0);
        }
    }

    private static void suppressMaskOverlayChildren(ViewGroup vg, boolean suppress, int depth) {
        if (vg == null || depth > 2) return;
        int n = vg.getChildCount();
        for (int i = 0; i < n; i++) {
            View c = vg.getChildAt(i);
            if (c == null) continue;
            if (c instanceof android.widget.TextView) continue;
            String cn = c.getClass().getName();
            if (cn.contains("RecyclerView")) continue;
            boolean isMaskOverlay = false;
            int id = c.getId();
            if (id != View.NO_ID && id > 0) {
                try {
                    String entry = c.getResources().getResourceEntryName(id).toLowerCase(java.util.Locale.ROOT);
                    if (entry.contains("mask") || entry.contains("fade") || entry.contains("gradient")) {
                        isMaskOverlay = true;
                    }
                } catch (Throwable ignored) {}
            }
            if (!isMaskOverlay && !(c instanceof ViewGroup)) {
                Drawable bg = c.getBackground();
                if (bg instanceof GradientDrawable) {
                    isMaskOverlay = true;
                }
            }
            if (isMaskOverlay) {
                suppressMaskView(c, suppress);
            } else if (c instanceof ViewGroup) {
                suppressMaskOverlayChildren((ViewGroup) c, suppress, depth + 1);
            }
        }
    }

    private static void suppressMaskView(View mv, boolean suppress) {
        if (mv == null) return;
        clearOrRestoreBg(mv, suppress);
        if (suppress) {
            if (mv.getTag(TAG_ORIG_CHILD_ALPHA) == null) {
                mv.setTag(TAG_ORIG_CHILD_ALPHA, mv.getAlpha());
            }
            if (mv.getTag(TAG_ORIG_MASK_VIS) == null) {
                mv.setTag(TAG_ORIG_MASK_VIS, mv.getVisibility());
            }
            if (mv.getAlpha() != 0f) mv.setAlpha(0f);
            if (mv.getVisibility() != View.INVISIBLE) mv.setVisibility(View.INVISIBLE);
            if (mv instanceof android.widget.ImageView) {
                ((android.widget.ImageView) mv).setImageAlpha(0);
            }
        } else {
            Object origA = mv.getTag(TAG_ORIG_CHILD_ALPHA);
            if (origA instanceof Float) mv.setAlpha((Float) origA);
            Object origV = mv.getTag(TAG_ORIG_MASK_VIS);
            if (origV instanceof Integer) mv.setVisibility((Integer) origV);
            if (mv instanceof android.widget.ImageView) {
                ((android.widget.ImageView) mv).setImageAlpha(255);
            }
        }
    }

    private static void applySmartFullSheetGlass(View sheet, boolean applyBackdropBlur) {
        if (sheet == null) return;
        try {
            clearOrRestoreBg(sheet, sPrefEnabled);
            suppressSmartSheetMask(sheet, sPrefEnabled);
            applyDrawerInkIfChanged(sheet, sPrefEnabled, false);
            Object tcObj = sheet.getTag(TAG_SHEET_TITLE_CONTAINER);
            if (tcObj instanceof View) {
                applyDrawerInkIfChanged((View) tcObj, sPrefEnabled, true);
            }

            if (sSmartSheetColorScrimField != null) {
                Object scrimObj = sSmartSheetColorScrimField.get(sheet);
                if (scrimObj != null) {
                    Field colorF = findFieldSafe(scrimObj.getClass(), "mColor");
                    Field paintF = findFieldSafe(scrimObj.getClass(), "mPaint");
                    if (sPrefEnabled) {
                        if (sheet.getTag(TAG_ORIG_SHEET_SCRIM_COLOR) == null && colorF != null) {
                            try { sheet.setTag(TAG_ORIG_SHEET_SCRIM_COLOR, colorF.getInt(scrimObj)); } catch (Throwable ignored) {}
                        }
                        Context ctx = sheet.getContext();
                        int glassColor = computeSmartSheetScrimColor(ctx, isDarkMode(ctx));
                        try { if (colorF != null) colorF.setInt(scrimObj, glassColor); } catch (Throwable ignored) {}
                        try {
                            if (paintF != null) {
                                Object pObj = paintF.get(scrimObj);
                                if (pObj instanceof Paint) ((Paint) pObj).setColor(glassColor);
                            }
                        } catch (Throwable ignored) {}
                    } else {
                        Object origColor = sheet.getTag(TAG_ORIG_SHEET_SCRIM_COLOR);
                        if (origColor instanceof Integer) {
                            int c = (Integer) origColor;
                            try { if (colorF != null) colorF.setInt(scrimObj, c); } catch (Throwable ignored) {}
                            try {
                                if (paintF != null) {
                                    Object pObj = paintF.get(scrimObj);
                                    if (pObj instanceof Paint) ((Paint) pObj).setColor(c);
                                }
                            } catch (Throwable ignored) {}
                        }
                    }
                }
            }

            if (applyBackdropBlur) {
                setAppsViewBackdropBlur(sPrefEnabled);
            }
            sheet.invalidate();
        } catch (Throwable ignored) {}
    }

    private static void setAppsViewBackdropAlpha(float alpha) {
        View appsView = sAppsViewRef.get();
        if (appsView == null) return;
        try {
            sAppsViewBackdropBlurred = (alpha < 0.999f);
            if (Math.abs(appsView.getAlpha() - alpha) > 0.002f) {
                appsView.setAlpha(alpha);
            }
            synchronized (sSearchComposeViews) {
                for (View cv : sSearchComposeViews) {
                    if (cv != null && cv.getParent() instanceof View) {
                        View p = (View) cv.getParent();
                        if (Math.abs(p.getAlpha() - alpha) > 0.002f) {
                            p.setAlpha(alpha);
                        }
                    }
                }
            }
        } catch (Throwable ignored) {}
    }

    private static void setAppsViewBackdropBlur(boolean enable) {
        if (!enable && !sAppsViewBackdropBlurred) return;
        View appsView = sAppsViewRef.get();
        if (appsView == null) return;
        try {
            if (!enable) {
                sAppsViewBackdropBlurred = false;
                if (Build.VERSION.SDK_INT >= 31) {
                    appsView.setRenderEffect(null);
                }
                appsView.animate().cancel();
                appsView.setAlpha(1.0f);
                synchronized (sSearchComposeViews) {
                    for (View cv : sSearchComposeViews) {
                        if (cv != null && cv.getParent() instanceof View) {
                            View p = (View) cv.getParent();
                            if (Build.VERSION.SDK_INT >= 31) p.setRenderEffect(null);
                            p.animate().cancel();
                            p.setAlpha(1.0f);
                        }
                    }
                }
                return;
            }
            sAppsViewBackdropBlurred = true;
            if (Build.VERSION.SDK_INT >= 31) {
                appsView.setRenderEffect(null);
            }
            appsView.animate().cancel();
            appsView.animate().alpha(0.0f).setDuration(140).start();
            synchronized (sSearchComposeViews) {
                for (View cv : sSearchComposeViews) {
                    if (cv != null && cv.getParent() instanceof View) {
                        View p = (View) cv.getParent();
                        if (Build.VERSION.SDK_INT >= 31) p.setRenderEffect(null);
                        p.animate().cancel();
                        p.animate().alpha(0.0f).setDuration(140).start();
                    }
                }
            }
        } catch (Throwable ignored) {}
    }

    private static int computeSmartSheetScrimColor(Context ctx, boolean isDark) {
        // Slightly deeper translucent tint than the App Drawer scrim for clear focus on the opened folder
        int baseTint = isDark ? 0x5E101016 : 0x64F2F3F7;
        return GlassStyleConfig.adjustTintColor(ctx, baseTint, isDark, GlassStyleConfig.sDrawerOpacity);
    }

    private static int computeDrawerScrimColor(Context ctx, boolean isDark) {
        // Airy Recents-style backdrop scrim over full-depth blurred wallpaper (50% = light Recents tint)
        int baseTint = isDark ? 0x46101014 : 0x4CF2F3F7;
        return GlassStyleConfig.adjustTintColor(ctx, baseTint, isDark, GlassStyleConfig.sDrawerOpacity);
    }

    private static boolean isDarkMode(Context ctx) {
        if (ctx == null || ctx.getResources() == null) return true;
        return HookUtils.isDarkMode(ctx);
    }

    private static Context getControllerContext(Object controller) {
        if (controller == null || sDepthContainerField == null) return null;
        try {
            Object obj = sDepthContainerField.get(controller);
            return (obj instanceof Context) ? (Context) obj : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    /**
     * Returns true when Launcher is currently in, transitioning to, or settled in ALL_APPS
     * (and NOT in OVERVIEW / Recents).
     */
    private static boolean isAllAppsBlurActive(Object controller) {
        if (controller == null || sStateAllApps == null || sDepthContainerField == null || sGetStateManager == null) {
            return false;
        }
        long now = android.os.SystemClock.uptimeMillis();
        if (now - sLastAllAppsActiveUptime < 16L) {
            return sCachedAllAppsActive;
        }
        try {
            Object container = sDepthContainerField.get(controller);
            if (container == null) {
                sCachedAllAppsActive = false;
                sLastAllAppsActiveUptime = now;
                return false;
            }
            Object sm = sGetStateManager.invoke(container);
            if (sm == null) {
                sCachedAllAppsActive = false;
                sLastAllAppsActiveUptime = now;
                return false;
            }
            Object cur = (sGetState != null) ? sGetState.invoke(sm) : null;
            Object target = (sGetTargetState != null) ? sGetTargetState.invoke(sm) : null;
            Object stable = (sGetStableState != null) ? sGetStableState.invoke(sm) : null;
            boolean active;
            if (sStateOverview != null && (cur == sStateOverview || target == sStateOverview)) {
                active = false;
            } else {
                active = (cur == sStateAllApps || target == sStateAllApps || stable == sStateAllApps);
            }
            sCachedAllAppsActive = active;
            sLastAllAppsActiveUptime = now;
            return active;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static boolean isLauncherCurrentlyInAllApps() {
        Object launcher = sLauncherRef.get();
        if (launcher == null || sStateAllApps == null || sGetStateManager == null || sGetState == null) {
            return false;
        }
        try {
            Object sm = sGetStateManager.invoke(launcher);
            if (sm == null) return false;
            return sGetState.invoke(sm) == sStateAllApps;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static void refreshLive() {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            sMainHandler.removeCallbacks(sRefreshLiveRunnable);
            sMainHandler.post(sRefreshLiveRunnable);
            return;
        }
        sDrawerVisualGen++;
        invalidateAllSearchPillSources();
        sLastAllAppsActiveUptime = 0L;
        if (!sComposeSearchBarDetected) {
            sLegacySearchScanDone = false;
        }
        // 0. Release GPU search pill RenderNodes & coordinator cache when disabled, or re-tint drawer drawables live
        try {
            if (!sPrefEnabled) {
                synchronized (sSearchComposeViews) {
                    for (View cv : sSearchComposeViews) {
                        if (cv == null) continue;
                        Object tag = cv.getTag(TAG_KEY_SEARCH_PILL_STATE);
                        if (tag instanceof SearchPillBlurState) {
                            ((SearchPillBlurState) tag).discard();
                        }
                    }
                }
                sMainHandler.removeCallbacks(sSearchFadeStepRunnable);
                sSearchCardCoordPos.clear();
            } else {
                // Force onThemeChanged on cached drawer FrostedBackdropDrawables so live Density / Tint changes apply immediately
                synchronized (sSingleCardDrawables) {
                    for (Drawable d : sSingleCardDrawables.values()) {
                        if (d != null) IconsBlurHook.refreshDrawerFrostedTheme(d);
                    }
                }
                synchronized (sRvPanelDrawables) {
                    for (List<Drawable> list : sRvPanelDrawables.values()) {
                        if (list == null) continue;
                        for (Drawable d : list) {
                            if (d != null) IconsBlurHook.refreshDrawerFrostedTheme(d);
                        }
                    }
                }
            }
        } catch (Throwable ignored) {}

        // 1. Refresh all search bar pills (applies new glass style or restores stock drawable)
        try {
            synchronized (sSearchLayouts) {
                for (View v : sSearchLayouts) {
                    if (v != null) applySearchBarGlass(v);
                }
            }
        } catch (Throwable ignored) {}

        // 2. Refresh ScrimView immediately if currently in AllApps
        try {
            View scrim = sScrimViewRef.get();
            if (scrim != null && isLauncherCurrentlyInAllApps()) {
                Context ctx = scrim.getContext();
                boolean isDark = isDarkMode(ctx);
                int color;
                if (sPrefEnabled) {
                    color = computeDrawerScrimColor(ctx, isDark);
                } else {
                    color = isDark
                            ? (sStockDarkCaptured ? sStockScrimColorDark : 0xFF141416)
                            : (sStockLightCaptured ? sStockScrimColorLight : 0xFFF4F4F6);
                }
                if (sScrimSetColorsMethod != null && sScrimColorsCtor != null) {
                    int fg = isDark ? sStockScrimFgDark : sStockScrimFgLight;
                    sScrimSetColorsMethod.invoke(scrim, sScrimColorsCtor.newInstance(color, fg));
                } else if (sScrimSetBgColorMethod != null) {
                    sScrimSetBgColorMethod.invoke(scrim, color);
                }
                scrim.invalidate();
            }
        } catch (Throwable ignored) {}

        // 3. Refresh AppsContainer & RecyclerView panel paints
        try {
            View appsView = sAppsViewRef.get();
            if (appsView != null) {
                applyContainerGlass(appsView);
                appsView.invalidate();
            }
        } catch (Throwable ignored) {}

        try {
            synchronized (sRecyclerViews) {
                for (View rv : sRecyclerViews) {
                    if (rv != null) {
                        applyRecyclerViewPanelGlass(rv);
                        rv.invalidate();
                    }
                }
            }
        } catch (Throwable ignored) {}

        try {
            synchronized (sPredictionRows) {
                for (View pr : sPredictionRows) {
                    if (pr != null) {
                        applyPredictionRowGlass(pr);
                        pr.invalidate();
                    }
                }
            }
        } catch (Throwable ignored) {}

        try {
            synchronized (sSmartFolderCards) {
                for (View sc : sSmartFolderCards) {
                    if (sc != null) {
                        applySmartFolderCardGlass(sc);
                        sc.invalidate();
                    }
                }
            }
        } catch (Throwable ignored) {}

        try {
            synchronized (sSmartEntranceCards) {
                for (View se : sSmartEntranceCards) {
                    if (se != null) {
                        applySmartEntranceCardGlass(se);
                        se.invalidate();
                    }
                }
            }
        } catch (Throwable ignored) {}

        try {
            boolean anySheetHasSnapshot = false;
            synchronized (sSmartFullSheets) {
                for (View sh : sSmartFullSheets) {
                    if (sh != null && sh.isAttachedToWindow()) {
                        if (!sPrefEnabled) {
                            releaseSmartSheetBackdrop(sh);
                        } else {
                            SmartSheetBackdropState st = getSmartSheetState(sh);
                            if (st == null || !st.captured || st.layer == null || !st.layer.hasDisplayList()) {
                                st = captureSmartSheetBackdrop(sh);
                                if (st != null && st.captured) {
                                    st.backdropAlpha = 1.0f;
                                }
                            } else if (sh.getContext() != null && sh.getContext().getResources() != null) {
                                View av = sAppsViewRef.get();
                                if (av instanceof ViewGroup) {
                                    float d = sh.getContext().getResources().getDisplayMetrics().density;
                                    int um = sh.getContext().getResources().getConfiguration().uiMode
                                            & Configuration.UI_MODE_NIGHT_MASK;
                                    st.layer.setBlurDp(Math.max(0f, GlassStyleConfig.sDrawerBlurDp), d);
                                    st.layer.ensureCaptured((ViewGroup) av, null, null, sh,
                                            0f, 0f, av.getWidth(), av.getHeight(), 0,
                                            false, um, d, sDrawerBlurRecorder);
                                }
                            }
                            if (st != null && st.captured && st.layer != null && st.layer.hasDisplayList()) {
                                anySheetHasSnapshot = true;
                            }
                        }
                        applySmartFullSheetGlass(sh, false);
                    }
                }
            }
            setAppsViewBackdropBlur(sPrefEnabled && anySheetHasSnapshot);
        } catch (Throwable ignored) {}

        try {
            synchronized (sSearchComposeViews) {
                for (View cv : sSearchComposeViews) {
                    if (cv != null) cv.invalidate();
                }
            }
            synchronized (sSearchListComposeViews) {
                for (View cv : sSearchListComposeViews) {
                    if (cv != null) cv.invalidate();
                }
            }
            synchronized (sSuggestItemViews) {
                for (View sv : sSuggestItemViews) {
                    if (sv != null) {
                        applySuggestItemGlass(sv);
                        sv.invalidate();
                    }
                }
            }
        } catch (Throwable ignored) {}

        // 4. Lightweight redraw of App Drawer icon backdrops (without triggering a full workspace/folder rebuild)
        try {
            synchronized (sRecyclerViews) {
                for (View rv : sRecyclerViews) {
                    if (rv instanceof ViewGroup && rv.isAttachedToWindow()) {
                        IconsBlurHook.invalidateDrawerIconsDrawOnly((ViewGroup) rv);
                    }
                }
            }
        } catch (Throwable ignored) {}

        // 5. Re-apply SurfaceFlinger backdrop blur immediately
        try {
            Object dc = sDepthControllerRef.get();
            if (dc != null && sDepthApplyMethod != null) {
                sDepthApplyMethod.invoke(dc);
            }
        } catch (Throwable ignored) {}
    }
}
