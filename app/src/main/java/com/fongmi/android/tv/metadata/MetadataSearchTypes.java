package com.fongmi.android.tv.metadata;

import java.util.List;

/** 搜索包装模式：主链、候补/剧照严格筛选与面板准入。 */
enum SearchMode {
    CHAIN,
    STRICT,
    PANEL
}

/** 单轮搜索的实际方向与关键词，用于搜索/未命中缓存与详情未命中缓存。 */
final class SearchRound {

    final String direction;
    final String keyword;

    SearchRound(String direction, String keyword) {
        this.direction = direction;
        this.keyword = keyword == null ? "" : keyword;
    }
}

/** 双语搜索包装的输出：合并后的候选、选中候选与命中的搜索轮次。 */
final class SearchOutcome {

    List<MetadataCandidate> candidates;
    MetadataCandidate picked;
    SearchRound round;
    boolean failed;
}

/** 双语搜索包装的结果回调，单次操作只回调一次。 */
interface SearchCallback {
    void onResult(SearchOutcome outcome);
}

/** 候补聚合使用的搜索委托：以 STRICT 模式复用所属加载任务的别名解析、缓存与取消状态。 */
interface SearchInvoker {
    void search(MetadataProvider provider, VodQuery query, RequestScheduler.Priority priority, SearchCallback callback);
}
