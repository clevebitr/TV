package com.fongmi.android.tv.metadata;

import androidx.annotation.Nullable;

import com.fongmi.android.tv.bean.Vod;

import java.util.List;

/** 影视资料补全公开入口：编排、能力选择、缓存与生命周期统一委托给 MetadataEnrichmentOrchestrator。 */
public final class MediaMetadataService {

    public interface Callback {
        void onResult(@Nullable MediaMetadata metadata);

        /** 主源详情返回后即将向其它源补齐缺失字段时回调。 */
        default void onSupplementing() {
        }

        /** 多源补齐阶段结束（可能带来也可能未带来新结果）。 */
        default void onSupplementFinished() {
        }

        /** 主源全部失败、关键字段补全失败或指定源重试失败时回调失败的来源名；已展示的旧资料保持不变。 */
        default void onFailed(List<String> sources) {
        }

        /** 本次任务（含异步增强与剧照回退）全部结束，UI 据此收起加载占位或隐藏空分区。 */
        default void onComplete() {
        }
    }

    public interface CandidatesCallback {
        /** 每个数据源返回后都会回调一次累计结果，供 UI 增量渲染。 */
        void onResult(List<MediaCandidate> candidates);

        /** 每次源返回后回调当前请求失败的来源名，便于区分「没搜到」与「请求失败」。 */
        default void onFailedSources(List<String> sources) {
        }

        /** 全部数据源都已返回（含失败）后回调一次。 */
        default void onComplete() {
        }
    }

    private static final MediaMetadataService INSTANCE = new MediaMetadataService();

    private final MetadataEnrichmentOrchestrator orchestrator = new MetadataEnrichmentOrchestrator();

    private MediaMetadataService() {
    }

    public static MediaMetadataService get() {
        return INSTANCE;
    }

    public void load(Vod vod, Callback callback) {
        orchestrator.load(vod, callback, null, RequestScheduler.Priority.CURRENT);
    }

    /** 可选重载：为回调绑定 tag，便于页面销毁时通过 cancel(tag) 释放。 */
    public void load(Vod vod, Callback callback, Object tag) {
        orchestrator.load(vod, callback, tag, RequestScheduler.Priority.CURRENT);
    }

    /** 手动刷新：优先重拉当前主源详情并重新聚合补位，不换源；已手动锁定的条目只重拉详情。 */
    public void refresh(Vod vod, Callback callback) {
        orchestrator.refresh(vod, callback);
    }

    /**
     * 指定来源重试：只刷新该来源的搜索、映射、未命中与对应详情，其它来源缓存不受影响；
     * 该来源优先且失败可回落其它来源，成功后写入随详情 TTL 过期的主源偏好而不是永久锁定。
     * 没有任何结果时不回调 null，UI 保留当前已展示资料并通过 {@link Callback#onFailed} 回报失败。
     */
    public void retryFrom(Vod vod, String providerId, Callback callback) {
        orchestrator.retryFrom(vod, providerId, callback);
    }

    /** 汇总全部启用数据源的候选条目，供手动选择面板使用。 */
    public void candidates(Vod vod, CandidatesCallback callback) {
        candidates(vod, null, callback);
    }

    /** 用自定义关键词搜索候选条目；关键词为空时按条目自身标题搜索。 */
    public void candidates(Vod vod, String keyword, CandidatesCallback callback) {
        orchestrator.candidates(vod, keyword, callback);
    }

    /** 手动选定候选条目：写入锁定与映射后拉取详情，之后自动匹配与刷新都不会覆盖。 */
    public void select(Vod vod, MediaCandidate candidate, Callback callback) {
        orchestrator.select(vod, candidate, callback);
    }

    /** 预取：最低优先级。 */
    public void prefetch(Vod vod, Callback callback) {
        orchestrator.load(vod, callback, null, RequestScheduler.Priority.PREFETCH);
    }

    /** 可选重载：为预取回调绑定 tag，供海报墙等聚合页面销毁时统一取消。 */
    public void prefetch(Vod vod, Callback callback, Object tag) {
        orchestrator.load(vod, callback, tag, RequestScheduler.Priority.PREFETCH);
    }

    /** 只读本地缓存，不触发网络请求；供海报墙首屏直接展示已缓存封面与资料。 */
    @Nullable
    public MediaMetadata peekCached(Vod vod) {
        return orchestrator.peekCached(vod);
    }

    public void cancel(Object tag) {
        orchestrator.cancel(tag);
    }

    /** 指定源重试面板展示的来源、可用状态、能力与上次失败标记。 */
    public List<MetadataProviderInfo> providers(Vod vod) {
        return orchestrator.providerInfos(vod);
    }

    /** 来源显示名，供重试中的状态提示使用。 */
    public String sourceName(String providerId) {
        return orchestrator.sourceName(providerId);
    }

    public void clearCache() {
        orchestrator.clearCache();
    }
}
