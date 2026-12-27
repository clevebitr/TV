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
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import okhttp3.HttpUrl;
import okhttp3.Request;

/** Wikidata 公开接口 Provider，免 Key，数据为 CC0，适合作为中文影视条目的兜底源。 */
final class WikidataProvider implements MetadataProvider {

    static final String ID = "wikidata";
    private static final String TAG = "WikidataProvider";
    private static final String API_BASE = "https://www.wikidata.org/w/api.php";
    private static final String WIKI_SUMMARY_BASE = "https://zh.wikipedia.org/api/rest_v1/page/summary/";
    private static final String USER_AGENT = "clevebitr/TV/" + BuildConfig.VERSION_NAME + " (Android) (https://github.com/clevebitr/TV)";
    private static final String ATTRIBUTION = "Wikidata / 维基百科 (CC0 / CC BY-SA)";

    /** 常见影视类实例（P31）的实体编号，用于在搜索结果中筛出电影与剧集。 */
    private static final Set<String> MOVIE_TYPES = Set.of("Q11424", "Q24862", "Q202866", "Q506240");
    private static final Set<String> TV_TYPES = Set.of("Q5398426", "Q15416", "Q1259759", "Q63952888", "Q1107");

    @Override
    public String id() {
        return ID;
    }

    @Override
    public String sourceName() {
        return "Wikidata";
    }

    @Override
    public String attribution() {
        return ATTRIBUTION;
    }

    @Override
    public boolean isAvailable() {
        return MediaMetadataSetting.isWikidataEnabled();
    }

    @Override
    public Set<MetadataCapability> capabilities() {
        // 详情 P345 回传 IMDb 编号，无短评与分集剧照
        return EnumSet.of(MetadataCapability.IMDB_ID);
    }

    @Override
    public void searchCandidates(VodQuery query, RequestScheduler.Priority priority, CandidatesCallback callback) {
        String keyword = query.searchKeyword();
        String lang = containsCjk(keyword) ? "zh" : "en";
        HttpUrl base = HttpUrl.parse(API_BASE);
        if (base == null) {
            callback.onResult(Collections.emptyList(), true);
            return;
        }
        HttpUrl url = base.newBuilder()
                .addQueryParameter("action", "wbsearchentities")
                .addQueryParameter("format", "json")
                .addQueryParameter("search", keyword)
                .addQueryParameter("language", lang)
                .addQueryParameter("uselang", "zh")
                .addQueryParameter("type", "item")
                .addQueryParameter("limit", "10")
                .build();
        Request request = new Request.Builder()
                .url(url)
                .header("User-Agent", USER_AGENT)
                .header("Accept", "application/json")
                .build();
        RequestScheduler.get().enqueue(ID, "search:" + query.key + ":" + TitleMatcher.normalize(keyword), priority, request, (body, failed) -> {
            if (failed || body == null) {
                callback.onResult(Collections.emptyList(), true);
                return;
            }
            try {
                List<String> ids = parseSearchIds(body);
                if (ids.isEmpty()) {
                    callback.onResult(Collections.emptyList(), false);
                    return;
                }
                fetchSearchEntities(query, keyword, ids, priority, callback);
            } catch (Exception e) {
                Log.w(TAG, "解析搜索候选编号失败: " + query.key, e);
                callback.onResult(Collections.emptyList(), true);
            }
        });
    }

    private void fetchSearchEntities(VodQuery query, String keyword, List<String> ids, RequestScheduler.Priority priority, CandidatesCallback callback) {
        HttpUrl base = HttpUrl.parse(API_BASE);
        if (base == null) {
            callback.onResult(Collections.emptyList(), true);
            return;
        }
        HttpUrl url = base.newBuilder()
                .addQueryParameter("action", "wbgetentities")
                .addQueryParameter("format", "json")
                .addQueryParameter("ids", String.join("|", ids))
                .addQueryParameter("props", "labels|claims")
                .addQueryParameter("languages", "zh|zh-cn|en")
                .build();
        Request request = new Request.Builder()
                .url(url)
                .header("User-Agent", USER_AGENT)
                .header("Accept", "application/json")
                .build();
        RequestScheduler.get().enqueue(ID, "search-entities:" + query.key + ":" + TitleMatcher.normalize(keyword), priority, request, (body, failed) -> {
            if (failed || body == null) {
                callback.onResult(Collections.emptyList(), true);
                return;
            }
            try {
                callback.onResult(parseCandidates(query, body), false);
            } catch (Exception e) {
                Log.w(TAG, "解析搜索实体失败: " + query.key, e);
                callback.onResult(Collections.emptyList(), true);
            }
        });
    }

