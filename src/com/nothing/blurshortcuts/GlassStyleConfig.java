package com.nothing.blurshortcuts;

import android.content.Context;
import android.graphics.Color;
import android.graphics.RenderEffect;
import android.graphics.Shader;
import android.os.Build;
import android.view.View;

import java.util.concurrent.ConcurrentHashMap;

/**
 * Unified optical configuration, live per-surface Glass Customizer state, and view helpers
 * for NothingLayer frosted glass surfaces (inspired by Nothing OS FrostedBackdropConfig).
 */
public final class GlassStyleConfig {

    // Stock optical reference & unified glass border/stroke recipe (HUN, Volume, Toast, Power, Overlay, Drawer)
    public static final float HUN_BLUR_RADIUS_DP = 32.0f; // Stock reference (63% on p^1.5 curve)
    public static final int HUN_LIGHT_TINT_ALPHA_BOOST = 44; // Fallback-only when SurfaceLumaSampler unavailable
    public static final int VOL_LIGHT_TINT_ALPHA_BOOST = 38; // Fallback-only when SurfaceLumaSampler unavailable
    public static final int HUN_LIGHT_TINT_ALPHA_MAX = 225;
    public static final int[] HUN_BORDER_COLORS_DARK = new int[]{0x64FFFFFF, 0x20FFFFFF, 0x36FFFFFF};
    public static final int[] HUN_BORDER_COLORS_LIGHT = new int[]{0x98FFFFFF, 0x34FFFFFF, 0x56FFFFFF};
    public static final float[] BORDER_GRADIENT_STOPS = new float[]{0.0f, 0.48f, 1.0f};

    public static final int GLASS_STROKE_COLOR_DARK = 0x2EFFFFFF;
    public static final int GLASS_STROKE_COLOR_LIGHT = 0x52FFFFFF;
    public static final int VOLUME_STROKE_COLOR_DARK = GLASS_STROKE_COLOR_DARK;
    public static final int VOLUME_STROKE_COLOR_LIGHT = GLASS_STROKE_COLOR_LIGHT;

    public static final float SNAPSHOT_BLUR_DOWNSCALE = 0.25f;
    public static final float SNAPSHOT_BLUR_UPSCALE = 4.0f;
    public static final float CONTENT_BLUR_DOWNSCALE_SMALL = 0.5f;
    public static final float CONTENT_BLUR_SMALL_THRESHOLD_DP = 14.0f;
    public static final int[] RECENTS_BORDER_COLORS_DARK = new int[]{0x64FFFFFF, 0x20FFFFFF, 0x36FFFFFF};
    public static final int[] RECENTS_BORDER_COLORS_LIGHT = new int[]{0x98FFFFFF, 0x34FFFFFF, 0x56FFFFFF};

    private static final int MAX_BLUR_EFFECT_CACHE = 64;
    private static final ConcurrentHashMap<Integer, RenderEffect> sBlurEffectCache = new ConcurrentHashMap<>();

