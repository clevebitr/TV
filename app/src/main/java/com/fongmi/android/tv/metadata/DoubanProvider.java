package com.fongmi.android.tv.metadata;

import com.fongmi.android.tv.setting.MediaMetadataSetting;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import okhttp3.HttpUrl;
import okhttp3.Request;

/** 豆瓣非官方公开接口 Provider，免 Key，中文资料覆盖最广；接口无官方保障，失败时由后续源兜底。 */
final class DoubanProvider implements MetadataProvider {

    static final String ID = "douban";
    private static final String SUGGEST_BASE = "https://movie.douban.com/j/subject_suggest";
    private static final String DETAIL_BASE = "https://m.douban.com/rexxar/api/v2/";
    private static final String MOBILE_UA = "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0 Mobile Safari/537.36";
    private static final String ATTRIBUTION = "豆瓣电影（非官方接口）";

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
        return MediaMetadataSetting.isDoubanEnabled();
    }

    @Override
    public void search(VodQuery query, RequestScheduler.Priority priority, SearchCallback callback) {
        HttpUrl base = HttpUrl.parse(SUGGEST_BASE);
        if (base == null) {
            callback.onResult(null, true);
            return;
        }
        HttpUrl url = base.newBuilder()
                .addQueryParameter("q", query.searchTitle.isEmpty() ? query.title : query.searchTitle)
                .build();
        Request request = new Request.Builder()
                .url(url)
                .header("User-Agent", MOBILE_UA)
                .header("Referer", "https://movie.douban.com/")
                .header("Accept", "application/json")
                .build();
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
        String type = "tv".equals(query.mediaType) ? "tv" : "movie";
        HttpUrl base = HttpUrl.parse(DETAIL_BASE + type + "/" + externalId);
        if (base == null) {
            callback.onResult(null, true);
            return;
        }
        HttpUrl url = base.newBuilder().addQueryParameter("for_mobile", "1").build();
        Request request = new Request.Builder()
                .url(url)
                .header("User-Agent", MOBILE_UA)
                .header("Referer", "https://m.douban.com/" + type + "/subject/" + externalId + "/")
                .header("Accept", "application/json")
                .build();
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
            JsonObject item = element.getAsJsonObject();
            String id = JsonSupport.str(item, "id");
            String title = JsonSupport.str(item, "title");
            String type = JsonSupport.str(item, "type").toLowerCase(Locale.ROOT);
            if (id.isEmpty() || title.isEmpty()) continue;
            if (!type.equals("movie") && !type.equals("tv")) continue;
            int year = TitleMatcher.parseYear(JsonSupport.str(item, "year"));
            // 搜索接口不区分电影与剧集，统一按查询类型计算避免误扣分，详情再按类型请求。
            double score = TitleMatcher.score(query, title, "", year, query.mediaType, "");
            if (best == null || score > best.score) {
                best = new MetadataCandidate();
                best.provider = ID;
                best.externalId = id;
                best.mediaType = query.mediaType;
                best.title = title;
                best.originalTitle = "";
                best.year = year;
                best.area = "";
                best.score = score;
            }
        }
        return best != null && best.score >= TitleMatcher.MATCH_THRESHOLD ? best : null;
    }

    private MediaMetadata parseDetail(VodQuery query, String externalId, String body) {
        JsonObject root = JsonSupport.parseObject(body);
        if (root == null) return null;

        String title = JsonSupport.str(root, "title");
        if (title.isEmpty()) title = query.title;
        String original = JsonSupport.str(root, "original_title");
        if (original.isEmpty()) original = title;

        String poster = null;
        JsonObject pic = JsonSupport.obj(root, "pic");
        if (pic != null) {
            for (String key : new String[]{"large", "normal", "small"}) {
                poster = JsonSupport.str(pic, key);
                if (!poster.isEmpty()) break;
            }
        }
        if (poster != null && poster.isEmpty()) poster = null;

        List<String> genres = new ArrayList<>();
        JsonArray genreArray = JsonSupport.arr(root, "genres");
        if (genreArray != null) {
            for (JsonElement element : genreArray) {
                if (element != null && element.isJsonPrimitive()) addUnique(genres, element.getAsString());
            }
        }

        List<String> countries = new ArrayList<>();
        JsonArray countryArray = JsonSupport.arr(root, "countries");
        if (countryArray != null) {
            for (JsonElement element : countryArray) {
                if (element != null && element.isJsonPrimitive()) addUnique(countries, element.getAsString());
            }
        }

        List<String> directors = new ArrayList<>();
        JsonArray directorArray = JsonSupport.arr(root, "directors");
        if (directorArray != null) {
            for (JsonElement element : directorArray) {
                if (element == null || !element.isJsonObject()) continue;
                addUnique(directors, JsonSupport.str(element.getAsJsonObject(), "name"));
            }
        }

        List<CastMember> cast = new ArrayList<>();
        JsonArray actorArray = JsonSupport.arr(root, "actors");
        if (actorArray != null) {
            for (JsonElement element : actorArray) {
                if (cast.size() >= 20) break;
                if (element == null || !element.isJsonObject()) continue;
                JsonObject actor = element.getAsJsonObject();
                String name = JsonSupport.str(actor, "name");
                if (name.isEmpty()) continue;
                String role = JsonSupport.str(actor, "character");
                String avatar = null;
                JsonObject avatarObject = JsonSupport.obj(actor, "avatar");
                if (avatarObject != null) {
                    avatar = JsonSupport.firstNonEmpty(JsonSupport.str(avatarObject, "large"), JsonSupport.str(avatarObject, "normal"));
                    if (avatar.isEmpty()) avatar = null;
                }
                cast.add(new CastMember(name, role, avatar));
            }
        }

        String year = JsonSupport.str(root, "year");
        if (year.isEmpty()) {
            JsonArray pubdates = JsonSupport.arr(root, "pubdate");
            if (pubdates != null && pubdates.size() > 0 && !pubdates.get(0).isJsonNull()) {
                year = String.valueOf(TitleMatcher.parseYear(pubdates.get(0).getAsString()));
                if (year.equals("0")) year = "";
            }
        }

        int runtime = 0;
        JsonArray durations = JsonSupport.arr(root, "durations");
        if (durations != null) {
            for (JsonElement element : durations) {
                if (element == null || element.isJsonNull()) continue;
                runtime = parseMinutes(element.getAsString());
                if (runtime > 0) break;
            }
        }

        JsonObject ratingObject = JsonSupport.obj(root, "rating");
        double average = JsonSupport.dbl(ratingObject, "value");
        int count = JsonSupport.integer(ratingObject, "count");
        Double rating = count > 0 && average > 0 ? average : null;

        return MediaMetadata.builder()
                .title(title)
                .originalTitle(original)
                .overview(JsonSupport.str(root, "intro"))
                .posterUrl(poster)
                .backdropUrl(null)
                .year(year)
                .area(join(countries, " / "))
                .genres(genres)
                .directors(directors)
                .writers(new ArrayList<>())
                .productionCompanies(new ArrayList<>())
                .cast(cast)
                .rating(rating)
                .ratingCount(count)
                .ratingSource("豆瓣")
                .contentRating("")
                .runtimeMinutes(runtime)
                .provider(ID)
                .externalId(externalId)
                .attribution(ATTRIBUTION)
                .fetchedAt(System.currentTimeMillis())
                .build();
    }

    private static int parseMinutes(String text) {
        if (text == null || text.isEmpty()) return 0;
        StringBuilder digits = new StringBuilder();
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c >= '0' && c <= '9') digits.append(c);
            else if (digits.length() > 0) break;
        }
        if (digits.length() == 0) return 0;
        try {
            return Integer.parseInt(digits.toString());
        } catch (Throwable ignored) {
            return 0;
        }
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
