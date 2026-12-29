package com.nothing.blurshortcuts;

import android.content.Context;
import android.content.res.Configuration;
import android.graphics.drawable.Drawable;
import android.os.PowerManager;
import android.os.SystemClock;
import android.view.SurfaceControl;
import android.view.View;
import android.view.ViewParent;
import android.view.animation.Interpolator;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.concurrent.ConcurrentHashMap;

import de.robv.android.xposed.XposedHelpers;

/**
 * Shared reflection and normalized animation easing utilities used across
 * NothingLayer's SystemUI, Launcher, IME, and system_server hooks.
 */
public final class HookUtils {

    private static final float EXPO_NORM = 1f - (float) Math.pow(2.0, -10.0);
    private static final int MAX_CACHE_ENTRIES = 512;
    private static final Object NOT_FOUND = new Object();
    private static final ConcurrentHashMap<String, Object> sFieldCache = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<String, Object> sMethodCache = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<String, Object> sPrefixedMethodCache = new ConcurrentHashMap<>();

    private static volatile boolean sBlurReflectChecked = false;
    private static Method sGetViewRootImpl;
    private static Method sGetSurfaceControl;
    private static Method sCreateBackgroundBlurDrawable;
    private static Method sSetBlurRadius;
    private static Method sSetCornerRadiusSingle;
    private static Method sSetCornerRadiusQuad;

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
            Field f = findFieldSafe(cls, name);
            if (f == null) {
                f = cls.getField(name);
                f.setAccessible(true);
            }
            return f.get(null);
        } catch (Throwable ignored) {
            return null;
        }
    }

    public static Field findFieldSafe(Class<?> cls, String name) {
        if (cls == null || name == null) return null;
        String key = cls.getName() + "#" + System.identityHashCode(cls) + ":" + name;
        Object cached = sFieldCache.get(key);
        if (cached != null) return (cached == NOT_FOUND) ? null : (Field) cached;
        Class<?> cur = cls;
        while (cur != null && cur != Object.class) {
            try {
                Field f = cur.getDeclaredField(name);
                f.setAccessible(true);
                if (sFieldCache.size() >= MAX_CACHE_ENTRIES) sFieldCache.clear();
                sFieldCache.put(key, f);
                return f;
            } catch (NoSuchFieldException ignored) {
                cur = cur.getSuperclass();
            }
        }
        if (sFieldCache.size() >= MAX_CACHE_ENTRIES) sFieldCache.clear();
        sFieldCache.put(key, NOT_FOUND);
        return null;
    }

    private static String buildMethodKey(Class<?> cls, String name, Class<?>[] params) {
        StringBuilder sb = new StringBuilder(64);
        sb.append(cls.getName()).append('#').append(System.identityHashCode(cls)).append(':').append(name).append('(');
        if (params != null) {
            for (int i = 0; i < params.length; i++) {
                if (i > 0) sb.append(',');
                sb.append(params[i] != null ? params[i].getName() : "null");
            }
        }
        sb.append(')');
        return sb.toString();
    }

    public static Method findMethodSafe(Class<?> cls, String name, Class<?>... params) {
        if (cls == null || name == null) return null;
        String key = buildMethodKey(cls, name, params);
        Object cached = sMethodCache.get(key);
        if (cached != null) return (cached == NOT_FOUND) ? null : (Method) cached;
        Class<?> cur = cls;
        while (cur != null && cur != Object.class) {
            try {
                Method m = cur.getDeclaredMethod(name, params);
                m.setAccessible(true);
                if (sMethodCache.size() >= MAX_CACHE_ENTRIES) sMethodCache.clear();
                sMethodCache.put(key, m);
                return m;
            } catch (NoSuchMethodException ignored) {
                cur = cur.getSuperclass();
            }
        }
        try {
            Method m = cls.getMethod(name, params);
            m.setAccessible(true);
            if (sMethodCache.size() >= MAX_CACHE_ENTRIES) sMethodCache.clear();
            sMethodCache.put(key, m);
            return m;
        } catch (Throwable ignored) {
            if (sMethodCache.size() >= MAX_CACHE_ENTRIES) sMethodCache.clear();
            sMethodCache.put(key, NOT_FOUND);
            return null;
        }
    }

    public static Method findPrefixedMethod(Class<?> cls, String prefix, String preferredName, Class<?>... params) {
        if (cls == null || prefix == null) return null;
        String key = buildMethodKey(cls, prefix + "|" + (preferredName != null ? preferredName : ""), params);
        Object cached = sPrefixedMethodCache.get(key);
        if (cached != null) return (cached == NOT_FOUND) ? null : (Method) cached;
        Method fallback = null;
        for (Method m : cls.getMethods()) {
            String n = m.getName();
            if (!n.startsWith(prefix) || n.contains("$")) continue;
            if (!Arrays.equals(m.getParameterTypes(), params)) continue;
            if (preferredName != null && preferredName.equals(n)) {
                m.setAccessible(true);
                if (sPrefixedMethodCache.size() >= MAX_CACHE_ENTRIES) sPrefixedMethodCache.clear();
                sPrefixedMethodCache.put(key, m);
                return m;
            }
            if (fallback == null) fallback = m;
        }
        if (sPrefixedMethodCache.size() >= MAX_CACHE_ENTRIES) sPrefixedMethodCache.clear();
        if (fallback != null) {
            fallback.setAccessible(true);
            sPrefixedMethodCache.put(key, fallback);
        } else {
            sPrefixedMethodCache.put(key, NOT_FOUND);
        }
        return fallback;
    }

    private static volatile boolean sCachedPowerSave = false;
    private static volatile long sPowerSaveCheckUptime = 0L;

    public static boolean isDarkMode(Context ctx) {
        if (ctx == null) return false;
        return (ctx.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)
                == Configuration.UI_MODE_NIGHT_YES;
    }

    /** Cached PowerManager.isPowerSaveMode() check (2s TTL) safe for hot paths. */
    public static boolean isPowerSaveMode(Context ctx) {
        if (ctx == null) return false;
        long now = SystemClock.uptimeMillis();
        if (now - sPowerSaveCheckUptime < 2000L) return sCachedPowerSave;
        sPowerSaveCheckUptime = now;
        try {
            PowerManager pm = (PowerManager) ctx.getSystemService(Context.POWER_SERVICE);
            sCachedPowerSave = (pm != null && pm.isPowerSaveMode());
        } catch (Throwable ignored) {
            sCachedPowerSave = false;
        }
        return sCachedPowerSave;
    }

    public static boolean isDescendantOf(View child, View ancestor) {
        if (child == null || ancestor == null) return false;
        if (child == ancestor) return true;
        ViewParent p = child.getParent();
        while (p instanceof View) {
            if (p == ancestor) return true;
            p = p.getParent();
        }
        return false;
    }

    public static float computeEffectiveAlpha(View view) {
        float a = 1.0f;
        View cur = view;
        int guard = 0;
        while (cur != null && guard++ < 16) {
            if (cur.getVisibility() != View.VISIBLE) return 0f;
            a *= cur.getAlpha();
            if (a < 0.01f) return 0f;
            ViewParent p = cur.getParent();
            cur = (p instanceof View) ? (View) p : null;
        }
        return Math.max(0f, Math.min(1f, a));
    }

    private static void ensureBlurReflection(ClassLoader cl) {
        if (sBlurReflectChecked) return;
        sBlurReflectChecked = true;
        try {
            sGetViewRootImpl = View.class.getMethod("getViewRootImpl");
            sGetViewRootImpl.setAccessible(true);
        } catch (Throwable ignored) {}
        try {
            Class<?> vriCls = (cl != null)
                    ? cl.loadClass("android.view.ViewRootImpl")
                    : Class.forName("android.view.ViewRootImpl");
            sCreateBackgroundBlurDrawable = vriCls.getMethod("createBackgroundBlurDrawable");
            sCreateBackgroundBlurDrawable.setAccessible(true);
            try {
                sGetSurfaceControl = vriCls.getMethod("getSurfaceControl");
                sGetSurfaceControl.setAccessible(true);
            } catch (Throwable ignored) {}
        } catch (Throwable ignored) {}
        try {
            Class<?> bbdCls = (cl != null)
                    ? cl.loadClass("com.android.internal.graphics.drawable.BackgroundBlurDrawable")
                    : Class.forName("com.android.internal.graphics.drawable.BackgroundBlurDrawable");
            sSetBlurRadius = bbdCls.getMethod("setBlurRadius", int.class);
            sSetBlurRadius.setAccessible(true);
            try {
                sSetCornerRadiusSingle = bbdCls.getMethod("setCornerRadius", float.class);
                sSetCornerRadiusSingle.setAccessible(true);
            } catch (Throwable ignored) {}
            try {
                sSetCornerRadiusQuad = bbdCls.getMethod("setCornerRadius", float.class, float.class, float.class, float.class);
                sSetCornerRadiusQuad.setAccessible(true);
            } catch (Throwable ignored) {}
        } catch (Throwable ignored) {}
    }

    public static Drawable createBackgroundBlurDrawable(View view, ClassLoader cl) {
        if (view == null) return null;
        ensureBlurReflection(cl);
        if (sGetViewRootImpl == null || sCreateBackgroundBlurDrawable == null) return null;
        try {
            Object vri = sGetViewRootImpl.invoke(view);
            if (vri == null && view.getRootView() != null) {
                vri = sGetViewRootImpl.invoke(view.getRootView());
            }
            if (vri != null) {
                Object d = sCreateBackgroundBlurDrawable.invoke(vri);
                if (d instanceof Drawable) return (Drawable) d;
            }
        } catch (Throwable ignored) {}
        return null;
    }

    public static void setBlurRadius(Drawable d, int radiusPx) {
        if (d == null) return;
        ensureBlurReflection(d.getClass().getClassLoader());
        if (sSetBlurRadius == null) return;
        try {
            sSetBlurRadius.invoke(d, radiusPx);
        } catch (Throwable ignored) {}
    }

    public static void setBlurCornerRadius(Drawable d, float radiusPx) {
        if (d == null) return;
        ensureBlurReflection(d.getClass().getClassLoader());
        if (sSetCornerRadiusSingle != null) {
            try {
                sSetCornerRadiusSingle.invoke(d, radiusPx);
                return;
            } catch (Throwable ignored) {}
        }
        if (sSetCornerRadiusQuad != null) {
            try {
                sSetCornerRadiusQuad.invoke(d, radiusPx, radiusPx, radiusPx, radiusPx);
            } catch (Throwable ignored) {}
        }
    }

    public static void setBlurCornerRadii(Drawable d, float tl, float tr, float br, float bl) {
        if (d == null) return;
        ensureBlurReflection(d.getClass().getClassLoader());
        if (sSetCornerRadiusQuad != null) {
            try {
                sSetCornerRadiusQuad.invoke(d, tl, tr, br, bl);
                return;
            } catch (Throwable ignored) {}
        }
        setBlurCornerRadius(d, tl);
    }

    public static SurfaceControl getSurfaceControl(View view) {
        if (view == null) return null;
        ensureBlurReflection(null);
        if (sGetViewRootImpl == null || sGetSurfaceControl == null) return null;
        try {
            Object vri = sGetViewRootImpl.invoke(view);
            if (vri == null && view.getRootView() != null) {
                vri = sGetViewRootImpl.invoke(view.getRootView());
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
}
