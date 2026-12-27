package com.fongmi.android.tv.metadata;

import androidx.annotation.Nullable;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 跨源聚合补位：主源结果先展示，再按顺序向其它可用源补齐缺失字段。
 * 主源字段优先且不被覆盖，任一候补源失败或整体超时都不影响主源结果。
 */
final class MediaMetadataAggregator {

    interface Callback {
        void onResult(MediaMetadata metadata);
    }

    /** 最多尝试的候补源数量，避免一次详情请求串联过多搜索与详情接口。 */
    private static final int MAX_SECONDARY = 3;
    private static final int MAX_CAST = 20;
    private static final int MAX_COMMENTS = 15;
    /** 聚合看门狗：豆瓣等评价源按 0.5 请求/秒限流，串行搜索、详情与短评至少需要数秒。 */
    private static final long WATCHDOG_TIMEOUT_MS = 10_000L;
    private static final double TITLE_SIMILARITY_FLOOR = 0.9;
    /** 提供方按别名搜索时会给首位候选兜底提分，达到该分数同样视为可信命中。 */
    private static final double ALIAS_SCORE_FLOOR = 88.0;

    private static final ScheduledExecutorService WATCHDOG = Executors.newSingleThreadScheduledExecutor(runnable -> {
        Thread thread = new Thread(runnable, "metadata-aggregate-watchdog");
        thread.setDaemon(true);
        return thread;
    });

    private MediaMetadataAggregator() {
    }

    static boolean willSupplement(VodQuery query, MetadataProvider primaryProvider, MediaMetadata primary, List<MetadataProvider> orderedProviders, List<MetadataProvider> allProviders) {
        if (query == null || primaryProvider == null || primary == null || !needsSupplement(query, primary)) return false;
        return !secondaryProviders(primaryProvider, orderedProviders, allProviders, primary.getComments().isEmpty()).isEmpty();
    }

    static void aggregate(VodQuery query, MetadataProvider primaryProvider, MediaMetadata primary, List<MetadataProvider> orderedProviders, List<MetadataProvider> allProviders, RequestScheduler.Priority priority, Callback callback) {
        if (callback == null) return;
        if (query == null || primaryProvider == null || primary == null || !needsSupplement(query, primary)) {
            callback.onResult(primary);
            return;
        }
        List<MetadataProvider> secondaries = secondaryProviders(primaryProvider, orderedProviders, allProviders, primary.getComments().isEmpty());
        if (secondaries.isEmpty()) {
            callback.onResult(primary);
            return;
        }
        AtomicBoolean finished = new AtomicBoolean(false);
        AtomicReference<MediaMetadata> best = new AtomicReference<>(primary);
        AtomicReference<ScheduledFuture<?>> watchdog = new AtomicReference<>();
        Runnable finish = () -> {
            if (!finished.compareAndSet(false, true)) return;
            ScheduledFuture<?> future = watchdog.get();
            if (future != null) future.cancel(false);
            callback.onResult(best.get());
        };
        watchdog.set(WATCHDOG.schedule(finish, WATCHDOG_TIMEOUT_MS, TimeUnit.MILLISECONDS));
        try {
            tryNext(query, primaryProvider, secondaries, 0, priority, best, finished, finish);
        } catch (Throwable ignored) {
            finish.run();
        }
    }

    /** 缺口判定：关键字段为空或不足、或缺少短评时认为需要向其它源补位。 */
    static boolean needsSupplement(VodQuery query, @Nullable MediaMetadata metadata) {
        if (metadata == null) return true;
        if (needsKeySupplement(query, metadata)) return true;
        return metadata.getComments().isEmpty();
    }

