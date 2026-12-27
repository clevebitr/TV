package com.fongmi.android.tv.metadata;

import android.util.Log;

import androidx.annotation.Nullable;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 双语搜索链路：主语言先搜，返回空或按当前模式筛不出可用候选时才按别名回退一次，最多两轮不递归。
 * 单轮归一、未命中缓存写入、候选合并与去重键都收敛在这里；调用方通过 {@link SearchRequest} 传入上下文。
 */
final class MetadataSearchEngine {

    private static final String TAG = "MetadataSearchEngine";

    private MetadataSearchEngine() {
    }

    static void search(SearchRequest request) {
        LoadOperation operation = request.operation;
        MetadataProvider provider = request.provider;
        VodQuery query = request.query;
        SearchMode mode = request.mode;
        boolean readCache = request.readCache;
        boolean writeCache = request.writeCache;
        SearchCallback callback = request.callback;
        if (operation != null && operation.isAborted()) return;
        SearchRound mainRound = mainSearchRound(query);
        // OMDb 已经由 ImdbDictionary 用别名查编号，这里不再叠加第二轮回退
        if (OmdbProvider.ID.equals(provider.id())) {
            if (readCache) {
                MetadataCandidate cached = freshSearchCandidate(provider, query, mainRound);
                if (cached != null && isSearchCacheUsable(mode, query, cached)) {
                    SearchOutcome outcome = new SearchOutcome();
                    outcome.candidates = List.of(cached);
                    outcome.picked = cached;
                    outcome.round = mainRound;
                    callback.onResult(outcome);
                    return;
                }
                if (MetadataCache.hasFreshMiss(provider.id(), query.key, mainRound.direction, mainRound.keyword)) {
                    SearchOutcome outcome = new SearchOutcome();
                    outcome.candidates = Collections.emptyList();
                    outcome.round = mainRound;
                    callback.onResult(outcome);
                    return;
                }
            }
            try {
                provider.searchCandidates(query, request.priority, (candidates, failed) -> {
                    if (operation != null && operation.isAborted()) return;
                    onSingleRoundSearched(request, mainRound, copyCandidates(candidates), failed);
                });
            } catch (Exception e) {
                Log.w(TAG, "单轮来源搜索异常: " + provider.id() + " " + query.key, e);
                if (operation != null && operation.isAborted()) return;
                onSingleRoundSearched(request, mainRound, Collections.emptyList(), true);
            }
            return;
        }
        if (readCache) {
            MetadataCandidate cached = freshSearchCandidate(provider, query, mainRound);
            if (cached != null && isSearchCacheUsable(mode, query, cached)) {
                SearchOutcome outcome = new SearchOutcome();
                outcome.candidates = List.of(cached);
                outcome.picked = cached;
                outcome.round = mainRound;
                outcome.failed = false;
                callback.onResult(outcome);
                return;
            }
            if (MetadataCache.hasFreshMiss(provider.id(), query.key, mainRound.direction, mainRound.keyword)) {
                // 主语言未命中只跳过主语言网络请求，仍继续别名回退，避免误伤别名结果
                continueAlias(request, mainRound, Collections.emptyList(), false);
                return;
            }
        }
        AtomicBoolean mainHandled = new AtomicBoolean(false);
        try {
            provider.searchCandidates(query, request.priority, (candidates, failed) -> {
                if (!mainHandled.compareAndSet(false, true)) return;
                if (operation != null && operation.isAborted()) return;
                onMainSearched(request, mainRound, copyCandidates(candidates), failed);
            });
        } catch (Exception e) {
            Log.w(TAG, "主语言搜索异常: " + provider.id() + " " + query.key, e);
            if (!mainHandled.compareAndSet(false, true)) return;
            if (operation != null && operation.isAborted()) return;
            onMainSearched(request, mainRound, Collections.emptyList(), true);
        }
    }

    /** 候补聚合的搜索委托：以 STRICT 模式复用所属任务的别名解析、缓存与取消状态，已取消时立即回调空结果。 */
    static void searchForAggregate(LoadOperation operation, MetadataProvider provider, VodQuery query, RequestScheduler.Priority priority, SearchCallback callback) {
        if (operation.isAborted()) {
            callback.onResult(emptySearchOutcome(query));
            return;
        }
        AtomicBoolean handled = new AtomicBoolean(false);
        SearchCallback once = outcome -> {
            if (!handled.compareAndSet(false, true)) return;
            callback.onResult(outcome == null ? emptySearchOutcome(query) : outcome);
        };
        search(new SearchRequest(operation, operation.aliasResolver, provider, query, priority, SearchMode.STRICT, true, true, once));
    }

