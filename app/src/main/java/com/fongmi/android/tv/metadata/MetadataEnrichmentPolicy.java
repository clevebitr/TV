package com.fongmi.android.tv.metadata;

import androidx.annotation.Nullable;

import java.util.ArrayList;
import java.util.List;

/**
 * 补全策略：主源顺序、候补源优先级、能力缺口判定、尝试上限与看门狗时长都收敛在这里。
 * 编排器只按策略执行与管生命周期，聚合器只按策略挑选候补源并合并字段。
 */
final class MetadataEnrichmentPolicy {

    /** 单次聚合最多尝试的候补源数量，避免一次详情请求串联过多搜索与详情接口。 */
    static final int MAX_SECONDARY = 3;
    /** 分集剧照回退最多尝试的来源数量。 */
    static final int MAX_STILLS_SOURCES = 3;
    /** 聚合看门狗：豆瓣等评价源按 0.5 请求/秒限流，串行搜索、详情与短评可能超过 15 秒。 */
    static final long AGGREGATE_TIMEOUT_MS = 20_000L;
    /** 剧照回退看门狗：超时后保持无剧照降级，不阻塞其它展示。 */
    static final long STILLS_TIMEOUT_MS = 12_000L;
    /** 主源异步增强最长等待：来源漏回调时也要收尾，避免任务一直挂在运行表中。 */
    static final long ENHANCEMENT_TIMEOUT_MS = 30_000L;

    private MetadataEnrichmentPolicy() {
    }

    /** 主源顺序按类型决定，未配置 Key 或关闭的来源直接跳过。 */
    static List<MetadataProvider> primaryOrder(VodQuery query, List<MetadataProvider> allProviders) {
        List<String> ids = new ArrayList<>();
        if (query.anime) {
            ids.add(BangumiProvider.ID);
            ids.add(AniListProvider.ID);
            ids.add(TmdbProvider.ID);
            ids.add(OmdbProvider.ID);
            ids.add(DoubanProvider.ID);
            ids.add(WikidataProvider.ID);
        } else if ("tv".equals(query.mediaType)) {
            ids.add(TmdbProvider.ID);
            ids.add(OmdbProvider.ID);
            ids.add(TvMazeProvider.ID);
            ids.add(DoubanProvider.ID);
            // 非动画剧集同样接入 Bangumi 的三次元条目，兜底韩剧、日剧与国产剧
            ids.add(BangumiProvider.ID);
            ids.add(WikidataProvider.ID);
        } else {
            ids.add(TmdbProvider.ID);
            ids.add(OmdbProvider.ID);
            ids.add(DoubanProvider.ID);
            ids.add(WikidataProvider.ID);
        }
        List<MetadataProvider> result = new ArrayList<>();
        for (String id : ids) addAvailable(result, find(allProviders, id));
        return result;
    }

    /** 候补源顺序：条目已有保存配置时严格按配置启用顺序尝试全部启用来源，否则按能力优先最多 3 个。 */
    static List<MetadataProvider> secondaryOrder(MetadataProvider primaryProvider, List<MetadataProvider> orderedProviders, List<MetadataProvider> allProviders, List<MetadataCapability> priorities) {
        return secondaryOrder(primaryProvider, orderedProviders, allProviders, priorities, null);
    }

    static List<MetadataProvider> secondaryOrder(MetadataProvider primaryProvider, List<MetadataProvider> orderedProviders, List<MetadataProvider> allProviders, List<MetadataCapability> priorities, @Nullable ScrapeConfig config) {
        if (config != null) return configuredOrder(primaryProvider, allProviders, config, null);
        List<MetadataProvider> result = new ArrayList<>();
        for (MetadataCapability capability : priorities) {
            addSecondary(result, orderedProviders, primaryProvider, capability);
            addSecondary(result, allProviders, primaryProvider, capability);
        }
        addSecondary(result, orderedProviders, primaryProvider, null);
        addSecondary(result, allProviders, primaryProvider, null);
        return limit(result, MAX_SECONDARY);
    }