    private List<String> parseSearchIds(String body) {
        JsonObject root = JsonSupport.parseObject(body);
        JsonArray search = JsonSupport.arr(root, "search");
        List<String> ids = new ArrayList<>();
        if (search == null) return ids;
        for (JsonElement element : search) {
            if (element == null || !element.isJsonObject()) continue;
            String id = JsonSupport.str(element.getAsJsonObject(), "id");
            if (id.startsWith("Q") && !ids.contains(id)) ids.add(id);
        }
        return ids;
    }

    @Override
    public void detail(VodQuery query, String externalId, RequestScheduler.Priority priority, DetailCallback callback) {
        if (!externalId.startsWith("Q")) {
            callback.onResult(null, true);
            return;
        }
        HttpUrl base = HttpUrl.parse(API_BASE);
        if (base == null) {
            callback.onResult(null, true);
            return;
        }
        HttpUrl url = base.newBuilder()
                .addQueryParameter("action", "wbgetentities")
                .addQueryParameter("format", "json")
                .addQueryParameter("ids", externalId)
                .addQueryParameter("props", "labels|descriptions|claims|sitelinks")
                .addQueryParameter("languages", "zh|zh-cn|zh-tw|en|ja|mul")
                .addQueryParameter("sitefilter", "zhwiki")
                .build();
        Request request = new Request.Builder()
                .url(url)
                .header("User-Agent", USER_AGENT)
                .header("Accept", "application/json")
                .build();
        RequestScheduler.get().enqueue(ID, "detail:" + externalId, priority, request, (body, failed) -> {
            if (failed || body == null) {
                callback.onResult(null, true);
                return;
            }
            try {
                ParsedItem item = parseEntity(query, externalId, body);
                if (item == null) {
                    callback.onResult(null, true);
                    return;
                }
                loadLabels(externalId, item, query, priority, callback);
            } catch (Exception e) {
                Log.w(TAG, "解析详情实体失败: " + externalId, e);
                callback.onResult(null, true);
            }
        });
    }

    private List<MetadataCandidate> parseCandidates(VodQuery query, String body) {
        JsonObject root = JsonSupport.parseObject(body);
        JsonObject entities = JsonSupport.obj(root, "entities");
        if (entities == null) return Collections.emptyList();
        List<MetadataCandidate> candidates = new ArrayList<>();
        for (Map.Entry<String, JsonElement> entry : entities.entrySet()) {
            if (entry.getValue() == null || !entry.getValue().isJsonObject()) continue;
            JsonObject entity = entry.getValue().getAsJsonObject();
            JsonObject claims = JsonSupport.obj(entity, "claims");
            if (claims == null) continue;
            String mediaType = resolveMediaType(claimItems(claims, "P31"));
            if (mediaType.isEmpty()) continue;
            String title = pickLabel(JsonSupport.obj(entity, "labels"));
            if (title.isEmpty()) continue;
            int year = TitleMatcher.parseYear(claimTime(claims, "P577"));
            MetadataCandidate candidate = new MetadataCandidate();
            candidate.provider = ID;
            candidate.externalId = entry.getKey();
            candidate.mediaType = mediaType;
            candidate.title = title;
            candidate.originalTitle = "";
            candidate.imdbId = ImdbDictionary.normalizeId(claimString(claims, "P345"));
            candidate.year = year;
            candidate.area = "";
            candidate.titleSimilarity = TitleMatcher.titleSimilarity(query, title, "");
            candidate.score = TitleMatcher.score(query, title, "", year, mediaType, "");
            if (!query.imdbId.isEmpty() && query.imdbId.equals(candidate.imdbId)) candidate.score = Math.max(candidate.score, 100.0);
            candidate.season = query.season;
            candidates.add(candidate);
        }
        return candidates;
    }

