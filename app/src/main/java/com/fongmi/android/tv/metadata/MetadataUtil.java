package com.fongmi.android.tv.metadata;

import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import com.fongmi.android.tv.log.AppLog;

/** 影视资料各来源共用的小工具：文本判断与数值解析口径集中在此，避免各 Provider 复制。 */
final class MetadataUtil {

    private static final String TAG = "MetadataUtil";
    private static final Pattern IMDB_PATTERN = Pattern.compile("(?i)(?<![a-z0-9])tt\\d{6,10}(?![a-z0-9])");
    private static final Pattern IMDB_EXACT = Pattern.compile("(?i)^tt\\d{6,10}$");

    private MetadataUtil() {
    }

    /** 去空白后加入集合；值本身不做去重，去重由调用方所用集合类型决定。 */
    static void addUnique(Collection<String> collection, String value) {
        if (value == null) return;
        String text = value.trim();
        if (!text.isEmpty()) collection.add(text);
    }

    /** 取开头连续数字：时长、集数等带单位字段共用；无数字或溢出返回 0。 */
    static int parseLeadingInt(String text) {
        if (text == null || text.isEmpty()) return 0;
        StringBuilder digits = new StringBuilder();
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c >= '0' && c <= '9') digits.append(c);
            else if (digits.length() > 0) break;
        }
        if (digits.length() == 0) return 0;
        try {
            return Integer.parseInt(digits.toString());
        } catch (Exception e) {
            AppLog.w(TAG, "解析前导数字失败: " + text, e);
            return 0;
        }
    }

    /** 拼接非空字符串列表，空值跳过，不含分隔符时返回空串。 */
    static String join(List<String> values, String separator) {
        if (values == null || values.isEmpty()) return "";
        StringBuilder builder = new StringBuilder();
        for (String value : values) {
            if (value == null || value.isEmpty()) continue;
            if (builder.length() > 0) builder.append(separator);
            builder.append(value);
        }
        return builder.toString();
    }

    /** 从标题、备注或站点编号中提取内嵌的 IMDb 编号。 */
    static String extractImdbId(String... texts) {
        if (texts == null) return "";
        for (String text : texts) {
            if (text == null || text.isEmpty()) continue;
            Matcher matcher = IMDB_PATTERN.matcher(text);
            if (matcher.find()) return matcher.group().toLowerCase(Locale.ROOT);
        }
        return "";
    }

    /** 校验并归一化 IMDb 编号，非法值返回空串。 */
    static String normalizeImdbId(String value) {
        if (value == null) return "";
        String id = value.trim().toLowerCase(Locale.ROOT);
        return IMDB_EXACT.matcher(id).matches() ? id : "";
    }

    /** 是否包含基本拉丁字母。 */
    static boolean containsLatin(String text) {
        if (text == null) return false;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if ((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z')) return true;
        }
        return false;
    }

    /** 是否包含韩文音节、日文假名或西里尔字母；TVmaze 非拉丁片名兜底与别名判断共用。 */
    static boolean hasHangulKana(String text) {
        if (text == null) return false;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c >= 0xAC00 && c <= 0xD7A3) return true;
            if (c >= 0x3040 && c <= 0x30FF) return true;
            if (c >= 0x0400 && c <= 0x04FF) return true;
        }
        return false;
    }

    /** 别名是否含有可检索的非汉字文字（拉丁、韩文、假名、西里尔、希腊、泰文）。 */
    static boolean hasAliasScript(String text) {
        if (text == null) return false;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if ((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z')) return true;
            if (c >= 0xAC00 && c <= 0xD7A3) return true;
            if (c >= 0x1100 && c <= 0x11FF) return true;
            if (c >= 0x3040 && c <= 0x30FF) return true;
            if (c >= 0x0400 && c <= 0x04FF) return true;
            if (c >= 0x0370 && c <= 0x03FF) return true;
            if (c >= 0x0E00 && c <= 0x0E7F) return true;
        }
        return false;
    }
}