    /** 剧照回退来源顺序：有条目配置时严格按配置启用顺序，否则按默认策略最多 3 个。 */
    static List<MetadataProvider> stillsOrder(@Nullable MetadataProvider primaryProvider, List<MetadataProvider> orderedProviders, List<MetadataProvider> allProviders) {
        return stillsOrder(primaryProvider, orderedProviders, allProviders, null);
    }

    static List<MetadataProvider> stillsOrder(@Nullable MetadataProvider primaryProvider, List<MetadataProvider> orderedProviders, List<MetadataProvider> allProviders, @Nullable ScrapeConfig config) {
        if (config != null) return configuredOrder(primaryProvider, allProviders, config, MetadataCapability.EPISODE_STILLS);
        List<MetadataProvider> result = new ArrayList<>();
        addStillsSource(result, orderedProviders, primaryProvider);
        addStillsSource(result, allProviders, primaryProvider);
        return limit(result, MAX_STILLS_SOURCES);
    }

    /** 条目配置模式：按配置顺序包含全部启用候补，跳过主源、停用与不可用来源，不按能力重排也不设上限。 */
    private static List<MetadataProvider> configuredOrder(@Nullable MetadataProvider primaryProvider, List<MetadataProvider> allProviders, ScrapeConfig config, @Nullable MetadataCapability required) {
        List<MetadataProvider> result = new ArrayList<>();
        for (String id : config.getSecondaryOrder()) {
            MetadataProvider provider = find(allProviders, id);
            if (provider == null || !provider.isAvailable()) continue;
            if (primaryProvider != null && provider.id().equals(primaryProvider.id())) continue;
            if (required != null && !provider.capabilities().contains(required)) continue;
            if (!containsId(result, provider.id())) result.add(provider);
        }
        return result;
    }

    /** 聚合/回退时需要优先补齐的能力，按缺口重要度排序。 */
    static List<MetadataCapability> supplementPriorities(VodQuery query, @Nullable MediaMetadata metadata) {
        List<MetadataCapability> priorities = new ArrayList<>(2);
        if (metadata == null || metadata.getComments().isEmpty()) priorities.add(MetadataCapability.REVIEWS);
        if (needsEpisodeStills(query, metadata)) priorities.add(MetadataCapability.EPISODE_STILLS);
        return priorities;
    }

    /** 缺口判定：关键字段为空或不足、或缺少短评时认为需要向其它源补位。 */
    static boolean needsSupplement(VodQuery query, @Nullable MediaMetadata metadata) {
        if (metadata == null) return true;
        if (needsKeySupplement(query, metadata)) return true;
        return metadata.getComments().isEmpty();
    }

    /** 关键字段缺口判定，不含短评；短评只在剩余候补源能提供评价时继续补。 */
    static boolean needsKeySupplement(VodQuery query, @Nullable MediaMetadata metadata) {
        if (metadata == null) return true;
        String mediaType = query == null ? null : query.mediaType;
        for (String key : KEY_SUPPLEMENT_FIELDS) {
            if (isKeyFieldMissing(mediaType, metadata, key)) return true;
        }
        return false;
    }

    private static final List<String> KEY_SUPPLEMENT_FIELDS = List.of(
            MediaMetadata.FIELD_RATING, MediaMetadata.FIELD_CAST, MediaMetadata.FIELD_DIRECTORS,
            MediaMetadata.FIELD_WRITERS, MediaMetadata.FIELD_PRODUCTION_COMPANIES, MediaMetadata.FIELD_GENRES,
            MediaMetadata.FIELD_OVERVIEW, MediaMetadata.FIELD_POSTER_URL, MediaMetadata.FIELD_AREA,
            MediaMetadata.FIELD_YEAR, MediaMetadata.FIELD_RUNTIME_MINUTES, MediaMetadata.FIELD_EPISODES);

    /** 字段是否适用于当前媒体类型：电影不要求分集字段。 */
    static boolean isKeyFieldApplicable(@Nullable String mediaType, @Nullable String key) {
        if (MediaMetadata.FIELD_EPISODES.equals(key)) return !"movie".equals(mediaType);
        return key != null;
    }

