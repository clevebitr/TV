package com.fongmi.android.tv.setting;

import com.fongmi.android.tv.R;
import com.fongmi.android.tv.utils.ResUtil;
import com.github.catvod.utils.Prefers;

public class Setting {

    private static final int MIN_WALL = 0;
    private static final int MAX_WALL = 4;
    private static final int MIN_WALL_TYPE = 0;
    private static final int MAX_WALL_TYPE = 3;
    /** 壁纸类型：资源图 / GIF / 视频 / 纯色。 */
    private static final int TYPE_RES = 0;
    private static final int TYPE_COLOR = 3;
    /** 与旧的内置纯灰壁纸 wallpaper_4 一致，升级后观感不变。 */
    private static final int DEFAULT_BACKGROUND_COLOR = 0xFF404040;
    private static final int MIN_WALL_BLUR = 0;
    private static final int MAX_WALL_BLUR = 2;
    private static final int MIN_SITE_MODE = 0;
    private static final int MAX_SITE_MODE = 1;
    private static final int MIN_SYNC_MODE = 0;
    private static final int MAX_SYNC_MODE = 2;

    public static String getSwitch(boolean value) {
        return ResUtil.getString(value ? R.string.setting_on : R.string.setting_off);
    }

    public static String getDoh() {
        return Prefers.getString("doh");
    }

    public static void putDoh(String doh) {
        Prefers.put("doh", doh);
    }

    public static String getUa() {
        return Prefers.getString("ua");
    }

    public static void putUa(String ua) {
        Prefers.put("ua", ua);
    }

    public static String getKeyword() {
        return Prefers.getString("keyword");
    }

    public static void putKeyword(String keyword) {
        Prefers.put("keyword", keyword);
    }

    public static String getHot() {
        return Prefers.getString("hot");
    }

    public static void putHot(String hot) {
        Prefers.put("hot", hot);
    }

    public static int getWall() {
        return Math.clamp(Prefers.getInt("wall", 1), MIN_WALL, MAX_WALL);
    }

    public static void putWall(int wall) {
        Prefers.put("wall", Math.clamp(wall, MIN_WALL, MAX_WALL));
    }

    public static int getWallType() {
        return Math.clamp(Prefers.getInt("wall_type", 0), MIN_WALL_TYPE, MAX_WALL_TYPE);
    }

    public static void putWallType(int type) {
        Prefers.put("wall_type", Math.clamp(type, MIN_WALL_TYPE, MAX_WALL_TYPE));
    }

    /**
     * 纯色背景：壁纸类型为纯色，或用户从未选过壁纸（新装默认纯色）。
     * 选过壁纸的老用户保持原有壁纸，不受默认值变更影响。
     */
    public static boolean isWallSolid() {
        if (getWallType() == TYPE_COLOR) return true;
        return getWallType() == TYPE_RES && !Prefers.getPrefers().contains("wall");
    }

    public static void setWallSolid(boolean solid) {
        putWallType(solid ? TYPE_COLOR : TYPE_RES);
    }

    public static int getBackgroundColor() {
        return Prefers.getInt("background_color", DEFAULT_BACKGROUND_COLOR);
    }

    public static void putBackgroundColor(int color) {
        Prefers.put("background_color", color);
    }

    public static int getThemeColor() {
        return Prefers.getInt("theme_color", -1);
    }

    public static void putThemeColor(int color) {
        Prefers.put("theme_color", color);
    }

    public static int getWallColor() {
        // 纯色背景下没有壁纸可以取色，主题种子色直接跟随背景色。
        return isWallSolid() ? getBackgroundColor() : Prefers.getInt("wall_color", 0);
    }

    public static void putWallColor(int color) {
        Prefers.put("wall_color", color);
    }

    public static int getWallBlur() {
        return Math.clamp(Prefers.getInt("wall_blur"), MIN_WALL_BLUR, MAX_WALL_BLUR);
    }

    public static void putWallBlur(int blur) {
        Prefers.put("wall_blur", Math.clamp(blur, MIN_WALL_BLUR, MAX_WALL_BLUR));
    }

    public static int getWallBlurRadius() {
        switch (getWallBlur()) {
            case 1:
                return ResUtil.dp2px(12);
            case 2:
                return ResUtil.dp2px(24);
            default:
                return 0;
        }
    }

    public static int getDynamicColor() {
        int color = getThemeColor();
        if (color == -1) return 0;
        return color != 0 ? color : getWallColor();
    }

    public static int getSiteMode() {
        return Math.clamp(Prefers.getInt("site_mode"), MIN_SITE_MODE, MAX_SITE_MODE);
    }

    public static void putSiteMode(int mode) {
        Prefers.put("site_mode", Math.clamp(mode, MIN_SITE_MODE, MAX_SITE_MODE));
    }

    public static int getSyncMode() {
        return Math.clamp(Prefers.getInt("sync_mode"), MIN_SYNC_MODE, MAX_SYNC_MODE);
    }

    public static void putSyncMode(int mode) {
        Prefers.put("sync_mode", Math.clamp(mode, MIN_SYNC_MODE, MAX_SYNC_MODE));
    }

    public static boolean isIncognito() {
        return Prefers.getBoolean("incognito");
    }

    public static void putIncognito(boolean incognito) {
        Prefers.put("incognito", incognito);
    }

    public static boolean getUpdate() {
        return Prefers.getBoolean("update", true);
    }

    public static void putUpdate(boolean update) {
        Prefers.put("update", update);
    }

    public static boolean isAdblock() {
        return Prefers.getBoolean("adblock", true);
    }

    public static void putAdblock(boolean adblock) {
        Prefers.put("adblock", adblock);
    }

    public static boolean isZhuyin() {
        return Prefers.getBoolean("zhuyin");
    }

    public static void putZhuyin(boolean zhuyin) {
        Prefers.put("zhuyin", zhuyin);
    }
}
