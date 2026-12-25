package com.nothing.blurshortcuts;

import android.animation.ValueAnimator;
import android.app.Application;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.res.Configuration;
import android.content.res.Resources;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.RenderEffect;
import android.graphics.RenderNode;
import android.graphics.RuntimeShader;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.LayerDrawable;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.View;
import android.view.ViewTreeObserver;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.widget.ImageView;

import java.lang.ref.WeakReference;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.Collections;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.ConcurrentHashMap;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

public class XposedInit implements IXposedHookLoadPackage {

    private static final String TAG = "NothingLayer";

    private static Class<?> drawableClass;
    private static Method setClipRadiusMethod;
    private static Method updateOffsetMethod;
    private static Method setAnimateEntranceMethod;
    private static Method completeTransitionNowMethod;
    private static Method onThemeChangedMethod;

    private static Class<?> providerClass;
    private static Object backdropProvider;

    // Cache drawables per shortcut slot
    private static Drawable leftDrawable;
    private static Drawable rightDrawable;
    private static volatile int lastUiMode = -1;

    // Status Bar & Shade State tracking
    static volatile Context sAppContext = null;
    private static volatile View sNsslView = null;
    private static volatile View sKeyguardRootView = null;
    private static volatile float sKeyguardAlpha = 1.0f;
    private static volatile View sRootWindowView = null;
    private static volatile Object sStatusBarStateController = null;
    private static volatile Object sAmbientState = null;
    private static volatile Object sStatusBarKeyguardViewManager = null;
    private static volatile Object sKeyguardStateController = null;
    private static volatile Object sPrimaryBouncerInteractor = null;
    private static volatile Object sSysUiState = null;
    private static volatile int sStatusBarState = 1; // 1 = KEYGUARD, 0 = SHADE, 2 = SHADE_LOCKED
    private static volatile boolean sStatusBarStateResolved = false;
    private static volatile int sHunStateGen = 1;
    private static volatile int sGroupStateGen = 1;
    private static volatile boolean sShadeExpandedCached = false;
    private static volatile boolean sShadeExpandedHookActive = false;
    private static volatile long sShadeExpandedCheckUptime = 0L;
    private static volatile float sLsToShadeProgress = 0.0f;
    private static volatile float sFractionToShade = 0.0f;
    private static volatile boolean sScreenAwake = true;
    private static volatile boolean sGoingToSleep = false;
    private static volatile boolean sBouncerShowing = false;
    private static volatile boolean sBouncerFullyShown = false;
    private static volatile boolean sKscBouncerPostPending = false;
    private static volatile boolean sKscClearPostPending = false;
    private static volatile boolean sInitialized = false;
    private static volatile boolean sInitializing = false;

    private static View getKeyguardRootView(View anyView) {
        if (sKeyguardRootView != null) return sKeyguardRootView;
        if (anyView != null) {
            try {
                View root = anyView.getRootView();
                if (root != null) {
                    int id = root.getResources().getIdentifier("keyguard_root_view", "id", "com.android.systemui");
                    if (id != 0) {
                        View krv = root.findViewById(id);
                        if (krv != null) {
                            sKeyguardRootView = krv;
                            return krv;
                        }
                    }
                }
            } catch (Throwable ignored) {}
        }
        return null;
    }

    private static void syncNotificationAlpha(float alpha) {
        if (sStatusBarState == 1 && sNsslView != null) {
            boolean wakeSleepAnim = LockscreenAnimHooks.isWakeSleepAnimActive();
            if (!wakeSleepAnim) {
                float current = sNsslView.getAlpha();
                if (Math.abs(current - alpha) > 0.005f) {
                    sNsslView.setAlpha(alpha);
                }
            }
            if (alpha < 0.03f) {
                if (!wakeSleepAnim && !sNotificationBlursCleared) {
                    sNotificationBlursCleared = true;
                    clearAllNotificationBlurs();
                }
            } else if (alpha > 0.05f && sScreenAwake && !sBouncerFullyShown) {
                if (sNotificationBlursCleared) {
                    sNotificationBlursCleared = false;
                    invalidateNotificationStack();
                }
            }
        }
    }

    // Global tracking of all notification background views for instant zero-latency blur sleep/wake
    private static final Set<View> sAllNotificationBackgrounds = Collections.synchronizedSet(Collections.newSetFromMap(new WeakHashMap<View, Boolean>()));
    private static volatile Handler sMainHandler = null;

    private static Handler getMainHandler() {
        if (sMainHandler == null) {
            synchronized (XposedInit.class) {
                if (sMainHandler == null) {
                    try {
                        sMainHandler = new Handler(Looper.getMainLooper());
                    } catch (Throwable ignored) {}
                }
            }
        }
        return sMainHandler;
    }

    // Fast reusable draw objects (UI Thread only)
    private static final RectF sDrawRectF = new RectF();
    private static final Path sClipPath = new Path();
    private static final float[] sCornerRadii = new float[8];
    private static final Matrix sShortcutMatrix = new Matrix();
    private static final float[] sShortcutMatrixValues = new float[9];
    private static Method sShortcutGetDrawContextMethod = null;
    private static Method sShortcutGetCanvasMethod = null;
    private static Method sShortcutGetSizeMethod = null;
    private static Field sNotifParentField = null;
    private static Field sContainingNotifField = null;
    private static Method sIsAlignedToRightMethod = null;
    private static volatile boolean sNotifParentLookedUp = false;
    private static volatile boolean sContainingNotifLookedUp = false;
    private static volatile boolean sAlignedRightLookedUp = false;

    // Pre-reflected fast fields & methods for 120 FPS notification rendering
    private static final Map<View, ViewTreeObserver.OnPreDrawListener> sHunPreDrawListeners =
            Collections.synchronizedMap(new WeakHashMap<View, ViewTreeObserver.OnPreDrawListener>());
    private static final Map<View, ViewTreeObserver.OnPreDrawListener> sLsPreDrawListeners =
            Collections.synchronizedMap(new WeakHashMap<View, ViewTreeObserver.OnPreDrawListener>());
    private static volatile boolean sNotificationBlursCleared = false;
    private static volatile boolean sAmbientStateLookupAttempted = false;

    private static Field sStateField = null;
    private static Field sLStoShadeProgressField = null;
    private static Field sFractionToShadeField = null;
    private static Field sBackgroundTopField = null;
    private static Field sActualWidthField = null;
    private static Field sActualHeightField = null;
    private static Field sClipTopAmountField = null;
    private static Field sClipBottomAmountField = null;
    private static Field sBackgroundBlurDrawableField = null;
    private static Field sBackgroundNormalField = null;
    private static Field sBackgroundDimmedField = null;
    private static Field sShowNoBackgroundField = null;
    private static Field sTintColorField = null;
    private static Field sNormalColorField = null;
    private static Field sOnKeyguardField = null;
    private static Field sBackgroundField = null;
    private static Field sCornerRadiiField = null;

    private static Method sIsShowNoBackgroundMethod = null;
    private static Method sGetActualHeightMethod = null;
    private static Method sCreateBackgroundBlurDrawableMethod = null;
    private static Method sSetBlurRadiusMethod = null;
    private static Method sSetCornerRadiusMethod = null;
    private static Method sSetCornerRadiusSingleMethod = null;
    private static Method sGetNormalColorMethod = null;
    private static Method sGetViewRootImplMethod = null;
    private static Method sGetFlagsMethod = null;
    private static Method sNsslIsExpandedMethod = null;

    private static Method sIsPinnedMethod = null;
    private static Method sIsPinnedAndExpandedMethod = null;
    private static Method sIsHeadsUpMethod = null;
    private static Method sIsHeadsUpStateMethod = null;
    private static Method sIsHeadsUpAnimatingAwayMethod = null;
    private static Method sIsOnKeyguardMethod = null;
    private static Method sIsColorizedMethod = null;
    private static Method sGetTopCornerRadiusMethod = null;
    private static Method sGetBottomCornerRadiusMethod = null;
    private static Method sSetColorMethod = null;
    private static Method sGetOutlineRectMethod = null;
    private static Method sGetOutlineAlphaMethod = null;
    private static Method sHasCustomOutlineMethod = null;
    private static Method sGetAppearAnimationFractionMethod = null;
    private static Method sIsDrawingAppearAnimationMethod = null;
    private static Field sOutlineRectField = null;
    private static Field sAppearAnimationRectField = null;
    private static Field sDrawingAppearAnimationField = null;
    private static Field sCustomOutlineField = null;
    private static Field sShelfIconsField = null;
    private static Field sShelfIconsActualWidthField = null;
    private static Method sShelfIconsGetActualWidthMethod = null;
    private static boolean sShelfIconsMethodLookedUp = false;
    private static final Rect sTmpClipRect = new Rect();
    private static volatile long sLastHunDiagUptime = 0L;
    private static Method sIsChildInGroupMethod = null;
    private static Method sIsGroupExpandedMethod = null;
    private static Field sShelfActualWidthField = null;

    private static Object sLucentColorUtilsInstance = null;
    private static Method sGetLucentColorMethod = null;

    // Fast dynamic frosted color cache (invalidated on theme changes)
    private static volatile int sCachedFrostedColorDark = 0;
    private static volatile int sCachedFrostedColorLight = 0;
    private static volatile int sLastColorCacheUiMode = -1;

    // Safe non-colliding custom View tag IDs (0x7e0b91xx avoids SystemUI's 0x7f0bxxxx R.id space)
    private static final int TAG_KEY_ROW = 0x7e0b9101;
    private static final int TAG_KEY_IS_SHELF = 0x7e0b9102;
    private static final int TAG_KEY_IS_COLORIZED = 0x7e0b9103;
    private static final int TAG_KEY_RIPPLE = 0x7e0b9104;
    private static final int TAG_KEY_BLUR_ACTIVE = 0x7e0b9105;
    private static final int TAG_KEY_LAST_BLUR_RADIUS = 0x7e0b9106;
    private static final int TAG_KEY_BLUR_DRAWABLE = 0x7e0b9107;
    private static final int TAG_KEY_FROSTED_DRAWABLE = 0x7e0b9108;
    private static final int TAG_KEY_LAST_UI_MODE = 0x7e0b9109;
    private static final int TAG_KEY_HUN_VELOCITY_Y = 0x7e0b910a;
    private static final int TAG_KEY_HUN_VELOCITY_X = 0x7e0b910b;
    private static final int TAG_KEY_ROW_BG = 0x7e0b910c;
    private static final int TAG_KEY_WAS_HUN = 0x7e0b910d;
    private static final int TAG_KEY_HUN_VELOCITY_TOP = 0x7e0b910e;
    private static final int TAG_KEY_HUN_VELOCITY_BOT = 0x7e0b910f;
    private static final int TAG_KEY_VOL_PREDRAW = 0x7e0b9110;
    private static final int TAG_KEY_LS_PREDRAW = 0x7e0b9111;
    private static final int TAG_KEY_HUN_PREDRAW = 0x7e0b9112;
    private static final int TAG_KEY_LAST_CORNER_RADII = 0x7e0b9113;
    private static final int TAG_KEY_HUN_BORDER_CACHE = 0x7e0b9114;
    private static final int TAG_KEY_VOL_CAPTIONS_HIDDEN = 0x7e0b9115;
    private static final int TAG_KEY_RECENTS_FROSTED = 0x7e0b9116;
    private static final int TAG_KEY_RECENTS_PREDRAW = 0x7e0b9117;
    private static final int TAG_KEY_VOL_DECOR_HOOKED = 0x7e0b9118;
    private static final int TAG_KEY_VOL_ATTACH_HOOKED = 0x7e0b9119;
    private static final int TAG_KEY_ORIG_BG_TINT = 0x7e0b911a;
    private static final int TAG_KEY_ORIG_ARROW_BG = 0x7e0b911b;
    private static final int TAG_KEY_SNAPSHOT_BLUR_NODE = 0x7e0b911c;
    private static final int TAG_KEY_BG_REGISTERED = 0x7e0b911d;
    private static final int TAG_KEY_VOL_STYLE_SIG = 0x7e0b911e;
    private static final int TAG_KEY_HUN_CACHE_STAMP = 0x7e0b911f;
    private static final int TAG_KEY_ROW_GROUP_CACHE = 0x7e0b9120;
    private static final int TAG_KEY_IS_NORMAL_BG = 0x7e0b9121;
    private static final int TAG_KEY_SHOW_NO_BG = 0x7e0b9122;
    private static final int TAG_KEY_SHELF_ALIGNED_RIGHT = 0x7e0b9123;
    private static final int TAG_KEY_SHELF_ICONS_WIDTH = 0x7e0b9124;
    private static final Object NO_RIPPLE_SENTINEL = new Object();
    private static volatile boolean sLauncherInitialized = false;
    private static volatile boolean sLauncherInitializing = false;
    private static final Map<ValueAnimator, boolean[]> sHookedRevealAnimators =
            Collections.synchronizedMap(new WeakHashMap<ValueAnimator, boolean[]>());

    private static final ConcurrentHashMap<Class<?>, Field> sVolDialogFieldCache = new ConcurrentHashMap<>();
    private static Method sTaskCornerRadiusGetMethod = null;
    private static boolean sTaskCornerRadiusResolved = false;

    // Fast ThreadLocal guard replacing expensive Thread.getStackTrace() in Compose BackgroundKt hook
    private static final ThreadLocal<Boolean> sInShortcutBg = new ThreadLocal<>();

    // Cached Field[] per SceneTransition class: [fromContent, toContent, fromOrToScene, overlay]
    private static final ConcurrentHashMap<Class<?>, Field[]> sTransitionFieldsCache = new ConcurrentHashMap<>();

    // Cached Volume Dialog dimens
    private static int sVolCornerRadiusPx = -1;
    private static int sVolBlurRadiusPx = -1;
    private static float sVolCachedDensity = -1f;

    // Per-view HUN border gradient cache (prevents allocation thrashing when multiple HUNs are visible)
    private static final class HunBorderCache {
        LinearGradient grad;
        int l, t, r, b;
        boolean dark;
    }

    // Cached Volume Dialog resource IDs for zero-overhead styling
    private static int sIdExpandContainer = -1;
    private static int sIdVolumeBg = -1;
    private static int sIdRingerBg = -1;
    private static int sIdCaptions = -1;
    private static int sIdA11y = -1;
    private static int sIdAssistant = -1;
    private static int sIdBackgroundDimmed = -1;
    private static int sIdChildrenContainer = -1;
    private static final int[] sScreenLocation = new int[2];

    // Cached Compose native canvas reflection
    private static Method sComposeGetInternalCanvasMethod = null;
    private static Field sComposeInternalCanvasField = null;
    private static volatile boolean sComposeCanvasLookupDone = false;

    private static final Paint glassTintPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private static final Paint glassBorderPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private static final Paint solidBgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private static final Paint sHunGlassPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private static final Paint sHunBorderPaint = new Paint(Paint.ANTI_ALIAS_FLAG);

    // AGSL RuntimeShader for authentic Nothing OS frosted glass micro-grain & specular sheen
    private static final String HUN_FROSTED_AGSL =
            "uniform float2 uOrigin;\n" +
            "uniform float2 uSize;\n" +
            "uniform float uAlpha;\n" +
            "uniform float uIsDark;\n" +
            "half4 main(float2 fragCoord) {\n" +
            "    float2 uv = clamp((fragCoord - uOrigin) / max(uSize, float2(1.0)), 0.0, 1.0);\n" +
            "    float sheen = smoothstep(0.30, 0.0, uv.y) * mix(0.085, 0.055, uIsDark);\n" +
            "    float n = fract(sin(dot(floor(fragCoord), float2(12.9898, 78.233))) * 43758.5453);\n" +
            "    float grain = n - 0.5;\n" +
            "    float whiteA = (sheen + max(0.0, grain) * mix(0.048, 0.036, uIsDark)) * uAlpha;\n" +
            "    float darkA = max(0.0, -grain) * mix(0.018, 0.030, uIsDark) * uAlpha;\n" +
            "    float outA = clamp(whiteA + darkA, 0.0, 1.0);\n" +
            "    return half4(half3(clamp(whiteA, 0.0, 1.0)), half(outA));\n" +
            "}\n";
    private static Object sHunFrostedShader = null;
    private static boolean sHunShaderInitFailed = false;
    private static LinearGradient sCachedHunBorderGrad = null;
    private static int sCachedBorderL = -1, sCachedBorderT = -1, sCachedBorderR = -1, sCachedBorderB = -1;
    private static boolean sCachedBorderDark = false;

    static {
        glassTintPaint.setStyle(Paint.Style.FILL);
        glassBorderPaint.setStyle(Paint.Style.STROKE);
        glassBorderPaint.setStrokeWidth(2.0f); // 2px crisp specular border
        solidBgPaint.setStyle(Paint.Style.FILL);
        sHunGlassPaint.setStyle(Paint.Style.FILL);
        sHunBorderPaint.setStyle(Paint.Style.STROKE);
    }

    // Live user-configurable toggles (loaded from XSharedPreferences + updated live via BroadcastReceiver)
    private static volatile boolean sPrefLockscreenShortcuts = true;
    private static volatile boolean sPrefLockscreenNotifications = true;
    private static volatile boolean sPrefHunBlur = true;
    private static volatile boolean sPrefVolumeBlur = true;
    private static volatile boolean sPrefToastBlur = true;
    private static volatile boolean sPrefOverlayBlur = true;
    private static volatile boolean sPrefPowerMenuBlur = true;
    private static volatile boolean sPrefRecentsPill = true;
    private static volatile boolean sPrefRecentsMenu = true;
    private static volatile boolean sPrefRecentsClearAll = true;
    private static volatile boolean sPrefRecentsNoMenuDim = true;
    private static volatile boolean sPrefAppDrawerBlur = true;
    private static volatile boolean sPrefIconsWorkspaceBlur = true;
    private static volatile boolean sPrefIconsFolderBlur = true;
    private static volatile boolean sPrefIconsDragBlur = true;
    private static volatile boolean sPrefIconsAllAppsMono = true;
    private static volatile boolean sPrefIconGenEnabled = true;
    private static volatile String sPrefIconGenStyle = BlurPrefs.ICON_STYLE_MONOCHROME;
    private static volatile int sPrefIconGenScale = BlurPrefs.DEFAULT_ICON_GEN_SCALE;
    private static volatile int sPrefIconGenContrast = BlurPrefs.DEFAULT_ICON_GEN_CONTRAST;
    private static volatile String sPrefIconGenOverrides = "";
    private static volatile boolean sPrefAppTransitionBlur = true;
    private static volatile boolean sPrefHunFly = true;
    private static volatile boolean sPrefVolumeMotion = true;
    private static volatile boolean sPrefGlassCornerRadius = true;
    private static volatile boolean sPrefNotifPopupExpo = true;
    private static volatile boolean sPrefShadeQsExpo = true;
    private static volatile boolean sPrefDrawerBack = true;
    private static volatile boolean sPrefThumbReach = true;
    private static volatile boolean sPrefLauncherGestureLean = true;
    private static volatile boolean sPrefLauncherAnimExpo = true;
    private static volatile boolean sPrefNavHandleWidth = true;
    private static volatile boolean sPrefNavHandleFollow = true;
    private static volatile boolean sPrefBackGestureAosp = true;
    private static volatile boolean sPrefImeHideButton = true;
    private static volatile boolean sPrefHapticNoThrottle = true;
    private static volatile boolean sPrefLsShortcutSpacing = true;
    private static volatile boolean sPrefLsHideNavHandle = true;
    private static volatile boolean sPrefLsUnlockSoundOnce = true;
    private static volatile boolean sPrefLsKeepWallpaper = true;
    private static volatile boolean sPrefLsMediaSpacing = true;
    private static volatile boolean sPrefLsWidgetAodCrossfade = true;
    private static volatile boolean sPrefLsUnlockZoom = true;
    private static volatile boolean sPrefLsWakeAnim = true;
    private static volatile boolean sPrefBouncerMsgSize = true;
    private static volatile boolean sPrefBouncerPinPad = true;
    private static volatile boolean sPrefBouncerPinDots = true;
    private static volatile boolean sPrefBouncerEmergency = true;
    private static volatile boolean sPrefBouncerSwipe = true;
    private static volatile boolean sPrefAodWakeLean = true;
    private static volatile boolean sPrefsReceiverRegistered = false;
    private static final Set<View> sRecentsStyledViews =
            Collections.synchronizedSet(Collections.newSetFromMap(new WeakHashMap<View, Boolean>()));
    private static final Set<View> sVolumeStyledViews =
            Collections.synchronizedSet(Collections.newSetFromMap(new WeakHashMap<View, Boolean>()));

    private static final String LOCAL_PREFS_CACHE = "nothing_layer_prefs_cache";

    private static boolean getBool(Map<String, ?> map, String key, boolean def) {
        Object v = (map != null) ? map.get(key) : null;
        return (v instanceof Boolean) ? (Boolean) v : def;
    }

    private static int getInt(Map<String, ?> map, String key, int def) {
        Object v = (map != null) ? map.get(key) : null;
        return (v instanceof Number) ? ((Number) v).intValue() : def;
    }

    private static String getStr(Map<String, ?> map, String key, String def) {
        Object v = (map != null) ? map.get(key) : null;
        return (v instanceof String) ? (String) v : def;
    }

    private static boolean applyPrefsMap(Map<String, ?> map) {
        if (map == null || map.isEmpty()) return false;
        sPrefLockscreenShortcuts = getBool(map, BlurPrefs.KEY_LOCKSCREEN_SHORTCUTS, true);
        sPrefLockscreenNotifications = getBool(map, BlurPrefs.KEY_LOCKSCREEN_NOTIFICATIONS, true);
        sPrefHunBlur = getBool(map, BlurPrefs.KEY_HUN_BLUR, true);
        sPrefVolumeBlur = getBool(map, BlurPrefs.KEY_VOLUME_BLUR, true);
        sPrefToastBlur = getBool(map, BlurPrefs.KEY_TOAST_BLUR, true);
        sPrefOverlayBlur = getBool(map, BlurPrefs.KEY_OVERLAY_BLUR, true);
        sPrefPowerMenuBlur = getBool(map, BlurPrefs.KEY_POWER_MENU_BLUR, true);
        sPrefRecentsPill = getBool(map, BlurPrefs.KEY_RECENTS_PILL, true);
        sPrefRecentsMenu = getBool(map, BlurPrefs.KEY_RECENTS_MENU, true);
        sPrefRecentsClearAll = getBool(map, BlurPrefs.KEY_RECENTS_CLEAR_ALL, true);
        sPrefRecentsNoMenuDim = getBool(map, BlurPrefs.KEY_RECENTS_NO_MENU_DIM, true);
        sPrefAppDrawerBlur = getBool(map, BlurPrefs.KEY_APP_DRAWER_BLUR, true);
        sPrefIconsWorkspaceBlur = getBool(map, BlurPrefs.KEY_ICONS_WORKSPACE_BLUR, true);
        sPrefIconsFolderBlur = getBool(map, BlurPrefs.KEY_ICONS_FOLDER_BLUR, true);
        sPrefIconsDragBlur = getBool(map, BlurPrefs.KEY_ICONS_DRAG_BLUR, true);
        sPrefIconsAllAppsMono = getBool(map, BlurPrefs.KEY_ICONS_ALL_APPS_MONO, true);
        sPrefIconGenEnabled = getBool(map, BlurPrefs.KEY_ICON_GEN_ENABLED, true);
        sPrefIconGenStyle = getStr(map, BlurPrefs.KEY_ICON_GEN_STYLE, BlurPrefs.ICON_STYLE_MONOCHROME);
        sPrefIconGenScale = getInt(map, BlurPrefs.KEY_ICON_GEN_SCALE, BlurPrefs.DEFAULT_ICON_GEN_SCALE);
        sPrefIconGenContrast = getInt(map, BlurPrefs.KEY_ICON_GEN_CONTRAST, BlurPrefs.DEFAULT_ICON_GEN_CONTRAST);
        sPrefIconGenOverrides = getStr(map, BlurPrefs.KEY_ICON_GEN_OVERRIDES, "");
        sPrefAppTransitionBlur = getBool(map, BlurPrefs.KEY_APP_TRANSITION_BLUR, true);
        sPrefHunFly = getBool(map, BlurPrefs.KEY_HUN_FLY, true);
        sPrefVolumeMotion = getBool(map, BlurPrefs.KEY_VOLUME_MOTION, true);
        sPrefGlassCornerRadius = getBool(map, BlurPrefs.KEY_GLASS_CORNER_RADIUS, true);
        sPrefNotifPopupExpo = getBool(map, BlurPrefs.KEY_NOTIF_POPUP_EXPO, true);
        sPrefShadeQsExpo = getBool(map, BlurPrefs.KEY_SHADE_QS_EXPO, true);
        sPrefDrawerBack = getBool(map, BlurPrefs.KEY_DRAWER_BACK, true);
        sPrefThumbReach = getBool(map, BlurPrefs.KEY_THUMB_REACH, true);
        sPrefLauncherGestureLean = getBool(map, BlurPrefs.KEY_LAUNCHER_GESTURE_LEAN, true);
        sPrefLauncherAnimExpo = getBool(map, BlurPrefs.KEY_LAUNCHER_ANIM_EXPO, true);
        sPrefNavHandleWidth = getBool(map, BlurPrefs.KEY_NAV_HANDLE_WIDTH, true);
        sPrefNavHandleFollow = getBool(map, BlurPrefs.KEY_NAV_HANDLE_FOLLOW, true);
        sPrefBackGestureAosp = getBool(map, BlurPrefs.KEY_BACK_GESTURE_AOSP, true);
        sPrefImeHideButton = getBool(map, BlurPrefs.KEY_IME_HIDE_BUTTON, true);
        sPrefLsShortcutSpacing = getBool(map, BlurPrefs.KEY_LS_SHORTCUT_SPACING, true);
        sPrefLsHideNavHandle = getBool(map, BlurPrefs.KEY_LS_HIDE_NAV_HANDLE, true);
        sPrefLsUnlockSoundOnce = getBool(map, BlurPrefs.KEY_LS_UNLOCK_SOUND_ONCE, true);
        sPrefLsKeepWallpaper = getBool(map, BlurPrefs.KEY_LS_KEEP_WALLPAPER, true);
        sPrefLsMediaSpacing = getBool(map, BlurPrefs.KEY_LS_MEDIA_SPACING, true);
        sPrefLsWidgetAodCrossfade = getBool(map, BlurPrefs.KEY_LS_WIDGET_AOD_CROSSFADE, true);
        sPrefLsUnlockZoom = getBool(map, BlurPrefs.KEY_LS_UNLOCK_ZOOM, true);
        sPrefLsWakeAnim = getBool(map, BlurPrefs.KEY_LS_WAKE_ANIM, true);
        sPrefBouncerMsgSize = getBool(map, BlurPrefs.KEY_BOUNCER_MSG_SIZE, true);
        sPrefBouncerPinPad = getBool(map, BlurPrefs.KEY_BOUNCER_PIN_PAD, true);
        sPrefBouncerPinDots = getBool(map, BlurPrefs.KEY_BOUNCER_PIN_DOTS, true);
        sPrefBouncerEmergency = getBool(map, BlurPrefs.KEY_BOUNCER_EMERGENCY, true);
        sPrefBouncerSwipe = getBool(map, BlurPrefs.KEY_BOUNCER_SWIPE, true);
        sPrefAodWakeLean = getBool(map, BlurPrefs.KEY_AOD_WAKE_LEAN, true);
        sPrefHapticNoThrottle = getBool(map, BlurPrefs.KEY_HAPTIC_NO_THROTTLE, true);

        MotionHooks.updatePrefs(sPrefAppTransitionBlur, sPrefHunFly, sPrefVolumeMotion, sPrefGlassCornerRadius,
                sPrefNotifPopupExpo, sPrefShadeQsExpo, sPrefHapticNoThrottle);
        LauncherUxHooks.updatePrefs(sPrefDrawerBack, sPrefThumbReach);
        LauncherPerfAndAnimHooks.updatePrefs(sPrefLauncherGestureLean, sPrefLauncherAnimExpo);
        NavigationHooks.updatePrefs(sPrefNavHandleWidth, sPrefNavHandleFollow, sPrefBackGestureAosp, sPrefImeHideButton);
        LockscreenHooks.updatePrefs(sPrefLsShortcutSpacing, sPrefLsHideNavHandle, sPrefLsUnlockSoundOnce,
                sPrefLsKeepWallpaper, sPrefLsMediaSpacing);
        LockscreenAnimHooks.updatePrefs(sPrefLsWidgetAodCrossfade, sPrefLsUnlockZoom, sPrefLsWakeAnim);
        BouncerHooks.updatePrefs(sPrefBouncerMsgSize, sPrefBouncerPinPad, sPrefBouncerPinDots,
                sPrefBouncerEmergency, sPrefBouncerSwipe, sPrefAodWakeLean);
        SystemGlassHooks.updatePrefs(sPrefToastBlur, sPrefOverlayBlur, sPrefPowerMenuBlur);
        AppDrawerGlassHooks.updatePrefs(sPrefAppDrawerBlur);
        try {
            IconsBlurHook.updatePrefs(
                    sPrefIconsWorkspaceBlur, sPrefIconsFolderBlur, sPrefIconsDragBlur, sPrefIconsAllAppsMono,
                    sPrefIconGenEnabled, sPrefIconGenStyle, sPrefIconGenScale, sPrefIconGenContrast, sPrefIconGenOverrides
            );
        } catch (Throwable ignored) {}

        // In-memory V2+V3 fallback remap if XSharedPreferences was read before SettingsActivity/PrefsProvider migrated
        boolean hasV2 = getBool(map, BlurPrefs.KEY_GLASS_BLUR_SCALE_V2, false);
        boolean hasV3 = getBool(map, BlurPrefs.KEY_GLASS_BLUR_SCALE_V3, false);
        boolean needsV2ToV3 = !hasV2 && !hasV3;
        boolean needsV3Only = hasV2 && !hasV3;

        String gTint = getStr(map, BlurPrefs.KEY_GLASS_TINT_MODE, BlurPrefs.GLASS_TINT_NOTHING);
        int gHunB = getInt(map, BlurPrefs.KEY_GLASS_HUN_BLUR, BlurPrefs.DEFAULT_GLASS_HUN_BLUR);
        int gHunO = getInt(map, BlurPrefs.KEY_GLASS_HUN_OPACITY, BlurPrefs.DEFAULT_GLASS_OPACITY);
        int gVolB = getInt(map, BlurPrefs.KEY_GLASS_VOL_BLUR, BlurPrefs.DEFAULT_GLASS_VOL_BLUR);
        int gVolO = getInt(map, BlurPrefs.KEY_GLASS_VOL_OPACITY, BlurPrefs.DEFAULT_GLASS_OPACITY);
        int gRecB = getInt(map, BlurPrefs.KEY_GLASS_RECENTS_BLUR, BlurPrefs.DEFAULT_GLASS_RECENTS_BLUR);
        int gRecO = getInt(map, BlurPrefs.KEY_GLASS_RECENTS_OPACITY, BlurPrefs.DEFAULT_GLASS_OPACITY);
        int gWidB = getInt(map, BlurPrefs.KEY_GLASS_WIDGET_BLUR, BlurPrefs.DEFAULT_GLASS_WIDGET_BLUR);
        int gWidO = getInt(map, BlurPrefs.KEY_GLASS_WIDGET_OPACITY, BlurPrefs.DEFAULT_GLASS_OPACITY);
        int gToastB = getInt(map, BlurPrefs.KEY_GLASS_TOAST_BLUR, BlurPrefs.DEFAULT_GLASS_TOAST_BLUR);
        int gToastO = getInt(map, BlurPrefs.KEY_GLASS_TOAST_OPACITY, BlurPrefs.DEFAULT_GLASS_OPACITY);
        int gPowerB = getInt(map, BlurPrefs.KEY_GLASS_POWER_BLUR, BlurPrefs.DEFAULT_GLASS_POWER_BLUR);
        int gPowerO = getInt(map, BlurPrefs.KEY_GLASS_POWER_OPACITY, BlurPrefs.DEFAULT_GLASS_OPACITY);
        int gOverB = getInt(map, BlurPrefs.KEY_GLASS_OVERLAY_BLUR, BlurPrefs.DEFAULT_GLASS_OVERLAY_BLUR);
        int gOverO = getInt(map, BlurPrefs.KEY_GLASS_OVERLAY_OPACITY, BlurPrefs.DEFAULT_GLASS_OPACITY);
        int gDrawerB = getInt(map, BlurPrefs.KEY_GLASS_DRAWER_BLUR, BlurPrefs.DEFAULT_GLASS_DRAWER_BLUR);
        int gDrawerO = getInt(map, BlurPrefs.KEY_GLASS_DRAWER_OPACITY, BlurPrefs.DEFAULT_GLASS_OPACITY);
        if (needsV2ToV3) {
            if (map.containsKey(BlurPrefs.KEY_GLASS_HUN_BLUR) && gHunB >= 0 && gHunB <= 64) {
                gHunB = BlurPrefs.migrateLinearBlurPctToGamma(Math.max(0, Math.min(100, Math.round(gHunB * 100f / 64f))));
            }
            if (map.containsKey(BlurPrefs.KEY_GLASS_VOL_BLUR) && gVolB >= 0 && gVolB <= 64) {
                gVolB = BlurPrefs.migrateLinearBlurPctToGamma(Math.max(0, Math.min(100, Math.round(gVolB * 100f / 64f))));
            }
            if (map.containsKey(BlurPrefs.KEY_GLASS_RECENTS_BLUR) && gRecB >= 0 && gRecB <= 64) {
                gRecB = BlurPrefs.migrateLinearBlurPctToGamma(Math.max(0, Math.min(100, Math.round(gRecB * 100f / 64f))));
            }
            if (map.containsKey(BlurPrefs.KEY_GLASS_WIDGET_BLUR) && gWidB >= 0 && gWidB <= 35) {
                gWidB = BlurPrefs.migrateLinearBlurPctToGamma(Math.max(0, Math.min(100, Math.round(gWidB * 100f / 35f))));
            }
            if (map.containsKey(BlurPrefs.KEY_GLASS_TOAST_BLUR) && gToastB >= 0 && gToastB <= 64) {
                gToastB = BlurPrefs.migrateLinearBlurPctToGamma(Math.max(0, Math.min(100, Math.round(gToastB * 100f / 64f))));
            }
            if (map.containsKey(BlurPrefs.KEY_GLASS_POWER_BLUR) && gPowerB >= 0 && gPowerB <= 64) {
                gPowerB = BlurPrefs.migrateLinearBlurPctToGamma(Math.max(0, Math.min(100, Math.round(gPowerB * 100f / 64f))));
            }
            if (map.containsKey(BlurPrefs.KEY_GLASS_OVERLAY_BLUR) && gOverB >= 0 && gOverB <= 64) {
                gOverB = BlurPrefs.migrateLinearBlurPctToGamma(Math.max(0, Math.min(100, Math.round(gOverB * 100f / 64f))));
            }
            if (map.containsKey(BlurPrefs.KEY_GLASS_DRAWER_BLUR) && gDrawerB >= 0 && gDrawerB <= 64) {
                gDrawerB = BlurPrefs.migrateLinearBlurPctToGamma(Math.max(0, Math.min(100, Math.round(gDrawerB * 100f / 64f))));
            }
            if (map.containsKey(BlurPrefs.KEY_GLASS_HUN_OPACITY)) gHunO = BlurPrefs.migrateLinearOpacityPctToGamma(gHunO);
            if (map.containsKey(BlurPrefs.KEY_GLASS_VOL_OPACITY)) gVolO = BlurPrefs.migrateLinearOpacityPctToGamma(gVolO);
            if (map.containsKey(BlurPrefs.KEY_GLASS_RECENTS_OPACITY)) gRecO = BlurPrefs.migrateLinearOpacityPctToGamma(gRecO);
            if (map.containsKey(BlurPrefs.KEY_GLASS_WIDGET_OPACITY)) gWidO = BlurPrefs.migrateLinearOpacityPctToGamma(gWidO);
            if (map.containsKey(BlurPrefs.KEY_GLASS_TOAST_OPACITY)) gToastO = BlurPrefs.migrateLinearOpacityPctToGamma(gToastO);
            if (map.containsKey(BlurPrefs.KEY_GLASS_POWER_OPACITY)) gPowerO = BlurPrefs.migrateLinearOpacityPctToGamma(gPowerO);
            if (map.containsKey(BlurPrefs.KEY_GLASS_OVERLAY_OPACITY)) gOverO = BlurPrefs.migrateLinearOpacityPctToGamma(gOverO);
            if (map.containsKey(BlurPrefs.KEY_GLASS_DRAWER_OPACITY)) gDrawerO = BlurPrefs.migrateLinearOpacityPctToGamma(gDrawerO);
        } else if (needsV3Only) {
            if (map.containsKey(BlurPrefs.KEY_GLASS_HUN_BLUR)) gHunB = BlurPrefs.migrateLinearBlurPctToGamma(gHunB);
            if (map.containsKey(BlurPrefs.KEY_GLASS_HUN_OPACITY)) gHunO = BlurPrefs.migrateLinearOpacityPctToGamma(gHunO);
            if (map.containsKey(BlurPrefs.KEY_GLASS_VOL_BLUR)) gVolB = BlurPrefs.migrateLinearBlurPctToGamma(gVolB);
            if (map.containsKey(BlurPrefs.KEY_GLASS_VOL_OPACITY)) gVolO = BlurPrefs.migrateLinearOpacityPctToGamma(gVolO);
            if (map.containsKey(BlurPrefs.KEY_GLASS_RECENTS_BLUR)) gRecB = BlurPrefs.migrateLinearBlurPctToGamma(gRecB);
            if (map.containsKey(BlurPrefs.KEY_GLASS_RECENTS_OPACITY)) gRecO = BlurPrefs.migrateLinearOpacityPctToGamma(gRecO);
            if (map.containsKey(BlurPrefs.KEY_GLASS_WIDGET_BLUR)) gWidB = BlurPrefs.migrateLinearBlurPctToGamma(gWidB);
            if (map.containsKey(BlurPrefs.KEY_GLASS_WIDGET_OPACITY)) gWidO = BlurPrefs.migrateLinearOpacityPctToGamma(gWidO);
            if (map.containsKey(BlurPrefs.KEY_GLASS_TOAST_BLUR)) gToastB = BlurPrefs.migrateLinearBlurPctToGamma(gToastB);
            if (map.containsKey(BlurPrefs.KEY_GLASS_TOAST_OPACITY)) gToastO = BlurPrefs.migrateLinearOpacityPctToGamma(gToastO);
            if (map.containsKey(BlurPrefs.KEY_GLASS_POWER_BLUR)) gPowerB = BlurPrefs.migrateLinearBlurPctToGamma(gPowerB);
            if (map.containsKey(BlurPrefs.KEY_GLASS_POWER_OPACITY)) gPowerO = BlurPrefs.migrateLinearOpacityPctToGamma(gPowerO);
            if (map.containsKey(BlurPrefs.KEY_GLASS_OVERLAY_BLUR)) gOverB = BlurPrefs.migrateLinearBlurPctToGamma(gOverB);
            if (map.containsKey(BlurPrefs.KEY_GLASS_OVERLAY_OPACITY)) gOverO = BlurPrefs.migrateLinearOpacityPctToGamma(gOverO);
            if (map.containsKey(BlurPrefs.KEY_GLASS_DRAWER_BLUR)) gDrawerB = BlurPrefs.migrateLinearBlurPctToGamma(gDrawerB);
            if (map.containsKey(BlurPrefs.KEY_GLASS_DRAWER_OPACITY)) gDrawerO = BlurPrefs.migrateLinearOpacityPctToGamma(gDrawerO);
        }
        boolean widgetBlurChanged = GlassStyleConfig.updateLive(gTint, gHunB, gHunO, gVolB, gVolO, gRecB, gRecO, gWidB, gWidO);
        GlassStyleConfig.updateSystemGlass(gToastB, gToastO, gPowerB, gPowerO, gOverB, gOverO);
        boolean gHunBorder = getBool(map, BlurPrefs.KEY_GLASS_HUN_BORDER, BlurPrefs.DEFAULT_GLASS_BORDER);
        boolean gVolBorder = getBool(map, BlurPrefs.KEY_GLASS_VOL_BORDER, BlurPrefs.DEFAULT_GLASS_BORDER);
        boolean gRecBorder = getBool(map, BlurPrefs.KEY_GLASS_RECENTS_BORDER, BlurPrefs.DEFAULT_GLASS_BORDER);
        boolean gWidBorder = getBool(map, BlurPrefs.KEY_GLASS_WIDGET_BORDER, BlurPrefs.DEFAULT_GLASS_BORDER);
        boolean gToastBorder = getBool(map, BlurPrefs.KEY_GLASS_TOAST_BORDER, BlurPrefs.DEFAULT_GLASS_BORDER);
        boolean gPowerBorder = getBool(map, BlurPrefs.KEY_GLASS_POWER_BORDER, BlurPrefs.DEFAULT_GLASS_BORDER);
        boolean gOverBorder = getBool(map, BlurPrefs.KEY_GLASS_OVERLAY_BORDER, BlurPrefs.DEFAULT_GLASS_BORDER);
        GlassStyleConfig.updateBorders(gHunBorder, gVolBorder, gRecBorder, gWidBorder, gToastBorder, gPowerBorder, gOverBorder);
        boolean gDrawerBorder = getBool(map, BlurPrefs.KEY_GLASS_DRAWER_BORDER, BlurPrefs.DEFAULT_GLASS_BORDER);
        GlassStyleConfig.updateDrawerGlass(gDrawerB, gDrawerO, gDrawerBorder);
        return widgetBlurChanged;
    }

    private static volatile Map<String, Object> sLastSavedPrefsCache = null;

    private static Map<String, Object> normalizePrefsMap(Map<String, ?> map) {
        Map<String, Object> out = new java.util.HashMap<>(map.size());
        for (Map.Entry<String, ?> e : map.entrySet()) {
            String k = e.getKey();
            Object v = e.getValue();
            if (k == null || v == null || k.startsWith("_internal_")) continue;
            out.put(k, v);
        }
        return out;
    }

    private static void saveLocalPrefsCache(Context ctx, Map<String, Object> normalized) {
        if (ctx == null || normalized == null || normalized.isEmpty()) return;
        Map<String, Object> prev = sLastSavedPrefsCache;
        if (prev != null && prev.equals(normalized)) return;
        try {
            android.content.SharedPreferences sp = ctx.createDeviceProtectedStorageContext()
                    .getSharedPreferences(LOCAL_PREFS_CACHE, Context.MODE_PRIVATE);
            android.content.SharedPreferences.Editor ed = sp.edit().clear();
            for (Map.Entry<String, Object> e : normalized.entrySet()) {
                String k = e.getKey();
                Object v = e.getValue();
                if (v instanceof Boolean) ed.putBoolean(k, (Boolean) v);
                else if (v instanceof Integer) ed.putInt(k, (Integer) v);
                else if (v instanceof Long) ed.putLong(k, (Long) v);
                else if (v instanceof Float) ed.putFloat(k, (Float) v);
                else if (v instanceof String) ed.putString(k, (String) v);
            }
            ed.apply();
            sLastSavedPrefsCache = normalized;
        } catch (Throwable ignored) {}
    }

    private static Map<String, ?> readLocalPrefsCache(Context ctx) {
        if (ctx == null) return null;
        try {
            android.content.SharedPreferences sp = ctx.createDeviceProtectedStorageContext()
                    .getSharedPreferences(LOCAL_PREFS_CACHE, Context.MODE_PRIVATE);
            Map<String, ?> all = sp.getAll();
            return (all != null && !all.isEmpty()) ? all : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static Map<String, ?> readPrefsFromProvider(Context ctx) {
        if (ctx == null) return null;
        try {
            android.os.Bundle b = ctx.getContentResolver().call(
                    PrefsProvider.CONTENT_URI, PrefsProvider.METHOD_GET_PREFS, null, null);
            if (b == null || b.isEmpty()) return null;
            Map<String, Object> out = new java.util.HashMap<>(b.size());
            for (String k : b.keySet()) {
                Object v = b.get(k);
                if (k != null && v != null) out.put(k, v);
            }
            return out.isEmpty() ? null : out;
        } catch (Throwable t) {
            Log.w(TAG, "PrefsProvider call failed: " + t.getMessage());
            return null;
        }
    }

    private static volatile boolean sXspUnavailable = false;
    private static volatile Object sCachedXsp = null;
    private static Method sXspReloadMethod = null;
    private static Method sXspGetAllMethod = null;
    private static volatile Map<String, Object> sLastAppliedPrefsSnapshot = null;

    @SuppressWarnings("unchecked")
    private static Map<String, ?> readPrefsFromXSharedPreferences() {
        if (sXspUnavailable) return null;
        try {
            Object xsp = sCachedXsp;
            if (xsp == null) {
                Class<?> xspCls = Class.forName("de.robv.android.xposed.XSharedPreferences");
                xsp = xspCls.getConstructor(String.class, String.class)
                        .newInstance(BlurPrefs.PACKAGE_NAME, BlurPrefs.PREFS_NAME);
                try { XposedHelpers.callMethod(xsp, "makeWorldReadable"); } catch (Throwable ignored) {}
                sXspReloadMethod = HookUtils.findMethodSafe(xspCls, "reload");
                sXspGetAllMethod = HookUtils.findMethodSafe(xspCls, "getAll");
                sCachedXsp = xsp;
            }
            if (sXspReloadMethod != null) {
                try { sXspReloadMethod.invoke(xsp); } catch (Throwable ignored) {}
            }
            Object allObj = (sXspGetAllMethod != null) ? sXspGetAllMethod.invoke(xsp) : XposedHelpers.callMethod(xsp, "getAll");
            if (allObj instanceof Map) {
                Map<String, ?> map = (Map<String, ?>) allObj;
                if (!map.isEmpty()) {
                    return map;
                }
            }
        } catch (ClassNotFoundException cnfe) {
            sXspUnavailable = true;
            Log.i(TAG, "XSharedPreferences class absent on this framework; using PrefsProvider + local cache");
        } catch (Throwable t) {
            Log.w(TAG, "XSharedPreferences read failed: " + t.getClass().getSimpleName() + ": " + t.getMessage());
        }
        return null;
    }

    private static boolean loadPrefsFromXSharedPreferences() {
        return loadPrefsSmart(sAppContext);
    }

    private static boolean loadPrefsSmart(Context ctx) {
        // 1. Primary: XSharedPreferences
        Map<String, ?> map = readPrefsFromXSharedPreferences();
        if (map != null && !map.isEmpty()) {
            Map<String, Object> norm = normalizePrefsMap(map);
            saveLocalPrefsCache(ctx, norm);
            if (sLastAppliedPrefsSnapshot != null && sLastAppliedPrefsSnapshot.equals(norm)) {
                return false;
            }
            sLastAppliedPrefsSnapshot = norm;
            return applyPrefsMap(norm);
        }
        // 2. Fallback: Read-only PrefsProvider in com.nothing.blurshortcuts
        if (ctx != null) {
            map = readPrefsFromProvider(ctx);
            if (map != null && !map.isEmpty()) {
                Map<String, Object> norm = normalizePrefsMap(map);
                saveLocalPrefsCache(ctx, norm);
                if (sLastAppliedPrefsSnapshot != null && sLastAppliedPrefsSnapshot.equals(norm)) {
                    return false;
                }
                sLastAppliedPrefsSnapshot = norm;
                return applyPrefsMap(norm);
            }
            // 3. Direct Boot / offline fallback: device-protected local cache
            map = readLocalPrefsCache(ctx);
            if (map != null && !map.isEmpty()) {
                Map<String, Object> norm = normalizePrefsMap(map);
                if (sLastAppliedPrefsSnapshot != null && sLastAppliedPrefsSnapshot.equals(norm)) {
                    return false;
                }
                sLastAppliedPrefsSnapshot = norm;
                return applyPrefsMap(norm);
            }
        }
        return false;
    }

    private static void triggerVisualPrefsRefresh(boolean widgetBlurChanged) {
        try { refreshWidgetFrostedBackdrops(widgetBlurChanged); } catch (Throwable ignored) {}
        try { invalidateNotificationStack(); } catch (Throwable ignored) {}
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
                                boolean isDark = (vctx.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)
                                        == Configuration.UI_MODE_NIGHT_YES;
                                boolean adaptiveActive = SurfaceLumaSampler.hasValidSample(v);
                                if (!adaptiveActive && !SurfaceLumaSampler.hasState(v)) {
                                    adaptiveActive = mainVolHasSample;
                                }
                                int tintColor = GlassStyleConfig.applyLightReadabilityBoost(
                                        GlassStyleConfig.adjustTintColor(
                                                vctx, getFrostedBackdropColor(vctx, isDark), isDark, GlassStyleConfig.sVolOpacity),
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
        try {
            synchronized (sRecentsStyledViews) {
                for (View v : sRecentsStyledViews) {
                    if (v != null && v.isAttachedToWindow()) {
                        v.invalidate();
                    }
                }
            }
        } catch (Throwable ignored) {}
        try { AppDrawerGlassHooks.onVisualPrefsChanged(); } catch (Throwable ignored) {}
    }

    private static void ensurePrefsReceiverRegistered(Context ctx) {
        if (sPrefsReceiverRegistered || ctx == null) return;
        Context appCtx = ctx.getApplicationContext();
        if (appCtx == null) appCtx = ctx;
        synchronized (XposedInit.class) {
            if (sPrefsReceiverRegistered) return;
            try {
                BroadcastReceiver prefsRx = new BroadcastReceiver() {
                    @Override
                    public void onReceive(Context context, Intent intent) {
                        if (intent == null) return;
                        if (!BlurPrefs.ACTION_PREFS_CHANGED.equals(intent.getAction())) return;
                        // Reload directly from XSharedPreferences / PrefsProvider (never trust broadcast extras)
                        boolean widgetBlurChanged = loadPrefsSmart(context);
                        triggerVisualPrefsRefresh(widgetBlurChanged);
                    }
                };
                IntentFilter prefsFilter = new IntentFilter(BlurPrefs.ACTION_PREFS_CHANGED);
                if (Build.VERSION.SDK_INT >= 33) {
                    appCtx.registerReceiver(prefsRx, prefsFilter,
                            BlurPrefs.PERMISSION_SYNC_PREFS, null, Context.RECEIVER_EXPORTED);
                } else {
                    appCtx.registerReceiver(prefsRx, prefsFilter,
                            BlurPrefs.PERMISSION_SYNC_PREFS, null);
                }

                BroadcastReceiver unlockRx = new BroadcastReceiver() {
                    @Override
                    public void onReceive(Context context, Intent intent) {
                        if (intent == null) return;
                        if (!Intent.ACTION_USER_UNLOCKED.equals(intent.getAction())) return;
                        boolean widgetBlurChanged = loadPrefsSmart(context);
                        triggerVisualPrefsRefresh(widgetBlurChanged);
                    }
                };
                IntentFilter unlockFilter = new IntentFilter(Intent.ACTION_USER_UNLOCKED);
                if (Build.VERSION.SDK_INT >= 33) {
                    appCtx.registerReceiver(unlockRx, unlockFilter, Context.RECEIVER_NOT_EXPORTED);
                } else {
                    appCtx.registerReceiver(unlockRx, unlockFilter);
                }
                sPrefsReceiverRegistered = true;
            } catch (Throwable t) {
                Log.e(TAG, "Failed registering prefs receiver: " + t.getMessage());
            }
        }
    }

    @Override
    public void handleLoadPackage(XC_LoadPackage.LoadPackageParam lpparam) throws Throwable {
        if ("android".equals(lpparam.packageName)) {
            loadPrefsFromXSharedPreferences();
            MotionHooks.initGlassCornerRadius(lpparam.classLoader);
            MotionHooks.initHapticNoThrottle(lpparam.classLoader);
            LockscreenHooks.initSystemServer(lpparam.classLoader);
            try {
                Class<?> amsCls = XposedHelpers.findClass(
                        "com.android.server.am.ActivityManagerService", lpparam.classLoader);
                XposedBridge.hookAllMethods(amsCls, "systemReady", new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        try {
                            Object ctxObj = XposedHelpers.getObjectField(param.thisObject, "mContext");
                            if (ctxObj instanceof Context) {
                                sAppContext = (Context) ctxObj;
                                loadPrefsSmart((Context) ctxObj);
                                ensurePrefsReceiverRegistered((Context) ctxObj);
                            }
                        } catch (Throwable ignored) {}
                    }
                });
            } catch (Throwable t) {
                Log.w(TAG, "system_server prefs receiver hook skipped: " + t.getMessage());
            }
            return;
        }

        if ("space.linuxct.nothing.icongen".equals(lpparam.packageName)) {
            loadPrefsFromXSharedPreferences();
            try {
                XposedBridge.hookAllMethods(Application.class, "onCreate", new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        Application app = (Application) param.thisObject;
                        if (app != null && "space.linuxct.nothing.icongen".equals(app.getPackageName())) {
                            sAppContext = app;
                            loadPrefsSmart(app);
                            ensurePrefsReceiverRegistered(app);
                        }
                    }
                });
            } catch (Throwable ignored) {}
            IconsBlurHook.hookIconGen(lpparam);
            return;
        }

        if ("com.nothing.launcher".equals(lpparam.packageName)) {
            loadPrefsFromXSharedPreferences();
            Log.i(TAG, "NothingLayer handleLoadPackage in com.nothing.launcher");
            try {
                XposedBridge.hookAllMethods(Application.class, "onCreate", new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) throws Throwable {
                        Application app = (Application) param.thisObject;
                        if (app != null && "com.nothing.launcher".equals(app.getPackageName())) {
                            sAppContext = app;
                            loadPrefsFromXSharedPreferences();
                            ensurePrefsReceiverRegistered(app);
                            initLauncher(app.getClassLoader());
                            IconsBlurHook.initLauncher(app.getClassLoader());
                            MotionHooks.initLauncherTransitionBlur(app.getClassLoader());
                            AppDrawerGlassHooks.initLauncher(app.getClassLoader());
                            MotionHooks.initGlassCornerRadius(app.getClassLoader());
                            LockscreenHooks.initLauncher(app.getClassLoader());
                            LauncherUxHooks.initLauncher(app.getClassLoader());
                            LauncherPerfAndAnimHooks.initLauncher(app, app.getClassLoader());
                            NavigationHooks.initLauncher(app.getClassLoader());
                        }
                    }
                });
            } catch (Throwable ignored) {}
            initLauncher(lpparam.classLoader);
            IconsBlurHook.initLauncher(lpparam.classLoader);
            MotionHooks.initLauncherTransitionBlur(lpparam.classLoader);
            AppDrawerGlassHooks.initLauncher(lpparam.classLoader);
            MotionHooks.initGlassCornerRadius(lpparam.classLoader);
            LockscreenHooks.initLauncher(lpparam.classLoader);
            LauncherUxHooks.initLauncher(lpparam.classLoader);
            LauncherPerfAndAnimHooks.initLauncher(sAppContext, lpparam.classLoader);
            NavigationHooks.initLauncher(lpparam.classLoader);
            return;
        }

        if (!lpparam.packageName.equals("com.android.systemui")) {
            // Any keyboard / IME app added to LSPosed scope gets the hide-keyboard button hook
            final String imePkg = lpparam.packageName;
            loadPrefsFromXSharedPreferences();
            try {
                XposedBridge.hookAllMethods(Application.class, "onCreate", new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        Application app = (Application) param.thisObject;
                        if (app != null && imePkg.equals(app.getPackageName())) {
                            loadPrefsFromXSharedPreferences();
                            ensurePrefsReceiverRegistered(app);
                        }
                    }
                });
            } catch (Throwable ignored) {}
            NavigationHooks.initIme(lpparam.classLoader);
            return;
        }

        loadPrefsFromXSharedPreferences();
        Log.i(TAG, "NothingLayer handleLoadPackage in com.android.systemui");

        try {
            XposedBridge.hookAllMethods(Application.class, "onCreate", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) throws Throwable {
                    Application app = (Application) param.thisObject;
                    if (app != null && "com.android.systemui".equals(app.getPackageName())) {
                        sAppContext = app;
                        loadPrefsFromXSharedPreferences();
                        ensurePrefsReceiverRegistered(app);
                        Log.i(TAG, "Application.onCreate called! Initializing with app ClassLoader.");
                        initSystemUI(app.getClassLoader());
                    }
                }
            });
        } catch (Throwable t) {
            Log.e(TAG, "Failed to hook Application.onCreate: " + t.getMessage());
        }

        initSystemUI(lpparam.classLoader);
    }

    private static synchronized void initSystemUI(ClassLoader cl) {
        if (cl == null || sInitialized || sInitializing) return;
        try {
            cl.loadClass("com.android.systemui.statusbar.notification.row.NotificationBackgroundView");
        } catch (Throwable ignored) {
            return;
        }
        sInitializing = true;
        try {
        MotionHooks.initVolumeMotion(cl);
        MotionHooks.initHunFly(cl);
        MotionHooks.initGlassCornerRadius(cl);
        MotionHooks.initNotificationPopUpExpo(cl);
        MotionHooks.initShadeQsExpo(cl);
        LockscreenHooks.initSystemUI(cl, sAppContext);
        LockscreenAnimHooks.initSystemUI(cl);
        BouncerHooks.initSystemUI(cl);
        NavigationHooks.initSystemUI(cl);
        SystemGlassHooks.initSystemUI(cl);
        hookFrostedWidgets(cl);

        // 1. Enable SystemUI Lockscreen Blur Feature Flags
        try {
            Class<?> flagsClass = cl.loadClass("com.android.systemui.Flags");

            XposedBridge.hookAllMethods(flagsClass, "enableLockscreenBlur", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) throws Throwable {
                    if (sPrefLockscreenShortcuts) {
                        param.setResult(true);
                    }
                }
            });

            Log.i(TAG, "Successfully enabled Flags.enableLockscreenBlur!");
        } catch (Throwable t) {
            Log.w(TAG, "Flags hook check: " + t.getMessage());
        }

        // 2. Discover FrostedBackdropDrawable and FrostedBackdropProvider
        try {
            providerClass = cl.loadClass("com.nothing.cardhost.frosted.FrostedBackdropProvider");
            XposedBridge.hookAllConstructors(providerClass, new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) throws Throwable {
                    backdropProvider = param.thisObject;
                    Log.i(TAG, "Captured FrostedBackdropProvider via constructor: " + backdropProvider);
                    scheduleInitialBackdropWarmup();
                }
            });
            try {
                Object companion = XposedHelpers.getStaticObjectField(providerClass, "Companion");
                backdropProvider = XposedHelpers.callMethod(companion, "getInstance");
                if (backdropProvider != null) {
                    scheduleInitialBackdropWarmup();
                }
            } catch (Throwable ignored) {}
            Log.i(TAG, "FrostedBackdropProvider instance: " + backdropProvider);

            // Auto-refresh Lockscreen notifications & shortcuts whenever FrostedBackdropProvider
            // finishes loading/blurring the wallpaper or updates its backdrop source (fixes stale
            // first-frame blur right after a SystemUI restart without requiring touch/scroll).
            XC_MethodHook backdropReadyHook = new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    scheduleLockscreenBackdropSync();
                }
            };
            for (Method m : providerClass.getDeclaredMethods()) {
                String mn = m.getName().toLowerCase();
                if (mn.contains("notify") || mn.contains("wallpaper") || mn.contains("backdrop") || mn.contains("offset")) {
                    if (mn.startsWith("get") || mn.startsWith("is")) continue;
                    try {
                        XposedBridge.hookMethod(m, backdropReadyHook);
                    } catch (Throwable ignored) {}
                }
            }

            drawableClass = cl.loadClass("com.nothing.commBase.frosted.stdview.FrostedBackdropDrawable");
            for (Method m : drawableClass.getDeclaredMethods()) {
                String name = m.getName();
                if (name.equals("setClipRadius")) setClipRadiusMethod = m;
                else if (name.equals("updateOffset")) updateOffsetMethod = m;
                else if (name.equals("setAnimateEntrance")) setAnimateEntranceMethod = m;
                else if (name.equals("completeTransitionNow")) completeTransitionNowMethod = m;
                else if (name.equals("onThemeChanged")) onThemeChangedMethod = m;
            }
            if (setClipRadiusMethod != null) setClipRadiusMethod.setAccessible(true);
            if (updateOffsetMethod != null) updateOffsetMethod.setAccessible(true);
            if (setAnimateEntranceMethod != null) setAnimateEntranceMethod.setAccessible(true);
            if (completeTransitionNowMethod != null) completeTransitionNowMethod.setAccessible(true);
            if (onThemeChangedMethod != null) onThemeChangedMethod.setAccessible(true);
            Log.i(TAG, "FrostedBackdropDrawable methods reflected successfully!");
        } catch (Throwable t) {
            Log.w(TAG, "Frosted classes check: " + t.getMessage());
        }

        try {
            Class<?> lucentCls = cl.loadClass("com.nothing.commBase.lucent.LucentColorUtils");
            sLucentColorUtilsInstance = XposedHelpers.getStaticObjectField(lucentCls, "INSTANCE");
            sGetLucentColorMethod = lucentCls.getMethod("getLucentColor", Context.class, String.class);
            sGetLucentColorMethod.setAccessible(true);
            Log.i(TAG, "LucentColorUtils reflected successfully!");
        } catch (Throwable t) {
            Log.w(TAG, "LucentColorUtils check: " + t.getMessage());
        }

        // 3. Hook Jetpack Compose Lockscreen Shortcuts: ShortcutElementProvider
        try {
            Class<?> shortcutProviderClass = cl.loadClass("com.android.systemui.keyguard.ui.composable.elements.ShortcutElementProvider");
            ClassLoader composeCl = shortcutProviderClass.getClassLoader();

            // Strip solid background plate from BackgroundKt ONLY when called inside ShortcutElementProvider.shortcutBackground
            // (zero-overhead ThreadLocal guard instead of expensive Thread.getStackTrace() on every Compose view!)
            try {
                Class<?> bgKtClass = composeCl.loadClass("androidx.compose.foundation.BackgroundKt");
                XC_MethodHook stripBgHook = new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) throws Throwable {
                        if (sPrefLockscreenShortcuts && Boolean.TRUE.equals(sInShortcutBg.get())) {
                            param.setResult(param.args[0]);
                        }
                    }
                };

                for (Method m : bgKtClass.getDeclaredMethods()) {
                    if (m.getName().startsWith("background")) {
                        try {
                            XposedBridge.hookMethod(m, stripBgHook);
                        } catch (Throwable t) {
                            Log.e(TAG, "Failed hooking BackgroundKt." + m.getName() + ": " + t);
                        }
                    }
                }
            } catch (Throwable t) {
                Log.e(TAG, "BackgroundKt hook error: " + t);
            }

            // Hook shortcutBackground directly as primary guard & second line of defense
            for (Method m : shortcutProviderClass.getDeclaredMethods()) {
                if (m.getName().equals("shortcutBackground")) {
                    try {
                        m.setAccessible(true);
                        XposedBridge.hookMethod(m, new XC_MethodHook() {
                            @Override
                            protected void beforeHookedMethod(MethodHookParam param) throws Throwable {
                                if (sPrefLockscreenShortcuts) {
                                    sInShortcutBg.set(Boolean.TRUE);
                                }
                            }
                            @Override
                            protected void afterHookedMethod(MethodHookParam param) throws Throwable {
                                sInShortcutBg.remove();
                                if (sPrefLockscreenShortcuts) {
                                    param.setResult(param.args[0]);
                                }
                            }
                        });
                    } catch (Throwable t) {
                        Log.e(TAG, "Failed hooking shortcutBackground: " + t);
                    }
                }
            }

            // Force ONLY boolean isBlurCurrentlySupported state lambdas to return true
            for (Method m : shortcutProviderClass.getDeclaredMethods()) {
                if (m.getName().contains("lambda") && m.getReturnType() == boolean.class &&
                    (m.getName().contains("shortcutBackground") || m.getName().contains("drawBlurBehind"))) {
                    try {
                        XposedBridge.hookMethod(m, new XC_MethodHook() {
                            @Override
                            protected void beforeHookedMethod(MethodHookParam param) throws Throwable {
                                if (sPrefLockscreenShortcuts) {
                                    param.setResult(true);
                                }
                            }
                        });
                        Log.e(TAG, "Hooked blur state boolean lambda: " + m.getName());
                    } catch (Throwable t) {
                        Log.e(TAG, "Failed hooking lambda " + m.getName() + ": " + t.getMessage());
                    }
                }
            }

            // Hook drawBlurBehind$lambda$49$lambda$48 (Compose background draw callback)
            for (Method m : shortcutProviderClass.getDeclaredMethods()) {
                if (m.getName().contains("lambda$49$lambda$48")) {
                    try {
                        XposedBridge.hookMethod(m, new XC_MethodHook() {
                            @Override
                            protected void beforeHookedMethod(MethodHookParam param) throws Throwable {
                                if (!sPrefLockscreenShortcuts) return;
                                try {
                                    Object drawScope = param.args[5];
                                    Object viewModel = param.args[3];
                                    
                                    // Extract native Canvas from Compose DrawScope (cached reflection for 120 FPS)
                                    if (sShortcutGetDrawContextMethod == null) {
                                        sShortcutGetDrawContextMethod = HookUtils.findMethodSafe(drawScope.getClass(), "getDrawContext");
                                    }
                                    Object drawContext = (sShortcutGetDrawContextMethod != null)
                                            ? sShortcutGetDrawContextMethod.invoke(drawScope)
                                            : XposedHelpers.callMethod(drawScope, "getDrawContext");
                                    if (drawContext == null) {
                                        param.setResult(null);
                                        return;
                                    }
                                    if (sShortcutGetCanvasMethod == null) {
                                        sShortcutGetCanvasMethod = HookUtils.findMethodSafe(drawContext.getClass(), "getCanvas");
                                    }
                                    Object composeCanvas = (sShortcutGetCanvasMethod != null)
                                            ? sShortcutGetCanvasMethod.invoke(drawContext)
                                            : XposedHelpers.callMethod(drawContext, "getCanvas");
                                    Canvas nativeCanvas = getNativeCanvas(composeCanvas);

                                    if (nativeCanvas == null) {
                                        param.setResult(null);
                                        return;
                                    }

                                    // Context & UI Theme Mode (Light vs Dark) detection
                                    Context ctx = sAppContext;
                                    if (ctx == null) {
                                        try {
                                            ctx = (Context) XposedHelpers.callStaticMethod(
                                                XposedHelpers.findClass("android.app.ActivityThread", null),
                                                "currentApplication"
                                            );
                                            if (ctx != null) sAppContext = ctx;
                                        } catch (Throwable ignored) {}
                                    }

                                    int currentUiMode = Configuration.UI_MODE_NIGHT_NO;
                                    if (ctx != null) {
                                        currentUiMode = ctx.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK;
                                    }
                                    boolean isDark = (currentUiMode == Configuration.UI_MODE_NIGHT_YES);

                                    // Respond to theme change in real-time
                                    if (lastUiMode != -1 && lastUiMode != currentUiMode) {
                                        Log.i(TAG, "Theme mode changed to " + (isDark ? "DARK" : "LIGHT") + "! Updating drawables.");
                                        if (onThemeChangedMethod != null) {
                                            try {
                                                if (leftDrawable != null) onThemeChangedMethod.invoke(leftDrawable);
                                                if (rightDrawable != null) onThemeChangedMethod.invoke(rightDrawable);
                                            } catch (Throwable ignored) {}
                                        }
                                        leftDrawable = null;
                                        rightDrawable = null;
                                    }
                                    lastUiMode = currentUiMode;

                                    if (sShortcutGetSizeMethod == null) {
                                        sShortcutGetSizeMethod = HookUtils.findPrefixedMethod(drawScope.getClass(), "getSize-", "getSize-NH-jbRc");
                                    }
                                    long sizeBits = (sShortcutGetSizeMethod != null)
                                            ? (Long) sShortcutGetSizeMethod.invoke(drawScope)
                                            : (Long) XposedHelpers.callMethod(drawScope, "getSize-NH-jbRc");
                                    float width = Float.intBitsToFloat((int) (sizeBits >> 32));
                                    float height = Float.intBitsToFloat((int) (sizeBits & 0xFFFFFFFFL));
                                    float radius = Math.min(width, height) / 2.0f;
                                    float cx = width / 2.0f;
                                    float cy = height / 2.0f;

                                    nativeCanvas.getMatrix(sShortcutMatrix);
                                    sShortcutMatrix.getValues(sShortcutMatrixValues);
                                    float screenX = sShortcutMatrixValues[Matrix.MTRANS_X];
                                    float screenY = sShortcutMatrixValues[Matrix.MTRANS_Y];

                                    Rect clip = nativeCanvas.getClipBounds();
                                    if (screenX == 0f && clip != null && clip.left > 0) {
                                        screenX = clip.left;
                                        screenY = clip.top;
                                    }

                                    boolean isLeftSlot = true;
                                    String vmStr = String.valueOf(viewModel);
                                    if (screenX > 500f || vmStr.contains("bottom_end") || vmStr.contains("end") || vmStr.contains("camera") || vmStr.contains("qr")) {
                                        isLeftSlot = false;
                                    }

                                    if (screenX <= 0f) {
                                        screenX = isLeftSlot ? 100f : 980f;
                                        screenY = 2550f;
                                    }

                                    // Refresh provider if needed
                                    if (backdropProvider == null && providerClass != null) {
                                        try {
                                            Object companion = XposedHelpers.getStaticObjectField(providerClass, "Companion");
                                            backdropProvider = XposedHelpers.callMethod(companion, "getInstance");
                                        } catch (Throwable ignored) {}
                                    }

                                    // Get or create FrostedBackdropDrawable per slot
                                    Drawable frosted = isLeftSlot ? leftDrawable : rightDrawable;
                                    if (frosted == null && backdropProvider != null && drawableClass != null && ctx != null) {
                                        try {
                                            frosted = (Drawable) XposedHelpers.newInstance(drawableClass, ctx, backdropProvider);
                                            if (frosted != null) {
                                                frosted.setCallback(null);
                                                if (setAnimateEntranceMethod != null) {
                                                    setAnimateEntranceMethod.invoke(frosted, false);
                                                }
                                                if (completeTransitionNowMethod != null) {
                                                    completeTransitionNowMethod.invoke(frosted);
                                                }
                                                if (onThemeChangedMethod != null) {
                                                    onThemeChangedMethod.invoke(frosted);
                                                }
                                                if (isLeftSlot) {
                                                    leftDrawable = frosted;
                                                } else {
                                                    rightDrawable = frosted;
                                                }
                                                Log.d(TAG, "Created FrostedBackdropDrawable for slot: " + (isLeftSlot ? "LEFT" : "RIGHT") + " (isDark=" + isDark + ")");
                                            }
                                        } catch (Throwable t) {
                                            Log.e(TAG, "Failed creating FrostedBackdropDrawable: " + t);
                                        }
                                    }

                                    // 1. Render authentic blurred wallpaper backdrop (exact same drawable used by lockscreen widgets)
                                    if (frosted != null) {
                                        if (setClipRadiusMethod != null) {
                                            setClipRadiusMethod.invoke(frosted, radius);
                                        }
                                        if (updateOffsetMethod != null) {
                                            updateOffsetMethod.invoke(frosted, screenX, screenY);
                                        }
                                        frosted.setBounds(0, 0, (int) width, (int) height);
                                        frosted.draw(nativeCanvas);
                                    } else {
                                        // Fallback if FrostedBackdropDrawable is not available
                                        int widgetColor = GlassStyleConfig.adjustTintColor(
                                                ctx, getFrostedBackdropColor(ctx, isDark), isDark, GlassStyleConfig.sWidgetOpacity);
                                        glassTintPaint.setColor(widgetColor);
                                        nativeCanvas.drawCircle(cx, cy, radius, glassTintPaint);
                                        if (GlassStyleConfig.sWidgetBorder) {
                                            drawFrostedSpecularBorder(nativeCanvas, null,
                                                    0, 0, (int) width, (int) height, radius, 255, ctx);
                                        }
                                    }

                                } catch (Throwable t) {
                                    Log.e(TAG, "Error in drawBlurBehind lambda: " + t, t);
                                } finally {
                                    // CANCEL original method so BackgroundBlurDrawable does not draw opaque plate
                                    param.setResult(null);
                                }
                            }
                        });
                        Log.e(TAG, "Successfully hooked drawBehind draw lambda: " + m.getName());
                    } catch (Throwable t) {
                        Log.e(TAG, "Failed hooking drawBehind draw lambda: " + t);
                    }
                }
            }

            Log.e(TAG, "Successfully hooked Compose ShortcutElementProvider!");
        } catch (Throwable t) {
            Log.e(TAG, "ShortcutElementProvider hook check: " + t.getMessage());
        }

        // 4. Hook Volume Dialog (Android 17 / Nothing OS 5.0 volume architecture)
        try {
            ensureBlurReflection(cl);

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

        // Hook NTVolumeDialogSlidersViewBinder (Nothing OS custom slider view binder — bind/init only)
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
            Log.e(TAG, "VolumeDialogViewBinder hooked for frosted glass styling!");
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
            Log.e(TAG, "VolumeDialogRingerViewBinder hooked for frosted glass styling!");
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
            Log.e(TAG, "VolumeDialogCaptionsButtonViewBinder hooked to hide Live Captions button!");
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
            Log.i(TAG, "CaptionsToggleImageButton hooked to hide captions button!");
        } catch (Throwable t) {
            Log.e(TAG, "CaptionsToggleImageButton hook check: " + t.getMessage());
        }

        // 5. Hook Notifications for Lockscreen & Heads-Up Frosted Blur Style
        try {
            // Instant zero-latency sleep/wake response
            try {
                Class<?> kvmCls = cl.loadClass("com.android.systemui.keyguard.KeyguardViewMediator");
                XC_MethodHook sleepKvmHook = new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) throws Throwable {
                        handleGoingToSleep();
                    }
                };
                XC_MethodHook wakeKvmHook = new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) throws Throwable {
                        handleWakingUp();
                    }
                };
                try { XposedBridge.hookAllMethods(kvmCls, "onFinishedGoingToSleep", sleepKvmHook); } catch (Throwable ignored) {}
                try { XposedBridge.hookAllMethods(kvmCls, "onStartedWakingUp", wakeKvmHook); } catch (Throwable ignored) {}
                try { XposedBridge.hookAllMethods(kvmCls, "handleNotifyWakingUp", wakeKvmHook); } catch (Throwable ignored) {}
                try { XposedBridge.hookAllMethods(kvmCls, "onScreenTurningOn", wakeKvmHook); } catch (Throwable ignored) {}
                try { XposedBridge.hookAllMethods(kvmCls, "onScreenTurnedOn", wakeKvmHook); } catch (Throwable ignored) {}
                try { XposedBridge.hookAllMethods(kvmCls, "onScreenTurnedOff", sleepKvmHook); } catch (Throwable ignored) {}
                XC_MethodHook bouncerDoneHook = new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) throws Throwable {
                        onBouncerShowingChanged(false);
                    }
                };
                try { XposedBridge.hookAllMethods(kvmCls, "sendUserPresent", bouncerDoneHook); } catch (Throwable ignored) {}
                try { XposedBridge.hookAllMethods(kvmCls, "keyguardDone", bouncerDoneHook); } catch (Throwable ignored) {}
                try { XposedBridge.hookAllMethods(kvmCls, "handleKeyguardDone", bouncerDoneHook); } catch (Throwable ignored) {}
                Log.i(TAG, "KeyguardViewMediator hooked for instant sleep/wake response!");
            } catch (Throwable t) {
                Log.e(TAG, "KeyguardViewMediator hook check: " + t.getMessage());
            }

            try {
                Class<?> kumCls = cl.loadClass("com.android.keyguard.KeyguardUpdateMonitor");
                XC_MethodHook sleepKumHook = new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) throws Throwable {
                        handleGoingToSleep();
                    }
                };
                XC_MethodHook wakeKumHook = new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) throws Throwable {
                        handleWakingUp();
                    }
                };
                try { XposedBridge.hookAllMethods(kumCls, "dispatchFinishedGoingToSleep", sleepKumHook); } catch (Throwable ignored) {}
                try { XposedBridge.hookAllMethods(kumCls, "dispatchStartedWakingUp", wakeKumHook); } catch (Throwable ignored) {}
                try { XposedBridge.hookAllMethods(kumCls, "dispatchScreenTurningOn", wakeKumHook); } catch (Throwable ignored) {}
                try { XposedBridge.hookAllMethods(kumCls, "dispatchScreenTurnedOn", wakeKumHook); } catch (Throwable ignored) {}
                try { XposedBridge.hookAllMethods(kumCls, "dispatchScreenTurnedOff", sleepKumHook); } catch (Throwable ignored) {}
            } catch (Throwable ignored) {}

            try {
                Class<?> slCls = cl.loadClass("com.android.systemui.keyguard.ScreenLifecycle");
                XC_MethodHook sleepSlHook = new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) throws Throwable {
                        handleGoingToSleep();
                    }
                };
                XC_MethodHook wakeSlHook = new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) throws Throwable {
                        handleWakingUp();
                    }
                };
                try { XposedBridge.hookAllMethods(slCls, "dispatchScreenTurnedOff", sleepSlHook); } catch (Throwable ignored) {}
                try { XposedBridge.hookAllMethods(slCls, "dispatchScreenTurningOn", wakeSlHook); } catch (Throwable ignored) {}
                try { XposedBridge.hookAllMethods(slCls, "dispatchScreenTurnedOn", wakeSlHook); } catch (Throwable ignored) {}
            } catch (Throwable ignored) {}

            try {
                Class<?> wlCls = cl.loadClass("com.android.systemui.keyguard.WakefulnessLifecycle");
                XC_MethodHook sleepWlHook = new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) throws Throwable {
                        handleGoingToSleep();
                    }
                };
                XC_MethodHook wakeWlHook = new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) throws Throwable {
                        handleWakingUp();
                    }
                };
                try { XposedBridge.hookAllMethods(wlCls, "dispatchStartedGoingToSleep", new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        sGoingToSleep = true;
                    }
                }); } catch (Throwable ignored) {}
                try { XposedBridge.hookAllMethods(wlCls, "dispatchFinishedGoingToSleep", sleepWlHook); } catch (Throwable ignored) {}
                try { XposedBridge.hookAllMethods(wlCls, "dispatchStartedWakingUp", wakeWlHook); } catch (Throwable ignored) {}
                try { XposedBridge.hookAllMethods(wlCls, "dispatchFinishedWakingUp", wakeWlHook); } catch (Throwable ignored) {}
            } catch (Throwable ignored) {}

            // Track Bouncer (PIN/password screen) state to instantly remove blur when bouncer is active
            String[] sysUiStateClassNames = {
                "com.android.systemui.model.SysUiStateImpl",
                "com.android.systemui.model.SysUiState"
            };
            for (String clsName : sysUiStateClassNames) {
                try {
                    Class<?> targetCls = cl.loadClass(clsName);
                    try {
                        sGetFlagsMethod = targetCls.getMethod("getFlags");
                        sGetFlagsMethod.setAccessible(true);
                    } catch (Throwable ignored) {}
                    XposedBridge.hookAllConstructors(targetCls, new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) throws Throwable {
                            sSysUiState = param.thisObject;
                            Log.d(TAG, "SysUiState constructor captured: " + param.thisObject.getClass().getName());
                        }
                    });
                    XposedBridge.hookAllMethods(targetCls, "setFlag", new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) throws Throwable {
                            sSysUiState = param.thisObject;
                            if (param.args.length >= 2 && param.args[0] instanceof Long && param.args[1] instanceof Boolean) {
                                long flag = (Long) param.args[0];
                                boolean enabled = (Boolean) param.args[1];
                                if ((flag & 8L) != 0) {
                                    onBouncerShowingChanged(enabled, "SysUiState.setFlag");
                                }
                            }
                        }
                    });
                    XposedBridge.hookAllMethods(targetCls, "commitUpdate", new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) throws Throwable {
                            sSysUiState = param.thisObject;
                            try {
                                long flags = (sGetFlagsMethod != null) ? (Long) sGetFlagsMethod.invoke(param.thisObject) : (Long) XposedHelpers.callMethod(param.thisObject, "getFlags");
                                boolean bouncer = (flags & 8L) != 0;
                                if (bouncer != sBouncerShowing) {
                                    Log.d(TAG, "SysUiState.commitUpdate bouncer=" + bouncer);
                                    onBouncerShowingChanged(bouncer, "SysUiState.commitUpdate");
                                }
                            } catch (Throwable ignored) {}
                        }
                    });
                } catch (Throwable ignored) {}
            }

            try {
                Class<?> scrimCls = cl.loadClass("com.android.systemui.statusbar.phone.ScrimController");
                XposedBridge.hookAllMethods(scrimCls, "transitionTo", new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) throws Throwable {
                        if (param.args.length > 0 && param.args[0] != null) {
                            String stateName = param.args[0].toString();
                            if (stateName.contains("BOUNCER")) {
                                Log.d(TAG, "ScrimController transitionTo BOUNCER: " + stateName);
                                onBouncerShowingChanged(true);
                            } else if (stateName.equals("KEYGUARD")) {
                                Log.d(TAG, "ScrimController transitionTo KEYGUARD");
                                onBouncerShowingChanged(false);
                            }
                        }
                    }
                });
            } catch (Throwable ignored) {}

            try {
                Class<?> skvmCls = cl.loadClass("com.android.systemui.statusbar.phone.StatusBarKeyguardViewManager");
                XposedBridge.hookAllConstructors(skvmCls, new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) throws Throwable {
                        sStatusBarKeyguardViewManager = param.thisObject;
                    }
                });
                XC_MethodHook bouncerShowHook = new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) throws Throwable {
                        onBouncerShowingChanged(true);
                    }
                };
                XC_MethodHook bouncerHideHook = new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) throws Throwable {
                        onBouncerShowingChanged(false);
                    }
                };
                try { XposedBridge.hookAllMethods(skvmCls, "showPrimaryBouncer", bouncerShowHook); } catch (Throwable ignored) {}
                try { XposedBridge.hookAllMethods(skvmCls, "showBouncer", bouncerShowHook); } catch (Throwable ignored) {}
                try {
                    XposedBridge.hookAllMethods(skvmCls, "showBouncerOrKeyguard", new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) throws Throwable {
                            try {
                                boolean b = (Boolean) XposedHelpers.callMethod(param.thisObject, "isBouncerShowing");
                                onBouncerShowingChanged(b);
                            } catch (Throwable ignored) {}
                        }
                    });
                } catch (Throwable ignored) {}
                try { XposedBridge.hookAllMethods(skvmCls, "beginShowingBouncer", bouncerShowHook); } catch (Throwable ignored) {}
                try { XposedBridge.hookAllMethods(skvmCls, "hideBouncer", bouncerHideHook); } catch (Throwable ignored) {}
                try { XposedBridge.hookAllMethods(skvmCls, "hideAlternateBouncer", bouncerHideHook); } catch (Throwable ignored) {}
                try {
                    XposedBridge.hookAllMethods(skvmCls, "setBouncerShowing", new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) throws Throwable {
                            if (param.args.length > 0 && param.args[0] instanceof Boolean) {
                                onBouncerShowingChanged((Boolean) param.args[0]);
                            }
                        }
                    });
                } catch (Throwable ignored) {}
                try {
                    XposedBridge.hookAllMethods(skvmCls, "onBouncerVisibilityChanged", new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) throws Throwable {
                            try {
                                boolean b = (Boolean) XposedHelpers.callMethod(param.thisObject, "isBouncerShowing");
                                onBouncerShowingChanged(b);
                            } catch (Throwable ignored) {}
                        }
                    });
                } catch (Throwable ignored) {}
            } catch (Throwable ignored) {}

            // Android 17 PrimaryBouncerInteractor & BouncerInteractor
            try {
                Class<?> pbiCls = cl.loadClass("com.android.systemui.bouncer.domain.interactor.PrimaryBouncerInteractor");
                XposedBridge.hookAllConstructors(pbiCls, new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) throws Throwable {
                        sPrimaryBouncerInteractor = param.thisObject;
                    }
                });
                XposedBridge.hookAllMethods(pbiCls, "show", new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) throws Throwable {
                        onBouncerShowingChanged(true);
                    }
                });
                XposedBridge.hookAllMethods(pbiCls, "hide", new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) throws Throwable {
                        onBouncerShowingChanged(false);
                    }
                });
            } catch (Throwable ignored) {}

            try {
                Class<?> bouncerRepoCls = cl.loadClass("com.android.systemui.bouncer.data.repository.KeyguardBouncerRepositoryImpl");
                XC_MethodHook bouncerRepoShowHook = new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) throws Throwable {
                        onBouncerShowingChanged(true, "KeyguardBouncerRepositoryImpl." + param.method.getName());
                    }
                };
                XC_MethodHook bouncerRepoHideHook = new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) throws Throwable {
                        onBouncerShowingChanged(false, "KeyguardBouncerRepositoryImpl." + param.method.getName());
                    }
                };
                try { XposedBridge.hookAllMethods(bouncerRepoCls, "setPrimaryShow", bouncerRepoShowHook); } catch (Throwable ignored) {}
                try { XposedBridge.hookAllMethods(bouncerRepoCls, "setPrimaryShowingSoon", bouncerRepoShowHook); } catch (Throwable ignored) {}
                try { XposedBridge.hookAllMethods(bouncerRepoCls, "setPrimaryStartingToHide", bouncerRepoHideHook); } catch (Throwable ignored) {}
                try { XposedBridge.hookAllMethods(bouncerRepoCls, "setPrimaryStartDisappearAnimation", bouncerRepoHideHook); } catch (Throwable ignored) {}
            } catch (Throwable ignored) {}

            try {
                Class<?> kscContainerCls = cl.loadClass("com.android.keyguard.KeyguardSecurityContainer");
                XposedBridge.hookAllMethods(kscContainerCls, "setVisibility", new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) throws Throwable {
                        if (param.args.length > 0 && param.args[0] instanceof Integer) {
                            int vis = (Integer) param.args[0];
                            onBouncerShowingChanged(vis == View.VISIBLE);
                        }
                    }
                });
                XposedBridge.hookAllMethods(kscContainerCls, "onVisibilityAggregated", new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) throws Throwable {
                        if (param.args.length > 0 && param.args[0] instanceof Boolean) {
                            onBouncerShowingChanged((Boolean) param.args[0]);
                        }
                    }
                });
                XposedBridge.hookAllMethods(kscContainerCls, "dispatchDraw", new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) throws Throwable {
                        if (!(param.thisObject instanceof View)) return;
                        final View ksc = (View) param.thisObject;
                        if (!sBouncerShowing && !sKscBouncerPostPending) {
                            sKscBouncerPostPending = true;
                            ksc.post(new Runnable() {
                                @Override
                                public void run() {
                                    sKscBouncerPostPending = false;
                                    if (!sBouncerShowing) {
                                        onBouncerShowingChanged(true, "KeyguardSecurityContainer.dispatchDraw");
                                    }
                                }
                            });
                        }
                        float kscAlpha = ksc.getAlpha();
                        float transY = Math.abs(ksc.getTranslationY());
                        if (kscAlpha >= 0.85f && transY < 50f) {
                            sBouncerFullyShown = true;
                            if ((!sNotificationBlursCleared || sKeyguardAlpha > 0.01f) && !sKscClearPostPending) {
                                sNotificationBlursCleared = true;
                                sKeyguardAlpha = 0f;
                                sKscClearPostPending = true;
                                ksc.post(new Runnable() {
                                    @Override
                                    public void run() {
                                        sKscClearPostPending = false;
                                        if (sBouncerFullyShown) {
                                            if (sNsslView != null) {
                                                sNsslView.setAlpha(0f);
                                            }
                                            clearAllNotificationBlurs();
                                        }
                                    }
                                });
                            }
                        }
                    }
                });
            } catch (Throwable ignored) {}

            try {
                Class<?> ksccCls = cl.loadClass("com.android.keyguard.KeyguardSecurityContainerController");
                XC_MethodHook showBouncerHook = new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) throws Throwable {
                        onBouncerShowingChanged(true);
                    }
                };
                try { XposedBridge.hookAllMethods(ksccCls, "show", showBouncerHook); } catch (Throwable ignored) {}
                try { XposedBridge.hookAllMethods(ksccCls, "showPrimaryBouncer", showBouncerHook); } catch (Throwable ignored) {}
                try { XposedBridge.hookAllMethods(ksccCls, "showBouncer", showBouncerHook); } catch (Throwable ignored) {}
                try {
                    XposedBridge.hookAllMethods(ksccCls, "hide", new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) throws Throwable {
                            onBouncerShowingChanged(false);
                        }
                    });
                } catch (Throwable ignored) {}
            } catch (Throwable ignored) {}

            // 1:1 Synchronized Fade-Out for Bouncer Transitions (matching widgets & bottom buttons)
            // Fast early-out when not on Lockscreen + cached Field[] per transition class
            XC_MethodHook progressHook = new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) throws Throwable {
                    if (sStatusBarState != 1 || !sScreenAwake) return;
                    Object res = param.getResult();
                    if (res instanceof Float) {
                        Object target = param.thisObject;
                        if (target == null) return;
                        Field[] fields = getTransitionFields(target.getClass());
                        Object from = null, to = null;
                        try { if (fields[0] != null) from = fields[0].get(target); } catch (Throwable ignored) {}
                        try { if (fields[1] != null) to = fields[1].get(target); } catch (Throwable ignored) {}
                        if (from == null) {
                            try { if (fields[2] != null) from = fields[2].get(target); } catch (Throwable ignored) {}
                        }
                        if (to == null) {
                            try { if (fields[3] != null) to = fields[3].get(target); } catch (Throwable ignored) {}
                        }
                        if (from != null || to != null) {
                            handleBouncerTransitionProgress(from, to, (Float) res, target.getClass().getSimpleName());
                        }
                    }
                }
            };

            for (String clsName : new String[] {
                    "com.android.compose.animation.scene.SwipeAnimation",
                    "com.android.compose.animation.scene.ShowOrHideOverlaySwipeTransition",
                    "com.android.compose.animation.scene.ChangeSceneSwipeTransition",
                    "com.android.compose.animation.scene.OneOffShowOrHideOverlayTransition",
                    "com.android.compose.animation.scene.OneOffSceneTransition",
                    "com.android.compose.animation.scene.DelegatingTransition$ShowOrHideOverlay"
            }) {
                try {
                    Class<?> c = cl.loadClass(clsName);
                    if (c != null) {
                        XposedBridge.hookAllMethods(c, "getProgress", progressHook);
                        if (clsName.contains("SwipeAnimation")) {
                            XposedBridge.hookAllMethods(c, "computeProgress", progressHook);
                        }
                    }
                } catch (Throwable t) {
                    Log.e(TAG, "Failed to hook getProgress on " + clsName + ": " + t);
                }
            }

            try {
                Class<?> ktrCls = cl.loadClass("com.android.systemui.keyguard.data.repository.KeyguardTransitionRepositoryImpl");
                if (ktrCls != null) {
                    XposedBridge.hookAllMethods(ktrCls, "emitTransition", new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) throws Throwable {
                            if (param.args.length > 0 && param.args[0] != null) {
                                Object step = param.args[0];
                                try {
                                    Object from = XposedHelpers.callMethod(step, "getFrom");
                                    Object to = XposedHelpers.callMethod(step, "getTo");
                                    Object valObj = XposedHelpers.callMethod(step, "getValue");
                                    if (valObj instanceof Float) {
                                        handleBouncerTransitionProgress(from, to, (Float) valObj);
                                    }
                                } catch (Throwable ignored) {}
                            }
                        }
                    });
                }
            } catch (Throwable ignored) {}

            // Track Status Bar State via StatusBarStateControllerImpl
            try {
                Class<?> sscCls = cl.loadClass("com.android.systemui.statusbar.StatusBarStateControllerImpl");
                try { sStateField = sscCls.getDeclaredField("mState"); sStateField.setAccessible(true); } catch (Throwable ignored) {}
                XposedBridge.hookAllConstructors(sscCls, new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) throws Throwable {
                        sStatusBarStateController = param.thisObject;
                        try {
                            if (sStateField != null) sStatusBarState = sStateField.getInt(param.thisObject);
                            else sStatusBarState = (Integer) XposedHelpers.getObjectField(param.thisObject, "mState");
                            sStatusBarStateResolved = true;
                            sHunStateGen++;
                        } catch (Throwable ignored) {}
                    }
                });
                XposedBridge.hookAllMethods(sscCls, "setState", new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) throws Throwable {
                        sStatusBarStateController = param.thisObject;
                        if (param.args.length > 0 && param.args[0] instanceof Integer) {
                            int newState = (Integer) param.args[0];
                            if (newState == 1) {
                                sShadeExpandedCached = false;
                                sShadeExpandedCheckUptime = android.os.SystemClock.uptimeMillis();
                            } else if (newState == 2) {
                                sShadeExpandedCached = true;
                                sShadeExpandedCheckUptime = android.os.SystemClock.uptimeMillis();
                            }
                            onStatusBarStateChanged(sStatusBarState, newState);
                        }
                    }
                });
                XposedBridge.hookAllMethods(sscCls, "onStatusBarStateChanged", new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) throws Throwable {
                        sStatusBarStateController = param.thisObject;
                        if (param.args.length > 0 && param.args[0] instanceof Integer) {
                            int newState = (Integer) param.args[0];
                            if (newState == 1) {
                                sShadeExpandedCached = false;
                                sShadeExpandedCheckUptime = android.os.SystemClock.uptimeMillis();
                            } else if (newState == 2) {
                                sShadeExpandedCached = true;
                                sShadeExpandedCheckUptime = android.os.SystemClock.uptimeMillis();
                            }
                            onStatusBarStateChanged(sStatusBarState, newState);
                        }
                    }
                });
            } catch (Throwable ignored) {}

            // Track state via AmbientState
            try {
                Class<?> asCls = cl.loadClass("com.android.systemui.statusbar.notification.stack.AmbientState");
                try { sLStoShadeProgressField = asCls.getDeclaredField("mLStoShadeProgress"); sLStoShadeProgressField.setAccessible(true); } catch (Throwable ignored) {}
                try { sFractionToShadeField = asCls.getDeclaredField("mFractionToShade"); sFractionToShadeField.setAccessible(true); } catch (Throwable ignored) {}
                XposedBridge.hookAllConstructors(asCls, new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) throws Throwable {
                        sAmbientState = param.thisObject;
                    }
                });
                XposedBridge.hookAllMethods(asCls, "setStatusBarState", new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) throws Throwable {
                        sAmbientState = param.thisObject;
                        if (param.args.length > 0 && param.args[0] instanceof Integer) {
                            int newState = (Integer) param.args[0];
                            if (newState == 1) {
                                sShadeExpandedCached = false;
                                sShadeExpandedCheckUptime = android.os.SystemClock.uptimeMillis();
                            } else if (newState == 2) {
                                sShadeExpandedCached = true;
                                sShadeExpandedCheckUptime = android.os.SystemClock.uptimeMillis();
                            }
                            onStatusBarStateChanged(sStatusBarState, newState);
                        }
                    }
                });
                XposedBridge.hookAllMethods(asCls, "setLStoShadeProgress", new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) throws Throwable {
                        sAmbientState = param.thisObject;
                        if (param.args.length > 0 && param.args[0] instanceof Float) {
                            onLsToShadeProgressChanged((Float) param.args[0]);
                        }
                    }
                });
                XposedBridge.hookAllMethods(asCls, "setFractionToShade", new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) throws Throwable {
                        sAmbientState = param.thisObject;
                        if (param.args.length > 0 && param.args[0] instanceof Float) {
                            sFractionToShade = (Float) param.args[0];
                        }
                    }
                });
            } catch (Throwable ignored) {}

            // Track state via NotificationStackScrollLayout
            try {
                Class<?> nsslCls = cl.loadClass("com.android.systemui.statusbar.notification.stack.NotificationStackScrollLayout");
                try { sNsslIsExpandedMethod = nsslCls.getMethod("isExpanded"); sNsslIsExpandedMethod.setAccessible(true); } catch (Throwable ignored) {}
                try {
                    Set<XC_MethodHook.Unhook> expHooks = XposedBridge.hookAllMethods(nsslCls, "setIsExpanded", new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) throws Throwable {
                            sNsslView = (View) param.thisObject;
                            if (param.args.length > 0 && param.args[0] instanceof Boolean) {
                                boolean expanded = (Boolean) param.args[0];
                                boolean changed = (expanded != sShadeExpandedCached);
                                sShadeExpandedCached = expanded;
                                sShadeExpandedCheckUptime = android.os.SystemClock.uptimeMillis();
                                if (changed) {
                                    sHunStateGen++;
                                    if (expanded && sStatusBarState != 1) {
                                        clearAllNotificationBlurs();
                                    }
                                }
                            }
                        }
                    });
                    if (expHooks != null && !expHooks.isEmpty()) {
                        sShadeExpandedHookActive = true;
                    }
                } catch (Throwable ignored) {}
                XposedBridge.hookAllConstructors(nsslCls, new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) throws Throwable {
                        sNsslView = (View) param.thisObject;
                    }
                });
                XposedBridge.hookAllMethods(nsslCls, "setStatusBarState", new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) throws Throwable {
                        sNsslView = (View) param.thisObject;
                        if (param.args.length > 0 && param.args[0] instanceof Integer) {
                            int newState = (Integer) param.args[0];
                            if (newState == 1) {
                                sShadeExpandedCached = false;
                                sShadeExpandedCheckUptime = android.os.SystemClock.uptimeMillis();
                            } else if (newState == 2) {
                                sShadeExpandedCached = true;
                                sShadeExpandedCheckUptime = android.os.SystemClock.uptimeMillis();
                            }
                            onStatusBarStateChanged(sStatusBarState, newState);
                        }
                    }
                });
                XposedBridge.hookAllMethods(nsslCls, "setLStoShadeProgress", new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) throws Throwable {
                        sNsslView = (View) param.thisObject;
                        if (param.args.length > 0 && param.args[0] instanceof Float) {
                            onLsToShadeProgressChanged((Float) param.args[0]);
                        }
                    }
                });
                XposedBridge.hookAllMethods(nsslCls, "setFractionToShade", new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) throws Throwable {
                        sNsslView = (View) param.thisObject;
                        if (param.args.length > 0 && param.args[0] instanceof Float) {
                            sFractionToShade = (Float) param.args[0];
                        }
                    }
                });
                XposedBridge.hookAllMethods(nsslCls, "setAlpha", new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) throws Throwable {
                        sNsslView = (View) param.thisObject;
                        if (sStatusBarState == 1 && sScreenAwake && param.args.length > 0 && param.args[0] instanceof Float) {
                            float alpha = (Float) param.args[0];
                            if (alpha < 0.05f && !sNotificationBlursCleared) {
                                sNotificationBlursCleared = true;
                                clearAllNotificationBlurs();
                            } else if (alpha > 0.05f && sNotificationBlursCleared) {
                                sNotificationBlursCleared = false;
                                invalidateNotificationStack();
                            }
                        }
                    }
                });
                XposedBridge.hookAllMethods(nsslCls, "setAlphaForLockscreenFadeIn", new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) throws Throwable {
                        sNsslView = (View) param.thisObject;
                        if (sStatusBarState == 1 && sScreenAwake && param.args.length > 0 && param.args[0] instanceof Float) {
                            float alpha = (Float) param.args[0];
                            if (alpha < 0.05f && !sNotificationBlursCleared) {
                                sNotificationBlursCleared = true;
                                clearAllNotificationBlurs();
                            } else if (alpha > 0.05f && sNotificationBlursCleared) {
                                sNotificationBlursCleared = false;
                                invalidateNotificationStack();
                            }
                        }
                    }
                });
                XposedBridge.hookAllMethods(nsslCls, "setVisibility", new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) throws Throwable {
                        sNsslView = (View) param.thisObject;
                        if (param.args.length > 0 && param.args[0] instanceof Integer) {
                            int vis = (Integer) param.args[0];
                            if (vis != View.VISIBLE && sScreenAwake && sStatusBarState == 1) {
                                clearAllNotificationBlurs();
                            } else if (vis == View.VISIBLE && sStatusBarState == 1 && sScreenAwake) {
                                invalidateNotificationStack();
                            }
                        }
                    }
                });
                XposedBridge.hookAllMethods(nsslCls, "onConfigurationChanged", new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) throws Throwable {
                        sCachedFrostedColorDark = 0;
                        sCachedFrostedColorLight = 0;
                        sLastColorCacheUiMode = -1;
                        invalidateNotificationStack();
                    }
                });
            } catch (Throwable ignored) {}

            try {
                Class<?> sncCls = cl.loadClass("com.android.systemui.statusbar.notification.stack.ui.view.SharedNotificationContainer");
                XposedBridge.hookAllMethods(sncCls, "setAlpha", new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) throws Throwable {
                        if (sStatusBarState == 1 && sScreenAwake && param.args.length > 0 && param.args[0] instanceof Float) {
                            float alpha = (Float) param.args[0];
                            if (alpha < 0.05f && !sNotificationBlursCleared) {
                                sNotificationBlursCleared = true;
                                clearAllNotificationBlurs();
                            } else if (alpha > 0.05f && sNotificationBlursCleared) {
                                sNotificationBlursCleared = false;
                                invalidateNotificationStack();
                            }
                        }
                    }
                });
                XposedBridge.hookAllMethods(sncCls, "setVisibility", new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) throws Throwable {
                        if (param.args.length > 0 && param.args[0] instanceof Integer) {
                            int vis = (Integer) param.args[0];
                            if (vis != View.VISIBLE && sScreenAwake && sStatusBarState == 1) {
                                clearAllNotificationBlurs();
                            } else if (vis == View.VISIBLE && sStatusBarState == 1 && sScreenAwake) {
                                invalidateNotificationStack();
                            }
                        }
                    }
                });
            } catch (Throwable ignored) {}

            try {
                Class<?> krvCls = cl.loadClass("com.android.systemui.keyguard.ui.view.KeyguardRootView");
                XposedBridge.hookAllConstructors(krvCls, new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) throws Throwable {
                        sKeyguardRootView = (View) param.thisObject;
                    }
                });
                XposedBridge.hookAllMethods(krvCls, "onAttachedToWindow", new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) throws Throwable {
                        sKeyguardRootView = (View) param.thisObject;
                    }
                });
                XposedBridge.hookAllMethods(krvCls, "setAlpha", new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) throws Throwable {
                        sKeyguardRootView = (View) param.thisObject;
                        if (param.args.length > 0 && param.args[0] instanceof Float) {
                            float alpha = (Float) param.args[0];
                            sKeyguardAlpha = alpha;
                            syncNotificationAlpha(alpha);
                        }
                    }
                });
                XposedBridge.hookAllMethods(krvCls, "dispatchDraw", new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) throws Throwable {
                        sKeyguardRootView = (View) param.thisObject;
                        float alpha = sKeyguardRootView.getAlpha();
                        if (Math.abs(sKeyguardAlpha - alpha) > 0.001f) {
                            sKeyguardAlpha = alpha;
                            syncNotificationAlpha(alpha);
                        }
                    }
                });
                XposedBridge.hookAllMethods(krvCls, "setVisibility", new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) throws Throwable {
                        sKeyguardRootView = (View) param.thisObject;
                        if (param.args.length > 0 && param.args[0] instanceof Integer) {
                            int vis = (Integer) param.args[0];
                            if (vis != View.VISIBLE) {
                                sKeyguardAlpha = 0f;
                                syncNotificationAlpha(0f);
                            }
                        }
                    }
                });
            } catch (Throwable t) {
                Log.e(TAG, "KeyguardRootView hook error: " + t);
            }

            Class<?> notifBgClass = cl.loadClass("com.android.systemui.statusbar.notification.row.NotificationBackgroundView");
            Class<?> notifRowClass = cl.loadClass("com.android.systemui.statusbar.notification.row.ExpandableNotificationRow");
            Class<?> notifShelfClass = null;
            try {
                notifShelfClass = cl.loadClass("com.android.systemui.statusbar.NotificationShelf");
            } catch (Throwable ignored) {}

            final Class<?> shelfCls = notifShelfClass;

            if (shelfCls != null) {
                try {
                    XposedBridge.hookAllMethods(shelfCls, "setStatusBarState", new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) throws Throwable {
                            if (param.args.length > 0 && param.args[0] instanceof Integer) {
                                onStatusBarStateChanged(sStatusBarState, (Integer) param.args[0]);
                            }
                        }
                    });
                } catch (Throwable ignored) {}
            }

            try {
                Class<?> csCls = cl.loadClass("com.android.systemui.statusbar.phone.CentralSurfacesImpl");
                XposedBridge.hookAllMethods(csCls, "setBarState", new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) throws Throwable {
                        if (sStatusBarStateController == null) {
                            try { sStatusBarStateController = XposedHelpers.getObjectField(param.thisObject, "mStatusBarStateController"); } catch (Throwable ignored) {}
                        }
                        if (param.args.length > 0 && param.args[0] instanceof Integer) {
                            int newState = (Integer) param.args[0];
                            if (newState == 1) {
                                sShadeExpandedCached = false;
                                sShadeExpandedCheckUptime = android.os.SystemClock.uptimeMillis();
                            } else if (newState == 2) {
                                sShadeExpandedCached = true;
                                sShadeExpandedCheckUptime = android.os.SystemClock.uptimeMillis();
                            }
                            onStatusBarStateChanged(sStatusBarState, newState);
                        }
                    }
                });
                try {
                    XposedBridge.hookAllMethods(csCls, "showBouncerOrUnlock", new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) throws Throwable {
                            onBouncerShowingChanged(true);
                        }
                    });
                } catch (Throwable ignored) {}
            } catch (Throwable ignored) {}

            try {
                Class<?> nsslControllerCls = cl.loadClass("com.android.systemui.statusbar.notification.stack.NotificationStackScrollLayoutController");
                XposedBridge.hookAllMethods(nsslControllerCls, "setStatusBarState", new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) throws Throwable {
                        if (sStatusBarStateController == null) {
                            try { sStatusBarStateController = XposedHelpers.getObjectField(param.thisObject, "mStatusBarStateController"); } catch (Throwable ignored) {}
                        }
                        if (param.args.length > 0 && param.args[0] instanceof Integer) {
                            int newState = (Integer) param.args[0];
                            if (newState == 1) {
                                sShadeExpandedCached = false;
                                sShadeExpandedCheckUptime = android.os.SystemClock.uptimeMillis();
                            } else if (newState == 2) {
                                sShadeExpandedCached = true;
                                sShadeExpandedCheckUptime = android.os.SystemClock.uptimeMillis();
                            }
                            onStatusBarStateChanged(sStatusBarState, newState);
                        }
                    }
                });
            } catch (Throwable ignored) {}

            // Pre-reflect methods & fields on ExpandableNotificationRow and NotificationBackgroundView
            try { sIsPinnedMethod = notifRowClass.getMethod("isPinned"); sIsPinnedMethod.setAccessible(true); } catch (Throwable ignored) {}
            try { sIsPinnedAndExpandedMethod = notifRowClass.getMethod("isPinnedAndExpanded"); sIsPinnedAndExpandedMethod.setAccessible(true); } catch (Throwable ignored) {}
            try { sIsHeadsUpMethod = notifRowClass.getMethod("isHeadsUp"); sIsHeadsUpMethod.setAccessible(true); } catch (Throwable ignored) {}
            try { sIsHeadsUpStateMethod = notifRowClass.getMethod("isHeadsUpState"); sIsHeadsUpStateMethod.setAccessible(true); } catch (Throwable ignored) {}
            try { sIsHeadsUpAnimatingAwayMethod = notifRowClass.getMethod("isHeadsUpAnimatingAway"); sIsHeadsUpAnimatingAwayMethod.setAccessible(true); } catch (Throwable ignored) {}
            try {
                Class<?> anvCls = cl.loadClass("com.android.systemui.statusbar.notification.row.ActivatableNotificationView");
                sIsOnKeyguardMethod = anvCls.getMethod("isOnKeyguard");
                sIsOnKeyguardMethod.setAccessible(true);
                try { sGetAppearAnimationFractionMethod = anvCls.getMethod("getAppearAnimationFraction"); sGetAppearAnimationFractionMethod.setAccessible(true); } catch (Throwable ignored) {}
                try { sIsDrawingAppearAnimationMethod = anvCls.getMethod("isDrawingAppearAnimation"); sIsDrawingAppearAnimationMethod.setAccessible(true); } catch (Throwable ignored) {}
                try { sDrawingAppearAnimationField = anvCls.getDeclaredField("mDrawingAppearAnimation"); sDrawingAppearAnimationField.setAccessible(true); } catch (Throwable ignored) {}
                try { sAppearAnimationRectField = anvCls.getDeclaredField("mAppearAnimationRect"); sAppearAnimationRectField.setAccessible(true); } catch (Throwable ignored) {}
            } catch (Throwable ignored) {}
            try {
                Class<?> eovCls = cl.loadClass("com.android.systemui.statusbar.notification.row.ExpandableOutlineView");
                try { sGetOutlineRectMethod = eovCls.getMethod("getOutlineRect"); sGetOutlineRectMethod.setAccessible(true); } catch (Throwable ignored) {}
                try { sGetOutlineAlphaMethod = eovCls.getMethod("getOutlineAlpha"); sGetOutlineAlphaMethod.setAccessible(true); } catch (Throwable ignored) {}
                try { sHasCustomOutlineMethod = eovCls.getMethod("hasCustomOutline"); sHasCustomOutlineMethod.setAccessible(true); } catch (Throwable ignored) {}
                try { sCustomOutlineField = eovCls.getDeclaredField("mCustomOutline"); sCustomOutlineField.setAccessible(true); } catch (Throwable ignored) {}
                try { sOutlineRectField = eovCls.getDeclaredField("mOutlineRect"); sOutlineRectField.setAccessible(true); } catch (Throwable ignored) {}
            } catch (Throwable ignored) {}
            try { sIsColorizedMethod = notifRowClass.getMethod("isColorized"); sIsColorizedMethod.setAccessible(true); } catch (Throwable ignored) {}
            try { sGetTopCornerRadiusMethod = notifRowClass.getMethod("getTopCornerRadius"); sGetTopCornerRadiusMethod.setAccessible(true); } catch (Throwable ignored) {}
            try { sGetBottomCornerRadiusMethod = notifRowClass.getMethod("getBottomCornerRadius"); sGetBottomCornerRadiusMethod.setAccessible(true); } catch (Throwable ignored) {}
            try { sGetActualHeightMethod = notifRowClass.getMethod("getActualHeight"); sGetActualHeightMethod.setAccessible(true); } catch (Throwable ignored) {}
            try { sIsShowNoBackgroundMethod = notifRowClass.getMethod("isShowNoBackground"); sIsShowNoBackgroundMethod.setAccessible(true); } catch (Throwable ignored) {}
            try { sIsChildInGroupMethod = notifRowClass.getMethod("isChildInGroup"); sIsChildInGroupMethod.setAccessible(true); } catch (Throwable ignored) {}
            try { sIsGroupExpandedMethod = notifRowClass.getMethod("isGroupExpanded"); sIsGroupExpandedMethod.setAccessible(true); } catch (Throwable ignored) {}
            try { sGetNormalColorMethod = notifRowClass.getMethod("getNormalColor"); sGetNormalColorMethod.setAccessible(true); } catch (Throwable ignored) {}
            try { sShowNoBackgroundField = notifRowClass.getDeclaredField("mShowNoBackground"); sShowNoBackgroundField.setAccessible(true); } catch (Throwable ignored) {}
            try { sBackgroundNormalField = notifRowClass.getDeclaredField("mBackgroundNormal"); sBackgroundNormalField.setAccessible(true); } catch (Throwable ignored) {}
            try { sBackgroundDimmedField = notifRowClass.getDeclaredField("mBackgroundDimmed"); sBackgroundDimmedField.setAccessible(true); } catch (Throwable ignored) {}

            if (shelfCls != null) {
                try { sShelfActualWidthField = shelfCls.getDeclaredField("mActualWidth"); sShelfActualWidthField.setAccessible(true); } catch (Throwable ignored) {}
                try { sShelfIconsField = shelfCls.getDeclaredField("mShelfIcons"); sShelfIconsField.setAccessible(true); } catch (Throwable ignored) {}
            }

            try { sBackgroundTopField = notifBgClass.getDeclaredField("mBackgroundTop"); sBackgroundTopField.setAccessible(true); } catch (Throwable ignored) {}
            try { sActualWidthField = notifBgClass.getDeclaredField("mActualWidth"); sActualWidthField.setAccessible(true); } catch (Throwable ignored) {}
            try { sActualHeightField = notifBgClass.getDeclaredField("mActualHeight"); sActualHeightField.setAccessible(true); } catch (Throwable ignored) {}
            try { sClipTopAmountField = notifBgClass.getDeclaredField("mClipTopAmount"); sClipTopAmountField.setAccessible(true); } catch (Throwable ignored) {}
            try { sClipBottomAmountField = notifBgClass.getDeclaredField("mClipBottomAmount"); sClipBottomAmountField.setAccessible(true); } catch (Throwable ignored) {}
            try { sBackgroundBlurDrawableField = notifBgClass.getDeclaredField("mBackgroundBlurDrawable"); sBackgroundBlurDrawableField.setAccessible(true); } catch (Throwable ignored) {}
            try { sTintColorField = notifBgClass.getDeclaredField("mTintColor"); sTintColorField.setAccessible(true); } catch (Throwable ignored) {}
            try { sNormalColorField = notifBgClass.getDeclaredField("mNormalColor"); sNormalColorField.setAccessible(true); } catch (Throwable ignored) {}
            try { sOnKeyguardField = notifBgClass.getDeclaredField("mOnKeyguard"); sOnKeyguardField.setAccessible(true); } catch (Throwable ignored) {}
            try { sBackgroundField = notifBgClass.getDeclaredField("mBackground"); sBackgroundField.setAccessible(true); } catch (Throwable ignored) {}
            try { sCornerRadiiField = notifBgClass.getDeclaredField("mCornerRadii"); sCornerRadiiField.setAccessible(true); } catch (Throwable ignored) {}
            try { sGetViewRootImplMethod = View.class.getMethod("getViewRootImpl"); sGetViewRootImplMethod.setAccessible(true); } catch (Throwable ignored) {}

            try {
                Class<?> bbdCls = cl.loadClass("com.android.internal.graphics.drawable.BackgroundBlurDrawable");
                try { sSetBlurRadiusMethod = bbdCls.getMethod("setBlurRadius", int.class); sSetBlurRadiusMethod.setAccessible(true); } catch (Throwable ignored) {}
                try { sSetCornerRadiusMethod = bbdCls.getMethod("setCornerRadius", float.class, float.class, float.class, float.class); sSetCornerRadiusMethod.setAccessible(true); } catch (Throwable ignored) {}
                try { sSetCornerRadiusSingleMethod = bbdCls.getMethod("setCornerRadius", float.class); sSetCornerRadiusSingleMethod.setAccessible(true); } catch (Throwable ignored) {}
                try { sSetColorMethod = bbdCls.getMethod("setColor", int.class); sSetColorMethod.setAccessible(true); } catch (Throwable ignored) {}
            } catch (Throwable ignored) {}
            try {
                Class<?> vriCls = cl.loadClass("android.view.ViewRootImpl");
                sCreateBackgroundBlurDrawableMethod = vriCls.getMethod("createBackgroundBlurDrawable");
                sCreateBackgroundBlurDrawableMethod.setAccessible(true);
            } catch (Throwable ignored) {}

            XC_MethodHook rowExpansionHook = new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) throws Throwable {
                    View row = (View) param.thisObject;
                    if (row != null) {
                        row.invalidate();
                        if (sBackgroundNormalField != null) {
                            try {
                                View bgNormal = (View) sBackgroundNormalField.get(row);
                                if (bgNormal != null) bgNormal.invalidate();
                            } catch (Throwable ignored) {}
                        }
                        if (sBackgroundDimmedField != null) {
                            try {
                                View bgDimmed = (View) sBackgroundDimmedField.get(row);
                                if (bgDimmed != null) bgDimmed.invalidate();
                            } catch (Throwable ignored) {}
                        }
                        sGroupStateGen++;
                    }
                }
            };
            try { XposedBridge.hookAllMethods(notifRowClass, "setUserExpanded", rowExpansionHook); } catch (Throwable ignored) {}
            try { XposedBridge.hookAllMethods(notifRowClass, "setShowingExpanded", rowExpansionHook); } catch (Throwable ignored) {}
            try { XposedBridge.hookAllMethods(notifRowClass, "setGroupExpanded", rowExpansionHook); } catch (Throwable ignored) {}
            try {
                XC_MethodHook groupAttachHook = new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        if (param.thisObject instanceof View) {
                            ((View) param.thisObject).setTag(TAG_KEY_ROW_GROUP_CACHE, null);
                        }
                        sGroupStateGen++;
                    }
                };
                try { XposedBridge.hookAllMethods(notifRowClass, "setIsChildInGroup", groupAttachHook); } catch (Throwable ignored) {}
                try { XposedBridge.hookAllMethods(notifRowClass, "setNotificationParent", groupAttachHook); } catch (Throwable ignored) {}
            } catch (Throwable ignored) {}
            try {
                XposedBridge.hookAllMethods(notifRowClass, "setShowNoBackground", new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        if (param.thisObject instanceof View && param.args.length > 0 && param.args[0] instanceof Boolean) {
                            ((View) param.thisObject).setTag(TAG_KEY_SHOW_NO_BG, param.args[0]);
                        }
                    }
                });
            } catch (Throwable ignored) {}

            XC_MethodHook hunStateHook = new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) throws Throwable {
                    if (param.thisObject instanceof View) {
                        View row = (View) param.thisObject;
                        row.setTag(TAG_KEY_HUN_CACHE_STAMP, null);
                        if (sBackgroundNormalField != null) {
                            try {
                                View bgNormal = (View) sBackgroundNormalField.get(row);
                                if (bgNormal != null) {
                                    bgNormal.invalidate();
                                }
                            } catch (Throwable ignored) {}
                        }
                    }
                }
            };
            try { XposedBridge.hookAllMethods(notifRowClass, "setPinned", hunStateHook); } catch (Throwable ignored) {}
            try { XposedBridge.hookAllMethods(notifRowClass, "setHeadsUp", hunStateHook); } catch (Throwable ignored) {}
            try { XposedBridge.hookAllMethods(notifRowClass, "setHeadsUpAnimatingAway", hunStateHook); } catch (Throwable ignored) {}
            try {
                XposedBridge.hookAllMethods(notifRowClass, "setColorized", new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) throws Throwable {
                        if (param.thisObject instanceof View && param.args.length > 0 && param.args[0] instanceof Boolean) {
                            ((View) param.thisObject).setTag(TAG_KEY_IS_COLORIZED, param.args[0]);
                        }
                    }
                });
            } catch (Throwable ignored) {}

            // Touch helper and detach tracking for Heads-Up notification rows
            // (120Hz animation tracking is handled cleanly by HunPreDrawListener without accumulating ValueAnimator listeners)

            // Hook HeadsUpTouchHelper fly away and touch tracking
            try {
                Class<?> hthCls = cl.loadClass("com.android.systemui.statusbar.notification.headsup.HeadsUpTouchHelper");
                final Field snoozeFlyAnimField = hthCls.getDeclaredField("mSnoozeFlyAnimator");
                snoozeFlyAnimField.setAccessible(true);
                final Field pickedChildField = hthCls.getDeclaredField("mPickedChild");
                pickedChildField.setAccessible(true);
                XposedBridge.hookAllMethods(hthCls, "startSnoozeFly", new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) throws Throwable {
                        ValueAnimator anim = (ValueAnimator) snoozeFlyAnimField.get(param.thisObject);
                        if (anim != null) {
                            final View row = (View) pickedChildField.get(param.thisObject);
                            anim.addUpdateListener(new ValueAnimator.AnimatorUpdateListener() {
                                @Override
                                public void onAnimationUpdate(ValueAnimator animation) {
                                    if (row != null && sBackgroundNormalField != null) {
                                        try {
                                            View bgNormal = (View) sBackgroundNormalField.get(row);
                                            if (bgNormal != null) bgNormal.invalidate();
                                        } catch (Throwable ignored) {}
                                    }
                                }
                            });
                        }
                    }
                });
            } catch (Throwable ignored) {}

            // Hook HeadsUpTouchHelperEx for Nothing OS pop window and gesture animations
            try {
                Class<?> hthExCls = cl.loadClass("com.nothing.systemui.statusbar.phone.HeadsUpTouchHelperEx");
                XC_MethodHook exUpdateHook = new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) throws Throwable {
                        if (param.args.length > 0 && param.args[param.args.length - 1] instanceof View) {
                            View row = (View) param.args[param.args.length - 1];
                            if (sBackgroundNormalField != null) {
                                try {
                                    View bgNormal = (View) sBackgroundNormalField.get(row);
                                    if (bgNormal != null) bgNormal.invalidate();
                                } catch (Throwable ignored) {}
                            }
                        }
                    }
                };
                try { XposedBridge.hookAllMethods(hthExCls, "updateSourceView", exUpdateHook); } catch (Throwable ignored) {}
                try { XposedBridge.hookAllMethods(hthExCls, "updateChildView", exUpdateHook); } catch (Throwable ignored) {}
            } catch (Throwable ignored) {}

            // Cleanup blur immediately when row is detached from window
            try {
                XposedBridge.hookAllMethods(notifRowClass, "onDetachedFromWindow", new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) throws Throwable {
                        View row = (View) param.thisObject;
                        if (row != null) {
                            row.setTag(TAG_KEY_WAS_HUN, null);
                            row.setTag(TAG_KEY_HUN_CACHE_STAMP, null);
                            row.setTag(TAG_KEY_ROW_GROUP_CACHE, null);
                            row.setTag(TAG_KEY_SHOW_NO_BG, null);
                            if (sBackgroundNormalField != null) {
                                try {
                                    View bgNormal = (View) sBackgroundNormalField.get(row);
                                    if (bgNormal != null) cleanupBlur(bgNormal);
                                } catch (Throwable ignored) {}
                            }
                        }
                    }
                });
            } catch (Throwable ignored) {}

            if (notifShelfClass != null) {
                try {
                    XC_MethodHook shelfInvalidateHook = new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) throws Throwable {
                            if (sStatusBarState == 1 && sScreenAwake && !sBouncerFullyShown) {
                                View shelf = (View) param.thisObject;
                                if (shelf != null) {
                                    shelf.invalidate();
                                    if (sBackgroundNormalField != null) {
                                        try {
                                            View bg = (View) sBackgroundNormalField.get(shelf);
                                            if (bg != null) bg.invalidate();
                                        } catch (Throwable ignored) {}
                                    }
                                }
                            }
                        }
                    };
                    try { XposedBridge.hookAllMethods(notifShelfClass, "updateAppearance", shelfInvalidateHook); } catch (Throwable ignored) {}
                    try { XposedBridge.hookAllMethods(notifShelfClass, "setBackgroundWidth", shelfInvalidateHook); } catch (Throwable ignored) {}
                    try { XposedBridge.hookAllMethods(notifShelfClass, "updateState", shelfInvalidateHook); } catch (Throwable ignored) {}
                    try {
                        XposedBridge.hookAllMethods(notifShelfClass, "setHideBackground", new XC_MethodHook() {
                            @Override
                            protected void beforeHookedMethod(MethodHookParam param) throws Throwable {
                                if (sPrefLockscreenNotifications && sStatusBarState == 1 && sScreenAwake && !sBouncerFullyShown) {
                                    param.args[0] = false;
                                }
                            }
                        });
                    } catch (Throwable ignored) {}
                } catch (Throwable ignored) {}
            }


            XC_MethodHook notifDrawHook = new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) throws Throwable {
                    View bgView = (View) param.thisObject;
                    View parent = (View) bgView.getParent();

                    // Guarantee recycled / re-attached grouped & standalone cards are always tracked
                    if (!Boolean.TRUE.equals(bgView.getTag(TAG_KEY_BG_REGISTERED))) {
                        sAllNotificationBackgrounds.add(bgView);
                        bgView.setTag(TAG_KEY_BG_REGISTERED, Boolean.TRUE);
                    }

                    // 1. One-time caching of sStatusBarStateController & sAmbientState if not yet set
                    if (sStatusBarStateController == null) {
                        try {
                            ClassLoader bcl = bgView.getContext().getClassLoader();
                            Class<?> depCls = bcl.loadClass("com.android.systemui.Dependency");
                            Class<?> sscInterface = bcl.loadClass("com.android.systemui.plugins.statusbar.StatusBarStateController");
                            sStatusBarStateController = XposedHelpers.callStaticMethod(depCls, "get", sscInterface);
                        } catch (Throwable ignored) {}
                        if (sStatusBarStateController == null && parent != null) {
                            try {
                                Object ssc = XposedHelpers.getObjectField(parent, "mStatusBarStateController");
                                if (ssc != null) sStatusBarStateController = ssc;
                            } catch (Throwable ignored) {}
                        }
                    }
                    if (sAmbientState == null && !sAmbientStateLookupAttempted) {
                        sAmbientStateLookupAttempted = true;
                        try {
                            ClassLoader bcl = bgView.getContext().getClassLoader();
                            Class<?> depCls = bcl.loadClass("com.android.systemui.Dependency");
                            Class<?> asClass = bcl.loadClass("com.android.systemui.statusbar.notification.stack.AmbientState");
                            sAmbientState = XposedHelpers.callStaticMethod(depCls, "get", asClass);
                        } catch (Throwable ignored) {}
                    }
                    if (sNsslView == null && parent != null) {
                        ViewParent vp = parent.getParent();
                        if (vp instanceof View) {
                            sNsslView = (View) vp;
                        }
                    }
                    if (sRootWindowView == null) {
                        try {
                            View root = bgView.getRootView();
                            if (root != null) sRootWindowView = root;
                        } catch (Throwable ignored) {}
                    }

                    // 4. Fast direct method invocation on parent row / shelf
                    View row = (View) bgView.getTag(TAG_KEY_ROW);
                    if (row == null && parent != null) {
                        if (notifRowClass != null && notifRowClass.isAssignableFrom(parent.getClass())) {
                            row = parent;
                        } else {
                            View p = parent;
                            while (p != null && notifRowClass != null && !notifRowClass.isAssignableFrom(p.getClass())
                                    && !(shelfCls != null && shelfCls.isAssignableFrom(p.getClass()))) {
                                ViewParent vp = p.getParent();
                                p = (vp instanceof View) ? (View) vp : null;
                            }
                            row = p;
                        }
                        if (row != null) {
                            bgView.setTag(TAG_KEY_ROW, row);
                        }
                    }


                    Context ctx = bgView.getContext();
                    if (ctx == null) return;

                    Boolean cachedShelf = (Boolean) bgView.getTag(TAG_KEY_IS_SHELF);
                    boolean isShelf;
                    if (cachedShelf != null) {
                        isShelf = cachedShelf;
                    } else {
                        String bgCls = bgView.getClass().getName();
                        isShelf = bgCls.contains("Shelf")
                                || (row != null && row.getClass().getName().contains("Shelf"))
                                || (shelfCls != null && row != null && shelfCls.isAssignableFrom(row.getClass()));
                        bgView.setTag(TAG_KEY_IS_SHELF, isShelf ? Boolean.TRUE : Boolean.FALSE);
                    }

                    boolean fastIsHun = !isShelf && isRowHun(row);
                    if ((fastIsHun && !sPrefHunBlur) || (!fastIsHun && !sPrefLockscreenNotifications)) {
                        if (Boolean.TRUE.equals(bgView.getTag(TAG_KEY_BLUR_ACTIVE))) {
                            cleanupBlur(bgView);
                        }
                        return;
                    }

                    // Fast-path for BOTH Shade modes (Home/App -> Shade [0] AND Lockscreen -> Shade [2]):
                    // Notifications in the notification shade must be 100% native stock system cards (zero blur,
                    // zero clipPath, zero view-tree walks) at full 120Hz!
                    int fastState = sStatusBarStateResolved ? sStatusBarState : getCurrentStatusBarState();
                    if ((fastState == 0 && sStatusBarState == 0) || (fastState == 2 && sStatusBarState == 2)) {
                        if (isShelf || !fastIsHun) {
                            if (Boolean.TRUE.equals(bgView.getTag(TAG_KEY_BLUR_ACTIVE))) {
                                cleanupBlur(bgView);
                            }
                            return;
                        }
                    }

                    boolean isChildOfGroup = false;
                    // Only mBackgroundNormal should ever draw notification card backgrounds.
                    // mBackgroundDimmed must NEVER draw on parent/single rows because it causes stacked darker layers.
                    // When a group is collapsed, child rows inside NotificationChildrenContainer must NEVER draw.
                    // When a group is expanded, each child row MUST draw its own background card!
                    if (!isShelf) {
                        int bgId = bgView.getId();
                        if (sIdBackgroundDimmed <= 0 && ctx != null && ctx.getResources() != null) {
                            sIdBackgroundDimmed = ctx.getResources().getIdentifier("backgroundDimmed", "id", ctx.getPackageName());
                            if (sIdBackgroundDimmed <= 0) sIdBackgroundDimmed = ctx.getResources().getIdentifier("backgroundDimmed", "id", "com.android.systemui");
                        }
                        if (sIdChildrenContainer <= 0 && ctx != null && ctx.getResources() != null) {
                            sIdChildrenContainer = ctx.getResources().getIdentifier("notification_children_container", "id", ctx.getPackageName());
                            if (sIdChildrenContainer <= 0) sIdChildrenContainer = ctx.getResources().getIdentifier("notification_children_container", "id", "com.android.systemui");
                        }

                        boolean groupExpanded = false;
                        int groupCacheHit = -1;
                        if (row != null) {
                            Object gTag = row.getTag(TAG_KEY_ROW_GROUP_CACHE);
                            if (gTag instanceof Integer) {
                                int packedG = (Integer) gTag;
                                if ((packedG >>> 2) == (sGroupStateGen & 0x3FFFFFFF)) {
                                    groupCacheHit = packedG & 3;
                                    isChildOfGroup = (groupCacheHit & 2) != 0;
                                    groupExpanded = (groupCacheHit & 1) != 0;
                                }
                            }
                        }

                        if (groupCacheHit < 0) {
                            boolean childChecked = false;
                            if (row != null && sIsChildInGroupMethod != null) {
                                try {
                                    isChildOfGroup = (Boolean) sIsChildInGroupMethod.invoke(row);
                                    childChecked = true;
                                } catch (Throwable ignored) {}
                            }
                            if (!childChecked) {
                                ViewParent pWalker = (row != null) ? row.getParent() : bgView.getParent();
                                while (pWalker != null) {
                                    if (pWalker instanceof View) {
                                        int pid = ((View) pWalker).getId();
                                        if (pid > 0 && pid == sIdChildrenContainer) {
                                            isChildOfGroup = true;
                                            break;
                                        }
                                    }
                                    String pName = pWalker.getClass().getName();
                                    if (pName.contains("ChildrenContainer")) {
                                        isChildOfGroup = true;
                                        break;
                                    }
                                    pWalker = pWalker.getParent();
                                }
                            }

                            if (isChildOfGroup) {
                                if (row != null) {
                                    try {
                                        if (sIsGroupExpandedMethod != null) {
                                            groupExpanded = (Boolean) sIsGroupExpandedMethod.invoke(row);
                                        } else {
                                            groupExpanded = (Boolean) XposedHelpers.callMethod(row, "isGroupExpanded");
                                        }
                                    } catch (Throwable ignored) {}
                                    if (!groupExpanded) {
                                        try {
                                            if (!sNotifParentLookedUp) {
                                                sNotifParentField = HookUtils.findFieldSafe(row.getClass(), "mNotificationParent");
                                                sNotifParentLookedUp = true;
                                            }
                                            Object parentRow = (sNotifParentField != null)
                                                    ? sNotifParentField.get(row)
                                                    : null;
                                            if (parentRow != null) {
                                                if (sIsGroupExpandedMethod != null) {
                                                    groupExpanded = (Boolean) sIsGroupExpandedMethod.invoke(parentRow);
                                                } else {
                                                    groupExpanded = (Boolean) XposedHelpers.callMethod(parentRow, "isGroupExpanded");
                                                }
                                            }
                                        } catch (Throwable ignored) {}
                                    }
                                }
                                if (!groupExpanded) {
                                    ViewParent vp = (row != null) ? row.getParent() : bgView.getParent();
                                    while (vp != null) {
                                        if (vp.getClass().getName().contains("ChildrenContainer")) {
                                            try {
                                                if (!sContainingNotifLookedUp) {
                                                    sContainingNotifField = HookUtils.findFieldSafe(vp.getClass(), "mContainingNotification");
                                                    sContainingNotifLookedUp = true;
                                                }
                                                Object contNotif = (sContainingNotifField != null)
                                                        ? sContainingNotifField.get(vp)
                                                        : null;
                                                if (contNotif != null) {
                                                    if (sIsGroupExpandedMethod != null) {
                                                        groupExpanded = (Boolean) sIsGroupExpandedMethod.invoke(contNotif);
                                                    } else {
                                                        groupExpanded = (Boolean) XposedHelpers.callMethod(contNotif, "isGroupExpanded");
                                                    }
                                                }
                                            } catch (Throwable ignored) {}
                                            break;
                                        }
                                        vp = vp.getParent();
                                    }
                                }
                            }
                            if (row != null) {
                                int packedG = ((sGroupStateGen & 0x3FFFFFFF) << 2)
                                        | (isChildOfGroup ? 2 : 0)
                                        | (groupExpanded ? 1 : 0);
                                row.setTag(TAG_KEY_ROW_GROUP_CACHE, packedG);
                            }
                        }

                        if (isChildOfGroup) {
                            if (!groupExpanded) {
                                cleanupBlur(bgView);
                                param.setResult(null);
                                return;
                            }
                        } else {
                            // On parent summary rows and single rows, backgroundDimmed must NEVER draw
                            if (bgId > 0 && bgId == sIdBackgroundDimmed) {
                                cleanupBlur(bgView);
                                param.setResult(null);
                                return;
                            }
                        }

                        if (row != null) {
                            Boolean cachedIsNormal = (Boolean) bgView.getTag(TAG_KEY_IS_NORMAL_BG);
                            boolean isNormalBg;
                            if (cachedIsNormal != null) {
                                isNormalBg = cachedIsNormal;
                            } else {
                                isNormalBg = true;
                                try {
                                    Object normalBg = (sBackgroundNormalField != null) ? sBackgroundNormalField.get(row)
                                            : XposedHelpers.getObjectField(row, "mBackgroundNormal");
                                    if (normalBg != null) {
                                        isNormalBg = (bgView == normalBg);
                                        bgView.setTag(TAG_KEY_IS_NORMAL_BG, isNormalBg ? Boolean.TRUE : Boolean.FALSE);
                                    }
                                } catch (Throwable ignored) {}
                            }
                            if (!isNormalBg) {
                                cleanupBlur(bgView);
                                param.setResult(null);
                                return;
                            }
                        }
                    }

                    if (row != null) {
                        row.setTag(TAG_KEY_ROW_BG, bgView);
                    }

                    // 1. Version 3: Floating Heads-Up Notification (HUN)
                    // Pinned floating heads-up alert outside the shade (reuse fastIsHun — avoid double reflection)
                    boolean isHun = fastIsHun;

                    // 2. Version 1 vs Version 2 Detection:
                    // sStatusBarState: 1 = KEYGUARD (pure lockscreen), 2 = SHADE_LOCKED (notification shade), 0 = SHADE (notification shade)
                    boolean onKeyguard = (fastState == 1 && sStatusBarState == 1);

                    // Dynamic 120Hz Transition Architecture:
                    // On Lockscreen, dragging down opens the shade (sLsToShadeProgress: 0.0=Lockscreen -> 1.0=Shade)
                    float lsToShade = onKeyguard ? Math.max(0f, Math.min(1f, sLsToShadeProgress)) : 1.0f;
                    float blurWeight = isHun ? 1.0f : (onKeyguard ? (1.0f - lsToShade) : 0.0f);
                    float solidWeight = isHun ? 0.0f : (onKeyguard ? lsToShade : 1.0f);
                    if (!sScreenAwake || sBouncerFullyShown) {
                        blurWeight = 0f;
                        solidWeight = 0f;
                    }

                    boolean isColorized = false;
                    if (!isShelf && row != null) {
                        Object colTag = row.getTag(TAG_KEY_IS_COLORIZED);
                        if (colTag instanceof Boolean) {
                            isColorized = (Boolean) colTag;
                        } else {
                            if (sIsColorizedMethod != null) {
                                try { isColorized = (Boolean) sIsColorizedMethod.invoke(row); } catch (Throwable ignored) {}
                            }
                            row.setTag(TAG_KEY_IS_COLORIZED, isColorized ? Boolean.TRUE : Boolean.FALSE);
                        }
                    }

                    // 3. Screen awake / Sleep / AOD / Bouncer check & dynamic alpha / dismissal tracking:
                    float stackAlpha = 1.0f;
                    if (sNsslView != null) {
                        try { stackAlpha = sNsslView.getAlpha(); } catch (Throwable ignored) {}
                    }
                    float rowAlpha = 1.0f;
                    if (row != null) {
                        try { rowAlpha = row.getAlpha(); } catch (Throwable ignored) {}
                    } else if (parent != null) {
                        try { rowAlpha = parent.getAlpha(); } catch (Throwable ignored) {}
                    }
                    float bgAlpha = bgView.getAlpha();

                    float effectiveAlpha;
                    if (isHun) {
                        effectiveAlpha = Math.max(0f, Math.min(1f, rowAlpha * bgAlpha));
                    } else {
                        float keyguardFade = onKeyguard ? Math.min(stackAlpha, sKeyguardAlpha) : stackAlpha;
                        effectiveAlpha = Math.max(0f, Math.min(1f, rowAlpha * bgAlpha * keyguardFade));
                    }

                    float combinedAlpha = effectiveAlpha;

                    if (!sScreenAwake || (sBouncerFullyShown && !isHun)) {
                        if (Boolean.TRUE.equals(bgView.getTag(TAG_KEY_BLUR_ACTIVE))) {
                            cleanupBlur(bgView);
                        }
                        param.setResult(null);
                        return;
                    }

                    if (combinedAlpha < 0.01f) {
                        if (isHun) {
                            Object bdObj = bgView.getTag(TAG_KEY_BLUR_DRAWABLE);
                            if (bdObj instanceof Drawable) {
                                ((Drawable) bdObj).setAlpha(0);
                                ((Drawable) bdObj).setVisible(false, false);
                            }
                        } else if (!LockscreenAnimHooks.isWakeSleepAnimActive()
                                && Boolean.TRUE.equals(bgView.getTag(TAG_KEY_BLUR_ACTIVE))) {
                            cleanupBlur(bgView);
                        }
                        param.setResult(null);
                        return;
                    }

                    Canvas canvas = (Canvas) param.args[0];
                    if (canvas == null) return;


                    int uiMode = ctx.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK;
                    boolean isDark = (uiMode == Configuration.UI_MODE_NIGHT_YES);

                    boolean showNoBg = false;
                    if (row != null && !isShelf) {
                        Object noBgTag = row.getTag(TAG_KEY_SHOW_NO_BG);
                        if (noBgTag instanceof Boolean) {
                            showNoBg = (Boolean) noBgTag;
                        } else {
                            if (sIsShowNoBackgroundMethod != null) {
                                try { showNoBg = (Boolean) sIsShowNoBackgroundMethod.invoke(row); } catch (Throwable ignored) {}
                            } else if (sShowNoBackgroundField != null) {
                                try { showNoBg = sShowNoBackgroundField.getBoolean(row); } catch (Throwable ignored) {}
                            }
                            row.setTag(TAG_KEY_SHOW_NO_BG, showNoBg ? Boolean.TRUE : Boolean.FALSE);
                        }
                    }
                    if (showNoBg && !isShelf && !sGoingToSleep) {
                        if (Boolean.TRUE.equals(bgView.getTag(TAG_KEY_BLUR_ACTIVE))) {
                            cleanupBlur(bgView);
                        }
                        param.setResult(null);
                        return;
                    }

                    int bgTop = 0;
                    if (sBackgroundTopField != null) {
                        try { bgTop = sBackgroundTopField.getInt(bgView); } catch (Throwable ignored) {}
                    }
                    int actualWidth = 0;
                    if (sActualWidthField != null) {
                        try { actualWidth = sActualWidthField.getInt(bgView); } catch (Throwable ignored) {}
                    }
                    if (isShelf && (actualWidth <= 0 || actualWidth >= bgView.getWidth()) && row != null) {
                        if (sShelfActualWidthField != null) {
                            try {
                                float sw = sShelfActualWidthField.getFloat(row);
                                if (sw > 0f && sw < bgView.getWidth()) {
                                    actualWidth = (int) sw;
                                }
                            } catch (Throwable ignored) {}
                        }
                        if (actualWidth <= 0 || actualWidth >= bgView.getWidth()) {
                            try {
                                Object shelfIcons = (sShelfIconsField != null) ? sShelfIconsField.get(row) : null;
                                if (shelfIcons != null) {
                                    if (!sShelfIconsMethodLookedUp) {
                                        sShelfIconsActualWidthField = HookUtils.findFieldSafe(shelfIcons.getClass(), "mActualWidth");
                                        sShelfIconsGetActualWidthMethod = HookUtils.findMethodSafe(shelfIcons.getClass(), "getActualWidth");
                                        sShelfIconsMethodLookedUp = true;
                                    }
                                    int iw = 0;
                                    if (sShelfIconsActualWidthField != null) {
                                        Object val = sShelfIconsActualWidthField.get(shelfIcons);
                                        if (val instanceof Number) iw = ((Number) val).intValue();
                                    }
                                    if (iw <= 0 && sShelfIconsGetActualWidthMethod != null) {
                                        int siW = (shelfIcons instanceof View) ? ((View) shelfIcons).getWidth() : -1;
                                        int siC = (shelfIcons instanceof ViewGroup) ? ((ViewGroup) shelfIcons).getChildCount() : -1;
                                        Object wTag = bgView.getTag(TAG_KEY_SHELF_ICONS_WIDTH);
                                        if (wTag instanceof int[] && ((int[]) wTag)[0] == siW && ((int[]) wTag)[1] == siC) {
                                            iw = ((int[]) wTag)[2];
                                        } else {
                                            iw = (Integer) sShelfIconsGetActualWidthMethod.invoke(shelfIcons);
                                            bgView.setTag(TAG_KEY_SHELF_ICONS_WIDTH, new int[]{ siW, siC, iw });
                                        }
                                    }
                                    if (iw > 0 && iw < bgView.getWidth()) actualWidth = iw;
                                }
                            } catch (Throwable ignored) {}
                        }
                    }
                    if (actualWidth <= 0) actualWidth = bgView.getWidth();

                    int actualHeight = 0;
                    if (sActualHeightField != null) {
                        try { actualHeight = sActualHeightField.getInt(bgView); } catch (Throwable ignored) {}
                    }
                    if (actualHeight <= 0 && row != null && sGetActualHeightMethod != null) {
                        try {
                            int rh = (Integer) sGetActualHeightMethod.invoke(row);
                            if (rh > 0) {
                                actualHeight = rh;
                            }
                        } catch (Throwable ignored) {}
                    }
                    if (actualHeight <= 0) actualHeight = bgView.getHeight();

                    int clipTop = 0;
                    if (sClipTopAmountField != null) {
                        try { clipTop = sClipTopAmountField.getInt(bgView); } catch (Throwable ignored) {}
                    }
                    int clipBottom = 0;
                    if (sClipBottomAmountField != null) {
                        try { clipBottom = sClipBottomAmountField.getInt(bgView); } catch (Throwable ignored) {}
                    }

                    boolean alignedRight = false;
                    if (isShelf) {
                        int layoutDir = bgView.getLayoutDirection();
                        Object arTag = bgView.getTag(TAG_KEY_SHELF_ALIGNED_RIGHT);
                        if (arTag instanceof int[] && ((int[]) arTag)[0] == layoutDir) {
                            alignedRight = (((int[]) arTag)[1] == 1);
                        } else {
                            try {
                                if (!sAlignedRightLookedUp) {
                                    sIsAlignedToRightMethod = HookUtils.findMethodSafe(bgView.getClass(), "isAlignedToRight");
                                    sAlignedRightLookedUp = true;
                                }
                                if (sIsAlignedToRightMethod != null) {
                                    alignedRight = (Boolean) sIsAlignedToRightMethod.invoke(bgView);
                                }
                            } catch (Throwable ignored) {}
                            bgView.setTag(TAG_KEY_SHELF_ALIGNED_RIGHT, new int[]{ layoutDir, alignedRight ? 1 : 0 });
                        }
                    }

                    int drawLeft = alignedRight ? (bgView.getWidth() - actualWidth) : 0;
                    int drawRight = alignedRight ? bgView.getWidth() : actualWidth;
                    int drawTop = Math.max(bgTop, clipTop);
                    int drawBottom = clipBottom > 0 ? (actualHeight - clipBottom) : actualHeight;

                    // 1:1 Appear / Disappear & Custom Outline bounds sync for Floating HUNs:
                    // Nothing OS 5.0 animates HUN expand/shrink via ExpandableOutlineView.mOutlineRect (0 -> 248 -> 0).
                    boolean hunAppearAnimating = false;
                    if (isHun && row != null) {
                        int offX = bgView.getLeft();
                        int offY = bgView.getTop();
                        boolean drawingAppear = isDrawingAppearAnimationFast(row);
                        boolean customOutline = hasCustomOutlineFast(row);
                        if (drawingAppear || customOutline) {
                            Rect oRect = getRowOutlineRect(row);
                            if (oRect != null) {
                                hunAppearAnimating = true;
                                if (oRect.right > oRect.left + 2 && oRect.bottom > oRect.top + 2) {
                                    drawLeft = Math.max(drawLeft, oRect.left - offX);
                                    drawTop = Math.max(drawTop, oRect.top - offY);
                                    drawRight = Math.min(drawRight, oRect.right - offX);
                                    drawBottom = Math.min(drawBottom, oRect.bottom - offY);
                                } else {
                                    // 0px start/end frame of expand/shrink animation -> hide cleanly without full-height flash
                                    drawBottom = drawTop;
                                }
                            }
                        }
                        if (row.getClipBounds(sTmpClipRect)) {
                            drawLeft = Math.max(drawLeft, sTmpClipRect.left - offX);
                            drawTop = Math.max(drawTop, sTmpClipRect.top - offY);
                            drawRight = Math.min(drawRight, sTmpClipRect.right - offX);
                            drawBottom = Math.min(drawBottom, sTmpClipRect.bottom - offY);
                        }
                        if (bgView.getClipBounds(sTmpClipRect)) {
                            drawLeft = Math.max(drawLeft, sTmpClipRect.left);
                            drawTop = Math.max(drawTop, sTmpClipRect.top);
                            drawRight = Math.min(drawRight, sTmpClipRect.right);
                            drawBottom = Math.min(drawBottom, sTmpClipRect.bottom);
                        }
                    }

                    if (drawRight <= drawLeft || drawBottom <= drawTop || combinedAlpha < 0.01f) {
                        if (isHun) {
                            Object bdObj = bgView.getTag(TAG_KEY_BLUR_DRAWABLE);
                            if (bdObj instanceof Drawable) {
                                ((Drawable) bdObj).setAlpha(0);
                                ((Drawable) bdObj).setVisible(false, false);
                            }
                        } else if (Boolean.TRUE.equals(bgView.getTag(TAG_KEY_BLUR_ACTIVE))) {
                            cleanupBlur(bgView);
                        }
                        param.setResult(null);
                        return;
                    }

                    // System corner radius detection:
                    float densityF = ctx.getResources().getDisplayMetrics().density;
                    float topRadius = 0f;
                    float bottomRadius = 0f;
                    boolean radiusDetermined = false;

                    if (isShelf) {
                        topRadius = (drawBottom - drawTop) / 2.0f;
                        bottomRadius = topRadius;
                        radiusDetermined = true;
                    } else {
                        // 1. Try to read system calculated mCornerRadii from NotificationBackgroundView
                        if (sCornerRadiiField != null) {
                            try {
                                float[] bgRadii = (float[]) sCornerRadiiField.get(bgView);
                                if (bgRadii != null && bgRadii.length >= 8) {
                                    topRadius = bgRadii[0];
                                    bottomRadius = bgRadii[4];
                                    radiusDetermined = true;
                                }
                            } catch (Throwable ignored) {}
                        }
                        // 2. Try row.getTopCornerRadius() / row.getBottomCornerRadius()
                        if (!radiusDetermined && row != null && sGetTopCornerRadiusMethod != null && sGetBottomCornerRadiusMethod != null) {
                            try {
                                Float tr = (Float) sGetTopCornerRadiusMethod.invoke(row);
                                Float br = (Float) sGetBottomCornerRadiusMethod.invoke(row);
                                if (tr != null && br != null) {
                                    topRadius = tr;
                                    bottomRadius = br;
                                    radiusDetermined = true;
                                }
                            } catch (Throwable ignored) {}
                        }
                        // 3. For single rows, if radius was 0 (e.g. uninitialized before first layout), use standard system radius
                        if (!radiusDetermined || (!isChildOfGroup && topRadius <= 0f && bottomRadius <= 0f)) {
                            topRadius = 18.0f * densityF;
                            bottomRadius = topRadius;
                        }

                        // 4. On Lockscreen stacked notifications, tighten the inner seam corners (~4dp)
                        // so only the top corners of the first card and bottom corners of the last card
                        // have strong rounding, making seams between stacked cards crisp and cohesive.
                        if (onKeyguard && !isHun) {
                            float smallThreshold = 14.0f * densityF;
                            float tightRadius = 1.0f * densityF;
                            float lockWeight = 1.0f - lsToShade;
                            if (topRadius > tightRadius && topRadius < smallThreshold) {
                                topRadius = topRadius + (tightRadius - topRadius) * lockWeight;
                            }
                            if (bottomRadius > tightRadius && bottomRadius < smallThreshold) {
                                bottomRadius = bottomRadius + (tightRadius - bottomRadius) * lockWeight;
                            }
                        }
                    }

                    float maxRadius = (drawBottom - drawTop) / 2.0f;
                    if (topRadius > maxRadius) topRadius = maxRadius;
                    if (bottomRadius > maxRadius) bottomRadius = maxRadius;

                    // Reusable fast draw path (zero GC allocations)
                    sDrawRectF.set(drawLeft, drawTop, drawRight, drawBottom);
                    sCornerRadii[0] = topRadius;
                    sCornerRadii[1] = topRadius;
                    sCornerRadii[2] = topRadius;
                    sCornerRadii[3] = topRadius;
                    sCornerRadii[4] = bottomRadius;
                    sCornerRadii[5] = bottomRadius;
                    sCornerRadii[6] = bottomRadius;
                    sCornerRadii[7] = bottomRadius;

                    sClipPath.reset();
                    sClipPath.addRoundRect(sDrawRectF, sCornerRadii, Path.Direction.CW);

                    canvas.save();
                    canvas.clipPath(sClipPath);

                    // =========================================================
                    // 3-VERSION NOTIFICATION RENDERER DISPATCHER
                    // =========================================================
                    if (isHun) {
                        // Version 3: Floating Heads-Up Notification Card (Zero-lag motion & frosted glass)
                        renderHeadsUpCard(canvas, bgView, row, drawLeft, drawTop, drawRight, drawBottom,
                                topRadius, bottomRadius, sClipPath, isDark, densityF, combinedAlpha, hunAppearAnimating);
                    } else {
                        // Version 2: Notification Shade System Card (100% Stock System Background, Zero Blur)
                        if (solidWeight > 0.01f) {
                            renderShadeSystemCard(canvas, bgView, ctx, isShelf, drawLeft, drawTop, drawRight, drawBottom,
                                    sClipPath, isDark, combinedAlpha, solidWeight);
                        }

                        // Version 1: Lockscreen Frosted Glass Card (Wallpaper Blur + Predictive Back fading)
                        // HWUI already multiplies bgView's canvas by stackAlpha * rowAlpha * bgAlpha, so avoid squaring alpha!
                        if (blurWeight > 0.01f) {
                            float lsRenderAlpha = (onKeyguard && sKeyguardAlpha < stackAlpha && stackAlpha > 0.01f)
                                    ? Math.max(0f, Math.min(1f, sKeyguardAlpha / stackAlpha))
                                    : 1.0f;
                            renderLockscreenCard(canvas, bgView, row, isShelf, drawLeft, drawTop, drawRight, drawBottom,
                                    topRadius, bottomRadius, sClipPath, isDark, densityF, lsRenderAlpha, blurWeight);
                        } else {
                            if (Boolean.TRUE.equals(bgView.getTag(TAG_KEY_BLUR_ACTIVE))) {
                                cleanupBlur(bgView);
                            }
                        }
                    }

                    canvas.restore();

                    // Cancel original onDraw because we cleanly render the chosen version!
                    param.setResult(null);
                }
            };

            XC_MethodHook registerBgViewHook = new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) throws Throwable {
                    if (param.thisObject instanceof View) {
                        View v = (View) param.thisObject;
                        sAllNotificationBackgrounds.add(v);
                        if (!Boolean.TRUE.equals(v.getTag(TAG_KEY_BG_REGISTERED))) {
                            v.setTag(TAG_KEY_BG_REGISTERED, Boolean.TRUE);
                            v.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
                                @Override
                                public void onViewAttachedToWindow(View attached) {
                                    sAllNotificationBackgrounds.add(attached);
                                }

                                @Override
                                public void onViewDetachedFromWindow(View detached) {
                                    detachNotifBgView(detached);
                                }
                            });
                        }
                    }
                }
            };
            XC_MethodHook unregisterBgViewHook = new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) throws Throwable {
                    if (param.thisObject instanceof View) {
                        detachNotifBgView((View) param.thisObject);
                    }
                }
            };
            try { XposedBridge.hookAllConstructors(notifBgClass, registerBgViewHook); } catch (Throwable ignored) {}
            try { XposedBridge.hookAllMethods(notifBgClass, "onAttachedToWindow", registerBgViewHook); } catch (Throwable ignored) {}
            try { XposedBridge.hookAllMethods(notifBgClass, "onDetachedFromWindow", unregisterBgViewHook); } catch (Throwable ignored) {}

            XposedBridge.hookAllMethods(notifBgClass, "onDraw", notifDrawHook);
            try {
                Class<?> notifShelfBgClass = cl.loadClass("com.android.systemui.statusbar.notification.shelf.NotificationShelfBackgroundView");
                if (notifShelfBgClass != null && notifShelfBgClass != notifBgClass) {
                    try { XposedBridge.hookAllConstructors(notifShelfBgClass, registerBgViewHook); } catch (Throwable ignored) {}
                    try { XposedBridge.hookAllMethods(notifShelfBgClass, "onAttachedToWindow", registerBgViewHook); } catch (Throwable ignored) {}
                    try { XposedBridge.hookAllMethods(notifShelfBgClass, "onDetachedFromWindow", unregisterBgViewHook); } catch (Throwable ignored) {}
                    XposedBridge.hookAllMethods(notifShelfBgClass, "onDraw", notifDrawHook);
                }
            } catch (Throwable ignored) {}

            try {
                Class<?> rivCls = cl.loadClass("com.android.systemui.statusbar.policy.RemoteInputView");
                XposedBridge.hookAllMethods(rivCls, "setBackgroundTintColor", new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) throws Throwable {
                        View riv = (View) param.thisObject;
                        if (riv == null) return;
                        View p = (View) riv.getParent();
                        boolean isTargetParent = false;
                        while (p != null) {
                            if (p.getClass().getName().contains("ExpandableNotificationRow")) {
                                try {
                                    boolean onKg = (sStatusBarState == 1) && (sLsToShadeProgress <= 0.02f) && (sFractionToShade <= 0.02f);
                                    if (!onKg && sIsOnKeyguardMethod != null) {
                                        try { onKg = (Boolean) sIsOnKeyguardMethod.invoke(p); } catch (Throwable ignored) {}
                                    }
                                    boolean hun = false;
                                    if (sIsPinnedMethod != null) {
                                        try { hun = (Boolean) sIsPinnedMethod.invoke(p); } catch (Throwable ignored) {}
                                    }
                                    if (!hun && sIsHeadsUpMethod != null) {
                                        try { hun = (Boolean) sIsHeadsUpMethod.invoke(p); } catch (Throwable ignored) {}
                                    }
                                    if (!hun && sIsPinnedAndExpandedMethod != null) {
                                        try { hun = (Boolean) sIsPinnedAndExpandedMethod.invoke(p); } catch (Throwable ignored) {}
                                    }
                                    if (!hun && sIsHeadsUpStateMethod != null) {
                                        try { hun = (Boolean) sIsHeadsUpStateMethod.invoke(p); } catch (Throwable ignored) {}
                                    }
                                    if ((onKg && sPrefLockscreenNotifications) || (hun && sPrefHunBlur)) {
                                        isTargetParent = true;
                                    }
                                } catch (Throwable ignored) {}
                                break;
                            }
                            ViewParent vp = p.getParent();
                            p = (vp instanceof View) ? (View) vp : null;
                        }

                        if (isTargetParent) {
                            try {
                                Object bg = XposedHelpers.getObjectField(riv, "mContentBackground");
                                if (bg instanceof android.graphics.drawable.GradientDrawable) {
                                    android.graphics.drawable.GradientDrawable gd = (android.graphics.drawable.GradientDrawable) bg;
                                    Context ctx = riv.getContext();
                                    int uiMode = ctx.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK;
                                    boolean isDark = (uiMode == Configuration.UI_MODE_NIGHT_YES);
                                    float density = ctx.getResources().getDisplayMetrics().density;
                                    int strokeWidth = Math.max(2, Math.round(1.0f * density));

                                    int tintColor = GlassStyleConfig.adjustTintColor(
                                            ctx, isDark ? 0x40000000 : 0x30FFFFFF, isDark, GlassStyleConfig.sHunOpacity);
                                    int strokeColor = isDark ? 0x28FFFFFF : 0x45FFFFFF;

                                    gd.setColor(tintColor);
                                    gd.setStroke(GlassStyleConfig.sHunBorder ? strokeWidth : 0, strokeColor);
                                }
                            } catch (Throwable ignored) {}
                        }
                    }
                });
                Log.i(TAG, "RemoteInputView hooked for frosted glass styling!");
            } catch (Throwable t) {
                Log.d(TAG, "RemoteInputView hook check: " + t.getMessage());
            }

            sInitialized = true;
            Log.i(TAG, "NotificationBackgroundView hooked for frosted glass blur style!");
        } catch (Throwable t) {
            Log.e(TAG, "Notification hooks check: " + t.getMessage());
        }
        } finally {
            sInitializing = false;
        }
    }

    private static void ensureBlurReflection(ClassLoader cl) {
        if (sCreateBackgroundBlurDrawableMethod != null && sSetBlurRadiusMethod != null && sSetCornerRadiusSingleMethod != null) return;
        try {
            if (sGetViewRootImplMethod == null) {
                try {
                    sGetViewRootImplMethod = View.class.getMethod("getViewRootImpl");
                    sGetViewRootImplMethod.setAccessible(true);
                } catch (Throwable ignored) {}
            }
            if (sCreateBackgroundBlurDrawableMethod == null) {
                try {
                    Class<?> vriCls = (cl != null) ? cl.loadClass("android.view.ViewRootImpl") : Class.forName("android.view.ViewRootImpl");
                    sCreateBackgroundBlurDrawableMethod = vriCls.getMethod("createBackgroundBlurDrawable");
                    sCreateBackgroundBlurDrawableMethod.setAccessible(true);
                } catch (Throwable ignored) {}
            }
            if (sSetBlurRadiusMethod == null || sSetCornerRadiusSingleMethod == null) {
                try {
                    Class<?> bbdCls = (cl != null) ? cl.loadClass("com.android.internal.graphics.drawable.BackgroundBlurDrawable") : Class.forName("com.android.internal.graphics.drawable.BackgroundBlurDrawable");
                    try { sSetBlurRadiusMethod = bbdCls.getMethod("setBlurRadius", int.class); sSetBlurRadiusMethod.setAccessible(true); } catch (Throwable ignored) {}
                    try { sSetCornerRadiusMethod = bbdCls.getMethod("setCornerRadius", float.class, float.class, float.class, float.class); sSetCornerRadiusMethod.setAccessible(true); } catch (Throwable ignored) {}
                    try { sSetCornerRadiusSingleMethod = bbdCls.getMethod("setCornerRadius", float.class); sSetCornerRadiusSingleMethod.setAccessible(true); } catch (Throwable ignored) {}
                    try { sSetColorMethod = bbdCls.getMethod("setColor", int.class); sSetColorMethod.setAccessible(true); } catch (Throwable ignored) {}
                } catch (Throwable ignored) {}
            }
        } catch (Throwable t) {
            Log.e(TAG, "ensureBlurReflection error: " + t.getMessage());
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

        BlurredCapsuleDrawable(Drawable blurDrawable, Drawable origBg) {
            super();
            mBlurDrawable = blurDrawable;
            mOrigBg = origBg;
        }

        void updateBlur(int blurRadius, float cornerRadius) {
            if (mBlurDrawable != null) {
                if (sSetBlurRadiusMethod != null) {
                    try { sSetBlurRadiusMethod.invoke(mBlurDrawable, blurRadius); } catch (Throwable ignored) {}
                }
                if (sSetCornerRadiusSingleMethod != null) {
                    try { sSetCornerRadiusSingleMethod.invoke(mBlurDrawable, cornerRadius); } catch (Throwable ignored) {}
                }
            }
            super.setCornerRadius(cornerRadius);
        }

        void setSyncAlpha(int alpha255) {
            if (mBlurDrawable != null) {
                mBlurDrawable.setAlpha(alpha255);
                mBlurDrawable.setVisible(alpha255 > 0, false);
            }
            super.setAlpha(alpha255);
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
            super.setCornerRadius(radius);
            if (mBlurDrawable != null && sSetCornerRadiusSingleMethod != null) {
                try { sSetCornerRadiusSingleMethod.invoke(mBlurDrawable, radius); } catch (Throwable ignored) {}
            }
        }

        @Override
        public void setCornerRadii(float[] radii) {
            super.setCornerRadii(radii);
            if (mBlurDrawable != null && radii != null && radii.length >= 8) {
                if (sSetCornerRadiusMethod != null) {
                    try {
                        sSetCornerRadiusMethod.invoke(mBlurDrawable, radii[0], radii[2], radii[4], radii[6]);
                    } catch (Throwable ignored) {
                        if (sSetCornerRadiusSingleMethod != null) {
                            try { sSetCornerRadiusSingleMethod.invoke(mBlurDrawable, radii[0]); } catch (Throwable ignored2) {}
                        }
                    }
                } else if (sSetCornerRadiusSingleMethod != null) {
                    try { sSetCornerRadiusSingleMethod.invoke(mBlurDrawable, radii[0]); } catch (Throwable ignored) {}
                }
            }
        }

        @Override
        public void setAlpha(int alpha) {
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
            if (mBlurDrawable != null) {
                mBlurDrawable.setBounds(getBounds());
                mBlurDrawable.draw(canvas);
            }
            super.draw(canvas);
        }
    }

    private static void setupVolumeCapsuleBlur(final View capsuleView, final int tintColor, final int strokeWidth, final int strokeColor) {
        if (capsuleView == null) return;
        final Context ctx = capsuleView.getContext();
        if (ctx == null) return;

        ensureBlurReflection(ctx.getClassLoader());

        final Runnable applyRunnable = new Runnable() {
            @Override
            public void run() {
                try {
                    Object vri = null;
                    if (sGetViewRootImplMethod != null) {
                        try { vri = sGetViewRootImplMethod.invoke(capsuleView); } catch (Throwable ignored) {}
                        if (vri == null && capsuleView.getRootView() != null) {
                            try { vri = sGetViewRootImplMethod.invoke(capsuleView.getRootView()); } catch (Throwable ignored) {}
                        }
                    }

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
                        bcd.setStroke(strokeWidth, strokeColor);
                        capsuleView.invalidate();
                        return;
                    }

                    // 2. If ViewRootImpl is available, create BackgroundBlurDrawable wrapped in BlurredCapsuleDrawable
                    //    (extends GradientDrawable so SystemUI binders casting background to GradientDrawable never crash!)
                    if (vri != null && sCreateBackgroundBlurDrawableMethod != null) {
                        Object blurDrawable = sCreateBackgroundBlurDrawableMethod.invoke(vri);
                        if (blurDrawable instanceof Drawable) {
                            if (sSetCornerRadiusSingleMethod != null) {
                                try { sSetCornerRadiusSingleMethod.invoke(blurDrawable, (float) cornerRadius); } catch (Throwable ignored) {}
                            }
                            if (sSetBlurRadiusMethod != null) {
                                try { sSetBlurRadiusMethod.invoke(blurDrawable, blurRadius); } catch (Throwable ignored) {}
                            }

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
                                                            setupVolumeCapsuleBlur(targetCv, tintColor, strokeWidth, strokeColor);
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
                                        if (ready) {
                                            effAlpha = cv.getAlpha();
                                            ViewParent p = cv.getParent();
                                            while (p instanceof View && effAlpha > 0.01f) {
                                                effAlpha *= ((View) p).getAlpha();
                                                p = p.getParent();
                                            }
                                        }
                                        int a255 = ready ? Math.max(0, Math.min(255, Math.round(255f * effAlpha))) : 0;
                                        bd.setSyncAlpha(a255);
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
                                                        setupVolumeCapsuleBlur(v, tintColor, strokeWidth, strokeColor);
                                                    }
                                                }
                                            });
                                        }
                                    }
                                    @Override
                                    public void onViewDetachedFromWindow(View v) {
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

        final int baseVolTint = GlassStyleConfig.adjustTintColor(ctx, getFrostedBackdropColor(ctx, isDark), isDark, GlassStyleConfig.sVolOpacity);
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
                                    boolean dk = (bctx.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)
                                            == Configuration.UI_MODE_NIGHT_YES;
                                    if (!dk) {
                                        int unboosted = GlassStyleConfig.adjustTintColor(
                                                bctx, getFrostedBackdropColor(bctx, false), false, GlassStyleConfig.sVolOpacity);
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
                                    boolean dk = (bctx.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)
                                            == Configuration.UI_MODE_NIGHT_YES;
                                    if (!dk) {
                                        int unboosted = GlassStyleConfig.adjustTintColor(
                                                bctx, getFrostedBackdropColor(bctx, false), false, GlassStyleConfig.sVolOpacity);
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

    private static void onStatusBarStateChanged(int oldState, int newState) {
        sStatusBarStateResolved = true;
        if (sStatusBarState == newState && oldState == newState) return;
        sStatusBarState = newState;
        sHunStateGen++;
        Log.i(TAG, "onStatusBarStateChanged: " + oldState + " -> " + newState);
        if (newState == 1) {
            sLsToShadeProgress = 0f;
            sFractionToShade = 0f;
            // Refresh FrostedBackdropDrawable instances when returning to Lockscreen (0/2 -> 1)
            // so Nothing OS FrostedBackdropProvider re-binds its active lockscreen wallpaper texture!
            if (oldState != 1) {
                leftDrawable = null;
                rightDrawable = null;
                synchronized (sAllNotificationBackgrounds) {
                    for (View bg : sAllNotificationBackgrounds) {
                        if (bg != null) {
                            bg.setTag(TAG_KEY_FROSTED_DRAWABLE, null);
                        }
                    }
                }
            }
            if (sAmbientState != null) {
                if (sLStoShadeProgressField != null) {
                    try { sLStoShadeProgressField.setFloat(sAmbientState, 0f); } catch (Throwable ignored) {}
                }
                if (sFractionToShadeField != null) {
                    try { sFractionToShadeField.setFloat(sAmbientState, 0f); } catch (Throwable ignored) {}
                }
            }
        }
        if (newState == 0 || newState == 2) {
            sLsToShadeProgress = 1f;
            sFractionToShade = 1f;
            sBouncerShowing = false;
            sBouncerFullyShown = false;
            sNotificationBlursCleared = false;
            sKeyguardAlpha = 1.0f;
            if (sNsslView != null) {
                sNsslView.setAlpha(1.0f);
            }
            invalidateNotificationStack();
        } else if (newState == 1 && sScreenAwake && !sBouncerFullyShown) {
            sKeyguardAlpha = 1.0f;
            if (sNsslView != null) {
                sNsslView.setAlpha(1.0f);
            }
            if (sNotificationBlursCleared || oldState != 1) {
                sNotificationBlursCleared = false;
                invalidateNotificationStack();
                Handler h = getMainHandler();
                if (h != null) {
                    h.postDelayed(sInvalidateNotificationStackRunnable, 120L);
                }
            }
        }
    }

    // =========================================================================
    // 3 NOTIFICATION RENDERERS: LOCKSCREEN (BLUR) | SHADE (NO BLUR) | HEADS-UP
    // =========================================================================

    /**
     * Mode 1: Lockscreen Frosted Glass Card (Version 1 - Blur)
     * Authentic Nothing OS FrostedBackdropDrawable (exact widget frosted glass blur & tint)
     * Supporting grouped notifications, child rows, shelf icon collage, and smooth bouncer/shade fade.
     */
    private static void renderLockscreenCard(
            Canvas canvas, View bgView, View row, boolean isShelf,
            int drawLeft, int drawTop, int drawRight, int drawBottom,
            float topRadius, float bottomRadius, Path clipPath,
            boolean isDark, float densityF, float combinedAlpha, float blurWeight) {
        bgView.setTag(TAG_KEY_BLUR_ACTIVE, Boolean.TRUE);

        // Attach dynamic 120Hz position sync so wallpaper blur slides seamlessly during
        // notification dismiss / collapse / rearrange animations (zero lock contention after attach)
        if (!Boolean.TRUE.equals(bgView.getTag(TAG_KEY_LS_PREDRAW))) {
            synchronized (sLsPreDrawListeners) {
                if (!sLsPreDrawListeners.containsKey(bgView)) {
                    ViewTreeObserver vto = bgView.getViewTreeObserver();
                    if (vto != null && vto.isAlive()) {
                        LockscreenPreDrawListener listener = new LockscreenPreDrawListener(bgView, row);
                        vto.addOnPreDrawListener(listener);
                        sLsPreDrawListeners.put(bgView, listener);
                        bgView.setTag(TAG_KEY_LS_PREDRAW, Boolean.TRUE);
                    }
                } else {
                    bgView.setTag(TAG_KEY_LS_PREDRAW, Boolean.TRUE);
                }
            }
        }

        // Ensure any HUN window blur is deactivated on lockscreen
        Object existingBbd = bgView.getTag(TAG_KEY_BLUR_DRAWABLE);
        if (existingBbd instanceof Drawable) {
            try {
                Drawable d = (Drawable) existingBbd;
                d.setAlpha(0);
                d.setVisible(false, false);
            } catch (Throwable ignored) {}
        }

        Context ctx = bgView.getContext();
        if (backdropProvider == null && providerClass != null) {
            try {
                Object companion = XposedHelpers.getStaticObjectField(providerClass, "Companion");
                backdropProvider = XposedHelpers.callMethod(companion, "getInstance");
            } catch (Throwable ignored) {}
        }

        // Get or create FrostedBackdropDrawable for this lockscreen card
        GlassStyleConfig.disableForceDark(bgView);
        Drawable frosted = (Drawable) bgView.getTag(TAG_KEY_FROSTED_DRAWABLE);
        if (frosted == null && backdropProvider != null && drawableClass != null && ctx != null) {
            try {
                frosted = (Drawable) XposedHelpers.newInstance(drawableClass, ctx, backdropProvider);
                if (frosted != null) {
                    frosted.setCallback(null);
                    if (setAnimateEntranceMethod != null) {
                        try { setAnimateEntranceMethod.invoke(frosted, false); } catch (Throwable ignored) {}
                    }
                    if (completeTransitionNowMethod != null) {
                        try { completeTransitionNowMethod.invoke(frosted); } catch (Throwable ignored) {}
                    }
                    if (onThemeChangedMethod != null) {
                        try { onThemeChangedMethod.invoke(frosted); } catch (Throwable ignored) {}
                    }
                    bgView.setTag(TAG_KEY_FROSTED_DRAWABLE, frosted);
                    sCustomBorderFrostedDrawables.add(frosted);
                }
            } catch (Throwable t) {
                Log.e(TAG, "Failed creating FrostedBackdropDrawable for Lockscreen: " + t);
            }
        }

        // 1. Render authentic Nothing OS frosted glass card
        int alpha255 = Math.max(0, Math.min(255, Math.round(255 * combinedAlpha * blurWeight)));
        if (frosted != null) {
            if (ctx != null) {
                int currentUiMode = ctx.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK;
                Integer lastUi = (Integer) bgView.getTag(TAG_KEY_LAST_UI_MODE);
                if (lastUi == null || lastUi != currentUiMode) {
                    if (onThemeChangedMethod != null) {
                        try { onThemeChangedMethod.invoke(frosted); } catch (Throwable ignored) {}
                    }
                    bgView.setTag(TAG_KEY_LAST_UI_MODE, currentUiMode);
                }
            }

            if (setClipRadiusMethod != null) {
                try { setClipRadiusMethod.invoke(frosted, Math.min(topRadius, bottomRadius)); } catch (Throwable ignored) {}
            }

            int[] loc = sScreenLocation;
            bgView.getLocationOnScreen(loc);
            float screenX = loc[0] + drawLeft;
            float screenY = loc[1] + drawTop;

            if (updateOffsetMethod != null) {
                try { updateOffsetMethod.invoke(frosted, screenX, screenY); } catch (Throwable ignored) {}
            }

            frosted.setBounds(drawLeft, drawTop, drawRight, drawBottom);
            frosted.setAlpha(alpha255);
            frosted.draw(canvas);
            if (alpha255 > 0) {
                int matOverlay = GlassStyleConfig.getMaterialYouOverlayColor(ctx, isDark, GlassStyleConfig.sWidgetOpacity);
                if (matOverlay != 0) {
                    int ovA = Math.round(Color.alpha(matOverlay) * (alpha255 / 255f));
                    if (ovA > 0) {
                        sFrostedMaterialTintPaint.setColor((matOverlay & 0x00FFFFFF) | (ovA << 24));
                        canvas.drawPath(clipPath, sFrostedMaterialTintPaint);
                    }
                }
            }
        } else {
            // Fallback to widget frosted plate if FrostedBackdropDrawable is not yet ready
            int frostedColor = GlassStyleConfig.adjustTintColor(
                    ctx, getFrostedBackdropColor(ctx, isDark), isDark, GlassStyleConfig.sWidgetOpacity);
            int baseTintAlpha = Color.alpha(frostedColor);
            int animTintAlpha = Math.round(baseTintAlpha * combinedAlpha * blurWeight);
            glassTintPaint.setColor((frostedColor & 0x00FFFFFF) | (animTintAlpha << 24));
            canvas.drawPath(clipPath, glassTintPaint);
        }

        // 1b. Directional specular glass border for Lockscreen notifications (matches HUN)
        if (alpha255 > 0 && GlassStyleConfig.sWidgetBorder) {
            HunBorderCache bc = (HunBorderCache) bgView.getTag(TAG_KEY_HUN_BORDER_CACHE);
            if (bc == null) {
                bc = new HunBorderCache();
                bgView.setTag(TAG_KEY_HUN_BORDER_CACHE, bc);
            }
            if (bc.grad == null
                    || bc.l != drawLeft || bc.t != drawTop
                    || bc.r != drawRight || bc.b != drawBottom
                    || bc.dark != isDark) {
                int[] gradColors = isDark
                        ? GlassStyleConfig.HUN_BORDER_COLORS_DARK
                        : GlassStyleConfig.HUN_BORDER_COLORS_LIGHT;
                bc.grad = new LinearGradient(
                        drawLeft, drawTop, drawRight, drawBottom,
                        gradColors, GlassStyleConfig.BORDER_GRADIENT_STOPS, Shader.TileMode.CLAMP);
                bc.l = drawLeft;
                bc.t = drawTop;
                bc.r = drawRight;
                bc.b = drawBottom;
                bc.dark = isDark;
            }
            sHunBorderPaint.setShader(bc.grad);
            sHunBorderPaint.setAlpha(alpha255);
            sHunBorderPaint.setStrokeWidth(Math.max(1.5f, 1.05f * densityF));
            canvas.drawPath(clipPath, sHunBorderPaint);
        }

        // 2. Ripple effect for touch feedback on lockscreen cards
        Drawable ripple = (Drawable) bgView.getTag(TAG_KEY_RIPPLE);
        if (ripple == null) {
            try {
                Object bgObj = (sBackgroundField != null) ? sBackgroundField.get(bgView)
                        : XposedHelpers.getObjectField(bgView, "mBackground");
                if (bgObj instanceof android.graphics.drawable.LayerDrawable) {
                    android.graphics.drawable.LayerDrawable ld = (android.graphics.drawable.LayerDrawable) bgObj;
                    for (int i = 0; i < ld.getNumberOfLayers(); i++) {
                        Drawable layer = ld.getDrawable(i);
                        if (layer instanceof android.graphics.drawable.RippleDrawable) {
                            ripple = layer;
                            break;
                        }
                    }
                } else if (bgObj instanceof android.graphics.drawable.RippleDrawable) {
                    ripple = (Drawable) bgObj;
                }
                if (ripple != null) {
                    bgView.setTag(TAG_KEY_RIPPLE, ripple);
                }
            } catch (Throwable ignored) {}
        }
        if (ripple != null) {
            try {
                ripple.setBounds(drawLeft, drawTop, drawRight, drawBottom);
                ripple.draw(canvas);
            } catch (Throwable ignored) {}
        }
    }

    /**
     * Mode 2: Notification Shade System Card (Version 2 - No Blur / Stock Nothing OS Background)
     * 100% Authentic Nothing OS background drawable, zero blur, clean grouping
     */
    private static void renderShadeSystemCard(
            Canvas canvas, View bgView, Context ctx, boolean isShelf,
            int drawLeft, int drawTop, int drawRight, int drawBottom,
            Path clipPath, boolean isDark, float combinedAlpha, float solidWeight) {
        if (Boolean.TRUE.equals(bgView.getTag(TAG_KEY_BLUR_ACTIVE))) {
            cleanupBlur(bgView);
        }

        Drawable bg = null;
        if (sBackgroundField != null) {
            try { bg = (Drawable) sBackgroundField.get(bgView); } catch (Throwable ignored) {}
        }
        if (bg == null) {
            try { bg = (Drawable) XposedHelpers.getObjectField(bgView, "mBackground"); } catch (Throwable ignored) {}
        }

        if (bg != null) {
            bg.setBounds(drawLeft, drawTop, drawRight, drawBottom);
            int animAlpha = Math.max(0, Math.min(255, Math.round(255 * combinedAlpha * solidWeight)));
            bg.setAlpha(animAlpha);
            bg.draw(canvas);
        } else {
            int solidColor = resolveStockNotifColor(ctx, isDark);
            int baseSolidAlpha = Color.alpha(solidColor);
            int animSolidAlpha = Math.round(baseSolidAlpha * combinedAlpha * solidWeight);
            if (animSolidAlpha > 0) {
                solidBgPaint.setColor((solidColor & 0x00FFFFFF) | (animSolidAlpha << 24));
                canvas.drawPath(clipPath, solidBgPaint);
            }
        }
    }

    /**
     * Mode 3: Floating Heads-Up Notification Card (Option 1 - Predictive Dynamic Blur)
     * SurfaceFlinger BackgroundBlurDrawable with 1-VSYNC velocity prediction compensation
     * combined with authentic Nothing OS frosted Lucent tint and specular border highlight.
     */
    private static void renderHeadsUpCard(
            Canvas canvas, View bgView, View row,
            int drawLeft, int drawTop, int drawRight, int drawBottom,
            float topRadius, float bottomRadius, Path clipPath,
            boolean isDark, float densityF, float combinedAlpha, boolean hunAppearAnimating) {
        bgView.setTag(TAG_KEY_BLUR_ACTIVE, Boolean.TRUE);

        // Frame-synchronized 120Hz tracking for Heads-Up notification appearance, dismissal and gestures
        if (!Boolean.TRUE.equals(bgView.getTag(TAG_KEY_HUN_PREDRAW))) {
            synchronized (sHunPreDrawListeners) {
                if (!sHunPreDrawListeners.containsKey(bgView)) {
                    ViewTreeObserver vto = bgView.getViewTreeObserver();
                    if (vto != null && vto.isAlive()) {
                        HunPreDrawListener listener = new HunPreDrawListener(bgView, row);
                        vto.addOnPreDrawListener(listener);
                        sHunPreDrawListeners.put(bgView, listener);
                        bgView.setTag(TAG_KEY_HUN_PREDRAW, Boolean.TRUE);
                    }
                } else {
                    bgView.setTag(TAG_KEY_HUN_PREDRAW, Boolean.TRUE);
                }
            }
        }

        Context ctx = bgView.getContext();
        ensureBlurReflection(ctx != null ? ctx.getClassLoader() : null);

        // 1. Get or create BackgroundBlurDrawable for live window background blur (SurfaceFlinger)
        Drawable blurDrawable = (Drawable) bgView.getTag(TAG_KEY_BLUR_DRAWABLE);
        if (blurDrawable == null && sCreateBackgroundBlurDrawableMethod != null) {
            Object vri = null;
            if (sGetViewRootImplMethod != null) {
                try { vri = sGetViewRootImplMethod.invoke(bgView); } catch (Throwable ignored) {}
            }
            if (vri == null && bgView.getRootView() != null && sGetViewRootImplMethod != null) {
                try { vri = sGetViewRootImplMethod.invoke(bgView.getRootView()); } catch (Throwable ignored) {}
            }
            if (vri == null && row != null && sGetViewRootImplMethod != null) {
                try { vri = sGetViewRootImplMethod.invoke(row); } catch (Throwable ignored) {}
            }
            if (vri != null) {
                try {
                    Object created = sCreateBackgroundBlurDrawableMethod.invoke(vri);
                    if (created instanceof Drawable) {
                        blurDrawable = (Drawable) created;
                        bgView.setTag(TAG_KEY_BLUR_DRAWABLE, blurDrawable);
                    }
                } catch (Throwable t) {
                    Log.e(TAG, "Failed creating BackgroundBlurDrawable for HUN: " + t);
                }
            }
        }

        // 2. Velocity-predicted bounds compensation to cancel out SurfaceFlinger's 1-VSYNC latency
        float vy = 0f;
        Object tagVy = bgView.getTag(TAG_KEY_HUN_VELOCITY_Y);
        if (tagVy instanceof Float) vy = (Float) tagVy;

        float vx = 0f;
        Object tagVx = bgView.getTag(TAG_KEY_HUN_VELOCITY_X);
        if (tagVx instanceof Float) vx = (Float) tagVx;

        // Predictive lead shift: SurfaceFlinger applies blur on the next VSYNC frame,
        // so we tell SurfaceFlinger where the moving & shrinking view will be on that next frame.
        // During Appear/Disappear (expand/shrink outline) animation, suppress lead overshoot so
        // the blur rectangle stays strictly inside the animated notification bounds (never visible separately).
        int leadY = hunAppearAnimating ? 0 : Math.max(-150, Math.min(150, Math.round(vy * 1.15f)));
        int leadX = hunAppearAnimating ? 0 : Math.max(-150, Math.min(150, Math.round(vx * 1.15f)));

        float vTop = 0f;
        Object tagVTop = bgView.getTag(TAG_KEY_HUN_VELOCITY_TOP);
        if (tagVTop instanceof Float) vTop = (Float) tagVTop;

        float vBot = 0f;
        Object tagVBot = bgView.getTag(TAG_KEY_HUN_VELOCITY_BOT);
        if (tagVBot instanceof Float) vBot = (Float) tagVBot;

        int leadTop = hunAppearAnimating ? 0 : Math.max(-120, Math.min(120, Math.round(vTop * 1.15f)));
        int leadBot = hunAppearAnimating ? 0 : Math.max(-120, Math.min(120, Math.round(vBot * 1.15f)));

        int blurLeft = drawLeft + leadX;
        int blurTop = drawTop + leadY + leadTop;
        int blurRight = drawRight + leadX;
        int blurBottom = Math.max(blurTop, drawBottom + leadY + leadBot);

        // 3. Draw live window background blur
        GlassStyleConfig.disableForceDark(bgView);
        int alpha255 = Math.max(0, Math.min(255, Math.round(255 * combinedAlpha)));
        if (blurDrawable != null) {
            if (blurBottom - blurTop <= 1 || blurRight - blurLeft <= 1 || alpha255 <= 0
                    || !bgView.isShown() || (row != null && !row.isShown())) {
                blurDrawable.setAlpha(0);
                blurDrawable.setVisible(false, false);
            } else {
                int blurRadius = Math.round(GlassStyleConfig.sHunBlurDp * densityF);
                float blurMaxRadius = (blurBottom - blurTop) / 2.0f;
                float effTopRadius = Math.min(topRadius, blurMaxRadius);
                float effBottomRadius = Math.min(bottomRadius, blurMaxRadius);

                Integer lastBlurR = (Integer) bgView.getTag(TAG_KEY_LAST_BLUR_RADIUS);
                if (lastBlurR == null || lastBlurR != blurRadius) {
                    if (sSetBlurRadiusMethod != null) {
                        try { sSetBlurRadiusMethod.invoke(blurDrawable, blurRadius); } catch (Throwable ignored) {}
                    }
                    bgView.setTag(TAG_KEY_LAST_BLUR_RADIUS, blurRadius);
                }

                float[] lastCorners = (float[]) bgView.getTag(TAG_KEY_LAST_CORNER_RADII);
                if (lastCorners == null || Math.abs(lastCorners[0] - effTopRadius) > 0.25f
                        || Math.abs(lastCorners[1] - effBottomRadius) > 0.25f) {
                    if (sSetCornerRadiusMethod != null) {
                        try {
                            sSetCornerRadiusMethod.invoke(blurDrawable, effTopRadius, effTopRadius, effBottomRadius, effBottomRadius);
                        } catch (Throwable ignored) {
                            if (sSetCornerRadiusSingleMethod != null) {
                                try { sSetCornerRadiusSingleMethod.invoke(blurDrawable, effTopRadius); } catch (Throwable ignored2) {}
                            }
                        }
                    } else if (sSetCornerRadiusSingleMethod != null) {
                        try { sSetCornerRadiusSingleMethod.invoke(blurDrawable, effTopRadius); } catch (Throwable ignored) {}
                    }
                    if (lastCorners == null) {
                        lastCorners = new float[2];
                        bgView.setTag(TAG_KEY_LAST_CORNER_RADII, lastCorners);
                    }
                    lastCorners[0] = effTopRadius;
                    lastCorners[1] = effBottomRadius;
                }

                blurDrawable.setBounds(blurLeft, blurTop, blurRight, blurBottom);
                blurDrawable.setAlpha(alpha255);
                blurDrawable.setVisible(true, false);
                blurDrawable.draw(canvas);
            }
        }

        // 4. Render authentic Nothing OS translucent Lucent frosted tint over the blur
        int frostedColor = GlassStyleConfig.applyLightReadabilityBoost(
                GlassStyleConfig.adjustTintColor(ctx, getFrostedBackdropColor(ctx, isDark), isDark, GlassStyleConfig.sHunOpacity),
                isDark, GlassStyleConfig.sHunOpacity, GlassStyleConfig.HUN_LIGHT_TINT_ALPHA_BOOST,
                SurfaceLumaSampler.hasValidSample(bgView));
        int baseTintAlpha = Color.alpha(frostedColor);
        if (row != null && combinedAlpha > 0.1f) {
            if (!SurfaceLumaSampler.hasState(bgView)) {
                final WeakReference<View> hunRowRef = new WeakReference<>(row);
                final WeakReference<View> hunBgRef = new WeakReference<>(bgView);
                SurfaceLumaSampler.attachOrUpdate(bgView, frostedColor, new SurfaceLumaSampler.Callback() {
                    @Override
                    public void onAdaptiveColor(boolean isDarkBg, int fgColor, int secondaryColor) {
                        View r = hunRowRef.get();
                        if (r != null && r.isAttachedToWindow() && isRowHun(r)) {
                            SurfaceLumaSampler.applyToSubtree(r, fgColor, secondaryColor, true, false, true);
                            View b = hunBgRef.get();
                            if (b != null) b.invalidate();
                        }
                    }
                });
            } else {
                SurfaceLumaSampler.attachOrUpdate(bgView, frostedColor, null);
            }
        }
        int animTintAlpha = Math.round(baseTintAlpha * combinedAlpha);
        if (animTintAlpha > 0) {
            glassTintPaint.setColor((frostedColor & 0x00FFFFFF) | (animTintAlpha << 24));
            canvas.drawPath(clipPath, glassTintPaint);
        }

        // 4b. AGSL Frosted Glass micro-grain & subtle top specular sheen (Android 13+)
        if (Build.VERSION.SDK_INT >= 33 && combinedAlpha > 0.01f && !sHunShaderInitFailed) {
            try {
                if (sHunFrostedShader == null) {
                    sHunFrostedShader = new RuntimeShader(HUN_FROSTED_AGSL);
                    sHunGlassPaint.setShader((Shader) sHunFrostedShader);
                }
                RuntimeShader shader = (RuntimeShader) sHunFrostedShader;
                shader.setFloatUniform("uOrigin", (float) drawLeft, (float) drawTop);
                shader.setFloatUniform("uSize", (float) Math.max(1, drawRight - drawLeft), (float) Math.max(1, drawBottom - drawTop));
                shader.setFloatUniform("uAlpha", combinedAlpha);
                shader.setFloatUniform("uIsDark", isDark ? 1.0f : 0.0f);
                canvas.drawPath(clipPath, sHunGlassPaint);
            } catch (Throwable t) {
                sHunShaderInitFailed = true;
                Log.e(TAG, "AGSL frosted shader unavailable: " + t);
            }
        }

        // 5. Crisp directional specular glass border highlight (per-view cached LinearGradient)
        if (alpha255 > 0 && GlassStyleConfig.sHunBorder) {
            HunBorderCache bc = (HunBorderCache) bgView.getTag(TAG_KEY_HUN_BORDER_CACHE);
            if (bc == null) {
                bc = new HunBorderCache();
                bgView.setTag(TAG_KEY_HUN_BORDER_CACHE, bc);
            }
            if (bc.grad == null
                    || bc.l != drawLeft || bc.t != drawTop
                    || bc.r != drawRight || bc.b != drawBottom
                    || bc.dark != isDark) {
                int[] gradColors = isDark
                        ? GlassStyleConfig.HUN_BORDER_COLORS_DARK
                        : GlassStyleConfig.HUN_BORDER_COLORS_LIGHT;
                bc.grad = new LinearGradient(
                        drawLeft, drawTop, drawRight, drawBottom,
                        gradColors, GlassStyleConfig.BORDER_GRADIENT_STOPS, Shader.TileMode.CLAMP);
                bc.l = drawLeft;
                bc.t = drawTop;
                bc.r = drawRight;
                bc.b = drawBottom;
                bc.dark = isDark;
            }
            sHunBorderPaint.setShader(bc.grad);
            sHunBorderPaint.setAlpha(alpha255);
            sHunBorderPaint.setStrokeWidth(Math.max(1.5f, 1.05f * densityF));
            canvas.drawPath(clipPath, sHunBorderPaint);
        }

        // 6. Ripple effect for touch feedback on floating HUN cards
        Drawable ripple = (Drawable) bgView.getTag(TAG_KEY_RIPPLE);
        if (ripple == null) {
            try {
                Object bgObj = (sBackgroundField != null) ? sBackgroundField.get(bgView)
                        : XposedHelpers.getObjectField(bgView, "mBackground");
                if (bgObj instanceof android.graphics.drawable.LayerDrawable) {
                    android.graphics.drawable.LayerDrawable ld = (android.graphics.drawable.LayerDrawable) bgObj;
                    for (int i = 0; i < ld.getNumberOfLayers(); i++) {
                        Drawable layer = ld.getDrawable(i);
                        if (layer instanceof android.graphics.drawable.RippleDrawable) {
                            ripple = layer;
                            break;
                        }
                    }
                } else if (bgObj instanceof android.graphics.drawable.RippleDrawable) {
                    ripple = (Drawable) bgObj;
                }
                if (ripple != null) {
                    bgView.setTag(TAG_KEY_RIPPLE, ripple);
                }
            } catch (Throwable ignored) {}
        }
        if (ripple != null) {
            try {
                ripple.setBounds(drawLeft, drawTop, drawRight, drawBottom);
                ripple.draw(canvas);
            } catch (Throwable ignored) {}
        }
    }

    private static int getCurrentStatusBarState() {
        if (sStatusBarStateController != null) {
            try {
                if (sStateField != null) {
                    return sStateField.getInt(sStatusBarStateController);
                } else {
                    Object state = XposedHelpers.getObjectField(sStatusBarStateController, "mState");
                    if (state instanceof Integer) return (Integer) state;
                }
            } catch (Throwable ignored) {}
        }
        return sStatusBarState;
    }

    private static boolean isShadeExpanded() {
        if (sStatusBarState == 2) return true;
        long now = android.os.SystemClock.uptimeMillis();
        long interval = sShadeExpandedHookActive ? 500L : 16L;
        if (now - sShadeExpandedCheckUptime < interval) {
            return sShadeExpandedCached;
        }
        sShadeExpandedCheckUptime = now;
        boolean expanded = sShadeExpandedCached;
        if (sNsslView != null && sNsslIsExpandedMethod != null) {
            try {
                expanded = Boolean.TRUE.equals(sNsslIsExpandedMethod.invoke(sNsslView));
            } catch (Throwable ignored) {}
        }
        sShadeExpandedCached = expanded;
        return expanded;
    }

    private static boolean isDrawingAppearAnimationFast(View row) {
        if (row == null) return false;
        if (sDrawingAppearAnimationField != null) {
            try { return sDrawingAppearAnimationField.getBoolean(row); } catch (Throwable ignored) {}
        }
        if (sIsDrawingAppearAnimationMethod != null) {
            try { return Boolean.TRUE.equals(sIsDrawingAppearAnimationMethod.invoke(row)); } catch (Throwable ignored) {}
        }
        return false;
    }

    private static boolean hasCustomOutlineFast(View row) {
        if (row == null) return false;
        if (sCustomOutlineField != null) {
            try { return sCustomOutlineField.getBoolean(row); } catch (Throwable ignored) {}
        }
        if (sHasCustomOutlineMethod != null) {
            try { return Boolean.TRUE.equals(sHasCustomOutlineMethod.invoke(row)); } catch (Throwable ignored) {}
        }
        return false;
    }

    private static Rect getRowOutlineRect(View row) {
        if (row == null) return null;
        if (sOutlineRectField != null) {
            try {
                Object r = sOutlineRectField.get(row);
                if (r instanceof Rect) return (Rect) r;
            } catch (Throwable ignored) {}
        }
        if (sGetOutlineRectMethod != null) {
            try {
                Object r = sGetOutlineRectMethod.invoke(row);
                if (r instanceof Rect) return (Rect) r;
            } catch (Throwable ignored) {}
        }
        return null;
    }

    private static boolean isRowHun(View row) {
        if (row == null) return false;
        // When the notification shade is expanded (SHADE expanded or SHADE_LOCKED),
        // no notification row may keep HUN glass blur — shade cards must stay native stock.
        if (isShadeExpanded()) {
            if (Boolean.TRUE.equals(row.getTag(TAG_KEY_WAS_HUN))) {
                row.setTag(TAG_KEY_WAS_HUN, null);
                row.setTag(TAG_KEY_HUN_CACHE_STAMP, null);
            }
            return false;
        }
        // Safe Lockscreen fast-path: only active once sStatusBarState has been resolved from SystemUI
        if (sStatusBarStateResolved && sStatusBarState == 1 && !Boolean.TRUE.equals(row.getTag(TAG_KEY_WAS_HUN))) {
            return false;
        }
        // Pure event-driven cache (no TTL): invalidated immediately by setPinned/setHeadsUp/
        // setHeadsUpAnimatingAway hooks on the row and by sHunStateGen on status bar state transitions.
        Object stampObj = row.getTag(TAG_KEY_HUN_CACHE_STAMP);
        if (stampObj instanceof Integer) {
            int packed = (Integer) stampObj;
            if ((packed & 0x7FFFFFFF) == (sHunStateGen & 0x7FFFFFFF)) {
                return (packed < 0);
            }
        }
        boolean result = computeRowHunUncached(row);
        int packed = (result ? Integer.MIN_VALUE : 0) | (sHunStateGen & 0x7FFFFFFF);
        row.setTag(TAG_KEY_HUN_CACHE_STAMP, packed);
        return result;
    }

    private static boolean computeRowHunUncached(View row) {
        try {
            if (sIsPinnedMethod != null && Boolean.TRUE.equals(sIsPinnedMethod.invoke(row))) {
                row.setTag(TAG_KEY_WAS_HUN, Boolean.TRUE);
                return true;
            }
        } catch (Throwable ignored) {}
        try {
            if (sIsPinnedAndExpandedMethod != null && Boolean.TRUE.equals(sIsPinnedAndExpandedMethod.invoke(row))) {
                row.setTag(TAG_KEY_WAS_HUN, Boolean.TRUE);
                return true;
            }
        } catch (Throwable ignored) {}
        try {
            if (sIsHeadsUpAnimatingAwayMethod != null && Boolean.TRUE.equals(sIsHeadsUpAnimatingAwayMethod.invoke(row))) {
                row.setTag(TAG_KEY_WAS_HUN, Boolean.TRUE);
                return true;
            }
        } catch (Throwable ignored) {}
        if (Boolean.TRUE.equals(row.getTag(TAG_KEY_WAS_HUN)) && sIsDrawingAppearAnimationMethod != null) {
            try {
                if (Boolean.TRUE.equals(sIsDrawingAppearAnimationMethod.invoke(row))) {
                    return true;
                }
            } catch (Throwable ignored) {}
        }

        // Keep HUN blur active throughout the entire auto-hide / disappear shrink animation
        // when the shade is closed, even if isPinned / isHeadsUpAnimatingAway flips early
        int curState = sStatusBarStateResolved ? sStatusBarState : getCurrentStatusBarState();
        if (curState == 0 && !isShadeExpanded()) {
            try {
                if (sIsHeadsUpMethod != null && Boolean.TRUE.equals(sIsHeadsUpMethod.invoke(row))) {
                    row.setTag(TAG_KEY_WAS_HUN, Boolean.TRUE);
                    return true;
                }
            } catch (Throwable ignored) {}
            try {
                if (sIsHeadsUpStateMethod != null && Boolean.TRUE.equals(sIsHeadsUpStateMethod.invoke(row))) {
                    row.setTag(TAG_KEY_WAS_HUN, Boolean.TRUE);
                    return true;
                }
            } catch (Throwable ignored) {}
            if (Boolean.TRUE.equals(row.getTag(TAG_KEY_WAS_HUN))) {
                return true;
            }
        } else {
            row.setTag(TAG_KEY_WAS_HUN, null);
        }
        return false;
    }

    private static class HunPreDrawListener implements ViewTreeObserver.OnPreDrawListener {
        private final WeakReference<View> mBgViewRef;
        private final WeakReference<View> mRowRef;
        private float mLastY = Float.NaN;
        private float mLastX = Float.NaN;
        private float mLastAlpha = Float.NaN;
        private float mLastScaleX = Float.NaN;
        private float mLastScaleY = Float.NaN;
        private int mLastActualHeight = -1;
        private int mLastActualWidth = -1;
        private int mLastClipTop = -1;
        private int mLastClipBottom = -1;
        private int mLastDrawTop = Integer.MIN_VALUE;
        private int mLastDrawBottom = Integer.MIN_VALUE;
        private float mEmaVy = 0f;
        private float mEmaVx = 0f;
        private float mEmaVTop = 0f;
        private float mEmaVBot = 0f;
        private float mLastAppearFrac = Float.NaN;
        private float mLastOutlineAlpha = Float.NaN;
        private int mLastOutL = Integer.MIN_VALUE, mLastOutT = Integer.MIN_VALUE;
        private int mLastOutR = Integer.MIN_VALUE, mLastOutB = Integer.MIN_VALUE;
        private final Rect mClipTmp = new Rect();
        private int mLastClipL = Integer.MIN_VALUE, mLastClipT = Integer.MIN_VALUE;
        private int mLastClipR = Integer.MIN_VALUE, mLastClipB = Integer.MIN_VALUE;
        private boolean mBlurHidden = false;
        private final WeakReference<ViewTreeObserver> mVtoRef;

        HunPreDrawListener(View bgView, View row) {
            mBgViewRef = new WeakReference<>(bgView);
            mRowRef = new WeakReference<>(row);
            mVtoRef = new WeakReference<>(bgView != null ? bgView.getViewTreeObserver() : null);
        }

        private void selfRemove() {
            ViewTreeObserver vto = mVtoRef.get();
            if (vto != null && vto.isAlive()) {
                try { vto.removeOnPreDrawListener(this); } catch (Throwable ignored) {}
            }
        }

        private void hideHunBlur(View bgView) {
            mBlurHidden = true;
            mLastY = Float.NaN;
            mLastAlpha = Float.NaN;
            if (bgView == null) return;
            Object bd = bgView.getTag(TAG_KEY_BLUR_DRAWABLE);
            if (bd instanceof Drawable) {
                Drawable d = (Drawable) bd;
                d.setAlpha(0);
                d.setVisible(false, false);
            }
        }

        @Override
        public boolean onPreDraw() {
            View bgView = mBgViewRef.get();
            if (bgView == null) {
                selfRemove();
                return true;
            }
            if (!bgView.isAttachedToWindow() || !bgView.isShown()) {
                hideHunBlur(bgView);
                return true;
            }
            View row = mRowRef.get();
            if (row == null) {
                ViewParent p = bgView.getParent();
                if (p instanceof View) row = (View) p;
            }
            if (row != null && row.isShown() && isRowHun(row)) {
                float y = row.getTranslationY();
                float x = row.getTranslationX();
                float alpha = row.getAlpha() * bgView.getAlpha();
                if (alpha < 0.02f) {
                    hideHunBlur(bgView);
                    return true;
                }
                boolean wasHidden = mBlurHidden;
                mBlurHidden = false;
                float scaleX = row.getScaleX();
                float scaleY = row.getScaleY();

                int h = 0;
                if (sActualHeightField != null) {
                    try { h = sActualHeightField.getInt(bgView); } catch (Throwable ignored) {}
                }
                if (h <= 0 && sGetActualHeightMethod != null) {
                    try {
                        Integer rh = (Integer) sGetActualHeightMethod.invoke(row);
                        if (rh != null && rh > 0) h = rh;
                    } catch (Throwable ignored) {}
                }
                if (h <= 0) h = bgView.getHeight();

                int w = 0;
                if (sActualWidthField != null) {
                    try { w = sActualWidthField.getInt(bgView); } catch (Throwable ignored) {}
                }
                if (w <= 0) w = bgView.getWidth();

                int bgTop = 0;
                if (sBackgroundTopField != null) {
                    try { bgTop = sBackgroundTopField.getInt(bgView); } catch (Throwable ignored) {}
                }
                int ct = 0;
                if (sClipTopAmountField != null) {
                    try { ct = sClipTopAmountField.getInt(bgView); } catch (Throwable ignored) {}
                }
                int cb = 0;
                if (sClipBottomAmountField != null) {
                    try { cb = sClipBottomAmountField.getInt(bgView); } catch (Throwable ignored) {}
                }

                int curTop = Math.max(bgTop, ct);
                int curBot = cb > 0 ? (h - cb) : h;

                // Track AppearAnimation / CustomOutline / ClipBounds for 1:1 shrink & expand sync
                float appearFrac = -1f;
                float outAlpha = 1f;
                int oL = 0, oT = 0, oR = 0, oB = 0;
                boolean drawingAppear = isDrawingAppearAnimationFast(row);
                boolean customOutline = hasCustomOutlineFast(row);
                if (drawingAppear || customOutline) {
                    if (sGetAppearAnimationFractionMethod != null) {
                        try {
                            Object af = sGetAppearAnimationFractionMethod.invoke(row);
                            if (af instanceof Float) appearFrac = (Float) af;
                        } catch (Throwable ignored) {}
                    }
                    if (sGetOutlineAlphaMethod != null) {
                        try {
                            Object oa = sGetOutlineAlphaMethod.invoke(row);
                            if (oa instanceof Float) outAlpha = (Float) oa;
                        } catch (Throwable ignored) {}
                    }
                    boolean gotRect = false;
                    if (drawingAppear && sAppearAnimationRectField != null) {
                        try {
                            Object rfObj = sAppearAnimationRectField.get(row);
                            if (rfObj instanceof RectF) {
                                RectF rf = (RectF) rfObj;
                                oL = Math.round(rf.left); oT = Math.round(rf.top);
                                oR = Math.round(rf.right); oB = Math.round(rf.bottom);
                                gotRect = true;
                            }
                        } catch (Throwable ignored) {}
                    }
                    if (!gotRect) {
                        Rect or = getRowOutlineRect(row);
                        if (or != null) {
                            oL = or.left; oT = or.top; oR = or.right; oB = or.bottom;
                        }
                    }
                }
                int cL = 0, cT = 0, cR = 0, cB = 0;
                if (row.getClipBounds(mClipTmp)) {
                    cL = mClipTmp.left; cT = mClipTmp.top; cR = mClipTmp.right; cB = mClipTmp.bottom;
                }

                boolean outlineChanged = (appearFrac != mLastAppearFrac || outAlpha != mLastOutlineAlpha
                        || oL != mLastOutL || oT != mLastOutT || oR != mLastOutR || oB != mLastOutB
                        || cL != mLastClipL || cT != mLastClipT || cR != mLastClipR || cB != mLastClipB);

                if (wasHidden || y != mLastY || x != mLastX || alpha != mLastAlpha || scaleX != mLastScaleX || scaleY != mLastScaleY
                        || h != mLastActualHeight || w != mLastActualWidth || ct != mLastClipTop || cb != mLastClipBottom
                        || outlineChanged) {
                    float rawVy = !Float.isNaN(mLastY) ? (y - mLastY) : 0f;
                    float rawVx = !Float.isNaN(mLastX) ? (x - mLastX) : 0f;
                    float rawVTop = (mLastDrawTop != Integer.MIN_VALUE) ? (float) (curTop - mLastDrawTop) : 0f;
                    float rawVBot = (mLastDrawBottom != Integer.MIN_VALUE) ? (float) (curBot - mLastDrawBottom) : 0f;

                    // Exponential moving average smoothing eliminates 1-frame overshoot at sharp swipe stops
                    mEmaVy = 0.65f * rawVy + 0.35f * mEmaVy;
                    mEmaVx = 0.65f * rawVx + 0.35f * mEmaVx;
                    mEmaVTop = 0.65f * rawVTop + 0.35f * mEmaVTop;
                    mEmaVBot = 0.65f * rawVBot + 0.35f * mEmaVBot;

                    bgView.setTag(TAG_KEY_HUN_VELOCITY_Y, mEmaVy);
                    bgView.setTag(TAG_KEY_HUN_VELOCITY_X, mEmaVx);
                    bgView.setTag(TAG_KEY_HUN_VELOCITY_TOP, mEmaVTop);
                    bgView.setTag(TAG_KEY_HUN_VELOCITY_BOT, mEmaVBot);

                    mLastY = y;
                    mLastX = x;
                    mLastAlpha = alpha;
                    mLastScaleX = scaleX;
                    mLastScaleY = scaleY;
                    mLastActualHeight = h;
                    mLastActualWidth = w;
                    mLastClipTop = ct;
                    mLastClipBottom = cb;
                    mLastDrawTop = curTop;
                    mLastDrawBottom = curBot;
                    mLastAppearFrac = appearFrac;
                    mLastOutlineAlpha = outAlpha;
                    mLastOutL = oL; mLastOutT = oT; mLastOutR = oR; mLastOutB = oB;
                    mLastClipL = cL; mLastClipT = cT; mLastClipR = cR; mLastClipB = cB;
                    bgView.invalidate();
                } else if (mEmaVy != 0f || mEmaVx != 0f || mEmaVTop != 0f || mEmaVBot != 0f) {
                    mEmaVy = 0f;
                    mEmaVx = 0f;
                    mEmaVTop = 0f;
                    mEmaVBot = 0f;
                    bgView.setTag(TAG_KEY_HUN_VELOCITY_Y, 0f);
                    bgView.setTag(TAG_KEY_HUN_VELOCITY_X, 0f);
                    bgView.setTag(TAG_KEY_HUN_VELOCITY_TOP, 0f);
                    bgView.setTag(TAG_KEY_HUN_VELOCITY_BOT, 0f);
                    bgView.invalidate();
                }
            } else {
                hideHunBlur(bgView);
            }
            return true;
        }
    }

    /**
     * Frame-synchronized 120Hz position/bounds tracker for Lockscreen notification cards.
     * Ensures FrostedBackdropDrawable.updateOffset(screenX, screenY) updates continuously
     * while notifications slide, collapse, or rearrange (e.g. after dismissing a notification),
     * preventing stale/baked wallpaper backgrounds from jumping at the end of animations.
     */
    private static void detachNotifBgView(View v) {
        if (v == null) return;
        synchronized (sHunPreDrawListeners) {
            ViewTreeObserver.OnPreDrawListener l = sHunPreDrawListeners.remove(v);
            if (l != null) {
                try {
                    ViewTreeObserver vto = v.getViewTreeObserver();
                    if (vto != null && vto.isAlive()) {
                        vto.removeOnPreDrawListener(l);
                    }
                } catch (Throwable ignored) {}
            }
        }
        synchronized (sLsPreDrawListeners) {
            ViewTreeObserver.OnPreDrawListener l = sLsPreDrawListeners.remove(v);
            if (l != null) {
                try {
                    ViewTreeObserver vto = v.getViewTreeObserver();
                    if (vto != null && vto.isAlive()) {
                        vto.removeOnPreDrawListener(l);
                    }
                } catch (Throwable ignored) {}
            }
        }
        v.setTag(TAG_KEY_HUN_PREDRAW, null);
        v.setTag(TAG_KEY_LS_PREDRAW, null);
        cleanupBlur(v);
        sAllNotificationBackgrounds.remove(v);
    }

    private static class LockscreenPreDrawListener implements ViewTreeObserver.OnPreDrawListener {
        private final WeakReference<View> mBgViewRef;
        private final WeakReference<View> mRowRef;
        private final WeakReference<ViewTreeObserver> mVtoRef;
        private final int[] mLoc = new int[2];
        private int mLastScreenX = Integer.MIN_VALUE;
        private int mLastScreenY = Integer.MIN_VALUE;
        private float mLastTransY = Float.NaN;
        private float mLastAlpha = Float.NaN;
        private float mLastLsToShade = Float.NaN;
        private int mLastHeight = -1;
        private int mLastClipTop = -1;
        private int mLastClipBottom = -1;

        LockscreenPreDrawListener(View bgView, View row) {
            mBgViewRef = new WeakReference<>(bgView);
            mRowRef = new WeakReference<>(row);
            mVtoRef = new WeakReference<>(bgView != null ? bgView.getViewTreeObserver() : null);
        }

        @Override
        public boolean onPreDraw() {
            View bgView = mBgViewRef.get();
            if (bgView == null) {
                ViewTreeObserver vto = mVtoRef.get();
                if (vto != null && vto.isAlive()) {
                    try { vto.removeOnPreDrawListener(this); } catch (Throwable ignored) {}
                }
                return true;
            }
            if (!bgView.isAttachedToWindow() || !bgView.isShown()) return true;
            if (sStatusBarState != 1 || !sScreenAwake || sBouncerFullyShown || sLsToShadeProgress >= 0.99f) return true;

            View row = mRowRef.get();
            if (row == null) {
                ViewParent p = bgView.getParent();
                if (p instanceof View) row = (View) p;
            }

            bgView.getLocationOnScreen(mLoc);
            int sx = mLoc[0];
            int sy = mLoc[1];
            float ty = (row != null) ? row.getTranslationY() : 0f;
            float alpha = (row != null) ? (row.getAlpha() * bgView.getAlpha()) : bgView.getAlpha();
            float ls = sLsToShadeProgress;

            int h = 0;
            if (sActualHeightField != null) {
                try { h = sActualHeightField.getInt(bgView); } catch (Throwable ignored) {}
            }
            if (h <= 0 && row != null && sGetActualHeightMethod != null) {
                try {
                    Integer rh = (Integer) sGetActualHeightMethod.invoke(row);
                    if (rh != null && rh > 0) h = rh;
                } catch (Throwable ignored) {}
            }
            if (h <= 0) h = bgView.getHeight();

            int ct = 0;
            if (sClipTopAmountField != null) {
                try { ct = sClipTopAmountField.getInt(bgView); } catch (Throwable ignored) {}
            }
            int cb = 0;
            if (sClipBottomAmountField != null) {
                try { cb = sClipBottomAmountField.getInt(bgView); } catch (Throwable ignored) {}
            }

            if (sx != mLastScreenX || sy != mLastScreenY || ty != mLastTransY
                    || alpha != mLastAlpha || ls != mLastLsToShade
                    || h != mLastHeight || ct != mLastClipTop || cb != mLastClipBottom) {
                mLastScreenX = sx;
                mLastScreenY = sy;
                mLastTransY = ty;
                mLastAlpha = alpha;
                mLastLsToShade = ls;
                mLastHeight = h;
                mLastClipTop = ct;
                mLastClipBottom = cb;
                bgView.invalidate();
            }
            return true;
        }
    }

    private static void onLsToShadeProgressChanged(float progress) {
        sLsToShadeProgress = progress;
    }

    private static boolean isBouncerInTransit() {
        if (sStatusBarKeyguardViewManager != null) {
            try {
                Object res = XposedHelpers.callMethod(sStatusBarKeyguardViewManager, "isPrimaryBouncerInTransit");
                if (res instanceof Boolean) return (Boolean) res;
            } catch (Throwable ignored) {}
        }
        return false;
    }

    private static float evaluateCubicBezier(float x1, float y1, float x2, float y2, float t) {
        if (t <= 0f) return 0f;
        if (t >= 1f) return 1f;
        float u = t;
        for (int i = 0; i < 8; i++) {
            float oneMinusU = 1.0f - u;
            float u2 = u * u;
            float curX = 3.0f * oneMinusU * oneMinusU * u * x1 + 3.0f * oneMinusU * u2 * x2 + u * u2;
            float dx = 3.0f * oneMinusU * oneMinusU * x1 + 6.0f * oneMinusU * u * (x2 - x1) + 3.0f * u2 * (1.0f - x2);
            if (Math.abs(curX - t) < 1e-5f || Math.abs(dx) < 1e-6f) break;
            u -= (curX - t) / dx;
            if (u < 0.0f) { u = 0.0f; break; }
            if (u > 1.0f) { u = 1.0f; break; }
        }
        float oneMinusU = 1.0f - u;
        float u2 = u * u;
        return 3.0f * oneMinusU * oneMinusU * u * y1 + 3.0f * oneMinusU * u2 * y2 + u * u2;
    }

    // Exact easing curve used by Compose LockscreenElementKeys.Region.Lower (bottom buttons),
    // Region.Upper (widgets & clock), and Notifications.Stack:
    // fractionRange(to = 0.3f, easing = Easings.PredictiveBack = CubicBezierEasing(0.1f, 0.1f, 0.0f, 1.0f))
    private static float evaluatePredictiveBack(float fraction) {
        return evaluateCubicBezier(0.1f, 0.1f, 0.0f, 1.0f, fraction);
    }

    private static String contentToString(Object obj) {
        if (obj == null) return "";
        try {
            Object dbg = XposedHelpers.callMethod(obj, "getDebugName");
            if (dbg != null) return dbg.toString().toLowerCase();
        } catch (Throwable ignored) {}
        return obj.toString().toLowerCase();
    }

    private static Field[] getTransitionFields(Class<?> cls) {
        Field[] cached = sTransitionFieldsCache.get(cls);
        if (cached != null) return cached;
        Field[] arr = new Field[4];
        String[] names = {"fromContent", "toContent", "fromOrToScene", "overlay"};
        for (int i = 0; i < names.length; i++) {
            Class<?> c = cls;
            while (c != null && c != Object.class) {
                try {
                    Field f = c.getDeclaredField(names[i]);
                    f.setAccessible(true);
                    arr[i] = f;
                    break;
                } catch (Throwable ignored) {}
                c = c.getSuperclass();
            }
        }
        sTransitionFieldsCache.put(cls, arr);
        return arr;
    }

    private static Object extractContent(Object target, String fieldName) {
        if (target == null) return null;
        try {
            return XposedHelpers.getObjectField(target, fieldName);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static void applyKeyguardAlpha(final float alpha, final boolean isBouncerToLs) {
        if (Math.abs(sKeyguardAlpha - alpha) < 0.003f) return;
        sKeyguardAlpha = alpha;

        Runnable r = new Runnable() {
            @Override
            public void run() {
                if (sNsslView != null) {
                    sNsslView.setAlpha(alpha);
                }
                if (alpha <= 0.01f) {
                    sBouncerShowing = true;
                    sBouncerFullyShown = true;
                    if (!sNotificationBlursCleared) {
                        sNotificationBlursCleared = true;
                        clearAllNotificationBlurs();
                    }
                } else {
                    sBouncerFullyShown = false;
                    sNotificationBlursCleared = false;
                    if (alpha >= 0.99f) {
                        sBouncerShowing = false;
                    }
                    invalidateNotificationStack();
                }
            }
        };

        if (Looper.myLooper() == Looper.getMainLooper()) {
            r.run();
        } else {
            Handler h = getMainHandler();
            if (h != null) h.post(r);
        }
    }

    private static void handleBouncerTransitionProgress(Object fromObj, Object toObj, float progress, String caller) {
        if (!sPrefLockscreenNotifications) return;
        if (fromObj == null && toObj == null) return;
        String from = contentToString(fromObj);
        String to = contentToString(toObj);

        boolean isLsToBouncer = (from.contains("lockscreen") && to.contains("bouncer"));
        boolean isBouncerToLs = (from.contains("bouncer") && to.contains("lockscreen"));

        if (!isLsToBouncer && !isBouncerToLs) {
            return;
        }

        float rawProgress = Math.max(0.0f, Math.min(1.0f, progress));
        float alpha;
        if (isLsToBouncer) {
            // Lockscreen -> Bouncer:
            // 1:1 match with Compose widgets & bottom buttons:
            // fractionRange(to = 0.3f, easing = Easings.PredictiveBack)
            float fraction = Math.min(1.0f, rawProgress / 0.3f);
            float eased = evaluatePredictiveBack(fraction);
            alpha = Math.max(0.0f, Math.min(1.0f, 1.0f - eased));
        } else {
            // Bouncer -> Lockscreen:
            float distToLockscreen = 1.0f - rawProgress;
            float fraction = Math.min(1.0f, distToLockscreen / 0.3f);
            float eased = evaluatePredictiveBack(fraction);
            alpha = Math.max(0.0f, Math.min(1.0f, 1.0f - eased));
        }

        applyKeyguardAlpha(alpha, isBouncerToLs);
    }

    private static void handleBouncerTransitionProgress(Object fromObj, Object toObj, float progress) {
        handleBouncerTransitionProgress(fromObj, toObj, progress, "default");
    }

    private static final Runnable sBouncerSettleRunnable = new Runnable() {
        @Override
        public void run() {
            if (sBouncerShowing) {
                if (sKeyguardAlpha < 0.05f) {
                    sBouncerFullyShown = true;
                    sNotificationBlursCleared = true;
                    sKeyguardAlpha = 0f;
                    if (sNsslView != null) {
                        sNsslView.setAlpha(0f);
                    }
                    clearAllNotificationBlurs();
                } else if (!isBouncerInTransit()) {
                    // Still in bouncer mode but alpha hasn't zeroed out and transition ended
                    if (sKeyguardAlpha < 0.25f) {
                        sBouncerFullyShown = true;
                        sNotificationBlursCleared = true;
                        sKeyguardAlpha = 0f;
                        if (sNsslView != null) {
                            sNsslView.setAlpha(0f);
                        }
                        clearAllNotificationBlurs();
                    }
                } else {
                    Handler h = getMainHandler();
                    if (h != null) {
                        h.postDelayed(sBouncerSettleRunnable, 150);
                    }
                }
            }
        }
    };

    private static void onBouncerShowingChanged(boolean showing, String reason) {
        if (sBouncerShowing == showing) return;
        sBouncerShowing = showing;
        Handler h = getMainHandler();
        if (showing) {
            sBouncerFullyShown = false;
            sNotificationBlursCleared = false;
            if (h != null) {
                h.removeCallbacks(sWakeInvalidateRunnable);
                h.removeCallbacks(sBouncerSettleRunnable);
                h.postDelayed(sBouncerSettleRunnable, 300);
            }
            // Allow smooth fade-out during gesture/transition
            invalidateNotificationStack();
        } else {
            sBouncerFullyShown = false;
            sNotificationBlursCleared = false;
            if (h != null) {
                h.removeCallbacks(sBouncerSettleRunnable);
            }
            if (sScreenAwake && sStatusBarState == 1) {
                if (sKeyguardRootView != null) {
                    float krvAlpha = sKeyguardRootView.getAlpha();
                    sKeyguardAlpha = (krvAlpha > 0.1f) ? krvAlpha : 1.0f;
                    if (sNsslView != null) sNsslView.setAlpha(sKeyguardAlpha);
                } else {
                    sKeyguardAlpha = 1.0f;
                    if (sNsslView != null) sNsslView.setAlpha(1.0f);
                }
                invalidateNotificationStack();
            }
        }
    }

    private static void onBouncerShowingChanged(boolean showing) {
        onBouncerShowingChanged(showing, "unspecified");
    }

    private static final Runnable sInvalidateNotificationStackRunnable = new Runnable() {
        @Override
        public void run() {
            try {
                synchronized (sAllNotificationBackgrounds) {
                    for (View bg : sAllNotificationBackgrounds) {
                        if (bg != null && bg.isAttachedToWindow()) {
                            bg.invalidate();
                        }
                    }
                }
                if (sNsslView != null) {
                    sNsslView.invalidate();
                }
            } catch (Throwable ignored) {}
        }
    };

    private static void invalidateNotificationStack() {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            sInvalidateNotificationStackRunnable.run();
        } else {
            Handler h = getMainHandler();
            if (h != null) {
                h.removeCallbacks(sInvalidateNotificationStackRunnable);
                h.post(sInvalidateNotificationStackRunnable);
            } else if (sNsslView != null) {
                sNsslView.removeCallbacks(sInvalidateNotificationStackRunnable);
                sNsslView.post(sInvalidateNotificationStackRunnable);
            }
        }
    }

    private static final Runnable sClearAllNotificationBlursRunnable = new Runnable() {
        @Override
        public void run() {
            java.util.ArrayList<View> snapshot;
            synchronized (sAllNotificationBackgrounds) {
                if (sAllNotificationBackgrounds.isEmpty()) return;
                snapshot = new java.util.ArrayList<>(sAllNotificationBackgrounds);
            }
            int cleared = 0;
            boolean morePending = false;
            for (View bgView : snapshot) {
                if (bgView == null) continue;
                if (!Boolean.TRUE.equals(bgView.getTag(TAG_KEY_BLUR_ACTIVE))) continue;
                View row = (View) bgView.getTag(TAG_KEY_ROW);
                if (row != null && isRowHun(row)) {
                    continue;
                }
                if (cleared >= 12) {
                    morePending = true;
                    break;
                }
                cleanupBlur(bgView);
                cleared++;
                try {
                    if (bgView.isAttachedToWindow()) bgView.invalidate();
                } catch (Throwable ignored) {}
            }
            if (sNsslView != null) {
                try {
                    sNsslView.invalidate();
                } catch (Throwable ignored) {}
            }
            if (morePending) {
                Handler h = getMainHandler();
                if (h != null) h.post(this);
            }
        }
    };

    private static void clearAllNotificationBlurs() {
        // Always execute View/ViewTreeObserver/Drawable mutations on the main UI thread
        // (handleGoingToSleep can fire from KeyguardViewMediator Binder threads).
        if (Looper.myLooper() == Looper.getMainLooper()) {
            sClearAllNotificationBlursRunnable.run();
        } else {
            Handler h = getMainHandler();
            if (h != null) {
                h.removeCallbacks(sClearAllNotificationBlursRunnable);
                h.postAtFrontOfQueue(sClearAllNotificationBlursRunnable);
            } else if (sNsslView != null) {
                sNsslView.removeCallbacks(sClearAllNotificationBlursRunnable);
                sNsslView.post(sClearAllNotificationBlursRunnable);
            }
        }
    }

    private static void handleGoingToSleep() {
        sGoingToSleep = false;
        if (!sScreenAwake) return;
        sScreenAwake = false;
        sNotificationBlursCleared = true;
        sFractionToShade = 0f;
        sLsToShadeProgress = 0f;
        Handler h = getMainHandler();
        if (h != null) {
            h.removeCallbacks(sWakeInvalidateRunnable);
            h.removeCallbacks(sWakeInvalidateLateRunnable);
        }
        clearAllNotificationBlurs();
    }

    private static void refreshLockscreenFrostedDrawables(boolean recreate) {
        java.util.ArrayList<View> snapshot;
        synchronized (sAllNotificationBackgrounds) {
            snapshot = new java.util.ArrayList<>(sAllNotificationBackgrounds);
        }
        for (View bg : snapshot) {
            if (bg == null) continue;
            if (recreate) {
                bg.setTag(TAG_KEY_FROSTED_DRAWABLE, null);
                bg.setTag(TAG_KEY_LAST_UI_MODE, null);
            } else {
                Object fd = bg.getTag(TAG_KEY_FROSTED_DRAWABLE);
                if (fd != null) {
                    if (completeTransitionNowMethod != null) {
                        try { completeTransitionNowMethod.invoke(fd); } catch (Throwable ignored) {}
                    }
                    if (onThemeChangedMethod != null) {
                        try { onThemeChangedMethod.invoke(fd); } catch (Throwable ignored) {}
                    }
                }
            }
            if (bg.isAttachedToWindow()) {
                try { bg.invalidate(); } catch (Throwable ignored) {}
            }
        }
        if (sNsslView != null) {
            try { sNsslView.invalidate(); } catch (Throwable ignored) {}
        }
    }

    private static final Runnable sWakeInvalidateRunnable = new Runnable() {
        @Override
        public void run() {
            if (sSysUiState != null) {
                try {
                    long flags = (sGetFlagsMethod != null) ? (Long) sGetFlagsMethod.invoke(sSysUiState) : (Long) XposedHelpers.callMethod(sSysUiState, "getFlags");
                    if ((flags & 8L) != 0) {
                        sBouncerShowing = true;
                        sBouncerFullyShown = true;
                        clearAllNotificationBlurs();
                        return;
                    }
                } catch (Throwable ignored) {}
            }
            if (sScreenAwake && !sBouncerShowing && sStatusBarState == 1) {
                if (!LockscreenAnimHooks.isWakeSleepAnimActive()) {
                    sKeyguardAlpha = 1.0f;
                    if (sNsslView != null) {
                        sNsslView.setAlpha(1.0f);
                    }
                    refreshLockscreenFrostedDrawables(false);
                }
            }
        }
    };

    private static final Runnable sWakeInvalidateLateRunnable = new Runnable() {
        @Override
        public void run() {
            if (sScreenAwake && !sBouncerShowing && !sBouncerFullyShown && sStatusBarState == 1) {
                if (!LockscreenAnimHooks.isWakeSleepAnimActive()) {
                    sKeyguardAlpha = 1.0f;
                    if (sNsslView != null) {
                        sNsslView.setAlpha(1.0f);
                    }
                }
                refreshLockscreenFrostedDrawables(false);
            }
        }
    };

    private static volatile long sLastBackdropSyncUptime = 0L;
    private static volatile boolean sInitialBackdropWarmupScheduled = false;
    private static final Runnable sBackdropSyncRunnable = new Runnable() {
        @Override
        public void run() {
            try {
                refreshLockscreenFrostedDrawables(false);
                if (sNsslView != null && sNsslView.isAttachedToWindow()) {
                    sNsslView.invalidate();
                }
                if (sKeyguardRootView != null && sKeyguardRootView.isAttachedToWindow()) {
                    sKeyguardRootView.invalidate();
                }
            } catch (Throwable ignored) {}
        }
    };

    private static void scheduleLockscreenBackdropSync() {
        long now = android.os.SystemClock.uptimeMillis();
        if (now - sLastBackdropSyncUptime < 100L) return;
        sLastBackdropSyncUptime = now;
        try {
            Handler h = sMainHandler;
            if (h == null) h = new Handler(Looper.getMainLooper());
            h.removeCallbacks(sBackdropSyncRunnable);
            h.post(sBackdropSyncRunnable);
        } catch (Throwable ignored) {}
    }

    private static void scheduleInitialBackdropWarmup() {
        if (sInitialBackdropWarmupScheduled) return;
        sInitialBackdropWarmupScheduled = true;
        try {
            Handler h = sMainHandler;
            if (h == null) h = new Handler(Looper.getMainLooper());
            h.postDelayed(sBackdropSyncRunnable, 700L);
            h.postDelayed(sBackdropSyncRunnable, 1600L);
        } catch (Throwable ignored) {}
    }

    private static volatile long sLastWakeUpUptime = 0L;

    private static void handleWakingUp() {
        sGoingToSleep = false;
        long now = android.os.SystemClock.uptimeMillis();
        boolean wasAsleep = !sScreenAwake;
        sScreenAwake = true;
        if (!wasAsleep && !sNotificationBlursCleared && !sBouncerFullyShown && (now - sLastWakeUpUptime) < 80L) {
            return;
        }
        sLastWakeUpUptime = now;
        sNotificationBlursCleared = false;
        sFractionToShade = 0f;
        sLsToShadeProgress = 0f;

        if (sSysUiState != null) {
            try {
                long flags = (sGetFlagsMethod != null) ? (Long) sGetFlagsMethod.invoke(sSysUiState) : (Long) XposedHelpers.callMethod(sSysUiState, "getFlags");
                sBouncerShowing = ((flags & 8L) != 0);
            } catch (Throwable ignored) {}
        }

        if (sBouncerShowing) {
            sBouncerFullyShown = true;
            clearAllNotificationBlurs();
            return;
        }

        sBouncerFullyShown = false;
        if (!LockscreenAnimHooks.isWakeSleepAnimActive()) {
            sKeyguardAlpha = 1.0f;
            if (sNsslView != null) {
                sNsslView.setAlpha(1.0f);
            }
        }

        // Soft-refresh FrostedBackdropDrawable instances when waking from sleep without tearing them down
        if (wasAsleep) {
            Runnable resetTask = new Runnable() {
                @Override
                public void run() {
                    refreshLockscreenFrostedDrawables(false);
                }
            };
            if (Looper.myLooper() == Looper.getMainLooper()) {
                resetTask.run();
            } else {
                Handler mh = getMainHandler();
                if (mh != null) mh.postAtFrontOfQueue(resetTask);
            }
        } else {
            invalidateNotificationStack();
        }

        Handler h = getMainHandler();
        if (h != null) {
            h.removeCallbacks(sWakeInvalidateRunnable);
            h.removeCallbacks(sWakeInvalidateLateRunnable);
            h.postDelayed(sWakeInvalidateRunnable, 120);
            h.postDelayed(sWakeInvalidateLateRunnable, 420);
        }
    }

    private static int getFrostedBackdropColor(Context ctx, boolean isDark) {
        if (ctx == null) return isDark ? 0x44000000 : 0x38FFFFFF;

        int currentUiMode = ctx.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK;
        if (currentUiMode != sLastColorCacheUiMode) {
            sCachedFrostedColorDark = 0;
            sCachedFrostedColorLight = 0;
            sLastColorCacheUiMode = currentUiMode;
        }

        if (isDark && sCachedFrostedColorDark != 0) {
            return sCachedFrostedColorDark;
        } else if (!isDark && sCachedFrostedColorLight != 0) {
            return sCachedFrostedColorLight;
        }

        int color = 0;
        if (sLucentColorUtilsInstance != null && sGetLucentColorMethod != null) {
            try {
                color = (Integer) sGetLucentColorMethod.invoke(sLucentColorUtilsInstance, ctx, "container_frosted_backdrop");
            } catch (Throwable ignored) {}
        }
        if (color == 0 || (color >>> 24) > 0x80) {
            if (Build.VERSION.SDK_INT >= 31) {
                try {
                    int base = ctx.getColor(isDark
                            ? android.R.color.system_neutral1_900
                            : android.R.color.system_neutral1_10);
                    int alpha = isDark ? 0x62 : 0x52;
                    color = (base & 0x00FFFFFF) | (alpha << 24);
                } catch (Throwable ignored) {}
            }
            if (color == 0) {
                color = isDark ? 0x5A18181B : 0x4CFFFFFF;
            }
        }

        if (isDark) {
            sCachedFrostedColorDark = color;
        } else {
            sCachedFrostedColorLight = color;
        }
        return color;
    }

    private static int resolveStockNotifColor(Context ctx, boolean isDark) {
        if (ctx != null) {
            try {
                int resId = ctx.getResources().getIdentifier("notification_background_color", "color", "com.android.systemui");
                if (resId != 0) {
                    return ctx.getColor(resId);
                }
            } catch (Throwable ignored) {}
            try {
                int resId = isDark ? 0x01060027 : 0x0106001e;
                return ctx.getColor(resId);
            } catch (Throwable ignored) {}
        }
        return isDark ? 0xFF1C1B1B : 0xFFF3F4F1;
    }

    private static int resolveStockNotifColor(View bgView) {
        if (bgView == null) return 0xFF1C1B1B;
        Context ctx = bgView.getContext();
        int uiMode = (ctx != null) ? (ctx.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK) : Configuration.UI_MODE_NIGHT_YES;
        boolean isDark = (uiMode == Configuration.UI_MODE_NIGHT_YES);
        return resolveStockNotifColor(ctx, isDark);
    }

    private static void cleanupBlur(View bgView) {
        if (bgView == null) return;
        SurfaceLumaSampler.detach(bgView);
        Object rowTag = bgView.getTag(TAG_KEY_ROW);
        if (rowTag instanceof View) {
            SurfaceLumaSampler.restoreOriginalColors((View) rowTag);
        }
        bgView.setTag(TAG_KEY_HUN_PREDRAW, null);
        bgView.setTag(TAG_KEY_LS_PREDRAW, null);
        bgView.setTag(TAG_KEY_LAST_BLUR_RADIUS, null);
        bgView.setTag(TAG_KEY_LAST_CORNER_RADII, null);
        synchronized (sHunPreDrawListeners) {
            ViewTreeObserver.OnPreDrawListener l = sHunPreDrawListeners.remove(bgView);
            if (l != null) {
                try {
                    ViewTreeObserver vto = bgView.getViewTreeObserver();
                    if (vto != null && vto.isAlive()) {
                        vto.removeOnPreDrawListener(l);
                    }
                } catch (Throwable ignored) {}
            }
        }
        synchronized (sLsPreDrawListeners) {
            ViewTreeObserver.OnPreDrawListener l = sLsPreDrawListeners.remove(bgView);
            if (l != null) {
                try {
                    ViewTreeObserver vto = bgView.getViewTreeObserver();
                    if (vto != null && vto.isAlive()) {
                        vto.removeOnPreDrawListener(l);
                    }
                } catch (Throwable ignored) {}
            }
        }
        try {
            Object bd = bgView.getTag(TAG_KEY_BLUR_DRAWABLE);
            if (bd == null && sBackgroundBlurDrawableField != null) {
                try { bd = sBackgroundBlurDrawableField.get(bgView); } catch (Throwable ignored) {}
            }
            if (bd == null) {
                try { bd = XposedHelpers.getObjectField(bgView, "mBackgroundBlurDrawable"); } catch (Throwable ignored) {}
            }
            if (bd instanceof Drawable) {
                Drawable d = (Drawable) bd;
                d.setAlpha(0);
                d.setVisible(false, false);
            }
        } catch (Throwable ignored) {}
        bgView.setTag(TAG_KEY_BLUR_ACTIVE, Boolean.FALSE);
    }

    private static Canvas getNativeCanvas(Object composeCanvas) {
        if (composeCanvas == null) return null;
        if (sComposeGetInternalCanvasMethod != null) {
            try {
                return (Canvas) sComposeGetInternalCanvasMethod.invoke(composeCanvas);
            } catch (Throwable ignored) {}
        }
        if (sComposeInternalCanvasField != null) {
            try {
                return (Canvas) sComposeInternalCanvasField.get(composeCanvas);
            } catch (Throwable ignored) {}
        }
        if (!sComposeCanvasLookupDone) {
            sComposeCanvasLookupDone = true;
            try {
                Method m = composeCanvas.getClass().getMethod("getInternalCanvas");
                m.setAccessible(true);
                sComposeGetInternalCanvasMethod = m;
                return (Canvas) m.invoke(composeCanvas);
            } catch (Throwable ignored) {}
            try {
                Field f = composeCanvas.getClass().getDeclaredField("_internalCanvas");
                f.setAccessible(true);
                sComposeInternalCanvasField = f;
                return (Canvas) f.get(composeCanvas);
            } catch (Throwable ignored) {}
            try {
                Field f = composeCanvas.getClass().getDeclaredField("internalCanvas");
                f.setAccessible(true);
                sComposeInternalCanvasField = f;
                return (Canvas) f.get(composeCanvas);
            } catch (Throwable ignored) {}
            for (Field f : composeCanvas.getClass().getDeclaredFields()) {
                if (Canvas.class.isAssignableFrom(f.getType())) {
                    try {
                        f.setAccessible(true);
                        sComposeInternalCanvasField = f;
                        return (Canvas) f.get(composeCanvas);
                    } catch (Throwable ignored) {}
                }
            }
        }
        return null;
    }

    private static volatile boolean sFrostedWidgetsHooked = false;
    private static final java.util.Set<Object> sFrostedProviders =
            Collections.synchronizedSet(Collections.newSetFromMap(new WeakHashMap<Object, Boolean>()));
    private static final java.util.Set<Drawable> sAllFrostedDrawables =
            Collections.synchronizedSet(Collections.newSetFromMap(new WeakHashMap<Drawable, Boolean>()));
    private static final java.util.Set<Drawable> sCustomBorderFrostedDrawables =
            Collections.synchronizedSet(Collections.newSetFromMap(new WeakHashMap<Drawable, Boolean>()));
    private static final java.util.Set<Drawable> sDrawerFrostedDrawables =
            Collections.synchronizedSet(Collections.newSetFromMap(new WeakHashMap<Drawable, Boolean>()));

    public static void registerDrawerFrostedDrawable(Drawable d) {
        if (d != null) sDrawerFrostedDrawables.add(d);
    }

    public static void registerNoBorderFrostedDrawable(Drawable d) {
        if (d != null) sCustomBorderFrostedDrawables.add(d);
    }
    private static final java.util.Map<Drawable, Float> sFrostedClipRadii =
            Collections.synchronizedMap(new WeakHashMap<Drawable, Float>());
    private static final java.util.Map<Drawable, HunBorderCache> sFrostedBorderCaches =
            Collections.synchronizedMap(new WeakHashMap<Drawable, HunBorderCache>());
    private static final java.util.Set<Class<?>> sHookedFrostedDrawableClasses =
            Collections.synchronizedSet(Collections.newSetFromMap(new WeakHashMap<Class<?>, Boolean>()));
    private static final java.util.Set<Class<?>> sHookedFrostedConfigClasses =
            Collections.synchronizedSet(Collections.newSetFromMap(new WeakHashMap<Class<?>, Boolean>()));
    private static final java.util.Set<ClassLoader> sInspectedWidgetClassLoaders =
            Collections.synchronizedSet(Collections.newSetFromMap(new WeakHashMap<ClassLoader, Boolean>()));
    private static final java.util.Map<Class<?>, Field> sFrostedClipRadiusFields =
            Collections.synchronizedMap(new WeakHashMap<Class<?>, Field>());
    private static final java.util.Map<Class<?>, Field> sFrostedContextFields =
            Collections.synchronizedMap(new WeakHashMap<Class<?>, Field>());

    private static Context getFrostedDrawableContext(Drawable d) {
        if (d == null) return sAppContext;
        Class<?> cls = d.getClass();
        Field f;
        synchronized (sFrostedContextFields) {
            if (sFrostedContextFields.containsKey(cls)) {
                f = sFrostedContextFields.get(cls);
            } else {
                f = HookUtils.findFieldSafe(cls, "context");
                sFrostedContextFields.put(cls, f);
            }
        }
        if (f != null) {
            try {
                Object val = f.get(d);
                if (val instanceof Context) return (Context) val;
            } catch (Throwable ignored) {}
        }
        return sAppContext;
    }
    private static final RectF sFrostedBorderRectF = new RectF();
    private static final Paint sFrostedMaterialTintPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    static {
        sFrostedMaterialTintPaint.setStyle(Paint.Style.FILL);
    }

    private static void drawFrostedMaterialOverlay(
            Canvas canvas, int left, int top, int right, int bottom,
            float cornerRadius, int alpha255, Context ctx, int opacityPct
    ) {
        if (canvas == null || alpha255 <= 0) return;
        int w = right - left;
        int h = bottom - top;
        if (w <= 4 || h <= 4) return;
        boolean isDark = ctx != null
                && (ctx.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)
                == Configuration.UI_MODE_NIGHT_YES;
        int matOverlay = GlassStyleConfig.getMaterialYouOverlayColor(ctx, isDark, opacityPct);
        if (matOverlay == 0) return;
        int ovA = Math.round(Color.alpha(matOverlay) * (alpha255 / 255f));
        if (ovA <= 0) return;
        float r = Math.min(cornerRadius, Math.min(w, h) * 0.5f);
        sFrostedBorderRectF.set(left, top, right, bottom);
        sFrostedMaterialTintPaint.setColor((matOverlay & 0x00FFFFFF) | (ovA << 24));
        canvas.drawRoundRect(sFrostedBorderRectF, r, r, sFrostedMaterialTintPaint);
    }

    private static void drawFrostedSpecularBorder(
            Canvas canvas, Drawable keyDrawable,
            int left, int top, int right, int bottom,
            float cornerRadius, int alpha255, Context ctx
    ) {
        if (canvas == null || alpha255 <= 0) return;
        int w = right - left;
        int h = bottom - top;
        if (w <= 4 || h <= 4) return;
        boolean isDark = ctx != null
                && (ctx.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)
                == Configuration.UI_MODE_NIGHT_YES;
        float density = (ctx != null && ctx.getResources() != null)
                ? ctx.getResources().getDisplayMetrics().density : 2.5f;
        float strokeW = Math.max(1.5f, 1.05f * density);
        float half = strokeW * 0.5f;
        float maxR = Math.min(w, h) * 0.5f;
        float r = Math.max(0f, Math.min(cornerRadius, maxR) - half);

        LinearGradient grad;
        if (keyDrawable != null) {
            HunBorderCache bc = sFrostedBorderCaches.get(keyDrawable);
            if (bc == null) {
                bc = new HunBorderCache();
                sFrostedBorderCaches.put(keyDrawable, bc);
            }
            if (bc.grad == null
                    || bc.l != left || bc.t != top
                    || bc.r != right || bc.b != bottom
                    || bc.dark != isDark) {
                int[] gradColors = isDark
                        ? GlassStyleConfig.HUN_BORDER_COLORS_DARK
                        : GlassStyleConfig.HUN_BORDER_COLORS_LIGHT;
                bc.grad = new LinearGradient(
                        left, top, right, bottom,
                        gradColors, GlassStyleConfig.BORDER_GRADIENT_STOPS, Shader.TileMode.CLAMP);
                bc.l = left;
                bc.t = top;
                bc.r = right;
                bc.b = bottom;
                bc.dark = isDark;
            }
            grad = bc.grad;
        } else {
            int[] gradColors = isDark
                    ? GlassStyleConfig.HUN_BORDER_COLORS_DARK
                    : GlassStyleConfig.HUN_BORDER_COLORS_LIGHT;
            grad = new LinearGradient(
                    left, top, right, bottom,
                    gradColors, GlassStyleConfig.BORDER_GRADIENT_STOPS, Shader.TileMode.CLAMP);
        }

        sFrostedBorderRectF.set(left + half, top + half, right - half, bottom - half);
        sHunBorderPaint.setShader(grad);
        sHunBorderPaint.setAlpha(alpha255);
        sHunBorderPaint.setStrokeWidth(strokeW);
        canvas.drawRoundRect(sFrostedBorderRectF, r, r, sHunBorderPaint);
    }

    /**
     * Hooks Nothing OS FrostedBackdropConfig, FrostedBackdropProvider, and FrostedBackdropDrawable
     * (in both Launcher and SystemUI) so Glass Customizer can adjust widget/icon/lockscreen
     * blur radius, opacity, and Material You tint live without rebooting.
     */
    private static synchronized void hookFrostedWidgets(ClassLoader cl) {
        if (sFrostedWidgetsHooked || cl == null) return;
        sFrostedWidgetsHooked = true;

        try {
            Class<?> provCls = cl.loadClass("com.nothing.cardhost.frosted.FrostedBackdropProvider");
            XposedBridge.hookAllConstructors(provCls, new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    if (param.thisObject != null) {
                        sFrostedProviders.add(param.thisObject);
                    }
                }
            });
            // Discover existing singleton instance regardless of R8 field renaming (instance / F)
            for (Field f : provCls.getDeclaredFields()) {
                if (java.lang.reflect.Modifier.isStatic(f.getModifiers()) && provCls.isAssignableFrom(f.getType())) {
                    try {
                        f.setAccessible(true);
                        Object inst = f.get(null);
                        if (inst != null) sFrostedProviders.add(inst);
                    } catch (Throwable ignored) {}
                }
            }
        } catch (Throwable ignored) {}

        hookFrostedBackdropDrawableClass(cl);

        // Hook LauncherCardWidgetHostView / FrostedCardWidgetHostView so each system widget's
        // own ClassLoader (com.nothing.weather, com.nothing.hearthstone, etc.) gets hooked too
        String[] hostClasses = new String[]{
                "com.nothing.launcher.card.LauncherCardWidgetHostView",
                "com.nothing.cardhost.FrostedCardWidgetHostView"
        };
        XC_MethodHook widgetChildHook = new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                if (param.args != null && param.args.length > 0 && param.args[0] instanceof View) {
                    inspectFrostedWidgetTree((View) param.args[0], 0);
                } else if (param.thisObject instanceof View) {
                    inspectFrostedWidgetTree((View) param.thisObject, 0);
                }
            }
        };
        for (String hostName : hostClasses) {
            try {
                Class<?> hostCls = cl.loadClass(hostName);
                XposedBridge.hookAllMethods(hostCls, "onViewAdded", widgetChildHook);
                XposedBridge.hookAllMethods(hostCls, "onAttachedToWindow", widgetChildHook);
                XposedBridge.hookAllMethods(hostCls, "updateAppWidget", widgetChildHook);
            } catch (Throwable ignored) {}
        }
    }

    private static void inspectFrostedWidgetTree(View v, int depth) {
        if (v == null || depth > 4) return;
        ClassLoader vcl = v.getClass().getClassLoader();
        if (vcl != null && vcl != View.class.getClassLoader()) {
            if (sInspectedWidgetClassLoaders.add(vcl)) {
                hookFrostedBackdropDrawableClass(vcl);
            }
        }
        Drawable bg = v.getBackground();
        if (bg != null) {
            ClassLoader bcl = bg.getClass().getClassLoader();
            if (bcl != null && bcl != Drawable.class.getClassLoader()) {
                if (sInspectedWidgetClassLoaders.add(bcl)) {
                    hookFrostedBackdropDrawableClass(bcl);
                }
            }
        }
        if (v instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) v;
            int n = Math.min(vg.getChildCount(), 12);
            for (int i = 0; i < n; i++) {
                inspectFrostedWidgetTree(vg.getChildAt(i), depth + 1);
            }
        }
    }

    private static void hookFrostedBackdropDrawableClass(ClassLoader cl) {
        if (cl == null) return;
        try {
            Class<?> cfgCls = cl.loadClass("com.nothing.commBase.frosted.contract.FrostedBackdropConfig");
            if (sHookedFrostedConfigClasses.add(cfgCls)) {
                XposedBridge.hookAllMethods(cfgCls, "getBlurRadius", new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        if (GlassStyleConfig.isCustomWidgetBlur()) {
                            param.setResult(GlassStyleConfig.sWidgetBlurRadiusF);
                        }
                    }
                });
            }
        } catch (Throwable ignored) {}

        try {
            Class<?> drwCls = cl.loadClass("com.nothing.commBase.frosted.stdview.FrostedBackdropDrawable");
            if (sHookedFrostedDrawableClasses.contains(drwCls)) return;

            // Hook buildColorFilter(FrostedBackdropConfig, int tintColor) — controls actual blurred glass tint & density!
            XposedBridge.hookAllMethods(drwCls, "buildColorFilter", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    if (param.args == null || param.args.length < 2 || !(param.args[1] instanceof Integer)) return;
                    boolean isDrawer = (param.thisObject instanceof Drawable)
                            && sDrawerFrostedDrawables.contains((Drawable) param.thisObject);
                    int opacityPct = isDrawer ? GlassStyleConfig.sDrawerOpacity : GlassStyleConfig.sWidgetOpacity;
                    boolean customTint = isDrawer
                            ? (opacityPct != BlurPrefs.DEFAULT_GLASS_OPACITY || BlurPrefs.GLASS_TINT_MATERIAL.equals(GlassStyleConfig.sTintMode))
                            : GlassStyleConfig.isCustomWidgetTint();
                    if (!customTint) return;
                    try {
                        Context ctx = sAppContext;
                        if (param.thisObject instanceof Drawable) {
                            Object ctxObj = XposedHelpers.getObjectField(param.thisObject, "context");
                            if (ctxObj instanceof Context) ctx = (Context) ctxObj;
                        }
                        boolean isDark = ctx != null
                                && (ctx.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)
                                == Configuration.UI_MODE_NIGHT_YES;
                        int origColor = (Integer) param.args[1];
                        param.args[1] = GlassStyleConfig.adjustTintColor(ctx, origColor, isDark, opacityPct);
                    } catch (Throwable ignored) {}
                }
            });

            XC_MethodHook tintHook = new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    if (!(param.thisObject instanceof Drawable)) return;
                    Drawable d = (Drawable) param.thisObject;
                    sAllFrostedDrawables.add(d);
                    boolean isDrawer = sDrawerFrostedDrawables.contains(d);
                    int opacityPct = isDrawer ? GlassStyleConfig.sDrawerOpacity : GlassStyleConfig.sWidgetOpacity;
                    boolean customTint = isDrawer
                            ? (opacityPct != BlurPrefs.DEFAULT_GLASS_OPACITY || BlurPrefs.GLASS_TINT_MATERIAL.equals(GlassStyleConfig.sTintMode))
                            : GlassStyleConfig.isCustomWidgetTint();
                    if (!customTint) return;
                    try {
                        Object ctxObj = XposedHelpers.getObjectField(d, "context");
                        Context ctx = (ctxObj instanceof Context) ? (Context) ctxObj : sAppContext;
                        boolean isDark = ctx != null
                                && (ctx.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)
                                == Configuration.UI_MODE_NIGHT_YES;
                        Object tpObj = XposedHelpers.getObjectField(d, "tintPaint");
                        if (tpObj instanceof Paint) {
                            Paint tp = (Paint) tpObj;
                            int adjusted = GlassStyleConfig.adjustTintColor(ctx, tp.getColor(), isDark, opacityPct);
                            tp.setColor(adjusted);
                        }
                    } catch (Throwable ignored) {}
                }
            };
            XposedBridge.hookAllConstructors(drwCls, tintHook);
            XposedBridge.hookAllMethods(drwCls, "onThemeChanged", tintHook);

            // Track clipRadius for specular border rendering on Widgets, Icons, Folders & Lockscreen shortcuts
            XposedBridge.hookAllMethods(drwCls, "setClipRadius", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    if (param.thisObject instanceof Drawable
                            && param.args != null && param.args.length > 0
                            && param.args[0] instanceof Number) {
                        sFrostedClipRadii.put((Drawable) param.thisObject, ((Number) param.args[0]).floatValue());
                    }
                }
            });

            // Draw Material You tint wash & directional specular glass border on FrostedBackdropDrawable
            XposedBridge.hookAllMethods(drwCls, "draw", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    if (!(param.thisObject instanceof Drawable)) return;
                    Drawable d = (Drawable) param.thisObject;
                    boolean isDrawer = sDrawerFrostedDrawables.contains(d);
                    boolean needTint = BlurPrefs.GLASS_TINT_MATERIAL.equals(GlassStyleConfig.sTintMode);
                    boolean needBorder = isDrawer ? GlassStyleConfig.sDrawerBorder : GlassStyleConfig.sWidgetBorder;
                    if (!needTint && !needBorder) return;
                    if (param.args == null || param.args.length == 0 || !(param.args[0] instanceof Canvas)) return;
                    if (sCustomBorderFrostedDrawables.contains(d)) return;
                    Canvas canvas = (Canvas) param.args[0];
                    Rect b = d.getBounds();
                    if (b == null || b.width() <= 4 || b.height() <= 4) return;
                    int alpha255 = d.getAlpha();
                    if (alpha255 <= 0) return;

                    Context ctx = getFrostedDrawableContext(d);

                    float cornerR = -1f;
                    Float tracked = sFrostedClipRadii.get(d);
                    if (tracked != null && tracked >= 0f) {
                        cornerR = tracked;
                    } else {
                        Class<?> cls = d.getClass();
                        Field f;
                        synchronized (sFrostedClipRadiusFields) {
                            if (sFrostedClipRadiusFields.containsKey(cls)) {
                                f = sFrostedClipRadiusFields.get(cls);
                            } else {
                                f = HookUtils.findFieldSafe(cls, "clipRadius");
                                sFrostedClipRadiusFields.put(cls, f);
                            }
                        }
                        if (f != null) {
                            try {
                                Object val = f.get(d);
                                if (val instanceof Number) cornerR = ((Number) val).floatValue();
                            } catch (Throwable ignored) {}
                        }
                    }
                    if (cornerR < 0f) {
                        float density = (ctx != null && ctx.getResources() != null)
                                ? ctx.getResources().getDisplayMetrics().density : 2.5f;
                        cornerR = Math.min(24f * density, Math.min(b.width(), b.height()) * 0.5f);
                    }
                    if (needTint) {
                        int opacityPct = isDrawer ? GlassStyleConfig.sDrawerOpacity : GlassStyleConfig.sWidgetOpacity;
                        drawFrostedMaterialOverlay(canvas, b.left, b.top, b.right, b.bottom, cornerR, alpha255, ctx, opacityPct);
                    }
                    if (needBorder) {
                        drawFrostedSpecularBorder(canvas, d, b.left, b.top, b.right, b.bottom, cornerR, alpha255, ctx);
                    }
                }
            });
            sHookedFrostedDrawableClasses.add(drwCls);
            Log.i(TAG, "Hooked FrostedBackdropDrawable in ClassLoader: " + cl);
        } catch (Throwable ignored) {}
    }

    private static void triggerProviderRebuild(Object prov) {
        if (prov == null) return;
        // 1. Try unobfuscated notifyBackdropSourceChanged (SystemUI)
        try {
            XposedHelpers.callMethod(prov, "notifyBackdropSourceChanged");
            return;
        } catch (Throwable ignored) {}
        // 2. R8-proof fallback (Launcher): invoke wallpaperChangeReceiver.onReceive(ctx, ACTION_WALLPAPER_CHANGED)
        try {
            BroadcastReceiver rx = null;
            Context ctx = sAppContext;
            for (Field f : prov.getClass().getDeclaredFields()) {
                f.setAccessible(true);
                if (BroadcastReceiver.class.isAssignableFrom(f.getType())) {
                    Object val = f.get(prov);
                    if (val instanceof BroadcastReceiver) rx = (BroadcastReceiver) val;
                } else if (Context.class.isAssignableFrom(f.getType())) {
                    Object val = f.get(prov);
                    if (val instanceof Context) ctx = (Context) val;
                }
            }
            if (rx != null && ctx != null) {
                rx.onReceive(ctx, new Intent(Intent.ACTION_WALLPAPER_CHANGED));
            }
        } catch (Throwable ignored) {}
    }

    private static void refreshWidgetFrostedBackdrops(boolean rebuildBitmap) {
        if (rebuildBitmap) {
            if (backdropProvider != null) {
                sFrostedProviders.add(backdropProvider);
            }
            // Also re-scan static singleton in case provider was created after hook
            synchronized (sFrostedProviders) {
                for (Object prov : sFrostedProviders) {
                    triggerProviderRebuild(prov);
                }
            }
        }
        synchronized (sAllFrostedDrawables) {
            for (Drawable d : sAllFrostedDrawables) {
                if (d == null) continue;
                try {
                    XposedHelpers.callMethod(d, "onThemeChanged");
                    d.invalidateSelf();
                } catch (Throwable ignored) {}
            }
        }
    }

    // =========================================================================
    // NOTHING LAUNCHER (RECENTS / OVERVIEW) FROSTED GLASS BLUR
    // =========================================================================

    private static synchronized void initLauncher(ClassLoader cl) {
        if (cl == null || sLauncherInitialized || sLauncherInitializing) return;
        try {
            cl.loadClass("com.android.quickstep.views.ClearAllButton");
        } catch (Throwable ignored) {
            return;
        }
        sLauncherInitializing = true;
        try {

        // 1. Initialize BackgroundBlurDrawable & LucentColorUtils reflection in com.nothing.launcher
        ensureBlurReflection(cl);
        hookFrostedWidgets(cl);
        try {
            Class<?> lucentCls = cl.loadClass("com.nothing.commBase.lucent.LucentColorUtils");
            sLucentColorUtilsInstance = XposedHelpers.getStaticObjectField(lucentCls, "INSTANCE");
            sGetLucentColorMethod = lucentCls.getMethod("getLucentColor", Context.class, String.class);
            sGetLucentColorMethod.setAccessible(true);
        } catch (Throwable ignored) {}

        // 2. Hook ClearAllButton ("Очистить все" pill)
        try {
            final Class<?> clearAllCls = cl.loadClass("com.android.quickstep.views.ClearAllButton");
            XC_MethodHook clearAllHook = new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) throws Throwable {
                    if (param.thisObject instanceof View) {
                        final View v = (View) param.thisObject;
                        v.setBackgroundTintList(null);
                        attachRecentsFrosted(v, true, 0f, RecentsFrostedDrawable.KIND_CLEAR_ALL);
                        v.post(new Runnable() {
                            @Override
                            public void run() {
                                v.setBackgroundTintList(null);
                                attachRecentsFrosted(v, true, 0f, RecentsFrostedDrawable.KIND_CLEAR_ALL);
                            }
                        });
                    }
                }
            };
            try { XposedBridge.hookAllConstructors(clearAllCls, clearAllHook); } catch (Throwable ignored) {}
            for (Method m : clearAllCls.getDeclaredMethods()) {
                String mn = m.getName();
                if (mn.equals("onLayout") || mn.equals("onRecentsViewScroll") || mn.equals("updateAlpha")
                        || mn.equals("setContentAlpha") || mn.equals("setVisibility") || mn.equals("onAttachedToWindow")
                        || mn.equals("onFinishInflate") || mn.equals("onDraw") || mn.startsWith("update")) {
                    try {
                        m.setAccessible(true);
                        XposedBridge.hookMethod(m, new XC_MethodHook() {
                            @Override
                            protected void afterHookedMethod(MethodHookParam param) throws Throwable {
                                if (param.thisObject instanceof View) {
                                    View v = (View) param.thisObject;
                                    if (!(v.getBackground() instanceof RecentsFrostedDrawable)) {
                                        v.setBackgroundTintList(null);
                                        attachRecentsFrosted(v, true, 0f, RecentsFrostedDrawable.KIND_CLEAR_ALL);
                                    } else if (!Boolean.TRUE.equals(v.getTag(TAG_KEY_RECENTS_PREDRAW))) {
                                        ensureRecentsPreDraw(v);
                                    }
                                }
                            }
                        });
                    } catch (Throwable ignored) {}
                }
            }
            // Also hook LauncherRecentsView.onFinishInflate to catch ClearAllButton right after XML inflation
            // and onGestureAnimationEnd to switch LiveTileView -> TaskThumbnailView snapshot for bug-free 4x RenderNode blur
            try {
                Class<?> rvCls = cl.loadClass("com.android.quickstep.views.RecentsView");
                XposedBridge.hookAllMethods(rvCls, "onFinishInflate", new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) throws Throwable {
                        if (param.thisObject instanceof View) {
                            View rv = (View) param.thisObject;
                            Context ctx = rv.getContext();
                            if (ctx != null) {
                                int cid = ctx.getResources().getIdentifier("clear_all", "id", ctx.getPackageName());
                                if (cid != 0) {
                                    View ca = rv.findViewById(cid);
                                    if (ca != null) {
                                        ca.setBackgroundTintList(null);
                                        attachRecentsFrosted(ca, true, 0f, RecentsFrostedDrawable.KIND_CLEAR_ALL);
                                    }
                                }
                            }
                        }
                    }
                });
                XposedBridge.hookAllMethods(rvCls, "onGestureAnimationEnd", new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) throws Throwable {
                        if (!(sPrefRecentsPill || sPrefRecentsMenu) || !(param.thisObject instanceof View)) return;
                        final View rv = (View) param.thisObject;
                        rv.post(new Runnable() {
                            @Override
                            public void run() {
                                try {
                                    XposedHelpers.callMethod(rv, "switchToScreenshot", new Runnable() {
                                        @Override
                                        public void run() {
                                            synchronized (sRecentsStyledViews) {
                                                for (View v : sRecentsStyledViews) {
                                                    if (v != null && v.isAttachedToWindow()) {
                                                        v.invalidate();
                                                    }
                                                }
                                            }
                                        }
                                    });
                                } catch (Throwable ignored) {}
                            }
                        });
                    }
                });
            } catch (Throwable ignored) {}
            // Note: ClearAllButton inherits setBackground/setBackgroundDrawable from View; late overwrites
            // are caught without a global View hook by ensureRecentsPreDraw and ClearAllButton lifecycle hooks.
            Log.i(TAG, "Hooked ClearAllButton for Recents frosted glass blur!");
        } catch (Throwable t) {
            Log.e(TAG, "ClearAllButton hook check: " + t.getMessage());
        }

        // 3. Hook IconAppChipView (Top app pill "[ ▶ YouTube ^ ]")
        try {
            Class<?> chipCls = cl.loadClass("com.android.quickstep.views.IconAppChipView");
            XC_MethodHook chipHook = new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) throws Throwable {
                    if (param.thisObject instanceof View) {
                        View chip = (View) param.thisObject;
                        attachRecentsFrosted(chip, true, 0f, RecentsFrostedDrawable.KIND_PILL);
                        // Remove solid opaque circle behind the expand chevron arrow so it blends seamlessly with frosted glass
                        if (sPrefRecentsPill) {
                            try {
                                Context ctx = chip.getContext();
                                if (ctx != null) {
                                    int arrowId = ctx.getResources().getIdentifier("icon_arrow", "id", ctx.getPackageName());
                                    if (arrowId != 0) {
                                        View arrow = chip.findViewById(arrowId);
                                        if (arrow != null && arrow.getBackground() != null) {
                                            arrow.setBackground(null);
                                        }
                                    }
                                }
                            } catch (Throwable ignored) {}
                        }
                    }
                }
            };
            try { XposedBridge.hookAllMethods(chipCls, "onFinishInflate", chipHook); } catch (Throwable ignored) {}
            try { XposedBridge.hookAllMethods(chipCls, "onAttachedToWindow", chipHook); } catch (Throwable ignored) {}
            try { XposedBridge.hookAllMethods(chipCls, "reset", chipHook); } catch (Throwable ignored) {}
            try { XposedBridge.hookAllMethods(chipCls, "setBackground", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) throws Throwable {
                    if (param.args.length > 0 && !(param.args[0] instanceof RecentsFrostedDrawable) && param.thisObject instanceof View) {
                        View v = (View) param.thisObject;
                        RecentsFrostedDrawable rfd = getOrCreateRecentsFrosted(v, true, 0f, param.args[0] instanceof Drawable ? (Drawable) param.args[0] : null, RecentsFrostedDrawable.KIND_PILL);
                        param.args[0] = rfd;
                    }
                }
            }); } catch (Throwable ignored) {}
            Log.i(TAG, "Hooked IconAppChipView for Recents frosted glass blur!");
        } catch (Throwable t) {
            Log.e(TAG, "IconAppChipView hook check: " + t.getMessage());
        }

        // 4. Hook TaskMenuView & TaskMenuViewWithArrow (Dropdown menu under top app pill)
        String[] menuClasses = {
                "com.android.quickstep.views.TaskMenuView",
                "com.android.quickstep.views.TaskMenuViewWithArrow"
        };
        for (String clsName : menuClasses) {
            try {
                Class<?> menuCls = cl.loadClass(clsName);
                XC_MethodHook menuHook = new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) throws Throwable {
                        if (param.thisObject instanceof View) {
                            styleTaskMenuView((View) param.thisObject);
                        }
                    }
                };
                try { XposedBridge.hookAllMethods(menuCls, "onFinishInflate", menuHook); } catch (Throwable ignored) {}
                try { XposedBridge.hookAllMethods(menuCls, "onAttachedToWindow", new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) throws Throwable {
                        if (param.thisObject instanceof View) {
                            View mv = (View) param.thisObject;
                            sOpenTaskMenuViews.add(mv);
                            styleTaskMenuView(mv);
                            clearTaskCardDimForMenu(mv);
                        }
                    }
                }); } catch (Throwable ignored) {}
                try { XposedBridge.hookAllMethods(menuCls, "onDetachedFromWindow", new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) throws Throwable {
                        if (param.thisObject instanceof View) {
                            sOpenTaskMenuViews.remove((View) param.thisObject);
                        }
                    }
                }); } catch (Throwable ignored) {}
                try { XposedBridge.hookAllMethods(menuCls, "populateAndShowForTask", new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) throws Throwable {
                        if (param.thisObject instanceof View) {
                            styleTaskMenuView((View) param.thisObject);
                        }
                    }
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) throws Throwable {
                        if (param.thisObject instanceof View) {
                            styleTaskMenuView((View) param.thisObject);
                        }
                    }
                }); } catch (Throwable ignored) {}
                try { XposedBridge.hookAllMethods(menuCls, "addMenuOption", menuHook); } catch (Throwable ignored) {}
                try { XposedBridge.hookAllMethods(menuCls, "addMenuOptions", menuHook); } catch (Throwable ignored) {}
                try { XposedBridge.hookAllMethods(menuCls, "animateOpenOrClosed", new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) throws Throwable {
                        if (param.thisObject instanceof View) {
                            View mv = (View) param.thisObject;
                            styleTaskMenuView(mv);
                            clearTaskCardDimForMenu(mv);
                        }
                    }
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) throws Throwable {
                        if (param.thisObject instanceof View) {
                            View mv = (View) param.thisObject;
                            styleTaskMenuView(mv);
                            clearTaskCardDimForMenu(mv);
                        }
                    }
                }); } catch (Throwable ignored) {}
                Log.i(TAG, "Hooked " + clsName + " for Recents frosted glass blur!");
            } catch (Throwable ignored) {}
        }

        // 5. Suppress card dimming when TaskMenuView opens & invalidate shared RenderNode on thumbnail recycle/state update
        try {
            Class<?> thumbCls = cl.loadClass("com.android.quickstep.task.thumbnail.TaskThumbnailView");
            XposedBridge.hookAllMethods(thumbCls, "updateMenuOpenProgress", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) throws Throwable {
                    if (sPrefRecentsNoMenuDim && param.args.length > 0 && param.args[0] instanceof Float) {
                        param.args[0] = 0.0f;
                    }
                }
            });
            XC_MethodHook invalidateSnapCache = new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) throws Throwable {
                    if (param.thisObject instanceof View) {
                        View sv = (View) param.thisObject;
                        Object tag = sv.getTag(TAG_KEY_SNAPSHOT_BLUR_NODE);
                        if (tag instanceof SnapshotBlurCache) {
                            SnapshotBlurCache c = (SnapshotBlurCache) tag;
                            if (c.node != null && Build.VERSION.SDK_INT >= 29) {
                                c.node.discardDisplayList();
                            }
                        }
                        // Immediately invalidate sibling IconAppChipView so top pill gets blur on Frame 0 when snapshot arrives
                        View tv = findAncestorTaskView(sv);
                        if (tv != null && sv.getContext() != null) {
                            try {
                                int iconId = sv.getContext().getResources().getIdentifier("icon", "id", sv.getContext().getPackageName());
                                if (iconId != 0) {
                                    View chip = tv.findViewById(iconId);
                                    if (chip != null) chip.invalidate();
                                }
                            } catch (Throwable ignored) {}
                        }
                    }
                }
            };
            try { XposedBridge.hookAllMethods(thumbCls, "onRecycle", invalidateSnapCache); } catch (Throwable ignored) {}
            try { XposedBridge.hookAllMethods(thumbCls, "setState", invalidateSnapCache); } catch (Throwable ignored) {}
            try { XposedBridge.hookAllMethods(thumbCls, "drawSnapshot", invalidateSnapCache); } catch (Throwable ignored) {}
            try { XposedBridge.hookAllMethods(thumbCls, "setImageMatrix", invalidateSnapCache); } catch (Throwable ignored) {}
            Log.i(TAG, "Hooked TaskThumbnailView.updateMenuOpenProgress & snapshot cache invalidation!");
        } catch (Throwable ignored) {}
        sLauncherInitialized = true;
        } finally {
            sLauncherInitializing = false;
        }
    }

    private static final java.util.Set<View> sOpenTaskMenuViews =
            java.util.Collections.newSetFromMap(new java.util.WeakHashMap<View, Boolean>());

    private static void clearScrimInView(View root) {
        if (root == null) return;
        Context ctx = root.getContext();
        if (ctx == null) return;
        try {
            int scrimId = ctx.getResources().getIdentifier("task_thumbnail_scrim", "id", ctx.getPackageName());
            if (scrimId != 0) {
                View scrim = root.findViewById(scrimId);
                if (scrim != null && scrim.getAlpha() > 0f) {
                    scrim.setAlpha(0f);
                }
            }
        } catch (Throwable ignored) {}
    }

    private static void clearTaskCardDimForMenu(View menuView) {
        if (!sPrefRecentsNoMenuDim || menuView == null) return;
        View tv = resolveTaskViewForMenu(menuView);
        if (tv == null) tv = findOverlappingTaskView(menuView);
        if (tv != null) {
            clearScrimInView(tv);
            try {
                XposedHelpers.callMethod(tv, "setColorTint", 0.0f, 0);
            } catch (Throwable ignored) {}
        }
    }

    private static View resolveTaskViewForMenu(View menuView) {
        if (menuView == null) return null;
        // Direct Kotlin getter in Android 15–17 TaskMenuView
        try {
            Object tv = XposedHelpers.callMethod(menuView, "getTaskView");
            if (tv instanceof View) return (View) tv;
        } catch (Throwable ignored) {}
        try {
            Object tc = XposedHelpers.callMethod(menuView, "getTaskContainer");
            if (tc != null) {
                Object tv = XposedHelpers.callMethod(tc, "getTaskView");
                if (tv instanceof View) return (View) tv;
            }
        } catch (Throwable ignored) {}
        try {
            Object tv = XposedHelpers.getObjectField(menuView, "mTaskView");
            if (tv instanceof View) return (View) tv;
        } catch (Throwable ignored) {}
        try {
            Object tc = XposedHelpers.getObjectField(menuView, "mTaskContainer");
            if (tc != null) {
                Object tv = XposedHelpers.callMethod(tc, "getTaskView");
                if (tv instanceof View) return (View) tv;
            }
        } catch (Throwable ignored) {}
        return null;
    }

    private static View findOverlappingTaskView(View host) {
        if (host == null) return null;
        View root = host.getRootView();
        if (!(root instanceof ViewGroup)) return null;
        int[] hostLoc = new int[2];
        host.getLocationInWindow(hostLoc);
        int hL = hostLoc[0];
        int hT = hostLoc[1];
        int hR = hL + host.getWidth();
        int hB = hT + host.getHeight();
        if (hR <= hL || hB <= hT) return null;
        View[] best = new View[1];
        long[] bestArea = new long[1];
        int[] tmpLoc = new int[2];
        findOverlappingTaskViewRec((ViewGroup) root, hL, hT, hR, hB, tmpLoc, best, bestArea);
        return best[0];
    }

    private static void findOverlappingTaskViewRec(ViewGroup vg, int hL, int hT, int hR, int hB,
                                                   int[] tmpLoc, View[] best, long[] bestArea) {
        int n = vg.getChildCount();
        for (int i = 0; i < n; i++) {
            View child = vg.getChildAt(i);
            if (child == null || child.getVisibility() != View.VISIBLE) continue;
            if (child.getClass().getName().contains("TaskView")) {
                child.getLocationInWindow(tmpLoc);
                int cL = tmpLoc[0];
                int cT = tmpLoc[1];
                int cR = cL + Math.round(child.getWidth() * child.getScaleX());
                int cB = cT + Math.round(child.getHeight() * child.getScaleY());
                int oW = Math.min(hR, cR) - Math.max(hL, cL);
                int oH = Math.min(hB, cB) - Math.max(hT, cT);
                if (oW > 0 && oH > 0) {
                    long area = (long) oW * (long) oH;
                    if (area > bestArea[0]) {
                        bestArea[0] = area;
                        best[0] = child;
                    }
                }
            } else if (child instanceof ViewGroup) {
                findOverlappingTaskViewRec((ViewGroup) child, hL, hT, hR, hB, tmpLoc, best, bestArea);
            }
        }
    }

    private static View findAncestorTaskView(View v) {
        ViewParent p = (v != null) ? v.getParent() : null;
        while (p instanceof View) {
            if (p.getClass().getName().contains("TaskView")) {
                return (View) p;
            }
            p = p.getParent();
        }
        return null;
    }

    private static void styleTaskMenuView(View menuView) {
        if (menuView == null) return;
        Context ctx = menuView.getContext();
        if (ctx == null) return;
        if (!sPrefRecentsMenu) return;
        float density = ctx.getResources().getDisplayMetrics().density;
        float cardRadius = 24.0f * density;
        try {
            if (!sTaskCornerRadiusResolved) {
                try {
                    Class<?> tcrCls = Class.forName("com.android.quickstep.util.TaskCornerRadius", false, ctx.getClassLoader());
                    Method m = tcrCls.getMethod("get", Context.class);
                    m.setAccessible(true);
                    sTaskCornerRadiusGetMethod = m;
                    sTaskCornerRadiusResolved = true;
                } catch (ClassNotFoundException cnfe) {
                    sTaskCornerRadiusResolved = true;
                } catch (Throwable ignored) {}
            }
            if (sTaskCornerRadiusGetMethod != null) {
                Object rObj = sTaskCornerRadiusGetMethod.invoke(null, ctx);
                if (rObj instanceof Float && ((Float) rObj) > 0f) {
                    cardRadius = (Float) rObj;
                }
            }
        } catch (Throwable ignored) {}

        View optionLayout = null;
        try {
            Object ol = XposedHelpers.callMethod(menuView, "getOptionLayout");
            if (ol instanceof View) optionLayout = (View) ol;
        } catch (Throwable ignored) {}
        if (optionLayout == null) {
            try {
                Object ol = XposedHelpers.getObjectField(menuView, "mOptionLayout");
                if (ol instanceof View) optionLayout = (View) ol;
            } catch (Throwable ignored) {}
        }
        if (optionLayout == null) {
            try {
                int id = ctx.getResources().getIdentifier("menu_option_layout", "id", ctx.getPackageName());
                if (id != 0) optionLayout = menuView.findViewById(id);
            } catch (Throwable ignored) {}
        }

        // Attach frosted glass directly to outer TaskMenuView so RoundedRectRevealOutlineProvider
        // clips the glass cleanly on every reveal frame without double-scaling optionLayout into a square.
        attachRecentsFrosted(menuView, false, cardRadius, RecentsFrostedDrawable.KIND_MENU);
        menuView.setClipToOutline(true);
        Drawable bgCheck = menuView.getBackground();
        if (bgCheck instanceof RecentsFrostedDrawable) {
            View tv = resolveTaskViewForMenu(menuView);
            if (tv != null) {
                ((RecentsFrostedDrawable) bgCheck).setTaskView(tv);
            }
        }

        // Clear any background on inner optionLayout / ScrollView so there is no double plate or square flash
        if (optionLayout != null && optionLayout != menuView) {
            if (optionLayout.getBackground() != null) {
                optionLayout.setBackground(null);
            }
            ViewParent opParent = optionLayout.getParent();
            if (opParent instanceof View && opParent != menuView && ((View) opParent).getBackground() != null) {
                ((View) opParent).setBackground(null);
            }
        }

        // Strip opaque plates from individual option rows inside mOptionLayout while keeping RippleDrawable touch feedback
        View rowsContainer = (optionLayout != null) ? optionLayout : menuView;
        if (rowsContainer instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) rowsContainer;
            int count = vg.getChildCount();
            for (int i = 0; i < count; i++) {
                View child = vg.getChildAt(i);
                if (child == null) continue;
                Drawable bg = child.getBackground();
                if (bg != null && !(bg instanceof RecentsFrostedDrawable)) {
                    if (bg instanceof android.graphics.drawable.RippleDrawable) {
                        android.graphics.drawable.RippleDrawable rd = (android.graphics.drawable.RippleDrawable) bg.mutate();
                        int layers = rd.getNumberOfLayers();
                        for (int li = 0; li < layers; li++) {
                            if (rd.getId(li) != android.R.id.mask) {
                                Drawable layer = rd.getDrawable(li);
                                if (layer != null) layer.setAlpha(0);
                            }
                        }
                        child.setBackground(rd);
                    } else {
                        child.setBackground(null);
                    }
                }
            }
        }
    }

    private static Drawable stripOpaqueRippleContent(android.graphics.drawable.RippleDrawable rd) {
        if (rd == null) return null;
        try {
            android.graphics.drawable.RippleDrawable mutated = (android.graphics.drawable.RippleDrawable) rd.mutate();
            int layers = mutated.getNumberOfLayers();
            for (int li = 0; li < layers; li++) {
                if (mutated.getId(li) != android.R.id.mask) {
                    Drawable layer = mutated.getDrawable(li);
                    if (layer != null) layer.setAlpha(0);
                }
            }
            return mutated;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static RecentsFrostedDrawable getOrCreateRecentsFrosted(View v, boolean isPill, float fixedRadiusPx, Drawable origBg, int kind) {
        if (v != null && v.getContext() != null) {
            ensurePrefsReceiverRegistered(v.getContext());
        }
        Object existing = v.getTag(TAG_KEY_RECENTS_FROSTED);
        if (existing instanceof RecentsFrostedDrawable) {
            RecentsFrostedDrawable rfd = (RecentsFrostedDrawable) existing;
            rfd.setShapeConfig(isPill, fixedRadiusPx, kind);
            synchronized (sRecentsStyledViews) { sRecentsStyledViews.add(v); }
            return rfd;
        }
        Drawable stockCopy = null;
        boolean canMutateOrigForRipple = false;
        if (origBg != null) {
            try {
                Drawable.ConstantState cs = origBg.getConstantState();
                if (cs != null) {
                    stockCopy = cs.newDrawable(v.getResources());
                    canMutateOrigForRipple = true;
                } else {
                    stockCopy = origBg;
                }
            } catch (Throwable ignored) {
                stockCopy = origBg;
            }
        }
        Drawable ripple = null;
        if (canMutateOrigForRipple) {
            if (origBg instanceof android.graphics.drawable.RippleDrawable) {
                ripple = stripOpaqueRippleContent((android.graphics.drawable.RippleDrawable) origBg);
            } else if (origBg instanceof LayerDrawable) {
                LayerDrawable ld = (LayerDrawable) origBg;
                for (int i = 0; i < ld.getNumberOfLayers(); i++) {
                    Drawable l = ld.getDrawable(i);
                    if (l instanceof android.graphics.drawable.RippleDrawable) {
                        ripple = stripOpaqueRippleContent((android.graphics.drawable.RippleDrawable) l);
                        break;
                    }
                }
            }
        }
        RecentsFrostedDrawable rfd = new RecentsFrostedDrawable(v, isPill, fixedRadiusPx, ripple, stockCopy, kind);
        v.setTag(TAG_KEY_RECENTS_FROSTED, rfd);
        synchronized (sRecentsStyledViews) { sRecentsStyledViews.add(v); }
        ensureRecentsPreDraw(v);
        return rfd;
    }

    private static void attachRecentsFrosted(View v, boolean isPill, float fixedRadiusPx, int kind) {
        if (v == null) return;
        Drawable cur = v.getBackground();
        if (cur instanceof RecentsFrostedDrawable) {
            ((RecentsFrostedDrawable) cur).setShapeConfig(isPill, fixedRadiusPx, kind);
            synchronized (sRecentsStyledViews) { sRecentsStyledViews.add(v); }
            ensureRecentsPreDraw(v);
            return;
        }
        RecentsFrostedDrawable rfd = getOrCreateRecentsFrosted(v, isPill, fixedRadiusPx, cur, kind);
        v.setBackground(rfd);
        v.invalidate();
    }

    private static void ensureRecentsPreDraw(final View v) {
        if (v == null || Boolean.TRUE.equals(v.getTag(TAG_KEY_RECENTS_PREDRAW))) return;
        final ViewTreeObserver initialVto = v.getViewTreeObserver();
        if (initialVto == null || !initialVto.isAlive()) return;
        v.setTag(TAG_KEY_RECENTS_PREDRAW, Boolean.TRUE);
        final WeakReference<View> ref = new WeakReference<>(v);
        final int[] loc = new int[2];
        final ViewTreeObserver.OnPreDrawListener listener = new ViewTreeObserver.OnPreDrawListener() {
            private int mLastX = Integer.MIN_VALUE;
            private int mLastY = Integer.MIN_VALUE;
            private int mLastW = -1;
            private int mLastH = -1;
            private int mLastChipR = -1;
            private int mLastChipB = -1;
            private boolean mWasVisible = false;

            @Override
            public boolean onPreDraw() {
                View target = ref.get();
                if (target == null) {
                    if (initialVto.isAlive()) initialVto.removeOnPreDrawListener(this);
                    return true;
                }
                Drawable bg = target.getBackground();
                RecentsFrostedDrawable rfd = (bg instanceof RecentsFrostedDrawable) ? (RecentsFrostedDrawable) bg : null;
                if (rfd == null) {
                    Object tagRfd = target.getTag(TAG_KEY_RECENTS_FROSTED);
                    if (tagRfd instanceof RecentsFrostedDrawable && ((RecentsFrostedDrawable) tagRfd).isClearAllKind()) {
                        rfd = (RecentsFrostedDrawable) tagRfd;
                        target.setBackgroundTintList(null);
                        target.setBackground(rfd);
                    }
                }

                // Compute effective visibility & alpha (including all parent containers + on-screen check)
                // so BackgroundBlurDrawable NEVER gets stuck when ClearAllButton / pill / menu hides or fades out!
                float effAlpha = 0f;
                int w = target.getWidth();
                int h = target.getHeight();
                if (target.isAttachedToWindow() && target.isShown() && w > 0 && h > 0) {
                    target.getLocationOnScreen(loc);
                    int screenW = target.getResources().getDisplayMetrics().widthPixels;
                    int screenH = target.getResources().getDisplayMetrics().heightPixels;
                    boolean onScreen = (loc[0] + w > 0 && loc[0] < screenW && loc[1] + h > 0 && loc[1] < screenH);
                    if (onScreen) {
                        effAlpha = target.getAlpha();
                        ViewParent p = target.getParent();
                        while (p instanceof View && effAlpha > 0.01f) {
                            effAlpha *= ((View) p).getAlpha();
                            p = p.getParent();
                        }
                    }
                }

                boolean forceInvalidate = false;
                if (rfd != null) {
                    if (rfd.isClearAllKind()) {
                        rfd.syncWindowBlurAlpha(effAlpha);
                        if (effAlpha <= 0.01f) {
                            mWasVisible = false;
                            return true;
                        }
                        if (!mWasVisible) {
                            mWasVisible = true;
                            forceInvalidate = true;
                        }
                    } else if (!target.isAttachedToWindow() || !target.isShown()) {
                        rfd.syncWindowBlurAlpha(0f);
                        rfd.hideWindowBlur();
                        return true;
                    } else {
                        rfd.syncWindowBlurAlpha(effAlpha);
                    }
                } else if (effAlpha <= 0.01f) {
                    return true;
                }

                int chipR = -1;
                int chipB = -1;
                if (rfd != null && rfd.isPillKind()) {
                    Rect cr = RecentsFrostedDrawable.getChipBgRect(target);
                    if (cr != null) {
                        chipR = cr.right;
                        chipB = cr.bottom;
                    }
                }

                if (forceInvalidate || loc[0] != mLastX || loc[1] != mLastY || w != mLastW || h != mLastH
                        || chipR != mLastChipR || chipB != mLastChipB) {
                    mLastX = loc[0];
                    mLastY = loc[1];
                    mLastW = w;
                    mLastH = h;
                    mLastChipR = chipR;
                    mLastChipB = chipB;
                    target.invalidate();
                }
                return true;
            }
        };
        initialVto.addOnPreDrawListener(listener);
        v.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
            @Override
            public void onViewAttachedToWindow(View view) {
                ViewTreeObserver curVto = view.getViewTreeObserver();
                if (curVto != null && curVto.isAlive()) {
                    curVto.removeOnPreDrawListener(listener);
                    curVto.addOnPreDrawListener(listener);
                }
                Drawable bg = view.getBackground();
                if (bg instanceof RecentsFrostedDrawable) {
                    RecentsFrostedDrawable rfd = (RecentsFrostedDrawable) bg;
                    rfd.prewarmWindowBlur(view);
                    if (rfd.isClearAllKind()) {
                        rfd.syncWindowBlurAlpha(view.getAlpha());
                    }
                }
                view.invalidate();
            }
            @Override
            public void onViewDetachedFromWindow(View view) {
                ViewTreeObserver curVto = view.getViewTreeObserver();
                if (curVto != null && curVto.isAlive()) {
                    curVto.removeOnPreDrawListener(listener);
                }
                if (initialVto.isAlive()) {
                    initialVto.removeOnPreDrawListener(listener);
                }
                Drawable bg = view.getBackground();
                if (bg instanceof RecentsFrostedDrawable) {
                    ((RecentsFrostedDrawable) bg).hideWindowBlur();
                }
            }
        });
        GlassStyleConfig.disableForceDark(v);
        if (v.isAttachedToWindow()) {
            Drawable bg = v.getBackground();
            if (bg instanceof RecentsFrostedDrawable) {
                ((RecentsFrostedDrawable) bg).prewarmWindowBlur(v);
            }
        }
    }

    private static final float SNAPSHOT_BLUR_DOWNSCALE = GlassStyleConfig.SNAPSHOT_BLUR_DOWNSCALE;
    private static final float SNAPSHOT_BLUR_UPSCALE = GlassStyleConfig.SNAPSHOT_BLUR_UPSCALE;
    private static final int[] sRecentsBorderColorsDark = GlassStyleConfig.RECENTS_BORDER_COLORS_DARK;
    private static final int[] sRecentsBorderColorsLight = GlassStyleConfig.RECENTS_BORDER_COLORS_LIGHT;
    private static final float[] sRecentsBorderStops = GlassStyleConfig.BORDER_GRADIENT_STOPS;

    private static void syncTaskMenuRevealAnimator(final View menuView, final boolean closing) {
        if (menuView == null) return;
        try {
            View optionLayout = null;
            try {
                Object ol = XposedHelpers.callMethod(menuView, "getOptionLayout");
                if (ol instanceof View) optionLayout = (View) ol;
            } catch (Throwable ignored) {}
            final View target = (optionLayout != null) ? optionLayout : menuView;
            Drawable bg = target.getBackground();
            if (!(bg instanceof RecentsFrostedDrawable)) return;
            final RecentsFrostedDrawable rfd = (RecentsFrostedDrawable) bg;

            Object animObj = null;
            try { animObj = XposedHelpers.getObjectField(menuView, "revealAnimator"); } catch (Throwable ignored) {}
            if (animObj instanceof ValueAnimator) {
                ValueAnimator va = (ValueAnimator) animObj;
                final boolean[] closingBox;
                synchronized (sHookedRevealAnimators) {
                    boolean[] existing = sHookedRevealAnimators.get(va);
                    if (existing != null) {
                        existing[0] = closing;
                        return;
                    }
                    closingBox = new boolean[]{closing};
                    sHookedRevealAnimators.put(va, closingBox);
                }
                final android.graphics.Outline tmpOutline = new android.graphics.Outline();
                final Rect tmpRect = new Rect();
                va.addUpdateListener(new ValueAnimator.AnimatorUpdateListener() {
                    @Override
                    public void onAnimationUpdate(ValueAnimator animation) {
                        try {
                            int relBottom = -1;
                            android.view.ViewOutlineProvider vop = menuView.getOutlineProvider();
                            if (vop != null && Build.VERSION.SDK_INT >= 24) {
                                tmpOutline.setEmpty();
                                vop.getOutline(menuView, tmpOutline);
                                if (tmpOutline.getRect(tmpRect) && tmpRect.width() > 0) {
                                    relBottom = tmpRect.bottom - target.getTop();
                                }
                            }
                            if (relBottom < 0 && target.getHeight() > 0) {
                                float frac = animation.getAnimatedFraction();
                                float revealFrac = closingBox[0] ? (1.0f - frac) : frac;
                                relBottom = Math.round(target.getHeight() * revealFrac);
                            }
                            if (relBottom >= 0) {
                                rfd.setRevealBottom(Math.max(0, relBottom));
                                target.invalidate();
                            }
                        } catch (Throwable ignored) {}
                    }
                });
                va.addListener(new android.animation.AnimatorListenerAdapter() {
                    @Override
                    public void onAnimationEnd(android.animation.Animator animation) {
                        boolean isClosing = closingBox[0];
                        rfd.setRevealBottom(isClosing ? 0 : -1);
                        if (isClosing) {
                            rfd.hideWindowBlur();
                        }
                        target.invalidate();
                    }
                });
            }
        } catch (Throwable ignored) {}
    }

    private static final class SnapshotBlurCache {
        RenderNode node;
        int w;
        int h;
        float blurPx;
        boolean dark;
        long lastRecordedUptime;
    }

    private static RenderNode getOrRecordSnapshotBlurNode(View snapshotView, float blurPx, boolean isDark) {
        if (snapshotView == null || Build.VERSION.SDK_INT < 31) return null;
        int sw = snapshotView.getWidth();
        int sh = snapshotView.getHeight();
        if (sw <= 0 || sh <= 0) return null;
        // 4x downscaled GPU RenderNode (~64x faster Gaussian blur, full snapshot height so tall TaskMenuView is never clipped)
        int nodeW = Math.max(1, Math.round(sw * SNAPSHOT_BLUR_DOWNSCALE));
        int nodeH = Math.max(1, Math.round(sh * SNAPSHOT_BLUR_DOWNSCALE));
        float scaledBlurPx = Math.max(1.0f, blurPx * SNAPSHOT_BLUR_DOWNSCALE);

        Object tag = snapshotView.getTag(TAG_KEY_SNAPSHOT_BLUR_NODE);
        SnapshotBlurCache cache = (tag instanceof SnapshotBlurCache) ? (SnapshotBlurCache) tag : null;
        if (cache == null) {
            cache = new SnapshotBlurCache();
            cache.node = new RenderNode("RecentsSharedCardBlur");
            snapshotView.setTag(TAG_KEY_SNAPSHOT_BLUR_NODE, cache);
        }

        boolean needConfig = (cache.w != nodeW || cache.h != nodeH || Math.abs(cache.blurPx - scaledBlurPx) > 0.25f);
        if (needConfig) {
            cache.node.setPosition(0, 0, nodeW, nodeH);
            cache.node.setRenderEffect(GlassStyleConfig.createRecentsBlurEffect(scaledBlurPx));
            cache.node.setAlpha(1.0f);
            cache.w = nodeW;
            cache.h = nodeH;
            cache.blurPx = scaledBlurPx;
        }

        if (needConfig || cache.dark != isDark || !cache.node.hasDisplayList()) {
            Canvas rc = cache.node.beginRecording(nodeW, nodeH);
            rc.save();
            rc.drawColor(isDark ? 0xFF1A1A1A : 0xFFF2F2F2);
            rc.scale(SNAPSHOT_BLUR_DOWNSCALE, SNAPSHOT_BLUR_DOWNSCALE);
            snapshotView.draw(rc);
            rc.restore();
            cache.node.endRecording();
            cache.dark = isDark;
            cache.lastRecordedUptime = android.os.SystemClock.uptimeMillis();
        }
        return cache.node;
    }

    /**
     * Hybrid Live Frosted Glass drawable for Recents pills & dropdown menu (1:1 HUN visual style):
     * - Over background app snapshots (TaskThumbnailView): shared GPU RenderNode + RenderEffect.createBlurEffect
     *   recorded ONCE in snapshotView's coordinate space and replayed at 120Hz with zero re-recording during
     *   pill expand / menu reveal animations!
     * - Over LiveTileView (active playing app/video) or ClearAllButton (wallpaper):
     *   Hardware SurfaceFlinger BackgroundBlurDrawable blurs the live window/wallpaper behind Launcher!
     * - Overlaid with authentic Nothing OS Lucent tint + AGSL micro-grain + directional specular gradient border.
     * Extends GradientDrawable so any Launcher/Quickstep cast to GradientDrawable stays 100% crash-safe.
     */
    private static class RecentsFrostedDrawable extends GradientDrawable {
        static final int KIND_PILL = 1;
        static final int KIND_MENU = 2;
        static final int KIND_CLEAR_ALL = 3;

        private final WeakReference<View> mHostRef;
        private WeakReference<View> mTaskViewRef;
        private WeakReference<View> mCachedSnapshotRef;
        private WeakReference<View> mCachedLiveTileRef;
        private boolean mIsPill;
        private float mFixedRadiusPx;
        private int mKind;
        private final Drawable mRipple;
        private final Drawable mStockBg;
        private Drawable mBlurDrawable;
        private RenderNode mBlurNode;
        private int mLastRecW = -1, mLastRecH = -1;
        private float mLastBlurPx = -1f;
        private boolean mLastRecDark = false;
        private int mLastSnapId = 0;
        private boolean mHasRecorded = false;
        private boolean mLastUsedWindowBlur = true;
        private int mLastWinBlurR = -1;
        private float mLastWinCornerR = -1f;
        private int mRevealBottom = -1;
        private float mEffAlpha = 1.0f;
        private final android.graphics.Matrix mTmpMatrix = new android.graphics.Matrix();
        private final float[] mCurMatrixVals = new float[9];
        private final float[] mLastMatrixVals = new float[9];
        private final RectF mRectF = new RectF();
        private final Path mPath = new Path();
        private int mPathL = Integer.MIN_VALUE, mPathT = Integer.MIN_VALUE, mPathR = Integer.MIN_VALUE, mPathB = Integer.MIN_VALUE;
        private float mPathRadius = -1f;

        private void updateCachedPath(int l, int t, int r, int b, float radius) {
            if (l != mPathL || t != mPathT || r != mPathR || b != mPathB || Math.abs(radius - mPathRadius) > 0.1f) {
                mRectF.set(l, t, r, b);
                mPath.reset();
                mPath.addRoundRect(mRectF, radius, radius, Path.Direction.CW);
                mPathL = l;
                mPathT = t;
                mPathR = r;
                mPathB = b;
                mPathRadius = radius;
            }
        }
        private final Paint mTintPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint mGlassPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint mBorderPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private LinearGradient mBorderGrad = null;
        private int mGradW = -1, mGradH = -1;
        private boolean mGradDark = false;
        private int mIdSnapshot = -1;
        private int mIdLiveTile = -1;
        private boolean mIdsResolved = false;
        private int mLastWinAlpha = -1;
        private boolean mLastWinVisible = false;
        private static Field sChipBgRectField = null;
        private static boolean sChipBgRectChecked = false;
        private static Field sThumbShaderField = null;
        private static boolean sThumbShaderChecked = false;
        private static Field sBitmapShaderBitmapField = null;
        private static boolean sBitmapShaderBitmapChecked = false;
        private static final java.util.WeakHashMap<Object, float[]> sSnapshotLumaCache = new java.util.WeakHashMap<>();
        private static final java.util.Set<Object> sSnapshotLumaPending =
                java.util.Collections.newSetFromMap(new java.util.WeakHashMap<Object, Boolean>());
        private static java.util.concurrent.ExecutorService sLumaExecutor = null;
        private static volatile float sCachedWallpaperLuma = -1f;
        private static volatile long sCachedWallpaperLumaTs = 0L;

        private Object mLastLumaKey = null;
        private int mLastLumaTintColor = Integer.MIN_VALUE;
        private String mLastLumaTintMode = null;
        private Boolean mLastAdaptiveDarkBg = null;

        private static synchronized java.util.concurrent.ExecutorService getLumaExecutor() {
            if (sLumaExecutor == null) {
                sLumaExecutor = java.util.concurrent.Executors.newSingleThreadExecutor(new java.util.concurrent.ThreadFactory() {
                    @Override
                    public Thread newThread(Runnable r) {
                        Thread t = new Thread(r, "NothingLayer-Luma");
                        t.setDaemon(true);
                        return t;
                    }
                });
            }
            return sLumaExecutor;
        }

        private static android.graphics.Bitmap extractSnapshotBitmap(View snapshot) {
            if (snapshot == null) return null;
            if (!hasThumbnailShader(snapshot) || sThumbShaderField == null) return null;
            try {
                Object shader = sThumbShaderField.get(snapshot);
                if (!(shader instanceof android.graphics.BitmapShader)) return null;
                if (!sBitmapShaderBitmapChecked) {
                    sBitmapShaderBitmapChecked = true;
                    Class<?> c = shader.getClass();
                    while (c != null && c != Object.class) {
                        for (String fn : new String[]{"mBitmap", "bitmap"}) {
                            try {
                                Field f = c.getDeclaredField(fn);
                                f.setAccessible(true);
                                sBitmapShaderBitmapField = f;
                                break;
                            } catch (NoSuchFieldException ignored) {}
                        }
                        if (sBitmapShaderBitmapField != null) break;
                        c = c.getSuperclass();
                    }
                }
                if (sBitmapShaderBitmapField != null) {
                    Object b = sBitmapShaderBitmapField.get(shader);
                    if (b instanceof android.graphics.Bitmap && !((android.graphics.Bitmap) b).isRecycled()) {
                        return (android.graphics.Bitmap) b;
                    }
                }
            } catch (Throwable ignored) {}
            return null;
        }

        private static float[] sampleBitmapBandLuminances(android.graphics.Bitmap bmp) {
            int bw = bmp.getWidth();
            int bh = bmp.getHeight();
            if (bw <= 0 || bh <= 0) return new float[]{0.5f, 0.5f};
            // Index 0: top pill region (x: 12..60%, y: 3..11%)
            // Index 1: dropdown menu region (x: 10..64%, y: 14..41%)
            float pillSum = 0f;
            int pillCount = 0;
            for (int yi = 0; yi < 3; yi++) {
                int y = Math.min(bh - 1, Math.max(0, Math.round(bh * (0.03f + yi * 0.04f))));
                for (int xi = 0; xi < 4; xi++) {
                    int x = Math.min(bw - 1, Math.max(0, Math.round(bw * (0.12f + xi * 0.16f))));
                    int px = bmp.getPixel(x, y);
                    pillSum += (0.2126f * Color.red(px) + 0.7152f * Color.green(px) + 0.0722f * Color.blue(px)) / 255.0f;
                    pillCount++;
                }
            }
            float menuSum = 0f;
            int menuCount = 0;
            for (int yi = 0; yi < 4; yi++) {
                int y = Math.min(bh - 1, Math.max(0, Math.round(bh * (0.14f + yi * 0.09f))));
                for (int xi = 0; xi < 4; xi++) {
                    int x = Math.min(bw - 1, Math.max(0, Math.round(bw * (0.10f + xi * 0.18f))));
                    int px = bmp.getPixel(x, y);
                    menuSum += (0.2126f * Color.red(px) + 0.7152f * Color.green(px) + 0.0722f * Color.blue(px)) / 255.0f;
                    menuCount++;
                }
            }
            return new float[]{
                    pillCount > 0 ? (pillSum / pillCount) : 0.5f,
                    menuCount > 0 ? (menuSum / menuCount) : 0.5f
            };
        }

        private static float getWallpaperLuminance(Context ctx) {
            long now = android.os.SystemClock.uptimeMillis();
            if (sCachedWallpaperLuma >= 0f && (now - sCachedWallpaperLumaTs) < 5000L) {
                return sCachedWallpaperLuma;
            }
            float luma = 0.35f;
            try {
                if (ctx != null && Build.VERSION.SDK_INT >= 27) {
                    android.app.WallpaperManager wm = android.app.WallpaperManager.getInstance(ctx);
                    if (wm != null) {
                        android.app.WallpaperColors wc = wm.getWallpaperColors(android.app.WallpaperManager.FLAG_SYSTEM);
                        if (wc != null) {
                            if (Build.VERSION.SDK_INT >= 31) {
                                int hints = wc.getColorHints();
                                luma = ((hints & android.app.WallpaperColors.HINT_SUPPORTS_DARK_TEXT) != 0) ? 0.82f : 0.18f;
                            } else {
                                Color primary = wc.getPrimaryColor();
                                if (primary != null) {
                                    luma = 0.2126f * primary.red() + 0.7152f * primary.green() + 0.0722f * primary.blue();
                                }
                            }
                        }
                    }
                }
            } catch (Throwable ignored) {}
            sCachedWallpaperLuma = luma;
            sCachedWallpaperLumaTs = now;
            return luma;
        }

        private void updateAdaptiveForeground(final View host, final View snapshotView, final int frostedColor, final boolean isDarkTheme) {
            if (host == null) return;
            final Context ctx = host.getContext();
            if (ctx == null) return;

            if (mKind == KIND_CLEAR_ALL) {
                float rawLuma = getWallpaperLuminance(ctx);
                applyAdaptiveColorIfNeeded(host, ctx, rawLuma, frostedColor, false);
                return;
            }

            if (snapshotView == null) {
                float rawLuma = isDarkTheme ? 0.15f : 0.85f;
                applyAdaptiveColorIfNeeded(host, ctx, rawLuma, frostedColor, false);
                return;
            }

            final android.graphics.Bitmap bmp = extractSnapshotBitmap(snapshotView);
            if (bmp == null) return;

            float[] cached;
            synchronized (sSnapshotLumaCache) {
                cached = sSnapshotLumaCache.get(bmp);
            }
            if (cached != null) {
                float rawLuma = (mKind == KIND_MENU) ? cached[1] : cached[0];
                boolean keyChanged = (mLastLumaKey != bmp);
                if (keyChanged || mLastLumaTintColor != frostedColor
                        || !GlassStyleConfig.sTintMode.equals(mLastLumaTintMode)) {
                    mLastLumaKey = bmp;
                    mLastLumaTintColor = frostedColor;
                    mLastLumaTintMode = GlassStyleConfig.sTintMode;
                    applyAdaptiveColorIfNeeded(host, ctx, rawLuma, frostedColor, keyChanged);
                }
                return;
            }

            if (Build.VERSION.SDK_INT < 26 || bmp.getConfig() != android.graphics.Bitmap.Config.HARDWARE) {
                try {
                    float[] lumas = sampleBitmapBandLuminances(bmp);
                    synchronized (sSnapshotLumaCache) {
                        sSnapshotLumaCache.put(bmp, lumas);
                    }
                    mLastLumaKey = bmp;
                    mLastLumaTintColor = frostedColor;
                    mLastLumaTintMode = GlassStyleConfig.sTintMode;
                    applyAdaptiveColorIfNeeded(host, ctx, (mKind == KIND_MENU) ? lumas[1] : lumas[0], frostedColor, true);
                } catch (Throwable ignored) {}
                return;
            }

            // Hardware bitmap: sample once off the UI thread and cache by Bitmap identity
            synchronized (sSnapshotLumaPending) {
                if (!sSnapshotLumaPending.add(bmp)) return;
            }
            final WeakReference<View> hostRef = new WeakReference<>(host);
            getLumaExecutor().execute(new Runnable() {
                @Override
                public void run() {
                    android.graphics.Bitmap sw = null;
                    try {
                        if (bmp.isRecycled()) return;
                        sw = bmp.copy(android.graphics.Bitmap.Config.ARGB_8888, false);
                        if (sw == null) return;
                        final float[] lumas = sampleBitmapBandLuminances(sw);
                        synchronized (sSnapshotLumaCache) {
                            sSnapshotLumaCache.put(bmp, lumas);
                        }
                        final View h = hostRef.get();
                        if (h != null && h.isAttachedToWindow()) {
                            h.post(new Runnable() {
                                @Override
                                public void run() {
                                    Context c = h.getContext();
                                    if (c != null) {
                                        mLastLumaKey = bmp;
                                        mLastLumaTintColor = frostedColor;
                                        mLastLumaTintMode = GlassStyleConfig.sTintMode;
                                        applyAdaptiveColorIfNeeded(h, c, (mKind == KIND_MENU) ? lumas[1] : lumas[0], frostedColor, true);
                                    }
                                }
                            });
                        }
                    } catch (Throwable ignored) {
                    } finally {
                        if (sw != null && !sw.isRecycled()) {
                            try { sw.recycle(); } catch (Throwable ignored) {}
                        }
                        synchronized (sSnapshotLumaPending) {
                            sSnapshotLumaPending.remove(bmp);
                        }
                    }
                }
            });
        }

        private int mLastAppliedFgColor = 0;
        private static int sRecentsArrowId = -1;

        private void applyAdaptiveColorIfNeeded(View host, Context ctx, float rawLuma, int frostedColor, boolean forceReapply) {
            float effLuma = GlassStyleConfig.blendLuminanceWithTint(rawLuma, frostedColor);
            boolean isDarkBg;
            if (mLastAdaptiveDarkBg != null) {
                // Hysteresis to prevent flicker on mid-gray surfaces
                isDarkBg = mLastAdaptiveDarkBg ? (effLuma < 0.52f) : (effLuma < 0.45f);
            } else {
                isDarkBg = (effLuma < 0.48f);
            }
            int fgColor = GlassStyleConfig.getAdaptiveForegroundColor(ctx, isDarkBg);
            if ((mKind == KIND_CLEAR_ALL || !forceReapply)
                    && mLastAdaptiveDarkBg != null && mLastAdaptiveDarkBg.booleanValue() == isDarkBg
                    && mLastAppliedFgColor == fgColor) {
                return;
            }
            mLastAdaptiveDarkBg = isDarkBg;
            mLastAppliedFgColor = fgColor;
            applyAdaptiveForegroundToView(host, mKind, fgColor);
        }

        private static void applyAdaptiveForegroundToView(View host, int kind, int fgColor) {
            if (host == null) return;
            try {
                if (kind == KIND_CLEAR_ALL) {
                    if (host instanceof android.widget.TextView) {
                        android.widget.TextView tv = (android.widget.TextView) host;
                        if (tv.getCurrentTextColor() != fgColor) {
                            tv.setTextColor(fgColor);
                        }
                    }
                    return;
                }
                if (kind == KIND_PILL && host instanceof ViewGroup) {
                    if (sRecentsArrowId < 0) {
                        Context ctx = host.getContext();
                        sRecentsArrowId = (ctx != null)
                                ? ctx.getResources().getIdentifier("icon_arrow", "id", ctx.getPackageName())
                                : 0;
                    }
                    tintRecentsSubtree((ViewGroup) host, fgColor, sRecentsArrowId, true);
                    return;
                }
                if (kind == KIND_MENU && host instanceof ViewGroup) {
                    tintRecentsSubtree((ViewGroup) host, fgColor, 0, false);
                }
            } catch (Throwable ignored) {}
        }

        private static void tintRecentsSubtree(ViewGroup vg, int fgColor, int onlyImageViewId, boolean skipAppIcon) {
            int n = vg.getChildCount();
            android.content.res.ColorStateList csl = android.content.res.ColorStateList.valueOf(fgColor);
            for (int i = 0; i < n; i++) {
                View child = vg.getChildAt(i);
                if (child == null) continue;
                if (child instanceof android.widget.TextView) {
                    android.widget.TextView tv = (android.widget.TextView) child;
                    if (tv.getCurrentTextColor() != fgColor) {
                        tv.setTextColor(fgColor);
                    }
                    for (Drawable d : tv.getCompoundDrawables()) {
                        if (d != null) {
                            try { d.mutate().setTint(fgColor); } catch (Throwable ignored) {}
                        }
                    }
                    for (Drawable d : tv.getCompoundDrawablesRelative()) {
                        if (d != null) {
                            try { d.mutate().setTint(fgColor); } catch (Throwable ignored) {}
                        }
                    }
                } else if (child instanceof android.widget.ImageView) {
                    boolean matchArrow = (onlyImageViewId != 0 && child.getId() == onlyImageViewId);
                    if (!matchArrow && skipAppIcon && child.getId() != View.NO_ID) {
                        try {
                            String entry = child.getResources().getResourceEntryName(child.getId());
                            if (entry != null && (entry.contains("arrow") || entry.contains("chevron"))) {
                                matchArrow = true;
                            }
                        } catch (Throwable ignored) {}
                    }
                    if (!skipAppIcon || matchArrow) {
                        android.widget.ImageView iv = (android.widget.ImageView) child;
                        iv.setImageTintList(csl);
                        iv.setColorFilter(fgColor, android.graphics.PorterDuff.Mode.SRC_IN);
                    }
                } else if (child instanceof ViewGroup) {
                    tintRecentsSubtree((ViewGroup) child, fgColor, onlyImageViewId, skipAppIcon);
                } else {
                    // Launcher3 TaskMenuView SystemShortcut icons (and some chevron views) are plain Views with icon in background.
                    // Only tint plain Views whose resource id explicitly identifies an icon/shortcut/arrow/chevron
                    // and whose background is non-stateful (never tint ripples, dividers, or generic views).
                    boolean matchPlainIcon = (onlyImageViewId != 0 && child.getId() == onlyImageViewId);
                    if (!matchPlainIcon && child.getId() != View.NO_ID) {
                        try {
                            String entry = child.getResources().getResourceEntryName(child.getId());
                            if (entry != null) {
                                String lower = entry.toLowerCase(java.util.Locale.US);
                                if (lower.contains("icon") || lower.contains("shortcut")
                                        || lower.contains("arrow") || lower.contains("chevron")) {
                                    matchPlainIcon = true;
                                }
                            }
                        } catch (Throwable ignored) {}
                    }
                    if (matchPlainIcon) {
                        Drawable bg = child.getBackground();
                        if (bg != null && !bg.isStateful()
                                && !(bg instanceof RecentsFrostedDrawable)
                                && !(bg instanceof android.graphics.drawable.ColorDrawable)) {
                            try {
                                child.setBackgroundTintList(csl);
                                bg.mutate().setTint(fgColor);
                            } catch (Throwable ignored) {}
                        }
                    }
                }
            }
        }

        private static boolean hasThumbnailShader(View snapshot) {
            if (snapshot == null) return false;
            if (!sThumbShaderChecked) {
                sThumbShaderChecked = true;
                try {
                    Class<?> c = snapshot.getClass();
                    while (c != null && c != Object.class && c != View.class) {
                        try {
                            Field f = c.getDeclaredField("thumbnailShader");
                            f.setAccessible(true);
                            sThumbShaderField = f;
                            break;
                        } catch (NoSuchFieldException ignored) {}
                        c = c.getSuperclass();
                    }
                } catch (Throwable ignored) {}
            }
            if (sThumbShaderField != null) {
                try {
                    return sThumbShaderField.get(snapshot) != null;
                } catch (Throwable ignored) {}
            }
            return false;
        }

        private static Rect getChipBgRect(View host) {
            if (!sChipBgRectChecked) {
                sChipBgRectChecked = true;
                try {
                    Class<?> c = host.getClass();
                    while (c != null && c != Object.class && c != View.class) {
                        try {
                            Field f = c.getDeclaredField("backgroundRelativeLtrLocation");
                            f.setAccessible(true);
                            sChipBgRectField = f;
                            break;
                        } catch (NoSuchFieldException ignored) {}
                        c = c.getSuperclass();
                    }
                } catch (Throwable ignored) {}
            }
            if (sChipBgRectField != null) {
                try {
                    Object val = sChipBgRectField.get(host);
                    if (val instanceof Rect) {
                        Rect r = (Rect) val;
                        if (r.width() > 0 && r.height() > 0) return r;
                    }
                } catch (Throwable ignored) {}
            }
            return null;
        }

        RecentsFrostedDrawable(View host, boolean isPill, float fixedRadiusPx, Drawable ripple, Drawable stockBg, int kind) {
            super();
            mHostRef = new WeakReference<>(host);
            mIsPill = isPill;
            mFixedRadiusPx = fixedRadiusPx;
            mRipple = ripple;
            mStockBg = stockBg;
            mKind = kind;
            mTintPaint.setStyle(Paint.Style.FILL);
            mGlassPaint.setStyle(Paint.Style.FILL);
            mBorderPaint.setStyle(Paint.Style.STROKE);
        }

        void setShapeConfig(boolean isPill, float fixedRadiusPx, int kind) {
            mIsPill = isPill;
            mFixedRadiusPx = fixedRadiusPx;
            mKind = kind;
        }

        @Override
        public void getOutline(android.graphics.Outline outline) {
            Rect b = getBounds();
            if (mKind == KIND_PILL) {
                View host = mHostRef.get();
                if (host != null) {
                    Rect chipRect = getChipBgRect(host);
                    if (chipRect != null) b = chipRect;
                }
            }
            int w = b.width();
            int h = b.height();
            if (w > 0 && h > 0) {
                float r = mIsPill ? (Math.min(w, h) / 2.0f) : Math.min(mFixedRadiusPx, Math.min(w, h) / 2.0f);
                outline.setRoundRect(b, r);
                outline.setAlpha(getAlpha() / 255f);
            } else {
                super.getOutline(outline);
            }
        }

        private boolean isBlurEnabled() {
            if (mKind == KIND_PILL) return sPrefRecentsPill;
            if (mKind == KIND_MENU) return sPrefRecentsMenu;
            if (mKind == KIND_CLEAR_ALL) return sPrefRecentsClearAll;
            return true;
        }

        void setTaskView(View taskView) {
            if (taskView != null) {
                View prev = (mTaskViewRef != null) ? mTaskViewRef.get() : null;
                if (prev != taskView) {
                    mTaskViewRef = new WeakReference<>(taskView);
                    mCachedSnapshotRef = null;
                    mCachedLiveTileRef = null;
                    mHasRecorded = false;
                }
            }
        }

        void setRevealBottom(int revealBottom) {
            mRevealBottom = revealBottom;
        }

        void prewarmWindowBlur(View host) {
            // Only ClearAllButton uses SurfaceFlinger BackgroundBlurDrawable
            if (mKind != KIND_CLEAR_ALL || host == null || mBlurDrawable != null || !isBlurEnabled()) return;
            Context ctx = host.getContext();
            if (ctx == null) return;
            ensureBlurReflection(ctx.getClassLoader());
            if (sCreateBackgroundBlurDrawableMethod == null || sGetViewRootImplMethod == null) return;
            Object vri = null;
            try { vri = sGetViewRootImplMethod.invoke(host); } catch (Throwable ignored) {}
            if (vri == null && host.getRootView() != null) {
                try { vri = sGetViewRootImplMethod.invoke(host.getRootView()); } catch (Throwable ignored) {}
            }
            if (vri != null) {
                try {
                    Object created = sCreateBackgroundBlurDrawableMethod.invoke(vri);
                    if (created instanceof Drawable) {
                        mBlurDrawable = (Drawable) created;
                        float density = ctx.getResources().getDisplayMetrics().density;
                        int blurR = Math.round(26.0f * density);
                        if (sSetBlurRadiusMethod != null) {
                            try {
                                sSetBlurRadiusMethod.invoke(mBlurDrawable, blurR);
                                mLastWinBlurR = blurR;
                            } catch (Throwable ignored) { mLastWinBlurR = -1; }
                        } else {
                            mLastWinBlurR = -1;
                        }
                        mLastWinCornerR = -1f;
                        mBlurDrawable.setAlpha(0);
                        mBlurDrawable.setVisible(false, false);
                    }
                } catch (Throwable ignored) {}
            }
        }

        boolean isPillKind() {
            return mKind == KIND_PILL;
        }

        boolean isClearAllKind() {
            return mKind == KIND_CLEAR_ALL;
        }

        void syncWindowBlurAlpha(float effAlpha) {
            mEffAlpha = effAlpha;
            if (mBlurDrawable == null) return;
            if (!isBlurEnabled() || effAlpha <= 0.01f || !mLastUsedWindowBlur) {
                hideWindowBlur();
                return;
            }
            int a255 = Math.max(0, Math.min(255, Math.round(effAlpha * getAlpha())));
            if (a255 <= 0) {
                hideWindowBlur();
            } else if (a255 != mLastWinAlpha || !mLastWinVisible) {
                mLastWinAlpha = a255;
                mLastWinVisible = true;
                mBlurDrawable.setAlpha(a255);
                mBlurDrawable.setVisible(true, false);
            }
        }

        boolean needsPositionInvalidation() {
            return mLastUsedWindowBlur || mKind == KIND_CLEAR_ALL;
        }

        @Override
        public Drawable mutate() {
            return this;
        }

        private View findVisibleSnapshotView(View host, Context ctx) {
            View tv = (mTaskViewRef != null) ? mTaskViewRef.get() : null;
            if (tv == null || !tv.isAttachedToWindow()) {
                tv = findAncestorTaskView(host);
                if (tv == null && !mIsPill) {
                    tv = findOverlappingTaskView(host);
                }
                mCachedSnapshotRef = null;
                mCachedLiveTileRef = null;
                if (tv != null) mTaskViewRef = new WeakReference<>(tv);
            }
            if (tv == null) return null;
            if (!mIdsResolved) {
                mIdsResolved = true;
                mIdSnapshot = ctx.getResources().getIdentifier("snapshot", "id", ctx.getPackageName());
                mIdLiveTile = ctx.getResources().getIdentifier("task_thumbnail_live_tile", "id", ctx.getPackageName());
            }
            if (mIdSnapshot <= 0) return null;
            View snapshot = (mCachedSnapshotRef != null) ? mCachedSnapshotRef.get() : null;
            if (snapshot == null || !snapshot.isAttachedToWindow()) {
                snapshot = tv.findViewById(mIdSnapshot);
                if (snapshot != null) mCachedSnapshotRef = new WeakReference<>(snapshot);
            }
            if (snapshot == null
                    || snapshot.getVisibility() != View.VISIBLE
                    || snapshot.getWidth() <= 0 || snapshot.getHeight() <= 0) {
                return null;
            }
            if (mIdLiveTile > 0) {
                View liveTile = (mCachedLiveTileRef != null) ? mCachedLiveTileRef.get() : null;
                if (liveTile == null || !liveTile.isAttachedToWindow()) {
                    liveTile = tv.findViewById(mIdLiveTile);
                    if (liveTile != null) mCachedLiveTileRef = new WeakReference<>(liveTile);
                }
                if (liveTile != null && liveTile.getVisibility() == View.VISIBLE && !hasThumbnailShader(snapshot)) {
                    return null;
                }
            }
            return snapshot;
        }

        private void hideWindowBlur() {
            if (mBlurDrawable != null && (mLastWinVisible || mLastWinAlpha != 0)) {
                mLastWinAlpha = 0;
                mLastWinVisible = false;
                mBlurDrawable.setAlpha(0);
                mBlurDrawable.setVisible(false, false);
            }
        }

        private void discardNode() {
            if (mBlurNode != null && Build.VERSION.SDK_INT >= 29) {
                mBlurNode.discardDisplayList();
            }
            mHasRecorded = false;
        }

        @Override
        public void draw(Canvas canvas) {
            View host = mHostRef.get();
            if (host == null) return;
            Rect b = getBounds();
            if (mKind == KIND_PILL) {
                Rect chipRect = getChipBgRect(host);
                if (chipRect != null) {
                    b = chipRect;
                }
            }
            int w = b.width();
            int h = b.height();
            if (w <= 0 || h <= 0) {
                hideWindowBlur();
                return;
            }

            if (mKind == KIND_CLEAR_ALL && mEffAlpha <= 0.01f && host.isShown() && host.getAlpha() > 0.01f) {
                float computed = host.getAlpha();
                ViewParent p = host.getParent();
                while (p instanceof View && computed > 0.01f) {
                    computed *= ((View) p).getAlpha();
                    p = p.getParent();
                }
                if (computed > 0.01f) {
                    mEffAlpha = computed;
                }
            }

            int alpha255 = getAlpha();
            float combinedAlpha = (alpha255 / 255f) * Math.max(0f, Math.min(1f, mEffAlpha));
            int effAlpha255 = Math.max(0, Math.min(255, Math.round(combinedAlpha * 255f)));
            if (effAlpha255 <= 0 || !host.isShown()) {
                hideWindowBlur();
                return;
            }

            Context ctx = host.getContext();
            if (ctx == null) return;
            float density = ctx.getResources().getDisplayMetrics().density;
            int uiMode = ctx.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK;
            boolean isDark = (uiMode == Configuration.UI_MODE_NIGHT_YES);
            float radius = mIsPill ? (Math.min(w, h) / 2.0f) : Math.min(mFixedRadiusPx, Math.min(w, h) / 2.0f);

            // Live toggle OFF: hide blur and render original stock background immediately
            if (!isBlurEnabled()) {
                hideWindowBlur();
                discardNode();
                if (mStockBg != null) {
                    mStockBg.setBounds(b.left, b.top, b.right, b.bottom);
                    mStockBg.setAlpha(alpha255);
                    mStockBg.draw(canvas);
                } else {
                    mRectF.set(b.left, b.top, b.right, b.bottom);
                    mPath.reset();
                    mPath.addRoundRect(mRectF, radius, radius, Path.Direction.CW);
                    int stockSolid = isDark ? 0xFF2B2B2E : 0xFFF5F5F7;
                    mTintPaint.setColor((stockSolid & 0x00FFFFFF) | (alpha255 << 24));
                    canvas.drawPath(mPath, mTintPaint);
                }
                return;
            }

            // 1. Live blur layer:
            //    (A) 4x downscaled shared GPU RenderNode of actual app snapshot (dynamic blur, 2ms GPU,
            //        automatically clipped 1:1 by HWUI Outline/revealAnimator from Frame 0!)
            //    (B) SurfaceFlinger BackgroundBlurDrawable (for LiveTileView active app & ClearAllButton over wallpaper)
            View snapshotView = findVisibleSnapshotView(host, ctx);
            boolean drewInWindowBlur = false;
            if (snapshotView != null && Build.VERSION.SDK_INT >= 31 && canvas.isHardwareAccelerated()) {
                try {
                    if (!mIsPill && sPrefRecentsNoMenuDim) {
                        clearScrimInView(snapshotView);
                    }
                    hideWindowBlur();
                    float blurPx = GlassStyleConfig.sRecentsBlurDp * density;
                    RenderNode sharedNode = getOrRecordSnapshotBlurNode(snapshotView, blurPx, isDark);
                    if (sharedNode != null) {
                        updateCachedPath(b.left, b.top, b.right, b.bottom, radius);

                        int outerSave = canvas.save();
                        try {
                            canvas.clipPath(mPath);

                            mTmpMatrix.reset();
                            snapshotView.transformMatrixToGlobal(mTmpMatrix);
                            host.transformMatrixToLocal(mTmpMatrix);

                            int saveCount = (combinedAlpha < 0.99f)
                                    ? canvas.saveLayerAlpha(b.left, b.top, b.right, b.bottom, effAlpha255)
                                    : canvas.save();
                            canvas.concat(mTmpMatrix);
                            canvas.scale(SNAPSHOT_BLUR_UPSCALE, SNAPSHOT_BLUR_UPSCALE);
                            canvas.drawRenderNode(sharedNode);
                            canvas.restoreToCount(saveCount);

                            // 2. Authentic Nothing OS Lucent frosted tint
                            int frostedColor = GlassStyleConfig.adjustTintColor(ctx, getFrostedBackdropColor(ctx, isDark), isDark, GlassStyleConfig.sRecentsOpacity);
                            updateAdaptiveForeground(host, snapshotView, frostedColor, isDark);
                            int tintA = Math.round(Color.alpha(frostedColor) * combinedAlpha);
                            if (tintA > 0) {
                                mTintPaint.setColor((frostedColor & 0x00FFFFFF) | (tintA << 24));
                                canvas.drawPath(mPath, mTintPaint);
                            }

                            // 3. AGSL Frosted Glass micro-grain & subtle top specular sheen
                            if (Build.VERSION.SDK_INT >= 33 && combinedAlpha > 0.01f && !sHunShaderInitFailed) {
                                try {
                                    if (sHunFrostedShader == null) {
                                        sHunFrostedShader = new RuntimeShader(HUN_FROSTED_AGSL);
                                    }
                                    if (mGlassPaint.getShader() != sHunFrostedShader) {
                                        mGlassPaint.setShader((Shader) sHunFrostedShader);
                                    }
                                    RuntimeShader shader = (RuntimeShader) sHunFrostedShader;
                                    shader.setFloatUniform("uOrigin", (float) b.left, (float) b.top);
                                    shader.setFloatUniform("uSize", (float) Math.max(1, w), (float) Math.max(1, h));
                                    shader.setFloatUniform("uAlpha", combinedAlpha);
                                    shader.setFloatUniform("uIsDark", isDark ? 1.0f : 0.0f);
                                    canvas.drawPath(mPath, mGlassPaint);
                                } catch (Throwable t) {
                                    sHunShaderInitFailed = true;
                                }
                            }

                            // 4. Directional specular glass border highlight
                            if (GlassStyleConfig.sRecentsBorder) {
                                if (mBorderGrad == null || mGradW != w || mGradH != h || mGradDark != isDark) {
                                    mBorderGrad = new LinearGradient(
                                            b.left, b.top, b.right, b.bottom,
                                            isDark ? sRecentsBorderColorsDark : sRecentsBorderColorsLight,
                                            sRecentsBorderStops, Shader.TileMode.CLAMP);
                                    mGradW = w;
                                    mGradH = h;
                                    mGradDark = isDark;
                                    mBorderPaint.setShader(mBorderGrad);
                                }
                                mBorderPaint.setAlpha(alpha255);
                                mBorderPaint.setStrokeWidth(Math.max(1.5f, 1.05f * density));
                                canvas.drawPath(mPath, mBorderPaint);
                            }

                            if (mRipple != null) {
                                try {
                                    mRipple.setBounds(b.left, b.top, b.right, b.bottom);
                                    mRipple.draw(canvas);
                                } catch (Throwable ignored) {}
                            }
                        } finally {
                            canvas.restoreToCount(outerSave);
                        }
                        drewInWindowBlur = true;
                        mLastUsedWindowBlur = false;
                        return;
                    }
                } catch (Throwable ignored) {}
            }

            // (B) Fallback when snapshotView is unavailable:
            //   - ClearAllButton: Hardware SurfaceFlinger BackgroundBlurDrawable (live wallpaper blur + effAlpha auto-hide)
            //   - Active LiveTileView (opened from an app): Pure native HWUI Nothing OS Lucent Frosted Glass
            //     (zero SurfaceFlinger lag/pop-in, 100% 1:1 Outline/revealAnimator clipping from Frame 0!)
            if (mKind != KIND_CLEAR_ALL) {
                hideWindowBlur();
                mLastUsedWindowBlur = false;
                updateCachedPath(b.left, b.top, b.right, b.bottom, radius);

                canvas.save();
                canvas.clipPath(mPath);

                // Frosted translucent Lucent plate derived from notification tone (matches both Light & Dark themes)
                int baseGlass = GlassStyleConfig.adjustTintColor(ctx,
                        (getFrostedBackdropColor(ctx, isDark) & 0x00FFFFFF) | (isDark ? 0xCC000000 : 0xD2000000),
                        isDark, GlassStyleConfig.sRecentsOpacity);
                int tintA = Math.round(Color.alpha(baseGlass) * combinedAlpha);
                if (tintA > 0) {
                    mTintPaint.setColor((baseGlass & 0x00FFFFFF) | (tintA << 24));
                    canvas.drawPath(mPath, mTintPaint);
                }

                // AGSL Frosted Glass micro-grain & subtle top specular sheen
                if (Build.VERSION.SDK_INT >= 33 && combinedAlpha > 0.01f && !sHunShaderInitFailed) {
                    try {
                        if (sHunFrostedShader == null) {
                            sHunFrostedShader = new RuntimeShader(HUN_FROSTED_AGSL);
                        }
                        if (mGlassPaint.getShader() != sHunFrostedShader) {
                            mGlassPaint.setShader((Shader) sHunFrostedShader);
                        }
                        RuntimeShader shader = (RuntimeShader) sHunFrostedShader;
                        shader.setFloatUniform("uOrigin", (float) b.left, (float) b.top);
                        shader.setFloatUniform("uSize", (float) Math.max(1, w), (float) Math.max(1, h));
                        shader.setFloatUniform("uAlpha", combinedAlpha);
                        shader.setFloatUniform("uIsDark", isDark ? 1.0f : 0.0f);
                        canvas.drawPath(mPath, mGlassPaint);
                    } catch (Throwable t) {
                        sHunShaderInitFailed = true;
                    }
                }

                // Directional specular glass border highlight
                if (GlassStyleConfig.sRecentsBorder) {
                    if (mBorderGrad == null || mGradW != w || mGradH != h || mGradDark != isDark) {
                        mBorderGrad = new LinearGradient(
                                b.left, b.top, b.right, b.bottom,
                                isDark ? sRecentsBorderColorsDark : sRecentsBorderColorsLight,
                                sRecentsBorderStops, Shader.TileMode.CLAMP);
                        mGradW = w;
                        mGradH = h;
                        mGradDark = isDark;
                        mBorderPaint.setShader(mBorderGrad);
                    }
                    mBorderPaint.setAlpha(alpha255);
                    mBorderPaint.setStrokeWidth(Math.max(1.5f, 1.05f * density));
                    canvas.drawPath(mPath, mBorderPaint);
                }

                if (mRipple != null) {
                    try {
                        mRipple.setBounds(b.left, b.top, b.right, b.bottom);
                        mRipple.draw(canvas);
                    } catch (Throwable ignored) {}
                }
                canvas.restore();
                return;
            }

            // (C) SurfaceFlinger BackgroundBlurDrawable path (ClearAllButton over live wallpaper)
            mLastUsedWindowBlur = true;
            int drawBot = b.bottom;
            int drawH = drawBot - b.top;
            int winAlpha = Math.max(0, Math.min(255, Math.round(alpha255 * mEffAlpha)));
            if (drawH <= 2 || winAlpha <= 2) {
                hideWindowBlur();
                return;
            }
            float drawAlphaF = combinedAlpha;
            float drawRadius = Math.min(w, drawH) / 2.0f;

            updateCachedPath(b.left, b.top, b.right, drawBot, drawRadius);

            canvas.save();
            canvas.clipPath(mPath);

            ensureBlurReflection(ctx.getClassLoader());
            if (mBlurDrawable == null && sCreateBackgroundBlurDrawableMethod != null) {
                Object vri = null;
                if (sGetViewRootImplMethod != null) {
                    try { vri = sGetViewRootImplMethod.invoke(host); } catch (Throwable ignored) {}
                    if (vri == null && host.getRootView() != null) {
                        try { vri = sGetViewRootImplMethod.invoke(host.getRootView()); } catch (Throwable ignored) {}
                    }
                }
                if (vri != null) {
                    try {
                        Object created = sCreateBackgroundBlurDrawableMethod.invoke(vri);
                        if (created instanceof Drawable) {
                            mBlurDrawable = (Drawable) created;
                            mLastWinBlurR = -1;
                            mLastWinCornerR = -1f;
                        }
                    } catch (Throwable ignored) {}
                }
            }
            if (mBlurDrawable != null) {
                int blurR = Math.round(GlassStyleConfig.sRecentsBlurDp * density);
                if (blurR != mLastWinBlurR && sSetBlurRadiusMethod != null) {
                    try {
                        sSetBlurRadiusMethod.invoke(mBlurDrawable, blurR);
                        mLastWinBlurR = blurR;
                    } catch (Throwable ignored) {}
                }
                if (Math.abs(drawRadius - mLastWinCornerR) > 0.25f && sSetCornerRadiusSingleMethod != null) {
                    try {
                        sSetCornerRadiusSingleMethod.invoke(mBlurDrawable, drawRadius);
                        mLastWinCornerR = drawRadius;
                    } catch (Throwable ignored) {}
                }
                mBlurDrawable.setBounds(b.left, b.top, b.right, drawBot);
                mBlurDrawable.setAlpha(winAlpha);
                mBlurDrawable.setVisible(true, false);
                mBlurDrawable.draw(canvas);
            }

            // 2. Authentic Nothing OS Lucent frosted tint (compensated for raw wallpaper punch-through on ClearAllButton)
            int baseClear = getFrostedBackdropColor(ctx, isDark);
            int targetAlpha = isDark ? 0x7A : 0x64;
            int compensated = (baseClear & 0x00FFFFFF) | (Math.max(Color.alpha(baseClear), targetAlpha) << 24);
            int frostedColor = GlassStyleConfig.adjustTintColor(ctx, compensated, isDark, GlassStyleConfig.sRecentsOpacity);
            updateAdaptiveForeground(host, null, frostedColor, isDark);
            int tintA = Math.round(Color.alpha(frostedColor) * drawAlphaF);
            if (tintA > 0) {
                mTintPaint.setColor((frostedColor & 0x00FFFFFF) | (tintA << 24));
                canvas.drawPath(mPath, mTintPaint);
            }

            // 3. AGSL Frosted Glass micro-grain & subtle top specular sheen
            if (Build.VERSION.SDK_INT >= 33 && drawAlphaF > 0.01f && !sHunShaderInitFailed) {
                try {
                    if (sHunFrostedShader == null) {
                        sHunFrostedShader = new RuntimeShader(HUN_FROSTED_AGSL);
                    }
                    if (mGlassPaint.getShader() != sHunFrostedShader) {
                        mGlassPaint.setShader((Shader) sHunFrostedShader);
                    }
                    RuntimeShader shader = (RuntimeShader) sHunFrostedShader;
                    shader.setFloatUniform("uOrigin", (float) b.left, (float) b.top);
                    shader.setFloatUniform("uSize", (float) Math.max(1, w), (float) Math.max(1, drawH));
                    shader.setFloatUniform("uAlpha", drawAlphaF);
                    shader.setFloatUniform("uIsDark", isDark ? 1.0f : 0.0f);
                    canvas.drawPath(mPath, mGlassPaint);
                } catch (Throwable t) {
                    sHunShaderInitFailed = true;
                }
            }

            // 4. Directional specular glass border highlight
            if (GlassStyleConfig.sRecentsBorder) {
                if (mBorderGrad == null || mGradW != w || mGradH != drawH || mGradDark != isDark) {
                    mBorderGrad = new LinearGradient(
                            b.left, b.top, b.right, drawBot,
                            isDark ? sRecentsBorderColorsDark : sRecentsBorderColorsLight,
                            sRecentsBorderStops, Shader.TileMode.CLAMP);
                    mGradW = w;
                    mGradH = drawH;
                    mGradDark = isDark;
                    mBorderPaint.setShader(mBorderGrad);
                }
                mBorderPaint.setAlpha(winAlpha);
                mBorderPaint.setStrokeWidth(Math.max(1.5f, 1.05f * density));
                canvas.drawPath(mPath, mBorderPaint);
            }

            // 5. Preserved RippleDrawable touch feedback
            if (mRipple != null) {
                try {
                    mRipple.setBounds(b.left, b.top, b.right, b.bottom);
                    mRipple.draw(canvas);
                } catch (Throwable ignored) {}
            }

            canvas.restore();
        }
    }
}
