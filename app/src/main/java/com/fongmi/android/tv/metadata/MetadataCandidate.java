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
    int season;
    String area;
    double score;
    /** 标题相似度与索引命中标记：搜索准入与候选缓存序列化使用，旧缓存缺失时默认不可信。 */
    double titleSimilarity;
    boolean indexHit;
    /** 命中该候选时实际使用的搜索方向与关键词，供详情未命中缓存沿用同一轮上下文。 */
    String searchDirection;
    String searchKeyword;
}
