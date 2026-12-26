package com.fongmi.android.tv.utils;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** 字幕条目名称清洗：去站点水印、还原分隔符并限制长度，保留字幕扩展名。 */
public final class SubtitleName {

    private static final Pattern EXTENSION = Pattern.compile("(?i)\\.(srt|ass|ssa|vtt|xml|ttml|dfxp|zip)$");
    private static final Pattern BRACKET_SITE = Pattern.compile("(?i)[\\[【(（]\\s*(?:www\\.)?[a-z0-9][a-z0-9-]*\\.[a-z]{2,}(?:\\.[a-z]{2})?[^\\]】)）]*[\\]】)）]");
    private static final Pattern SITE = Pattern.compile("(?i)(?<![a-z0-9])(?:www\\.)?[a-z0-9][a-z0-9-]*\\.(?:com|net|org|cn|info|xyz|top|vip|club|site)(?:\\.[a-z]{2})?(?![a-z0-9])");
    private static final Pattern SEPARATORS = Pattern.compile("[._]+");
    private static final Pattern SPACES = Pattern.compile("\\s+");
    private static final int MAX_LENGTH = 80;

    private SubtitleName() {
    }

    public static String clean(String raw) {
        if (raw == null) return "";
        String text = raw.trim();
        if (text.isEmpty()) return "";
        String extension = "";
        Matcher matcher = EXTENSION.matcher(text);
        if (matcher.find()) {
            extension = matcher.group();
            text = text.substring(0, matcher.start());
        }
        text = BRACKET_SITE.matcher(text).replaceAll(" ");
        text = SITE.matcher(text).replaceAll(" ");
        text = SEPARATORS.matcher(text).replaceAll(" ");
        text = text.replace('+', ' ');
        text = SPACES.matcher(text).replaceAll(" ");
        text = trimEdges(text);
        if (text.isEmpty()) return raw.trim();
        if (text.length() > MAX_LENGTH) text = text.substring(0, MAX_LENGTH).trim() + "…";
        return text + extension;
    }

    private static String trimEdges(String text) {
        int start = 0;
        int end = text.length();
        while (start < end && isEdge(text.charAt(start))) start++;
        while (end > start && isEdge(text.charAt(end - 1))) end--;
        return text.substring(start, end);
    }

    private static boolean isEdge(char c) {
        return c == '-' || c == '_' || c == '.' || c == ' ' || c == '|';
    }
}
