package com.fongmi.android.tv.metadata;

import android.util.Log;

import androidx.annotation.Nullable;

import com.fongmi.android.tv.setting.MediaMetadataSetting;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import okhttp3.HttpUrl;
import okhttp3.Request;

/** TMDB v3 Provider。 */
final class TmdbProvider implements MetadataProvider {

    static final String ID = "tmdb";
    private static final String TAG = "TmdbProvider";
    private static final String BASE = "https://api.themoviedb.org/3";
    private static final String IMAGE_BASE = "https://image.tmdb.org/t/p/w500";
    private static final String STILL_BASE = "https://image.tmdb.org/t/p/w300";
    private static final String ATTRIBUTION = "This product uses the TMDB API but is not endorsed or certified by TMDB.";
    private static final int REVIEW_LIMIT = 5;

    @Override
    public String id() {
        return ID;
    }

    @Override
    public String sourceName() {
        return "TMDB";
    }

    @Override
    public String attribution() {
        return ATTRIBUTION;
    }

    @Override
    public boolean isAvailable() {
        return MediaMetadataSetting.isTmdbEnabled() && !MediaMetadataSetting.getTmdbKey().isEmpty();
    }

    @Override
    public Set<MetadataCapability> capabilities() {
        // 季级详情带分集与剧照，详情带短评与 external_ids.imdb_id
        return EnumSet.of(MetadataCapability.REVIEWS, MetadataCapability.EPISODES, MetadataCapability.EPISODE_STILLS, MetadataCapability.IMDB_ID);
    }

    @Override
    public boolean requiresKey() {
        return true;
    }

    @Override
    public boolean hasKey() {
        return !MediaMetadataSetting.getTmdbKey().isEmpty();
    }

    @Override
    public void searchCandidates(VodQuery query, RequestScheduler.Priority priority, CandidatesCallback callback) {
        String apiKey = MediaMetadataSetting.getTmdbKey();
        if (apiKey.isEmpty()) {
            callback.onResult(Collections.emptyList(), true);
            return;
        }
        String type = "tv".equals(query.mediaType) ? "tv" : "movie";
        HttpUrl base = HttpUrl.parse(BASE + "/search/" + type);
        if (base == null) {
            callback.onResult(Collections.emptyList(), true);
            return;
        }
        String keyword = query.searchKeyword();
        HttpUrl url = base.newBuilder()
                .addQueryParameter("api_key", apiKey)
                .addQueryParameter("language", "zh-CN")
                .addQueryParameter("query", keyword)
                .build();
        Request request = new Request.Builder().url(url).header("Accept", "application/json").build();
        RequestScheduler.get().enqueue(ID, "search:" + query.key + ":" + TitleMatcher.normalize(keyword), priority, request, (body, failed) -> {
            if (failed || body == null) {
                callback.onResult(Collections.emptyList(), true);
                return;
            }
            try {
                callback.onResult(parseCandidates(query, type, body), false);
            } catch (Exception e) {
                Log.w(TAG, "解析搜索候选失败: " + query.key, e);
                callback.onResult(Collections.emptyList(), true);
            }
        });
    }

    @Override
    public void detail(VodQuery query, String externalId, RequestScheduler.Priority priority, DetailCallback callback) {
        String apiKey = MediaMetadataSetting.getTmdbKey();
        if (apiKey.isEmpty()) {
            callback.onResult(null, true);
            return;
        }
        boolean tv = "tv".equals(query.mediaType);
        String type = tv ? "tv" : "movie";
        HttpUrl base = HttpUrl.parse(BASE + "/" + type + "/" + externalId);
        if (base == null) {
            callback.onResult(null, true);
            return;
        }
        String append = tv ? "aggregate_credits,external_ids,content_ratings,reviews" : "credits,external_ids,release_dates,content_ratings,reviews";
        HttpUrl url = base.newBuilder()
                .addQueryParameter("api_key", apiKey)
                .addQueryParameter("language", "zh-CN")
                .addQueryParameter("append_to_response", append)
                .build();
        Request request = new Request.Builder().url(url).header("Accept", "application/json").build();
        RequestScheduler.get().enqueue(ID, "detail:" + externalId, priority, request, (body, failed) -> {
            if (failed || body == null) {
                callback.onResult(null, true);
                return;
            }
            try {
                MediaMetadata.Builder builder = parseDetail(query, type, externalId, body);
                if (builder == null) {
                    callback.onResult(null, true);
                    return;
                }
                int seasonNumber = tv ? (query.season > 0 ? query.season : singleSeasonNumber(body)) : 0;
                if (!tv || seasonNumber <= 0) {
                    callback.onResult(builder.build(), false);
                    return;
                }
                // 第 N 季：用 TMDB 季接口的简介、海报、首播年、季评分与分集资料覆盖整部剧字段
                fetchSeason(apiKey, externalId, seasonNumber, priority, season -> {
                    try {
                        callback.onResult(applySeason(builder, season).build(), false);
                    } catch (Exception e) {
                        Log.w(TAG, "季分集回调异常: " + externalId, e);
                        callback.onResult(null, true);
                    }
                });
            } catch (Exception e) {
                Log.w(TAG, "解析详情失败: " + externalId, e);
                callback.onResult(null, true);
            }
        });
    }

