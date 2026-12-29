package com.nothing.blurshortcuts;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Matrix;
import android.graphics.Path;
import android.graphics.RecordingCanvas;
import android.graphics.RectF;
import android.graphics.RenderEffect;
import android.graphics.RenderNode;
import android.graphics.drawable.Drawable;
import android.os.Build;
import android.view.SurfaceView;
import android.view.TextureView;
import android.view.View;
import android.view.ViewGroup;

import java.lang.ref.WeakReference;
import java.util.Collections;
import java.util.Map;
import java.util.WeakHashMap;

/**
 * Unified live 120Hz backdrop-blur layer for NothingLayer.
 *
 * <p><b>Capture &amp; performance policy (CONTENT_CAPTURE mode):</b>
 * <ul>
 *   <li>Uses a per-host {@link RenderNode} with {@link RenderEffect#createBlurEffect} cached via
 *       {@link GlassStyleConfig#createBackdropBlurEffect(float)} (0.25px quantization in node space).</li>
 *   <li>Downscale is automatically selected by {@link GlassStyleConfig#selectBlurDownscale(float)}
 *       (0.5x for radii &lt; 14dp, 0.25x for larger radii), or explicitly overridden.</li>
 *   <li>Mandatory overscan (&ge; 2.75&times;sigma) prevents CLAMP edge artifacts.</li>
 *   <li>Optional animation/scroll sliding-window margin lets a moving panel or scrolling list
 *       translate the already-recorded GPU RenderNode at 120Hz (0ms CPU recording) until the
 *       margin is exhausted or {@link #invalidateSource()} is called.</li>
 *   <li>Selective child capture skips invisible, alpha&le;0, SurfaceView/TextureView, and
 *       non-intersecting children, recursing through transparent layout containers instead of
 *       calling full-tree {@code root.draw(rc)}.</li>
 *   <li>Zero per-frame allocations and zero {@code saveLayerAlpha} for panel alpha (uses
 *       {@link RenderNode#setAlpha(float)} directly).</li>
 *   <li>Degrades gracefully in battery saver mode and on API &lt; 31 / software canvases.</li>
 * </ul>
 */
public final class BackdropBlurLayer {

    public enum Mode {
        WINDOW_BACKDROP,
        CONTENT_CAPTURE,
        WALLPAPER_SHARED
    }

    /**
     * Optional callback invoked during {@link Mode#CONTENT_CAPTURE} recording to draw the
     * opaque backdrop base (e.g. wallpaper drawable) and/or custom content into the
     * RecordingCanvas (already clipped to node bounds and scaled by downscale).
     */
    public interface ContentRecorder {
        /**
         * Draws the opaque base layer (e.g. wallpaper) in full-res capture-region coordinates
         * {@code [0, 0, capW, capH]} whose top-left sits at {@code (originScreenX, originScreenY)}.
         */
        void drawBase(RecordingCanvas rc, float originScreenX, float originScreenY,
                      int capW, int capH, float downscale, boolean themeChanged);

        /**
         * Optional custom overlay for a manually-recursed container (e.g. RecyclerView panel
         * backgrounds normally drawn in dispatchDraw). Coordinates are the container's local space.
         */
        default void drawGroupOverlay(ViewGroup group, RecordingCanvas rc) {}
    }

    private static final int TAG_KEY_LAYER = 0x7e0b9512;

    private static final Map<View, BackdropBlurLayer> sLayers =
            Collections.synchronizedMap(new WeakHashMap<View, BackdropBlurLayer>());

    private static final ThreadLocal<Integer> sCaptureDepthTl = new ThreadLocal<Integer>() {
        @Override
        protected Integer initialValue() {
            return 0;
        }
    };

    private final WeakReference<View> mHostRef;
    private final Mode mMode;
    private final String mDebugName;

    // Configuration
    private float mBlurDp = 0f;
    private float mRadiusPx = 0f;
    private float mExplicitDownscale = 0f; // <= 0 means auto via GlassStyleConfig
    private int mMinOverscanPx = 0;
    private int mExtraMarginX = 0;
    private int mExtraMarginY = 0;
    private float mCornerRadiusPx = 0f;

