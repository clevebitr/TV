package com.fongmi.android.tv.metadata;

import androidx.annotation.Nullable;

import com.fongmi.android.tv.setting.MediaMetadataSetting;
import com.google.gson.JsonObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Consumer;

import okhttp3.HttpUrl;
import okhttp3.Request;

/** 将英文资料字段机翻为中文：类型优先走内置词典，标题与简介走 MyMemory 免 Key 接口，人名保留原文。 */
final class MetadataTranslator {

    interface Callback {
        void onResult(MediaMetadata metadata);
    }

    private static final String ENDPOINT = "https://api.mymemory.translated.net/get";
    private static final String LANGUAGE_PAIR = "en|zh-CN";
    private static final int MAX_CHUNK = 450;
    private static final int CACHE_MAX = 256;

    private static final Map<String, String> GENRE_DICT = buildGenreDict();
    private static final Map<String, String> TEXT_CACHE = Collections.synchronizedMap(new LinkedHashMap<String, String>(64, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, String> eldest) {
            return size() > CACHE_MAX;
        }
    });

    private MetadataTranslator() {
    }

    /** 需要在写入缓存前翻译时返回 true，供调用方决定是否先回调原文。 */
    static boolean willTranslate(@Nullable MediaMetadata metadata) {
        if (metadata == null || !MediaMetadataSetting.isTranslateEnabled()) return false;
        if (needsTranslation(metadata.getTitle())) return true;
        if (needsTranslation(metadata.getOverview())) return true;
        for (String genre : metadata.getGenres()) {
            if (needsTranslation(genre)) return true;
        }
        return false;
    }

    static void translate(@Nullable MediaMetadata metadata, RequestScheduler.Priority priority, Callback callback) {
        if (metadata == null) {
            callback.onResult(null);
            return;
        }
        if (!willTranslate(metadata)) {
            callback.onResult(metadata);
            return;
        }
        String sourceTitle = metadata.getTitle();
        translateText(sourceTitle, priority, translatedTitle -> {
            String originalTitle = metadata.getOriginalTitle();
            if (!translatedTitle.equals(sourceTitle) && originalTitle.isEmpty()) originalTitle = sourceTitle;
            final String finalOriginal = originalTitle;
            translateOverview(metadata.getOverview(), priority, translatedOverview -> translateGenres(metadata.getGenres(), priority, translatedGenres -> {
                callback.onResult(rebuild(metadata, translatedTitle, finalOriginal, translatedOverview, translatedGenres));
            }));
        });
    }

    private static void translateText(String text, RequestScheduler.Priority priority, Consumer<String> done) {
        if (!needsTranslation(text)) {
            done.accept(text);
            return;
        }
        String cached = TEXT_CACHE.get(text);
        if (cached != null && !cached.isEmpty()) {
            done.accept(cached);
            return;
        }
        HttpUrl base = HttpUrl.parse(ENDPOINT);
        if (base == null) {
            done.accept(text);
            return;
        }
        HttpUrl url = base.newBuilder()
                .addQueryParameter("q", text)
                .addQueryParameter("langpair", LANGUAGE_PAIR)
                .build();
        Request request = new Request.Builder().url(url).header("Accept", "application/json").build();
        String key = "text:" + Integer.toHexString(text.hashCode()) + ":" + text.length();
        RequestScheduler.get().enqueue("translate", key, priority, request, (body, failed) -> {
            String translated = null;
            if (!failed && body != null) {
                try {
                    translated = parseTranslation(body);
                } catch (Throwable ignored) {
                }
            }
            if (translated == null || translated.isEmpty()) {
                done.accept(text);
                return;
            }
            TEXT_CACHE.put(text, translated);
            done.accept(translated);
        });
    }

    private static String parseTranslation(String body) {
        JsonObject root = JsonSupport.parseObject(body);
        if (root == null || JsonSupport.integer(root, "responseStatus") != 200) return null;
        JsonObject data = JsonSupport.obj(root, "responseData");
        String text = JsonSupport.str(data, "translatedText");
        if (text.isEmpty()) return null;
        String upper = text.toUpperCase(Locale.ROOT);
        if (upper.contains("MYMEMORY WARNING") || upper.contains("QUERY LENGTH LIMIT") || upper.contains("INVALID LANGUAGE") || upper.contains("PLEASE SELECT")) return null;
        return text.replaceAll("\\s+", " ").trim();
    }

    private static void translateOverview(String overview, RequestScheduler.Priority priority, Consumer<String> done) {
        if (!needsTranslation(overview)) {
            done.accept(overview);
            return;
        }
        List<String> paragraphs = new ArrayList<>();
        for (String paragraph : overview.split("\\n+")) {
            String trimmed = paragraph.trim();
            if (!trimmed.isEmpty()) paragraphs.add(trimmed);
        }
        if (paragraphs.isEmpty()) {
            done.accept(overview);
            return;
        }
        translateParagraphs(paragraphs, 0, new ArrayList<>(), priority, done);
    }

    private static void translateParagraphs(List<String> paragraphs, int index, List<String> results, RequestScheduler.Priority priority, Consumer<String> done) {
        if (index >= paragraphs.size()) {
            done.accept(String.join("\n", results));
            return;
        }
        List<String> chunks = splitChunks(paragraphs.get(index));
        translateChunks(chunks, 0, new ArrayList<>(), priority, translatedChunks -> {
            results.add(joinTranslated(translatedChunks));
            translateParagraphs(paragraphs, index + 1, results, priority, done);
        });
    }

    private static void translateChunks(List<String> chunks, int index, List<String> results, RequestScheduler.Priority priority, Consumer<List<String>> done) {
        if (index >= chunks.size()) {
            done.accept(results);
            return;
        }
        translateText(chunks.get(index), priority, translated -> {
            results.add(translated);
            translateChunks(chunks, index + 1, results, priority, done);
        });
    }

    private static void translateGenres(List<String> genres, RequestScheduler.Priority priority, Consumer<List<String>> done) {
        if (genres.isEmpty()) {
            done.accept(genres);
            return;
        }
        translateGenreAt(genres, 0, new ArrayList<>(), priority, done);
    }

    private static void translateGenreAt(List<String> genres, int index, List<String> results, RequestScheduler.Priority priority, Consumer<List<String>> done) {
        if (index >= genres.size()) {
            done.accept(results);
            return;
        }
        String genre = genres.get(index);
        String mapped = mapGenre(genre);
        if (mapped != null) {
            results.add(mapped);
            translateGenreAt(genres, index + 1, results, priority, done);
            return;
        }
        if (!needsTranslation(genre)) {
            results.add(genre);
            translateGenreAt(genres, index + 1, results, priority, done);
            return;
        }
        translateText(genre, priority, translated -> {
            results.add(translated);
            translateGenreAt(genres, index + 1, results, priority, done);
        });
    }

    // 新增元数据字段须同步翻译重建，否则译文会丢字段
    // agents see: .agents/memories/codes/metadata-MetadataTranslator#译文重建遗漏新增字段
    private static MediaMetadata rebuild(MediaMetadata source, String title, String originalTitle, String overview, List<String> genres) {
        return MediaMetadata.builder()
                .title(title)
                .originalTitle(originalTitle)
                .overview(overview)
                .posterUrl(source.getPosterUrl())
                .backdropUrl(source.getBackdropUrl())
                .year(source.getYear())
                .area(source.getArea())
                .genres(genres)
                .directors(source.getDirectors())
                .writers(source.getWriters())
                .productionCompanies(source.getProductionCompanies())
                .cast(source.getCast())
                .comments(source.getComments())
                .episodes(source.getEpisodes())
                .season(source.getSeason())
                .rating(source.getRating())
                .ratingCount(source.getRatingCount())
                .ratingSource(source.getRatingSource())
                .contentRating(source.getContentRating())
                .runtimeMinutes(source.getRuntimeMinutes())
                .provider(source.getProvider())
                .externalId(source.getExternalId())
                .attribution(source.getAttribution())
                .fetchedAt(source.getFetchedAt())
                .build();
    }

    private static List<String> splitChunks(String paragraph) {
        List<String> chunks = new ArrayList<>();
        StringBuilder buffer = new StringBuilder();
        for (int i = 0; i < paragraph.length(); i++) {
            char c = paragraph.charAt(i);
            buffer.append(c);
            boolean boundary = c == '.' || c == '!' || c == '?' || c == '。' || c == '！' || c == '？' || c == ';';
            if (buffer.length() >= MAX_CHUNK || (boundary && buffer.length() >= 200)) {
                String chunk = buffer.toString().trim();
                if (!chunk.isEmpty()) chunks.add(chunk);
                buffer.setLength(0);
            }
        }
        String tail = buffer.toString().trim();
        if (!tail.isEmpty()) chunks.add(tail);
        return chunks;
    }

    private static String joinTranslated(List<String> chunks) {
        StringBuilder builder = new StringBuilder();
        for (String chunk : chunks) {
            if (chunk == null || chunk.isEmpty()) continue;
            if (builder.length() > 0 && !containsHan(chunk) && !containsHan(builder.substring(builder.length() - 1))) builder.append(' ');
            builder.append(chunk);
        }
        return builder.toString();
    }

    private static boolean needsTranslation(String text) {
        if (text == null) return false;
        String trimmed = text.trim();
        if (trimmed.isEmpty()) return false;
        boolean hasLetter = false;
        boolean hasHan = false;
        for (int i = 0; i < trimmed.length(); i++) {
            char c = trimmed.charAt(i);
            if (c >= 0x4E00 && c <= 0x9FFF) hasHan = true;
            if ((c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z')) hasLetter = true;
        }
        return hasLetter && !hasHan;
    }

    private static boolean containsHan(String text) {
        if (text == null) return false;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c >= 0x4E00 && c <= 0x9FFF) return true;
        }
        return false;
    }

    private static String mapGenre(String genre) {
        if (genre == null) return null;
        return GENRE_DICT.get(normalizeGenre(genre));
    }

    private static String normalizeGenre(String genre) {
        return genre.trim().toLowerCase(Locale.ROOT).replace('-', ' ').replace('_', ' ').replaceAll("\\s+", " ");
    }

    private static Map<String, String> buildGenreDict() {
        Map<String, String> map = new LinkedHashMap<>();
        map.put("drama", "剧情");
        map.put("crime", "犯罪");
        map.put("thriller", "惊悚");
        map.put("action", "动作");
        map.put("adventure", "冒险");
        map.put("action adventure", "动作冒险");
        map.put("fantasy", "奇幻");
        map.put("sci fi", "科幻");
        map.put("science fiction", "科幻");
        map.put("sci fi fantasy", "科幻奇幻");
        map.put("mystery", "悬疑");
        map.put("comedy", "喜剧");
        map.put("romance", "爱情");
        map.put("animation", "动画");
        map.put("anime", "动画");
        map.put("documentary", "纪录片");
        map.put("horror", "恐怖");
        map.put("family", "家庭");
        map.put("kids", "儿童");
        map.put("music", "音乐");
        map.put("musical", "歌舞");
        map.put("history", "历史");
        map.put("historical", "古装");
        map.put("war", "战争");
        map.put("war politics", "战争政治");
        map.put("western", "西部");
        map.put("sport", "运动");
        map.put("sports", "运动");
        map.put("biography", "传记");
        map.put("reality", "真人秀");
        map.put("reality tv", "真人秀");
        map.put("talk show", "脱口秀");
        map.put("game show", "游戏节目");
        map.put("news", "新闻");
        map.put("soap", "肥皂剧");
        map.put("short", "短片");
        map.put("tv movie", "电视电影");
        map.put("foreign", "外语");
        map.put("independent", "独立电影");
        map.put("film noir", "黑色电影");
        map.put("cult", "邪典");
        map.put("adult", "成人");
        map.put("slice of life", "日常");
        map.put("supernatural", "超自然");
        map.put("psychological", "心理");
        map.put("school", "校园");
        map.put("shounen", "少年");
        map.put("shoujo", "少女");
        map.put("seinen", "青年");
        map.put("josei", "女性");
        map.put("mecha", "机甲");
        map.put("magic", "魔法");
        map.put("military", "军事");
        map.put("samurai", "武士");
        map.put("space", "太空");
        map.put("vampire", "吸血鬼");
        map.put("isekai", "异世界");
        map.put("dementia", "脑洞");
        map.put("ecchi", "擦边");
        map.put("hentai", "成人");
        map.put("parody", "恶搞");
        map.put("police", "警察");
        map.put("espionage", "谍战");
        map.put("martial arts", "武侠");
        map.put("food", "美食");
        map.put("game", "游戏");
        map.put("harem", "后宫");
        map.put("demons", "妖怪");
        map.put("super power", "超能力");
        map.put("school life", "校园");
        map.put("idol", "偶像");
        map.put("medical", "医疗");
        map.put("legal", "律政");
        map.put("workplace", "职场");
        map.put("time travel", "穿越");
        map.put("disaster", "灾难");
        map.put("catastrophe", "灾难");
        map.put("miniseries", "迷你剧");
        map.put("anthology", "单元剧");
        return Collections.unmodifiableMap(map);
    }
}
