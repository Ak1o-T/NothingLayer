package com.nothing.blurshortcuts;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.net.Uri;
import android.os.Bundle;

import java.util.Map;

/**
 * Read-only ContentProvider exposing NothingLayer preferences via Binder call()
 * as a reliable fallback when XSharedPreferences is unavailable or blocked at startup
 * (e.g. across Vector/LSPosed forks, Direct Boot, or module updates).
 */
public final class PrefsProvider extends ContentProvider {

    public static final String AUTHORITY = BlurPrefs.PACKAGE_NAME + ".prefs";
    public static final Uri CONTENT_URI = Uri.parse("content://" + AUTHORITY);
    public static final String METHOD_GET_PREFS = "get_prefs";

    @Override
    public boolean onCreate() {
        return true;
    }

    @Override
    public Bundle call(String method, String arg, Bundle extras) {
        if (!METHOD_GET_PREFS.equals(method)) return null;
        Context ctx = getContext();
        if (ctx == null) return null;
        try {
            SharedPreferences sp = BlurPrefs.openPrefs(ctx, null);
            Map<String, ?> all = sp.getAll();
            Bundle out = new Bundle();
            if (all != null) {
                for (Map.Entry<String, ?> e : all.entrySet()) {
                    String k = e.getKey();
                    Object v = e.getValue();
                    if (k == null || v == null || k.startsWith("_internal_")) continue;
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

    @Override
    public Cursor query(Uri uri, String[] projection, String selection, String[] selectionArgs, String sortOrder) {
        return null;
    }

    @Override
    public String getType(Uri uri) {
        return null;
    }

    @Override
    public Uri insert(Uri uri, ContentValues values) {
        return null;
    }

    @Override
    public int delete(Uri uri, String selection, String[] selectionArgs) {
        return 0;
    }

    @Override
    public int update(Uri uri, ContentValues values, String selection, String[] selectionArgs) {
        return 0;
    }
}
