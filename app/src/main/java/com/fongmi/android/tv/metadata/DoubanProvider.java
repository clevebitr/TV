package com.fongmi.android.tv.metadata;

import android.util.Log;

import com.fongmi.android.tv.setting.MediaMetadataSetting;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import okhttp3.HttpUrl;
import okhttp3.Request;

/** 豆瓣非官方公开接口 Provider，免 Key，中文资料覆盖最广；接口无官方保障，失败时由后续源兜底。 */
final class DoubanProvider implements MetadataProvider {

    static final String ID = DoubanApi.ID;
    private static final String TAG = "DoubanProvider";
    private static final String DETAIL_BASE = "https://m.douban.com/rexxar/api/v2/";
    static final String MOBILE_UA = MetadataHttp.MOBILE_UA;
    private static final String ATTRIBUTION = "豆瓣电影（非官方接口）";
    private static final int COMMENT_LIMIT = 5;
    private static final int CAST_LIMIT = 20;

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
    public Set<MetadataCapability> capabilities() {
        // 短评、剧照（条目相册）与 IMDb 编号均可用，且基础详情后还有异步增强
        return EnumSet.of(MetadataCapability.REVIEWS, MetadataCapability.EPISODE_STILLS, MetadataCapability.IMDB_ID, MetadataCapability.ASYNC_ENHANCEMENT);
    }

    @Override
    public void searchCandidates(VodQuery query, RequestScheduler.Priority priority, CandidatesCallback callback) {
        String keyword = query.searchKeyword();
        DoubanApi.suggest(keyword, MetadataCache.searchScheduleKey(query.key, keyword), priority, (items, ok) -> {
            if (!ok) {
                callback.onResult(Collections.emptyList(), true);
                return;
            }
            try {
                callback.onResult(parseCandidates(query, items), false);
            } catch (Exception e) {
                Log.w(TAG, "解析搜索候选失败: " + query.key, e);
                callback.onResult(Collections.emptyList(), true);
            }
        });
    }

    @Override
    public void detail(VodQuery query, String externalId, RequestScheduler.Priority priority, DetailCallback callback) {
        String type = "tv".equals(query.mediaType) ? "tv" : "movie";
        requestDetail(query, externalId, type, priority, true, callback);
    }

    /** 豆瓣 suggest 搜索接口不区分电影/剧集，详情按推导类型请求失败时回退另一种类型重试一次。 */
    private void requestDetail(VodQuery query, String externalId, String type, RequestScheduler.Priority priority, boolean allowAlternate, DetailCallback callback) {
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
        // 调度键带类型，回退重试不会与首次请求的 key 冲突
        RequestScheduler.get().enqueue(ID, "detail:" + type + ":" + externalId, priority, request, (body, failed) -> {
            JsonObject root = failed || body == null ? null : JsonSupport.parseObject(body);
            MediaMetadata baseMetadata = null;
            if (root != null && looksLikeDetail(root)) {
                try {
                    MediaMetadata.Builder builder = parseDetail(query, externalId, root, Collections.emptyList());
                    if (builder != null) baseMetadata = builder.build();
                } catch (Exception e) {
                    Log.w(TAG, "解析详情失败: " + type + "/" + externalId, e);
                }
            }
            if (baseMetadata == null) {
                if (allowAlternate) {
                    String alternate = "tv".equals(type) ? "movie" : "tv";
                    Log.w(TAG, "详情请求失败，改用 " + alternate + " 重试: " + externalId);
                    requestDetail(query, externalId, alternate, priority, false, callback);
                    return;
                }
                Log.w(TAG, "详情请求失败: " + type + "/" + externalId + " failed=" + failed);
                callback.onResult(null, true);
                return;
            }
            // 基础详情立即返回，短评、演职员原名与剧照作为增强信息异步回传，避免 0.5 请求/秒限流拖慢首屏
            callback.onResult(baseMetadata, false);
            attachEnhancements(type, externalId, root, baseMetadata, priority, callback);
        });
    }

