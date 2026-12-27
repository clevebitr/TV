package com.fongmi.android.tv.metadata;

import android.util.Log;

import com.fongmi.android.tv.setting.MediaMetadataSetting;
import com.github.catvod.utils.Prefers;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import okhttp3.HttpUrl;
import okhttp3.Request;

/** OMDb Provider，需用户填写 API Key，补充 IMDb 评分与英文资料。 */
final class OmdbProvider implements MetadataProvider {

    static final String ID = "omdb";
    private static final String TAG = "OmdbProvider";
    private static final String BASE = "https://www.omdbapi.com/";
    private static final String ATTRIBUTION = "OMDb API (https://www.omdbapi.com/)";
    private static final int CAST_LIMIT = 20;
    /** OMDb 免费 Key 每日 1000 次；预留 50 次余量，达到 950 次即停止本地新请求。 */
    static final int DAILY_FREE_LIMIT = 1000;
    private static final int DAILY_RESERVE = 50;
    private static final int DAILY_REQUEST_CAP = DAILY_FREE_LIMIT - DAILY_RESERVE;
    private static final String PREF_QUOTA_DATE = "metadata_omdb_quota_date";
    private static final String PREF_QUOTA_COUNT = "metadata_omdb_quota_count";
    private static final String PREF_QUOTA_KEY = "metadata_omdb_quota_key";
    private static final Object QUOTA_LOCK = new Object();
    /** 记录已确认无效的 Key，同一 Key 不再重复发起请求；用户更换 Key 后自动失效。 */
    private static volatile String invalidKey = "";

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

    /**
     * 申请一次 OMDb 请求额度：无效 Key 直接短路；免费额度按自然日计数并在上限前预留余量；
     * test/demo/mock 等明显测试用 Key 不计入额度，避免影响调试与测试。
     */
    static boolean acquireRequest(String apiKey) {
        String key = apiKey == null ? "" : apiKey.trim();
        if (key.isEmpty()) return false;
        if (isInvalidKey(key)) {
            Log.w(TAG, "OMDb API key is invalid; skip request");
            return false;
        }
        if (isTestKey(key)) return true;
        synchronized (QUOTA_LOCK) {
            if (!consumeQuotaLocked(key)) {
                Log.w(TAG, "OMDb daily request quota reached (" + DAILY_REQUEST_CAP + "/" + DAILY_FREE_LIMIT + "); skip request");
                return false;
            }
        }
        return true;
    }

    private static boolean isInvalidKey(String key) {
        String invalid = invalidKey;
        return !invalid.isEmpty() && invalid.equals(key);
    }

    /** 记录 OMDb 接口返回的无效 Key 或额度耗尽错误，后续请求在本地直接短路。 */
    static void noteApiError(String apiKey, JsonObject root) {
        if (root == null) return;
        String key = apiKey == null ? "" : apiKey.trim();
        if (key.isEmpty()) return;
        String error = JsonSupport.str(root, "Error").toLowerCase(Locale.ROOT);
        if (error.contains("invalid api key")) {
            invalidKey = key;
            Log.w(TAG, "OMDb API key rejected; stop sending requests for this key");
            return;
        }
        if (error.contains("request limit")) {
            exhaustQuota(key);
            Log.w(TAG, "OMDb API daily limit reported; stop sending requests for today");
        }
    }

    private static boolean isTestKey(String key) {
        String lower = key.toLowerCase(Locale.ROOT);
        return key.length() < 8 || lower.contains("test") || lower.contains("demo") || lower.contains("mock") || lower.contains("sample");
    }

    private static boolean consumeQuotaLocked(String key) {
        String today = LocalDate.now().toString();
        String fingerprint = Integer.toHexString(key.hashCode());
        String date = Prefers.getString(PREF_QUOTA_DATE, "");
        String storedKey = Prefers.getString(PREF_QUOTA_KEY, "");
        int count = Prefers.getInt(PREF_QUOTA_COUNT, 0);
        if (!today.equals(date) || !fingerprint.equals(storedKey)) {
            date = today;
            count = 0;
            Prefers.put(PREF_QUOTA_DATE, date);
            Prefers.put(PREF_QUOTA_KEY, fingerprint);
            Prefers.put(PREF_QUOTA_COUNT, 0);
        }
        if (count >= DAILY_REQUEST_CAP) return false;
        Prefers.put(PREF_QUOTA_COUNT, count + 1);
        return true;
    }

    private static void exhaustQuota(String key) {
        if (isTestKey(key)) return;
        synchronized (QUOTA_LOCK) {
            Prefers.put(PREF_QUOTA_DATE, LocalDate.now().toString());
            Prefers.put(PREF_QUOTA_KEY, Integer.toHexString(key.hashCode()));
            Prefers.put(PREF_QUOTA_COUNT, DAILY_REQUEST_CAP);
        }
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
        return candidate;
    }

