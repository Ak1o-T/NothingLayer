package com.nothing.blurshortcuts;

import android.app.Dialog;
import android.content.Context;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.content.res.Resources;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.LayerDrawable;
import android.os.Build;
import android.util.Log;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.view.ViewTreeObserver;
import android.view.Window;

import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Collections;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.ConcurrentHashMap;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;

/**
 * SystemUI Volume Dialog frosted glass hooks, BlurredCapsuleDrawable, and adaptive contrast.
 */
public final class VolumeGlassHooks {

    private static final String TAG = "NothingLayer";

    private static final int TAG_KEY_VOL_PREDRAW = 0x7e0b9110;
    private static final int TAG_KEY_VOL_CAPTIONS_HIDDEN = 0x7e0b9115;
    private static final int TAG_KEY_VOL_DECOR_HOOKED = 0x7e0b9118;
    private static final int TAG_KEY_VOL_ATTACH_HOOKED = 0x7e0b9119;
    private static final int TAG_KEY_VOL_STYLE_SIG = 0x7e0b911e;

    // Android 15+ (API 35+) VRR frame-rate boost for VolumeDialog animations so LTPO does not drop
    // to 60Hz when the auto-dismiss close animation starts after 2.5-3s of touch idle.
    private static volatile Method sSetRequestedFrameRateMethod;
    private static volatile float sFrameRateCategoryHigh = Float.NaN;
    private static volatile float sFrameRateCategoryDefault = Float.NaN;
    private static volatile boolean sFrameRateApiResolved = false;

    private static void ensureFrameRateApi() {
        if (sFrameRateApiResolved) return;
        sFrameRateApiResolved = true;
        if (Build.VERSION.SDK_INT < 35) return;
        try {
            sSetRequestedFrameRateMethod = View.class.getMethod("setRequestedFrameRate", float.class);
            Field fHigh = View.class.getField("REQUESTED_FRAME_RATE_CATEGORY_HIGH");
            Field fDef = View.class.getField("REQUESTED_FRAME_RATE_CATEGORY_DEFAULT");
            sFrameRateCategoryHigh = fHigh.getFloat(null);
            sFrameRateCategoryDefault = fDef.getFloat(null);
        } catch (Throwable ignored) {
            sSetRequestedFrameRateMethod = null;
        }
    }

    private static void requestHighFrameRate(View v, boolean high) {
        if (v == null || Build.VERSION.SDK_INT < 35) return;
        ensureFrameRateApi();
        Method m = sSetRequestedFrameRateMethod;
        if (m == null) return;
        try {
            float val = high ? sFrameRateCategoryHigh : sFrameRateCategoryDefault;
            if (!Float.isNaN(val)) {
                m.invoke(v, val);
            }
        } catch (Throwable ignored) {}
    }

    private static volatile boolean sPrefVolumeBlur = true;

    private static int sVolCornerRadiusPx = -1;
    private static int sVolBlurRadiusPx = -1;
    private static float sVolCachedDensity = -1f;

    private static int sIdExpandContainer = -1;
    private static int sIdVolumeBg = -1;
    private static int sIdRingerBg = -1;
    private static int sIdCaptions = -1;
    private static int sIdA11y = -1;
    private static int sIdAssistant = -1;

    private static final ConcurrentHashMap<Class<?>, Field> sVolDialogFieldCache = new ConcurrentHashMap<>();
    private static final Set<View> sVolumeStyledViews =
            Collections.synchronizedSet(Collections.newSetFromMap(new WeakHashMap<View, Boolean>()));

    private VolumeGlassHooks() {}

    public static void updatePrefs(boolean volumeBlur) {
        sPrefVolumeBlur = volumeBlur;
    }

    public static void refreshVisuals() {
        try {
            synchronized (sVolumeStyledViews) {
                boolean mainVolHasSample = false;
                if (sIdVolumeBg != 0) {
                    for (View mv : sVolumeStyledViews) {
                        if (mv != null && mv.getId() == sIdVolumeBg && SurfaceLumaSampler.hasValidSample(mv)) {
                            mainVolHasSample = true;
                            break;
                        }
                    }
                }
                for (View v : sVolumeStyledViews) {
                    if (v != null) {
                        Drawable bg = v.getBackground();
                        if (bg instanceof BlurredCapsuleDrawable) {
                            Context vctx = v.getContext();
                            if (vctx != null && vctx.getResources() != null) {
                                boolean isDark = HookUtils.isDarkMode(vctx);
                                boolean adaptiveActive = SurfaceLumaSampler.hasValidSample(v);
                                if (!adaptiveActive && !SurfaceLumaSampler.hasState(v)) {
                                    adaptiveActive = mainVolHasSample;
                                }
                                int tintColor = GlassStyleConfig.applyLightReadabilityBoost(
                                        GlassStyleConfig.adjustTintColor(
                                                vctx, XposedInit.getFrostedBackdropColor(vctx, isDark), isDark, GlassStyleConfig.sVolOpacity),
                                        isDark, GlassStyleConfig.sVolOpacity, GlassStyleConfig.VOL_LIGHT_TINT_ALPHA_BOOST,
                                        adaptiveActive);
                                int strokeColor = isDark
                                        ? GlassStyleConfig.VOLUME_STROKE_COLOR_DARK
                                        : GlassStyleConfig.VOLUME_STROKE_COLOR_LIGHT;
                                int strokeWidth = GlassStyleConfig.sVolBorder
                                        ? Math.max(2, Math.round(1.0f * vctx.getResources().getDisplayMetrics().density))
                                        : 0;
                                int cornerRadius = sVolCornerRadiusPx;
                                if (v.getWidth() > 0) {
                                    int halfW = v.getWidth() / 2;
                                    if (halfW > 0 && halfW <= cornerRadius * 2) cornerRadius = halfW;
                                }
                                int blurRadius = Math.round(GlassStyleConfig.sVolBlurDp * vctx.getResources().getDisplayMetrics().density);
                                BlurredCapsuleDrawable bcd = (BlurredCapsuleDrawable) bg;
                                bcd.updateBlur(blurRadius, cornerRadius);
                                bcd.setColor(tintColor);
                                bcd.setSpecularStyle(isDark, vctx.getResources().getDisplayMetrics().density);
                                bcd.setStroke(strokeWidth, strokeColor);
                            }
                        }
                        if (v.isAttachedToWindow()) {
                            v.invalidate();
                        }
                    }
                }
            }
        } catch (Throwable ignored) {}
    }

