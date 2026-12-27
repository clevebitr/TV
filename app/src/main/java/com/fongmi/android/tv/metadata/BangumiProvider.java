package com.fongmi.android.tv.metadata;

import android.util.Log;

import com.fongmi.android.tv.BuildConfig;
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
import okhttp3.MediaType;
import okhttp3.Request;
import okhttp3.RequestBody;

/** Bangumi (bgm.tv) Provider。 */
final class BangumiProvider implements MetadataProvider {

    static final String ID = "bangumi";
    private static final String TAG = "BangumiProvider";
    private static final String BASE = "https://api.bgm.tv";
    private static final String NEXT_BASE = "https://next.bgm.tv";
    private static final String USER_AGENT = "clevebitr/TV/" + BuildConfig.VERSION_NAME + " (Android) (https://github.com/clevebitr/TV)";
    private static final String ATTRIBUTION = "Bangumi (bgm.tv)";
    private static final int REVIEW_LIMIT = 5;

    @Override
    public String id() {
        return ID;
    }

    @Override
    public String sourceName() {
        return "Bangumi";
    }

    @Override
    public String attribution() {
        return ATTRIBUTION;
    }

    @Override
    public boolean isAvailable() {
        return MediaMetadataSetting.isBangumiEnabled();
    }

    @Override
    public Set<MetadataCapability> capabilities() {
        // 吐槽箱作为短评，无分集剧照
        return EnumSet.of(MetadataCapability.REVIEWS);
    }

    @Override
    public void searchCandidates(VodQuery query, RequestScheduler.Priority priority, CandidatesCallback callback) {
        HttpUrl base = HttpUrl.parse(BASE + "/v0/search/subjects");
        if (base == null) {
            callback.onResult(Collections.emptyList(), true);
            return;
        }
        HttpUrl url = base.newBuilder().addQueryParameter("limit", "10").addQueryParameter("offset", "0").build();
        String keyword = query.searchKeyword();
        JsonObject payload = new JsonObject();
        payload.addProperty("keyword", keyword);
        payload.addProperty("sort", "match");
        JsonObject filter = new JsonObject();
        JsonArray types = new JsonArray();
        types.add(query.anime ? 2 : 6);
        filter.add("type", types);
        filter.addProperty("nsfw", false);
        payload.add("filter", filter);
        RequestBody body = RequestBody.create(payload.toString(), MediaType.get("application/json; charset=utf-8"));
        Request request = new Request.Builder()
                .url(url)
                .header("User-Agent", USER_AGENT)
                .header("Accept", "application/json")
                .post(body)
                .build();
        RequestScheduler.get().enqueue(ID, "search:" + query.key + ":" + TitleMatcher.normalize(keyword), priority, request, (responseBody, failed) -> {
            if (failed || responseBody == null) {
                callback.onResult(Collections.emptyList(), true);
                return;
            }
            try {
                callback.onResult(parseCandidates(query, responseBody), false);
            } catch (Exception e) {
                Log.w(TAG, "解析搜索候选失败: " + query.key, e);
                callback.onResult(Collections.emptyList(), true);
            }
        });
    }

    @Override
    public void detail(VodQuery query, String externalId, RequestScheduler.Priority priority, DetailCallback callback) {
        HttpUrl base = HttpUrl.parse(BASE + "/v0/subjects/" + externalId);
        if (base == null) {
            callback.onResult(null, true);
            return;
        }
        Request request = new Request.Builder()
                .url(base)
                .header("User-Agent", USER_AGENT)
                .header("Accept", "application/json")
                .get()
                .build();
        RequestScheduler.get().enqueue(ID, "detail:" + externalId, priority, request, (body, failed) -> {
            if (failed || body == null) {
                callback.onResult(null, true);
                return;
            }
            try {
                MediaMetadata metadata = parseDetail(query, externalId, body);
                if (metadata == null) {
                    callback.onResult(null, true);
                    return;
                }
                // 短评属于增强信息，单独请求失败时仍返回无短评的详情
                fetchComments(metadata.getExternalId().isEmpty() ? externalId : metadata.getExternalId(), priority, comments -> {
                    try {
                        callback.onResult(comments.isEmpty() ? metadata : metadata.toBuilder().comments(comments).build(), false);
                    } catch (Exception e) {
                        Log.w(TAG, "详情回调执行异常: " + externalId, e);
                        callback.onResult(metadata, false);
                    }
                });
            } catch (Exception e) {
                Log.w(TAG, "解析详情失败: " + externalId, e);
                callback.onResult(null, true);
            }
        });
    }