    /** 未明确季号且详情中只有一个正季号时自动采用（多数韩剧/迷你剧为单季）。 */
    private int singleSeasonNumber(String body) {
        JsonObject root = JsonSupport.parseObject(body);
        JsonArray seasons = JsonSupport.arr(root, "seasons");
        if (seasons == null) return 0;
        int found = 0;
        int count = 0;
        for (JsonElement element : seasons) {
            if (element == null || !element.isJsonObject()) continue;
            int number = JsonSupport.integer(element.getAsJsonObject(), "season_number");
            if (number <= 0) continue;
            count++;
            found = number;
        }
        return count == 1 ? found : 0;
    }

    private void fetchSeason(String apiKey, String seriesId, int seasonNumber, RequestScheduler.Priority priority, SeasonCallback callback) {
        HttpUrl base = HttpUrl.parse(BASE + "/tv/" + seriesId + "/season/" + seasonNumber);
        if (base == null) {
            callback.onResult(null);
            return;
        }
        HttpUrl url = base.newBuilder()
                .addQueryParameter("api_key", apiKey)
                .addQueryParameter("language", "zh-CN")
                .build();
        Request request = new Request.Builder().url(url).header("Accept", "application/json").build();
        RequestScheduler.get().enqueue(ID, "season:" + seriesId + ":" + seasonNumber, priority, request, (body, failed) -> {
            if (failed || body == null) {
                callback.onResult(null);
                return;
            }
            try {
                callback.onResult(JsonSupport.parseObject(body));
            } catch (Exception e) {
                Log.w(TAG, "解析季信息失败: " + seasonNumber, e);
                callback.onResult(null);
            }
        });
    }

    private MediaMetadata.Builder applySeason(MediaMetadata.Builder builder, JsonObject season) {
        if (season == null) return builder;
        String overview = JsonSupport.str(season, "overview");
        if (!overview.isEmpty()) builder.overview(overview);
        String poster = JsonSupport.imageUrl(IMAGE_BASE, JsonSupport.str(season, "poster_path"));
        if (poster != null) builder.posterUrl(poster);
        int year = TitleMatcher.parseYear(JsonSupport.str(season, "air_date"));
        if (year > 0) builder.year(String.valueOf(year));
        double average = JsonSupport.dbl(season, "vote_average");
        if (average > 0) builder.rating(average);
        List<EpisodeInfo> episodes = parseEpisodes(season);
        if (!episodes.isEmpty()) builder.episodes(episodes);
        return builder;
    }

    private List<EpisodeInfo> parseEpisodes(JsonObject season) {
        JsonArray array = JsonSupport.arr(season, "episodes");
        if (array == null) return List.of();
        List<EpisodeInfo> episodes = new ArrayList<>();
        for (JsonElement element : array) {
            if (element == null || !element.isJsonObject()) continue;
            JsonObject item = element.getAsJsonObject();
            int number = JsonSupport.integer(item, "episode_number");
            if (number <= 0) continue;
            String still = JsonSupport.imageUrl(STILL_BASE, JsonSupport.str(item, "still_path"));
            episodes.add(new EpisodeInfo(number, JsonSupport.str(item, "name"), still, JsonSupport.str(item, "air_date")));
        }
        return episodes;
    }

    /** 季信息拉取回调，未命中季时传 null。 */
    private interface SeasonCallback {
        void onResult(@Nullable JsonObject season);
    }