    private ParsedItem parseEntity(VodQuery query, String qid, String body) {
        JsonObject root = JsonSupport.parseObject(body);
        JsonObject entities = JsonSupport.obj(root, "entities");
        JsonObject entity = JsonSupport.obj(entities, qid);
        if (entity == null) return null;
        JsonObject claims = JsonSupport.obj(entity, "claims");
        if (claims == null) return null;

        ParsedItem item = new ParsedItem();
        item.externalId = qid;
        item.title = pickLabel(JsonSupport.obj(entity, "labels"));
        item.englishTitle = entityLabel(JsonSupport.obj(entity, "labels"), "en");
        if (item.title.isEmpty()) item.title = item.englishTitle;
        if (item.title.isEmpty()) item.title = query.title;
        if (item.englishTitle.isEmpty()) item.englishTitle = item.title;

        JsonObject sitelinks = JsonSupport.obj(entity, "sitelinks");
        JsonObject zhwiki = JsonSupport.obj(sitelinks, "zhwiki");
        item.wikiTitle = JsonSupport.str(zhwiki, "title");

        item.year = TitleMatcher.parseYear(claimTime(claims, "P577"));
        item.runtime = parseQuantity(claimQuantity(claims, "P2047"));
        item.poster = imageUrl(claimString(claims, "P18"));
        item.imdbId = ImdbDictionary.normalizeId(claimString(claims, "P345"));

        item.directorIds.addAll(claimItems(claims, "P57"));
        item.writerIds.addAll(claimItems(claims, "P58"));
        List<String> castIds = claimItems(claims, "P161");
        for (String id : castIds) {
            if (item.castIds.size() >= 20) break;
            item.castIds.add(id);
        }
        item.genreIds.addAll(claimItems(claims, "P136"));
        item.countryIds.addAll(claimItems(claims, "P495"));
        item.companyIds.addAll(claimItems(claims, "P272"));
        return item;
    }

    private void loadLabels(String qid, ParsedItem item, VodQuery query, RequestScheduler.Priority priority, DetailCallback callback) {
        Set<String> ids = new LinkedHashSet<>();
        ids.addAll(item.directorIds);
        ids.addAll(item.writerIds);
        ids.addAll(item.castIds);
        ids.addAll(item.genreIds);
        ids.addAll(item.countryIds);
        ids.addAll(item.companyIds);
        if (ids.isEmpty()) {
            loadSummary(qid, item, query, priority, callback);
            return;
        }
        HttpUrl base = HttpUrl.parse(API_BASE);
        if (base == null) {
            loadSummary(qid, item, query, priority, callback);
            return;
        }
        HttpUrl url = base.newBuilder()
                .addQueryParameter("action", "wbgetentities")
                .addQueryParameter("format", "json")
                .addQueryParameter("ids", String.join("|", ids))
                .addQueryParameter("props", "labels")
                .addQueryParameter("languages", "zh|zh-cn|en|ja")
                .build();
        Request request = new Request.Builder()
                .url(url)
                .header("User-Agent", USER_AGENT)
                .header("Accept", "application/json")
                .build();
        RequestScheduler.get().enqueue(ID, "labels:" + qid, priority, request, (body, failed) -> {
            try {
                if (!failed && body != null) applyLabels(item, body);
            } catch (Exception e) {
                Log.w(TAG, "应用标签失败: " + qid, e);
            }
            loadSummary(qid, item, query, priority, callback);
        });
    }

    private void applyLabels(ParsedItem item, String body) {
        JsonObject root = JsonSupport.parseObject(body);
        JsonObject entities = JsonSupport.obj(root, "entities");
        if (entities == null) return;
        Map<String, String> labels = new HashMap<>();
        for (Map.Entry<String, JsonElement> entry : entities.entrySet()) {
            if (entry.getValue() == null || !entry.getValue().isJsonObject()) continue;
            String label = pickLabel(JsonSupport.obj(entry.getValue().getAsJsonObject(), "labels"));
            if (!label.isEmpty()) labels.put(entry.getKey(), label);
        }
        for (String id : item.directorIds) addMapped(item.directors, labels.get(id));
        for (String id : item.writerIds) addMapped(item.writers, labels.get(id));
        for (String id : item.castIds) addMapped(item.cast, labels.get(id));
        for (String id : item.genreIds) addMapped(item.genres, labels.get(id));
        for (String id : item.countryIds) addMapped(item.countries, labels.get(id));
        for (String id : item.companyIds) addMapped(item.companies, labels.get(id));
    }

