package com.nothing.blurshortcuts;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Rect;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.InsetDrawable;
import android.graphics.drawable.RippleDrawable;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.CompositionSamplingListener;
import android.view.Display;
import android.view.SurfaceControl;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.TextView;

import java.lang.ref.WeakReference;
import java.lang.reflect.Method;
import java.util.concurrent.Executor;

/**
 * Hardware-accelerated background luminance sampler using Android's SurfaceFlinger
 * CompositionSamplingListener (the same mechanism SystemUI uses to color the navigation pill).
 *
 * Samples the real composited pixels behind a floating SystemUI window (Volume, HUN, Toast)
 * without creating bitmaps or screenshots, blends with our frosted glass tint, and adapts
 * foreground text/icon colors for crisp legibility on both dark and light backgrounds.
 */
public final class SurfaceLumaSampler {

    private static final int TAG_SAMPLER_STATE = 0x7e0b9301;
    private static final int TAG_ORIG_TEXT_COLOR = 0x7e0b9302;
    private static final int TAG_ORIG_IMG_TINT = 0x7e0b9303;
    private static final int TAG_ORIG_BTN_BG = 0x7e0b9304;
    private static final int TAG_ORIG_BTN_BG_TINT = 0x7e0b9305;
    private static final int TAG_NEUTRAL_BTN_DARK = 0x7e0b9306;
    private static final int TAG_HUN_BTNS_SCANNED_DARK = 0x7e0b9307;
    private static final Object NULL_TINT_SENTINEL = new Object();

    private static volatile int sIdExpandButtonPill = -1;
    private static volatile int sIdExpandButtonIcon = -1;

    private static final int RECT_MOVE_THRESHOLD_PX = 48;
    private static final long REREGISTER_MIN_INTERVAL_MS = 120L;
    private static final int MAX_CONSECUTIVE_FAILURES = 3;

    private static final Handler sMainHandler = new Handler(Looper.getMainLooper());
    private static final Executor sMainExecutor = new Executor() {
        @Override
        public void execute(Runnable command) {
            if (Looper.myLooper() == Looper.getMainLooper()) {
                command.run();
            } else {
                sMainHandler.post(command);
            }
        }
    };

    private static Method sGetViewRootImpl;
    private static Method sGetSurfaceControl;
    private static boolean sReflectChecked;
    private static volatile boolean sSamplingAvailable = true;

    // 2-slot cached ColorStateLists (light/dark adaptive foreground) to avoid per-call allocations
    private static int sCachedTintColorA;
    private static ColorStateList sCachedTintListA;
    private static int sCachedTintColorB;
    private static ColorStateList sCachedTintListB;

    public interface Callback {
        void onAdaptiveColor(boolean isDarkBg, int fgColor, int secondaryColor);
    }

    private static final class SamplerState {
        final WeakReference<View> viewRef;
        final Callback callback;
        WeakReference<View> restoreScopeRef;
        CompositionSamplingListener listener;
        SurfaceControl registeredStopLayer;
        final Rect registeredRect = new Rect();
        final int[] tmpLoc = new int[2];
        final Rect tmpRect = new Rect();
        int tintArgb;
        float lastRawLuma = -1f;
        Boolean lastDarkBg;
        int registerGen = 0;
        int lastSampleGen = -1;
        int consecutiveFailures = 0;
        int scNullRetries = 0;
        long lastScNullUptime = 0L;
        long lastRegisterUptime;
        boolean attachListenerAdded;
        View.OnAttachStateChangeListener detachListener;
        boolean pending;
        boolean pendingDarkBg;
        int pendingFg;
        int pendingSec;
        boolean deferredReregisterPending;
        final Runnable applyRunnable = new Runnable() {
            @Override
            public void run() {
                pending = false;
                View v = viewRef.get();
                if (v == null || !v.isAttachedToWindow()) return;
                try {
                    callback.onAdaptiveColor(pendingDarkBg, pendingFg, pendingSec);
                } catch (Throwable ignored) {}
            }
        };
        final Runnable deferredReregisterRunnable = new Runnable() {
            @Override
            public void run() {
                deferredReregisterPending = false;
                View v = viewRef.get();
                if (v != null && v.isAttachedToWindow() && v.isShown()) {
                    attachOrUpdate(v, tintArgb, null);
                }
            }
        };