    private List<MetadataCandidate> parseCandidates(VodQuery query, String type, String body) {
        JsonObject root = JsonSupport.parseObject(body);
        JsonArray results = JsonSupport.arr(root, "results");
        if (results == null) return Collections.emptyList();
        List<MetadataCandidate> candidates = new ArrayList<>();
        for (JsonElement element : results) {
            if (!element.isJsonObject()) continue;
            JsonObject item = element.getAsJsonObject();
            String id = JsonSupport.str(item, "id");
            if (id.isEmpty()) continue;
            boolean tv = "tv".equals(type);
            String title = tv ? JsonSupport.str(item, "name") : JsonSupport.str(item, "title");
            String original = tv ? JsonSupport.str(item, "original_name") : JsonSupport.str(item, "original_title");
            String date = tv ? JsonSupport.str(item, "first_air_date") : JsonSupport.str(item, "release_date");
            int year = TitleMatcher.parseYear(date);
            String area = "";
            JsonArray countries = JsonSupport.arr(item, "origin_country");
            if (countries != null && countries.size() > 0) {
                String code = countries.get(0).isJsonNull() ? "" : countries.get(0).getAsString();
                area = TitleMatcher.countryName(code);
            }
            MetadataCandidate candidate = new MetadataCandidate();
            candidate.provider = ID;
            candidate.externalId = id;
            candidate.mediaType = type;
            candidate.title = title;
            candidate.originalTitle = original;
            candidate.year = year;
            candidate.area = area;
            candidate.titleSimilarity = TitleMatcher.titleSimilarity(query, title, original);
            candidate.score = TitleMatcher.score(query, title, original, year, type, area);
            candidate.season = query.season;
            candidates.add(candidate);
        }
        return candidates;
    }