    private void loadSummary(String qid, ParsedItem item, VodQuery query, RequestScheduler.Priority priority, DetailCallback callback) {
        if (item.wikiTitle.isEmpty()) {
            callback.onResult(buildMetadata(item, query, ""), false);
            return;
        }
        HttpUrl base = HttpUrl.parse(WIKI_SUMMARY_BASE);
        if (base == null) {
            callback.onResult(buildMetadata(item, query, ""), false);
            return;
        }
        HttpUrl url = base.newBuilder().addPathSegment(item.wikiTitle).build();
        Request request = new Request.Builder()
                .url(url)
                .header("User-Agent", USER_AGENT)
                .header("Accept", "application/json")
                .build();
        RequestScheduler.get().enqueue(ID, "summary:" + qid, priority, request, (body, failed) -> {
            String overview = "";
            String summaryPoster = "";
            try {
                if (!failed && body != null) {
                    JsonObject root = JsonSupport.parseObject(body);
                    overview = JsonSupport.str(root, "extract");
                    JsonObject original = JsonSupport.obj(root, "originalimage");
                    summaryPoster = JsonSupport.str(original, "source");
                }
            } catch (Exception e) {
                Log.w(TAG, "解析维基摘要失败: " + qid, e);
            }
            if (item.poster.isEmpty() && !summaryPoster.isEmpty()) item.poster = summaryPoster;
            MediaMetadata metadata = buildMetadata(item, query, overview);
            callback.onResult(metadata, metadata == null);
        });
    }

    private MediaMetadata buildMetadata(ParsedItem item, VodQuery query, String overview) {
        String title = item.title.isEmpty() ? query.title : item.title;
        List<CastMember> cast = new ArrayList<>();
        for (String name : item.cast) cast.add(new CastMember(name, "", null));
        return MediaMetadata.builder()
                .title(title)
                .originalTitle(item.englishTitle)
                .overview(overview)
                .posterUrl(item.poster.isEmpty() ? null : item.poster)
                .backdropUrl(null)
                .year(item.year > 0 ? String.valueOf(item.year) : "")
                .area(join(item.countries, " / "))
                .genres(new ArrayList<>(new LinkedHashSet<>(item.genres)))
                .directors(new ArrayList<>(new LinkedHashSet<>(item.directors)))
                .writers(new ArrayList<>(new LinkedHashSet<>(item.writers)))
                .productionCompanies(new ArrayList<>(new LinkedHashSet<>(item.companies)))
                .cast(cast)
                .rating(null)
                .ratingCount(0)
                .ratingSource("")
                .contentRating("")
                .runtimeMinutes(Math.max(0, item.runtime))
                .season(query.season)
                .provider(ID)
                .externalId(item.externalId)
                .imdbId(item.imdbId)
                .attribution(ATTRIBUTION)
                .fetchedAt(System.currentTimeMillis())
                .build();
    }

    private static String resolveMediaType(java.util.Collection<String> typeIds) {
        for (String id : typeIds) {
            if (MOVIE_TYPES.contains(id)) return "movie";
        }
        for (String id : typeIds) {
            if (TV_TYPES.contains(id)) return "tv";
        }
        return "";
    }

    private static String pickLabel(JsonObject labels) {
        for (String lang : new String[]{"zh-cn", "zh", "zh-tw", "zh-hans", "zh-hant", "en", "ja", "mul"}) {
            String value = entityLabel(labels, lang);
            if (!value.isEmpty()) return value;
        }
        return "";
    }

    private static String entityLabel(JsonObject labels, String lang) {
        JsonObject entry = JsonSupport.obj(labels, lang);
        return JsonSupport.str(entry, "value");
    }

