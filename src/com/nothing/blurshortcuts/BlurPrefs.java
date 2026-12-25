package com.nothing.blurshortcuts;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;

/**
 * Shared preference keys, defaults, and live-sync broadcast constants
 * shared between SettingsActivity and XposedInit (SystemUI + Nothing Launcher).
 */
public final class BlurPrefs {
    public static final String PACKAGE_NAME = "com.nothing.blurshortcuts";
    public static final String PREFS_NAME = "blur_prefs";
    public static final String ACTION_PREFS_CHANGED = "com.nothing.blurshortcuts.ACTION_PREFS_CHANGED";
    public static final String PERMISSION_SYNC_PREFS = "com.nothing.blurshortcuts.permission.SYNC_PREFS";

    // Lockscreen
    public static final String KEY_LOCKSCREEN_SHORTCUTS = "lockscreen_shortcuts";
    public static final String KEY_LOCKSCREEN_NOTIFICATIONS = "lockscreen_notifications";
    public static final String KEY_LS_SHORTCUT_SPACING = "ls_shortcut_spacing";
    public static final String KEY_LS_HIDE_NAV_HANDLE = "ls_hide_nav_handle";
    public static final String KEY_LS_UNLOCK_SOUND_ONCE = "ls_unlock_sound_once";
    public static final String KEY_LS_KEEP_WALLPAPER = "ls_keep_wallpaper";
    public static final String KEY_LS_MEDIA_SPACING = "ls_media_spacing";
    public static final String KEY_LS_WIDGET_AOD_CROSSFADE = "ls_widget_aod_crossfade";
    public static final String KEY_LS_UNLOCK_ZOOM = "ls_unlock_zoom";
    public static final String KEY_LS_WAKE_ANIM = "ls_wake_anim";

    // PIN Screen / Bouncer
    public static final String KEY_BOUNCER_MSG_SIZE = "bouncer_msg_size";
    public static final String KEY_BOUNCER_PIN_PAD = "bouncer_pin_pad";
    public static final String KEY_BOUNCER_PIN_DOTS = "bouncer_pin_dots";
    public static final String KEY_BOUNCER_EMERGENCY = "bouncer_emergency";
    public static final String KEY_BOUNCER_SWIPE = "bouncer_swipe";
    public static final String KEY_AOD_WAKE_LEAN = "aod_wake_lean";

    // Heads-Up Notifications (HUN)
    public static final String KEY_HUN_BLUR = "hun_blur";

    // Volume Dialog
    public static final String KEY_VOLUME_BLUR = "volume_blur";

    // Additional SystemUI Glass Surfaces
    public static final String KEY_TOAST_BLUR = "toast_blur";
    public static final String KEY_OVERLAY_BLUR = "overlay_blur";
    public static final String KEY_POWER_MENU_BLUR = "power_menu_blur";

    // Recents / Overview (Nothing Launcher)
    public static final String KEY_RECENTS_PILL = "recents_pill";
    public static final String KEY_RECENTS_MENU = "recents_menu";
    public static final String KEY_RECENTS_CLEAR_ALL = "recents_clear_all";
    public static final String KEY_RECENTS_NO_MENU_DIM = "recents_no_menu_dim";
    public static final String KEY_APP_DRAWER_BLUR = "app_drawer_blur";
    public static final String KEY_HOME_MENU_BLUR = "home_menu_blur";
    public static final String KEY_ICON_POPUP_BLUR = "icon_popup_blur";

    // Home Screen & Folder Icons Blur (Nothing Launcher)
    public static final String KEY_ICONS_WORKSPACE_BLUR = "icons_workspace_blur";
    public static final String KEY_ICONS_FOLDER_BLUR = "icons_folder_blur";
    public static final String KEY_ICONS_DRAG_BLUR = "icons_drag_blur";
    public static final String KEY_ICONS_ALL_APPS_MONO = "icons_all_apps_mono";

    // Polish, Transitions & Animations
    public static final String KEY_APP_TRANSITION_BLUR = "app_transition_blur";
    public static final String KEY_HUN_FLY = "hun_fly";
    public static final String KEY_VOLUME_MOTION = "volume_motion";
    public static final String KEY_GLASS_CORNER_RADIUS = "glass_corner_radius";
    public static final String KEY_NOTIF_POPUP_EXPO = "notif_popup_expo";
    public static final String KEY_SHADE_QS_EXPO = "shade_qs_expo";
    public static final String KEY_DRAWER_BACK = "drawer_back";
    public static final String KEY_THUMB_REACH = "thumb_reach";
    public static final String KEY_LAUNCHER_GESTURE_LEAN = "launcher_gesture_lean";
    public static final String KEY_LAUNCHER_ANIM_EXPO = "launcher_anim_expo";

