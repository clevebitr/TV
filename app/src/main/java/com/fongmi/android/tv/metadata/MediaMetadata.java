package com.fongmi.android.tv.metadata;

import androidx.annotation.Nullable;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 影视资料展示模型，不可变；列表字段永不返回 null。 */
public final class MediaMetadata {

    public static final String FIELD_TITLE = "title";
    public static final String FIELD_ORIGINAL_TITLE = "originalTitle";
    public static final String FIELD_OVERVIEW = "overview";
    public static final String FIELD_POSTER_URL = "posterUrl";
    public static final String FIELD_BACKDROP_URL = "backdropUrl";
    public static final String FIELD_YEAR = "year";
    public static final String FIELD_AREA = "area";
    public static final String FIELD_GENRES = "genres";
    public static final String FIELD_DIRECTORS = "directors";
    public static final String FIELD_WRITERS = "writers";
    public static final String FIELD_PRODUCTION_COMPANIES = "productionCompanies";
    public static final String FIELD_CAST = "cast";
    public static final String FIELD_COMMENTS = "comments";
    public static final String FIELD_RATING = "rating";
    public static final String FIELD_RATING_COUNT = "ratingCount";
    public static final String FIELD_RATING_SOURCE = "ratingSource";
    public static final String FIELD_CONTENT_RATING = "contentRating";
    public static final String FIELD_RUNTIME_MINUTES = "runtimeMinutes";
    public static final String FIELD_EPISODES = "episodes";
    public static final String FIELD_IMDB_ID = "imdbId";

    static final List<String> TRACKED_FIELDS = Collections.unmodifiableList(Arrays.asList(
            FIELD_TITLE, FIELD_ORIGINAL_TITLE, FIELD_OVERVIEW, FIELD_POSTER_URL, FIELD_BACKDROP_URL,
            FIELD_YEAR, FIELD_AREA, FIELD_GENRES, FIELD_DIRECTORS, FIELD_WRITERS,
            FIELD_PRODUCTION_COMPANIES, FIELD_CAST, FIELD_COMMENTS, FIELD_RATING, FIELD_RATING_COUNT,
            FIELD_RATING_SOURCE, FIELD_CONTENT_RATING, FIELD_RUNTIME_MINUTES, FIELD_EPISODES, FIELD_IMDB_ID));

    private final String title;
    private final String originalTitle;
    private final String overview;
    @Nullable
    private final String posterUrl;
    @Nullable
    private final String backdropUrl;
    private final String year;
    private final String area;
    private final List<String> genres;
    private final List<String> directors;
    private final List<String> writers;
    private final List<String> productionCompanies;
    private final List<CastMember> cast;
    private final List<MediaComment> comments;
    private final List<EpisodeInfo> episodes;
    private final int season;
    @Nullable
    private final Double rating;
    private final int ratingCount;
    private final String ratingSource;
    private final String contentRating;
    private final int runtimeMinutes;
    private final String provider;
    private final String externalId;
    private final String imdbId;
    private final String attribution;
    private final long fetchedAt;
    private final Map<String, String> fieldSources;
    private final MatchConfidence matchConfidence;

    private MediaMetadata(Builder builder) {
        this.title = nonNull(builder.title);
        this.originalTitle = nonNull(builder.originalTitle);
        this.overview = nonNull(builder.overview);
        this.posterUrl = emptyToNull(builder.posterUrl);
        this.backdropUrl = emptyToNull(builder.backdropUrl);
        this.year = nonNull(builder.year);
        this.area = nonNull(builder.area);
        this.genres = immutableCopy(builder.genres);
        this.directors = immutableCopy(builder.directors);
        this.writers = immutableCopy(builder.writers);
        this.productionCompanies = immutableCopy(builder.productionCompanies);
        this.cast = immutableCopy(builder.cast);
        this.comments = immutableCopy(builder.comments);
        this.episodes = immutableCopy(builder.episodes);
        this.season = Math.max(0, builder.season);
        this.rating = builder.rating;
        this.ratingCount = Math.max(0, builder.ratingCount);
        this.ratingSource = nonNull(builder.ratingSource);
        this.contentRating = nonNull(builder.contentRating);
        this.runtimeMinutes = Math.max(0, builder.runtimeMinutes);
        this.provider = nonNull(builder.provider);
        this.externalId = nonNull(builder.externalId);
        this.imdbId = nonNull(builder.imdbId);
        this.attribution = nonNull(builder.attribution);
        this.fetchedAt = builder.fetchedAt > 0 ? builder.fetchedAt : System.currentTimeMillis();
        this.fieldSources = sanitizeFieldSources(builder.fieldSources);
        this.matchConfidence = builder.matchConfidence == null ? MatchConfidence.HIGH : builder.matchConfidence;
    }

