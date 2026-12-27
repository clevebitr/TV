package com.fongmi.android.tv.metadata;

import android.util.Log;

import androidx.annotation.Nullable;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 跨源聚合补位：主源结果先展示，再按策略顺序向其它可用源补齐缺失字段。
 * 主源字段优先且不被覆盖，任一候补源失败或整体超时都不影响主源结果；
 * 候补源顺序、能力缺口与尝试上限由 {@link MetadataEnrichmentPolicy} 给出。
 */
final class MediaMetadataAggregator {

    private static final String TAG = "MediaMetadataAggregator";

    interface Callback {
        void onResult(Result result);
    }

    /** 聚合结果：合并后的资料、失败与已尝试的来源编号，以及是否仍存在关键字段缺口。 */
    static final class Result {

        final MediaMetadata metadata;
        final List<String> failedProviderIds;
        final List<String> attemptedProviderIds;
        final boolean keyGap;

        Result(MediaMetadata metadata, List<String> failedProviderIds, List<String> attemptedProviderIds, boolean keyGap) {
            this.metadata = metadata;
            this.failedProviderIds = failedProviderIds;
            this.attemptedProviderIds = attemptedProviderIds;
            this.keyGap = keyGap;
        }
    }

    private static final int MAX_CAST = 20;
    private static final int MAX_COMMENTS = 15;

    private static final ScheduledExecutorService WATCHDOG = Executors.newSingleThreadScheduledExecutor(runnable -> {
        Thread thread = new Thread(runnable, "metadata-aggregate-watchdog");
        thread.setDaemon(true);
        return thread;
    });

    private MediaMetadataAggregator() {
    }

    static boolean willSupplement(VodQuery query, MetadataProvider primaryProvider, MediaMetadata primary, List<MetadataProvider> orderedProviders, List<MetadataProvider> allProviders) {
        if (query == null || primaryProvider == null || primary == null || !MetadataEnrichmentPolicy.needsSupplement(query, primary)) return false;
        List<MetadataProvider> secondaries = MetadataEnrichmentPolicy.secondaryOrder(primaryProvider, orderedProviders, allProviders, MetadataEnrichmentPolicy.supplementPriorities(query, primary));
        return !secondaries.isEmpty();
    }

    static void aggregate(VodQuery query, MetadataProvider primaryProvider, MediaMetadata primary, List<MetadataProvider> orderedProviders, List<MetadataProvider> allProviders, RequestScheduler.Priority priority, SearchInvoker searchInvoker, Callback callback) {
        if (callback == null) return;
        if (query == null || primaryProvider == null || primary == null || !MetadataEnrichmentPolicy.needsSupplement(query, primary)) {
            callback.onResult(new Result(primary, Collections.emptyList(), Collections.emptyList(), false));
            return;
        }
        List<MetadataProvider> secondaries = MetadataEnrichmentPolicy.secondaryOrder(primaryProvider, orderedProviders, allProviders, MetadataEnrichmentPolicy.supplementPriorities(query, primary));
        if (secondaries.isEmpty()) {
            callback.onResult(new Result(primary, Collections.emptyList(), Collections.emptyList(), MetadataEnrichmentPolicy.needsKeySupplement(query, primary)));
            return;
        }
        AtomicBoolean finished = new AtomicBoolean(false);
        AtomicReference<MediaMetadata> best = new AtomicReference<>(primary);
        List<String> failed = Collections.synchronizedList(new ArrayList<>());
        List<String> attempted = Collections.synchronizedList(new ArrayList<>());
        AtomicReference<ScheduledFuture<?>> watchdog = new AtomicReference<>();
        Runnable finish = () -> {
            if (!finished.compareAndSet(false, true)) return;
            ScheduledFuture<?> future = watchdog.get();
            if (future != null) future.cancel(false);
            MediaMetadata metadata = best.get();
            callback.onResult(new Result(metadata, new ArrayList<>(failed), new ArrayList<>(attempted), MetadataEnrichmentPolicy.needsKeySupplement(query, metadata)));
        };
        watchdog.set(WATCHDOG.schedule(finish, MetadataEnrichmentPolicy.AGGREGATE_TIMEOUT_MS, TimeUnit.MILLISECONDS));
        try {
            tryNext(query, primaryProvider, secondaries, 0, priority, searchInvoker, best, failed, attempted, finished, finish);
        } catch (Exception e) {
            Log.w(TAG, "启动聚合补位异常: " + primaryProvider.id(), e);
            finish.run();
        }
    }