    // Live per-surface Glass Customizer parameters (updated from XSharedPreferences & Broadcast)
    // Stored in prefs as unified 0..100% scale; mapped here 1:1 to exact optical dp (0..64) / widget radius (0..35f)
    public static volatile String sTintMode = BlurPrefs.GLASS_TINT_NOTHING;
    public static volatile int sHunBlurDp = pctToDp(BlurPrefs.DEFAULT_GLASS_HUN_BLUR);
    public static volatile int sHunOpacity = BlurPrefs.DEFAULT_GLASS_OPACITY;
    public static volatile int sVolBlurDp = pctToDp(BlurPrefs.DEFAULT_GLASS_VOL_BLUR);
    public static volatile int sVolOpacity = BlurPrefs.DEFAULT_GLASS_OPACITY;
    public static volatile int sRecentsBlurDp = pctToDp(BlurPrefs.DEFAULT_GLASS_RECENTS_BLUR);
    public static volatile int sRecentsOpacity = BlurPrefs.DEFAULT_GLASS_OPACITY;
    public static volatile int sWidgetBlurPct = BlurPrefs.DEFAULT_GLASS_WIDGET_BLUR;
    public static volatile float sWidgetBlurRadiusF = pctToWidgetRadius(BlurPrefs.DEFAULT_GLASS_WIDGET_BLUR);
    public static volatile int sToastBlurDp = pctToDp(BlurPrefs.DEFAULT_GLASS_TOAST_BLUR);
    public static volatile int sToastOpacity = BlurPrefs.DEFAULT_GLASS_OPACITY;
    public static volatile int sPowerBlurDp = pctToDp(BlurPrefs.DEFAULT_GLASS_POWER_BLUR);
    public static volatile int sPowerOpacity = BlurPrefs.DEFAULT_GLASS_OPACITY;
    public static volatile int sOverlayBlurDp = pctToDp(BlurPrefs.DEFAULT_GLASS_OVERLAY_BLUR);
    public static volatile int sOverlayOpacity = BlurPrefs.DEFAULT_GLASS_OPACITY;
    public static volatile int sDrawerBlurDp = pctToDp(BlurPrefs.DEFAULT_GLASS_DRAWER_BLUR);
    public static volatile int sDrawerOpacity = BlurPrefs.DEFAULT_GLASS_OPACITY;
    public static volatile int sBackBlurDp = pctToDp(BlurPrefs.DEFAULT_GLASS_BACK_BLUR);
    public static volatile int sBackOpacity = BlurPrefs.DEFAULT_GLASS_OPACITY;
    public static volatile int sHomeMenuBlurDp = pctToDp(BlurPrefs.DEFAULT_GLASS_HOME_MENU_BLUR);
    public static volatile int sHomeMenuOpacity = BlurPrefs.DEFAULT_GLASS_OPACITY;
    public static volatile int sWidgetOpacity = BlurPrefs.DEFAULT_GLASS_OPACITY;

    /** Perceptual gamma (p^1.5) mapping 0..100% -> 0..64 dp so low values stay clear. */
    public static int pctToDp(int pct) {
        int p = clamp(pct, 0, 100);
        if (p == 0) return 0;
        double norm = p / 100.0;
        return Math.max(1, Math.min(64, (int) Math.round(Math.pow(norm, 1.5) * 64.0)));
    }

    /** Perceptual gamma (p^1.5) mapping 0..100% -> 0..35f native FrostedBackdropConfig radius (matching pctToDp). */
    public static float pctToWidgetRadius(int pct) {
        int p = clamp(pct, 0, 100);
        if (p == 0) return 0f;
        double norm = p / 100.0;
        return (float) (Math.pow(norm, 1.5) * 35.0);
    }

    /** Perceptual gamma (p^1.6) mapping 0..100% opacity -> 0..2.1x alpha scale so 10-20% is light. */
    private static float opacityToScale(int opacityPct) {
        int p = clamp(opacityPct, 0, 100);
        if (p == 0) return 0f;
        double norm = p / 100.0;
        return (float) (Math.pow(norm, 1.6) * 2.1);
    }

    public static volatile boolean sHunBorder = BlurPrefs.DEFAULT_GLASS_BORDER;
    public static volatile boolean sVolBorder = BlurPrefs.DEFAULT_GLASS_BORDER;
    public static volatile boolean sRecentsBorder = BlurPrefs.DEFAULT_GLASS_BORDER;
    public static volatile boolean sWidgetBorder = BlurPrefs.DEFAULT_GLASS_BORDER;
    public static volatile boolean sToastBorder = BlurPrefs.DEFAULT_GLASS_BORDER;
    public static volatile boolean sPowerBorder = BlurPrefs.DEFAULT_GLASS_BORDER;
    public static volatile boolean sOverlayBorder = BlurPrefs.DEFAULT_GLASS_BORDER;
    public static volatile boolean sDrawerBorder = BlurPrefs.DEFAULT_GLASS_BORDER;
    public static volatile boolean sBackBorder = BlurPrefs.DEFAULT_GLASS_BORDER;
    public static volatile boolean sHomeMenuBorder = BlurPrefs.DEFAULT_GLASS_BORDER;

    public static final int DARK_GLYPH_COLOR = 0xF5F2F3F7;  // Nothing OS date_date_text_color (night)
    public static final int LIGHT_GLYPH_COLOR = 0xCC06070C; // Nothing OS date_date_text_color (light)

    private static volatile int sCachedAccentDark = 0;
    private static volatile int sCachedAccentLight = 0;
    private static volatile long sAccentCacheTs = 0L;

    private GlassStyleConfig() {}