    private MediaMetadata.Builder parseDetail(VodQuery query, String type, String externalId, String body) {
        JsonObject root = JsonSupport.parseObject(body);
        if (root == null) return null;
        boolean tv = "tv".equals(type);

        String title = tv ? JsonSupport.str(root, "name") : JsonSupport.str(root, "title");
        String originalTitle = tv ? JsonSupport.str(root, "original_name") : JsonSupport.str(root, "original_title");
        if (title.isEmpty()) title = originalTitle;
        if (originalTitle.isEmpty()) originalTitle = title;

        String overview = JsonSupport.str(root, "overview");
        String poster = JsonSupport.imageUrl(IMAGE_BASE, JsonSupport.str(root, "poster_path"));
        String backdrop = JsonSupport.imageUrl(IMAGE_BASE, JsonSupport.str(root, "backdrop_path"));
        String date = tv ? JsonSupport.str(root, "first_air_date") : JsonSupport.str(root, "release_date");
        String year = date.length() >= 4 ? date.substring(0, 4) : (query.year > 0 ? String.valueOf(query.year) : "");

        List<String> areaList = new ArrayList<>();
        JsonArray origin = JsonSupport.arr(root, "origin_country");
        if (origin != null) {
            for (JsonElement element : origin) {
                if (element == null || element.isJsonNull()) continue;
                addUnique(areaList, TitleMatcher.countryName(element.getAsString()));
            }
        }
        if (areaList.isEmpty()) {
            JsonArray countries = JsonSupport.arr(root, "production_countries");
            if (countries != null) {
                for (JsonElement element : countries) {
                    if (element == null || !element.isJsonObject()) continue;
                    addUnique(areaList, JsonSupport.str(element.getAsJsonObject(), "name"));
                }
            }
        }
        String area = join(areaList, " / ");

        List<String> genres = new ArrayList<>();
        JsonArray genreArray = JsonSupport.arr(root, "genres");
        if (genreArray != null) {
            for (JsonElement element : genreArray) {
                if (element != null && element.isJsonObject()) addUnique(genres, JsonSupport.str(element.getAsJsonObject(), "name"));
            }
        }

        List<String> companies = new ArrayList<>();
        JsonArray companyArray = JsonSupport.arr(root, "production_companies");
        if (companyArray != null) {
            for (JsonElement element : companyArray) {
                if (element != null && element.isJsonObject()) addUnique(companies, JsonSupport.str(element.getAsJsonObject(), "name"));
            }
        }

        Set<String> directorSet = new LinkedHashSet<>();
        Set<String> writerSet = new LinkedHashSet<>();
        if (tv) {
            JsonArray createdBy = JsonSupport.arr(root, "created_by");
            if (createdBy != null) {
                for (JsonElement element : createdBy) {
                    if (element != null && element.isJsonObject()) addUnique(directorSet, JsonSupport.str(element.getAsJsonObject(), "name"));
                }
            }
        }

        JsonObject credits = JsonSupport.obj(root, "credits");
        JsonObject aggregate = JsonSupport.obj(root, "aggregate_credits");
        JsonObject creditSource = credits != null ? credits : aggregate;
        if (creditSource != null) {
            JsonArray crew = JsonSupport.arr(creditSource, "crew");
            if (crew != null) {
                for (JsonElement element : crew) {
                    if (element == null || !element.isJsonObject()) continue;
                    JsonObject person = element.getAsJsonObject();
                    String name = JsonSupport.str(person, "name");
                    if (name.isEmpty()) continue;
                    List<String> jobs = new ArrayList<>();
                    String job = JsonSupport.str(person, "job");
                    if (!job.isEmpty()) jobs.add(job);
                    JsonArray jobArray = JsonSupport.arr(person, "jobs");
                    if (jobArray != null) {
                        for (JsonElement jobElement : jobArray) {
                            if (jobElement == null || !jobElement.isJsonObject()) continue;
                            addUnique(jobs, JsonSupport.str(jobElement.getAsJsonObject(), "job"));
                        }
                    }
                    for (String item : jobs) {
                        if (isDirectorJob(item)) addUnique(directorSet, name);
                        if (isWriterJob(item)) addUnique(writerSet, name);
                    }
                }
            }
        }
        if (writerSet.isEmpty()) {
            JsonArray createdBy = JsonSupport.arr(root, "created_by");
            if (createdBy != null) {
                for (JsonElement element : createdBy) {
                    if (element != null && element.isJsonObject()) addUnique(writerSet, JsonSupport.str(element.getAsJsonObject(), "name"));
                }
            }
        }

        List<CastMember> cast = new ArrayList<>();
        if (creditSource != null) {
            JsonArray castArray = JsonSupport.arr(creditSource, "cast");
            if (castArray != null) {
                for (JsonElement element : castArray) {
                    if (cast.size() >= 20) break;
                    if (element == null || !element.isJsonObject()) continue;
                    JsonObject person = element.getAsJsonObject();
                    String name = JsonSupport.str(person, "name");
                    if (name.isEmpty()) continue;
                    String role = JsonSupport.str(person, "character");
                    if (role.isEmpty()) {
                        JsonArray roles = JsonSupport.arr(person, "roles");
                        if (roles != null) {
                            List<String> roleNames = new ArrayList<>();
                            for (JsonElement roleElement : roles) {
                                if (roleElement != null && roleElement.isJsonObject()) addUnique(roleNames, JsonSupport.str(roleElement.getAsJsonObject(), "character"));
                                if (roleNames.size() >= 2) break;
                            }
                            role = join(roleNames, " / ");
                        }
                    }
                    String avatar = JsonSupport.imageUrl(IMAGE_BASE, JsonSupport.str(person, "profile_path"));
                    cast.add(new CastMember(name, role, avatar));
                }
            }
        }

        double voteAverage = JsonSupport.dbl(root, "vote_average");
        int voteCount = JsonSupport.integer(root, "vote_count");
        Double rating = voteCount > 0 && voteAverage > 0 ? voteAverage : null;

        int runtime = tv ? 0 : JsonSupport.integer(root, "runtime");
        if (tv) {
            JsonArray episodeRuntime = JsonSupport.arr(root, "episode_run_time");
            if (episodeRuntime != null) {
                for (JsonElement element : episodeRuntime) {
                    if (element == null || element.isJsonNull()) continue;
                    try {
                        int value = element.getAsInt();
                        if (value > 0) {
                            runtime = value;
                            break;
                        }
                    } catch (Exception e) {
                        Log.w(TAG, "解析单集时长失败: " + externalId, e);
                    }
                }
            }
        }

        String contentRating = parseContentRating(root);
        List<MediaComment> comments = parseReviews(root);
        JsonObject externalIds = JsonSupport.obj(root, "external_ids");
        String imdbId = ImdbDictionary.normalizeId(JsonSupport.str(externalIds, "imdb_id"));

        return MediaMetadata.builder()
                .title(title)
                .originalTitle(originalTitle)
                .overview(overview)
                .posterUrl(poster)
                .backdropUrl(backdrop)
                .year(year)
                .area(area)
                .genres(new ArrayList<>(new LinkedHashSet<>(genres)))
                .directors(new ArrayList<>(directorSet))
                .writers(new ArrayList<>(writerSet))
                .productionCompanies(new ArrayList<>(new LinkedHashSet<>(companies)))
                .cast(cast)
                .comments(comments)
                .rating(rating)
                .ratingCount(voteCount)
                .ratingSource("TMDB")
                .contentRating(contentRating)
                .runtimeMinutes(Math.max(0, runtime))
                .season(query.season)
                .provider(ID)
                .externalId(externalId)
                .imdbId(imdbId)
                .attribution(ATTRIBUTION)
                .fetchedAt(System.currentTimeMillis());
    }

