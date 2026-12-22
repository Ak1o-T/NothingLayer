package com.nothing.blurshortcuts;

import android.view.animation.Interpolator;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Arrays;

import de.robv.android.xposed.XposedHelpers;

/**
 * Shared reflection and normalized animation easing utilities used across
 * NothingLayer's SystemUI, Launcher, IME, and system_server hooks.
 */
public final class HookUtils {

    private static final float EXPO_NORM = 1f - (float) Math.pow(2.0, -10.0);

    public static final Interpolator EASE_OUT_EXPO = new Interpolator() {
        @Override
        public float getInterpolation(float t) {
            return easeOutExpo(t);
        }
    };

    private HookUtils() {}

    /** Normalized easeOutExpo curve strictly mapping [0, 1] -> [0, 1]. */
    public static float easeOutExpo(float t) {
        if (t >= 1f) return 1f;
        if (t <= 0f) return 0f;
        return (1f - (float) Math.pow(2.0, -10.0 * t)) / EXPO_NORM;
    }

    /** Normalized easeInExpo curve strictly mapping [0, 1] -> [0, 1]. */
    public static float easeInExpo(float t) {
        if (t <= 0f) return 0f;
        if (t >= 1f) return 1f;
        return ((float) Math.pow(2.0, 10.0 * (t - 1.0)) - (float) Math.pow(2.0, -10.0)) / EXPO_NORM;
    }

    public static Class<?> findClassSafe(String name, ClassLoader cl) {
        try {
            return XposedHelpers.findClass(name, cl);
        } catch (Throwable ignored) {
            return null;
        }
    }

    public static Object getStaticFieldSafe(Class<?> cls, String name) {
        if (cls == null) return null;
        try {
            Field f = cls.getField(name);
            f.setAccessible(true);
            return f.get(null);
        } catch (Throwable ignored) {
            return null;
        }
    }

    public static Field findFieldSafe(Class<?> cls, String name) {
        Class<?> cur = cls;
        while (cur != null && cur != Object.class) {
            try {
                Field f = cur.getDeclaredField(name);
                f.setAccessible(true);
                return f;
            } catch (NoSuchFieldException ignored) {
                cur = cur.getSuperclass();
            }
        }
        return null;
    }

    public static Method findMethodSafe(Class<?> cls, String name, Class<?>... params) {
        Class<?> cur = cls;
        while (cur != null && cur != Object.class) {
            try {
                Method m = cur.getDeclaredMethod(name, params);
                m.setAccessible(true);
                return m;
            } catch (NoSuchMethodException ignored) {
                cur = cur.getSuperclass();
            }
        }
        try {
            Method m = cls.getMethod(name, params);
            m.setAccessible(true);
            return m;
        } catch (Throwable ignored) {
            return null;
        }
    }

    public static Method findPrefixedMethod(Class<?> cls, String prefix, String preferredName, Class<?>... params) {
        if (cls == null) return null;
        Method fallback = null;
        for (Method m : cls.getMethods()) {
            String n = m.getName();
            if (!n.startsWith(prefix) || n.contains("$")) continue;
            if (!Arrays.equals(m.getParameterTypes(), params)) continue;
            if (preferredName != null && preferredName.equals(n)) return m;
            if (fallback == null) fallback = m;
        }
        return fallback;
    }
}
