package com.fongmi.android.tv.metadata;

import androidx.annotation.Nullable;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import com.fongmi.android.tv.log.AppLog;

/** 标题归一化与匹配评分。 */
final class TitleMatcher {

    private static final String TAG = "TitleMatcher";

    static final double MATCH_THRESHOLD = 52.0;
    /** 标题相似度准入下限：低于该值且无索引命中标记的候选不得仅靠元数据加分跨过门槛。 */
    static final double TITLE_SIMILARITY_FLOOR = 0.55;

    private static final Pattern SEASON_CN = Pattern.compile("第\\s*([0-9]+|[一二三四五六七八九十百零两]+)\\s*季");
    private static final Pattern SEASON_EN = Pattern.compile("(?i)season\\s*(\\d{1,2})");
    private static final Pattern SEASON_SHORT = Pattern.compile("(?i)(?:^|[^a-z0-9])s(\\d{1,2})(?:e\\d{1,3})?(?:[^a-z0-9]|$)");

    private TitleMatcher() {
    }

    /** 从标题或备注里解析季号，支持「第8季 / 第八季 / Season 8 / S08」；无季号返回 0。 */
    static int parseSeason(String text) {
        if (text == null || text.isEmpty()) return 0;
        Matcher matcher = SEASON_CN.matcher(text);
        if (matcher.find()) return cnNumber(matcher.group(1));
        matcher = SEASON_EN.matcher(text);
        if (matcher.find()) return parseNumber(matcher.group(1));
        matcher = SEASON_SHORT.matcher(text);
        if (matcher.find()) return parseNumber(matcher.group(1));
        return 0;
    }

    private static int parseNumber(String text) {
        try {
            return Integer.parseInt(text);
        } catch (Exception e) {
            AppLog.w(TAG, "解析标题中的季集数字失败: " + text, e);
            return 0;
        }
    }

