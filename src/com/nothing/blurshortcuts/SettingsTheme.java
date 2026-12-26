package com.nothing.blurshortcuts;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.os.Build;

/**
 * Companion app color palette calculation (System, Light, Dark/AMOLED, Material You/AMOLED).
 */
public final class SettingsTheme {

    int bg;
    int cardBg;
    int cardBorder;
    int navBg;
    int navPillActive;
    int navTextActive;
    int navTextInactive;
    int textPrimary;
    int textSecondary;
    int switchTrackOn;
    int switchTrackOff;
    int switchThumbOn;
    int switchThumbOff;
    int radioRingOff;
    int accent;
    int btnBg;
    int ripple;
    boolean isDark;

    private SettingsTheme() {}

    public static SettingsTheme compute(Context ctx, SharedPreferences prefs) {
        SettingsTheme p = new SettingsTheme();
        String theme = prefs.getString(BlurPrefs.KEY_APP_THEME, BlurPrefs.THEME_SYSTEM);
        boolean darkAmoled = prefs.getBoolean(BlurPrefs.KEY_DARK_AMOLED, false);
        boolean matAmoled = prefs.getBoolean(BlurPrefs.KEY_MATERIAL_AMOLED, false);
        boolean sysDark = HookUtils.isDarkMode(ctx);

        if (BlurPrefs.THEME_MATERIAL.equals(theme)) {
            boolean useDark = matAmoled || sysDark;
            p.isDark = useDark;
            if (useDark) {
                int accent = getSysColor(ctx, android.R.color.system_accent1_200, 0xFFA8C7FA);
                int onAccent = getSysColor(ctx, android.R.color.system_accent1_800, 0xFF062E6F);
                int neut900 = getSysColor(ctx, android.R.color.system_neutral1_900, 0xFF1A1C1E);
                int neut800 = getSysColor(ctx, android.R.color.system_neutral1_800, 0xFF2B2E33);
                int neut200 = getSysColor(ctx, android.R.color.system_neutral1_200, 0xFFE2E2E6);
                int neut400 = getSysColor(ctx, android.R.color.system_neutral2_300, 0xFFA5AAB2);

                p.bg = matAmoled ? 0xFF000000 : neut900;
                p.cardBg = matAmoled ? blend(0xFF000000, neut800, 0.42f) : blend(neut900, neut800, 0.55f);
                p.cardBorder = matAmoled ? 0x26FFFFFF : 0x1EFFFFFF;
                p.navBg = matAmoled ? 0xFF09090B : blend(neut900, neut800, 0.35f);
                p.navPillActive = accent;
                p.navTextActive = onAccent;
                p.navTextInactive = neut400;
                p.textPrimary = neut200;
                p.textSecondary = neut400;
                p.accent = accent;
                p.switchTrackOn = accent;
                p.switchTrackOff = 0xFF3A3D42;
                p.switchThumbOn = onAccent;
                p.switchThumbOff = 0xFFC4C7CE;
                p.radioRingOff = 0xFF636870;
                p.btnBg = matAmoled ? blend(0xFF000000, neut800, 0.55f) : neut800;
                p.ripple = 0x22FFFFFF;
            } else {
                int accent = getSysColor(ctx, android.R.color.system_accent1_600, 0xFF0B57D0);
                int neut10 = getSysColor(ctx, android.R.color.system_neutral1_10, 0xFFFCFCFF);
                int neut50 = getSysColor(ctx, android.R.color.system_neutral1_50, 0xFFF0F2F7);
                int neut100 = getSysColor(ctx, android.R.color.system_neutral2_100, 0xFFE3E7EE);
                int neut900 = getSysColor(ctx, android.R.color.system_neutral1_900, 0xFF1A1C1E);
                int neut600 = getSysColor(ctx, android.R.color.system_neutral2_600, 0xFF5D636B);

                p.bg = neut50;
                p.cardBg = neut10;
                p.cardBorder = 0x16000000;
                p.navBg = neut10;
                p.navPillActive = accent;
                p.navTextActive = 0xFFFFFFFF;
                p.navTextInactive = neut600;
                p.textPrimary = neut900;
                p.textSecondary = neut600;
                p.accent = accent;
                p.switchTrackOn = accent;
                p.switchTrackOff = 0xFFCACFD8;
                p.switchThumbOn = 0xFFFFFFFF;
                p.switchThumbOff = 0xFFFFFFFF;
                p.radioRingOff = 0xFF9EA4AE;
                p.btnBg = neut100;
                p.ripple = 0x16000000;
            }
            return p;
        }

        boolean useDark;
        if (BlurPrefs.THEME_LIGHT.equals(theme)) {
            useDark = false;
        } else if (BlurPrefs.THEME_DARK.equals(theme)) {
            useDark = true;
        } else {
            useDark = sysDark;
        }
        boolean isAmoled = BlurPrefs.THEME_DARK.equals(theme) && darkAmoled;

        p.isDark = useDark;
        if (useDark) {
            p.bg = isAmoled ? 0xFF000000 : 0xFF121215;
            p.cardBg = isAmoled ? 0xFF0E0E11 : 0xFF1C1C21;
            p.cardBorder = isAmoled ? 0x26FFFFFF : 0x1DFFFFFF;
            p.navBg = isAmoled ? 0xFF08080A : 0xFF18181C;
            p.navPillActive = 0xFFF5F5F7;
            p.navTextActive = 0xFF0A0A0C;
            p.navTextInactive = 0xFF9A9AA2;
            p.textPrimary = 0xFFF5F5F7;
            p.textSecondary = 0xFF9A9AA2;
            p.accent = 0xFFF5F5F7;
            p.switchTrackOn = 0xFFF5F5F7;
            p.switchTrackOff = 0xFF35353C;
            p.switchThumbOn = 0xFF0A0A0C;
            p.switchThumbOff = 0xFFB8B8C0;
            p.radioRingOff = 0xFF5A5A64;
            p.btnBg = isAmoled ? 0xFF16161A : 0xFF25252B;
            p.ripple = 0x20FFFFFF;
        } else {
            p.bg = 0xFFF4F4F6;
            p.cardBg = 0xFFFFFFFF;
            p.cardBorder = 0x16000000;
            p.navBg = 0xFFFFFFFF;
            p.navPillActive = 0xFF111114;
            p.navTextActive = 0xFFFFFFFF;
            p.navTextInactive = 0xFF64646E;
            p.textPrimary = 0xFF111114;
            p.textSecondary = 0xFF64646E;
            p.accent = 0xFF111114;
            p.switchTrackOn = 0xFF111114;
            p.switchTrackOff = 0xFFCFCFD6;
            p.switchThumbOn = 0xFFFFFFFF;
            p.switchThumbOff = 0xFFFFFFFF;
            p.radioRingOff = 0xFF9E9EA8;
            p.btnBg = 0xFFE8E8EE;
            p.ripple = 0x14000000;
        }
        return p;
    }

    private static int getSysColor(Context ctx, int resId, int fallback) {
        if (Build.VERSION.SDK_INT >= 31 && ctx != null) {
            try {
                return ctx.getColor(resId);
            } catch (Throwable ignored) {}
        }
        return fallback;
    }

    private static int blend(int c1, int c2, float ratio) {
        float inv = 1f - ratio;
        int r = Math.round(Color.red(c1) * inv + Color.red(c2) * ratio);
        int g = Math.round(Color.green(c1) * inv + Color.green(c2) * ratio);
        int b = Math.round(Color.blue(c1) * inv + Color.blue(c2) * ratio);
        return Color.rgb(r, g, b);
    }
}