    /** 详情响应至少包含标题/演员/海报/简介之一，避免错误路径返回的提示 JSON 被当作有效详情。 */
    private static boolean looksLikeDetail(JsonObject root) {
        if (root == null) return false;
        return !JsonSupport.str(root, "title").isEmpty() || !JsonSupport.str(root, "intro").isEmpty()
                || root.has("actors") || root.has("pic");
    }

    /** 依次拉取短评、演职员与剧照；任一增强请求失败或为空都安静忽略，只回传有新数据的增强结果。 */
    private void attachEnhancements(String type, String externalId, JsonObject root, MediaMetadata base, RequestScheduler.Priority priority, DetailCallback callback) {
        int episodesCount = JsonSupport.integer(root, "episodes_count");
        boolean needCelebrities = needsCelebrities(root);
        // 仅剧集且接口返回明确集数时才请求相册剧照，避免无意义请求挤占限流额度
        boolean needPhotos = "tv".equals(type) && episodesCount > 0;
        AtomicReference<List<MediaComment>> commentsRef = new AtomicReference<>(Collections.emptyList());
        AtomicReference<List<CastMember>> castRef = new AtomicReference<>(Collections.emptyList());
        AtomicReference<List<EpisodeInfo>> episodesRef = new AtomicReference<>(Collections.emptyList());
        AtomicInteger pending = new AtomicInteger(1 + (needCelebrities ? 1 : 0) + (needPhotos ? 1 : 0));
        Object emitLock = new Object();
        Runnable finishPart = () -> {
            if (pending.decrementAndGet() != 0) return;
            try {
                callback.onEnhancementFinished();
            } catch (Exception e) {
                Log.w(TAG, "增强完成回调异常: " + externalId, e);
            }
        };
        Runnable emit = () -> {
            synchronized (emitLock) {
                List<MediaComment> comments = commentsRef.get();
                List<CastMember> celebrities = castRef.get();
                List<EpisodeInfo> episodes = episodesRef.get();
                if (comments.isEmpty() && celebrities.isEmpty() && episodes.isEmpty()) return;
                try {
                    MediaMetadata.Builder builder = base.toBuilder();
                    if (!comments.isEmpty()) builder.comments(comments);
                    if (!celebrities.isEmpty()) builder.cast(mergeActors(base.getCast(), celebrities));
                    if (!episodes.isEmpty()) builder.episodes(episodes);
                    callback.onEnhanced(builder.build());
                } catch (Exception e) {
                    Log.w(TAG, "增强结果回调异常: " + externalId, e);
                }
            }
        };
        fetchComments(type, externalId, priority, comments -> {
            try {
                if (comments != null && !comments.isEmpty()) {
                    commentsRef.set(comments);
                    emit.run();
                }
            } finally {
                finishPart.run();
            }
        });
        if (needCelebrities) fetchCelebrities(type, externalId, priority, cast -> {
            try {
                if (cast != null && !cast.isEmpty()) {
                    castRef.set(cast);
                    emit.run();
                }
            } finally {
                finishPart.run();
            }
        });
        if (needPhotos) fetchPhotos(type, externalId, episodesCount, priority, episodes -> {
            try {
                if (episodes != null && !episodes.isEmpty()) {
                    episodesRef.set(episodes);
                    emit.run();
                }
            } finally {
                finishPart.run();
            }
        });
    }

    /** 基础详情演员只有姓名，演职员表用于补头像、角色与拉丁原名；无演员时跳过。 */
    private boolean needsCelebrities(JsonObject root) {
        if (root == null) return false;
        JsonArray actors = JsonSupport.arr(root, "actors");
        return actors != null && !actors.isEmpty();
    }