    static SearchOutcome emptySearchOutcome(VodQuery query) {
        SearchOutcome outcome = new SearchOutcome();
        outcome.candidates = Collections.emptyList();
        outcome.round = mainSearchRound(query);
        return outcome;
    }

    /** 单轮搜索（如已自行处理别名的 OMDb）的结果归一与缓存写入。 */
    private static void onSingleRoundSearched(SearchRequest request, SearchRound round, List<MetadataCandidate> candidates, boolean failed) {
        MetadataProvider provider = request.provider;
        VodQuery query = request.query;
        SearchMode mode = request.mode;
        SearchCallback callback = request.callback;
        if (mode == SearchMode.CHAIN) {
            MetadataCandidate picked = failed ? null : MetadataCandidateEvaluator.pickChain(query, candidates);
            if (picked != null) {
                if (request.writeCache) putSearchCandidate(provider, query, round, picked);
                SearchOutcome outcome = new SearchOutcome();
                outcome.candidates = candidates;
                outcome.picked = picked;
                outcome.round = round;
                outcome.failed = false;
                callback.onResult(outcome);
                return;
            }
        } else if (mode == SearchMode.STRICT) {
            MetadataCandidate picked = failed ? null : MetadataCandidateEvaluator.pickStrict(query, candidates);
            if (picked != null) {
                if (request.writeCache) putSearchCandidate(provider, query, round, picked);
                SearchOutcome outcome = new SearchOutcome();
                outcome.candidates = candidates;
                outcome.picked = picked;
                outcome.round = round;
                outcome.failed = false;
                callback.onResult(outcome);
                return;
            }
        } else if (!failed && MetadataCandidateEvaluator.hasAdmissible(query, candidates)) {
            SearchOutcome outcome = new SearchOutcome();
            outcome.candidates = candidates;
            outcome.round = round;
            outcome.failed = false;
            callback.onResult(outcome);
            return;
        }
        if (request.writeCache && !failed) MetadataCache.putMiss(provider.id(), query.key, round.direction, round.keyword);
        SearchOutcome outcome = new SearchOutcome();
        outcome.candidates = candidates;
        outcome.round = round;
        outcome.failed = failed;
        callback.onResult(outcome);
    }

    private static void onMainSearched(SearchRequest request, SearchRound mainRound, List<MetadataCandidate> mainCandidates, boolean mainFailed) {
        LoadOperation operation = request.operation;
        MetadataProvider provider = request.provider;
        VodQuery query = request.query;
        SearchMode mode = request.mode;
        SearchCallback callback = request.callback;
        if (operation != null && operation.isAborted()) return;
        if (mode == SearchMode.CHAIN) {
            MetadataCandidate picked = mainFailed ? null : MetadataCandidateEvaluator.pickChain(query, mainCandidates);
            if (picked != null) {
                if (request.writeCache) putSearchCandidate(provider, query, mainRound, picked);
                SearchOutcome outcome = new SearchOutcome();
                outcome.candidates = mainCandidates;
                outcome.picked = picked;
                outcome.round = mainRound;
                outcome.failed = false;
                callback.onResult(outcome);
                return;
            }
        } else if (mode == SearchMode.STRICT) {
            MetadataCandidate picked = mainFailed ? null : MetadataCandidateEvaluator.pickStrict(query, mainCandidates);
            if (picked != null) {
                if (request.writeCache) putSearchCandidate(provider, query, mainRound, picked);
                SearchOutcome outcome = new SearchOutcome();
                outcome.candidates = mainCandidates;
                outcome.picked = picked;
                outcome.round = mainRound;
                outcome.failed = false;
                callback.onResult(outcome);
                return;
            }
        } else if (!mainFailed && MetadataCandidateEvaluator.hasAdmissible(query, mainCandidates)) {
            SearchOutcome outcome = new SearchOutcome();
            outcome.candidates = mainCandidates;
            outcome.round = mainRound;
            outcome.failed = false;
            callback.onResult(outcome);
            return;
        }
        // 仅当主语言本轮 HTTP 成功确认无可用候选时才写未命中，失败不写以免挡住别名或后续重试
        if (request.writeCache && !mainFailed) MetadataCache.putMiss(provider.id(), query.key, mainRound.direction, mainRound.keyword);
        continueAlias(request, mainRound, mainCandidates, mainFailed);
    }