    private static List<String> claimItems(JsonObject claims, String property) {
        List<String> ids = new ArrayList<>();
        JsonArray statements = JsonSupport.arr(claims, property);
        if (statements == null) return ids;
        for (JsonElement element : statements) {
            JsonElement value = claimValue(element);
            if (value == null || !value.isJsonObject()) continue;
            String id = JsonSupport.str(value.getAsJsonObject(), "id");
            if (!id.isEmpty() && !ids.contains(id)) ids.add(id);
        }
        return ids;
    }

    private static String claimString(JsonObject claims, String property) {
        JsonArray statements = JsonSupport.arr(claims, property);
        if (statements == null) return "";
        for (JsonElement element : statements) {
            JsonElement value = claimValue(element);
            if (value == null || !value.isJsonPrimitive()) continue;
            String text = value.getAsString().trim();
            if (!text.isEmpty()) return text;
        }
        return "";
    }

    private static String claimTime(JsonObject claims, String property) {
        JsonArray statements = JsonSupport.arr(claims, property);
        if (statements == null) return "";
        for (JsonElement element : statements) {
            JsonElement value = claimValue(element);
            if (value == null || !value.isJsonObject()) continue;
            String time = JsonSupport.str(value.getAsJsonObject(), "time");
            if (!time.isEmpty()) return time;
        }
        return "";
    }

    private static String claimQuantity(JsonObject claims, String property) {
        JsonArray statements = JsonSupport.arr(claims, property);
        if (statements == null) return "";
        for (JsonElement element : statements) {
            JsonElement value = claimValue(element);
            if (value == null || !value.isJsonObject()) continue;
            String amount = JsonSupport.str(value.getAsJsonObject(), "amount");
            if (!amount.isEmpty()) return amount;
        }
        return "";
    }

    private static JsonElement claimValue(JsonElement statement) {
        if (statement == null || !statement.isJsonObject()) return null;
        JsonObject snak = JsonSupport.obj(statement.getAsJsonObject(), "mainsnak");
        if (snak == null) return null;
        if (!"value".equals(JsonSupport.str(snak, "snaktype"))) return null;
        JsonObject datavalue = JsonSupport.obj(snak, "datavalue");
        return datavalue == null ? null : datavalue.get("value");
    }

    private static String imageUrl(String fileName) {
        if (fileName == null || fileName.isEmpty()) return null;
        HttpUrl base = HttpUrl.parse("https://commons.wikimedia.org/wiki/Special:FilePath/");
        if (base == null) return null;
        return base.newBuilder()
                .addPathSegment(fileName.replace(" ", "_"))
                .addQueryParameter("width", "500")
                .build()
                .toString();
    }

    private static int parseQuantity(String amount) {
        if (amount == null || amount.isEmpty()) return 0;
        StringBuilder digits = new StringBuilder();
        for (int i = 0; i < amount.length(); i++) {
            char c = amount.charAt(i);
            if (c >= '0' && c <= '9') digits.append(c);
            else if (digits.length() > 0) break;
        }
        if (digits.length() == 0) return 0;
        try {
            return Integer.parseInt(digits.toString());
        } catch (Exception e) {
            Log.w(TAG, "解析时长数量失败: " + amount, e);
            return 0;
        }
    }

    private static boolean containsCjk(String text) {
        if (text == null) return false;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c >= 0x4E00 && c <= 0x9FFF) return true;
        }
        return false;
    }

    private static void addMapped(List<String> target, String value) {
        if (value == null) return;
        String text = value.trim();
        if (!text.isEmpty() && !target.contains(text)) target.add(text);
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

    private static final class ParsedItem {

        String externalId = "";
        String imdbId = "";
        String title = "";
        String englishTitle = "";
        String wikiTitle = "";
        String poster = "";
        int year;
        int runtime;
        final List<String> directorIds = new ArrayList<>();
        final List<String> writerIds = new ArrayList<>();
        final List<String> castIds = new ArrayList<>();
        final List<String> genreIds = new ArrayList<>();
        final List<String> countryIds = new ArrayList<>();
        final List<String> companyIds = new ArrayList<>();
        final List<String> directors = new ArrayList<>();
        final List<String> writers = new ArrayList<>();
        final List<String> cast = new ArrayList<>();
        final List<String> genres = new ArrayList<>();
        final List<String> countries = new ArrayList<>();
        final List<String> companies = new ArrayList<>();
    }
}
