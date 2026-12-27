package com.fongmi.android.tv.metadata;

import android.util.Log;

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

import okhttp3.MediaType;
import okhttp3.Request;
import okhttp3.RequestBody;

/** AniList GraphQL Provider，免 Key，仅覆盖动画。 */
final class AniListProvider implements MetadataProvider {

    static final String ID = "anilist";
    private static final String TAG = "AniListProvider";
    private static final String ENDPOINT = "https://graphql.anilist.co";
    private static final String ATTRIBUTION = "AniList (anilist.co)";
    private static final int REVIEW_LIMIT = 5;

    private static final String SEARCH_QUERY = """
            query ($search: String) {
              Page(page: 1, perPage: 10) {
                media(search: $search, type: ANIME) {
                  id
                  title { romaji english native }
                  synonyms
                  format
                  seasonYear
                  startDate { year }
                  countryOfOrigin
                }
              }
            }
            """;

    private static final String DETAIL_QUERY = """
            query ($id: Int) {
              Media(id: $id, type: ANIME) {
                id
                title { romaji english native }
                synonyms
                description(asHtml: false)
                format
                seasonYear
                startDate { year }
                duration
                countryOfOrigin
                genres
                averageScore
                popularity
                coverImage { large }
                bannerImage
                studios { nodes { name } }
                staff(perPage: 25, sort: RELEVANCE) {
                  edges { role node { name { full } } }
                }
                characters(perPage: 12, sort: ROLE) {
                  edges {
                    role
                    node { name { full } }
                    voiceActors(language: JAPANESE) { name { full } }
                  }
                }
                reviews(perPage: 5, sort: RATING_DESC) {
                  nodes {
                    id
                    summary
                    body(asHtml: false)
                    score
                    rating
                    createdAt
                    user { name }
                  }
                }
              }
            }
            """;

    @Override
    public String id() {
        return ID;
    }

    @Override
    public String sourceName() {
        return "AniList";
    }

    @Override
    public String attribution() {
        return ATTRIBUTION;
    }

    @Override
    public boolean isAvailable() {
        return MediaMetadataSetting.isAniListEnabled();
    }

    @Override
    public Set<MetadataCapability> capabilities() {
        // 详情附带 reviews，无分集剧照
        return EnumSet.of(MetadataCapability.REVIEWS);
    }

    @Override
    public void searchCandidates(VodQuery query, RequestScheduler.Priority priority, CandidatesCallback callback) {
        String keyword = query.searchKeyword();
        JsonObject variables = new JsonObject();
        variables.addProperty("search", keyword);
        Request request = graphRequest(SEARCH_QUERY, variables);
        if (request == null) {
            callback.onResult(Collections.emptyList(), true);
            return;
        }
        RequestScheduler.get().enqueue(ID, "search:" + query.key + ":" + TitleMatcher.normalize(keyword), priority, request, (body, failed) -> {
            if (failed || body == null) {
                callback.onResult(Collections.emptyList(), true);
                return;
            }
            try {
                callback.onResult(parseCandidates(query, body), false);
            } catch (Exception e) {
                Log.w(TAG, "解析搜索候选失败: " + query.key, e);
                callback.onResult(Collections.emptyList(), true);
            }
        });
    }

    @Override
    public void detail(VodQuery query, String externalId, RequestScheduler.Priority priority, DetailCallback callback) {
        JsonObject variables = new JsonObject();
        try {
            variables.addProperty("id", Integer.parseInt(externalId));
        } catch (Exception e) {
            Log.w(TAG, "非法条目编号: " + externalId, e);
            callback.onResult(null, true);
            return;
        }
        Request request = graphRequest(DETAIL_QUERY, variables);
        if (request == null) {
            callback.onResult(null, true);
            return;
        }
        RequestScheduler.get().enqueue(ID, "detail:" + externalId, priority, request, (body, failed) -> {
            if (failed || body == null) {
                callback.onResult(null, true);
                return;
            }
            try {
                MediaMetadata metadata = parseDetail(query, externalId, body);
                callback.onResult(metadata, metadata == null);
            } catch (Exception e) {
                Log.w(TAG, "解析详情失败: " + externalId, e);
                callback.onResult(null, true);
            }
        });
    }

    private Request graphRequest(String gql, JsonObject variables) {
        JsonObject payload = new JsonObject();
        payload.addProperty("query", gql);
        payload.add("variables", variables);
        RequestBody body = RequestBody.create(payload.toString(), MediaType.get("application/json; charset=utf-8"));
        return new Request.Builder()
                .url(ENDPOINT)
                .header("Accept", "application/json")
                .post(body)
                .build();
    }