    /** 豆瓣条目相册按 position 顺序作为分集剧照；仅剧集请求，失败回落为空列表。 */
    private void fetchPhotos(String type, String externalId, int episodesCount, RequestScheduler.Priority priority, PhotoCallback callback) {
        HttpUrl base = HttpUrl.parse(DETAIL_BASE + type + "/" + externalId + "/photos");
        if (base == null) {
            callback.onResult(Collections.emptyList());
            return;
        }
        int count = episodesCount > 0 ? Math.min(episodesCount, 50) : 50;
        HttpUrl url = base.newBuilder()
                .addQueryParameter("start", "0")
                .addQueryParameter("count", String.valueOf(Math.max(1, count)))
                .build();
        Request request = new Request.Builder()
                .url(url)
                .header("User-Agent", MOBILE_UA)
                .header("Referer", "https://m.douban.com/" + type + "/subject/" + externalId + "/")
                .header("Accept", "application/json")
                .build();
        RequestScheduler.get().enqueue(ID, "photos:" + externalId, priority, request, (body, failed) -> {
            if (failed || body == null) {
                callback.onResult(Collections.emptyList());
                return;
            }
            try {
                callback.onResult(parsePhotos(body, episodesCount));
            } catch (Exception e) {
                Log.w(TAG, "解析剧照失败: " + externalId, e);
                callback.onResult(Collections.emptyList());
            }
        });
    }

    private static List<EpisodeInfo> parsePhotos(String body, int episodesCount) {
        JsonObject root = JsonSupport.parseObject(body);
        JsonArray array = JsonSupport.arr(root, "photos");
        if (array == null) return Collections.emptyList();
        List<StillPhoto> photos = new ArrayList<>();
        int order = 0;
        for (JsonElement element : array) {
            if (element == null || !element.isJsonObject()) continue;
            JsonObject item = element.getAsJsonObject();
            String still = photoUrl(item);
            if (still.isEmpty()) continue;
            int position = item.has("position") ? Math.max(0, JsonSupport.integer(item, "position")) : order;
            photos.add(new StillPhoto(position, order++, still));
        }
        photos.sort((first, second) -> {
            int compare = Integer.compare(first.position, second.position);
            return compare != 0 ? compare : Integer.compare(first.order, second.order);
        });
        int limit = episodesCount > 0 ? Math.min(photos.size(), episodesCount) : photos.size();
        List<EpisodeInfo> episodes = new ArrayList<>();
        for (int i = 0; i < limit; i++) episodes.add(new EpisodeInfo(i + 1, "", photos.get(i).url, ""));
        return episodes;
    }

    /** 豆瓣图片需要携带站内 Referer，复用 ImgUtil 的 @Referer= 头约定。 */
    private static String photoUrl(JsonObject item) {
        JsonObject image = JsonSupport.obj(item, "image");
        if (image == null) return "";
        String url = "";
        for (String key : new String[]{"normal", "large", "small"}) {
            JsonObject variant = JsonSupport.obj(image, key);
            if (variant == null) continue;
            url = JsonSupport.str(variant, "url");
            if (!url.isEmpty()) break;
        }
        return doubanImage(url);
    }

    /** 豆瓣图床校验站内 Referer，统一追加 ImgUtil 的 @Referer= 头约定，避免 418。 */
    private static String doubanImage(String url) {
        String value = url == null ? "" : url.trim();
        if (value.isEmpty() || value.contains("@Referer=")) return value;
        return value + "@Referer=https://m.douban.com/";
    }

    private void fetchCelebrities(String type, String externalId, RequestScheduler.Priority priority, CelebrityCallback callback) {
        HttpUrl base = HttpUrl.parse(DETAIL_BASE + type + "/" + externalId + "/celebrities");
        if (base == null) {
            callback.onResult(Collections.emptyList());
            return;
        }
        HttpUrl url = base.newBuilder().addQueryParameter("for_mobile", "1").build();
        Request request = new Request.Builder()
                .url(url)
                .header("User-Agent", MOBILE_UA)
                .header("Referer", "https://m.douban.com/" + type + "/subject/" + externalId + "/")
                .header("Accept", "application/json")
                .build();
        RequestScheduler.get().enqueue(ID, "celebrities:" + externalId, priority, request, (body, failed) -> {
            if (failed || body == null) {
                callback.onResult(Collections.emptyList());
                return;
            }
            try {
                callback.onResult(parseCelebrities(body));
            } catch (Exception e) {
                Log.w(TAG, "解析演职员失败: " + externalId, e);
                callback.onResult(Collections.emptyList());
            }
        });
    }