    private static void tryNext(VodQuery query, MetadataProvider primaryProvider, List<MetadataProvider> secondaries, int index, RequestScheduler.Priority priority, SearchInvoker searchInvoker, AtomicReference<MediaMetadata> best, List<String> failed, List<String> attempted, AtomicBoolean finished, Runnable finish) {
        if (finished.get()) return;
        MediaMetadata current = best.get();
        if (current == null || index >= secondaries.size()) {
            finish.run();
            return;
        }
        boolean keyGap = MetadataEnrichmentPolicy.needsKeySupplement(query, current);
        boolean stillGap = MetadataEnrichmentPolicy.needsEpisodeStills(query, current);
        boolean reviewGap = current.getComments().isEmpty();
        if (!keyGap && !stillGap && !reviewGap) {
            finish.run();
            return;
        }
        MetadataProvider provider = secondaries.get(index);
        // 关键字段无缺口、只差短评或剧照时，跳过不具备对应能力的来源，避免把聚合时间耗在无谓请求上
        if (!keyGap) {
            boolean capable = (!reviewGap || provider.capabilities().contains(MetadataCapability.REVIEWS)) && (!stillGap || provider.capabilities().contains(MetadataCapability.EPISODE_STILLS));
            if (!capable) {
                tryNext(query, primaryProvider, secondaries, index + 1, priority, searchInvoker, best, failed, attempted, finished, finish);
                return;
            }
        }
        recordUnique(attempted, provider.id());
        AtomicBoolean searchHandled = new AtomicBoolean(false);
        try {
            searchInvoker.search(provider, query, priority, outcome -> {
                if (finished.get() || !searchHandled.compareAndSet(false, true)) return;
                try {
                    if (outcome == null) {
                        tryNext(query, primaryProvider, secondaries, index + 1, priority, searchInvoker, best, failed, attempted, finished, finish);
                        return;
                    }
                    if (outcome.failed) recordUnique(failed, provider.id());
                    MetadataCandidate candidate = outcome.failed ? null : outcome.picked;
                    if (candidate == null) {
                        tryNext(query, primaryProvider, secondaries, index + 1, priority, searchInvoker, best, failed, attempted, finished, finish);
                        return;
                    }
                    VodQuery detailQuery = query.withSeason(candidate.season > 0 ? candidate.season : query.season);
                    AtomicReference<MediaMetadata> detailRef = new AtomicReference<>();
                    AtomicBoolean detailHandled = new AtomicBoolean(false);
                    Runnable advance = () -> {
                        if (finished.get() || !detailHandled.compareAndSet(false, true)) return;
                        try {
                            MediaMetadata detail = detailRef.get();
                            if (detail == null) {
                                tryNext(query, primaryProvider, secondaries, index + 1, priority, searchInvoker, best, failed, attempted, finished, finish);
                                return;
                            }
                            if (!detail.getImdbId().isEmpty()) ImdbDictionary.remember(detailQuery.title, detailQuery.year, detail.getImdbId());
                            MediaMetadata before = best.get();
                            MediaMetadata merged = merge(before, detail, provider);
                            if (merged != before) best.set(merged);
                            tryNext(query, primaryProvider, secondaries, index + 1, priority, searchInvoker, best, failed, attempted, finished, finish);
                        } catch (Exception e) {
                            Log.w(TAG, "处理补位详情结果异常: " + provider.id(), e);
                            tryNext(query, primaryProvider, secondaries, index + 1, priority, searchInvoker, best, failed, attempted, finished, finish);
                        }
                    };
                    provider.detail(detailQuery, candidate.externalId, priority, new MetadataProvider.DetailCallback() {
                        @Override
                        public void onResult(@Nullable MediaMetadata detail, boolean detailFailed) {
                            if (finished.get()) return;
                            if (detailFailed || detail == null) {
                                if (detailFailed) recordUnique(failed, provider.id());
                                detailRef.set(null);
                                advance.run();
                                return;
                            }
                            detailRef.set(detail);
                            if (!provider.hasAsyncEnhancement()) advance.run();
                        }

                        @Override
                        public void onEnhanced(MediaMetadata enhanced) {
                            if (finished.get() || enhanced == null) return;
                            detailRef.set(enhanced);
                        }

                        @Override
                        public void onEnhancementFinished() {
                            if (finished.get()) return;
                            advance.run();
                        }
                    });
                } catch (Exception e) {
                    Log.w(TAG, "补位来源详情请求异常: " + provider.id(), e);
                    tryNext(query, primaryProvider, secondaries, index + 1, priority, searchInvoker, best, failed, attempted, finished, finish);
                }
            });
        } catch (Exception e) {
            Log.w(TAG, "补位来源搜索异常: " + provider.id(), e);
            tryNext(query, primaryProvider, secondaries, index + 1, priority, searchInvoker, best, failed, attempted, finished, finish);
        }
    }