    /** 关键字段缺口判定，不含短评；短评只在剩余候补源能提供评价时继续补。 */
    private static boolean needsKeySupplement(VodQuery query, @Nullable MediaMetadata metadata) {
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

    /** 候补源顺序：缺短评时把能提供评价的源排在前面，再补其余源，最多 3 个。 */
    private static List<MetadataProvider> secondaryProviders(MetadataProvider primaryProvider, List<MetadataProvider> orderedProviders, List<MetadataProvider> allProviders, boolean preferReviews) {
        List<MetadataProvider> result = new ArrayList<>();
        if (preferReviews) {
            addSecondary(result, orderedProviders, primaryProvider, true);
            addSecondary(result, allProviders, primaryProvider, true);
            addSecondary(result, orderedProviders, primaryProvider, false);
            addSecondary(result, allProviders, primaryProvider, false);
        } else {
            addSecondary(result, orderedProviders, primaryProvider, null);
            addSecondary(result, allProviders, primaryProvider, null);
        }
        if (result.size() > MAX_SECONDARY) return new ArrayList<>(result.subList(0, MAX_SECONDARY));
        return result;
    }

    private static void addSecondary(List<MetadataProvider> result, @Nullable List<MetadataProvider> source, MetadataProvider primaryProvider, @Nullable Boolean requireReviews) {
        if (source == null) return;
        for (MetadataProvider provider : source) {
            if (provider == null || !provider.isAvailable()) continue;
            if (provider == primaryProvider || provider.id().equals(primaryProvider.id())) continue;
            if (requireReviews != null && provider.providesReviews() != requireReviews) continue;
            boolean exists = false;
            for (MetadataProvider item : result) {
                if (item.id().equals(provider.id())) {
                    exists = true;
                    break;
                }
            }
            if (!exists) result.add(provider);
        }
    }

    private static void tryNext(VodQuery query, MetadataProvider primaryProvider, List<MetadataProvider> secondaries, int index, RequestScheduler.Priority priority, AtomicReference<MediaMetadata> best, AtomicBoolean finished, Runnable finish) {
        if (finished.get()) return;
        MediaMetadata current = best.get();
        if (current == null || index >= secondaries.size()) {
            finish.run();
            return;
        }
        boolean keyGap = needsKeySupplement(query, current);
        boolean reviewGap = current.getComments().isEmpty();
        if (!keyGap && !reviewGap) {
            finish.run();
            return;
        }
        MetadataProvider provider = secondaries.get(index);
        // 只缺短评时跳过没有评价的来源，避免把聚合时间耗在 TVmaze、Wikidata 上
        if (!keyGap && !provider.providesReviews()) {
            tryNext(query, primaryProvider, secondaries, index + 1, priority, best, finished, finish);
            return;
        }
        AtomicBoolean searchHandled = new AtomicBoolean(false);
        try {
            provider.searchCandidates(query, priority, (candidates, failed) -> {
                if (finished.get() || !searchHandled.compareAndSet(false, true)) return;
                try {
                    MetadataCandidate candidate = failed || candidates == null || candidates.isEmpty() ? null : pickSecondaryCandidate(query, candidates);
                    if (candidate == null) {
                        tryNext(query, primaryProvider, secondaries, index + 1, priority, best, finished, finish);
                        return;
                    }
                    VodQuery detailQuery = query.withSeason(candidate.season > 0 ? candidate.season : query.season);
                    provider.detail(detailQuery, candidate.externalId, priority, (detail, detailFailed) -> {
                        if (finished.get()) return;
                        try {
                            if (detailFailed || detail == null) {
                                tryNext(query, primaryProvider, secondaries, index + 1, priority, best, finished, finish);
                                return;
                            }
                            MediaMetadata before = best.get();
                            MediaMetadata merged = merge(before, detail, provider);
                            if (merged != before) best.set(merged);
                            tryNext(query, primaryProvider, secondaries, index + 1, priority, best, finished, finish);
                        } catch (Throwable ignored) {
                            tryNext(query, primaryProvider, secondaries, index + 1, priority, best, finished, finish);
                        }
                    });
                } catch (Throwable ignored) {
                    tryNext(query, primaryProvider, secondaries, index + 1, priority, best, finished, finish);
                }
            });
        } catch (Throwable ignored) {
            tryNext(query, primaryProvider, secondaries, index + 1, priority, best, finished, finish);
        }
    }

    /** 严格筛选候补候选：年份与季号相近、标题或原名高度一致（或提供方别名提分命中），避免误并入衍生剧。 */
    @Nullable
    private static MetadataCandidate pickSecondaryCandidate(VodQuery query, List<MetadataCandidate> candidates) {
        MetadataCandidate best = null;
        for (MetadataCandidate candidate : candidates) {
            if (!isSecondaryCandidateValid(query, candidate)) continue;
            if (best == null || candidate.score > best.score) best = candidate;
        }
        return best;
    }

    private static boolean isSecondaryCandidateValid(VodQuery query, @Nullable MetadataCandidate candidate) {
        if (candidate == null || candidate.externalId == null || candidate.externalId.isEmpty()) return false;
        if (candidate.score < TitleMatcher.MATCH_THRESHOLD) return false;
        if (query.year > 0 && candidate.year > 0 && Math.abs(query.year - candidate.year) > 1) return false;
        if (query.season > 0 && candidate.season > 0 && candidate.season != query.season) return false;
        double similarity = TitleMatcher.similarity(query.normalizedTitle, TitleMatcher.normalize(candidate.title));
        if (candidate.originalTitle != null && !candidate.originalTitle.isEmpty()) {
            similarity = Math.max(similarity, TitleMatcher.similarity(query.normalizedTitle, TitleMatcher.normalize(candidate.originalTitle)));
        }
        return similarity >= TITLE_SIMILARITY_FLOOR || candidate.score >= ALIAS_SCORE_FLOOR;
    }

    /** 只补缺：主源已有值不覆盖，任一字段发生变化时追加次源署名。 */
    private static MediaMetadata merge(MediaMetadata primary, MediaMetadata secondary, @Nullable MetadataProvider provider) {
        if (primary == null) return secondary;
        if (secondary == null) return primary;
        MediaMetadata.Builder builder = primary.toBuilder();
        boolean changed = false;

        if (primary.getRating() == null && secondary.getRating() != null) {
            builder.rating(secondary.getRating());
            builder.ratingCount(secondary.getRatingCount());
            builder.ratingSource(secondary.getRatingSource());
            changed = true;
        } else if (primary.getRatingCount() <= 0 && secondary.getRatingCount() > 0) {
            builder.ratingCount(secondary.getRatingCount());
            changed = true;
        }

        List<CastMember> cast = mergeCast(primary.getCast(), secondary.getCast());
        if (cast.size() > primary.getCast().size()) {
            builder.cast(cast);
            changed = true;
        }

        List<String> directors = mergeStrings(primary.getDirectors(), secondary.getDirectors());
        if (directors.size() > primary.getDirectors().size()) {
            builder.directors(directors);
            changed = true;
        }
        List<String> writers = mergeStrings(primary.getWriters(), secondary.getWriters());
        if (writers.size() > primary.getWriters().size()) {
            builder.writers(writers);
            changed = true;
        }
        List<String> companies = mergeStrings(primary.getProductionCompanies(), secondary.getProductionCompanies());
        if (companies.size() > primary.getProductionCompanies().size()) {
            builder.productionCompanies(companies);
            changed = true;
        }
        List<String> genres = mergeStrings(primary.getGenres(), secondary.getGenres());
        if (genres.size() > primary.getGenres().size()) {
            builder.genres(genres);
            changed = true;
        }

        if (isBlank(primary.getOverview()) && !isBlank(secondary.getOverview())) {
            builder.overview(secondary.getOverview());
            changed = true;
        }
        if (isBlank(primary.getPosterUrl()) && !isBlank(secondary.getPosterUrl())) {
            builder.posterUrl(secondary.getPosterUrl());
            changed = true;
        }
        if (isBlank(primary.getBackdropUrl()) && !isBlank(secondary.getBackdropUrl())) {
            builder.backdropUrl(secondary.getBackdropUrl());
            changed = true;
        }
        if (isBlank(primary.getYear()) && !isBlank(secondary.getYear())) {
            builder.year(secondary.getYear());
            changed = true;
        }
        if (isBlank(primary.getArea()) && !isBlank(secondary.getArea())) {
            builder.area(secondary.getArea());
            changed = true;
        }
        if (isBlank(primary.getContentRating()) && !isBlank(secondary.getContentRating())) {
            builder.contentRating(secondary.getContentRating());
            changed = true;
        }
        if (isBlank(primary.getOriginalTitle()) && !isBlank(secondary.getOriginalTitle())) {
            builder.originalTitle(secondary.getOriginalTitle());
            changed = true;
        }
        if (primary.getRuntimeMinutes() <= 0 && secondary.getRuntimeMinutes() > 0) {
            builder.runtimeMinutes(secondary.getRuntimeMinutes());
            changed = true;
        }
        if (primary.getEpisodes().isEmpty() && !secondary.getEpisodes().isEmpty()) {
            builder.episodes(secondary.getEpisodes());
            changed = true;
        }
        List<MediaComment> comments = mergeComments(primary.getComments(), secondary.getComments());
        if (comments.size() > primary.getComments().size()) {
            builder.comments(comments);
            changed = true;
        }

        if (!changed) return primary;
        String addition = secondary.getAttribution();
        if (isBlank(addition) && provider != null) addition = provider.attribution();
        builder.attribution(appendAttribution(primary.getAttribution(), addition));
        return builder.build();
    }

    /** 按姓名与原名去重合并演员列表，总数上限 20，主源顺序不变。 */
    private static List<CastMember> mergeCast(List<CastMember> primary, List<CastMember> secondary) {
        List<CastMember> merged = new ArrayList<>(primary);
        Set<String> seen = new HashSet<>();
        for (CastMember member : primary) {
            if (member == null) continue;
            addCastKeys(seen, member);
        }
        for (CastMember member : secondary) {
            if (merged.size() >= MAX_CAST) break;
            if (member == null) continue;
            List<String> keys = castKeys(member);
            if (keys.isEmpty()) continue;
            boolean duplicate = false;
            for (String key : keys) {
                if (seen.contains(key)) {
                    duplicate = true;
                    break;
                }
            }
            if (duplicate) continue;
            seen.addAll(keys);
            merged.add(member);
        }
        return merged;
    }

    private static void addCastKeys(Set<String> seen, CastMember member) {
        seen.addAll(castKeys(member));
    }

    private static List<String> castKeys(CastMember member) {
        List<String> keys = new ArrayList<>(2);
        String name = castKey(member.getName());
        if (!name.isEmpty()) keys.add(name);
        String original = castKey(member.getOriginalName());
        if (!original.isEmpty() && !original.equals(name)) keys.add(original);
        return keys;
    }

    /** 短评按作者与正文去重，主源顺序在前，总数上限 15 条。 */
    private static List<MediaComment> mergeComments(List<MediaComment> primary, List<MediaComment> secondary) {
        List<MediaComment> merged = new ArrayList<>(primary);
        Set<String> seen = new HashSet<>();
        for (MediaComment comment : primary) {
            if (comment == null) continue;
            String key = commentKey(comment);
            if (!key.isEmpty()) seen.add(key);
        }
        for (MediaComment comment : secondary) {
            if (merged.size() >= MAX_COMMENTS) break;
            if (comment == null || comment.getContent().isEmpty()) continue;
            String key = commentKey(comment);
            if (key.isEmpty() || !seen.add(key)) continue;
            merged.add(comment);
        }
        return merged;
    }

    private static String commentKey(MediaComment comment) {
        String content = comment.getContent().replaceAll("\\s+", " ").trim().toLowerCase(Locale.ROOT);
        if (content.isEmpty()) return "";
        return comment.getAuthor().trim().toLowerCase(Locale.ROOT) + "|" + content;
    }

    private static String castKey(@Nullable String name) {
        return name == null ? "" : name.trim().toLowerCase(Locale.ROOT);
    }

    /** 文本列表并集去重，保留主源顺序与前缀。 */
    private static List<String> mergeStrings(List<String> primary, List<String> secondary) {
        List<String> merged = new ArrayList<>(primary);
        Set<String> seen = new HashSet<>();
        for (String value : primary) {
            if (value == null) continue;
            String text = value.trim();
            if (!text.isEmpty()) seen.add(text.toLowerCase(Locale.ROOT));
        }
        for (String value : secondary) {
            if (value == null) continue;
            String text = value.trim();
            if (text.isEmpty()) continue;
            if (seen.add(text.toLowerCase(Locale.ROOT))) merged.add(text);
        }
        return merged;
    }

    private static String appendAttribution(@Nullable String current, @Nullable String addition) {
        String base = current == null ? "" : current.trim();
        String extra = addition == null ? "" : addition.trim();
        if (extra.isEmpty()) return base;
        if (base.isEmpty()) return extra;
        if (base.contains(extra)) return base;
        return base + " / " + extra;
    }

    private static boolean isBlank(@Nullable String value) {
        return value == null || value.trim().isEmpty();
    }
}
