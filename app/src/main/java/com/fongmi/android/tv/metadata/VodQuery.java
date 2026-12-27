package com.fongmi.android.tv.metadata;

import com.fongmi.android.tv.bean.Flag;
import com.fongmi.android.tv.bean.Vod;

import java.util.Locale;

/** 由 Vod 提取的查询条件，不修改 Vod。 */
final class VodQuery {

    final String title;
    final String normalizedTitle;
    final String searchTitle;
    final String typeName;
    final String area;
    final int year;
    final String mediaType;
    final boolean anime;
    final int season;
    /** 中文标题解析出的英文原名，仅在向英文源搜索时非空。 */
    final String alias;
    final String aliasNormalized;
    final String imdbId;
    final String key;

    private VodQuery(String title, String typeName, String area, int year, String mediaType, boolean anime, int season, String alias, String imdbId) {
        this.title = title;
        this.normalizedTitle = TitleMatcher.normalize(title);
        this.searchTitle = TitleMatcher.searchTitle(title);
        this.typeName = typeName;
        this.area = area;
        this.year = year;
        this.mediaType = mediaType;
        this.anime = anime;
        this.season = season;
        this.alias = alias == null ? "" : alias.trim();
        this.aliasNormalized = TitleMatcher.normalize(this.alias);
        this.imdbId = imdbId == null ? "" : imdbId.trim().toLowerCase(Locale.ROOT);
        this.key = mediaType + ":" + normalizedTitle + ":" + year + ":" + TitleMatcher.regionKey(area) + ":" + season;
    }

    static VodQuery from(Vod vod) {
        String title = vod == null ? "" : vod.getName();
        String typeName = vod == null ? "" : vod.getTypeName();
        String area = vod == null ? "" : vod.getArea();
        String remarks = vod == null ? "" : vod.getRemarks();
        int year = TitleMatcher.parseYear(vod == null ? "" : vod.getYear());
        if (year == 0) year = TitleMatcher.parseYear(title);
        int season = TitleMatcher.parseSeason(title);
        if (season == 0) season = TitleMatcher.parseSeason(remarks);
        boolean anime = isAnime(typeName, title);
        String mediaType = resolveMediaType(typeName, remarks, title, hasMultipleEpisodes(vod));
        String imdbId = ImdbDictionary.extract(title, remarks, vod == null ? "" : vod.getId());
        if (imdbId.isEmpty() && vod != null) imdbId = MediaIdentity.of(vod).getImdbId();
        return new VodQuery(title, typeName, area, year, mediaType, anime, season, "", imdbId);
    }

    /** 用用户输入的关键词搜索：类型与动画标记沿用原条目，年份与季号取关键词中的值，不限制地区。 */
    static VodQuery fromKeyword(Vod vod, String keyword) {
        String text = keyword == null ? "" : keyword.trim();
        if (text.isEmpty()) return from(vod);
        String typeName = vod == null ? "" : vod.getTypeName();
        String remarks = vod == null ? "" : vod.getRemarks();
        int year = TitleMatcher.parseYear(text);
        int season = TitleMatcher.parseSeason(text);
        boolean anime = isAnime(typeName, text);
        String mediaType = resolveMediaType(typeName, remarks, text, hasMultipleEpisodes(vod));
        String imdbId = ImdbDictionary.extract(text, remarks, vod == null ? "" : vod.getId());
        return new VodQuery(text, typeName, "", year, mediaType, anime, season, "", imdbId);
    }

    /** 带上英文原名别名，供英文源按原名匹配评分。 */
    VodQuery withAlias(String value) {
        if (value == null || value.trim().isEmpty() || value.trim().equals(alias)) return this;
        return new VodQuery(title, typeName, area, year, mediaType, anime, season, value, imdbId);
    }

    /** 换成本次命中的季号，供详情请求按季拉取。 */
    VodQuery withSeason(int value) {
        if (value <= 0 || value == season) return this;
        return new VodQuery(title, typeName, area, year, mediaType, anime, value, alias, imdbId);
    }

    /** 带上预处理得到的 IMDb 编号，供依赖 IMDb 的 fetcher 直接请求详情。 */
    VodQuery withImdbId(String value) {
        String id = value == null ? "" : value.trim().toLowerCase(Locale.ROOT);
        if (id.isEmpty() || id.equals(imdbId)) return this;
        return new VodQuery(title, typeName, area, year, mediaType, anime, season, alias, id);
    }

    boolean isValid() {
        return !title.isEmpty() && !normalizedTitle.isEmpty();
    }

    private static boolean isAnime(String typeName, String title) {
        String text = (typeName + " " + title).toLowerCase(Locale.ROOT);
        return text.contains("动画") || text.contains("动漫") || text.contains("番剧") || text.contains("卡通") || text.contains("anime") || text.contains("animation");
    }

    /** 站点分类没写剧集时，用分集列表条数兜底：多条分集说明是剧集而非电影。 */
    private static boolean hasMultipleEpisodes(Vod vod) {
        if (vod == null) return false;
        try {
            for (Flag flag : vod.getFlags()) {
                if (flag == null || flag.getEpisodes() == null) continue;
                if (flag.getEpisodes().size() > 1) return true;
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    private static String resolveMediaType(String typeName, String remarks, String title, boolean multipleEpisodes) {
        String type = typeName == null ? "" : typeName.toLowerCase(Locale.ROOT);
        String titleLower = title == null ? "" : title.toLowerCase(Locale.ROOT);
        if (type.contains("电影") || type.contains("剧场版") || type.contains("短片") || titleLower.contains("剧场版")) return "movie";
        if (type.contains("剧") || type.contains("综艺") || type.contains("动漫") || type.contains("动画") || type.contains("番") || type.contains("show") || type.contains("series") || type.contains("tv")) return "tv";
        String remark = remarks == null ? "" : remarks;
        if (remark.contains("更新至") || (remark.contains("全") && remark.contains("集")) || remark.matches(".*第\\s*\\d+\\s*集.*")) return "tv";
        if (multipleEpisodes) return "tv";
        return "movie";
    }
}
