package com.nothing.blurshortcuts;

import android.content.Context;
import android.content.res.Configuration;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.RenderNode;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.LayerDrawable;
import android.graphics.drawable.RippleDrawable;
import android.os.Build;
import android.os.SystemClock;
import android.util.Log;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.view.ViewTreeObserver;
import android.widget.ImageView;
import android.widget.TextView;

import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Collections;
import java.util.Set;
import java.util.WeakHashMap;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;

/**
 * Nothing Launcher Recents / Overview frosted glass hooks:
 * ClearAllButton pill, IconAppChipView app pill, TaskMenuView dropdown, and card dimming removal.
 */
public final class RecentsGlassHooks {

    private static final String TAG = "NothingLayer";

    private static final int TAG_KEY_RECENTS_FROSTED = 0x7e0b9116;
    private static final int TAG_KEY_RECENTS_PREDRAW = 0x7e0b9117;
    private static final int TAG_KEY_SNAPSHOT_BLUR_NODE = 0x7e0b911c;

    private static volatile boolean sPrefRecentsPill = true;
    private static volatile boolean sPrefRecentsMenu = true;
    private static volatile boolean sPrefRecentsClearAll = true;
    private static volatile boolean sPrefRecentsNoMenuDim = true;

    private static final Set<View> sRecentsStyledViews =
            Collections.synchronizedSet(Collections.newSetFromMap(new WeakHashMap<View, Boolean>()));

    private static Method sTaskCornerRadiusGetMethod = null;
    private static boolean sTaskCornerRadiusResolved = false;

    private RecentsGlassHooks() {}

    public static void updatePrefs(boolean pill, boolean menu, boolean clearAll, boolean noMenuDim) {
        sPrefRecentsPill = pill;
        sPrefRecentsMenu = menu;
        sPrefRecentsClearAll = clearAll;
        sPrefRecentsNoMenuDim = noMenuDim;
    }

    public static void invalidateAll() {
        synchronized (sRecentsStyledViews) {
            for (View v : sRecentsStyledViews) {
                if (v != null && v.isAttachedToWindow()) {
                    try { v.invalidate(); } catch (Throwable ignored) {}
                }
            }
        }
    }

    private static volatile int sIdClearAll = -1;
    private static volatile int sIdIconArrow = -1;
    private static volatile int sIdTaskIcon = -1;
    private static final int[] sTmpOverlapHostLoc = new int[2];
    private static final int[] sTmpOverlapChildLoc = new int[2];
    private static final View[] sTmpOverlapBest = new View[1];
    private static final long[] sTmpOverlapBestArea = new long[1];