    /**
     * Updates live Glass Customizer settings. Returns true if widget blur radius changed
     * (requiring FrostedBackdropProvider to rebuild its blurred wallpaper bitmap).
     */
    public static boolean updateLive(
            String tintMode,
            int hunBlurPct, int hunOpacity,
            int volBlurPct, int volOpacity,
            int recentsBlurPct, int recentsOpacity,
            int widgetBlurPct, int widgetOpacity
    ) {
        int prevWidgetBlur = sWidgetBlurPct;
        sTintMode = BlurPrefs.GLASS_TINT_MATERIAL.equals(tintMode)
                ? BlurPrefs.GLASS_TINT_MATERIAL
                : BlurPrefs.GLASS_TINT_NOTHING;
        sHunBlurDp = pctToDp(hunBlurPct);
        sHunOpacity = clamp(hunOpacity, 0, 100);
        sVolBlurDp = pctToDp(volBlurPct);
        sVolOpacity = clamp(volOpacity, 0, 100);
        sRecentsBlurDp = pctToDp(recentsBlurPct);
        sRecentsOpacity = clamp(recentsOpacity, 0, 100);
        sWidgetBlurPct = clamp(widgetBlurPct, 0, 100);
        sWidgetBlurRadiusF = pctToWidgetRadius(sWidgetBlurPct);
        sWidgetOpacity = clamp(widgetOpacity, 0, 100);
        return sWidgetBlurPct != prevWidgetBlur;
    }

    public static void updateSystemGlass(
            int toastBlurPct, int toastOpacity,
            int powerBlurPct, int powerOpacity,
            int overlayBlurPct, int overlayOpacity
    ) {
        sToastBlurDp = pctToDp(toastBlurPct);
        sToastOpacity = clamp(toastOpacity, 0, 100);
        sPowerBlurDp = pctToDp(powerBlurPct);
        sPowerOpacity = clamp(powerOpacity, 0, 100);
        sOverlayBlurDp = pctToDp(overlayBlurPct);
        sOverlayOpacity = clamp(overlayOpacity, 0, 100);
    }

    public static boolean updateBorders(
            boolean hunBorder,
            boolean volBorder,
            boolean recentsBorder,
            boolean widgetBorder,
            boolean toastBorder,
            boolean powerBorder,
            boolean overlayBorder
    ) {
        boolean prevWidgetBorder = sWidgetBorder;
        sHunBorder = hunBorder;
        sVolBorder = volBorder;
        sRecentsBorder = recentsBorder;
        sWidgetBorder = widgetBorder;
        sToastBorder = toastBorder;
        sPowerBorder = powerBorder;
        sOverlayBorder = overlayBorder;
        return sWidgetBorder != prevWidgetBorder;
    }

    public static void updateDrawerGlass(int drawerBlurPct, int drawerOpacity, boolean drawerBorder) {
        sDrawerBlurDp = pctToDp(drawerBlurPct);
        sDrawerOpacity = clamp(drawerOpacity, 0, 100);
        sDrawerBorder = drawerBorder;
    }

    public static void updateBackGlass(int backBlurPct, int backOpacity, boolean backBorder) {
        sBackBlurDp = pctToDp(backBlurPct);
        sBackOpacity = clamp(backOpacity, 0, 100);
        sBackBorder = backBorder;
    }

    public static void updateHomeMenuGlass(int blurPct, int opacityPct, boolean border) {
        sHomeMenuBlurDp = pctToDp(blurPct);
        sHomeMenuOpacity = clamp(opacityPct, 0, 100);
        sHomeMenuBorder = border;
    }

    private static int clamp(int v, int min, int max) {
        return Math.max(min, Math.min(max, v));
    }

