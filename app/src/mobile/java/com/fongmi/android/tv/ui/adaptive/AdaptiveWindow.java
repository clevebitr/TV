package com.fongmi.android.tv.ui.adaptive;

import android.app.Activity;

import androidx.annotation.NonNull;
import androidx.window.core.layout.WindowSizeClass;
import androidx.window.core.layout.WindowWidthSizeClass;
import androidx.window.layout.WindowMetrics;
import androidx.window.layout.WindowMetricsCalculator;

/**
 * Reads the current activity window size through AndroidX WindowMetrics and WindowSizeClass.
 * Metrics unavailable during early lifecycle or on unsupported devices fall back to Compact so the
 * default layout remains usable.
 */
public final class AdaptiveWindow {

    private AdaptiveWindow() {
    }

    @NonNull
    public static WindowWidthSizeClass widthClass(@NonNull Activity activity) {
        WindowMetrics metrics = currentMetrics(activity);
        if (metrics == null) return WindowWidthSizeClass.COMPACT;
        try {
            return WindowSizeClass.compute(metrics.getWidthDp(), metrics.getHeightDp()).getWindowWidthSizeClass();
        } catch (RuntimeException ignored) {
            return WindowWidthSizeClass.COMPACT;
        }
    }

    public static int widthDp(@NonNull Activity activity) {
        WindowMetrics metrics = currentMetrics(activity);
        return metrics == null ? 0 : (int) metrics.getWidthDp();
    }

    public static boolean isAtLeastMedium(@NonNull Activity activity) {
        WindowWidthSizeClass widthClass = widthClass(activity);
        return WindowWidthSizeClass.MEDIUM.equals(widthClass) || WindowWidthSizeClass.EXPANDED.equals(widthClass);
    }

    private static WindowMetrics currentMetrics(Activity activity) {
        if (activity == null) return null;
        try {
            return WindowMetricsCalculator.getOrCreate().computeCurrentWindowMetrics(activity);
        } catch (RuntimeException ignored) {
            return null;
        }
    }
}