    /** 中英文数字通吃：纯数字直接取，中文数字按「十/百」位累加；解析不出返回 0。 */
    static int cnNumber(String text) {
        String value = text == null ? "" : text.trim();
        if (value.isEmpty()) return 0;
        if (value.matches("[0-9]+")) return parseNumber(value);
        int result = 0;
        int current = 0;
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            int digit = cnDigit(c);
            if (digit >= 0) {
                current = digit;
            } else if (c == '\u5341') {
                result += (current == 0 ? 1 : current) * 10;
                current = 0;
            } else if (c == '\u767e') {
                result += (current == 0 ? 1 : current) * 100;
                current = 0;
            }
        }
        return result + current;
    }

    private static int cnDigit(char c) {
        return switch (c) {
            case '\u96f6' -> 0;
            case '\u4e00' -> 1;
            case '\u4e8c', '\u4e24' -> 2;
            case '\u4e09' -> 3;
            case '\u56db' -> 4;
            case '\u4e94' -> 5;
            case '\u516d' -> 6;
            case '\u4e03' -> 7;
            case '\u516b' -> 8;
            case '\u4e5d' -> 9;
            default -> -1;
        };
    }

    static String clean(String raw) {
        String text = toSimplified(raw);
        if (text.isEmpty()) return "";
        text = Normalizer.normalize(text, Normalizer.Form.NFKC);
        text = text.replaceAll("[\\[【(（][^\\]】)）]{0,40}[\\]】)）]", " ");
        text = text.replaceAll("(?i)第\\s*[0-9一二三四五六七八九十百零两]+\\s*[季集部期话]", " ");
        text = text.replaceAll("(?i)(season|series)\\s*\\d+", " ");
        text = text.replaceAll("(?i)\\b(?:s\\d{1,2}(?:e\\d{1,3})?|ep?\\d{1,3})\\b", " ");
        // 中文字幕排在「中字」之前，避免只剥掉短的词后残留单字
        text = text.replaceAll("(?:中文字幕|中字|双语字幕|繁体|简体|国语|粤语|日语|英语|全集|完结|更新至\\d+集?|高清|超清|蓝光|未删减|完整版)", " ");
        // 拉丁缩写必须落在词边界上，否则会把 The Witcher、Watchmen 这类单词从中间切开
        text = text.replaceAll("(?i)\\b(?:1080p|720p|480p|2160p|hd|bd|4k|8k|tc|ts)\\b", " ");
        text = text.replaceAll("\\s+", " ").trim();
        return text.isEmpty() ? toSimplified(raw).trim() : text;
    }

    static String normalize(String raw) {
        String text = clean(raw);
        if (text.isEmpty()) return "";
        text = stripCombiningMarks(text);
        text = text.toLowerCase(Locale.ROOT);
        text = text.replaceAll("[^\\p{L}\\p{N}]+", "");
        return text;
    }

    /** 先 NFD 分解剔除组合音标再 NFC 合成，使 Pokémon 与 Pokemon 等价，同时保留韩文音节。 */
    private static String stripCombiningMarks(String text) {
        String decomposed = Normalizer.normalize(text, Normalizer.Form.NFD);
        StringBuilder builder = new StringBuilder(decomposed.length());
        for (int i = 0; i < decomposed.length(); ) {
            int codePoint = decomposed.codePointAt(i);
            int type = Character.getType(codePoint);
            if (type != Character.NON_SPACING_MARK && type != Character.COMBINING_SPACING_MARK && type != Character.ENCLOSING_MARK) {
                builder.appendCodePoint(codePoint);
            }
            i += Character.charCount(codePoint);
        }
        return Normalizer.normalize(builder.toString(), Normalizer.Form.NFC);
    }

    static String searchTitle(String raw) {
        String cleaned = clean(raw);
        if (!cleaned.isEmpty()) return cleaned;
        String simplified = toSimplified(raw);
        return simplified.trim().isEmpty() ? "" : simplified.trim();
    }

    static String toSimplified(String raw) {
        if (raw == null) return "";
        try {
            return com.github.catvod.utils.Trans.t2s(false, raw);
        } catch (Exception e) {
            AppLog.w(TAG, "标题繁转简失败，沿用原文", e);
            return raw;
        }
    }

    /** 文本是否包含基本汉字区字符，译名方向与 Wikidata 搜索语言共用。 */
    static boolean containsCjk(String text) {
        if (text == null) return false;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c >= 0x4E00 && c <= 0x9FFF) return true;
        }
        return false;
    }

    static int parseYear(String text) {
        if (text == null) return 0;
        String value = text.trim();
        for (int i = 0; i + 4 <= value.length(); i++) {
            char c = value.charAt(i);
            if (c < '0' || c > '9') continue;
            if (i + 4 > value.length()) break;
            boolean digits = true;
            for (int j = i + 1; j < i + 4; j++) if (value.charAt(j) < '0' || value.charAt(j) > '9') digits = false;
            if (!digits) continue;
            int year = Integer.parseInt(value.substring(i, i + 4));
            if (year >= 1900 && year <= 2100) return year;
        }
        return 0;
    }

    static String regionKey(String area) {
        if (area == null) return "";
        String value = area.trim().toLowerCase(Locale.ROOT);
        if (value.isEmpty()) return "";
        if (value.contains("香港") || value.contains("港") || value.equals("hk") || value.contains("hong kong")) return "HK";
        if (value.contains("台湾") || value.contains("台") || value.equals("tw") || value.contains("taiwan")) return "TW";
        if (value.contains("大陆") || value.contains("国产") || value.contains("内地") || value.contains("中国") || value.equals("cn") || value.equals("china") || value.equals("people's republic of china")) return "CN";
        if (value.contains("美国") || value.contains("美剧") || value.equals("us") || value.equals("usa") || value.contains("united states")) return "US";
        if (value.contains("日本") || value.contains("日剧") || value.contains("日影") || value.equals("jp") || value.contains("japan")) return "JP";
        if (value.contains("韩国") || value.contains("韩剧") || value.contains("韩影") || value.equals("kr") || value.contains("korea")) return "KR";
        if (value.contains("英国") || value.contains("英剧") || value.equals("gb") || value.equals("uk") || value.contains("united kingdom")) return "GB";
        if (value.contains("法国") || value.equals("fr") || value.contains("france")) return "FR";
        if (value.contains("德国") || value.equals("de") || value.contains("germany")) return "DE";
        if (value.contains("泰国") || value.equals("th") || value.contains("thailand")) return "TH";
        if (value.contains("印度") || value.equals("in") || value.contains("india")) return "IN";
        if (value.contains("俄罗斯") || value.equals("ru") || value.contains("russia")) return "RU";
        if (value.contains("加拿大") || value.equals("ca") || value.contains("canada")) return "CA";
        if (value.contains("澳大利亚") || value.equals("au") || value.contains("australia")) return "AU";
        if (value.contains("西班牙") || value.equals("es") || value.contains("spain")) return "ES";
        if (value.contains("意大利") || value.equals("it") || value.contains("italy")) return "IT";
        if (value.contains("新加坡") || value.equals("sg") || value.contains("singapore")) return "SG";
        if (value.contains("马来西亚") || value.equals("my") || value.contains("malaysia")) return "MY";
        return value;
    }

    /** 国家/地区名归一化：同时接受 ISO 两位码与英文全称，输出中文地区名。 */
    static String countryName(String value) {
        if (value == null) return "";
        String text = value.trim();
        if (text.isEmpty()) return "";
        String lower = text.toLowerCase(Locale.ROOT);
        switch (lower) {
            case "united states", "united states of america", "usa", "us":
                return "美国";
            case "united kingdom", "uk", "great britain", "gb":
                return "英国";
            case "china", "people's republic of china", "cn":
                return "中国大陆";
            case "hong kong", "hk":
                return "中国香港";
            case "taiwan", "tw":
                return "中国台湾";
            case "japan", "jp":
                return "日本";
            case "south korea", "korea", "kr":
                return "韩国";
            case "france", "fr":
                return "法国";
            case "germany", "de":
                return "德国";
            case "italy", "it":
                return "意大利";
            case "spain", "es":
                return "西班牙";
            case "canada", "ca":
                return "加拿大";
            case "australia", "au":
                return "澳大利亚";
            case "india", "in":
                return "印度";
            case "thailand", "th":
                return "泰国";
            case "russia", "ru":
                return "俄罗斯";
            case "new zealand", "nz":
                return "新西兰";
            case "singapore", "sg":
                return "新加坡";
            case "malaysia", "my":
                return "马来西亚";
            case "ireland":
                return "爱尔兰";
            case "mexico":
                return "墨西哥";
            case "brazil":
                return "巴西";
            case "sweden":
                return "瑞典";
            case "denmark":
                return "丹麦";
            case "norway":
                return "挪威";
            case "finland":
                return "芬兰";
            case "netherlands":
                return "荷兰";
            case "belgium":
                return "比利时";
            case "switzerland":
                return "瑞士";
            case "poland":
                return "波兰";
            case "turkey":
                return "土耳其";
            case "argentina":
                return "阿根廷";
            default:
                return text;
        }
    }

    /** 标题可信度：主标题与别名分别对照候选标题、原名的最高归一化相似度，口径与计分相同。 */
    static double titleSimilarity(VodQuery query, String candidateTitle, String candidateOriginalTitle) {
        String queryNorm = query == null ? "" : query.normalizedTitle;
        double titleSim = similarity(queryNorm, normalize(candidateTitle));
        if (candidateOriginalTitle != null && !candidateOriginalTitle.isEmpty()) titleSim = Math.max(titleSim, similarity(queryNorm, normalize(candidateOriginalTitle)));
        if (query != null && query.aliasNormalized != null && !query.aliasNormalized.isEmpty()) {
            titleSim = Math.max(titleSim, similarity(query.aliasNormalized, normalize(candidateTitle)));
            if (candidateOriginalTitle != null && !candidateOriginalTitle.isEmpty()) titleSim = Math.max(titleSim, similarity(query.aliasNormalized, normalize(candidateOriginalTitle)));
        }
        return titleSim;
    }

    static double score(VodQuery query, String candidateTitle, String candidateOriginalTitle, int candidateYear, String candidateMediaType, String candidateArea) {
        double titleSim = titleSimilarity(query, candidateTitle, candidateOriginalTitle);
        double score = titleSim * 100.0;

        // 分季条目：季号相同加分，不同重罚；有季号的查询优先命中带季号的条目
        int candidateSeason = parseSeason(candidateTitle);
        if (query.season > 0) {
            if (candidateSeason > 0) score += candidateSeason == query.season ? 10 : -30;
            else score -= 4;
        } else if (candidateSeason > 0) {
            score -= 2;
        }

        if (query.year > 0 && candidateYear > 0) {
            int diff = Math.abs(query.year - candidateYear);
            if (diff == 0) score += 8;
            else if (diff == 1) score += 2;
            else score -= Math.min(42, (diff - 1) * 7);
        }

        if (candidateMediaType != null && !candidateMediaType.isEmpty()) score += candidateMediaType.equals(query.mediaType) ? 6 : -6;

        String queryRegion = regionKey(query.area);
        String candidateRegion = regionKey(candidateArea);
        if (!queryRegion.isEmpty() && !candidateRegion.isEmpty()) score += queryRegion.equals(candidateRegion) ? 4 : -3;

        return score;
    }

    /** IMDb 解析链候选评分：标题/原名相似度取最高 × 100，再加类型与年份加减分；TVmaze 等无类型来源传空类型。 */
    static double lookupScore(String normalizedKeyword, String candidateTitle, String candidateOriginalTitle, int candidateYear, String candidateType, @Nullable String queryMediaType, int queryYear) {
        String normalized = normalizedKeyword == null ? "" : normalizedKeyword;
        double titleSim = similarity(normalized, normalize(candidateTitle));
        if (candidateOriginalTitle != null && !candidateOriginalTitle.isEmpty()) {
            titleSim = Math.max(titleSim, similarity(normalized, normalize(candidateOriginalTitle)));
        }
        double score = titleSim * 100.0;
        if (queryMediaType != null && !queryMediaType.isEmpty() && candidateType != null && !candidateType.isEmpty()) {
            score += candidateType.equals(queryMediaType) ? 6 : -6;
        }
        if (queryYear > 0 && candidateYear > 0) {
            int diff = Math.abs(queryYear - candidateYear);
            if (diff == 0) score += 8;
            else if (diff == 1) score += 2;
            else score -= Math.min(42, (diff - 1) * 7);
        }
        return score;
    }

    static double similarity(String a, String b) {
        if (a == null || b == null) return 0;
        if (a.isEmpty() || b.isEmpty()) return 0;
        if (a.equals(b)) return 1.0;
        double dice = dice(a, b);
        if (a.length() > 1 && b.length() > 1 && (a.contains(b) || b.contains(a))) {
            double ratio = (double) Math.min(a.length(), b.length()) / (double) Math.max(a.length(), b.length());
            dice = Math.max(dice, Math.min(0.95, 0.65 + 0.3 * ratio));
        }
        return Math.max(0, Math.min(1, dice));
    }

    private static double dice(String a, String b) {
        if (a.length() < 2 || b.length() < 2) return charOverlap(a, b);
        Map<String, Integer> grams = new HashMap<>();
        for (int i = 0; i + 1 < a.length(); i++) grams.merge(a.substring(i, i + 2), 1, Integer::sum);
        int total = a.length() - 1 + b.length() - 1;
        int intersection = 0;
        for (int i = 0; i + 1 < b.length(); i++) {
            String gram = b.substring(i, i + 2);
            Integer count = grams.get(gram);
            if (count != null && count > 0) {
                intersection++;
                grams.put(gram, count - 1);
            }
        }
        return total <= 0 ? 0 : (2.0 * intersection) / total;
    }

    private static double charOverlap(String a, String b) {
        List<Character> chars = new ArrayList<>();
        for (int i = 0; i < a.length(); i++) chars.add(a.charAt(i));
        int hit = 0;
        for (int i = 0; i < b.length(); i++) {
            Character c = b.charAt(i);
            if (chars.remove(c)) hit++;
        }
        int total = a.length() + b.length();
        return total <= 0 ? 0 : (2.0 * hit) / total;
    }
}