    // Navigation
    public static final String KEY_NAV_HANDLE_WIDTH = "nav_handle_width";
    public static final String KEY_NAV_HANDLE_FOLLOW = "nav_handle_follow";
    public static final String KEY_BACK_GESTURE_AOSP = "back_gesture_aosp";
    public static final String KEY_IME_HIDE_BUTTON = "ime_hide_button";
    public static final String KEY_HAPTIC_NO_THROTTLE = "haptic_no_throttle";

    // Built-in Live Icon Generator
    public static final String KEY_ICON_GEN_ENABLED = "icon_gen_enabled";
    public static final String KEY_ICON_GEN_STYLE = "icon_gen_style";
    public static final String KEY_ICON_GEN_SCALE = "icon_gen_scale";
    public static final String KEY_ICON_GEN_CONTRAST = "icon_gen_contrast";
    public static final String KEY_ICON_GEN_OVERRIDES = "icon_gen_overrides";

    public static final String ICON_STYLE_MONOCHROME = "monochrome";
    public static final String ICON_STYLE_COLOR_GLASS = "color_glass";
    public static final String ICON_STYLE_SYSTEM = "system";
    public static final String ICON_STYLE_DEFAULT = "default";

    public static final int DEFAULT_ICON_GEN_SCALE = 100;     // 70..130 (%)
    public static final int DEFAULT_ICON_GEN_CONTRAST = 50;   // 0..100 (%)

    // Per-surface Glass Customizer (blur radius, tint opacity, tint mode)
    public static final String KEY_GLASS_TINT_MODE = "glass_tint_mode";
    public static final String GLASS_TINT_NOTHING = "nothing";
    public static final String GLASS_TINT_MATERIAL = "material";

    public static final String KEY_GLASS_HUN_BLUR = "glass_hun_blur";
    public static final String KEY_GLASS_HUN_OPACITY = "glass_hun_opacity";
    public static final String KEY_GLASS_VOL_BLUR = "glass_vol_blur";
    public static final String KEY_GLASS_VOL_OPACITY = "glass_vol_opacity";
    public static final String KEY_GLASS_RECENTS_BLUR = "glass_recents_blur";
    public static final String KEY_GLASS_RECENTS_OPACITY = "glass_recents_opacity";
    public static final String KEY_GLASS_WIDGET_BLUR = "glass_widget_blur";
    public static final String KEY_GLASS_WIDGET_OPACITY = "glass_widget_opacity";
    public static final String KEY_GLASS_TOAST_BLUR = "glass_toast_blur";
    public static final String KEY_GLASS_TOAST_OPACITY = "glass_toast_opacity";
    public static final String KEY_GLASS_POWER_BLUR = "glass_power_blur";
    public static final String KEY_GLASS_POWER_OPACITY = "glass_power_opacity";
    public static final String KEY_GLASS_OVERLAY_BLUR = "glass_overlay_blur";
    public static final String KEY_GLASS_OVERLAY_OPACITY = "glass_overlay_opacity";
    public static final String KEY_GLASS_DRAWER_BLUR = "glass_drawer_blur";
    public static final String KEY_GLASS_DRAWER_OPACITY = "glass_drawer_opacity";
    public static final String KEY_GLASS_BACK_BLUR = "glass_back_blur";
    public static final String KEY_GLASS_BACK_OPACITY = "glass_back_opacity";
    public static final String KEY_GLASS_HOME_MENU_BLUR = "glass_home_menu_blur";
    public static final String KEY_GLASS_HOME_MENU_OPACITY = "glass_home_menu_opacity";

    public static final String KEY_GLASS_HUN_BORDER = "glass_hun_border";
    public static final String KEY_GLASS_VOL_BORDER = "glass_vol_border";
    public static final String KEY_GLASS_RECENTS_BORDER = "glass_recents_border";
    public static final String KEY_GLASS_WIDGET_BORDER = "glass_widget_border";
    public static final String KEY_GLASS_TOAST_BORDER = "glass_toast_border";
    public static final String KEY_GLASS_POWER_BORDER = "glass_power_border";
    public static final String KEY_GLASS_OVERLAY_BORDER = "glass_overlay_border";
    public static final String KEY_GLASS_DRAWER_BORDER = "glass_drawer_border";
    public static final String KEY_GLASS_BACK_BORDER = "glass_back_border";
    public static final String KEY_GLASS_HOME_MENU_BORDER = "glass_home_menu_border";

