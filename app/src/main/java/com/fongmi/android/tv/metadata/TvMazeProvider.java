package com.fongmi.android.tv.metadata;

import androidx.annotation.Nullable;

import com.fongmi.android.tv.setting.MediaMetadataSetting;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import okhttp3.HttpUrl;
import okhttp3.Request;

/** TVmaze Provider，免 Key，覆盖电视剧与综艺。 */
final class TvMazeProvider implements MetadataProvider {

    static final String ID = "tvmaze";
    private static final String BASE = "https://api.tvmaze.com";
    private static final String ATTRIBUTION = "TV show data provided by TVmaze.com (CC BY-SA)";

    @Override
    public String id() {
        return ID;
    }

    @Override
    public String sourceName() {
        return "TVmaze";
    }

    @Override
    public String attribution() {
        return ATTRIBUTION;
    }

    @Override
    public boolean isAvailable() {
        return MediaMetadataSetting.isTvMazeEnabled();
    }

    @Override
    public void searchCandidates(VodQuery query, RequestScheduler.Priority priority, CandidatesCallback callback) {
        if (!"tv".equals(query.mediaType)) {
            callback.onResult(Collections.emptyList(), false);
            return;
        }
        String keyword = query.searchTitle.isEmpty() ? query.title : query.searchTitle;
        if (!WikidataTitle.needResolve(keyword)) {
            requestShows(query, keyword, priority, callback);
            return;
        }
        // TVmaze 不认中文关键词，先用 Wikidata 拿英文原名再搜，失败时回落原关键词
        WikidataTitle.resolve(keyword, priority, english -> {
            if (english.isEmpty() || english.equalsIgnoreCase(keyword)) {
                requestShows(query, keyword, priority, callback);
                return;
            }
            requestShows(query.withAlias(english), english, priority, (candidates, failed) -> {
                if (candidates != null && !candidates.isEmpty()) callback.onResult(candidates, failed);
                else requestShows(query, keyword, priority, callback);
            });
        });
    }

    private void requestShows(VodQuery query, String keyword, RequestScheduler.Priority priority, CandidatesCallback callback) {
        HttpUrl base = HttpUrl.parse(BASE + "/search/shows");
        if (base == null) {
            callback.onResult(Collections.emptyList(), true);
            return;
        }
        HttpUrl url = base.newBuilder().addQueryParameter("q", keyword).build();
        Request request = new Request.Builder().url(url).header("Accept", "application/json").build();
        RequestScheduler.get().enqueue(ID, "search:" + query.key + ":" + TitleMatcher.normalize(keyword), priority, request, (body, failed) -> {
            if (failed || body == null) {
                callback.onResult(Collections.emptyList(), true);
                return;
            }
            try {
                callback.onResult(parseCandidates(query, body), false);
            } catch (Throwable ignored) {
                callback.onResult(Collections.emptyList(), true);
            }
        });
    }

    @Override
    public void detail(VodQuery query, String externalId, RequestScheduler.Priority priority, DetailCallback callback) {
        HttpUrl base = HttpUrl.parse(BASE + "/shows/" + externalId);
        if (base == null) {
            callback.onResult(null, true);
            return;
        }
        HttpUrl url = base.newBuilder().addQueryParameter("embed[]", "cast").build();
        Request request = new Request.Builder().url(url).header("Accept", "application/json").build();
        RequestScheduler.get().enqueue(ID, "detail:" + externalId, priority, request, (body, failed) -> {
            if (failed || body == null) {
                callback.onResult(null, true);
                return;
            }
            try {
                MediaMetadata.Builder builder = parseDetail(query, externalId, body);
                if (builder == null) {
                    callback.onResult(null, true);
                    return;
                }
                if (query.season <= 0 || !"tv".equals(query.mediaType)) {
                    callback.onResult(builder.build(), false);
                    return;
                }
                // 第 N 季：用季简介、季海报与首播年覆盖整部剧的对应字段，其余沿用剧集资料
                fetchSeason(query, externalId, priority, season -> {
                    try {
                        callback.onResult(applySeason(builder, season).build(), false);
                    } catch (Throwable ignored) {
                        callback.onResult(null, true);
                    }
                });
            } catch (Throwable ignored) {
                callback.onResult(null, true);
            }
        });
    }

    private void fetchSeason(VodQuery query, String showId, RequestScheduler.Priority priority, SeasonCallback callback) {
        HttpUrl base = HttpUrl.parse(BASE + "/shows/" + showId + "/seasons");
        if (base == null) {
            callback.onResult(null);
            return;
        }
        Request request = new Request.Builder().url(base).header("Accept", "application/json").build();
        RequestScheduler.get().enqueue(ID, "seasons:" + showId, priority, request, (body, failed) -> {
            if (failed || body == null) {
                callback.onResult(null);
                return;
            }
            try {
                callback.onResult(findSeason(body, query.season));
            } catch (Throwable ignored) {
                callback.onResult(null);
            }
        });
    }

    private JsonObject findSeason(String body, int number) {
        JsonArray seasons = JsonSupport.parseArray(body);
        if (seasons == null) return null;
        for (JsonElement element : seasons) {
            if (element == null || !element.isJsonObject()) continue;
            JsonObject season = element.getAsJsonObject();
            if (JsonSupport.integer(season, "number") == number) return season;
        }
        return null;
    }

