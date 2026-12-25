package tv.cjump.jni;

import android.graphics.Bitmap;

/**
 * 位图创建的兼容封装。
 *
 * <p>原实现按需加载可选 NDK 位图库以绕过老版本系统的位图内存限制；当前项目 minSdk 已高于该
 * 适用范围，且不携带对应 so，因此统一退回系统 Bitmap 实现。
 */
public final class NativeBitmapFactory {

    private NativeBitmapFactory() {
    }

    public static boolean isInNativeAlloc() {
        return false;
    }

    public static void loadLibs() {
    }

    public static void releaseLibs() {
    }

    public static Bitmap createBitmap(int width, int height, Bitmap.Config config) {
        return createBitmap(width, height, config, false);
    }

    public static Bitmap createBitmap(int width, int height, Bitmap.Config config, boolean hasAlpha) {
        return Bitmap.createBitmap(width, height, config);
    }

    public static void recycle(Bitmap bitmap) {
        if (bitmap != null) bitmap.recycle();
    }
}