    // Per-host GPU state (no global statics -> safe for multi-display, rotation, reentrancy)
    private RenderNode mNode;
    private RenderEffect mAppliedEffect;
    private float mAppliedScaledBlurPx = -1f;
    private float mAppliedAlpha = -1f;
    private boolean mCompositingLayerActive = false;
    private boolean mCompositingLayerSupported = true;
    private float mRecordedDownscale = GlassStyleConfig.SNAPSHOT_BLUR_DOWNSCALE;

    // Recorded capture window in anchor-root coordinates (and scroll offset at record time)
    private float mRecCapLeft = Float.NaN;
    private float mRecCapTop = Float.NaN;
    private int mRecCapW = 0;
    private int mRecCapH = 0;
    private float mRecValidTop = 0f;
    private float mRecValidBottom = 0f;
    private int mRecScrollY = 0;
    private boolean mScrollShiftAllowed = true;
    private int mRecUiMode = -1;
    private int mRecOverscanPx = 0;
    private int mRecAnchorW = -1;
    private int mRecAnchorH = -1;

    // Dirty & recursion state (per-instance)
    private ContentRecorder mActiveRecorder;
    private boolean mSourceDirty = true;
    private boolean mRecording = false;
    private int mRecordCount = 0;

    // Reusable per-host scratch buffers (0 allocs in draw/record)
    private final RectF mTmpRectF = new RectF();
    private final Path mTmpClipPath = new Path();
    private final int[] mTmpLocA = new int[2];
    private final int[] mTmpLocB = new int[2];

    private View.OnAttachStateChangeListener mAttachListener;

    private BackdropBlurLayer(View host, Mode mode, String debugName) {
        this.mHostRef = new WeakReference<>(host);
        this.mMode = mode;
        this.mDebugName = (debugName != null && !debugName.isEmpty()) ? debugName : "NothingLayerBackdrop";
    }

    /** Returns true if any BackdropBlurLayer on the current thread is actively recording. */
    public static boolean isCapturingOnCurrentThread() {
        Integer d = sCaptureDepthTl.get();
        return d != null && d > 0;
    }

    /** Attaches or returns the existing BackdropBlurLayer for {@code host}. */
    public static BackdropBlurLayer attach(final View host, Mode mode, String debugName) {
        if (host == null) return null;
        Object existing = host.getTag(TAG_KEY_LAYER);
        if (existing instanceof BackdropBlurLayer) {
            BackdropBlurLayer layer = (BackdropBlurLayer) existing;
            if (layer.mMode == mode) return layer;
            layer.release();
        }
        final BackdropBlurLayer layer = new BackdropBlurLayer(host, mode, debugName);
        host.setTag(TAG_KEY_LAYER, layer);
        sLayers.put(host, layer);
        layer.mAttachListener = new View.OnAttachStateChangeListener() {
            @Override
            public void onViewAttachedToWindow(View v) {
                layer.invalidateSource();
            }

            @Override
            public void onViewDetachedFromWindow(View v) {
                layer.discardDisplayList();
            }
        };
        host.addOnAttachStateChangeListener(layer.mAttachListener);
        return layer;
    }

    /** Looks up an already-attached BackdropBlurLayer for {@code host}, or null. */
    public static BackdropBlurLayer get(View host) {
        if (host == null) return null;
        Object tag = host.getTag(TAG_KEY_LAYER);
        return (tag instanceof BackdropBlurLayer) ? (BackdropBlurLayer) tag : null;
    }

    /** Detaches and releases any BackdropBlurLayer associated with {@code host}. */
    public static void detach(View host) {
        if (host == null) return;
        BackdropBlurLayer layer = get(host);
        if (layer != null) {
            layer.release();
        }
    }

    /** Invalidates source content on all currently live layers of the given mode. */
    public static void invalidateAllSources(Mode mode) {
        synchronized (sLayers) {
            for (BackdropBlurLayer layer : sLayers.values()) {
                if (layer != null && (mode == null || layer.mMode == mode)) {
                    layer.invalidateSource();
                }
            }
        }
    }

