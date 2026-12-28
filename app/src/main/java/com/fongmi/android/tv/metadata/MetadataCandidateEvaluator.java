package com.fongmi.android.tv.metadata;

import androidx.annotation.Nullable;

import java.util.List;
import java.util.Locale;

/**
 * 候选准入与选优规则：主链/面板准入、候补/剧照严格准入、别名轮年份/类型兼容与手动候选判定都收敛在这里。
 * 主链与严格筛选先执行年份、季号、媒体类型硬约束，再按分数与领先裕度计算置信度；低置信度不自动采用。
 */
final class MetadataCandidateEvaluator {

    /** 主链与面板准入的最低综合分。 */
    static final double MATCH_THRESHOLD = TitleMatcher.MATCH_THRESHOLD;
    /** 主链与面板准入的最低标题相似度；低于该值又没有索引命中标记时不通过。 */
    static final double TITLE_SIMILARITY_FLOOR = TitleMatcher.TITLE_SIMILARITY_FLOOR;
    /** 候补/剧照严格准入的标题相似度下限，避免把衍生剧并入主条目。 */
    static final double STRICT_TITLE_SIMILARITY_FLOOR = 0.9;
    /** 别名或索引兜底提分达到该分数同样视为严格可信命中。 */
    static final double STRICT_SCORE_FLOOR = 88.0;
    /** 选优时 IMDb 一致的候选相对其它候选的加权分。 */
    private static final double IMDB_MATCH_BONUS = 12.0;
    /** 高分候选相对次候选的最小领先分，领先不足视为存在歧义。 */
    static final double CONFIDENCE_MARGIN = 6.0;

    private MetadataCandidateEvaluator() {
    }

    static boolean isManual(@Nullable MetadataCandidate candidate) {
        return candidate != null && candidate.manual;
    }

    /** 年份容差：动画与综艺放宽到 2 年，其余允许 1 年误差；任一方年份未知不否决。 */
    static boolean isYearCompatible(@Nullable VodQuery query, @Nullable MetadataCandidate candidate) {
        if (query == null || candidate == null) return true;
        return isYearValueCompatible(query, candidate.year);
    }

    /** 详情/候选年份与查询年份兼容性判断，主链准入与详情返回后校验共用。 */
    static boolean isYearValueCompatible(@Nullable VodQuery query, int year) {
        if (query == null || query.year <= 0 || year <= 0) return true;
        return Math.abs(query.year - year) <= yearTolerance(query);
    }

    private static int yearTolerance(VodQuery query) {
        if (query.anime) return 2;
        String typeName = query.typeName == null ? "" : query.typeName;
        if (typeName.contains("综艺")) return 2;
        return 1;
    }

    /** 季号冲突校验：候选标题解析出的季号未知（0）时不否决。 */
    static boolean isSeasonCompatible(@Nullable VodQuery query, @Nullable MetadataCandidate candidate) {
        if (query == null || candidate == null) return true;
        if (candidate.titleSeason <= 0) return true;
        return isSeasonValueCompatible(query, candidate.titleSeason);
    }

    static boolean isSeasonValueCompatible(@Nullable VodQuery query, int season) {
        if (query == null || query.season <= 0 || season <= 0) return true;
        return query.season == season;
    }

    /** 媒体类型冲突校验：仅在查询类型已知（站点分类有效）且双方类型都明确时生效。 */
    static boolean isTypeCompatible(@Nullable VodQuery query, @Nullable MetadataCandidate candidate) {
        if (query == null || candidate == null || !query.typeKnown) return true;
        String queryType = normalizeMediaType(query.mediaType);
        String candidateType = normalizeMediaType(candidate.mediaType);
        return queryType.isEmpty() || candidateType.isEmpty() || queryType.equals(candidateType);
    }

    /** 主链与面板共用准入：硬约束（年份/季号/类型）通过后再校验 IMDb 与分数。 */
    static boolean isCandidateAdmissible(@Nullable VodQuery query, @Nullable MetadataCandidate candidate) {
        if (candidate == null) return false;
        String externalId = candidate.externalId == null ? "" : candidate.externalId;
        if (externalId.isEmpty()) return false;
        if (isManual(candidate)) return true;
        String queryImdb = query == null ? "" : MetadataUtil.normalizeImdbId(query.imdbId);
        String candidateImdb = MetadataUtil.normalizeImdbId(candidate.imdbId);
        if (!queryImdb.isEmpty() && !candidateImdb.isEmpty() && !queryImdb.equals(candidateImdb)) return false;
        if (!queryImdb.isEmpty() && queryImdb.equals(candidateImdb)) return true;
        if (!isYearCompatible(query, candidate)) return false;
        if (!isSeasonCompatible(query, candidate)) return false;
        if (!isTypeCompatible(query, candidate)) return false;
        if (candidate.score < MATCH_THRESHOLD) return false;
        return candidate.titleSimilarity >= TITLE_SIMILARITY_FLOOR || candidate.indexHit;
    }

