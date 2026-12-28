package com.fongmi.android.tv.metadata;

import android.util.Log;

import androidx.annotation.Nullable;

import com.fongmi.android.tv.api.config.VodConfig;
import com.fongmi.android.tv.bean.Flag;
import com.fongmi.android.tv.bean.Site;
import com.fongmi.android.tv.bean.Vod;

import java.util.Locale;

/** 由 Vod 提取的查询条件，不修改 Vod。 */
final class VodQuery {

    private static final String TAG = "VodQuery";

    final String title;
    final String normalizedTitle;
    final String searchTitle;
    final String typeName;
    final String area;
    final int year;
    final String mediaType;
    final boolean anime;
    final int season;
    /** 别名回退解析出的另一语言片名，仅在别名回退轮非空。 */
    final String alias;
    final String aliasNormalized;
    /** 显式标记本轮是否按别名关键词搜索，避免把仅带别名的普通查询当成别名命中。 */
    final boolean aliasSearch;
    final String imdbId;
    final String key;
    /** 调度器搜索键使用的命名空间，默认与 key 一致；面板会话使用独立前缀避免被条目默认取消误伤。 */
    final String searchKey;
    /** 站点条目身份（siteKey|vodId|cid），任一缺失为空；用于条目级锁定与映射绑定。 */
    final String itemKey;
    /** 类型名是否非空：区分完整 Vod 查询与历史记录弱查询。 */
    final boolean typeKnown;

    private VodQuery(String title, String typeName, String area, int year, String mediaType, boolean anime, int season, String alias, boolean aliasSearch, String imdbId, String itemKey, boolean typeKnown) {
        this(title, typeName, area, year, mediaType, anime, season, alias, aliasSearch, imdbId, itemKey, typeKnown, null);
    }

    private VodQuery(String title, String typeName, String area, int year, String mediaType, boolean anime, int season, String alias, boolean aliasSearch, String imdbId, String itemKey, boolean typeKnown, String searchKey) {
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
        this.aliasSearch = aliasSearch;
        this.imdbId = imdbId == null ? "" : imdbId.trim().toLowerCase(Locale.ROOT);
        this.key = mediaType + ":" + normalizedTitle + ":" + year + ":" + TitleMatcher.regionKey(area) + ":" + season;
        this.searchKey = searchKey == null || searchKey.isEmpty() ? this.key : searchKey;
        this.itemKey = itemKey == null ? "" : itemKey;
        this.typeKnown = typeKnown;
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
        String imdbId = MetadataUtil.extractImdbId(title, remarks, vod == null ? "" : vod.getId());
        if (imdbId.isEmpty() && vod != null) imdbId = MediaIdentity.of(vod).getImdbId();
        return new VodQuery(title, typeName, area, year, mediaType, anime, season, "", false, imdbId, itemKey(vod), !typeName.isEmpty());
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
        String imdbId = MetadataUtil.extractImdbId(text, remarks, vod == null ? "" : vod.getId());
        return new VodQuery(text, typeName, "", year, mediaType, anime, season, "", false, imdbId, itemKey(vod), !typeName.isEmpty());
    }

    /** 带上别名并标记为别名回退轮，供来源按别名关键词搜索与评分。 */
    VodQuery withAlias(String value) {
        String text = value == null ? "" : value.trim();
        if (text.isEmpty() || (aliasSearch && text.equals(alias))) return this;
        return new VodQuery(title, typeName, area, year, mediaType, anime, season, text, true, imdbId, itemKey, typeKnown, searchKey);
    }

    /** 换成本次命中的季号，供详情请求按季拉取。 */
    VodQuery withSeason(int value) {
        if (value <= 0 || value == season) return this;
        return new VodQuery(title, typeName, area, year, mediaType, anime, value, alias, aliasSearch, imdbId, itemKey, typeKnown, searchKey);
    }

    /** 换成本次命中的媒体类型，供弱查询命中剧集候选时使用正确详情端点。 */
    VodQuery withMediaType(@Nullable String value) {
        String type = value == null ? "" : value.trim().toLowerCase(Locale.ROOT);
        if (type.isEmpty() || type.equals(mediaType)) return this;
        return new VodQuery(title, typeName, area, year, type, anime, season, alias, aliasSearch, imdbId, itemKey, typeKnown, searchKey);
    }

    /** 带上预处理得到的 IMDb 编号，供依赖 IMDb 的 fetcher 直接请求详情。 */
    VodQuery withImdbId(String value) {
        String id = value == null ? "" : value.trim().toLowerCase(Locale.ROOT);
        if (id.isEmpty() || id.equals(imdbId)) return this;
        return new VodQuery(title, typeName, area, year, mediaType, anime, season, alias, aliasSearch, id, itemKey, typeKnown, searchKey);
    }

    /** 面板会话的独立搜索命名空间：缓存与诊断仍沿用原 key，仅调度键前缀隔离。 */
    VodQuery forSearchScope(String scope) {
        String prefix = scope == null || scope.isEmpty() ? "" : scope;
        return new VodQuery(title, typeName, area, year, mediaType, anime, season, alias, aliasSearch, imdbId, itemKey, typeKnown, prefix + key);
    }

    /** 主语言关键词：清洗后的片名，清洗为空时回退原始标题。 */
    String primaryKeyword() {
        return searchTitle.isEmpty() ? title : searchTitle;
    }

    /** 本轮实际搜索关键词：别名回退轮使用别名，否则使用主语言关键词。 */
    String searchKeyword() {
        return aliasSearch && !alias.isEmpty() ? alias : primaryKeyword();
    }

    boolean isAliasSearch() {
        return aliasSearch;
    }

    boolean isValid() {
        return !title.isEmpty() && !normalizedTitle.isEmpty();
    }

    /** 由站点键、条目 ID 与当前配置 ID 组成条目身份，任一缺失视为无条目身份。 */
    private static String itemKey(Vod vod) {
        if (vod == null) return "";
        Site site = vod.getSite();
        String siteKey = site == null ? "" : site.getKey();
        String vodId = vod.getId();
        int cid = VodConfig.getCid();
        if (siteKey.isEmpty() || vodId.isEmpty() || cid <= 0) return "";
        return siteKey + "|" + vodId + "|" + cid;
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
        } catch (Exception e) {
            Log.w(TAG, "读取分集列表判断媒体类型失败", e);
        }
        return false;
    }

    private static String resolveMediaType(String typeName, String remarks, String title, boolean multipleEpisodes) {
        String type = typeName == null ? "" : typeName.toLowerCase(Locale.ROOT).trim();
        String titleLower = title == null ? "" : title.toLowerCase(Locale.ROOT);
        // “剧情片/喜剧片/动作片”等电影分类包含“剧”或“片”，先判电影再判剧集，避免误归类
        if (type.contains("电影") || type.contains("剧场版") || type.contains("短片") || titleLower.contains("剧场版") || type.endsWith("片"))
            return "movie";
        if (type.contains("电视剧") || type.contains("连续剧") || type.contains("短剧") || type.contains("剧集") || type.endsWith("剧")
                || type.contains("综艺") || type.contains("动漫") || type.contains("动画") || type.contains("番")
                || type.contains("show") || type.contains("series") || type.contains("tv")) return "tv";
        String remark = remarks == null ? "" : remarks;
        if (remark.contains("更新至") || (remark.contains("全") && remark.contains("集")) || remark.matches(".*第\\s*\\d+\\s*集.*")) return "tv";
        if (multipleEpisodes) return "tv";
        return "movie";
    }
}