    /** Releases GPU display lists on all currently live layers of the given mode. */
    public static void discardAllDisplayLists(Mode mode) {
        synchronized (sLayers) {
            for (BackdropBlurLayer layer : sLayers.values()) {
                if (layer != null && (mode == null || layer.mMode == mode)) {
                    layer.discardDisplayList();
                }
            }
        }
    }

    public Mode getMode() {
        return mMode;
    }

    public boolean isRecording() {
        return mRecording;
    }

    public boolean hasDisplayList() {
        return Build.VERSION.SDK_INT >= 29 && mNode != null && mNode.hasDisplayList();
    }

    /** Debug counter of RenderNode recordings performed by this layer instance. */
    public int getRecordCount() {
        return mRecordCount;
    }

    public void setRadiusPx(float fullResBlurPx) {
        float clamped = Math.max(0f, fullResBlurPx);
        if (Math.abs(clamped - mRadiusPx) > 0.25f) {
            mRadiusPx = clamped;
        }
    }

    public void setBlurDp(float blurDp, float density) {
        float d = (density > 0f) ? density : 3.0f;
        mBlurDp = Math.max(0f, blurDp);
        setRadiusPx(mBlurDp * d);
    }

    public void setDownscale(float downscale) {
        mExplicitDownscale = downscale;
    }

    public void setOverscanPx(int overscanPx) {
        mMinOverscanPx = Math.max(0, overscanPx);
    }

    /**
     * Extra capture margin beyond overscan (full-res px) used for animation movement
     * or vertical scroll sliding window so RenderNode can be translated without re-recording.
     */
    public void setExtraMarginPx(int extraX, int extraY) {
        mExtraMarginX = Math.max(0, extraX);
        mExtraMarginY = Math.max(0, extraY);
    }

    public void setCornerRadius(float radiusPx) {
        mCornerRadiusPx = Math.max(0f, radiusPx);
    }

    /** Requests a redraw of the host view without forcing a full source re-capture. */
    public void invalidate() {
        View h = mHostRef.get();
        if (h != null && h.isAttachedToWindow()) {
            h.invalidate();
        }
    }

    /** Marks the captured backdrop content dirty so the next draw re-records the RenderNode. */
    public void invalidateSource() {
        mSourceDirty = true;
    }

    /** Discards the GPU display list while keeping the layer attached. */
    public void discardDisplayList() {
        if (Build.VERSION.SDK_INT >= 29 && mNode != null) {
            try {
                mNode.discardDisplayList();
            } catch (Throwable ignored) {}
        }
        mSourceDirty = true;
        mRecCapW = 0;
        mRecCapH = 0;
        mRecCapLeft = Float.NaN;
        mRecCapTop = Float.NaN;
        mRecAnchorW = -1;
        mRecAnchorH = -1;
    }

    /** Fully releases GPU resources and detaches lifecycle listeners from the host view. */
    public void release() {
        discardDisplayList();
        mNode = null;
        mAppliedEffect = null;
        mAppliedScaledBlurPx = -1f;
        mAppliedAlpha = -1f;
        mCompositingLayerActive = false;
        mCompositingLayerSupported = true;
        View h = mHostRef.get();
        if (h != null) {
            if (mAttachListener != null) {
                try {
                    h.removeOnAttachStateChangeListener(mAttachListener);
                } catch (Throwable ignored) {}
            }
            if (h.getTag(TAG_KEY_LAYER) == this) {
                h.setTag(TAG_KEY_LAYER, null);
            }
            sLayers.remove(h);
        }
        mAttachListener = null;
    }

