package com.fongmi.android.tv.metadata;

import com.fongmi.android.tv.log.AppLog;
import com.fongmi.android.tv.setting.MediaMetadataSetting;
import com.google.gson.JsonObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import okhttp3.Request;

/** OMDb Provider，需用户填写 API Key，补充 IMDb 评分与英文资料。 */
final class OmdbProvider implements MetadataProvider {

    static final String ID = "omdb";
    private static final String TAG = "OmdbProvider";
    private static final String ATTRIBUTION = "OMDb API (https://www.omdbapi.com/)";
    private static final int CAST_LIMIT = 20;
    @Override
    public String id() {
        return ID;
    }

    @Override
    public String sourceName() {
        return "OMDb";
    }

    @Override
    public String attribution() {
        return ATTRIBUTION;
    }

    @Override
    public boolean isAvailable() {
        return MediaMetadataSetting.isOmdbEnabled() && !MediaMetadataSetting.getOmdbKey().isEmpty();
    }

    @Override
    public Set<MetadataCapability> capabilities() {
        // 只有详情字段与 imdbID，没有短评与分集剧照
        return EnumSet.of(MetadataCapability.IMDB_ID);
    }

    @Override
    public boolean requiresKey() {
        return true;
    }

    @Override
    public boolean hasKey() {
        return !MediaMetadataSetting.getOmdbKey().isEmpty();
    }

    @Override
    public void searchCandidates(VodQuery query, RequestScheduler.Priority priority, CandidatesCallback callback) {
        if (!isAvailable()) {
            callback.onResult(Collections.emptyList(), true);
            return;
        }
        if (!query.imdbId.isEmpty()) {
            callback.onResult(List.of(candidateFor(query, query.imdbId)), false);
            return;
        }
        ImdbDictionary.resolve(query.title, query.alias, query.year, query.mediaType, query.imdbId, priority, (imdbId, failed) -> {
            if (imdbId == null || imdbId.isEmpty()) {
                callback.onResult(Collections.emptyList(), failed);
                return;
            }
            callback.onResult(List.of(candidateFor(query, imdbId)), false);
        });
    }

    private MetadataCandidate candidateFor(VodQuery query, String imdbId) {
        MetadataCandidate candidate = new MetadataCandidate();
        candidate.provider = ID;
        candidate.externalId = imdbId;
        candidate.imdbId = imdbId;
        candidate.mediaType = query.mediaType;
        candidate.title = query.searchTitle.isEmpty() ? query.title : query.searchTitle;
        candidate.originalTitle = query.alias;
        candidate.year = query.year;
        candidate.area = "";
        candidate.titleSimilarity = TitleMatcher.titleSimilarity(query, candidate.title, candidate.originalTitle);
        candidate.score = 100;
        candidate.season = query.season;
        candidate.titleSeason = MetadataCandidate.titleSeasonOf(candidate.title, candidate.originalTitle);
        return candidate;
    }

    @Override
    public void detail(VodQuery query, String externalId, RequestScheduler.Priority priority, DetailCallback callback) {
        String apiKey = MediaMetadataSetting.getOmdbKey();
        Request request = apiKey.isEmpty() ? null : OmdbApi.detailRequest(apiKey, externalId);
        if (request == null || !OmdbApi.acquireRequest(apiKey)) {
            callback.onResult(null, true);
            return;
        }
        RequestScheduler.get().enqueue(ID, "detail:" + externalId, priority, request, (body, failed) -> {
            if (failed || body == null) {
                callback.onResult(null, true);
                return;
            }
            try {
                JsonObject root = JsonSupport.parseObject(body);
                if (root == null) {
                    callback.onResult(null, true);
                    return;
                }
                if (!OmdbApi.isResponseOk(root)) {
                    OmdbApi.noteApiError(apiKey, root);
                    callback.onResult(null, true);
                    return;
                }
                MediaMetadata.Builder builder = parseDetail(query, externalId, root);
                if (builder == null) callback.onResult(null, true);
                else callback.onResult(builder.build(), false);
            } catch (Exception e) {
                AppLog.w(TAG, "解析详情失败: " + externalId, e);
                callback.onResult(null, true);
            }
        });
    }