        SamplerState(View v, Callback cb, int tint) {
            this.viewRef = new WeakReference<>(v);
            this.callback = cb;
            this.tintArgb = tint;
        }
    }

    private SurfaceLumaSampler() {}

    public static boolean isAvailable() {
        return sSamplingAvailable && Build.VERSION.SDK_INT >= 29;
    }

    public static boolean hasState(View view) {
        return view != null && (view.getTag(TAG_SAMPLER_STATE) instanceof SamplerState);
    }

    public static boolean isRegistered(View view) {
        if (view == null) return false;
        Object tag = view.getTag(TAG_SAMPLER_STATE);
        return (tag instanceof SamplerState) && ((SamplerState) tag).listener != null;
    }

    public static boolean hasValidSample(View view) {
        if (view == null) return false;
        Object tag = view.getTag(TAG_SAMPLER_STATE);
        if (!(tag instanceof SamplerState)) return false;
        SamplerState st = (SamplerState) tag;
        return st.listener != null
                && st.lastRawLuma >= 0f
                && st.lastDarkBg != null;
    }

    public static boolean isAttached(View view) {
        return isRegistered(view);
    }

    public static void setRestoreScope(View view, View restoreScope) {
        if (view == null || restoreScope == null) return;
        Object tag = view.getTag(TAG_SAMPLER_STATE);
        if (tag instanceof SamplerState) {
            ((SamplerState) tag).restoreScopeRef = new WeakReference<>(restoreScope);
        }
    }

    /**
     * Lightweight hot-path tint update without reflection or Callback allocation.
     * Re-evaluates adaptive contrast only when tint changes and a luma sample exists.
     */
    public static void updateTint(View view, int tintArgb) {
        if (view == null) return;
        Object tag = view.getTag(TAG_SAMPLER_STATE);
        if (!(tag instanceof SamplerState)) return;
        SamplerState state = (SamplerState) tag;
        if (state.tintArgb != tintArgb) {
            state.tintArgb = tintArgb;
            if (state.lastRawLuma >= 0f) {
                dispatchLuma(state, state.lastRawLuma, view.getContext());
            }
        }
    }

    private static void ensureReflection() {
        if (sReflectChecked) return;
        sReflectChecked = true;
        try {
            sGetViewRootImpl = View.class.getMethod("getViewRootImpl");
            sGetViewRootImpl.setAccessible(true);
            Class<?> vriCls = Class.forName("android.view.ViewRootImpl");
            sGetSurfaceControl = vriCls.getMethod("getSurfaceControl");
            sGetSurfaceControl.setAccessible(true);
        } catch (Throwable t) {
            sSamplingAvailable = false;
        }
    }

    private static SurfaceControl getSurfaceControl(View v) {
        if (v == null || !sSamplingAvailable) return null;
        ensureReflection();
        if (sGetViewRootImpl == null || sGetSurfaceControl == null) return null;
        try {
            Object vri = sGetViewRootImpl.invoke(v);
            if (vri == null && v.getRootView() != null) {
                vri = sGetViewRootImpl.invoke(v.getRootView());
            }
            if (vri != null) {
                Object sc = sGetSurfaceControl.invoke(vri);
                if (sc instanceof SurfaceControl && ((SurfaceControl) sc).isValid()) {
                    return (SurfaceControl) sc;
                }
            }
        } catch (Throwable ignored) {}
        return null;
    }

    private static ColorStateList getCachedColorStateList(int color) {
        if (sCachedTintListA != null && sCachedTintColorA == color) return sCachedTintListA;
        if (sCachedTintListB != null && sCachedTintColorB == color) return sCachedTintListB;
        ColorStateList csl = ColorStateList.valueOf(color);
        if (sCachedTintListA == null) {
            sCachedTintColorA = color;
            sCachedTintListA = csl;
        } else {
            sCachedTintColorB = color;
            sCachedTintListB = csl;
        }
        return csl;
    }

