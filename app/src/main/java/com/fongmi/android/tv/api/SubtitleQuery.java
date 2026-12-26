package com.fongmi.android.tv.api;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

public record SubtitleQuery(String title, String season, String episode) {

    private static final Pattern EPISODE = Pattern.compile("(?i)^(.+?)[ ._-]+S([0-9]{1,2})[ ._-]*E([0-9]{1,3})(?:\\b|_)");

    /** 去掉片名中的季号与集号，供分季分集输入框与搜索关键词使用。 */
    public static String cleanTitle(String keyword) {
        return com.fongmi.android.tv.metadata.MediaIdentity.cleanTitle(keyword);
    }

    static SubtitleQuery from(String keyword) {
        String text = keyword == null ? "" : keyword.trim();
        Matcher match = EPISODE.matcher(text);
        if (!match.find()) return new SubtitleQuery(cleanTitle(text), "", "");
        return new SubtitleQuery(cleanTitle(match.group(1)), number(match.group(2)), number(match.group(3)));
    }

    /** 由片名与季/集输入构造查询；季留空而集非空时默认第 1 季，只填季不填集视为无效。 */
    public static SubtitleQuery from(String keyword, String season, String episode) {
        SubtitleQuery query = from(keyword);
        String seasonText = season == null ? "" : season.trim();
        String episodeText = episode == null ? "" : episode.trim();
        if (seasonText.isEmpty() && episodeText.isEmpty()) return query;
        if (episodeText.isEmpty()) throw new IllegalArgumentException();
        String seasonValue = seasonText.isEmpty() ? (query.isEpisode() ? query.season() : "1") : number(seasonText);
        return new SubtitleQuery(query.title(), seasonValue, number(episodeText));
    }

    boolean isEpisode() {
        return !season.isEmpty();
    }

    boolean matchesEpisode(String release) {
        Matcher match = EPISODE.matcher(release);
        return match.find() && season.equals(number(match.group(2))) && episode.equals(number(match.group(3)));
    }

    private static String number(String value) {
        return String.valueOf(Integer.parseInt(value));
    }
}