    @Override
    public void detail(VodQuery query, String externalId, RequestScheduler.Priority priority, DetailCallback callback) {
        String apiKey = MediaMetadataSetting.getOmdbKey();
        HttpUrl base = HttpUrl.parse(BASE);
        if (apiKey.isEmpty() || base == null || !acquireRequest(apiKey)) {
            callback.onResult(null, true);
            return;
        }
        HttpUrl url = base.newBuilder()
                .addQueryParameter("apikey", apiKey)
                .addQueryParameter("i", externalId)
                .addQueryParameter("plot", "full")
                .build();
        Request request = new Request.Builder().url(url).header("Accept", "application/json").build();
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
                if (!ok(root)) {
                    noteApiError(apiKey, root);
                    callback.onResult(null, true);
                    return;
                }
                MediaMetadata.Builder builder = parseDetail(query, externalId, root);
                if (builder == null) callback.onResult(null, true);
                else callback.onResult(builder.build(), false);
            } catch (Exception e) {
                Log.w(TAG, "解析详情失败: " + externalId, e);
                callback.onResult(null, true);
            }
        });
    }

    private MediaMetadata.Builder parseDetail(VodQuery query, String externalId, JsonObject root) {
        if (root == null || !ok(root)) return null;
        String title = field(root, "Title");
        if (title.isEmpty()) title = query.title;
        if (title.isEmpty()) return null;

        int year = TitleMatcher.parseYear(field(root, "Year"));
        if (year <= 0) year = query.year;

        String poster = field(root, "Poster");
        if (!poster.startsWith("http://") && !poster.startsWith("https://")) poster = null;

        List<String> countries = splitValues(field(root, "Country"));
        for (int i = 0; i < countries.size(); i++) countries.set(i, countryName(countries.get(i)));

        List<CastMember> cast = new ArrayList<>();
        for (String name : splitValues(field(root, "Actors"))) {
            if (cast.size() >= CAST_LIMIT) break;
            cast.add(new CastMember(name, "", null));
        }

        Double rating = parseRating(field(root, "imdbRating"));
        int ratingCount = parseVotes(field(root, "imdbVotes"));
        String imdbId = ImdbDictionary.normalizeId(field(root, "imdbID"));
        if (imdbId.isEmpty()) imdbId = ImdbDictionary.normalizeId(externalId);

        return MediaMetadata.builder()
                .title(title)
                .originalTitle("")
                .overview(field(root, "Plot"))
                .posterUrl(poster)
                .backdropUrl(null)
                .year(year > 0 ? String.valueOf(year) : "")
                .area(join(countries, " / "))
                .genres(splitValues(field(root, "Genre")))
                .directors(splitValues(field(root, "Director")))
                .writers(splitValues(field(root, "Writer")))
                .productionCompanies(splitValues(field(root, "Production")))
                .cast(cast)
                .comments(Collections.emptyList())
                .rating(rating)
                .ratingCount(ratingCount)
                .ratingSource(rating == null ? "" : "IMDb")
                .contentRating(field(root, "Rated"))
                .runtimeMinutes(parseMinutes(field(root, "Runtime")))
                .season(query.season)
                .provider(ID)
                .externalId(externalId)
                .imdbId(imdbId)
                .attribution(ATTRIBUTION)
                .fetchedAt(System.currentTimeMillis());
    }

    private static boolean ok(JsonObject root) {
        return "True".equalsIgnoreCase(JsonSupport.str(root, "Response"));
    }

    /** 只有 Key 无效或额度受限才算请求失败；Too many results 属于搜索范围过宽的正常空结果。 */
    static boolean isApiError(JsonObject root) {
        String error = JsonSupport.str(root, "Error").toLowerCase(Locale.ROOT);
        return error.contains("invalid api key") || error.contains("request limit");
    }

    private static String field(JsonObject root, String key) {
        String value = JsonSupport.str(root, key);
        return value.equalsIgnoreCase("N/A") ? "" : value;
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

    private static String countryName(String value) {
        if (value == null) return "";
        String text = value.trim();
        if (text.isEmpty()) return "";
        String mapped = switch (text.toLowerCase(Locale.ROOT)) {
            case "united states", "united states of america", "usa", "us" -> "美国";
            case "united kingdom", "uk", "great britain" -> "英国";
            case "china" -> "中国大陆";
            case "hong kong" -> "中国香港";
            case "taiwan" -> "中国台湾";
            case "japan" -> "日本";
            case "south korea", "korea" -> "韩国";
            case "france" -> "法国";
            case "germany" -> "德国";
            case "italy" -> "意大利";
            case "spain" -> "西班牙";
            case "canada" -> "加拿大";
            case "australia" -> "澳大利亚";
            case "india" -> "印度";
            case "thailand" -> "泰国";
            case "russia" -> "俄罗斯";
            case "new zealand" -> "新西兰";
            case "singapore" -> "新加坡";
            case "malaysia" -> "马来西亚";
            case "ireland" -> "爱尔兰";
            case "mexico" -> "墨西哥";
            case "brazil" -> "巴西";
            case "sweden" -> "瑞典";
            case "denmark" -> "丹麦";
            case "norway" -> "挪威";
            case "finland" -> "芬兰";
            case "netherlands" -> "荷兰";
            case "belgium" -> "比利时";
            case "switzerland" -> "瑞士";
            case "poland" -> "波兰";
            case "turkey" -> "土耳其";
            case "argentina" -> "阿根廷";
            default -> TitleMatcher.countryName(text);
        };
        return mapped == null ? "" : mapped;
    }

    private static Double parseRating(String value) {
        if (value == null || value.isEmpty()) return null;
        try {
            double rating = Double.parseDouble(value.trim());
            return rating > 0 && rating <= 10 ? rating : null;
        } catch (Exception e) {
            Log.w(TAG, "解析评分失败: " + value, e);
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
            Log.w(TAG, "解析投票数失败: " + value, e);
            return 0;
        }
    }

    private static int parseMinutes(String value) {
        if (value == null || value.isEmpty()) return 0;
        StringBuilder digits = new StringBuilder();
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c >= '0' && c <= '9') digits.append(c);
            else if (digits.length() > 0) break;
        }
        if (digits.length() == 0) return 0;
        try {
            return Math.max(0, Integer.parseInt(digits.toString()));
        } catch (Exception e) {
            Log.w(TAG, "解析时长失败: " + value, e);
            return 0;
        }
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
