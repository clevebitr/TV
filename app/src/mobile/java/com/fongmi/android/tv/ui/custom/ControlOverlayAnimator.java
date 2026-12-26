package com.fongmi.android.tv.ui.custom;

import android.view.View;
import android.view.ViewGroup;
import android.view.animation.AccelerateInterpolator;
import android.view.animation.DecelerateInterpolator;
import android.widget.FrameLayout;
import android.widget.RelativeLayout;

import com.fongmi.android.tv.R;

/**
 * 控制叠层的入场与退场动效，并负责暂停/上下集按钮在居中与左下角之间的归属切换。
 */
public final class ControlOverlayAnimator {

    private static final long ENTER_DURATION = 220L;
    private static final long EXIT_DURATION = 180L;
    private static final long CENTER_DELAY = 60L;
    private static final float CENTER_SCALE_FROM = 0.9f;

    private ControlOverlayAnimator() {
    }

    public static void show(View root, View top, View bottom, View left, View right, View center, float centerScale) {
        Object pending = root.getTag(R.id.controlOverlayHiding);
        boolean hiding = pending instanceof Runnable;
        if (hiding) {
            root.removeCallbacks((Runnable) pending);
            root.setTag(R.id.controlOverlayHiding, null);
        }
        boolean wasVisible = root.getVisibility() == View.VISIBLE && !hiding;
        root.setVisibility(View.VISIBLE);
        if (wasVisible) return;
        animateVertical(top, -dp(top, 64), true);
        animateVertical(bottom, dp(bottom, 120), true);
        animateHorizontal(left, -dp(left, 64), true);
        animateHorizontal(right, dp(right, 64), true);
        animateCenter(center, centerScale, true);
    }

    public static void hide(View root, View top, View bottom, View left, View right, View center) {
        if (root.getVisibility() != View.VISIBLE) return;
        if (root.getTag(R.id.controlOverlayHiding) instanceof Runnable) return;
        Runnable end = () -> {
            if (!(root.getTag(R.id.controlOverlayHiding) instanceof Runnable)) return;
            root.setTag(R.id.controlOverlayHiding, null);
            root.setVisibility(View.GONE);
            reset(top);
            reset(bottom);
            reset(left);
            reset(right);
            reset(center);
        };
        root.setTag(R.id.controlOverlayHiding, end);
        animateVertical(top, -dp(top, 64), false);
        animateVertical(bottom, dp(bottom, 120), false);
        animateHorizontal(left, -dp(left, 64), false);
        animateHorizontal(right, dp(right, 64), false);
        animateCenter(center, center == null ? 1f : center.getScaleX(), false);
        root.postDelayed(end, EXIT_DURATION);
    }

    /** 全屏时把暂停/上下集按钮放回底部左侧槽位，非全屏时放回画面正中。 */
    public static void placeCenter(View root, View center, View slot, boolean fullscreen) {
        if (root == null || center == null || slot == null) return;
        ViewGroup target = fullscreen ? (ViewGroup) slot : (ViewGroup) root;
        if (center.getParent() == target) return;
        if (center.getParent() instanceof ViewGroup parent) parent.removeView(center);
        if (fullscreen) {
            target.addView(center, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        } else {
            RelativeLayout.LayoutParams params = new RelativeLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            params.addRule(RelativeLayout.CENTER_IN_PARENT, RelativeLayout.TRUE);
            target.addView(center, params);
        }
    }

    private static void animateVertical(View view, float offset, boolean enter) {
        if (view == null || view.getVisibility() != View.VISIBLE) return;
        view.animate().cancel();
        view.setTranslationX(0f);
        view.setTranslationY(enter ? offset : 0f);
        view.setAlpha(enter ? 0f : 1f);
        view.setScaleX(1f);
        view.setScaleY(1f);
        view.animate()
                .translationY(enter ? 0f : offset)
                .alpha(enter ? 1f : 0f)
                .setStartDelay(0L)
                .setDuration(enter ? ENTER_DURATION : EXIT_DURATION)
                .setInterpolator(enter ? new DecelerateInterpolator() : new AccelerateInterpolator())
                .start();
    }

    private static void animateHorizontal(View view, float offset, boolean enter) {
        if (view == null || view.getVisibility() != View.VISIBLE) return;
        view.animate().cancel();
        view.setTranslationX(enter ? offset : 0f);
        view.setTranslationY(0f);
        view.setAlpha(enter ? 0f : 1f);
        view.animate()
                .translationX(enter ? 0f : offset)
                .alpha(enter ? 1f : 0f)
                .setStartDelay(0L)
                .setDuration(enter ? ENTER_DURATION : EXIT_DURATION)
                .setInterpolator(enter ? new DecelerateInterpolator() : new AccelerateInterpolator())
                .start();
    }

    private static void animateCenter(View view, float targetScale, boolean enter) {
        if (view == null || view.getVisibility() != View.VISIBLE) return;
        view.animate().cancel();
        view.setAlpha(enter ? 0f : 1f);
        float startScale = enter ? targetScale * CENTER_SCALE_FROM : targetScale;
        view.setScaleX(startScale);
        view.setScaleY(startScale);
        view.animate()
                .alpha(enter ? 1f : 0f)
                .scaleX(enter ? targetScale : targetScale * CENTER_SCALE_FROM)
                .scaleY(enter ? targetScale : targetScale * CENTER_SCALE_FROM)
                .setStartDelay(enter ? CENTER_DELAY : 0L)
                .setDuration(enter ? ENTER_DURATION : EXIT_DURATION)
                .setInterpolator(enter ? new DecelerateInterpolator() : new AccelerateInterpolator())
                .start();
    }

    private static void reset(View view) {
        if (view == null) return;
        view.animate().cancel();
        view.animate().setStartDelay(0L);
        view.setTranslationX(0f);
        view.setTranslationY(0f);
        view.setAlpha(1f);
        view.setScaleX(1f);
        view.setScaleY(1f);
    }

    private static float dp(View view, float value) {
        if (view == null) return 0f;
        return value * view.getResources().getDisplayMetrics().density;
    }
}
