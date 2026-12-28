package com.nothing.blurshortcuts;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.TimeInterpolator;
import android.animation.ValueAnimator;
import android.app.Activity;
import android.content.Context;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.RecordingCanvas;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.RenderEffect;
import android.graphics.RenderNode;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.RippleDrawable;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.animation.Interpolator;
import android.widget.ImageView;
import android.widget.TextView;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;

import static com.nothing.blurshortcuts.HookUtils.easeOutExpo;
import static com.nothing.blurshortcuts.HookUtils.findClassSafe;
import static com.nothing.blurshortcuts.HookUtils.findFieldSafe;

/**
 * Nothing Launcher UX & Gesture hooks (Stage 1 - no DexKit):
 *  - 27. App drawer back gesture (no predictive-back shrink, light 0.96 home pull-back, 300ms easeOutExpo close)
 *  - 28. One-handed reach (swipe up from left/right screen edge on home screen to gather icons toward thumb)
 */
public final class LauncherUxHooks {
    private static final String TAG = "NothingBlurLauncherUX";

    private static volatile boolean sPrefDrawerBack = true;
    private static volatile boolean sPrefThumbReach = true;
    private static volatile boolean sPrefHomeMenuBlur = true;
    private static volatile boolean sPrefIconPopupBlur = true;

    private static boolean sInstalled = false;

    private LauncherUxHooks() {}

    public static void updatePrefs(boolean drawerBack, boolean thumbReach,
                                   boolean homeMenuBlur, boolean iconPopupBlur) {
        sPrefDrawerBack = drawerBack;
        sPrefThumbReach = thumbReach;
        sPrefHomeMenuBlur = homeMenuBlur;
        sPrefIconPopupBlur = iconPopupBlur;
    }

    public static synchronized void initLauncher(ClassLoader cl) {
        if (sInstalled || cl == null) return;
        sInstalled = true;

        installDrawerBack(cl);
        installThumbReach(cl);
        installHomeMenuBlur(cl);
    }

    // 27. App Drawer Back Gesture
    private static final long DRAWER_CLOSE_MS = 300L;
    private static final float DRAWER_PULLBACK_SCALE = 0.96f;
    private static final int ANIM_VERTICAL_PROGRESS = 0;
    private static final int ANIM_WORKSPACE_FADE = 3;
    private static final int ANIM_ALL_APPS_FADE = 10;
    private static final int ANIM_SCRIM_FADE = 11;
    private static final int ANIM_DEPTH = 13;
    private static final int ANIM_HOTSEAT_FADE = 16;

    private static boolean sInDrawerBack = false;
    private static boolean sInHomePullback = false;
    private static Object sPullbackScaleObj = null;

    private static void installDrawerBack(ClassLoader cl) {
        try {
            Class<?> stateCls = findClassSafe("com.android.launcher3.LauncherState", cl);
            Class<?> ctrlCls = findClassSafe("com.android.launcher3.allapps.AllAppsTransitionController", cl);
            if (stateCls == null || ctrlCls == null) return;

            Method onBackProgressed = ctrlCls.getDeclaredMethod("onBackProgressed", stateCls, float.class);
            XposedBridge.hookMethod(onBackProgressed, new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    if (sPrefDrawerBack) param.setResult(null);
                }
            });