    /**
     * Attaches or updates a CompositionSamplingListener on the given SystemUI view.
     * Safe and allocation-free on hot draw paths: callers can pass null callback once hasState(view) is true.
     * Caches SurfaceControl per SamplerState and throttles re-registration (>=48px move and >=120ms,
     * scheduling a deferred retry when motion stops within the 120ms window).
     */
    public static void attachOrUpdate(final View view, int tintArgb, Callback callback) {
        if (view == null || !sSamplingAvailable || Build.VERSION.SDK_INT < 29) return;
        if (!view.isAttachedToWindow() || !view.isShown()) return;
        int w = view.getWidth();
        int h = view.getHeight();
        if (w <= 4 || h <= 4) return;

        Object tag = view.getTag(TAG_SAMPLER_STATE);
        final SamplerState state;
        if (tag instanceof SamplerState) {
            state = (SamplerState) tag;
            boolean tintChanged = (state.tintArgb != tintArgb);
            state.tintArgb = tintArgb;
            if (tintChanged && state.lastRawLuma >= 0f) {
                dispatchLuma(state, state.lastRawLuma, view.getContext());
            }
        } else {
            if (callback == null) return;
            state = new SamplerState(view, callback, tintArgb);
            view.setTag(TAG_SAMPLER_STATE, state);
        }

        if (!state.attachListenerAdded) {
            state.attachListenerAdded = true;
            state.detachListener = new View.OnAttachStateChangeListener() {
                @Override
                public void onViewAttachedToWindow(View v) {}

                @Override
                public void onViewDetachedFromWindow(View v) {
                    detach(v);
                }
            };
            view.addOnAttachStateChangeListener(state.detachListener);
        }

        if (state.consecutiveFailures >= MAX_CONSECUTIVE_FAILURES) {
            return;
        }

        long now = SystemClock.uptimeMillis();

        // Reuse cached SurfaceControl while valid to avoid per-call reflection; backoff if null
        SurfaceControl sc = state.registeredStopLayer;
        boolean scChanged = false;
        if (sc == null || !sc.isValid()) {
            if (state.scNullRetries > 0) {
                long backoff = (state.scNullRetries >= MAX_CONSECUTIVE_FAILURES) ? 1000L : REREGISTER_MIN_INTERVAL_MS;
                if ((now - state.lastScNullUptime) < backoff) {
                    return;
                }
            }
            sc = getSurfaceControl(view);
            if (sc == null) {
                state.scNullRetries++;
                state.lastScNullUptime = now;
                return;
            }
            state.scNullRetries = 0;
            scChanged = (sc != state.registeredStopLayer);
        }

        view.getLocationOnScreen(state.tmpLoc);
        int l = state.tmpLoc[0];
        int t = state.tmpLoc[1];
        int r = l + w;
        int b = t + h;
        // Inset slightly so rounded corners / borders outside the card don't skew luminance
        int insetX = Math.min(w / 8, 24);
        int insetY = Math.min(h / 8, 24);
        state.tmpRect.set(l + insetX, t + insetY, Math.max(l + insetX + 2, r - insetX), Math.max(t + insetY + 2, b - insetY));
        if (state.tmpRect.left < 0) state.tmpRect.left = 0;
        if (state.tmpRect.top < 0) state.tmpRect.top = 0;
        if (state.tmpRect.width() <= 2 || state.tmpRect.height() <= 2) return;

        boolean rectMoved = state.registeredRect.isEmpty()
                || Math.abs(state.tmpRect.left - state.registeredRect.left) > RECT_MOVE_THRESHOLD_PX
                || Math.abs(state.tmpRect.top - state.registeredRect.top) > RECT_MOVE_THRESHOLD_PX
                || Math.abs(state.tmpRect.right - state.registeredRect.right) > RECT_MOVE_THRESHOLD_PX
                || Math.abs(state.tmpRect.bottom - state.registeredRect.bottom) > RECT_MOVE_THRESHOLD_PX;

        if (state.listener != null && !scChanged) {
            if (!rectMoved) {
                return;
            }
            long elapsed = now - state.lastRegisterUptime;
            if (elapsed < REREGISTER_MIN_INTERVAL_MS) {
                if (!state.deferredReregisterPending) {
                    state.deferredReregisterPending = true;
                    sMainHandler.postDelayed(state.deferredReregisterRunnable,
                            Math.max(16L, REREGISTER_MIN_INTERVAL_MS - elapsed));
                }
                return;
            }
        }

        unregisterInternal(state, !scChanged);

        try {
            final int myRegGen = ++state.registerGen;
            state.listener = new CompositionSamplingListener(sMainExecutor) {
                @Override
                public void onSampleCollected(float medianLuma) {
                    if (state.listener != this || state.registerGen != myRegGen) return;
                    View v = state.viewRef.get();
                    if (v == null || !v.isAttachedToWindow()) {
                        unregisterInternal(state, false);
                        return;
                    }
                    state.lastSampleGen = myRegGen;
                    state.lastRawLuma = medianLuma;
                    dispatchLuma(state, medianLuma, v.getContext());
                }
            };
            int displayId = Display.DEFAULT_DISPLAY;
            Display d = view.getDisplay();
            if (d != null) displayId = d.getDisplayId();
            state.registeredStopLayer = sc;
            state.registeredRect.set(state.tmpRect);
            state.lastRegisterUptime = now;
            CompositionSamplingListener.register(state.listener, displayId, sc, state.registeredRect);
            state.consecutiveFailures = 0;
        } catch (Throwable t1) {
            unregisterInternal(state, false);
            if (t1 instanceof NoClassDefFoundError || t1 instanceof NoSuchMethodError || t1 instanceof SecurityException) {
                sSamplingAvailable = false;
            } else {
                state.consecutiveFailures++;
            }
        }
    }

