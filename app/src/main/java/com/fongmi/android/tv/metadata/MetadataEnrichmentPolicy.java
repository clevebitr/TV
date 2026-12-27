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
    /** 聚合看门狗：豆瓣等评价源按 0.5 请求/秒限流，串行搜索、详情与短评至少需要数秒。 */
    static final long AGGREGATE_TIMEOUT_MS = 10_000L;
    /** 剧照回退看门狗：超时后保持无剧照降级，不阻塞其它展示。 */
    static final long STILLS_TIMEOUT_MS = 12_000L;
    /** 主源异步增强最长等待：来源漏回调时也要收尾，避免任务一直挂在运行表中。 */
    static final long ENHANCEMENT_TIMEOUT_MS = 30_000L;
    /** 候补候选标题相似度下限，防止把衍生剧资料并进主条目。 */
    static final double TITLE_SIMILARITY_FLOOR = 0.9;
    /** 提供方按别名搜索时会给首位候选兜底提分，达到该分数同样视为可信命中。 */
    static final double ALIAS_SCORE_FLOOR = 88.0;

    private MetadataEnrichmentPolicy() {
    }

    /** 主源顺序按类型决定，未配置 Key 或关闭的来源直接跳过；指定源重试成功后的偏好只前移不锁定。 */
    static List<MetadataProvider> primaryOrder(VodQuery query, List<MetadataProvider> allProviders, @Nullable String preferredId) {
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
        moveToFront(result, find(allProviders, preferredId));
        return result;
    }

    /** 指定源重试：目标来源优先，失败后按常规顺序并补齐其余可用源回落，不会一次失败就无路可走。 */
    static List<MetadataProvider> retryOrder(VodQuery query, @Nullable MetadataProvider target, List<MetadataProvider> allProviders) {
        List<MetadataProvider> result = new ArrayList<>();
        if (target != null && target.isAvailable()) result.add(target);
        for (MetadataProvider provider : primaryOrder(query, allProviders, null)) {
            if (!result.contains(provider)) result.add(provider);
        }
        for (MetadataProvider provider : allProviders) {
            if (provider != null && provider.isAvailable() && !result.contains(provider)) result.add(provider);
        }
        return result;
    }

    /** 候补源顺序：先满足短评、剧照等缺口能力，再补充其余可用源，最多尝试 {@link #MAX_SECONDARY} 个。 */
    static List<MetadataProvider> secondaryOrder(MetadataProvider primaryProvider, List<MetadataProvider> orderedProviders, List<MetadataProvider> allProviders, List<MetadataCapability> priorities) {
        List<MetadataProvider> result = new ArrayList<>();
        for (MetadataCapability capability : priorities) {
            addSecondary(result, orderedProviders, primaryProvider, capability);
            addSecondary(result, allProviders, primaryProvider, capability);
        }
        addSecondary(result, orderedProviders, primaryProvider, null);
        addSecondary(result, allProviders, primaryProvider, null);
        return limit(result, MAX_SECONDARY);
    }

    /** 剧照回退来源顺序：只取声明 EPISODE_STILLS 且可用的来源，排除当前主源，最多尝试 3 个。 */
    static List<MetadataProvider> stillsOrder(@Nullable MetadataProvider primaryProvider, List<MetadataProvider> orderedProviders, List<MetadataProvider> allProviders) {
        List<MetadataProvider> result = new ArrayList<>();
        addStillsSource(result, orderedProviders, primaryProvider);
        addStillsSource(result, allProviders, primaryProvider);
        return limit(result, MAX_STILLS_SOURCES);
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
        if (metadata.getRating() == null) return true;
        if (metadata.getCast().size() < 3) return true;
        if (metadata.getDirectors().isEmpty()) return true;
        if (metadata.getWriters().isEmpty()) return true;
        if (metadata.getProductionCompanies().isEmpty()) return true;
        if (metadata.getGenres().isEmpty()) return true;
        if (isBlank(metadata.getOverview())) return true;
        if (isBlank(metadata.getPosterUrl())) return true;
        if (isBlank(metadata.getArea()) || isBlank(metadata.getYear())) return true;
        if (metadata.getRuntimeMinutes() <= 0) return true;
        if (query != null && "tv".equals(query.mediaType) && metadata.getEpisodes().isEmpty()) return true;
        return false;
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

    /** 严格筛选候补候选：年份与季号相近、标题或原名高度一致（或别名提分命中），避免误并入衍生剧。 */
    @Nullable
    static MetadataCandidate pickStrictCandidate(VodQuery query, @Nullable List<MetadataCandidate> candidates) {
        if (candidates == null) return null;
        MetadataCandidate best = null;
        for (MetadataCandidate candidate : candidates) {
            if (!isStrictCandidateValid(query, candidate)) continue;
            if (best == null || candidate.score > best.score) best = candidate;
        }
        return best;
    }

    private static boolean isStrictCandidateValid(VodQuery query, @Nullable MetadataCandidate candidate) {
        if (candidate == null || candidate.externalId == null || candidate.externalId.isEmpty()) return false;
        String queryImdb = query.imdbId == null ? "" : query.imdbId;
        String candidateImdb = candidate.imdbId == null ? "" : candidate.imdbId;
        if (!queryImdb.isEmpty() && !candidateImdb.isEmpty()) return queryImdb.equals(candidateImdb);
        if (candidate.score < TitleMatcher.MATCH_THRESHOLD) return false;
        if (query.year > 0 && candidate.year > 0 && Math.abs(query.year - candidate.year) > 1) return false;
        if (query.season > 0 && candidate.season > 0 && candidate.season != query.season) return false;
        double similarity = TitleMatcher.similarity(query.normalizedTitle, TitleMatcher.normalize(candidate.title));
        if (candidate.originalTitle != null && !candidate.originalTitle.isEmpty()) {
            similarity = Math.max(similarity, TitleMatcher.similarity(query.normalizedTitle, TitleMatcher.normalize(candidate.originalTitle)));
        }
        return similarity >= TITLE_SIMILARITY_FLOOR || candidate.score >= ALIAS_SCORE_FLOOR;
    }

    private static void addAvailable(List<MetadataProvider> result, @Nullable MetadataProvider provider) {
        if (provider != null && provider.isAvailable() && !result.contains(provider)) result.add(provider);
    }

    private static void moveToFront(List<MetadataProvider> providers, @Nullable MetadataProvider target) {
        if (target == null || !providers.remove(target)) return;
        providers.add(0, target);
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
