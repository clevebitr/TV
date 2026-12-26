package com.fongmi.android.tv.metadata;

import com.fongmi.android.tv.setting.MediaMetadataSetting;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.util.ArrayList;
import java.util.Collections;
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
    private static final int COMMENT_LIMIT = 5;

    @Override
    public String id() {
        return ID;
    }

    @Override
    public String sourceName() {
        return "豆瓣";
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
    public boolean providesReviews() {
        return true;
    }

    @Override
    public void searchCandidates(VodQuery query, RequestScheduler.Priority priority, CandidatesCallback callback) {
        HttpUrl base = HttpUrl.parse(SUGGEST_BASE);
        if (base == null) {
            callback.onResult(Collections.emptyList(), true);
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
            if (failed || body == null || JsonSupport.parseObject(body) == null) {
                callback.onResult(null, true);
                return;
            }
            // 短评属于增强信息，单独请求失败时仍返回无短评的详情
            fetchComments(type, externalId, priority, comments -> {
                try {
                    MediaMetadata.Builder builder = parseDetail(query, externalId, body);
                    callback.onResult(builder.comments(comments).build(), false);
                } catch (Throwable ignored) {
                    callback.onResult(null, true);
                }
            });
        });
    }

    private void fetchComments(String type, String externalId, RequestScheduler.Priority priority, CommentCallback callback) {
        HttpUrl base = HttpUrl.parse(DETAIL_BASE + type + "/" + externalId + "/interests");
        if (base == null) {
            callback.onResult(Collections.emptyList());
            return;
        }
        HttpUrl url = base.newBuilder()
                .addQueryParameter("count", String.valueOf(COMMENT_LIMIT))
                .addQueryParameter("order_by", "hot")
                .build();
        Request request = new Request.Builder()
                .url(url)
                .header("User-Agent", MOBILE_UA)
                .header("Referer", "https://m.douban.com/" + type + "/subject/" + externalId + "/")
                .header("Accept", "application/json")
                .build();
        RequestScheduler.get().enqueue(ID, "interests:" + externalId, priority, request, (body, failed) -> {
            if (failed || body == null) {
                callback.onResult(Collections.emptyList());
                return;
            }
            try {
                callback.onResult(parseComments(body));
            } catch (Throwable ignored) {
                callback.onResult(Collections.emptyList());
            }
        });
    }

    private List<MediaComment> parseComments(String body) {
        JsonObject root = JsonSupport.parseObject(body);
        JsonArray array = JsonSupport.arr(root, "interests");
        if (array == null) return Collections.emptyList();
        List<MediaComment> comments = new ArrayList<>();
        for (JsonElement element : array) {
            if (comments.size() >= COMMENT_LIMIT) break;
            if (element == null || !element.isJsonObject()) continue;
            JsonObject item = element.getAsJsonObject();
            String content = JsonSupport.str(item, "comment");
            if (content.isEmpty()) continue;
            JsonObject user = JsonSupport.obj(item, "user");
            String author = user == null ? "" : JsonSupport.str(user, "name");
            double value = JsonSupport.dbl(JsonSupport.obj(item, "rating"), "value");
            Double rating = value > 0 ? value : null;
            comments.add(new MediaComment(author, content, rating, JsonSupport.str(item, "create_time"), JsonSupport.integer(item, "vote_count")));
        }
        return comments;
    }

    private List<MetadataCandidate> parseCandidates(VodQuery query, String body) {
        JsonArray root = JsonSupport.parseArray(body);
        if (root == null) return Collections.emptyList();
        List<MetadataCandidate> candidates = new ArrayList<>();
        for (JsonElement element : root) {
            if (element == null || !element.isJsonObject()) continue;
            JsonObject item = element.getAsJsonObject();
            String id = JsonSupport.str(item, "id");
            String title = JsonSupport.str(item, "title");
            String type = JsonSupport.str(item, "type").toLowerCase(Locale.ROOT);
            if (id.isEmpty() || title.isEmpty()) continue;
            if (!type.equals("movie") && !type.equals("tv")) continue;
            int year = TitleMatcher.parseYear(JsonSupport.str(item, "year"));
            MetadataCandidate candidate = new MetadataCandidate();
            candidate.provider = ID;
            candidate.externalId = id;
            // 详情接口按查询类型请求，候选类型保持与详情路径一致，只在评分时参考接口返回的类型。
            candidate.mediaType = query.mediaType;
            candidate.title = title;
            candidate.originalTitle = JsonSupport.str(item, "sub_title");
            candidate.year = year;
            candidate.area = "";
            // 把已解析的 sub_title 当英文原名一并参与评分，英文片名也能命中
            candidate.score = TitleMatcher.score(query, title, candidate.originalTitle, year, type, "");
            candidate.season = query.season;
            candidates.add(candidate);
        }
        return candidates;
    }

    private MediaMetadata.Builder parseDetail(VodQuery query, String externalId, String body) {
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
                .season(query.season)
                .provider(ID)
                .externalId(externalId)
                .attribution(ATTRIBUTION)
                .fetchedAt(System.currentTimeMillis());
    }

    /** 短评抓取回调，失败时返回空列表。 */
    private interface CommentCallback {
        void onResult(List<MediaComment> comments);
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