    /** 解析随详情附带的用户短评，评分由 10 分制折算为 1~5 星。 */
    private List<MediaComment> parseReviews(JsonObject root) {
        JsonObject reviews = JsonSupport.obj(root, "reviews");
        JsonArray results = JsonSupport.arr(reviews, "results");
        if (results == null) return List.of();
        List<MediaComment> comments = new ArrayList<>();
        for (JsonElement element : results) {
            if (comments.size() >= REVIEW_LIMIT) break;
            if (element == null || !element.isJsonObject()) continue;
            JsonObject item = element.getAsJsonObject();
            String content = JsonSupport.clip(JsonSupport.stripHtml(JsonSupport.str(item, "content")), 500);
            if (content.isEmpty()) continue;
            String author = JsonSupport.str(item, "author");
            JsonObject details = JsonSupport.obj(item, "author_details");
            double value = details == null ? 0 : JsonSupport.dbl(details, "rating");
            Double rating = value > 0 ? Math.min(5.0, Math.max(1.0, value / 2.0)) : null;
            comments.add(new MediaComment(author, content, rating, JsonSupport.str(item, "created_at"), 0));
        }
        return comments;
    }

    private String parseContentRating(JsonObject root) {
        JsonObject releaseDates = JsonSupport.obj(root, "release_dates");
        JsonArray releaseResults = JsonSupport.arr(releaseDates, "results");
        String fallback = "";
        if (releaseResults != null) {
            for (JsonElement element : releaseResults) {
                if (element == null || !element.isJsonObject()) continue;
                JsonObject result = element.getAsJsonObject();
                String iso = JsonSupport.str(result, "iso_3166_1").toUpperCase(Locale.ROOT);
                JsonArray dates = JsonSupport.arr(result, "release_dates");
                if (dates == null) continue;
                for (JsonElement dateElement : dates) {
                    if (dateElement == null || !dateElement.isJsonObject()) continue;
                    String certification = JsonSupport.str(dateElement.getAsJsonObject(), "certification");
                    if (certification.isEmpty()) continue;
                    if ("CN".equals(iso)) return certification;
                    if ("US".equals(iso) && fallback.isEmpty()) fallback = certification;
                    if (fallback.isEmpty()) fallback = certification;
                }
            }
        }
        if (!fallback.isEmpty()) return fallback;
        JsonObject contentRatings = JsonSupport.obj(root, "content_ratings");
        JsonArray ratingResults = JsonSupport.arr(contentRatings, "results");
        if (ratingResults != null) {
            for (JsonElement element : ratingResults) {
                if (element == null || !element.isJsonObject()) continue;
                String rating = JsonSupport.str(element.getAsJsonObject(), "rating");
                if (!rating.isEmpty()) return rating;
            }
        }
        return "";
    }

    private static boolean isDirectorJob(String job) {
        if (job == null) return false;
        String value = job.trim().toLowerCase(Locale.ROOT);
        return value.equals("director") || value.equals("series director") || value.equals("co-director");
    }

    private static boolean isWriterJob(String job) {
        if (job == null) return false;
        String value = job.trim().toLowerCase(Locale.ROOT);
        return value.equals("screenplay") || value.equals("writer") || value.equals("story") || value.equals("teleplay") || value.equals("author") || value.equals("screen story") || value.equals("series writer");
    }

    private static void addUnique(java.util.Collection<String> collection, String value) {
        if (value == null) return;
        String text = value.trim();
        if (!text.isEmpty()) collection.add(text);
    }

    private static String join(List<String> values, String separator) {
        StringBuilder builder = new StringBuilder();
        for (String value : values) {
            if (value == null || value.isEmpty()) continue;
            if (builder.length() > 0) builder.append(separator);
            builder.append(value);
        }
        return builder.toString();
    }
}
