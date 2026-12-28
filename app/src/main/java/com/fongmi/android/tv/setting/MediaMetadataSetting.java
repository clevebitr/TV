package com.fongmi.android.tv.setting;

import com.github.catvod.utils.Prefers;

/** 影视资料补全设置。 */
public class MediaMetadataSetting {

    public static final String KEY_ENRICH_ENABLED = "metadata_enrich_enabled";
    public static final String KEY_TMDB_KEY = "metadata_tmdb_key";
    public static final String KEY_TMDB_ENABLED = "metadata_tmdb_enabled";
    public static final String KEY_OMDB_KEY = "metadata_omdb_key";
    public static final String KEY_OMDB_ENABLED = "metadata_omdb_enabled";
    public static final String KEY_BANGUMI_ENABLED = "metadata_bangumi_enabled";
    public static final String KEY_ANILIST_ENABLED = "metadata_anilist_enabled";
    public static final String KEY_TVMAZE_ENABLED = "metadata_tvmaze_enabled";
    public static final String KEY_WIKIDATA_ENABLED = "metadata_wikidata_enabled";
    public static final String KEY_DOUBAN_ENABLED = "metadata_douban_enabled";
    public static final String KEY_TRANSLATE_ENABLED = "metadata_translate_enabled";
    public static final String KEY_OVERRIDE = "metadata_override";
    public static final String KEY_CACHE_DAYS = "metadata_cache_days";

    public static final int MIN_CACHE_DAYS = 1;
    public static final int MAX_CACHE_DAYS = 180;
    public static final int DEFAULT_CACHE_DAYS = 14;

    public static boolean isEnrichEnabled() {
        return Prefers.getBoolean(KEY_ENRICH_ENABLED, true);
    }

    public static boolean isEnabled() {
        return isEnrichEnabled();
    }

    public static void putEnrichEnabled(boolean enabled) {
        Prefers.put(KEY_ENRICH_ENABLED, enabled);
    }

    public static void putEnabled(boolean enabled) {
        putEnrichEnabled(enabled);
    }

    public static String getTmdbKey() {
        String key = Prefers.getString(KEY_TMDB_KEY, "");
        return key == null ? "" : key.trim();
    }

    public static void putTmdbKey(String key) {
        String value = key == null ? "" : key.trim();
        if (value.equals(getTmdbKey())) return;
        Prefers.put(KEY_TMDB_KEY, value);
    }

    public static boolean isTmdbEnabled() {
        return Prefers.getBoolean(KEY_TMDB_ENABLED, true);
    }

    public static void putTmdbEnabled(boolean enabled) {
        Prefers.put(KEY_TMDB_ENABLED, enabled);
    }

    public static String getOmdbKey() {
        String key = Prefers.getString(KEY_OMDB_KEY, "");
        return key == null ? "" : key.trim();
    }

    public static void putOmdbKey(String key) {
        String value = key == null ? "" : key.trim();
        if (value.equals(getOmdbKey())) return;
        Prefers.put(KEY_OMDB_KEY, value);
    }

    public static boolean isOmdbEnabled() {
        return Prefers.getBoolean(KEY_OMDB_ENABLED, true);
    }

    public static void putOmdbEnabled(boolean enabled) {
        Prefers.put(KEY_OMDB_ENABLED, enabled);
    }

    public static boolean isBangumiEnabled() {
        return Prefers.getBoolean(KEY_BANGUMI_ENABLED, true);
    }

    public static void putBangumiEnabled(boolean enabled) {
        Prefers.put(KEY_BANGUMI_ENABLED, enabled);
    }

    public static boolean isAniListEnabled() {
        return Prefers.getBoolean(KEY_ANILIST_ENABLED, true);
    }

    public static void putAniListEnabled(boolean enabled) {
        Prefers.put(KEY_ANILIST_ENABLED, enabled);
    }

    public static boolean isTvMazeEnabled() {
        return Prefers.getBoolean(KEY_TVMAZE_ENABLED, true);
    }

    public static void putTvMazeEnabled(boolean enabled) {
        Prefers.put(KEY_TVMAZE_ENABLED, enabled);
    }

    public static boolean isWikidataEnabled() {
        return Prefers.getBoolean(KEY_WIKIDATA_ENABLED, true);
    }

    public static void putWikidataEnabled(boolean enabled) {
        Prefers.put(KEY_WIKIDATA_ENABLED, enabled);
    }

    public static boolean isDoubanEnabled() {
        return Prefers.getBoolean(KEY_DOUBAN_ENABLED, true);
    }

    public static void putDoubanEnabled(boolean enabled) {
        Prefers.put(KEY_DOUBAN_ENABLED, enabled);
    }

    public static boolean isTranslateEnabled() {
        return Prefers.getBoolean(KEY_TRANSLATE_ENABLED, true);
    }

    public static void putTranslateEnabled(boolean enabled) {
        if (enabled == isTranslateEnabled()) return;
        Prefers.put(KEY_TRANSLATE_ENABLED, enabled);
    }

    public static boolean isOverride() {
        return Prefers.getBoolean(KEY_OVERRIDE, false);
    }

    public static boolean isOverrideEnabled() {
        return isOverride();
    }

    public static void putOverride(boolean override) {
        Prefers.put(KEY_OVERRIDE, override);
    }

    public static int getCacheDays() {
        int value = Prefers.getInt(KEY_CACHE_DAYS, DEFAULT_CACHE_DAYS);
        return Math.clamp(value, MIN_CACHE_DAYS, MAX_CACHE_DAYS);
    }

    public static void putCacheDays(int days) {
        Prefers.put(KEY_CACHE_DAYS, Math.clamp(days, MIN_CACHE_DAYS, MAX_CACHE_DAYS));
    }

    public static long getCacheTtlMillis() {
        return getCacheDays() * 24L * 60L * 60L * 1000L;
    }


    // OMDb 每日免费额度计数：集中由设置类读写，避免业务包直接操作 Prefers。
    private static final String KEY_OMDB_QUOTA_DATE = "metadata_omdb_quota_date";
    private static final String KEY_OMDB_QUOTA_COUNT = "metadata_omdb_quota_count";
    private static final String KEY_OMDB_QUOTA_KEY = "metadata_omdb_quota_key";

    public static String getOmdbQuotaDate() {
        return Prefers.getString(KEY_OMDB_QUOTA_DATE, "");
    }

    public static String getOmdbQuotaKey() {
        return Prefers.getString(KEY_OMDB_QUOTA_KEY, "");
    }

    public static int getOmdbQuotaCount() {
        return Prefers.getInt(KEY_OMDB_QUOTA_COUNT, 0);
    }

    public static void putOmdbQuotaCount(int count) {
        Prefers.put(KEY_OMDB_QUOTA_COUNT, count);
    }

    public static void putOmdbQuota(String date, String key, int count) {
        Prefers.put(KEY_OMDB_QUOTA_DATE, date);
        Prefers.put(KEY_OMDB_QUOTA_KEY, key);
        Prefers.put(KEY_OMDB_QUOTA_COUNT, count);
    }
}