    private MediaMetadata.Builder parseDetail(VodQuery query, String externalId, JsonObject root) {
        if (root == null || !OmdbApi.isResponseOk(root)) return null;
        String title = OmdbApi.field(root, "Title");
        if (title.isEmpty()) title = query.title;
        if (title.isEmpty()) return null;

        int year = TitleMatcher.parseYear(OmdbApi.field(root, "Year"));
        if (year <= 0) year = query.year;

        String poster = OmdbApi.field(root, "Poster");
        if (!poster.startsWith("http://") && !poster.startsWith("https://")) poster = null;

        List<String> countries = splitValues(OmdbApi.field(root, "Country"));
        for (int i = 0; i < countries.size(); i++) countries.set(i, TitleMatcher.countryName(countries.get(i)));

        List<CastMember> cast = new ArrayList<>();
        for (String name : splitValues(OmdbApi.field(root, "Actors"))) {
            if (cast.size() >= CAST_LIMIT) break;
            cast.add(new CastMember(name, "", null));
        }

        Double rating = parseRating(OmdbApi.field(root, "imdbRating"));
        int ratingCount = parseVotes(OmdbApi.field(root, "imdbVotes"));
        String imdbId = MetadataUtil.normalizeImdbId(OmdbApi.field(root, "imdbID"));
        if (imdbId.isEmpty()) imdbId = MetadataUtil.normalizeImdbId(externalId);

        return MediaMetadata.builder()
                .title(title)
                .originalTitle("")
                .overview(OmdbApi.field(root, "Plot"))
                .posterUrl(poster)
                .backdropUrl(null)
                .year(year > 0 ? String.valueOf(year) : "")
                .area(MetadataUtil.join(countries, " / "))
                .genres(splitValues(OmdbApi.field(root, "Genre")))
                .directors(splitValues(OmdbApi.field(root, "Director")))
                .writers(splitValues(OmdbApi.field(root, "Writer")))
                .productionCompanies(splitValues(OmdbApi.field(root, "Production")))
                .cast(cast)
                .comments(Collections.emptyList())
                .rating(rating)
                .ratingCount(ratingCount)
                .ratingSource(rating == null ? "" : "IMDb")
                .contentRating(OmdbApi.field(root, "Rated"))
                .runtimeMinutes(MetadataUtil.parseLeadingInt(OmdbApi.field(root, "Runtime")))
                .season(query.season)
                .provider(ID)
                .externalId(externalId)
                .imdbId(imdbId)
                .attribution(ATTRIBUTION)
                .fetchedAt(System.currentTimeMillis());
    }

    private static List<String> splitValues(String value) {
        List<String> values = new ArrayList<>();
        if (value == null || value.isEmpty()) return values;
        for (String item : value.split(",")) {
            String text = item.trim();
            if (!text.isEmpty() && !text.equalsIgnoreCase("N/A")) values.add(text);
        }
        return values;
    }

    private static Double parseRating(String value) {
        if (value == null || value.isEmpty()) return null;
        try {
            double rating = Double.parseDouble(value.trim());
            return rating > 0 && rating <= 10 ? rating : null;
        } catch (Exception e) {
            AppLog.w(TAG, "解析评分失败: " + value, e);
            return null;
        }
    }

    private static int parseVotes(String value) {
        if (value == null || value.isEmpty()) return 0;
        StringBuilder digits = new StringBuilder();
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c >= '0' && c <= '9') digits.append(c);
        }
        if (digits.length() == 0) return 0;
        try {
            long votes = Long.parseLong(digits.toString());
            return (int) Math.min(Integer.MAX_VALUE, Math.max(0L, votes));
        } catch (Exception e) {
            AppLog.w(TAG, "解析投票数失败: " + value, e);
            return 0;
        }
    }


}
