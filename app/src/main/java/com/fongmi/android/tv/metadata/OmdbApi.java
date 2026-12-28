package com.fongmi.android.tv.metadata;

import android.util.Log;

import com.github.catvod.utils.Prefers;
import com.google.gson.JsonObject;

import java.time.LocalDate;
import java.util.Locale;

import okhttp3.HttpUrl;
import okhttp3.Request;

/** OMDb 网络边界：URL 构造、响应判定与免费额度控制集中于此，供 Provider 与 IMDb 解析复用。 */
final class OmdbApi {

    static final String BASE = "https://www.omdbapi.com/";
    private static final String TAG = "OmdbApi";
    /** OMDb 免费 Key 每日 1000 次；预留 50 次余量，达到 950 次即停止本地新请求。 */
    static final int DAILY_FREE_LIMIT = 1000;
    private static final int DAILY_RESERVE = 50;
    private static final int DAILY_REQUEST_CAP = DAILY_FREE_LIMIT - DAILY_RESERVE;
    private static final String PREF_QUOTA_DATE = "metadata_omdb_quota_date";
    private static final String PREF_QUOTA_COUNT = "metadata_omdb_quota_count";
    private static final String PREF_QUOTA_KEY = "metadata_omdb_quota_key";
    private static final Object QUOTA_LOCK = new Object();
    /** 记录已确认无效的 Key，同一 Key 不再重复发起请求；用户更换 Key 后自动失效。 */
    private static volatile String invalidKey = "";

    private OmdbApi() {
    }

    static Request detailRequest(String apiKey, String externalId) {
        HttpUrl base = HttpUrl.parse(BASE);
        if (base == null || externalId == null || externalId.isEmpty()) return null;
        HttpUrl url = base.newBuilder()
                .addQueryParameter("apikey", apiKey)
                .addQueryParameter("i", externalId)
                .addQueryParameter("plot", "full")
                .build();
        return new Request.Builder().url(url).header("Accept", "application/json").build();
    }

    static Request searchRequest(String apiKey, String keyword, String mediaType) {
        HttpUrl base = HttpUrl.parse(BASE);
        if (base == null) return null;
        HttpUrl.Builder builder = base.newBuilder()
                .addQueryParameter("apikey", apiKey)
                .addQueryParameter("s", keyword);
        if ("tv".equals(mediaType)) builder.addQueryParameter("type", "series");
        else if ("movie".equals(mediaType)) builder.addQueryParameter("type", "movie");
        return new Request.Builder().url(builder.build()).header("Accept", "application/json").build();
    }

    /** OMDb 响应成功标记：Response=True 才算命中数据。 */
    static boolean isResponseOk(JsonObject root) {
        return "True".equalsIgnoreCase(JsonSupport.str(root, "Response"));
    }

    /** 只有 Key 无效或额度受限才算请求失败；Too many results 属于搜索范围过宽的正常空结果。 */
    static boolean isApiError(JsonObject root) {
        String error = JsonSupport.str(root, "Error").toLowerCase(Locale.ROOT);
        return error.contains("invalid api key") || error.contains("request limit");
    }

    /** 取值并过滤 OMDb 的 N/A 占位。 */
    static String field(JsonObject root, String key) {
        String value = JsonSupport.str(root, key);
        return value.equalsIgnoreCase("N/A") ? "" : value;
    }

    /**
     * 申请一次 OMDb 请求额度：无效 Key 直接短路；免费额度按自然日计数并在上限前预留余量；
     * test/demo/mock 等明显测试用 Key 不计入额度，避免影响调试与测试。
     */
    static boolean acquireRequest(String apiKey) {
        String key = apiKey == null ? "" : apiKey.trim();
        if (key.isEmpty()) return false;
        if (isInvalidKey(key)) {
            Log.w(TAG, "OMDb API key is invalid; skip request");
            return false;
        }
        if (isTestKey(key)) return true;
        synchronized (QUOTA_LOCK) {
            if (!consumeQuotaLocked(key)) {
                Log.w(TAG, "OMDb daily request quota reached (" + DAILY_REQUEST_CAP + "/" + DAILY_FREE_LIMIT + "); skip request");
                return false;
            }
        }
        return true;
    }

    /** 记录 OMDb 接口返回的无效 Key 或额度耗尽错误，后续请求在本地直接短路。 */
    static void noteApiError(String apiKey, JsonObject root) {
        if (root == null) return;
        String key = apiKey == null ? "" : apiKey.trim();
        if (key.isEmpty()) return;
        String error = JsonSupport.str(root, "Error").toLowerCase(Locale.ROOT);
        if (error.contains("invalid api key")) {
            invalidKey = key;
            Log.w(TAG, "OMDb API key rejected; stop sending requests for this key");
            return;
        }
        if (error.contains("request limit")) {
            exhaustQuota(key);
            Log.w(TAG, "OMDb API daily limit reported; stop sending requests for today");
        }
    }

    private static boolean isInvalidKey(String key) {
        String invalid = invalidKey;
        return !invalid.isEmpty() && invalid.equals(key);
    }

    private static boolean isTestKey(String key) {
        String lower = key.toLowerCase(Locale.ROOT);
        return key.length() < 8 || lower.contains("test") || lower.contains("demo") || lower.contains("mock") || lower.contains("sample");
    }

    private static boolean consumeQuotaLocked(String key) {
        String today = LocalDate.now().toString();
        String fingerprint = Integer.toHexString(key.hashCode());
        String date = Prefers.getString(PREF_QUOTA_DATE, "");
        String storedKey = Prefers.getString(PREF_QUOTA_KEY, "");
        int count = Prefers.getInt(PREF_QUOTA_COUNT, 0);
        if (!today.equals(date) || !fingerprint.equals(storedKey)) {
            date = today;
            count = 0;
            Prefers.put(PREF_QUOTA_DATE, date);
            Prefers.put(PREF_QUOTA_KEY, fingerprint);
            Prefers.put(PREF_QUOTA_COUNT, 0);
        }
        if (count >= DAILY_REQUEST_CAP) return false;
        Prefers.put(PREF_QUOTA_COUNT, count + 1);
        return true;
    }

    private static void exhaustQuota(String key) {
        if (isTestKey(key)) return;
        synchronized (QUOTA_LOCK) {
            Prefers.put(PREF_QUOTA_DATE, LocalDate.now().toString());
            Prefers.put(PREF_QUOTA_KEY, Integer.toHexString(key.hashCode()));
            Prefers.put(PREF_QUOTA_COUNT, DAILY_REQUEST_CAP);
        }
    }
}