    /** 新版接口的条目吐槽箱，取前 5 条短评；评分由 10 分制折算为 1~5 星。 */
    private void fetchComments(String externalId, RequestScheduler.Priority priority, CommentCallback callback) {
        HttpUrl base = HttpUrl.parse(NEXT_BASE + "/p1/subjects/" + externalId + "/comments");
        if (base == null) {
            callback.onResult(Collections.emptyList());
            return;
        }
        HttpUrl url = base.newBuilder()
                .addQueryParameter("limit", String.valueOf(REVIEW_LIMIT))
                .addQueryParameter("offset", "0")
                .build();
        Request request = new Request.Builder()
                .url(url)
                .header("User-Agent", USER_AGENT)
                .header("Accept", "application/json")
                .get()
                .build();
        RequestScheduler.get().enqueue(ID, "comments:" + externalId, priority, request, (body, failed) -> {
            if (failed || body == null) {
                callback.onResult(Collections.emptyList());
                return;
            }
            try {
                callback.onResult(parseComments(body));
            } catch (Exception e) {
                Log.w(TAG, "解析短评失败: " + externalId, e);
                callback.onResult(Collections.emptyList());
            }
        });
    }

    private List<MediaComment> parseComments(String body) {
        JsonArray data = JsonSupport.arr(JsonSupport.parseObject(body), "data");
        if (data == null) return Collections.emptyList();
        List<MediaComment> comments = new ArrayList<>();
        for (JsonElement element : data) {
            if (comments.size() >= REVIEW_LIMIT) break;
            if (element == null || !element.isJsonObject()) continue;
            JsonObject item = element.getAsJsonObject();
            String content = JsonSupport.clip(JsonSupport.str(item, "comment"), 500);
            if (content.isEmpty()) continue;
            JsonObject user = JsonSupport.obj(item, "user");
            String author = JsonSupport.firstNonEmpty(JsonSupport.str(user, "nickname"), JsonSupport.str(user, "username"));
            int rate = JsonSupport.integer(item, "rate");
            Double rating = rate > 0 ? Math.min(5.0, Math.max(1.0, rate / 2.0)) : null;
            String time = JsonSupport.formatEpochDate(JsonSupport.longValue(item, "updatedAt"));
            comments.add(new MediaComment(author, content, rating, time, 0));
        }
        return comments;
    }

    private interface CommentCallback {
        void onResult(List<MediaComment> comments);
    }

    private List<MetadataCandidate> parseCandidates(VodQuery query, String body) {
        JsonObject root = JsonSupport.parseObject(body);
        JsonArray data = JsonSupport.arr(root, "data");
        if (data == null) return Collections.emptyList();
        List<MetadataCandidate> candidates = new ArrayList<>();
        for (JsonElement element : data) {
            if (element == null || !element.isJsonObject()) continue;
            JsonObject item = element.getAsJsonObject();
            String id = JsonSupport.str(item, "id");
            if (id.isEmpty()) continue;
            String name = JsonSupport.str(item, "name");
            String nameCn = JsonSupport.str(item, "name_cn");
            String title = nameCn.isEmpty() ? name : nameCn;
            String date = JsonSupport.str(item, "date");
            int year = TitleMatcher.parseYear(date);
            String platform = JsonSupport.str(item, "platform");
            String mediaType = platform.contains("剧场") || platform.contains("电影") ? "movie" : "tv";
            MetadataCandidate candidate = new MetadataCandidate();
            candidate.provider = ID;
            candidate.externalId = id;
            candidate.mediaType = mediaType;
            candidate.title = title;
            candidate.originalTitle = name;
            candidate.year = year;
            candidate.area = "";
            candidate.titleSimilarity = TitleMatcher.titleSimilarity(query, title, name);
            candidate.score = TitleMatcher.score(query, title, name, year, mediaType, "");
            candidate.season = query.season;
            candidates.add(candidate);
        }
        return candidates;
    }

