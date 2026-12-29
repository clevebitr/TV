package com.fongmi.android.tv.player.danmaku;

import android.graphics.Color;
import android.text.Html;
import android.text.TextUtils;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import master.flame.danmaku.danmaku.model.BaseDanmaku;
import master.flame.danmaku.danmaku.model.Duration;
import master.flame.danmaku.danmaku.model.IDanmakus;
import master.flame.danmaku.danmaku.model.SpecialDanmaku;
import master.flame.danmaku.danmaku.model.android.DanmakuFactory;
import master.flame.danmaku.danmaku.model.android.Danmakus;
import master.flame.danmaku.danmaku.parser.BaseDanmakuParser;
import master.flame.danmaku.danmaku.util.DanmakuUtils;

import com.fongmi.android.tv.log.AppLog;
import com.fongmi.android.tv.setting.DanmakuConfig;

/**
 * 将爬虫提供的弹幕文件转换为 DanmakuFlameMaster 数据。
 *
 * <p>支持 B 站 XML、旧版 {@code [p属性]文本} 文本行以及常见 JSON 对象数组；内置站点抓取不在本类职责内，
 * 展示类型开关在解析阶段过滤，因此切换类型显隐需要重建解析结果。
 */
public final class DanmakuParser extends BaseDanmakuParser {

    private static final String TAG = "TV-Danmaku";
    private static final Pattern XML_ITEM = Pattern.compile("<d\\s+p=\"([^\"]*)\"[^>]*>(.*?)</d>", Pattern.DOTALL);
    private static final Pattern TEXT_LINE = Pattern.compile("^\\[([^\\]]+)]\\s*(.*)$");
    private static final float DEFAULT_TEXT_SIZE_SP = 14f;

    private final String content;
    private final DanmakuConfig config;
    private final Duration scrollDuration;
    private final Duration fixedDuration;
    private volatile int parsedCount;

    public DanmakuParser(String content, DanmakuConfig config) {
        this.content = content == null ? "" : content;
        this.config = config;
        this.scrollDuration = new Duration(config.durationMs);
        this.fixedDuration = new Duration(config.fixedDurationMs);
    }

    public void updateDurations(long scrollMs, long fixedMs) {
        scrollDuration.setValue(scrollMs);
        fixedDuration.setValue(fixedMs);
    }

    @Override
    protected IDanmakus parse() {
        Danmakus result = new Danmakus(IDanmakus.ST_BY_TIME, false, mContext.getBaseComparator());
        try {
            List<Entry> entries = parseContent(content);
            AppLog.i(TAG, "parse contentLength=" + content.length() + " entries=" + entries.size());
            for (Entry entry : entries) {
                BaseDanmaku item = createDanmaku(entry);
                if (item == null) continue;
                item.setTimer(mTimer);
                item.flags = mContext.mGlobalFlagValues;
                Object lock = result.obtainSynchronizer();
                synchronized (lock) {
                    result.addItem(item);
                }
                parsedCount++;
            }
            AppLog.i(TAG, "parse items=" + parsedCount);
        } catch (Exception e) {
            AppLog.w(TAG, "parse failed", e);
        }
        return result;
    }

    public int getParsedCount() {
        return parsedCount;
    }

    private BaseDanmaku createDanmaku(Entry entry) {
        if (entry.text.isEmpty() || !isVisible(entry)) return null;
        if (entry.mode == 7) return createPositioned(entry);
        int type = mapType(entry.mode);
        if (type < 0) return null;
        BaseDanmaku item = mContext.mDanmakuFactory.createDanmaku(type, mContext);
        if (item == null) return null;
        item.duration = (type == BaseDanmaku.TYPE_FIX_TOP || type == BaseDanmaku.TYPE_FIX_BOTTOM) ? fixedDuration : scrollDuration;
        item.setTime(entry.timeMs);
        item.textSize = textSizePx(entry.fontSize);
        item.textColor = 0xFF000000 | entry.color;
        item.textShadowColor = (entry.color & 0xFFFFFF) == 0 ? Color.WHITE : Color.BLACK;
        DanmakuUtils.fillText(item, entry.text);
        return item;
    }

