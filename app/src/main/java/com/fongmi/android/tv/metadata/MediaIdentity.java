package com.fongmi.android.tv.metadata;

import com.fongmi.android.tv.bean.Vod;
import com.fongmi.android.tv.setting.MediaMetadataSetting;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 影视条目身份信息：清洗后的片名、季号、集号与英文原名。
 * 打开详情或开始播放时调用 {@link #prepare()} 预取英文原名，供资料补全、字幕搜索与弹幕搜索复用。
 */
public final class MediaIdentity {

    private static final int CACHE_LIMIT = 32;
    private static final Map<String, MediaIdentity> CACHE = Collections.synchronizedMap(new LinkedHashMap<>(16, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, MediaIdentity> eldest) {
            return size() > CACHE_LIMIT;
        }
    });
    private static final Pattern EPISODE_PATTERN = Pattern.compile("(?i)(?:第\\s*([0-9一二三四五六七八九十百零两]+)\\s*[集话話]|(?:^|[^0-9a-z])([0-9]{1,3})\\s*[集话話]|(?:^|[^a-z0-9])(?:ep?|e)\\s*([0-9]{1,3})(?:[^0-9]|$)|^\\s*([0-9]{1,3})\\s*$)");
    private static final Pattern SEASON_EPISODE_PATTERN = Pattern.compile("(?i)(?:^|[^a-z0-9])s[0-9]{1,2}[ ._-]*e([0-9]{1,3})(?:[^0-9]|$)");

    private final String rawTitle;
    private final String title;
    private final String episodeLabel;
    private final int season;
    private final int episode;
    private final int year;
    private volatile String englishTitle = "";
    private volatile String imdbId;
    private boolean prepareStarted;
    private boolean imdbStarted;

    private MediaIdentity(String rawTitle, String episodeLabel, String remarks, String yearText, String vodId) {
        this.rawTitle = rawTitle == null ? "" : rawTitle.trim();
        this.episodeLabel = episodeLabel == null ? "" : episodeLabel.trim();
        String cleaned = cleanTitle(this.rawTitle);
        this.title = cleaned.isEmpty() ? this.rawTitle : cleaned;
        int parsedSeason = TitleMatcher.parseSeason(this.rawTitle);
        if (parsedSeason == 0) parsedSeason = TitleMatcher.parseSeason(remarks);
        if (parsedSeason == 0) parsedSeason = TitleMatcher.parseSeason(this.episodeLabel);
        this.season = parsedSeason;
        int parsedEpisode = parseEpisode(this.episodeLabel);
        if (parsedEpisode == 0) parsedEpisode = parseTitleEpisode(this.episodeLabel);
        if (parsedEpisode == 0) parsedEpisode = parseTitleEpisode(this.rawTitle);
        this.episode = parsedEpisode;
        // 年份优先取条目自身字段，与 VodQuery 的口径一致，取不到再回退标题
        int parsedYear = TitleMatcher.parseYear(yearText);
        if (parsedYear == 0) parsedYear = TitleMatcher.parseYear(this.rawTitle);
        this.year = parsedYear;
        this.imdbId = MetadataUtil.extractImdbId(this.rawTitle, this.episodeLabel, remarks, vodId == null ? "" : vodId);
    }

    public static MediaIdentity of(String rawTitle, String episodeLabel) {
        return of(rawTitle, episodeLabel, "");
    }

    public static MediaIdentity of(String rawTitle, String episodeLabel, String remarks) {
        return of(rawTitle, episodeLabel, remarks, "");
    }

    private static MediaIdentity of(String rawTitle, String episodeLabel, String remarks, String yearText) {
        return of(rawTitle, episodeLabel, remarks, yearText, "");
    }

    private static MediaIdentity of(String rawTitle, String episodeLabel, String remarks, String yearText, String vodId) {
        String raw = rawTitle == null ? "" : rawTitle.trim();
        String label = episodeLabel == null ? "" : episodeLabel.trim();
        String note = remarks == null ? "" : remarks.trim();
        String id = vodId == null ? "" : vodId.trim();
        // 缓存键包含站点条目编号，避免同片名不同条目共享实例后互相改写 IMDb 编号
        String key = raw + "\n" + label + "\n" + note + "\n" + (yearText == null ? "" : yearText.trim()) + "\n" + id;
        synchronized (CACHE) {
            MediaIdentity existing = CACHE.get(key);
            if (existing != null) return existing;
            MediaIdentity created = new MediaIdentity(raw, label, note, yearText, id);
            CACHE.put(key, created);
            return created;
        }
    }

    public static MediaIdentity of(Vod vod) {
        if (vod == null) return of("", "", "");
        return of(vod.getName(), "", vod.getRemarks(), vod.getYear(), vod.getId());
    }

    /** 去掉片名中的季号、集号与清晰度等尾缀，供搜索关键词使用。 */
    public static String cleanTitle(String raw) {
        if (raw == null) return "";
        String cleaned = TitleMatcher.clean(raw);
        return cleaned.isEmpty() ? raw.trim() : cleaned;
    }

    /** 从片名里解析集号：S01E02 优先，其次与集名同口径地识别「第N集 / EP03 / 裸数字」。 */
    private static int parseTitleEpisode(String title) {
        if (title == null || title.isEmpty()) return 0;
        Matcher matcher = SEASON_EPISODE_PATTERN.matcher(title);
        if (matcher.find()) {
            int number = TitleMatcher.cnNumber(matcher.group(1));
            if (number > 0) return number;
        }
        return parseEpisode(title);
    }

    /** 组内可能是阿拉伯数字或中文数字（如「第三集」「第十二集」），某个分组解析不出时继续看后面的分组。 */
    private static int parseEpisode(String label) {
        if (label == null || label.isEmpty()) return 0;
        Matcher matcher = EPISODE_PATTERN.matcher(label);
        if (!matcher.find()) return 0;
        for (int i = 1; i <= matcher.groupCount(); i++) {
            String value = matcher.group(i);
            if (value == null || value.isEmpty()) continue;
            int number = TitleMatcher.cnNumber(value);
            if (number > 0) return number;
        }
        return 0;
    }

    /** 按主关键词语言预取对应方向译名（中文→外文或非汉字→中文）与 IMDb 编号，调用线程不做任何 I/O。 */
    public MediaIdentity prepare() {
        if (title.isEmpty()) return this;
        synchronized (this) {
            if (prepareStarted) return this;
            prepareStarted = true;
        }
        if (TitleMatcher.containsCjk(title)) {
            TitleDictionary.resolve(title, year, "", RequestScheduler.Priority.PREFETCH, english -> {
                if (english != null && !english.isEmpty()) englishTitle = english;
                prepareImdbIfNeeded();
            });
        } else {
            // 非汉字标题不写入英文原名字段，仅预热反向中文别名缓存
            TitleDictionary.resolveReverse(title, year, "", RequestScheduler.Priority.PREFETCH, chinese -> {
            });
            prepareImdbIfNeeded();
        }
        return this;
    }

    private void prepareImdbIfNeeded() {
        // 只有启用 OMDb 时才自动预取 IMDb 编号；其他 fetcher 需要时按需调用 ImdbDictionary
        if (MediaMetadataSetting.isOmdbEnabled() && !MediaMetadataSetting.getOmdbKey().isEmpty()) prepareImdb();
    }

    private void prepareImdb() {
        if (imdbId != null && !imdbId.isEmpty()) return;
        synchronized (this) {
            if (imdbStarted) return;
            imdbStarted = true;
        }
        ImdbDictionary.resolve(title, englishTitle, year, "", RequestScheduler.Priority.PREFETCH, (id, failed) -> {
            if (id != null && !id.isEmpty()) imdbId = id;
        });
    }

    public String getRawTitle() {
        return rawTitle;
    }

    /** 清洗后的片名，用于搜索与展示。 */
    public String getTitle() {
        return title;
    }

    public String getEpisodeLabel() {
        return episodeLabel;
    }

    /** 英文原名，未解析到时为空串。 */
    public String getEnglishTitle() {
        return englishTitle;
    }

    /** IMDb 编号（ttxxxxxxx），未解析到时为空串，供后续依赖 IMDb 的资料源复用。 */
    public String getImdbId() {
        return imdbId == null ? "" : imdbId;
    }

    /** 最佳搜索词：优先英文原名，缺失时使用清洗后的片名。 */
    public String getSearchTitle() {
        String english = englishTitle;
        return english.isEmpty() ? title : english;
    }

    public int getSeason() {
        return season;
    }

    public int getEpisode() {
        return episode;
    }

    public int getYear() {
        return year;
    }

    /** 标准季集标记，如 S02E03；信息不全时返回空串。 */
    public String getEpisodeTag() {
        if (season <= 0 || episode <= 0) return "";
        return String.format(java.util.Locale.ROOT, "S%02dE%02d", season, episode);
    }
}
