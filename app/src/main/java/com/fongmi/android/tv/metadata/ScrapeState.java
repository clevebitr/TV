package com.fongmi.android.tv.metadata;

import androidx.annotation.Nullable;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 刮削面板条目快照：主来源、条目配置、各来源角色/状态、当前资料与字段缺口。 */
public final class ScrapeState {

    private static final List<String> MISSING_FIELD_KEYS = Collections.unmodifiableList(java.util.Arrays.asList(
            MediaMetadata.FIELD_POSTER_URL, MediaMetadata.FIELD_BACKDROP_URL, MediaMetadata.FIELD_OVERVIEW,
            MediaMetadata.FIELD_YEAR, MediaMetadata.FIELD_AREA, MediaMetadata.FIELD_GENRES,
            MediaMetadata.FIELD_DIRECTORS, MediaMetadata.FIELD_WRITERS, MediaMetadata.FIELD_PRODUCTION_COMPANIES,
            MediaMetadata.FIELD_CAST, MediaMetadata.FIELD_RATING, MediaMetadata.FIELD_COMMENTS,
            MediaMetadata.FIELD_RUNTIME_MINUTES, MediaMetadata.FIELD_CONTENT_RATING, MediaMetadata.FIELD_EPISODES));

    private final String primaryProviderId;
    private final String primarySourceName;
    private final boolean overrideExisting;
    private final List<ScrapeSourceInfo> sources;
    @Nullable
    private final MediaMetadata metadata;
    private final List<String> missingFields;
    private final Map<String, String> fieldSources;

    ScrapeState(String primaryProviderId, String primarySourceName, boolean overrideExisting, @Nullable List<ScrapeSourceInfo> sources, @Nullable MediaMetadata metadata) {
        this.primaryProviderId = primaryProviderId == null ? "" : primaryProviderId;
        this.primarySourceName = primarySourceName == null ? "" : primarySourceName;
        this.overrideExisting = overrideExisting;
        this.sources = sources == null || sources.isEmpty() ? Collections.emptyList() : Collections.unmodifiableList(new ArrayList<>(sources));
        this.metadata = metadata;
        this.missingFields = Collections.unmodifiableList(computeMissingFields(metadata));
        this.fieldSources = metadata == null || metadata.getFieldSources().isEmpty()
                ? Collections.emptyMap()
                : Collections.unmodifiableMap(new LinkedHashMap<>(metadata.getFieldSources()));
    }

    /** 补全页展示与字段缺口判定共用的关键字段清单，避免 UI 重复维护。 */
    public static List<String> criticalFields() {
        return MISSING_FIELD_KEYS;
    }

    private static List<String> computeMissingFields(@Nullable MediaMetadata metadata) {
        List<String> missing = new ArrayList<>();
        for (String key : MISSING_FIELD_KEYS) {
            if (metadata == null || !metadata.hasFieldValue(key)) missing.add(key);
        }
        return missing;
    }

    public String getPrimaryProviderId() {
        return primaryProviderId;
    }

    public String getPrimarySourceName() {
        return primarySourceName;
    }

    public boolean getOverrideExisting() {
        return overrideExisting;
    }

    public List<ScrapeSourceInfo> getSources() {
        return sources;
    }

    @Nullable
    public MediaMetadata getMetadata() {
        return metadata;
    }

    public List<String> getMissingFields() {
        return missingFields;
    }

    public Map<String, String> getFieldSources() {
        return fieldSources;
    }
}