    private BaseDanmaku createPositioned(Entry entry) {
        if (!config.showPositioned) return null;
        try {
            JSONArray array = new JSONArray(entry.text);
            if (array.length() < 5) return null;
            String text = array.optString(4, "");
            if (TextUtils.isEmpty(text)) return null;
            BaseDanmaku item = mContext.mDanmakuFactory.createDanmaku(BaseDanmaku.TYPE_SPECIAL, mContext);
            if (!(item instanceof SpecialDanmaku)) return null;
            item.setTime(entry.timeMs);
            item.textSize = textSizePx(entry.fontSize);
            item.textColor = 0xFF000000 | entry.color;
            item.textShadowColor = (entry.color & 0xFFFFFF) == 0 ? Color.WHITE : Color.BLACK;
            DanmakuUtils.fillText(item, text);
            float beginX = normalize(array.optDouble(0, 0), DanmakuFactory.BILI_PLAYER_WIDTH);
            float beginY = normalize(array.optDouble(1, 0), DanmakuFactory.BILI_PLAYER_HEIGHT);
            float endX = beginX;
            float endY = beginY;
            long translationDuration = Math.max(0L, (long) (array.optDouble(3, 0) * 1000));
            long delay = 0L;
            int beginAlpha = 255;
            int endAlpha = 255;
            String alpha = array.optString(2, "");
            if (!alpha.isEmpty()) {
                String[] parts = alpha.split("-");
                beginAlpha = Math.round(255 * parseFloat(parts[0], 1f));
                endAlpha = parts.length > 1 ? Math.round(255 * parseFloat(parts[1], 1f)) : beginAlpha;
            }
            if (array.length() >= 8) {
                endX = normalize(array.optDouble(7, beginX), DanmakuFactory.BILI_PLAYER_WIDTH);
                endY = normalize(array.optDouble(8, beginY), DanmakuFactory.BILI_PLAYER_HEIGHT);
            }
            if (array.length() >= 10 && !array.optString(9).isEmpty()) translationDuration = array.optLong(9, translationDuration);
            if (array.length() >= 11 && !array.optString(10).isEmpty()) delay = (long) array.optDouble(10, 0);
            float scaleX = mDispWidth > 0 ? mDispWidth / DanmakuFactory.BILI_PLAYER_WIDTH : 1f;
            float scaleY = mDispHeight > 0 ? mDispHeight / DanmakuFactory.BILI_PLAYER_HEIGHT : 1f;
            mContext.mDanmakuFactory.fillTranslationData(item, beginX, beginY, endX, endY, translationDuration, delay, scaleX, scaleY);
            mContext.mDanmakuFactory.fillAlphaData(item, beginAlpha, endAlpha, translationDuration);
            return item;
        } catch (Exception ignored) {
            return null;
        }
    }

    private float textSizePx(int fontSize) {
        float sp;
        if (fontSize <= 18) sp = 12f;
        else if (fontSize >= 36) sp = 18f;
        else sp = DEFAULT_TEXT_SIZE_SP;
        float density = mDispDensity > 0 ? mDispDensity : 1f;
        return sp * density;
    }

    private float normalize(double value, double reference) {
        if (value <= 0) return 0f;
        if (value <= 1d) return (float) (value * reference);
        return (float) value;
    }

    private boolean isVisible(Entry entry) {
        if (entry.pool == 1 && !config.showSubtitle) return false;
        if (entry.pool == 2 && !config.showSpecial) return false;
        if (entry.mode == 7) return config.showPositioned;
        int type = mapType(entry.mode);
        if (type == BaseDanmaku.TYPE_SCROLL_RL) return config.showScroll;
        if (type == BaseDanmaku.TYPE_FIX_TOP) return config.showTop;
        if (type == BaseDanmaku.TYPE_FIX_BOTTOM) return config.showBottom;
        if (type == BaseDanmaku.TYPE_SCROLL_LR) return config.showReverse;
        return false;
    }

    private static int mapType(int mode) {
        return switch (mode) {
            case 1, 2, 3 -> BaseDanmaku.TYPE_SCROLL_RL;
            case 4 -> BaseDanmaku.TYPE_FIX_BOTTOM;
            case 5 -> BaseDanmaku.TYPE_FIX_TOP;
            case 6 -> BaseDanmaku.TYPE_SCROLL_LR;
            default -> -1;
        };
    }

    static List<Entry> parseContent(String content) {
        List<Entry> entries = new ArrayList<>();
        if (content.startsWith("\uFEFF")) content = content.substring(1);
        String trimmed = content.trim();
        if (trimmed.isEmpty()) return entries;
        if (trimmed.startsWith("<") && trimmed.contains("<d")) {
            Matcher matcher = XML_ITEM.matcher(content);
            while (matcher.find()) addEntry(entries, matcher.group(1), decodeEntities(matcher.group(2)));
        } else if (trimmed.startsWith("{") || trimmed.startsWith("[")) {
            parseJson(entries, trimmed);
        }
        if (!entries.isEmpty()) return entries;
        for (String line : content.split("\\r?\\n")) {
            Matcher matcher = TEXT_LINE.matcher(line.trim());
            if (matcher.find()) addEntry(entries, matcher.group(1), matcher.group(2));
        }
        return entries;
    }