    /** 只保留实际有值字段的来源，值缺失或来源为空时不保留。 */
    private Map<String, String> sanitizeFieldSources(Map<String, String> source) {
        if (source == null || source.isEmpty()) return Collections.emptyMap();
        Map<String, String> cleaned = new LinkedHashMap<>();
        for (String key : TRACKED_FIELDS) {
            String providerId = source.get(key);
            if (providerId == null) continue;
            String trimmed = providerId.trim();
            if (!trimmed.isEmpty() && hasFieldValue(key)) cleaned.put(key, trimmed);
        }
        return cleaned.isEmpty() ? Collections.emptyMap() : Collections.unmodifiableMap(cleaned);
    }

    public static Builder builder() {
        return new Builder();
    }

    /** 复制全部字段构造新的 Builder，供聚合补缺在既有结果上增量修改。 */
    public Builder toBuilder() {
        return new Builder()
                .title(title)
                .originalTitle(originalTitle)
                .overview(overview)
                .posterUrl(posterUrl)
                .backdropUrl(backdropUrl)
                .year(year)
                .area(area)
                .genres(genres)
                .directors(directors)
                .writers(writers)
                .productionCompanies(productionCompanies)
                .cast(cast)
                .comments(comments)
                .episodes(episodes)
                .season(season)
                .rating(rating)
                .ratingCount(ratingCount)
                .ratingSource(ratingSource)
                .contentRating(contentRating)
                .runtimeMinutes(runtimeMinutes)
                .provider(provider)
                .externalId(externalId)
                .imdbId(imdbId)
                .attribution(attribution)
                .fetchedAt(fetchedAt)
                .fieldSources(fieldSources)
                .matchConfidence(matchConfidence);
    }

    private static String nonNull(String value) {
        return value == null ? "" : value.trim();
    }