    private List<CastMember> parseCelebrities(String body) {
        JsonObject root = JsonSupport.parseObject(body);
        return parseActors(JsonSupport.arr(root, "actors"), true);
    }

    private List<CastMember> parseActors(JsonArray actors, boolean withLatinName) {
        if (actors == null) return Collections.emptyList();
        List<CastMember> cast = new ArrayList<>();
        for (JsonElement element : actors) {
            if (cast.size() >= CAST_LIMIT) break;
            if (element == null || !element.isJsonObject()) continue;
            JsonObject actor = element.getAsJsonObject();
            String name = JsonSupport.str(actor, "name");
            if (name.isEmpty()) continue;
            String original = withLatinName ? originalName(name, JsonSupport.str(actor, "latin_name")) : "";
            String role = cleanRole(JsonSupport.str(actor, "character"));
            String avatar = null;
            JsonObject avatarObject = JsonSupport.obj(actor, "avatar");
            if (avatarObject != null) {
                avatar = doubanImage(JsonSupport.firstNonEmpty(JsonSupport.str(avatarObject, "large"), JsonSupport.str(avatarObject, "normal")));
                if (avatar.isEmpty()) avatar = null;
            }
            cast.add(new CastMember(name, original, role, avatar));
        }
        return cast;
    }

    /** 以基础详情演员为骨架合并演职员表补充数据，避免 celebrities 条目较少时丢失演员。 */
    private static List<CastMember> mergeActors(List<CastMember> base, List<CastMember> extra) {
        if (base.isEmpty()) return extra;
        if (extra.isEmpty()) return base;
        Map<String, CastMember> extraByName = new HashMap<>();
        for (CastMember member : extra) {
            String key = actorKey(member.getName());
            if (!key.isEmpty()) extraByName.putIfAbsent(key, member);
        }
        List<CastMember> merged = new ArrayList<>();
        Set<String> used = new HashSet<>();
        for (CastMember member : base) {
            String key = actorKey(member.getName());
            CastMember richer = key.isEmpty() ? null : extraByName.get(key);
            if (richer == null) {
                merged.add(member);
                continue;
            }
            used.add(key);
            String role = !richer.getRole().isEmpty() ? richer.getRole() : member.getRole();
            String avatar = richer.getAvatarUrl() != null ? richer.getAvatarUrl() : member.getAvatarUrl();
            merged.add(new CastMember(member.getName(), richer.getOriginalName(), role, avatar));
        }
        for (CastMember member : extra) {
            if (merged.size() >= CAST_LIMIT) break;
            String key = actorKey(member.getName());
            if (key.isEmpty() || !used.add(key)) continue;
            merged.add(member);
        }
        return merged;
    }

    private static String actorKey(String name) {
        return name == null ? "" : name.trim().toLowerCase(Locale.ROOT);
    }

    /** 中文名配拉丁原名；原生英文名或缺少原名时不重复显示。 */
    private static String originalName(String name, String latinName) {
        String latin = latinName == null ? "" : latinName.trim();
        if (latin.isEmpty() || !TitleMatcher.containsCjk(name) || !MetadataUtil.containsLatin(latin)) return "";
        return latin.equalsIgnoreCase(name.trim()) ? "" : latin;
    }

    private static String cleanRole(String value) {
        String role = value == null ? "" : value.trim();
        if (role.startsWith("饰")) role = role.substring(1).trim();
        if (role.equalsIgnoreCase("演员") || role.equalsIgnoreCase("actor")) return "";
        return role;
    }

    private interface CelebrityCallback {
        void onResult(List<CastMember> cast);
    }

