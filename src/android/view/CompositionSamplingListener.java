package android.view;

import android.graphics.Rect;
import java.util.concurrent.Executor;

/**
 * Compile-only stub for Android framework hidden API android.view.CompositionSamplingListener.
 * Stripped into bin/xposed_lib before R8 so runtime resolves directly to framework.jar.
 */
public abstract class CompositionSamplingListener {
    public CompositionSamplingListener(Executor executor) {}
    public void destroy() {}
    public abstract void onSampleCollected(float medianLuma);
    public static void register(CompositionSamplingListener listener, int displayId, SurfaceControl stopLayer, Rect samplingArea) {}
    public static void unregister(CompositionSamplingListener listener) {}
}