    private static void addEntry(List<Entry> entries, String attr, String text) {
        if (attr == null || text == null || text.isEmpty()) return;
        String[] values = attr.split(",");
        if (values.length < 4) return;
        try {
            long timeMs = (long) (Float.parseFloat(values[0].trim()) * 1000f);
            int mode = Integer.parseInt(values[1].trim());
            int fontSize = Integer.parseInt(values[2].trim());
            long color = Long.parseLong(values[3].trim());
            int pool = 0;
            if (values.length >= 6) {
                int candidate = parseInteger(values[5].trim(), 0);
                if (candidate == 1 || candidate == 2) pool = candidate;
            }
            entries.add(new Entry(timeMs, mode, fontSize, (int) (color & 0xFFFFFFL), pool, text.trim()));
        } catch (NumberFormatException ignored) {
        }
    }

    private static void parseJson(List<Entry> entries, String content) {
        try {
            JSONArray array = null;
            if (content.startsWith("[")) {
                array = new JSONArray(content);
            } else {
                JSONObject root = new JSONObject(content);
                array = firstArray(root, "comments", "danmaku", "items", "barrage_list", "list", "result", "data");
                if (array == null) {
                    JSONObject data = root.optJSONObject("data");
                    if (data != null) array = firstArray(data, "items", "result", "comments", "list", "barrage_list");
                }
            }
            if (array == null) return;
            for (int i = 0; i < array.length(); i++) {
                JSONObject object = array.optJSONObject(i);
                if (object == null) continue;
                String text = firstString(object, "content", "text", "textContent", "body");
                if (TextUtils.isEmpty(text)) continue;
                long time = Math.round(firstDouble(object, 0, "time_offset", "timeMs", "time", "playat", "progress"));
                int mode = (int) firstDouble(object, 1, "type", "mode");
                int fontSize = (int) firstDouble(object, 25, "fontSize", "size");
                int color = parseColor(object);
                entries.add(new Entry(time, mode, fontSize, color, 0, text));
            }
        } catch (Exception e) {
            AppLog.w(TAG, "parse json danmaku failed", e);
        }
    }

    private static JSONArray firstArray(JSONObject object, String... keys) {
        for (String key : keys) {
            JSONArray array = object.optJSONArray(key);
            if (array != null) return array;
        }
        return null;
    }

    private static String firstString(JSONObject object, String... keys) {
        for (String key : keys) {
            String value = object.optString(key, "");
            if (!value.isEmpty()) return value;
        }
        return "";
    }

    private static double firstDouble(JSONObject object, double fallback, String... keys) {
        for (String key : keys) {
            if (!object.has(key)) continue;
            double value = toDouble(object.opt(key), Double.NaN);
            if (!Double.isNaN(value)) return value;
        }
        return fallback;
    }

    private static double toDouble(Object value, double fallback) {
        if (value instanceof Number number) return number.doubleValue();
        if (value instanceof String text) {
            try {
                return Double.parseDouble(text.trim());
            } catch (NumberFormatException ignored) {
            }
        }
        return fallback;
    }

    private static int parseColor(JSONObject object) {
        int color = parseColorValue(object.opt("color"));
        if (color >= 0) return color;
        JSONObject style = optObject(object.opt("content_style"));
        if (style != null) {
            int styleColor = parseColorValue(style.opt("color"));
            if (styleColor >= 0) return styleColor;
            int gradient = firstGradientColor(style.optJSONArray("gradient_colors"));
            if (gradient >= 0) return gradient;
        }
        JSONObject properties = optObject(object.opt("propertis"));
        if (properties != null) {
            int propertyColor = parseColorValue(properties.opt("color"));
            if (propertyColor >= 0) return propertyColor;
            int gradient = firstGradientColor(properties.optJSONArray("gradientColors"));
            if (gradient >= 0) return gradient;
        }
        JSONObject v2Color = optObject(object.opt("v2_color"));
        if (v2Color != null) {
            int left = packRgb(optObject(v2Color.opt("color_left")));
            int right = packRgb(optObject(v2Color.opt("color_right")));
            if (left >= 0 && right >= 0) return averageRgb(left, right);
            if (left >= 0) return left;
        }
        int directColor = parseColorValue(object.opt("color_left"));
        if (directColor >= 0) return directColor;
        return 0xFFFFFF;
    }