    public static final String KEY_GLASS_BLUR_SCALE_V2 = "_internal_glass_blur_pct_v2";
    public static final String KEY_GLASS_BLUR_SCALE_V3 = "_internal_glass_blur_pct_v3";
    public static final String KEY_GLASS_CUSTOM_PRESETS = "glass_custom_presets";

    // Unified 0..100% perceptual blur (p^1.5) & opacity (p^1.6) scale across all 8 glass zones
    // Stock optical equivalents sit around ~63% blur (32 dp) / ~63% opacity (1.0x alpha)
    public static final int DEFAULT_GLASS_HUN_BLUR = 63;      // 0..100% (63% ≈ 32 dp stock)
    public static final int DEFAULT_GLASS_VOL_BLUR = 58;      // 0..100% (58% ≈ 28 dp)
    public static final int DEFAULT_GLASS_RECENTS_BLUR = 49;  // 0..100% (49% ≈ 22 dp)
    public static final int DEFAULT_GLASS_WIDGET_BLUR = 57;   // 0..100% (57% ≈ 15.06 native radius)
    public static final int DEFAULT_GLASS_TOAST_BLUR = 58;    // 0..100% (58% ≈ 28 dp)
    public static final int DEFAULT_GLASS_POWER_BLUR = 58;    // 0..100% (58% ≈ 28 dp)
    public static final int DEFAULT_GLASS_OVERLAY_BLUR = 58;  // 0..100% (58% ≈ 28 dp)
    public static final int DEFAULT_GLASS_DRAWER_BLUR = 63;   // 0..100% (63% ≈ 32 dp)
    public static final int DEFAULT_GLASS_BACK_BLUR = 58;     // 0..100% (58% ≈ 28 dp)
    public static final int DEFAULT_GLASS_HOME_MENU_BLUR = 58;// 0..100% (58% ≈ 28 dp)
    public static final int DEFAULT_GLASS_OPACITY = 63;       // 0..100% (63% ≈ 1.0x stock alpha)
    public static final boolean DEFAULT_GLASS_BORDER = false;

    // App UI appearance & localization
    public static final String KEY_APP_THEME = "app_theme";
    public static final String THEME_SYSTEM = "system";
    public static final String THEME_LIGHT = "light";
    public static final String THEME_DARK = "dark";
    public static final String THEME_MATERIAL = "material";
    public static final String KEY_DARK_AMOLED = "dark_amoled";
    public static final String KEY_MATERIAL_AMOLED = "material_amoled";
    public static final String KEY_APP_LANGUAGE = "app_language";
    public static final String LANG_SYSTEM = "system";

    public static final String[] ALL_KEYS = {
            KEY_LOCKSCREEN_SHORTCUTS,
            KEY_LOCKSCREEN_NOTIFICATIONS,
            KEY_LS_SHORTCUT_SPACING,
            KEY_LS_HIDE_NAV_HANDLE,
            KEY_LS_UNLOCK_SOUND_ONCE,
            KEY_LS_KEEP_WALLPAPER,
            KEY_LS_MEDIA_SPACING,
            KEY_LS_WIDGET_AOD_CROSSFADE,
            KEY_LS_UNLOCK_ZOOM,
            KEY_LS_WAKE_ANIM,
            KEY_BOUNCER_MSG_SIZE,
            KEY_BOUNCER_PIN_PAD,
            KEY_BOUNCER_PIN_DOTS,
            KEY_BOUNCER_EMERGENCY,
            KEY_BOUNCER_SWIPE,
            KEY_AOD_WAKE_LEAN,
            KEY_HUN_BLUR,
            KEY_VOLUME_BLUR,
            KEY_TOAST_BLUR,
            KEY_OVERLAY_BLUR,
            KEY_POWER_MENU_BLUR,
            KEY_RECENTS_PILL,
            KEY_RECENTS_MENU,
            KEY_RECENTS_CLEAR_ALL,
            KEY_RECENTS_NO_MENU_DIM,
            KEY_APP_DRAWER_BLUR,
            KEY_HOME_MENU_BLUR,
            KEY_ICON_POPUP_BLUR,
            KEY_ICONS_WORKSPACE_BLUR,
            KEY_ICONS_FOLDER_BLUR,
            KEY_ICONS_DRAG_BLUR,
            KEY_ICONS_ALL_APPS_MONO,
            KEY_APP_TRANSITION_BLUR,
            KEY_HUN_FLY,
            KEY_VOLUME_MOTION,
            KEY_GLASS_CORNER_RADIUS,
            KEY_NOTIF_POPUP_EXPO,
            KEY_SHADE_QS_EXPO,
            KEY_DRAWER_BACK,
            KEY_THUMB_REACH,
            KEY_LAUNCHER_GESTURE_LEAN,
            KEY_LAUNCHER_ANIM_EXPO,
            KEY_NAV_HANDLE_WIDTH,
            KEY_NAV_HANDLE_FOLLOW,
            KEY_BACK_GESTURE_AOSP,
            KEY_IME_HIDE_BUTTON,
            KEY_HAPTIC_NO_THROTTLE
    };

