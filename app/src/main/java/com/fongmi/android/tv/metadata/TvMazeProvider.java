package com.fongmi.android.tv.metadata;

import androidx.annotation.Nullable;

import com.fongmi.android.tv.setting.MediaMetadataSetting;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;

import okhttp3.HttpUrl;
import okhttp3.Request;

/** TVmaze Provider，免 Key，覆盖电视剧与综艺。 */
final class TvMazeProvider implements MetadataProvider {

    static final String ID = "tvmaze";
    private static final String BASE = "https://api.tvmaze.com";
    private static final String ATTRIBUTION = "TV show data provided by TVmaze.com (CC BY-SA)";
    /** 国内直连 static.tvmaze.com 极慢，剧照统一经 wsrv.nl 图片代理切到 320 宽。 */
    private static final String IMAGE_PROXY = "https://wsrv.nl/?url=";
    private static final String IMAGE_HOST = "static.tvmaze.com/";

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
    public Set<MetadataCapability> capabilities() {
        // 季级分集带剧照，详情带 externals.imdb，无短评
        return EnumSet.of(MetadataCapability.EPISODES, MetadataCapability.EPISODE_STILLS, MetadataCapability.IMDB_ID);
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
        // TVmaze 不认中文关键词，先经译名解析拿英文原名再搜，失败时回落原关键词
        TitleDictionary.resolve(keyword, priority, english -> {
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
        HttpUrl url = base.newBuilder()
                .addQueryParameter("embed[]", "cast")
                .addQueryParameter("embed[]", "seasons")
                .addQueryParameter("embed[]", "episodes")
                .build();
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
                if (!"tv".equals(query.mediaType)) {
                    callback.onResult(builder.build(), false);
                    return;
                }
                int seasonNumber = query.season > 0 ? query.season : singleSeasonNumber(body);
                if (seasonNumber <= 0) {
                    callback.onResult(builder.build(), false);
                    return;
                }
                SeasonData embedded = embeddedSeason(body, seasonNumber);
                if (embedded != null) {
                    callback.onResult(applySeason(builder, embedded).build(), false);
                    return;
                }
                // 响应未嵌入季信息时退回单独请求季与分集接口
                VodQuery target = query.withSeason(seasonNumber);
                fetchSeason(target, externalId, priority, season -> {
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
                JsonObject season = findSeason(body, query.season);
                if (season == null) {
                    callback.onResult(null);
                    return;
                }
                String seasonId = JsonSupport.str(season, "id");
                if (seasonId.isEmpty()) {
                    callback.onResult(new SeasonData(season, List.of()));
                    return;
                }
                fetchSeasonEpisodes(seasonId, season, priority, callback);
            } catch (Throwable ignored) {
                callback.onResult(null);
            }
        });
    }

    private void fetchSeasonEpisodes(String seasonId, JsonObject season, RequestScheduler.Priority priority, SeasonCallback callback) {
        HttpUrl base = HttpUrl.parse(BASE + "/seasons/" + seasonId + "/episodes");
        if (base == null) {
            callback.onResult(new SeasonData(season, List.of()));
            return;
        }
        Request request = new Request.Builder().url(base).header("Accept", "application/json").build();
        RequestScheduler.get().enqueue(ID, "episodes:" + seasonId, priority, request, (body, failed) -> {
            if (failed || body == null) {
                callback.onResult(new SeasonData(season, List.of()));
                return;
            }
            try {
                callback.onResult(new SeasonData(season, parseEpisodes(body)));
            } catch (Throwable ignored) {
                callback.onResult(new SeasonData(season, List.of()));
            }
        });
    }

    /** 韩文/日文假名/西里尔等非拉丁文字，TVmaze 按原名命中后无法用标题相似度评分。 */
    private static boolean hasHangulKana(String text) {
        if (text == null) return false;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c >= 0xAC00 && c <= 0xD7A3) return true;
            if (c >= 0x3040 && c <= 0x30FF) return true;
            if (c >= 0x0400 && c <= 0x04FF) return true;
        }
        return false;
    }

    /** 未明确季号时，响应里只有一个正季号才自动采用（多数韩剧/迷你剧为单季）。 */
    private int singleSeasonNumber(String body) {
        JsonObject root = JsonSupport.parseObject(body);
        JsonObject embedded = JsonSupport.obj(root, "_embedded");
        if (embedded == null) return 0;
        JsonArray seasons = JsonSupport.arr(embedded, "seasons");
        if (seasons == null) return 0;
        int found = 0;
        int count = 0;
        for (JsonElement element : seasons) {
            if (element == null || !element.isJsonObject()) continue;
            int number = JsonSupport.integer(element.getAsJsonObject(), "number");
            if (number <= 0) continue;
            count++;
            found = number;
        }
        return count == 1 ? found : 0;
    }

    @Nullable
    private SeasonData embeddedSeason(String body, int number) {
        JsonObject root = JsonSupport.parseObject(body);
        JsonObject embedded = JsonSupport.obj(root, "_embedded");
        if (embedded == null) return null;
        JsonObject season = null;
        JsonArray seasons = JsonSupport.arr(embedded, "seasons");
        if (seasons != null) {
            for (JsonElement element : seasons) {
                if (element == null || !element.isJsonObject()) continue;
                JsonObject item = element.getAsJsonObject();
                if (JsonSupport.integer(item, "number") == number) {
                    season = item;
                    break;
                }
            }
        }
        if (season == null) return null;
        List<EpisodeInfo> episodes = parseEpisodes(JsonSupport.arr(embedded, "episodes"), number);
        // 嵌入数据缺少该季分集时返回 null，让 detail 回退到单独的分集接口
        if (episodes.isEmpty()) return null;
        return new SeasonData(season, episodes);
    }

    private List<EpisodeInfo> parseEpisodes(String body) {
        return parseEpisodes(JsonSupport.parseArray(body), 0);
    }

    private List<EpisodeInfo> parseEpisodes(@Nullable JsonArray array, int seasonFilter) {
        if (array == null) return List.of();
        List<EpisodeInfo> episodes = new ArrayList<>();
        for (JsonElement element : array) {
            if (element == null || !element.isJsonObject()) continue;
            JsonObject item = element.getAsJsonObject();
            if (seasonFilter > 0 && JsonSupport.integer(item, "season") != seasonFilter) continue;
            int number = JsonSupport.integer(item, "number");
            if (number <= 0) continue;
            JsonObject image = JsonSupport.obj(item, "image");
            String still = imageUrl(JsonSupport.firstNonEmpty(JsonSupport.str(image, "medium"), JsonSupport.str(image, "original")), 320);
            episodes.add(new EpisodeInfo(number, JsonSupport.str(item, "name"), still, JsonSupport.str(item, "airdate")));
        }
        return episodes;
    }

    @Nullable
    private static String imageUrl(String url, int width) {
        if (url == null || url.isEmpty()) return null;
        int index = url.indexOf(IMAGE_HOST);
        String source = index >= 0 ? url.substring(index) : url.replaceFirst("^https?://", "");
        return IMAGE_PROXY + source + "&w=" + width + "&output=jpg";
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

    private MediaMetadata.Builder applySeason(MediaMetadata.Builder builder, SeasonData data) {
        if (data == null || data.season == null) return builder;
        JsonObject season = data.season;
        String overview = JsonSupport.stripHtml(JsonSupport.str(season, "summary"));
        if (!overview.isEmpty()) builder.overview(overview);
        JsonObject image = JsonSupport.obj(season, "image");
        String poster = imageUrl(JsonSupport.firstNonEmpty(JsonSupport.str(image, "original"), JsonSupport.str(image, "medium")), 500);
        if (poster != null) builder.posterUrl(poster);
        int year = TitleMatcher.parseYear(JsonSupport.str(season, "premiereDate"));
        if (year > 0) builder.year(String.valueOf(year));
        if (!data.episodes.isEmpty()) builder.episodes(data.episodes);
        return builder;
    }

    /** 季信息与分集资料，未命中季时传 null。 */
    private static final class SeasonData {

        final JsonObject season;
        final List<EpisodeInfo> episodes;

        SeasonData(JsonObject season, List<EpisodeInfo> episodes) {
            this.season = season;
            this.episodes = episodes;
        }
    }

    private interface SeasonCallback {
        void onResult(@Nullable SeasonData data);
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
            double score = TitleMatcher.score(query, title, "", year, "tv", area);
            // TVmaze 已按别名或韩/日文原名命中时，首位候选在年份一致或非拉丁别名时兜底提分
            String alias = query.alias;
            boolean aliasSearch = !alias.isEmpty();
            boolean nonLatinAlias = aliasSearch ? hasHangulKana(alias) : hasHangulKana(query.searchTitle);
            if (candidates.isEmpty() && (aliasSearch || nonLatinAlias)) {
                boolean yearMatch = query.year > 0 && year > 0 && Math.abs(year - query.year) <= 1;
                if (yearMatch || nonLatinAlias) score = Math.max(score, 90.0);
            }
            candidate.score = score;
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
        String poster = imageUrl(JsonSupport.firstNonEmpty(JsonSupport.str(image, "original"), JsonSupport.str(image, "medium")), 500);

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
                String avatar = imageUrl(JsonSupport.firstNonEmpty(JsonSupport.str(personImage, "medium"), JsonSupport.str(personImage, "original")), 160);
                cast.add(new CastMember(name, role, avatar));
            }
        }

        JsonObject ratingObject = JsonSupport.obj(root, "rating");
        double average = JsonSupport.dbl(ratingObject, "average");
        Double rating = average > 0 ? average : null;
        JsonObject externals = JsonSupport.obj(root, "externals");
        String imdbId = ImdbDictionary.normalizeId(JsonSupport.str(externals, "imdb"));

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
                .imdbId(imdbId)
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