    private MediaMetadata parseDetail(VodQuery query, String externalId, String body) {
        JsonObject root = JsonSupport.parseObject(body);
        if (root == null) return null;
        String name = JsonSupport.str(root, "name");
        String nameCn = JsonSupport.str(root, "name_cn");
        String title = nameCn.isEmpty() ? name : nameCn;
        if (title.isEmpty()) title = query.title;
        String originalTitle = name.isEmpty() ? title : name;

        String summary = JsonSupport.str(root, "summary");
        String date = JsonSupport.str(root, "date");
        String year = date.length() >= 4 ? date.substring(0, 4) : (query.year > 0 ? String.valueOf(query.year) : "");

        String poster = null;
        JsonObject images = JsonSupport.obj(root, "images");
        if (images != null) {
            for (String key : new String[]{"large", "common", "medium", "small", "grid"}) {
                poster = JsonSupport.imageUrl("https://lain.bgm.tv", JsonSupport.str(images, key));
                if (poster != null) break;
            }
        }

        List<String> genres = new ArrayList<>();
        JsonArray tags = JsonSupport.arr(root, "tags");
        if (tags != null) {
            for (JsonElement element : tags) {
                if (genres.size() >= 12) break;
                if (element == null || !element.isJsonObject()) continue;
                String tag = JsonSupport.str(element.getAsJsonObject(), "name");
                if (!tag.isEmpty() && !genres.contains(tag)) genres.add(tag);
            }
        }

        Set<String> directors = new LinkedHashSet<>();
        Set<String> writers = new LinkedHashSet<>();
        Set<String> companies = new LinkedHashSet<>();
        List<CastMember> cast = new ArrayList<>();
        String area = "";
        int runtime = parseDuration(JsonSupport.str(root, "duration"));

        JsonArray infobox = JsonSupport.arr(root, "infobox");
        if (infobox != null) {
            for (JsonElement element : infobox) {
                if (element == null || !element.isJsonObject()) continue;
                JsonObject item = element.getAsJsonObject();
                String key = JsonSupport.str(item, "key");
                List<String> values = new ArrayList<>();
                collectValues(item.get("value"), values);
                if (values.isEmpty()) continue;
                String normalizedKey = key.toLowerCase(Locale.ROOT);
                if (normalizedKey.contains("导演") || normalizedKey.contains("監督") || normalizedKey.contains("监督")) {
                    for (String value : values) addUnique(directors, value);
                } else if (normalizedKey.contains("编剧") || normalizedKey.contains("脚本") || normalizedKey.contains("系列构成") || normalizedKey.contains("故事")) {
                    for (String value : values) addUnique(writers, value);
                } else if (normalizedKey.contains("动画制作") || normalizedKey.contains("制作公司") || normalizedKey.contains("出品") || normalizedKey.contains("发行") || normalizedKey.equals("制作") || normalizedKey.equals("製作")) {
                    for (String value : values) addUnique(companies, value);
                } else if (normalizedKey.contains("国家") || normalizedKey.contains("地区")) {
                    if (area.isEmpty()) area = join(values, " / ");
                } else if (normalizedKey.contains("片长") || normalizedKey.contains("时长")) {
                    if (runtime <= 0) for (String value : values) {
                        runtime = parseDuration(value);
                        if (runtime > 0) break;
                    }
                } else if (normalizedKey.contains("主演") || normalizedKey.contains("声优") || normalizedKey.contains("配音")) {
                    for (String value : values) {
                        for (String namePart : value.split("[、,，/]")) {
                            String trimmed = namePart.trim();
                            if (!trimmed.isEmpty()) cast.add(new CastMember(trimmed, "", null));
                        }
                    }
                }
            }
        }

        JsonObject ratingObject = JsonSupport.obj(root, "rating");
        double score = JsonSupport.dbl(ratingObject, "score");
        int total = JsonSupport.integer(ratingObject, "total");
        Double rating = total > 0 && score > 0 ? score : null;

        String id = JsonSupport.str(root, "id");
        if (id.isEmpty()) id = externalId;

        return MediaMetadata.builder()
                .title(title)
                .originalTitle(originalTitle)
                .overview(summary)
                .posterUrl(poster)
                .backdropUrl(null)
                .year(year)
                .area(area)
                .genres(genres)
                .directors(new ArrayList<>(directors))
                .writers(new ArrayList<>(writers))
                .productionCompanies(new ArrayList<>(companies))
                .cast(cast)
                .rating(rating)
                .ratingCount(total)
                .ratingSource("Bangumi")
                .contentRating("")
                .runtimeMinutes(Math.max(0, runtime))
                .season(query.season)
                .provider(ID)
                .externalId(id)
                .attribution(ATTRIBUTION)
                .fetchedAt(System.currentTimeMillis())
                .build();
    }

    private static void collectValues(JsonElement element, List<String> out) {
        if (element == null || element.isJsonNull()) return;
        if (element.isJsonPrimitive()) {
            String value = element.getAsString().trim();
            if (!value.isEmpty()) out.add(value);
            return;
        }
        if (element.isJsonArray()) {
            for (JsonElement child : element.getAsJsonArray()) collectValues(child, out);
            return;
        }
        if (element.isJsonObject()) {
            JsonObject object = element.getAsJsonObject();
            if (object.has("v")) collectValues(object.get("v"), out);
            else if (object.has("name")) collectValues(object.get("name"), out);
        }
    }

    private static int parseDuration(String value) {
        if (value == null || value.isEmpty()) return 0;
        StringBuilder digits = new StringBuilder();
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c >= '0' && c <= '9') digits.append(c);
            else if (digits.length() > 0) break;
        }
        if (digits.length() == 0) return 0;
        try {
            return Integer.parseInt(digits.toString());
        } catch (Exception e) {
            Log.w(TAG, "解析时长失败: " + value, e);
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
