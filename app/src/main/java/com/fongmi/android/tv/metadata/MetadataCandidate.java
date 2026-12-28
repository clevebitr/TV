package com.fongmi.android.tv.metadata;

/** Provider 搜索结果中命中的条目映射。 */
final class MetadataCandidate {

    String provider;
    String externalId;
    String imdbId;
    String mediaType;
    String title;
    String originalTitle;
    int year;
    /** 详情请求使用的有效季号（默认取查询季号，详情成功后回写实际季号）。 */
    int season;
    /** 从候选标题/原名解析出的季号，仅用于准入与置信度判断，0 表示未知。 */
    int titleSeason;
    String area;
    double score;
    /** 标题相似度与索引命中标记：搜索准入与候选缓存序列化使用，旧缓存缺失时默认不可信。 */
    double titleSimilarity;
    boolean indexHit;
    /** 用户手动选定的候选：绕过标题/年份/类型校验，但仍要求有 externalId。 */
    boolean manual;
    /** 命中该候选时实际使用的搜索方向与关键词，供详情未命中缓存沿用同一轮上下文。 */
    String searchDirection;
    String searchKeyword;
    /** 匹配置信度：由评估器在选优时计算，手动候选恒为 HIGH。 */
    MatchConfidence confidence = MatchConfidence.HIGH;

    /** 从候选标题或原名解析季号，解析不到返回 0（未知不参与冲突判断）。 */
    static int titleSeasonOf(String title, String originalTitle) {
        int season = TitleMatcher.parseSeason(title);
        if (season <= 0) season = TitleMatcher.parseSeason(originalTitle);
        return Math.max(0, season);
    }

    /** 按统一口径构造候选：标题相似度、综合评分与季号沿用查询，避免各 Provider 各写一套。 */
    static MetadataCandidate of(VodQuery query, String providerId, String externalId, String mediaType, String title, String originalTitle, int year, String area) {
        MetadataCandidate candidate = new MetadataCandidate();
        candidate.provider = providerId;
        candidate.externalId = externalId;
        candidate.mediaType = mediaType;
        candidate.title = title == null ? "" : title;
        candidate.originalTitle = originalTitle == null ? "" : originalTitle;
        candidate.year = year;
        candidate.area = area == null ? "" : area;
        candidate.titleSimilarity = TitleMatcher.titleSimilarity(query, candidate.title, candidate.originalTitle);
        candidate.score = TitleMatcher.score(query, candidate.title, candidate.originalTitle, year, mediaType, candidate.area);
        candidate.season = query == null ? 0 : query.season;
        candidate.titleSeason = titleSeasonOf(candidate.title, candidate.originalTitle);
        return candidate;
    }
}