    private static void recordUnique(List<String> list, String value) {
        if (value == null || value.isEmpty()) return;
        synchronized (list) {
            if (!list.contains(value)) list.add(value);
        }
    }

    /**
     * 把 Provider 异步到达的增强字段（短评、演职员、剧照、IMDb 编号）并入当前结果：
     * 当前结果的译文与其它源补位字段保留，增强字段只补当前缺失的部分，不整表覆盖。
     */
    static MediaMetadata applyEnhancement(@Nullable MediaMetadata current, @Nullable MediaMetadata enhanced) {
        if (enhanced == null) return current;
        if (current == null) return enhanced;
        MediaMetadata.Builder builder = current.toBuilder();
        boolean changed = false;
        if (isBlank(current.getImdbId()) && !isBlank(enhanced.getImdbId())) {
            builder.imdbId(enhanced.getImdbId());
            changed = true;
        }
        if (!enhanced.getCast().isEmpty()) {
            List<CastMember> cast = mergeCast(enhanced.getCast(), current.getCast());
            if (!castEquals(current.getCast(), cast)) {
                builder.cast(cast);
                changed = true;
            }
        }
        if (!enhanced.getComments().isEmpty()) {
            List<MediaComment> comments = mergeComments(enhanced.getComments(), current.getComments());
            if (!commentsEqual(current.getComments(), comments)) {
                builder.comments(comments);
                changed = true;
            }
        }
        if (!enhanced.getEpisodes().isEmpty()) {
            List<EpisodeInfo> episodes = mergeEpisodes(current.getEpisodes(), enhanced.getEpisodes());
            if (!episodesEqual(current.getEpisodes(), episodes)) {
                builder.episodes(episodes);
                changed = true;
            }
        }
        return changed ? builder.build() : current;
    }

