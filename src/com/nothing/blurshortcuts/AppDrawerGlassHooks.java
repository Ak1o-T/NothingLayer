package com.nothing.blurshortcuts;

import android.content.Context;
import android.content.res.Configuration;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.View;
import android.view.ViewGroup;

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
 *  - Dedicated toggle: when disabled, restores 100% stock Nothing Launcher appearance live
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
            Collections.newSetFromMap(new WeakHashMap<View, Boolean>());
    private static final Set<View> sRecyclerViews =
            Collections.newSetFromMap(new WeakHashMap<View, Boolean>());
    private static final Set<View> sPredictionRows =
            Collections.newSetFromMap(new WeakHashMap<View, Boolean>());
    private static final Set<View> sSmartFolderCards =
            Collections.newSetFromMap(new WeakHashMap<View, Boolean>());
    private static final Set<View> sSmartEntranceCards =
            Collections.newSetFromMap(new WeakHashMap<View, Boolean>());
    private static final Map<View, List<Drawable>> sRvPanelDrawables =
            Collections.synchronizedMap(new WeakHashMap<View, List<Drawable>>());
    private static final Map<View, Drawable> sSingleCardDrawables =
            Collections.synchronizedMap(new WeakHashMap<View, Drawable>());
    private static final Map<View, Integer> sCardLastUiMode =
            Collections.synchronizedMap(new WeakHashMap<View, Integer>());
    private static final int[] sCardScreenLoc = new int[2];
    private static final RectF sTmpPanelRect = new RectF();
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
    private static Field sEntranceContainerField;
    private static Class<?> sSmartFolderCardCls;
    private static Class<?> sSmartEntranceCardCls;
    private static Method sComputeVertScrollOffset;
    private static volatile float sRestDefaultCardTop = -1f;
    private static Method sScrimSetBgColorMethod;
    private static Method sScrimSetColorsMethod;
    private static Class<?> sScrimColorsCls;
    private static java.lang.reflect.Constructor<?> sScrimColorsCtor;
    private static Method sScrimColorsGetBg;
    private static Method sScrimColorsGetFg;

    private static final class FrostedPillBackgroundDrawable extends Drawable {
        private final WeakReference<View> mTargetRef;
        private Drawable mBackdrop;
        private int mLastUiMode = -1;
        private final int[] mLoc = new int[2];

        FrostedPillBackgroundDrawable(View target) {
            mTargetRef = new WeakReference<>(target);
        }

        @Override
        public void draw(Canvas canvas) {
            View v = mTargetRef.get();
            if (v == null || canvas == null) return;
            Rect b = getBounds();
            int w = b.width();
            int h = b.height();
            if (w < 8 || h < 8) return;
            Context ctx = v.getContext();
            if (ctx == null) return;
            try {
                int uiMode = (ctx.getResources() != null)
                        ? (ctx.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)
                        : Configuration.UI_MODE_NIGHT_YES;
                boolean themeChanged = (mLastUiMode != -1 && mLastUiMode != uiMode);
                mLastUiMode = uiMode;

                if (mBackdrop == null) {
                    mBackdrop = IconsBlurHook.createDrawerFrostedDrawable(ctx, v.getClass().getClassLoader());
                    if (mBackdrop == null) return;
                }
                v.getLocationOnScreen(mLoc);
                float pillRadius = h / 2.0f;
                IconsBlurHook.updateDrawerFrostedDrawable(mBackdrop, mLoc[0] + b.left, mLoc[1] + b.top, pillRadius, themeChanged);
                mBackdrop.setBounds(b);
                mBackdrop.draw(canvas);
            } catch (Throwable ignored) {}
        }

        @Override public void setAlpha(int alpha) { if (mBackdrop != null) mBackdrop.setAlpha(alpha); }
        @Override public void setColorFilter(android.graphics.ColorFilter cf) { if (mBackdrop != null) mBackdrop.setColorFilter(cf); }
        @Override @SuppressWarnings("deprecation") public int getOpacity() { return android.graphics.PixelFormat.TRANSLUCENT; }
    }

    private AppDrawerGlassHooks() {}

    public static boolean isEnabled() {
        return sPrefEnabled;
    }

    public static void updatePrefs(boolean enabled) {
        sPrefEnabled = enabled;
    }

    public static void onVisualPrefsChanged() {
        try {
            new Handler(Looper.getMainLooper()).post(new Runnable() {
                @Override
                public void run() {
                    refreshLive();
                }
            });
        } catch (Throwable ignored) {}
    }

    public static synchronized void initLauncher(ClassLoader cl) {
        if (sInstalled || cl == null) return;
        sInstalled = true;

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
            Class<?> searchLayoutCls = findClassSafe("com.nothing.launcher.allapps.search.NTAppsSearchContainerLayout", cl);
            sSmartFolderCardCls = smartFolderCardCls;
            sSmartEntranceCardCls = smartEntranceCardCls;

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
            if (searchLayoutCls != null) {
                hookSearchContainer(searchLayoutCls);
            }

            Log.i(TAG, "App Drawer frosted glass hooks installed");
        } catch (Throwable t) {
            Log.e(TAG, "initLauncher failed: " + t.getMessage());
        }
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

        // 2. Allow smooth workspace blur during open/close transition when enabled
        XposedBridge.hookAllMethods(allAppsStateCls, "shouldBlurWorkspace", new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                if (!sPrefEnabled) return;
                if (GlassStyleConfig.sDrawerBlurDp > 0) {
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

        // Dynamically update App Drawer icon & panel FrostedBackdropDrawable during swipe open/close at 120 FPS
        XposedBridge.hookAllMethods(transCtrlCls, "setProgress", new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                if (!sPrefEnabled) return;
                View appsView = sAppsViewRef.get();
                if (appsView instanceof ViewGroup && appsView.getVisibility() == View.VISIBLE) {
                    IconsBlurHook.invalidateDrawerIconsDrawOnly((ViewGroup) appsView);
                    synchronized (sRecyclerViews) {
                        for (View rv : sRecyclerViews) {
                            if (rv != null && rv.isAttachedToWindow()) rv.invalidate();
                        }
                    }
                    synchronized (sPredictionRows) {
                        for (View pr : sPredictionRows) {
                            if (pr != null && pr.isAttachedToWindow()) pr.invalidate();
                        }
                    }
                    synchronized (sSmartFolderCards) {
                        for (View sc : sSmartFolderCards) {
                            if (sc != null && sc.isAttachedToWindow()) sc.invalidate();
                        }
                    }
                    synchronized (sSmartEntranceCards) {
                        for (View se : sSmartEntranceCards) {
                            if (se != null && se.isAttachedToWindow()) se.invalidate();
                        }
                    }
                    synchronized (sSearchLayouts) {
                        for (View sl : sSearchLayouts) {
                            if (sl != null && sl.isAttachedToWindow()) sl.invalidate();
                        }
                    }
                }
            }
        });
    }

    private static void hookAppsContainer(Class<?> appsContainerCls, Class<?> launcherAppsContainerCls, Class<?> ntAppsContainerCls) {
        sHeaderPaintField = findFieldSafe(appsContainerCls, "mHeaderPaint");
        sNavBarScrimPaintField = findFieldSafe(appsContainerCls, "mNavBarScrimPaint");
        sBottomSheetBgField = findFieldSafe(appsContainerCls, "mBottomSheetBackground");
        sBottomSheetColorFallbackField = findFieldSafe(appsContainerCls, "mBottomSheetBackgroundColorBlurFallback");
        sBottomSheetColorOverBlurField = findFieldSafe(appsContainerCls, "mBottomSheetBackgroundColorOverBlur");
        sIsDefaultDrawerField = findFieldSafe(appsContainerCls, "mIsDefaultDrawer");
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
                }
            }
        };
        XposedBridge.hookAllMethods(appsContainerCls, "applyHeaderProtection", scrimPaintHook);
        XposedBridge.hookAllMethods(appsContainerCls, "onFinishInflate", scrimPaintHook);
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
                synchronized (sRecyclerViews) {
                    sRecyclerViews.add(rv);
                }
                applyRecyclerViewPanelGlass(rv);
                if (sPrefEnabled && param.args != null && param.args.length > 0 && param.args[0] instanceof Canvas) {
                    drawFolderStylePanels(rv, (Canvas) param.args[0]);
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
                        if (!ntAllAppsRvCls.isInstance(param.thisObject)) return;
                        ViewGroup vg = (ViewGroup) param.thisObject;
                        IconsBlurHook.invalidateDrawerIconsDrawOnly(vg);
                        vg.invalidate();
                        synchronized (sSmartFolderCards) {
                            for (View sc : sSmartFolderCards) {
                                if (sc != null && sc.isAttachedToWindow()) sc.invalidate();
                            }
                        }
                        synchronized (sSmartEntranceCards) {
                            for (View se : sSmartEntranceCards) {
                                if (se != null && se.isAttachedToWindow()) se.invalidate();
                            }
                        }
                        synchronized (sPredictionRows) {
                            for (View pr : sPredictionRows) {
                                if (pr != null && pr.isAttachedToWindow()) pr.invalidate();
                            }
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

    private static void unclipForFloatingSearch(View rv) {
        if (!(rv instanceof ViewGroup)) return;
        ViewGroup vg = (ViewGroup) rv;
        if (vg.getTag(TAG_ORIG_CLIP_PADDING) == null) {
            vg.setTag(TAG_ORIG_CLIP_PADDING, vg.getClipToPadding());
        }
        if (vg.getTag(TAG_ORIG_CLIP_CHILDREN) == null) {
            vg.setTag(TAG_ORIG_CLIP_CHILDREN, vg.getClipChildren());
        }
        vg.setClipToPadding(false);
        vg.setClipChildren(false);
        if (vg.getParent() instanceof ViewGroup) {
            ViewGroup parent = (ViewGroup) vg.getParent();
            if (parent.getTag(TAG_ORIG_CLIP_PADDING) == null) {
                parent.setTag(TAG_ORIG_CLIP_PADDING, parent.getClipToPadding());
            }
            if (parent.getTag(TAG_ORIG_CLIP_CHILDREN) == null) {
                parent.setTag(TAG_ORIG_CLIP_CHILDREN, parent.getClipChildren());
            }
            parent.setClipToPadding(false);
            parent.setClipChildren(false);
        }
    }

    private static void restoreUnclip(View rv) {
        if (!(rv instanceof ViewGroup)) return;
        ViewGroup vg = (ViewGroup) rv;
        Object cp = vg.getTag(TAG_ORIG_CLIP_PADDING);
        if (cp instanceof Boolean) vg.setClipToPadding((Boolean) cp);
        Object cc = vg.getTag(TAG_ORIG_CLIP_CHILDREN);
        if (cc instanceof Boolean) vg.setClipChildren((Boolean) cc);
        if (vg.getParent() instanceof ViewGroup) {
            ViewGroup parent = (ViewGroup) vg.getParent();
            Object pcp = parent.getTag(TAG_ORIG_CLIP_PADDING);
            if (pcp instanceof Boolean) parent.setClipToPadding((Boolean) pcp);
            Object pcc = parent.getTag(TAG_ORIG_CLIP_CHILDREN);
            if (pcc instanceof Boolean) parent.setClipChildren((Boolean) pcc);
        }
    }

    private static boolean isDefaultListMode(View rv) {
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
            sCardLastUiMode.put(rv, uiMode);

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
                for (int i = 0; i < panels.size(); i++) {
                    Object item = panels.get(i);
                    if (!extractPanelRect(item, padL, rvW - padR, sTmpPanelRect)) {
                        continue;
                    }
                    if (sTmpPanelRect.bottom <= 0 || sTmpPanelRect.top >= rvH) continue;
                    float w = sTmpPanelRect.width();
                    float h = sTmpPanelRect.height();
                    if (w < 8f || h < 8f) continue;

                    drawSingleFrostedPanel(rv, ctx, canvas, pool, drawnCount,
                            sTmpPanelRect.left, sTmpPanelRect.top, w, h,
                            rvX + sTmpPanelRect.left, rvY + sTmpPanelRect.top,
                            radius, themeChanged);
                    drawnCount++;
                }
            }

            // In default all-apps list mode (not Smart Drawer!), draw the big frosted card behind the app grid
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

                        // Anchor resting cardTop when at scrollY == 0, then translate smoothly upward 1:1 with scrollY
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
                                    int[] prLoc = new int[2];
                                    pr.getLocationOnScreen(prLoc);
                                    float pl = prLoc[0] - rvX;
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

    // =========================================================================
    // Top 4-icon pinned/predicted card (PredictionRowView)
    // =========================================================================
    private static void hookPredictionRowView(Class<?> predRowCls) {
        sPredBgPaintField = findFieldSafe(predRowCls, "mDefaultDrawerBGPaint");
        sPredBgRadiusField = findFieldSafe(predRowCls, "mDefaultBGRadius");

        XposedBridge.hookAllMethods(predRowCls, "dispatchDraw", new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) {
                if (!(param.thisObject instanceof View)) return;
                View v = (View) param.thisObject;
                synchronized (sPredictionRows) {
                    sPredictionRows.add(v);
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

    // =========================================================================
    // Smart Drawer category cards (SmartFolderIcon: "Соцсети", "Развлечения", ...)
    // =========================================================================
    private static void hookSmartFolderIcon(Class<?> smartFolderCardCls) {
        XposedBridge.hookAllMethods(smartFolderCardCls, "dispatchDraw", new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) {
                if (!(param.thisObject instanceof View)) return;
                View v = (View) param.thisObject;
                synchronized (sSmartFolderCards) {
                    sSmartFolderCards.add(v);
                }
                applySmartFolderCardGlass(v);
                if (sPrefEnabled && param.args != null && param.args.length > 0 && param.args[0] instanceof Canvas) {
                    float density = (v.getContext() != null && v.getContext().getResources() != null)
                            ? v.getContext().getResources().getDisplayMetrics().density : 3.0f;
                    float radius = 24f * density;
                    Object rTag = v.getTag(TAG_SMART_CORNER_RADIUS);
                    if (rTag instanceof Float && (Float) rTag > 0f) {
                        radius = (Float) rTag;
                    }
                    drawSingleViewFrostedCard(v, (Canvas) param.args[0], radius);
                }
            }
        });
    }

    private static void applySmartFolderCardGlass(View v) {
        if (v == null) return;
        try {
            if (sPrefEnabled) {
                Drawable bg = v.getBackground();
                if (bg != null) {
                    if (v.getTag(TAG_ORIG_VIEW_BG) == null) {
                        v.setTag(TAG_ORIG_VIEW_BG, bg);
                        if (bg instanceof GradientDrawable) {
                            try {
                                float cr = ((GradientDrawable) bg).getCornerRadius();
                                if (cr > 0f) v.setTag(TAG_SMART_CORNER_RADIUS, cr);
                            } catch (Throwable ignored) {}
                        }
                    }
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

    // =========================================================================
    // Smart Drawer "Hidden Apps" card (SmartEntranceIcon: "Скрытые")
    // =========================================================================
    private static void hookSmartEntranceIcon(Class<?> smartEntranceCardCls) {
        sEntranceContainerField = findFieldSafe(smartEntranceCardCls, "folderIconContainer");

        XposedBridge.hookAllMethods(smartEntranceCardCls, "dispatchDraw", new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) {
                if (!(param.thisObject instanceof View)) return;
                View v = (View) param.thisObject;
                synchronized (sSmartEntranceCards) {
                    sSmartEntranceCards.add(v);
                }
                applySmartEntranceCardGlass(v);
                if (sPrefEnabled && param.args != null && param.args.length > 0 && param.args[0] instanceof Canvas) {
                    float density = (v.getContext() != null && v.getContext().getResources() != null)
                            ? v.getContext().getResources().getDisplayMetrics().density : 3.0f;
                    float radius = 24f * density;
                    Object rTag = v.getTag(TAG_SMART_CORNER_RADIUS);
                    if (rTag instanceof Float && (Float) rTag > 0f) {
                        radius = (Float) rTag;
                    }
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
                            if (Math.abs(c.getAlpha() - 0.36f) > 0.01f) {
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
            sCardLastUiMode.put(v, uiMode);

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
            Field fFirst = findFieldSafe(c, "first");
            Field fSecond = findFieldSafe(c, "second");
            if (fFirst != null && fSecond != null) {
                Object a = fFirst.get(item);
                Object b = fSecond.get(item);
                if (a instanceof Number && b instanceof Number) {
                    out.set(defaultLeft, ((Number) a).floatValue(),
                            defaultRight, ((Number) b).floatValue());
                    return true;
                }
            }
            Field fL = findFieldSafe(c, "left");
            Field fT = findFieldSafe(c, "top");
            Field fR = findFieldSafe(c, "right");
            Field fB = findFieldSafe(c, "bottom");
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
            if (sPrefEnabled && sHeaderPaintField != null) {
                Object p = sHeaderPaintField.get(container);
                if (p instanceof Paint) {
                    Paint hp = (Paint) p;
                    int a = hp.getAlpha();
                    boolean isDark = isDarkMode(container.getContext());
                    int maxA = isDark ? 0x28 : 0x38;
                    if (a > maxA) {
                        hp.setAlpha(maxA);
                    }
                }
            }
        } catch (Throwable ignored) {}
    }

    private static void hookSearchContainer(Class<?> searchLayoutCls) {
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
        XposedBridge.hookAllMethods(searchLayoutCls, "updateSearchBg", styleHook);
        XposedBridge.hookAllMethods(searchLayoutCls, "onSkinChanged", styleHook);
        XposedBridge.hookAllMethods(searchLayoutCls, "onBauhausThemeChanged", styleHook);
    }

    private static void applySearchBarGlass(View layout) {
        if (layout == null) return;
        try {
            if (!sLoggedSearchTree) {
                sLoggedSearchTree = true;
                StringBuilder sb = new StringBuilder("SearchTree: layout=");
                sb.append(layout.getClass().getSimpleName()).append(" bg=").append(layout.getBackground());
                if (layout.getParent() instanceof View) {
                    View pv = (View) layout.getParent();
                    sb.append(" parent=").append(pv.getClass().getSimpleName()).append(" pBg=").append(pv.getBackground());
                }
                if (layout instanceof ViewGroup) {
                    ViewGroup vg = (ViewGroup) layout;
                    for (int i = 0; i < vg.getChildCount(); i++) {
                        View c = vg.getChildAt(i);
                        if (c != null) {
                            sb.append(" | c").append(i).append("=").append(c.getClass().getSimpleName())
                              .append(" bg=").append(c.getBackground());
                        }
                    }
                }
                Log.i(TAG, sb.toString());
            }

            // Keep outer search container background completely transparent so apps & cards show right behind it
            clearOrRestoreBg(layout, sPrefEnabled);

            if (sSearchRippleViewField != null) {
                Object rvObj = sSearchRippleViewField.get(layout);
                if (rvObj instanceof View) {
                    clearOrRestoreBg((View) rvObj, sPrefEnabled);
                }
            }
            if (sSearchEditTextField != null) {
                Object etObj = sSearchEditTextField.get(layout);
                if (etObj instanceof View) {
                    clearOrRestoreBg((View) etObj, sPrefEnabled);
                }
            }

            View target = null;
            if (sSearchRelativeLayoutField != null) {
                Object obj = sSearchRelativeLayoutField.get(layout);
                if (obj instanceof View) target = (View) obj;
            }
            if (target == null) return;

            Drawable curBg = target.getBackground();
            if (curBg != null && !(curBg instanceof FrostedPillBackgroundDrawable)) {
                if (target.getTag(TAG_ORIG_SEARCH_BG) == null) {
                    target.setTag(TAG_ORIG_SEARCH_BG, curBg);
                }
            }

            if (!sPrefEnabled) {
                Object origObj = target.getTag(TAG_ORIG_SEARCH_BG);
                if (origObj instanceof Drawable && target.getBackground() instanceof FrostedPillBackgroundDrawable) {
                    target.setBackground((Drawable) origObj);
                    target.invalidate();
                }
                return;
            }

            // Set live FrostedBackdropDrawable pill directly as searchRelativeLayout background
            if (!(curBg instanceof FrostedPillBackgroundDrawable)) {
                target.setBackground(new FrostedPillBackgroundDrawable(target));
            }
            GlassStyleConfig.disableForceDark(target);
            target.invalidate();
        } catch (Throwable ignored) {}
    }

    private static void clearOrRestoreBg(View v, boolean clear) {
        if (v == null) return;
        if (clear) {
            Drawable bg = v.getBackground();
            if (bg != null && !(bg instanceof FrostedPillBackgroundDrawable)) {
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

    private static int computeDrawerScrimColor(Context ctx, boolean isDark) {
        // Airy Recents-style backdrop scrim over full-depth blurred wallpaper (50% = light Recents tint)
        int baseTint = isDark ? 0x46101014 : 0x4CF2F3F7;
        return GlassStyleConfig.adjustTintColor(ctx, baseTint, isDark, GlassStyleConfig.sDrawerOpacity);
    }

    private static int computeSearchPillColor(Context ctx, boolean isDark) {
        // Elevated glass pill slightly brighter than the drawer scrim for crisp separation
        if (BlurPrefs.GLASS_TINT_MATERIAL.equals(GlassStyleConfig.sTintMode)) {
            int base = isDark ? 0x48323640 : 0x72FFFFFF;
            return GlassStyleConfig.adjustTintColor(ctx, base, isDark, GlassStyleConfig.sDrawerOpacity);
        }
        int base = isDark ? 0x28FFFFFF : 0x6EFFFFFF;
        int p = Math.max(0, Math.min(100, GlassStyleConfig.sDrawerOpacity));
        float scale = 0.65f + (p / 100.0f) * 0.70f;
        int a = Math.max(0x18, Math.min(0xCC, Math.round(Color.alpha(base) * scale)));
        return Color.argb(a, Color.red(base), Color.green(base), Color.blue(base));
    }

    private static boolean isDarkMode(Context ctx) {
        if (ctx == null || ctx.getResources() == null) return true;
        return (ctx.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)
                == Configuration.UI_MODE_NIGHT_YES;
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
        try {
            Object container = sDepthContainerField.get(controller);
            if (container == null) return false;
            Object sm = sGetStateManager.invoke(container);
            if (sm == null) return false;
            Object cur = (sGetState != null) ? sGetState.invoke(sm) : null;
            Object target = (sGetTargetState != null) ? sGetTargetState.invoke(sm) : null;
            Object stable = (sGetStableState != null) ? sGetStableState.invoke(sm) : null;
            if (sStateOverview != null && (cur == sStateOverview || target == sStateOverview)) {
                return false;
            }
            return cur == sStateAllApps || target == sStateAllApps || stable == sStateAllApps;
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

        // 4. Refresh App Drawer icon backdrops (frosted glass vs stock opaque circle)
        try {
            IconsBlurHook.invalidateAllAppsIcons();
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