    private List<MetadataCandidate> parseCandidates(VodQuery query, String body) {
        JsonObject root = JsonSupport.parseObject(body);
        JsonObject data = JsonSupport.obj(root, "data");
        JsonObject page = JsonSupport.obj(data, "Page");
        JsonArray media = JsonSupport.arr(page, "media");
        if (media == null) return Collections.emptyList();
        List<MetadataCandidate> candidates = new ArrayList<>();
        for (JsonElement element : media) {
            if (element == null || !element.isJsonObject()) continue;
            JsonObject item = element.getAsJsonObject();
            String id = JsonSupport.str(item, "id");
            if (id.isEmpty()) continue;
            List<String> titles = titles(item);
            if (titles.isEmpty()) continue;
            String title = titles.get(0);
            String original = titles.size() > 1 ? titles.get(1) : title;
            int year = year(item);
            String mediaType = mediaType(item);
            String area = TitleMatcher.countryName(JsonSupport.str(item, "countryOfOrigin"));
            MetadataCandidate candidate = new MetadataCandidate();
            candidate.provider = ID;
            candidate.externalId = id;
            candidate.mediaType = mediaType;
            candidate.title = title;
            candidate.originalTitle = original;
            candidate.year = year;
            candidate.area = area;
            candidate.titleSimilarity = bestTitleSimilarity(query, titles);
            candidate.score = bestScore(query, titles, year, mediaType, area);
            candidate.season = query.season;
            candidates.add(candidate);
        }
        return candidates;
    }

    private MediaMetadata parseDetail(VodQuery query, String externalId, String body) {
        JsonObject root = JsonSupport.parseObject(body);
        JsonObject data = JsonSupport.obj(root, "data");
        JsonObject media = JsonSupport.obj(data, "Media");
        if (media == null) return null;

        List<String> titles = titles(media);
        String title = titles.isEmpty() ? query.title : titles.get(0);
        String original = titles.size() > 1 ? titles.get(1) : title;
        int year = year(media);
        String area = TitleMatcher.countryName(JsonSupport.str(media, "countryOfOrigin"));

        JsonObject cover = JsonSupport.obj(media, "coverImage");
        String poster = JsonSupport.str(cover, "large");
        String backdrop = JsonSupport.str(media, "bannerImage");

        List<String> genres = new ArrayList<>();
        JsonArray genreArray = JsonSupport.arr(media, "genres");
        if (genreArray != null) {
            for (JsonElement element : genreArray) {
                if (element != null && element.isJsonPrimitive()) addUnique(genres, element.getAsString());
                if (genres.size() >= 12) break;
            }
        }

        List<String> companies = new ArrayList<>();
        JsonObject studios = JsonSupport.obj(media, "studios");
        JsonArray studioNodes = JsonSupport.arr(studios, "nodes");
        if (studioNodes != null) {
            for (JsonElement element : studioNodes) {
                if (element != null && element.isJsonObject()) addUnique(companies, JsonSupport.str(element.getAsJsonObject(), "name"));
            }
        }

        Set<String> directors = new LinkedHashSet<>();
        Set<String> writers = new LinkedHashSet<>();
        JsonObject staff = JsonSupport.obj(media, "staff");
        JsonArray staffEdges = JsonSupport.arr(staff, "edges");
        if (staffEdges != null) {
            for (JsonElement element : staffEdges) {
                if (element == null || !element.isJsonObject()) continue;
                JsonObject edge = element.getAsJsonObject();
                String role = JsonSupport.str(edge, "role").toLowerCase(Locale.ROOT);
                JsonObject node = JsonSupport.obj(edge, "node");
                JsonObject name = JsonSupport.obj(node, "name");
                String person = JsonSupport.str(name, "full");
                if (person.isEmpty() || role.contains("assistant") || role.contains("助")) continue;
                if (role.contains("director") || role.contains("監督") || role.contains("监督")) addUnique(directors, person);
                if (role.contains("original creator") || role.contains("series composition") || role.contains("script") || role.contains("story")) addUnique(writers, person);
            }
        }

        List<CastMember> cast = new ArrayList<>();
        JsonObject characters = JsonSupport.obj(media, "characters");
        JsonArray characterEdges = JsonSupport.arr(characters, "edges");
        if (characterEdges != null) {
            for (JsonElement element : characterEdges) {
                if (cast.size() >= 12) break;
                if (element == null || !element.isJsonObject()) continue;
                JsonObject edge = element.getAsJsonObject();
                JsonObject node = JsonSupport.obj(edge, "node");
                JsonObject nodeName = JsonSupport.obj(node, "name");
                String character = JsonSupport.str(nodeName, "full");
                JsonArray voiceActors = JsonSupport.arr(edge, "voiceActors");
                if (voiceActors == null || voiceActors.isEmpty()) continue;
                JsonElement first = voiceActors.get(0);
                if (first == null || !first.isJsonObject()) continue;
                JsonObject actorName = JsonSupport.obj(first.getAsJsonObject(), "name");
                String actor = JsonSupport.str(actorName, "full");
                if (actor.isEmpty()) continue;
                cast.add(new CastMember(actor, character, null));
            }
        }

        int averageScore = JsonSupport.integer(media, "averageScore");
        Double rating = averageScore > 0 ? averageScore / 10.0 : null;
        int popularity = JsonSupport.integer(media, "popularity");
        List<MediaComment> comments = parseReviews(media);

        return MediaMetadata.builder()
                .title(title)
                .originalTitle(original)
                .overview(JsonSupport.stripHtml(JsonSupport.str(media, "description")))
                .posterUrl(poster)
                .backdropUrl(backdrop)
                .year(year > 0 ? String.valueOf(year) : "")
                .area(area)
                .genres(genres)
                .directors(new ArrayList<>(directors))
                .writers(new ArrayList<>(writers))
                .productionCompanies(companies)
                .cast(cast)
                .comments(comments)
                .rating(rating)
                .ratingCount(popularity)
                .ratingSource("AniList")
                .contentRating("")
                .runtimeMinutes(Math.max(0, JsonSupport.integer(media, "duration")))
                .season(query.season)
                .provider(ID)
                .externalId(externalId)
                .attribution(ATTRIBUTION)
                .fetchedAt(System.currentTimeMillis())
                .build();
    }