    /**
     * Ensures the CONTENT_CAPTURE RenderNode covers the requested panel region
     * {@code [panelLeft, panelTop, panelLeft + panelW, panelTop + panelH]} in {@code anchorRoot}
     * coordinates, with mandatory overscan and optional sliding-window margin.
     *
     * <p>Re-records ONLY when:
     * <ul>
     *   <li>no display list exists yet, or</li>
     *   <li>source was marked dirty via {@link #invalidateSource()}, or</li>
     *   <li>theme/uiMode or blur downscale/overscan changed, or</li>
     *   <li>the panel (or scroll offset {@code curScrollY}) moved outside the cached overscan margin.</li>
     * </ul>
     *
     * @param anchorRoot      Primary ViewGroup whose coordinates define the capture space
     * @param secondaryRoot   Optional sibling ViewGroup (e.g. Compose search results list) to capture on top
     * @param stopBeforeChild Optional child of {@code anchorRoot} at which traversal stops (e.g. popup itself)
     * @param excludeSubtree  Optional subtree to skip during capture (e.g. search bar host)
     * @param panelLeft       Panel left in {@code anchorRoot} coordinates
     * @param panelTop        Panel top in {@code anchorRoot} coordinates
     * @param panelW          Panel width (full-res px)
     * @param panelH          Panel height (full-res px)
     * @param curScrollY      Current vertical scroll offset of scrolling content (0 if static)
     * @param allowRecord     False to freeze the existing valid display list (e.g. during Home-gesture close fade)
     * @param uiMode          Current Configuration UI_MODE_NIGHT_MASK
     * @param density         Current display density
     * @param baseRecorder    Optional opaque base recorder (e.g. wallpaper drawable); pass null if transparent
     * @return true if a valid display list is ready to draw
     */
    public boolean ensureCaptured(
            ViewGroup anchorRoot,
            View secondaryRoot,
            View stopBeforeChild,
            View excludeSubtree,
            float panelLeft,
            float panelTop,
            int panelW,
            int panelH,
            int curScrollY,
            boolean allowRecord,
            int uiMode,
            float density,
            ContentRecorder baseRecorder
    ) {
        if (mMode != Mode.CONTENT_CAPTURE || Build.VERSION.SDK_INT < 31) return false;
        if (mRecording || anchorRoot == null || panelW <= 2 || panelH <= 2) return false;

        Context ctx = anchorRoot.getContext();
        if (ctx != null && HookUtils.isPowerSaveMode(ctx)) {
            mScrollShiftAllowed = false;
            return hasDisplayList();
        }

        float ds = (mExplicitDownscale > 0f)
                ? mExplicitDownscale
                : GlassStyleConfig.selectBlurDownscale(mBlurDp > 0f ? mBlurDp : (mRadiusPx / Math.max(1f, density)));
        int reqOverscan = Math.max(mMinOverscanPx, GlassStyleConfig.overscanForSigma(mRadiusPx, density));
        boolean hasDl = hasDisplayList();
        boolean themeChanged = (mRecUiMode != -1 && mRecUiMode != uiMode);
        boolean configChanged = themeChanged
                || Math.abs(ds - mRecordedDownscale) > 0.01f
                || reqOverscan > mRecOverscanPx
                || anchorRoot.getWidth() != mRecAnchorW
                || anchorRoot.getHeight() != mRecAnchorH;

        // Effective panel position in recorded capture-window coordinates, accounting for vertical scroll shift
        int scrollDeltaY = curScrollY - mRecScrollY;
        float effPanelL = panelLeft;
        float effPanelT = panelTop + scrollDeltaY;
        float effPanelR = effPanelL + panelW;
        float effPanelB = effPanelT + panelH;

        boolean outsideSafeMargin = !hasDl
                || Float.isNaN(mRecCapLeft)
                || Float.isNaN(mRecCapTop)
                || (effPanelL - reqOverscan) < mRecCapLeft
                || (effPanelT - reqOverscan) < mRecCapTop
                || (effPanelR + reqOverscan) > (mRecCapLeft + mRecCapW)
                || (effPanelB + reqOverscan) > (mRecCapTop + mRecCapH);

        // Never slide into unrendered space outside anchorRoot's actual [0, height] bounds
        // (e.g. search pill near bottom of screen scrolling down -> new content enters from below).
        boolean bottomNeedsFresh = (scrollDeltaY > 0) && ((effPanelB + reqOverscan) > mRecValidBottom);
        boolean topNeedsFresh = (scrollDeltaY < 0) && ((effPanelT - reqOverscan) < mRecValidTop);

        boolean needRecord = allowRecord && (!hasDl || mSourceDirty || configChanged
                || outsideSafeMargin || bottomNeedsFresh || topNeedsFresh);

        if (needRecord) {
            recordContent(anchorRoot, secondaryRoot, stopBeforeChild, excludeSubtree,
                    panelLeft, panelTop, panelW, panelH, curScrollY,
                    ds, reqOverscan, uiMode, themeChanged, baseRecorder);
            mScrollShiftAllowed = true;
        } else if (hasDl) {
            // Freeze scroll translation if recording is disallowed or the shift would leave valid content
            mScrollShiftAllowed = allowRecord && !outsideSafeMargin && !bottomNeedsFresh && !topNeedsFresh;
            // Even when reusing the cached RenderNode, keep RenderEffect in sync if blur radius changed
            applyBlurEffectIfNeeded(mRadiusPx * mRecordedDownscale);
        }

        return hasDisplayList();
    }