    /** 候补聚合与剧照回退的严格准入：硬约束通过且标题/分数达标。 */
    static boolean isStrictCandidateValid(@Nullable VodQuery query, @Nullable MetadataCandidate candidate) {
        if (candidate == null || candidate.externalId == null || candidate.externalId.isEmpty()) return false;
        if (isManual(candidate)) return true;
        if (query == null) return false;
        String queryImdb = MetadataUtil.normalizeImdbId(query.imdbId);
        String candidateImdb = MetadataUtil.normalizeImdbId(candidate.imdbId);
        if (!queryImdb.isEmpty() && !candidateImdb.isEmpty()) return queryImdb.equals(candidateImdb);
        if (!isYearCompatible(query, candidate)) return false;
        if (!isSeasonCompatible(query, candidate)) return false;
        if (!isTypeCompatible(query, candidate)) return false;
        if (candidate.score < MATCH_THRESHOLD) return false;
        double similarity = TitleMatcher.titleSimilarity(query, candidate.title, candidate.originalTitle);
        return similarity >= STRICT_TITLE_SIMILARITY_FLOOR || candidate.score >= STRICT_SCORE_FLOOR;
    }

    /** 别名轮额外要求年份、季号不冲突且媒体类型一致，任一方缺失视为不冲突；手动候选不受此限制。 */
    static boolean isAliasCompatible(@Nullable VodQuery query, @Nullable MetadataCandidate candidate) {
        if (query == null || candidate == null || isManual(candidate)) return true;
        if (!isYearCompatible(query, candidate)) return false;
        if (!isSeasonCompatible(query, candidate)) return false;
        String queryType = normalizeMediaType(query.mediaType);
        String candidateType = normalizeMediaType(candidate.mediaType);
        return queryType.isEmpty() || candidateType.isEmpty() || queryType.equals(candidateType);
    }

    /** 条目映射可用性：弱查询允许跨类型复用；完整查询类型冲突时忽略，且候选仍须通过准入校验。 */
    static boolean acceptItemBinding(@Nullable VodQuery query, @Nullable MetadataCandidate binding) {
        if (query == null || binding == null) return false;
        if (binding.provider == null || binding.provider.isEmpty() || binding.externalId == null || binding.externalId.isEmpty()) return false;
        if (!isManual(binding) && !isTypeCompatible(query, binding)) return false;
        return isCandidateAdmissible(query, binding);
    }

    static boolean hasAdmissible(@Nullable VodQuery query, @Nullable List<MetadataCandidate> candidates) {
        if (candidates == null) return false;
        for (MetadataCandidate candidate : candidates) {
            if (isCandidateAdmissible(query, candidate)) return true;
        }
        return false;
    }

    /** 主链选优：分数最高且通过准入；IMDb 一致额外加权；低置信度返回 null 交给下一来源。 */
    @Nullable
    static MetadataCandidate pickChain(@Nullable VodQuery query, @Nullable List<MetadataCandidate> candidates) {
        return pickBest(query, candidates, false);
    }

    /** 别名轮选优：在主链规则外再校验年份与媒体类型，手动候选除外。 */
    @Nullable
    static MetadataCandidate pickAliasChain(@Nullable VodQuery query, @Nullable List<MetadataCandidate> candidates) {
        return pickBest(query, candidates, true);
    }

    /** 候补/剧照严格选优：通过严格准入的候选里取最高分，低置信度同样不采用。 */
    @Nullable
    static MetadataCandidate pickStrict(@Nullable VodQuery query, @Nullable List<MetadataCandidate> candidates) {
        if (query == null || candidates == null) return null;
        String queryImdb = MetadataUtil.normalizeImdbId(query.imdbId);
        MetadataCandidate best = null;
        double bestScore = -Double.MAX_VALUE;
        double secondScore = -Double.MAX_VALUE;
        boolean bestImdb = false;
        for (MetadataCandidate candidate : candidates) {
            if (!isStrictCandidateValid(query, candidate)) continue;
            boolean imdbMatch = !queryImdb.isEmpty() && queryImdb.equals(MetadataUtil.normalizeImdbId(candidate.imdbId));
            double score = candidate.score + (imdbMatch ? IMDB_MATCH_BONUS : 0);
            if (best == null || score > bestScore) {
                secondScore = bestScore;
                bestScore = score;
                best = candidate;
                bestImdb = imdbMatch;
            } else if (score > secondScore) {
                secondScore = score;
            }
        }
        return selectWithConfidence(query, best, bestScore, secondScore, bestImdb);
    }