    private static void continueAlias(SearchRequest request, SearchRound mainRound, List<MetadataCandidate> mainCandidates, boolean mainFailed) {
        LoadOperation operation = request.operation;
        MetadataProvider provider = request.provider;
        VodQuery query = request.query;
        if (operation != null && operation.isAborted()) return;
        AliasResolver resolver = request.aliasResolver == null ? new AliasResolver(mainRound.keyword, query.year, query.mediaType) : request.aliasResolver;
        try {
            resolver.resolve(request.priority, alias -> {
                if (operation != null && operation.isAborted()) return;
                String value = alias == null ? "" : alias.trim();
                if (value.isEmpty()) {
                    finishAliasOutcome(mainRound, mainCandidates, mainFailed, request.callback);
                    return;
                }
                VodQuery aliasQuery = query.withAlias(value);
                SearchRound aliasRound = new SearchRound(MetadataCache.SEARCH_DIRECTION_ALIAS, aliasQuery.searchKeyword());
                if (request.readCache) {
                    MetadataCandidate cached = freshSearchCandidate(provider, query, aliasRound);
                    if (cached != null && isSearchCacheUsable(request.mode, aliasQuery, cached)) {
                        SearchOutcome outcome = new SearchOutcome();
                        outcome.candidates = List.of(cached);
                        outcome.picked = cached;
                        outcome.round = aliasRound;
                        outcome.failed = false;
                        request.callback.onResult(outcome);
                        return;
                    }
                    if (MetadataCache.hasFreshMiss(provider.id(), query.key, aliasRound.direction, aliasRound.keyword)) {
                        // 别名未命中缓存代表此前已确认无结果，按别名轮成功处理而不算失败
                        finishAliasOutcome(aliasRound, mainCandidates, false, request.callback);
                        return;
                    }
                }
                AtomicBoolean aliasHandled = new AtomicBoolean(false);
                try {
                    provider.searchCandidates(aliasQuery, request.priority, (candidates, failed) -> {
                        if (!aliasHandled.compareAndSet(false, true)) return;
                        if (operation != null && operation.isAborted()) return;
                        onAliasSearched(request, aliasQuery, aliasRound, mainCandidates, mainFailed, copyCandidates(candidates), failed);
                    });
                } catch (Exception e) {
                    Log.w(TAG, "别名搜索异常: " + provider.id() + " " + aliasQuery.key, e);
                    if (!aliasHandled.compareAndSet(false, true)) return;
                    if (operation != null && operation.isAborted()) return;
                    onAliasSearched(request, aliasQuery, aliasRound, mainCandidates, mainFailed, Collections.emptyList(), true);
                }
            });
        } catch (Exception e) {
            Log.w(TAG, "别名回退流程异常: " + provider.id() + " " + query.key, e);
            finishAliasOutcome(mainRound, mainCandidates, mainFailed, request.callback);
        }
    }

    private static void onAliasSearched(SearchRequest request, VodQuery aliasQuery, SearchRound aliasRound, List<MetadataCandidate> mainCandidates, boolean mainFailed, List<MetadataCandidate> aliasCandidates, boolean aliasFailed) {
        MetadataProvider provider = request.provider;
        VodQuery query = request.query;
        SearchMode mode = request.mode;
        SearchCallback callback = request.callback;
        List<MetadataCandidate> merged = mergeCandidates(mainCandidates, aliasCandidates);
        if (aliasFailed) {
            SearchOutcome outcome = new SearchOutcome();
            outcome.candidates = merged;
            outcome.round = aliasRound;
            outcome.failed = mainFailed && aliasFailed;
            callback.onResult(outcome);
            return;
        }
        MetadataCandidate picked = mode == SearchMode.STRICT ? MetadataCandidateEvaluator.pickStrict(aliasQuery, aliasCandidates) : MetadataCandidateEvaluator.pickAliasChain(aliasQuery, aliasCandidates);
        if (picked != null) {
            if (request.writeCache) putSearchCandidate(provider, query, aliasRound, picked);
            SearchOutcome outcome = new SearchOutcome();
            outcome.candidates = merged;
            outcome.picked = picked;
            outcome.round = aliasRound;
            outcome.failed = false;
            callback.onResult(outcome);
            return;
        }
        if (request.writeCache) MetadataCache.putMiss(provider.id(), query.key, aliasRound.direction, aliasRound.keyword);
        SearchOutcome outcome = new SearchOutcome();
        outcome.candidates = merged;
        outcome.round = aliasRound;
        outcome.failed = mainFailed && aliasFailed;
        callback.onResult(outcome);
    }

    private static void finishAliasOutcome(SearchRound round, List<MetadataCandidate> mainCandidates, boolean failed, SearchCallback callback) {
        SearchOutcome outcome = new SearchOutcome();
        outcome.candidates = mainCandidates;
        outcome.round = round;
        outcome.failed = failed;
        callback.onResult(outcome);
    }

