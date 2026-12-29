package com.fongmi.android.tv.metadata;

import com.fongmi.android.tv.log.AppLog;
import com.google.gson.JsonObject;

import java.util.List;

/** 用 Wikidata 把中文标题解析为英文原名，供只支持英文关键词的搜索源使用。 */
final class WikidataTitle {

    interface Callback {
        void onResult(String englishTitle, boolean ok);
    }

    private static final String TAG = "WikidataTitle";
    private static final String[] ENGLISH_LABELS = {"en"};
    private static final String[] CHINESE_LABELS = {"zh-cn", "zh", "zh-hans", "zh-hant", "zh-tw"};

    private WikidataTitle() {
    }

    /** 解析失败或无英文标签时回调空字符串，调用方自行回落原关键词。 */
    static void resolve(String keyword, RequestScheduler.Priority priority, Callback callback) {
        if (keyword == null || keyword.isEmpty()) {
            callback.onResult("", false);
            return;
        }
        WikidataApi.searchEntities(keyword, "zh", 5, "title-search:" + keyword, priority, (ids, ok) -> {
            if (!ok) {
                callback.onResult("", false);
                return;
            }
            try {
                if (ids.isEmpty()) {
                    callback.onResult("", true);
                    return;
                }
                fetchLabels(keyword, ids, priority, callback);
            } catch (Exception e) {
                AppLog.w(TAG, "解析 Wikidata 标题搜索结果失败: " + keyword, e);
                callback.onResult("", false);
            }
        });
    }

    /** 反向解析：按外文关键词搜索实体，取排序靠前的纯中文标签。 */
    static void resolveReverse(String keyword, RequestScheduler.Priority priority, Callback callback) {
        if (keyword == null || keyword.isEmpty() || TitleMatcher.containsCjk(keyword)) {
            callback.onResult("", false);
            return;
        }
        WikidataApi.searchEntities(keyword, reverseLanguage(keyword), 5, "title-search:" + keyword, priority, (ids, ok) -> {
            if (!ok) {
                callback.onResult("", false);
                return;
            }
            try {
                if (ids.isEmpty()) {
                    callback.onResult("", true);
                    return;
                }
                fetchChineseLabels(keyword, ids, priority, callback);
            } catch (Exception e) {
                AppLog.w(TAG, "解析 Wikidata 反向标题搜索结果失败: " + keyword, e);
                callback.onResult("", false);
            }
        });
    }

    private static void fetchChineseLabels(String keyword, List<String> ids, RequestScheduler.Priority priority, Callback callback) {
        WikidataApi.fetchEntities(ids, "labels", "zh|zh-cn|zh-hans|zh-hant|zh-tw", null, "title-labels:" + keyword, priority, (root, ok) -> {
            if (!ok) {
                callback.onResult("", false);
                return;
            }
            try {
                callback.onResult(pickChinese(root, ids), true);
            } catch (Exception e) {
                AppLog.w(TAG, "解析 Wikidata 中文标签失败: " + keyword, e);
                callback.onResult("", false);
            }
        });
    }

    private static void fetchLabels(String keyword, List<String> ids, RequestScheduler.Priority priority, Callback callback) {
        WikidataApi.fetchEntities(ids, "labels", "en|zh|zh-cn|zh-tw", null, "title-labels:" + keyword, priority, (root, ok) -> {
            if (!ok) {
                callback.onResult("", false);
                return;
            }
            try {
                callback.onResult(pickEnglish(root, ids), true);
            } catch (Exception e) {
                AppLog.w(TAG, "解析 Wikidata 英文标签失败: " + keyword, e);
                callback.onResult("", false);
            }
        });
    }

    /** 按搜索排序取第一个有英文标签的实体。 */
    private static String pickEnglish(JsonObject root, List<String> ids) {
        JsonObject entities = JsonSupport.obj(root, "entities");
        if (entities == null) return "";
        for (String id : ids) {
            JsonObject entity = JsonSupport.obj(entities, id);
            if (entity == null) continue;
            String value = WikidataApi.pickLabel(JsonSupport.obj(entity, "labels"), ENGLISH_LABELS);
            if (!value.isEmpty()) return value;
        }
        return "";
    }

    private static String pickChinese(JsonObject root, List<String> ids) {
        JsonObject entities = JsonSupport.obj(root, "entities");
        if (entities == null) return "";
        for (String id : ids) {
            JsonObject entity = JsonSupport.obj(entities, id);
            if (entity == null) continue;
            String value = WikidataApi.pickLabel(JsonSupport.obj(entity, "labels"), CHINESE_LABELS);
            if (!value.isEmpty()) return value;
        }
        return "";
    }

    /** 按外文关键词文字选择 Wikidata 搜索语言，其余拉丁类默认走英文标签检索。 */
    private static String reverseLanguage(String keyword) {
        for (int i = 0; i < keyword.length(); i++) {
            char c = keyword.charAt(i);
            if (c >= 0x3040 && c <= 0x30FF) return "ja";
            if ((c >= 0xAC00 && c <= 0xD7A3) || (c >= 0x1100 && c <= 0x11FF)) return "ko";
            if (c >= 0x0400 && c <= 0x04FF) return "ru";
            if (c >= 0x0E00 && c <= 0x0E7F) return "th";
            if (c >= 0x0600 && c <= 0x06FF) return "ar";
        }
        return "en";
    }

}