    @Nullable
    private static String emptyToNull(@Nullable String value) {
        if (value == null) return null;
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private static <T> List<T> immutableCopy(List<T> source) {
        if (source == null || source.isEmpty()) return Collections.emptyList();
        List<T> copy = new ArrayList<>();
        for (T item : source) if (item != null) copy.add(item);
        return Collections.unmodifiableList(copy);
    }

    public String getTitle() {
        return title;
    }

    public String getOriginalTitle() {
        return originalTitle;
    }

    public String getOverview() {
        return overview;
    }

    @Nullable
    public String getPosterUrl() {
        return posterUrl;
    }

    @Nullable
    public String getBackdropUrl() {
        return backdropUrl;
    }

    public String getYear() {
        return year;
    }

    public String getArea() {
        return area;
    }

    public List<String> getGenres() {
        return genres;
    }

    public List<String> getDirectors() {
        return directors;
    }

    public List<String> getWriters() {
        return writers;
    }

    public List<String> getProductionCompanies() {
        return productionCompanies;
    }

    public List<CastMember> getCast() {
        return cast;
    }

    public List<MediaComment> getComments() {
        return comments;
    }

    /** 分集资料列表，仅明确季号的剧集在季接口返回后填充。 */
    public List<EpisodeInfo> getEpisodes() {
        return episodes;
    }

    /** 命中的季号，0 表示整部剧或电影。 */
    public int getSeason() {
        return season;
    }

    @Nullable
    public Double getRating() {
        return rating;
    }

    public int getRatingCount() {
        return ratingCount;
    }

    public String getRatingSource() {
        return ratingSource;
    }

    public String getContentRating() {
        return contentRating;
    }

    public int getRuntimeMinutes() {
        return runtimeMinutes;
    }

    public String getProvider() {
        return provider;
    }

    public String getExternalId() {
        return externalId;
    }

    /** IMDb 编号（ttxxxxxxx），未解析到时为空串。 */
    public String getImdbId() {
        return imdbId;
    }

    public String getAttribution() {
        return attribution;
    }

    public long getFetchedAt() {
        return fetchedAt;
    }

    /** 字段 key 到贡献来源 providerId 的不可变映射，无来源时为空映射。 */
    public Map<String, String> getFieldSources() {
        return fieldSources;
    }

    /** 自动匹配置信度：旧缓存缺失时按 HIGH 处理。 */
    public MatchConfidence getMatchConfidence() {
        return matchConfidence;
    }

    /** 按字段 key 判断当前值是否非空，字段缺口与来源清理共用同一口径。 */
    boolean hasFieldValue(String key) {
        if (key == null) return false;
        switch (key) {
            case FIELD_TITLE:
                return !title.isEmpty();
            case FIELD_ORIGINAL_TITLE:
                return !originalTitle.isEmpty();
            case FIELD_OVERVIEW:
                return !overview.isEmpty();
            case FIELD_POSTER_URL:
                return posterUrl != null && !posterUrl.isEmpty();
            case FIELD_BACKDROP_URL:
                return backdropUrl != null && !backdropUrl.isEmpty();
            case FIELD_YEAR:
                return !year.isEmpty();
            case FIELD_AREA:
                return !area.isEmpty();
            case FIELD_GENRES:
                return !genres.isEmpty();
            case FIELD_DIRECTORS:
                return !directors.isEmpty();
            case FIELD_WRITERS:
                return !writers.isEmpty();
            case FIELD_PRODUCTION_COMPANIES:
                return !productionCompanies.isEmpty();
            case FIELD_CAST:
                return !cast.isEmpty();
            case FIELD_COMMENTS:
                return !comments.isEmpty();
            case FIELD_RATING:
                return rating != null;
            case FIELD_RATING_COUNT:
                return ratingCount > 0;
            case FIELD_RATING_SOURCE:
                return !ratingSource.isEmpty();
            case FIELD_CONTENT_RATING:
                return !contentRating.isEmpty();
            case FIELD_RUNTIME_MINUTES:
                return runtimeMinutes > 0;
            case FIELD_EPISODES:
                return !episodes.isEmpty();
            case FIELD_IMDB_ID:
                return !imdbId.isEmpty();
            default:
                return false;
        }
    }

    public static final class Builder {

        private String title;
        private String originalTitle;
        private String overview;
        private String posterUrl;
        private String backdropUrl;
        private String year;
        private String area;
        private List<String> genres;
        private List<String> directors;
        private List<String> writers;
        private List<String> productionCompanies;
        private List<CastMember> cast;
        private List<MediaComment> comments;
        private List<EpisodeInfo> episodes;
        private int season;
        private Double rating;
        private int ratingCount;
        private String ratingSource;
        private String contentRating;
        private int runtimeMinutes;
        private String provider;
        private String externalId;
        private String imdbId;
        private String attribution;
        private long fetchedAt;
        private Map<String, String> fieldSources;
        private MatchConfidence matchConfidence;

        public Builder title(String value) {
            this.title = value;
            return this;
        }

        public Builder originalTitle(String value) {
            this.originalTitle = value;
            return this;
        }

        public Builder overview(String value) {
            this.overview = value;
            return this;
        }

        public Builder posterUrl(String value) {
            this.posterUrl = value;
            return this;
        }

        public Builder backdropUrl(String value) {
            this.backdropUrl = value;
            return this;
        }

        public Builder year(String value) {
            this.year = value;
            return this;
        }

        public Builder area(String value) {
            this.area = value;
            return this;
        }

        public Builder genres(List<String> value) {
            this.genres = value;
            return this;
        }

        public Builder directors(List<String> value) {
            this.directors = value;
            return this;
        }

        public Builder writers(List<String> value) {
            this.writers = value;
            return this;
        }

        public Builder productionCompanies(List<String> value) {
            this.productionCompanies = value;
            return this;
        }

        public Builder cast(List<CastMember> value) {
            this.cast = value;
            return this;
        }

        public Builder comments(List<MediaComment> value) {
            this.comments = value;
            return this;
        }

        public Builder episodes(List<EpisodeInfo> value) {
            this.episodes = value;
            return this;
        }

        public Builder season(int value) {
            this.season = value;
            return this;
        }

        public Builder rating(Double value) {
            this.rating = value;
            return this;
        }

        public Builder ratingCount(int value) {
            this.ratingCount = value;
            return this;
        }

        public Builder ratingSource(String value) {
            this.ratingSource = value;
            return this;
        }

        public Builder contentRating(String value) {
            this.contentRating = value;
            return this;
        }

        public Builder runtimeMinutes(int value) {
            this.runtimeMinutes = value;
            return this;
        }

        public Builder provider(String value) {
            this.provider = value;
            return this;
        }

        public Builder externalId(String value) {
            this.externalId = value;
            return this;
        }

        public Builder imdbId(String value) {
            this.imdbId = value;
            return this;
        }

        public Builder attribution(String value) {
            this.attribution = value;
            return this;
        }

        public Builder fetchedAt(long value) {
            this.fetchedAt = value;
            return this;
        }

        public Builder matchConfidence(@Nullable MatchConfidence value) {
            this.matchConfidence = value;
            return this;
        }

        public Builder fieldSources(Map<String, String> value) {
            this.fieldSources = value == null ? null : new LinkedHashMap<>(value);
            return this;
        }

        public Builder fieldSource(String key, String providerId) {
            if (key == null) return this;
            if (fieldSources == null) fieldSources = new LinkedHashMap<>();
            if (providerId == null || providerId.trim().isEmpty()) fieldSources.remove(key);
            else fieldSources.put(key, providerId.trim());
            return this;
        }

        public MediaMetadata build() {
            return new MediaMetadata(this);
        }
    }
}