    /** 解析媒体评价，正文为空时退回短标题；score 为百分制，折算为 1~5 星。 */
    private List<MediaComment> parseReviews(JsonObject media) {
        JsonObject reviews = JsonSupport.obj(media, "reviews");
        JsonArray nodes = JsonSupport.arr(reviews, "nodes");
        if (nodes == null) return List.of();
        List<MediaComment> comments = new ArrayList<>();
        for (JsonElement element : nodes) {
            if (comments.size() >= REVIEW_LIMIT) break;
            if (element == null || !element.isJsonObject()) continue;
            JsonObject item = element.getAsJsonObject();
            String body = JsonSupport.clip(JsonSupport.stripHtml(JsonSupport.str(item, "body")), 500);
            String content = body.isEmpty() ? JsonSupport.str(item, "summary") : body;
            if (content.isEmpty()) continue;
            JsonObject user = JsonSupport.obj(item, "user");
            String author = JsonSupport.str(user, "name");
            double score = JsonSupport.dbl(item, "score");
            Double rating = score > 0 ? Math.min(5.0, Math.max(1.0, score / 20.0)) : null;
            String time = JsonSupport.formatEpochDate(JsonSupport.longValue(item, "createdAt"));
            comments.add(new MediaComment(author, content, rating, time, JsonSupport.integer(item, "rating")));
        }
        return comments;
    }

    private static List<String> titles(JsonObject media) {
        List<String> titles = new ArrayList<>();
        JsonObject titleObject = JsonSupport.obj(media, "title");
        if (titleObject != null) {
            addUnique(titles, JsonSupport.str(titleObject, "english"));
            addUnique(titles, JsonSupport.str(titleObject, "romaji"));
            addUnique(titles, JsonSupport.str(titleObject, "native"));
        }
        JsonArray synonyms = JsonSupport.arr(media, "synonyms");
        if (synonyms != null) {
            for (JsonElement element : synonyms) {
                if (element == null || element.isJsonNull()) continue;
                if (element.isJsonPrimitive()) addUnique(titles, element.getAsString());
            }
        }
        return titles;
    }

    private static int year(JsonObject media) {
        JsonObject startDate = JsonSupport.obj(media, "startDate");
        int year = JsonSupport.integer(startDate, "year");
        return year > 0 ? year : JsonSupport.integer(media, "seasonYear");
    }

    private static String mediaType(JsonObject media) {
        String format = JsonSupport.str(media, "format").toUpperCase(Locale.ROOT);
        return format.equals("MOVIE") ? "movie" : "tv";
    }

    private static double bestTitleSimilarity(VodQuery query, List<String> titles) {
        double best = 0;
        for (String title : titles) best = Math.max(best, TitleMatcher.titleSimilarity(query, title, ""));
        return best;
    }

    private static double bestScore(VodQuery query, List<String> titles, int year, String mediaType, String area) {
        double best = 0;
        String primary = titles.isEmpty() ? "" : titles.get(0);
        for (String title : titles) {
            double score = TitleMatcher.score(query, title, primary, year, mediaType, area);
            if (score > best) best = score;
        }
        return best;
    }

    private static void addUnique(java.util.Collection<String> collection, String value) {
        if (value == null) return;
        String text = value.trim();
        if (!text.isEmpty()) collection.add(text);
    }
}