    public static void initLauncher(ClassLoader cl) {
        // 2. Hook ClearAllButton ("Очистить все" pill)
        try {
            final Class<?> clearAllCls = cl.loadClass("com.android.quickstep.views.ClearAllButton");
            XC_MethodHook clearAllHook = new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) throws Throwable {
                    if (param.thisObject instanceof View) {
                        final View v = (View) param.thisObject;
                        v.setBackgroundTintList(null);
                        attachRecentsFrosted(v, true, 0f, RecentsFrostedDrawable.KIND_CLEAR_ALL);
                        v.post(new Runnable() {
                            @Override
                            public void run() {
                                v.setBackgroundTintList(null);
                                attachRecentsFrosted(v, true, 0f, RecentsFrostedDrawable.KIND_CLEAR_ALL);
                            }
                        });
                    }
                }
            };
            try { XposedBridge.hookAllConstructors(clearAllCls, clearAllHook); } catch (Throwable ignored) {}
            for (Method m : clearAllCls.getDeclaredMethods()) {
                String mn = m.getName();
                if (mn.equals("onLayout") || mn.equals("onRecentsViewScroll") || mn.equals("updateAlpha")
                        || mn.equals("setContentAlpha") || mn.equals("setVisibility") || mn.equals("onAttachedToWindow")
                        || mn.equals("onFinishInflate") || mn.equals("onDraw") || mn.startsWith("update")) {
                    try {
                        m.setAccessible(true);
                        XposedBridge.hookMethod(m, new XC_MethodHook() {
                            @Override
                            protected void afterHookedMethod(MethodHookParam param) throws Throwable {
                                if (param.thisObject instanceof View) {
                                    View v = (View) param.thisObject;
                                    if (!(v.getBackground() instanceof RecentsFrostedDrawable)) {
                                        v.setBackgroundTintList(null);
                                        attachRecentsFrosted(v, true, 0f, RecentsFrostedDrawable.KIND_CLEAR_ALL);
                                    } else if (!Boolean.TRUE.equals(v.getTag(TAG_KEY_RECENTS_PREDRAW))) {
                                        ensureRecentsPreDraw(v);
                                    }
                                }
                            }
                        });
                    } catch (Throwable ignored) {}
                }
            }
            // Also hook LauncherRecentsView.onFinishInflate to catch ClearAllButton right after XML inflation
            // and onGestureAnimationEnd to switch LiveTileView -> TaskThumbnailView snapshot for 4x RenderNode blur
            try {
                Class<?> rvCls = cl.loadClass("com.android.quickstep.views.RecentsView");
                XposedBridge.hookAllMethods(rvCls, "onFinishInflate", new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) throws Throwable {
                        if (param.thisObject instanceof View) {
                            View rv = (View) param.thisObject;
                            Context ctx = rv.getContext();
                            if (ctx != null) {
                                int cid = sIdClearAll;
                                if (cid < 0) {
                                    cid = ctx.getResources().getIdentifier("clear_all", "id", ctx.getPackageName());
                                    sIdClearAll = cid;
                                }
                                if (cid != 0) {
                                    View ca = rv.findViewById(cid);
                                    if (ca != null) {
                                        ca.setBackgroundTintList(null);
                                        attachRecentsFrosted(ca, true, 0f, RecentsFrostedDrawable.KIND_CLEAR_ALL);
                                    }
                                }
                            }
                        }
                    }
                });
                XposedBridge.hookAllMethods(rvCls, "onGestureAnimationEnd", new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) throws Throwable {
                        if (!(sPrefRecentsPill || sPrefRecentsMenu) || !(param.thisObject instanceof View)) return;
                        final View rv = (View) param.thisObject;
                        rv.post(new Runnable() {
                            @Override
                            public void run() {
                                try {
                                    XposedHelpers.callMethod(rv, "switchToScreenshot", new Runnable() {
                                        @Override
                                        public void run() {
                                            synchronized (sRecentsStyledViews) {
                                                for (View v : sRecentsStyledViews) {
                                                    if (v != null && v.isAttachedToWindow()) {
                                                        v.invalidate();
                                                    }
                                                }
                                            }
                                        }
                                    });
                                } catch (Throwable ignored) {}
                            }
                        });
                    }
                });
            } catch (Throwable ignored) {}
            // Note: ClearAllButton inherits setBackground/setBackgroundDrawable from View; late overwrites
            // are caught without a global View hook by ensureRecentsPreDraw and ClearAllButton lifecycle hooks.
            Log.i(TAG, "Hooked ClearAllButton for Recents frosted glass blur");
        } catch (Throwable t) {
            Log.e(TAG, "ClearAllButton hook check: " + t.getMessage());
        }

        // 3. Hook IconAppChipView (Top app pill "[ ▶ YouTube ^ ]")
        try {
            Class<?> chipCls = cl.loadClass("com.android.quickstep.views.IconAppChipView");
            XC_MethodHook chipHook = new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) throws Throwable {
                    if (param.thisObject instanceof View) {
                        View chip = (View) param.thisObject;
                        attachRecentsFrosted(chip, true, 0f, RecentsFrostedDrawable.KIND_PILL);
                        // Remove solid opaque circle behind the expand chevron arrow so it blends seamlessly with frosted glass
                        if (sPrefRecentsPill) {
                            try {
                                Context ctx = chip.getContext();
                                if (ctx != null) {
                                    int arrowId = sIdIconArrow;
                                    if (arrowId < 0) {
                                        arrowId = ctx.getResources().getIdentifier("icon_arrow", "id", ctx.getPackageName());
                                        sIdIconArrow = arrowId;
                                    }
                                    if (arrowId != 0) {
                                        View arrow = chip.findViewById(arrowId);
                                        if (arrow != null && arrow.getBackground() != null) {
                                            arrow.setBackground(null);
                                        }
                                    }
                                }
                            } catch (Throwable ignored) {}
                        }
                    }
                }
            };
            try { XposedBridge.hookAllMethods(chipCls, "onFinishInflate", chipHook); } catch (Throwable ignored) {}
            try { XposedBridge.hookAllMethods(chipCls, "onAttachedToWindow", chipHook); } catch (Throwable ignored) {}
            try { XposedBridge.hookAllMethods(chipCls, "reset", chipHook); } catch (Throwable ignored) {}
            try { XposedBridge.hookAllMethods(chipCls, "setBackground", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) throws Throwable {
                    if (param.args.length > 0 && !(param.args[0] instanceof RecentsFrostedDrawable) && param.thisObject instanceof View) {
                        View v = (View) param.thisObject;
                        RecentsFrostedDrawable rfd = getOrCreateRecentsFrosted(v, true, 0f, param.args[0] instanceof Drawable ? (Drawable) param.args[0] : null, RecentsFrostedDrawable.KIND_PILL);
                        param.args[0] = rfd;
                    }
                }
            }); } catch (Throwable ignored) {}
            Log.i(TAG, "Hooked IconAppChipView for Recents frosted glass blur");
        } catch (Throwable t) {
            Log.e(TAG, "IconAppChipView hook check: " + t.getMessage());
        }

        // 4. Hook TaskMenuView & TaskMenuViewWithArrow (Dropdown menu under top app pill)
        String[] menuClasses = {
                "com.android.quickstep.views.TaskMenuView",
                "com.android.quickstep.views.TaskMenuViewWithArrow"
        };
        for (String clsName : menuClasses) {
            try {
                Class<?> menuCls = cl.loadClass(clsName);
                XC_MethodHook menuHook = new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) throws Throwable {
                        if (param.thisObject instanceof View) {
                            styleTaskMenuView((View) param.thisObject);
                        }
                    }
                };
                try { XposedBridge.hookAllMethods(menuCls, "onFinishInflate", menuHook); } catch (Throwable ignored) {}
                try { XposedBridge.hookAllMethods(menuCls, "onAttachedToWindow", new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) throws Throwable {
                        if (param.thisObject instanceof View) {
                            View mv = (View) param.thisObject;
                            sOpenTaskMenuViews.add(mv);
                            styleTaskMenuView(mv);
                            clearTaskCardDimForMenu(mv);
                        }
                    }
                }); } catch (Throwable ignored) {}
                try { XposedBridge.hookAllMethods(menuCls, "onDetachedFromWindow", new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) throws Throwable {
                        if (param.thisObject instanceof View) {
                            sOpenTaskMenuViews.remove((View) param.thisObject);
                        }
                    }
                }); } catch (Throwable ignored) {}
                try { XposedBridge.hookAllMethods(menuCls, "populateAndShowForTask", new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) throws Throwable {
                        if (param.thisObject instanceof View) {
                            styleTaskMenuView((View) param.thisObject);
                        }
                    }
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) throws Throwable {
                        if (param.thisObject instanceof View) {
                            styleTaskMenuView((View) param.thisObject);
                        }
                    }
                }); } catch (Throwable ignored) {}
                try { XposedBridge.hookAllMethods(menuCls, "addMenuOption", menuHook); } catch (Throwable ignored) {}
                try { XposedBridge.hookAllMethods(menuCls, "addMenuOptions", menuHook); } catch (Throwable ignored) {}
                try { XposedBridge.hookAllMethods(menuCls, "animateOpenOrClosed", new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) throws Throwable {
                        if (param.thisObject instanceof View) {
                            View mv = (View) param.thisObject;
                            styleTaskMenuView(mv);
                            clearTaskCardDimForMenu(mv);
                        }
                    }
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) throws Throwable {
                        if (param.thisObject instanceof View) {
                            View mv = (View) param.thisObject;
                            styleTaskMenuView(mv);
                            clearTaskCardDimForMenu(mv);
                        }
                    }
                }); } catch (Throwable ignored) {}
                Log.i(TAG, "Hooked " + clsName + " for Recents frosted glass blur!");
            } catch (Throwable ignored) {}
        }

        // 5. Suppress card dimming when TaskMenuView opens & invalidate shared RenderNode on thumbnail recycle/state update
        try {
            Class<?> thumbCls = cl.loadClass("com.android.quickstep.task.thumbnail.TaskThumbnailView");
            XposedBridge.hookAllMethods(thumbCls, "updateMenuOpenProgress", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) throws Throwable {
                    if (sPrefRecentsNoMenuDim && param.args.length > 0 && param.args[0] instanceof Float) {
                        param.args[0] = 0.0f;
                    }
                }
            });
            XC_MethodHook invalidateSnapCache = new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) throws Throwable {
                    if (param.thisObject instanceof View) {
                        View sv = (View) param.thisObject;
                        Object tag = sv.getTag(TAG_KEY_SNAPSHOT_BLUR_NODE);
                        if (tag instanceof SnapshotBlurCache) {
                            SnapshotBlurCache c = (SnapshotBlurCache) tag;
                            if (c.node != null && Build.VERSION.SDK_INT >= 29) {
                                c.node.discardDisplayList();
                            }
                        }
                        // Immediately invalidate sibling IconAppChipView so top pill gets blur on Frame 0 when snapshot arrives
                        View tv = findAncestorTaskView(sv);
                        if (tv != null && sv.getContext() != null) {
                            try {
                                int iconId = sIdTaskIcon;
                                if (iconId < 0) {
                                    iconId = sv.getContext().getResources().getIdentifier("icon", "id", sv.getContext().getPackageName());
                                    sIdTaskIcon = iconId;
                                }
                                if (iconId != 0) {
                                    View chip = tv.findViewById(iconId);
                                    if (chip != null) {
                                        Drawable chipBg = chip.getBackground();
                                        if (chipBg instanceof RecentsFrostedDrawable) {
                                            ((RecentsFrostedDrawable) chipBg).invalidateSnapshotState();
                                        }
                                        chip.invalidate();
                                    }
                                }
                            } catch (Throwable ignored) {}
                        }
                        // Also invalidate any open TaskMenuView so dropdown blur refreshes immediately
                        if (!sOpenTaskMenuViews.isEmpty()) {
                            synchronized (sOpenTaskMenuViews) {
                                for (View mv : sOpenTaskMenuViews) {
                                    if (mv != null && mv.isAttachedToWindow()) {
                                        Drawable mbg = mv.getBackground();
                                        if (mbg instanceof RecentsFrostedDrawable) {
                                            ((RecentsFrostedDrawable) mbg).invalidateSnapshotState();
                                        }
                                        mv.invalidate();
                                    }
                                }
                            }
                        }
                    }
                }
            };
            try { XposedBridge.hookAllMethods(thumbCls, "onRecycle", invalidateSnapCache); } catch (Throwable ignored) {}
            try { XposedBridge.hookAllMethods(thumbCls, "setState", invalidateSnapCache); } catch (Throwable ignored) {}
            try { XposedBridge.hookAllMethods(thumbCls, "drawSnapshot", invalidateSnapCache); } catch (Throwable ignored) {}
            try { XposedBridge.hookAllMethods(thumbCls, "setImageMatrix", invalidateSnapCache); } catch (Throwable ignored) {}
            try { XposedBridge.hookAllMethods(thumbCls, "setImageBitmap", invalidateSnapCache); } catch (Throwable ignored) {}
            try { XposedBridge.hookAllMethods(thumbCls, "setImageDrawable", invalidateSnapCache); } catch (Throwable ignored) {}
            try { XposedBridge.hookAllMethods(thumbCls, "setThumbnail", invalidateSnapCache); } catch (Throwable ignored) {}
            Log.i(TAG, "Hooked TaskThumbnailView.updateMenuOpenProgress & snapshot cache invalidation");
        } catch (Throwable ignored) {}
    }

    private static final java.util.Set<View> sOpenTaskMenuViews =
            java.util.Collections.newSetFromMap(new java.util.WeakHashMap<View, Boolean>());

    private static void clearScrimInView(View root) {
        if (root == null) return;
        Context ctx = root.getContext();
        if (ctx == null) return;
        try {
            int scrimId = ctx.getResources().getIdentifier("task_thumbnail_scrim", "id", ctx.getPackageName());
            if (scrimId != 0) {
                View scrim = root.findViewById(scrimId);
                if (scrim != null && scrim.getAlpha() > 0f) {
                    scrim.setAlpha(0f);
                }
            }
        } catch (Throwable ignored) {}
    }

    private static void clearTaskCardDimForMenu(View menuView) {
        if (!sPrefRecentsNoMenuDim || menuView == null) return;
        View tv = resolveTaskViewForMenu(menuView);
        if (tv == null) tv = findOverlappingTaskView(menuView);
        if (tv != null) {
            clearScrimInView(tv);
            try {
                XposedHelpers.callMethod(tv, "setColorTint", 0.0f, 0);
            } catch (Throwable ignored) {}
        }
    }

    private static View resolveTaskViewForMenu(View menuView) {
        if (menuView == null) return null;
        // Direct Kotlin getter in Android 15-17 TaskMenuView
        try {
            Object tv = XposedHelpers.callMethod(menuView, "getTaskView");
            if (tv instanceof View) return (View) tv;
        } catch (Throwable ignored) {}
        try {
            Object tc = XposedHelpers.callMethod(menuView, "getTaskContainer");
            if (tc != null) {
                Object tv = XposedHelpers.callMethod(tc, "getTaskView");
                if (tv instanceof View) return (View) tv;
            }
        } catch (Throwable ignored) {}
        try {
            Object tv = XposedHelpers.getObjectField(menuView, "mTaskView");
            if (tv instanceof View) return (View) tv;
        } catch (Throwable ignored) {}
        try {
            Object tc = XposedHelpers.getObjectField(menuView, "mTaskContainer");
            if (tc != null) {
                Object tv = XposedHelpers.callMethod(tc, "getTaskView");
                if (tv instanceof View) return (View) tv;
            }
        } catch (Throwable ignored) {}
        return null;
    }

    private static View findOverlappingTaskView(View host) {
        if (host == null) return null;
        View root = host.getRootView();
        if (!(root instanceof ViewGroup)) return null;
        sTmpOverlapHostLoc[0] = 0;
        sTmpOverlapHostLoc[1] = 0;
        host.getLocationInWindow(sTmpOverlapHostLoc);
        int hL = sTmpOverlapHostLoc[0];
        int hT = sTmpOverlapHostLoc[1];
        int hR = hL + host.getWidth();
        int hB = hT + host.getHeight();
        if (hR <= hL || hB <= hT) return null;
        sTmpOverlapBest[0] = null;
        sTmpOverlapBestArea[0] = 0L;
        findOverlappingTaskViewRec((ViewGroup) root, hL, hT, hR, hB, sTmpOverlapChildLoc, sTmpOverlapBest, sTmpOverlapBestArea);
        View result = sTmpOverlapBest[0];
        sTmpOverlapBest[0] = null;
        return result;
    }

    private static void findOverlappingTaskViewRec(ViewGroup vg, int hL, int hT, int hR, int hB,
                                                   int[] tmpLoc, View[] best, long[] bestArea) {
        int n = vg.getChildCount();
        for (int i = 0; i < n; i++) {
            View child = vg.getChildAt(i);
            if (child == null || child.getVisibility() != View.VISIBLE) continue;
            if (child.getClass().getName().contains("TaskView")) {
                child.getLocationInWindow(tmpLoc);
                int cL = tmpLoc[0];
                int cT = tmpLoc[1];
                int cR = cL + Math.round(child.getWidth() * child.getScaleX());
                int cB = cT + Math.round(child.getHeight() * child.getScaleY());
                int oW = Math.min(hR, cR) - Math.max(hL, cL);
                int oH = Math.min(hB, cB) - Math.max(hT, cT);
                if (oW > 0 && oH > 0) {
                    long area = (long) oW * (long) oH;
                    if (area > bestArea[0]) {
                        bestArea[0] = area;
                        best[0] = child;
                    }
                }
            } else if (child instanceof ViewGroup) {
                findOverlappingTaskViewRec((ViewGroup) child, hL, hT, hR, hB, tmpLoc, best, bestArea);
            }
        }
    }

    private static View findAncestorTaskView(View v) {
        ViewParent p = (v != null) ? v.getParent() : null;
        while (p instanceof View) {
            if (p.getClass().getName().contains("TaskView")) {
                return (View) p;
            }
            p = p.getParent();
        }
        return null;
    }

    private static void styleTaskMenuView(View menuView) {
        if (menuView == null) return;
        Context ctx = menuView.getContext();
        if (ctx == null) return;
        if (!sPrefRecentsMenu) return;
        float density = ctx.getResources().getDisplayMetrics().density;
        float cardRadius = 24.0f * density;
        try {
            if (!sTaskCornerRadiusResolved) {
                try {
                    Class<?> tcrCls = Class.forName("com.android.quickstep.util.TaskCornerRadius", false, ctx.getClassLoader());
                    Method m = tcrCls.getMethod("get", Context.class);
                    m.setAccessible(true);
                    sTaskCornerRadiusGetMethod = m;
                    sTaskCornerRadiusResolved = true;
                } catch (ClassNotFoundException cnfe) {
                    sTaskCornerRadiusResolved = true;
                } catch (Throwable ignored) {}
            }
            if (sTaskCornerRadiusGetMethod != null) {
                Object rObj = sTaskCornerRadiusGetMethod.invoke(null, ctx);
                if (rObj instanceof Float && ((Float) rObj) > 0f) {
                    cardRadius = (Float) rObj;
                }
            }
        } catch (Throwable ignored) {}

        View optionLayout = null;
        try {
            Object ol = XposedHelpers.callMethod(menuView, "getOptionLayout");
            if (ol instanceof View) optionLayout = (View) ol;
        } catch (Throwable ignored) {}
        if (optionLayout == null) {
            try {
                Object ol = XposedHelpers.getObjectField(menuView, "mOptionLayout");
                if (ol instanceof View) optionLayout = (View) ol;
            } catch (Throwable ignored) {}
        }
        if (optionLayout == null) {
            try {
                int id = ctx.getResources().getIdentifier("menu_option_layout", "id", ctx.getPackageName());
                if (id != 0) optionLayout = menuView.findViewById(id);
            } catch (Throwable ignored) {}
        }

        // Attach frosted glass directly to outer TaskMenuView so RoundedRectRevealOutlineProvider
        // clips the glass cleanly on every reveal frame without double-scaling optionLayout into a square.
        attachRecentsFrosted(menuView, false, cardRadius, RecentsFrostedDrawable.KIND_MENU);
        menuView.setClipToOutline(true);
        Drawable bgCheck = menuView.getBackground();
        if (bgCheck instanceof RecentsFrostedDrawable) {
            View tv = resolveTaskViewForMenu(menuView);
            if (tv != null) {
                ((RecentsFrostedDrawable) bgCheck).setTaskView(tv);
            }
        }

        // Clear any background on inner optionLayout / ScrollView so there is no double plate or square flash
        if (optionLayout != null && optionLayout != menuView) {
            if (optionLayout.getBackground() != null) {
                optionLayout.setBackground(null);
            }
            ViewParent opParent = optionLayout.getParent();
            if (opParent instanceof View && opParent != menuView && ((View) opParent).getBackground() != null) {
                ((View) opParent).setBackground(null);
            }
        }

        // Strip opaque plates from individual option rows inside mOptionLayout while keeping RippleDrawable touch feedback
        View rowsContainer = (optionLayout != null) ? optionLayout : menuView;
        if (rowsContainer instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) rowsContainer;
            int count = vg.getChildCount();
            for (int i = 0; i < count; i++) {
                View child = vg.getChildAt(i);
                if (child == null) continue;
                Drawable bg = child.getBackground();
                if (bg != null && !(bg instanceof RecentsFrostedDrawable)) {
                    if (bg instanceof android.graphics.drawable.RippleDrawable) {
                        android.graphics.drawable.RippleDrawable rd = (android.graphics.drawable.RippleDrawable) bg.mutate();
                        int layers = rd.getNumberOfLayers();
                        for (int li = 0; li < layers; li++) {
                            if (rd.getId(li) != android.R.id.mask) {
                                Drawable layer = rd.getDrawable(li);
                                if (layer != null) layer.setAlpha(0);
                            }
                        }
                        child.setBackground(rd);
                    } else {
                        child.setBackground(null);
                    }
                }
            }
        }
    }

    private static Drawable stripOpaqueRippleContent(android.graphics.drawable.RippleDrawable rd) {
        if (rd == null) return null;
        try {
            android.graphics.drawable.RippleDrawable mutated = (android.graphics.drawable.RippleDrawable) rd.mutate();
            int layers = mutated.getNumberOfLayers();
            for (int li = 0; li < layers; li++) {
                if (mutated.getId(li) != android.R.id.mask) {
                    Drawable layer = mutated.getDrawable(li);
                    if (layer != null) layer.setAlpha(0);
                }
            }
            return mutated;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static RecentsFrostedDrawable getOrCreateRecentsFrosted(View v, boolean isPill, float fixedRadiusPx, Drawable origBg, int kind) {
        if (v != null && v.getContext() != null) {
            XposedInit.ensurePrefsReceiverRegistered(v.getContext());
        }
        Object existing = v.getTag(TAG_KEY_RECENTS_FROSTED);
        if (existing instanceof RecentsFrostedDrawable) {
            RecentsFrostedDrawable rfd = (RecentsFrostedDrawable) existing;
            rfd.setShapeConfig(isPill, fixedRadiusPx, kind);
            synchronized (sRecentsStyledViews) { sRecentsStyledViews.add(v); }
            return rfd;
        }
        Drawable stockCopy = null;
        boolean canMutateOrigForRipple = false;
        if (origBg != null) {
            try {
                Drawable.ConstantState cs = origBg.getConstantState();
                if (cs != null) {
                    stockCopy = cs.newDrawable(v.getResources());
                    canMutateOrigForRipple = true;
                } else {
                    stockCopy = origBg;
                }
            } catch (Throwable ignored) {
                stockCopy = origBg;
            }
        }
        Drawable ripple = null;
        if (canMutateOrigForRipple) {
            if (origBg instanceof android.graphics.drawable.RippleDrawable) {
                ripple = stripOpaqueRippleContent((android.graphics.drawable.RippleDrawable) origBg);
            } else if (origBg instanceof LayerDrawable) {
                LayerDrawable ld = (LayerDrawable) origBg;
                for (int i = 0; i < ld.getNumberOfLayers(); i++) {
                    Drawable l = ld.getDrawable(i);
                    if (l instanceof android.graphics.drawable.RippleDrawable) {
                        ripple = stripOpaqueRippleContent((android.graphics.drawable.RippleDrawable) l);
                        break;
                    }
                }
            }
        }
        RecentsFrostedDrawable rfd = new RecentsFrostedDrawable(v, isPill, fixedRadiusPx, ripple, stockCopy, kind);
        v.setTag(TAG_KEY_RECENTS_FROSTED, rfd);
        synchronized (sRecentsStyledViews) { sRecentsStyledViews.add(v); }
        ensureRecentsPreDraw(v);
        return rfd;
    }

    private static void attachRecentsFrosted(View v, boolean isPill, float fixedRadiusPx, int kind) {
        if (v == null) return;
        Drawable cur = v.getBackground();
        if (cur instanceof RecentsFrostedDrawable) {
            ((RecentsFrostedDrawable) cur).setShapeConfig(isPill, fixedRadiusPx, kind);
            synchronized (sRecentsStyledViews) { sRecentsStyledViews.add(v); }
            ensureRecentsPreDraw(v);
            return;
        }
        RecentsFrostedDrawable rfd = getOrCreateRecentsFrosted(v, isPill, fixedRadiusPx, cur, kind);
        v.setBackground(rfd);
        v.invalidate();
    }

    private static void ensureRecentsPreDraw(final View v) {
        if (v == null || Boolean.TRUE.equals(v.getTag(TAG_KEY_RECENTS_PREDRAW))) return;
        final ViewTreeObserver initialVto = v.getViewTreeObserver();
        if (initialVto == null || !initialVto.isAlive()) return;
        v.setTag(TAG_KEY_RECENTS_PREDRAW, Boolean.TRUE);
        final WeakReference<View> ref = new WeakReference<>(v);
        final int[] loc = new int[2];
        final ViewTreeObserver.OnPreDrawListener listener = new ViewTreeObserver.OnPreDrawListener() {
            private int mLastX = Integer.MIN_VALUE;
            private int mLastY = Integer.MIN_VALUE;
            private int mLastW = -1;
            private int mLastH = -1;
            private int mLastChipR = -1;
            private int mLastChipB = -1;
            private boolean mWasVisible = false;
            private float mLastEffAlpha = -1f;

            @Override
            public boolean onPreDraw() {
                View target = ref.get();
                if (target == null) {
                    if (initialVto.isAlive()) initialVto.removeOnPreDrawListener(this);
                    return true;
                }
                Drawable bg = target.getBackground();
                RecentsFrostedDrawable rfd = (bg instanceof RecentsFrostedDrawable) ? (RecentsFrostedDrawable) bg : null;
                if (rfd == null) {
                    Object tagRfd = target.getTag(TAG_KEY_RECENTS_FROSTED);
                    if (tagRfd instanceof RecentsFrostedDrawable && ((RecentsFrostedDrawable) tagRfd).isClearAllKind()) {
                        rfd = (RecentsFrostedDrawable) tagRfd;
                        target.setBackgroundTintList(null);
                        target.setBackground(rfd);
                    }
                }

                // Compute effective visibility & alpha (including all parent containers + on-screen check)
                // so BackgroundBlurDrawable NEVER gets stuck when ClearAllButton / pill / menu hides or fades out
                float effAlpha = 0f;
                int w = target.getWidth();
                int h = target.getHeight();
                if (target.isAttachedToWindow() && target.isShown() && w > 0 && h > 0) {
                    target.getLocationOnScreen(loc);
                    int screenW = target.getResources().getDisplayMetrics().widthPixels;
                    int screenH = target.getResources().getDisplayMetrics().heightPixels;
                    boolean onScreen = (loc[0] + w > 0 && loc[0] < screenW && loc[1] + h > 0 && loc[1] < screenH);
                    if (onScreen) {
                        effAlpha = target.getAlpha();
                        ViewParent p = target.getParent();
                        while (p instanceof View && effAlpha > 0.01f) {
                            effAlpha *= ((View) p).getAlpha();
                            p = p.getParent();
                        }
                    }
                }

                boolean forceInvalidate = false;
                if (rfd != null) {
                    if (rfd.isClearAllKind()) {
                        rfd.syncWindowBlurAlpha(effAlpha);
                        if (effAlpha <= 0.01f) {
                            mWasVisible = false;
                            return true;
                        }
                        if (!mWasVisible) {
                            mWasVisible = true;
                            forceInvalidate = true;
                        }
                    } else if (!target.isAttachedToWindow() || !target.isShown()) {
                        mWasVisible = false;
                        mLastEffAlpha = 0f;
                        rfd.syncWindowBlurAlpha(0f);
                        rfd.hideWindowBlur();
                        return true;
                    } else {
                        rfd.syncWindowBlurAlpha(effAlpha);
                        if (effAlpha <= 0.01f) {
                            mWasVisible = false;
                            mLastEffAlpha = 0f;
                            return true;
                        }
                        if (!mWasVisible || Math.abs(effAlpha - mLastEffAlpha) > 0.02f) {
                            mWasVisible = true;
                            mLastEffAlpha = effAlpha;
                            forceInvalidate = true;
                        }
                    }
                } else if (effAlpha <= 0.01f) {
                    return true;
                }

                int chipR = -1;
                int chipB = -1;
                if (rfd != null && rfd.isPillKind()) {
                    Rect cr = RecentsFrostedDrawable.getChipBgRect(target);
                    if (cr != null) {
                        chipR = cr.right;
                        chipB = cr.bottom;
                    }
                }

                boolean posChanged = (loc[0] != mLastX || loc[1] != mLastY);
                boolean needsPosInv = (rfd == null || rfd.needsPositionInvalidation());
                if (forceInvalidate || (posChanged && needsPosInv) || w != mLastW || h != mLastH
                        || chipR != mLastChipR || chipB != mLastChipB) {
                    mLastX = loc[0];
                    mLastY = loc[1];
                    mLastW = w;
                    mLastH = h;
                    mLastChipR = chipR;
                    mLastChipB = chipB;
                    target.invalidate();
                } else if (posChanged) {
                    mLastX = loc[0];
                    mLastY = loc[1];
                }
                return true;
            }
        };
        initialVto.addOnPreDrawListener(listener);
        v.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
            @Override
            public void onViewAttachedToWindow(View view) {
                ViewTreeObserver curVto = view.getViewTreeObserver();
                if (curVto != null && curVto.isAlive()) {
                    curVto.removeOnPreDrawListener(listener);
                    curVto.addOnPreDrawListener(listener);
                }
                Drawable bg = view.getBackground();
                if (bg instanceof RecentsFrostedDrawable) {
                    RecentsFrostedDrawable rfd = (RecentsFrostedDrawable) bg;
                    rfd.prewarmWindowBlur(view);
                    if (rfd.isClearAllKind()) {
                        rfd.syncWindowBlurAlpha(view.getAlpha());
                    }
                }
                view.invalidate();
            }
            @Override
            public void onViewDetachedFromWindow(View view) {
                ViewTreeObserver curVto = view.getViewTreeObserver();
                if (curVto != null && curVto.isAlive()) {
                    curVto.removeOnPreDrawListener(listener);
                }
                if (initialVto.isAlive()) {
                    initialVto.removeOnPreDrawListener(listener);
                }
                Drawable bg = view.getBackground();
                if (bg instanceof RecentsFrostedDrawable) {
                    ((RecentsFrostedDrawable) bg).hideWindowBlur();
                }
            }
        });
        GlassStyleConfig.disableForceDark(v);
        if (v.isAttachedToWindow()) {
            Drawable bg = v.getBackground();
            if (bg instanceof RecentsFrostedDrawable) {
                ((RecentsFrostedDrawable) bg).prewarmWindowBlur(v);
            }
        }
    }

    private static final float SNAPSHOT_BLUR_DOWNSCALE = GlassStyleConfig.SNAPSHOT_BLUR_DOWNSCALE;
    private static final float SNAPSHOT_BLUR_UPSCALE = GlassStyleConfig.SNAPSHOT_BLUR_UPSCALE;
    private static final int[] sRecentsBorderColorsDark = GlassStyleConfig.RECENTS_BORDER_COLORS_DARK;
    private static final int[] sRecentsBorderColorsLight = GlassStyleConfig.RECENTS_BORDER_COLORS_LIGHT;
    private static final float[] sRecentsBorderStops = GlassStyleConfig.BORDER_GRADIENT_STOPS;

    private static final class SnapshotBlurCache {
        RenderNode node;
        int w;
        int h;
        float blurPx;
        boolean dark;
        long lastRecordedUptime;
    }

    private static RenderNode getOrRecordSnapshotBlurNode(View snapshotView, float blurPx, boolean isDark) {
        if (snapshotView == null || Build.VERSION.SDK_INT < 31) return null;
        int sw = snapshotView.getWidth();
        int sh = snapshotView.getHeight();
        if (sw <= 0 || sh <= 0) return null;
        // 4x downscaled GPU RenderNode (~64x faster Gaussian blur, full snapshot height so tall TaskMenuView is never clipped)
        int nodeW = Math.max(1, Math.round(sw * SNAPSHOT_BLUR_DOWNSCALE));
        int nodeH = Math.max(1, Math.round(sh * SNAPSHOT_BLUR_DOWNSCALE));
        float scaledBlurPx = Math.max(1.0f, blurPx * SNAPSHOT_BLUR_DOWNSCALE);

        Object tag = snapshotView.getTag(TAG_KEY_SNAPSHOT_BLUR_NODE);
        SnapshotBlurCache cache = (tag instanceof SnapshotBlurCache) ? (SnapshotBlurCache) tag : null;
        if (cache == null) {
            cache = new SnapshotBlurCache();
            cache.node = new RenderNode("RecentsSharedCardBlur");
            snapshotView.setTag(TAG_KEY_SNAPSHOT_BLUR_NODE, cache);
        }

        boolean needConfig = (cache.w != nodeW || cache.h != nodeH || Math.abs(cache.blurPx - scaledBlurPx) > 0.25f);
        if (needConfig) {
            cache.node.setPosition(0, 0, nodeW, nodeH);
            cache.node.setRenderEffect(GlassStyleConfig.createRecentsBlurEffect(scaledBlurPx));
            cache.node.setAlpha(1.0f);
            cache.w = nodeW;
            cache.h = nodeH;
            cache.blurPx = scaledBlurPx;
        }

        if (needConfig || cache.dark != isDark || !cache.node.hasDisplayList()) {
            Canvas rc = cache.node.beginRecording(nodeW, nodeH);
            rc.save();
            rc.drawColor(isDark ? 0xFF1A1A1A : 0xFFF2F2F2);
            rc.scale(SNAPSHOT_BLUR_DOWNSCALE, SNAPSHOT_BLUR_DOWNSCALE);
            snapshotView.draw(rc);
            rc.restore();
            cache.node.endRecording();
            cache.dark = isDark;
            cache.lastRecordedUptime = android.os.SystemClock.uptimeMillis();
        }
        return cache.node;
    }

    /**
     * Hybrid Live Frosted Glass drawable for Recents pills & dropdown menu (matching HUN style):
     * - Over background app snapshots (TaskThumbnailView): shared GPU RenderNode + RenderEffect.createBlurEffect
     *   recorded ONCE in snapshotView's coordinate space and replayed at 120Hz with zero re-recording during
     *   pill expand / menu reveal animations
     * - Over LiveTileView (active playing app/video) or ClearAllButton (wallpaper):
     *   Hardware SurfaceFlinger BackgroundBlurDrawable blurs the live window/wallpaper behind Launcher
     * - Overlaid with Nothing OS tint + AGSL micro-grain + directional specular gradient border.
     * Extends GradientDrawable so any Launcher/Quickstep cast to GradientDrawable stays safe.
     */
    private static class RecentsFrostedDrawable extends GradientDrawable {
        static final int KIND_PILL = 1;
        static final int KIND_MENU = 2;
        static final int KIND_CLEAR_ALL = 3;

        private final WeakReference<View> mHostRef;
        private WeakReference<View> mTaskViewRef;
        private WeakReference<View> mCachedSnapshotRef;
        private WeakReference<View> mCachedLiveTileRef;
        private boolean mIsPill;
        private float mFixedRadiusPx;
        private int mKind;
        private final Drawable mRipple;
        private final Drawable mStockBg;
        private Drawable mBlurDrawable;
        private RenderNode mBlurNode;
        private int mLastRecW = -1, mLastRecH = -1;
        private float mLastBlurPx = -1f;
        private boolean mLastRecDark = false;
        private int mLastSnapId = 0;
        private boolean mHasRecorded = false;
        private boolean mLastUsedWindowBlur = true;
        private int mLastWinBlurR = -1;
        private float mLastWinCornerR = -1f;
        private int mRevealBottom = -1;
        private float mEffAlpha = 1.0f;
        private final android.graphics.Matrix mTmpMatrix = new android.graphics.Matrix();
        private final float[] mCurMatrixVals = new float[9];
        private final float[] mLastMatrixVals = new float[9];
        private final RectF mRectF = new RectF();
        private final Path mPath = new Path();
        private int mPathL = Integer.MIN_VALUE, mPathT = Integer.MIN_VALUE, mPathR = Integer.MIN_VALUE, mPathB = Integer.MIN_VALUE;
        private float mPathRadius = -1f;

        void invalidateSnapshotState() {
            mHasRecorded = false;
            mLastSnapId = 0;
        }

        private void updateCachedPath(int l, int t, int r, int b, float radius) {
            if (l != mPathL || t != mPathT || r != mPathR || b != mPathB || Math.abs(radius - mPathRadius) > 0.1f) {
                mRectF.set(l, t, r, b);
                mPath.reset();
                mPath.addRoundRect(mRectF, radius, radius, Path.Direction.CW);
                mPathL = l;
                mPathT = t;
                mPathR = r;
                mPathB = b;
                mPathRadius = radius;
            }
        }
        private final Paint mTintPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint mBorderPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private LinearGradient mBorderGrad = null;
        private int mGradW = -1, mGradH = -1;
        private boolean mGradDark = false;
        private static volatile int sIdSnapshot = -1;
        private static volatile int sIdLiveTile = -1;
        private static volatile boolean sIdsResolved = false;
        private int mLastWinAlpha = -1;
        private boolean mLastWinVisible = false;
        private static Field sChipBgRectField = null;
        private static boolean sChipBgRectChecked = false;
        private static Field sThumbShaderField = null;
        private static boolean sThumbShaderChecked = false;
        private static Field sBitmapShaderBitmapField = null;
        private static boolean sBitmapShaderBitmapChecked = false;
        private static final java.util.WeakHashMap<Object, float[]> sSnapshotLumaCache = new java.util.WeakHashMap<>();
        private static final java.util.Set<Object> sSnapshotLumaPending =
                java.util.Collections.newSetFromMap(new java.util.WeakHashMap<Object, Boolean>());
        private static java.util.concurrent.ExecutorService sLumaExecutor = null;
        private static volatile float sCachedWallpaperLuma = -1f;
        private static volatile long sCachedWallpaperLumaTs = 0L;

        private Object mLastLumaKey = null;
        private int mLastLumaTintColor = Integer.MIN_VALUE;
        private String mLastLumaTintMode = null;
        private Boolean mLastAdaptiveDarkBg = null;

        private static synchronized java.util.concurrent.ExecutorService getLumaExecutor() {
            if (sLumaExecutor == null) {
                sLumaExecutor = java.util.concurrent.Executors.newSingleThreadExecutor(new java.util.concurrent.ThreadFactory() {
                    @Override
                    public Thread newThread(Runnable r) {
                        Thread t = new Thread(r, "NothingLayer-Luma");
                        t.setDaemon(true);
                        return t;
                    }
                });
            }
            return sLumaExecutor;
        }

        private static android.graphics.Bitmap extractSnapshotBitmap(View snapshot) {
            if (snapshot == null) return null;
            if (!hasThumbnailShader(snapshot) || sThumbShaderField == null) return null;
            try {
                Object shader = sThumbShaderField.get(snapshot);
                if (!(shader instanceof android.graphics.BitmapShader)) return null;
                if (!sBitmapShaderBitmapChecked) {
                    sBitmapShaderBitmapChecked = true;
                    Class<?> c = shader.getClass();
                    while (c != null && c != Object.class) {
                        for (String fn : new String[]{"mBitmap", "bitmap"}) {
                            try {
                                Field f = c.getDeclaredField(fn);
                                f.setAccessible(true);
                                sBitmapShaderBitmapField = f;
                                break;
                            } catch (NoSuchFieldException ignored) {}
                        }
                        if (sBitmapShaderBitmapField != null) break;
                        c = c.getSuperclass();
                    }
                }
                if (sBitmapShaderBitmapField != null) {
                    Object b = sBitmapShaderBitmapField.get(shader);
                    if (b instanceof android.graphics.Bitmap && !((android.graphics.Bitmap) b).isRecycled()) {
                        return (android.graphics.Bitmap) b;
                    }
                }
            } catch (Throwable ignored) {}
            return null;
        }

        private static float[] sampleBitmapBandLuminances(android.graphics.Bitmap bmp) {
            int bw = bmp.getWidth();
            int bh = bmp.getHeight();
            if (bw <= 0 || bh <= 0) return new float[]{0.5f, 0.5f};
            // Index 0: top pill region (x: 12..60%, y: 3..11%)
            // Index 1: dropdown menu region (x: 10..64%, y: 14..41%)
            float pillSum = 0f;
            int pillCount = 0;
            for (int yi = 0; yi < 3; yi++) {
                int y = Math.min(bh - 1, Math.max(0, Math.round(bh * (0.03f + yi * 0.04f))));
                for (int xi = 0; xi < 4; xi++) {
                    int x = Math.min(bw - 1, Math.max(0, Math.round(bw * (0.12f + xi * 0.16f))));
                    int px = bmp.getPixel(x, y);
                    pillSum += (0.2126f * Color.red(px) + 0.7152f * Color.green(px) + 0.0722f * Color.blue(px)) / 255.0f;
                    pillCount++;
                }
            }
            float menuSum = 0f;
            int menuCount = 0;
            for (int yi = 0; yi < 4; yi++) {
                int y = Math.min(bh - 1, Math.max(0, Math.round(bh * (0.14f + yi * 0.09f))));
                for (int xi = 0; xi < 4; xi++) {
                    int x = Math.min(bw - 1, Math.max(0, Math.round(bw * (0.10f + xi * 0.18f))));
                    int px = bmp.getPixel(x, y);
                    menuSum += (0.2126f * Color.red(px) + 0.7152f * Color.green(px) + 0.0722f * Color.blue(px)) / 255.0f;
                    menuCount++;
                }
            }
            return new float[]{
                    pillCount > 0 ? (pillSum / pillCount) : 0.5f,
                    menuCount > 0 ? (menuSum / menuCount) : 0.5f
            };
        }

        private static float colorLuminance(Color c) {
            return 0.2126f * c.red() + 0.7152f * c.green() + 0.0722f * c.blue();
        }

        private static float getWallpaperLuminance(Context ctx) {
            long now = android.os.SystemClock.uptimeMillis();
            if (sCachedWallpaperLuma >= 0f && (now - sCachedWallpaperLumaTs) < 5000L) {
                return sCachedWallpaperLuma;
            }
            float luma = 0.35f;
            try {
                if (ctx != null && Build.VERSION.SDK_INT >= 27) {
                    android.app.WallpaperManager wm = android.app.WallpaperManager.getInstance(ctx);
                    if (wm != null) {
                        android.app.WallpaperColors wc = wm.getWallpaperColors(android.app.WallpaperManager.FLAG_SYSTEM);
                        if (wc != null) {
                            Color primary = wc.getPrimaryColor();
                            Color secondary = wc.getSecondaryColor();
                            Color tertiary = wc.getTertiaryColor();
                            float weighted = 0f;
                            float totalW = 0f;
                            if (primary != null) {
                                weighted += colorLuminance(primary) * 0.55f;
                                totalW += 0.55f;
                            }
                            if (secondary != null) {
                                weighted += colorLuminance(secondary) * 0.30f;
                                totalW += 0.30f;
                            }
                            if (tertiary != null) {
                                weighted += colorLuminance(tertiary) * 0.15f;
                                totalW += 0.15f;
                            }
                            if (totalW > 0f) {
                                luma = weighted / totalW;
                            }
                            if (Build.VERSION.SDK_INT >= 31) {
                                int hints = wc.getColorHints();
                                if ((hints & android.app.WallpaperColors.HINT_SUPPORTS_DARK_TEXT) != 0) {
                                    luma = Math.max(luma, 0.75f);
                                } else if (totalW <= 0f) {
                                    luma = 0.22f;
                                }
                            }
                        }
                    }
                }
            } catch (Throwable ignored) {}
            sCachedWallpaperLuma = luma;
            sCachedWallpaperLumaTs = now;
            return luma;
        }

        private void updateAdaptiveForeground(final View host, final View snapshotView, final int frostedColor, final boolean isDarkTheme) {
            if (host == null) return;
            final Context ctx = host.getContext();
            if (ctx == null) return;

            if (mKind == KIND_CLEAR_ALL) {
                float rawLuma = getWallpaperLuminance(ctx);
                applyAdaptiveColorIfNeeded(host, ctx, rawLuma, frostedColor, false);
                return;
            }

            if (snapshotView == null) {
                float rawLuma = isDarkTheme ? 0.15f : 0.85f;
                applyAdaptiveColorIfNeeded(host, ctx, rawLuma, frostedColor, false);
                return;
            }

            final android.graphics.Bitmap bmp = extractSnapshotBitmap(snapshotView);
            if (bmp == null) return;

            float[] cached;
            synchronized (sSnapshotLumaCache) {
                cached = sSnapshotLumaCache.get(bmp);
            }
            if (cached != null) {
                float rawLuma = (mKind == KIND_MENU) ? cached[1] : cached[0];
                boolean keyChanged = (mLastLumaKey != bmp);
                if (keyChanged || mLastLumaTintColor != frostedColor
                        || !GlassStyleConfig.sTintMode.equals(mLastLumaTintMode)) {
                    mLastLumaKey = bmp;
                    mLastLumaTintColor = frostedColor;
                    mLastLumaTintMode = GlassStyleConfig.sTintMode;
                    applyAdaptiveColorIfNeeded(host, ctx, rawLuma, frostedColor, keyChanged);
                }
                return;
            }

            if (Build.VERSION.SDK_INT < 26 || bmp.getConfig() != android.graphics.Bitmap.Config.HARDWARE) {
                try {
                    float[] lumas = sampleBitmapBandLuminances(bmp);
                    synchronized (sSnapshotLumaCache) {
                        sSnapshotLumaCache.put(bmp, lumas);
                    }
                    mLastLumaKey = bmp;
                    mLastLumaTintColor = frostedColor;
                    mLastLumaTintMode = GlassStyleConfig.sTintMode;
                    applyAdaptiveColorIfNeeded(host, ctx, (mKind == KIND_MENU) ? lumas[1] : lumas[0], frostedColor, true);
                } catch (Throwable ignored) {}
                return;
            }

            // Hardware bitmap: sample once off the UI thread and cache by Bitmap identity
            synchronized (sSnapshotLumaPending) {
                if (!sSnapshotLumaPending.add(bmp)) return;
            }
            final WeakReference<View> hostRef = new WeakReference<>(host);
            getLumaExecutor().execute(new Runnable() {
                @Override
                public void run() {
                    android.graphics.Bitmap sw = null;
                    try {
                        if (bmp.isRecycled()) return;
                        sw = bmp.copy(android.graphics.Bitmap.Config.ARGB_8888, false);
                        if (sw == null) return;
                        final float[] lumas = sampleBitmapBandLuminances(sw);
                        synchronized (sSnapshotLumaCache) {
                            sSnapshotLumaCache.put(bmp, lumas);
                        }
                        final View h = hostRef.get();
                        if (h != null && h.isAttachedToWindow()) {
                            h.post(new Runnable() {
                                @Override
                                public void run() {
                                    Context c = h.getContext();
                                    if (c != null) {
                                        mLastLumaKey = bmp;
                                        mLastLumaTintColor = frostedColor;
                                        mLastLumaTintMode = GlassStyleConfig.sTintMode;
                                        applyAdaptiveColorIfNeeded(h, c, (mKind == KIND_MENU) ? lumas[1] : lumas[0], frostedColor, true);
                                    }
                                }
                            });
                        }
                    } catch (Throwable ignored) {
                    } finally {
                        if (sw != null && !sw.isRecycled()) {
                            try { sw.recycle(); } catch (Throwable ignored) {}
                        }
                        synchronized (sSnapshotLumaPending) {
                            sSnapshotLumaPending.remove(bmp);
                        }
                    }
                }
            });
        }

        private int mLastAppliedFgColor = 0;
        private static int sRecentsArrowId = -1;

        private void applyAdaptiveColorIfNeeded(View host, Context ctx, float rawLuma, int frostedColor, boolean forceReapply) {
            float effLuma = GlassStyleConfig.blendLuminanceWithTint(rawLuma, frostedColor);
            boolean isDarkBg;
            if (mLastAdaptiveDarkBg != null) {
                // Hysteresis to prevent flicker on mid-gray surfaces
                isDarkBg = mLastAdaptiveDarkBg ? (effLuma < 0.52f) : (effLuma < 0.45f);
            } else {
                isDarkBg = (effLuma < 0.48f);
            }
            int fgColor = GlassStyleConfig.getAdaptiveForegroundColor(ctx, isDarkBg);
            if ((mKind == KIND_CLEAR_ALL || !forceReapply)
                    && mLastAdaptiveDarkBg != null && mLastAdaptiveDarkBg.booleanValue() == isDarkBg
                    && mLastAppliedFgColor == fgColor) {
                return;
            }
            mLastAdaptiveDarkBg = isDarkBg;
            mLastAppliedFgColor = fgColor;
            applyAdaptiveForegroundToView(host, mKind, fgColor);
        }

        private static void applyAdaptiveForegroundToView(View host, int kind, int fgColor) {
            if (host == null) return;
            try {
                if (kind == KIND_CLEAR_ALL) {
                    if (host instanceof android.widget.TextView) {
                        android.widget.TextView tv = (android.widget.TextView) host;
                        if (tv.getCurrentTextColor() != fgColor) {
                            tv.setTextColor(fgColor);
                        }
                    }
                    return;
                }
                if (kind == KIND_PILL && host instanceof ViewGroup) {
                    if (sRecentsArrowId < 0) {
                        Context ctx = host.getContext();
                        sRecentsArrowId = (ctx != null)
                                ? ctx.getResources().getIdentifier("icon_arrow", "id", ctx.getPackageName())
                                : 0;
                    }
                    tintRecentsSubtree((ViewGroup) host, fgColor, sRecentsArrowId, true);
                    return;
                }
                if (kind == KIND_MENU && host instanceof ViewGroup) {
                    tintRecentsSubtree((ViewGroup) host, fgColor, 0, false);
                }
            } catch (Throwable ignored) {}
        }

        private static int sCachedCslColorA = 0;
        private static android.content.res.ColorStateList sCachedCslA = null;
        private static int sCachedCslColorB = 0;
        private static android.content.res.ColorStateList sCachedCslB = null;

        private static android.content.res.ColorStateList getCachedColorStateList(int color) {
            if (sCachedCslA != null && sCachedCslColorA == color) return sCachedCslA;
            if (sCachedCslB != null && sCachedCslColorB == color) return sCachedCslB;
            android.content.res.ColorStateList csl = android.content.res.ColorStateList.valueOf(color);
            sCachedCslColorB = sCachedCslColorA;
            sCachedCslB = sCachedCslA;
            sCachedCslColorA = color;
            sCachedCslA = csl;
            return csl;
        }

        private static void tintRecentsSubtree(ViewGroup vg, int fgColor, int onlyImageViewId, boolean skipAppIcon) {
            int n = vg.getChildCount();
            android.content.res.ColorStateList csl = getCachedColorStateList(fgColor);
            for (int i = 0; i < n; i++) {
                View child = vg.getChildAt(i);
                if (child == null) continue;
                if (child instanceof android.widget.TextView) {
                    android.widget.TextView tv = (android.widget.TextView) child;
                    if (tv.getCurrentTextColor() != fgColor) {
                        tv.setTextColor(fgColor);
                    }
                    for (Drawable d : tv.getCompoundDrawables()) {
                        if (d != null) {
                            try { d.mutate().setTint(fgColor); } catch (Throwable ignored) {}
                        }
                    }
                    for (Drawable d : tv.getCompoundDrawablesRelative()) {
                        if (d != null) {
                            try { d.mutate().setTint(fgColor); } catch (Throwable ignored) {}
                        }
                    }
                } else if (child instanceof android.widget.ImageView) {
                    boolean matchArrow = (onlyImageViewId != 0 && child.getId() == onlyImageViewId);
                    if (!matchArrow && skipAppIcon && child.getId() != View.NO_ID) {
                        try {
                            String entry = child.getResources().getResourceEntryName(child.getId());
                            if (entry != null && (entry.contains("arrow") || entry.contains("chevron"))) {
                                matchArrow = true;
                            }
                        } catch (Throwable ignored) {}
                    }
                    if (!skipAppIcon || matchArrow) {
                        android.widget.ImageView iv = (android.widget.ImageView) child;
                        iv.setImageTintList(csl);
                        iv.setColorFilter(fgColor, android.graphics.PorterDuff.Mode.SRC_IN);
                    }
                } else if (child instanceof ViewGroup) {
                    tintRecentsSubtree((ViewGroup) child, fgColor, onlyImageViewId, skipAppIcon);
                } else {
                    // Launcher3 TaskMenuView SystemShortcut icons (and some chevron views) are plain Views with icon in background.
                    // Only tint plain Views whose resource id explicitly identifies an icon/shortcut/arrow/chevron
                    // and whose background is non-stateful (never tint ripples, dividers, or generic views).
                    boolean matchPlainIcon = (onlyImageViewId != 0 && child.getId() == onlyImageViewId);
                    if (!matchPlainIcon && child.getId() != View.NO_ID) {
                        try {
                            String entry = child.getResources().getResourceEntryName(child.getId());
                            if (entry != null) {
                                String lower = entry.toLowerCase(java.util.Locale.US);
                                if (lower.contains("icon") || lower.contains("shortcut")
                                        || lower.contains("arrow") || lower.contains("chevron")) {
                                    matchPlainIcon = true;
                                }
                            }
                        } catch (Throwable ignored) {}
                    }
                    if (matchPlainIcon) {
                        Drawable bg = child.getBackground();
                        if (bg != null && !bg.isStateful()
                                && !(bg instanceof RecentsFrostedDrawable)
                                && !(bg instanceof android.graphics.drawable.ColorDrawable)) {
                            try {
                                child.setBackgroundTintList(csl);
                                bg.mutate().setTint(fgColor);
                            } catch (Throwable ignored) {}
                        }
                    }
                }
            }
        }

        private static boolean hasThumbnailShader(View snapshot) {
            if (snapshot == null) return false;
            if (!sThumbShaderChecked) {
                sThumbShaderChecked = true;
                try {
                    Class<?> c = snapshot.getClass();
                    while (c != null && c != Object.class && c != View.class) {
                        try {
                            Field f = c.getDeclaredField("thumbnailShader");
                            f.setAccessible(true);
                            sThumbShaderField = f;
                            break;
                        } catch (NoSuchFieldException ignored) {}
                        c = c.getSuperclass();
                    }
                } catch (Throwable ignored) {}
            }
            if (sThumbShaderField != null) {
                try {
                    return sThumbShaderField.get(snapshot) != null;
                } catch (Throwable ignored) {}
            }
            return false;
        }

        private static Rect getChipBgRect(View host) {
            if (!sChipBgRectChecked) {
                sChipBgRectChecked = true;
                try {
                    Class<?> c = host.getClass();
                    while (c != null && c != Object.class && c != View.class) {
                        try {
                            Field f = c.getDeclaredField("backgroundRelativeLtrLocation");
                            f.setAccessible(true);
                            sChipBgRectField = f;
                            break;
                        } catch (NoSuchFieldException ignored) {}
                        c = c.getSuperclass();
                    }
                } catch (Throwable ignored) {}
            }
            if (sChipBgRectField != null) {
                try {
                    Object val = sChipBgRectField.get(host);
                    if (val instanceof Rect) {
                        Rect r = (Rect) val;
                        if (r.width() > 0 && r.height() > 0) return r;
                    }
                } catch (Throwable ignored) {}
            }
            return null;
        }

        RecentsFrostedDrawable(View host, boolean isPill, float fixedRadiusPx, Drawable ripple, Drawable stockBg, int kind) {
            super();
            mHostRef = new WeakReference<>(host);
            mIsPill = isPill;
            mFixedRadiusPx = fixedRadiusPx;
            mRipple = ripple;
            mStockBg = stockBg;
            mKind = kind;
            mTintPaint.setStyle(Paint.Style.FILL);
            mBorderPaint.setStyle(Paint.Style.STROKE);
        }

        void setShapeConfig(boolean isPill, float fixedRadiusPx, int kind) {
            mIsPill = isPill;
            mFixedRadiusPx = fixedRadiusPx;
            mKind = kind;
        }

        @Override
        public void getOutline(android.graphics.Outline outline) {
            Rect b = getBounds();
            if (mKind == KIND_PILL) {
                View host = mHostRef.get();
                if (host != null) {
                    Rect chipRect = getChipBgRect(host);
                    if (chipRect != null) b = chipRect;
                }
            }
            int w = b.width();
            int h = b.height();
            if (w > 0 && h > 0) {
                float r = mIsPill ? (Math.min(w, h) / 2.0f) : Math.min(mFixedRadiusPx, Math.min(w, h) / 2.0f);
                outline.setRoundRect(b, r);
                outline.setAlpha(getAlpha() / 255f);
            } else {
                super.getOutline(outline);
            }
        }

        private boolean isBlurEnabled() {
            if (mKind == KIND_PILL) return sPrefRecentsPill;
            if (mKind == KIND_MENU) return sPrefRecentsMenu;
            if (mKind == KIND_CLEAR_ALL) return sPrefRecentsClearAll;
            return true;
        }

        void setTaskView(View taskView) {
            if (taskView != null) {
                View prev = (mTaskViewRef != null) ? mTaskViewRef.get() : null;
                if (prev != taskView) {
                    mTaskViewRef = new WeakReference<>(taskView);
                    mCachedSnapshotRef = null;
                    mCachedLiveTileRef = null;
                    mHasRecorded = false;
                }
            }
        }

        void setRevealBottom(int revealBottom) {
            mRevealBottom = revealBottom;
        }

        void prewarmWindowBlur(View host) {
            // Only ClearAllButton uses SurfaceFlinger BackgroundBlurDrawable
            if (mKind != KIND_CLEAR_ALL || host == null || mBlurDrawable != null || !isBlurEnabled()) return;
            Context ctx = host.getContext();
            if (ctx == null) return;
            Drawable created = HookUtils.createBackgroundBlurDrawable(host, ctx.getClassLoader());
            if (created != null) {
                mBlurDrawable = created;
                float density = ctx.getResources().getDisplayMetrics().density;
                int blurR = Math.round(26.0f * density);
                HookUtils.setBlurRadius(mBlurDrawable, blurR);
                mLastWinBlurR = blurR;
                mLastWinCornerR = -1f;
                mBlurDrawable.setAlpha(0);
                mBlurDrawable.setVisible(false, false);
            }
        }

        boolean isPillKind() {
            return mKind == KIND_PILL;
        }

        boolean isClearAllKind() {
            return mKind == KIND_CLEAR_ALL;
        }

        void syncWindowBlurAlpha(float effAlpha) {
            mEffAlpha = effAlpha;
            if (mBlurDrawable == null) return;
            if (!isBlurEnabled() || effAlpha <= 0.01f || !mLastUsedWindowBlur) {
                hideWindowBlur();
                return;
            }
            int a255 = Math.max(0, Math.min(255, Math.round(effAlpha * getAlpha())));
            if (a255 <= 0) {
                hideWindowBlur();
            } else if (a255 != mLastWinAlpha || !mLastWinVisible) {
                mLastWinAlpha = a255;
                mLastWinVisible = true;
                mBlurDrawable.setAlpha(a255);
                mBlurDrawable.setVisible(true, false);
            }
        }

        boolean needsPositionInvalidation() {
            return mLastUsedWindowBlur || mKind == KIND_CLEAR_ALL;
        }

        @Override
        public Drawable mutate() {
            return this;
        }

        private View findVisibleSnapshotView(View host, Context ctx) {
            View tv = (mTaskViewRef != null) ? mTaskViewRef.get() : null;
            if (tv == null || !tv.isAttachedToWindow()) {
                tv = findAncestorTaskView(host);
                if (tv == null && !mIsPill) {
                    tv = findOverlappingTaskView(host);
                }
                mCachedSnapshotRef = null;
                mCachedLiveTileRef = null;
                if (tv != null) mTaskViewRef = new WeakReference<>(tv);
            }
            if (tv == null) return null;
            if (!sIdsResolved) {
                sIdsResolved = true;
                sIdSnapshot = ctx.getResources().getIdentifier("snapshot", "id", ctx.getPackageName());
                sIdLiveTile = ctx.getResources().getIdentifier("task_thumbnail_live_tile", "id", ctx.getPackageName());
            }
            if (sIdSnapshot <= 0) return null;
            View snapshot = (mCachedSnapshotRef != null) ? mCachedSnapshotRef.get() : null;
            if (snapshot == null || !snapshot.isAttachedToWindow()) {
                snapshot = tv.findViewById(sIdSnapshot);
                if (snapshot != null) mCachedSnapshotRef = new WeakReference<>(snapshot);
            }
            if (snapshot == null
                    || snapshot.getVisibility() != View.VISIBLE
                    || snapshot.getWidth() <= 0 || snapshot.getHeight() <= 0) {
                return null;
            }
            if (sIdLiveTile > 0) {
                View liveTile = (mCachedLiveTileRef != null) ? mCachedLiveTileRef.get() : null;
                if (liveTile == null || !liveTile.isAttachedToWindow()) {
                    liveTile = tv.findViewById(sIdLiveTile);
                    if (liveTile != null) mCachedLiveTileRef = new WeakReference<>(liveTile);
                }
                if (liveTile != null && liveTile.getVisibility() == View.VISIBLE && !hasThumbnailShader(snapshot)) {
                    return null;
                }
            }
            return snapshot;
        }

        private void hideWindowBlur() {
            if (mBlurDrawable != null && (mLastWinVisible || mLastWinAlpha != 0)) {
                mLastWinAlpha = 0;
                mLastWinVisible = false;
                mBlurDrawable.setAlpha(0);
                mBlurDrawable.setVisible(false, false);
            }
        }

        private void discardNode() {
            if (mBlurNode != null && Build.VERSION.SDK_INT >= 29) {
                mBlurNode.discardDisplayList();
            }
            mHasRecorded = false;
        }

        @Override
        public void draw(Canvas canvas) {
            View host = mHostRef.get();
            if (host == null) return;
            Rect b = getBounds();
            if (mKind == KIND_PILL) {
                Rect chipRect = getChipBgRect(host);
                if (chipRect != null) {
                    b = chipRect;
                }
            }
            int w = b.width();
            int h = b.height();
            if (w <= 0 || h <= 0) {
                hideWindowBlur();
                return;
            }

            if (mKind == KIND_CLEAR_ALL && mEffAlpha <= 0.01f && host.isShown() && host.getAlpha() > 0.01f) {
                float computed = host.getAlpha();
                ViewParent p = host.getParent();
                while (p instanceof View && computed > 0.01f) {
                    computed *= ((View) p).getAlpha();
                    p = p.getParent();
                }
                if (computed > 0.01f) {
                    mEffAlpha = computed;
                }
            }

            int alpha255 = getAlpha();
            float combinedAlpha = (alpha255 / 255f) * Math.max(0f, Math.min(1f, mEffAlpha));
            int effAlpha255 = Math.max(0, Math.min(255, Math.round(combinedAlpha * 255f)));
            if (effAlpha255 <= 0 || !host.isShown()) {
                hideWindowBlur();
                return;
            }

            Context ctx = host.getContext();
            if (ctx == null) return;
            float density = ctx.getResources().getDisplayMetrics().density;
            int uiMode = ctx.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK;
            boolean isDark = (uiMode == Configuration.UI_MODE_NIGHT_YES);
            float radius = mIsPill ? (Math.min(w, h) / 2.0f) : Math.min(mFixedRadiusPx, Math.min(w, h) / 2.0f);

            // Live toggle OFF: hide blur and render original stock background immediately
            if (!isBlurEnabled()) {
                hideWindowBlur();
                discardNode();
                if (mStockBg != null) {
                    mStockBg.setBounds(b.left, b.top, b.right, b.bottom);
                    mStockBg.setAlpha(alpha255);
                    mStockBg.draw(canvas);
                } else {
                    mRectF.set(b.left, b.top, b.right, b.bottom);
                    mPath.reset();
                    mPath.addRoundRect(mRectF, radius, radius, Path.Direction.CW);
                    int stockSolid = isDark ? 0xFF2B2B2E : 0xFFF5F5F7;
                    mTintPaint.setColor((stockSolid & 0x00FFFFFF) | (alpha255 << 24));
                    canvas.drawPath(mPath, mTintPaint);
                }
                return;
            }

            // 1. Live blur layer:
            //    (A) 4x downscaled shared GPU RenderNode of actual app snapshot (dynamic blur, 2ms GPU,
            //        automatically clipped by HWUI Outline/revealAnimator from Frame 0)
            //    (B) SurfaceFlinger BackgroundBlurDrawable (for LiveTileView active app & ClearAllButton over wallpaper)
            View snapshotView = findVisibleSnapshotView(host, ctx);
            boolean drewInWindowBlur = false;
            if (snapshotView != null && Build.VERSION.SDK_INT >= 31 && canvas.isHardwareAccelerated()) {
                try {
                    if (!mIsPill && sPrefRecentsNoMenuDim) {
                        clearScrimInView(snapshotView);
                    }
                    hideWindowBlur();
                    float blurPx = GlassStyleConfig.sRecentsBlurDp * density;
                    RenderNode sharedNode = getOrRecordSnapshotBlurNode(snapshotView, blurPx, isDark);
                    if (sharedNode != null) {
                        updateCachedPath(b.left, b.top, b.right, b.bottom, radius);

                        int outerSave = canvas.save();
                        try {
                            canvas.clipPath(mPath);

                            mTmpMatrix.reset();
                            snapshotView.transformMatrixToGlobal(mTmpMatrix);
                            host.transformMatrixToLocal(mTmpMatrix);

                            int saveCount = (alpha255 < 253)
                                    ? canvas.saveLayerAlpha(b.left, b.top, b.right, b.bottom, alpha255)
                                    : canvas.save();
                            canvas.concat(mTmpMatrix);
                            canvas.scale(SNAPSHOT_BLUR_UPSCALE, SNAPSHOT_BLUR_UPSCALE);
                            canvas.drawRenderNode(sharedNode);
                            canvas.restoreToCount(saveCount);

                            // 2. Nothing OS frosted tint
                            int frostedColor = GlassStyleConfig.adjustTintColor(ctx, XposedInit.getFrostedBackdropColor(ctx, isDark), isDark, GlassStyleConfig.sRecentsOpacity);
                            updateAdaptiveForeground(host, snapshotView, frostedColor, isDark);
                            int tintA = Math.round(Color.alpha(frostedColor) * combinedAlpha);
                            if (tintA > 0) {
                                mTintPaint.setColor((frostedColor & 0x00FFFFFF) | (tintA << 24));
                                canvas.drawPath(mPath, mTintPaint);
                            }

                            // 3. Directional specular glass border highlight
                            if (GlassStyleConfig.sRecentsBorder) {
                                if (mBorderGrad == null || mGradW != w || mGradH != h || mGradDark != isDark) {
                                    mBorderGrad = new LinearGradient(
                                            b.left, b.top, b.right, b.bottom,
                                            isDark ? sRecentsBorderColorsDark : sRecentsBorderColorsLight,
                                            sRecentsBorderStops, Shader.TileMode.CLAMP);
                                    mGradW = w;
                                    mGradH = h;
                                    mGradDark = isDark;
                                    mBorderPaint.setShader(mBorderGrad);
                                }
                                float sw = Math.max(1.5f, 1.05f * density);
                                float half = sw * 0.5f;
                                mRectF.set(b.left + half, b.top + half, b.right - half, b.bottom - half);
                                float br = Math.max(0f, radius - half);
                                mBorderPaint.setAlpha(alpha255);
                                mBorderPaint.setStrokeWidth(sw);
                                canvas.drawRoundRect(mRectF, br, br, mBorderPaint);
                            }

                            if (mRipple != null) {
                                try {
                                    mRipple.setBounds(b.left, b.top, b.right, b.bottom);
                                    mRipple.draw(canvas);
                                } catch (Throwable ignored) {}
                            }
                        } finally {
                            canvas.restoreToCount(outerSave);
                        }
                        drewInWindowBlur = true;
                        mLastUsedWindowBlur = false;
                        return;
                    }
                } catch (Throwable ignored) {}
            }

            // (B) Fallback when snapshotView is unavailable:
            //   - ClearAllButton: Hardware SurfaceFlinger BackgroundBlurDrawable (live wallpaper blur + effAlpha auto-hide)
            //   - Active LiveTileView (opened from an app): Pure native HWUI Nothing OS Lucent Frosted Glass
            //     (zero SurfaceFlinger lag/pop-in, exact Outline/revealAnimator clipping from Frame 0)
            if (mKind != KIND_CLEAR_ALL) {
                hideWindowBlur();
                mLastUsedWindowBlur = false;
                updateCachedPath(b.left, b.top, b.right, b.bottom, radius);

                canvas.save();
                canvas.clipPath(mPath);

                // Frosted translucent Lucent plate derived from notification tone (matches both Light & Dark themes)
                int baseGlass = GlassStyleConfig.adjustTintColor(ctx,
                        (XposedInit.getFrostedBackdropColor(ctx, isDark) & 0x00FFFFFF) | (isDark ? 0xCC000000 : 0xD2000000),
                        isDark, GlassStyleConfig.sRecentsOpacity);
                int tintA = Math.round(Color.alpha(baseGlass) * combinedAlpha);
                if (tintA > 0) {
                    mTintPaint.setColor((baseGlass & 0x00FFFFFF) | (tintA << 24));
                    canvas.drawPath(mPath, mTintPaint);
                }

                // Directional specular glass border highlight
                if (GlassStyleConfig.sRecentsBorder) {
                    if (mBorderGrad == null || mGradW != w || mGradH != h || mGradDark != isDark) {
                        mBorderGrad = new LinearGradient(
                                b.left, b.top, b.right, b.bottom,
                                isDark ? sRecentsBorderColorsDark : sRecentsBorderColorsLight,
                                sRecentsBorderStops, Shader.TileMode.CLAMP);
                        mGradW = w;
                        mGradH = h;
                        mGradDark = isDark;
                        mBorderPaint.setShader(mBorderGrad);
                    }
                    float sw = Math.max(1.5f, 1.05f * density);
                    float half = sw * 0.5f;
                    mRectF.set(b.left + half, b.top + half, b.right - half, b.bottom - half);
                    float br = Math.max(0f, radius - half);
                    mBorderPaint.setAlpha(alpha255);
                    mBorderPaint.setStrokeWidth(sw);
                    canvas.drawRoundRect(mRectF, br, br, mBorderPaint);
                }

                if (mRipple != null) {
                    try {
                        mRipple.setBounds(b.left, b.top, b.right, b.bottom);
                        mRipple.draw(canvas);
                    } catch (Throwable ignored) {}
                }
                canvas.restore();
                return;
            }

            // (C) SurfaceFlinger BackgroundBlurDrawable path (ClearAllButton over live wallpaper)
            mLastUsedWindowBlur = true;
            int drawBot = b.bottom;
            int drawH = drawBot - b.top;
            int winAlpha = Math.max(0, Math.min(255, Math.round(alpha255 * mEffAlpha)));
            if (drawH <= 2 || winAlpha <= 2) {
                hideWindowBlur();
                return;
            }
            float drawAlphaF = combinedAlpha;
            float drawRadius = Math.min(w, drawH) / 2.0f;

            updateCachedPath(b.left, b.top, b.right, drawBot, drawRadius);

            canvas.save();
            canvas.clipPath(mPath);

            if (mBlurDrawable == null) {
                Drawable created = HookUtils.createBackgroundBlurDrawable(host, ctx.getClassLoader());
                if (created != null) {
                    mBlurDrawable = created;
                    mLastWinBlurR = -1;
                    mLastWinCornerR = -1f;
                }
            }
            if (mBlurDrawable != null) {
                int blurR = Math.round(GlassStyleConfig.sRecentsBlurDp * density);
                if (blurR != mLastWinBlurR) {
                    HookUtils.setBlurRadius(mBlurDrawable, blurR);
                    mLastWinBlurR = blurR;
                }
                if (Math.abs(drawRadius - mLastWinCornerR) > 0.25f) {
                    HookUtils.setBlurCornerRadius(mBlurDrawable, drawRadius);
                    mLastWinCornerR = drawRadius;
                }
                mBlurDrawable.setBounds(b.left, b.top, b.right, drawBot);
                mBlurDrawable.setAlpha(winAlpha);
                mBlurDrawable.setVisible(true, false);
                mBlurDrawable.draw(canvas);
            }

            // 2. Nothing OS frosted tint (compensated for raw wallpaper punch-through on ClearAllButton)
            int baseClear = XposedInit.getFrostedBackdropColor(ctx, isDark);
            int targetAlpha = isDark ? 0x7A : 0x64;
            int compensated = (baseClear & 0x00FFFFFF) | (Math.max(Color.alpha(baseClear), targetAlpha) << 24);
            int frostedColor = GlassStyleConfig.adjustTintColor(ctx, compensated, isDark, GlassStyleConfig.sRecentsOpacity);
            updateAdaptiveForeground(host, null, frostedColor, isDark);
            int tintA = Math.round(Color.alpha(frostedColor) * drawAlphaF);
            if (tintA > 0) {
                mTintPaint.setColor((frostedColor & 0x00FFFFFF) | (tintA << 24));
                canvas.drawPath(mPath, mTintPaint);
            }

            // 3. Directional specular glass border highlight
            if (GlassStyleConfig.sRecentsBorder) {
                if (mBorderGrad == null || mGradW != w || mGradH != drawH || mGradDark != isDark) {
                    mBorderGrad = new LinearGradient(
                            b.left, b.top, b.right, drawBot,
                            isDark ? sRecentsBorderColorsDark : sRecentsBorderColorsLight,
                            sRecentsBorderStops, Shader.TileMode.CLAMP);
                    mGradW = w;
                    mGradH = drawH;
                    mGradDark = isDark;
                    mBorderPaint.setShader(mBorderGrad);
                }
                float sw = Math.max(1.5f, 1.05f * density);
                float half = sw * 0.5f;
                mRectF.set(b.left + half, b.top + half, b.right - half, drawBot - half);
                float br = Math.max(0f, drawRadius - half);
                mBorderPaint.setAlpha(winAlpha);
                mBorderPaint.setStrokeWidth(sw);
                canvas.drawRoundRect(mRectF, br, br, mBorderPaint);
            }

            // 5. Preserved RippleDrawable touch feedback
            if (mRipple != null) {
                try {
                    mRipple.setBounds(b.left, b.top, b.right, b.bottom);
                    mRipple.draw(canvas);
                } catch (Throwable ignored) {}
            }

            canvas.restore();
        }
    }
}
