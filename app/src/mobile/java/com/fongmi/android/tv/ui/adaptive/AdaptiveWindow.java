package com.fongmi.android.tv.ui.adaptive;

import android.app.Activity;
import android.content.res.Configuration;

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
        return compute(metrics.getWidthDp(), metrics.getHeightDp());
    }

    /** 使用系统下发的 Configuration 宽度计算分档，多窗口拖动时与资源限定符同步更新。 */
    @NonNull
    public static WindowWidthSizeClass widthClass(@NonNull Configuration config) {
        return compute(config.screenWidthDp, config.screenHeightDp);
    }

    private static WindowWidthSizeClass compute(float widthDp, float heightDp) {
        try {
            return WindowSizeClass.compute(widthDp, heightDp).getWindowWidthSizeClass();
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

    /** 网格单列目标宽度：窗口越宽，单列宽度越大，避免平板端卡片过小。 */
    public static float itemTargetWidthDp(int widthDp) {
        if (widthDp >= 840) return 200f;
        if (widthDp >= 600) return 160f;
        return 120f;
    }

    /** 统一的海报网格列数：手机保持原计算，平板按目标宽度折算。 */
    public static int itemColumns(int widthDp, int size) {
        return Math.max(1, Math.round(widthDp / itemTargetWidthDp(widthDp)) + 2 - size);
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
