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
    private final List<String> criticalFields;
    private final List<String> missingFields;
    private final Map<String, String> fieldSources;
    @Nullable
    private final List<String> secondaryOrder;

    ScrapeState(String primaryProviderId, String primarySourceName, boolean overrideExisting, @Nullable List<ScrapeSourceInfo> sources, @Nullable MediaMetadata metadata, @Nullable String mediaType, @Nullable List<String> secondaryOrder) {
        this.primaryProviderId = primaryProviderId == null ? "" : primaryProviderId;
        this.primarySourceName = primarySourceName == null ? "" : primarySourceName;
        this.overrideExisting = overrideExisting;
        this.sources = sources == null || sources.isEmpty() ? Collections.emptyList() : Collections.unmodifiableList(new ArrayList<>(sources));
        this.metadata = metadata;
        this.criticalFields = Collections.unmodifiableList(computeCriticalFields(mediaType));
        this.missingFields = Collections.unmodifiableList(computeMissingFields(mediaType, metadata, criticalFields));
        this.fieldSources = metadata == null || metadata.getFieldSources().isEmpty()
                ? Collections.emptyMap()
                : Collections.unmodifiableMap(new LinkedHashMap<>(metadata.getFieldSources()));
        this.secondaryOrder = secondaryOrder == null ? null : Collections.unmodifiableList(new ArrayList<>(secondaryOrder));
    }

    /** 兼容旧调用的全量关键字段清单；按媒体类型适用的字段以实例 {@link #getCriticalFields()} 为准。 */
    public static List<String> criticalFields() {
        return MISSING_FIELD_KEYS;
    }

    private static List<String> computeCriticalFields(@Nullable String mediaType) {
        List<String> fields = new ArrayList<>();
        for (String key : MISSING_FIELD_KEYS) {
            if (MetadataEnrichmentPolicy.isKeyFieldApplicable(mediaType, key)) fields.add(key);
        }
        return fields;
    }

    private static List<String> computeMissingFields(@Nullable String mediaType, @Nullable MediaMetadata metadata, List<String> fields) {
        List<String> missing = new ArrayList<>();
        for (String key : fields) {
            if (MetadataEnrichmentPolicy.isKeyFieldMissing(mediaType, metadata, key)) missing.add(key);
        }
        return missing;
    }

    public String getPrimaryProviderId() {
        return primaryProviderId;
    }

    public String getPrimarySourceName() {
        return primarySourceName;
    }

    public boolean isOverrideExisting() {
        return overrideExisting;
    }

    public List<ScrapeSourceInfo> getSources() {
        return sources;
    }

    @Nullable
    public MediaMetadata getMetadata() {
        return metadata;
    }

    /** 当前媒体类型适用的关键字段清单：电影不包含分集字段。 */
    public List<String> getCriticalFields() {
        return criticalFields;
    }

    public List<String> getMissingFields() {
        return missingFields;
    }

    /** 用户已保存的完整候补顺序（含停用/缺 Key 来源）；未保存条目配置时为 null。 */
    @Nullable
    public List<String> getSecondaryOrder() {
        return secondaryOrder;
    }

    public Map<String, String> getFieldSources() {
        return fieldSources;
    }
}