    /** 关键字段缺口口径：补全页与 needsKeySupplement 共用，演员少于 3 人视为缺口，分集仅剧集适用。 */
    static boolean isKeyFieldMissing(@Nullable String mediaType, @Nullable MediaMetadata metadata, @Nullable String key) {
        if (metadata == null || key == null) return true;
        switch (key) {
            case MediaMetadata.FIELD_RATING:
                return metadata.getRating() == null;
            case MediaMetadata.FIELD_CAST:
                return metadata.getCast().size() < 3;
            case MediaMetadata.FIELD_DIRECTORS:
                return metadata.getDirectors().isEmpty();
            case MediaMetadata.FIELD_WRITERS:
                return metadata.getWriters().isEmpty();
            case MediaMetadata.FIELD_PRODUCTION_COMPANIES:
                return metadata.getProductionCompanies().isEmpty();
            case MediaMetadata.FIELD_GENRES:
                return metadata.getGenres().isEmpty();
            case MediaMetadata.FIELD_OVERVIEW:
                return isBlank(metadata.getOverview());
            case MediaMetadata.FIELD_POSTER_URL:
                return isBlank(metadata.getPosterUrl());
            case MediaMetadata.FIELD_AREA:
                return isBlank(metadata.getArea());
            case MediaMetadata.FIELD_YEAR:
                return isBlank(metadata.getYear());
            case MediaMetadata.FIELD_RUNTIME_MINUTES:
                return metadata.getRuntimeMinutes() <= 0;
            case MediaMetadata.FIELD_EPISODES:
                return "tv".equals(mediaType) && metadata.getEpisodes().isEmpty();
            default:
                return !metadata.hasFieldValue(key);
        }
    }

    /** 分集剧照缺口：剧集尚无分集列表，或已有分集里仍有剧集没有剧照。 */
    static boolean needsEpisodeStills(@Nullable VodQuery query, @Nullable MediaMetadata metadata) {
        if (query == null || metadata == null || !"tv".equals(query.mediaType)) return false;
        List<EpisodeInfo> episodes = metadata.getEpisodes();
        if (episodes.isEmpty()) return true;
        for (EpisodeInfo info : episodes) {
            if (info != null && isBlank(info.getStillUrl())) return true;
        }
        return false;
    }

    private static void addAvailable(List<MetadataProvider> result, @Nullable MetadataProvider provider) {
        if (provider != null && provider.isAvailable() && !result.contains(provider)) result.add(provider);
    }

    private static void addSecondary(List<MetadataProvider> result, @Nullable List<MetadataProvider> source, MetadataProvider primaryProvider, @Nullable MetadataCapability required) {
        if (source == null) return;
        for (MetadataProvider provider : source) {
            if (provider == null || !provider.isAvailable()) continue;
            if (provider == primaryProvider || provider.id().equals(primaryProvider.id())) continue;
            if (required != null && !provider.capabilities().contains(required)) continue;
            if (!containsId(result, provider.id())) result.add(provider);
        }
    }

    private static void addStillsSource(List<MetadataProvider> result, @Nullable List<MetadataProvider> source, @Nullable MetadataProvider primaryProvider) {
        if (source == null) return;
        for (MetadataProvider provider : source) {
            if (provider == null || !provider.isAvailable()) continue;
            if (primaryProvider != null && provider.id().equals(primaryProvider.id())) continue;
            if (!provider.capabilities().contains(MetadataCapability.EPISODE_STILLS)) continue;
            if (!containsId(result, provider.id())) result.add(provider);
        }
    }

    private static boolean containsId(List<MetadataProvider> providers, String id) {
        for (MetadataProvider item : providers) {
            if (item.id().equals(id)) return true;
        }
        return false;
    }

    @Nullable
    private static MetadataProvider find(List<MetadataProvider> allProviders, @Nullable String id) {
        if (id == null || id.isEmpty()) return null;
        for (MetadataProvider provider : allProviders) {
            if (provider != null && provider.id().equals(id)) return provider;
        }
        return null;
    }

    private static List<MetadataProvider> limit(List<MetadataProvider> providers, int max) {
        if (providers.size() <= max) return providers;
        return new ArrayList<>(providers.subList(0, max));
    }

    static boolean isBlank(@Nullable String value) {
        return value == null || value.trim().isEmpty();
    }
}