    private MediaMetadata.Builder applySeason(MediaMetadata.Builder builder, JsonObject season) {
        if (season == null) return builder;
        String overview = JsonSupport.stripHtml(JsonSupport.str(season, "summary"));
        if (!overview.isEmpty()) builder.overview(overview);
        JsonObject image = JsonSupport.obj(season, "image");
        String poster = JsonSupport.firstNonEmpty(JsonSupport.str(image, "original"), JsonSupport.str(image, "medium"));
        if (!poster.isEmpty()) builder.posterUrl(poster);
        int year = TitleMatcher.parseYear(JsonSupport.str(season, "premiereDate"));
        if (year > 0) builder.year(String.valueOf(year));
        return builder;
    }

    /** 季信息拉取回调，未命中季时传 null。 */
    private interface SeasonCallback {
        void onResult(@Nullable JsonObject season);
    }

    private List<MetadataCandidate> parseCandidates(VodQuery query, String body) {
        JsonArray root = JsonSupport.parseArray(body);
        if (root == null) return Collections.emptyList();
        List<MetadataCandidate> candidates = new ArrayList<>();
        for (JsonElement element : root) {
            if (element == null || !element.isJsonObject()) continue;
            JsonObject entry = element.getAsJsonObject();
            JsonObject show = JsonSupport.obj(entry, "show");
            if (show == null) continue;
            String id = JsonSupport.str(show, "id");
            String title = JsonSupport.str(show, "name");
            if (id.isEmpty() || title.isEmpty()) continue;
            int year = TitleMatcher.parseYear(JsonSupport.str(show, "premiered"));
            String area = area(show);
            MetadataCandidate candidate = new MetadataCandidate();
            candidate.provider = ID;
            candidate.externalId = id;
            candidate.mediaType = "tv";
            candidate.title = title;
            candidate.originalTitle = "";
            candidate.year = year;
            candidate.area = area;
            candidate.score = TitleMatcher.score(query, title, "", year, "tv", area);
            candidate.season = query.season;
            candidates.add(candidate);
        }
        return candidates;
    }

    private MediaMetadata.Builder parseDetail(VodQuery query, String externalId, String body) {
        JsonObject root = JsonSupport.parseObject(body);
        if (root == null) return null;

        String title = JsonSupport.str(root, "name");
        if (title.isEmpty()) title = query.title;
        int year = TitleMatcher.parseYear(JsonSupport.str(root, "premiered"));
        String yearText = year > 0 ? String.valueOf(year) : "";

        JsonObject image = JsonSupport.obj(root, "image");
        String poster = JsonSupport.firstNonEmpty(JsonSupport.str(image, "original"), JsonSupport.str(image, "medium"));
        if (poster.isEmpty()) poster = null;

        List<String> genres = new ArrayList<>();
        JsonArray genreArray = JsonSupport.arr(root, "genres");
        if (genreArray != null) {
            for (JsonElement element : genreArray) {
                if (element != null && element.isJsonPrimitive()) addUnique(genres, element.getAsString());
            }
        }

        List<CastMember> cast = new ArrayList<>();
        JsonObject embedded = JsonSupport.obj(root, "_embedded");
        JsonArray castArray = JsonSupport.arr(embedded, "cast");
        if (castArray != null) {
            for (JsonElement element : castArray) {
                if (cast.size() >= 20) break;
                if (element == null || !element.isJsonObject()) continue;
                JsonObject item = element.getAsJsonObject();
                JsonObject person = JsonSupport.obj(item, "person");
                String name = JsonSupport.str(person, "name");
                if (name.isEmpty()) continue;
                JsonObject character = JsonSupport.obj(item, "character");
                String role = JsonSupport.str(character, "name");
                JsonObject personImage = JsonSupport.obj(person, "image");
                String avatar = JsonSupport.firstNonEmpty(JsonSupport.str(personImage, "medium"), JsonSupport.str(personImage, "original"));
                cast.add(new CastMember(name, role, avatar.isEmpty() ? null : avatar));
            }
        }

        JsonObject ratingObject = JsonSupport.obj(root, "rating");
        double average = JsonSupport.dbl(ratingObject, "average");
        Double rating = average > 0 ? average : null;

        return MediaMetadata.builder()
                .title(title)
                .originalTitle("")
                .overview(JsonSupport.stripHtml(JsonSupport.str(root, "summary")))
                .posterUrl(poster)
                .backdropUrl(null)
                .year(yearText)
                .area(area(root))
                .genres(genres)
                .directors(new ArrayList<>())
                .writers(new ArrayList<>())
                .productionCompanies(new ArrayList<>())
                .cast(cast)
                .rating(rating)
                .ratingCount(0)
                .ratingSource("TVmaze")
                .contentRating("")
                .runtimeMinutes(Math.max(0, JsonSupport.integer(root, "runtime")))
                .season(query.season)
                .provider(ID)
                .externalId(externalId)
                .attribution(ATTRIBUTION)
                .fetchedAt(System.currentTimeMillis());
    }

    /** 优先取电视台所属国家，其次取网络平台所属国家。 */
    private static String area(JsonObject show) {
        JsonObject network = JsonSupport.obj(show, "network");
        if (network == null) network = JsonSupport.obj(show, "webChannel");
        JsonObject country = JsonSupport.obj(network, "country");
        String name = JsonSupport.str(country, "name");
        if (!name.isEmpty()) return TitleMatcher.countryName(name);
        String code = JsonSupport.str(country, "code");
        return code.isEmpty() ? "" : TitleMatcher.countryName(code);
    }

    private static void addUnique(java.util.Collection<String> collection, String value) {
        if (value == null) return;
        String text = value.trim();
        if (!text.isEmpty()) collection.add(text);
    }
}