    /** 只补缺：主源已有值不覆盖，分集按集号合并只补缺失字段，任一字段变化时追加次源署名。 */
    static MediaMetadata merge(MediaMetadata primary, MediaMetadata secondary, @Nullable MetadataProvider provider) {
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
        if (isBlank(primary.getImdbId()) && !isBlank(secondary.getImdbId())) {
            builder.imdbId(secondary.getImdbId());
            changed = true;
        }
        if (primary.getRuntimeMinutes() <= 0 && secondary.getRuntimeMinutes() > 0) {
            builder.runtimeMinutes(secondary.getRuntimeMinutes());
            changed = true;
        }
        if (!secondary.getEpisodes().isEmpty()) {
            List<EpisodeInfo> episodes = mergeEpisodes(primary.getEpisodes(), secondary.getEpisodes());
            if (!episodesEqual(episodes, primary.getEpisodes())) {
                builder.episodes(episodes);
                changed = true;
            }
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

    /**
     * 分集按集号合并，不整表覆盖：保留已有集标题、剧照与播出日期，只补缺失字段。
     * 主源已有剧照优先，次源同集剧照不会覆盖；次源多出的集号按顺序追加。
     */
    static List<EpisodeInfo> mergeEpisodes(List<EpisodeInfo> primary, List<EpisodeInfo> secondary) {
        if (secondary == null || secondary.isEmpty()) return primary;
        if (primary == null || primary.isEmpty()) return secondary;
        Map<Integer, EpisodeInfo> merged = new LinkedHashMap<>();
        for (EpisodeInfo info : primary) {
            if (info == null || info.getNumber() <= 0) continue;
            merged.putIfAbsent(info.getNumber(), info);
        }
        boolean changed = false;
        for (EpisodeInfo extra : secondary) {
            if (extra == null || extra.getNumber() <= 0) continue;
            EpisodeInfo base = merged.get(extra.getNumber());
            if (base == null) {
                merged.put(extra.getNumber(), extra);
                changed = true;
                continue;
            }
            String title = isBlank(base.getTitle()) ? extra.getTitle() : base.getTitle();
            String still = isBlank(base.getStillUrl()) ? extra.getStillUrl() : base.getStillUrl();
            String airDate = isBlank(base.getAirDate()) ? extra.getAirDate() : base.getAirDate();
            if (!title.equals(base.getTitle()) || !still.equals(base.getStillUrl()) || !airDate.equals(base.getAirDate())) {
                merged.put(base.getNumber(), new EpisodeInfo(base.getNumber(), title, still, airDate));
                changed = true;
            }
        }
        if (!changed) return primary;
        return new ArrayList<>(merged.values());
    }

    private static boolean castEquals(List<CastMember> first, List<CastMember> second) {
        if (first.size() != second.size()) return false;
        for (int i = 0; i < first.size(); i++) {
            CastMember a = first.get(i);
            CastMember b = second.get(i);
            if (!a.getName().equals(b.getName())) return false;
            if (!a.getOriginalName().equals(b.getOriginalName())) return false;
            if (!a.getRole().equals(b.getRole())) return false;
            String avatarA = a.getAvatarUrl() == null ? "" : a.getAvatarUrl();
            String avatarB = b.getAvatarUrl() == null ? "" : b.getAvatarUrl();
            if (!avatarA.equals(avatarB)) return false;
        }
        return true;
    }

    private static boolean commentsEqual(List<MediaComment> first, List<MediaComment> second) {
        if (first.size() != second.size()) return false;
        for (int i = 0; i < first.size(); i++) {
            MediaComment a = first.get(i);
            MediaComment b = second.get(i);
            if (!a.getAuthor().equals(b.getAuthor())) return false;
            if (!a.getContent().equals(b.getContent())) return false;
            if (!String.valueOf(a.getRating()).equals(String.valueOf(b.getRating()))) return false;
            if (!a.getTime().equals(b.getTime())) return false;
            if (a.getVotes() != b.getVotes()) return false;
        }
        return true;
    }

    private static boolean episodesEqual(List<EpisodeInfo> first, List<EpisodeInfo> second) {
        if (first.size() != second.size()) return false;
        for (int i = 0; i < first.size(); i++) {
            EpisodeInfo a = first.get(i);
            EpisodeInfo b = second.get(i);
            if (a.getNumber() != b.getNumber()) return false;
            if (!a.getTitle().equals(b.getTitle())) return false;
            String stillA = a.getStillUrl() == null ? "" : a.getStillUrl();
            String stillB = b.getStillUrl() == null ? "" : b.getStillUrl();
            if (!stillA.equals(stillB)) return false;
            if (!a.getAirDate().equals(b.getAirDate())) return false;
        }
        return true;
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
