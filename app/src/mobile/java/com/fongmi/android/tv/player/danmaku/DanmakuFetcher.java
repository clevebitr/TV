package com.fongmi.android.tv.player.danmaku;

import android.net.Uri;

import com.fongmi.android.tv.log.AppLog;
import com.github.catvod.net.OkHttp;
import com.github.catvod.utils.Crypto;
import com.github.catvod.utils.UriUtil;
import com.github.catvod.utils.Util;

import org.brotli.dec.BrotliInputStream;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.function.BooleanSupplier;
import java.util.regex.Pattern;

import okhttp3.Cookie;
import okhttp3.CookieJar;
import okhttp3.HttpUrl;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import okhttp3.ResponseBody;

/**
 * 将各视频平台页面链接转换为弹幕数据。
 *
 * <p>支持优酷、腾讯视频、哔哩哔哩、芒果 TV 与爱奇艺的视频页链接，按平台接口抓取弹幕后统一转成
 * 文本行交给 {@link DanmakuParser}；直链弹幕文件不走本类。
 */
// 平台接口均按分段返回，优酷结果还需解嵌套
// agents see: .agents/memories/codes/danmaku-DanmakuFetcher#优酷结果嵌套两层
final class DanmakuFetcher {

    private static final String TAG = "TV-Danmaku";
    private static final long MAX_BYTES = DanmakuPlayer.MAX_CONTENT_BYTES;
    // 平台接口按浏览器访问模拟，UA 版本需随平台反爬策略调整，不使用 App 版本号。
    private static final String UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/139.0.0.0 Safari/537.36";
    private static final MediaType FORM = MediaType.get("application/x-www-form-urlencoded");

    private static final Pattern YOUKU_PATH_VID = Pattern.compile("/id_([^./?#]+)(?:\\.html)?(?:[/?#]|$)");
    private static final Pattern YOUKU_QUERY_VID = Pattern.compile("[?&]vid=([^&#]+)");
    private static final Pattern YOUKU_SHOW_ID = Pattern.compile("[?&]s=([^&]+)");
    private static final String YOUKU_GUID = "NJnMGnrls3wCAXQaiNsMGIsY";
    private static final String YOUKU_SECRET = "MkmC9SoIw6xCkSKHhJ7b5D2r51kBiREr";
    private static final String YOUKU_TOKEN_NAME = "_m_h5_tk";
    private static final String YOUKU_TOKEN_URL = "https://acs.youku.com/h5/mtop.youku.favorite.query.isfavorite/1.0/?appKey=24679788";
    private static final String YOUKU_INFO_URL = "https://openapi.youku.com/v2/videos/show.json?client_id=53e6cc67237fc59a&video_id=";
    private static final String YOUKU_MESSAGE_FORMAT = "{\"ctime\": %d, \"ctype\": 10004, \"cver\": \"v1.0\", \"guid\": \"%s\", \"mat\": %d, \"mcount\": 1, \"pid\": 0, \"sver\": \"3.1.0\", \"vid\": \"%s\"}";
    private static final String YOUKU_DATA_FORMAT = "{\"pid\": 0, \"ctype\": 10004, \"sver\": \"3.1.0\", \"cver\": \"v1.0\", \"ctime\": %d, \"guid\": \"%s\", \"vid\": \"%s\", \"mat\": %d, \"mcount\": 1, \"type\": 1, \"msg\": \"%s\", \"sign\": \"%s\"}";
    private static final String YOUKU_API_FORMAT = "https://acs.youku.com/h5/mopen.youku.danmu.list/1.0/?jsv=2.7.0&appKey=24679788&t=%d&api=mopen.youku.danmu.list&v=1.0&type=originaljson&dataType=jsonp&timeout=20000&jsonpIncPrefix=utility&sign=%s";

    private static final Pattern QQ_VID_PATH = Pattern.compile("/([^/]+)\\.html");
    private static final Pattern QQ_VID_QUERY = Pattern.compile("[?&]vid=([^&]+)");
    private static final Pattern QQ_DURATION = Pattern.compile("\"duration\":\"(\\d+)\"");
    private static final String QQ_INFO_URL = "https://union.video.qq.com/fcgi-bin/data?otype=json&tid=1804&appid=20001238&appkey=6c03bbe9658448a4&union_platform=1&idlist=";
    private static final String QQ_SEGMENT_URL = "https://dm.video.qq.com/barrage/segment/%s/t/v1/%d/%d";