    /**
     * Adjusts a base frosted glass ARGB tint color using the selected tint mode
     * (Neutral Nothing vs Material You wallpaper accent) and opacity slider (0..100%, 63 ~ stock).
     */
    public static int adjustTintColor(Context ctx, int baseColor, boolean isDark, int opacityPct) {
        int r = Color.red(baseColor);
        int g = Color.green(baseColor);
        int b = Color.blue(baseColor);
        int a = Color.alpha(baseColor);

        if (BlurPrefs.GLASS_TINT_MATERIAL.equals(sTintMode) && ctx != null && Build.VERSION.SDK_INT >= 31) {
            try {
                long now = android.os.SystemClock.uptimeMillis();
                int accent = isDark ? sCachedAccentDark : sCachedAccentLight;
                if (accent == 0 || (now - sAccentCacheTs) > 2000L) {
                    sCachedAccentDark = ctx.getColor(android.R.color.system_accent1_700);
                    sCachedAccentLight = ctx.getColor(android.R.color.system_accent1_300);
                    sAccentCacheTs = now;
                    accent = isDark ? sCachedAccentDark : sCachedAccentLight;
                }
                float mix = isDark ? 0.34f : 0.45f;
                r = Math.round(r * (1f - mix) + Color.red(accent) * mix);
                g = Math.round(g * (1f - mix) + Color.green(accent) * mix);
                b = Math.round(b * (1f - mix) + Color.blue(accent) * mix);
            } catch (Throwable ignored) {}
        }

        float scale = opacityToScale(opacityPct);
        int newA = clamp(Math.round(a * scale), 0, 242);
        return Color.argb(newA, clamp(r, 0, 255), clamp(g, 0, 255), clamp(b, 0, 255));
    }

    /**
     * Fallback-only light-theme legibility veil for foreground text surfaces (HUN & Volume).
     * When adaptiveSampleActive is true (SurfaceLumaSampler has a valid sample for this view),
     * adaptive foreground contrast handles legibility directly without making light glass denser.
     */
    public static int applyLightReadabilityBoost(int argb, boolean isDark, int opacityPct, int maxBoost, boolean adaptiveSampleActive) {
        if (isDark || opacityPct <= 0 || maxBoost <= 0 || adaptiveSampleActive) return argb;
        float factor = Math.min(1.0f, opacityPct / 40.0f);
        int boost = Math.round(maxBoost * factor);
        int newA = clamp(Color.alpha(argb) + boost, 0, HUN_LIGHT_TINT_ALPHA_MAX);
        return (newA << 24) | (argb & 0x00FFFFFF);
    }

    /**
     * Blends sampled raw background luminance (0..1) with our translucent frosted tint ARGB
     * to estimate the true perceived luminance directly behind foreground text/icons.
     */
    public static float blendLuminanceWithTint(float bgLuma, int tintArgb) {
        float clamped = Math.max(0f, Math.min(1f, bgLuma));
        float a = Color.alpha(tintArgb) / 255.0f;
        if (a <= 0.001f) return clamped;
        float tintLuma = (0.2126f * Color.red(tintArgb)
                + 0.7152f * Color.green(tintArgb)
                + 0.0722f * Color.blue(tintArgb)) / 255.0f;
        return clamped * (1.0f - a) + tintLuma * a;
    }

    /**
     * Computes adaptive neutral foreground color (text & monochrome icons) for frosted glass surfaces:
     * - Dark effective background: Nothing OS Date-widget ink (#F5F2F3F7).
     * - Light effective background: Nothing OS Date-widget ink (#CC06070C).
     */
    public static int getAdaptiveForegroundColor(Context ctx, boolean isDarkBg) {
        return isDarkBg ? DARK_GLYPH_COLOR : LIGHT_GLYPH_COLOR;
    }

    /** Secondary/subtitle adaptive foreground color (e.g. timestamp, app name, secondary icons). */
    public static int getAdaptiveSecondaryColor(Context ctx, boolean isDarkBg) {
        int primary = getAdaptiveForegroundColor(ctx, isDarkBg);
        int alpha = isDarkBg ? 0xB8 : 0xA8;
        return (alpha << 24) | (primary & 0x00FFFFFF);
    }

    /**
     * Returns a translucent Material You accent wash color to overlay onto native
     * FrostedBackdropDrawable surfaces (widgets, icons, lockscreen) when Material You
     * tint mode is active, or 0 when Neutral Nothing mode is selected.
     */
    public static int getMaterialYouOverlayColor(Context ctx, boolean isDark, int opacityPct) {
        if (!BlurPrefs.GLASS_TINT_MATERIAL.equals(sTintMode) || ctx == null || Build.VERSION.SDK_INT < 31) {
            return 0;
        }
        try {
            long now = android.os.SystemClock.uptimeMillis();
            int accent = isDark ? sCachedAccentDark : sCachedAccentLight;
            if (accent == 0 || (now - sAccentCacheTs) > 2000L) {
                sCachedAccentDark = ctx.getColor(android.R.color.system_accent1_700);
                sCachedAccentLight = ctx.getColor(android.R.color.system_accent1_300);
                sAccentCacheTs = now;
                accent = isDark ? sCachedAccentDark : sCachedAccentLight;
            }
            float scale = opacityToScale(opacityPct);
            int baseA = isDark ? 0x4C : 0x52;
            int newA = clamp(Math.round(baseA * scale), 0, 195);
            if (newA <= 0) return 0;
            return (newA << 24) | (accent & 0x00FFFFFF);
        } catch (Throwable ignored) {
            return 0;
        }
    }

