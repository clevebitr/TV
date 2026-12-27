package com.fongmi.android.tv.metadata;

import androidx.annotation.Nullable;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** 影视资料展示模型，不可变；列表字段永不返回 null。 */
public final class MediaMetadata {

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
                .fetchedAt(fetchedAt);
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

        public MediaMetadata build() {
            return new MediaMetadata(this);
        }
    }
}
