package com.nothing.blurshortcuts;

import android.content.ComponentName;
import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.net.Uri;
import android.os.Binder;
import android.os.Bundle;
import android.os.Process;
import android.provider.Settings;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/**
 * Read-only ContentProvider exposing NothingLayer preferences via Binder call()
 * as a reliable fallback when XSharedPreferences is unavailable or blocked at startup
 * (e.g. across Vector/LSPosed forks, Direct Boot, or module updates).
 */
public final class PrefsProvider extends ContentProvider {

    public static final String AUTHORITY = BlurPrefs.PACKAGE_NAME + ".prefs";
    public static final Uri CONTENT_URI = Uri.parse("content://" + AUTHORITY);
    public static final String METHOD_GET_PREFS = "get_prefs";

    private static final Set<String> ALLOWED_PACKAGES = new HashSet<>(Arrays.asList(
            BlurPrefs.PACKAGE_NAME,
            "com.android.systemui",
            "com.nothing.launcher",
            "com.google.android.inputmethod.latin",
            "space.linuxct.nothing.icongen"
    ));

    private static boolean isCallerAllowed(Context ctx) {
        int callingUid = Binder.getCallingUid();
        if (callingUid == Process.myUid()
                || callingUid == Process.SYSTEM_UID
                || callingUid == 0) {
            return true;
        }
        try {
            String[] pkgs = ctx.getPackageManager().getPackagesForUid(callingUid);
            if (pkgs == null || pkgs.length == 0) return false;
            String defaultImePkg = null;
            try {
                String imeId = Settings.Secure.getString(
                        ctx.getContentResolver(), Settings.Secure.DEFAULT_INPUT_METHOD);
                if (imeId != null && !imeId.isEmpty()) {
                    ComponentName cn = ComponentName.unflattenFromString(imeId);
                    if (cn != null) defaultImePkg = cn.getPackageName();
                }
            } catch (Throwable ignored) {}
            for (String pkg : pkgs) {
                if (ALLOWED_PACKAGES.contains(pkg)) return true;
                if (defaultImePkg != null && defaultImePkg.equals(pkg)) return true;
            }
        } catch (Throwable ignored) {}
        return false;
    }

    @Override
    public boolean onCreate() {
        return true;
    }

    @Override
    public Bundle call(String method, String arg, Bundle extras) {
        if (!METHOD_GET_PREFS.equals(method)) return null;
        Context ctx = getContext();
        if (ctx == null) return null;
        if (!isCallerAllowed(ctx)) {
            throw new SecurityException("Unauthorized PrefsProvider caller uid=" + Binder.getCallingUid());
        }
        try {
            SharedPreferences sp = BlurPrefs.openPrefs(ctx, null);
            Map<String, ?> all = sp.getAll();
            Bundle out = new Bundle();
            if (all != null) {
                for (Map.Entry<String, ?> e : all.entrySet()) {
                    String k = e.getKey();
                    Object v = e.getValue();
                    if (k == null || v == null) continue;
                    if (k.startsWith("_internal_")
                            && !BlurPrefs.KEY_GLASS_BLUR_SCALE_V2.equals(k)
                            && !BlurPrefs.KEY_GLASS_BLUR_SCALE_V3.equals(k)) continue;
                    if (v instanceof Boolean) {
                        out.putBoolean(k, (Boolean) v);
                    } else if (v instanceof Integer) {
                        out.putInt(k, (Integer) v);
                    } else if (v instanceof Long) {
                        out.putLong(k, (Long) v);
                    } else if (v instanceof Float) {
                        out.putFloat(k, (Float) v);
                    } else if (v instanceof String) {
                        out.putString(k, (String) v);
                    }
                }
            }
            return out;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private void enforceCallerAllowed() {
        Context ctx = getContext();
        if (ctx == null || !isCallerAllowed(ctx)) {
            throw new SecurityException("Unauthorized PrefsProvider caller uid=" + Binder.getCallingUid());
        }
    }

    @Override
    public Cursor query(Uri uri, String[] projection, String selection, String[] selectionArgs, String sortOrder) {
        enforceCallerAllowed();
        return null;
    }

    @Override
    public String getType(Uri uri) {
        enforceCallerAllowed();
        return null;
    }

    @Override
    public Uri insert(Uri uri, ContentValues values) {
        enforceCallerAllowed();
        return null;
    }

    @Override
    public int delete(Uri uri, String selection, String[] selectionArgs) {
        enforceCallerAllowed();
        return 0;
    }

    @Override
    public int update(Uri uri, ContentValues values, String selection, String[] selectionArgs) {
        enforceCallerAllowed();
        return 0;
    }
}
