package com.fongmi.android.tv.metadata;

import androidx.annotation.Nullable;

import java.util.List;
import java.util.Locale;

/**
 * 候选准入与选优规则：主链/面板准入、候补/剧照严格准入、别名轮年份/类型兼容与手动候选判定都收敛在这里。
 * 编排器、搜索链路与缓存读取只引用本类，不再各自维护一份阈值或选优循环。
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

    private MetadataCandidateEvaluator() {
    }

    /** 手动选定的候选由显式标记确认，不再依赖分数与相似度的魔法组合。 */
    static boolean isManual(@Nullable MetadataCandidate candidate) {
        return candidate != null && candidate.manual;
    }

    /** 主链与面板共用准入：IMDb 一致直接通过，明文冲突拒绝；否则综合分与标题可信度同时达标。 */
    static boolean isCandidateAdmissible(@Nullable VodQuery query, @Nullable MetadataCandidate candidate) {
        if (candidate == null) return false;
        String externalId = candidate.externalId == null ? "" : candidate.externalId;
        if (externalId.isEmpty()) return false;
        if (isManual(candidate)) return true;
        String queryImdb = query == null ? "" : MetadataUtil.normalizeImdbId(query.imdbId);
        String candidateImdb = MetadataUtil.normalizeImdbId(candidate.imdbId);
        if (!queryImdb.isEmpty() && !candidateImdb.isEmpty() && !queryImdb.equals(candidateImdb)) return false;
        if (!queryImdb.isEmpty() && queryImdb.equals(candidateImdb)) return true;
        if (candidate.score < MATCH_THRESHOLD) return false;
        return candidate.titleSimilarity >= TITLE_SIMILARITY_FLOOR || candidate.indexHit;
    }

    /** 候补聚合与剧照回退的严格准入：IMDb 一致通过，否则要求年份、季号与标题可信度都达标。 */
    static boolean isStrictCandidateValid(@Nullable VodQuery query, @Nullable MetadataCandidate candidate) {
        if (candidate == null || candidate.externalId == null || candidate.externalId.isEmpty()) return false;
        if (isManual(candidate)) return true;
        String queryImdb = query.imdbId == null ? "" : query.imdbId;
        String candidateImdb = candidate.imdbId == null ? "" : candidate.imdbId;
        if (!queryImdb.isEmpty() && !candidateImdb.isEmpty()) return queryImdb.equals(candidateImdb);
        if (candidate.score < MATCH_THRESHOLD) return false;
        if (query.year > 0 && candidate.year > 0 && Math.abs(query.year - candidate.year) > 1) return false;
        if (query.season > 0 && candidate.season > 0 && candidate.season != query.season) return false;
        double similarity = TitleMatcher.titleSimilarity(query, candidate.title, candidate.originalTitle);
        return similarity >= STRICT_TITLE_SIMILARITY_FLOOR || candidate.score >= STRICT_SCORE_FLOOR;
    }

    /** 别名轮额外要求年份不冲突且媒体类型一致，任一方缺失视为不冲突；手动候选不受此限制。 */
    static boolean isAliasCompatible(@Nullable VodQuery query, @Nullable MetadataCandidate candidate) {
        if (query == null || candidate == null || isManual(candidate)) return true;
        if (query.year > 0 && candidate.year > 0 && Math.abs(query.year - candidate.year) > 1) return false;
        String queryType = normalizeMediaType(query.mediaType);
        String candidateType = normalizeMediaType(candidate.mediaType);
        return queryType.isEmpty() || candidateType.isEmpty() || queryType.equals(candidateType);
    }

    /** 条目映射可用性：弱查询允许跨类型复用；完整查询类型冲突时忽略，且候选仍须通过准入校验。 */
    static boolean acceptItemBinding(@Nullable VodQuery query, @Nullable MetadataCandidate binding) {
        if (query == null || binding == null) return false;
        if (binding.provider == null || binding.provider.isEmpty() || binding.externalId == null || binding.externalId.isEmpty()) return false;
        if (query.typeKnown) {
            String queryType = normalizeMediaType(query.mediaType);
            String bindingType = normalizeMediaType(binding.mediaType);
            if (!queryType.isEmpty() && !bindingType.isEmpty() && !queryType.equals(bindingType)) return false;
        }
        return isCandidateAdmissible(query, binding);
    }

    static boolean hasAdmissible(@Nullable VodQuery query, @Nullable List<MetadataCandidate> candidates) {
        if (candidates == null) return false;
        for (MetadataCandidate candidate : candidates) {
            if (isCandidateAdmissible(query, candidate)) return true;
        }
        return false;
    }

    /** 主链选优：分数最高且通过准入；IMDb 一致额外加权。 */
    @Nullable
    static MetadataCandidate pickChain(@Nullable VodQuery query, @Nullable List<MetadataCandidate> candidates) {
        return pickBest(query, candidates, false);
    }

    /** 别名轮选优：在主链规则外再校验年份与媒体类型，手动候选除外。 */
    @Nullable
    static MetadataCandidate pickAliasChain(@Nullable VodQuery query, @Nullable List<MetadataCandidate> candidates) {
        return pickBest(query, candidates, true);
    }

    /** 候补/剧照严格选优：在通过严格准入的候选里取原始分数最高者。 */
    @Nullable
    static MetadataCandidate pickStrict(@Nullable VodQuery query, @Nullable List<MetadataCandidate> candidates) {
        if (query == null || candidates == null) return null;
        MetadataCandidate best = null;
        for (MetadataCandidate candidate : candidates) {
            if (!isStrictCandidateValid(query, candidate)) continue;
            if (best == null || candidate.score > best.score) best = candidate;
        }
        return best;
    }

    @Nullable
    private static MetadataCandidate pickBest(@Nullable VodQuery query, @Nullable List<MetadataCandidate> candidates, boolean aliasRound) {
        if (candidates == null) return null;
        MetadataCandidate best = null;
        double bestScore = 0;
        String queryImdb = query == null ? "" : MetadataUtil.normalizeImdbId(query.imdbId);
        for (MetadataCandidate candidate : candidates) {
            if (!isCandidateAdmissible(query, candidate)) continue;
            if (aliasRound && !isAliasCompatible(query, candidate)) continue;
            String candidateImdb = MetadataUtil.normalizeImdbId(candidate.imdbId);
            boolean imdbMatch = !queryImdb.isEmpty() && queryImdb.equals(candidateImdb);
            double score = candidate.score + (imdbMatch ? IMDB_MATCH_BONUS : 0);
            if (best == null || score > bestScore) {
                best = candidate;
                bestScore = score;
            }
        }
        return best;
    }

    private static String normalizeMediaType(@Nullable String mediaType) {
        return mediaType == null ? "" : mediaType.trim().toLowerCase(Locale.ROOT);
    }
}