    /**
     * Draws the captured backdrop slice corresponding to {@code (sliceLeftInAnchor, sliceTopInAnchor)}
     * into {@code canvas} at {@code (0, 0)} with clipping and {@link RenderNode#setAlpha(float)}.
     * Zero {@code saveLayerAlpha} and zero allocations.
     */
    public boolean draw(Canvas canvas, float sliceLeftInAnchor, float sliceTopInAnchor,
                        int sliceW, int sliceH, int curScrollY, float alphaF, boolean clipToCornerRadius) {
        if (mMode != Mode.CONTENT_CAPTURE || Build.VERSION.SDK_INT < 31) return false;
        if (canvas == null || !canvas.isHardwareAccelerated() || !hasDisplayList()) return false;
        if (sliceW <= 1 || sliceH <= 1 || alphaF <= 0.005f) return false;

        int scrollDeltaY = 0;
        if (mScrollShiftAllowed && curScrollY != mRecScrollY) {
            int rawDelta = curScrollY - mRecScrollY;
            scrollDeltaY = Math.max(-mExtraMarginY, Math.min(mExtraMarginY, rawDelta));
        }
        float offsetX = mRecCapLeft - sliceLeftInAnchor;
        float offsetY = mRecCapTop - (sliceTopInAnchor + scrollDeltaY);
        float upscale = 1.0f / mRecordedDownscale;

        float clampedAlpha = Math.max(0f, Math.min(1f, alphaF));
        if (Math.abs(clampedAlpha - mAppliedAlpha) > 0.005f) {
            mNode.setAlpha(clampedAlpha);
            mAppliedAlpha = clampedAlpha;
        }
        int save = canvas.save();
        if (clipToCornerRadius && mCornerRadiusPx > 0f) {
            mTmpRectF.set(0f, 0f, sliceW, sliceH);
            mTmpClipPath.reset();
            mTmpClipPath.addRoundRect(mTmpRectF, mCornerRadiusPx, mCornerRadiusPx, Path.Direction.CW);
            canvas.clipPath(mTmpClipPath);
        }
        canvas.translate(offsetX, offsetY);
        canvas.scale(upscale, upscale);
        canvas.drawRenderNode(mNode);
        canvas.restoreToCount(save);
        return true;
    }

    private void applyBlurEffectIfNeeded(float scaledBlurPx) {
        if (mNode == null || Build.VERSION.SDK_INT < 31) return;
        if (scaledBlurPx < 0.5f) {
            if (mAppliedEffect != null || mAppliedScaledBlurPx != 0f) {
                mAppliedEffect = null;
                mAppliedScaledBlurPx = 0f;
                mNode.setRenderEffect(null);
            }
            setCompositingLayer(false);
            return;
        }
        if (mAppliedEffect == null || Math.abs(scaledBlurPx - mAppliedScaledBlurPx) > 0.2f) {
            mAppliedEffect = GlassStyleConfig.createBackdropBlurEffect(scaledBlurPx);
            mAppliedScaledBlurPx = scaledBlurPx;
            mNode.setRenderEffect(mAppliedEffect);
        }
        // Cache the blurred offscreen GPU texture across multi-slice popup draws and sliding-window scroll frames
        setCompositingLayer(true);
    }