    private static void putSearchCandidate(MetadataProvider provider, VodQuery query, SearchRound round, MetadataCandidate candidate) {
        if (candidate == null || round == null) return;
        candidate.searchDirection = round.direction;
        candidate.searchKeyword = round.keyword;
        MetadataCache.putSearch(provider.id(), query.key, round.direction, round.keyword, candidate);
    }

    @Nullable
    private static MetadataCandidate freshSearchCandidate(MetadataProvider provider, VodQuery query, SearchRound round) {
        MetadataCache.CacheEntry entry = MetadataCache.get(MetadataCache.searchKey(provider.id(), query.key, round.direction, round.keyword));
        if (entry == null || !entry.isFresh(System.currentTimeMillis())) return null;
        return MetadataCache.parseCandidate(entry);
    }

    /** STRICT 模式的缓存候选必须重新通过严格准入校验，不合格时按缓存未命中重新搜索。 */
    private static boolean isSearchCacheUsable(SearchMode mode, VodQuery query, @Nullable MetadataCandidate cached) {
        if (cached == null) return false;
        if (mode != SearchMode.STRICT) return true;
        return MetadataCandidateEvaluator.pickStrict(query, Collections.singletonList(cached)) != null;
    }

    private static List<MetadataCandidate> copyCandidates(@Nullable List<MetadataCandidate> candidates) {
        return candidates == null ? Collections.emptyList() : new ArrayList<>(candidates);
    }

    /** 合并两轮候选：按去重键判重，仅分数严格更高才替换，同分保留先加入的主语言命中。 */
    private static List<MetadataCandidate> mergeCandidates(@Nullable List<MetadataCandidate> main, @Nullable List<MetadataCandidate> alias) {
        List<MetadataCandidate> merged = new ArrayList<>();
        List<Set<String>> keySets = new ArrayList<>();
        if (main != null) for (MetadataCandidate candidate : main) addMergedCandidate(merged, keySets, candidate);
        if (alias != null) for (MetadataCandidate candidate : alias) addMergedCandidate(merged, keySets, candidate);
        return merged;
    }

    private static void addMergedCandidate(List<MetadataCandidate> merged, List<Set<String>> keySets, @Nullable MetadataCandidate candidate) {
        if (candidate == null) return;
        List<String> keys = dedupeKeys(candidate);
        int match = -1;
        for (int i = 0; i < merged.size(); i++) {
            for (String key : keys) {
                if (keySets.get(i).contains(key)) {
                    match = i;
                    break;
                }
            }
            if (match >= 0) break;
        }
        if (match < 0) {
            merged.add(candidate);
            keySets.add(new HashSet<>(keys));
            return;
        }
        if (candidate.score > merged.get(match).score) merged.set(match, candidate);
        keySets.get(match).addAll(keys);
    }

    static SearchRound mainSearchRound(VodQuery query) {
        return new SearchRound(MetadataCache.SEARCH_DIRECTION_MAIN, query.searchKeyword());
    }

    static SearchRound roundFromMapping(@Nullable MetadataCandidate mapping, VodQuery query) {
        String direction = mapping == null || mapping.searchDirection == null ? "" : mapping.searchDirection;
        String keyword = mapping == null || mapping.searchKeyword == null ? "" : mapping.searchKeyword;
        if (!direction.isEmpty() && !keyword.isEmpty()) return new SearchRound(direction, keyword);
        return mainSearchRound(query);
    }

    /** 去重键同时录入标题、英文原名、IMDb 编号与来源条目编号，使同一条目跨来源及两轮搜索不重复。 */
    static List<String> dedupeKeys(MetadataCandidate candidate) {
        List<String> keys = new ArrayList<>(4);
        String title = TitleMatcher.normalize(candidate.title);
        if (!title.isEmpty()) keys.add(title + "|" + candidate.year + "|" + candidate.mediaType);
        String original = TitleMatcher.normalize(candidate.originalTitle);
        if (!original.isEmpty() && !original.equals(title)) keys.add(original + "|" + candidate.year + "|" + candidate.mediaType);
        String imdbId = MetadataUtil.normalizeImdbId(candidate.imdbId);
        if (!imdbId.isEmpty()) keys.add("imdb|" + imdbId);
        String providerId = candidate.provider == null ? "" : candidate.provider;
        String externalId = candidate.externalId == null ? "" : candidate.externalId;
        if (!providerId.isEmpty() && !externalId.isEmpty()) keys.add("id|" + providerId + "|" + externalId);
        return keys;
    }
}