    public static void initSystemUI(ClassLoader cl) {
        try {
            Class<?> volDialogClass = cl.loadClass("com.android.systemui.volume.dialog.VolumeDialog");
            Log.e(TAG, "Found VolumeDialog class: " + volDialogClass);

            XC_MethodHook volDecorHook = new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) throws Throwable {
                    android.app.Dialog dialog = null;
                    if (param.thisObject instanceof android.app.Dialog) {
                        dialog = (android.app.Dialog) param.thisObject;
                    } else if (param.thisObject != null) {
                        Class<?> objCls = param.thisObject.getClass();
                        Field dField = sVolDialogFieldCache.get(objCls);
                        if (dField == null && !sVolDialogFieldCache.containsKey(objCls)) {
                            dField = HookUtils.findFieldSafe(objCls, "mDialog");
                            if (dField == null) dField = HookUtils.findFieldSafe(objCls, "dialog");
                            if (dField != null) sVolDialogFieldCache.put(objCls, dField);
                        }
                        if (dField != null) {
                            try {
                                Object dObj = dField.get(param.thisObject);
                                if (dObj instanceof android.app.Dialog) dialog = (android.app.Dialog) dObj;
                            } catch (Throwable ignored) {}
                        }
                    }
                    if (dialog != null && dialog.getWindow() != null) {
                        final View decor = dialog.getWindow().getDecorView();
                        if (decor != null) {
                            styleVolumeDialog(decor);
                            if (decor.getTag(TAG_KEY_VOL_DECOR_HOOKED) == null) {
                                decor.setTag(TAG_KEY_VOL_DECOR_HOOKED, Boolean.TRUE);
                                decor.addOnLayoutChangeListener(new View.OnLayoutChangeListener() {
                                    @Override
                                    public void onLayoutChange(View v, int left, int top, int right, int bottom,
                                                               int oldLeft, int oldTop, int oldRight, int oldBottom) {
                                        styleVolumeDialog(v);
                                    }
                                });
                            }
                        }
                    }
                }
            };
            try { XposedBridge.hookAllMethods(volDialogClass, "onCreate", volDecorHook); } catch (Throwable ignored) {}
            try { XposedBridge.hookAllMethods(volDialogClass, "show", volDecorHook); } catch (Throwable ignored) {}
        } catch (Throwable t) {
            Log.e(TAG, "VolumeDialog class hook check: " + t.getMessage());
        }

        // Hook VolumeDialogImpl (handles mDialog in SystemUI)
        try {
            Class<?> volDialogImplClass = cl.loadClass("com.android.systemui.volume.VolumeDialogImpl");
            XC_MethodHook vdiHook = new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) throws Throwable {
                    try {
                        Field dField = param.thisObject.getClass().getDeclaredField("mDialog");
                        dField.setAccessible(true);
                        Object dObj = dField.get(param.thisObject);
                        if (dObj instanceof android.app.Dialog) {
                            android.app.Dialog dialog = (android.app.Dialog) dObj;
                            if (dialog.getWindow() != null) {
                                final View decor = dialog.getWindow().getDecorView();
                                if (decor != null) {
                                    styleVolumeDialog(decor);
                                    if (decor.getTag(TAG_KEY_VOL_DECOR_HOOKED) == null) {
                                        decor.setTag(TAG_KEY_VOL_DECOR_HOOKED, Boolean.TRUE);
                                        decor.addOnLayoutChangeListener(new View.OnLayoutChangeListener() {
                                            @Override
                                            public void onLayoutChange(View v, int left, int top, int right, int bottom,
                                                                       int oldLeft, int oldTop, int oldRight, int oldBottom) {
                                                styleVolumeDialog(v);
                                            }
                                        });
                                    }
                                }
                            }
                        }
                    } catch (Throwable ignored) {}
                }
            };
            try { XposedBridge.hookAllMethods(volDialogImplClass, "initDialog", vdiHook); } catch (Throwable ignored) {}
            try { XposedBridge.hookAllMethods(volDialogImplClass, "showH", vdiHook); } catch (Throwable ignored) {}
        } catch (Throwable t) {
            Log.e(TAG, "VolumeDialogImpl hook check: " + t.getMessage());
        }

        // Hook NTVolumeDialogSlidersViewBinder (Nothing OS custom slider view binder - bind/init only)
        try {
            Class<?> ntSlidersBinderCls = cl.loadClass("com.nothing.systemui.volume.dialog.sliders.ui.NTVolumeDialogSlidersViewBinder");
            for (Method m : ntSlidersBinderCls.getDeclaredMethods()) {
                String mn = m.getName();
                if (mn.equals("bind") || mn.equals("bindSlider") || mn.startsWith("bind$") || mn.equals("onCreate")) {
                    m.setAccessible(true);
                    XposedBridge.hookMethod(m, new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) throws Throwable {
                            for (Object arg : param.args) {
                                if (arg instanceof View) {
                                    styleVolumeDialog((View) arg);
                                }
                            }
                        }
                    });
                }
            }
        } catch (Throwable t) {
            Log.e(TAG, "NTVolumeDialogSlidersViewBinder hook check: " + t.getMessage());
        }

        // Hook VolumeDialogViewBinder to apply authentic Frosted Glass styling
        try {
            Class<?> binderCls = cl.loadClass("com.android.systemui.volume.dialog.ui.binder.VolumeDialogViewBinder");
            for (Method m : binderCls.getDeclaredMethods()) {
                m.setAccessible(true);
                if (m.getName().equals("applyAnimationProgress") || m.getName().equals("animateVisibility") || m.getName().equals("bind")) {
                    XposedBridge.hookMethod(m, new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) throws Throwable {
                            for (Object arg : param.args) {
                                if (arg instanceof View) {
                                    styleVolumeDialog((View) arg);
                                } else if (arg instanceof android.app.Dialog) {
                                    android.app.Dialog d = (android.app.Dialog) arg;
                                    if (d.getWindow() != null) {
                                        final View decor = d.getWindow().getDecorView();
                                        if (decor != null) {
                                            styleVolumeDialog(decor);
                                            if (decor.getTag(TAG_KEY_VOL_DECOR_HOOKED) == null) {
                                                decor.setTag(TAG_KEY_VOL_DECOR_HOOKED, Boolean.TRUE);
                                                decor.addOnLayoutChangeListener(new View.OnLayoutChangeListener() {
                                                    @Override
                                                    public void onLayoutChange(View v, int left, int top, int right, int bottom,
                                                                               int oldLeft, int oldTop, int oldRight, int oldBottom) {
                                                        styleVolumeDialog(v);
                                                    }
                                                });
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    });
                }
            }
            Log.e(TAG, "VolumeDialogViewBinder hooked for frosted glass styling");
        } catch (Throwable t) {
            Log.e(TAG, "VolumeDialogViewBinder hook check: " + t.getMessage());
        }

        // Hook VolumeDialogRingerViewBinder to style ringer drawer
        try {
            Class<?> ringerBinderCls = cl.loadClass("com.android.systemui.volume.dialog.ringer.ui.binder.VolumeDialogRingerViewBinder");
            for (Method m : ringerBinderCls.getDeclaredMethods()) {
                m.setAccessible(true);
                String mn = m.getName();
                if (mn.equals("updateBackground") || mn.equals("bind") || mn.equals("setIsBlurSupported")
                        || mn.equals("applyCorners") || mn.contains("Background") || mn.contains("Blur")) {
                    XposedBridge.hookMethod(m, new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) throws Throwable {
                            for (Object arg : param.args) {
                                if (arg instanceof View) {
                                    styleVolumeDialog((View) arg);
                                }
                            }
                        }
                    });
                }
            }
            Log.e(TAG, "VolumeDialogRingerViewBinder hooked for frosted glass styling");
        } catch (Throwable t) {
            Log.e(TAG, "VolumeDialogRingerViewBinder hook check: " + t.getMessage());
        }

        // Hook VolumeDialogSettingsButtonViewBinder (bind only)
        try {
            Class<?> settingsBinderCls = cl.loadClass("com.android.systemui.volume.dialog.settings.ui.binder.VolumeDialogSettingsButtonViewBinder");
            for (Method m : settingsBinderCls.getDeclaredMethods()) {
                if (m.getName().equals("bind")) {
                    m.setAccessible(true);
                    XposedBridge.hookMethod(m, new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) throws Throwable {
                            for (Object arg : param.args) {
                                if (arg instanceof View) {
                                    styleVolumeDialog((View) arg);
                                }
                            }
                        }
                    });
                }
            }
        } catch (Throwable t) {
            Log.e(TAG, "VolumeDialogSettingsButtonViewBinder hook check: " + t.getMessage());
        }

        // Hook VolumeDialogCaptionsButtonViewBinder to cleanly hide the Live Captions button
        try {
            Class<?> captionsBinderCls = cl.loadClass("com.android.systemui.volume.dialog.captions.ui.binder.VolumeDialogCaptionsButtonViewBinder");
            for (Method m : captionsBinderCls.getDeclaredMethods()) {
                m.setAccessible(true);
                if (m.getName().equals("bind$updateCaptionsContainer")) {
                    XposedBridge.hookMethod(m, new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) throws Throwable {
                            if (param.args.length >= 4) {
                                param.args[2] = false; // isExpanded = false
                                param.args[3] = false; // isVisible = false
                            }
                        }
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) throws Throwable {
                            if (param.args.length > 0 && param.args[0] instanceof View) {
                                View v = (View) param.args[0];
                                v.setVisibility(View.GONE);
                            }
                        }
                    });
                }
            }
            Log.e(TAG, "VolumeDialogCaptionsButtonViewBinder hooked to hide Live Captions button");
        } catch (Throwable t) {
            Log.e(TAG, "VolumeDialogCaptionsButtonViewBinder hook check: " + t.getMessage());
        }

        // Hook CaptionsToggleImageButton directly to keep it hidden
        try {
            Class<?> captionsBtnCls = cl.loadClass("com.android.systemui.volume.CaptionsToggleImageButton");
            XC_MethodHook hideBtnHook = new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) throws Throwable {
                    if (param.thisObject instanceof View) {
                        View btn = (View) param.thisObject;
                        btn.setVisibility(View.GONE);
                        ViewParent parent = btn.getParent();
                        if (parent instanceof View) {
                            ((View) parent).setVisibility(View.GONE);
                        }
                    }
                }
            };
            try { XposedBridge.hookAllMethods(captionsBtnCls, "onAttachedToWindow", hideBtnHook); } catch (Throwable ignored) {}
            Log.i(TAG, "CaptionsToggleImageButton hooked to hide captions button");
        } catch (Throwable t) {
            Log.e(TAG, "CaptionsToggleImageButton hook check: " + t.getMessage());
        }

    }

    /**
     * Subclass of GradientDrawable that wraps BackgroundBlurDrawable so SystemUI binders
     * (e.g. VolumeDialogRingerViewBinder.applyCorners) can safely cast getBackground() to
     * GradientDrawable and animate corner radii without ClassCastException.
     */
    private static class BlurredCapsuleDrawable extends GradientDrawable {
        private final Drawable mBlurDrawable;
        private final Drawable mOrigBg;
        private int mLastSyncAlpha = -1;
        private int mCurAlpha = 255;
        private float mCornerRadius = 0f;
        private float[] mCornerRadii = null;
        private boolean mSpecularBorderEnabled = false;
        private boolean mIsDark = true;
        private float mDensity = 3.0f;
        private final Paint mBorderPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF mBorderRectF = new RectF();
        private final Path mBorderPath = new Path();
        private final float[] mInsetRadii = new float[8];
        private LinearGradient mBorderGrad;
        private int mGradW = -1;
        private int mGradH = -1;
        private boolean mGradDark = false;

        BlurredCapsuleDrawable(Drawable blurDrawable, Drawable origBg) {
            super();
            mBlurDrawable = blurDrawable;
            mOrigBg = origBg;
            mBorderPaint.setStyle(Paint.Style.STROKE);
        }

        void setSpecularStyle(boolean isDark, float density) {
            mIsDark = isDark;
            if (density > 0f) mDensity = density;
        }

        @Override
        public void setStroke(int width, int color) {
            // Render directional specular LinearGradient border in draw() instead of flat GradientDrawable stroke
            mSpecularBorderEnabled = (width > 0);
            super.setStroke(0, 0);
        }

        void updateBlur(int blurRadius, float cornerRadius) {
            if (mBlurDrawable != null) {
                try { HookUtils.setBlurRadius(mBlurDrawable, blurRadius); } catch (Throwable ignored) {}
                try { HookUtils.setBlurCornerRadius(mBlurDrawable, cornerRadius); } catch (Throwable ignored) {}
            }
            mCornerRadius = cornerRadius;
            mCornerRadii = null;
            super.setCornerRadius(cornerRadius);
        }

        void setSyncAlpha(int alpha255) {
            if (alpha255 == mLastSyncAlpha) return;
            boolean wasVisible = (mLastSyncAlpha > 0);
            boolean nowVisible = (alpha255 > 0);
            mLastSyncAlpha = alpha255;
            if (mBlurDrawable != null) {
                mBlurDrawable.setAlpha(alpha255);
                mBlurDrawable.setVisible(nowVisible, false);
            }
            // Only toggle GradientDrawable alpha on 0 <-> >0 boundary: during smooth 120Hz fade-in/out,
            // HWUI already multiplies the View's canvas by parent alpha, so avoiding per-frame
            // super.setAlpha() eliminates UI-thread invalidateSelf() / RenderNode re-recording churn.
            if (wasVisible != nowVisible || mCurAlpha != (nowVisible ? 255 : 0)) {
                mCurAlpha = nowVisible ? 255 : 0;
                super.setAlpha(mCurAlpha);
            }
        }

        @Override
        public Drawable mutate() {
            return this;
        }

        @Override
        public void setBounds(int left, int top, int right, int bottom) {
            super.setBounds(left, top, right, bottom);
            if (mBlurDrawable != null) {
                mBlurDrawable.setBounds(left, top, right, bottom);
            }
        }

        @Override
        public void setBounds(Rect bounds) {
            super.setBounds(bounds);
            if (mBlurDrawable != null) {
                mBlurDrawable.setBounds(bounds);
            }
        }

        @Override
        public void setCornerRadius(float radius) {
            mCornerRadius = radius;
            mCornerRadii = null;
            super.setCornerRadius(radius);
            if (mBlurDrawable != null) {
                try { HookUtils.setBlurCornerRadius(mBlurDrawable, radius); } catch (Throwable ignored) {}
            }
        }

        @Override
        public void setCornerRadii(float[] radii) {
            mCornerRadii = (radii != null && radii.length >= 8) ? radii.clone() : null;
            super.setCornerRadii(radii);
            if (mBlurDrawable != null && radii != null && radii.length >= 8) {
                try {
                    HookUtils.setBlurCornerRadii(mBlurDrawable, radii[0], radii[2], radii[4], radii[6]);
                } catch (Throwable ignored) {
                    try { HookUtils.setBlurCornerRadius(mBlurDrawable, radii[0]); } catch (Throwable ignored2) {}
                }
            }
        }

        @Override
        public void setAlpha(int alpha) {
            mCurAlpha = alpha;
            super.setAlpha(alpha);
            if (mBlurDrawable != null) {
                mBlurDrawable.setAlpha(alpha);
                mBlurDrawable.setVisible(alpha > 0, false);
            }
        }

        @Override
        public boolean setVisible(boolean visible, boolean restart) {
            boolean changed = super.setVisible(visible, restart);
            if (mBlurDrawable != null) {
                mBlurDrawable.setVisible(visible, restart);
            }
            return changed;
        }

        @Override
        public void draw(Canvas canvas) {
            if (!sPrefVolumeBlur) {
                if (mBlurDrawable != null) {
                    mBlurDrawable.setAlpha(0);
                    mBlurDrawable.setVisible(false, false);
                }
                if (mOrigBg != null) {
                    mOrigBg.setBounds(getBounds());
                    mOrigBg.draw(canvas);
                }
                return;
            }
            Rect b = getBounds();
            if (mBlurDrawable != null) {
                mBlurDrawable.setBounds(b);
                mBlurDrawable.draw(canvas);
            }
            super.draw(canvas);

            if (GlassStyleConfig.sVolBorder && mSpecularBorderEnabled && mCurAlpha > 0) {
                int w = b.width();
                int h = b.height();
                if (w > 4 && h > 4) {
                    if (mBorderGrad == null || mGradW != w || mGradH != h || mGradDark != mIsDark) {
                        int[] colors = mIsDark
                                ? GlassStyleConfig.HUN_BORDER_COLORS_DARK
                                : GlassStyleConfig.HUN_BORDER_COLORS_LIGHT;
                        mBorderGrad = new LinearGradient(
                                b.left, b.top, b.right, b.bottom,
                                colors, GlassStyleConfig.BORDER_GRADIENT_STOPS, Shader.TileMode.CLAMP);
                        mGradW = w;
                        mGradH = h;
                        mGradDark = mIsDark;
                        mBorderPaint.setShader(mBorderGrad);
                    }
                    float sw = Math.max(1.5f, 1.05f * mDensity);
                    float half = sw * 0.5f;
                    mBorderPaint.setAlpha(mCurAlpha);
                    mBorderPaint.setStrokeWidth(sw);
                    mBorderRectF.set(b.left + half, b.top + half, b.right - half, b.bottom - half);
                    if (mCornerRadii != null) {
                        for (int i = 0; i < 8; i++) {
                            mInsetRadii[i] = Math.max(0f, mCornerRadii[i] - half);
                        }
                        mBorderPath.reset();
                        mBorderPath.addRoundRect(mBorderRectF, mInsetRadii, Path.Direction.CW);
                        canvas.drawPath(mBorderPath, mBorderPaint);
                    } else {
                        float maxR = Math.min(w, h) * 0.5f;
                        float br = Math.max(0f, Math.min(mCornerRadius, maxR) - half);
                        canvas.drawRoundRect(mBorderRectF, br, br, mBorderPaint);
                    }
                }
            }
        }
    }

    private static void reapplyVolumeCapsuleBlur(View capsuleView) {
        if (capsuleView == null) return;
        Context vctx = capsuleView.getContext();
        if (vctx == null || vctx.getResources() == null) return;
        boolean isDark = HookUtils.isDarkMode(vctx);
        boolean adaptiveActive = SurfaceLumaSampler.hasValidSample(capsuleView);
        if (!adaptiveActive && !SurfaceLumaSampler.hasState(capsuleView) && sIdVolumeBg != 0) {
            synchronized (sVolumeStyledViews) {
                for (View mv : sVolumeStyledViews) {
                    if (mv != null && mv.getId() == sIdVolumeBg && SurfaceLumaSampler.hasValidSample(mv)) {
                        adaptiveActive = true;
                        break;
                    }
                }
            }
        }
        int freshTint = GlassStyleConfig.applyLightReadabilityBoost(
                GlassStyleConfig.adjustTintColor(
                        vctx, XposedInit.getFrostedBackdropColor(vctx, isDark), isDark, GlassStyleConfig.sVolOpacity),
                isDark, GlassStyleConfig.sVolOpacity, GlassStyleConfig.VOL_LIGHT_TINT_ALPHA_BOOST,
                adaptiveActive);
        int freshStrokeColor = isDark
                ? GlassStyleConfig.VOLUME_STROKE_COLOR_DARK
                : GlassStyleConfig.VOLUME_STROKE_COLOR_LIGHT;
        int freshStrokeWidth = GlassStyleConfig.sVolBorder
                ? Math.max(2, Math.round(1.0f * vctx.getResources().getDisplayMetrics().density))
                : 0;
        setupVolumeCapsuleBlur(capsuleView, freshTint, freshStrokeWidth, freshStrokeColor);
    }

    private static void setupVolumeCapsuleBlur(final View capsuleView, final int tintColor, final int strokeWidth, final int strokeColor) {
        if (capsuleView == null) return;
        final Context ctx = capsuleView.getContext();
        if (ctx == null) return;

        

        final Runnable applyRunnable = new Runnable() {
            @Override
            public void run() {
                try {


                    Resources res = ctx.getResources();
                    float density = res.getDisplayMetrics().density;
                    if (sVolCachedDensity != density || sVolCornerRadiusPx <= 0 || sVolBlurRadiusPx <= 0) {
                        sVolCachedDensity = density;
                        sVolCornerRadiusPx = Math.round(29.0f * density);
                        sVolBlurRadiusPx = Math.round(26.0f * density);
                        try {
                            int rId = res.getIdentifier("volume_dialog_panel_width_half", "dimen", "com.android.systemui");
                            if (rId != 0) sVolCornerRadiusPx = res.getDimensionPixelSize(rId);
                        } catch (Throwable ignored) {}
                        try {
                            int bId = res.getIdentifier("volume_dialog_background_surface_blur_radius", "dimen", "com.android.systemui");
                            if (bId != 0) sVolBlurRadiusPx = res.getDimensionPixelSize(bId);
                        } catch (Throwable ignored) {}
                    }
                    int cornerRadius = sVolCornerRadiusPx;
                    int blurRadius = Math.round(GlassStyleConfig.sVolBlurDp * res.getDisplayMetrics().density);

                    if (capsuleView.getWidth() > 0) {
                        int halfW = capsuleView.getWidth() / 2;
                        if (halfW > 0 && halfW <= cornerRadius * 2) {
                            cornerRadius = halfW;
                        }
                    }

                    GlassStyleConfig.disableForceDark(capsuleView);
                    Drawable currentBg = capsuleView.getBackground();

                    // 1. If already a BlurredCapsuleDrawable, update its blur & tint parameters
                    if (currentBg instanceof BlurredCapsuleDrawable) {
                        BlurredCapsuleDrawable bcd = (BlurredCapsuleDrawable) currentBg;
                        bcd.updateBlur(blurRadius, cornerRadius);
                        bcd.setColor(tintColor);
                        bcd.setSpecularStyle(HookUtils.isDarkMode(ctx), density);
                        bcd.setStroke(strokeWidth, strokeColor);
                        capsuleView.invalidate();
                        return;
                    }

                    // 2. If ViewRootImpl is available, create BackgroundBlurDrawable wrapped in BlurredCapsuleDrawable
                    //    (extends GradientDrawable so SystemUI binders casting background to GradientDrawable never crash)
                    {
                        Drawable blurDrawable = HookUtils.createBackgroundBlurDrawable(capsuleView, ctx.getClassLoader());
                        if (blurDrawable != null) {
                            HookUtils.setBlurCornerRadius(blurDrawable, (float) cornerRadius);
                            HookUtils.setBlurRadius(blurDrawable, blurRadius);

                            Drawable origCopy = null;
                            if (currentBg != null) {
                                try {
                                    Drawable.ConstantState cs = currentBg.getConstantState();
                                    origCopy = (cs != null) ? cs.newDrawable(res) : currentBg;
                                } catch (Throwable ignored) { origCopy = currentBg; }
                            }
                            BlurredCapsuleDrawable bcd = new BlurredCapsuleDrawable((Drawable) blurDrawable, origCopy);
                            bcd.setCornerRadius(cornerRadius);
                            bcd.setColor(tintColor);
                            bcd.setSpecularStyle(HookUtils.isDarkMode(ctx), density);
                            bcd.setStroke(strokeWidth, strokeColor);
                            capsuleView.setBackground(bcd);
                            synchronized (sVolumeStyledViews) { sVolumeStyledViews.add(capsuleView); }

                            // Sync blur & tint visibility/alpha with parent container reveal animation,
                            // re-apply automatically if SystemUI replaces the background (e.g. ringer mode switch),
                            // and suppress pre-layout placeholder flash (e.g. 241px button-sized state before slider expands)
                            if (!Boolean.TRUE.equals(capsuleView.getTag(TAG_KEY_VOL_PREDRAW))) {
                                capsuleView.setTag(TAG_KEY_VOL_PREDRAW, Boolean.TRUE);
                                final WeakReference<View> capRef = new WeakReference<>(capsuleView);
                                final boolean isMainVolBg = (sIdVolumeBg > 0 && capsuleView.getId() == sIdVolumeBg);
                                final int minVolHeightPx = Math.round(95.0f * density);
                                final boolean[] reapplyPending = new boolean[]{false};
                                final float[] lastMotionState = new float[]{Float.NaN, Float.NaN, -1f}; // tx, ty, a255
                                final long[] lastMotionUptime = new long[]{0L};
                                final boolean[] highRateActive = new boolean[]{false};

                                final ViewTreeObserver.OnPreDrawListener volSyncListener = new ViewTreeObserver.OnPreDrawListener() {
                                    @Override
                                    public boolean onPreDraw() {
                                        View cv = capRef.get();
                                        if (cv == null || !cv.isAttachedToWindow()) return true;
                                        Drawable curBg = cv.getBackground();
                                        if (!(curBg instanceof BlurredCapsuleDrawable)) {
                                            if (sPrefVolumeBlur && !reapplyPending[0]) {
                                                reapplyPending[0] = true;
                                                final View targetCv = cv;
                                                cv.post(new Runnable() {
                                                    @Override
                                                    public void run() {
                                                        reapplyPending[0] = false;
                                                        if (sPrefVolumeBlur && targetCv.isAttachedToWindow()
                                                                && !(targetCv.getBackground() instanceof BlurredCapsuleDrawable)) {
                                                            reapplyVolumeCapsuleBlur(targetCv);
                                                        }
                                                    }
                                                });
                                            }
                                            return true;
                                        }
                                        reapplyPending[0] = false;
                                        BlurredCapsuleDrawable bd = (BlurredCapsuleDrawable) curBg;
                                        if (!sPrefVolumeBlur) {
                                            bd.setSyncAlpha(0);
                                            return true;
                                        }
                                        int w = cv.getWidth();
                                        int h = cv.getHeight();
                                        boolean ready = cv.isShown() && w > 0 && h > 0
                                                && (!isMainVolBg || h >= minVolHeightPx);
                                        float effAlpha = 0f;
                                        float sumTx = 0f;
                                        float sumTy = 0f;
                                        if (ready) {
                                            effAlpha = cv.getAlpha();
                                            sumTx = cv.getTranslationX();
                                            sumTy = cv.getTranslationY();
                                            ViewParent p = cv.getParent();
                                            while (p instanceof View && effAlpha > 0.01f) {
                                                View pv = (View) p;
                                                effAlpha *= pv.getAlpha();
                                                sumTx += pv.getTranslationX();
                                                sumTy += pv.getTranslationY();
                                                p = pv.getParent();
                                            }
                                        }
                                        int a255 = ready ? Math.max(0, Math.min(255, Math.round(255f * effAlpha))) : 0;
                                        bd.setSyncAlpha(a255);

                                        // Keep LTPO at 120Hz while VolumeDialog is visible (typically ~3s) so frame 1 of
                                        // the auto-dismiss close animation already runs at 120Hz without LTPO ramp-up lag.
                                        boolean wantHigh = ready && a255 > 0;
                                        if (wantHigh && !highRateActive[0]) {
                                            highRateActive[0] = true;
                                            requestHighFrameRate(cv, true);
                                        } else if (!wantHigh && highRateActive[0]) {
                                            highRateActive[0] = false;
                                            requestHighFrameRate(cv, false);
                                        }
                                        return true;
                                    }
                                };
                                final ViewTreeObserver vto = capsuleView.getViewTreeObserver();
                                if (vto != null && vto.isAlive()) {
                                    vto.addOnPreDrawListener(volSyncListener);
                                }
                                capsuleView.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
                                    @Override
                                    public void onViewAttachedToWindow(View v) {
                                        reapplyPending[0] = false;
                                        ViewTreeObserver curVto = v.getViewTreeObserver();
                                        if (curVto != null && curVto.isAlive()) {
                                            curVto.removeOnPreDrawListener(volSyncListener);
                                            curVto.addOnPreDrawListener(volSyncListener);
                                        }
                                        if (sPrefVolumeBlur && !(v.getBackground() instanceof BlurredCapsuleDrawable)) {
                                            v.post(new Runnable() {
                                                @Override
                                                public void run() {
                                                    if (sPrefVolumeBlur && v.isAttachedToWindow()) {
                                                        reapplyVolumeCapsuleBlur(v);
                                                    }
                                                }
                                            });
                                        }
                                    }
                                    @Override
                                    public void onViewDetachedFromWindow(View v) {
                                        if (highRateActive[0]) {
                                            highRateActive[0] = false;
                                            requestHighFrameRate(v, false);
                                        }
                                        ViewTreeObserver curVto = v.getViewTreeObserver();
                                        if (curVto != null && curVto.isAlive()) {
                                            curVto.removeOnPreDrawListener(volSyncListener);
                                        }
                                        if (vto != null && vto.isAlive()) {
                                            vto.removeOnPreDrawListener(volSyncListener);
                                        }
                                        Drawable curBg = v.getBackground();
                                        if (curBg instanceof BlurredCapsuleDrawable) {
                                            ((BlurredCapsuleDrawable) curBg).setSyncAlpha(0);
                                        }
                                    }
                                });
                                volSyncListener.onPreDraw();
                            }

                            capsuleView.invalidate();
                            return;
                        }
                    }

                    // 3. ViewRootImpl not yet available: style existing gradient and retry once attached/laid out
                    if (currentBg != null) {
                        applyFrostedGlassToDrawable(currentBg, tintColor, strokeWidth, strokeColor);
                    }
                    if (!Boolean.TRUE.equals(capsuleView.getTag(TAG_KEY_VOL_ATTACH_HOOKED))) {
                        capsuleView.setTag(TAG_KEY_VOL_ATTACH_HOOKED, Boolean.TRUE);
                        if (capsuleView.isAttachedToWindow()) {
                            capsuleView.post(new Runnable() {
                                @Override
                                public void run() {
                                    capsuleView.setTag(TAG_KEY_VOL_ATTACH_HOOKED, null);
                                    if (sPrefVolumeBlur && capsuleView.isAttachedToWindow()
                                            && !(capsuleView.getBackground() instanceof BlurredCapsuleDrawable)) {
                                        setupVolumeCapsuleBlur(capsuleView, tintColor, strokeWidth, strokeColor);
                                    }
                                }
                            });
                        } else {
                            capsuleView.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
                                @Override
                                public void onViewAttachedToWindow(View v) {
                                    v.removeOnAttachStateChangeListener(this);
                                    v.setTag(TAG_KEY_VOL_ATTACH_HOOKED, null);
                                    v.post(new Runnable() {
                                        @Override
                                        public void run() {
                                            if (sPrefVolumeBlur) {
                                                setupVolumeCapsuleBlur(capsuleView, tintColor, strokeWidth, strokeColor);
                                            }
                                        }
                                    });
                                }
                                @Override
                                public void onViewDetachedFromWindow(View v) {}
                            });
                        }
                    }
                } catch (Throwable t) {
                    Log.e(TAG, "setupVolumeCapsuleBlur error: " + t.getMessage(), t);
                }
            }
        };

        if (capsuleView.isAttachedToWindow()) {
            applyRunnable.run();
        } else {
            capsuleView.post(applyRunnable);
        }
    }

    private static void styleVolumeDialog(View root) {
        if (root == null) return;
        Context ctx = root.getContext();
        if (ctx == null || ctx.getResources() == null) return;
        if (!sPrefVolumeBlur) return;

        int uiMode = ctx.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK;
        int styleSig = uiMode
                ^ (GlassStyleConfig.sVolBlurDp << 4)
                ^ (GlassStyleConfig.sVolOpacity << 11)
                ^ (GlassStyleConfig.sVolBorder ? 0x100000 : 0)
                ^ (BlurPrefs.GLASS_TINT_MATERIAL.equals(GlassStyleConfig.sTintMode) ? 0x200000 : 0)
                ^ (root.getWidth() * 31 + root.getHeight());
        Object prevSig = root.getTag(TAG_KEY_VOL_STYLE_SIG);
        if (prevSig instanceof Integer && (Integer) prevSig == styleSig && sIdVolumeBg > 0) {
            View bgCheck = root.findViewById(sIdVolumeBg);
            if (bgCheck != null && bgCheck.getBackground() instanceof BlurredCapsuleDrawable) {
                return;
            }
        }
        root.setTag(TAG_KEY_VOL_STYLE_SIG, styleSig);

        boolean isDark = (uiMode == Configuration.UI_MODE_NIGHT_YES);

        final int baseVolTint = GlassStyleConfig.adjustTintColor(ctx, XposedInit.getFrostedBackdropColor(ctx, isDark), isDark, GlassStyleConfig.sVolOpacity);
        int strokeColor = isDark ? GlassStyleConfig.VOLUME_STROKE_COLOR_DARK : GlassStyleConfig.VOLUME_STROKE_COLOR_LIGHT;
        int strokeWidth = GlassStyleConfig.sVolBorder
                ? Math.max(2, Math.round(1.0f * ctx.getResources().getDisplayMetrics().density))
                : 0;

        if (sIdVolumeBg <= 0) {
            String pkg = ctx.getPackageName();
            Resources res = root.getResources();
            sIdExpandContainer = res.getIdentifier("volume_expand_bar_container", "id", pkg);
            if (sIdExpandContainer <= 0) sIdExpandContainer = res.getIdentifier("volume_expand_bar_container", "id", "com.android.systemui");
            if (sIdExpandContainer <= 0) sIdExpandContainer = 0x7f0b0b85;

            sIdVolumeBg = res.getIdentifier("volume_dialog_background", "id", pkg);
            if (sIdVolumeBg <= 0) sIdVolumeBg = res.getIdentifier("volume_dialog_background", "id", "com.android.systemui");
            if (sIdVolumeBg <= 0) sIdVolumeBg = 0x7f0b0b6b;

            sIdRingerBg = res.getIdentifier("ringer_buttons_background", "id", pkg);
            if (sIdRingerBg <= 0) sIdRingerBg = res.getIdentifier("ringer_buttons_background", "id", "com.android.systemui");
            if (sIdRingerBg <= 0) sIdRingerBg = 0x7f0b085a;

            sIdCaptions = res.getIdentifier("odi_captions", "id", pkg);
            if (sIdCaptions <= 0) sIdCaptions = res.getIdentifier("odi_captions", "id", "com.android.systemui");
            if (sIdCaptions <= 0) sIdCaptions = 0x7f0b0738;

            sIdA11y = res.getIdentifier("accessibility_slider_container", "id", pkg);
            if (sIdA11y <= 0) sIdA11y = res.getIdentifier("accessibility_slider_container", "id", "com.android.systemui");
            if (sIdA11y <= 0) sIdA11y = 0x7f0b006b;

            sIdAssistant = res.getIdentifier("assistant_slider_container", "id", pkg);
            if (sIdAssistant <= 0) sIdAssistant = res.getIdentifier("assistant_slider_container", "id", "com.android.systemui");
            if (sIdAssistant <= 0) sIdAssistant = 0x7f0b0129;
        }

        // 1. Remove solid opaque background plate from volume_expand_bar_container
        if (sIdExpandContainer != 0) {
            View expandContainer = root.findViewById(sIdExpandContainer);
            if (expandContainer != null && expandContainer.getBackground() != null) {
                expandContainer.setBackground(null);
            }
        }

        // 2. Style volume_dialog_background (the main volume capsule)
        int sharedVolTint = GlassStyleConfig.applyLightReadabilityBoost(
                baseVolTint, isDark, GlassStyleConfig.sVolOpacity, GlassStyleConfig.VOL_LIGHT_TINT_ALPHA_BOOST, false);
        if (sIdVolumeBg != 0) {
            final View bgView = root.findViewById(sIdVolumeBg);
            if (bgView != null) {
                sharedVolTint = GlassStyleConfig.applyLightReadabilityBoost(
                        baseVolTint, isDark, GlassStyleConfig.sVolOpacity, GlassStyleConfig.VOL_LIGHT_TINT_ALPHA_BOOST,
                        SurfaceLumaSampler.hasValidSample(bgView));
                setupVolumeCapsuleBlur(bgView, sharedVolTint, strokeWidth, strokeColor);
                if (!SurfaceLumaSampler.hasState(bgView)) {
                    final WeakReference<View> volRootRef = new WeakReference<>(root);
                    final WeakReference<View> volBgRef = new WeakReference<>(bgView);
                    SurfaceLumaSampler.attachOrUpdate(bgView, sharedVolTint, new SurfaceLumaSampler.Callback() {
                        @Override
                        public void onAdaptiveColor(boolean isDarkBg, int fgColor, int secondaryColor) {
                            View r = volRootRef.get();
                            if (r != null && r.isAttachedToWindow()) {
                                SurfaceLumaSampler.applyToSubtree(r, fgColor, secondaryColor, true, true, true);
                            }
                            View b = volBgRef.get();
                            if (b != null && b.getBackground() instanceof BlurredCapsuleDrawable) {
                                Context bctx = b.getContext();
                                if (bctx != null && bctx.getResources() != null) {
                                    boolean dk = HookUtils.isDarkMode(bctx);
                                    if (!dk) {
                                        int unboosted = GlassStyleConfig.adjustTintColor(
                                                bctx, XposedInit.getFrostedBackdropColor(bctx, false), false, GlassStyleConfig.sVolOpacity);
                                        ((BlurredCapsuleDrawable) b.getBackground()).setColor(unboosted);
                                        SurfaceLumaSampler.updateTint(b, unboosted);
                                        if (r != null) {
                                            if (sIdA11y != 0) {
                                                View av = r.findViewById(sIdA11y);
                                                if (av != null && av.getBackground() instanceof BlurredCapsuleDrawable) {
                                                    ((BlurredCapsuleDrawable) av.getBackground()).setColor(unboosted);
                                                }
                                            }
                                            if (sIdAssistant != 0) {
                                                View asv = r.findViewById(sIdAssistant);
                                                if (asv != null && asv.getBackground() instanceof BlurredCapsuleDrawable) {
                                                    ((BlurredCapsuleDrawable) asv.getBackground()).setColor(unboosted);
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    });
                    SurfaceLumaSampler.setRestoreScope(bgView, root);
                } else {
                    SurfaceLumaSampler.attachOrUpdate(bgView, sharedVolTint, null);
                }
            }
        }

        // 3. Style ringer_buttons_background (the ringer drawer capsule)
        if (sIdRingerBg != 0) {
            final View ringerBg = root.findViewById(sIdRingerBg);
            if (ringerBg != null) {
                int ringerTint = GlassStyleConfig.applyLightReadabilityBoost(
                        baseVolTint, isDark, GlassStyleConfig.sVolOpacity, GlassStyleConfig.VOL_LIGHT_TINT_ALPHA_BOOST,
                        SurfaceLumaSampler.hasValidSample(ringerBg));
                setupVolumeCapsuleBlur(ringerBg, ringerTint, strokeWidth, strokeColor);
                if (!SurfaceLumaSampler.hasState(ringerBg)) {
                    final ViewParent ringerParent = ringerBg.getParent();
                    final View ringerScope = (ringerParent instanceof View) ? (View) ringerParent : ringerBg;
                    final WeakReference<View> ringerRef = new WeakReference<>(ringerScope);
                    final WeakReference<View> ringerBgRef = new WeakReference<>(ringerBg);
                    SurfaceLumaSampler.attachOrUpdate(ringerBg, ringerTint, new SurfaceLumaSampler.Callback() {
                        @Override
                        public void onAdaptiveColor(boolean isDarkBg, int fgColor, int secondaryColor) {
                            View scope = ringerRef.get();
                            if (scope != null && scope.isAttachedToWindow()) {
                                SurfaceLumaSampler.applyToSubtree(scope, fgColor, secondaryColor, true, true, true);
                            }
                            View b = ringerBgRef.get();
                            if (b != null && b.getBackground() instanceof BlurredCapsuleDrawable) {
                                Context bctx = b.getContext();
                                if (bctx != null && bctx.getResources() != null) {
                                    boolean dk = HookUtils.isDarkMode(bctx);
                                    if (!dk) {
                                        int unboosted = GlassStyleConfig.adjustTintColor(
                                                bctx, XposedInit.getFrostedBackdropColor(bctx, false), false, GlassStyleConfig.sVolOpacity);
                                        ((BlurredCapsuleDrawable) b.getBackground()).setColor(unboosted);
                                        SurfaceLumaSampler.updateTint(b, unboosted);
                                    }
                                }
                            }
                        }
                    });
                    SurfaceLumaSampler.setRestoreScope(ringerBg, ringerScope);
                } else {
                    SurfaceLumaSampler.attachOrUpdate(ringerBg, ringerTint, null);
                }
            }
        }

        // 4. Hide odi_captions container so it does not bother the user
        if (sIdCaptions != 0) {
            View captionsView = root.findViewById(sIdCaptions);
            if (captionsView != null) {
                captionsView.setVisibility(View.GONE);
            }
        }
        if (root.getId() == sIdCaptions) {
            root.setVisibility(View.GONE);
        }

        // 5. Style accessibility & assistant sliders if present (using same boost state as main capsule)
        if (sIdA11y != 0) {
            View a11yView = root.findViewById(sIdA11y);
            if (a11yView != null) {
                setupVolumeCapsuleBlur(a11yView, sharedVolTint, strokeWidth, strokeColor);
            }
        }

        if (sIdAssistant != 0) {
            View assistantView = root.findViewById(sIdAssistant);
            if (assistantView != null) {
                setupVolumeCapsuleBlur(assistantView, sharedVolTint, strokeWidth, strokeColor);
            }
        }

        // 6. Deep scan and hide all Live Captions buttons and parent capsules (once per dialog root)
        if (!Boolean.TRUE.equals(root.getTag(TAG_KEY_VOL_CAPTIONS_HIDDEN))) {
            root.setTag(TAG_KEY_VOL_CAPTIONS_HIDDEN, Boolean.TRUE);
            styleAllCaptionsViews(root);
        }
    }

    private static void styleAllCaptionsViews(View v) {
        if (v == null || !sPrefVolumeBlur) return;
        String clsName = v.getClass().getName();
        if (clsName.contains("CaptionsToggleImageButton") || clsName.contains("CaptionsButton") || clsName.contains("odi_captions")) {
            v.setVisibility(View.GONE);
            return;
        }
        if (v instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) v;
            int count = vg.getChildCount();
            for (int i = 0; i < count; i++) {
                styleAllCaptionsViews(vg.getChildAt(i));
            }
        }
    }

    private static void applyFrostedGlassToDrawable(Drawable bg, int tintColor, int strokeWidth, int strokeColor) {
        if (bg == null) return;
        if (bg instanceof android.graphics.drawable.LayerDrawable) {
            android.graphics.drawable.LayerDrawable ld = (android.graphics.drawable.LayerDrawable) bg;
            for (int i = 0; i < ld.getNumberOfLayers(); i++) {
                Drawable d = ld.getDrawable(i);
                if (d instanceof android.graphics.drawable.GradientDrawable) {
                    android.graphics.drawable.GradientDrawable gd = (android.graphics.drawable.GradientDrawable) d;
                    gd.setColor(tintColor);
                    gd.setStroke(strokeWidth, strokeColor);
                }
            }
        } else if (bg instanceof android.graphics.drawable.GradientDrawable) {
            android.graphics.drawable.GradientDrawable gd = (android.graphics.drawable.GradientDrawable) bg;
            gd.setColor(tintColor);
            gd.setStroke(strokeWidth, strokeColor);
        }
    }

}