    /**
     * Toggles {@link RenderNode#setUseCompositingLayer(boolean, Paint)} defensively: some ROMs /
     * API levels may reject the call, in which case we keep the plain RenderNode path.
     */
    private void setCompositingLayer(boolean enable) {
        if (mNode == null || Build.VERSION.SDK_INT < 31) return;
        if (enable == mCompositingLayerActive) return;
        if (mCompositingLayerSupported) {
            try {
                mNode.setUseCompositingLayer(enable, null);
                mCompositingLayerActive = enable;
                return;
            } catch (Throwable ignored) {
                mCompositingLayerSupported = false;
                try {
                    mNode.setUseCompositingLayer(false, null);
                } catch (Throwable ignored2) {}
                mCompositingLayerActive = false;
                return;
            }
        }
        mCompositingLayerActive = false;
    }

    private void recordContent(
            ViewGroup anchorRoot,
            View secondaryRoot,
            View stopBeforeChild,
            View excludeSubtree,
            float panelLeft,
            float panelTop,
            int panelW,
            int panelH,
            int curScrollY,
            float ds,
            int overscanPx,
            int uiMode,
            boolean themeChanged,
            ContentRecorder baseRecorder
    ) {
        mRecording = true;
        ContentRecorder prevRecorder = mActiveRecorder;
        mActiveRecorder = baseRecorder;
        Integer prevDepth = sCaptureDepthTl.get();
        sCaptureDepthTl.set((prevDepth != null ? prevDepth : 0) + 1);
        try {
            int padX = overscanPx + mExtraMarginX;
            int padY = overscanPx + mExtraMarginY;
            float capL = panelLeft - padX;
            float capT = panelTop - padY;
            int capW = panelW + padX * 2;
            int capH = panelH + padY * 2;

            // Clamp capture dimensions to reasonable screen-bounded maximums so overscan never explodes VRAM
            int maxW = Math.max(anchorRoot.getWidth() + overscanPx * 2, panelW + overscanPx * 2);
            int maxH = Math.max(anchorRoot.getHeight() + overscanPx * 2, panelH + overscanPx * 2);
            if (capW > maxW) {
                float cx = panelLeft + panelW * 0.5f;
                capW = maxW;
                capL = cx - capW * 0.5f;
            }
            if (capH > maxH) {
                float cy = panelTop + panelH * 0.5f;
                capH = maxH;
                capT = cy - capH * 0.5f;
            }

            int nodeW = Math.max(1, Math.round(capW * ds));
            int nodeH = Math.max(1, Math.round(capH * ds));
            if (mNode == null) {
                mNode = new RenderNode(mDebugName);
            }
            mNode.setPosition(0, 0, nodeW, nodeH);

            anchorRoot.getLocationOnScreen(mTmpLocA);
            float originScreenX = mTmpLocA[0] + capL;
            float originScreenY = mTmpLocA[1] + capT;

            RecordingCanvas rc = mNode.beginRecording(nodeW, nodeH);
            try {
                rc.clipRect(0, 0, nodeW, nodeH);

                // 1. Optional opaque base (e.g. wallpaper drawable)
                if (baseRecorder != null) {
                    int bs = rc.save();
                    rc.scale(ds, ds);
                    baseRecorder.drawBase(rc, originScreenX, originScreenY, capW, capH, ds, themeChanged);
                    rc.restoreToCount(bs);
                }

                // 2. Intersecting children of primary anchorRoot
                if (anchorRoot.getVisibility() == View.VISIBLE && anchorRoot.getAlpha() > 0.01f) {
                    float rootAlpha = anchorRoot.getAlpha();
                    int rs = (rootAlpha < 0.99f)
                            ? rc.saveLayerAlpha(0f, 0f, nodeW, nodeH, Math.round(rootAlpha * 255f))
                            : rc.save();
                    try {
                        rc.clipRect(0, 0, nodeW, nodeH);
                        rc.scale(ds, ds);
                        rc.translate(-capL, -capT);
                        drawIntersectingSubtree(rc, anchorRoot, stopBeforeChild, excludeSubtree,
                                capL, capT, capL + capW, capT + capH, 0);
                    } finally {
                        rc.restoreToCount(rs);
                    }
                }

                // 3. Optional secondary sibling root (e.g. Compose search results list)
                if (secondaryRoot != null && secondaryRoot != anchorRoot
                        && secondaryRoot.getVisibility() == View.VISIBLE
                        && secondaryRoot.getAlpha() > 0.01f
                        && !HookUtils.isDescendantOf(secondaryRoot, anchorRoot)) {
                    secondaryRoot.getLocationOnScreen(mTmpLocB);
                    float secRelX = mTmpLocB[0] - originScreenX;
                    float secRelY = mTmpLocB[1] - originScreenY;
                    float secW = secondaryRoot.getWidth();
                    float secH = secondaryRoot.getHeight();
                    if (secRelX + secW > 0f && secRelX < capW && secRelY + secH > 0f && secRelY < capH) {
                        float secAlpha = secondaryRoot.getAlpha();
                        int ss = (secAlpha < 0.99f)
                                ? rc.saveLayerAlpha(0f, 0f, nodeW, nodeH, Math.round(secAlpha * 255f))
                                : rc.save();
                        try {
                            rc.clipRect(0, 0, nodeW, nodeH);
                            rc.scale(ds, ds);
                            rc.translate(secRelX, secRelY);
                            if (secondaryRoot instanceof ViewGroup
                                    && canRecurseContainer((ViewGroup) secondaryRoot, null, excludeSubtree)) {
                                Drawable secBg = secondaryRoot.getBackground();
                                if (secBg != null) {
                                    secBg.draw(rc);
                                }
                                drawIntersectingSubtree(rc, (ViewGroup) secondaryRoot, null, excludeSubtree,
                                        -secRelX, -secRelY, capW - secRelX, capH - secRelY, 0);
                            } else {
                                secondaryRoot.draw(rc);
                            }
                        } finally {
                            rc.restoreToCount(ss);
                        }
                    }
                }
            } finally {
                mNode.endRecording();
            }

            mRecordedDownscale = ds;
            applyBlurEffectIfNeeded(mRadiusPx * ds);

            mRecCapLeft = capL;
            mRecCapTop = capT;
            mRecCapW = capW;
            mRecCapH = capH;
            mRecValidTop = Math.max(0f, capT);
            mRecValidBottom = Math.min(capT + capH, Math.max(0, anchorRoot.getHeight()));
            mRecScrollY = curScrollY;
            mRecUiMode = uiMode;
            mRecOverscanPx = overscanPx;
            mRecAnchorW = anchorRoot.getWidth();
            mRecAnchorH = anchorRoot.getHeight();
            mSourceDirty = false;
            mRecordCount++;
        } catch (Throwable ignored) {
        } finally {
            mRecording = false;
            mActiveRecorder = prevRecorder;
            Integer curD = sCaptureDepthTl.get();
            sCaptureDepthTl.set((curD != null && curD > 0) ? (curD - 1) : 0);
        }
    }