    public static final String[] ALL_GLASS_BLUR_KEYS = {
            KEY_GLASS_HUN_BLUR,
            KEY_GLASS_VOL_BLUR,
            KEY_GLASS_RECENTS_BLUR,
            KEY_GLASS_WIDGET_BLUR,
            KEY_GLASS_TOAST_BLUR,
            KEY_GLASS_POWER_BLUR,
            KEY_GLASS_OVERLAY_BLUR,
            KEY_GLASS_DRAWER_BLUR,
            KEY_GLASS_BACK_BLUR,
            KEY_GLASS_HOME_MENU_BLUR
    };

    public static final String[] ALL_GLASS_OPACITY_KEYS = {
            KEY_GLASS_HUN_OPACITY,
            KEY_GLASS_VOL_OPACITY,
            KEY_GLASS_RECENTS_OPACITY,
            KEY_GLASS_WIDGET_OPACITY,
            KEY_GLASS_TOAST_OPACITY,
            KEY_GLASS_POWER_OPACITY,
            KEY_GLASS_OVERLAY_OPACITY,
            KEY_GLASS_DRAWER_OPACITY,
            KEY_GLASS_BACK_OPACITY,
            KEY_GLASS_HOME_MENU_OPACITY
    };

    private BlurPrefs() {}

    public static int migrateLinearBlurPctToGamma(int v) {
        if (v <= 0) return 0;
        if (v >= 100) return 100;
        return Math.max(0, Math.min(100, (int) Math.round(100.0 * Math.pow(v / 100.0, 2.0 / 3.0))));
    }

    public static int migrateLinearOpacityPctToGamma(int v) {
        if (v <= 0) return 0;
        int clamped = Math.min(100, v);
        double oldScale = (clamped <= 50) ? (clamped / 50.0) : (1.0 + ((clamped - 50.0) / 50.0) * 0.85);
        double norm = Math.max(0.0, Math.min(1.0, oldScale / 2.1));
        return Math.max(0, Math.min(100, (int) Math.round(100.0 * Math.pow(norm, 1.0 / 1.6))));
    }