    private static final Pattern MGTV_URL = Pattern.compile("mgtv\\.com/b/(\\d+)/(\\d+)\\.html");
    private static final Pattern MGTV_NUXT = Pattern.compile("<script[^>]*>window\\.__NUXT__=([\\s\\S]{1,51200}?)</script>");
    private static final Pattern MGTV_DURATION = Pattern.compile("(\\d{1,2}:\\d{2}:\\d{2}|\\d+:\\d{2})");
    private static final String MGTV_CDN_URL = "https://galaxy.bz.mgtv.com/getctlbarrage?version=8.1.39&abroad=0&os=10.0&platform=0&deviceid=5408f92e-8772-4f65-a8ec-1699b6764bcb&vid=%s&cid=%s";
    private static final String MGTV_FALLBACK_URL = "https://galaxy.bz.mgtv.com/cdn/opbarrage?vid=%s&cid=%s&time=%d";

    private static final Pattern IQIYI_TVID = Pattern.compile("(?:\"tvId\"|\"tv_id\")\\s*:\\s*\"?(\\d{8,})\"?");
    private static final Pattern IQIYI_DURATION = Pattern.compile("\"videoDuration\"\\s*:\\s*\"?(\\d+)\"?");
    private static final String IQIYI_ACCELERATOR_URL = "https://mesh.if.iqiyi.com/player/lw/lwplay/accelerator.js?apiVer=3";
    private static final String IQIYI_SEGMENT_URL = "https://cmts.iqiyi.com/bullet/%s/%s/%s_60_%d_%s.br";

    private DanmakuFetcher() {
    }

    static boolean supports(String address) {
        String host = host(address);
        if (host.isEmpty()) return false;
        return host.endsWith(".youku.com")
                || host.equals("v.qq.com") || host.endsWith(".v.qq.com")
                || "www.bilibili.com".equals(host) || "m.bilibili.com".equals(host)
                || host.endsWith(".mgtv.com")
                || host.endsWith(".iqiyi.com");
    }

    static String fetch(String address, long durationMs, String tag, BooleanSupplier canceled) throws IOException {
        String host = host(address);
        if (host.isEmpty()) throw new IOException("Invalid danmaku source");
        OkHttpClient client = OkHttp.player();
        AppLog.i(TAG, "platform fetch host=" + host + " durationMs=" + durationMs);
        if (host.endsWith(".youku.com")) return requireEntries("youku", fetchYouku(address, client, durationMs, tag, canceled));
        if (host.equals("v.qq.com") || host.endsWith(".v.qq.com")) return requireEntries("qq", fetchQQ(address, client, durationMs, tag, canceled));
        if ("www.bilibili.com".equals(host) || "m.bilibili.com".equals(host)) return fetchBili(address, client, tag);
        if (host.endsWith(".mgtv.com")) return requireEntries("mgtv", fetchMGTV(address, client, durationMs, tag, canceled));
        if (host.endsWith(".iqiyi.com")) return requireEntries("iqiyi", fetchIQIYI(address, client, durationMs, tag, canceled));
        throw new IOException("Unsupported danmaku host: " + host);
    }

    private static String requireEntries(String platform, List<DanmakuParser.Entry> entries) throws IOException {
        AppLog.i(TAG, platform + " fetched entries=" + entries.size());
        if (entries.isEmpty()) throw new IOException("No danmaku fetched from " + platform);
        return DanmakuParser.serializeEntries(entries);
    }