    /**
     * Selectively draws only the children of {@code group} that intersect {@code [capL, capT, capR, capB]}
     * in {@code group}'s local coordinate space. Recurses into transparent layout containers to avoid
     * invoking full-tree {@code root.draw(rc)}.
     */
    private void drawIntersectingSubtree(
            RecordingCanvas rc,
            ViewGroup group,
            View stopBeforeChild,
            View excludeSubtree,
            float capL, float capT, float capR, float capB,
            int depth
    ) {
        int count = group.getChildCount();
        int scrollX = group.getScrollX();
        int scrollY = group.getScrollY();
        for (int i = 0; i < count; i++) {
            View child = group.getChildAt(i);
            if (child == null) continue;
            if (child == stopBeforeChild) break;
            if (child == excludeSubtree) continue;
            if (child.getVisibility() != View.VISIBLE) continue;
            if (child instanceof SurfaceView || child instanceof TextureView) continue;

            float childAlpha = child.getAlpha();
            if (childAlpha <= 0.01f) continue;

            int cw = child.getWidth();
            int ch = child.getHeight();
            if (cw <= 0 || ch <= 0) continue;

            float cL = child.getLeft() - scrollX;
            float cT = child.getTop() - scrollY;
            Matrix m = child.getMatrix();
            boolean hasMatrix = (m != null && !m.isIdentity());
            float bL, bT, bR, bB;
            if (!hasMatrix) {
                bL = cL;
                bT = cT;
                bR = cL + cw;
                bB = cT + ch;
            } else {
                mTmpRectF.set(0f, 0f, cw, ch);
                m.mapRect(mTmpRectF);
                bL = cL + mTmpRectF.left;
                bT = cT + mTmpRectF.top;
                bR = cL + mTmpRectF.right;
                bB = cT + mTmpRectF.bottom;
            }

            // Skip children that do not intersect the capture rect
            if (bR <= capL || bL >= capR || bB <= capT || bT >= capB) continue;

            int cs = (childAlpha < 0.99f)
                    ? rc.saveLayerAlpha(bL, bT, bR, bB, Math.round(childAlpha * 255f))
                    : rc.save();
            try {
                rc.translate(cL, cT);
                if (hasMatrix) {
                    rc.concat(m);
                }
                if (child instanceof ViewGroup && depth < 10 && !hasMatrix
                        && canRecurseContainer((ViewGroup) child, stopBeforeChild, excludeSubtree)) {
                    Drawable bg = child.getBackground();
                    if (bg != null) {
                        bg.draw(rc);
                    }
                    int gsave = rc.save();
                    try {
                        // Match ViewGroup child clipping so off-screen RecyclerView items never
                        // leak into the capture window (which extends below the screen).
                        ViewGroup cg = (ViewGroup) child;
                        if (cg.getClipChildren()) {
                            int clipL = 0, clipT = 0;
                            int clipR = cw, clipB = ch;
                            if (cg.getClipToPadding()) {
                                clipL = cg.getPaddingLeft();
                                clipT = cg.getPaddingTop();
                                clipR -= cg.getPaddingRight();
                                clipB -= cg.getPaddingBottom();
                            }
                            if (clipR > clipL && clipB > clipT) {
                                rc.clipRect(clipL, clipT, clipR, clipB);
                            }
                        }
                        if (mActiveRecorder != null
                                && child.getClass().getName().contains("RecyclerView")) {
                            try {
                                mActiveRecorder.drawGroupOverlay(cg, rc);
                            } catch (Throwable ignored) {}
                        }
                        // Transform capture rect into child's local coordinates
                        float childCapL = capL - cL;
                        float childCapT = capT - cT;
                        float childCapR = capR - cL;
                        float childCapB = capB - cT;
                        drawIntersectingSubtree(rc, (ViewGroup) child, stopBeforeChild, excludeSubtree,
                                childCapL, childCapT, childCapR, childCapB, depth + 1);
                    } finally {
                        rc.restoreToCount(gsave);
                    }
                } else {
                    child.draw(rc);
                }
            } catch (Throwable ignored) {
            } finally {
                rc.restoreToCount(cs);
            }
        }
    }