    /**
     * Idempotent one-time V2 + V3 glass scale migration. Safe to call from SettingsActivity
     * or PrefsProvider on every openPrefs() — no-op once V3 flag is set.
     */
    public static boolean migrateGlassPrefsIfNeeded(Context ctx, SharedPreferences sp) {
        if (sp == null) return false;
        boolean changed = false;

        if (!sp.getBoolean(KEY_GLASS_BLUR_SCALE_V2, false)) {
            SharedPreferences.Editor ed = sp.edit();
            String[] dpKeys = new String[]{
                    KEY_GLASS_HUN_BLUR, KEY_GLASS_VOL_BLUR, KEY_GLASS_RECENTS_BLUR,
                    KEY_GLASS_TOAST_BLUR, KEY_GLASS_POWER_BLUR, KEY_GLASS_OVERLAY_BLUR, KEY_GLASS_DRAWER_BLUR
            };
            for (String k : dpKeys) {
                if (sp.contains(k)) {
                    int oldDp = sp.getInt(k, -1);
                    if (oldDp >= 0 && oldDp <= 64) {
                        ed.putInt(k, Math.max(0, Math.min(100, Math.round(oldDp * 100f / 64f))));
                    }
                }
            }
            if (sp.contains(KEY_GLASS_WIDGET_BLUR)) {
                int oldWid = sp.getInt(KEY_GLASS_WIDGET_BLUR, -1);
                if (oldWid >= 0 && oldWid <= 35) {
                    ed.putInt(KEY_GLASS_WIDGET_BLUR, Math.max(0, Math.min(100, Math.round(oldWid * 100f / 35f))));
                }
            }
            ed.putBoolean(KEY_GLASS_BLUR_SCALE_V2, true);
            ed.apply();
            changed = true;
        }

        if (!sp.getBoolean(KEY_GLASS_BLUR_SCALE_V3, false)) {
            SharedPreferences.Editor ed = sp.edit();
            for (String k : ALL_GLASS_BLUR_KEYS) {
                if (sp.contains(k)) {
                    int oldV = sp.getInt(k, -1);
                    if (oldV >= 0 && oldV <= 100) {
                        ed.putInt(k, migrateLinearBlurPctToGamma(oldV));
                    }
                }
            }
            for (String k : ALL_GLASS_OPACITY_KEYS) {
                if (sp.contains(k)) {
                    int oldV = sp.getInt(k, -1);
                    if (oldV >= 0 && oldV <= 100) {
                        ed.putInt(k, migrateLinearOpacityPctToGamma(oldV));
                    }
                }
            }
            String rawPresets = sp.getString(KEY_GLASS_CUSTOM_PRESETS, "");
            if (rawPresets != null && !rawPresets.isEmpty()) {
                try {
                    org.json.JSONArray arr = new org.json.JSONArray(rawPresets);
                    for (int i = 0; i < arr.length(); i++) {
                        org.json.JSONObject obj = arr.optJSONObject(i);
                        if (obj == null) continue;
                        org.json.JSONObject bMap = obj.optJSONObject("blur");
                        if (bMap != null) {
                            java.util.Iterator<String> it = bMap.keys();
                            while (it.hasNext()) {
                                String k = it.next();
                                int oldV = bMap.optInt(k, -1);
                                if (oldV >= 0 && oldV <= 100) {
                                    bMap.put(k, migrateLinearBlurPctToGamma(oldV));
                                }
                            }
                        }
                        org.json.JSONObject oMap = obj.optJSONObject("opacity");
                        if (oMap != null) {
                            java.util.Iterator<String> it = oMap.keys();
                            while (it.hasNext()) {
                                String k = it.next();
                                int oldV = oMap.optInt(k, -1);
                                if (oldV >= 0 && oldV <= 100) {
                                    oMap.put(k, migrateLinearOpacityPctToGamma(oldV));
                                }
                            }
                        }
                    }
                    ed.putString(KEY_GLASS_CUSTOM_PRESETS, arr.toString());
                } catch (Throwable ignored) {}
            }
            ed.putBoolean(KEY_GLASS_BLUR_SCALE_V3, true);
            ed.apply();
            changed = true;
        }

        if (changed && ctx != null) {
            broadcastAll(ctx, sp);
        }
        return changed;
    }

    /**
     * Opens SharedPreferences in MODE_WORLD_READABLE when LSPosed xposedsharedprefs is active,
     * falling back to MODE_PRIVATE if the module is not yet active.
     * Automatically runs idempotent V2/V3 glass scale migration if needed.
     */
    @SuppressWarnings("deprecation")
    public static SharedPreferences openPrefs(Context ctx, boolean[] outWorldReadable) {
        SharedPreferences sp;
        try {
            sp = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_WORLD_READABLE);
            if (outWorldReadable != null && outWorldReadable.length > 0) {
                outWorldReadable[0] = true;
            }
        } catch (SecurityException se) {
            if (outWorldReadable != null && outWorldReadable.length > 0) {
                outWorldReadable[0] = false;
            }
            sp = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        }
        try {
            migrateGlassPrefsIfNeeded(ctx, sp);
        } catch (Throwable ignored) {}
        return sp;
    }

    /**
     * Notifies SystemUI, Nothing Launcher, IME, and system_server that preferences changed
     * so they reload directly from XSharedPreferences without trusting broadcast extras.
     */
    public static void broadcastAll(Context ctx, SharedPreferences sp) {
        Intent intent = new Intent(ACTION_PREFS_CHANGED);
        try {
            ctx.sendBroadcast(intent);
        } catch (Throwable ignored) {}
    }
}