            // Lighter home pull-back scale (0.96 easeOutExpo)
            try {
                Class<?> touchCls = findClassSafe("com.android.launcher3.uioverrides.touchcontrollers.NavBarToHomeTouchController", cl);
                Class<?> animFloatCls = findClassSafe("com.android.launcher3.anim.AnimatedFloat", cl);
                Class<?> pendingCls = findClassSafe("com.android.launcher3.anim.PendingAnimation", cl);
                if (touchCls != null && animFloatCls != null && pendingCls != null) {
                    Method getAllAppScale = ctrlCls.getDeclaredMethod("getAllAppScale");
                    XposedBridge.hookMethod(getAllAppScale, new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            if (sInHomePullback) sPullbackScaleObj = param.getResult();
                        }
                    });
                    Method addAnimFloat = pendingCls.getDeclaredMethod("addAnimatedFloat",
                            animFloatCls, float.class, float.class, TimeInterpolator.class);
                    XposedBridge.hookMethod(addAnimFloat, new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            if (!sPrefDrawerBack || !sInHomePullback || sPullbackScaleObj == null) return;
                            if (param.args[0] == sPullbackScaleObj) {
                                param.args[2] = DRAWER_PULLBACK_SCALE;
                                param.args[3] = new TimeInterpolator() {
                                    @Override public float getInterpolation(float t) { return easeOutExpo(t); }
                                };
                            }
                        }
                    });
                    Method initCurAnim = touchCls.getDeclaredMethod("initCurrentAnimation");
                    XposedBridge.hookMethod(initCurAnim, new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            sInHomePullback = true;
                        }
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            sInHomePullback = false;
                            sPullbackScaleObj = null;
                        }
                    });
                }
            } catch (Throwable ignored) {}

            // Quick 300ms easeOutExpo close on back invoked
            try {
                Class<?> launcherCls = findClassSafe("com.android.launcher3.Launcher", cl);
                Class<?> allAppsStateCls = findClassSafe("com.android.launcher3.uioverrides.states.AllAppsState", cl);
                Class<?> configCls = findClassSafe("com.android.launcher3.states.StateAnimationConfig", cl);
                Class<?> swipeCls = findClassSafe("com.android.launcher3.touch.AllAppsSwipeController", cl);
                if (launcherCls != null && allAppsStateCls != null && configCls != null && swipeCls != null) {
                    Method onBackInvoked = allAppsStateCls.getDeclaredMethod("onBackInvoked", launcherCls);
                    XposedBridge.hookMethod(onBackInvoked, new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            if (sPrefDrawerBack) sInDrawerBack = true;
                        }
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            sInDrawerBack = false;
                        }
                    });

                    final Field durF = configCls.getField("duration");
                    final Field interpF = findFieldSafe(configCls, "mInterpolators");
                    for (Method m : swipeCls.getDeclaredMethods()) {
                        if ("applyAllAppsToNormalConfig".equals(m.getName())) {
                            XposedBridge.hookMethod(m, new XC_MethodHook() {
                                @Override
                                protected void afterHookedMethod(MethodHookParam param) {
                                    if (!sPrefDrawerBack || !sInDrawerBack || interpF == null) return;
                                    try {
                                        Object cfg = param.args[1];
                                        Interpolator[] slots = (Interpolator[]) interpF.get(cfg);
                                        if (slots == null) return;
                                        Interpolator linear = new Interpolator() {
                                            @Override public float getInterpolation(float t) { return t; }
                                        };
                                        Interpolator secondHalf = new Interpolator() {
                                            @Override public float getInterpolation(float t) { return Math.max(0f, 2f * t - 1f); }
                                        };
                                        if (slots.length > ANIM_HOTSEAT_FADE) {
                                            slots[ANIM_DEPTH] = linear;
                                            slots[ANIM_ALL_APPS_FADE] = linear;
                                            slots[ANIM_SCRIM_FADE] = linear;
                                            slots[ANIM_WORKSPACE_FADE] = secondHalf;
                                            slots[ANIM_HOTSEAT_FADE] = secondHalf;
                                        }
                                        for (int i = 0; i < slots.length; i++) {
                                            final Interpolator orig = slots[i];
                                            if (orig == null) continue;
                                            if (i == ANIM_VERTICAL_PROGRESS) {
                                                slots[i] = new Interpolator() {
                                                    @Override public float getInterpolation(float t) { return easeOutExpo(t); }
                                                };
                                            } else {
                                                slots[i] = new Interpolator() {
                                                    @Override public float getInterpolation(float t) {
                                                        return orig.getInterpolation(easeOutExpo(t));
                                                    }
                                                };
                                            }
                                        }
                                        durF.setLong(cfg, DRAWER_CLOSE_MS);
                                    } catch (Throwable ignored) {}
                                }
                            });
                        }
                    }
                }
            } catch (Throwable ignored) {}

            Log.i(TAG, "App drawer back gesture hook installed");
        } catch (Throwable t) {
            Log.e(TAG, "installDrawerBack failed: " + t.getMessage());
        }
    }

    // 28. One-Handed Reach (ThumbReach)
    private static final float TR_EDGE_DP = 36f;
    private static final float TR_TRIGGER_DP = 14f;
    private static final float TR_BOTTOM_EXCLUDE_DP = 72f;
    private static final long TR_HOLD_MS = 280L;
    private static final float TR_ICON_SCALE = 0.82f;
    private static final float TR_GAP_DP = 4f;
    private static final float TR_EDGE_MARGIN_DP = 16f;
    private static final float TR_PICK_SCALE = 1.15f;
    private static final long TR_GATHER_MS = 380L;
    private static final long TR_RESTORE_MS = 320L;

    private static final int MODE_IDLE = 0;
    private static final int MODE_PENDING = 1;
    private static final int MODE_PASS = 2;
    private static final int MODE_ACTIVE = 3;

    private static final class ReachItem {
        final View view;
        final boolean icon;
        final float tx, ty, sx, sy, alpha;
        final View label;
        final float labelVisibility;
        final float pivotX, pivotY;
        float size, px, py, ox, oy, dx, dy, cx, cy, hl;
        ValueAnimator hlAnim;

        ReachItem(View view, boolean icon, View label, float labelVis) {
            this.view = view;
            this.icon = icon;
            this.tx = view.getTranslationX();
            this.ty = view.getTranslationY();
            this.sx = view.getScaleX();
            this.sy = view.getScaleY();
            this.alpha = view.getAlpha();
            this.label = label;
            this.labelVisibility = labelVis;
            this.pivotX = view.getPivotX();
            this.pivotY = view.getPivotY();
        }
    }

    private static final class ClippedGroup {
        final ViewGroup group;
        final boolean clipChildren;
        final boolean clipToPadding;

        ClippedGroup(ViewGroup g) {
            this.group = g;
            this.clipChildren = g.getClipChildren();
            this.clipToPadding = g.getClipToPadding();
        }
    }

    private static int sMode = MODE_IDLE;
    private static MotionEvent sHeld = null;
    private static List<ReachItem> sItems = Collections.emptyList();
    private static final List<ClippedGroup> sClipped = new ArrayList<>();
    private static float sProgress = 0f;
    private static ValueAnimator sGatherAnim = null;
    private static ReachItem sPicked = null;
    private static boolean sFromLeft = false;
    private static float sPickRadius = 0f;
    private static boolean sReplaying = false;
    private static Runnable sPendingReplay = null;
    private static Runnable sPendingRestore = null;
    private static Handler sMainHandler = null;

    // Cached reflection for ThumbReach
    private static Class<?> sBubbleTextCls;
    private static Class<?> sFolderIconCls;
    private static Method sGetWorkspace;
    private static Method sGetHotseat;
    private static Method sGetCurrentPage;
    private static Method sGetPageAt;
    private static Method sIsPageInTransition;
    private static Method sGetShortcuts;
    private static Method sSetTextVis;
    private static Method sGetTextVis;
    private static Method sGetFolderName;
    private static Object sNormalState;
    private static Method sGetStateManager;
    private static Method sGetState;
    private static Method sGetTopOpenView;
    private static Method sGetDragController;
    private static Method sIsDragging;

    private static Handler mainHandler() {
        if (sMainHandler == null) sMainHandler = new Handler(Looper.getMainLooper());
        return sMainHandler;
    }

    private static void installThumbReach(ClassLoader cl) {
        try {
            Class<?> launcherCls = findClassSafe("com.android.launcher3.Launcher", cl);
            sBubbleTextCls = findClassSafe("com.android.launcher3.BubbleTextView", cl);
            sFolderIconCls = findClassSafe("com.android.launcher3.folder.BaseFolderIcon", cl);
            Class<?> pagedCls = findClassSafe("com.android.launcher3.PagedView", cl);
            Class<?> cellLayoutCls = findClassSafe("com.android.launcher3.CellLayout", cl);
            if (launcherCls == null || sBubbleTextCls == null || pagedCls == null || cellLayoutCls == null) return;

            sGetWorkspace = launcherCls.getMethod("getWorkspace");
            sGetHotseat = launcherCls.getMethod("getHotseat");
            sGetCurrentPage = pagedCls.getMethod("getCurrentPage");
            sGetPageAt = pagedCls.getMethod("getPageAt", int.class);
            try { sIsPageInTransition = pagedCls.getMethod("isPageInTransition"); } catch (Throwable ignored) {}
            sGetShortcuts = cellLayoutCls.getMethod("getShortcutsAndWidgets");
            try { sSetTextVis = sBubbleTextCls.getMethod("setContainerTextVisibility", boolean.class); } catch (Throwable ignored) {}
            try { sGetTextVis = sBubbleTextCls.getMethod("getTextContainerVisibility"); } catch (Throwable ignored) {}
            if (sFolderIconCls != null) {
                try { sGetFolderName = sFolderIconCls.getMethod("getFolderName"); } catch (Throwable ignored) {}
            }
            try {
                Class<?> stateCls = findClassSafe("com.android.launcher3.LauncherState", cl);
                if (stateCls != null) sNormalState = stateCls.getField("NORMAL").get(null);
                sGetStateManager = launcherCls.getMethod("getStateManager");
                sGetState = sGetStateManager.getReturnType().getMethod("getState");
            } catch (Throwable ignored) {}
            try {
                Class<?> floatingCls = findClassSafe("com.android.launcher3.AbstractFloatingView", cl);
                if (floatingCls != null) {
                    for (Method m : floatingCls.getMethods()) {
                        if ("getTopOpenView".equals(m.getName()) && m.getParameterTypes().length == 1) {
                            sGetTopOpenView = m;
                            break;
                        }
                    }
                }
            } catch (Throwable ignored) {}
            try {
                sGetDragController = launcherCls.getMethod("getDragController");
                sIsDragging = sGetDragController.getReturnType().getMethod("isDragging");
            } catch (Throwable ignored) {}

            Method dispatchTouch = launcherCls.getDeclaredMethod("dispatchTouchEvent", MotionEvent.class);
            XposedBridge.hookMethod(dispatchTouch, new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    if (sReplaying) return;
                    if (!sPrefThumbReach) {
                        if (sMode != MODE_IDLE || !sItems.isEmpty()) resetThumbReach();
                        return;
                    }
                    Activity activity = (Activity) param.thisObject;
                    MotionEvent ev = (MotionEvent) param.args[0];
                    if (activity == null || ev == null) return;
                    try {
                        Boolean handled = onThumbTouch(activity, ev);
                        if (handled != null) {
                            param.setResult(handled);
                        }
                    } catch (Throwable t) {
                        resetThumbReach();
                    }
                }
            });
            Log.i(TAG, "One-handed thumb reach hook installed");
        } catch (Throwable t) {
            Log.e(TAG, "installThumbReach failed: " + t.getMessage());
        }
    }

    private static boolean dispatchThrough(Activity activity, MotionEvent e) {
        sReplaying = true;
        try {
            return activity.dispatchTouchEvent(e);
        } finally {
            sReplaying = false;
        }
    }

    private static Boolean onThumbTouch(final Activity activity, MotionEvent ev) {
        float density = activity.getResources().getDisplayMetrics().density;
        int action = ev.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            cancelPendingReplay();
            cancelPendingRestore();
            if (sMode == MODE_ACTIVE) return Boolean.TRUE;
            sMode = MODE_IDLE;
            int w = activity.getWindow().getDecorView().getWidth();
            int h = activity.getWindow().getDecorView().getHeight();
            if (ev.getRawY() > h - TR_BOTTOM_EXCLUDE_DP * density || ev.getRawY() < h * 0.2f) return null;
            float edge = TR_EDGE_DP * density;
            boolean left = ev.getRawX() <= edge;
            if (!left && ev.getRawX() < w - edge) return null;
            if (!canStartThumbReach(activity)) return null;
            sMode = MODE_PENDING;
            sFromLeft = left;
            sHeld = MotionEvent.obtain(ev);
            sPendingReplay = new Runnable() {
                @Override
                public void run() {
                    if (sMode == MODE_PENDING && !activity.isDestroyed()) {
                        replayHeld(activity);
                    }
                }
            };
            mainHandler().postDelayed(sPendingReplay, TR_HOLD_MS);
            return Boolean.TRUE;
        }

        if (sMode == MODE_IDLE) return null;
        if (sMode == MODE_PASS) {
            if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) sMode = MODE_IDLE;
            return null;
        }
        if (sMode == MODE_PENDING) {
            MotionEvent down = sHeld;
            if (down == null) {
                sMode = MODE_IDLE;
                return null;
            }
            float dx = ev.getRawX() - down.getRawX();
            float dy = ev.getRawY() - down.getRawY();
            if (action == MotionEvent.ACTION_MOVE && -dy > TR_TRIGGER_DP * density && -dy > Math.abs(dx) * 1.2f) {
                cancelPendingReplay();
                if (!canStartThumbReach(activity) || !gatherIcons(activity, ev.getRawY())) {
                    replayHeld(activity);
                    return dispatchThrough(activity, ev);
                }
                sMode = MODE_ACTIVE;
                activity.getWindow().getDecorView().performHapticFeedback(HapticFeedbackConstants.GESTURE_THRESHOLD_ACTIVATE);
                updatePick(ev);
                return Boolean.TRUE;
            }
            if (action == MotionEvent.ACTION_MOVE && Math.hypot(dx, dy) <= TR_TRIGGER_DP * density) {
                return Boolean.TRUE;
            }
            cancelPendingReplay();
            replayHeld(activity);
            if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) sMode = MODE_IDLE;
            return dispatchThrough(activity, ev);
        }

        // MODE_ACTIVE
        if (action == MotionEvent.ACTION_MOVE) {
            updatePick(ev);
        } else if (action == MotionEvent.ACTION_UP) {
            releaseThumbReach(true);
        } else if (action == MotionEvent.ACTION_CANCEL) {
            releaseThumbReach(false);
        }
        return Boolean.TRUE;
    }

    private static void cancelPendingReplay() {
        if (sPendingReplay != null) {
            mainHandler().removeCallbacks(sPendingReplay);
            sPendingReplay = null;
        }
    }

    private static void cancelPendingRestore() {
        if (sPendingRestore != null) {
            mainHandler().removeCallbacks(sPendingRestore);
            sPendingRestore = null;
        }
    }

    private static void replayHeld(Activity activity) {
        MotionEvent down = sHeld;
        sHeld = null;
        sMode = MODE_PASS;
        if (down != null) {
            dispatchThrough(activity, down);
            down.recycle();
        }
    }

    private static boolean canStartThumbReach(Activity activity) {
        try {
            if (sGetStateManager != null && sGetState != null && sNormalState != null) {
                Object sm = sGetStateManager.invoke(activity);
                if (sm != null && sGetState.invoke(sm) != sNormalState) return false;
            }
            if (sGetTopOpenView != null && sGetTopOpenView.invoke(null, activity) != null) return false;
            if (sGetDragController != null && sIsDragging != null) {
                Object dc = sGetDragController.invoke(activity);
                if (dc != null && Boolean.TRUE.equals(sIsDragging.invoke(dc))) return false;
            }
            Object ws = sGetWorkspace.invoke(activity);
            if (ws == null) return false;
            if (sIsPageInTransition != null && Boolean.TRUE.equals(sIsPageInTransition.invoke(ws))) return false;
            return sGatherAnim == null || !sGatherAnim.isRunning();
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static boolean gatherIcons(Activity activity, float fingerY) {
        try {
            Object ws = sGetWorkspace.invoke(activity);
            int pageIdx = (Integer) sGetCurrentPage.invoke(ws);
            Object page = sGetPageAt.invoke(ws, pageIdx);
            Object hotseat = sGetHotseat.invoke(activity);
            List<ViewGroup> sections = new ArrayList<>();
            if (page != null) {
                Object sc = sGetShortcuts.invoke(page);
                if (sc instanceof ViewGroup) sections.add((ViewGroup) sc);
            }
            if (hotseat != null) {
                Object sc = sGetShortcuts.invoke(hotseat);
                if (sc instanceof ViewGroup) sections.add((ViewGroup) sc);
            }

            List<ReachItem> allItems = new ArrayList<>();
            List<ReachItem> iconItems = new ArrayList<>();
            int[] loc = new int[2];
            Rect bounds = new Rect();

            for (ViewGroup container : sections) {
                for (int i = 0; i < container.getChildCount(); i++) {
                    View v = container.getChildAt(i);
                    if (v.getVisibility() != View.VISIBLE) continue;
                    boolean isIcon = sBubbleTextCls.isInstance(v)
                            || (sFolderIconCls != null && sFolderIconCls.isInstance(v));
                    View label = null;
                    if (sBubbleTextCls.isInstance(v)) label = v;
                    else if (sFolderIconCls != null && sFolderIconCls.isInstance(v) && sGetFolderName != null) {
                        Object fn = sGetFolderName.invoke(v);
                        if (fn instanceof View) label = (View) fn;
                    }
                    float labelVis = 1f;
                    if (label != null && sGetTextVis != null && sBubbleTextCls.isInstance(label)) {
                        try { labelVis = (Float) sGetTextVis.invoke(label); } catch (Throwable ignored) {}
                    }
                    ReachItem item = new ReachItem(v, isIcon, label, labelVis);
                    allItems.add(item);
                    if (!isIcon) continue;

                    bounds.setEmpty();
                    try { v.getClass().getMethod("getIconBounds", Rect.class).invoke(v, bounds); } catch (Throwable ignored) {}
                    if (bounds.isEmpty()) bounds.set(0, 0, v.getWidth(), v.getHeight());
                    item.size = bounds.width();
                    item.px = bounds.exactCenterX();
                    item.py = bounds.exactCenterY();
                    v.getLocationOnScreen(loc);
                    item.ox = loc[0] - item.tx + item.px;
                    item.oy = loc[1] - item.ty + item.py;
                    iconItems.add(item);
                }
            }
            if (iconItems.isEmpty()) return false;

            float density = activity.getResources().getDisplayMetrics().density;
            List<Float> sizes = new ArrayList<>();
            for (ReachItem it : iconItems) sizes.add(it.size);
            Collections.sort(sizes);
            float medSize = sizes.get(sizes.size() / 2) * TR_ICON_SCALE;
            float target = medSize + TR_GAP_DP * density;
            sPickRadius = target * 0.6f;

            float pitchX = Float.MAX_VALUE;
            float pitchY = Float.MAX_VALUE;
            for (ReachItem a : iconItems) {
                for (ReachItem b : iconItems) {
                    if (Math.abs(a.oy - b.oy) < medSize * 0.5f && (b.ox - a.ox) > medSize * 0.5f) {
                        pitchX = Math.min(pitchX, b.ox - a.ox);
                    }
                    if (Math.abs(a.ox - b.ox) < medSize * 0.5f && (b.oy - a.oy) > medSize * 0.5f) {
                        pitchY = Math.min(pitchY, b.oy - a.oy);
                    }
                }
            }
            if (pitchX == Float.MAX_VALUE) pitchX = medSize * 1.4f;
            if (pitchY == Float.MAX_VALUE) pitchY = medSize * 1.4f;
            float fx = Math.min(1f, target / pitchX);
            float fy = Math.min(1f, target / pitchY);

            float ax = sFromLeft ? Float.MAX_VALUE : -Float.MAX_VALUE;
            float ay = -Float.MAX_VALUE;
            for (ReachItem it : iconItems) {
                if (sFromLeft) ax = Math.min(ax, it.ox);
                else ax = Math.max(ax, it.ox);
                ay = Math.max(ay, it.oy);
            }
            float minCy = Float.MAX_VALUE, maxCy = -Float.MAX_VALUE;
            for (ReachItem it : iconItems) {
                it.cx = ax + (it.ox - ax) * fx;
                it.cy = ay + (it.oy - ay) * fy;
                minCy = Math.min(minCy, it.cy);
                maxCy = Math.max(maxCy, it.cy);
            }

            float half = medSize * 0.5f;
            float top = minCy - half;
            float bottom = maxCy + half;
            View decor = activity.getWindow().getDecorView();
            int insetTop = 0;
            if (decor.getRootWindowInsets() != null) {
                insetTop = decor.getRootWindowInsets().getSystemWindowInsetTop();
            }
            float minTop = insetTop + TR_EDGE_MARGIN_DP * density;
            float shift = Math.min(0f, fingerY - (top + bottom) * 0.5f);
            shift = Math.max(minTop - top, shift);

            for (ReachItem it : iconItems) {
                it.cy += shift;
                it.dx = it.cx - it.ox;
                it.dy = it.cy - it.oy;
                it.view.setPivotX(it.px);
                it.view.setPivotY(it.py);
                if (it.label != null && sSetTextVis != null && sBubbleTextCls.isInstance(it.label)) {
                    try { sSetTextVis.invoke(it.label, false); } catch (Throwable ignored) {}
                }
            }

            sItems = allItems;
            sPicked = null;
            unclipContainers(sections);
            animateThumbProgress(1f, TR_GATHER_MS, null);
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static void unclipContainers(List<ViewGroup> containers) {
        reclipContainers();
        Set<ViewGroup> seen = new HashSet<>();
        for (ViewGroup c : containers) {
            ViewGroup g = c;
            while (g != null && seen.add(g)) {
                sClipped.add(new ClippedGroup(g));
                g.setClipChildren(false);
                g.setClipToPadding(false);
                g = (g.getParent() instanceof ViewGroup) ? (ViewGroup) g.getParent() : null;
            }
        }
    }

    private static void reclipContainers() {
        for (ClippedGroup cg : sClipped) {
            cg.group.setClipChildren(cg.clipChildren);
            cg.group.setClipToPadding(cg.clipToPadding);
        }
        sClipped.clear();
    }

    private static void animateThumbProgress(float target, long duration, final Runnable onEnd) {
        if (sGatherAnim != null) sGatherAnim.cancel();
        final float from = sProgress;
        final float delta = target - from;
        ValueAnimator anim = ValueAnimator.ofFloat(0f, 1f).setDuration(duration);
        anim.setInterpolator(new Interpolator() {
            @Override public float getInterpolation(float t) { return easeOutExpo(t); }
        });
        anim.addUpdateListener(new ValueAnimator.AnimatorUpdateListener() {
            @Override
            public void onAnimationUpdate(ValueAnimator a) {
                sProgress = from + delta * (Float) a.getAnimatedValue();
                for (ReachItem it : sItems) applyReachItem(it);
            }
        });
        if (onEnd != null) {
            anim.addListener(new AnimatorListenerAdapter() {
                private boolean cancelled = false;
                @Override public void onAnimationCancel(Animator animation) { cancelled = true; }
                @Override public void onAnimationEnd(Animator animation) { if (!cancelled) onEnd.run(); }
            });
        }
        sGatherAnim = anim;
        anim.start();
    }

    private static void applyReachItem(ReachItem item) {
        float p = sProgress;
        View v = item.view;
        if (!item.icon) {
            v.setAlpha(item.alpha * (1f - Math.max(0f, Math.min(1f, p))));
            return;
        }
        v.setTranslationX(item.tx + item.dx * p);
        v.setTranslationY(item.ty + item.dy * p);
        float base = 1f + (TR_ICON_SCALE - 1f) * p;
        float s = base * (1f + (TR_PICK_SCALE - 1f) * item.hl);
        v.setScaleX(item.sx * s);
        v.setScaleY(item.sy * s);
    }

    private static void updatePick(MotionEvent ev) {
        ReachItem hit = null;
        double bestDist = sPickRadius;
        for (ReachItem it : sItems) {
            if (!it.icon) continue;
            double d = Math.hypot(it.cx - ev.getRawX(), it.cy - ev.getRawY());
            if (d <= bestDist) {
                bestDist = d;
                hit = it;
            }
        }
        if (hit == sPicked) return;
        if (sPicked != null) highlightItem(sPicked, 0f);
        sPicked = hit;
        if (hit != null) {
            highlightItem(hit, 1f);
            hit.view.performHapticFeedback(HapticFeedbackConstants.SEGMENT_TICK);
        }
    }

    private static void highlightItem(final ReachItem item, float target) {
        if (item.hlAnim != null) item.hlAnim.cancel();
        final float from = item.hl;
        final float delta = target - from;
        ValueAnimator anim = ValueAnimator.ofFloat(0f, 1f).setDuration(180L);
        anim.setInterpolator(new Interpolator() {
            @Override public float getInterpolation(float t) { return easeOutExpo(t); }
        });
        anim.addUpdateListener(new ValueAnimator.AnimatorUpdateListener() {
            @Override
            public void onAnimationUpdate(ValueAnimator a) {
                item.hl = from + delta * (Float) a.getAnimatedValue();
                applyReachItem(item);
            }
        });
        item.hlAnim = anim;
        anim.start();
    }

    private static void releaseThumbReach(boolean open) {
        sMode = MODE_IDLE;
        ReachItem target = open ? sPicked : null;
        sPicked = null;
        if (target != null) {
            if (target.hlAnim != null) target.hlAnim.cancel();
            target.hl = 0f;
            applyReachItem(target);
            target.view.performClick();
            cancelPendingRestore();
            sPendingRestore = new Runnable() {
                @Override
                public void run() {
                    if (sPendingRestore == this) sPendingRestore = null;
                    restoreThumbReach();
                }
            };
            mainHandler().postDelayed(sPendingRestore, 250L);
        } else {
            for (ReachItem it : sItems) {
                if (it.hlAnim != null) it.hlAnim.cancel();
                it.hl = 0f;
            }
            restoreThumbReach();
        }
    }

    private static void restoreThumbReach() {
        final List<ReachItem> list = sItems;
        if (list.isEmpty()) return;
        animateThumbProgress(0f, TR_RESTORE_MS, new Runnable() {
            @Override public void run() { finishThumbReach(list); }
        });
    }

    private static void finishThumbReach(List<ReachItem> list) {
        for (ReachItem item : list) {
            if (item.hlAnim != null) item.hlAnim.cancel();
            View v = item.view;
            v.setTranslationX(item.tx);
            v.setTranslationY(item.ty);
            v.setScaleX(item.sx);
            v.setScaleY(item.sy);
            v.setAlpha(item.alpha);
            v.setPivotX(item.pivotX);
            v.setPivotY(item.pivotY);
            if (item.label != null && sSetTextVis != null && sBubbleTextCls.isInstance(item.label)) {
                try { sSetTextVis.invoke(item.label, item.labelVisibility >= 0.5f); } catch (Throwable ignored) {}
            }
        }
        if (sItems == list) sItems = Collections.emptyList();
        sProgress = 0f;
        reclipContainers();
    }

    private static void resetThumbReach() {
        cancelPendingReplay();
        cancelPendingRestore();
        if (sHeld != null) {
            sHeld.recycle();
            sHeld = null;
        }
        sMode = MODE_IDLE;
        if (sGatherAnim != null) sGatherAnim.cancel();
        finishThumbReach(sItems);
    }

    // Home Screen Long-Press OptionsPopupView & PopupContainerWithArrow Frosted Glass Blur (HUN-style live RenderNode)
    private static final int TAG_HOME_OPT_ORIG_BG = 0x7e0b9501;
    private static final int TAG_HOME_POPUP_BLUR_HOST = 0x7e0b9502;
    private static final int TAG_HOME_OPT_ORIG_TEXT_COLOR = 0x7e0b9503;
    private static final int TAG_HOME_OPT_ORIG_IMG_TINT = 0x7e0b9504;
    private static final int TAG_HOME_OPT_ORIG_CD_TINT = 0x7e0b9505;
    private static final Object HOME_NULL_TINT_SENTINEL = new Object();
    private static ColorStateList sCachedPopupInkDark;
    private static ColorStateList sCachedPopupInkLight;
    private static ClassLoader sLauncherCl;
    private static boolean sRecordingPopupBlur = false;

    private static ColorStateList getPopupInkCsl(boolean isDark) {
        if (isDark) {
            if (sCachedPopupInkDark == null) {
                sCachedPopupInkDark = ColorStateList.valueOf(GlassStyleConfig.DARK_GLYPH_COLOR);
            }
            return sCachedPopupInkDark;
        }
        if (sCachedPopupInkLight == null) {
            sCachedPopupInkLight = ColorStateList.valueOf(GlassStyleConfig.LIGHT_GLYPH_COLOR);
        }
        return sCachedPopupInkLight;
    }

    private static void applyHomePopupInk(View v, boolean enabled, boolean isOptionsPopup,
                                          boolean insideDeepShortcut, int depth) {
        if (v == null || depth > 6) return;
        Context ctx = v.getContext();
        if (ctx == null) return;
        boolean isDark = HookUtils.isDarkMode(ctx);
        int ink = isDark ? GlassStyleConfig.DARK_GLYPH_COLOR : GlassStyleConfig.LIGHT_GLYPH_COLOR;
        ColorStateList inkCsl = getPopupInkCsl(isDark);
        applyHomePopupInkRecursive(v, enabled, ink, inkCsl, isOptionsPopup, insideDeepShortcut, depth);
    }

    private static void applyHomePopupInkRecursive(View v, boolean enabled, int ink, ColorStateList inkCsl,
                                                   boolean isOptionsPopup, boolean insideDeepShortcut, int depth) {
        if (v == null || depth > 6) return;
        String cn = v.getClass().getName();
        if (cn.contains("Notification")) return;

        if (v instanceof TextView) {
            TextView tv = (TextView) v;
            if (enabled) {
                if (tv.getTag(TAG_HOME_OPT_ORIG_TEXT_COLOR) == null) {
                    ColorStateList orig = tv.getTextColors();
                    if (orig != null) tv.setTag(TAG_HOME_OPT_ORIG_TEXT_COLOR, orig);
                }
                if (tv.getCurrentTextColor() != ink) {
                    tv.setTextColor(ink);
                }
                if (isOptionsPopup || tv.getCompoundDrawableTintList() != null) {
                    if (tv.getTag(TAG_HOME_OPT_ORIG_CD_TINT) == null) {
                        ColorStateList origCd = tv.getCompoundDrawableTintList();
                        tv.setTag(TAG_HOME_OPT_ORIG_CD_TINT, origCd != null ? origCd : HOME_NULL_TINT_SENTINEL);
                    }
                    ColorStateList curCd = tv.getCompoundDrawableTintList();
                    if (curCd != inkCsl && (curCd == null || curCd.getDefaultColor() != ink)) {
                        tv.setCompoundDrawableTintList(inkCsl);
                    }
                }
            } else {
                Object orig = tv.getTag(TAG_HOME_OPT_ORIG_TEXT_COLOR);
                if (orig instanceof ColorStateList) {
                    tv.setTextColor((ColorStateList) orig);
                }
                Object origCd = tv.getTag(TAG_HOME_OPT_ORIG_CD_TINT);
                if (origCd != null) {
                    tv.setCompoundDrawableTintList(origCd instanceof ColorStateList ? (ColorStateList) origCd : null);
                }
            }
            return;
        }

        if (v instanceof ImageView) {
            ImageView iv = (ImageView) v;
            boolean tintable = isOptionsPopup || !insideDeepShortcut || iv.getImageTintList() != null;
            if (enabled) {
                if (tintable) {
                    if (iv.getTag(TAG_HOME_OPT_ORIG_IMG_TINT) == null) {
                        ColorStateList orig = iv.getImageTintList();
                        iv.setTag(TAG_HOME_OPT_ORIG_IMG_TINT, orig != null ? orig : HOME_NULL_TINT_SENTINEL);
                    }
                    ColorStateList cur = iv.getImageTintList();
                    if (cur != inkCsl && (cur == null || cur.getDefaultColor() != ink)) {
                        iv.setImageTintList(inkCsl);
                    }
                }
            } else {
                Object orig = iv.getTag(TAG_HOME_OPT_ORIG_IMG_TINT);
                if (orig != null) {
                    iv.setImageTintList(orig instanceof ColorStateList ? (ColorStateList) orig : null);
                }
            }
            return;
        }

        if (v instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) v;
            boolean childDeep = insideDeepShortcut || cn.contains("DeepShortcut");
            int n = vg.getChildCount();
            for (int i = 0; i < n; i++) {
                View ch = vg.getChildAt(i);
                if (ch == null || ch.getVisibility() == View.GONE) continue;
                applyHomePopupInkRecursive(ch, enabled, ink, inkCsl, isOptionsPopup, childDeep, depth + 1);
            }
        }
    }

    private static void installHomeMenuBlur(ClassLoader cl) {
        sLauncherCl = cl;
        try {
            Class<?> arrowPopupCls = findClassSafe("com.android.launcher3.popup.ArrowPopup", cl);
            Class<?> optionsPopupCls = findClassSafe("com.android.launcher3.views.OptionsPopupView", cl);
            Class<?> targetCls = (arrowPopupCls != null) ? arrowPopupCls : optionsPopupCls;
            if (targetCls == null) return;

            XC_MethodHook beforeApplyHook = new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    if (!(param.thisObject instanceof ViewGroup)) return;
                    applyHomePopupGlassIfMatched((ViewGroup) param.thisObject);
                }
            };
            XC_MethodHook afterApplyHook = new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    if (!(param.thisObject instanceof ViewGroup)) return;
                    applyHomePopupGlassIfMatched((ViewGroup) param.thisObject);
                }
            };
            XposedBridge.hookAllMethods(targetCls, "animateOpen", beforeApplyHook);
            XposedBridge.hookAllMethods(targetCls, "onAttachedToWindow", afterApplyHook);
            XposedBridge.hookAllMethods(targetCls, "show", afterApplyHook);
            if (optionsPopupCls != null && optionsPopupCls != targetCls) {
                XposedBridge.hookAllMethods(optionsPopupCls, "show", afterApplyHook);
            }

            // Also hook DeepShortcutView directly so async-loaded & multi-page shortcut pills always get styled
            Class<?> deepShortcutCls = findClassSafe("com.android.launcher3.shortcuts.DeepShortcutView", cl);
            if (deepShortcutCls != null) {
                XC_MethodHook shortcutHook = new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        if (!(param.thisObject instanceof View)) return;
                        View dsv = (View) param.thisObject;
                        ViewGroup rootPopup = findOwningPopup(dsv);
                        boolean hasBlurredAncestor = hasBlurredGlassAncestor(dsv, rootPopup);
                        applyGlassToViewIfEligible(rootPopup, dsv, sPrefIconPopupBlur, true, true, hasBlurredAncestor);
                        boolean isOptions = rootPopup != null && rootPopup.getClass().getName().contains("OptionsPopup");
                        applyHomePopupInk(dsv, isOptions ? sPrefHomeMenuBlur : sPrefIconPopupBlur, isOptions, !isOptions, 0);
                    }
                };
                XposedBridge.hookAllMethods(deepShortcutCls, "applyShortcutInfo", shortcutHook);
                XposedBridge.hookAllMethods(deepShortcutCls, "onAttachedToWindow", shortcutHook);
                XposedBridge.hookAllMethods(deepShortcutCls, "onFinishInflate", shortcutHook);
            }
            Log.i(TAG, "Home screen OptionsPopupView & PopupContainerWithArrow frosted blur hook installed");
        } catch (Throwable t) {
            Log.e(TAG, "installHomeMenuBlur failed: " + t.getMessage());
        }
    }

    private static ViewGroup findOwningPopup(View v) {
        if (v == null) return null;
        android.view.ViewParent p = v.getParent();
        int guard = 0;
        while (p instanceof ViewGroup && guard++ < 10) {
            String cn = p.getClass().getName();
            if (cn.contains("OptionsPopup") || cn.contains("PopupContainer")) {
                return (ViewGroup) p;
            }
            p = p.getParent();
        }
        return null;
    }

    private static boolean hasBlurredGlassAncestor(View v, ViewGroup stopAt) {
        if (v == null) return false;
        android.view.ViewParent p = v.getParent();
        int guard = 0;
        while (p instanceof View && guard++ < 8) {
            View pv = (View) p;
            if (pv.getBackground() instanceof HomeOptionGlassDrawable) {
                HomeOptionGlassDrawable d = (HomeOptionGlassDrawable) pv.getBackground();
                if (!d.mNestedActionPill) return true;
            }
            if (pv == stopAt) break;
            p = pv.getParent();
        }
        return false;
    }

    private static PopupBackdropBlur getOrCreatePopupBackdrop(final ViewGroup rootPopup) {
        if (rootPopup == null) return null;
        Object existing = rootPopup.getTag(TAG_HOME_POPUP_BLUR_HOST);
        if (existing instanceof PopupBackdropBlur) {
            return (PopupBackdropBlur) existing;
        }
        final PopupBackdropBlur host = new PopupBackdropBlur(rootPopup);
        rootPopup.setTag(TAG_HOME_POPUP_BLUR_HOST, host);
        rootPopup.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
            @Override
            public void onViewAttachedToWindow(View v) {
                host.invalidateCache();
            }

            @Override
            public void onViewDetachedFromWindow(View v) {
                host.release();
                v.setTag(TAG_HOME_POPUP_BLUR_HOST, null);
                v.removeOnAttachStateChangeListener(this);
            }
        });
        return host;
    }

    private static void applyHomePopupGlassIfMatched(final ViewGroup popup) {
        if (popup == null) return;
        String cn = popup.getClass().getName();
        boolean isOptions = cn.contains("OptionsPopup");
        boolean isIconPopup = !isOptions && cn.contains("PopupContainer");
        if (!isOptions && !isIconPopup) return;
        final boolean enabled = isOptions ? sPrefHomeMenuBlur : sPrefIconPopupBlur;
        if (enabled) {
            PopupBackdropBlur host = getOrCreatePopupBackdrop(popup);
            if (host != null) host.invalidateCache();
        }
        styleHomeOptionChildren(popup, popup, 0, enabled, false);
        applyHomePopupInk(popup, enabled, isOptions, false, 0);
        if (isIconPopup) {
            popup.post(new Runnable() {
                @Override
                public void run() {
                    if (popup.isAttachedToWindow()) {
                        styleHomeOptionChildren(popup, popup, 0, sPrefIconPopupBlur, false);
                        applyHomePopupInk(popup, sPrefIconPopupBlur, false, false, 0);
                    }
                }
            });
            popup.postDelayed(new Runnable() {
                @Override
                public void run() {
                    if (popup.isAttachedToWindow()) {
                        PopupBackdropBlur host = getOrCreatePopupBackdrop(popup);
                        if (host != null) host.invalidateCache();
                        styleHomeOptionChildren(popup, popup, 0, sPrefIconPopupBlur, false);
                        applyHomePopupInk(popup, sPrefIconPopupBlur, false, false, 0);
                    }
                }
            }, 80L);
        }
    }

    private static boolean applyGlassToViewIfEligible(ViewGroup rootPopup, View c, boolean enabled,
                                                      boolean fullCapsule, boolean innerTone,
                                                      boolean nestedActionPill) {
        if (c == null || c.getVisibility() != View.VISIBLE) return false;
        if (c instanceof android.widget.ImageView) return false;
        Drawable bg = c.getBackground();
        if (bg == null) return false;
        String cn = c.getClass().getName();
        boolean isLeafCard = cn.contains("DeepShortcut") || cn.contains("Option");
        if (!isLeafCard) {
            float density = c.getResources().getDisplayMetrics().density;
            int h = c.getHeight();
            int w = c.getWidth();
            if (h > 0 && w > 0) {
                if (h < Math.round(34f * density) || w < Math.round(80f * density)) {
                    return false;
                }
            }
        }
        if (enabled) {
            GlassStyleConfig.disableForceDark(c);
            PopupBackdropBlur backdrop = (!nestedActionPill && rootPopup != null)
                    ? getOrCreatePopupBackdrop(rootPopup) : null;
            if (!(bg instanceof HomeOptionGlassDrawable)) {
                c.setTag(TAG_HOME_OPT_ORIG_BG, bg);
                RippleDrawable ripple = (bg instanceof RippleDrawable) ? (RippleDrawable) bg : null;
                c.setBackground(new HomeOptionGlassDrawable(
                        c, rootPopup, backdrop, ripple, fullCapsule, innerTone, nestedActionPill));
            } else {
                HomeOptionGlassDrawable existing = (HomeOptionGlassDrawable) bg;
                existing.updateRole(rootPopup, backdrop, fullCapsule, innerTone, nestedActionPill);
            }
            c.invalidate();
        } else if (bg instanceof HomeOptionGlassDrawable) {
            Object orig = c.getTag(TAG_HOME_OPT_ORIG_BG);
            if (orig instanceof Drawable) {
                c.setBackground((Drawable) orig);
            }
        }
        return true;
    }

    private static boolean hasDeepShortcutDescendant(ViewGroup vg, int depth) {
        if (vg == null || depth > 4) return false;
        int n = vg.getChildCount();
        for (int i = 0; i < n; i++) {
            View c = vg.getChildAt(i);
            if (c == null) continue;
            if (c.getClass().getName().contains("DeepShortcut")) return true;
            if (c instanceof ViewGroup && hasDeepShortcutDescendant((ViewGroup) c, depth + 1)) return true;
        }
        return false;
    }

    private static void styleHomeOptionChildren(ViewGroup rootPopup, ViewGroup vg, int depth,
                                                boolean enabled, boolean insideBlurredContainer) {
        if (vg == null || depth > 6) return;
        int n = vg.getChildCount();
        for (int i = 0; i < n; i++) {
            View c = vg.getChildAt(i);
            if (c == null || c.getVisibility() != View.VISIBLE) continue;
            if (c instanceof android.widget.ImageView) continue;
            String cn = c.getClass().getName();
            boolean isLeafShortcut = cn.contains("DeepShortcut");
            Drawable bg = c.getBackground();
            if (c instanceof ViewGroup && !isLeafShortcut && hasDeepShortcutDescendant((ViewGroup) c, 0)) {
                // Outer shortcut container: 28dp rounded HUN-style live frosted card
                boolean blurredHere = insideBlurredContainer;
                if (bg != null) {
                    if (applyGlassToViewIfEligible(rootPopup, c, enabled, false, false, false)) {
                        blurredHere = true;
                    }
                }
                styleHomeOptionChildren(rootPopup, (ViewGroup) c, depth + 1, enabled, blurredHere);
                continue;
            }
            if (bg != null) {
                // Leaf DeepShortcutView pills inside a blurred outer container render as clean HUN-style
                // action capsules (no double blur / double border); top action bar & OptionsPopupView rows
                // get full HUN live blur + Lucent tint + optional directional specular border.
                boolean nestedAction = isLeafShortcut && insideBlurredContainer;
                applyGlassToViewIfEligible(rootPopup, c, enabled, true, isLeafShortcut, nestedAction);
            }
            if (c instanceof ViewGroup && !isLeafShortcut) {
                styleHomeOptionChildren(rootPopup, (ViewGroup) c, depth + 1, enabled, insideBlurredContainer);
            }
        }
    }

    /**
     * Shared GPU RenderNode backdrop blur for a Launcher popup (OptionsPopupView / PopupContainerWithArrow).
     * Captures the wallpaper + all DragLayer children underneath the popup (Workspace, Hotseat, widgets, icons)
     * at 0.25x downscale and applies RenderEffect.createBlurEffect(sHomeMenuBlurDp), matching HUN live glass.
     */
    private static final class PopupBackdropBlur {
        private final ViewGroup mRootPopup;
        private RenderNode mNode;
        private RenderEffect mCachedEffect;
        private float mCachedBlurPx = -1f;
        private Drawable mWallpaperDrawable;
        private int mLastW = -1;
        private int mLastH = -1;
        private int mLastPadPx = 0;
        private int mLastBlurDp = -1;
        private int mLastUiMode = -1;
        private float mLastPopupLeft = Float.NaN;
        private float mLastPopupTop = Float.NaN;
        private long mLastRecordUptime = 0L;
        private boolean mDirty = true;
        private final int[] mDlLoc = new int[2];

        PopupBackdropBlur(ViewGroup rootPopup) {
            this.mRootPopup = rootPopup;
        }

        void invalidateCache() {
            mDirty = true;
        }

        void release() {
            if (Build.VERSION.SDK_INT >= 29 && mNode != null) {
                try {
                    mNode.discardDisplayList();
                } catch (Throwable ignored) {}
            }
            mNode = null;
            mCachedEffect = null;
            mCachedBlurPx = -1f;
            mWallpaperDrawable = null;
            mDirty = true;
        }

        private Drawable ensureWallpaperDrawable(Context ctx) {
            if (mWallpaperDrawable != null) return mWallpaperDrawable;
            ClassLoader cl = (sLauncherCl != null) ? sLauncherCl : mRootPopup.getClass().getClassLoader();
            Drawable d = IconsBlurHook.createDrawerFrostedDrawable(ctx, cl);
            if (d != null) {
                XposedInit.registerNoBorderFrostedDrawable(d);
                mWallpaperDrawable = d;
            }
            return mWallpaperDrawable;
        }

        boolean drawSlice(Canvas canvas, View card, int cardW, int cardH, float alphaF, int uiMode, float density) {
            if (Build.VERSION.SDK_INT < 31 || !canvas.isHardwareAccelerated() || sRecordingPopupBlur) {
                return false;
            }
            android.view.ViewParent parent = mRootPopup.getParent();
            if (!(parent instanceof ViewGroup)) return false;
            ViewGroup dragLayer = (ViewGroup) parent;

            int popW = mRootPopup.getWidth();
            int popH = mRootPopup.getHeight();
            if (popW <= 2 || popH <= 2) return false;

            int padPx = Math.max(8, Math.round(16f * density));
            float popupLeftInDl = mRootPopup.getLeft() + mRootPopup.getTranslationX();
            float popupTopInDl = mRootPopup.getTop() + mRootPopup.getTranslationY();
            int blurDp = GlassStyleConfig.sHomeMenuBlurDp;
            boolean themeChanged = (mLastUiMode != -1 && mLastUiMode != uiMode);
            boolean sizeOrConfigChanged = (popW != mLastW || popH != mLastH
                    || padPx != mLastPadPx || blurDp != mLastBlurDp || themeChanged);
            boolean moved = Float.isNaN(mLastPopupLeft)
                    || Math.abs(popupLeftInDl - mLastPopupLeft) > 1.5f
                    || Math.abs(popupTopInDl - mLastPopupTop) > 1.5f;
            boolean hasDisplayList = (mNode != null && mNode.hasDisplayList());
            long now = SystemClock.uptimeMillis();
            boolean throttledOk = (now - mLastRecordUptime >= 32L);

            if (!hasDisplayList || sizeOrConfigChanged || ((mDirty || moved) && throttledOk)) {
                recordBackdrop(dragLayer, popW, popH, padPx, popupLeftInDl, popupTopInDl,
                        blurDp, uiMode, themeChanged, density, now);
            }

            if (mNode == null || !mNode.hasDisplayList()) return false;

            // Compute card's exact offset inside mRootPopup (scale-invariant during animateOpen)
            float lx = 0f;
            float ly = 0f;
            View cur = card;
            int guard = 0;
            while (cur != null && cur != mRootPopup && guard++ < 10) {
                lx += cur.getLeft() + cur.getTranslationX();
                ly += cur.getTop() + cur.getTranslationY();
                android.view.ViewParent p = cur.getParent();
                cur = (p instanceof View) ? (View) p : null;
            }
            if (cur != mRootPopup) return false;

            int save = (alphaF < 0.99f)
                    ? canvas.saveLayerAlpha(0f, 0f, cardW, cardH, Math.round(alphaF * 255f))
                    : canvas.save();
            canvas.translate(-mLastPadPx - lx, -mLastPadPx - ly);
            canvas.scale(GlassStyleConfig.SNAPSHOT_BLUR_UPSCALE, GlassStyleConfig.SNAPSHOT_BLUR_UPSCALE);
            canvas.drawRenderNode(mNode);
            canvas.restoreToCount(save);
            return true;
        }

        private void recordBackdrop(ViewGroup dragLayer, int popW, int popH, int padPx,
                                    float popupLeftInDl, float popupTopInDl,
                                    int blurDp, int uiMode, boolean themeChanged,
                                    float density, long now) {
            sRecordingPopupBlur = true;
            try {
                final float ds = GlassStyleConfig.SNAPSHOT_BLUR_DOWNSCALE;
                int fullW = popW + padPx * 2;
                int fullH = popH + padPx * 2;
                int nodeW = Math.max(1, Math.round(fullW * ds));
                int nodeH = Math.max(1, Math.round(fullH * ds));
                if (mNode == null) {
                    mNode = new RenderNode("NothingLayerPopupBlur");
                }
                mNode.setPosition(0, 0, nodeW, nodeH);

                Context ctx = mRootPopup.getContext();
                boolean isDark = (uiMode == Configuration.UI_MODE_NIGHT_YES);
                dragLayer.getLocationOnScreen(mDlLoc);
                float originInDlX = popupLeftInDl - padPx;
                float originInDlY = popupTopInDl - padPx;
                float originScreenX = mDlLoc[0] + originInDlX;
                float originScreenY = mDlLoc[1] + originInDlY;

                RecordingCanvas rc = mNode.beginRecording(nodeW, nodeH);
                try {
                    rc.clipRect(0, 0, nodeW, nodeH);

                    // 1. Opaque wallpaper base (Nothing OS FrostedBackdropDrawable)
                    Drawable wall = ensureWallpaperDrawable(ctx);
                    if (wall != null) {
                        IconsBlurHook.updateDrawerFrostedDrawable(wall, originScreenX, originScreenY, 0f, themeChanged);
                        int ws = rc.save();
                        rc.scale(ds, ds);
                        wall.setBounds(0, 0, fullW, fullH);
                        wall.setAlpha(255);
                        wall.draw(rc);
                        rc.restoreToCount(ws);
                    } else {
                        rc.drawColor(isDark ? 0xFF141418 : 0xFFEAECEF);
                    }

                    // 2. All DragLayer children underneath mRootPopup (Workspace, Hotseat, widgets, icons)
                    int count = dragLayer.getChildCount();
                    for (int i = 0; i < count; i++) {
                        View child = dragLayer.getChildAt(i);
                        if (child == null) continue;
                        if (child == mRootPopup) break;
                        if (child.getVisibility() != View.VISIBLE) continue;
                        float childAlpha = child.getAlpha();
                        if (childAlpha <= 0.01f) continue;

                        int cs = (childAlpha < 0.99f)
                                ? rc.saveLayerAlpha(0f, 0f, nodeW, nodeH, Math.round(childAlpha * 255f))
                                : rc.save();
                        try {
                            rc.clipRect(0, 0, nodeW, nodeH);
                            rc.scale(ds, ds);
                            rc.translate(child.getLeft() - originInDlX, child.getTop() - originInDlY);
                            Matrix m = child.getMatrix();
                            if (m != null && !m.isIdentity()) {
                                rc.concat(m);
                            }
                            child.draw(rc);
                        } catch (Throwable ignored) {
                        } finally {
                            rc.restoreToCount(cs);
                        }
                    }
                } finally {
                    mNode.endRecording();
                }

                float blurPx = Math.max(0f, blurDp * density * ds);
                if (blurPx < 0.5f) {
                    mCachedEffect = null;
                    mCachedBlurPx = 0f;
                    mNode.setRenderEffect(null);
                } else {
                    if (mCachedEffect == null || Math.abs(blurPx - mCachedBlurPx) > 0.15f) {
                        mCachedEffect = GlassStyleConfig.createRecentsBlurEffect(blurPx);
                        mCachedBlurPx = blurPx;
                    }
                    mNode.setRenderEffect(mCachedEffect);
                }

                mLastW = popW;
                mLastH = popH;
                mLastPadPx = padPx;
                mLastBlurDp = blurDp;
                mLastUiMode = uiMode;
                mLastPopupLeft = popupLeftInDl;
                mLastPopupTop = popupTopInDl;
                mLastRecordUptime = now;
                mDirty = false;
            } catch (Throwable t) {
                Log.w(TAG, "recordBackdrop failed: " + t.getMessage());
            } finally {
                sRecordingPopupBlur = false;
            }
        }
    }

    private static final class HomeOptionGlassDrawable extends Drawable {
        private final View mHost;
        private final RippleDrawable mRipple;
        private ViewGroup mRootPopup;
        private PopupBackdropBlur mBackdrop;
        private boolean mFullCapsule;
        private boolean mInnerTone;
        private boolean mNestedActionPill;
        private final Paint mTintPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint mBorderPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF mRectF = new RectF();
        private final Path mPath = new Path();
        private final int[] mLoc = new int[2];
        private Drawable mFallbackFrostedDrawable;
        private float mLastX = Float.NaN;
        private float mLastY = Float.NaN;
        private float mLastR = -1f;
        private int mLastUiMode = -1;
        private LinearGradient mBorderGrad;
        private int mBorderW = -1;
        private int mBorderH = -1;
        private boolean mBorderDark = false;
        private int mAlpha = 255;

        HomeOptionGlassDrawable(View host, ViewGroup rootPopup, PopupBackdropBlur backdrop,
                                RippleDrawable ripple, boolean fullCapsule, boolean innerTone,
                                boolean nestedActionPill) {
            this.mHost = host;
            this.mRootPopup = rootPopup;
            this.mBackdrop = backdrop;
            this.mRipple = ripple;
            this.mFullCapsule = fullCapsule;
            this.mInnerTone = innerTone;
            this.mNestedActionPill = nestedActionPill;
            mTintPaint.setStyle(Paint.Style.FILL);
            mBorderPaint.setStyle(Paint.Style.STROKE);
        }

        void updateRole(ViewGroup rootPopup, PopupBackdropBlur backdrop,
                        boolean fullCapsule, boolean innerTone, boolean nestedActionPill) {
            this.mRootPopup = rootPopup;
            this.mBackdrop = backdrop;
            this.mFullCapsule = fullCapsule;
            this.mInnerTone = innerTone;
            this.mNestedActionPill = nestedActionPill;
        }

        private void ensureFallbackFrostedDrawable() {
            if (mFallbackFrostedDrawable != null) return;
            Context ctx = mHost.getContext();
            ClassLoader cl = (sLauncherCl != null) ? sLauncherCl : mHost.getClass().getClassLoader();
            Drawable d = IconsBlurHook.createDrawerFrostedDrawable(ctx, cl);
            if (d != null) {
                XposedInit.registerNoBorderFrostedDrawable(d);
                mFallbackFrostedDrawable = d;
            }
        }

        @Override
        public void draw(Canvas canvas) {
            Rect b = getBounds();
            int w = b.width();
            int h = b.height();
            if (w <= 2 || h <= 2) return;
            float alphaF = mAlpha / 255f;
            if (alphaF <= 0.01f) return;

            Context ctx = mHost.getContext();
            int uiMode = ctx.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK;
            boolean isDark = (uiMode == Configuration.UI_MODE_NIGHT_YES);
            boolean themeChanged = (mLastUiMode != -1 && mLastUiMode != uiMode);
            mLastUiMode = uiMode;
            float density = ctx.getResources().getDisplayMetrics().density;
            float radius = mFullCapsule ? (h * 0.5f) : Math.min(28f * density, h * 0.5f);

            mRectF.set(b);
            mPath.reset();
            mPath.addRoundRect(mRectF, radius, radius, Path.Direction.CW);

            int save = canvas.save();
            canvas.clipPath(mPath);

            if (mNestedActionPill) {
                // Nested DeepShortcutView pill inside an already-blurred outer card:
                // render like HUN action button capsules (clean contrast fill, no double blur)
                int pillFill = isDark ? 0x2E000000 : 0x36FFFFFF;
                int pillA = Math.max(0, Math.min(255, Math.round(Color.alpha(pillFill) * alphaF)));
                if (pillA > 0) {
                    mTintPaint.setColor((pillFill & 0x00FFFFFF) | (pillA << 24));
                    canvas.drawRect(b, mTintPaint);
                }
            } else {
                // 1. Live GPU RenderNode blur of wallpaper + Workspace/Hotseat/widgets/icons (HUN-style)
                boolean drewLiveBlur = (mBackdrop != null)
                        && mBackdrop.drawSlice(canvas, mHost, w, h, alphaF, uiMode, density);

                // Fallback to FrostedBackdropDrawable if software canvas or API < 31
                if (!drewLiveBlur) {
                    ensureFallbackFrostedDrawable();
                    if (mFallbackFrostedDrawable != null) {
                        mHost.getLocationOnScreen(mLoc);
                        float sx = mLoc[0] + b.left;
                        float sy = mLoc[1] + b.top;
                        if (themeChanged || Float.isNaN(mLastX)
                                || Math.abs(sx - mLastX) > 0.5f
                                || Math.abs(sy - mLastY) > 0.5f
                                || Math.abs(radius - mLastR) > 0.25f) {
                            IconsBlurHook.updateDrawerFrostedDrawable(mFallbackFrostedDrawable, sx, sy, 0f, themeChanged);
                            mLastX = sx;
                            mLastY = sy;
                            mLastR = radius;
                        }
                        mFallbackFrostedDrawable.setBounds(b);
                        mFallbackFrostedDrawable.setAlpha(mAlpha);
                        mFallbackFrostedDrawable.draw(canvas);
                    }
                }

                // 2. HUN-matched Nothing OS translucent Lucent frosted tint (respects sHomeMenuOpacity + Material You)
                int baseTint = XposedInit.getFrostedBackdropColor(ctx, isDark);
                int frostedTint = GlassStyleConfig.adjustTintColor(ctx, baseTint, isDark, GlassStyleConfig.sHomeMenuOpacity);
                int tintA = Math.max(0, Math.min(255, Math.round(Color.alpha(frostedTint) * alphaF)));
                if (tintA > 0) {
                    mTintPaint.setColor((frostedTint & 0x00FFFFFF) | (tintA << 24));
                    canvas.drawRect(b, mTintPaint);
                }
            }

            // 3. Touch ripple feedback
            if (mRipple != null) {
                try {
                    mRipple.setBounds(b);
                    mRipple.draw(canvas);
                } catch (Throwable ignored) {}
            }

            canvas.restoreToCount(save);

            // 4. Border: nested action pills get subtle 1dp HUN-button neutral stroke;
            // main blurred cards get optional HUN-style directional specular gradient border.
            if (mNestedActionPill) {
                int sc = isDark ? 0x22FFFFFF : 0x3CFFFFFF;
                int sa = Math.max(0, Math.min(255, Math.round(Color.alpha(sc) * alphaF)));
                if (sa > 0) {
                    float sw = Math.max(1.0f, 1.0f * density);
                    mBorderPaint.setShader(null);
                    mBorderPaint.setStrokeWidth(sw);
                    mBorderPaint.setColor((sc & 0x00FFFFFF) | (sa << 24));
                    float half = sw * 0.5f;
                    mRectF.set(b.left + half, b.top + half, b.right - half, b.bottom - half);
                    canvas.drawRoundRect(mRectF, Math.max(0f, radius - half), Math.max(0f, radius - half), mBorderPaint);
                }
            } else if (GlassStyleConfig.sHomeMenuBorder) {
                int alpha255 = Math.max(0, Math.min(255, Math.round(255f * alphaF)));
                if (alpha255 > 0) {
                    if (mBorderGrad == null || mBorderW != w || mBorderH != h || mBorderDark != isDark) {
                        int[] gradColors = isDark
                                ? GlassStyleConfig.HUN_BORDER_COLORS_DARK
                                : GlassStyleConfig.HUN_BORDER_COLORS_LIGHT;
                        mBorderGrad = new LinearGradient(
                                b.left, b.top, b.right, b.bottom,
                                gradColors, GlassStyleConfig.BORDER_GRADIENT_STOPS, Shader.TileMode.CLAMP);
                        mBorderW = w;
                        mBorderH = h;
                        mBorderDark = isDark;
                    }
                    float sw = Math.max(1.5f, 1.05f * density);
                    mBorderPaint.setShader(mBorderGrad);
                    mBorderPaint.setAlpha(alpha255);
                    mBorderPaint.setStrokeWidth(sw);
                    float half = sw * 0.5f;
                    mRectF.set(b.left + half, b.top + half, b.right - half, b.bottom - half);
                    canvas.drawRoundRect(mRectF, Math.max(0f, radius - half), Math.max(0f, radius - half), mBorderPaint);
                }
            }
        }

        @Override
        public void setAlpha(int alpha) {
            mAlpha = alpha;
            invalidateSelf();
        }

        @Override
        public void setColorFilter(ColorFilter colorFilter) {}

        @Override
        @SuppressWarnings("deprecation")
        public int getOpacity() {
            return PixelFormat.TRANSLUCENT;
        }

        @Override
        protected boolean onStateChange(int[] state) {
            if (mRipple != null) {
                mRipple.setState(state);
                invalidateSelf();
                return true;
            }
            return super.onStateChange(state);
        }

        @Override
        public boolean isStateful() {
            return mRipple != null;
        }

        @Override
        public void setHotspot(float x, float y) {
            if (mRipple != null) mRipple.setHotspot(x, y);
        }
    }
}