    /**
     * Returns true when it is safe and beneficial to recurse into a ViewGroup's children directly
     * instead of calling {@code child.draw(rc)}. Custom-drawing containers (like RecyclerView with
     * panel decorations, FolderIcon, WidgetHostView, or Compose views) are drawn directly so their
     * custom dispatchDraw/onDraw content is preserved while still clipped to the small capture rect.
     */
    private static boolean canRecurseContainer(ViewGroup vg, View stopBeforeChild, View excludeSubtree) {
        if (stopBeforeChild != null && HookUtils.isDescendantOf(stopBeforeChild, vg)) return true;
        if (excludeSubtree != null && HookUtils.isDescendantOf(excludeSubtree, vg)) return true;
        String cn = vg.getClass().getName();
        // Recurse into RecyclerView children manually instead of ViewGroup.drawChild():
        // drawChild() records live RenderNode references, so scrolling item views move inside
        // (and get recycled under) the captured texture. Manual recursion records a true snapshot.
        if (cn.contains("RecyclerView")) return true;
        // Never bypass custom draw/dispatchDraw on Compose, FolderIcon, or AppWidget hosts
        if (cn.contains("Compose") || cn.contains("FolderIcon")
                || cn.contains("Widget") || cn.contains("SmartFolder") || cn.contains("SmartEntrance")) {
            return false;
        }
        return vg.willNotDraw()
                || cn.contains("Workspace")
                || cn.contains("Hotseat")
                || cn.contains("CellLayout")
                || cn.contains("ShortcutAndWidgetContainer")
                || cn.contains("AllAppsContainer")
                || cn.contains("SpringRelativeLayout")
                || cn.startsWith("android.widget.");
    }
}