    private static void dispatchLuma(SamplerState state, float rawLuma, Context ctx) {
        if (ctx == null) return;
        float effLuma = GlassStyleConfig.blendLuminanceWithTint(rawLuma, state.tintArgb);
        boolean isDarkBg;
        if (state.lastDarkBg != null) {
            isDarkBg = state.lastDarkBg ? (effLuma < 0.52f) : (effLuma < 0.45f);
            if (isDarkBg == state.lastDarkBg.booleanValue()) {
                return;
            }
        } else {
            isDarkBg = (effLuma < 0.48f);
        }
        state.lastDarkBg = isDarkBg;
        state.pendingDarkBg = isDarkBg;
        state.pendingFg = GlassStyleConfig.getAdaptiveForegroundColor(ctx, isDarkBg);
        state.pendingSec = GlassStyleConfig.getAdaptiveSecondaryColor(ctx, isDarkBg);
        if (!state.pending) {
            state.pending = true;
            sMainHandler.post(state.applyRunnable);
        }
    }

    private static void unregisterInternal(SamplerState state, boolean preserveLastSample) {
        if (state == null) return;
        state.registerGen++;
        if (state.pending) {
            sMainHandler.removeCallbacks(state.applyRunnable);
            state.pending = false;
        }
        if (state.deferredReregisterPending) {
            sMainHandler.removeCallbacks(state.deferredReregisterRunnable);
            state.deferredReregisterPending = false;
        }
        if (state.listener != null) {
            try { CompositionSamplingListener.unregister(state.listener); } catch (Throwable ignored) {}
            try { state.listener.destroy(); } catch (Throwable ignored) {}
            state.listener = null;
        }
        state.registeredStopLayer = null;
        state.registeredRect.setEmpty();
        if (!preserveLastSample) {
            state.lastRawLuma = -1f;
            state.lastDarkBg = null;
            state.lastSampleGen = -1;
        }
    }

