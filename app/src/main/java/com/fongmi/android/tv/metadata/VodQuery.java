package com.fongmi.android.tv.metadata;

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
    final String key;

    private VodQuery(String title, String typeName, String area, int year, String mediaType, boolean anime) {
        this.title = title;
        this.normalizedTitle = TitleMatcher.normalize(title);
        this.searchTitle = TitleMatcher.searchTitle(title);
        this.typeName = typeName;
        this.area = area;
        this.year = year;
        this.mediaType = mediaType;
        this.anime = anime;
        this.key = mediaType + ":" + normalizedTitle + ":" + year + ":" + TitleMatcher.regionKey(area);
    }

    static VodQuery from(Vod vod) {
        String title = vod == null ? "" : vod.getName();
        String typeName = vod == null ? "" : vod.getTypeName();
        String area = vod == null ? "" : vod.getArea();
        String remarks = vod == null ? "" : vod.getRemarks();
        int year = TitleMatcher.parseYear(vod == null ? "" : vod.getYear());
        if (year == 0) year = TitleMatcher.parseYear(title);
        boolean anime = isAnime(typeName, title);
        String mediaType = resolveMediaType(typeName, remarks, title);
        return new VodQuery(title, typeName, area, year, mediaType, anime);
    }

    boolean isValid() {
        return !title.isEmpty() && !normalizedTitle.isEmpty();
    }

    private static boolean isAnime(String typeName, String title) {
        String text = (typeName + " " + title).toLowerCase(Locale.ROOT);
        return text.contains("动画") || text.contains("动漫") || text.contains("番剧") || text.contains("卡通") || text.contains("anime") || text.contains("animation");
    }

    private static String resolveMediaType(String typeName, String remarks, String title) {
        String type = typeName == null ? "" : typeName.toLowerCase(Locale.ROOT);
        String titleLower = title == null ? "" : title.toLowerCase(Locale.ROOT);
        if (type.contains("电影") || type.contains("剧场版") || type.contains("短片") || titleLower.contains("剧场版")) return "movie";
        if (type.contains("剧") || type.contains("综艺") || type.contains("动漫") || type.contains("动画") || type.contains("番") || type.contains("show") || type.contains("series") || type.contains("tv")) return "tv";
        String remark = remarks == null ? "" : remarks;
        if (remark.contains("更新至") || (remark.contains("全") && remark.contains("集")) || remark.matches(".*第\\s*\\d+\\s*集.*")) return "tv";
        return "movie";
    }
}
