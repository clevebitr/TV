package com.fongmi.android.tv.metadata;

import com.fongmi.android.tv.setting.MediaMetadataSetting;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.util.ArrayList;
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
    public String attribution() {
        return ATTRIBUTION;
    }

    @Override
    public boolean isAvailable() {
        return MediaMetadataSetting.isTvMazeEnabled();
    }

    @Override
    public void search(VodQuery query, RequestScheduler.Priority priority, SearchCallback callback) {
        if (!"tv".equals(query.mediaType)) {
            callback.onResult(null, false);
            return;
        }
        HttpUrl base = HttpUrl.parse(BASE + "/search/shows");
        if (base == null) {
            callback.onResult(null, true);
            return;
        }
        HttpUrl url = base.newBuilder()
                .addQueryParameter("q", query.searchTitle.isEmpty() ? query.title : query.searchTitle)
                .build();
        Request request = new Request.Builder().url(url).header("Accept", "application/json").build();
        RequestScheduler.get().enqueue(ID, "search:" + query.key, priority, request, (body, failed) -> {
            if (failed || body == null) {
                callback.onResult(null, true);
                return;
            }
            try {
                callback.onResult(parseSearch(query, body), false);
            } catch (Throwable ignored) {
                callback.onResult(null, true);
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
                MediaMetadata metadata = parseDetail(query, externalId, body);
                callback.onResult(metadata, metadata == null);
            } catch (Throwable ignored) {
                callback.onResult(null, true);
            }
        });
    }

    private MetadataCandidate parseSearch(VodQuery query, String body) {
        JsonArray root = JsonSupport.parseArray(body);
        if (root == null) return null;
        MetadataCandidate best = null;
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
            double score = TitleMatcher.score(query, title, "", year, "tv", area);
            if (best == null || score > best.score) {
                best = new MetadataCandidate();
                best.provider = ID;
                best.externalId = id;
                best.mediaType = "tv";
                best.title = title;
                best.originalTitle = "";
                best.year = year;
                best.area = area;
                best.score = score;
            }
        }
        return best != null && best.score >= TitleMatcher.MATCH_THRESHOLD ? best : null;
    }

    private MediaMetadata parseDetail(VodQuery query, String externalId, String body) {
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
                .provider(ID)
                .externalId(externalId)
                .attribution(ATTRIBUTION)
                .fetchedAt(System.currentTimeMillis())
                .build();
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