    public static void detach(View view) {
        if (view == null) return;
        Object tag = view.getTag(TAG_SAMPLER_STATE);
        if (tag instanceof SamplerState) {
            SamplerState state = (SamplerState) tag;
            unregisterInternal(state, false);
            if (state.detachListener != null) {
                try { view.removeOnAttachStateChangeListener(state.detachListener); } catch (Throwable ignored) {}
                state.detachListener = null;
            }
            state.attachListenerAdded = false;
            view.setTag(TAG_SAMPLER_STATE, null);
            if (state.restoreScopeRef != null) {
                View scope = state.restoreScopeRef.get();
                if (scope != null) {
                    restoreOriginalColors(scope);
                }
                state.restoreScopeRef = null;
            }
        }
    }

    /**
     * Tints TextViews (and optionally monochrome ImageViews) inside a container.
     * When saveOriginal is true, original ColorStateLists are stored in view tags so
     * restoreOriginalColors() can cleanly revert them (e.g. when a HUN enters the opaque shade).
     */
    public static void applyToSubtree(View root, int fgColor, int secondaryColor,
                                      boolean saveOriginal, boolean tintImages, boolean skipViewsWithBg) {
        if (root == null) return;
        if (root instanceof TextView) {
            TextView tv = (TextView) root;
            if (!tv.isEnabled()) return;
            if (saveOriginal && tv.getTag(TAG_ORIG_TEXT_COLOR) == null) {
                ColorStateList orig = tv.getTextColors();
                if (orig != null) tv.setTag(TAG_ORIG_TEXT_COLOR, orig);
            }
            float secThresholdPx = 13f * tv.getResources().getDisplayMetrics().scaledDensity;
            int targetColor = (tv.getTextSize() < secThresholdPx && tv.getAlpha() < 0.85f) ? secondaryColor : fgColor;
            if (tv.getCurrentTextColor() != targetColor) {
                tv.setTextColor(targetColor);
            }
            return;
        }
        if (tintImages && root instanceof ImageView) {
            ImageView iv = (ImageView) root;
            if (!iv.isEnabled() || iv.isSelected() || iv.isActivated()) {
                return;
            }
            if (skipViewsWithBg && iv.getBackground() != null) {
                return;
            }
            if (saveOriginal && iv.getTag(TAG_ORIG_IMG_TINT) == null) {
                ColorStateList orig = iv.getImageTintList();
                iv.setTag(TAG_ORIG_IMG_TINT, orig != null ? orig : NULL_TINT_SENTINEL);
            }
            ColorStateList targetCsl = getCachedColorStateList(fgColor);
            ColorStateList cur = iv.getImageTintList();
            if (cur != targetCsl && (cur == null || cur.getDefaultColor() != fgColor)) {
                iv.setImageTintList(targetCsl);
            }
            return;
        }
        if (root instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) root;
            int n = vg.getChildCount();
            for (int i = 0; i < n; i++) {
                View child = vg.getChildAt(i);
                if (child == null || child.getVisibility() == View.GONE) continue;
                applyToSubtree(child, fgColor, secondaryColor, saveOriginal, tintImages, skipViewsWithBg);
            }
        }
    }

    /**
     * Neutralizes theme-colored HUN action buttons (EmphasizedNotificationButton / SmartReply pills)
     * and the expand button pill in dark mode so they stay neutral glass like in light mode,
     * saving originals for restoreOriginalColors() when the HUN enters the stock shade.
     */
    public static void neutralizeHunButtons(View row, boolean isDarkTheme, boolean isDarkBg, int fgColor) {
        if (row == null || !isDarkTheme) return;
        Boolean prevScanned = (Boolean) row.getTag(TAG_HUN_BTNS_SCANNED_DARK);
        if (prevScanned != null && prevScanned.booleanValue() == isDarkBg) {
            return;
        }
        Context ctx = row.getContext();
        if (ctx == null) return;
        if (sIdExpandButtonPill < 0) {
            try {
                sIdExpandButtonPill = ctx.getResources().getIdentifier("expand_button_pill", "id", "android");
                sIdExpandButtonIcon = ctx.getResources().getIdentifier("expand_button_icon", "id", "android");
            } catch (Throwable ignored) {
                sIdExpandButtonPill = 0;
                sIdExpandButtonIcon = 0;
            }
        }
        float density = ctx.getResources().getDisplayMetrics().density;
        neutralizeHunButtonsRecursive(row, isDarkBg, fgColor, density);
        row.setTag(TAG_HUN_BTNS_SCANNED_DARK, Boolean.valueOf(isDarkBg));
    }

    private static void neutralizeHunButtonsRecursive(View view, boolean isDarkBg, int fgColor, float density) {
        if (view == null || view.getVisibility() == View.GONE) return;

        int id = view.getId();
        if (sIdExpandButtonPill > 0 && id == sIdExpandButtonPill) {
            applyNeutralPillBackground(view, isDarkBg, density, 999f, 0, false);
        } else if (sIdExpandButtonIcon > 0 && id == sIdExpandButtonIcon && view instanceof ImageView) {
            ImageView iv = (ImageView) view;
            if (iv.getTag(TAG_ORIG_IMG_TINT) == null) {
                ColorStateList orig = iv.getImageTintList();
                iv.setTag(TAG_ORIG_IMG_TINT, orig != null ? orig : NULL_TINT_SENTINEL);
            }
            ColorStateList targetCsl = getCachedColorStateList(fgColor);
            ColorStateList cur = iv.getImageTintList();
            if (cur != targetCsl && (cur == null || cur.getDefaultColor() != fgColor)) {
                iv.setImageTintList(targetCsl);
            }
            return;
        } else if (view instanceof Button) {
            Button btn = (Button) view;
            if (!btn.isEnabled()) return;
            if (btn.getTag(TAG_ORIG_TEXT_COLOR) == null) {
                ColorStateList origText = btn.getTextColors();
                if (origText != null) btn.setTag(TAG_ORIG_TEXT_COLOR, origText);
            }
            if (btn.getCurrentTextColor() != fgColor) {
                btn.setTextColor(fgColor);
            }
            Drawable bg = btn.getBackground();
            boolean isEmphasized = "com.android.internal.widget.EmphasizedNotificationButton".equals(btn.getClass().getName());
            boolean hasPillBg = isEmphasized || isPillButtonBackground(bg);
            if (hasPillBg && bg != null) {
                int vInsetPx = isEmphasized ? Math.round(4f * density) : 0;
                applyNeutralPillBackground(btn, isDarkBg, density, 20f * density, vInsetPx, true);
            }
            return;
        }

        if (view instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) view;
            int n = vg.getChildCount();
            for (int i = 0; i < n; i++) {
                View child = vg.getChildAt(i);
                if (child != null && child.getVisibility() != View.GONE) {
                    neutralizeHunButtonsRecursive(child, isDarkBg, fgColor, density);
                }
            }
        }
    }

    private static boolean isPillButtonBackground(Drawable bg) {
        if (bg == null) return false;
        if (bg instanceof GradientDrawable) return true;
        if (bg instanceof InsetDrawable) return true;
        if (bg instanceof RippleDrawable) {
            RippleDrawable rd = (RippleDrawable) bg;
            int count = rd.getNumberOfLayers();
            for (int i = 0; i < count; i++) {
                if (rd.getId(i) == android.R.id.mask) continue;
                Drawable layer = rd.getDrawable(i);
                if (layer instanceof InsetDrawable || layer instanceof GradientDrawable) {
                    return true;
                }
            }
        }
        return false;
    }

    private static void applyNeutralPillBackground(View v, boolean isDarkBg, float density,
                                                   float cornerRadiusPx, int vInsetPx, boolean withRipple) {
        Boolean prevDark = (Boolean) v.getTag(TAG_NEUTRAL_BTN_DARK);
        if (prevDark != null && prevDark.booleanValue() == isDarkBg) {
            return;
        }
        if (v.getTag(TAG_ORIG_BTN_BG) == null) {
            Drawable origBg = v.getBackground();
            v.setTag(TAG_ORIG_BTN_BG, origBg != null ? origBg : NULL_TINT_SENTINEL);
            ColorStateList origTint = v.getBackgroundTintList();
            v.setTag(TAG_ORIG_BTN_BG_TINT, origTint != null ? origTint : NULL_TINT_SENTINEL);
        }

        int pl = v.getPaddingLeft();
        int pt = v.getPaddingTop();
        int pr = v.getPaddingRight();
        int pb = v.getPaddingBottom();

        GradientDrawable shape = new GradientDrawable();
        shape.setShape(GradientDrawable.RECTANGLE);
        shape.setCornerRadius(cornerRadiusPx);
        shape.setColor(isDarkBg ? 0x24FFFFFF : 0x16000000);
        shape.setStroke(Math.max(1, Math.round(1.0f * density)), isDarkBg ? 0x2BFFFFFF : 0x24000000);

        Drawable content = (vInsetPx > 0) ? new InsetDrawable(shape, 0, vInsetPx, 0, vInsetPx) : shape;
        Drawable finalBg;
        if (withRipple) {
            GradientDrawable maskShape = new GradientDrawable();
            maskShape.setShape(GradientDrawable.RECTANGLE);
            maskShape.setCornerRadius(cornerRadiusPx);
            maskShape.setColor(0xFF000000);
            Drawable mask = (vInsetPx > 0) ? new InsetDrawable(maskShape, 0, vInsetPx, 0, vInsetPx) : maskShape;
            finalBg = new RippleDrawable(
                    ColorStateList.valueOf(isDarkBg ? 0x33FFFFFF : 0x22000000),
                    content,
                    mask);
        } else {
            finalBg = content;
        }

        try { v.setBackgroundTintList(null); } catch (Throwable ignored) {}
        v.setBackground(finalBg);
        v.setPadding(pl, pt, pr, pb);
        v.setTag(TAG_NEUTRAL_BTN_DARK, Boolean.valueOf(isDarkBg));
    }

    /** Restores original text/icon colors and button backgrounds saved by applyToSubtree / neutralizeHunButtons. */
    public static void restoreOriginalColors(View root) {
        if (root == null) return;
        root.setTag(TAG_HUN_BTNS_SCANNED_DARK, null);
        Object origBtnBg = root.getTag(TAG_ORIG_BTN_BG);
        if (origBtnBg != null) {
            int pl = root.getPaddingLeft();
            int pt = root.getPaddingTop();
            int pr = root.getPaddingRight();
            int pb = root.getPaddingBottom();
            root.setBackground(origBtnBg instanceof Drawable ? (Drawable) origBtnBg : null);
            root.setPadding(pl, pt, pr, pb);
            root.setTag(TAG_ORIG_BTN_BG, null);
            Object origBtnTint = root.getTag(TAG_ORIG_BTN_BG_TINT);
            if (origBtnTint != null) {
                try {
                    root.setBackgroundTintList(origBtnTint instanceof ColorStateList ? (ColorStateList) origBtnTint : null);
                } catch (Throwable ignored) {}
                root.setTag(TAG_ORIG_BTN_BG_TINT, null);
            }
            root.setTag(TAG_NEUTRAL_BTN_DARK, null);
        }
        if (root instanceof TextView) {
            TextView tv = (TextView) root;
            Object orig = tv.getTag(TAG_ORIG_TEXT_COLOR);
            if (orig instanceof ColorStateList) {
                tv.setTextColor((ColorStateList) orig);
                tv.setTag(TAG_ORIG_TEXT_COLOR, null);
            }
            return;
        }
        if (root instanceof ImageView) {
            ImageView iv = (ImageView) root;
            Object orig = iv.getTag(TAG_ORIG_IMG_TINT);
            if (orig != null) {
                iv.setImageTintList(orig instanceof ColorStateList ? (ColorStateList) orig : null);
                iv.setTag(TAG_ORIG_IMG_TINT, null);
            }
            return;
        }
        if (root instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) root;
            int n = vg.getChildCount();
            for (int i = 0; i < n; i++) {
                View child = vg.getChildAt(i);
                if (child != null) restoreOriginalColors(child);
            }
        }
    }
}
