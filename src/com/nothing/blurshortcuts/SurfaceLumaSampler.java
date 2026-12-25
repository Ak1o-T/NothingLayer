package com.nothing.blurshortcuts;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Rect;
import android.graphics.drawable.Drawable;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.view.CompositionSamplingListener;
import android.view.Display;
import android.view.SurfaceControl;
import android.view.View;
import android.view.ViewGroup;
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
    private static final Object NULL_TINT_SENTINEL = new Object();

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
    private static boolean sSamplingAvailable = true;

    public interface Callback {
        void onAdaptiveColor(boolean isDarkBg, int fgColor, int secondaryColor);
    }

    private static final class SamplerState {
        final WeakReference<View> viewRef;
        final Callback callback;
        CompositionSamplingListener listener;
        SurfaceControl registeredStopLayer;
        final Rect registeredRect = new Rect();
        final int[] tmpLoc = new int[2];
        final Rect tmpRect = new Rect();
        int tintArgb;
        float lastRawLuma = -1f;
        Boolean lastDarkBg;
        boolean attachListenerAdded;
        View.OnAttachStateChangeListener detachListener;

        SamplerState(View v, Callback cb, int tint) {
            this.viewRef = new WeakReference<>(v);
            this.callback = cb;
            this.tintArgb = tint;
        }
    }

    private SurfaceLumaSampler() {}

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

    /**
     * Attaches or updates a CompositionSamplingListener on the given SystemUI view.
     * Safe to call repeatedly from draw() / layout hooks: re-registers only when the view's
     * screen rect changes meaningfully (>12px) or SurfaceControl changes.
     */
    public static void attachOrUpdate(final View view, int tintArgb, Callback callback) {
        if (view == null || callback == null || !sSamplingAvailable || Build.VERSION.SDK_INT < 29) return;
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

        SurfaceControl sc = getSurfaceControl(view);
        if (sc == null) return;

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
                || Math.abs(state.tmpRect.left - state.registeredRect.left) > 12
                || Math.abs(state.tmpRect.top - state.registeredRect.top) > 12
                || Math.abs(state.tmpRect.right - state.registeredRect.right) > 12
                || Math.abs(state.tmpRect.bottom - state.registeredRect.bottom) > 12;

        if (state.listener != null && state.registeredStopLayer == sc && !rectMoved) {
            return;
        }

        unregisterInternal(state);

        try {
            state.listener = new CompositionSamplingListener(sMainExecutor) {
                @Override
                public void onSampleCollected(float medianLuma) {
                    View v = state.viewRef.get();
                    if (v == null || !v.isAttachedToWindow()) {
                        unregisterInternal(state);
                        return;
                    }
                    state.lastRawLuma = medianLuma;
                    dispatchLuma(state, medianLuma, v.getContext());
                }
            };
            int displayId = Display.DEFAULT_DISPLAY;
            Display d = view.getDisplay();
            if (d != null) displayId = d.getDisplayId();
            state.registeredStopLayer = sc;
            state.registeredRect.set(state.tmpRect);
            CompositionSamplingListener.register(state.listener, displayId, sc, state.registeredRect);
        } catch (Throwable t1) {
            unregisterInternal(state);
            if (t1 instanceof NoClassDefFoundError || t1 instanceof NoSuchMethodError || t1 instanceof SecurityException) {
                sSamplingAvailable = false;
            }
        }
    }

    private static void dispatchLuma(SamplerState state, float rawLuma, Context ctx) {
        if (ctx == null) return;
        float effLuma = GlassStyleConfig.blendLuminanceWithTint(rawLuma, state.tintArgb);
        boolean isDarkBg;
        if (state.lastDarkBg != null) {
            isDarkBg = state.lastDarkBg ? (effLuma < 0.52f) : (effLuma < 0.45f);
        } else {
            isDarkBg = (effLuma < 0.48f);
        }
        state.lastDarkBg = isDarkBg;
        int fg = GlassStyleConfig.getAdaptiveForegroundColor(ctx, isDarkBg);
        int sec = GlassStyleConfig.getAdaptiveSecondaryColor(ctx, isDarkBg);
        try {
            state.callback.onAdaptiveColor(isDarkBg, fg, sec);
        } catch (Throwable ignored) {}
    }

    private static void unregisterInternal(SamplerState state) {
        if (state == null) return;
        if (state.listener != null) {
            try { CompositionSamplingListener.unregister(state.listener); } catch (Throwable ignored) {}
            try { state.listener.destroy(); } catch (Throwable ignored) {}
            state.listener = null;
        }
        state.registeredStopLayer = null;
        state.registeredRect.setEmpty();
    }

    public static void detach(View view) {
        if (view == null) return;
        Object tag = view.getTag(TAG_SAMPLER_STATE);
        if (tag instanceof SamplerState) {
            SamplerState state = (SamplerState) tag;
            unregisterInternal(state);
            if (state.detachListener != null) {
                try { view.removeOnAttachStateChangeListener(state.detachListener); } catch (Throwable ignored) {}
                state.detachListener = null;
            }
            state.attachListenerAdded = false;
            view.setTag(TAG_SAMPLER_STATE, null);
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
            if (saveOriginal && tv.getTag(TAG_ORIG_TEXT_COLOR) == null) {
                ColorStateList orig = tv.getTextColors();
                if (orig != null) tv.setTag(TAG_ORIG_TEXT_COLOR, orig);
            }
            int targetColor = (tv.getTextSize() < 34f && tv.getAlpha() < 0.85f) ? secondaryColor : fgColor;
            if (tv.getCurrentTextColor() != targetColor) {
                tv.setTextColor(targetColor);
            }
            return;
        }
        if (tintImages && root instanceof ImageView) {
            ImageView iv = (ImageView) root;
            if (skipViewsWithBg && iv.getBackground() != null) {
                return;
            }
            // Skip selected/activated pill buttons (e.g. active ringer mode circle)
            if (skipViewsWithBg && (iv.isSelected() || iv.isActivated())) {
                return;
            }
            if (saveOriginal && iv.getTag(TAG_ORIG_IMG_TINT) == null) {
                ColorStateList orig = iv.getImageTintList();
                iv.setTag(TAG_ORIG_IMG_TINT, orig != null ? orig : NULL_TINT_SENTINEL);
            }
            iv.setImageTintList(ColorStateList.valueOf(fgColor));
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

    /** Restores original text/icon colors saved by applyToSubtree(..., saveOriginal=true). */
    public static void restoreOriginalColors(View root) {
        if (root == null) return;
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