    @Nullable
    private static MetadataCandidate pickBest(@Nullable VodQuery query, @Nullable List<MetadataCandidate> candidates, boolean aliasRound) {
        if (candidates == null) return null;
        String queryImdb = query == null ? "" : MetadataUtil.normalizeImdbId(query.imdbId);
        MetadataCandidate best = null;
        double bestScore = -Double.MAX_VALUE;
        double secondScore = -Double.MAX_VALUE;
        boolean bestImdb = false;
        for (MetadataCandidate candidate : candidates) {
            if (!isCandidateAdmissible(query, candidate)) continue;
            if (aliasRound && !isAliasCompatible(query, candidate)) continue;
            boolean imdbMatch = !queryImdb.isEmpty() && queryImdb.equals(MetadataUtil.normalizeImdbId(candidate.imdbId));
            double score = candidate.score + (imdbMatch ? IMDB_MATCH_BONUS : 0);
            if (best == null || score > bestScore) {
                secondScore = bestScore;
                bestScore = score;
                best = candidate;
                bestImdb = imdbMatch;
            } else if (score > secondScore) {
                secondScore = score;
            }
        }
        return selectWithConfidence(query, best, bestScore, secondScore, bestImdb);
    }

    @Nullable
    private static MetadataCandidate selectWithConfidence(@Nullable VodQuery query, @Nullable MetadataCandidate best, double topScore, double secondScore, boolean imdbMatch) {
        if (best == null) return null;
        double margin = secondScore == -Double.MAX_VALUE ? Double.MAX_VALUE : topScore - secondScore;
        MatchConfidence confidence = evaluateConfidence(query, best, margin, imdbMatch);
        best.confidence = confidence;
        if (best.manual) return best;
        return confidence == MatchConfidence.LOW ? null : best;
    }

    /**
     * 置信度判定：手动或 IMDb 一致为高；高分、高相似度且领先足够时为高；
     * 分数中等且领先或年份一致时为中；其余为低（自动主链不采用，交由面板人工核对）。
     */
    static MatchConfidence evaluateConfidence(@Nullable VodQuery query, @Nullable MetadataCandidate candidate, double margin, boolean imdbMatch) {
        if (candidate == null) return MatchConfidence.LOW;
        if (candidate.manual || imdbMatch) return MatchConfidence.HIGH;
        boolean marginOk = margin >= CONFIDENCE_MARGIN;
        boolean marginNotTied = margin >= 3.0;
        boolean yearExact = query != null && query.year > 0 && candidate.year > 0 && query.year == candidate.year;
        boolean seasonExact = query != null && query.season > 0 && candidate.titleSeason > 0 && query.season == candidate.titleSeason;
        boolean strongTitle = candidate.titleSimilarity >= 0.95;
        if (candidate.titleSimilarity >= 0.85 && candidate.score >= 80) {
            if (marginOk && (yearExact || seasonExact || strongTitle || candidate.score >= 92)) return MatchConfidence.HIGH;
        }
        if (candidate.score >= 60.0 && (marginNotTied || yearExact)) return MatchConfidence.MEDIUM;
        return MatchConfidence.LOW;
    }

    /** 面板展示用置信度：不满足硬约束或分数不足标为 LOW，便于候选列表显示待核对标记。 */
    static MatchConfidence confidenceForDisplay(@Nullable VodQuery query, @Nullable MetadataCandidate candidate) {
        if (candidate == null || query == null) return MatchConfidence.LOW;
        if (candidate.manual) return MatchConfidence.HIGH;
        if (!isCandidateAdmissible(query, candidate)) return MatchConfidence.LOW;
        String queryImdb = MetadataUtil.normalizeImdbId(query.imdbId);
        boolean imdbMatch = !queryImdb.isEmpty() && queryImdb.equals(MetadataUtil.normalizeImdbId(candidate.imdbId));
        return evaluateConfidence(query, candidate, Double.MAX_VALUE, imdbMatch);
    }

    private static String normalizeMediaType(@Nullable String mediaType) {
        return mediaType == null ? "" : mediaType.trim().toLowerCase(Locale.ROOT);
    }
}
