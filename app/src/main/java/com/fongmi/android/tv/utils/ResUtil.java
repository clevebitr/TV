package com.fongmi.android.tv.utils;

import android.content.Context;
import android.content.res.Configuration;
import android.content.res.TypedArray;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.drawable.Drawable;
import android.os.Build;
import android.util.DisplayMetrics;
import android.util.TypedValue;
import android.view.Display;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.view.animation.Animation;
import android.view.animation.AnimationUtils;
import android.widget.FrameLayout;
import android.widget.LinearLayout;

import androidx.annotation.AnimRes;
import androidx.annotation.ArrayRes;
import androidx.annotation.ColorRes;
import androidx.annotation.DrawableRes;
import androidx.annotation.StringRes;
import androidx.core.content.ContextCompat;

import com.fongmi.android.tv.App;

public class ResUtil {

    /** Material caps expanded-window content at 840dp; grids stay full bleed instead. */
    public static final int CONTENT_WIDTH_MAX = 840;

    public static DisplayMetrics getDisplayMetrics() {
        return getDisplayMetrics(App.get());
    }

    public static DisplayMetrics getDisplayMetrics(Context context) {
        return context.getResources().getDisplayMetrics();
    }

    public static int getScreenWidth() {
        return getScreenWidth(App.get());
    }

    public static int getScreenWidth(Context context) {
        WindowManager windowManager = (WindowManager) context.getSystemService(Context.WINDOW_SERVICE);
        if (windowManager == null) {
            return getDisplayMetrics(context).widthPixels;
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Rect rect = windowManager.getCurrentWindowMetrics().getBounds();
            return isLand(context) ? Math.max(rect.width(), rect.height()) : Math.min(rect.width(), rect.height());
        } else {
            DisplayMetrics displayMetrics = new DisplayMetrics();
            windowManager.getDefaultDisplay().getMetrics(displayMetrics);
            return displayMetrics.widthPixels;
        }
    }

    public static int getScreenHeight() {
        return getScreenHeight(App.get());
    }

    public static int getScreenHeight(Context context) {
        WindowManager windowManager = (WindowManager) context.getSystemService(Context.WINDOW_SERVICE);
        if (windowManager == null) {
            return getDisplayMetrics(context).heightPixels;
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Rect rect = windowManager.getCurrentWindowMetrics().getBounds();
            return isLand(context) ? Math.min(rect.width(), rect.height()) : Math.max(rect.width(), rect.height());
        } else {
            DisplayMetrics displayMetrics = new DisplayMetrics();
            windowManager.getDefaultDisplay().getMetrics(displayMetrics);
            return displayMetrics.heightPixels;
        }
    }

    public static boolean isEdge(Context context, MotionEvent e, int edge) {
        return isEdge(context, null, e, edge);
    }

    public static boolean isEdge(Context context, View view, MotionEvent e, int edge) {
        float x = e.getRawX();
        float y = e.getRawY();
        if (view != null) {
            int[] location = new int[2];
            view.getLocationInWindow(location);
            x = location[0] + e.getX();
            y = location[1] + e.getY();
        }
        return x < edge || x > getScreenWidth(context) - edge || y < edge || y > getScreenHeight(context) - edge;
    }

    public static boolean isLand(Context context) {
        return context.getResources().getConfiguration().orientation == Configuration.ORIENTATION_LANDSCAPE;
    }

    public static boolean isPad() {
        return isPad(App.get());
    }

    public static boolean isPad(Context context) {
        return context.getResources().getConfiguration().smallestScreenWidthDp >= 600;
    }

    /**
     * Caps a content column at {@link #CONTENT_WIDTH_MAX} and centres it, and gives the view the
     * full available width again as soon as the window is narrower. The width is resolved from the
     * current window rather than the device screen, so split screen and free-form windows stay
     * usable instead of keeping a fixed wide column. Grids are not capped: their column count and
     * card size follow the window width, so they stay full bleed.
     */
    public static void capContentWidth(View view) {
        if (view == null) return;
        Context context = view.getContext();
        int max = dp2px(context, CONTENT_WIDTH_MAX);
        int window = getWindowWidth(context);
        if (window <= 0) return;
        boolean capped = window > max;
        ViewGroup.LayoutParams params = view.getLayoutParams();
        if (params == null) return;
        int width = capped ? max : ViewGroup.LayoutParams.MATCH_PARENT;
        if (params.width == width) return;
        if (!capped && params.width != max) return;
        params.width = width;
        if (params instanceof FrameLayout.LayoutParams frame) frame.gravity = capped ? Gravity.CENTER_HORIZONTAL : Gravity.NO_GRAVITY;
        else if (params instanceof LinearLayout.LayoutParams linear) linear.gravity = capped ? Gravity.CENTER_HORIZONTAL : Gravity.NO_GRAVITY;
        view.setLayoutParams(params);
    }

    private static int getWindowWidth(Context context) {
        WindowManager windowManager = context.getSystemService(WindowManager.class);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && windowManager != null) return windowManager.getCurrentWindowMetrics().getBounds().width();
        return dp2px(context, context.getResources().getConfiguration().screenWidthDp);
    }

    public static int sp2px(int sp) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, sp, getDisplayMetrics());
    }

    public static int dp2px(int dp) {
        return dp2px(App.get(), dp);
    }

    public static int dp2px(Context context, int dp) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, dp, getDisplayMetrics(context));
    }

    public static String getString(@StringRes int resId) {
        return App.get().getResources().getString(resId);
    }

    public static String getString(@StringRes int resId, Object... formatArgs) {
        return App.get().getResources().getString(resId, formatArgs);
    }

    public static String[] getStringArray(@ArrayRes int resId) {
        return App.get().getResources().getStringArray(resId);
    }

    public static TypedArray getTypedArray(@ArrayRes int resId) {
        return App.get().getResources().obtainTypedArray(resId);
    }

    public static Drawable getDrawable(@DrawableRes int resId) {
        return ContextCompat.getDrawable(App.get(), resId);
    }

    public static int getColor(@ColorRes int resId) {
        return ContextCompat.getColor(App.get(), resId);
    }

    public static Animation getAnim(@AnimRes int resId) {
        return AnimationUtils.loadAnimation(App.get(), resId);
    }

    public static Display getDisplay(Context context) {
        return ContextCompat.getDisplayOrDefault(context);
    }

    public static int getTextWidth(String content, int size) {
        Paint paint = new Paint();
        paint.setTextSize(sp2px(size));
        return (int) paint.measureText(content);
    }
}
