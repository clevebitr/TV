package com.fongmi.android.tv.metadata;

/** 选择面板展示的候选条目，由各数据源搜索结果转换而来。 */
public final class MediaCandidate {

    private final String provider;
    private final String source;
    private final String externalId;
    private final String imdbId;
    private final String mediaType;
    private final String title;
    private final String originalTitle;
    private final int year;
    private final int season;
    private final int titleSeason;
    private final String area;
    private final double score;
    private final double titleSimilarity;
    private final boolean indexHit;
    private final String searchDirection;
    private final String searchKeyword;
    private final MatchConfidence confidence;

    MediaCandidate(MetadataCandidate candidate, String source) {
        this.provider = candidate.provider == null ? "" : candidate.provider;
        this.source = source == null ? "" : source;
        this.externalId = candidate.externalId == null ? "" : candidate.externalId;
        this.imdbId = candidate.imdbId == null ? "" : candidate.imdbId;
        this.mediaType = candidate.mediaType == null ? "" : candidate.mediaType;
        this.title = candidate.title == null ? "" : candidate.title;
        this.originalTitle = candidate.originalTitle == null ? "" : candidate.originalTitle;
        this.year = candidate.year;
        this.season = candidate.season;
        this.titleSeason = candidate.titleSeason;
        this.area = candidate.area == null ? "" : candidate.area;
        this.score = candidate.score;
        this.titleSimilarity = candidate.titleSimilarity;
        this.indexHit = candidate.indexHit;
        this.searchDirection = candidate.searchDirection == null ? "" : candidate.searchDirection;
        this.searchKeyword = candidate.searchKeyword == null ? "" : candidate.searchKeyword;
        this.confidence = candidate.confidence == null ? MatchConfidence.HIGH : candidate.confidence;
    }

    MetadataCandidate toMapping() {
        MetadataCandidate candidate = new MetadataCandidate();
        candidate.provider = provider;
        candidate.externalId = externalId;
        candidate.imdbId = imdbId;
        candidate.mediaType = mediaType;
        candidate.title = title;
        candidate.originalTitle = originalTitle;
        candidate.year = year;
        candidate.season = season;
        candidate.titleSeason = titleSeason;
        candidate.area = area;
        candidate.score = score;
        candidate.titleSimilarity = titleSimilarity;
        candidate.indexHit = indexHit;
        candidate.searchDirection = searchDirection;
        candidate.searchKeyword = searchKeyword;
        candidate.confidence = confidence;
        return candidate;
    }

    public String getProvider() {
        return provider;
    }

    public String getSource() {
        return source;
    }

    public String getExternalId() {
        return externalId;
    }

    public String getImdbId() {
        return imdbId;
    }

    public String getMediaType() {
        return mediaType;
    }

    public String getTitle() {
        return title;
    }

    public String getOriginalTitle() {
        return originalTitle;
    }

    public int getYear() {
        return year;
    }

    public int getSeason() {
        return season;
    }

    public String getArea() {
        return area;
    }

    /** 匹配综合分，供面板排序与置信度展示。 */
    public double getScore() {
        return score;
    }

    public double getTitleSimilarity() {
        return titleSimilarity;
    }

    public boolean isIndexHit() {
        return indexHit;
    }

    public String getSearchDirection() {
        return searchDirection;
    }

    public String getSearchKeyword() {
        return searchKeyword;
    }

    public MatchConfidence getConfidence() {
        return confidence;
    }
}
