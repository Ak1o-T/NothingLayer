package com.nothing.blurshortcuts;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.Uri;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Iterator;
import java.util.Map;
import java.util.Set;

/**
 * JSON backup export & validated import for NothingLayer preferences.
 */
public final class PrefsBackupManager {

    private static final int MAX_BACKUP_BYTES = 256 * 1024;
    private static final Set<String> ALLOWED_KEYS = buildAllowedKeys();

    private PrefsBackupManager() {}

    private static Set<String> buildAllowedKeys() {
        Set<String> s = new HashSet<>(Arrays.asList(BlurPrefs.ALL_KEYS));
        s.add(BlurPrefs.KEY_ICON_GEN_ENABLED);
        s.add(BlurPrefs.KEY_ICON_GEN_STYLE);
        s.add(BlurPrefs.KEY_ICON_GEN_SCALE);
        s.add(BlurPrefs.KEY_ICON_GEN_CONTRAST);
        s.add(BlurPrefs.KEY_ICON_GEN_OVERRIDES);
        s.add(BlurPrefs.KEY_GLASS_TINT_MODE);
        s.addAll(Arrays.asList(BlurPrefs.ALL_GLASS_BLUR_KEYS));
        s.addAll(Arrays.asList(BlurPrefs.ALL_GLASS_OPACITY_KEYS));
        s.add(BlurPrefs.KEY_GLASS_HUN_BORDER);
        s.add(BlurPrefs.KEY_GLASS_VOL_BORDER);
        s.add(BlurPrefs.KEY_GLASS_RECENTS_BORDER);
        s.add(BlurPrefs.KEY_GLASS_WIDGET_BORDER);
        s.add(BlurPrefs.KEY_GLASS_TOAST_BORDER);
        s.add(BlurPrefs.KEY_GLASS_POWER_BORDER);
        s.add(BlurPrefs.KEY_GLASS_OVERLAY_BORDER);
        s.add(BlurPrefs.KEY_GLASS_DRAWER_BORDER);
        s.add(BlurPrefs.KEY_GLASS_BACK_BORDER);
        s.add(BlurPrefs.KEY_GLASS_HOME_MENU_BORDER);
        s.add(BlurPrefs.KEY_GLASS_CUSTOM_PRESETS);
        s.add(BlurPrefs.KEY_APP_THEME);
        s.add(BlurPrefs.KEY_DARK_AMOLED);
        s.add(BlurPrefs.KEY_MATERIAL_AMOLED);
        s.add(BlurPrefs.KEY_APP_LANGUAGE);
        return s;
    }

    public static boolean exportToUri(Context ctx, SharedPreferences prefs, String versionName, Uri uri) {
        if (ctx == null || prefs == null || uri == null) return false;
        try {
            JSONObject root = new JSONObject();
            root.put("app", "NothingLayer");
            root.put("version", versionName != null ? versionName : "");
            root.put("exported_at", System.currentTimeMillis());

            JSONObject prefsJson = new JSONObject();
            for (Map.Entry<String, ?> e : prefs.getAll().entrySet()) {
                String k = e.getKey();
                Object v = e.getValue();
                if (k == null || v == null || !ALLOWED_KEYS.contains(k)) continue;
                JSONObject item = new JSONObject();
                if (v instanceof Boolean) {
                    item.put("t", "b");
                    item.put("v", v);
                } else if (v instanceof Integer) {
                    item.put("t", "i");
                    item.put("v", v);
                } else if (v instanceof Long) {
                    item.put("t", "l");
                    item.put("v", v);
                } else if (v instanceof Float) {
                    item.put("t", "f");
                    item.put("v", ((Float) v).doubleValue());
                } else if (v instanceof String) {
                    item.put("t", "s");
                    item.put("v", v);
                } else {
                    continue;
                }
                prefsJson.put(k, item);
            }
            root.put("prefs", prefsJson);

            byte[] bytes = root.toString(2).getBytes(StandardCharsets.UTF_8);
            try (OutputStream os = ctx.getContentResolver().openOutputStream(uri, "wt")) {
                if (os == null) return false;
                os.write(bytes);
                os.flush();
                return true;
            }
        } catch (Throwable ignored) {
            return false;
        }
    }