    private static List<DanmakuParser.Entry> fetchYouku(String address, OkHttpClient baseClient, long durationMs, String tag, BooleanSupplier canceled) throws IOException {
        SessionCookieJar cookieJar = new SessionCookieJar();
        OkHttpClient client = baseClient.newBuilder().cookieJar(cookieJar).build();
        String vid = resolveYoukuVid(address, client, tag);
        double durationSec = durationMs / 1000.0;
        if (durationSec <= 0) {
            String info = fetchString(client, YOUKU_INFO_URL + vid, "https://www.youku.com", null, tag);
            try {
                durationSec = Double.parseDouble(new JSONObject(info).getString("duration"));
            } catch (JSONException | NumberFormatException e) {
                throw new IOException("Cannot parse Youku duration", e);
            }
        }
        String token = obtainYoukuToken(cookieJar, client, tag);
        int count = Math.max(1, (int) Math.ceil(durationSec / 60.0));
        AppLog.i(TAG, "youku vid=" + vid + " segments=" + count);
        List<DanmakuParser.Entry> entries = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            if (canceled.getAsBoolean()) break;
            try {
                String result = fetchYoukuSegment(vid, i, token, client, tag);
                if (result == null) continue;
                List<DanmakuParser.Entry> segment = DanmakuParser.parseContent(result);
                entries.addAll(segment);
                AppLog.i(TAG, "youku segment " + (i + 1) + "/" + count + " entries=" + segment.size());
            } catch (IOException e) {
                AppLog.w(TAG, "youku segment failed " + (i + 1) + "/" + count, e);
            }
        }
        return entries;
    }

    private static String resolveYoukuVid(String url, OkHttpClient client, String tag) throws IOException {
        if (YOUKU_SHOW_ID.matcher(url).find()) {
            String content = fetchString(client, url, "https://www.youku.com", null, tag);
            String vid = extractGroup(YOUKU_PATH_VID, content, true);
            if (vid == null) vid = extractGroup(YOUKU_QUERY_VID, content, true);
            if (vid != null) return vid;
        }
        String vid = extractGroup(YOUKU_PATH_VID, url, true);
        if (vid == null) vid = extractGroup(YOUKU_QUERY_VID, url, true);
        if (vid == null) throw new IOException("Cannot extract Youku vid: " + url);
        return vid;
    }

    private static String obtainYoukuToken(SessionCookieJar cookieJar, OkHttpClient client, String tag) throws IOException {
        fetchString(client, YOUKU_TOKEN_URL, null, null, tag);
        HttpUrl tokenUrl = new Request.Builder().url(YOUKU_TOKEN_URL).build().url();
        for (Cookie cookie : cookieJar.loadForRequest(tokenUrl)) {
            if (YOUKU_TOKEN_NAME.equals(cookie.name())) return cookie.value().split("_")[0];
        }
        throw new IOException("Cannot obtain Youku token cookie");
    }

    private static String fetchYoukuSegment(String vid, int segmentIndex, String token, OkHttpClient client, String tag) throws IOException {
        long timestamp = System.currentTimeMillis();
        String message = String.format(Locale.US, YOUKU_MESSAGE_FORMAT, timestamp, YOUKU_GUID, segmentIndex, vid);
        String encoded = Util.base64(message.getBytes(StandardCharsets.UTF_8));
        String dataSign = Crypto.md5(encoded + YOUKU_SECRET);
        String dataJson = String.format(Locale.US, YOUKU_DATA_FORMAT, timestamp, YOUKU_GUID, vid, segmentIndex, encoded, dataSign);
        String requestSign = Crypto.md5(token + "&" + timestamp + "&24679788&" + dataJson);
        String requestUrl = String.format(Locale.US, YOUKU_API_FORMAT, timestamp, requestSign);
        String response = postForm(client, requestUrl, "data=" + Uri.encode(dataJson), "https://v.youku.com", tag);
        String result;
        try {
            result = new JSONObject(response).getJSONObject("data").getString("result");
        } catch (JSONException e) {
            throw new IOException("Unexpected Youku danmaku response", e);
        }
        try {
            if (new JSONObject(result).optInt("code", -1) != 1) return null;
        } catch (JSONException e) {
            AppLog.w(TAG, "parse Youku segment code failed", e);
        }
        return result;
    }

    private static List<DanmakuParser.Entry> fetchQQ(String address, OkHttpClient client, long durationMs, String tag, BooleanSupplier canceled) throws IOException {
        String vid = extractGroup(QQ_VID_QUERY, address, false);
        if (vid == null) vid = extractGroup(QQ_VID_PATH, address, false);
        if (vid == null) throw new IOException("Cannot extract Tencent vid: " + address);
        int durationSec = (int) (durationMs / 1000L);
        if (durationSec <= 0) {
            String info = fetchString(client, QQ_INFO_URL + vid, "https://v.qq.com/", "https://v.qq.com", tag);
            Matcher matcher = QQ_DURATION.matcher(info);
            if (matcher.find()) {
                try {
                    durationSec = Integer.parseInt(matcher.group(1));
                } catch (NumberFormatException ignored) {
                }
            }
        }
        if (durationSec <= 0) durationSec = 3600;
        int count = Math.max(1, (int) Math.ceil(durationSec / 60.0));
        AppLog.i(TAG, "qq vid=" + vid + " segments=" + count);
        List<DanmakuParser.Entry> entries = new ArrayList<>();
        for (int i = 1; i <= count; i++) {
            if (canceled.getAsBoolean()) break;
            try {
                long start = (long) (i - 1) * 60_000L;
                String url = String.format(Locale.US, QQ_SEGMENT_URL, vid, start, start + 60_000L);
                String segment = fetchString(client, url, "https://v.qq.com/", "https://v.qq.com", tag);
                List<DanmakuParser.Entry> parsed = DanmakuParser.parseContent(segment);
                entries.addAll(parsed);
                AppLog.i(TAG, "qq segment " + i + "/" + count + " entries=" + parsed.size());
            } catch (IOException e) {
                AppLog.w(TAG, "qq segment failed " + i + "/" + count, e);
            }
        }
        return entries;
    }

    private static String fetchBili(String address, OkHttpClient client, String tag) throws IOException {
        String page = fetchString(client, address, "https://www.bilibili.com/", "https://www.bilibili.com", tag);
        Matcher matcher = Pattern.compile("\"cid\"\\s*:\\s*(\\d+)").matcher(page);
        if (!matcher.find()) throw new IOException("Cannot extract Bilibili cid");
        String url = "https://comment.bilibili.com/" + matcher.group(1) + ".xml";
        AppLog.i(TAG, "bili cid=" + matcher.group(1));
        String xml = fetchString(client, url, "https://www.bilibili.com/", "https://www.bilibili.com", tag);
        if (xml.trim().isEmpty()) throw new IOException("Empty Bilibili danmaku");
        return xml;
    }

    private static List<DanmakuParser.Entry> fetchMGTV(String address, OkHttpClient client, long durationMs, String tag, BooleanSupplier canceled) throws IOException {
        Matcher matcher = MGTV_URL.matcher(address);
        if (!matcher.find()) throw new IOException("Cannot extract MGTV cid/vid: " + address);
        String cid = matcher.group(1);
        String vid = matcher.group(2);
        int durationSec = (int) (durationMs / 1000L);
        if (durationSec <= 0) {
            String page = fetchString(client, address, "https://www.mgtv.com/", "https://www.mgtv.com", tag);
            Matcher blockMatcher = MGTV_NUXT.matcher(page);
            if (blockMatcher.find()) {
                Matcher durationMatcher = MGTV_DURATION.matcher(blockMatcher.group(1));
                if (durationMatcher.find()) durationSec = parseDuration(durationMatcher.group(1));
            }
        }
        if (durationSec <= 0) durationSec = 3600;
        String baseUrl = null;
        try {
            String cdnJson = fetchString(client, String.format(Locale.US, MGTV_CDN_URL, vid, cid), "https://www.mgtv.com/", "https://www.mgtv.com", tag);
            baseUrl = parseMgtvCdnBase(cdnJson);
        } catch (IOException e) {
            AppLog.w(TAG, "mgtv cdn request failed", e);
        }
        int count = Math.max(1, (int) Math.ceil(durationSec / 60.0));
        AppLog.i(TAG, "mgtv cid=" + cid + " vid=" + vid + " segments=" + count);
        List<DanmakuParser.Entry> entries = new ArrayList<>();
        for (int i = 1; i <= count; i++) {
            if (canceled.getAsBoolean()) break;
            try {
                String url = baseUrl != null ? baseUrl + "/" + (i - 1) + ".json" : String.format(Locale.US, MGTV_FALLBACK_URL, vid, cid, (long) (i - 1) * 60_000L);
                String segment = fetchString(client, url, "https://www.mgtv.com/", "https://www.mgtv.com", tag);
                List<DanmakuParser.Entry> parsed = DanmakuParser.parseContent(segment);
                entries.addAll(parsed);
                AppLog.i(TAG, "mgtv segment " + i + "/" + count + " entries=" + parsed.size());
            } catch (IOException e) {
                AppLog.w(TAG, "mgtv segment failed " + i + "/" + count, e);
            }
        }
        return entries;
    }

    private static List<DanmakuParser.Entry> fetchIQIYI(String address, OkHttpClient client, long durationMs, String tag, BooleanSupplier canceled) throws IOException {
        String pageUrl = address;
        if (address.contains("mesh.if.iqiyi.com")) {
            String json = fetchString(client, address, "https://www.iqiyi.com/", "https://www.iqiyi.com", tag);
            try {
                pageUrl = new JSONObject(json).getJSONObject("data").optString("pageurl_iqiyi_pc", address);
            } catch (JSONException e) {
                AppLog.w(TAG, "iqiyi page json parse failed", e);
            }
        }
        String js = fetchString(client, IQIYI_ACCELERATOR_URL, pageUrl, "https://www.iqiyi.com", tag);
        Matcher tvidMatcher = IQIYI_TVID.matcher(js);
        if (!tvidMatcher.find()) throw new IOException("Cannot extract iQIYI tvid");
        String tvid = tvidMatcher.group(1);
        int durationSec = (int) (durationMs / 1000L);
        if (durationSec <= 0) {
            Matcher durationMatcher = IQIYI_DURATION.matcher(js);
            if (durationMatcher.find()) {
                try {
                    durationSec = Integer.parseInt(durationMatcher.group(1));
                } catch (NumberFormatException ignored) {
                }
            }
        }
        if (durationSec <= 0) durationSec = 3600;
        int count = Math.max(1, (int) Math.ceil(durationSec / 60.0));
        String dir1 = tvid.substring(tvid.length() - 4, tvid.length() - 2);
        String dir2 = tvid.substring(tvid.length() - 2);
        AppLog.i(TAG, "iqiyi tvid=" + tvid + " segments=" + count);
        List<DanmakuParser.Entry> entries = new ArrayList<>();
        for (int i = 1; i <= count; i++) {
            if (canceled.getAsBoolean()) break;
            try {
                String token = Crypto.md5(tvid + "_60_" + i + "cbzuw1259a");
                token = token.substring(token.length() - 8);
                String url = String.format(Locale.US, IQIYI_SEGMENT_URL, dir1, dir2, tvid, i, token);
                byte[] data = fetchBytes(client, url, "https://www.iqiyi.com/", "https://www.iqiyi.com", tag);
                try (InputStream input = new BrotliInputStream(new ByteArrayInputStream(data))) {
                    List<DanmakuParser.Entry> parsed = parseIqiyi(readLimited(input));
                    entries.addAll(parsed);
                    AppLog.i(TAG, "iqiyi segment " + i + "/" + count + " entries=" + parsed.size());
                }
            } catch (IOException e) {
                AppLog.w(TAG, "iqiyi segment failed " + i + "/" + count, e);
            }
        }
        return entries;
    }

    private static List<DanmakuParser.Entry> parseIqiyi(byte[] bytes) {
        List<DanmakuParser.Entry> result = new ArrayList<>();
        ByteBuffer buffer = ByteBuffer.wrap(bytes);
        try {
            while (buffer.hasRemaining()) {
                int tag = (int) readVarint(buffer);
                if (tag == 0) break;
                int wire = tag & 0x7;
                int field = tag >>> 3;
                if (wire == 2) {
                    int length = (int) readVarint(buffer);
                    if (length < 0 || length > buffer.remaining()) break;
                    int end = buffer.position() + length;
                    if (field == 6) {
                        int saved = buffer.limit();
                        buffer.limit(end);
                        parseIqiyiEntry(buffer, result);
                        buffer.limit(saved);
                    }
                    buffer.position(end);
                } else {
                    skipField(buffer, wire);
                }
            }
        } catch (Exception e) {
            AppLog.w(TAG, "iqiyi parse failed", e);
        }
        Collections.sort(result, (a, b) -> Long.compare(a.timeMs(), b.timeMs()));
        return result;
    }

    private static void parseIqiyiEntry(ByteBuffer buffer, List<DanmakuParser.Entry> output) {
        while (buffer.hasRemaining()) {
            int tag = (int) readVarint(buffer);
            if (tag == 0) break;
            int wire = tag & 0x7;
            int field = tag >>> 3;
            if (wire == 2) {
                int length = (int) readVarint(buffer);
                if (length < 0 || length > buffer.remaining()) break;
                int end = buffer.position() + length;
                if (field == 2) {
                    int saved = buffer.limit();
                    buffer.limit(end);
                    DanmakuParser.Entry entry = parseIqiyiBullet(buffer);
                    buffer.limit(saved);
                    if (entry != null) output.add(entry);
                }
                buffer.position(end);
            } else {
                skipField(buffer, wire);
            }
        }
    }

    private static DanmakuParser.Entry parseIqiyiBullet(ByteBuffer buffer) {
        String content = null;
        String time = null;
        String color = null;
        while (buffer.hasRemaining()) {
            int tag = (int) readVarint(buffer);
            if (tag == 0) break;
            int wire = tag & 0x7;
            int field = tag >>> 3;
            if (wire == 2) {
                int length = (int) readVarint(buffer);
                if (length < 0 || length > buffer.remaining()) break;
                byte[] bytes = new byte[length];
                buffer.get(bytes);
                String value = new String(bytes, StandardCharsets.UTF_8);
                if (field == 2) content = value;
                else if (field == 6) time = value;
                else if (field == 8) color = value;
            } else {
                skipField(buffer, wire);
            }
        }
        if (content == null || content.isEmpty() || time == null || time.isEmpty()) return null;
        long timeMs;
        try {
            timeMs = (long) (Double.parseDouble(time) * 1000L);
        } catch (NumberFormatException e) {
            return null;
        }
        int rgb = 0xFFFFFF;
        if (color != null && !color.isEmpty()) {
            try {
                String clean = color.trim();
                if (clean.startsWith("#")) clean = clean.substring(1);
                rgb = clean.length() == 6 ? Integer.parseInt(clean, 16) : (int) (Long.parseLong(clean) & 0xFFFFFFL);
            } catch (NumberFormatException ignored) {
            }
        }
        return new DanmakuParser.Entry(timeMs, 1, 25, rgb, 0, content);
    }

    private static long readVarint(ByteBuffer buffer) {
        long result = 0;
        int shift = 0;
        while (buffer.hasRemaining()) {
            int value = buffer.get() & 0xFF;
            result |= (long) (value & 0x7F) << shift;
            shift += 7;
            if ((value & 0x80) == 0) return result;
            if (shift >= 64) break;
        }
        return result;
    }

    private static void skipField(ByteBuffer buffer, int wire) {
        switch (wire) {
            case 0 -> {
                while (buffer.hasRemaining() && (buffer.get() & 0x80) != 0) {
                }
            }
            case 1 -> buffer.position(Math.min(buffer.limit(), buffer.position() + 8));
            case 2 -> {
                long length = readVarint(buffer);
                if (length >= 0 && length <= buffer.remaining()) buffer.position(buffer.position() + (int) length);
                else buffer.position(buffer.limit());
            }
            case 5 -> buffer.position(Math.min(buffer.limit(), buffer.position() + 4));
            default -> buffer.position(buffer.limit());
        }
    }

    private static String parseMgtvCdnBase(String json) {
        try {
            JSONObject data = new JSONObject(json).optJSONObject("data");
            if (data == null) return null;
            String list = data.optString("cdn_list", "");
            String version = data.optString("cdn_version", "");
            if (list.isEmpty() || version.isEmpty()) return null;
            for (String cdn : list.split(",")) {
                String host = cdn.trim().replaceAll("/+$", "");
                if (host.isEmpty()) continue;
                String base = host + "/" + version;
                if (!base.startsWith("http")) base = "https://" + base;
                if (base.startsWith("https://")) return base;
            }
        } catch (JSONException ignored) {
        }
        return null;
    }

    private static int parseDuration(String text) {
        String[] parts = text.split(":");
        try {
            if (parts.length == 3) return Integer.parseInt(parts[0]) * 3600 + Integer.parseInt(parts[1]) * 60 + Integer.parseInt(parts[2]);
            if (parts.length == 2) return Integer.parseInt(parts[0]) * 60 + Integer.parseInt(parts[1]);
        } catch (NumberFormatException ignored) {
        }
        return 0;
    }

    private static String host(String address) {
        try {
            return UriUtil.host(address);
        } catch (Exception e) {
            AppLog.w(TAG, "parse danmaku host failed", e);
            return "";
        }
    }

    private static String extractGroup(Pattern pattern, String text, boolean decode) {
        Matcher matcher = pattern.matcher(text);
        if (!matcher.find()) return null;
        String value = matcher.group(1);
        return decode ? Uri.decode(value) : value;
    }

    private static String fetchString(OkHttpClient client, String url, String referer, String origin, String tag) throws IOException {
        return new String(fetchBytes(client, url, referer, origin, tag), StandardCharsets.UTF_8);
    }

    private static byte[] fetchBytes(OkHttpClient client, String url, String referer, String origin, String tag) throws IOException {
        Request.Builder builder = new Request.Builder().url(url).header("User-Agent", UA).tag(tag);
        if (referer != null) builder.header("Referer", referer);
        if (origin != null) builder.header("Origin", origin);
        try (Response response = client.newCall(builder.build()).execute()) {
            if (!response.isSuccessful()) throw new IOException("HTTP " + response.code() + " for " + UriUtil.host(url));
            ResponseBody body = response.body();
            if (body == null) return new byte[0];
            if (body.contentLength() > MAX_BYTES) throw new IOException("Danmaku content too large");
            return readLimited(body.byteStream());
        }
    }

    private static String postForm(OkHttpClient client, String url, String form, String referer, String tag) throws IOException {
        RequestBody body = RequestBody.create(form, FORM);
        Request request = new Request.Builder().url(url).header("User-Agent", UA).header("Referer", referer).post(body).tag(tag).build();
        try (Response response = client.newCall(request).execute()) {
            if (!response.isSuccessful()) throw new IOException("HTTP " + response.code() + " for " + UriUtil.host(url));
            ResponseBody responseBody = response.body();
            if (responseBody == null) return "";
            if (responseBody.contentLength() > MAX_BYTES) throw new IOException("Danmaku content too large");
            return new String(readLimited(responseBody.byteStream()), StandardCharsets.UTF_8);
        }
    }

    private static byte[] readLimited(InputStream input) throws IOException {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        long total = 0;
        int read;
        while ((read = input.read(buffer)) != -1) {
            total += read;
            if (total > MAX_BYTES) throw new IOException("Danmaku content too large");
            output.write(buffer, 0, read);
        }
        return output.toByteArray();
    }


    private static final class SessionCookieJar implements CookieJar {

        private final List<Cookie> cookies = new ArrayList<>();

        @Override
        public synchronized void saveFromResponse(HttpUrl url, List<Cookie> newCookies) {
            long now = System.currentTimeMillis();
            removeExpired(now);
            for (Cookie newCookie : newCookies) {
                cookies.removeIf(oldCookie -> oldCookie.name().equals(newCookie.name()) && oldCookie.domain().equals(newCookie.domain()) && oldCookie.path().equals(newCookie.path()));
                if (newCookie.expiresAt() > now) cookies.add(newCookie);
            }
        }

        @Override
        public synchronized List<Cookie> loadForRequest(HttpUrl url) {
            removeExpired(System.currentTimeMillis());
            List<Cookie> matching = new ArrayList<>();
            for (Cookie cookie : cookies) if (cookie.matches(url)) matching.add(cookie);
            return matching;
        }

        private void removeExpired(long now) {
            cookies.removeIf(cookie -> cookie.expiresAt() <= now);
        }
    }
}
