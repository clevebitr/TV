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

/** 单次双语搜索请求上下文：替代长参数列表，operation 为空表示面板搜索等无任务请求。 */
final class SearchRequest {

    final LoadOperation operation;
    final AliasResolver aliasResolver;
    final MetadataProvider provider;
    final VodQuery query;
    final RequestScheduler.Priority priority;
    final SearchMode mode;
    final boolean readCache;
    final boolean writeCache;
    final SearchCallback callback;

    SearchRequest(LoadOperation operation, AliasResolver aliasResolver, MetadataProvider provider, VodQuery query, RequestScheduler.Priority priority, SearchMode mode, boolean readCache, boolean writeCache, SearchCallback callback) {
        this.operation = operation;
        this.aliasResolver = aliasResolver;
        this.provider = provider;
        this.query = query;
        this.priority = priority;
        this.mode = mode;
        this.readCache = readCache;
        this.writeCache = writeCache;
        this.callback = callback;
    }
}