    private interface PhotoCallback {
        void onResult(List<EpisodeInfo> episodes);
    }

    private record StillPhoto(int position, int order, String url) {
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
            } catch (Exception e) {
                Log.w(TAG, "解析短评失败: " + externalId, e);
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

    private List<MetadataCandidate> parseCandidates(VodQuery query, List<DoubanApi.SuggestItem> items) {
        if (items == null || items.isEmpty()) return Collections.emptyList();
        List<MetadataCandidate> candidates = new ArrayList<>();
        for (DoubanApi.SuggestItem item : items) {
            String id = item.id;
            String title = item.title;
            String type = item.type.toLowerCase(Locale.ROOT);
            if (id.isEmpty() || title.isEmpty()) continue;
            if (!type.equals("movie") && !type.equals("tv")) continue;
            int year = TitleMatcher.parseYear(item.year);
            MetadataCandidate candidate = new MetadataCandidate();
            candidate.provider = ID;
            candidate.externalId = id;
            // 详情接口按查询类型请求，候选类型保持与详情路径一致，只在评分时参考接口返回的类型。
            candidate.mediaType = query.mediaType;
            candidate.title = title;
            candidate.originalTitle = item.subTitle;
            candidate.year = year;
            candidate.area = "";
            // 把已解析的 sub_title 当英文原名一并参与评分，英文片名也能命中
            candidate.titleSimilarity = TitleMatcher.titleSimilarity(query, title, candidate.originalTitle);
            candidate.score = TitleMatcher.score(query, title, candidate.originalTitle, year, type, "");
            candidate.season = query.season;
            candidates.add(candidate);
        }
        return candidates;
    }

    private MediaMetadata.Builder parseDetail(VodQuery query, String externalId, JsonObject root, List<CastMember> celebrityCast) {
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
        if (poster != null) poster = poster.isEmpty() ? null : doubanImage(poster);

        List<String> genres = new ArrayList<>();
        JsonArray genreArray = JsonSupport.arr(root, "genres");
        if (genreArray != null) {
            for (JsonElement element : genreArray) {
                if (element != null && element.isJsonPrimitive()) MetadataUtil.addUnique(genres, element.getAsString());
            }
        }

        List<String> countries = new ArrayList<>();
        JsonArray countryArray = JsonSupport.arr(root, "countries");
        if (countryArray != null) {
            for (JsonElement element : countryArray) {
                if (element != null && element.isJsonPrimitive()) MetadataUtil.addUnique(countries, element.getAsString());
            }
        }

        List<String> directors = new ArrayList<>();
        JsonArray directorArray = JsonSupport.arr(root, "directors");
        if (directorArray != null) {
            for (JsonElement element : directorArray) {
                if (element == null || !element.isJsonObject()) continue;
                MetadataUtil.addUnique(directors, JsonSupport.str(element.getAsJsonObject(), "name"));
            }
        }

        List<CastMember> cast = mergeActors(parseActors(JsonSupport.arr(root, "actors"), false), celebrityCast == null ? Collections.emptyList() : celebrityCast);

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
                runtime = MetadataUtil.parseMinutes(element.getAsString());
                if (runtime > 0) break;
            }
        }

        JsonObject ratingObject = JsonSupport.obj(root, "rating");
        double average = JsonSupport.dbl(ratingObject, "value");
        int count = JsonSupport.integer(ratingObject, "count");
        Double rating = count > 0 && average > 0 ? average : null;
        String imdbId = MetadataUtil.extractImdbId(JsonSupport.str(root, "imdb_id"), JsonSupport.str(root, "imdb"), JsonSupport.str(root, "imdbId"), JsonSupport.str(root, "info"));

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
                .imdbId(imdbId)
                .attribution(ATTRIBUTION)
                .fetchedAt(System.currentTimeMillis());
    }

    /** 短评抓取回调，失败时返回空列表。 */
    private interface CommentCallback {
        void onResult(List<MediaComment> comments);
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