    public static boolean importFromUri(Context ctx, SharedPreferences prefs, Uri uri) {
        if (ctx == null || prefs == null || uri == null) return false;
        try {
            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            try (InputStream is = ctx.getContentResolver().openInputStream(uri)) {
                if (is == null) return false;
                byte[] buf = new byte[4096];
                int n;
                int total = 0;
                while ((n = is.read(buf)) != -1) {
                    total += n;
                    if (total > MAX_BACKUP_BYTES) return false;
                    baos.write(buf, 0, n);
                }
            }
            JSONObject root = new JSONObject(baos.toString("UTF-8"));
            if (!"NothingLayer".equals(root.optString("app"))) return false;
            JSONObject prefsJson = root.getJSONObject("prefs");

            SharedPreferences.Editor ed = prefs.edit();
            for (String existingKey : prefs.getAll().keySet()) {
                if (existingKey != null && !existingKey.startsWith("_internal_")) {
                    ed.remove(existingKey);
                }
            }
            Iterator<String> keys = prefsJson.keys();
            while (keys.hasNext()) {
                String k = keys.next();
                if (k == null || !ALLOWED_KEYS.contains(k)) continue;
                JSONObject item = prefsJson.optJSONObject(k);
                if (item == null) continue;
                String t = item.optString("t");
                if ("b".equals(t)) {
                    ed.putBoolean(k, item.optBoolean("v"));
                } else if ("i".equals(t)) {
                    int iv = item.optInt("v");
                    if (BlurPrefs.KEY_ICON_GEN_SCALE.equals(k)) {
                        iv = Math.max(70, Math.min(130, iv));
                    } else if (BlurPrefs.KEY_ICON_GEN_CONTRAST.equals(k)
                            || k.endsWith("_opacity")
                            || (k.startsWith("glass_") && k.endsWith("_blur"))) {
                        iv = Math.max(0, Math.min(100, iv));
                    } else {
                        continue;
                    }
                    ed.putInt(k, iv);
                } else if ("s".equals(t)) {
                    String sv = item.optString("v", "");
                    if (sv.length() > 16384) continue;
                    if (BlurPrefs.KEY_GLASS_TINT_MODE.equals(k)) {
                        if (!BlurPrefs.GLASS_TINT_NOTHING.equals(sv) && !BlurPrefs.GLASS_TINT_MATERIAL.equals(sv)) continue;
                    } else if (BlurPrefs.KEY_ICON_GEN_STYLE.equals(k)) {
                        if (!BlurPrefs.ICON_STYLE_MONOCHROME.equals(sv)
                                && !BlurPrefs.ICON_STYLE_COLOR_GLASS.equals(sv)
                                && !BlurPrefs.ICON_STYLE_SYSTEM.equals(sv)) continue;
                    } else if (BlurPrefs.KEY_APP_THEME.equals(k)) {
                        if (!BlurPrefs.THEME_SYSTEM.equals(sv) && !BlurPrefs.THEME_LIGHT.equals(sv)
                                && !BlurPrefs.THEME_DARK.equals(sv) && !BlurPrefs.THEME_MATERIAL.equals(sv)) continue;
                    } else if (BlurPrefs.KEY_APP_LANGUAGE.equals(k)) {
                        if (!BlurPrefs.LANG_SYSTEM.equals(sv) && !sv.matches("[a-z]{2}")) continue;
                    } else if (BlurPrefs.KEY_ICON_GEN_OVERRIDES.equals(k)) {
                        sv = LiveIconGenerator.serializeOverrides(LiveIconGenerator.parseOverrides(sv));
                    } else if (BlurPrefs.KEY_GLASS_CUSTOM_PRESETS.equals(k)) {
                        try {
                            sv = new JSONArray(sv).toString();
                        } catch (Throwable ignored) {
                            continue;
                        }
                    } else {
                        continue;
                    }
                    ed.putString(k, sv);
                }
            }
            return ed.commit();
        } catch (Throwable ignored) {
            return false;
        }
    }
}
