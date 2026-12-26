package com.nothing.blurshortcuts;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Storage and application helpers for built-in and custom frosted glass presets.
 */
public final class GlassPresetsStore {

    private GlassPresetsStore() {}

    public static JSONArray load(SharedPreferences prefs) {
        String raw = prefs.getString(BlurPrefs.KEY_GLASS_CUSTOM_PRESETS, "");
        if (raw == null || raw.isEmpty()) return new JSONArray();
        try {
            return new JSONArray(raw);
        } catch (Throwable ignored) {
            return new JSONArray();
        }
    }

    public static void saveCurrent(SharedPreferences prefs, String name,
                                   String[] blurKeys, int[] blurDefs,
                                   String[] opacityKeys, String[] borderKeys) {
        try {
            JSONObject obj = new JSONObject();
            obj.put("name", name);
            obj.put("tint", prefs.getString(BlurPrefs.KEY_GLASS_TINT_MODE, BlurPrefs.GLASS_TINT_NOTHING));
            JSONObject bMap = new JSONObject();
            for (int i = 0; i < blurKeys.length; i++) {
                bMap.put(blurKeys[i], prefs.getInt(blurKeys[i], blurDefs[i]));
            }
            obj.put("blur", bMap);
            JSONObject oMap = new JSONObject();
            for (String k : opacityKeys) {
                oMap.put(k, prefs.getInt(k, BlurPrefs.DEFAULT_GLASS_OPACITY));
            }
            obj.put("opacity", oMap);
            JSONObject bdMap = new JSONObject();
            for (String k : borderKeys) {
                bdMap.put(k, prefs.getBoolean(k, BlurPrefs.DEFAULT_GLASS_BORDER));
            }
            obj.put("border", bdMap);

            JSONArray arr = load(prefs);
            arr.put(obj);
            prefs.edit().putString(BlurPrefs.KEY_GLASS_CUSTOM_PRESETS, arr.toString()).apply();
        } catch (Throwable ignored) {}
    }

    public static void delete(SharedPreferences prefs, int index) {
        try {
            JSONArray oldArr = load(prefs);
            JSONArray newArr = new JSONArray();
            for (int i = 0; i < oldArr.length(); i++) {
                if (i != index) newArr.put(oldArr.get(i));
            }
            prefs.edit().putString(BlurPrefs.KEY_GLASS_CUSTOM_PRESETS, newArr.toString()).apply();
        } catch (Throwable ignored) {}
    }

    public static void applyUniform(Context ctx, SharedPreferences prefs,
                                    String[] blurKeys, String[] opacityKeys,
                                    int blurPct, int opacityPct) {
        SharedPreferences.Editor ed = prefs.edit();
        for (String k : blurKeys) ed.putInt(k, blurPct);
        for (String k : opacityKeys) ed.putInt(k, opacityPct);
        ed.apply();
        BlurPrefs.broadcastAll(ctx, prefs);
    }

    public static void applyCustom(Context ctx, SharedPreferences prefs, JSONObject obj,
                                   String[] blurKeys, int[] blurDefs,
                                   String[] opacityKeys, String[] borderKeys) {
        if (obj == null) return;
        SharedPreferences.Editor ed = prefs.edit();
        String tint = obj.optString("tint", "");
        if (BlurPrefs.GLASS_TINT_NOTHING.equals(tint) || BlurPrefs.GLASS_TINT_MATERIAL.equals(tint)) {
            ed.putString(BlurPrefs.KEY_GLASS_TINT_MODE, tint);
        }
        JSONObject bMap = obj.optJSONObject("blur");
        if (bMap != null) {
            for (int i = 0; i < blurKeys.length; i++) {
                String k = blurKeys[i];
                if (bMap.has(k)) {
                    ed.putInt(k, Math.max(0, Math.min(100, bMap.optInt(k, blurDefs[i]))));
                }
            }
        }
        JSONObject oMap = obj.optJSONObject("opacity");
        if (oMap != null) {
            for (String k : opacityKeys) {
                if (oMap.has(k)) {
                    ed.putInt(k, Math.max(0, Math.min(100, oMap.optInt(k, BlurPrefs.DEFAULT_GLASS_OPACITY))));
                }
            }
        }
        JSONObject bdMap = obj.optJSONObject("border");
        if (bdMap != null) {
            for (String k : borderKeys) {
                if (bdMap.has(k)) {
                    ed.putBoolean(k, bdMap.optBoolean(k, BlurPrefs.DEFAULT_GLASS_BORDER));
                }
            }
        }
        ed.apply();
        BlurPrefs.broadcastAll(ctx, prefs);
    }
}