    private static JSONObject optObject(Object value) {
        if (value instanceof JSONObject object) return object;
        if (value instanceof String text && text.trim().startsWith("{")) {
            try {
                return new JSONObject(text.trim());
            } catch (Exception ignored) {
            }
        }
        return null;
    }

    private static int parseColorValue(Object value) {
        if (value instanceof Number number) return number.intValue() & 0xFFFFFF;
        if (value instanceof String text) {
            String clean = text.trim();
            if (clean.isEmpty()) return -1;
            boolean hasHash = clean.startsWith("#");
            if (hasHash) clean = clean.substring(1);
            try {
                long parsed = (hasHash || clean.matches(".*[a-fA-F].*")) ? Long.parseLong(clean, 16) : Long.parseLong(clean);
                return (int) (parsed & 0xFFFFFFL);
            } catch (NumberFormatException ignored) {
                try {
                    return (int) (Long.parseLong(clean, 16) & 0xFFFFFFL);
                } catch (NumberFormatException ignoredAgain) {
                    return -1;
                }
            }
        }
        return -1;
    }

    private static int firstGradientColor(JSONArray array) {
        if (array == null || array.length() == 0) return -1;
        return parseColorValue(array.opt(0));
    }

    private static int packRgb(JSONObject object) {
        if (object == null) return -1;
        int r = Math.clamp(Math.round((float) toDouble(object.opt("r"), 255)), 0, 255);
        int g = Math.clamp(Math.round((float) toDouble(object.opt("g"), 255)), 0, 255);
        int b = Math.clamp(Math.round((float) toDouble(object.opt("b"), 255)), 0, 255);
        return (r << 16) | (g << 8) | b;
    }

    private static int averageRgb(int first, int second) {
        int r = (((first >> 16) & 0xFF) + ((second >> 16) & 0xFF) + 1) / 2;
        int g = (((first >> 8) & 0xFF) + ((second >> 8) & 0xFF) + 1) / 2;
        int b = ((first & 0xFF) + (second & 0xFF) + 1) / 2;
        return (r << 16) | (g << 8) | b;
    }

    private static String decodeEntities(String text) {
        if (text.indexOf('&') < 0) return text;
        return Html.fromHtml(text, Html.FROM_HTML_MODE_LEGACY).toString();
    }

    private static int parseInteger(String value, int fallback) {
        try {
            return Integer.parseInt(value);
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    private static float parseFloat(String value, float fallback) {
        try {
            return Float.parseFloat(value);
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    public static Immediate parseImmediate(String raw) {
        if (raw == null) return null;
        String value = raw.replace('\r', ' ').replace('\n', ' ').trim();
        if (value.isEmpty()) return null;
        int mode = 1;
        int fontSize = 25;
        long color = 0xFFFFFFL;
        String text = value;
        Matcher matcher = TEXT_LINE.matcher(value);
        if (matcher.find()) {
            String[] values = matcher.group(1).split(",");
            if (values.length >= 4) {
                try {
                    int parsedMode = Integer.parseInt(values[1].trim());
                    int parsedFontSize = Integer.parseInt(values[2].trim());
                    long parsedColor = Long.parseLong(values[3].trim()) & 0xFFFFFFL;
                    String parsedText = matcher.group(2).trim();
                    mode = parsedMode;
                    fontSize = parsedFontSize;
                    color = parsedColor;
                    text = parsedText;
                } catch (NumberFormatException ignored) {
                }
            }
        }
        if (text.isEmpty()) return null;
        float sp = fontSize <= 18 ? 12f : fontSize >= 36 ? 18f : DEFAULT_TEXT_SIZE_SP;
        return new Immediate(mode, sp, (int) color, text);
    }

    public record Immediate(int mode, float textSizeSp, int color, String text) {
    }

    record Entry(long timeMs, int mode, int fontSize, int color, int pool, String text) {
    }

    static String serializeEntries(List<Entry> entries) {
        StringBuilder builder = new StringBuilder();
        for (Entry entry : entries) {
            String text = entry.text() == null ? "" : entry.text().replace("\r", " ").replace("\n", " ").trim();
            if (text.isEmpty()) continue;
            builder.append('[')
                    .append(String.format(java.util.Locale.US, "%.3f", entry.timeMs() / 1000f)).append(',')
                    .append(entry.mode()).append(',')
                    .append(entry.fontSize()).append(',')
                    .append(entry.color()).append(']')
                    .append(text).append('\n');
        }
        return builder.toString();
    }
}