    /** Returns true if the user customized widget blur radius away from stock (57% ~ 15.06). */
    public static boolean isCustomWidgetBlur() {
        return sWidgetBlurPct != BlurPrefs.DEFAULT_GLASS_WIDGET_BLUR;
    }

    /** Returns true if the user customized widget tint opacity or Material You tint mode. */
    public static boolean isCustomWidgetTint() {
        return sWidgetOpacity != BlurPrefs.DEFAULT_GLASS_OPACITY
                || BlurPrefs.GLASS_TINT_MATERIAL.equals(sTintMode);
    }

    /**
     * Prevents Android's Override Force-Dark from inverting or muddying frosted glass
     * tint/border colors on custom glass surfaces (API 29+).
     */
    public static void disableForceDark(View view) {
        if (view != null && Build.VERSION.SDK_INT >= 29) {
            try {
                if (view.isForceDarkAllowed()) {
                    view.setForceDarkAllowed(false);
                }
            } catch (Throwable ignored) {}
        }
    }

    /**
     * Selects the optimal downscale factor for RenderNode content-capture blur:
     * 0.5x for small radii (< 14dp) to avoid excessive pixelation, 0.25x for larger radii.
     */
    public static float selectBlurDownscale(float blurDp) {
        if (blurDp > 0f && blurDp < CONTENT_BLUR_SMALL_THRESHOLD_DP) {
            return CONTENT_BLUR_DOWNSCALE_SMALL;
        }
        return SNAPSHOT_BLUR_DOWNSCALE;
    }

    /**
     * Computes full-resolution overscan padding (>= 2.75 * sigma) so CLAMP edge sampling
     * never bleeds dark/flat borders into the blurred panel interior.
     */
    public static int overscanForSigma(float fullResSigmaPx, float density) {
        float d = (density > 0f) ? density : 3.0f;
        int minPad = Math.round(16f * d);
        int maxPad = Math.round(140f * d);
        int calc = Math.round(Math.max(0f, fullResSigmaPx) * 2.75f);
        return Math.max(minPad, Math.min(maxPad, calc));
    }

    /**
     * Returns a cached flat GPU Gaussian blur RenderEffect quantized to 0.25px steps
     * in node-space coordinates so moving/scrolling never reallocates RenderEffect objects.
     */
    public static RenderEffect createBackdropBlurEffect(float scaledBlurPx) {
        if (Build.VERSION.SDK_INT < 31) return null;
        if (scaledBlurPx < 0.5f) return null;
        int qKey = Math.max(2, Math.round(scaledBlurPx * 4.0f));
        RenderEffect cached = sBlurEffectCache.get(qKey);
        if (cached != null) return cached;
        float qRadius = qKey * 0.25f;
        RenderEffect created = RenderEffect.createBlurEffect(qRadius, qRadius, Shader.TileMode.CLAMP);
        if (sBlurEffectCache.size() >= MAX_BLUR_EFFECT_CACHE) {
            sBlurEffectCache.clear();
        }
        sBlurEffectCache.put(qKey, created);
        return created;
    }

    /**
     * Builds a clean flat GPU Gaussian blur RenderEffect for Recents surfaces
     * (delegates to the shared quantized RenderEffect cache).
     */
    public static RenderEffect createRecentsBlurEffect(float scaledBlurPx) {
        return createBackdropBlurEffect(scaledBlurPx);
    }

    /** Returns the directional specular border gradient colors for the current theme. */
    public static int[] getBorderColors(boolean isDark) {
        return isDark ? HUN_BORDER_COLORS_DARK : HUN_BORDER_COLORS_LIGHT;
    }
}
